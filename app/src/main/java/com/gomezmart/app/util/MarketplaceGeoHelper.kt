package com.gomezmart.app.util

import com.gomezmart.app.data.StoreModel
import java.text.Normalizer
import java.util.Locale
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * Motor determinista de alcance geográfico y ranking para el Mercado GoMezMart.
 *
 * Soporta 3 alcances:
 * - LOCAL: tiendas en la ciudad del usuario o dentro de 35 km (con respaldo suave regional).
 * - NATIONAL (por defecto — Opción 1): todas las tiendas del país, priorizando las Locales arriba.
 * - GLOBAL: todas las tiendas publicadas del mundo, ordenadas Local -> Nacional -> Internacional.
 */
object MarketplaceGeoHelper {

    enum class MarketScope(val key: String) {
        LOCAL("LOCAL"),
        NATIONAL("NATIONAL"),
        GLOBAL("GLOBAL");

        companion object {
            fun fromKey(raw: String?): MarketScope {
                return when (raw?.trim()?.uppercase(Locale.ROOT)) {
                    "LOCAL" -> LOCAL
                    "GLOBAL" -> GLOBAL
                    else -> NATIONAL
                }
            }
        }
    }

    data class GeoFilterResult(
        val stores: List<StoreModel>,
        val usedRegionFallback: Boolean = false,
        val localCount: Int = 0,
        val nationalCount: Int = 0,
        val globalCount: Int = 0
    )

    private val DIACRITICS = Regex("\\p{InCombiningDiacriticalMarks}+")
    private val POSTAL_DIGITS = Regex("\\b\\d{4,}\\b")
    private val ADMIN_PREFIXES = Regex(
        "^(?:provincia\\s+de\\s+|distrito\\s+de\\s+|departamento\\s+de\\s+|municipalidad\\s+(?:provincial|distrital)\\s+de\\s+|municipalidad\\s+de\\s+|ciudad\\s+de\\s+|regi[oó]n\\s+(?:de\\s+)?|province\\s+of\\s+|district\\s+of\\s+)",
        RegexOption.IGNORE_CASE
    )
    private val NON_ALNUM_SPACE = Regex("[^a-z0-9\\s]")
    private val MULTI_SPACE = Regex("\\s+")

    private val COUNTRY_NAME_TO_CODE = mapOf(
        "peru" to "PE", "pe" to "PE",
        "mexico" to "MX", "mx" to "MX",
        "colombia" to "CO", "co" to "CO",
        "chile" to "CL", "cl" to "CL",
        "argentina" to "AR", "ar" to "AR",
        "ecuador" to "EC", "ec" to "EC",
        "bolivia" to "BO", "bo" to "BO",
        "espana" to "ES", "spain" to "ES", "es" to "ES",
        "estados unidos" to "US", "united states" to "US", "usa" to "US", "eeuu" to "US", "ee uu" to "US", "us" to "US",
        "brasil" to "BR", "brazil" to "BR", "br" to "BR",
        "paraguay" to "PY", "py" to "PY",
        "uruguay" to "UY", "uy" to "UY",
        "venezuela" to "VE", "ve" to "VE",
        "panama" to "PA", "pa" to "PA",
        "costa rica" to "CR", "cr" to "CR",
        "guatemala" to "GT", "gt" to "GT",
        "honduras" to "HN", "hn" to "HN",
        "el salvador" to "SV", "sv" to "SV",
        "nicaragua" to "NI", "ni" to "NI",
        "republica dominicana" to "DO", "dominican republic" to "DO", "do" to "DO",
        "puerto rico" to "PR", "pr" to "PR",
        "canada" to "CA", "ca" to "CA",
        "china" to "CN", "cn" to "CN",
        "taiwan" to "TW", "tw" to "TW",
        "japon" to "JP", "japan" to "JP", "jp" to "JP",
        "corea del sur" to "KR", "south korea" to "KR", "korea" to "KR", "kr" to "KR",
        "reino unido" to "GB", "united kingdom" to "GB", "uk" to "GB", "gb" to "GB",
        "alemania" to "DE", "germany" to "DE", "de" to "DE",
        "francia" to "FR", "france" to "FR", "fr" to "FR",
        "italia" to "IT", "italy" to "IT", "it" to "IT",
        "portugal" to "PT", "pt" to "PT",
        "india" to "IN", "in" to "IN",
        "australia" to "AU", "au" to "AU"
    )

