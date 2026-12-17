package com.gomezmart.app.util

import android.content.Context
import com.gomezmart.app.data.AppDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import java.util.Calendar
import java.util.Locale

/**
 * Meta del mes que el dueño le pone a Nexi ("quiero vender 3000 este mes").
 * Se guarda en el teléfono por negocio y por mes; el avance sale de los datos reales:
 * Tienda = ventas, Préstamos = cobrado, Hotel = pagos recibidos.
 */
object NexiGoals {

    private const val PREFS = "NexiGoals"

    private fun monthKey(now: Long = System.currentTimeMillis()): String {
        val c = Calendar.getInstance().apply { timeInMillis = now }
        return "${c.get(Calendar.YEAR)}-${c.get(Calendar.MONTH) + 1}"
    }

    fun monthStart(now: Long = System.currentTimeMillis()): Long = Calendar.getInstance().apply {
        timeInMillis = now
        set(Calendar.DAY_OF_MONTH, 1)
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis

    fun setGoal(context: Context, businessType: String, amount: Double) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putFloat("${businessType}_${monthKey()}", amount.toFloat())
            .apply()
    }

    fun clearGoal(context: Context, businessType: String) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("${businessType}_${monthKey()}").apply()
    }

    fun getGoal(context: Context, businessType: String): Double? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getFloat("${businessType}_${monthKey()}", -1f)
            .takeIf { it > 0f }?.toDouble()

    /** Lo logrado este mes según el rubro. */
    suspend fun achieved(context: Context, businessType: String): Double = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        val from = monthStart()
        when (businessType) {
            "LOANS" -> db.loanDao().getAllPaymentsOnce()
                .filter { !it.isDeleted && it.type == 0 && it.timestamp >= from }
                .sumOf { it.amount + it.lateFeeAmount }
            "HOTEL" -> db.hotelDao().getAllPaymentsFlow().first()
                .filter { !it.isDeleted && it.timestamp >= from }
                .sumOf { it.amount }
            else -> db.saleDao().getSalesAmountFrom(from)
        }
    }

    /** Pura: texto de avance (útil también en pruebas). */
    fun progressText(
        goal: Double,
        achieved: Double,
        dayOfMonth: Int,
        daysInMonth: Int,
        verb: String,
        fmt: (Double) -> String
    ): String {
        val pct = if (goal > 0) (achieved / goal * 100).toInt() else 0
        val missing = (goal - achieved).coerceAtLeast(0.0)
        if (missing <= 0.0) return "🎯 ¡Meta cumplida! Llevas ${fmt(achieved)} de ${fmt(goal)} ($pct %)."
        val daysLeft = (daysInMonth - dayOfMonth + 1).coerceAtLeast(1)
        val expectedPct = (dayOfMonth.toDouble() / daysInMonth * 100).toInt()
        val pace = if (pct >= expectedPct) "vas a buen ritmo" else "vas por debajo del ritmo (deberías ir en $expectedPct %)"
        return "🎯 Meta del mes: ${fmt(goal)}. Llevas ${fmt(achieved)} $verb ($pct %), $pace. " +
            "Te faltan ${fmt(missing)}: unos ${fmt(missing / daysLeft)} por día en los $daysLeft días que quedan."
    }

    suspend fun progressLine(context: Context, businessType: String): String? {
        val goal = getGoal(context, businessType) ?: return null
        val done = achieved(context, businessType)
        val c = Calendar.getInstance()
        val verb = when (businessType) {
            "LOANS" -> "cobrados"
            "HOTEL" -> "cobrados"
            else -> "vendidos"
        }
        return progressText(
            goal, done, c.get(Calendar.DAY_OF_MONTH), c.getActualMaximum(Calendar.DAY_OF_MONTH), verb
        ) { CurrencyManager.format(it, context) }
    }
}

/** Hora en la que Nexi propone cerrar la caja (Tienda). Se guarda en el teléfono. */
object NexiCloseReminder {

    private const val PREFS = "NexiCloseReminder"
    const val UNIQUE_WORK = "nexi_close_cash_reminder"

    fun getHour(context: Context): Int? =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("hour", -1).takeIf { it in 0..23 }

    fun getMinute(context: Context): Int =
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getInt("minute", 0).coerceIn(0, 59)

