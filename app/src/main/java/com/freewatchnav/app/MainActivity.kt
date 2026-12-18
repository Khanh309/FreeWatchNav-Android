package com.freewatchnav.app

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.Typeface
import android.location.Location
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Environment
import android.os.PowerManager
import java.io.File
import android.provider.DocumentsContract
import android.provider.Settings
import android.view.View
import android.view.inputmethod.EditorInfo
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.freewatchnav.app.databinding.ActivityMainBinding
import com.freewatchnav.app.model.NavState
import com.freewatchnav.app.model.SearchResult
import com.freewatchnav.app.model.TravelProfile
import com.freewatchnav.app.routing.OsmRoutingClient
import com.freewatchnav.app.service.NavSessionRepository
import com.freewatchnav.app.service.NavigationForegroundService
import com.freewatchnav.app.watch.WatchRelayManager
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import kotlin.math.roundToInt

class MainActivity : AppCompatActivity() {

    companion object {
        const val EXTRA_INCOMING_QUERY = "extra_incoming_query"
    }

    private lateinit var binding: ActivityMainBinding
    private lateinit var watchRelay: WatchRelayManager
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routePolyline: Polyline? = null
    private var destMarker: Marker? = null
    private var isHudEnabled = true

    private val miLogPickerLauncher = registerForActivityResult(
        object : ActivityResultContracts.OpenDocument() {
            override fun createIntent(context: Context, input: Array<String>): Intent {
                return super.createIntent(context, input).apply {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                        putExtra(
                            DocumentsContract.EXTRA_INITIAL_URI,
                            Uri.parse("content://com.android.externalstorage.documents/document/primary%3AAndroid%2Fdata%2Fcom.xiaomi.wearable%2Ffiles%2Flog")
                        )
                    }
                }
            }
        }
    ) { uri: Uri? ->
        if (uri != null) {
            readMiFitnessLogUri(uri)
        }
    }

    private val permissionLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { grants ->
        val fine = grants[Manifest.permission.ACCESS_FINE_LOCATION] == true
        if (fine) {
            enableMapLocationOverlay()
            binding.tvLocationStatus.text = "Đã cấp quyền GPS • Sẵn sàng"
        } else {
            binding.tvLocationStatus.text = "Cần quyền truy cập vị trí"
            Toast.makeText(this, "Cần quyền Vị trí để dẫn đường", Toast.LENGTH_LONG).show()
        }
        val notifGranted = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            grants[Manifest.permission.POST_NOTIFICATIONS] == true
        } else true
        if (notifGranted) {
            sendWatchConnectedPing()
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        Configuration.getInstance().userAgentValue = "FreeWatchNav/1.0"
        binding = ActivityMainBinding.inflate(layoutInflater)
        setContentView(binding.root)

        watchRelay = WatchRelayManager(this)

        setupMap()
        setupTabs()
        setupListeners()
        observeNavState()
        requestNeededPermissions()
        promptNotificationListenerIfNeeded()

        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        ) {
            sendWatchConnectedPing()
        }

        handleIncomingIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIncomingIntent(intent)
    }

    private fun setupTabs() {
        selectTab(0)
        binding.navTabHome.setOnClickListener { selectTab(0) }
        binding.navTabMap.setOnClickListener { selectTab(1) }
        binding.navTabSettings.setOnClickListener { selectTab(2) }
    }

    private fun selectTab(index: Int) {
        binding.tabHome.visibility = if (index == 0) View.VISIBLE else View.GONE
        binding.tabMap.visibility = if (index == 1) View.VISIBLE else View.GONE
        binding.tabSettings.visibility = if (index == 2) View.VISIBLE else View.GONE

        val activeColor = ContextCompat.getColor(this, R.color.primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)

        val labels = listOf(binding.tvNavHomeLabel, binding.tvNavMapLabel, binding.tvNavSettingsLabel)
        labels.forEachIndexed { i, tv ->
            tv.setTextColor(if (i == index) activeColor else inactiveColor)
            tv.setTypeface(null, if (i == index) Typeface.BOLD else Typeface.NORMAL)
        }

        if (index == 1) {
            binding.mapView.onResume()
        }
    }

    private fun setupMap() {
        binding.mapView.setTileSource(TileSourceFactory.MAPNIK)
        binding.mapView.setMultiTouchControls(true)
        binding.mapView.zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
        binding.mapView.controller.setZoom(15.0)
        binding.mapView.controller.setCenter(GeoPoint(10.7769, 106.7009))

        if (hasLocationPermission()) {
            enableMapLocationOverlay()
            binding.tvLocationStatus.text = "Đã cấp quyền GPS • Sẵn sàng"
        } else {
            binding.tvLocationStatus.text = "Cần quyền truy cập vị trí"
        }
    }

    @SuppressLint("MissingPermission")
    private fun enableMapLocationOverlay() {
        if (myLocationOverlay != null) return
        val overlay = MyLocationNewOverlay(GpsMyLocationProvider(this), binding.mapView)
        overlay.enableMyLocation()
        overlay.enableFollowLocation()
        binding.mapView.overlays.add(overlay)
        myLocationOverlay = overlay

        getBestLastLocation()?.let { loc ->
            binding.mapView.controller.animateTo(GeoPoint(loc.latitude, loc.longitude))
        }
    }

    private fun setupListeners() {
        binding.btnSearch.setOnClickListener { performSearch(binding.etSearch.text.toString(), isMapTab = false) }
        binding.etSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch(binding.etSearch.text.toString(), isMapTab = false)
                true
            } else false
        }

        binding.btnMapSearch.setOnClickListener { performSearch(binding.etMapSearch.text.toString(), isMapTab = true) }
        binding.etMapSearch.setOnEditorActionListener { _, actionId, _ ->
            if (actionId == EditorInfo.IME_ACTION_SEARCH) {
                performSearch(binding.etMapSearch.text.toString(), isMapTab = true)
                true
            } else false
        }

        binding.btnZoomIn.setOnClickListener { binding.mapView.controller.zoomIn() }
        binding.btnZoomOut.setOnClickListener { binding.mapView.controller.zoomOut() }

        binding.chipMotorbike.setOnClickListener { selectProfile(TravelProfile.MOTORBIKE) }
        binding.chipCar.setOnClickListener { selectProfile(TravelProfile.CAR) }
        binding.chipCycling.setOnClickListener { selectProfile(TravelProfile.CYCLING) }
        binding.chipWalking.setOnClickListener { selectProfile(TravelProfile.WALKING) }

        binding.rowMyLocation.setOnClickListener {
            selectTab(1)
            centerOnUser()
        }

        binding.fabMyLocation.setOnClickListener { centerOnUser() }

        binding.btnStopNav.setOnClickListener {
            val stopIntent = Intent(this, NavigationForegroundService::class.java).apply {
                action = NavigationForegroundService.ACTION_STOP
            }
            startService(stopIntent)
        }

        binding.switchHud.setOnCheckedChangeListener { _, isChecked ->
            isHudEnabled = isChecked
            binding.cardHud.visibility =
                if (isChecked && NavSessionRepository.navState.value.isNavigating) View.VISIBLE else View.GONE
        }

        binding.switchMapsMirror.isChecked = NavSessionRepository.isGoogleMapsMirrorEnabled
        binding.switchMapsMirror.setOnCheckedChangeListener { _, isChecked ->
            NavSessionRepository.isGoogleMapsMirrorEnabled = isChecked
        }

        binding.switchVoice.isChecked = NavSessionRepository.isVoiceGuidanceEnabled
        binding.switchVoice.setOnCheckedChangeListener { _, isChecked ->
            NavSessionRepository.isVoiceGuidanceEnabled = isChecked
        }

        binding.switchCallerId.isChecked = NavSessionRepository.isCallerIdRelayEnabled
        binding.switchCallerId.setOnCheckedChangeListener { _, isChecked ->
            NavSessionRepository.isCallerIdRelayEnabled = isChecked
        }

        binding.btnHeaderBell.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }
        val openMiFitness = View.OnClickListener {
            val launch = packageManager.getLaunchIntentForPackage("com.xiaomi.wearable")
            if (launch != null) {
                startActivity(launch)
            } else {
                startActivity(
                    Intent(
                        Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=com.xiaomi.wearable")
                    )
                )
            }
        }
        binding.btnOpenMiFitness.setOnClickListener(openMiFitness)
        binding.btnQuickMiFitness.setOnClickListener(openMiFitness)
        binding.cardWatchBadge.setOnClickListener(openMiFitness)
        binding.btnInstallBandRpk.setOnClickListener {
            exportAndOpenMiFitnessForRpk()
        }
        binding.btnPickMiLog.setOnClickListener {
            miLogPickerLauncher.launch(arrayOf("*/*"))
        }
        binding.btnNotifPermission.setOnClickListener {
            startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
        }

        val sendTest = View.OnClickListener {
            watchRelay.sendTestWatchAlert()
            Toast.makeText(
                this,
                "Đã gửi thông báo test! Hãy bật FreeWatchNav trong Mi Fitness -> Thông báo ứng dụng.",
                Toast.LENGTH_LONG
            ).show()
        }
        binding.cardDeviceTest.setOnClickListener(sendTest)
        binding.btnTestWatch.setOnClickListener(sendTest)

        val requestBattery = View.OnClickListener {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                    data = Uri.parse("package:$packageName")
                }
                startActivity(intent)
            } else {
                Toast.makeText(this, "Đã tắt tối ưu pin cho FreeWatchNav!", Toast.LENGTH_SHORT).show()
            }
        }
        binding.cardBattery.setOnClickListener(requestBattery)
        binding.btnBattery.setOnClickListener(requestBattery)
    }

    private fun promptNotificationListenerIfNeeded() {
        val enabled = NotificationManagerCompat.getEnabledListenerPackages(this)
        if (enabled.contains(packageName)) return

        AlertDialog.Builder(this)
            .setTitle("Cấp quyền đọc thông báo")
            .setMessage("FreeWatchNav cần quyền đọc thông báo để tự động lấy chỉ đường từ Google Maps đẩy sang Đồng hồ Mi.")
            .setPositiveButton("Cấp quyền ngay") { _, _ ->
                startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS))
            }
            .setNegativeButton("Để sau", null)
            .show()
    }

    private fun sendWatchConnectedPing() {
        watchRelay.relayTurnToWatch(
            arrowEmoji = "⌚",
            instruction = "FreeWatchNav đã kết nối",
            distanceMeters = 0.0,
            etaText = "Sẵn sàng dẫn đường lên Đồng hồ Mi",
            force = true
        )
    }

    private fun selectProfile(profile: TravelProfile) {
        NavSessionRepository.selectedProfile = profile
        val activeColor = ContextCompat.getColor(this, R.color.primary)
        val inactiveColor = ContextCompat.getColor(this, R.color.text_secondary)

        val map = listOf(
            TravelProfile.MOTORBIKE to binding.chipMotorbike,
            TravelProfile.CAR to binding.chipCar,
            TravelProfile.CYCLING to binding.chipCycling,
            TravelProfile.WALKING to binding.chipWalking
        )
        for ((p, tv) in map) {
            val selected = p == profile
            if (selected) {
                tv.setBackgroundResource(R.drawable.bg_bottom_pill)
                tv.setTextColor(activeColor)
                tv.setTypeface(null, Typeface.BOLD)
            } else {
                tv.background = null
                tv.setTextColor(inactiveColor)
                tv.setTypeface(null, Typeface.NORMAL)
            }
        }
    }

    private fun refreshPermissionBadges() {
        val notifEnabled = NotificationManagerCompat.getEnabledListenerPackages(this).contains(packageName)
        binding.tvNotifPermStatus.text = if (notifEnabled) "Đã bật" else "Chưa bật"
        binding.tvNotifPermStatus.setTextColor(
            ContextCompat.getColor(this, if (notifEnabled) R.color.green_badge else R.color.orange_badge)
        )

        val hasMiFitness = try {
            packageManager.getPackageInfo("com.xiaomi.wearable", 0)
            true
        } catch (_: Exception) {
            false
        }
        val ready = hasMiFitness && notifEnabled
        binding.btnQuickMiFitness.visibility = if (ready) View.GONE else View.VISIBLE
        if (!NavSessionRepository.navState.value.isNavigating) {
            binding.tvWatchStatus.text = if (ready) "Đã kết nối" else "Kết nối Mi Fitness"
        }

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoring = pm.isIgnoringBatteryOptimizations(packageName)
        binding.tvBatteryStatus.text = if (ignoring) "Đã bật" else "Tối ưu ngay"
        binding.tvBatteryStatus.setTextColor(
            ContextCompat.getColor(this, if (ignoring) R.color.green_badge else R.color.primary)
        )
    }

    private fun readMiFitnessLogUri(uri: Uri) {
        try {
            val content = contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }.orEmpty()
            val macMatch = Regex("""([0-9A-Fa-f]{2}(?::[0-9A-Fa-f]{2}){5})""").find(content)
            val msg = if (macMatch != null) {
                "Đã đọc nhật ký Mi Fitness (MAC: ${macMatch.groupValues[1]})"
            } else {
                "Đã đọc tệp nhật ký Mi Fitness (${content.length} ký tự)"
            }
            binding.tvWatchStatus.text = "Đã đọc log Mi"
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        } catch (e: Exception) {
            Toast.makeText(this, "Không đọc được tệp: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun exportAndOpenMiFitnessForRpk() {
        try {
            val dir = File(
                Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS),
                "FreeWatchNav"
            )
            if (!dir.exists()) dir.mkdirs()
            val outFile = File(dir, "freewatchnav.rpk")
            assets.open("freewatchnav.rpk").use { input ->
                outFile.outputStream().use { output ->
                    input.copyTo(output)
                }
            }
            Toast.makeText(
                this,
                "Đã lưu ${outFile.absolutePath}. Trong trình chọn file Mi Fitness chọn FreeWatchNav (.rpk)!",
                Toast.LENGTH_LONG
            ).show()
            packageManager.getLaunchIntentForPackage("com.xiaomi.wearable")?.let {
                startActivity(it)
            }
        } catch (e: Exception) {
            Toast.makeText(this, "Lỗi chuẩn bị .rpk: ${e.message}", Toast.LENGTH_LONG).show()
        }
    }

    private fun centerOnUser() {
        val loc = getBestLastLocation()
        if (loc != null) {
            binding.mapView.controller.animateTo(GeoPoint(loc.latitude, loc.longitude))
            binding.mapView.controller.setZoom(16.5)
        } else {
            Toast.makeText(this, "Đang tìm tín hiệu GPS...", Toast.LENGTH_SHORT).show()
        }
    }

    private fun performSearch(rawQuery: String, isMapTab: Boolean) {
        val query = rawQuery.trim()
        if (query.isBlank()) return

        binding.btnSearch.isEnabled = false
        binding.btnMapSearch.isEnabled = false
        lifecycleScope.launch {
            val results = OsmRoutingClient.searchPlace(query)
            binding.btnSearch.isEnabled = true
            binding.btnMapSearch.isEnabled = true
            renderSearchResults(results, isMapTab)
        }
    }

    private fun renderSearchResults(results: List<SearchResult>, isMapTab: Boolean) {
        val container = if (isMapTab) binding.llMapSearchResults else binding.llSearchResults
        container.removeAllViews()
        if (results.isEmpty()) {
            container.visibility = View.GONE
            Toast.makeText(this, "Không tìm thấy địa điểm", Toast.LENGTH_SHORT).show()
            return
        }

        container.visibility = View.VISIBLE
        for (item in results) {
            val tv = TextView(this).apply {
                text = "📍 ${item.displayName}"
                setTextColor(ContextCompat.getColor(this@MainActivity, R.color.text_primary))
                textSize = 13f
                setPadding(16, 18, 16, 18)
                setBackgroundResource(R.drawable.bg_search_pill)
                setOnClickListener {
                    container.visibility = View.GONE
                    startRouteTo(item)
                }
            }
            container.addView(tv)
        }
    }

    private fun handleIncomingIntent(intent: Intent?) {
        val raw = intent?.getStringExtra(EXTRA_INCOMING_QUERY) ?: return
        intent.removeExtra(EXTRA_INCOMING_QUERY)
        Toast.makeText(this, "Đang xử lý điểm đến từ Google Maps...", Toast.LENGTH_SHORT).show()
        lifecycleScope.launch {
            val resolved = OsmRoutingClient.resolveGoogleMapsInput(raw)
            if (resolved != null) {
                startRouteTo(resolved)
            } else {
                Toast.makeText(this@MainActivity, "Không đọc được tọa độ từ link", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun startRouteTo(dest: SearchResult) {
        if (!hasLocationPermission()) {
            requestNeededPermissions()
            return
        }
        val startLoc = getBestLastLocation()
        if (startLoc == null) {
            Toast.makeText(this, "Chưa lấy được vị trí GPS hiện tại, vui lòng thử lại", Toast.LENGTH_LONG).show()
            return
        }

        lifecycleScope.launch {
            val route = OsmRoutingClient.fetchRoute(
                startLat = startLoc.latitude,
                startLon = startLoc.longitude,
                endLat = dest.lat,
                endLon = dest.lon,
                profile = NavSessionRepository.selectedProfile,
                destinationName = dest.displayName
            )

            if (route == null) {
                Toast.makeText(this@MainActivity, "Không tìm được tuyến đường", Toast.LENGTH_LONG).show()
                return@launch
            }

            NavSessionRepository.activeRoute = route
            drawRouteOnMap(route.points, dest)
            selectTab(1)

            val serviceIntent = Intent(this@MainActivity, NavigationForegroundService::class.java).apply {
                action = NavigationForegroundService.ACTION_START
            }
            ContextCompat.startForegroundService(this@MainActivity, serviceIntent)
        }
    }

    private fun drawRouteOnMap(points: List<GeoPoint>, dest: SearchResult) {
        routePolyline?.let { binding.mapView.overlays.remove(it) }
        destMarker?.let { binding.mapView.overlays.remove(it) }

        val line = Polyline().apply {
            setPoints(points)
            outlinePaint.color = Color.parseColor("#0066FF")
            outlinePaint.strokeWidth = 12f
        }
        val marker = Marker(binding.mapView).apply {
            position = GeoPoint(dest.lat, dest.lon)
            title = dest.displayName
        }

        binding.mapView.overlays.add(line)
        binding.mapView.overlays.add(marker)
        routePolyline = line
        destMarker = marker
        binding.mapView.invalidate()

        if (points.size >= 2) {
            val box = BoundingBox.fromGeoPoints(points)
            binding.mapView.post {
                binding.mapView.zoomToBoundingBox(box, true, 90)
            }
        }
    }

    private fun observeNavState() {
        lifecycleScope.launch {
            NavSessionRepository.navState.collect { state ->
                renderNavHud(state)
            }
        }
    }

    private fun renderNavHud(state: NavState) {
        if (!state.isNavigating) {
            binding.cardHud.visibility = View.GONE
            binding.cardTripSummary.visibility = View.GONE
            binding.cardMapSearch.visibility = View.VISIBLE
            binding.llWatchLiveOverlay.visibility = View.GONE
            binding.tvWatchStatus.text = "Kết nối Mi Fitness"
            return
        }

        binding.cardMapSearch.visibility = View.GONE
        binding.llMapSearchResults.visibility = View.GONE

        val distText = WatchRelayManager.formatDistance(state.distanceToTurnMeters)
        val etaMin = (state.remainingDurationSeconds / 60.0).roundToInt().coerceAtLeast(1)
        val remText = WatchRelayManager.formatDistance(state.remainingDistanceMeters)

        binding.tvWatchStatus.text = "Đang dẫn"
        binding.llWatchLiveOverlay.visibility = View.VISIBLE
        binding.tvWatchLiveTitle.text = "${state.arrowEmoji} $distText"
        binding.tvWatchLiveSub.text = state.instruction

        binding.cardHud.visibility = if (isHudEnabled) View.VISIBLE else View.GONE
        binding.tvHudArrow.text = state.arrowEmoji
        binding.tvHudDistance.text = distText
        binding.tvHudInstruction.text = state.instruction
        binding.tvHudMeta.text = "Còn $remText • $etaMin phút • ${state.speedKmh} km/h"

        binding.cardTripSummary.visibility = View.VISIBLE
        binding.tvTripDest.text = state.destinationName
        binding.tvTripEta.text = "$etaMin phút • $remText"
        binding.tvTripSpeed.text = "${state.speedKmh} km/h"
    }

    @SuppressLint("MissingPermission")
    private fun getBestLastLocation(): Location? {
        if (!hasLocationPermission()) return null
        val lm = getSystemService(Context.LOCATION_SERVICE) as LocationManager
        val gps = lm.getLastKnownLocation(LocationManager.GPS_PROVIDER)
        val net = lm.getLastKnownLocation(LocationManager.NETWORK_PROVIDER)
        return when {
            gps != null && net != null -> if (gps.time >= net.time) gps else net
            gps != null -> gps
            else -> net
        }
    }

    private fun hasLocationPermission(): Boolean {
        return ContextCompat.checkSelfPermission(
            this,
            Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    private fun requestNeededPermissions() {
        val perms = mutableListOf(
            Manifest.permission.ACCESS_FINE_LOCATION,
            Manifest.permission.ACCESS_COARSE_LOCATION
        )
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            perms.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        val missing = perms.filter {
            ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED
        }
        if (missing.isNotEmpty()) {
            permissionLauncher.launch(missing.toTypedArray())
        }
    }

    override fun onResume() {
        super.onResume()
        binding.mapView.onResume()
        refreshPermissionBadges()
    }

    override fun onPause() {
        super.onPause()
        binding.mapView.onPause()
    }
}
