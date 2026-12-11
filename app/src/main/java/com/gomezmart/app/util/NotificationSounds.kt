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
        Spec(CH_CHATS, listOf("gomezmart_chats"), "Mensajes y Chats 💬",
            "Mensajes directos de clientes, compradores y amigos",
            NotificationManager.IMPORTANCE_HIGH, Kind.MENSAJE),
        Spec(CH_ORDERS, listOf("gomezmart_orders"), "Pedidos y Envíos 🛵",
            "Alertas de pedidos nuevos y estado de entregas",
            NotificationManager.IMPORTANCE_HIGH, Kind.PEDIDO, "#2563EB"),
        Spec(CH_SALES, listOf("gomezmart_sales"), "Ventas y Cobros 💰",
            "Notificaciones de cobros, ventas registradas y movimientos de caja",
            NotificationManager.IMPORTANCE_HIGH, Kind.VENTA, "#16A34A"),
        Spec(CH_SYSTEM, listOf("gomezmart_system"), "Avisos y Novedades 🚀",
            "Actualizaciones de la app, equipo, seguidores y colaboraciones",
            NotificationManager.IMPORTANCE_HIGH, Kind.AVISO),
        Spec(CH_ANNOUNCEMENTS, listOf("gomezmart_announcements_v2", "gomezmart_announcements"), "Comunicados GoMezMart 📢",
            "Comunicados oficiales, respuestas de soporte, regalos y avisos de moderación",
            NotificationManager.IMPORTANCE_HIGH, Kind.COMUNICADO),
        Spec(CH_DEBT_REMINDERS, listOf("debt_reminders"), "Recordatorios de Cobro/Pago",
            "Deudores por cobrar, deudas del negocio y gastos programados del día",
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_LOAN_COLLECTIONS, listOf("loan_collections"), "Cobros de Préstamos",
            "Cuotas de préstamos por cobrar hoy",
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_COMMITMENTS, listOf("commitment_reminders"), "Compromisos Personales",
            "Pagos y compromisos que vencen pronto",
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_TOOL_ALERTS, listOf("tool_alerts"), "Alertas de Activos Hotel",
            "Vida útil de herramientas y activos del hospedaje",
            NotificationManager.IMPORTANCE_HIGH, Kind.RECORDATORIO),
        Spec(CH_MORNING_SUMMARY, listOf("morning_summary"), "Resumen Matutino",
            "Resumen de cobros del día a primera hora",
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