    /** Acepta "21", "21:30", "9 pm", "9:30 pm", "9 de la noche". Devuelve (hora, minuto) o null. */
    fun parseTime(raw: String?): Pair<Int, Int>? {
        val t = NexiNameMatcher.normalize(raw.orEmpty())
        val m = Regex("(\\d{1,2})(?:\\s*[:.h]?\\s*(\\d{2}))?\\s*(am|a m|pm|p m|de la manana|de la tarde|de la noche)?").find(t) ?: return null
        var h = m.groupValues[1].toIntOrNull() ?: return null
        val min = m.groupValues[2].toIntOrNull() ?: 0
        val suffix = m.groupValues[3]
        if ((suffix.startsWith("p") || suffix.contains("tarde") || suffix.contains("noche")) && h in 1..11) h += 12
        if ((suffix.startsWith("a") || suffix.contains("manana")) && h == 12) h = 0
        if (h !in 0..23 || min !in 0..59) return null
        return h to min
    }

    fun set(context: Context, hour: Int, minute: Int) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().putInt("hour", hour).putInt("minute", minute).apply()
        schedule(context)
    }

    fun disable(context: Context) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit().remove("hour").remove("minute").apply()
        try {
            androidx.work.WorkManager.getInstance(context.applicationContext).cancelUniqueWork(UNIQUE_WORK)
        } catch (_: Exception) {}
    }

    fun label(hour: Int, minute: Int): String = String.format(Locale.ROOT, "%02d:%02d", hour, minute)

    /** Programa el aviso diario a la hora elegida (REPLACE: cambiar la hora mueve el aviso). */
    fun schedule(context: Context) {
        val h = getHour(context) ?: return
        val m = getMinute(context)
        try {
            val now = System.currentTimeMillis()
            val next = Calendar.getInstance().apply {
                timeInMillis = now
                set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
                if (timeInMillis <= now) add(Calendar.DAY_OF_YEAR, 1)
            }.timeInMillis
            val request = androidx.work.PeriodicWorkRequestBuilder<NexiCloseCashWorker>(1, java.util.concurrent.TimeUnit.DAYS)
                .setInitialDelay(next - now, java.util.concurrent.TimeUnit.MILLISECONDS)
                .build()
            androidx.work.WorkManager.getInstance(context.applicationContext).enqueueUniquePeriodicWork(
                UNIQUE_WORK, androidx.work.ExistingPeriodicWorkPolicy.UPDATE, request
            )
        } catch (e: Exception) {
            android.util.Log.w("NexiCloseReminder", "No se pudo programar: ${e.message}")
        }
    }
}

/** A la hora elegida: si hay una caja abierta, Nexi propone cerrarla con el resumen hecho. */
class NexiCloseCashWorker(
    private val appContext: Context,
    params: androidx.work.WorkerParameters
) : androidx.work.CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        if (NexiCloseReminder.getHour(appContext) == null) return Result.success()
        val open = try { NexiStoreOperations.openCashSummary(appContext) } catch (_: Exception) { null } ?: return Result.success()
        val s = open.second
        val text = "Ventas del turno ${CurrencyManager.format(s.totalSales, appContext)} en ${s.ticketCount} tickets. " +
            "Debería haber ${CurrencyManager.format(s.expectedCash, appContext)} en efectivo. Toca para cerrar la caja con Nexi."
        NexiNotifier.show(appContext, 7101, "🔒 ¿Cerramos la caja?", text, "cierra la caja")
        return Result.success()
    }
}

/** Notificación que abre a Nexi con una pregunta ya escrita. */
object NexiNotifier {

    const val EXTRA_NEXI_QUERY = "nexi_query"

    fun show(context: Context, id: Int, title: String, text: String, query: String) {
        try {
            NotificationSounds.ensureChannels(context)
            val intent = android.content.Intent(context, com.gomezmart.app.MainActivity::class.java).apply {
                putExtra(EXTRA_NEXI_QUERY, query)
                addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
            }
            val pi = android.app.PendingIntent.getActivity(
                context, id, intent,
                android.app.PendingIntent.FLAG_IMMUTABLE or android.app.PendingIntent.FLAG_UPDATE_CURRENT
            )
            val builder = androidx.core.app.NotificationCompat.Builder(context, NotificationSounds.CH_MORNING_SUMMARY)
                .setSmallIcon(com.gomezmart.app.R.drawable.ic_notification_gomezmart)
                .setContentTitle(title)
                .setContentText(text)
                .setStyle(androidx.core.app.NotificationCompat.BigTextStyle().bigText(text))
                .setPriority(androidx.core.app.NotificationCompat.PRIORITY_DEFAULT)
                .setContentIntent(pi)
                .setAutoCancel(true)
            NotificationSounds.applySound(builder, context, NotificationSounds.Kind.AVISO)
            val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as android.app.NotificationManager
            nm.notify(id, builder.build())
        } catch (e: Exception) {
            android.util.Log.w("NexiNotifier", "No se pudo mostrar el aviso: ${e.message}")
        }
    }
}

