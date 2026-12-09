package com.gomezmart.app.ads

import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.gomezmart.app.BuildConfig
import com.google.android.gms.ads.AdListener
import com.google.android.gms.ads.AdLoader
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.nativead.NativeAd
import com.google.android.gms.ads.nativead.NativeAdOptions
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Anuncios nativos de AdMob para el "Espacio patrocinado" del Mercado Online.
 *
 * - Carga uno a la vez y solo los que la lista puede mostrar (máximo [MAX_ADS]), nunca por adelantado
 *   de más: así no se piden anuncios que nadie verá (AdMob penaliza la baja tasa de impresión).
 * - Cada anuncio vale 1 hora; pasado ese tiempo se retira de la lista y se destruye.
 * - En la versión de Play solo funciona con la unidad real (`ADMOB_MARKETPLACE_NATIVE_UNIT` en
 *   gradle.properties). Sin ella el espacio queda vacío: nunca se muestran anuncios de prueba a usuarios.
 *
 * Todo corre en el hilo principal (los callbacks de AdLoader llegan en él).
 */
class MarketplaceNativeAdLoader(context: Context, private val onAdsChanged: () -> Unit) {

    class Entry(val id: Long, val ad: NativeAd, val loadedAt: Long)

    private val appContext = context.applicationContext
    private val entries = ArrayList<Entry>()
    private var loading = false
    private var lastFailureAt = 0L
    private var wanted = 0
    private var released = false
    private var duplicateStreak = 0

    /** Anuncio listo para el espacio número [slot] (0 = el primero de la lista). */
    fun entryAt(slot: Int): Entry? = entries.getOrNull(slot)

    /**
     * Retira los anuncios vencidos y los devuelve para destruirlos DESPUÉS de quitarlos de la lista
     * (así ninguna tarjeta visible queda apuntando a un anuncio destruido).
     */
    fun takeExpired(): List<NativeAd> {
        val now = SystemClock.elapsedRealtime()
        val expired = entries.filter { now - it.loadedAt > AD_TTL_MS }
        if (expired.isEmpty()) return emptyList()
        entries.removeAll(expired.toSet())
        return expired.map { it.ad }
    }

    /** La lista avisa cuántos espacios podría llenar; se cargan los que falten, de uno en uno. */
    fun request(slots: Int) {
        wanted = slots.coerceIn(0, MAX_ADS)
        loadNextIfNeeded()
    }

    private fun loadNextIfNeeded() {
        if (released || loading || !isEnabled || entries.size >= wanted) return
        if (lastFailureAt != 0L && SystemClock.elapsedRealtime() - lastFailureAt < RETRY_AFTER_FAILURE_MS) return
        ensureInit(appContext)
        loading = true
        val loader = AdLoader.Builder(appContext, BuildConfig.ADMOB_MARKETPLACE_NATIVE_UNIT)
            .forNativeAd { ad ->
                loading = false
                if (released) {
                    ad.destroy()
                    return@forNativeAd
                }
                // Sin repetidos en la sesión: si el titular (o anunciante + titular) ya se mostró, se
                // descarta y se pide otro; tras varios repetidos seguidos se deja de pedir.
                val key = dedupeKey(ad)
                if (key != null && !shownKeys.add(key)) {
                    ad.destroy()
                    duplicateStreak++
                    if (duplicateStreak >= MAX_DUPLICATE_STREAK) {
                        lastFailureAt = SystemClock.elapsedRealtime()
                        duplicateStreak = 0
                        return@forNativeAd
                    }
                    loadNextIfNeeded()
                    return@forNativeAd
                }
                duplicateStreak = 0
                entries.add(Entry(nextId++, ad, SystemClock.elapsedRealtime()))
                lastFailureAt = 0L
                onAdsChanged()
                loadNextIfNeeded()
            }
            .withAdListener(object : AdListener() {
                override fun onAdFailedToLoad(error: LoadAdError) {
                    loading = false
                    lastFailureAt = SystemClock.elapsedRealtime()
                    Log.w(TAG, "Sin anuncio nativo para el Mercado: ${error.code} ${error.message}")
                }
            })
            .withNativeAdOptions(
                NativeAdOptions.Builder()
                    .setAdChoicesPlacement(NativeAdOptions.ADCHOICES_TOP_RIGHT)
                    .setMediaAspectRatio(NativeAdOptions.NATIVE_MEDIA_ASPECT_RATIO_ANY)
                    .build()
            )
            .build()
        loader.loadAd(AdRequest.Builder().build())
    }

    /** Al cerrar la pantalla: destruye todo y no acepta más anuncios. */
    fun release() {
        released = true
        entries.forEach { it.ad.destroy() }
        entries.clear()
    }

    companion object {
        private const val TAG = "MarketplaceNativeAds"
        /** Máximo de anuncios por sesión de scroll. */
        const val MAX_ADS = 3
        private const val MAX_DUPLICATE_STREAK = 3
        /** Titulares ya mostrados en esta sesión de la app (vive lo que vive el proceso). */
        private val shownKeys = HashSet<String>()

        private fun dedupeKey(ad: NativeAd): String? {
            val headline = ad.headline?.trim()?.lowercase().orEmpty()
            if (headline.isEmpty()) return null
            return (ad.advertiser?.trim()?.lowercase().orEmpty()) + "|" + headline
        }
        private const val AD_TTL_MS = 55 * 60 * 1000L
        private const val RETRY_AFTER_FAILURE_MS = 90 * 1000L
        const val GOOGLE_TEST_UNIT = "ca-app-pub-3940256099942544/2247696110"

        private var nextId = 1L
        private val initStarted = AtomicBoolean(false)

        /** Debug siempre (con la unidad de prueba); release solo con la unidad real configurada. */
        val isEnabled: Boolean
            get() = BuildConfig.DEBUG || BuildConfig.ADMOB_MARKETPLACE_NATIVE_UNIT != GOOGLE_TEST_UNIT

        private fun ensureInit(context: Context) {
            if (initStarted.compareAndSet(false, true)) {
                MobileAds.initialize(context.applicationContext) {}
            }
        }
    }
}
