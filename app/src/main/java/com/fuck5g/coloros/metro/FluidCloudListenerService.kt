package com.fuck5g.coloros.metro

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import java.util.concurrent.ConcurrentHashMap

/**
 * Listens to ColorOS 17 Fluid Cloud / Smart Data Service notifications with zero polling.
 */
class FluidCloudListenerService : NotificationListenerService() {

    private val activeMetroKeys = ConcurrentHashMap.newKeySet<String>()

    override fun onListenerConnected() {
        super.onListenerConnected()
        runCatching {
            activeNotifications?.forEach { sbn ->
                if (MetroAuto5GManager.matchesMetroFluidCloud(sbn)) {
                    activeMetroKeys.add(sbn.key)
                    val title = sbn.notification.extras
                        ?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
                    MetroAuto5GManager.onMetroNotificationPosted(
                        applicationContext,
                        sbn.packageName ?: "unknown",
                        title.ifBlank { "地铁流体云胶囊" }
                    )
                }
            }
        }
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val key = sbn.key ?: return
        if (MetroAuto5GManager.matchesMetroFluidCloud(sbn)) {
            activeMetroKeys.add(key)
            val title = sbn.notification.extras
                ?.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty()
            MetroAuto5GManager.onMetroNotificationPosted(
                applicationContext,
                sbn.packageName ?: "unknown",
                title.ifBlank { "地铁流体云胶囊" }
            )
        } else if (activeMetroKeys.remove(key) && activeMetroKeys.isEmpty()) {
            MetroAuto5GManager.onMetroNotificationRemoved(
                applicationContext,
                sbn.packageName ?: "unknown"
            )
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        sbn ?: return
        val key = sbn.key ?: return
        if (activeMetroKeys.remove(key) && activeMetroKeys.isEmpty()) {
            MetroAuto5GManager.onMetroNotificationRemoved(
                applicationContext,
                sbn.packageName ?: "unknown"
            )
        }
    }
}
