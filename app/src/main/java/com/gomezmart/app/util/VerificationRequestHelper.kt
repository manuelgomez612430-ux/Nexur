package com.gomezmart.app.util

import android.content.Context
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.widget.ProgressBar
import android.widget.RadioButton
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.R
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.Locale

/**
 * Orquestador único del flujo de Solicitud de Verificación Oficial (`✓`).
 *
 * Reglas:
 * 1. Solo usuarios con Plan Pro (`PRO_15`) o Premium (`VIP_30`) activo pueden solicitar verificación.
 * 2. Usuarios gratuitos (`NORMAL`) ven un diálogo claro con acceso directo a planes Pro y Premium.
 * 3. El usuario elegible puede solicitar verificación para su Tienda publicada (`STORE`)
 *    o su Cuenta personal (`ACCOUNT`), enviando la solicitud a `verification_requests/{uid}`.
 * 4. Si ya existe una solicitud en revisión (`PENDING`), permite consultarla o cancelarla.
 */
object VerificationRequestHelper {

    data class PublishedStoreOption(
        val businessType: String,
        val businessName: String
    ) {
        val displayLabel: String
            get() {
                val typeLabel = when (businessType.uppercase(Locale.ROOT)) {
                    "HOTEL" -> "Hospedaje"
                    "LOANS" -> "Financiera"
                    else -> "Tienda"
                }
                return "$businessName ($typeLabel)"
            }
    }

