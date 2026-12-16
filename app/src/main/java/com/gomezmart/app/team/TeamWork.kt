package com.gomezmart.app.team

import android.content.Context
import com.gomezmart.app.util.AiCreditsApi
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import org.json.JSONObject
import java.util.UUID
import com.gomezmart.app.util.tr

/** Tarea del equipo (users/{dueño}/team_tasks). La escribe solo el servidor (functions/teamWork.js). */
data class TeamTask(
    val id: String,
    val businessType: String,
    val kind: String,
    val title: String,
    val notes: String,
    val status: String,
    val priority: String,
    val assigneeUid: String,
    val assigneeName: String,
    val assigneeRole: String,
    val createdByUid: String,
    val createdByName: String,
    val source: String,
    val targetType: String,
    val targetId: String,
    val targetLabel: String,
    val scheduledFor: Long,
    val dueAt: Long,
    val repeat: String,
    val completedByName: String,
    val completedAt: Long,
    val note: String,
    val createdAt: Long,
) {
    val isOpen: Boolean get() = status in setOf("SUGGESTED", "SCHEDULED", "PENDING", "IN_PROGRESS")

    val statusLabel: String
        get() = when (status) {
            "SUGGESTED" -> tr(com.gomezmart.app.R.string.c_sugerida_por_nexi)
            "SCHEDULED" -> "Programada"
            "PENDING" -> "Pendiente"
            "IN_PROGRESS" -> "En curso"
            "DONE" -> "Hecha"
            "CANCELLED" -> "Cancelada"
            else -> status
        }

    fun assigneeLabel(): String = when {
        assigneeName.isNotBlank() -> assigneeName
        assigneeRole.isNotBlank() -> TeamPermissions.roleLabel(businessType, assigneeRole)
        else -> "Coordinación"
    }
}

data class TeamActivityEntry(val id: String, val type: String, val text: String, val at: Long, val amount: Double?)

data class TeamPayroll(
    val memberUid: String,
    val memberName: String,
    val amount: Double,
    val frequency: String,
    val nextPayDate: Long,
    val concept: String,
    val active: Boolean,
)

data class TeamPayment(
    val id: String,
    val memberUid: String,
    val memberName: String,
    val amount: Double,
    val method: String,
    val concept: String,
    val periodLabel: String,
    val note: String,
    val paidAt: Long,
    val status: String,
    val registeredByName: String,
)

/** Persona del equipo para elegir a quién asignar o pagar (solo nombre y rol). */
data class TeamWorkPerson(val uid: String, val name: String, val role: String)

/**
 * Tareas, pagos al personal y actividad del equipo. Solo con plan PRO / Empresarial y con
 * colaboradores; el servidor lo valida todo (functions/teamWork.js) y las reglas solo dejan leer.
 */
object TeamWork {

    private const val PREFS = "TeamWork"

    /** Negocio donde se trabaja ahora: el del dueño en modo colaborador, o el propio. */
    fun currentOwnerUid(context: Context): String? =
        if (TeamAccess.isCollaboratorMode(context)) TeamAccess.ownerUid(context)
        else FirebaseAuth.getInstance().currentUser?.uid

    fun currentBusinessType(context: Context): String =
        context.getSharedPreferences("BusinessPrefs", Context.MODE_PRIVATE)
            .getString("business_type", "HOTEL").orEmpty().uppercase()
            .takeIf { it in setOf("HOTEL", "PRODUCTS", "LOANS") } ?: "HOTEL"

    fun isOwner(context: Context): Boolean = !TeamAccess.isCollaboratorMode(context)

    /** ¿Puede coordinar tareas? (dueño o `team.tasks`) */
    fun canCoordinate(context: Context) = TeamAccess.can(context, TeamPermissions.TEAM_TASKS)
    fun canSeeActivity(context: Context) = TeamAccess.can(context, TeamPermissions.TEAM_ACTIVITY)
    fun canManagePayroll(context: Context) = TeamAccess.can(context, TeamPermissions.TEAM_PAYROLL)

