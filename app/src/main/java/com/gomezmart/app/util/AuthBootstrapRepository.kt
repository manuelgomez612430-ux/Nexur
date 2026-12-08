package com.gomezmart.app.util

import android.util.Log
import com.google.firebase.auth.FirebaseUser
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.time.Duration.Companion.milliseconds

/**
 * Repositorio de arranque paralelo para inicio de sesión (Google / Email) y carga de entornos.
 *
 * Elimina el cuello de botella de ~15 consultas secuenciales duplicadas entre `LoginActivity`
 * y `WelcomeRoleActivity`:
 * 1. Ejecuta `users/{uid}`, `users/{uid}/profile/info`, `users/{uid}/settings` y `users/{uid}/memberships`
 *    en paralelo dentro de una sola ronda de red.
 * 2. Mantiene una caché efímera en memoria por UID para que `WelcomeRoleActivity` reutilice el
 *    resultado en 0 ms sin repetir llamadas a Firestore.
 * 3. Detecta módulos activos usando el mapa resumido `activeModules` en `users/{uid}` o, para
 *    cuentas antiguas sin resumen, ejecuta las 7 consultas `.limit(1)` en paralelo una sola vez
 *    y persiste el resumen en segundo plano para futuros inicios de sesión.
 */
object AuthBootstrapRepository {

    private const val TAG = "AuthBootstrapRepo"
    private const val CACHE_TTL_MS = 60_000L

    data class BootstrapPayload(
        val uid: String,
        val rootDoc: DocumentSnapshot?,
        val profileDoc: DocumentSnapshot?,
        val settingsDocs: List<DocumentSnapshot>,
        /** Negocios donde trabaja como miembro ACTIVO del equipo (uno por tipo de negocio). */
        val collabMemberships: List<com.gomezmart.app.team.TeamMembership>,
        val fetchedAtMs: Long = System.currentTimeMillis()
    ) {
        /**
         * true si de verdad pudimos consultar la cuenta. Un documento en null significa que la lectura
         * falló o tardó demasiado (red lenta, sin señal, token recién emitido), y uno inexistente leído
         * de la caché local tampoco prueba nada. Sin esto, un fallo de red hacía creer que la cuenta
         * era nueva y mandaba al usuario a "Registrar".
         */
        val identityVerified: Boolean
            get() = isConclusive(rootDoc) || isConclusive(profileDoc)

        /** Señales de que la cuenta ya existía aunque le falte el nombre en la nube. */
        val hasAccountFootprint: Boolean
            get() = profileDoc?.exists() == true ||
                settingsDocs.isNotEmpty() ||
                rootDoc?.getString("username")?.isNotBlank() == true ||
                rootDoc?.get("activeModules") != null ||
                rootDoc?.get("name") != null || rootDoc?.get("user_full_name") != null

        private fun isConclusive(doc: DocumentSnapshot?): Boolean =
            doc != null && (doc.exists() || !doc.metadata.isFromCache)
    }

    data class ModuleExistenceResult(
        val hasHotel: Boolean,
        val hasLoans: Boolean,
        val hasProducts: Boolean
    )

    @Volatile
    private var cachedPayload: BootstrapPayload? = null

    private val markedActiveKeys = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    fun clearCache() {
        cachedPayload = null
        markedActiveKeys.clear()
    }

    fun isExploringSystem(context: android.content.Context, businessType: String): Boolean {
        val norm = AccountRoleResolver.normalizeBusinessType(businessType)
        if (norm.isEmpty()) return false
        return context.getSharedPreferences("BusinessPrefs", android.content.Context.MODE_PRIVATE)
            .getBoolean("is_exploring_$norm", false)
    }

    fun setExploringSystem(context: android.content.Context, businessType: String, exploring: Boolean) {
        val norm = AccountRoleResolver.normalizeBusinessType(businessType)
        if (norm.isEmpty()) return
        context.getSharedPreferences("BusinessPrefs", android.content.Context.MODE_PRIVATE)
            .edit()
            .putBoolean("is_exploring_$norm", exploring)
            .apply()
    }

    /**
     * Marca en Firestore (`users/{uid}.activeModules.{hotel|loans|products}`) si un sistema
     * tiene datos reales o fue eliminado. Al activarse (`active = true`), sale automáticamente
     * del Modo Exploración.
     */
    suspend fun markModuleActive(
        context: android.content.Context,
        db: FirebaseFirestore,
        uid: String,
        businessType: String,
        active: Boolean
    ) = withContext(Dispatchers.IO) {
        val norm = AccountRoleResolver.normalizeBusinessType(businessType)
        if (norm.isEmpty() || uid.isBlank()) return@withContext

        if (active) {
            setExploringSystem(context, norm, false)
        }

        val fieldKey = when (norm) {
            "HOTEL" -> "hotel"
            "LOANS" -> "loans"
            else -> "products"
        }
        val throttleKey = "$uid|$fieldKey"
        if (active && markedActiveKeys.contains(throttleKey)) {
            return@withContext
        }

        try {
            db.collection("users").document(uid)
                .set(
                    mapOf(
                        "activeModules" to mapOf(
                            fieldKey to active,
                            "updatedAt" to System.currentTimeMillis()
                        )
                    ),
                    SetOptions.merge()
                )
                .await()
            if (active) {
                markedActiveKeys.add(throttleKey)
            } else {
                markedActiveKeys.remove(throttleKey)
            }
            cachedPayload = null
        } catch (e: Exception) {
            Log.w(TAG, "No se pudo actualizar activeModules.$fieldKey=$active: ${e.message}")
        }
    }