    private val COUNTRY_CODE_TO_NAME = mapOf(
        "PE" to "Perú",
        "MX" to "México",
        "CO" to "Colombia",
        "CL" to "Chile",
        "AR" to "Argentina",
        "EC" to "Ecuador",
        "BO" to "Bolivia",
        "ES" to "España",
        "US" to "Estados Unidos",
        "BR" to "Brasil",
        "PY" to "Paraguay",
        "UY" to "Uruguay",
        "VE" to "Venezuela",
        "PA" to "Panamá",
        "CR" to "Costa Rica",
        "GT" to "Guatemala",
        "HN" to "Honduras",
        "SV" to "El Salvador",
        "NI" to "Nicaragua",
        "DO" to "República Dominicana",
        "PR" to "Puerto Rico",
        "CA" to "Canadá",
        "CN" to "China",
        "TW" to "Taiwán",
        "JP" to "Japón",
        "KR" to "Corea del Sur",
        "GB" to "Reino Unido",
        "DE" to "Alemania",
        "FR" to "Francia",
        "IT" to "Italia",
        "PT" to "Portugal",
        "IN" to "India",
        "AU" to "Australia"
    )

    private val CURRENCY_TO_COUNTRY = mapOf(
        "PEN" to "PE", "MXN" to "MX", "COP" to "CO", "CLP" to "CL",
        "ARS" to "AR", "BOB" to "BO", "BRL" to "BR", "PYG" to "PY",
        "UYU" to "UY", "VES" to "VE", "CRC" to "CR", "GTQ" to "GT",
        "HNL" to "HN", "NIO" to "NI", "DOP" to "DO", "CAD" to "CA",
        "CNY" to "CN", "TWD" to "TW", "JPY" to "JP", "KRW" to "KR",
        "GBP" to "GB", "INR" to "IN", "AUD" to "AU"
    )

    private val ISO_NAME_INDEX: Map<String, String> by lazy {
        val esLocale = Locale("es")
        val map = HashMap<String, String>(512)
        for (iso in Locale.getISOCountries()) {
            val code = iso.uppercase(Locale.ROOT)
            val esName = normalizeGeo(Locale("", code).getDisplayCountry(esLocale))
            if (esName.isNotEmpty()) map[esName] = code
            val enName = normalizeGeo(Locale("", code).getDisplayCountry(Locale.ENGLISH))
            if (enName.isNotEmpty()) map[enName] = code
        }
        map
    }

    fun cleanCityLabel(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val withoutDigits = POSTAL_DIGITS.replace(raw, " ")
            .replace(MULTI_SPACE, " ")
            .trim()
        return ADMIN_PREFIXES.replace(withoutDigits, "").trim()
    }

    fun normalizeGeo(raw: String?): String {
        if (raw.isNullOrBlank()) return ""
        val cleaned = cleanCityLabel(raw)
        val nfd = Normalizer.normalize(cleaned.lowercase(Locale.ROOT), Normalizer.Form.NFD)
        return DIACRITICS.replace(nfd, "")
            .let { NON_ALNUM_SPACE.replace(it, " ") }
            .replace(MULTI_SPACE, " ")
            .trim()
    }

    fun resolveCountryCode(
        rawCountry: String?,
        rawCode: String? = null,
        currencyCode: String? = null
    ): String {
        val codeCandidate = rawCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (codeCandidate.length == 2 && codeCandidate.all { it in 'A'..'Z' }) {
            return codeCandidate
        }
        val norm = normalizeGeo(rawCountry)
        if (norm.isNotEmpty()) {
            COUNTRY_NAME_TO_CODE[norm]?.let { return it }
            ISO_NAME_INDEX[norm]?.let { return it }
            for ((k, v) in COUNTRY_NAME_TO_CODE) {
                if (k.length > 2 && norm.contains(k)) return v
            }
        }
        val cur = currencyCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        CURRENCY_TO_COUNTRY[cur]?.let { return it }
        return ""
    }

    fun resolveCountryName(rawCountry: String?, countryCode: String? = null): String {
        val code = resolveCountryCode(rawCountry, countryCode)
        if (code.isNotEmpty()) {
            COUNTRY_CODE_TO_NAME[code]?.let { return it }
            val esDisplay = Locale("", code).getDisplayCountry(Locale("es")).trim()
            if (esDisplay.isNotEmpty() && !esDisplay.equals(code, ignoreCase = true)) {
                return esDisplay
            }
        }
        val clean = rawCountry?.trim().orEmpty()
        if (clean.length > 2) return clean
        return clean.ifBlank { "Perú" }
    }

