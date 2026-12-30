package dev.subflow.app

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.media.projection.MediaProjectionConfig
import android.media.projection.MediaProjectionManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import android.util.Log
import io.flutter.embedding.android.FlutterActivity
import io.flutter.embedding.engine.FlutterEngine
import io.flutter.plugin.common.EventChannel
import io.flutter.plugin.common.MethodCall
import io.flutter.plugin.common.MethodChannel
import java.util.Locale

class MainActivity : FlutterActivity() {
    private val settings by lazy { SubFlowSettings(this) }
    private var sink: EventChannel.EventSink? = null
    private var requested = false
    private var requestedUid = -1
    private val changeListener: () -> Unit = { sink?.success(snapshot()) }
    private val sourceLanguages by lazy {
        NativeEngine.languages().filterNot { it == "ar" }.associateWith {
            Locale.forLanguageTag(it).getDisplayLanguage(Locale.ENGLISH).replaceFirstChar(Char::uppercase)
        } + mapOf("pt" to "Portuguese (Brazil)", "pt-PT" to "Portuguese (Portugal)")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        requested = savedInstanceState?.getBoolean("requested") ?: false
        requestedUid = savedInstanceState?.getInt("uid", -1) ?: -1
        if (requested && SubFlowState.session == "idle") SubFlowState.session("authorizing")
        super.onCreate(savedInstanceState)
        Models.check(this, settings.language)
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putBoolean("requested", requested)
        outState.putInt("uid", requestedUid)
        super.onSaveInstanceState(outState)
    }

    override fun configureFlutterEngine(flutterEngine: FlutterEngine) {
        super.configureFlutterEngine(flutterEngine)
        val messenger = flutterEngine.dartExecutor.binaryMessenger
        MethodChannel(messenger, "dev.subflow/control").setMethodCallHandler(::handle)
        EventChannel(messenger, "dev.subflow/status").setStreamHandler(object : EventChannel.StreamHandler {
            override fun onListen(arguments: Any?, events: EventChannel.EventSink) {
                sink = events
                SubFlowState.listener = changeListener
                events.success(snapshot())
            }
            override fun onCancel(arguments: Any?) {
                sink = null
                if (SubFlowState.listener === changeListener) SubFlowState.listener = null
            }
        })
    }

    private fun handle(call: MethodCall, result: MethodChannel.Result) {
        try {
            when (call.method) {
                "snapshot" -> return result.success(snapshot())
                "languages" -> return result.success(mapOf("auto" to "Detect automatically") + sourceLanguages)
                "apps" -> return result.success(playbackApps())
                "download" -> Models.download(this, settings.language)
                "start" -> startCapture(call.argument<String>("app"))
                "stop" -> TranslationService.active?.stop()
                "overlayPermission" -> requestOverlay()
                "notifications" -> requestNotifications()
                "settings" -> {
                    if (SubFlowState.session == "idle") {
                        call.argument<Boolean>("single")?.let { settings.singleApp = it }
                        call.argument<String>("playbackId")?.let { id ->
                            val label = call.argument<String>("playbackLabel") ?: id
                            settings.selectPlaybackApp(id, label)
                        }
                    }
                    call.argument<String>("language")?.takeIf {
                        SubFlowState.session == "idle" && (it == "auto" || it in sourceLanguages)
                    }?.let {
                        settings.language = it
                        Models.check(this, it)
                    }
                    call.argument<Int>("font")?.let { settings.fontSize = it }
                    call.argument<Int>("opacity")?.let { settings.opacity = it }
                    call.argument<Int>("subtitleCount")?.let { settings.subtitleCount = it }
                    if (call.argument<Boolean>("resetPosition") == true) {
                        settings.horizontal = .5f
                        settings.vertical = .82f
                    }
                    TranslationService.active?.refreshOverlay()
                    SubFlowState.publish()
                }
                else -> return result.notImplemented()
            }
            result.success(null)
        } catch (e: RuntimeException) {
            Log.w(TranslationSession.TAG, "Control request failed: ${e.javaClass.simpleName}")
            result.error("control", e.message ?: "Android could not complete that action.", null)
        } catch (e: LinkageError) {
            result.error("engine", "The translation engine is unavailable on this device.", null)
        }
    }

