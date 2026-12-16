package com.gomezmart.app.util

import android.content.Context
import android.view.View
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import java.util.Locale

/**
 * Sistema unificado de moderación y denuncias (Trust & Safety) compatible con el Panel Web Admin.
 *
 * Colección Firestore: `moderation_reports/{reportId}`
 * Campos de moderación en `users/{uid}/settings/{RUBRO}`, `users/{uid}`, productos y reseñas:
 *  - `is_banned`: Boolean
 *  - `ban_reason`: String
 *  - `verification_revoked`: Boolean
 *  - `is_hidden_by_admin`: Boolean
 */
object ModerationReportHelper {

    const val COLLECTION_MODERATION_REPORTS = "moderation_reports"
    const val COLLECTION_ERROR_REPORTS = "error_reports"

    enum class TargetType {
        STORE,
        USER,
        PRODUCT,
        REVIEW
    }

    private data class ReasonOption(
        val code: String,
        val label: String
    )

    private val storeReasons = listOf(
        ReasonOption("SCAM_FRAUD", tr(R.string.c_estafa_o_fraude)),
        ReasonOption("OFFENSIVE_CONTENT", tr(R.string.c_contenido_ofensivo_o_inapropiado)),
        ReasonOption("COUNTERFEIT_MISLEADING", tr(R.string.c_informacion_falsa_o_enganosa)),
        ReasonOption("IMPERSONATION", tr(R.string.c_suplantacion_de_negocio)),
        ReasonOption("SPAM_ABUSE", tr(R.string.c_spam_o_abuso)),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    private val loanStoreReasons = listOf(
        ReasonOption("SCAM_FRAUD", tr(R.string.c_pidio_pago_o_deposito_por_adelantado)),
        ReasonOption("COUNTERFEIT_MISLEADING", tr(R.string.c_tasas_o_condiciones_ocultas_enganosas)),
        ReasonOption("HARASSMENT_ABUSE", tr(R.string.c_cobranza_abusiva_amenazas_o_acoso)),
        ReasonOption("IMPERSONATION", tr(R.string.c_suplantacion_de_entidad_financiera_o_ban)),
        ReasonOption("SPAM_ABUSE", tr(R.string.c_publicidad_enganosa_o_spam)),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    private val productStoreReasons = listOf(
        ReasonOption("PROHIBITED_ITEM", tr(R.string.c_vende_productos_prohibidos_o_ilegales)),
        ReasonOption("COUNTERFEIT_MISLEADING", tr(R.string.c_falsificacion_precios_o_fotos_enganosas)),
        ReasonOption("SCAM_FRAUD", tr(R.string.c_cobro_sin_entrega_o_intento_de)),
        ReasonOption("IMPERSONATION", tr(R.string.c_suplantacion_de_marca_o_tienda_oficial)),
        ReasonOption("SPAM_ABUSE", tr(R.string.c_catalogo_falso_o_spam)),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    private val userReasons = listOf(
        ReasonOption("HARASSMENT_ABUSE", tr(R.string.c_acoso_o_lenguaje_ofensivo)),
        ReasonOption("SCAM_FRAUD", tr(R.string.c_intento_de_estafa_o_fraude)),
        ReasonOption("SPAM", tr(R.string.c_spam_o_mensajes_no_deseados)),
        ReasonOption("IMPERSONATION", tr(R.string.c_cuenta_falsa_o_suplantacion)),
        ReasonOption("INAPPROPRIATE_CONTENT", "🔞 Contenido inapropiado"),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    private val productReasons = listOf(
        ReasonOption("PROHIBITED_ITEM", tr(R.string.c_producto_o_servicio_prohibido)),
        ReasonOption("COUNTERFEIT_MISLEADING", tr(R.string.c_precio_foto_o_descripcion_enganosa)),
        ReasonOption("SCAM_FRAUD", "🚨 Posible estafa"),
        ReasonOption("OFFENSIVE_CONTENT", tr(R.string.c_imagen_o_texto_ofensivo)),
        ReasonOption("SPAM_ABUSE", tr(R.string.c_publicacion_duplicada_o_spam)),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    private val reviewReasons = listOf(
        ReasonOption("OFFENSIVE_CONTENT", tr(R.string.c_insultos_o_contenido_ofensivo)),
        ReasonOption("FAKE_REVIEW", tr(R.string.c_resena_falsa_o_malintencionada)),
        ReasonOption("SPAM", tr(R.string.c_spam_o_publicidad)),
        ReasonOption("HARASSMENT_ABUSE", tr(R.string.c_acoso_o_amenazas)),
        ReasonOption("OTHER", "📝 Otro motivo")
    )

    /**
     * Comprueba si un documento de tienda o usuario está inhabilitado/suspendido por el Admin Web.
     */
    fun isDocBanned(doc: DocumentSnapshot?): Boolean {
        if (doc == null || !doc.exists()) return false
        return when (val raw = doc.get("is_banned")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    /**
     * Comprueba si un producto, habitación o reseña fue ocultado por moderación del Admin Web.
     */
    fun isDocHiddenByAdmin(doc: DocumentSnapshot?): Boolean {
        if (doc == null || !doc.exists()) return false
        if (isDocBanned(doc)) return true
        return when (val raw = doc.get("is_hidden_by_admin")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    fun getBanReason(doc: DocumentSnapshot?): String {
        return doc?.getString("ban_reason")?.trim().orEmpty()
    }

    /**
     * Comprueba si el Admin Web revocó manualmente la verificación de esta tienda.
     */
    fun isVerificationRevoked(doc: DocumentSnapshot?): Boolean {
        if (doc == null || !doc.exists()) return false
        return when (val raw = doc.get("verification_revoked")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    /**
     * Devuelve true solo si la tienda tiene `is_verified == true` y no fue des-verificada por el Admin Web.
     */
    fun isEffectiveVerified(doc: DocumentSnapshot?): Boolean {
        if (doc == null || !doc.exists()) return false
        if (isVerificationRevoked(doc)) return false
        return when (val raw = doc.get("is_verified")) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    /**
     * Resuelve si un negocio está verificado considerando documentos hermanos de settings
     * (por ejemplo `settings/business` y `settings/PRODUCTS` comparten el rubro de tienda).
     * Si cualquiera de los documentos del mismo grupo tiene `verification_revoked == true`, devuelve false.
     */
    fun isGroupVerified(docs: List<DocumentSnapshot>, targetBusinessType: String): Boolean {
        if (docs.isEmpty()) return false
        val targetGroup = normalizeRubroGroup(targetBusinessType)
        val matchingDocs = docs.filter { doc ->
            val docType = doc.getString("business_type")?.takeIf { it.isNotBlank() } ?: doc.id
            normalizeRubroGroup(docType) == targetGroup || doc.id.equals("business", ignoreCase = true) && targetGroup == "PRODUCTS"
        }
        val candidates = if (matchingDocs.isNotEmpty()) matchingDocs else docs
        if (candidates.any { isVerificationRevoked(it) }) return false
        return candidates.any { isEffectiveVerified(it) }
    }

    private fun normalizeRubroGroup(rawType: String): String {
        return when (rawType.trim().uppercase(Locale.ROOT)) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }
    }

    fun showReportStoreDialog(
        activity: BaseActivity,
        storeOwnerUid: String,
        storeName: String,
        businessType: String
    ) {
        if (activity.requireLoginForGuest(tr(R.string.c_reportar_una_tienda))) return
        val normalizedRubro = businessType.uppercase(Locale.ROOT).ifBlank { "PRODUCTS" }
        showReportSheet(
            activity = activity,
            targetType = TargetType.STORE,
            targetUid = storeOwnerUid,
            targetName = storeName.ifBlank { "Tienda GoMezMart" },
            businessType = normalizedRubro,
            targetDocPath = "users/$storeOwnerUid/settings/$normalizedRubro",
            contextId = ""
        )
    }

    fun showReportUserDialog(
        activity: BaseActivity,
        targetUid: String,
        targetName: String,
        chatId: String = ""
    ) {
        if (activity.requireLoginForGuest(tr(R.string.c_reportar_un_usuario))) return
        showReportSheet(
            activity = activity,
            targetType = TargetType.USER,
            targetUid = targetUid,
            targetName = targetName.ifBlank { "Usuario" },
            businessType = "",
            targetDocPath = "",
            contextId = chatId
        )
    }

    fun showReportProductDialog(
        activity: BaseActivity,
        storeOwnerUid: String,
        productId: String,
        productName: String,
        businessType: String,
        collectionName: String
    ) {
        if (activity.requireLoginForGuest(tr(R.string.c_reportar_esta_publicacion))) return
        val normalizedRubro = when (businessType.uppercase(Locale.ROOT)) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            else -> "PRODUCTS"
        }
        val safeCollection = collectionName.ifBlank {
            if (normalizedRubro == "HOTEL") "hotel_rooms" else "inventory"
        }
        showReportSheet(
            activity = activity,
            targetType = TargetType.PRODUCT,
            targetUid = storeOwnerUid,
            targetName = productName.ifBlank { "Publicación" },
            businessType = normalizedRubro,
            targetDocPath = "users/$storeOwnerUid/$safeCollection/$productId",
            contextId = productId
        )
    }

    fun showReportReviewDialog(
        activity: BaseActivity,
        reviewAuthorUid: String,
        reviewAuthorName: String,
        reviewDocPath: String,
        reviewPreview: String,
        businessType: String = ""
    ) {
        if (activity.requireLoginForGuest(tr(R.string.c_reportar_esta_resena))) return
        val normalizedRubro = when (businessType.uppercase(Locale.ROOT)) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "LOANS"
            "PRODUCTS" -> "PRODUCTS"
            else -> ""
        }
        val label = if (reviewPreview.isNotBlank()) {
            val snippet = reviewPreview.trim().take(60)
            tr(R.string.c_resena_de, reviewAuthorName, snippet)
        } else {
            tr(R.string.c_resena_de_2, reviewAuthorName)
        }
        showReportSheet(
            activity = activity,
            targetType = TargetType.REVIEW,
            targetUid = reviewAuthorUid,
            targetName = label.take(195),
            businessType = normalizedRubro,
            targetDocPath = reviewDocPath,
            contextId = reviewDocPath.substringAfterLast("/", reviewAuthorUid)
        )
    }

    private fun sanitizeIdSegment(raw: String): String {
        return raw.replace(Regex("[^A-Za-z0-9_-]"), "_").take(48).ifBlank { "ITEM" }
    }

    private fun showReportSheet(
        activity: BaseActivity,
        targetType: TargetType,
        targetUid: String,
        targetName: String,
        businessType: String,
        targetDocPath: String,
        contextId: String
    ) {
        val currentUser = FirebaseAuth.getInstance().currentUser
        if (currentUser == null || currentUser.isAnonymous) {
            Toast.makeText(activity, tr(R.string.c_inicia_sesion_para_enviar_un_reporte), Toast.LENGTH_SHORT).show()
            return
        }
        if (targetUid.isBlank()) {
            Toast.makeText(activity, tr(R.string.c_no_se_pudo_identificar_el_destino), Toast.LENGTH_SHORT).show()
            return
        }
        if (targetUid == currentUser.uid) {
            Toast.makeText(activity, tr(R.string.c_no_puedes_reportar_tu_propio_contenido), Toast.LENGTH_SHORT).show()
            return
        }

        val dialog = BottomSheetDialog(activity)
        val view = activity.layoutInflater.inflate(R.layout.dialog_report_content, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvModerationReportTitle)
        val tvSubtitle = view.findViewById<TextView>(R.id.tvModerationReportSubtitle)
        val chipGroup = view.findViewById<ChipGroup>(R.id.chipGroupModerationReasons)
        val etDetails = view.findViewById<TextInputEditText>(R.id.etModerationReportDetails)
        val btnSubmit = view.findViewById<MaterialButton>(R.id.btnSubmitModerationReport)
        val progress = view.findViewById<ProgressBar>(R.id.progressModerationReport)
        val btnCancel = view.findViewById<MaterialButton>(R.id.btnCancelModerationReport)

        when (targetType) {
            TargetType.STORE -> {
                val isLoan = businessType.equals("LOANS", ignoreCase = true)
                tvTitle.text = if (isLoan) tr(R.string.c_reportar_servicio_de_prestamos) else "Reportar tienda 🚩"
                tvSubtitle.text = if (isLoan) {
                    tr(R.string.c_cuentanos_que_irregularidad_detectaste_e, targetName)
                } else {
                    tr(R.string.c_cuentanos_que_sucede_con_tu_denuncia, targetName)
                }
            }
            TargetType.USER -> {
                tvTitle.text = tr(R.string.c_reportar_usuario)
                tvSubtitle.text = tr(R.string.c_cuentanos_que_sucede_con_revisaremos_est, targetName)
            }
            TargetType.PRODUCT -> {
                tvTitle.text = tr(R.string.c_reportar_publicacion)
                tvSubtitle.text = tr(R.string.c_que_problema_encontraste_en_nuestro_equi, targetName)
            }
            TargetType.REVIEW -> {
                tvTitle.text = tr(R.string.c_reportar_resena)
                tvSubtitle.text = tr(R.string.c_cuentanos_por_que_esta_resena_incumple)
            }
        }

        val reasons = when (targetType) {
            TargetType.STORE -> when {
                businessType.equals("LOANS", ignoreCase = true) -> loanStoreReasons
                businessType.equals("PRODUCTS", ignoreCase = true) -> productStoreReasons
                else -> storeReasons
            }
            TargetType.USER -> userReasons
            TargetType.PRODUCT -> productReasons
            TargetType.REVIEW -> reviewReasons
        }
        var selectedReason = reasons.first()

        reasons.forEachIndexed { idx, option ->
            val chip = Chip(activity, null, com.google.android.material.R.attr.chipStyle).apply {
                id = View.generateViewId()
                text = option.label
                isCheckable = true
                isChecked = idx == 0
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        selectedReason = option
                    }
                }
            }
            chipGroup.addView(chip)
        }

        btnCancel.setOnClickListener { dialog.dismiss() }

        btnSubmit.setOnClickListener {
            val details = etDetails.text?.toString()?.trim().orEmpty()
            if (selectedReason.code == "OTHER" && details.length < 6) {
                Toast.makeText(activity, tr(R.string.c_describe_brevemente_el_motivo_del_report), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            btnSubmit.isEnabled = false
            btnSubmit.text = ""
            btnCancel.isEnabled = false
            progress.visibility = View.VISIBLE

            val prefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val reporterName = prefs.getString("user_full_name", currentUser.displayName ?: "Usuario") ?: "Usuario"
            val reporterEmail = prefs.getString("user_email", currentUser.email ?: "") ?: ""

            val scopeSuffix = when (targetType) {
                TargetType.STORE -> sanitizeIdSegment(businessType)
                TargetType.USER -> "USER"
                TargetType.PRODUCT -> sanitizeIdSegment(contextId)
                TargetType.REVIEW -> sanitizeIdSegment(targetDocPath.hashCode().toString())
            }
            val deterministicId = "${targetType.name}_${currentUser.uid}_${targetUid}_${scopeSuffix}"
            val db = FirebaseFirestore.getInstance()
            val docRef = db.collection(COLLECTION_MODERATION_REPORTS).document(deterministicId)

            // Verificar si ya existe un reporte OPEN idéntico para evitar spam duplicado
            docRef.get().addOnCompleteListener { checkTask ->
                val existing = if (checkTask.isSuccessful) checkTask.result else null
                val existingStatus = existing?.getString("status").orEmpty()

                if (existing != null && existing.exists() && (existingStatus == "OPEN" || existingStatus == "IN_REVIEW")) {
                    progress.visibility = View.GONE
                    btnSubmit.isEnabled = true
                    btnSubmit.text = tr(R.string.c_enviar_denuncia)
                    btnCancel.isEnabled = true
                    dialog.dismiss()
                    Toast.makeText(
                        activity,
                        tr(R.string.c_ya_enviaste_un_reporte_sobre_esto),
                        Toast.LENGTH_LONG
                    ).show()
                    return@addOnCompleteListener
                }

                val reportData = hashMapOf<String, Any>(
                    "reportId" to deterministicId,
                    "targetType" to targetType.name,
                    "targetUid" to targetUid,
                    "targetName" to targetName.take(200),
                    "businessType" to businessType,
                    "storeDocPath" to targetDocPath.take(200),
                    "reporterUid" to currentUser.uid,
                    "reporterName" to reporterName.take(120),
                    "reporterEmail" to reporterEmail.take(160),
                    "reasonCode" to selectedReason.code,
                    "reasonLabel" to selectedReason.label.take(120),
                    "details" to details.take(600),
                    "contextId" to contextId.take(160),
                    "status" to "OPEN",
                    "adminNote" to "",
                    "timestamp" to System.currentTimeMillis(),
                    "createdAt" to FieldValue.serverTimestamp()
                )

                docRef.set(reportData, SetOptions.merge())
                    .addOnSuccessListener {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            NexiSoundManager.playSuccess(activity)
                            dialog.dismiss()
                            Toast.makeText(
                                activity,
                                tr(R.string.c_reporte_enviado_correctamente_gracias_po),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                    .addOnFailureListener {
                        if (!activity.isFinishing && !activity.isDestroyed) {
                            progress.visibility = View.GONE
                            btnSubmit.isEnabled = true
                            btnSubmit.text = tr(R.string.c_enviar_denuncia)
                            btnCancel.isEnabled = true
                            Toast.makeText(
                                activity,
                                tr(R.string.c_no_se_pudo_enviar_el_reporte),
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
            }
        }

        dialog.show()
    }
}
