package com.pulsar.definitelymale.notifications

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.pulsar.definitelymale.ble.BikeBleService
import java.util.Calendar

class PulsarNotificationListener : NotificationListenerService() {

    private var lastMapKey = ""
    private var lastAlertKey = ""
    private var lastCallerName = ""

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        sbn ?: return
        val pkg = sbn.packageName.orEmpty()
        val notification = sbn.notification ?: return
        val extras = notification.extras ?: return
        val service = BikeBleService.instance ?: return

        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString().orEmpty().trim()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString().orEmpty().trim()

        val isCallNotification = notification.category == Notification.CATEGORY_CALL ||
            pkg.contains("dialer", ignoreCase = true) ||
            pkg.contains("incallui", ignoreCase = true)

        when {
            isCallNotification -> {
                if (title.isNotBlank() &&
                    !title.equals("Incoming call", ignoreCase = true) &&
                    !title.equals("Ongoing call", ignoreCase = true) &&
                    title != lastCallerName
                ) {
                    lastCallerName = title
                    service.updateCallerNameFromNotification(title)
                }
            }
            pkg == "com.google.android.apps.maps" -> {
                handleGoogleMaps(service, title, text)
            }
            pkg.contains("whatsapp", ignoreCase = true) -> {
                val key = "WA:$title:$text"
                if (title.isNotBlank() && key != lastAlertKey) {
                    lastAlertKey = key
                    service.sendAlert("WHATSAPP", title, text)
                }
            }
            pkg.contains("messaging", ignoreCase = true) ||
                pkg.contains("sms", ignoreCase = true) ||
                pkg.contains("mms", ignoreCase = true) -> {
                val key = "SMS:$title:$text"
                if (title.isNotBlank() && key != lastAlertKey) {
                    lastAlertKey = key
                    service.sendAlert("SMS", title, text)
                }
            }
        }
    }

    override fun onNotificationRemoved(sbn: StatusBarNotification?) {
        val pkg = sbn?.packageName.orEmpty()
        if (pkg == "com.google.android.apps.maps") {
            lastMapKey = ""
            BikeBleService.instance?.stopNavigation()
        } else if (sbn?.notification?.category == Notification.CATEGORY_CALL ||
            pkg.contains("dialer", ignoreCase = true) ||
            pkg.contains("incallui", ignoreCase = true)
        ) {
            lastCallerName = ""
        }
    }

    private fun handleGoogleMaps(service: BikeBleService, title: String, text: String) {
        val combined = "$title $text".trim()
        if (combined.isBlank()) return
        if (combined == lastMapKey) return
        lastMapKey = combined

        val stepMeters = parseDistanceMeters(title).ifZero { parseDistanceMeters(text) }
        val street = text.ifBlank { title }.take(31)
        val opcode = parseManeuverOpcode(combined)

        val cal = Calendar.getInstance()
        val hour24 = cal.get(Calendar.HOUR_OF_DAY)
        val etaHour = when {
            hour24 == 0 -> 12
            hour24 > 12 -> hour24 - 12
            else -> hour24
        }
        val isPm = hour24 >= 12
        val etaMin = cal.get(Calendar.MINUTE)

        service.sendNavigationUpdate(
            maneuverOpcode = opcode,
            stepMeters = stepMeters,
            totalMeters = stepMeters,
            etaHour = etaHour,
            etaMin = etaMin,
            isPm = isPm,
            streetName = street
        )
    }

    private fun Int.ifZero(fallback: () -> Int): Int = if (this == 0) fallback() else this

    private fun parseDistanceMeters(src: String): Int {
        val kmMatch = Regex("(\\d+(?:\\.\\d+)?)\\s*km", RegexOption.IGNORE_CASE).find(src)
        if (kmMatch != null) {
            return ((kmMatch.groupValues[1].toDoubleOrNull() ?: 0.0) * 1000).toInt()
        }
        val mMatch = Regex("(\\d+)\\s*m\\b", RegexOption.IGNORE_CASE).find(src)
        if (mMatch != null) {
            return mMatch.groupValues[1].toIntOrNull() ?: 0
        }
        return 0
    }

    private fun parseManeuverOpcode(text: String): Int {
        val lower = text.lowercase()
        return when {
            "u-turn" in lower || "u turn" in lower -> 5
            "sharp left" in lower -> 4
            "sharp right" in lower -> 6
            "slight left" in lower -> 2
            "slight right" in lower -> 7
            "roundabout" in lower -> 9
            "left" in lower -> 3
            "right" in lower -> 8
            "arrive" in lower || "destination" in lower -> 10
            else -> 1
        }
    }
}