    fun openOrPrompt(
        activity: FragmentActivity,
        preferredScope: String? = null,
        preferredBusinessType: String? = null,
        preferredBusinessName: String? = null,
        onStateChanged: (() -> Unit)? = null
    ) {
        if (activity.isFinishing || activity.isDestroyed) return
        val auth = FirebaseAuth.getInstance()
        val user = auth.currentUser
        val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        if (user == null || user.isAnonymous || prefs.getBoolean("is_guest", false)) {
            Toast.makeText(activity, "Inicia sesión para gestionar tu verificación oficial.", Toast.LENGTH_SHORT).show()
            return
        }

        val db = FirebaseFirestore.getInstance()
        activity.lifecycleScope.launch {
            val userDoc = withContext(Dispatchers.IO) {
                runCatching { db.collection("users").document(user.uid).get().await() }.getOrNull()
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch

            if (userDoc != null && userDoc.exists()) {
                BillingManager.syncFromUserDocument(activity, userDoc)
            }

            val identityState = if (userDoc != null && userDoc.exists()) {
                UserPlanVisualHelper.resolveFromDocument(userDoc)
            } else {
                UserPlanVisualHelper.resolveFromLocalCache(
                    rawPlanTier = BillingManager.getActiveTier(activity),
                    planExpiresAt = if (BillingManager.hasActiveCourtesyPlan(activity)) BillingManager.getCourtesyExpiresAt(activity) else 0L,
                    rawVerificationStatus = prefs.getString("user_verification_status", null),
                    rawIsVerified = prefs.getBoolean("user_is_verified", false)
                )
            }

            // 1. Verificar si está revocado por administración
            if (identityState.verificationStatus == UserPlanVisualHelper.VerificationStatus.REVOKED) {
                AlertDialog.Builder(activity)
                    .setTitle("Verificación no disponible")
                    .setMessage("Tu insignia oficial fue revocada por la administración de GoMezMart. Si crees que es un error, comunícate con soporte.")
                    .setPositiveButton("Entendido", null)
                    .show()
                return@launch
            }

            // 2. Verificar si ya está aprobado pero pausado por plan vencido (Opción A)
            if (identityState.isVerificationPausedByPlan) {
                AlertDialog.Builder(activity)
                    .setTitle("Verificación pausada temporalmente")
                    .setMessage(
                        "Tu cuenta ya cuenta con aprobación oficial, pero la insignia ✓ se pausó al vencer tu plan Pro o Premium.\n\n" +
                            "Al renovar tu Plan Pro o Premium, tu verificación oficial se reactivará automáticamente."
                    )
                    .setPositiveButton("Ver planes Pro y Premium") { _, _ ->
                        BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity))
                    }
                    .setNegativeButton("Más tarde", null)
                    .show()
                return@launch
            }

            // 3. Usuarios en plan gratuito NO pueden solicitar verificación
            if (!UserPlanVisualHelper.canRequestVerification(identityState.planTier)) {
                AlertDialog.Builder(activity)
                    .setTitle("Beneficio exclusivo Pro y Premium")
                    .setMessage(
                        "La solicitud de Verificación Oficial (✓) está disponible únicamente para cuentas con Plan Pro o Plan Premium activo.\n\n" +
                            "Activa un plan para acceder a la nube, Nexi IA y solicitar la verificación de tu cuenta o tienda publicada."
                    )
                    .setPositiveButton("Ver planes Pro y Premium") { _, _ ->
                        BillingManager.showSubscriptionBottomSheet(activity, BillingManager(activity))
                    }
                    .setNegativeButton("Cerrar", null)
                    .show()
                return@launch
            }

            // 4. Si ya está oficialmente verificado y activo
            if (identityState.isOfficiallyVerified) {
                val scopeLabel = if (identityState.verifiedScope.equals("STORE", ignoreCase = true)) {
                    "tu tienda publicada y perfil"
                } else {
                    "tu cuenta oficial"
                }
                AlertDialog.Builder(activity)
                    .setTitle("¡Ya estás verificado!")
                    .setIcon(R.drawable.ic_verified_official)
                    .setMessage("La insignia azul oficial (✓) está activa en $scopeLabel mientras mantengas vigente tu ${UserPlanVisualHelper.getPlanDisplayName(identityState.planTier)}.")
                    .setPositiveButton("Excelente", null)
                    .show()
                return@launch
            }

            // 5. Si ya tiene solicitud pendiente
            if (identityState.verificationStatus == UserPlanVisualHelper.VerificationStatus.PENDING) {
                AlertDialog.Builder(activity)
                    .setTitle("Solicitud en revisión")
                    .setMessage(
                        "Ya enviaste una solicitud de Verificación Oficial. Nuestro equipo la revisará pronto y recibirás un aviso en tu buzón del Sistema GoMezMart."
                    )
                    .setPositiveButton("Entendido", null)
                    .setNeutralButton("Cancelar solicitud") { _, _ ->
                        cancelPendingRequest(activity, onStateChanged)
                    }
                    .show()
                return@launch
            }

            // 6. Elegible (NONE o REJECTED) con Plan Pro o Premium -> abrir BottomSheet
            showRequestBottomSheet(
                activity = activity,
                uid = user.uid,
                planTier = identityState.planTier,
                preferredScope = preferredScope,
                preferredBusinessType = preferredBusinessType,
                preferredBusinessName = preferredBusinessName,
                onStateChanged = onStateChanged
            )
        }
    }

    fun cancelPendingRequest(
        activity: FragmentActivity,
        onStateChanged: (() -> Unit)? = null
    ) {
        val uid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        val db = FirebaseFirestore.getInstance()
        val now = System.currentTimeMillis()
        activity.lifecycleScope.launch {
            val ok = withContext(Dispatchers.IO) {
                runCatching {
                    db.collection("verification_requests").document(uid)
                        .set(
                            mapOf(
                                "status" to "CANCELLED",
                                "updatedAt" to now
                            ),
                            SetOptions.merge()
                        ).await()
                    db.collection("users").document(uid)
                        .set(
                            mapOf(
                                "verificationStatus" to "NONE",
                                "updatedAt" to now
                            ),
                            SetOptions.merge()
                        ).await()
                }.isSuccess
            }
            if (activity.isFinishing || activity.isDestroyed) return@launch
            if (ok) {
                activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                    .edit()
                    .putString("user_verification_status", "NONE")
                    .apply()
                Toast.makeText(activity, "Solicitud cancelada", Toast.LENGTH_SHORT).show()
                onStateChanged?.invoke()
            } else {
                Toast.makeText(activity, "No se pudo cancelar ahora. Revisa tu conexión.", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showRequestBottomSheet(
        activity: FragmentActivity,
        uid: String,
        planTier: UserPlanVisualHelper.PlanTier,
        preferredScope: String?,
        preferredBusinessType: String?,
        preferredBusinessName: String?,
        onStateChanged: (() -> Unit)?
    ) {
        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_verification_request, null)
        dialog.setContentView(view)

        val tvPlanPill = view.findViewById<TextView>(R.id.tvVerifReqPlanPill)
        val cardStore = view.findViewById<MaterialCardView>(R.id.cardVerifScopeStore)
        val cardAccount = view.findViewById<MaterialCardView>(R.id.cardVerifScopeAccount)
        val rbStore = view.findViewById<RadioButton>(R.id.rbVerifScopeStore)
        val rbAccount = view.findViewById<RadioButton>(R.id.rbVerifScopeAccount)
        val tvStoreSummary = view.findViewById<TextView>(R.id.tvVerifReqStoreSummary)
        val btnChangeStore = view.findViewById<TextView>(R.id.btnChangeVerifStore)
        val etDocId = view.findViewById<TextInputEditText>(R.id.etVerifDocumentId)
        val etNotes = view.findViewById<TextInputEditText>(R.id.etVerifNotes)
        val btnSubmit = view.findViewById<MaterialButton>(R.id.btnSubmitVerificationRequest)
        val pbSubmit = view.findViewById<ProgressBar>(R.id.pbSubmitVerification)
        val btnCancel = view.findViewById<TextView>(R.id.btnCancelVerificationSheet)

        UserPlanVisualHelper.applyPlanBadge(tvPlanPill, planTier, compact = true)

        val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val savedDni = prefs.getString("user_dni", "").orEmpty()
        if (savedDni.isNotBlank()) {
            etDocId.setText(savedDni)
        }

        val publishedStores = mutableListOf<PublishedStoreOption>()
        var selectedStoreIndex = 0
        var selectedScope = if (preferredScope.equals("STORE", ignoreCase = true)) "STORE" else "ACCOUNT"

        fun updateSelectionUI() {
            val hasStore = publishedStores.isNotEmpty()
            if (!hasStore && selectedScope == "STORE") {
                selectedScope = "ACCOUNT"
            }

            val isStoreSelected = selectedScope == "STORE" && hasStore
            rbStore.isChecked = isStoreSelected
            rbAccount.isChecked = !isStoreSelected

            val accent = if (planTier == UserPlanVisualHelper.PlanTier.PREMIUM) {
                UserPlanVisualHelper.COLOR_PREMIUM_GOLD_STROKE
            } else {
                UserPlanVisualHelper.COLOR_PRO_BLUE_STROKE
            }
            val muted = Color.parseColor("#E2E8F0")

            cardStore.strokeColor = if (isStoreSelected) accent else muted
            cardStore.strokeWidth = ((if (isStoreSelected) 1.8f else 1.2f) * activity.resources.displayMetrics.density).toInt()
            cardStore.alpha = if (hasStore) 1.0f else 0.58f

            cardAccount.strokeColor = if (!isStoreSelected) accent else muted
            cardAccount.strokeWidth = ((if (!isStoreSelected) 1.8f else 1.2f) * activity.resources.displayMetrics.density).toInt()

            if (hasStore) {
                val chosen = publishedStores[selectedStoreIndex.coerceIn(0, publishedStores.lastIndex)]
                tvStoreSummary.text = "Seleccionada: ${chosen.displayLabel}"
                btnChangeStore.visibility = if (publishedStores.size > 1) View.VISIBLE else View.GONE
            } else {
                tvStoreSummary.text = "Aún no tienes una tienda publicada en Mercado. Puedes verificar tu cuenta personal."
                btnChangeStore.visibility = View.GONE
            }
        }

        // Inicializar con la tienda preferida si viene desde StoreProfileActivity
        if (!preferredBusinessType.isNullOrBlank() && !preferredBusinessName.isNullOrBlank()) {
            publishedStores.add(PublishedStoreOption(preferredBusinessType.uppercase(Locale.ROOT), preferredBusinessName))
            selectedScope = "STORE"
        }
        updateSelectionUI()

        // Cargar tiendas publicadas reales desde Firestore
        val db = FirebaseFirestore.getInstance()
        activity.lifecycleScope.launch {
            val remoteStores = withContext(Dispatchers.IO) {
                fetchPublishedStores(db, uid)
            }
            if (!dialog.isShowing || activity.isFinishing || activity.isDestroyed) return@launch
            if (remoteStores.isNotEmpty()) {
                publishedStores.clear()
                publishedStores.addAll(remoteStores)
                val preferredIdx = if (!preferredBusinessType.isNullOrBlank()) {
                    publishedStores.indexOfFirst { it.businessType.equals(preferredBusinessType, ignoreCase = true) }
                } else -1
                selectedStoreIndex = if (preferredIdx >= 0) preferredIdx else 0
                if (preferredScope.isNullOrBlank() || preferredScope.equals("STORE", ignoreCase = true)) {
                    selectedScope = "STORE"
                }
            }
            updateSelectionUI()
        }

        cardStore.setOnClickListener {
            if (publishedStores.isEmpty()) {
                Toast.makeText(
                    activity,
                    "Primero publica una tienda en el Mercado, o selecciona Cuenta Personal.",
                    Toast.LENGTH_SHORT
                ).show()
                return@setOnClickListener
            }
            selectedScope = "STORE"
            updateSelectionUI()
        }

        cardAccount.setOnClickListener {
            selectedScope = "ACCOUNT"
            updateSelectionUI()
        }

        btnChangeStore.setOnClickListener {
            if (publishedStores.size <= 1) return@setOnClickListener
            val labels = publishedStores.map { it.displayLabel }.toTypedArray()
            AlertDialog.Builder(activity)
                .setTitle("Elige el negocio a verificar")
                .setSingleChoiceItems(labels, selectedStoreIndex) { dlg, which ->
                    selectedStoreIndex = which
                    selectedScope = "STORE"
                    updateSelectionUI()
                    dlg.dismiss()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSubmit.setOnClickListener {
            val authUser = FirebaseAuth.getInstance().currentUser ?: return@setOnClickListener
            val chosenStore = if (selectedScope == "STORE" && publishedStores.isNotEmpty()) {
                publishedStores[selectedStoreIndex.coerceIn(0, publishedStores.lastIndex)]
            } else {
                null
            }
            val finalScope = if (chosenStore != null) "STORE" else "ACCOUNT"
            val docId = etDocId.text?.toString()?.trim().orEmpty()
            val notes = etNotes.text?.toString()?.trim().orEmpty()
            val displayName = prefs.getString("user_full_name", authUser.displayName).orEmpty().ifBlank { "Usuario" }
            val photoUrl = prefs.getString("user_photo_url", authUser.photoUrl?.toString()).orEmpty()
            val email = authUser.email ?: prefs.getString("user_email", "").orEmpty()
            val now = System.currentTimeMillis()

            btnSubmit.isEnabled = false
            btnSubmit.text = ""
            pbSubmit.visibility = View.VISIBLE

            activity.lifecycleScope.launch {
                val success = withContext(Dispatchers.IO) {
                    runCatching {
                        val requestPayload = hashMapOf<String, Any>(
                            "uid" to uid,
                            "userName" to displayName,
                            "userEmail" to email,
                            "userPhotoUrl" to photoUrl,
                            "planTier" to planTier.rawCode,
                            "requestScope" to finalScope,
                            "businessType" to (chosenStore?.businessType ?: ""),
                            "businessName" to (chosenStore?.businessName ?: ""),
                            "documentId" to docId,
                            "notes" to notes,
                            "status" to "PENDING",
                            "rejectionReason" to "",
                            "createdAt" to now,
                            "updatedAt" to now
                        )
                        db.collection("verification_requests").document(uid)
                            .set(requestPayload, SetOptions.merge())
                            .await()

                        db.collection("users").document(uid)
                            .set(
                                mapOf(
                                    "verificationStatus" to "PENDING",
                                    "verificationRequestedAt" to now,
                                    "verificationRequestScope" to finalScope,
                                    "updatedAt" to now
                                ),
                                SetOptions.merge()
                            )
                            .await()
                    }.isSuccess
                }

                if (activity.isFinishing || activity.isDestroyed) return@launch

                if (success) {
                    prefs.edit()
                        .putString("user_verification_status", "PENDING")
                        .apply()
                    Toast.makeText(
                        activity,
                        "✅ Solicitud de verificación enviada. Te avisaremos pronto.",
                        Toast.LENGTH_LONG
                    ).show()
                    dialog.dismiss()
                    onStateChanged?.invoke()
                } else {
                    btnSubmit.isEnabled = true
                    btnSubmit.text = "Enviar solicitud de verificación"
                    pbSubmit.visibility = View.GONE
                    Toast.makeText(
                        activity,
                        "No se pudo enviar la solicitud. Verifica tu conexión a internet.",
                        Toast.LENGTH_LONG
                    ).show()
                }
            }
        }

        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (sheet != null) {
                BottomSheetBehavior.from(sheet).state = BottomSheetBehavior.STATE_EXPANDED
            }
        }
        dialog.show()
    }

    private suspend fun fetchPublishedStores(
        db: FirebaseFirestore,
        uid: String
    ): List<PublishedStoreOption> {
        val result = mutableListOf<PublishedStoreOption>()
        val types = listOf("PRODUCTS", "HOTEL", "LOANS")
        try {
            val snap = db.collection("users").document(uid).collection("settings").get().await()
            for (doc in snap.documents) {
                val idUpper = doc.id.uppercase(Locale.ROOT)
                if (idUpper !in types) continue
                val isOnline = (doc.getBoolean("is_online") == true) ||
                    (doc.getBoolean("is_online_store") == true)
                if (!isOnline) continue
                val name = doc.getString("business_name")
                    ?: doc.getString("${idUpper}_name")
                    ?: doc.getString("name")
                    ?: ""
                if (name.isNotBlank()) {
                    result.add(PublishedStoreOption(businessType = idUpper, businessName = name.trim()))
                }
            }
        } catch (_: Exception) {}
        return result
    }
}
