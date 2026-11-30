package com.gomezmart.app.util

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.gomezmart.app.ProductDetailActivity
import com.gomezmart.app.R
import org.json.JSONObject

/**
 * Avisa al vendedor cuando fotos de un producto no se pudieron publicar en la nube.
 * Antes quedaban "pendientes" en silencio y los compradores solo veían la portada.
 *
 * - Límite de nube: se avisa de inmediato (no se resuelve solo).
 * - Fallo de subida (sin internet o error del servidor): la sync reintenta sola; se avisa a partir del 3.er intento fallido seguido.
 * Cada producto se notifica como máximo una vez cada [RENOTIFY_MS] por el mismo motivo.
 */
object ProductPhotoUploadNotice {

    enum class Reason { QUOTA, UPLOAD_FAILED }

    data class Issue(val productName: String, val pendingCount: Int, val reason: Reason, val failedAttempts: Int)

    private const val PREFS = "ProductPhotoUploadIssues"
    private const val CHANNEL_ID = "product_photo_upload"
    private const val FAILED_ATTEMPTS_BEFORE_NOTICE = 3
    private const val RENOTIFY_MS = 6 * 60 * 60 * 1000L

    private fun prefs(context: Context) =
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

    fun getIssue(context: Context, productId: String): Issue? {
        val raw = prefs(context).getString(productId, null) ?: return null
        return runCatching {
            val o = JSONObject(raw)
            Issue(
                productName = o.optString("name"),
                pendingCount = o.optInt("count"),
                reason = Reason.valueOf(o.optString("reason", Reason.UPLOAD_FAILED.name)),
                failedAttempts = o.optInt("attempts")
            )
        }.getOrNull()
    }

    /** Todas las fotos se subieron: se borra el aviso guardado y la notificación. */
    fun clear(context: Context, productId: String) {
        if (!prefs(context).contains(productId)) return
        prefs(context).edit().remove(productId).apply()
        runCatching {
            (context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager)
                .cancel(notificationId(productId))
        }
    }

    fun record(context: Context, userId: String, productId: String, productName: String, pendingCount: Int, reason: Reason) {
        if (pendingCount <= 0) return clear(context, productId)
        val p = prefs(context)
        val previous = p.getString(productId, null)?.let { runCatching { JSONObject(it) }.getOrNull() }
        val attempts = if (reason == Reason.UPLOAD_FAILED) (previous?.optInt("attempts") ?: 0) + 1 else 0
        val lastNotifiedAt = previous?.optLong("notifiedAt") ?: 0L
        val sameReason = previous?.optString("reason") == reason.name
        val now = System.currentTimeMillis()

        val shouldNotify = when (reason) {
            Reason.QUOTA -> !sameReason || now - lastNotifiedAt > RENOTIFY_MS
            Reason.UPLOAD_FAILED -> attempts >= FAILED_ATTEMPTS_BEFORE_NOTICE &&
                (!sameReason || now - lastNotifiedAt > RENOTIFY_MS)
        }

        val json = JSONObject().apply {
            put("name", productName)
            put("count", pendingCount)
            put("reason", reason.name)
            put("attempts", attempts)
            put("notifiedAt", if (shouldNotify) now else lastNotifiedAt)
        }
        p.edit().putString(productId, json.toString()).apply()

        if (shouldNotify) notify(context, userId, productId, productName, pendingCount, reason)
    }

    /** Texto para mostrar dentro de la app (detalle del producto). */
    fun message(issue: Issue): String {
        val fotos = if (issue.pendingCount == 1) "1 foto no se publicó" else "${issue.pendingCount} fotos no se publicaron"
        return when (issue.reason) {
            Reason.QUOTA -> "$fotos: alcanzaste el límite de almacenamiento de tu plan. Los compradores solo ven las fotos ya publicadas. Libera espacio o mejora tu plan."
            Reason.UPLOAD_FAILED -> "$fotos: no se pudieron subir a la nube (sin internet o error del servidor de fotos). Se reintenta sola; también puedes tocar SUBIR en Inventario."
        }
    }

    private fun notificationId(productId: String) = 0x50_00_00 + (productId.hashCode() and 0xFFFF)

    private fun notify(context: Context, userId: String, productId: String, productName: String, pendingCount: Int, reason: Reason) {
        val ctx = context.applicationContext
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) return

        val manager = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL_ID, "Fotos de productos", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }

        val intent = Intent(ctx, ProductDetailActivity::class.java).apply {
            putExtra("PROD_ID", productId)
            putExtra("PROD_NAME", productName)
            putExtra("STORE_ID", userId)
            putExtra("STORE_TYPE", "PRODUCTS")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        val pending = PendingIntent.getActivity(
            ctx, notificationId(productId), intent,
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )

        val name = productName.ifBlank { "tu producto" }
        val title = when (reason) {
            Reason.QUOTA -> "Sin espacio para las fotos de \"$name\""
            Reason.UPLOAD_FAILED -> "No se pudieron subir fotos de \"$name\""
        }
        val text = message(Issue(name, pendingCount, reason, 0))

        val notification = NotificationCompat.Builder(ctx, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_notification_gomezmart)
            .setContentTitle(title)
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(pending)
            .setAutoCancel(true)
            .build()
        runCatching { manager.notify(notificationId(productId), notification) }
    }
}
