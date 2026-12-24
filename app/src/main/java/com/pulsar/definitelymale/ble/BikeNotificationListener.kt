package com.pulsar.definitelymale.ble

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification

class BikeNotificationListener : NotificationListenerService() {

    companion object {
        var onAlertReceived: ((type: String, title: String, text: String) -> Unit)? = null
        var onCallEnded: (() -> Unit)? = null
        var onNavUpdate: ((title: String, text: String) -> Unit)? = null

        private var lastKey: String = ""
        private var lastTime: Long = 0L
    }

    private fun isCallPackage(pkg: String): Boolean {
        return pkg.contains("dialer", ignoreCase = true) ||
            pkg.contains("telecom", ignoreCase = true) ||
            pkg.contains("incallui", ignoreCase = true)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        val extras = sbn.notification.extras ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        if (title.isBlank() && text.isBlank()) return

        // Avoid sending the exact same notification twice within 3 seconds
        val dedupeKey = "$pkg|$title|$text"
        val now = System.currentTimeMillis()
        if (dedupeKey == lastKey && (now - lastTime) < 3000L) return
        lastKey = dedupeKey
        lastTime = now

        when {
            pkg == "com.google.android.apps.maps" || pkg == "com.waze" -> {
                onNavUpdate?.invoke(title, text)
            }
            isCallPackage(pkg) -> {
                val lower = text.lowercase()
                if (lower.contains("ended") || lower.contains("missed") || lower.contains("declined")) {
                    onCallEnded?.invoke()
                } else {
                    onAlertReceived?.invoke("CALL", title, text.ifBlank { "Incoming call" })
                }
            }
            pkg == "com.whatsapp" || pkg == "com.whatsapp.w4b" -> {
                if (!title.equals("WhatsApp", ignoreCase = true)) {
                    onAlertReceived?.invoke("WHATSAPP", title, text.ifBlank { "New message" })
                }
            }
            pkg == "com.google.android.apps.messaging" ||
                pkg == "com.android.mms" ||
                pkg.contains("messaging", ignoreCase = true) -> {
                onAlertReceived?.invoke("SMS", title, text.ifBlank { "New SMS" })
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification) {
        val pkg = sbn.packageName ?: return
        if (isCallPackage(pkg)) {
            onCallEnded?.invoke()
        }
    }
}
