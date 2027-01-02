package com.openvm.ops

import android.content.Context

/**
 * Default executor wiring for the operation engine: software batches (card
 * kebab "Install / Remove software") and desktop batches (kebab "Desktop"
 * manager). Called once from [com.openvm.OpenVMApp.onCreate] after
 * [OperationEngine.init].
 */
object OperationExecutors {

    @Volatile
    private var installed = false

    fun installDefaults(context: Context) {
        if (installed) return
        synchronized(this) {
            if (installed) return
            val appContext = context.applicationContext
            OperationEngine.attachExecutor(SoftwareOpExecutor(appContext))
            OperationEngine.attachExecutor(DesktopOpExecutor(appContext))
            installed = true
        }
    }
}
