package com.gomezmart.app

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.databinding.ActivityBusinessMapSelectorBinding
import com.gomezmart.app.util.AppLocationEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import org.osmdroid.config.Configuration
import org.osmdroid.events.MapListener
import org.osmdroid.events.ScrollEvent
import org.osmdroid.events.ZoomEvent
import org.osmdroid.tileprovider.tilesource.TileSourceFactory
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.overlay.mylocation.GpsMyLocationProvider
import org.osmdroid.views.overlay.mylocation.MyLocationNewOverlay
import java.io.File
import com.gomezmart.app.util.tr

class BusinessMapSelectorActivity : BaseActivity() {

    private lateinit var binding: ActivityBusinessMapSelectorBinding
    private var myLocationOverlay: MyLocationNewOverlay? = null

    private val geocodeHandler = Handler(Looper.getMainLooper())
    private var geocodeRunnable: Runnable? = null
    private var geocodeJob: Job? = null

    private var selectedLat = 0.0
    private var selectedLng = 0.0
    private var selectedAddress = ""
    private var selectedCity = ""
    private var selectedRegion = ""
    private var selectedCountry = ""
    private var selectedCountryCode = ""
    private var selectedPostalCode = ""

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Cargar configuración de osmdroid antes del layout
        try {
            val osmConfig = Configuration.getInstance()
            osmConfig.userAgentValue = packageName
            val basePath = File(cacheDir, "osmdroid")
            if (!basePath.exists()) basePath.mkdirs()
            osmConfig.osmdroidBasePath = basePath
            val tilePath = File(basePath, "tiles")
            if (!tilePath.exists()) tilePath.mkdirs()
            osmConfig.osmdroidTileCache = tilePath
        } catch (e: Exception) {
            Log.e("BusinessMapSelector", "Error OSM config: ${e.message}")
        }

        binding = ActivityBusinessMapSelectorBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para que los botones y tarjetas no choquen con las barras del sistema
        applyWindowInsetsMargins(binding.btnBackSelector, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.btnSelectorMyLocation, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.cardSelectorFooter, applyTop = false, applyBottom = true)

