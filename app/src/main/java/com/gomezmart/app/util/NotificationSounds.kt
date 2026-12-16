package com.gomezmart.app.util

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.ContentResolver
import android.content.Context
import android.graphics.Color
import android.media.AudioAttributes
import android.net.Uri
import android.os.Build
import androidx.annotation.RawRes
import androidx.annotation.RequiresApi
import androidx.core.app.NotificationCompat
import com.gomezmart.app.R
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Identidad sonora de las notificaciones: cada tipo de aviso tiene su canal y su sonido propio
 * (archivos `res/raw/gm_notif_*.ogg`, sintetizados para GoMezMart, sin licencias de terceros).
 *
 * En Android 8+ el sonido vive en el canal y no se puede cambiar en un canal ya creado, por eso
 * estos canales usan ids nuevos (sufijo `_s1`). Los canales antiguos se borran una sola vez;
 * si el usuario había apagado uno, el nuevo se crea apagado para respetar su decisión.
 * Para cambiar un sonido en el futuro: nuevo archivo + nuevo sufijo (`_s2`) + el id viejo en [legacyIds].
 */
object NotificationSounds {

    enum class Kind(@RawRes val soundRes: Int) {
        MENSAJE(R.raw.gm_notif_mensaje),
        PEDIDO(R.raw.gm_notif_pedido),
        VENTA(R.raw.gm_notif_venta),
        AVISO(R.raw.gm_notif_aviso),
        COMUNICADO(R.raw.gm_notif_comunicado),
        RECORDATORIO(R.raw.gm_notif_recordatorio),
    }

    // Ids de canal (los usa también Cloud Functions en los push con bloque `notification`).
    const val CH_CHATS = "gomezmart_chats_s1"
    const val CH_ORDERS = "gomezmart_orders_s1"
    const val CH_SALES = "gomezmart_sales_s1"
    const val CH_SYSTEM = "gomezmart_system_s1"
    const val CH_ANNOUNCEMENTS = "gomezmart_announcements_s1"
    const val CH_DEBT_REMINDERS = "debt_reminders_s1"
    const val CH_LOAN_COLLECTIONS = "loan_collections_s1"
    const val CH_COMMITMENTS = "commitment_reminders_s1"
    const val CH_TOOL_ALERTS = "tool_alerts_s1"
    const val CH_MORNING_SUMMARY = "morning_summary_s1"

    private data class Spec(
        val id: String,
        val legacyIds: List<String>,
        val name: String,
        val description: String,
        val importance: Int,
        val kind: Kind,
        val lightColor: String = "#7C3AED",
    )

    private val specs = listOf(
        Spec(CH_CHATS, listOf("gomezmart_chats"), tr(R.string.c_mensajes_y_chats),
            tr(R.string.c_mensajes_directos_de_clientes_compradore),
            NotificationManager.IMPORTANCE_HIGH, Kind.MENSAJE),
        Spec(CH_ORDERS, listOf("gomezmart_orders"), tr(R.string.c_pedidos_y_envios),
            tr(R.string.c_alertas_de_pedidos_nuevos_y_estado),
            NotificationManager.IMPORTANCE_HIGH, Kind.PEDIDO, "#2563EB"),
        Spec(CH_SALES, listOf("gomezmart_sales"), tr(R.string.c_ventas_y_cobros),
            tr(R.string.c_notificaciones_de_cobros_ventas_registra),
            NotificationManager.IMPORTANCE_HIGH, Kind.VENTA, "#16A34A"),
        Spec(CH_SYSTEM, listOf("gomezmart_system"), tr(R.string.c_avisos_y_novedades),
            tr(R.string.c_actualizaciones_de_la_app_equipo_seguido),
            NotificationManager.IMPORTANCE_HIGH, Kind.AVISO),
        Spec(CH_ANNOUNCEMENTS, listOf("gomezmart_announcements_v2", "gomezmart_announcements"), "Comunicados GoMezMart 📢",
            tr(R.string.c_comunicados_oficiales_respuestas_de_sopo),
            NotificationManager.IMPORTANCE_HIGH, Kind.COMUNICADO),
        Spec(CH_DEBT_REMINDERS, listOf("debt_reminders"), tr(R.string.c_recordatorios_de_cobro_pago),
            tr(R.string.c_deudores_por_cobrar_deudas_del_negocio),
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_LOAN_COLLECTIONS, listOf("loan_collections"), tr(R.string.c_cobros_de_prestamos_2),
            tr(R.string.c_cuotas_de_prestamos_por_cobrar_hoy),
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_COMMITMENTS, listOf("commitment_reminders"), "Compromisos Personales",
            tr(R.string.c_pagos_y_compromisos_que_vencen_pronto),
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_TOOL_ALERTS, listOf("tool_alerts"), tr(R.string.c_alertas_de_activos_hotel),
            tr(R.string.c_vida_util_de_herramientas_y_activos),
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_MORNING_SUMMARY, listOf("morning_summary"), "Resumen Matutino",
            tr(R.string.c_resumen_de_cobros_del_dia_a),
            NotificationManager.IMPORTANCE_DEFAULT, Kind.AVISO),
    )

    private val ensured = AtomicBoolean(false)

    fun soundUri(context: Context, kind: Kind): Uri =
        Uri.Builder()
            .scheme(ContentResolver.SCHEME_ANDROID_RESOURCE)
            .authority(context.packageName)
            .appendPath("raw")
            .appendPath(context.resources.getResourceEntryName(kind.soundRes))
            .build()

    /** Crea (una vez por proceso) todos los canales con su sonido y retira los canales antiguos. */
    fun ensureChannels(context: Context) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
        if (!ensured.compareAndSet(false, true)) return
        try {
            createChannels(context)
        } catch (e: Exception) {
            ensured.set(false)
            android.util.Log.w("NotificationSounds", "No se pudieron crear los canales: ${e.message}")
        }
    }

    @RequiresApi(Build.VERSION_CODES.O)
    private fun createChannels(context: Context) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        val audio = AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_NOTIFICATION)
            .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
            .build()
        val channels = specs.map { spec ->
            // Si el usuario apagó el canal antiguo, el nuevo nace apagado.
            val userBlockedLegacy = spec.legacyIds.any { legacyId ->
                manager.getNotificationChannel(legacyId)?.importance == NotificationManager.IMPORTANCE_NONE
            }
            NotificationChannel(
                spec.id,
                spec.name,
                if (userBlockedLegacy) NotificationManager.IMPORTANCE_NONE else spec.importance
            ).apply {
                description = spec.description
                setSound(soundUri(context, spec.kind), audio)
                enableLights(true)
                lightColor = Color.parseColor(spec.lightColor)
                enableVibration(true)
                setShowBadge(true)
            }
        }
        manager.createNotificationChannels(channels)
        specs.flatMap { it.legacyIds }.forEach { legacyId ->
            if (manager.getNotificationChannel(legacyId) != null) {
                try { manager.deleteNotificationChannel(legacyId) } catch (_: Exception) {}
            }
        }
    }

    /**
     * Sonido propio también en Android 7 (sin canales): reemplaza `DEFAULT_ALL`, que forzaba el
     * tono genérico del teléfono. En Android 8+ manda el sonido del canal.
     */
    fun applySound(builder: NotificationCompat.Builder, context: Context, kind: Kind): NotificationCompat.Builder =
        builder
            .setSound(soundUri(context, kind))
            .setDefaults(NotificationCompat.DEFAULT_VIBRATE or NotificationCompat.DEFAULT_LIGHTS)
}
