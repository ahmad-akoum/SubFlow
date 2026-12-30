package dev.subflow.app

import android.app.Activity
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.content.res.Configuration
import android.media.projection.MediaProjection
import android.media.projection.MediaProjectionManager
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.provider.Settings
import android.util.Log

class TranslationService : Service() {
    private var projection: MediaProjection? = null
    private var session: TranslationSession? = null
    private var overlay: SubtitleOverlay? = null
    private var stopMessage: String? = null
    private var fixtureMetrics = false
    private var stopping = false
    private val callback = object : MediaProjection.Callback() {
        override fun onStop() {
            Log.i(TranslationSession.TAG, "projection_revoked")
            stop("Android ended capture. Start a new session when you are ready.")
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == STOP) {
            stop()
            return START_NOT_STICKY
        }
        if (session != null || stopping) return START_NOT_STICKY
        val consent = if (Build.VERSION.SDK_INT >= 33) {
            intent?.getParcelableExtra(CONSENT, Intent::class.java)
        } else {
            @Suppress("DEPRECATION")
            intent?.getParcelableExtra(CONSENT)
        }
        if (consent == null) {
            finish("Start translation again to authorize playback capture.")
            return START_NOT_STICKY
        }
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION)
            active = this
            if (!Settings.canDrawOverlays(this)) {
                stop("Allow SubFlow to display subtitles over other apps.")
                return START_NOT_STICKY
            }
            val token = getSystemService(MediaProjectionManager::class.java)
                .getMediaProjection(Activity.RESULT_OK, consent)
                ?: error("Android did not authorize playback capture.")
            projection = token
            token.registerCallback(callback, SubFlowState.main)
            val preferences = SubFlowSettings(this)
            overlay = SubtitleOverlay(this, preferences)
            fixtureMetrics = BuildConfig.DEBUG && intent?.getBooleanExtra(FIXTURE_METRICS, false) == true
            val trace = fixtureMetrics && intent?.getBooleanExtra(FIXTURE_TRACE, false) == true
            val uid = if (fixtureMetrics) {
                packageManager.getApplicationInfo("dev.subflow.probe.source", 0).uid
            } else intent?.getIntExtra(CAPTURE_UID, -1)?.takeIf { it >= 0 }
            val language = preferences.language
            session = TranslationSession(applicationContext, token, uid, language, fixtureMetrics, trace,
                onListening = {
                    if (!stopping) SubFlowState.session("listening")
                },
                onQuiet = { quiet ->
                    if (!stopping) SubFlowState.session(if (quiet) "waiting" else "listening")
                },
                onCue = ::show,
                onEnded = { failure ->
                    session = null
                    finish(stopMessage ?: failure)
                },
            ).also { it.start() }
        } catch (e: RuntimeException) {
            Log.e(TranslationSession.TAG, "Projection start failed", e)
            stop("Android could not start playback capture. Try starting a new session.")
        } catch (_: android.content.pm.PackageManager.NameNotFoundException) {
            stop("Install the debug fixture player before starting audio diagnostics.")
        }
        return START_NOT_STICKY
    }

    private fun show(text: String, startMs: Long, window: SpeechWindow) {
        if (stopping) return
        try {
            overlay?.show(startMs, text) {
                if (fixtureMetrics && !stopping) {
                    val now = SystemClock.elapsedRealtime()
                    Log.i(TranslationSession.TAG,
                        "cue monotonic_ms=$now onset_to_frame_ms=${(now - window.firstSpeechMs).coerceAtLeast(0)} " +
                            "endpoint_to_frame_ms=${(now - window.lastSpeechMs).coerceAtLeast(0)} " +
                            "utterance=${window.utterance} final=${window.final} text=$text")
                }
            }
        } catch (e: RuntimeException) {
            Log.w(TranslationSession.TAG, "Overlay unavailable", e)
            stop("Android closed the subtitle overlay. Check SubFlow’s display permission.")
        }
    }

    internal fun stop(message: String? = null) {
        if (stopping) return
        stopping = true
        stopMessage = message
        SubFlowState.session("stopping", message)
        releaseProjectionAndOverlay()
        session?.cancel() ?: finish(message)
    }

    private fun finish(message: String?) {
        stopping = true
        releaseProjectionAndOverlay()
        if (active === this) active = null
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
        SubFlowState.session("idle", message)
    }

    private fun releaseProjectionAndOverlay() {
        overlay?.let { runCatching { it.close() } }
        overlay = null
        projection?.let { token ->
            runCatching { token.unregisterCallback(callback) }
            runCatching { token.stop() }
        }
        projection = null
    }

    override fun onDestroy() {
        if (!stopping) {
            stop("Android stopped the translation service.")
        }
        super.onDestroy()
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        refreshOverlay()
    }

    internal fun refreshOverlay() {
        try {
            overlay?.refresh()
        } catch (e: RuntimeException) {
            stop("Android closed the subtitle overlay. Check SubFlow’s display permission.")
        }
    }

    private fun notification(): Notification {
        val notifications = getSystemService(NotificationManager::class.java)
        notifications.createNotificationChannel(
            NotificationChannel(CHANNEL, "Live translation", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 1, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 2, Intent(this, TranslationService::class.java).setAction(STOP),
            PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_subflow)
            .setContentTitle("SubFlow")
            .setContentText("Translating playback audio")
            .setContentIntent(open)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .addAction(Notification.Action.Builder(null, "Stop translation", stop).build())
            .build()
    }

    companion object {
        internal const val CONSENT = "projection-consent"
        internal const val CAPTURE_UID = "capture-uid"
        internal const val FIXTURE_METRICS = "fixture_metrics"
        internal const val FIXTURE_TRACE = "fixture_audio_trace"
        private const val CHANNEL = "subflow-translation"
        private const val STOP = "dev.subflow.app.STOP"
        private const val NOTIFICATION = 101
        internal var active: TranslationService? = null
            private set
    }
}
