package com.gomezmart.app.team

import com.gomezmart.app.util.AiCreditsApi
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONArray
import org.json.JSONObject
import com.gomezmart.app.util.tr

/** Un negocio donde la cuenta trabaja (uno por tipo: un mismo dueño puede dar Hotel y Productos). */
data class TeamMembership(
    val ownerUid: String,
    val businessType: String,
    val businessName: String,
    val logoUrl: String,
    val role: String,
    val status: String,
    val permissions: Set<String>,
    val businessTypes: Set<String>,
) {
    val isActive: Boolean get() = status == "ACTIVE"
    val roleLabel: String get() = TeamPermissions.roleLabel(businessType, role)
}

/** Miembro del equipo, visto por el dueño. */
data class TeamMember(
    val uid: String,
    val name: String,
    val email: String,
    val status: String,
    val businessTypes: List<String>,
    val roles: Map<String, String>,
    val permissions: Set<String>,
) {
    val isActive: Boolean get() = status == "ACTIVE"
}

/** Código abierto (el código en claro solo se ve al crearlo). */
data class TeamInvite(
    val id: String,
    val businessType: String,
    val role: String,
    val boundEmail: String,
    val label: String,
    val codeHint: String,
    val expiresAt: Long,
)

data class TeamCatalogPermission(val key: String, val label: String, val types: List<String>, val appOnly: Boolean)
data class TeamCatalogRole(val key: String, val label: String, val permissions: List<String>)
data class TeamCatalog(
    val permissions: List<TeamCatalogPermission>,
    val roles: Map<String, List<TeamCatalogRole>>,
    val defaultRole: Map<String, String>,
) {
    fun permissionsFor(businessType: String) = permissions.filter { it.types.isEmpty() || businessType in it.types }
    fun rolesFor(businessType: String) = roles[businessType].orEmpty()
}

/**
 * Lectura del equipo en Firestore y llamadas a las Cloud Functions de equipo
 * (`functions/teamAccess.js`). Todo lo que cambia el equipo pasa por el servidor.
 */
object TeamRepository {

    /** Resultado de una acción: `message` ya viene en español desde el servidor. */
    data class Outcome<T>(val value: T?, val message: String) {
        val ok: Boolean get() = value != null
    }

    // ------------------------------------------------------------ lecturas

    fun parseMemberships(doc: DocumentSnapshot): List<TeamMembership> {
        val ownerUid = doc.id
        val status = doc.getString("status").orEmpty()
        @Suppress("UNCHECKED_CAST")
        val roles = (doc.get("roles") as? Map<String, Any?>).orEmpty()
        @Suppress("UNCHECKED_CAST")
        val perms = (doc.get("permissions") as? Map<String, Any?>).orEmpty().filterValues { it == true }.keys
        @Suppress("UNCHECKED_CAST")
        val businesses = (doc.get("businesses") as? Map<String, Any?>).orEmpty()
        val types = (doc.get("businessTypes") as? List<*>).orEmpty().map { it.toString() }.toSet()
        return types.map { type ->
            @Suppress("UNCHECKED_CAST")
            val biz = businesses[type] as? Map<String, Any?>
            TeamMembership(
                ownerUid = ownerUid,
                businessType = type,
                businessName = (biz?.get("name") as? String).orEmpty().ifBlank { "Negocio" },
                logoUrl = usableLogo(biz?.get("logoUrl") as? String),
                role = roles[type]?.toString().orEmpty(),
                status = status,
                permissions = perms,
                businessTypes = types,
            )
        }
    }

    /** Logo que se puede pintar: URL http(s) o imagen data:image completa; lo demás, "" (logo por defecto). */
    internal fun usableLogo(raw: String?): String {
        val url = raw?.trim().orEmpty()
        return when {
            url.startsWith("https://", true) || url.startsWith("http://", true) -> url
            // Los espejos viejos guardaban el base64 recortado a 500 caracteres: imagen rota (se veía en blanco).
            url.startsWith("data:image/", true) && url.length != 500 -> url
            else -> ""
        }
    }

