package com.gomezmart.app.util

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.location.Address
import android.location.Geocoder
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.telephony.TelephonyManager
import android.util.Log
import androidx.core.content.ContextCompat
import com.google.android.gms.location.CurrentLocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.Locale
import kotlin.coroutines.resume

/**
 * Motor Unificado de Ubicación para todo GoMezMart / Nexur
 * (Comprador, Productos, Hoteles, Préstamos, Entregas y Mapas).
 *
 * Separa limpiamente dos niveles:
 * 1. UBICACIÓN GENERAL (`APPROXIMATE`): País, región y ciudad automática en cualquier país del mundo
 *    (vía Cloud Function `resolveApproximateLocation` -> SIM/Red -> Locale) sin requerir permiso GPS.
 * 2. UBICACIÓN PRECISA (`PRECISE`): GPS exacto o dirección con pin en mapa para entregas, distancias
 *    reales en km y ubicación de negocios en el mapa.
 */
object AppLocationEngine {

    private const val TAG = "AppLocationEngine"
    private const val PREFS_NAME = "BuyerPrefs"
    private const val APPROX_LOCATION_URL =
        "https://us-central1-naxor-9d571.cloudfunctions.net/resolveApproximateLocation"

    const val ACCURACY_PRECISE = "PRECISE"
    const val ACCURACY_APPROXIMATE = "APPROXIMATE"

    const val SOURCE_GPS = "GPS"
    const val SOURCE_SAVED_ADDRESS = "SAVED_ADDRESS"
    const val SOURCE_NETWORK_IP = "NETWORK_IP"
    const val SOURCE_DEVICE_LOCALE = "DEVICE_LOCALE"

    private const val GENERAL_CACHE_TTL_MS = 30L * 60L * 1000L // 30 min
    private const val LOCATION_SCHEMA_VERSION = 2
    private const val MAX_GEOIP_ENRICH_DISTANCE_KM = 50.0

    data class ResolvedUserLocation(
        val city: String = "",
        val region: String = "",
        val country: String = "",
        val countryCode: String = "",
        val postalCode: String = "",
        val address: String = "",
        val lat: Double = 0.0,
        val lng: Double = 0.0,
        val accuracyMode: String = ACCURACY_APPROXIMATE,
        val source: String = SOURCE_DEVICE_LOCALE,
        val updatedAtMs: Long = 0L
    ) {
        val isPrecise: Boolean
            get() = accuracyMode == ACCURACY_PRECISE && hasCoordinates

        val hasCoordinates: Boolean
            get() = lat != 0.0 || lng != 0.0

        val cleanCity: String
            get() = MarketplaceGeoHelper.cleanCityLabel(city)

        val resolvedCountryCode: String
            get() = MarketplaceGeoHelper.resolveCountryCode(country, countryCode)

        val resolvedCountryName: String
            get() = MarketplaceGeoHelper.resolveCountryName(country, resolvedCountryCode)

        fun formattedLabel(): String {
            val c = cleanCity
            val cn = resolvedCountryName
            return when {
                c.isNotEmpty() && cn.isNotEmpty() -> "$c, $cn"
                cn.isNotEmpty() -> cn
                c.isNotEmpty() -> c
                else -> tr(com.gomezmart.app.R.string.c_ubicacion_general)
            }
        }
    }

    fun isEmulatorDevice(): Boolean {
        val fp = Build.FINGERPRINT.lowercase(Locale.ROOT)
        val model = Build.MODEL.lowercase(Locale.ROOT)
        val product = Build.PRODUCT.lowercase(Locale.ROOT)
        val hardware = Build.HARDWARE.lowercase(Locale.ROOT)
        return fp.contains("generic") ||
            fp.contains("emulator") ||
            model.contains("emulator") ||
            model.contains("android sdk built for") ||
            hardware.contains("ranchu") ||
            hardware.contains("goldfish") ||
            product.contains("sdk_gphone")
    }

    fun hasAnyLocationPermission(context: Context): Boolean {
        val fine = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        val coarse = ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_COARSE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
        return fine || coarse
    }

    fun hasPreciseLocationPermission(context: Context): Boolean {
        return ContextCompat.checkSelfPermission(
            context, Manifest.permission.ACCESS_FINE_LOCATION
        ) == PackageManager.PERMISSION_GRANTED
    }