    /**
     * Detecta únicamente las coordenadas fijas por defecto de Googleplex (Mountain View)
     * cuando la app corre dentro de un emulador Android — sin afectar jamás a usuarios reales de EE. UU.
     */
    fun isEmulatorDefaultMockCoordinates(
        lat: Double,
        lng: Double,
        isEmulatorDevice: Boolean
    ): Boolean {
        if (!isEmulatorDevice) return false
        val nearGoogleplex = kotlin.math.abs(lat - 37.4220) < 0.03 && kotlin.math.abs(lng - (-122.0840)) < 0.03
        return nearGoogleplex
    }

    /**
     * Convierte cualquier código ISO-2 (ej. "PE", "MX", "CO") a su bandera Unicode (🇵🇪, 🇲🇽, 🇨🇴).
     */
    fun countryFlagEmoji(countryCode: String?): String {
        val code = countryCode?.trim()?.uppercase(Locale.ROOT).orEmpty()
        if (code.length != 2 || !code.all { it in 'A'..'Z' }) return "🌍"
        val first = Character.toChars(0x1F1E6 + (code[0] - 'A'))
        val second = Character.toChars(0x1F1E6 + (code[1] - 'A'))
        return String(first) + String(second)
    }

    fun haversineDistanceKm(
        lat1: Double,
        lon1: Double,
        lat2: Double,
        lon2: Double
    ): Double? {
        if ((lat1 == 0.0 && lon1 == 0.0) || (lat2 == 0.0 && lon2 == 0.0)) return null
        val earthRadiusKm = 6371.0
        val dLat = Math.toRadians(lat2 - lat1)
        val dLon = Math.toRadians(lon2 - lon1)
        val a = sin(dLat / 2).pow(2.0) +
            cos(Math.toRadians(lat1)) * cos(Math.toRadians(lat2)) *
            sin(dLon / 2).pow(2.0)
        val c = 2 * atan2(sqrt(a), sqrt(1 - a))
        return earthRadiusKm * c
    }

    fun isSameCountry(store: StoreModel, buyerCountryCode: String, buyerCountryNorm: String): Boolean {
        if (buyerCountryCode.isEmpty() && buyerCountryNorm.isEmpty()) return true
        val storeCode = resolveCountryCode(store.country, store.countryCode, store.currencyCode)
        if (storeCode.isNotEmpty() && buyerCountryCode.isNotEmpty()) {
            return storeCode == buyerCountryCode
        }
        val storeNorm = normalizeGeo(store.country)
        if (storeNorm.isEmpty()) return true // Compatibilidad con tiendas legacy sin país guardado
        if (buyerCountryNorm.isEmpty()) return true
        return storeNorm == buyerCountryNorm || storeNorm.contains(buyerCountryNorm) || buyerCountryNorm.contains(storeNorm)
    }

    fun isLocalStore(
        store: StoreModel,
        buyerCityNorm: String,
        buyerCountryCode: String,
        buyerCountryNorm: String,
        buyerLat: Double = 0.0,
        buyerLng: Double = 0.0,
        radiusKm: Double = 35.0
    ): Boolean {
        if (!isSameCountry(store, buyerCountryCode, buyerCountryNorm)) return false

        val dist = haversineDistanceKm(buyerLat, buyerLng, store.latitude, store.longitude)
        if (dist != null && dist <= radiusKm) return true

        if (buyerCityNorm.length >= 3) {
            val storeCityNorm = normalizeGeo(store.city)
            if (storeCityNorm.length >= 3 &&
                (storeCityNorm == buyerCityNorm || storeCityNorm.contains(buyerCityNorm) || buyerCityNorm.contains(storeCityNorm))
            ) {
                return true
            }
            val addrNorm = normalizeGeo(store.address)
            if (addrNorm.contains(buyerCityNorm)) return true
        }
        return false
    }

    fun isRegionStore(
        store: StoreModel,
        buyerRegionNorm: String,
        buyerCountryCode: String,
        buyerCountryNorm: String
    ): Boolean {
        if (buyerRegionNorm.length < 3) return false
        if (!isSameCountry(store, buyerCountryCode, buyerCountryNorm)) return false
        val storeRegionNorm = normalizeGeo(store.region)
        if (storeRegionNorm.length >= 3 &&
            (storeRegionNorm == buyerRegionNorm || storeRegionNorm.contains(buyerRegionNorm) || buyerRegionNorm.contains(storeRegionNorm))
        ) {
            return true
        }
        return normalizeGeo(store.address).contains(buyerRegionNorm)
    }

