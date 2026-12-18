package com.freewatchnav.app.model

import org.osmdroid.util.GeoPoint

enum class TravelProfile(val osrmProfile: String, val labelVi: String, val excludeMotorway: Boolean = false) {
    MOTORBIKE("driving", "Xe máy", excludeMotorway = true),
    CAR("driving", "Ô tô"),
    CYCLING("cycling", "Xe đạp"),
    WALKING("walking", "Đi bộ")
}

data class SearchResult(
    val displayName: String,
    val lat: Double,
    val lon: Double
)

data class RouteStep(
    val maneuverType: String,
    val modifier: String,
    val instructionVi: String,
    val arrowEmoji: String,
    val distanceMeters: Double,
    val durationSeconds: Double,
    val roadName: String,
    val lat: Double,
    val lon: Double
)

data class NavRoute(
    val points: List<GeoPoint>,
    val steps: List<RouteStep>,
    val totalDistanceMeters: Double,
    val totalDurationSeconds: Double,
    val destinationName: String
)

data class NavState(
    val isNavigating: Boolean = false,
    val destinationName: String = "",
    val arrowEmoji: String = "⬆️",
    val instruction: String = "",
    val distanceToTurnMeters: Double = 0.0,
    val remainingDistanceMeters: Double = 0.0,
    val remainingDurationSeconds: Double = 0.0,
    val speedKmh: Int = 0,
    val currentLat: Double? = null,
    val currentLon: Double? = null,
    val activeRoute: NavRoute? = null
)
