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

fun tr(@StringRes id: Int): String =
    if (Tr.appContext() == null) TrJvmFallback.text(id) else Tr.resources().getString(id)

fun tr(@StringRes id: Int, vararg args: Any?): String =
    if (Tr.appContext() == null) TrJvmFallback.text(id).format(*args) else Tr.resources().getString(id, *args)

/**
 * Solo para pruebas unitarias (JVM sin Android): no hay recursos, así que se lee el texto en
 * español de los strings de res/values. En la app nunca se usa (Tr.init corre al iniciar).
 */
internal object TrJvmFallback {
    private val texts: Map<String, String> by lazy {
        val dirs = listOf("src/main/res/values", "app/src/main/res/values", "../app/src/main/res/values")
        val dir = dirs.map { java.io.File(it) }.firstOrNull { it.isDirectory } ?: return@lazy emptyMap()
        val re = Regex("<string name=\"([^\"]+)\"[^>]*>([\\s\\S]*?)</string>")
        dir.listFiles { f -> f.name.startsWith("strings") && f.name.endsWith(".xml") }.orEmpty()
            .flatMap { re.findAll(it.readText()).map { m -> m.groupValues[1] to unescape(m.groupValues[2]) }.toList() }
            .toMap()
    }

    private val names: Map<Int, String> by lazy {
        runCatching {
            com.gomezmart.app.R.string::class.java.fields.associate { it.getInt(null) to it.name }
        }.getOrDefault(emptyMap())
    }

    fun text(id: Int): String {
        val name = names[id] ?: return ""
        return texts[name] ?: name
    }

    private fun unescape(raw: String): String {
        var t = raw.replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&")
        if (t.length >= 2 && t.startsWith("\"") && t.endsWith("\"")) t = t.substring(1, t.length - 1)
        val sb = StringBuilder()
        var i = 0
        while (i < t.length) {
            val c = t[i]
            if (c == '\\' && i + 1 < t.length) {
                when (val n = t[i + 1]) { 'n' -> sb.append('\n'); 't' -> sb.append('\t'); else -> sb.append(n) }
                i += 2
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }
}
