package dev.subflow.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.AudioTimestamp
import android.media.projection.MediaProjection
import android.os.Process
import android.os.SystemClock
import android.util.Log
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

internal class TranslationSession(
    private val context: Context,
    private val projection: MediaProjection,
    private val uid: Int?,
    private val language: String,
    private val fixtureMetrics: Boolean,
    private val fixtureTrace: Boolean,
    private val onListening: () -> Unit,
    private val onQuiet: (Boolean) -> Unit,
    private val onCue: (String, Long, SpeechWindow) -> Unit,
    private val onEnded: (String?) -> Unit,
) {
    private val stopped = AtomicBoolean()
    private val engineLock = Any()
    private val recorderLock = Any()
    private val queue = SpeechQueue()
    private val stats = LongArray(10)
    private var eng: OfflineEngine? = null
    private var input: AudioRecord? = null
    private var captureFailure: String? = null
    @Volatile private var captureThread: Thread? = null

    fun start() = Thread(::run, "SubFlowInference").start()

    fun cancel() {
        if (!stopped.compareAndSet(false, true)) return
        val abandoned = queue.close()
        synchronized(stats) {
            stats[8] += abandoned.first.toLong()
            stats[9] += abandoned.second
        }
        synchronized(engineLock) { eng?.cancel() }
        synchronized(recorderLock) {
            runCatching { input?.stop() }
        }
    }

    private fun run() {
        var failure: String? = null
        var vad = 0L
        var engine: OfflineEngine? = null
        val start = SystemClock.elapsedRealtime()
        try {
            if (stopped.get()) return
            val decoder = OfflineEngine.open(context, language)
            engine = decoder
            synchronized(engineLock) { eng = decoder }
            if (stopped.get()) return
            vad = NativeEngine.openVad(Models.vadFile(context).absolutePath)
            check(vad != 0L) { "Speech detection could not load its model." }
            if (stopped.get()) return
            val reader = newRecorder()
            synchronized(recorderLock) {
                if (stopped.get()) {
                    reader.release()
                    return
                }
                input = reader
                reader.startRecording()
                check(reader.recordingState == AudioRecord.RECORDSTATE_RECORDING) { "Android could not start playback capture." }
            }
            val speechDetector = vad
            captureThread = Thread({ capture(reader, speechDetector) }, "SubFlowAudio").also { it.start() }
            val engineName = if (language == "pt") "parakeet_optima" else "whisper"
            metric("ready monotonic_ms=${SystemClock.elapsedRealtime()} setup_ms=${SystemClock.elapsedRealtime() - start} uid=${uid ?: "all"} engine=$engineName")
            post(onListening)
            val stabilizer = SubtitleStabilizer()
            var decodingFailures = 0
            while (!stopped.get()) {
                val window = queue.take() ?: break
                if (stopped.get()) break
                val decodeStart = SystemClock.elapsedRealtime()
                val output = try {
                    decoder.decode(window.pcm, window.final)
                } catch (error: Exception) {
                    if (stopped.get()) break
                    Log.w(TAG, "Offline inference failed", error)
                    OfflineEngine.Output(null, 0)
                }
                val text = output.text
                val time = SystemClock.elapsedRealtime() - decodeStart
                if (stopped.get()) break
                if (text == null) {
                    synchronized(stats) { stats[5]++; stats[6] += window.speechMs }
                    val timedOut = output.timedOut
                    metric("decode_failed ms=$time speech_ms=${window.speechMs} timed_out=$timedOut")
                    decodingFailures = if (timedOut) 0 else decodingFailures + 1
                    check(decodingFailures < 3) { "The offline decoder failed repeatedly. Start translation to retry." }
                    continue
                }
                decodingFailures = 0
                val cue = stabilizer.next(window, text, SystemClock.elapsedRealtime())
                synchronized(stats) {
                    stats[4]++
                    if (cue.text != null) stats[7]++
                }
                metric("decode ms=$time audio_ms=${window.pcm.size * 1000L / SAMPLE_RATE} " +
                    "queue_ms=${(decodeStart - window.openedMs).coerceAtLeast(0)} speech_ms=${window.speechMs} " +
                    "utterance=${window.utterance} final=${window.final} overlap_removed=${cue.removedOverlap} " +
                    "loop_removed=${cue.removedLoop} emitted=${cue.text != null} " +
                    "asr_ms=${output.recognitionMs} mt_ms=${output.translationMs}")
                cue.text?.let { message -> post { onCue(message, cue.startMs ?: window.startMs, window) } }
            }
        } catch (e: Exception) {
            if (!stopped.get()) {
                Log.e(TAG, "Translation session failed", e)
                failure = e.message ?: "Translation was interrupted."
            }
        } catch (e: LinkageError) {
            Log.e(TAG, "Native translation engine was unavailable", e)
            failure = "The translation engine is unavailable on this device."
        } finally {
            cancel()
            captureThread?.join()
            synchronized(recorderLock) {
                input?.release()
                input = null
            }
            if (vad != 0L) NativeEngine.closeVad(vad)
            synchronized(engineLock) {
                eng = null
                runCatching { engine?.close() }.onFailure { Log.w(TAG, "Closing the offline engine failed", it) }
            }
            synchronized(stats) {
                Log.i(TAG, "summary duration_ms=${SystemClock.elapsedRealtime() - start} pcm_ms=${stats[0]} " +
                    "detected_speech_ms=${stats[1]} windows=${stats[2]} evicted=${stats[3]} decoded=${stats[4]} " +
                    "decode_failed=${stats[5]} lost_speech_ms=${stats[6]} cues=${stats[7]} " +
                    "cancelled_pending=${stats[8]} cancelled_speech_ms=${stats[9]}")
            }
            post { onEnded(failure ?: captureFailure) }
        }
    }

    @SuppressLint("MissingPermission") // The runtime permission is checked immediately before building the recorder.
    private fun newRecorder(): AudioRecord {
        if (context.checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw SecurityException("Android audio permission was revoked.")
        }
        val capture = AudioPlaybackCaptureConfiguration.Builder(projection)
            .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
            .addMatchingUsage(AudioAttributes.USAGE_GAME)
            .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
            .apply { uid?.let(::addMatchingUid) }
            .build()
        val format = AudioFormat.Builder().setSampleRate(SAMPLE_RATE).setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).build()
        val minimum = AudioRecord.getMinBufferSize(SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        check(minimum > 0) { "Android rejected the playback audio format." }
        val recorder = AudioRecord.Builder().setAudioFormat(format)
            .setBufferSizeInBytes(maxOf(minimum, SAMPLE_RATE * 2))
            .setAudioPlaybackCaptureConfig(capture).build()
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            recorder.release()
            error("Android could not initialize playback capture.")
        }
        return recorder
    }

    private fun capture(reader: AudioRecord, vad: Long) {
        val pcm = ShortArray(4 * VAD_FRAME_SAMPLES)
        val probs = FloatArray(4)
        val timestamp = AudioTimestamp()
        var samples = 0L
        var anchor: Long? = null
        var lastSignal = SystemClock.elapsedRealtime()
        var quiet = false
        var peakQueued = 0L
        var quietVadBlocks = 0
        var resetVad = false
        var diagnosticPeak = 0
        var diagnosticProbability = 0f
        var trace = if (fixtureTrace) FixtureAudioTrace.open(context) else null
        val windower = SpeechWindower(longerPhrases = language == "pt") { window ->
            val inputEnd = window.startMs + window.pcm.size * 1000L / SAMPLE_RATE
            metric("input_window start_ms=${window.startMs} end_ms=$inputEnd onset_ms=${window.firstSpeechMs} " +
                "endpoint_ms=${window.lastSpeechMs} utterance=${window.utterance} overlap_ms=${window.overlapMs}")
            val offer = queue.offer(window)
            peakQueued = maxOf(peakQueued, offer.bufferedMs)
            synchronized(stats) {
                stats[1] += window.speechMs
                stats[2]++
                stats[3] += offer.evicted.toLong()
                stats[6] += offer.evictedSpeechMs
            }
            metric("offer queued_ms=${offer.bufferedMs} peak_queue_ms=$peakQueued evicted=${offer.evicted} lost_speech_ms=${offer.evictedSpeechMs}")
        }
        try {
            Process.setThreadPriority(Process.THREAD_PRIORITY_AUDIO)
            while (!stopped.get()) {
                var count = 0
                while (count < pcm.size && !stopped.get()) {
                    val read = reader.read(pcm, count, pcm.size - count, AudioRecord.READ_BLOCKING)
                    if (stopped.get()) break
                    check(read > 0) { "Android playback capture was interrupted ($read)." }
                    count += read
                }
                if (count < pcm.size) break
                val now = SystemClock.elapsedRealtime()
                if (anchor == null) {
                    anchor = if (reader.getTimestamp(timestamp, AudioTimestamp.TIMEBASE_BOOTTIME) == AudioRecord.SUCCESS) {
                        timestamp.nanoTime / 1_000_000 - timestamp.framePosition * 1000 / SAMPLE_RATE
                    } else now - pcm.size * 1000L / SAMPLE_RATE
                    metric("capture_anchor monotonic_ms=$anchor")
                }
                val signal = pcm.any { it > 80 || it < -80 }
                if (signal) lastSignal = now
                val newQuiet = now - lastSignal > 2500
                if (newQuiet != quiet) {
                    quiet = newQuiet
                    metric("audio_signal=${!newQuiet} monotonic_ms=$now")
                    post { onQuiet(newQuiet) }
                }
                // Silero carries recurrent state across adjacent speech, then starts fresh after a pause.
                if (!signal && quietVadBlocks >= 4) {
                    probs.fill(0f)
                    resetVad = true
                } else {
                    check(NativeEngine.vad(vad, pcm, probs, resetVad)) { "Speech detection was interrupted." }
                    resetVad = false
                }
                if (signal && probs.any { it >= 0.32f }) {
                    quietVadBlocks = 0
                } else if (quietVadBlocks < 4 && ++quietVadBlocks == 4) {
                    resetVad = true
                }
                if (fixtureMetrics) {
                    for (sample in pcm) diagnosticPeak = maxOf(diagnosticPeak, kotlin.math.abs(sample.toInt()))
                    diagnosticProbability = maxOf(diagnosticProbability, probs.max())
                    if ((samples / pcm.size + 1) % 16 == 0L) {
                        metric("detector monotonic_ms=$now peak=$diagnosticPeak max_vad=$diagnosticProbability")
                        diagnosticPeak = 0
                        diagnosticProbability = 0f
                    }
                }
                try {
                    trace?.write(pcm, probs, signal)
                } catch (error: IOException) {
                    Log.w(TAG, "Fixture trace ended early", error)
                    runCatching { trace?.close() }
                    trace = null
                }
                probs.forEachIndexed { index, probability ->
                    windower.accept(pcm, index * VAD_FRAME_SAMPLES,
                        anchor + samples * 1000L / SAMPLE_RATE + index * FRAME_MS,
                        if (signal) probability else 0f)
                }
                samples += pcm.size
                synchronized(stats) { stats[0] = samples * 1000 / SAMPLE_RATE }
            }
        } catch (e: RuntimeException) {
            if (!stopped.get()) {
                Log.e(TAG, "Playback capture failed", e)
                captureFailure = e.message ?: "Playback capture was interrupted."
            }
            cancel()
        } finally {
            runCatching { trace?.close() }.onFailure { Log.w(TAG, "Fixture trace could not close", it) }
        }
    }

    private fun post(action: () -> Unit) { SubFlowState.main.post(action) }
    private fun metric(message: String) { if (fixtureMetrics) Log.i(TAG, message) }

    companion object { const val TAG = "SubFlowSession" }
}
