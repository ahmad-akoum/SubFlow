package dev.subflow.app

import android.content.Context
import android.util.Log
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.security.MessageDigest
import java.util.concurrent.Executors

internal object Models {
    private data class Artifact(val path: String, val bytes: Long, val sha: String, val url: String)
    private fun hf(path: String, bytes: Long, sha: String, remote: String, name: String = path.substringAfterLast('/')) =
        Artifact(path, bytes, sha, "https://huggingface.co/$remote/$name")

    private const val PARAKEET = "joaorura/parakeet-tdt-0.6b-v3-ptBR-sherpa-onnx-int8/resolve/bf31b612b9ea9602c21b9faf0dec038ff2c9a3fc"
    private const val OPTIMA = "OptimaMT/pt-en/resolve/55776b59c5937d14d506c8285cb1fea980b3182a"
    private val vad = hf("ggml-silero-v6.2.0.bin", 885_098,
        "2aa269b785eeb53a82983a20501ddf7c1d9c48e33ab63a41391ac6c9f7fb6987",
        "ggml-org/whisper-vad/resolve/9ffd54a1e1ee413ddf265af9913beaf518d1639b")
    private val base = hf("ggml-base-q5_1.bin", 59_707_625,
        "422f1ae452ade6f30a004d7e5c6a43195e4433bc370bf23fac9cc591f01a8898", "ggerganov/whisper.cpp/resolve/5359861")
    private val portuguese = listOf(vad,
        hf("parakeet/encoder.int8.onnx", 652_282_302, "260aff7bf778b016b42385e186d88a57224bd6958001993dbb6070a9a75b6690", PARAKEET),
        hf("parakeet/decoder.int8.onnx", 11_845_274, "6b77e877b1dc29ebead07c0f461a7385d1ac5f8eff5be6422fdddb390d4a9967", PARAKEET),
        hf("parakeet/joiner.int8.onnx", 6_355_277, "eb365a33945103cb787aa849b344cbf2abc093b43211e3b969ff97be3fdfc0e4", PARAKEET),
        hf("parakeet/tokens.txt", 93_939, "d58544679ea4bc6ac563d1f545eb7d474bd6cfa467f0a6e2c1dc1c7d37e3c35d", PARAKEET),
        hf("optima/encoder_model_quantized.onnx", 52_899_741,
            "13750ba31ee80c88f6bbb28aa03320674c50394efb95f791d5c4f5c8894232bf", OPTIMA, "onnx/encoder_model_quantized.onnx"),
        hf("optima/decoder_model_merged_quantized.onnx", 60_212_471,
            "f056609eacc1bc75f907ec1c4ab43f93783ce30ef5641b6641dbb8cf321ddb01", OPTIMA, "onnx/decoder_model_merged_quantized.onnx"),
        hf("optima/source.spm", 800_087, "baeab21ec00d0b490382b82499ef0348235c5a8e75de28aec8290adf62b007c4", OPTIMA),
        hf("optima/target.spm", 779_494, "121d4e0a20cda2052945d790d335f421f7bea7fa6b0ff7fbc9112eed5f12036f", OPTIMA),
        hf("optima/vocab.json", 1_590_308, "32c8eeec099b448425a7da4e09ec10acbe424a733780c9bcec2062846f03e706", OPTIMA),
    )
    private val multilingual = listOf(vad, base)
    private val worker = Executors.newSingleThreadExecutor()

    data class State(val status: String, val size: Long, val progress: Long = 0, val message: String? = null)
    // Main-thread state. The worker serializes all access to shared files, including the VAD model.
    private val states = mutableMapOf<Boolean, State>()
    private fun pack(pt: Boolean) = if (pt) portuguese else multilingual
    fun state(language: String): State = states[language == "pt"] ?: State("unchecked", pack(language == "pt").sumOf { it.bytes })
    fun directory(context: Context) = File(context.noBackupFilesDir, "models")
    fun engineFile(context: Context) = File(directory(context), base.path)
    fun vadFile(context: Context) = File(directory(context), vad.path)

    fun check(context: Context, language: String) {
        if (state(language).status != "unchecked") return
        val pt = language == "pt"
        val sizes = state(language).size
        val dir = directory(context)
        publish(pt, State("checking", sizes))
        worker.execute {
            val available = try {
                pack(pt).filter { matches(File(dir, it.path), it) }.sumOf { it.bytes }
            } catch (error: IOException) {
                Log.w("SubFlowModels", "Model check interrupted", error)
                0L
            }
            SubFlowState.main.post { publish(pt, State(if (available == sizes) "ready" else "missing", sizes, available)) }
        }
    }