    fun peekValidBootstrap(uid: String): BootstrapPayload? {
        val current = cachedPayload ?: return null
        if (current.uid != uid) return null
        if (System.currentTimeMillis() - current.fetchedAtMs > CACHE_TTL_MS) {
            cachedPayload = null
            return null
        }
        return current
    }

    /**
     * Descarga en paralelo toda la información base de la sesión del usuario.
     */
    suspend fun fetchSessionBootstrap(
        db: FirebaseFirestore,
        user: FirebaseUser,
        timeoutMs: Long = 5000L
    ): BootstrapPayload = withContext(Dispatchers.IO) {
        val uid = user.uid

        val payload = coroutineScope {
            val rootDeferred = async {
                try {
                    withTimeoutOrNull(timeoutMs.milliseconds) {
                        db.collection("users").document(uid).get().await()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error leyendo users/$uid: ${e.message}")
                    null
                }
            }

            val profileDeferred = async {
                try {
                    withTimeoutOrNull(timeoutMs.milliseconds) {
                        db.collection("users").document(uid)
                            .collection("profile").document("info")
                            .get().await()
                    }
                } catch (e: Exception) {
                    Log.w(TAG, "Error leyendo profile/info: ${e.message}")
                    null
                }
            }

            val settingsDeferred = async {
                try {
                    withTimeoutOrNull(timeoutMs.milliseconds) {
                        db.collection("users").document(uid)
                            .collection("settings")
                            .get().await()
                            .documents
                    } ?: emptyList()
                } catch (e: Exception) {
                    Log.w(TAG, "Error leyendo settings: ${e.message}")
                    emptyList()
                }
            }

            val collabsDeferred = async {
                try {
                    withTimeoutOrNull(timeoutMs.milliseconds) {
                        com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, uid)
                    } ?: emptyList()
                } catch (e: Exception) {
                    Log.w(TAG, "Error leyendo memberships: ${e.message}")
                    emptyList()
                }
            }

            BootstrapPayload(
                uid = uid,
                rootDoc = rootDeferred.await(),
                profileDoc = profileDeferred.await(),
                settingsDocs = settingsDeferred.await(),
                collabMemberships = collabsDeferred.await(),
                fetchedAtMs = System.currentTimeMillis()
            )
        }

        // Un resultado incompleto (sin red) no se guarda: así Bienvenida y el reintento leen de nuevo.
        cachedPayload = if (payload.identityVerified) payload else null
        payload
    }

    /**
     * Determina qué módulos de negocio tienen datos en la nube para este usuario.
     * - Si el documento raíz ya contiene el resumen `activeModules`, resuelve en 0 ms.
     * - Si no existe (cuenta legacy), consulta las 7 subcolecciones en paralelo (1 solo RTT)
     *   y guarda el resumen `activeModules` en Firestore sin bloquear la navegación.
     */
    suspend fun detectCloudActiveModules(
        db: FirebaseFirestore,
        uid: String,
        rootDoc: DocumentSnapshot?,
        timeoutMs: Long = 3500L
    ): ModuleExistenceResult = withContext(Dispatchers.IO) {
        val cachedMap = rootDoc?.get("activeModules") as? Map<*, *>
        if (cachedMap != null && cachedMap.containsKey("hotel") &&
            cachedMap.containsKey("loans") && cachedMap.containsKey("products")
        ) {
            return@withContext ModuleExistenceResult(
                hasHotel = cachedMap["hotel"] == true,
                hasLoans = cachedMap["loans"] == true,
                hasProducts = cachedMap["products"] == true
            )
        }

        val userRef = db.collection("users").document(uid)

        val result = coroutineScope {
            suspend fun probeNonEmpty(subcollection: String): Boolean? {
                return try {
                    withTimeoutOrNull(timeoutMs.milliseconds) {
                        !userRef.collection(subcollection).limit(1).get().await().isEmpty
                    }
                } catch (_: Exception) {
                    null
                }
            }

            val roomsD = async { probeNonEmpty("hotel_rooms") }
            val bookingsD = async { probeNonEmpty("hotel_bookings") }
            val loansD = async { probeNonEmpty("loans") }
            val loanClientsD = async { probeNonEmpty("loan_clients") }
            val debtorsD = async { probeNonEmpty("debtors") }
            val inventoryD = async { probeNonEmpty("inventory") }
            val productsD = async { probeNonEmpty("products") }
            val salesD = async { probeNonEmpty("sales") }

            val rooms = roomsD.await()
            val bookings = bookingsD.await()
            val loans = loansD.await()
            val loanClients = loanClientsD.await()
            val debtors = debtorsD.await()
            val inventory = inventoryD.await()
            val products = productsD.await()
            val sales = salesD.await()

            val allProbesCompleted = rooms != null && bookings != null &&
                loans != null && loanClients != null && debtors != null &&
                inventory != null && products != null && sales != null

            val resolved = ModuleExistenceResult(
                hasHotel = (rooms == true) || (bookings == true),
                hasLoans = (loans == true) || (loanClients == true),
                hasProducts = (inventory == true) || (products == true) || (sales == true) || (debtors == true)
            )

            // Persistir el resumen en segundo plano solo si todas las sondas respondieron
            if (allProbesCompleted) {
                try {
                    userRef.set(
                        mapOf(
                            "activeModules" to mapOf(
                                "hotel" to resolved.hasHotel,
                                "loans" to resolved.hasLoans,
                                "products" to resolved.hasProducts,
                                "updatedAt" to System.currentTimeMillis()
                            )
                        ),
                        SetOptions.merge()
                    )
                } catch (_: Exception) {}
            }

            resolved
        }

        result
    }
}
