package kelompok.satu.kopiinggil

import android.Manifest
import android.annotation.SuppressLint
import android.content.pm.PackageManager
import android.graphics.Color
import android.location.Location
import android.location.LocationManager
import android.os.Bundle
import android.util.Log
import android.view.View
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.double
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.osmdroid.config.Configuration
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.BoundingBox
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import org.osmdroid.views.overlay.Polygon
import org.osmdroid.views.overlay.Polyline
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale

// Lokasi kafe dengan OpenStreetMaps (osmdroid):
// - Marker lokasi kafe, Polygon area layanan, MyLocation (posisi pelanggan)
// - Routing jalan dari OSRM, digambar sebagai Polyline, lengkap dengan jarak & estimasi waktu.
class LokasiKafeActivity : AppCompatActivity() {

    private lateinit var map: MapView
    private lateinit var tvInfo: TextView
    private var myLocationOverlay: MyLocationNewOverlay? = null
    private var routeLine: Polyline? = null
    private var userMarker: Marker? = null

    private val locationPermission = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions(),
    ) { result ->
        if (result.values.any { it }) {
            enableMyLocation()
            showRoute()
        } else {
            tvInfo.setText(R.string.map_location_denied)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // osmdroid wajib punya User-Agent sesuai kebijakan server tile OpenStreetMap; cache disimpan di folder aplikasi.
        Configuration.getInstance().apply {
            userAgentValue = packageName
            osmdroidBasePath = File(cacheDir, "osmdroid")
            osmdroidTileCache = File(osmdroidBasePath, "tiles")
        }
        setContentView(R.layout.activity_lokasi_kafe)
        applyEdgeToEdge(R.id.main)

        map = findViewById(R.id.mapView)
        tvInfo = findViewById(R.id.tvMapInfo)
        findViewById<TextView>(R.id.tvCafeAddress).text = CafeLocation.ADDRESS
        findViewById<View>(R.id.btnMapBack).setOnClickListener { finish() }
        findViewById<View>(R.id.btnRoute).setOnClickListener { requestRoute() }
        findViewById<View>(R.id.btnFocusCafe).setOnClickListener {
            map.controller.animateTo(CafeLocation.point, 16.5, 600L)
        }

        setupMap()
    }

    private fun setupMap() {
        map.setTileSource(TileSourceFactory.MAPNIK)
        map.setMultiTouchControls(true)
        map.zoomController.setVisibility(org.osmdroid.views.CustomZoomButtonsController.Visibility.SHOW_AND_FADEOUT)
        map.controller.setZoom(15.0)
        map.controller.setCenter(CafeLocation.point)

        // Polygon: area layanan (lingkaran radius CafeLocation.SERVICE_RADIUS_M)
        val area = Polygon(map).apply {
            points = Polygon.pointsAsCircle(CafeLocation.point, CafeLocation.SERVICE_RADIUS_M)
            fillPaint.color = Color.argb(40, 168, 83, 17)
            outlinePaint.color = Color.rgb(168, 83, 17)
            outlinePaint.strokeWidth = 4f
            title = getString(R.string.map_service_area, CafeLocation.SERVICE_RADIUS_M / 1000.0)
        }
        map.overlays.add(area)

        // Marker kafe
        val cafe = Marker(map).apply {
            position = CafeLocation.point
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
            title = CafeLocation.NAME
            snippet = CafeLocation.ADDRESS
            icon = ContextCompat.getDrawable(this@LokasiKafeActivity, R.drawable.ic_map_pin_cafe)
        }
        map.overlays.add(cafe)
        cafe.showInfoWindow()

        if (hasLocationPermission()) enableMyLocation()
    }

    private fun hasLocationPermission() =
        ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED

    private fun enableMyLocation() {
        if (myLocationOverlay != null) return
        myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), map).apply {
            enableMyLocation()
            map.overlays.add(this)
        }
    }

    private fun requestRoute() {
        if (hasLocationPermission()) {
            enableMyLocation()
            showRoute()
        } else {
            locationPermission.launch(
                arrayOf(Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION),
            )
        }
    }

    @SuppressLint("MissingPermission")
    private fun currentLocation(): GeoPoint? {
        myLocationOverlay?.myLocation?.let { return GeoPoint(it.latitude, it.longitude) }
        val lm = getSystemService(LOCATION_SERVICE) as LocationManager
        val best = lm.getProviders(true)
            .mapNotNull { runCatching { lm.getLastKnownLocation(it) }.getOrNull() }
            .maxByOrNull(Location::getTime)
        return best?.let { GeoPoint(it.latitude, it.longitude) }
    }

    private fun showRoute() {
        val start = currentLocation()
        if (start == null) {
            tvInfo.setText(R.string.map_location_waiting)
            // Lokasi pertama belum tersedia: coba lagi saat GPS mendapat posisi.
            myLocationOverlay?.runOnFirstFix { runOnUiThread { if (!isFinishing) showRoute() } }
            return
        }
        tvInfo.setText(R.string.map_route_loading)
        findViewById<View>(R.id.btnRoute).isEnabled = false
        lifecycleScope.launch {
            try {
                val route = fetchRoute(start, CafeLocation.point)
                drawRoute(start, route)
            } catch (e: Exception) {
                Log.w(TAG, "Rute gagal dimuat", e)
                tvInfo.setText(R.string.map_route_failed)
                Toast.makeText(this@LokasiKafeActivity, R.string.map_route_failed, Toast.LENGTH_LONG).show()
            } finally {
                findViewById<View>(R.id.btnRoute).isEnabled = true
            }
        }
    }

    private fun drawRoute(start: GeoPoint, route: Route) {
        routeLine?.let(map.overlays::remove)
        userMarker?.let(map.overlays::remove)

        routeLine = Polyline(map).apply {
            setPoints(route.points)
            outlinePaint.color = Color.rgb(37, 99, 235)
            outlinePaint.strokeWidth = 12f
            outlinePaint.strokeCap = android.graphics.Paint.Cap.ROUND
            title = getString(R.string.map_route_title)
        }
        map.overlays.add(1, routeLine) // di bawah marker

        userMarker = Marker(map).apply {
            position = start
            setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_CENTER)
            title = getString(R.string.map_you_are_here)
            icon = ContextCompat.getDrawable(this@LokasiKafeActivity, R.drawable.ic_map_dot_user)
        }
        map.overlays.add(userMarker)

        val km = route.distanceM / 1000.0
        val minutes = Math.round(route.durationS / 60.0).coerceAtLeast(1)
        val inArea = CafeLocation.distanceMeters(start) <= CafeLocation.SERVICE_RADIUS_M
        tvInfo.text = getString(
            R.string.map_route_info,
            String.format(Locale("id", "ID"), "%.1f", km),
            minutes,
            getString(if (inArea) R.string.map_inside_area else R.string.map_outside_area),
        )

        map.post {
            map.zoomToBoundingBox(BoundingBox.fromGeoPointsSafe(route.points + CafeLocation.point + start).increaseByScale(1.3f), true)
        }
        map.invalidate()
    }

    private data class Route(val points: List<GeoPoint>, val distanceM: Double, val durationS: Double)

    // OSRM (Open Source Routing Machine) memakai data jalan OpenStreetMap. Dijalankan di Dispatchers.IO.
    private suspend fun fetchRoute(from: GeoPoint, to: GeoPoint): Route = withContext(Dispatchers.IO) {
        val url = URL(
            "https://router.project-osrm.org/route/v1/driving/" +
                "${from.longitude},${from.latitude};${to.longitude},${to.latitude}?overview=full&geometries=geojson",
        )
        val conn = (url.openConnection() as HttpURLConnection).apply {
            connectTimeout = 8000
            readTimeout = 15000
            setRequestProperty("User-Agent", packageName)
        }
        try {
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val root = Json.parseToJsonElement(body).jsonObject
            require(root["code"]?.jsonPrimitive?.content == "Ok") { "OSRM: ${root["code"]}" }
            val first = root["routes"]!!.jsonArray.first().jsonObject
            val coords = first["geometry"]!!.jsonObject["coordinates"]!!.jsonArray.map { c ->
                val pair = c.jsonArray
                GeoPoint(pair[1].jsonPrimitive.double, pair[0].jsonPrimitive.double)
            }
            Route(coords, first["distance"]!!.jsonPrimitive.double, first["duration"]!!.jsonPrimitive.double)
        } finally {
            conn.disconnect()
        }
    }

    override fun onResume() {
        super.onResume()
        map.onResume()
        myLocationOverlay?.enableMyLocation()
    }

    override fun onPause() {
        myLocationOverlay?.disableMyLocation()
        map.onPause()
        super.onPause()
    }

    companion object {
        private const val TAG = "LokasiKafe"
    }
}

// Ubah koordinat & alamat di sini sesuai lokasi kafe yang sebenarnya.
object CafeLocation {
    const val NAME = "NGOPI · Kopi Inggil"
    const val ADDRESS = "Kota Kediri, Jawa Timur"
    const val LAT = -7.8166
    const val LON = 112.0113
    const val SERVICE_RADIUS_M = 1500.0
    val point: GeoPoint get() = GeoPoint(LAT, LON)

    fun distanceMeters(p: GeoPoint): Double = point.distanceToAsDouble(p)
}
