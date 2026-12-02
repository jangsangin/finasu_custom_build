package com.test.qsfree

import android.util.Log
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Test-only LSPosed module (API 102). Scope: com.android.systemui.
 * Enabled in LSPosed = feature on; disable the module and restart SystemUI to turn it off.
 */
class QsFreeModule : XposedModule() {
    private val installed = AtomicBoolean(false)

    override fun onPackageReady(param: XposedModuleInterface.PackageReadyParam) {
        if (param.packageName != SYSTEM_UI || !installed.compareAndSet(false, true)) return
        runCatching { QsFreeHooks(this).install(param.classLoader) }
            .onSuccess { log(Log.INFO, TAG, "Control Center hooks installed") }
            .onFailure { log(Log.ERROR, TAG, "Control Center hooks unavailable", it) }
        runCatching { UnifiedGrid(this, param.classLoader).install() }
            .onFailure { log(Log.ERROR, TAG, "Unified grid unavailable", it) }
    }

    companion object {
        const val TAG = "QsFreeTest"
        private const val SYSTEM_UI = "com.android.systemui"
    }
}
