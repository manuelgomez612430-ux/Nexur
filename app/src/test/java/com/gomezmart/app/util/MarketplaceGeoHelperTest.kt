package com.gomezmart.app.util

import com.gomezmart.app.data.StoreModel
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketplaceGeoHelperTest {

    private val requenaStore = StoreModel(
        id = "store_requena",
        name = "Comercial Gomez",
        city = "Requena 16341",
        region = "Loreto",
        country = "Perú",
        countryCode = "PE",
        latitude = -5.060,
        longitude = -73.840,
        isVerified = false
    )

    private val limaStore = StoreModel(
        id = "store_lima",
        name = "Tienda Lima Centro",
        city = "Lima",
        region = "Lima",
        country = "Perú",
        countryCode = "PE",
        latitude = -12.046,
        longitude = -77.043,
        isVerified = true
    )

    private val iquitosStore = StoreModel(
        id = "store_iquitos",
        name = "Hotel Amazonas",
        city = "Iquitos",
        region = "Loreto",
        country = "Perú",
        countryCode = "PE",
        businessType = "HOTEL",
        latitude = -3.749,
        longitude = -73.253
    )

    private val mexicoStore = StoreModel(
        id = "store_cdmx",
        name = "Boutique Azteca",
        city = "Ciudad de México",
        region = "CDMX",
        country = "México",
        countryCode = "MX",
        currencyCode = "MXN",
        latitude = 19.432,
        longitude = -99.133,
        isVerified = true
    )

    private val taipeiStore = StoreModel(
        id = "store_taipei",
        name = "Taipei Tech Hub",
        city = "Taipei",
        region = "Taipei",
        country = "Taiwán",
        countryCode = "TW",
        currencyCode = "TWD",
        latitude = 25.033,
        longitude = 121.565,
        isVerified = true
    )

    private val shanghaiStore = StoreModel(
        id = "store_shanghai",
        name = "Shanghai Silk Store",
        city = "Shanghai",
        region = "Shanghai",
        country = "China",
        countryCode = "CN",
        currencyCode = "CNY",
        latitude = 31.230,
        longitude = 121.473
    )

    private val allStores = listOf(mexicoStore, limaStore, iquitosStore, requenaStore)

    @Test
    fun cleanCityLabel_stripsPostalCodeDigits() {
        assertEquals("Requena", MarketplaceGeoHelper.cleanCityLabel("Requena 16341"))
        assertEquals("requena", MarketplaceGeoHelper.normalizeGeo("Requena 16341"))
        assertEquals("peru", MarketplaceGeoHelper.normalizeGeo("Perú"))
    }

    @Test
    fun countryFlagEmoji_generatesValidRegionalIndicatorsWorldwide() {
        assertEquals("🇵🇪", MarketplaceGeoHelper.countryFlagEmoji("PE"))
        assertEquals("🇲🇽", MarketplaceGeoHelper.countryFlagEmoji("MX"))
        assertEquals("🇨🇳", MarketplaceGeoHelper.countryFlagEmoji("CN"))
        assertEquals("🇹🇼", MarketplaceGeoHelper.countryFlagEmoji("TW"))
        assertEquals("🇯🇵", MarketplaceGeoHelper.countryFlagEmoji("JP"))
        assertEquals("🇺🇸", MarketplaceGeoHelper.countryFlagEmoji("US"))
        assertEquals("🌍", MarketplaceGeoHelper.countryFlagEmoji(""))
    }

    @Test
    fun resolveCountryCodeAndName_supportsWorldwideCountries() {
        assertEquals("CN", MarketplaceGeoHelper.resolveCountryCode("China", null))
        assertEquals("TW", MarketplaceGeoHelper.resolveCountryCode("Taiwán", null))
        assertEquals("TW", MarketplaceGeoHelper.resolveCountryCode("Taiwan", null))
        assertEquals("JP", MarketplaceGeoHelper.resolveCountryCode("Japón", null))
        assertEquals("US", MarketplaceGeoHelper.resolveCountryCode("United States", null))
        assertEquals("PE", MarketplaceGeoHelper.resolveCountryCode("Perú", null))

        assertEquals("China", MarketplaceGeoHelper.resolveCountryName("", "CN"))
        assertEquals("Taiwán", MarketplaceGeoHelper.resolveCountryName("", "TW"))
        assertEquals("Japón", MarketplaceGeoHelper.resolveCountryName("", "JP"))
        assertEquals("Estados Unidos", MarketplaceGeoHelper.resolveCountryName("", "US"))
    }

    @Test
    fun isEmulatorDefaultMockCoordinates_onlyFlagsGoogleplexOnEmulator() {
        // En emulador Android con coordenadas de fábrica de Googleplex -> true
        assertTrue(
            MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(
                lat = 37.4219983,
                lng = -122.084,
                isEmulatorDevice = true
            )
        )
        // En teléfono REAL en California (incluso en Mountain View) -> false (nunca romper usuarios de EE.UU.)
        assertFalse(
            MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(
                lat = 37.4219983,
                lng = -122.084,
                isEmulatorDevice = false
            )
        )
        // En emulador con pin cambiado manualmente a Nueva York -> false
        assertFalse(
            MarketplaceGeoHelper.isEmulatorDefaultMockCoordinates(
                lat = 40.7128,
                lng = -74.0060,
                isEmulatorDevice = true
            )
        )
    }

    @Test
    fun nationalScope_ranksLocalStoresFirstAboveVerifiedNational() {
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allStores,
            scope = MarketplaceGeoHelper.MarketScope.NATIONAL,
            buyerCity = "Requena",
            buyerRegion = "Loreto",
            buyerCountry = "Perú"
        )
        assertEquals(3, result.stores.size)
        assertEquals(1, result.localCount)
        assertEquals(3, result.nationalCount)
        assertEquals(4, result.globalCount)
        // Requena local store MUST appear FIRST even though Lima store is verified
        assertEquals("store_requena", result.stores.first().id)
        assertFalse(result.stores.any { it.id == "store_cdmx" })
    }

    @Test
    fun worldwideBuyerInTaiwan_filtersNationalAndGlobalCorrectly() {
        val worldStores = allStores + listOf(taipeiStore, shanghaiStore)
        val nationalResult = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = worldStores,
            scope = MarketplaceGeoHelper.MarketScope.NATIONAL,
            buyerCity = "Taipei",
            buyerRegion = "Taipei",
            buyerCountry = "Taiwán"
        )
        assertEquals(listOf("store_taipei"), nationalResult.stores.map { it.id })
        assertEquals(1, nationalResult.localCount)
        assertEquals(1, nationalResult.nationalCount)
        assertEquals(6, nationalResult.globalCount)

        val globalResult = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = worldStores,
            scope = MarketplaceGeoHelper.MarketScope.GLOBAL,
            buyerCity = "Taipei",
            buyerRegion = "Taipei",
            buyerCountry = "Taiwán"
        )
        assertEquals(6, globalResult.stores.size)
        assertEquals("store_taipei", globalResult.stores.first().id)
    }

    @Test
    fun localScope_returnsOnlyMatchingCityOrWithinRadius() {
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allStores,
            scope = MarketplaceGeoHelper.MarketScope.LOCAL,
            buyerCity = "Requena",
            buyerRegion = "Loreto",
            buyerCountry = "Perú"
        )
        assertFalse(result.usedRegionFallback)
        assertEquals(listOf("store_requena"), result.stores.map { it.id })
    }

    @Test
    fun localScope_usesRegionFallbackWhenCityHasNoStores() {
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allStores,
            scope = MarketplaceGeoHelper.MarketScope.LOCAL,
            buyerCity = "Nauta",
            buyerRegion = "Loreto",
            buyerCountry = "Perú"
        )
        assertTrue(result.usedRegionFallback)
        assertEquals(0, result.localCount)
        assertEquals(setOf("store_requena", "store_iquitos"), result.stores.map { it.id }.toSet())
    }

    @Test
    fun globalScope_includesAllCountriesWithLocalThenNationalThenForeign() {
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allStores,
            scope = MarketplaceGeoHelper.MarketScope.GLOBAL,
            buyerCity = "Requena",
            buyerRegion = "Loreto",
            buyerCountry = "Perú"
        )
        assertEquals(4, result.stores.size)
        assertEquals("store_requena", result.stores[0].id)
        assertEquals("store_cdmx", result.stores.last().id)
    }

    @Test
    fun haversineDistance_andBadgesWorkProperly() {
        val dist = MarketplaceGeoHelper.haversineDistanceKm(-5.060, -73.840, -5.069, -73.840)
        assertNotNull(dist)
        assertTrue(dist!! in 0.8..1.2)
        val globalBadge = MarketplaceGeoHelper.formatStoreGeoBadge(
            mexicoStore,
            MarketplaceGeoHelper.MarketScope.GLOBAL
        )
        assertTrue(globalBadge.contains("🇲🇽"))
        val taiwanBadge = MarketplaceGeoHelper.formatStoreGeoBadge(
            taipeiStore,
            MarketplaceGeoHelper.MarketScope.GLOBAL
        )
        assertTrue(taiwanBadge.contains("🇹🇼"))
    }

    @Test
    fun cleanCityLabel_stripsAdministrativePrefixesAndPostalCodes() {
        assertEquals("Requena", MarketplaceGeoHelper.cleanCityLabel("Provincia de Requena"))
        assertEquals("Requena", MarketplaceGeoHelper.cleanCityLabel("Distrito de Requena 16301"))
        assertEquals("Loreto", MarketplaceGeoHelper.cleanCityLabel("Departamento de Loreto"))
        assertEquals("San Juan Bautista", MarketplaceGeoHelper.cleanCityLabel("Municipalidad Distrital de San Juan Bautista"))
    }

    @Test
    fun localScope_inLima_neverIncludesRequenaStore() {
        val result = MarketplaceGeoHelper.filterAndRankStores(
            allPublishedStores = allStores,
            scope = MarketplaceGeoHelper.MarketScope.LOCAL,
            buyerCity = "Lima",
            buyerRegion = "Lima",
            buyerCountry = "Perú",
            buyerLat = -12.0464,
            buyerLng = -77.0428
        )
        assertTrue(result.stores.none { it.id == "store_requena" })
    }
}
