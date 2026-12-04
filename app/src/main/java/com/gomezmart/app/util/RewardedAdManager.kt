package com.gomezmart.app.util

import android.app.Activity
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.gomezmart.app.BuildConfig
import com.google.android.gms.ads.AdError
import com.google.android.gms.ads.AdRequest
import com.google.android.gms.ads.FullScreenContentCallback
import com.google.android.gms.ads.LoadAdError
import com.google.android.gms.ads.MobileAds
import com.google.android.gms.ads.rewarded.RewardedAd
import com.google.android.gms.ads.rewarded.RewardedAdLoadCallback
import com.google.android.gms.ads.rewarded.ServerSideVerificationOptions
import com.google.firebase.auth.FirebaseAuth
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Anuncio con recompensa para ganar créditos IA.
 *
 * La app NO suma nada: al terminar el anuncio, Google llama a la función `admobRewardCallback`
 * con la recompensa firmada (verificación del lado del servidor) y el servidor suma el punto en
 * `ai_wallets/{uid}`. Aquí solo se carga, se muestra y se avisa a la pantalla.
 *
 * El SDK se inicia recién cuando alguien abre la tienda de créditos (nunca al abrir la app).
 */
object RewardedAdManager {

    private const val TAG = "RewardedAdManager"
    /** Debe coincidir con CUSTOM_DATA_TAG de functions/adRewards.js. */
    const val CUSTOM_DATA = "ai_credits"
    /** Un anuncio cargado vale 1 hora; se renueva antes para no mostrar uno vencido. */
    private const val AD_TTL_MS = 50 * 60 * 1000L

    private const val GOOGLE_TEST_UNIT = "ca-app-pub-3940256099942544/5224354917"

    /**
     * En la versión de Play los anuncios solo se ofrecen con la unidad real de AdMob: con la de
     * prueba no hay ingresos ni aviso al servidor, así que nadie sumaría puntos.
     */
    val isAvailable: Boolean
        get() = BuildConfig.DEBUG || BuildConfig.ADMOB_REWARDED_AI_UNIT != GOOGLE_TEST_UNIT

    enum class State { IDLE, LOADING, READY, FAILED, SHOWING }

    private val initStarted = AtomicBoolean(false)
    private var ad: RewardedAd? = null
    private var adUid: String? = null
    private var loadedAt = 0L
    var state: State = State.IDLE
        private set
    private var listener: ((State) -> Unit)? = null

    fun setListener(l: ((State) -> Unit)?) {
        listener = l
        l?.invoke(state)
    }

    private fun emit(s: State) {
        state = s
        listener?.invoke(s)
    }

    private fun ensureInit(context: Context) {
        if (initStarted.compareAndSet(false, true)) {
            // Con OPTIMIZE_INITIALIZATION en el manifiesto el trabajo pesado va en segundo plano.
            MobileAds.initialize(context.applicationContext) {}
        }
    }

    private fun isFresh(): Boolean =
        ad != null && SystemClock.elapsedRealtime() - loadedAt < AD_TTL_MS &&
            adUid == FirebaseAuth.getInstance().currentUser?.uid

    /** Carga un anuncio si no hay uno listo. Seguro de llamar varias veces. */
    fun preload(context: Context) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        if (isFresh()) {
            emit(State.READY)
            return
        }
        if (state == State.LOADING || state == State.SHOWING) return
        ad = null
        ensureInit(context)
        emit(State.LOADING)
        RewardedAd.load(
            context.applicationContext,
            BuildConfig.ADMOB_REWARDED_AI_UNIT,
            AdRequest.Builder().build(),
            object : RewardedAdLoadCallback() {
                override fun onAdLoaded(loaded: RewardedAd) {
                    loaded.setServerSideVerificationOptions(
                        ServerSideVerificationOptions.Builder()
                            .setUserId(uid)
                            .setCustomData(CUSTOM_DATA)
                            .build()
                    )
                    ad = loaded
                    adUid = uid
                    loadedAt = SystemClock.elapsedRealtime()
                    emit(State.READY)
                }

                override fun onAdFailedToLoad(error: LoadAdError) {
                    Log.w(TAG, "No se pudo cargar el anuncio: ${error.code} ${error.message}")
                    ad = null
                    emit(State.FAILED)
                }
            }
        )
    }

    /**
     * Muestra el anuncio listo. `onEarned` se llama cuando el usuario lo vio completo (el punto lo
     * suma el servidor unos segundos después); `onClosed` al cerrarlo, con o sin recompensa.
     * Devuelve false si no había anuncio listo.
     */
    fun show(activity: Activity, onEarned: () -> Unit, onClosed: (earned: Boolean) -> Unit): Boolean {
        val current = ad
        if (current == null || !isFresh()) {
            preload(activity)
            return false
        }
        ad = null
        var earned = false
        current.fullScreenContentCallback = object : FullScreenContentCallback() {
            override fun onAdDismissedFullScreenContent() {
                emit(State.IDLE)
                onClosed(earned)
                preload(activity) // el siguiente queda listo para seguir sumando
            }

            override fun onAdFailedToShowFullScreenContent(error: AdError) {
                Log.w(TAG, "No se pudo mostrar el anuncio: ${error.code} ${error.message}")
                emit(State.FAILED)
                onClosed(false)
            }
        }
        emit(State.SHOWING)
        current.show(activity) {
            earned = true
            onEarned()
        }
        return true
    }
}
