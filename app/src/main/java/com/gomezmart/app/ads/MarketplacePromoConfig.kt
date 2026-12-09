package com.gomezmart.app.ads

import android.util.Log
import com.gomezmart.app.BuildConfig
import com.google.firebase.remoteconfig.FirebaseRemoteConfig
import com.google.firebase.remoteconfig.remoteConfigSettings

/**
 * Control remoto del espacio patrocinado del Mercado (Firebase Remote Config), sin publicar versión:
 * - `marketplace_promo_interval` (Long, 8): cada cuántos productos va un espacio (4..50).
 * - `marketplace_ads_enabled` (Boolean, true): relleno con AdMob.
 * - `marketplace_featured_enabled` (Boolean, true): Destacados pagados.
 *
 * Los valores por defecto viven en la app; sin internet o sin parámetros publicados se usan esos.
 * Caché de 12 h en producción (1 min en debug) para no gastar lecturas.
 */
object MarketplacePromoConfig {

    private const val TAG = "MarketplacePromoConfig"
    private const val KEY_INTERVAL = "marketplace_promo_interval"
    private const val KEY_ADS = "marketplace_ads_enabled"
    private const val KEY_FEATURED = "marketplace_featured_enabled"

    private val remote: FirebaseRemoteConfig? by lazy {
        runCatching {
            FirebaseRemoteConfig.getInstance().apply {
                setConfigSettingsAsync(remoteConfigSettings {
                    minimumFetchIntervalInSeconds = if (BuildConfig.DEBUG) 60L else 12 * 60 * 60L
                })
                setDefaultsAsync(
                    mapOf(
                        KEY_INTERVAL to SponsoredGridAdapter.DEFAULT_INTERVAL.toLong(),
                        KEY_ADS to true,
                        KEY_FEATURED to true
                    )
                )
            }
        }.onFailure { Log.w(TAG, "Remote Config no disponible: ${it.message}") }.getOrNull()
    }

    /**
     * Valor remoto o null si aún no hay ninguno (fuente STATIC: ni publicado ni default cargado;
     * setDefaultsAsync es asíncrono y leer antes daría false/0).
     */
    private fun value(key: String) = remote?.getValue(key)
        ?.takeIf { it.source != FirebaseRemoteConfig.VALUE_SOURCE_STATIC }

    val promoInterval: Int
        get() = (runCatching { value(KEY_INTERVAL)?.asLong() }.getOrNull()
            ?: SponsoredGridAdapter.DEFAULT_INTERVAL.toLong())
            .toInt()
            .let { if (it <= 0) SponsoredGridAdapter.DEFAULT_INTERVAL else it }
            .coerceIn(SponsoredGridAdapter.MIN_INTERVAL, SponsoredGridAdapter.MAX_INTERVAL)

    val adsEnabled: Boolean get() = runCatching { value(KEY_ADS)?.asBoolean() }.getOrNull() ?: true

    val featuredEnabled: Boolean get() = runCatching { value(KEY_FEATURED)?.asBoolean() }.getOrNull() ?: true

    /** Trae y activa los valores (respetando la caché); `onUpdated` solo si cambió algo. */
    fun fetch(onUpdated: () -> Unit) {
        val rc = remote ?: return
        runCatching {
            rc.fetchAndActivate()
                .addOnSuccessListener { changed -> if (changed) onUpdated() }
                .addOnFailureListener { Log.w(TAG, "Sin Remote Config: ${it.message}") }
        }
    }
}