/** Resumen corto de la mañana para la notificación de Nexi (sin IA). */
object NexiBriefing {

    private fun startOfDay(offset: Int = 0): Long = Calendar.getInstance().apply {
        set(Calendar.HOUR_OF_DAY, 0); set(Calendar.MINUTE, 0); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        add(Calendar.DAY_OF_YEAR, offset)
    }.timeInMillis

    /** Devuelve null si no hay nada que contar (no se manda aviso vacío). */
    suspend fun build(context: Context, businessType: String): String? = withContext(Dispatchers.IO) {
        val db = AppDatabase.getDatabase(context)
        fun money(v: Double) = CurrencyManager.format(v, context)
        val parts = mutableListOf<String>()
        when (businessType) {
            "LOANS" -> {
                val dao = db.loanDao()
                val loans = dao.getAllLoansOnce().filter { !it.isDeleted && (it.status == "ACTIVE" || it.status == "OVERDUE") }.map { it.id }.toSet()
                val pending = dao.getAllInstallmentsOnce()
                    .filter { !it.isDeleted && it.loanId in loans && it.status != "PAID" && (it.amount - it.amountPaid) > 0.009 }
                val today = pending.filter { it.dueDate in startOfDay() until startOfDay(1) }
                val late = pending.filter { it.dueDate in 1 until startOfDay() }
                if (today.isNotEmpty()) parts += "Hoy cobras ${today.size} cuota(s) por ${money(today.sumOf { it.amount - it.amountPaid })}"
                if (late.isNotEmpty()) parts += "${late.size} vencida(s) por ${money(late.sumOf { it.amount - it.amountPaid })}"
            }
            "HOTEL" -> {
                val dao = db.hotelDao()
                val bookings = dao.getAllBookingsOnce().filter { !it.isDeleted }
                val arrivals = bookings.count { it.status == "CONFIRMED" && it.checkInDate in startOfDay() until startOfDay(1) }
                val departures = bookings.count { it.status == "CHECKED_IN" && it.checkOutDate in 1 until startOfDay(1) }
                val dirty = dao.getAllRoomsOnce().count { !it.isDeleted && it.status == "DIRTY" }
                if (arrivals > 0) parts += "llegan $arrivals reserva(s)"
                if (departures > 0) parts += "$departures salida(s) para hoy"
                if (dirty > 0) parts += "$dirty habitación(es) por limpiar"
            }
            else -> {
                val yesterday = db.saleDao().getSalesAmountInRange(startOfDay(-1), startOfDay() - 1)
                val out = db.productDao().getAgotados().size
                val low = db.productDao().getPocoStock().size
                val debtors = db.debtorDao().getAllDebtors().filter { !it.isDeleted && it.deudaTotal > 0.004 }
                if (yesterday > 0) parts += "Ayer vendiste ${money(yesterday)}"
                if (out + low > 0) parts += "${out + low} producto(s) por reponer"
                if (debtors.isNotEmpty()) parts += "${debtors.size} cliente(s) te deben ${money(debtors.sumOf { it.deudaTotal })}"
            }
        }
        val goal = try { NexiGoals.progressLine(context, businessType) } catch (_: Exception) { null }
        if (parts.isEmpty() && goal == null) return@withContext null
        buildString {
            if (parts.isNotEmpty()) append(parts.joinToString(", ").replaceFirstChar { it.uppercase() }).append(".")
            if (goal != null) {
                if (isNotEmpty()) append(" ")
                append(goal.removePrefix("🎯 "))
            }
        }
    }
}

/**
 * Pedidos del Mercado desde Nexi: leer los activos y avanzar uno al siguiente paso, con el mismo
 * flujo y los mismos avisos al comprador que la pantalla Pedidos (DeliveriesActivity).
 */
object NexiOrders {

    private val ACTIVE = setOf("PENDING", "ACCEPTED", "READY_FOR_PICKUP", "EN_ROUTE")

    fun statusLabel(status: String): String = when (status) {
        "PENDING" -> "nuevo, por aceptar"
        "ACCEPTED" -> "aceptado, en preparación"
        "READY_FOR_PICKUP" -> "listo para recoger"
        "EN_ROUTE" -> "en camino"
        "DELIVERED" -> "entregado"
        else -> status.lowercase(Locale.ROOT)
    }