    @Volatile private var businessesRefreshedAt = 0L
    private val backgroundScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    /**
     * Pide al servidor el nombre y el logo actuales de los negocios donde trabajo (el dueño pudo
     * cambiarlos). Como mucho una vez cada 30 min por proceso y con tiempo límite; si falla, se sigue.
     */
    private suspend fun refreshMyBusinessesIfStale(): Boolean {
        val nowMs = System.currentTimeMillis()
        if (nowMs - businessesRefreshedAt < 30 * 60_000L) return false
        businessesRefreshedAt = nowMs
        val r = withTimeoutOrNull(15_000L) { AiCreditsApi.call("teamRefreshMyBusinesses", JSONObject()) }
        if (r == null || !r.ok) {
            businessesRefreshedAt = 0L
            return false
        }
        return (r.result?.optInt("updated") ?: 0) > 0
    }

    /** Negocios donde trabajo (solo ACTIVOS). Nunca lanza: sin conexión devuelve lista vacía. */
    suspend fun loadMyMemberships(db: FirebaseFirestore, uid: String): List<TeamMembership> = try {
        val list = db.collection("users").document(uid).collection("memberships").get().await()
            .documents.flatMap { parseMemberships(it) }.filter { it.isActive && it.ownerUid != uid }
        // Nombre/logo al día en segundo plano: nunca retrasa la lista (quien la llama suele tener un
        // tiempo límite corto y, si se pasa, mostraba la lista vacía). La próxima lectura ya lo trae.
        if (list.isNotEmpty()) backgroundScope.launch { refreshMyBusinessesIfStale() }
        list
    } catch (e: Exception) {
        emptyList()
    }

    fun parseMember(doc: DocumentSnapshot): TeamMember {
        @Suppress("UNCHECKED_CAST")
        val roles = (doc.get("roles") as? Map<String, Any?>).orEmpty().mapValues { it.value.toString() }
        @Suppress("UNCHECKED_CAST")
        val perms = (doc.get("permissions") as? Map<String, Any?>).orEmpty().filterValues { it == true }.keys
        return TeamMember(
            uid = doc.id,
            name = doc.getString("name").orEmpty().ifBlank { "Colaborador" },
            email = doc.getString("email").orEmpty(),
            status = doc.getString("status").orEmpty(),
            businessTypes = (doc.get("businessTypes") as? List<*>).orEmpty().map { it.toString() },
            roles = roles,
            permissions = perms,
        )
    }

    fun parseInvite(doc: DocumentSnapshot): TeamInvite = TeamInvite(
        id = doc.id,
        businessType = doc.getString("businessType").orEmpty(),
        role = doc.getString("role").orEmpty(),
        boundEmail = doc.getString("boundEmail").orEmpty(),
        label = doc.getString("label").orEmpty(),
        codeHint = doc.getString("codeHint").orEmpty(),
        expiresAt = doc.getLong("expiresAt") ?: 0L,
    )

    // ------------------------------------------------------------ catálogo

    @Volatile private var cachedCatalog: TeamCatalog? = null

    internal fun parseCatalog(json: JSONObject): TeamCatalog {
        val perms = mutableListOf<TeamCatalogPermission>()
        val pa = json.optJSONArray("permissions") ?: JSONArray()
        for (i in 0 until pa.length()) {
            val p = pa.getJSONObject(i)
            perms += TeamCatalogPermission(p.getString("key"), p.optString("label"), p.optJSONArray("types").strings(), p.optBoolean("appOnly"))
        }
        val roles = mutableMapOf<String, List<TeamCatalogRole>>()
        val ro = json.optJSONObject("roles") ?: JSONObject()
        for (type in ro.keys()) {
            val arr = ro.getJSONArray(type)
            roles[type] = (0 until arr.length()).map { i ->
                val r = arr.getJSONObject(i)
                TeamCatalogRole(r.getString("key"), r.optString("label"), r.optJSONArray("permissions").strings())
            }
        }
        val defaults = mutableMapOf<String, String>()
        val d = json.optJSONObject("defaultRole") ?: JSONObject()
        for (k in d.keys()) defaults[k] = d.getString(k)
        return TeamCatalog(perms, roles, defaults)
    }