    private fun snapshot(): Map<String, Any?> {
        val model = Models.state(settings.language)
        return mapOf(
        "session" to SubFlowState.session,
        "sessionMessage" to SubFlowState.sessionMessage,
        "model" to model.status,
        "modelMessage" to model.message,
        "progress" to model.progress,
        "size" to model.size,
        "overlay" to Settings.canDrawOverlays(this),
        "notify" to (Build.VERSION.SDK_INT < 33 ||
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED),
        "singleApp" to (Build.VERSION.SDK_INT >= 34),
        "single" to settings.singleApp,
        "playbackId" to settings.playbackId,
        "playbackLabel" to settings.playbackLabel,
        "language" to settings.language,
        "font" to settings.fontSize,
        "opacity" to settings.opacity,
        "subtitleCount" to settings.subtitleCount,
        )
    }

    @Suppress("DEPRECATION")
    private fun playbackApps(): List<Map<String, String>> {
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return packageManager.queryIntentActivities(launcher, 0)
            .filter { it.activityInfo.packageName != packageName }
            .distinctBy { it.activityInfo.packageName }
            .map { mapOf("id" to it.activityInfo.packageName, "label" to it.loadLabel(packageManager).toString()) }
            .sortedBy { it["label"]?.lowercase(Locale.ROOT) }
    }

    private fun startCapture(app: String?) {
        if (requested || SubFlowState.session != "idle") return
        if (Models.state(settings.language).status != "ready") {
            SubFlowState.session("idle", "Download the translation model first.")
            return
        }
        if (!Settings.canDrawOverlays(this)) {
            SubFlowState.session("idle", "Allow SubFlow to display subtitles over other apps.")
            requestOverlay()
            return
        }
        requestedUid = if (app == null) -1 else {
            require(Build.VERSION.SDK_INT >= 34) { "Single-app selection requires Android 14 or later." }
            @Suppress("DEPRECATION")
            try {
                packageManager.getApplicationInfo(app, 0).uid
            } catch (_: PackageManager.NameNotFoundException) {
                SubFlowState.session("idle", "That playback app is no longer installed. Choose another app.")
                return
            }
        }
        requested = true
        SubFlowState.session("authorizing")
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            requestProjection()
        } else {
            requestPermissions(arrayOf(Manifest.permission.RECORD_AUDIO), AUDIO)
        }
    }

    private fun requestOverlay() {
        startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:$packageName")))
    }

    private fun requestNotifications() {
        if (Build.VERSION.SDK_INT >= 33) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATIONS)
        }
    }

    @Suppress("DEPRECATION")
    private fun requestProjection() {
        try {
            val manager = getSystemService(MediaProjectionManager::class.java)
            val prompt = if (Build.VERSION.SDK_INT >= 34 && requestedUid < 0) {
                manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
            } else manager.createScreenCaptureIntent()
            startActivityForResult(prompt, PROJECTION)
        } catch (e: RuntimeException) {
            requested = false
            SubFlowState.session("idle", "Android could not open capture authorization.")
        }
    }

    override fun onRequestPermissionsResult(code: Int, permissions: Array<out String>, results: IntArray) {
        super.onRequestPermissionsResult(code, permissions, results)
        if (code == AUDIO && requested) {
            if (results.firstOrNull() == PackageManager.PERMISSION_GRANTED) requestProjection()
            else {
                requested = false
                SubFlowState.session("idle", "Android’s audio permission is required for playback capture.")
                Log.i(TranslationSession.TAG, "permission_denied")
            }
        } else if (code == NOTIFICATIONS) SubFlowState.publish()
    }

    @Suppress("DEPRECATION")
    override fun onActivityResult(code: Int, result: Int, data: Intent?) {
        super.onActivityResult(code, result, data)
        if (code != PROJECTION || !requested) return
        requested = false
        if (result != Activity.RESULT_OK || data == null) {
            SubFlowState.session("idle", "Capture authorization was cancelled.")
            Log.i(TranslationSession.TAG, "projection_denied")
            return
        }
        val start = Intent(this, TranslationService::class.java)
            .putExtra(TranslationService.CONSENT, data)
            .putExtra(TranslationService.CAPTURE_UID, requestedUid)
            .putExtra(TranslationService.FIXTURE_METRICS, BuildConfig.DEBUG &&
                intent.getBooleanExtra(TranslationService.FIXTURE_METRICS, false))
            .putExtra(TranslationService.FIXTURE_TRACE, BuildConfig.DEBUG &&
                intent.getBooleanExtra(TranslationService.FIXTURE_TRACE, false))
        SubFlowState.session("starting")
        try {
            startForegroundService(start)
        } catch (e: RuntimeException) {
            SubFlowState.session("idle", "Android could not start playback capture. Return to SubFlow and try again.")
        }
    }

    override fun onResume() {
        super.onResume()
        SubFlowState.publish()
    }

    companion object {
        private const val AUDIO = 11
        private const val NOTIFICATIONS = 12
        private const val PROJECTION = 13
    }
}
