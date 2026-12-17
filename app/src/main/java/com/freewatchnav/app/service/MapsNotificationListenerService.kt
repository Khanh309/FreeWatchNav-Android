package com.freewatchnav.app.service

import android.app.Notification
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import com.freewatchnav.app.watch.WatchRelayManager

/**
 * Mirrors active Google Maps turn-by-turn notifications into clean, throttled
 * WatchRelay notifications so Mi Fitness forwards them to Xiaomi/Redmi Watch.
 */
class MapsNotificationListenerService : NotificationListenerService() {

    private lateinit var watchRelay: WatchRelayManager

    override fun onCreate() {
        super.onCreate()
        watchRelay = WatchRelayManager(this)
    }

    override fun onNotificationPosted(sbn: StatusBarNotification?) {
        if (sbn == null) return
        if (!NavSessionRepository.isGoogleMapsMirrorEnabled) return
        if (sbn.packageName != "com.google.android.apps.maps") return
        if (!sbn.isOngoing) return

        val extras = sbn.notification?.extras ?: return
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()?.trim().orEmpty()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()?.trim().orEmpty()
        val subText = extras.getCharSequence(Notification.EXTRA_SUB_TEXT)?.toString()?.trim().orEmpty()

        val combined = "$title $text".trim()
        if (combined.isBlank()) return

        // Ignore non-navigation Maps notifications
        val isNav = title.contains("m", ignoreCase = true) ||
            title.contains("km", ignoreCase = true) ||
            text.contains("phút", ignoreCase = true) ||
            text.contains("min", ignoreCase = true) ||
            combined.contains("rẽ", ignoreCase = true) ||
            combined.contains("turn", ignoreCase = true) ||
            combined.contains("đi thẳng", ignoreCase = true) ||
            combined.contains("vòng xuyến", ignoreCase = true)

        if (!isNav) return

        val arrow = detectArrow("$title $text")
        val distanceMeters = extractMeters(title).takeIf { it > 0 } ?: 100.0
        val instruction = text.ifBlank { title }
        val eta = subText.ifBlank { "Từ Google Maps" }

        watchRelay.relayTurnToWatch(
            arrowEmoji = arrow,
            instruction = instruction,
            distanceMeters = distanceMeters,
            etaText = eta
        )
    }

    private fun detectArrow(msg: String): String {
        val lower = msg.lowercase()
        return when {
            "quay đầu" in lower || "u-turn" in lower -> "🔄"
            "vòng xuyến" in lower || "roundabout" in lower -> "🔄"
            "rẽ gắt trái" in lower || "sharp left" in lower -> "↙️"
            "chếch trái" in lower || "slight left" in lower || "keep left" in lower -> "↖️"
            "rẽ trái" in lower || "turn left" in lower || "trái" in lower -> "⬅️"
            "rẽ gắt phải" in lower || "sharp right" in lower -> "↘️"
            "chếch phải" in lower || "slight right" in lower || "keep right" in lower -> "↗️"
            "rẽ phải" in lower || "turn right" in lower || "phải" in lower -> "➡️"
            "đến" in lower || "arrive" in lower -> "🏁"
            else -> "⬆️"
        }
    }

    private fun extractMeters(text: String): Double {
        val kmMatch = Regex("""(\d+(?:[.,]\d+)?)\s*km""", RegexOption.IGNORE_CASE).find(text)
        if (kmMatch != null) {
            return (kmMatch.groupValues[1].replace(',', '.').toDoubleOrNull() ?: 0.0) * 1000.0
        }
        val mMatch = Regex("""(\d+)\s*m\b""", RegexOption.IGNORE_CASE).find(text)
        if (mMatch != null) {
            return mMatch.groupValues[1].toDoubleOrNull() ?: 0.0
        }
        return -1.0
    }
}
