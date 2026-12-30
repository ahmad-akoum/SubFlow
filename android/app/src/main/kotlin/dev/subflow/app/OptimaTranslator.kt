package dev.subflow.app

import ai.onnxruntime.OnnxJavaType
import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.FloatBuffer
import java.nio.LongBuffer
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.exp
import kotlin.math.ln

internal object NativeTokenizer {
    init { System.loadLibrary("subflow") }
    external fun open(path: ByteArray): Long
    external fun encode(handle: Long, input: ByteArray): Array<ByteArray>?
    external fun decode(handle: Long, pieces: Array<ByteArray>): ByteArray?
    external fun close(handle: Long)
}

internal class OptimaTranslator private constructor(
    private val env: OrtEnvironment,
    private val encoder: OrtSession,
    private val decoder: OrtSession,
    private val source: Long,
    private val target: Long,
    private val vocabulary: Map<String, Int>,
    private val pieces: Array<ByteArray>,
    private val options: OrtSession.RunOptions,
) : AutoCloseable {
    private val cancelled = AtomicBoolean()
    private val decoderCache = cacheNames("decoder")
    private val encoderCache = cacheNames("encoder")
    private val logitsAndSelfAttention = setOf("logits") + decoderCache.map(::present)
    private val allOutputs = logitsAndSelfAttention + encoderCache.map(::present)

    private data class Beam(val tokens: IntArray, val score: Double, val parent: Int)
    private data class Token(val beam: Int, val id: Int, val score: Double)

    fun translate(text: String): String {
        if (text.isBlank() || cancelled.get()) return ""
        val encoded = checkNotNull(NativeTokenizer.encode(source, text.encodeToByteArray())) { "Tokenization failed." }
        val unknown = vocabulary.getValue("<unk>")
        val ids = LongArray(encoded.size + 1) { i ->
            if (i < encoded.size) (vocabulary[encoded[i].decodeToString()] ?: unknown).toLong() else END.toLong()
        }
        check(ids.size <= 512) { "The utterance exceeds the translation model context." }
        val state = longs(ids, 1, ids.size.toLong()).use { input ->
            longs(LongArray(ids.size) { 1 }, 1, ids.size.toLong()).use { attention ->
                encoder.run(mapOf("input_ids" to input, "attention_mask" to attention), options).use {
                    floats(it, "last_hidden_state")
                }
            }
        }
        var live = listOf(Beam(intArrayOf(START), 0.0, 0))
        val completed = mutableListOf<Beam>()
        var self = emptyList<FloatArray>()
        var cross = emptyList<FloatArray>()
        val maxTokens = minOf(179, ids.size * 3 + 19)
        for (step in 1..maxTokens) {
            if (cancelled.get()) return ""
            val batch = live.size
            val inputs = mutableMapOf<String, OnnxTensor>()
            try {
                inputs["input_ids"] = longs(LongArray(batch) { live[it].tokens.last().toLong() }, batch.toLong(), 1)
                inputs["encoder_attention_mask"] = longs(LongArray(batch * ids.size) { 1 }, batch.toLong(), ids.size.toLong())
                inputs["encoder_hidden_states"] = tensor(repeatRows(state, batch), batch.toLong(), ids.size.toLong(), WIDTH)
                inputs["use_cache_branch"] = OnnxTensor.createTensor(
                    env, ByteBuffer.wrap(byteArrayOf(if (step == 1) 0 else 1)), longArrayOf(1), OnnxJavaType.BOOL,
                )
                val past = (step - 1).toLong()
                // Cached cross-attention is identical across beams. Self-attention follows the chosen parent.
                decoderCache.forEachIndexed { index, name ->
                    val stride = past.toInt() * WIDTH.toInt()
                    val values = if (past == 0L) FloatArray(0) else FloatArray(batch * stride).also { buffer ->
                        live.forEachIndexed { row, beam ->
                            val start = beam.parent * stride
                            self[index].copyInto(buffer, row * stride, start, start + stride)
                        }
                    }
                    inputs[name] = tensor(values, batch.toLong(), HEADS, past, WIDTH / HEADS)
                }
                encoderCache.forEachIndexed { index, name ->
                    val length = if (step == 1) 0L else ids.size.toLong()
                    val values = if (step == 1) FloatArray(0) else repeatRows(cross[index], batch)
                    inputs[name] = tensor(values, batch.toLong(), HEADS, length, WIDTH / HEADS)
                }
                decoder.run(inputs, if (step == 1) allOutputs else logitsAndSelfAttention, options).use { result ->
                    val logits = (result.get("logits").orElseThrow() as OnnxTensor).floatBuffer
                    val candidates = live.flatMapIndexed { index, beam -> bestTokens(logits, index, beam.score) }
                        .sortedByDescending { it.score }
                    val next = ArrayList<Beam>(BEAMS)
                    for ((rank, token) in candidates.withIndex()) {
                        val sequence = live[token.beam].tokens + token.id
                        if (token.id == END) {
                            if (rank < BEAMS) completed.add(Beam(sequence, token.score / step, token.beam))
                        } else {
                            next.add(Beam(sequence, token.score, token.beam))
                            if (next.size == BEAMS) break
                        }
                    }
                    live = next
                    if (live.isNotEmpty() && step < maxTokens) {
                        self = decoderCache.map { floats(result, present(it)) }
                        if (step == 1) cross = encoderCache.map { floats(result, present(it)) }
                    }
                }
            } finally {
                inputs.values.forEach { it.close() }
            }
            val worstFinal = if (completed.size >= BEAMS) completed.map { it.score }.sortedDescending()[BEAMS - 1] else null
            if (live.isEmpty() || (worstFinal != null && live.first().score / step <= worstFinal)) break
        }
        val selected = completed.maxByOrNull { it.score }
            ?: live.maxByOrNull { it.score / (it.tokens.size - 1) }
            ?: return ""
        val words = selected.tokens.filter { it != START && it != END }.map { pieces[it] }.toTypedArray()
        return checkNotNull(NativeTokenizer.decode(target, words)) { "Translation output could not be decoded." }
            .decodeToString().trim()
    }

    private fun bestTokens(logits: FloatBuffer, beam: Int, previous: Double): List<Token> {
        val offset = beam * VOCAB_SIZE
        val best = IntArray(BEAMS * 2) { -1 }
        val values = FloatArray(best.size) { Float.NEGATIVE_INFINITY }
        for (id in 0 until VOCAB_SIZE) {
            if (id == START) continue
            val score = logits[offset + id]
            if (score <= values.last()) continue
            var index = values.lastIndex
            while (index > 0 && score > values[index - 1]) {
                values[index] = values[index - 1]
                best[index] = best[index - 1]
                index--
            }
            values[index] = score
            best[index] = id
        }
        val peak = values[0].toDouble()
        var total = 0.0
        for (id in 0 until VOCAB_SIZE) if (id != START) total += exp(logits[offset + id] - peak)
        val normalizer = peak + ln(total)
        return best.indices.filter { best[it] >= 0 }.map { Token(beam, best[it], previous + values[it] - normalizer) }
    }

    private fun longs(values: LongArray, vararg shape: Long) = OnnxTensor.createTensor(env, LongBuffer.wrap(values), shape)
    private fun tensor(values: FloatArray, vararg shape: Long) = OnnxTensor.createTensor(env, FloatBuffer.wrap(values), shape)
    private fun floats(result: OrtSession.Result, key: String): FloatArray {
        val buffer = (result.get(key).orElseThrow() as OnnxTensor).floatBuffer
        return FloatArray(buffer.remaining()).also(buffer::get)
    }
    private fun repeatRows(row: FloatArray, count: Int) =
        if (count == 1) row else FloatArray(row.size * count).also { dest ->
            repeat(count) { row.copyInto(dest, it * row.size) }
        }

    fun cancel() {
        cancelled.set(true)
        runCatching { options.setTerminate(true) }
    }

    override fun close() {
        try {
            encoder.use { decoder.use { options.close() } }
        } finally {
            try {
                NativeTokenizer.close(target)
            } finally {
                NativeTokenizer.close(source)
            }
        }
    }

    companion object {
        private const val WIDTH = 512L
        private const val HEADS = 8L
        private const val VOCAB_SIZE = 65_001
        private const val START = 65_000
        private const val END = 0
        private const val BEAMS = 4
        private fun cacheNames(kind: String) = (0 until 6).flatMap { layer ->
            listOf("past_key_values.$layer.$kind.key", "past_key_values.$layer.$kind.value")
        }
        private fun present(key: String) = "present." + key.substringAfter('.')

        fun open(directory: File): OptimaTranslator {
            fun path(name: String) = File(directory, name).absolutePath
            val env = OrtEnvironment.getEnvironment()
            val json = JSONObject(File(directory, "vocab.json").readText())
            val vocabulary = HashMap<String, Int>(VOCAB_SIZE * 2)
            val pieces = Array(VOCAB_SIZE) { byteArrayOf() }
            for (key in json.keys()) {
                val index = json.getInt(key)
                vocabulary[key] = index
                pieces[index] = key.encodeToByteArray()
            }
            val source = NativeTokenizer.open(path("source.spm").encodeToByteArray())
            check(source != 0L) { "OptimaMT could not open its source tokenizer." }
            var target = 0L
            var encoder: OrtSession? = null
            var decoder: OrtSession? = null
            try {
                target = NativeTokenizer.open(path("target.spm").encodeToByteArray())
                check(target != 0L) { "OptimaMT could not open its English tokenizer." }
                OrtSession.SessionOptions().use { settings ->
                    settings.setIntraOpNumThreads(4)
                    settings.setInterOpNumThreads(1)
                    settings.setMemoryPatternOptimization(false)
                    settings.addConfigEntry("session.disable_quant_qdq", "1")
                    val enc = env.createSession(path("encoder_model_quantized.onnx"), settings)
                    encoder = enc
                    val dec = env.createSession(path("decoder_model_merged_quantized.onnx"), settings)
                    decoder = dec
                    return OptimaTranslator(env, enc, dec, source, target, vocabulary, pieces, OrtSession.RunOptions())
                }
            } catch (error: Throwable) {
                runCatching { decoder?.close() }.exceptionOrNull()?.let(error::addSuppressed)
                runCatching { encoder?.close() }.exceptionOrNull()?.let(error::addSuppressed)
                runCatching { if (target != 0L) NativeTokenizer.close(target) }.exceptionOrNull()?.let(error::addSuppressed)
                runCatching { NativeTokenizer.close(source) }.exceptionOrNull()?.let(error::addSuppressed)
                throw error
            }
        }
    }
}