    fun filterAndRankStores(
        allPublishedStores: List<StoreModel>,
        scope: MarketScope,
        buyerCity: String,
        buyerRegion: String,
        buyerCountry: String,
        buyerLat: Double = 0.0,
        buyerLng: Double = 0.0
    ): GeoFilterResult {
        val buyerCityNorm = normalizeGeo(buyerCity)
        val buyerRegionNorm = normalizeGeo(buyerRegion)
        val buyerCountryCode = resolveCountryCode(buyerCountry)
        val buyerCountryNorm = normalizeGeo(resolveCountryName(buyerCountry, buyerCountryCode))

        val localStores = allPublishedStores.filter {
            isLocalStore(it, buyerCityNorm, buyerCountryCode, buyerCountryNorm, buyerLat, buyerLng)
        }
        val nationalStores = allPublishedStores.filter {
            isSameCountry(it, buyerCountryCode, buyerCountryNorm)
        }

        val distanceFor: (StoreModel) -> Double = { store ->
            haversineDistanceKm(buyerLat, buyerLng, store.latitude, store.longitude) ?: Double.MAX_VALUE
        }

        val rankComparator = compareByDescending<StoreModel> {
            isLocalStore(it, buyerCityNorm, buyerCountryCode, buyerCountryNorm, buyerLat, buyerLng)
        }.thenByDescending {
            isSameCountry(it, buyerCountryCode, buyerCountryNorm)
        }.thenByDescending {
            it.isVerified
        }.thenBy {
            distanceFor(it)
        }.thenByDescending {
            it.averageRating
        }.thenByDescending {
            it.creationDate
        }

        return when (scope) {
            MarketScope.LOCAL -> {
                if (localStores.isNotEmpty()) {
                    GeoFilterResult(
                        stores = localStores.sortedWith(rankComparator),
                        usedRegionFallback = false,
                        localCount = localStores.size,
                        nationalCount = nationalStores.size,
                        globalCount = allPublishedStores.size
                    )
                } else {
                    val regionStores = allPublishedStores.filter {
                        isRegionStore(it, buyerRegionNorm, buyerCountryCode, buyerCountryNorm)
                    }
                    GeoFilterResult(
                        stores = regionStores.sortedWith(rankComparator),
                        usedRegionFallback = regionStores.isNotEmpty(),
                        localCount = 0,
                        nationalCount = nationalStores.size,
                        globalCount = allPublishedStores.size
                    )
                }
            }
            MarketScope.NATIONAL -> {
                GeoFilterResult(
                    stores = nationalStores.sortedWith(rankComparator),
                    usedRegionFallback = false,
                    localCount = localStores.size,
                    nationalCount = nationalStores.size,
                    globalCount = allPublishedStores.size
                )
            }
            MarketScope.GLOBAL -> {
                GeoFilterResult(
                    stores = allPublishedStores.sortedWith(rankComparator),
                    usedRegionFallback = false,
                    localCount = localStores.size,
                    nationalCount = nationalStores.size,
                    globalCount = allPublishedStores.size
                )
            }
        }
    }

    fun formatStoreGeoBadge(
        store: StoreModel,
        scope: MarketScope,
        buyerLat: Double = 0.0,
        buyerLng: Double = 0.0
    ): String {
        val dist = haversineDistanceKm(buyerLat, buyerLng, store.latitude, store.longitude)
        val cityLabel = cleanCityLabel(store.city)
        val code = resolveCountryCode(store.country, store.countryCode, store.currencyCode)
        val flag = countryFlagEmoji(code)
        val countryLabel = resolveCountryName(store.country, code)

        return when (scope) {
            MarketScope.LOCAL -> {
                when {
                    dist != null && dist < 1.0 -> "📍 A ${(dist * 1000).toInt().coerceAtLeast(50)} m"
                    dist != null && dist <= 50.0 -> String.format(Locale.US, "📍 A %.1f km", dist)
                    cityLabel.isNotBlank() -> "📍 $cityLabel"
                    else -> tr(com.gomezmart.app.R.string.c_cerca_de_ti)
                }
            }
            MarketScope.NATIONAL -> {
                when {
                    dist != null && dist <= 15.0 -> String.format(Locale.US, "📍 A %.1f km", dist)
                    cityLabel.isNotBlank() -> "📍 $cityLabel"
                    store.region.isNotBlank() -> "📍 ${store.region}"
                    else -> "$flag $countryLabel"
                }
            }
            MarketScope.GLOBAL -> {
                when {
                    cityLabel.isNotBlank() && code.isNotEmpty() -> "$flag $cityLabel"
                    countryLabel.isNotBlank() -> "$flag $countryLabel"
                    else -> "🌍 Global"
                }
            }
        }
    }
}
