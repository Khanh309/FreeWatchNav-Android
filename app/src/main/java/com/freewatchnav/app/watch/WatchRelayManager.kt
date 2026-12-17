package com.freewatchnav.app.watch

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import com.freewatchnav.app.MainActivity
import com.freewatchnav.app.R
import kotlin.math.roundToInt

/**
 * Relays turn-by-turn navigation updates as clean notifications so Mi Fitness
 * mirrors them to Xiaomi / Redmi Watch without spamming the watch vibration.
 */
class WatchRelayManager(private val context: Context) {

    companion object {
        const val FOREGROUND_CHANNEL_ID = "nav_foreground_channel"
        const val WATCH_ALERT_CHANNEL_ID = "watch_nav_alerts"
        const val FOREGROUND_NOTIFICATION_ID = 1001
        const val WATCH_ALERT_NOTIFICATION_ID = 2002

        fun formatDistance(meters: Double): String {
            val m = meters.roundToInt()
            return if (m >= 1000) {
                String.format("%.1f km", meters / 1000.0)
            } else {
                "$m m"
            }
        }
    }

    private val manager =
        context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private var lastStepKey: String = ""
    private var lastBucket: Int = -1
    private var lastAlertTimeMs: Long = 0L

    init {
        ensureChannels()
    }

    private fun ensureChannels() {
        val fgChannel = NotificationChannel(
            FOREGROUND_CHANNEL_ID,
            "Dẫn đường chạy nền",
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = "Giữ GPS chạy ổn định khi tắt màn hình"
            setShowBadge(false)
        }

        val watchChannel = NotificationChannel(
            WATCH_ALERT_CHANNEL_ID,
            "Chỉ đường gửi lên Đồng hồ",
            NotificationManager.IMPORTANCE_HIGH
        ).apply {
            description = "Bật kênh này trong Mi Fitness để đồng bộ chỉ đường sang Xiaomi/Redmi Watch"
            enableVibration(true)
        }

        manager.createNotificationChannel(fgChannel)
        manager.createNotificationChannel(watchChannel)
    }

    fun buildForegroundNotification(title: String, body: String): Notification {
        val intent = Intent(context, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            context,
            0,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        return NotificationCompat.Builder(context, FOREGROUND_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(title)
            .setContentText(body)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(pending)
            .build()
    }

    /**
     * Pushes an alert to WATCH_ALERT_CHANNEL_ID only when the maneuver changes,
     * distance crosses a key threshold (200m, 80m, 30m), or 20s has elapsed.
     */
    fun relayTurnToWatch(
        arrowEmoji: String,
        instruction: String,
        distanceMeters: Double,
        etaText: String,
        force: Boolean = false
    ) {
        val stepKey = "$arrowEmoji|$instruction"
        val bucket = distanceBucket(distanceMeters)
        val now = System.currentTimeMillis()

        val shouldAlert = force ||
            stepKey != lastStepKey ||
            (bucket != lastBucket && bucket <= 2) ||
            (now - lastAlertTimeMs >= 20_000L)

        if (!shouldAlert) return

        lastStepKey = stepKey
        lastBucket = bucket
        lastAlertTimeMs = now

        val distText = formatDistance(distanceMeters)
        val title = "$arrowEmoji $distText • $instruction"
        val body = if (etaText.isNotBlank()) etaText else "FreeWatchNav"

        val intent = Intent(context, MainActivity::class.java)
        val pending = PendingIntent.getActivity(
            context,
            1,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val notification = NotificationCompat.Builder(context, WATCH_ALERT_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_nav_small)
            .setContentTitle(title)
            .setContentText(body)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setCategory(NotificationCompat.CATEGORY_NAVIGATION)
            .setAutoCancel(true)
            .setContentIntent(pending)
            .build()

        manager.notify(WATCH_ALERT_NOTIFICATION_ID, notification)
    }

    fun sendTestWatchAlert() {
        relayTurnToWatch(
            arrowEmoji = "➡️",
            instruction = "Rẽ phải vào Đường Lê Lợi",
            distanceMeters = 120.0,
            etaText = "Còn 1.8 km • 5 phút (Test)",
            force = true
        )
    }

    fun clearWatchAlert() {
        lastStepKey = ""
        lastBucket = -1
        lastAlertTimeMs = 0L
        manager.cancel(WATCH_ALERT_NOTIFICATION_ID)
    }

    private fun distanceBucket(meters: Double): Int = when {
        meters <= 35.0 -> 0
        meters <= 90.0 -> 1
        meters <= 220.0 -> 2
        meters <= 500.0 -> 3
        else -> 4
    }

}
