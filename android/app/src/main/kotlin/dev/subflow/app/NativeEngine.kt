package dev.subflow.app

internal object NativeEngine {
    init { System.loadLibrary("subflow") }

    external fun languages(): Array<String>
    external fun open(path: String): Long
    external fun translate(handle: Long, pcm: ShortArray, language: String, finalWindow: Boolean): String?
    external fun timedOut(handle: Long): Boolean
    external fun cancel(handle: Long)
    external fun close(handle: Long)
    external fun openVad(path: String): Long
    external fun vad(handle: Long, pcm: ShortArray, probabilities: FloatArray, resetState: Boolean): Boolean
    external fun closeVad(handle: Long)
}