    private fun storeOwnerUid(context: Context): String? {
        val uid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid ?: return null
        return if (com.gomezmart.app.team.TeamAccess.isCollaboratorMode(context)) {
            if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) null
            else com.gomezmart.app.team.TeamAccess.ownerUid(context)
        } else uid
    }

    /** null si no se pudo leer (sin conexión o sin permiso). */
    suspend fun loadActive(context: Context): List<com.gomezmart.app.data.OrderModel>? = withContext(Dispatchers.IO) {
        val owner = storeOwnerUid(context) ?: return@withContext null
        try {
            val snap = kotlinx.coroutines.withTimeoutOrNull(12_000L) {
                com.google.firebase.firestore.FirebaseFirestore.getInstance().collection("orders")
                    .whereEqualTo("storeId", owner)
                    .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
                    .limit(60)
                    .get()
                    .let { com.google.android.gms.tasks.Tasks.await(it) }
            } ?: return@withContext null
            snap.documents.mapNotNull { d -> d.toObject(com.gomezmart.app.data.OrderModel::class.java)?.copy(id = d.id) }
                .filter { it.status in ACTIVE }
        } catch (e: Exception) {
            android.util.Log.w("NexiOrders", "No se pudieron leer los pedidos: ${e.message}")
            null
        }
    }

    /** Siguiente estado según el flujo de la tienda, o null si el pedido ya terminó. */
    fun nextStatus(order: com.gomezmart.app.data.OrderModel): String? {
        val pickup = OrderChatFlowHelper.isLocalPickup(order.deliveryAddress, order.deliveryLat, order.deliveryLng)
        return when (order.status) {
            "PENDING" -> "ACCEPTED"
            "ACCEPTED" -> if (pickup) OrderChatFlowHelper.STATUS_READY_FOR_PICKUP else "EN_ROUTE"
            "READY_FOR_PICKUP", "EN_ROUTE" -> "DELIVERED"
            else -> null
        }
    }

    suspend fun advance(context: Context, orderId: String): NexiBusinessOperations.OperationResult = withContext(Dispatchers.IO) {
        val db = com.google.firebase.firestore.FirebaseFirestore.getInstance()
        val myUid = com.google.firebase.auth.FirebaseAuth.getInstance().currentUser?.uid
            ?: return@withContext NexiBusinessOperations.OperationResult(false, "Inicia sesión para atender pedidos.")
        try {
            val doc = com.google.android.gms.tasks.Tasks.await(db.collection("orders").document(orderId).get())
            val order = doc.toObject(com.gomezmart.app.data.OrderModel::class.java)?.copy(id = doc.id)
                ?: return@withContext NexiBusinessOperations.OperationResult(false, "No encontré ese pedido.")
            val next = nextStatus(order)
                ?: return@withContext NexiBusinessOperations.OperationResult(false, "Ese pedido ya está ${statusLabel(order.status)}.")
            val updates = mutableMapOf<String, Any>("status" to next)
            if (next == "EN_ROUTE") updates["deliveryPersonId"] = myUid
            com.google.android.gms.tasks.Tasks.await(db.collection("orders").document(orderId).update(updates))
            val (title, content) = when (next) {
                "ACCEPTED" -> "¡Pedido Aceptado! ✅" to "Tu pedido en ${order.storeName} ha sido aceptado y se está preparando."
                OrderChatFlowHelper.STATUS_READY_FOR_PICKUP -> "¡Listo para Recoger! 📦" to "Tu pedido en ${order.storeName} ya está listo. Puedes pasar a recogerlo en el local."
                "EN_ROUTE" -> "¡Pedido en Camino! 🛵" to "Tu pedido de ${order.storeName} ya salió y está en camino a tu ubicación."
                else -> null to null
            }
            if (title != null && content != null && order.buyerId.isNotEmpty()) {
                db.collection("users").document(order.buyerId).collection("messages").add(
                    mapOf(
                        "title" to title,
                        "content" to content,
                        "timestamp" to com.google.firebase.firestore.FieldValue.serverTimestamp(),
                        "type" to "SYSTEM",
                        "senderId" to myUid
                    )
                )
            }
            val who = order.buyerName.ifBlank { order.buyerNickname.ifBlank { "el cliente" } }
            NexiBusinessOperations.OperationResult(true, "📦 Pedido de **$who**: ahora está **${statusLabel(next)}**." +
                if (title != null) " Le avisé al comprador." else "")
        } catch (e: Exception) {
            val code = (e.cause as? com.google.firebase.firestore.FirebaseFirestoreException ?: e as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name
            NexiBusinessOperations.OperationResult(false, OrderErrorMessages.updateFailure(code))
        }
    }
}
