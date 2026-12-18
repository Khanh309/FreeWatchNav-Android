package com.freewatchnav.app.routing

import com.freewatchnav.app.model.NavRoute
import com.freewatchnav.app.model.RouteStep
import com.freewatchnav.app.model.SearchResult
import com.freewatchnav.app.model.TravelProfile
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import org.osmdroid.util.GeoPoint
import java.net.URLEncoder
import java.util.concurrent.TimeUnit

/**
 * Free OpenStreetMap Nominatim search & OSRM turn-by-turn routing client (no API key or billing).
 */
object OsmRoutingClient {

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(20, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    suspend fun searchPlace(query: String): List<SearchResult> = withContext(Dispatchers.IO) {
        try {
            val encoded = URLEncoder.encode(query.trim(), "UTF-8")
            val url = "https://nominatim.openstreetmap.org/search?format=json&limit=5&accept-language=vi&q=$encoded"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "FreeWatchNav/1.0 (Android)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext emptyList()
                val body = resp.body?.string() ?: return@withContext emptyList()
                val arr = JSONArray(body)
                val results = mutableListOf<SearchResult>()
                for (i in 0 until arr.length()) {
                    val obj = arr.getJSONObject(i)
                    results.add(
                        SearchResult(
                            displayName = obj.optString("display_name", "Địa điểm"),
                            lat = obj.getDouble("lat"),
                            lon = obj.getDouble("lon")
                        )
                    )
                }
                results
            }
        } catch (_: Exception) {
            emptyList()
        }
    }

    suspend fun fetchRoute(
        startLat: Double,
        startLon: Double,
        endLat: Double,
        endLon: Double,
        profile: TravelProfile,
        destinationName: String
    ): NavRoute? = withContext(Dispatchers.IO) {
        try {
            val excludeParam = if (profile.excludeMotorway) "&exclude=motorway" else ""
            val url = "https://router.project-osrm.org/route/v1/${profile.osrmProfile}/" +
                "$startLon,$startLat;$endLon,$endLat?overview=full&geometries=geojson&steps=true$excludeParam"
            val req = Request.Builder()
                .url(url)
                .header("User-Agent", "FreeWatchNav/1.0 (Android)")
                .build()

            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@withContext null
                val body = resp.body?.string() ?: return@withContext null
                val root = JSONObject(body)
                if (root.optString("code") != "Ok") return@withContext null
                val routes = root.getJSONArray("routes")
                if (routes.length() == 0) return@withContext null

                val routeObj = routes.getJSONObject(0)
                val totalDist = routeObj.optDouble("distance", 0.0)
                val totalDur = routeObj.optDouble("duration", 0.0)

                val coords = routeObj.getJSONObject("geometry").getJSONArray("coordinates")
                val points = ArrayList<GeoPoint>(coords.length())
                for (i in 0 until coords.length()) {
                    val pt = coords.getJSONArray(i)
                    points.add(GeoPoint(pt.getDouble(1), pt.getDouble(0)))
                }

                val stepsList = mutableListOf<RouteStep>()
                val legs = routeObj.getJSONArray("legs")
                for (l in 0 until legs.length()) {
                    val legSteps = legs.getJSONObject(l).getJSONArray("steps")
                    for (s in 0 until legSteps.length()) {
                        val stepObj = legSteps.getJSONObject(s)
                        val maneuver = stepObj.getJSONObject("maneuver")
                        val mType = maneuver.optString("type", "")
                        val mMod = maneuver.optString("modifier", "")
                        val loc = maneuver.getJSONArray("location")
                        val roadName = stepObj.optString("name", "")
                        val (arrow, instr) = translateManeuver(mType, mMod, roadName)
                        stepsList.add(
                            RouteStep(
                                maneuverType = mType,
                                modifier = mMod,
                                instructionVi = instr,
                                arrowEmoji = arrow,
                                distanceMeters = stepObj.optDouble("distance", 0.0),
                                durationSeconds = stepObj.optDouble("duration", 0.0),
                                roadName = roadName,
                                lat = loc.getDouble(1),
                                lon = loc.getDouble(0)
                            )
                        )
                    }
                }

                NavRoute(
                    points = points,
                    steps = stepsList,
                    totalDistanceMeters = totalDist,
                    totalDurationSeconds = totalDur,
                    destinationName = destinationName
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    /**
     * Resolves Google Maps URLs (including shortened maps.app.goo.gl) or geo: URIs into (lat, lon, label).
     */
    suspend fun resolveGoogleMapsInput(raw: String): SearchResult? = withContext(Dispatchers.IO) {
        extractCoordsFromText(raw)?.let { return@withContext it }

        val urlRegex = Regex("""https?://\S+""")
        val foundUrl = urlRegex.find(raw)?.value ?: return@withContext searchPlace(raw).firstOrNull()

        return@withContext try {
            val req = Request.Builder()
                .url(foundUrl)
                .header("User-Agent", "Mozilla/5.0 (Android)")
                .build()
            client.newCall(req).execute().use { resp ->
                val finalUrl = resp.request.url.toString()
                extractCoordsFromText(finalUrl)
                    ?: resp.body?.string()?.let { extractCoordsFromText(it) }
                    ?: searchPlace(raw).firstOrNull()
            }
        } catch (_: Exception) {
            searchPlace(raw).firstOrNull()
        }
    }

    private fun extractCoordsFromText(text: String): SearchResult? {
        val patterns = listOf(
            Regex("""geo:(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""@(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""[?&](?:q|ll|destination)=(-?\d+\.\d+),(-?\d+\.\d+)"""),
            Regex("""!3d(-?\d+\.\d+)!4d(-?\d+\.\d+)""")
        )
        for (p in patterns) {
            val m = p.find(text)
            if (m != null) {
                val lat = m.groupValues[1].toDoubleOrNull()
                val lon = m.groupValues[2].toDoubleOrNull()
                if (lat != null && lon != null) {
                    return SearchResult(
                        displayName = "Điểm từ Google Maps (${String.format("%.4f, %.4f", lat, lon)})",
                        lat = lat,
                        lon = lon
                    )
                }
            }
        }
        return null
    }

    private fun translateManeuver(type: String, modifier: String, road: String): Pair<String, String> {
        val roadSuffix = if (road.isNotBlank()) " vào $road" else ""
        return when (type) {
            "arrive" -> "🏁" to "Đến nơi$roadSuffix"
            "depart" -> "⬆️" to "Xuất phát$roadSuffix"
            "roundabout", "rotary" -> "🔄" to "Vào vòng xuyến$roadSuffix"
            else -> when (modifier) {
                "left" -> "⬅️" to "Rẽ trái$roadSuffix"
                "sharp left" -> "↙️" to "Rẽ gắt trái$roadSuffix"
                "slight left" -> "↖️" to "Chếch sang trái$roadSuffix"
                "right" -> "➡️" to "Rẽ phải$roadSuffix"
                "sharp right" -> "↘️" to "Rẽ gắt phải$roadSuffix"
                "slight right" -> "↗️" to "Chếch sang phải$roadSuffix"
                "uturn" -> "🔄" to "Quay đầu$roadSuffix"
                else -> "⬆️" to "Đi thẳng$roadSuffix"
            }
        }
    }
}
