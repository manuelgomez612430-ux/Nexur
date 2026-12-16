package com.gomezmart.app.util

import android.content.Context
import android.content.res.Configuration
import android.content.res.Resources
import androidx.annotation.StringRes

/**
 * Textos de la app en el idioma elegido (AppLanguage), desde cualquier parte del código, aunque no
 * haya una pantalla a mano (adaptadores, objetos, ayudas). Los textos viven en
 * res/values/strings_code.xml (español) y res/values-en/strings_code.xml (inglés); ver
 * tools/i18n/extract-kotlin.js.
 *
 * `tr(R.string.c_x, a, b)` equivale a `getString(R.string.c_x, a, b)` con el idioma de la app.
 */
object Tr {
    @Volatile private var appContext: Context? = null
    @Volatile private var cached: Resources? = null
    @Volatile private var cachedTag: String? = null

    fun init(context: Context) {
        appContext = context.applicationContext ?: context
        cached = null
    }

    /** Llamar al cambiar el idioma (AppLanguage.set lo hace). */
    fun invalidate() {
        cached = null
    }

    /** Contexto de la app (null antes de Application.attachBaseContext). */
    fun appContext(): Context? = appContext

    fun resources(): Resources {
        val ctx = appContext ?: return Resources.getSystem()
        val tag = AppLanguage.current(ctx).tag
        val res = cached
        if (res != null && cachedTag == tag) return res
        val config = Configuration(ctx.resources.configuration)
        config.setLocale(AppLanguage.locale(ctx))
        val created = ctx.createConfigurationContext(config).resources
        cached = created
        cachedTag = tag
        return created
    }
}

fun tr(@StringRes id: Int): String = Tr.resources().getString(id)

fun tr(@StringRes id: Int, vararg args: Any?): String = Tr.resources().getString(id, *args)
