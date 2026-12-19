package com.duralink.agent

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class NotificationBridgeService : NotificationListenerService() {

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        val pkg = sbn.packageName ?: return
        if (pkg == packageName) return
        if (sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim() ?: ""
        val bigText = extras.getCharSequence(Notification.EXTRA_BIG_TEXT)?.toString()?.trim()
        val text = (if (!bigText.isNullOrEmpty()) bigText else extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim()) ?: ""

        if (title.isEmpty() && text.isEmpty()) return

        val appName = try {
            val info = packageManager.getApplicationInfo(pkg, 0)
            packageManager.getApplicationLabel(info).toString()
        } catch (_: Exception) {
            pkg
        }

        AgentService.forwardNotification(
            id = sbn.key ?: "${pkg}_${sbn.postTime}",
            appName = appName,
            packageName = pkg,
            title = title,
            text = text,
            timestamp = sbn.postTime
        )
    }
}
