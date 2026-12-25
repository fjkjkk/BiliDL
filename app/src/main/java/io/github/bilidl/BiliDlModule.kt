package io.github.bilidl

import android.app.Application
import android.content.Context
import android.util.Log
import io.github.bilidl.hook.DescButtonInjector
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.ModuleLoadedParam
import io.github.libxposed.api.XposedModuleInterface.PackageLoadedParam
import java.util.concurrent.atomic.AtomicBoolean

class BiliDlModule : XposedModule() {
    private var processName: String = ""
    private val attachHookInstalled = AtomicBoolean(false)
    private val hooksInstalled = AtomicBoolean(false)

    override fun onModuleLoaded(param: ModuleLoadedParam) {
        processName = param.getProcessName()
        log(Log.INFO, LOG_TAG, "Loaded in $processName on $frameworkName($frameworkVersionCode), api=$apiVersion")
    }

    override fun onPackageLoaded(param: PackageLoadedParam) {
        val pkg = param.getPackageName()
        if (pkg !in TARGET_PACKAGES) return
        if (processName != pkg) return

        if (attachHookInstalled.compareAndSet(false, true)) {
            runCatching {
                val attach = Application::class.java.getDeclaredMethod("attach", Context::class.java).apply {
                    isAccessible = true
                }
                hook(attach)
                    .setExceptionMode(XposedInterface.ExceptionMode.PASSTHROUGH)
                    .intercept { chain ->
                        chain.proceed()
                        installHooksOnce(pkg)
                    }
            }.onFailure {
                log(Log.WARN, LOG_TAG, "Failed to hook Application.attach", it)
            }
        }

        // Also try immediately if Application is already attached
        if (resolveCurrentApplication() != null) {
            installHooksOnce(pkg)
        }
    }

    private fun installHooksOnce(pkg: String) {
        if (!hooksInstalled.compareAndSet(false, true)) return
        log(Log.INFO, LOG_TAG, "Installing BiliDL hooks for $pkg ($processName)")
        DescButtonInjector.install(this) { msg, err ->
            if (err == null) {
                log(Log.INFO, LOG_TAG, msg)
            } else {
                log(Log.WARN, LOG_TAG, msg, err)
            }
        }
    }

    private fun resolveCurrentApplication(): Application? = runCatching {
        Class.forName("android.app.ActivityThread")
            .getDeclaredMethod("currentApplication")
            .apply { isAccessible = true }
            .invoke(null) as? Application
    }.getOrNull()

    private companion object {
        private const val LOG_TAG = "BiliDL"
        private val TARGET_PACKAGES = setOf(
            "tv.danmaku.bili",
            "com.bilibili.app.blue",
            "com.bilibili.app.in",
        )
    }
}
