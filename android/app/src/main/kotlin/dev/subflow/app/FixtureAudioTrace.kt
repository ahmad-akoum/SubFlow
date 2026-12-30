package dev.subflow.app

import android.content.Context
import android.util.Log
import java.io.BufferedOutputStream
import java.io.File
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Bounded diagnostics for the dedicated debug fixture player's UID. */
internal class FixtureAudioTrace(context: Context) : AutoCloseable {
    private val directory = File(context.cacheDir, "fixture-audio").also { it.mkdirs() }
    private val audio = BufferedOutputStream(File(directory, "audio.pcm").outputStream())
    private val probabilities = try {
        BufferedOutputStream(File(directory, "vad.f32").outputStream())
    } catch (error: IOException) {
        audio.close()
        throw error
    }
    private val pcm = ByteBuffer.allocate(4 * VAD_FRAME_SAMPLES * 2).order(ByteOrder.LITTLE_ENDIAN)
    private val vad = ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN)
    private var bytes = 0L

    fun write(samples: ShortArray, scores: FloatArray, signal: Boolean) {
        if (bytes >= 16_000_000) return
        pcm.rewind()
        for (sample in samples) pcm.putShort(sample)
        vad.rewind()
        for (score in scores) vad.putFloat(if (signal) score else 0f)
        audio.write(pcm.array())
        probabilities.write(vad.array())
        bytes += pcm.capacity()
    }

    override fun close() {
        try { audio.close() } finally { probabilities.close() }
    }

    companion object {
        fun open(context: Context): FixtureAudioTrace? = try {
            FixtureAudioTrace(context)
        } catch (error: IOException) {
            Log.w(TranslationSession.TAG, "Fixture trace unavailable", error)
            null
        }
    }
}
