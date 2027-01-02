package com.openvm

import android.app.Application
import android.util.Log
import com.openvm.ops.OperationEngine
import com.openvm.ops.OperationExecutors
import com.openvm.ops.OperationServiceController

/**
 * Main Android Application class for OpenVM.
 *
 * Handles process initialization and hooks into system memory callbacks
 * ([onTrimMemory] and [onLowMemory]) to drop caches and protect guest Linux
 * sessions from OS OOM kills (Android 17 limiter / exit 137).
 */
class OpenVMApp : Application() {

    companion object {
        private const val TAG = "OpenVMApp"
    }

    override fun onCreate() {
        super.onCreate()
        Log.i(TAG, "Application created")
        SessionKeepAliveService.ensureChannel(this)
        // Background operation engine: large guest batches (software install /
        // remove, desktop install / remove) survive sheet dismissal and app
        // switches, and interrupted batches auto-resume after process death.
        OperationEngine.init(this)
        OperationExecutors.installDefaults(this)
        OperationEngine.resumeInterrupted()
        OperationServiceController.ensureChannel(this)
    }

    override fun onTrimMemory(level: Int) {
        super.onTrimMemory(level)
        Log.w(TAG, "onTrimMemory received: level=$level")
        MemoryTrimRegistry.onTrimMemory(level)
    }

    override fun onLowMemory() {
        super.onLowMemory()
        Log.w(TAG, "onLowMemory received")
        MemoryTrimRegistry.onLowMemory()
    }
}
