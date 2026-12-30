package dev.subflow.app

import android.app.Application
import android.content.Context
import android.system.Os

class SubFlowApplication : Application() {
    override fun attachBaseContext(base: Context) {
        // Disable ONNX Runtime telemetry before any of its native code loads.
        Os.setenv("ORT_DISABLE_TELEMETRY", "1", true)
        super.attachBaseContext(base)
    }
}
