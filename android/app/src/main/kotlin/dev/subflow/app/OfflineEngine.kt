package dev.subflow.app

import android.content.Context
import android.os.SystemClock
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OfflineModelConfig
import com.k2fsa.sherpa.onnx.OfflineRecognizer
import com.k2fsa.sherpa.onnx.OfflineRecognizerConfig
import com.k2fsa.sherpa.onnx.OfflineTransducerModelConfig
import java.io.File
import java.util.concurrent.atomic.AtomicBoolean

private val repeatedClauseNegation = Regex(
    """(?<=[\p{L}\p{N}][ \t])não(?:[ \t]+não){2,}(?=[ \t]+\p{L})""",
    RegexOption.IGNORE_CASE,
)

// A run of adjacent negators within a clause expresses one negation. Preserve punctuated repetitions.
internal fun portugueseForTranslation(text: String): String = repeatedClauseNegation.replace(text, "não")

internal interface OfflineEngine : AutoCloseable {
    data class Output(
        val text: String?, val recognitionMs: Long, val translationMs: Long = 0,
        val timedOut: Boolean = false, val portuguese: String? = null,
    )

    fun decode(pcm: ShortArray, final: Boolean): Output
    fun cancel()

    companion object {
        fun open(context: Context, language: String): OfflineEngine =
            if (language == "pt") PortugueseEngine.open(Models.directory(context))
            else WhisperEngine(Models.engineFile(context), if (language == "pt-PT") "pt" else language)
    }
}

private class WhisperEngine(model: File, private val language: String) : OfflineEngine {
    private val handle = NativeEngine.open(model.absolutePath).also {
        check(it != 0L) { "Whisper could not open its verified model." }
    }

    override fun decode(pcm: ShortArray, final: Boolean): OfflineEngine.Output {
        val start = SystemClock.elapsedRealtime()
        val result = NativeEngine.translate(handle, pcm, language, final)
        return OfflineEngine.Output(result, SystemClock.elapsedRealtime() - start,
            timedOut = result == null && NativeEngine.timedOut(handle))
    }

    override fun cancel() = NativeEngine.cancel(handle)
    override fun close() = NativeEngine.close(handle)
}

private class PortugueseEngine(
    private val recognizer: OfflineRecognizer,
    private val translator: OptimaTranslator,
) : OfflineEngine {
    private val stopped = AtomicBoolean()

    override fun decode(pcm: ShortArray, final: Boolean): OfflineEngine.Output {
        val start = SystemClock.elapsedRealtime()
        val speech = FloatArray(pcm.size) { pcm[it] / 32768f }
        val stream = recognizer.createStream()
        val portuguese = try {
            stream.acceptWaveform(speech, SAMPLE_RATE)
            recognizer.decode(stream)
            recognizer.getResult(stream).text.trim()
        } finally {
            stream.release()
        }
        val recognized = SystemClock.elapsedRealtime()
        val english = if (stopped.get() || portuguese.none(Char::isLetter)) ""
            else translator.translate(portugueseForTranslation(portuguese))
        return OfflineEngine.Output(english, recognized - start, SystemClock.elapsedRealtime() - recognized,
            portuguese = if (BuildConfig.DEBUG) portuguese else null)
    }

    override fun cancel() {
        stopped.set(true)
        translator.cancel()
    }

    override fun close() {
        try {
            translator.close()
        } finally {
            recognizer.release()
        }
    }

    companion object {
        fun open(root: File): PortugueseEngine {
            fun model(name: String) = File(root, "parakeet/$name").absolutePath
            val recognizer = OfflineRecognizer(config = OfflineRecognizerConfig(
                featConfig = FeatureConfig(sampleRate = SAMPLE_RATE, featureDim = 128),
                modelConfig = OfflineModelConfig(
                    transducer = OfflineTransducerModelConfig(
                        encoder = model("encoder.int8.onnx"),
                        decoder = model("decoder.int8.onnx"),
                        joiner = model("joiner.int8.onnx"),
                    ),
                    tokens = model("tokens.txt"),
                    numThreads = 4,
                    modelType = "nemo_transducer",
                ),
                decodingMethod = "greedy_search",
            ))
            try {
                return PortugueseEngine(recognizer, OptimaTranslator.open(File(root, "optima")))
            } catch (error: Throwable) {
                recognizer.release()
                throw error
            }
        }
    }
}