    private fun JSONArray?.strings(): List<String> =
        if (this == null) emptyList() else (0 until length()).map { getString(it) }

    suspend fun catalog(): Outcome<TeamCatalog> {
        cachedCatalog?.let { return Outcome(it, "") }
        val r = AiCreditsApi.call("teamGetCatalog", JSONObject())
        if (!r.ok || r.result == null) return Outcome(null, r.message)
        val c = runCatching { parseCatalog(r.result) }.getOrNull() ?: return Outcome(null, tr(com.gomezmart.app.R.string.c_no_se_pudo_leer_el_catalogo))
        cachedCatalog = c
        return Outcome(c, "")
    }

    // ------------------------------------------------------------ acciones

    data class CreatedInvite(val code: String, val expiresAt: Long, val inviteId: String)
    data class JoinedTeam(val ownerUid: String, val businessType: String, val businessName: String, val businessLogoUrl: String)

    private fun Map<String, Boolean>.toJson(): JSONObject = JSONObject().also { o -> forEach { (k, v) -> if (v) o.put(k, true) } }

    suspend fun createInvite(businessType: String, role: String, permissions: Map<String, Boolean>?, email: String?): Outcome<CreatedInvite> {
        val data = JSONObject().put("businessType", businessType).put("role", role)
        if (permissions != null) data.put("permissions", permissions.toJson())
        if (!email.isNullOrBlank()) data.put("email", email.trim())
        val r = AiCreditsApi.call("teamCreateInvite", data)
        val res = r.result
        return if (r.ok && res != null) {
            Outcome(CreatedInvite(res.optString("code"), res.optLong("expiresAt"), res.optString("inviteId")), "")
        } else Outcome(null, r.message)
    }

    suspend fun revokeInvite(inviteId: String): Outcome<Boolean> {
        val r = AiCreditsApi.call("teamRevokeInvite", JSONObject().put("inviteId", inviteId))
        return if (r.ok) Outcome(true, "") else Outcome(null, r.message)
    }

    suspend fun acceptInvite(code: String): Outcome<JoinedTeam> {
        val r = AiCreditsApi.call("teamAcceptInvite", JSONObject().put("code", code))
        val res = r.result
        return if (r.ok && res != null) {
            Outcome(
                JoinedTeam(res.optString("ownerUid"), res.optString("businessType"), res.optString("businessName"), res.optString("businessLogoUrl")),
                ""
            )
        } else Outcome(null, r.message)
    }

    suspend fun updateMember(
        memberUid: String,
        businessType: String? = null,
        role: String? = null,
        permissions: Map<String, Boolean>? = null,
        status: String? = null,
    ): Outcome<Boolean> {
        val data = JSONObject().put("memberUid", memberUid)
        if (businessType != null) data.put("businessType", businessType)
        if (role != null) data.put("role", role)
        if (permissions != null) data.put("permissions", permissions.toJson())
        if (status != null) data.put("status", status)
        val r = AiCreditsApi.call("teamUpdateMember", data)
        return if (r.ok) Outcome(true, "") else Outcome(null, r.message)
    }

    /** El dueño quita a un miembro (de un negocio o de todo). */
    suspend fun removeMember(memberUid: String, businessType: String? = null): Outcome<Boolean> {
        val data = JSONObject().put("memberUid", memberUid)
        if (businessType != null) data.put("businessType", businessType)
        val r = AiCreditsApi.call("teamRemoveMember", data)
        return if (r.ok) Outcome(true, "") else Outcome(null, r.message)
    }

    /** El miembro se sale del equipo de `ownerUid`. */
    suspend fun leaveTeam(ownerUid: String, businessType: String? = null): Outcome<Boolean> {
        val data = JSONObject().put("ownerUid", ownerUid)
        if (businessType != null) data.put("businessType", businessType)
        val r = AiCreditsApi.call("teamRemoveMember", data)
        return if (r.ok) Outcome(true, "") else Outcome(null, r.message)
    }
}