    fun isSystemLocationEnabled(context: Context): Boolean {
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
                ?: return false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                lm.isLocationEnabled
            } else {
                lm.isProviderEnabled(LocationManager.GPS_PROVIDER) ||
                    lm.isProviderEnabled(LocationManager.NETWORK_PROVIDER)
            }
        } catch (_: Exception) {
            false
        }
    }

    fun getCachedLocation(context: Context): ResolvedUserLocation {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        val city = MarketplaceGeoHelper.cleanCityLabel(prefs.getString("buyer_city", "") ?: "")
        val region = (prefs.getString("buyer_region", "") ?: "").trim()
        val rawCountry = (prefs.getString("buyer_country", "") ?: "").trim()
        val rawCode = (prefs.getString("buyer_country_code", "") ?: "").trim()
        val postalCode = (prefs.getString("buyer_postal_code", "") ?: "").trim()
        val address = (prefs.getString("buyer_address", "") ?: "").trim()
        val lat = java.lang.Double.longBitsToDouble(
            prefs.getLong("buyer_lat_bits", java.lang.Double.doubleToRawLongBits(0.0))
        )
        val lng = java.lang.Double.longBitsToDouble(
            prefs.getLong("buyer_lng_bits", java.lang.Double.doubleToRawLongBits(0.0))
        )
        val accuracy = prefs.getString("buyer_accuracy_mode", ACCURACY_APPROXIMATE) ?: ACCURACY_APPROXIMATE
        val source = prefs.getString("buyer_location_source", SOURCE_DEVICE_LOCALE) ?: SOURCE_DEVICE_LOCALE
        val updatedAt = prefs.getLong("buyer_location_updated_at", 0L)

        // Si había coordenadas falsas del emulador cacheadas anteriormente, descartarlas
        if (MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(lat, lng, isEmulatorDevice())) {
            return detectDeviceCountryFallback(context)
        }

        val resolvedCode = MarketplaceGeoHelper.resolveCountryCode(rawCountry, rawCode)
        val resolvedCountry = if (rawCountry.isNotEmpty() || resolvedCode.isNotEmpty()) {
            MarketplaceGeoHelper.resolveCountryName(rawCountry, resolvedCode)
        } else {
            detectDeviceCountryFallback(context).country
        }
        val finalCode = MarketplaceGeoHelper.resolveCountryCode(resolvedCountry, resolvedCode)

        return ResolvedUserLocation(
            city = city,
            region = region,
            country = resolvedCountry,
            countryCode = finalCode,
            postalCode = postalCode,
            address = address,
            lat = if (lat.isFinite()) lat else 0.0,
            lng = if (lng.isFinite()) lng else 0.0,
            accuracyMode = if (accuracy == ACCURACY_PRECISE && (lat != 0.0 || lng != 0.0)) {
                ACCURACY_PRECISE
            } else {
                ACCURACY_APPROXIMATE
            },
            source = source,
            updatedAtMs = updatedAt
        )
    }

    fun saveLocation(context: Context, loc: ResolvedUserLocation) {
        val cleanCity = MarketplaceGeoHelper.cleanCityLabel(loc.city)
        val code = MarketplaceGeoHelper.resolveCountryCode(loc.country, loc.countryCode)
        val countryName = MarketplaceGeoHelper.resolveCountryName(loc.country, code)
        val now = if (loc.updatedAtMs > 0L) loc.updatedAtMs else System.currentTimeMillis()

        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).edit()
            .putString("buyer_city", cleanCity)
            .putString("buyer_region", loc.region.trim())
            .putString("buyer_country", countryName)
            .putString("buyer_country_code", code)
            .putString("buyer_postal_code", loc.postalCode.trim())
            .putString("buyer_address", loc.address.trim())
            .putLong("buyer_lat_bits", java.lang.Double.doubleToRawLongBits(loc.lat))
            .putLong("buyer_lng_bits", java.lang.Double.doubleToRawLongBits(loc.lng))
            .putString("buyer_accuracy_mode", loc.accuracyMode)
            .putString("buyer_location_source", loc.source)
            .putLong("buyer_location_updated_at", now)
            .putInt("buyer_location_schema_version", LOCATION_SCHEMA_VERSION)
            .apply()
    }

    private fun isCachedSchemaOutdated(context: Context): Boolean {
        val prefs = context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
        return prefs.getInt("buyer_location_schema_version", 1) < LOCATION_SCHEMA_VERSION
    }

    /**
     * Resuelve la UBICACIÓN GENERAL del usuario (país + región + ciudad) automáticamente
     * en cualquier país del mundo sin requerir permiso GPS.
     *
     * Nunca sobreescribe una ubicación `PRECISE` reciente si `forceRefresh == false`.
     */
    suspend fun resolveGeneralLocation(
        context: Context,
        forceRefresh: Boolean = false
    ): ResolvedUserLocation = withContext(Dispatchers.IO) {
        val cached = getCachedLocation(context)
        val ageMs = System.currentTimeMillis() - cached.updatedAtMs
        val schemaOutdated = isCachedSchemaOutdated(context)

        // Autocuración: si existía una ubicación GPS guardada con versión previa (posible mezcla GPS+GeoIP),
        // re-geocodificar sus coordenadas exactas para corregir el nombre de ciudad sin pedir permisos nuevos.
        if (schemaOutdated && cached.isPrecise && cached.hasCoordinates &&
            !MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(cached.lat, cached.lng, isEmulatorDevice())
        ) {
            val healed = reverseGeocodeToLocation(
                context = context,
                lat = cached.lat,
                lng = cached.lng,
                fallbackAddress = cached.address,
                accuracyMode = ACCURACY_PRECISE,
                source = cached.source
            )
            if (healed.cleanCity.isNotEmpty() || healed.resolvedCountryCode.isNotEmpty()) {
                saveLocation(context, healed)
                return@withContext healed
            }
        }

        if (!forceRefresh && !schemaOutdated && cached.updatedAtMs > 0L) {
            // Conservar ubicación precisa (GPS o dirección principal) o general fresca con ciudad
            if (cached.isPrecise && cached.cleanCity.isNotEmpty()) {
                return@withContext cached
            }
            if (cached.cleanCity.isNotEmpty() && ageMs < GENERAL_CACHE_TTL_MS) {
                return@withContext cached
            }
        }

        // 1. Consultar Cloud Function GeoIP (funciona mundialmente para usuarios e invitados)
        val fromNetwork = fetchApproximateLocationFromServer()
        if (fromNetwork != null && fromNetwork.resolvedCountryCode.isNotEmpty()) {
            saveLocation(context, fromNetwork)
            return@withContext fromNetwork
        }

        // 2. Si ya teníamos caché con país válido, conservarla
        if (cached.resolvedCountryCode.isNotEmpty() && cached.updatedAtMs > 0L) {
            return@withContext cached
        }

        // 3. Respaldo determinista por red celular (SIM) o configuración regional del dispositivo
        val fallback = detectDeviceCountryFallback(context)
        saveLocation(context, fallback)
        fallback
    }

    /**
     * Resuelve la UBICACIÓN PRECISA (GPS) del usuario cuando existe permiso `FINE` o `COARSE`.
     * - Si el dispositivo es un emulador con coordenadas falsas de Googleplex, cae automáticamente
     *   a `resolveApproximateLocation` para detectar el país y ciudad real de la red sin dejar vacío.
     * - Si Android Geocoder no devuelve ciudad para las coordenadas GPS, consulta Reverse Geocoding
     *   HTTPS por coordenadas exactas (`lat, lng`) y NUNCA mezcla coordenadas GPS con una ciudad
     *   de GeoIP lejana (> 50 km).
     */
    @SuppressLint("MissingPermission")
    suspend fun resolvePreciseGpsLocation(context: Context): ResolvedUserLocation? =
        withContext(Dispatchers.IO) {
            if (!hasAnyLocationPermission(context)) return@withContext null

            val rawLocation = obtainRawGpsFix(context)
            if (rawLocation != null) {
                val lat = rawLocation.latitude
                val lng = rawLocation.longitude

                // En emulador Android con pin por defecto en Googleplex -> resolver ciudad/país real por red
                if (MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(lat, lng, isEmulatorDevice())) {
                    Log.d(TAG, "Coordenada mock de emulador detectada; usando GeoIP real de red.")
                    val approx = fetchApproximateLocationFromServer() ?: detectDeviceCountryFallback(context)
                    saveLocation(context, approx)
                    return@withContext approx
                }

                val geocoded = reverseGeocodeToLocation(
                    context = context,
                    lat = lat,
                    lng = lng,
                    accuracyMode = if (hasPreciseLocationPermission(context)) ACCURACY_PRECISE else ACCURACY_APPROXIMATE,
                    source = SOURCE_GPS
                )

                // Regla anti-mezcla: solo complementar desde GeoIP si aún falta ciudad/país Y
                // la IP está realmente cerca de las coordenadas GPS (<= 50 km).
                val finalLocation = if (geocoded.cleanCity.isEmpty() || geocoded.resolvedCountryCode.isEmpty()) {
                    val approx = fetchApproximateLocationFromServer()
                    if (approx != null) {
                        val distKm = MarketplaceGeoHelper.haversineDistanceKm(lat, lng, approx.lat, approx.lng)
                        val ipIsNearby = distKm != null && distKm <= MAX_GEOIP_ENRICH_DISTANCE_KM
                        geocoded.copy(
                            city = if (geocoded.cleanCity.isNotEmpty()) {
                                geocoded.cleanCity
                            } else if (ipIsNearby) {
                                approx.cleanCity
                            } else {
                                ""
                            },
                            region = if (geocoded.region.isNotEmpty()) {
                                geocoded.region
                            } else if (ipIsNearby) {
                                approx.region
                            } else {
                                ""
                            },
                            country = geocoded.country.ifEmpty { approx.country },
                            countryCode = geocoded.countryCode.ifEmpty { approx.countryCode }
                        )
                    } else {
                        geocoded
                    }
                } else {
                    geocoded
                }

                saveLocation(context, finalLocation)
                return@withContext finalLocation
            }

            // Sin fix GPS (interiores / señal débil / GPS apagado): responder con ubicación general de red
            val approx = fetchApproximateLocationFromServer()
            if (approx != null && approx.resolvedCountryCode.isNotEmpty()) {
                saveLocation(context, approx)
                return@withContext approx
            }
            null
        }

    /**
     * Geocodificación inversa unificada (compatible Android 13+ y versiones previas).
     * Si el Geocoder local de Android no devuelve ciudad (frecuente en provincias o emuladores),
     * consulta automáticamente Reverse Geocoding por coordenadas exactas (`lat, lng`).
     */
    suspend fun reverseGeocodeToLocation(
        context: Context,
        lat: Double,
        lng: Double,
        fallbackAddress: String = "",
        accuracyMode: String = ACCURACY_PRECISE,
        source: String = SOURCE_GPS
    ): ResolvedUserLocation = withContext(Dispatchers.IO) {
        val addr = geocodeSingleAddress(context, lat, lng)
        var city = MarketplaceGeoHelper.cleanCityLabel(
            addr?.locality ?: addr?.subLocality ?: addr?.subAdminArea ?: ""
        )
        var region = MarketplaceGeoHelper.cleanCityLabel(addr?.adminArea ?: "")
        var postalCode = (addr?.postalCode ?: "").trim()
        val rawCountryCode = (addr?.countryCode ?: "").trim().uppercase(Locale.ROOT)
        val rawCountryName = (addr?.countryName ?: "").trim()
        var countryCode = MarketplaceGeoHelper.resolveCountryCode(rawCountryName, rawCountryCode)
        var countryName = if (rawCountryName.isNotEmpty() || countryCode.isNotEmpty()) {
            MarketplaceGeoHelper.resolveCountryName(rawCountryName, countryCode)
        } else {
            ""
        }

        // Respaldo HTTPS por coordenadas EXACTAS (nunca GeoIP) si Android Geocoder no resolvió la ciudad/país
        if (city.isEmpty() || countryCode.isEmpty()) {
            val remote = fetchReverseGeocodeByCoordinates(lat, lng)
            if (remote != null) {
                if (city.isEmpty()) city = remote.cleanCity
                if (region.isEmpty()) region = MarketplaceGeoHelper.cleanCityLabel(remote.region)
                if (postalCode.isEmpty()) postalCode = remote.postalCode
                if (countryCode.isEmpty()) countryCode = remote.resolvedCountryCode
                if (countryName.isEmpty()) countryName = remote.resolvedCountryName
            }
        }

        if (countryName.isEmpty() && countryCode.isEmpty()) {
            val fallback = detectDeviceCountryFallback(context)
            countryName = fallback.country
            countryCode = fallback.countryCode
        }
        val finalCode = MarketplaceGeoHelper.resolveCountryCode(countryName, countryCode)
        val finalCountry = MarketplaceGeoHelper.resolveCountryName(countryName, finalCode)
        val addressLine = (addr?.getAddressLine(0) ?: fallbackAddress).trim()

        ResolvedUserLocation(
            city = city,
            region = region,
            country = finalCountry,
            countryCode = finalCode,
            postalCode = postalCode,
            address = addressLine,
            lat = lat,
            lng = lng,
            accuracyMode = accuracyMode,
            source = source,
            updatedAtMs = System.currentTimeMillis()
        )
    }

    /**
     * Punto de inicio inteligente para mapas (`BusinessMapSelectorActivity`, `AddLocationActivity`).
     * Usa las coordenadas cacheadas del usuario (GPS preciso o ciudad general) para abrir el mapa
     * directamente en el país/ciudad real del usuario en cualquier parte del mundo.
     */
    fun getInitialMapCenter(context: Context): Pair<Double, Double> {
        val cached = getCachedLocation(context)
        if (cached.hasCoordinates) {
            return cached.lat to cached.lng
        }
        return -12.046374 to -77.042793
    }

    @SuppressLint("MissingPermission")
    private suspend fun obtainRawGpsFix(context: Context): Location? {
        val fused = LocationServices.getFusedLocationProviderClient(context)
        val priority = if (hasPreciseLocationPermission(context)) {
            Priority.PRIORITY_HIGH_ACCURACY
        } else {
            Priority.PRIORITY_BALANCED_POWER_ACCURACY
        }

        // 1. Intento fresco con getCurrentLocation (timeout estricto 6s)
        val cts = CancellationTokenSource()
        val fresh = try {
            withTimeoutOrNull(6500L) {
                val req = CurrentLocationRequest.Builder()
                    .setPriority(priority)
                    .setDurationMillis(5500L)
                    .build()
                fused.getCurrentLocation(req, cts.token).await()
            }
        } catch (e: Exception) {
            Log.w(TAG, "getCurrentLocation fallo: ${e.message}")
            null
        } finally {
            cts.cancel()
        }
        if (fresh != null) return fresh

        // 2. Respaldo con última ubicación conocida de FusedLocationProvider
        val lastFused = try {
            withTimeoutOrNull(2000L) { fused.lastLocation.await() }
        } catch (_: Exception) {
            null
        }
        if (lastFused != null) return lastFused

        // 3. Respaldo directo con LocationManager del sistema (GPS / Network)
        return try {
            val lm = context.getSystemService(Context.LOCATION_SERVICE) as? LocationManager
            val providers = listOf(LocationManager.GPS_PROVIDER, LocationManager.NETWORK_PROVIDER)
            providers.mapNotNull { provider ->
                try {
                    lm?.getLastKnownLocation(provider)
                } catch (_: Exception) {
                    null
                }
            }.maxByOrNull { it.time }
        } catch (_: Exception) {
            null
        }
    }

    @Suppress("DEPRECATION")
    private suspend fun geocodeSingleAddress(context: Context, lat: Double, lng: Double): Address? {
        if (!Geocoder.isPresent()) return null
        return try {
            val geocoder = Geocoder(context, Locale("es"))
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                withTimeoutOrNull(4000L) {
                    suspendCancellableCoroutine<Address?> { cont ->
                        geocoder.getFromLocation(lat, lng, 1, object : Geocoder.GeocodeListener {
                            override fun onGeocode(addresses: MutableList<Address>) {
                                if (cont.isActive) cont.resume(addresses.firstOrNull())
                            }

                            override fun onError(errorMessage: String?) {
                                if (cont.isActive) cont.resume(null)
                            }
                        })
                    }
                }
            } else {
                geocoder.getFromLocation(lat, lng, 1)?.firstOrNull()
            }
        } catch (e: Exception) {
            Log.w(TAG, "Geocoder fallo: ${e.message}")
            null
        }
    }

    private fun fetchReverseGeocodeByCoordinates(lat: Double, lng: Double): ResolvedUserLocation? {
        // 1. Cloud Function `resolveApproximateLocation?lat=...&lng=...` (caché compartida + cascada)
        val fromCloud = fetchLocationJson("$APPROX_LOCATION_URL?lat=$lat&lng=$lng", defaultLat = lat, defaultLng = lng)
        if (fromCloud != null && (fromCloud.cleanCity.isNotEmpty() || fromCloud.resolvedCountryCode.isNotEmpty())) {
            return fromCloud
        }

        // 2. Respaldo directo BigDataCloud por coordenadas si la Cloud Function no respondió
        var conn: HttpURLConnection? = null
        return try {
            val directUrl =
                "https://api.bigdatacloud.net/data/reverse-geocode-client?latitude=$lat&longitude=$lng&localityLanguage=es"
            conn = (URL(directUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4000
                readTimeout = 4500
                setRequestProperty("Accept", "application/json")
            }
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            val code = json.optString("countryCode", "").trim().uppercase(Locale.ROOT)
            if (code.length != 2) return null
            val rawCity = MarketplaceGeoHelper.cleanCityLabel(json.optString("city", ""))
                .ifEmpty { MarketplaceGeoHelper.cleanCityLabel(json.optString("locality", "")) }
            val region = MarketplaceGeoHelper.cleanCityLabel(json.optString("principalSubdivision", ""))
            val country = MarketplaceGeoHelper.resolveCountryName(json.optString("countryName", ""), code)
            val postalCode = json.optString("postcode", "").trim()

            ResolvedUserLocation(
                city = rawCity,
                region = region,
                country = country,
                countryCode = MarketplaceGeoHelper.resolveCountryCode(country, code),
                postalCode = postalCode,
                lat = lat,
                lng = lng,
                accuracyMode = ACCURACY_PRECISE,
                source = SOURCE_GPS,
                updatedAtMs = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            Log.w(TAG, "Reverse geocode directo fallo: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun fetchApproximateLocationFromServer(): ResolvedUserLocation? {
        return fetchLocationJson(APPROX_LOCATION_URL)
    }

    private fun fetchLocationJson(
        endpointUrl: String,
        defaultLat: Double = 0.0,
        defaultLng: Double = 0.0
    ): ResolvedUserLocation? {
        var conn: HttpURLConnection? = null
        return try {
            conn = (URL(endpointUrl).openConnection() as HttpURLConnection).apply {
                requestMethod = "GET"
                connectTimeout = 4500
                readTimeout = 5000
                setRequestProperty("Accept", "application/json")
            }
            // App Check: la función lo vigila y lo exigirá cuando se active (ver functions/httpGuards.js).
            AppCheckHeaderHelper.attachHeaderBlocking(conn)
            if (conn.responseCode !in 200..299) return null
            val body = conn.inputStream.bufferedReader().use { it.readText() }
            val json = JSONObject(body)
            if (!json.optBoolean("ok", false)) return null

            val code = json.optString("countryCode", "").trim().uppercase(Locale.ROOT)
            val country = MarketplaceGeoHelper.resolveCountryName(
                json.optString("country", ""),
                code
            )
            val city = MarketplaceGeoHelper.cleanCityLabel(json.optString("city", ""))
            val region = MarketplaceGeoHelper.cleanCityLabel(json.optString("region", ""))
            val postalCode = json.optString("postalCode", "").trim()
            val lat = json.optDouble("lat", defaultLat).let { if (it.isFinite()) it else defaultLat }
            val lng = json.optDouble("lng", defaultLng).let { if (it.isFinite()) it else defaultLng }
            val mode = json.optString("accuracyMode", ACCURACY_APPROXIMATE).ifBlank { ACCURACY_APPROXIMATE }
            val src = json.optString("source", SOURCE_NETWORK_IP).ifBlank { SOURCE_NETWORK_IP }

            ResolvedUserLocation(
                city = city,
                region = region,
                country = country,
                countryCode = MarketplaceGeoHelper.resolveCountryCode(country, code),
                postalCode = postalCode,
                lat = lat,
                lng = lng,
                accuracyMode = mode,
                source = src,
                updatedAtMs = System.currentTimeMillis()
            )
        } catch (e: Exception) {
            Log.w(TAG, "resolveApproximateLocation red no disponible: ${e.message}")
            null
        } finally {
            conn?.disconnect()
        }
    }

    private fun detectDeviceCountryFallback(context: Context): ResolvedUserLocation {
        val isoCandidate = try {
            val tm = context.getSystemService(Context.TELEPHONY_SERVICE) as? TelephonyManager
            listOf(
                tm?.networkCountryIso,
                tm?.simCountryIso,
                Locale.getDefault().country
            ).firstOrNull { !it.isNullOrBlank() && it.trim().length == 2 }
                ?.trim()?.uppercase(Locale.ROOT)
                .orEmpty()
        } catch (_: Exception) {
            Locale.getDefault().country.trim().uppercase(Locale.ROOT)
        }

        // En emulador Android sin SIM/red (Locale en_US por defecto) preferir PE solo si no hay red
        val finalCode = if (isoCandidate.isEmpty() || (isEmulatorDevice() && isoCandidate == "US")) {
            "PE"
        } else {
            isoCandidate
        }
        val countryName = MarketplaceGeoHelper.resolveCountryName("", finalCode)
        return ResolvedUserLocation(
            city = "",
            region = "",
            country = countryName,
            countryCode = finalCode,
            accuracyMode = ACCURACY_APPROXIMATE,
            source = SOURCE_DEVICE_LOCALE,
            updatedAtMs = System.currentTimeMillis()
        )
    }
}
