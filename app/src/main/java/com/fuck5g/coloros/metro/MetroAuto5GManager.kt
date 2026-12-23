package com.fuck5g.coloros.metro

import android.app.Notification
import android.content.ComponentName
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.service.notification.StatusBarNotification
import com.fuck5g.coloros.core.FiveGController
import com.fuck5g.coloros.tile.FiveGTileService
import java.util.concurrent.Executors

/**
 * Manages automatic 5G toggling based on ColorOS 17 Fluid Cloud metro/subway notifications.
 *
 * - Enters metro (Fluid Cloud metro capsule posted) -> disables 5G if currently enabled,
 *   remembering that 5G was turned off by this automation.
 * - Exits metro (metro capsule removed) -> after a debounce delay, re-enables 5G only if
 *   this automation had turned it off.
 */
object MetroAuto5GManager {

    private const val PREFS_NAME = "fuck5g_metro_prefs"
    private const val KEY_ENABLED = "auto_metro_enabled"
    private const val KEY_IN_METRO = "in_metro"
    private const val KEY_DISABLED_BY_METRO = "disabled_by_metro"
    private const val KEY_LAST_EVENT = "last_metro_event"
    private const val EXIT_DEBOUNCE_MS = 20_000L

    private val TARGET_PACKAGES = setOf(
        "com.oplus.pantanal.ums",
        "com.coloros.sceneservice",
        "com.oplus.travelengine",
        "com.autonavi.minimap",
        "com.baidu.BaiduMap",
        "com.android.systemui"
    )

    private val METRO_KEYWORDS = listOf(
        "地铁", "号线", "下一站", "即将到站", "换乘", "出站口", "subway", "metro"
    )

    private val executor = Executors.newSingleThreadExecutor()
    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingExitRunnable: Runnable? = null

    fun isEnabled(context: Context): Boolean =
        prefs(context).getBoolean(KEY_ENABLED, false)

    fun setEnabled(context: Context, enabled: Boolean) {
        prefs(context).edit().putBoolean(KEY_ENABLED, enabled).apply()
        if (!enabled) {
            cancelPendingExit()
            prefs(context).edit()
                .putBoolean(KEY_IN_METRO, false)
                .putBoolean(KEY_DISABLED_BY_METRO, false)
                .apply()
        }
    }

    fun isInMetro(context: Context): Boolean =
        prefs(context).getBoolean(KEY_IN_METRO, false)

    fun getLastEvent(context: Context): String =
        prefs(context).getString(KEY_LAST_EVENT, "暂无记录") ?: "暂无记录"

    fun isNotificationListenerEnabled(context: Context): Boolean {
        val flat = Settings.Secure.getString(
            context.contentResolver,
            "enabled_notification_listeners"
        ) ?: return false
        val cn = ComponentName(context, FluidCloudListenerService::class.java).flattenToString()
        val shortCn = ComponentName(context, FluidCloudListenerService::class.java).flattenToShortString()
        return flat.split(":").any { it == cn || it == shortCn }
    }

    fun grantNotificationListenerViaRoot(context: Context): Boolean {
        val cn = ComponentName(context, FluidCloudListenerService::class.java).flattenToString()
        return FiveGController.execRootCommand("cmd notification allow_listener $cn")
    }

    fun matchesMetroFluidCloud(sbn: StatusBarNotification): Boolean {
        val pkg = sbn.packageName ?: return false
        val extras = sbn.notification?.extras ?: return false

        val hasFluidKey = extras.keySet().any { key ->
            val k = key.lowercase()
            k.contains("seedling") || k.contains("fluid") || k.contains("capsule") || k.contains("oplus")
        }

        if (pkg !in TARGET_PACKAGES && !hasFluidKey) {
            return false
        }

        val combinedText = buildString {
            append(sbn.notification.channelId ?: "")
            append(" ")
            append(extras.getCharSequence(Notification.EXTRA_TITLE) ?: "")
            append(" ")
            append(extras.getCharSequence(Notification.EXTRA_TEXT) ?: "")
            append(" ")
            append(extras.getCharSequence(Notification.EXTRA_SUB_TEXT) ?: "")
            append(" ")
            append(extras.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: "")
            for (key in extras.keySet()) {
                val v = extras.get(key)
                if (v is CharSequence || v is String) {
                    append(" ").append(v)
                }
            }
        }.lowercase()

        return METRO_KEYWORDS.any { combinedText.contains(it) }
    }