        setupMap()
        setupListeners()
    }

    private fun hasLocationPermission(): Boolean {
        return AppLocationEngine.hasAnyLocationPermission(this)
    }

    private fun setupMap() {
        binding.mapSelector.apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)

            // Mejorar la fluidez del mapa
            isTilesScaledToDpi = true
            setFlingEnabled(true)
            minZoomLevel = 3.0
            maxZoomLevel = 20.0
            setHasTransientState(true)
        }

        val initialLat = intent.getDoubleExtra("INITIAL_LAT", 0.0)
        val initialLng = intent.getDoubleExtra("INITIAL_LNG", 0.0)
        val hasInitialPin = initialLat != 0.0 || initialLng != 0.0

        val mapController = binding.mapSelector.controller
        if (hasInitialPin) {
            val startPoint = GeoPoint(initialLat, initialLng)
            mapController.setZoom(17.5)
            mapController.setCenter(startPoint)
            selectedLat = initialLat
            selectedLng = initialLng
            reverseGeocode(startPoint)
        } else {
            val (centerLat, centerLng) = AppLocationEngine.getInitialMapCenter(this)
            val startPoint = GeoPoint(centerLat, centerLng)
            mapController.setZoom(14.5)
            mapController.setCenter(startPoint)
            selectedLat = centerLat
            selectedLng = centerLng
            reverseGeocode(startPoint)
        }

        myLocationOverlay = MyLocationNewOverlay(GpsMyLocationProvider(this), binding.mapSelector)
        if (hasLocationPermission()) {
            try {
                myLocationOverlay?.enableMyLocation()
            } catch (e: Exception) {
                Log.e("BusinessMapSelector", "Error enableMyLocation: ${e.message}")
            }
        }
        binding.mapSelector.overlays.add(myLocationOverlay)

        // Si no se pasó un pin inicial, intentar centrar automáticamente en la ubicación del usuario
        if (!hasInitialPin) {
            if (hasLocationPermission()) {
                centerOnMyLocation(requestPermissionIfNeeded = false)
            } else {
                // Sin permiso GPS, al menos centrar en la ciudad/país general detectado en cualquier país
                lifecycleScope.launch {
                    val general = AppLocationEngine.resolveGeneralLocation(this@BusinessMapSelectorActivity)
                    if (!isFinishing && !isDestroyed && general.hasCoordinates) {
                        val pt = GeoPoint(general.lat, general.lng)
                        binding.mapSelector.controller.animateTo(pt)
                        binding.mapSelector.controller.setZoom(13.5)
                        applyResolvedFields(general)
                    }
                }
            }
        }

        binding.mapSelector.addMapListener(object : MapListener {
            override fun onScroll(event: ScrollEvent?): Boolean {
                scheduleGeocoding()
                return true
            }

            override fun onZoom(event: ZoomEvent?): Boolean {
                scheduleGeocoding()
                return true
            }
        })
    }

    private fun setupListeners() {
        binding.btnBackSelector.setOnClickListener { finish() }

        binding.btnSelectorMyLocation.setOnClickListener {
            centerOnMyLocation(requestPermissionIfNeeded = true)
        }

        binding.btnConfirmSelector.setOnClickListener {
            if (selectedLat == 0.0 && selectedLng == 0.0) {
                val center = binding.mapSelector.mapCenter
                if (center != null && (center.latitude != 0.0 || center.longitude != 0.0)) {
                    selectedLat = center.latitude
                    selectedLng = center.longitude
                } else {
                    Toast.makeText(this, tr(R.string.c_por_favor_selecciona_una_ubicacion_en), Toast.LENGTH_SHORT).show()
                    return@setOnClickListener
                }
            }
            val data = Intent().apply {
                putExtra("LAT", selectedLat)
                putExtra("LNG", selectedLng)
                putExtra("ADDRESS", selectedAddress)
                putExtra("CITY", selectedCity)
                putExtra("REGION", selectedRegion)
                putExtra("COUNTRY", selectedCountry)
                putExtra("COUNTRY_CODE", selectedCountryCode)
                putExtra("POSTAL_CODE", selectedPostalCode)
            }
            setResult(RESULT_OK, data)
            finish()
        }
    }

    private fun centerOnMyLocation(requestPermissionIfNeeded: Boolean = true) {
        if (!hasLocationPermission()) {
            if (requestPermissionIfNeeded) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(
                        Manifest.permission.ACCESS_FINE_LOCATION,
                        Manifest.permission.ACCESS_COARSE_LOCATION
                    ),
                    101
                )
            }
            return
        }

        try {
            myLocationOverlay?.enableMyLocation()
        } catch (e: Exception) {
            Log.e("BusinessMapSelector", "Error enableMyLocation: ${e.message}")
        }

        lifecycleScope.launch {
            val resolved = AppLocationEngine.resolvePreciseGpsLocation(this@BusinessMapSelectorActivity)
            if (isFinishing || isDestroyed) return@launch
            if (resolved != null && resolved.hasCoordinates) {
                val pt = GeoPoint(resolved.lat, resolved.lng)
                val zoom = if (resolved.isPrecise) 17.5 else 13.5
                binding.mapSelector.controller.animateTo(pt)
                binding.mapSelector.controller.setZoom(zoom)
                applyResolvedFields(resolved)
                if (resolved.address.isEmpty()) {
                    reverseGeocode(pt)
                }
            } else {
                val overlayLoc = myLocationOverlay?.myLocation
                if (overlayLoc != null) {
                    binding.mapSelector.controller.animateTo(overlayLoc)
                    binding.mapSelector.controller.setZoom(17.5)
                    selectedLat = overlayLoc.latitude
                    selectedLng = overlayLoc.longitude
                    reverseGeocode(overlayLoc)
                } else if (requestPermissionIfNeeded) {
                    Toast.makeText(
                        this@BusinessMapSelectorActivity,
                        tr(R.string.c_no_se_pudo_obtener_senal_gps),
                        Toast.LENGTH_SHORT
                    ).show()
                }
            }
        }
    }

    private fun applyResolvedFields(loc: AppLocationEngine.ResolvedUserLocation) {
        selectedLat = loc.lat
        selectedLng = loc.lng
        selectedCity = loc.cleanCity
        selectedRegion = loc.region
        selectedCountry = loc.resolvedCountryName
        selectedCountryCode = loc.resolvedCountryCode
        selectedPostalCode = loc.postalCode
        selectedAddress = loc.address.ifEmpty { loc.formattedLabel() }
        if (!isFinishing && !isDestroyed) {
            binding.tvSelectedAddress.text = selectedAddress
        }
    }

    private fun scheduleGeocoding() {
        geocodeRunnable?.let { geocodeHandler.removeCallbacks(it) }
        geocodeRunnable = Runnable {
            val center = binding.mapSelector.mapCenter
            if (center != null) {
                selectedLat = center.latitude
                selectedLng = center.longitude
                reverseGeocode(GeoPoint(center.latitude, center.longitude))
            }
        }
        geocodeHandler.postDelayed(geocodeRunnable!!, 550)
    }

    private fun reverseGeocode(geoPoint: GeoPoint) {
        geocodeJob?.cancel()
        geocodeJob = lifecycleScope.launch {
            try {
                val resolved = AppLocationEngine.reverseGeocodeToLocation(
                    context = this@BusinessMapSelectorActivity,
                    lat = geoPoint.latitude,
                    lng = geoPoint.longitude,
                    accuracyMode = AppLocationEngine.ACCURACY_PRECISE,
                    source = AppLocationEngine.SOURCE_GPS
                )
                if (!isFinishing && !isDestroyed) {
                    applyResolvedFields(resolved)
                }
            } catch (_: Exception) {
                if (!isFinishing && !isDestroyed) {
                    val fallbackText = String.format(
                        java.util.Locale.getDefault(),
                        tr(R.string.c_ubicacion_seleccionada_4f_4f),
                        geoPoint.latitude,
                        geoPoint.longitude
                    )
                    binding.tvSelectedAddress.text = fallbackText
                }
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.mapSelector.onResume()
        if (hasLocationPermission()) {
            try {
                myLocationOverlay?.enableMyLocation()
            } catch (e: Exception) {
                Log.e("BusinessMapSelector", "Error onResume enableMyLocation: ${e.message}")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        binding.mapSelector.onPause()
        try {
            myLocationOverlay?.disableMyLocation()
        } catch (e: Exception) {
            Log.e("BusinessMapSelector", "Error onPause disableMyLocation: ${e.message}")
        }
    }

    override fun onDestroy() {
        geocodeRunnable?.let { geocodeHandler.removeCallbacks(it) }
        geocodeJob?.cancel()
        super.onDestroy()
    }

    override fun onRequestPermissionsResult(
        requestCode: Int,
        permissions: Array<out String>,
        grantResults: IntArray
    ) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode == 101 && grantResults.any { it == PackageManager.PERMISSION_GRANTED }) {
            try {
                myLocationOverlay?.enableMyLocation()
            } catch (_: Exception) {
            }
            centerOnMyLocation(requestPermissionIfNeeded = false)
        }
    }
}
