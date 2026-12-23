package com.fuck5g.coloros.xposed

import android.app.Application
import android.content.Context
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.util.Properties

/**
 * Hooks ColorOS 16/17 SystemUI (com.android.systemui) to:
 * 1. Force native Oplus/AOSP 5G QS tiles (if present) to report isAvailable() == true.
 * 2. Prevent QSTileHost / OplusQSTileHost from filtering out our custom 5G TileService.
 * 3. Automatically inject our custom 5G TileService spec into the QS panel once.
 *
 * Crash Guard / Safe Mode:
 * - Tracks SystemUI rapid restarts (>= 4 times in 60s) and uncaught exceptions (>= 2 times in 90s).
 * - Automatically enters Safe Mode and disables all SystemUI hooks if repeated crashes are detected.
 */
object SystemUIHook {

    const val GUARD_FILE_NAME = "fuck5g_guard.properties"
    private const val CUSTOM_TILE_SPEC = "custom(com.fuck5g.coloros/.tile.FiveGTileService)"
    private const val PREF_NAME = "fuck5g_systemui_prefs"
    private const val KEY_INJECTED = "qs_tile_injected_v1"

    private const val STARTUP_WINDOW_MS = 60_000L
    private const val MAX_RAPID_STARTS = 4
    private const val CRASH_WINDOW_MS = 90_000L
    private const val MAX_UNCAUGHT_CRASHES = 2

    private val NATIVE_5G_TILE_CLASSES = listOf(
        "com.oplus.systemui.qs.tiles.FiveGTile",
        "com.oplus.systemui.qs.tiles.OplusFiveGTile",
        "com.oplus.systemui.qs.tiles.FiveGServiceTile",
        "com.oplusos.systemui.qs.tiles.FiveGTile",
        "com.android.systemui.qs.tiles.FiveGTile"
    )

    private val QS_HOST_CLASSES = listOf(
        "com.oplus.systemui.qs.OplusQSTileHost",
        "com.android.systemui.qs.QSTileHost"
    )

    @Volatile
    private var crashHandlerInstalled = false

    fun hook(lpparam: XC_LoadPackage.LoadPackageParam) {
        val guardFile = resolveGuardFile(lpparam)
        if (checkAndUpdateStartupGuard(guardFile)) {
            return
        }

        XposedBridge.log("${MainHook.TAG}: hooking com.android.systemui")
        installCrashHandler(guardFile)

        runCatching {
            hookNativeFiveGTiles(lpparam.classLoader)
            hookQSTileHost(lpparam.classLoader)
        }.onFailure {
            XposedBridge.log("${MainHook.TAG}: unexpected hook error, entering safe mode: ${it.message}")
            enterSafeMode(guardFile, "Hook 异常: ${it.javaClass.simpleName}: ${it.message}")
        }
    }

    private fun resolveGuardFile(lpparam: XC_LoadPackage.LoadPackageParam): File? {
        val dir = lpparam.appInfo?.deviceProtectedDataDir ?: lpparam.appInfo?.dataDir ?: return null
        return File(dir, GUARD_FILE_NAME)
    }

    /**
     * Returns true if Safe Mode is active (or just triggered), meaning SystemUI hooks must be skipped.
     */
    @Synchronized
    private fun checkAndUpdateStartupGuard(guardFile: File?): Boolean {
        if (guardFile == null) return false
        val props = loadProps(guardFile)

        if (props.getProperty("safe_mode", "false").toBoolean()) {
            val reason = props.getProperty("last_error", "未知原因")
            XposedBridge.log("${MainHook.TAG}: 安全模式已激活 ($reason)，已取消 SystemUI Hook")
            return true
        }

        val now = System.currentTimeMillis()
        val recentStarts = props.getProperty("boot_timestamps", "")
            .split(",")
            .mapNotNull { it.trim().toLongOrNull() }
            .filter { now - it in 0..STARTUP_WINDOW_MS }
            .toMutableList()
        recentStarts.add(now)

        if (recentStarts.size >= MAX_RAPID_STARTS) {
            val reason = "SystemUI 在 60 秒内连续重启 ${recentStarts.size} 次"
            props.setProperty("safe_mode", "true")
            props.setProperty("last_error", reason)
            props.setProperty("safe_mode_time", now.toString())
            props.setProperty("boot_timestamps", recentStarts.joinToString(","))
            saveProps(guardFile, props)
            XposedBridge.log("${MainHook.TAG}: 触发安全模式 ($reason)，已取消 SystemUI Hook")
            return true
        }

        props.setProperty("boot_timestamps", recentStarts.joinToString(","))
        saveProps(guardFile, props)
        return false
    }

