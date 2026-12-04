package com.minimal.f13launcher

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import org.json.JSONArray
import org.json.JSONObject

class NotifBridgeService : NotificationListenerService() {
    companion object {
        private const val MAX_NOTIFICATION_ITEMS = 30
        @Volatile var instance: NotifBridgeService? = null
        @Volatile var onUpdate: ((String) -> Unit)? = null
    }

    override fun onListenerConnected() {
        super.onListenerConnected()
        instance = this
        pushNotifications()
    }

    override fun onListenerDisconnected() {
        instance = null
        super.onListenerDisconnected()
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        pushNotifications()
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        pushNotifications()
    }

    fun pushNotifications() {
        val result = JSONArray()
        val active = try { activeNotifications } catch (_: Exception) { null }
        if (active != null) {
            val manager = packageManager
            // Keep the in-launcher feed deliberately small to reduce WebView/JSON churn.
            val recent = active.asSequence()
                .filterNot { it.isOngoing }
                .sortedByDescending { it.postTime }
                .take(MAX_NOTIFICATION_ITEMS)
            for (sbn in recent) {
                val extras = sbn.notification?.extras ?: continue
                val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim()?.take(200).orEmpty()
                val text = (extras.getCharSequence(Notification.EXTRA_BIG_TEXT)
                    ?: extras.getCharSequence(Notification.EXTRA_TEXT))?.toString()?.trim()?.take(1200).orEmpty()
                if (title.isEmpty() && text.isEmpty()) continue

                val appName = try {
                    val appInfo = manager.getApplicationInfo(sbn.packageName, 0)
                    manager.getApplicationLabel(appInfo).toString()
                } catch (_: Exception) {
                    sbn.packageName
                }
                val item = JSONObject()
                item.put("key", sbn.key)
                item.put("appName", appName)
                item.put("title", title)
                item.put("text", text)
                item.put("postTime", sbn.postTime)
                result.put(item)
            }
        }
        onUpdate?.invoke(result.toString())
    }

    fun dismiss(key: String) {
        try {
            val exists = activeNotifications?.any { it.key == key } == true
            if (exists) cancelNotification(key)
        } catch (_: Exception) {}
    }

    fun open(key: String) {
        try {
            val notification = activeNotifications?.firstOrNull { it.key == key }?.notification ?: return
            notification.contentIntent?.send()
        } catch (_: Exception) {}
    }

    fun clearAll() {
        try {
            activeNotifications?.filterNot { it.isOngoing }?.forEach { cancelNotification(it.key) }
        } catch (_: Exception) {}
        pushNotifications()
    }
}
