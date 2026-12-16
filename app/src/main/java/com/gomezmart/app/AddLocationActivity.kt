package com.gomezmart.app

import android.Manifest
import android.content.pm.PackageManager
import android.location.LocationManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import androidx.core.app.ActivityCompat
import androidx.lifecycle.lifecycleScope
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.UserLocation
import com.gomezmart.app.databinding.ActivityAddLocationBinding
import com.gomezmart.app.util.AppLocationEngine
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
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
import java.util.UUID
import com.gomezmart.app.util.tr

class AddLocationActivity : BaseActivity() {

    private lateinit var binding: ActivityAddLocationBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private var myLocationOverlay: MyLocationNewOverlay? = null

    private val geocodeHandler = Handler(Looper.getMainLooper())
    private var geocodeRunnable: Runnable? = null
    private var geocodeJob: Job? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // Inicialización vital para OpenStreetMap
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
            Log.e("AddLocation", "Error OSM config: ${e.message}")
        }

        binding = ActivityAddLocationBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para que los botones superiores e inferiores no choquen con las barras del sistema
        applyWindowInsetsMargins(binding.btnBackAddLocation, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.btnToggleMapType, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(binding.cardLocationInputs, applyTop = false, applyBottom = true)

        setupMap()
        setupListeners()
        centerOnMyLocationFresh(requestPermissionIfNeeded = false)
    }

    private fun hasLocationPermission(): Boolean {
        return AppLocationEngine.hasAnyLocationPermission(this)
    }

    private fun setupMap() {
        binding.map.apply {
            setTileSource(TileSourceFactory.MAPNIK)
            setMultiTouchControls(true)
            zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
            isTilesScaledToDpi = true
            minZoomLevel = 3.0
            maxZoomLevel = 20.0
        }

        val mapController = binding.map.controller
        val (centerLat, centerLng) = AppLocationEngine.getInitialMapCenter(this)
        mapController.setZoom(15.0)
        mapController.setCenter(GeoPoint(centerLat, centerLng))

        // Configurar capa de ubicación real con mayor precisión
        val provider = GpsMyLocationProvider(this)
        provider.addLocationSource(LocationManager.GPS_PROVIDER)
        provider.addLocationSource(LocationManager.NETWORK_PROVIDER)

        myLocationOverlay = MyLocationNewOverlay(provider, binding.map)
        myLocationOverlay?.setDrawAccuracyEnabled(true)
        binding.map.overlays.add(myLocationOverlay)

        if (hasLocationPermission()) {
            try {
                myLocationOverlay?.enableMyLocation()
            } catch (e: Exception) {
                Log.e("AddLocation", "Error enableMyLocation: ${e.message}")
            }
        }

        binding.map.addMapListener(object : MapListener {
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
        binding.btnBackAddLocation.setOnClickListener { finish() }

        binding.btnToggleMapType.setOnClickListener {
            if (binding.map.tileProvider.tileSource == TileSourceFactory.MAPNIK) {
                binding.map.setTileSource(TileSourceFactory.USGS_SAT)
                Toast.makeText(this, tr(R.string.c_vista_satelital), Toast.LENGTH_SHORT).show()
            } else {
                binding.map.setTileSource(TileSourceFactory.MAPNIK)
                Toast.makeText(this, tr(R.string.c_vista_normal), Toast.LENGTH_SHORT).show()
            }
        }

        binding.btnMyLocation.setOnClickListener {
            centerOnMyLocationFresh(requestPermissionIfNeeded = true)
        }

        binding.btnSaveLocation.setOnClickListener {
            saveLocation()
        }
    }

    private fun centerOnMyLocationFresh(requestPermissionIfNeeded: Boolean = true) {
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
            } else {
                // Sin permiso GPS, centrar en la ciudad/país real detectado por red en cualquier parte del mundo
                lifecycleScope.launch {
                    val general = AppLocationEngine.resolveGeneralLocation(this@AddLocationActivity)
                    if (!isFinishing && !isDestroyed && general.hasCoordinates) {
                        val pt = GeoPoint(general.lat, general.lng)
                        binding.map.controller.animateTo(pt)
                        binding.map.controller.setZoom(13.5)
                        reverseGeocode(pt)
                    }
                }
            }
            return
        }

        try {
            myLocationOverlay?.enableMyLocation()
        } catch (e: Exception) {
            Log.e("AddLocation", "Error enableMyLocation: ${e.message}")
        }

        lifecycleScope.launch {
            val resolved = AppLocationEngine.resolvePreciseGpsLocation(this@AddLocationActivity)
            if (isFinishing || isDestroyed) return@launch
            if (resolved != null && resolved.hasCoordinates) {
                val pt = GeoPoint(resolved.lat, resolved.lng)
                val zoom = if (resolved.isPrecise) 17.5 else 13.5
                binding.map.controller.animateTo(pt)
                binding.map.controller.setZoom(zoom)
                if (resolved.address.isNotEmpty()) {
                    binding.etLocationAddress.setText(resolved.address)
                } else {
                    reverseGeocode(pt)
                }
            } else {
                val overlayLoc = myLocationOverlay?.myLocation
                if (overlayLoc != null) {
                    binding.map.controller.animateTo(overlayLoc)
                    binding.map.controller.setZoom(17.5)
                    reverseGeocode(overlayLoc)
                }
            }
        }
    }

    private fun scheduleGeocoding() {
        geocodeRunnable?.let { geocodeHandler.removeCallbacks(it) }
        geocodeRunnable = Runnable {
            val center = binding.map.mapCenter
            if (center != null) {
                reverseGeocode(GeoPoint(center.latitude, center.longitude))
            }
        }
        geocodeHandler.postDelayed(geocodeRunnable!!, 900)
    }

    private fun reverseGeocode(geoPoint: GeoPoint) {
        geocodeJob?.cancel()
        geocodeJob = lifecycleScope.launch {
            try {
                val resolved = AppLocationEngine.reverseGeocodeToLocation(
                    context = this@AddLocationActivity,
                    lat = geoPoint.latitude,
                    lng = geoPoint.longitude,
                    accuracyMode = AppLocationEngine.ACCURACY_PRECISE,
                    source = AppLocationEngine.SOURCE_SAVED_ADDRESS
                )
                if (!isFinishing && !isDestroyed) {
                    val label = resolved.address.ifEmpty { resolved.formattedLabel() }
                    if (label.isNotEmpty()) {
                        binding.etLocationAddress.setText(label)
                    }
                }
            } catch (e: Exception) {
                Log.e("AddLocation", "Error Geocoder: ${e.message}")
            }
        }
    }

    private fun saveLocation() {
        if (requireLoginForGuest(tr(R.string.c_guardar_una_direccion_en_tu_cuenta))) return
        val userId = auth.currentUser?.uid
        if (userId.isNullOrEmpty()) {
            Toast.makeText(this, tr(R.string.c_usuario_no_autenticado), Toast.LENGTH_SHORT).show()
            return
        }
        val title = binding.etLocationTitle.text.toString().trim()
        val address = binding.etLocationAddress.text.toString().trim()
        val reference = binding.etLocationReference.text.toString().trim()
        val center = binding.map.mapCenter
        if (center == null) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_obtener_la_posicion), Toast.LENGTH_SHORT).show()
            return
        }
        val lat = center.latitude
        val lng = center.longitude

        if (title.isEmpty() || address.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_completa_el_titulo_y_la_direccion), Toast.LENGTH_SHORT).show()
            return
        }

        lifecycleScope.launch {
            try {
                // Verificar si es la primera ubicación del usuario para marcarla como principal
                val existingLocs = db.collection("users").document(userId).collection("locations").get().await()
                val isFirst = existingLocs.isEmpty

                val resolved = AppLocationEngine.reverseGeocodeToLocation(
                    context = this@AddLocationActivity,
                    lat = lat,
                    lng = lng,
                    fallbackAddress = address,
                    accuracyMode = AppLocationEngine.ACCURACY_PRECISE,
                    source = AppLocationEngine.SOURCE_SAVED_ADDRESS
                )

                val locationId = UUID.randomUUID().toString()
                val userLocation = UserLocation(
                    id = locationId,
                    title = title,
                    address = address,
                    reference = reference,
                    latitude = lat,
                    longitude = lng,
                    isDefault = isFirst
                )

                db.collection("users").document(userId).collection("locations").document(locationId)
                    .set(userLocation).await()

                if (isFirst) {
                    AppLocationEngine.saveLocation(
                        this@AddLocationActivity,
                        resolved.copy(address = address)
                    )
                }

                Toast.makeText(this@AddLocationActivity, tr(R.string.c_ubicacion_guardada_con_exito), Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@AddLocationActivity, tr(R.string.c_error_al_guardar_en_la_nube), Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onResume() {
        super.onResume()
        binding.map.onResume()
        if (hasLocationPermission()) {
            try {
                myLocationOverlay?.enableMyLocation()
            } catch (e: Exception) {
                Log.e("AddLocation", "Error onResume enableMyLocation: ${e.message}")
            }
        }
    }

    override fun onPause() {
        super.onPause()
        binding.map.onPause()
        try {
            myLocationOverlay?.disableMyLocation()
        } catch (e: Exception) {
            Log.e("AddLocation", "Error onPause disableMyLocation: ${e.message}")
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
            } catch (e: Exception) {
                Log.e("AddLocation", "Error onRequestPermissionsResult enableMyLocation: ${e.message}")
            }
            centerOnMyLocationFresh(requestPermissionIfNeeded = false)
        }
    }
}