    private fun installCrashHandler(guardFile: File?) {
        if (guardFile == null || crashHandlerInstalled) return
        runCatching {
            XposedHelpers.findAndHookMethod(
                Application::class.java,
                "onCreate",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val app = param.thisObject as? Context ?: return
                        if (app.packageName != "com.android.systemui" || crashHandlerInstalled) return
                        crashHandlerInstalled = true
                        val previousHandler = Thread.getDefaultUncaughtExceptionHandler()
                        Thread.setDefaultUncaughtExceptionHandler { thread, throwable ->
                            recordUncaughtCrash(guardFile, throwable)
                            previousHandler?.uncaughtException(thread, throwable)
                        }
                    }
                }
            )
        }.onFailure {
            XposedBridge.log("${MainHook.TAG}: failed to install crash handler: ${it.message}")
        }
    }

    @Synchronized
    private fun recordUncaughtCrash(guardFile: File, throwable: Throwable) {
        val props = loadProps(guardFile)
        val now = System.currentTimeMillis()
        val lastCrashTime = props.getProperty("last_crash_time", "0").toLongOrNull() ?: 0L
        val prevCount = props.getProperty("crash_count", "0").toIntOrNull() ?: 0
        val newCount = if (now - lastCrashTime in 0..CRASH_WINDOW_MS) prevCount + 1 else 1
        val summary = "${throwable.javaClass.simpleName}: ${throwable.message ?: "no message"}"

        props.setProperty("crash_count", newCount.toString())
        props.setProperty("last_crash_time", now.toString())
        props.setProperty("last_error", summary)

        if (newCount >= MAX_UNCAUGHT_CRASHES) {
            props.setProperty("safe_mode", "true")
            props.setProperty("safe_mode_time", now.toString())
            XposedBridge.log("${MainHook.TAG}: SystemUI 连续闪退 $newCount 次 ($summary)，进入安全模式")
        }
        saveProps(guardFile, props)
    }

    @Synchronized
    private fun enterSafeMode(guardFile: File?, reason: String) {
        if (guardFile == null) return
        val props = loadProps(guardFile)
        props.setProperty("safe_mode", "true")
        props.setProperty("last_error", reason)
        props.setProperty("safe_mode_time", System.currentTimeMillis().toString())
        saveProps(guardFile, props)
    }

    private fun loadProps(file: File): Properties {
        val props = Properties()
        if (!file.exists()) return props
        runCatching {
            FileInputStream(file).use { props.load(it) }
        }
        return props
    }

    private fun saveProps(file: File, props: Properties) {
        runCatching {
            file.parentFile?.mkdirs()
            FileOutputStream(file).use { props.store(it, "Fuck5G SystemUI Crash Guard") }
        }.onFailure {
            XposedBridge.log("${MainHook.TAG}: failed to save guard props: ${it.message}")
        }
    }

    private fun hookNativeFiveGTiles(classLoader: ClassLoader) {
        for (className in NATIVE_5G_TILE_CLASSES) {
            val clazz = XposedHelpers.findClassIfExists(className, classLoader) ?: continue
            XposedBridge.log("${MainHook.TAG}: found native 5G tile class $className")
            runCatching {
                XposedHelpers.findAndHookMethod(
                    clazz,
                    "isAvailable",
                    XC_MethodReplacement.returnConstant(true)
                )
            }.onFailure {
                XposedBridge.log("${MainHook.TAG}: failed to hook $className.isAvailable: ${it.message}")
            }
        }
    }

    private fun hookQSTileHost(classLoader: ClassLoader) {
        var hookedAny = false
        for (hostClassName in QS_HOST_CLASSES) {
            val clazz = XposedHelpers.findClassIfExists(hostClassName, classLoader) ?: continue
            hookedAny = true
            XposedBridge.log("${MainHook.TAG}: hooking QS host $hostClassName")

            runCatching {
                hookMethodsByName(
                    clazz,
                    "loadTileSpecs",
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            @Suppress("UNCHECKED_CAST")
                            val specs = param.result as? MutableList<String> ?: return
                            val context = param.args.firstOrNull { it is Context } as? Context
                            if (!specs.contains(CUSTOM_TILE_SPEC) && shouldAutoInject(context)) {
                                specs.add(0, CUSTOM_TILE_SPEC)
                                markInjected(context)
                                XposedBridge.log("${MainHook.TAG}: injected $CUSTOM_TILE_SPEC into QS tile specs")
                            }
                        }
                    }
                )
            }.onFailure {
                XposedBridge.log("${MainHook.TAG}: hook loadTileSpecs on $hostClassName failed: ${it.message}")
            }

            runCatching {
                hookMethodsByName(
                    clazz,
                    "onTuningChanged",
                    object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (param.args.size >= 2 && param.args[0] == "sysui_qs_tiles") {
                                val rawValue = param.args[1] as? String ?: return
                                val context = runCatching {
                                    XposedHelpers.getObjectField(param.thisObject, "mContext") as? Context
                                }.getOrNull()
                                if (!rawValue.contains(CUSTOM_TILE_SPEC) && shouldAutoInject(context)) {
                                    param.args[1] = if (rawValue.isBlank()) {
                                        CUSTOM_TILE_SPEC
                                    } else {
                                        "$CUSTOM_TILE_SPEC,$rawValue"
                                    }
                                    markInjected(context)
                                    XposedBridge.log("${MainHook.TAG}: injected $CUSTOM_TILE_SPEC into sysui_qs_tiles")
                                }
                            }
                        }
                    }
                )
            }.onFailure {
                XposedBridge.log("${MainHook.TAG}: hook onTuningChanged on $hostClassName failed: ${it.message}")
            }
        }

        if (!hookedAny) {
            XposedBridge.log("${MainHook.TAG}: no known QSTileHost class found in SystemUI")
        }
    }

    private fun hookMethodsByName(clazz: Class<*>, methodName: String, callback: XC_MethodHook) {
        for (method in clazz.declaredMethods) {
            if (method.name == methodName) {
                XposedBridge.hookMethod(method, callback)
            }
        }
    }

    private fun shouldAutoInject(context: Context?): Boolean {
        if (context == null) return false
        return runCatching {
            val prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
            !prefs.getBoolean(KEY_INJECTED, false)
        }.getOrDefault(false)
    }

    private fun markInjected(context: Context?) {
        if (context == null) return
        runCatching {
            context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
                .edit()
                .putBoolean(KEY_INJECTED, true)
                .apply()
        }
    }
}