    fun download(context: Context, language: String) {
        if (state(language).status !in setOf("missing", "failed")) return
        val pt = language == "pt"
        val current = state(language)
        val dir = directory(context)
        publish(pt, current.copy(status = "downloading", message = null))
        worker.execute {
            try {
                if (!dir.isDirectory && !dir.mkdirs()) throw IOException("Model storage is unavailable.")
                val missing = pack(pt).filter { !matches(File(dir, it.path), it) }
                val needed = missing.sumOf { artifact ->
                    artifact.bytes - File(dir, artifact.path + ".part").length().takeIf { it in 1 until artifact.bytes }.orZero()
                }
                if (needed > 0 && dir.usableSpace < needed + 32 * 1024 * 1024) {
                    throw IOException("Free at least ${(needed + 33_554_432 + 999_999) / 1_000_000} MB of storage and try again.")
                }
                var completed = current.size - missing.sumOf { it.bytes }
                for (artifact in missing) {
                    val before = completed
                    install(dir, artifact) { downloaded ->
                        val progress = before + downloaded
                        SubFlowState.main.post { publish(pt, current.copy(status = "downloading", progress = progress, message = null)) }
                    }
                    completed += artifact.bytes
                }
                SubFlowState.main.post { publish(pt, State("ready", current.size, current.size)) }
            } catch (error: IOException) {
                Log.w("SubFlowModels", "Model provisioning failed: ${error.javaClass.simpleName}")
                SubFlowState.main.post {
                    val details = error.message?.takeIf { it.startsWith("Free at least") }
                    publish(pt, State("failed", current.size, message = details
                        ?: "Model download was interrupted or could not be verified. Retry to continue."))
                }
            }
        }
    }

    private fun Long?.orZero() = this ?: 0L

    private fun publish(pt: Boolean, state: State) {
        states[pt] = state
        SubFlowState.publish()
    }

    private fun matches(file: File, artifact: Artifact): Boolean {
        if (!file.isFile || file.length() != artifact.bytes) return false
        val digest = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(128 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count < 0) break
                digest.update(buffer, 0, count)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it.toInt() and 255) } == artifact.sha
    }

    private fun install(dir: File, artifact: Artifact, progress: (Long) -> Unit) {
        val target = File(dir, artifact.path)
        val part = File(dir, artifact.path + ".part")
        val parent = checkNotNull(part.parentFile)
        if (!parent.isDirectory && !parent.mkdirs()) throw IOException("Model storage is unavailable.")
        if (part.length() > artifact.bytes && !part.delete()) throw IOException("Could not replace invalid download.")
        val offset = part.length()
        if (offset < artifact.bytes) {
            val connection = connect(URL(artifact.url), offset)
            try {
                val resuming = connection.responseCode == HttpURLConnection.HTTP_PARTIAL
                if (resuming && connection.getHeaderField("Content-Range") !=
                    "bytes $offset-${artifact.bytes - 1}/${artifact.bytes}") {
                    throw IOException("Unexpected model response range")
                }
                var received = if (resuming) offset else 0L
                if (BuildConfig.DEBUG && offset > 0) {
                    Log.i("SubFlowModels", "resume artifact=${artifact.path} requested=$offset actual=$received")
                }
                var reported = received
                progress(received)
                connection.inputStream.buffered().use { input ->
                    FileOutputStream(part, resuming).use { output ->
                        val buffer = ByteArray(128 * 1024)
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            received += count
                            if (received > artifact.bytes) throw IOException("Unexpected model length")
                            output.write(buffer, 0, count)
                            if (received - reported >= 1024 * 1024) {
                                reported = received
                                progress(received)
                            }
                        }
                        output.fd.sync()
                    }
                }
                if (received != artifact.bytes) throw IOException("Model response ended early")
            } finally {
                connection.disconnect()
            }
        }
        if (!matches(part, artifact)) {
            part.delete()
            throw IOException("Model checksum failed")
        }
        Files.move(part.toPath(), target.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
        progress(artifact.bytes)
    }

    private fun connect(initial: URL, offset: Long): HttpURLConnection {
        var url = initial
        repeat(6) {
            if (url.protocol != "https") throw IOException("Model redirect requires HTTPS")
            val connection = url.openConnection() as HttpURLConnection
            connection.connectTimeout = 20_000
            connection.readTimeout = 35_000
            connection.instanceFollowRedirects = false
            connection.setRequestProperty("Accept-Encoding", "identity")
            if (offset > 0) connection.setRequestProperty("Range", "bytes=$offset-")
            var connected = false
            try {
                val response = connection.responseCode
                if (response == HttpURLConnection.HTTP_OK || response == HttpURLConnection.HTTP_PARTIAL) {
                    connected = true
                    return connection
                }
                if (response !in setOf(301, 302, 303, 307, 308)) throw IOException("Model request returned $response")
                url = URL(url, connection.getHeaderField("Location") ?: throw IOException("Missing redirect"))
            } finally {
                if (!connected) connection.disconnect()
            }
        }
        throw IOException("Too many model redirects")
    }
}
