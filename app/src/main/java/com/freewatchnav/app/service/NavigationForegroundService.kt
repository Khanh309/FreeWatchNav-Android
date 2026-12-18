package com.freewatchnav.app.service

import android.annotation.SuppressLint
import android.app.Service
import android.content.Context
import android.content.Intent
import android.location.Location
import android.location.LocationListener
import android.location.LocationManager
import android.os.Build
import android.os.IBinder
import android.os.Looper
import android.content.pm.ServiceInfo
import android.speech.tts.TextToSpeech
import java.util.Locale
import com.freewatchnav.app.model.NavRoute
import com.freewatchnav.app.model.NavState
import com.freewatchnav.app.routing.OsmRoutingClient
import com.freewatchnav.app.watch.WatchRelayManager
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import org.osmdroid.util.GeoPoint
import kotlin.math.roundToInt

class NavigationForegroundService : Service(), LocationListener {

    companion object {
        const val ACTION_START = "com.freewatchnav.app.START_NAV"
        const val ACTION_STOP = "com.freewatchnav.app.STOP_NAV"
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private lateinit var locationManager: LocationManager
    private lateinit var watchRelay: WatchRelayManager

    private var currentStepIdx = 0
    private var lastRerouteTimeMs = 0L
    private var tts: TextToSpeech? = null
    private var isTtsReady = false
    private var lastSpokenKey = ""

    override fun onCreate() {
        super.onCreate()
        locationManager = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        watchRelay = WatchRelayManager(this)
        tts = TextToSpeech(this) { status ->
            if (status == TextToSpeech.SUCCESS) {
                val res = tts?.setLanguage(Locale("vi", "VN"))
                isTtsReady = res != TextToSpeech.LANG_MISSING_DATA && res != TextToSpeech.LANG_NOT_SUPPORTED
                if (!isTtsReady) {
                    tts?.language = Locale.getDefault()
                    isTtsReady = true
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopNavigation()
            return START_NOT_STICKY
        }

        val route = NavSessionRepository.activeRoute
        val fgNotification = watchRelay.buildForegroundNotification(
            "Đang dẫn đường: ${route?.destinationName ?: ""}",
            "Giữ GPS chạy nền và đồng bộ lên đồng hồ"
        )

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(
                WatchRelayManager.FOREGROUND_NOTIFICATION_ID,
                fgNotification,
                ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
            )
        } else {
            startForeground(WatchRelayManager.FOREGROUND_NOTIFICATION_ID, fgNotification)
        }

        if (route == null) {
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }

        currentStepIdx = 0

        startLocationUpdates()
        publishInitialRoute(route)
        return START_STICKY
    }

    @SuppressLint("MissingPermission")
    private fun startLocationUpdates() {
        try {
            locationManager.removeUpdates(this)
            if (locationManager.isProviderEnabled(LocationManager.GPS_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.GPS_PROVIDER,
                    1500L,
                    3f,
                    this,
                    Looper.getMainLooper()
                )
            }
            if (locationManager.isProviderEnabled(LocationManager.NETWORK_PROVIDER)) {
                locationManager.requestLocationUpdates(
                    LocationManager.NETWORK_PROVIDER,
                    3000L,
                    10f,
                    this,
                    Looper.getMainLooper()
                )
            }
        } catch (_: SecurityException) {
            stopNavigation()
        }
    }

    private fun publishInitialRoute(route: NavRoute) {
        val step = route.steps.firstOrNull() ?: return
        val etaMin = (route.totalDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val totalDistText = WatchRelayManager.formatDistance(route.totalDistanceMeters)
        val etaText = "Còn $totalDistText • $etaMin phút"

        NavSessionRepository.updateState(
            NavState(
                isNavigating = true,
                destinationName = route.destinationName,
                arrowEmoji = step.arrowEmoji,
                instruction = step.instructionVi,
                distanceToTurnMeters = step.distanceMeters,
                remainingDistanceMeters = route.totalDistanceMeters,
                remainingDurationSeconds = route.totalDurationSeconds,
                speedKmh = 0,
                activeRoute = route
            )
        )

        watchRelay.relayTurnToWatch(
            arrowEmoji = step.arrowEmoji,
            instruction = step.instructionVi,
            distanceMeters = step.distanceMeters,
            etaText = etaText,
            force = true
        )
    }

    override fun onLocationChanged(location: Location) {
        val route = NavSessionRepository.activeRoute ?: return
        val steps = route.steps
        if (steps.isEmpty()) return

        val userPt = GeoPoint(location.latitude, location.longitude)
        val speedKmh = (location.speed * 3.6f).roundToInt().coerceAtLeast(0)

        // Advance step if within 30m of upcoming maneuver
        while (currentStepIdx < steps.size - 1) {
            val nextStep = steps[currentStepIdx + 1]
            val distToNext = userPt.distanceToAsDouble(GeoPoint(nextStep.lat, nextStep.lon))
            if (distToNext < 30.0) {
                currentStepIdx++
            } else {
                break
            }
        }

        val activeStep = steps[currentStepIdx]
        val nextTargetStep = steps.getOrNull(currentStepIdx + 1) ?: activeStep
        val distToTurn = userPt.distanceToAsDouble(GeoPoint(nextTargetStep.lat, nextTargetStep.lon))

        // Estimate remaining distance & duration
        var remDist = distToTurn
        var remDur = 0.0
        for (i in (currentStepIdx + 1) until steps.size) {
            remDist += steps[i].distanceMeters
            remDur += steps[i].durationSeconds
        }

        val etaMin = (remDur / 60.0).roundToInt().coerceAtLeast(1)
        val etaText = "Còn ${WatchRelayManager.formatDistance(remDist)} • $etaMin phút"

        NavSessionRepository.updateState(
            NavState(
                isNavigating = true,
                destinationName = route.destinationName,
                arrowEmoji = nextTargetStep.arrowEmoji,
                instruction = nextTargetStep.instructionVi,
                distanceToTurnMeters = distToTurn,
                remainingDistanceMeters = remDist,
                remainingDurationSeconds = remDur,
                speedKmh = speedKmh,
                currentLat = location.latitude,
                currentLon = location.longitude,
                activeRoute = route
            )
        )

        watchRelay.relayTurnToWatch(
            arrowEmoji = nextTargetStep.arrowEmoji,
            instruction = nextTargetStep.instructionVi,
            distanceMeters = distToTurn,
            etaText = "$etaText • $speedKmh km/h"
        )
        speakTurnIfNeeded(nextTargetStep.instructionVi, distToTurn)

        // Check off-route (> 70m from closest route point) and reroute every 15s max
        val minDistToRoute = route.points.minOfOrNull { it.distanceToAsDouble(userPt) } ?: 0.0
        val now = System.currentTimeMillis()
        if (minDistToRoute > 70.0 && now - lastRerouteTimeMs > 15_000L) {
            lastRerouteTimeMs = now
            val endPt = route.points.lastOrNull() ?: return
            scope.launch {
                val newRoute = OsmRoutingClient.fetchRoute(
                    location.latitude,
                    location.longitude,
                    endPt.latitude,
                    endPt.longitude,
                    NavSessionRepository.selectedProfile,
                    route.destinationName
                )
                if (newRoute != null) {
                    NavSessionRepository.activeRoute = newRoute
                    currentStepIdx = 0
                    publishInitialRoute(newRoute)
                }
            }
        }
    }

    private fun speakTurnIfNeeded(instruction: String, distMeters: Double) {
        if (!NavSessionRepository.isVoiceGuidanceEnabled || !isTtsReady) return
        val bucket = when {
            distMeters <= 35 -> "now"
            distMeters <= 120 -> "near"
            else -> "far"
        }
        val key = "$instruction|$bucket"
        if (key == lastSpokenKey) return
        lastSpokenKey = key

        val phrase = when (bucket) {
            "now" -> instruction
            "near" -> "Sau ${distMeters.roundToInt()} mét, $instruction"
            else -> "Đi tiếp ${WatchRelayManager.formatDistance(distMeters)}, rồi $instruction"
        }
        tts?.speak(phrase, TextToSpeech.QUEUE_FLUSH, null, "nav_tts")
    }

    private fun stopNavigation() {
        try {
            locationManager.removeUpdates(this)
        } catch (_: Exception) {
        }
        lastSpokenKey = ""
        tts?.stop()
        watchRelay.clearWatchAlert()
        NavSessionRepository.clear()
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        tts?.shutdown()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null
}