    /** Último estado conocido (para mostrar el menú y el botón de Nexi sin esperar a la red). */
    fun cachedEnabled(context: Context, ownerUid: String?, businessType: String): Boolean {
        if (ownerUid.isNullOrBlank()) return false
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).getBoolean("enabled_${ownerUid}_$businessType", false)
    }

    data class Status(val enabled: Boolean, val people: List<TeamWorkPerson>, val message: String)

    /** Pregunta al servidor si el negocio tiene trabajo en equipo y trae la lista para asignar. */
    suspend fun refreshStatus(context: Context, ownerUid: String, businessType: String): Status {
        val r = AiCreditsApi.call("teamWorkStatus", JSONObject().put("ownerUid", ownerUid).put("businessType", businessType))
        val res = r.result
        if (!r.ok || res == null) return Status(cachedEnabled(context, ownerUid, businessType), emptyList(), r.message)
        val enabled = res.optBoolean("enabled", false)
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit()
            .putBoolean("enabled_${ownerUid}_$businessType", enabled).apply()
        val arr = res.optJSONArray("members")
        val people = (0 until (arr?.length() ?: 0)).mapNotNull { i ->
            arr?.optJSONObject(i)?.let { TeamWorkPerson(it.optString("uid"), it.optString("name"), it.optString("role")) }
        }
        return Status(enabled, people, "")
    }

    // ------------------------------------------------------------ lecturas

    fun parseTask(doc: DocumentSnapshot): TeamTask {
        @Suppress("UNCHECKED_CAST")
        val target = doc.get("target") as? Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val createdBy = doc.get("createdBy") as? Map<String, Any?>
        @Suppress("UNCHECKED_CAST")
        val completedBy = doc.get("completedBy") as? Map<String, Any?>
        return TeamTask(
            id = doc.id,
            businessType = doc.getString("businessType").orEmpty(),
            kind = doc.getString("kind").orEmpty(),
            title = doc.getString("title").orEmpty(),
            notes = doc.getString("notes").orEmpty(),
            status = doc.getString("status").orEmpty(),
            priority = doc.getString("priority").orEmpty(),
            assigneeUid = doc.getString("assigneeUid").orEmpty(),
            assigneeName = doc.getString("assigneeName").orEmpty(),
            assigneeRole = doc.getString("assigneeRole").orEmpty(),
            createdByUid = createdBy?.get("uid")?.toString().orEmpty(),
            createdByName = createdBy?.get("name")?.toString().orEmpty(),
            source = doc.getString("source").orEmpty(),
            targetType = target?.get("type")?.toString().orEmpty(),
            targetId = target?.get("id")?.toString().orEmpty(),
            targetLabel = target?.get("label")?.toString().orEmpty(),
            scheduledFor = doc.getLong("scheduledFor") ?: 0L,
            dueAt = doc.getLong("dueAt") ?: 0L,
            repeat = doc.getString("repeat").orEmpty(),
            completedByName = completedBy?.get("name")?.toString().orEmpty(),
            completedAt = doc.getLong("completedAt") ?: 0L,
            note = doc.getString("note").orEmpty(),
            createdAt = doc.getLong("createdAt") ?: 0L,
        )
    }

    fun parseActivity(doc: DocumentSnapshot) = TeamActivityEntry(
        id = doc.id,
        type = doc.getString("type").orEmpty(),
        text = doc.getString("text").orEmpty(),
        at = doc.getLong("at") ?: 0L,
        amount = doc.getDouble("amount"),
    )

    fun parsePayroll(doc: DocumentSnapshot) = TeamPayroll(
        memberUid = doc.getString("memberUid") ?: doc.id,
        memberName = doc.getString("memberName").orEmpty(),
        amount = doc.getDouble("amount") ?: 0.0,
        frequency = doc.getString("frequency").orEmpty(),
        nextPayDate = doc.getLong("nextPayDate") ?: 0L,
        concept = doc.getString("concept").orEmpty(),
        active = doc.getBoolean("active") ?: false,
    )

    fun parsePayment(doc: DocumentSnapshot): TeamPayment {
        @Suppress("UNCHECKED_CAST")
        val by = doc.get("registeredBy") as? Map<String, Any?>
        return TeamPayment(
            id = doc.id,
            memberUid = doc.getString("memberUid").orEmpty(),
            memberName = doc.getString("memberName").orEmpty(),
            amount = doc.getDouble("amount") ?: 0.0,
            method = doc.getString("method").orEmpty(),
            concept = doc.getString("concept").orEmpty(),
            periodLabel = doc.getString("periodLabel").orEmpty(),
            note = doc.getString("note").orEmpty(),
            paidAt = doc.getLong("paidAt") ?: 0L,
            status = doc.getString("status").orEmpty(),
            registeredByName = by?.get("name")?.toString().orEmpty(),
        )
    }

    fun frequencyLabel(f: String) = when (f) {
        "WEEKLY" -> "Semanal"
        "BIWEEKLY" -> "Quincenal"
        "MONTHLY" -> "Mensual"
        else -> f
    }

    // ------------------------------------------------------------ acciones (servidor)

    data class Result(val ok: Boolean, val message: String, val data: JSONObject? = null)

    private suspend fun call(name: String, data: JSONObject): Result {
        val r = AiCreditsApi.call(name, data)
        return Result(r.ok, r.message, r.result)
    }

    suspend fun createTask(
        ownerUid: String,
        businessType: String,
        kind: String,
        title: String,
        notes: String = "",
        assigneeUid: String? = null,
        assigneeRole: String? = null,
        scheduledFor: Long = 0L,
        dueAt: Long = 0L,
        repeat: String = "NONE",
        urgent: Boolean = false,
        targetType: String? = null,
        targetId: String? = null,
        targetLabel: String? = null,
        fromNexi: Boolean = false,
    ): Result {
        val data = JSONObject()
            .put("ownerUid", ownerUid).put("businessType", businessType).put("kind", kind)
            .put("title", title).put("notes", notes).put("repeat", repeat)
            .put("priority", if (urgent) "URGENT" else "NORMAL")
        if (!assigneeUid.isNullOrBlank()) data.put("assigneeUid", assigneeUid)
        if (!assigneeRole.isNullOrBlank()) data.put("assigneeRole", assigneeRole)
        if (scheduledFor > 0) data.put("scheduledFor", scheduledFor)
        if (dueAt > 0) data.put("dueAt", dueAt)
        if (!targetId.isNullOrBlank()) data.put("target", JSONObject().put("type", targetType ?: "").put("id", targetId).put("label", targetLabel ?: ""))
        if (fromNexi) data.put("source", "NEXI")
        return call("teamTaskCreate", data)
    }

    /** action: TAKE | DONE | CANCEL | REOPEN | APPROVE | REASSIGN */
    suspend fun updateTask(
        ownerUid: String,
        taskId: String,
        action: String,
        note: String = "",
        assigneeUid: String? = null,
        assigneeRole: String? = null,
    ): Result {
        val data = JSONObject().put("ownerUid", ownerUid).put("taskId", taskId).put("action", action).put("note", note)
        if (!assigneeUid.isNullOrBlank()) data.put("assigneeUid", assigneeUid)
        if (!assigneeRole.isNullOrBlank()) data.put("assigneeRole", assigneeRole)
        return call("teamTaskUpdate", data)
    }

    suspend fun setPayroll(
        ownerUid: String,
        businessType: String,
        memberUid: String,
        amount: Double,
        frequency: String,
        nextPayDate: Long,
        concept: String,
        active: Boolean = true,
    ): Result = call(
        "teamPayrollSet",
        JSONObject().put("ownerUid", ownerUid).put("businessType", businessType).put("memberUid", memberUid)
            .put("amount", amount).put("frequency", frequency).put("nextPayDate", nextPayDate)
            .put("concept", concept).put("active", active)
    )

    suspend fun registerPayment(
        ownerUid: String,
        businessType: String,
        memberUid: String,
        amount: Double,
        method: String,
        concept: String,
        periodLabel: String,
        note: String,
        clientId: String = UUID.randomUUID().toString(),
    ): Result = call(
        "teamPaymentRegister",
        JSONObject().put("ownerUid", ownerUid).put("businessType", businessType).put("memberUid", memberUid)
            .put("amount", amount).put("method", method).put("concept", concept)
            .put("periodLabel", periodLabel).put("note", note).put("clientId", clientId)
    )

    suspend fun voidPayment(ownerUid: String, paymentId: String, reason: String): Result =
        call("teamPaymentVoid", JSONObject().put("ownerUid", ownerUid).put("paymentId", paymentId).put("reason", reason))
}