    fun onMetroNotificationPosted(context: Context, sourcePkg: String, summary: String) {
        if (!isEnabled(context)) return
        cancelPendingExit()
        prefs(context).edit().putString(KEY_LAST_EVENT, "进站识别 [$sourcePkg]: $summary").apply()

        if (isInMetro(context)) return
        prefs(context).edit().putBoolean(KEY_IN_METRO, true).apply()

        executor.execute {
            val state = FiveGController.query5GState(context.applicationContext)
            if (state.success && state.enabled) {
                val res = FiveGController.set5GEnabled(context.applicationContext, false)
                if (res.success) {
                    prefs(context).edit().putBoolean(KEY_DISABLED_BY_METRO, true).apply()
                    FiveGTileService.requestSync(context.applicationContext)
                }
            } else {
                prefs(context).edit().putBoolean(KEY_DISABLED_BY_METRO, false).apply()
            }
        }
    }

    fun onMetroNotificationRemoved(context: Context, sourcePkg: String) {
        if (!isEnabled(context) || !isInMetro(context)) return
        cancelPendingExit()
        prefs(context).edit().putString(KEY_LAST_EVENT, "出站防抖中 [$sourcePkg] (20s)").apply()

        val appCtx = context.applicationContext
        val runnable = Runnable {
            exitMetroNow(appCtx, "出站自动恢复 [$sourcePkg]")
        }
        pendingExitRunnable = runnable
        mainHandler.postDelayed(runnable, EXIT_DEBOUNCE_MS)
    }

    fun simulateEnterMetro(context: Context, onComplete: (String) -> Unit) {
        cancelPendingExit()
        prefs(context).edit()
            .putBoolean(KEY_IN_METRO, true)
            .putString(KEY_LAST_EVENT, "模拟进地铁：触发自动关闭 5G")
            .apply()

        executor.execute {
            val state = FiveGController.query5GState(context.applicationContext)
            val msg = if (state.success && state.enabled) {
                val res = FiveGController.set5GEnabled(context.applicationContext, false)
                if (res.success) {
                    prefs(context).edit().putBoolean(KEY_DISABLED_BY_METRO, true).apply()
                    FiveGTileService.requestSync(context.applicationContext)
                    "模拟进地铁：已自动关闭 5G（切至 4G）"
                } else {
                    "模拟进地铁：关闭 5G 失败（${res.error ?: "未知错误"}）"
                }
            } else if (state.success) {
                prefs(context).edit().putBoolean(KEY_DISABLED_BY_METRO, false).apply()
                "模拟进地铁：5G 本身已关闭，无需重复操作"
            } else {
                "模拟进地铁：无法读取当前 5G 状态"
            }
            mainHandler.post { onComplete(msg) }
        }
    }

    fun simulateExitMetro(context: Context, onComplete: (String) -> Unit) {
        cancelPendingExit()
        val wasDisabledByMetro = prefs(context).getBoolean(KEY_DISABLED_BY_METRO, false)
        prefs(context).edit()
            .putBoolean(KEY_IN_METRO, false)
            .putBoolean(KEY_DISABLED_BY_METRO, false)
            .putString(KEY_LAST_EVENT, "模拟出地铁：触发恢复检查")
            .apply()

        if (!wasDisabledByMetro) {
            onComplete("模拟出地铁：本次进站前 5G 非本模块关闭，保持原状")
            return
        }

        executor.execute {
            val res = FiveGController.set5GEnabled(context.applicationContext, true)
            val msg = if (res.success) {
                FiveGTileService.requestSync(context.applicationContext)
                "模拟出地铁：已自动恢复开启 5G"
            } else {
                "模拟出地铁：恢复 5G 失败（${res.error ?: "未知错误"}）"
            }
            mainHandler.post { onComplete(msg) }
        }
    }

    private fun exitMetroNow(context: Context, eventText: String) {
        val wasDisabledByMetro = prefs(context).getBoolean(KEY_DISABLED_BY_METRO, false)
        prefs(context).edit()
            .putBoolean(KEY_IN_METRO, false)
            .putBoolean(KEY_DISABLED_BY_METRO, false)
            .putString(KEY_LAST_EVENT, eventText)
            .apply()

        if (!wasDisabledByMetro) return

        executor.execute {
            val res = FiveGController.set5GEnabled(context.applicationContext, true)
            if (res.success) {
                FiveGTileService.requestSync(context.applicationContext)
            }
        }
    }

    private fun cancelPendingExit() {
        pendingExitRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingExitRunnable = null
    }

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
}
