package dev.subflow.app

import android.content.Context
import android.os.Handler
import android.os.Looper

internal object SubFlowState {
    val main = Handler(Looper.getMainLooper())
    var listener: (() -> Unit)? = null
    var session = "idle"
        private set
    var sessionMessage: String? = null
        private set

    fun session(status: String, message: String? = null) {
        session = status
        sessionMessage = message
        publish()
    }

    fun publish() = listener?.invoke()
}

internal class SubFlowSettings(context: Context) {
    private val values = context.getSharedPreferences("subflow", Context.MODE_PRIVATE)
    var singleApp: Boolean
        get() = values.getBoolean("singleApp", false)
        set(value) { values.edit().putBoolean("singleApp", value).apply() }
    val playbackId: String? get() = values.getString("playbackId", null)
    val playbackLabel: String? get() = values.getString("playbackLabel", null)
    fun selectPlaybackApp(id: String, label: String) {
        values.edit().putString("playbackId", id).putString("playbackLabel", label).apply()
    }
    var language: String
        get() = values.getString("language", "pt")?.takeUnless { it == "ar" } ?: "pt"
        set(value) { values.edit().putString("language", value).apply() }
    var fontSize: Int
        get() = values.getInt("fontSize", 22).coerceIn(16, 36)
        set(value) { values.edit().putInt("fontSize", value.coerceIn(16, 36)).apply() }
    var opacity: Int
        get() = values.getInt("opacity", 78).coerceIn(25, 100)
        set(value) { values.edit().putInt("opacity", value.coerceIn(25, 100)).apply() }
    var subtitleCount: Int
        get() = values.getInt("subtitleCount", 3).coerceIn(1, 5)
        set(value) { values.edit().putInt("subtitleCount", value.coerceIn(1, 5)).apply() }
    var horizontal: Float
        get() = values.getFloat("horizontal", .5f).coerceIn(0f, 1f)
        set(value) { values.edit().putFloat("horizontal", value.coerceIn(0f, 1f)).apply() }
    var vertical: Float
        get() = values.getFloat("vertical", .82f).coerceIn(0f, 1f)
        set(value) { values.edit().putFloat("vertical", value.coerceIn(0f, 1f)).apply() }
}
