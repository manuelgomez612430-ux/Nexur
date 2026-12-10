package com.gomezmart.app.util

import android.content.Context
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import com.google.android.material.card.MaterialCardView
import com.google.firebase.firestore.DocumentSnapshot
import com.gomezmart.app.R
import java.util.Locale

/**
 * Fuente única de verdad para la identidad visual de Planes (Normal / Pro / Premium)
 * y la Verificación Oficial (`✓`) en toda la app:
 * - Lista de Comunidad (`SearchUsersActivity`)
 * - Lista de Chats (`BuyerChatsFragment`)
 * - Encabezado de Chat (`ChatActivity`)
 * - Tarjeta de Perfil (`UserProfileSheetHelper`)
 * - Mi Cuenta y Ajustes (`BuyerAccountFragment`, `AccountSettingsActivity`)
 *
 * Reglas de negocio canónicas:
 * 1. Plan y Verificación son independientes: tener Pro o Premium (pago o cortesía)
 *    NUNCA otorga el check verificado (`✓`) automáticamente.
 * 2. Solo usuarios con Plan Pro o Premium activo pueden solicitar verificación.
 * 3. Si un usuario verificado deja vencer su plan, la insignia `✓` sigue visible
 *    [VERIFICATION_GRACE_DAYS] días (periodo de gracia); luego se pausa (sin borrarse)
 *    y se reactiva sola al renovar.
 */
object UserPlanVisualHelper {

    /** Días que la `✓` sigue visible tras vencer el plan (mismo valor que el servidor). */
    const val VERIFICATION_GRACE_DAYS = 30
    const val VERIFICATION_GRACE_MS = VERIFICATION_GRACE_DAYS * 24L * 60L * 60L * 1000L

    /**
     * Fin de la gracia según el último vencimiento conocido de un plan (Play verificado o cortesía).
     * 0 si nunca tuvo plan con fecha.
     */
    fun graceUntilFromLastExpiry(lastPlanExpiresAt: Long): Long =
        if (lastPlanExpiresAt > 0L) lastPlanExpiresAt + VERIFICATION_GRACE_MS else 0L

    enum class PlanTier(val rawCode: String) {
        NORMAL(BillingManager.TIER_FREE),
        PRO(BillingManager.TIER_PRO_15),
        PREMIUM(BillingManager.TIER_VIP_30);

        val isPaidOrCourtesy: Boolean
            get() = this == PRO || this == PREMIUM

        companion object {
            fun fromRaw(raw: String?): PlanTier {
                return when (BillingManager.normalizeTier(raw)) {
                    BillingManager.TIER_VIP, BillingManager.TIER_BUSINESS -> PREMIUM
                    BillingManager.TIER_PRO -> PRO
                    else -> NORMAL
                }
            }
        }
    }

    enum class VerificationStatus(val rawCode: String) {
        NONE("NONE"),
        PENDING("PENDING"),
        APPROVED("APPROVED"),
        REJECTED("REJECTED"),
        REVOKED("REVOKED");

        companion object {
            fun fromRaw(raw: String?): VerificationStatus {
                return when (raw?.trim()?.uppercase(Locale.ROOT)) {
                    "PENDING", "EN_REVISION", "REVIEWING" -> PENDING
                    "APPROVED", "VERIFIED", "ACTIVE" -> APPROVED
                    "REJECTED", "DENIED" -> REJECTED
                    "REVOKED" -> REVOKED
                    else -> NONE
                }
            }
        }
    }

    enum class AvatarSize {
        LIST_COMPACT,   // 40dp - 50dp (Chats, Comunidad, Header)
        PROFILE_HERO    // 86dp - 100dp (Tarjeta de perfil, Ajustes de cuenta)
    }

    data class IdentityPlanState(
        val planTier: PlanTier = PlanTier.NORMAL,
        val planExpiresAt: Long = 0L,
        val verificationStatus: VerificationStatus = VerificationStatus.NONE,
        val isOfficiallyVerified: Boolean = false,
        val isVerificationPausedByPlan: Boolean = false,
        val verifiedScope: String = "",
        val rejectionReason: String = "",
        val detailedTier: String = BillingManager.TIER_FREE,
        /** > 0 solo mientras la `✓` se mantiene por el periodo de gracia tras vencer el plan. */
        val verificationGraceUntil: Long = 0L
    )

    // Paleta oficial de los 3 niveles
    const val COLOR_NORMAL_PURPLE_STROKE = 0xFF7C3AED.toInt()
    const val COLOR_PRO_BLUE_STROKE = 0xFF2563EB.toInt()
    const val COLOR_PRO_BLUE_TEXT = 0xFF1D4ED8.toInt()
    const val COLOR_PREMIUM_GOLD_STROKE = 0xFFD97706.toInt()
    const val COLOR_PREMIUM_GOLD_TEXT = 0xFF92400E.toInt()
    const val COLOR_MUTED_SLATE_STROKE = 0xFFCBD5E1.toInt()

    /**
     * Resuelve el tier canónico detallado de 5 niveles (`FREE`, `BASIC`, `PRO`, `BUSINESS`, `VIP`)
     * a partir de campos crudos, sin romper los `when (PlanTier)` de 3 niveles visuales.
     */
    fun resolveDetailedTier(
        revoked: Boolean = false,
        courtesyTier: String? = null,
        courtesyExpiresAt: Long = 0L,
        subscriptionStatus: String? = null,
        subscriptionTier: String? = null,
        publicPlanTier: String? = null,
        publicPlanExpiresAt: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): String {
        if (revoked) return BillingManager.TIER_FREE

        val cleanCourtesy = BillingManager.normalizeTier(courtesyTier)
        if (BillingManager.isPaidTier(cleanCourtesy) && courtesyExpiresAt > nowMs) {
            return cleanCourtesy
        }

        val cleanSubStatus = subscriptionStatus?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val cleanSubTier = BillingManager.normalizeTier(subscriptionTier)
        if (cleanSubStatus == "ACTIVE" && BillingManager.isPaidTier(cleanSubTier)) {
            return cleanSubTier
        }

        val cleanPublicTier = BillingManager.normalizeTier(publicPlanTier)
        if (BillingManager.isPaidTier(cleanPublicTier)) {
            if (publicPlanExpiresAt <= 0L || publicPlanExpiresAt > nowMs) {
                return cleanPublicTier
            }
        }

        return BillingManager.TIER_FREE
    }

    /**
     * Resuelve el nivel de plan efectivo a partir de campos crudos (puro y testeable).
     */
    fun resolveEffectivePlanTier(
        revoked: Boolean = false,
        courtesyTier: String? = null,
        courtesyExpiresAt: Long = 0L,
        subscriptionStatus: String? = null,
        subscriptionTier: String? = null,
        publicPlanTier: String? = null,
        publicPlanExpiresAt: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): PlanTier {
        if (revoked) return PlanTier.NORMAL

        val cleanCourtesy = PlanTier.fromRaw(courtesyTier)
        if (cleanCourtesy.isPaidOrCourtesy && courtesyExpiresAt > nowMs) {
            return cleanCourtesy
        }

        val cleanSubStatus = subscriptionStatus?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val cleanSubTier = PlanTier.fromRaw(subscriptionTier)
        if (cleanSubStatus == "ACTIVE" && cleanSubTier.isPaidOrCourtesy) {
            return cleanSubTier
        }

        val cleanPublicTier = PlanTier.fromRaw(publicPlanTier)
        if (cleanPublicTier.isPaidOrCourtesy) {
            if (publicPlanExpiresAt <= 0L || publicPlanExpiresAt > nowMs) {
                return cleanPublicTier
            }
        }

        return PlanTier.NORMAL
    }

    /**
     * Resuelve el vencimiento de plan relevante para cachear en Room/directorio (0 si no tiene vencimiento de cortesía).
     */
    fun resolveEffectivePlanExpiresAt(
        revoked: Boolean = false,
        courtesyTier: String? = null,
        courtesyExpiresAt: Long = 0L,
        subscriptionStatus: String? = null,
        subscriptionTier: String? = null,
        publicPlanTier: String? = null,
        publicPlanExpiresAt: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): Long {
        if (revoked) return 0L
        val cleanCourtesy = PlanTier.fromRaw(courtesyTier)
        if (cleanCourtesy.isPaidOrCourtesy && courtesyExpiresAt > nowMs) {
            return courtesyExpiresAt
        }
        val cleanSubStatus = subscriptionStatus?.trim()?.uppercase(Locale.ROOT).orEmpty()
        val cleanSubTier = PlanTier.fromRaw(subscriptionTier)
        if (cleanSubStatus == "ACTIVE" && cleanSubTier.isPaidOrCourtesy) {
            return 0L
        }
        val cleanPublicTier = PlanTier.fromRaw(publicPlanTier)
        if (cleanPublicTier.isPaidOrCourtesy && (publicPlanExpiresAt <= 0L || publicPlanExpiresAt > nowMs)) {
            return publicPlanExpiresAt
        }
        return 0L
    }

    /**
     * Resuelve si un usuario cuenta con Verificación Oficial activa (`✓`).
     * - Jamás devuelve `true` solo por tener plan Pro o Premium.
     * - Si la verificación está `APPROVED` pero el plan volvió a `NORMAL`, sigue activa hasta
     *   [verificationGraceUntil] (último vencimiento + [VERIFICATION_GRACE_DAYS] días). Después se
     *   pausa (`isOfficiallyVerified = false`, `isVerificationPausedByPlan = true`) y se reactiva
     *   de inmediato al renovar.
     */
    fun resolveIdentityState(
        effectivePlan: PlanTier,
        planExpiresAt: Long = 0L,
        rawVerificationStatus: String? = null,
        rawIsVerifiedFlag: Boolean = false,
        isVerificationRevoked: Boolean = false,
        verifiedScope: String = "",
        rejectionReason: String = "",
        detailedTier: String = BillingManager.normalizeTier(effectivePlan.rawCode),
        verificationGraceUntil: Long = 0L,
        nowMs: Long = System.currentTimeMillis()
    ): IdentityPlanState {
        val cleanDetailedTier = BillingManager.normalizeTier(detailedTier)
        if (isVerificationRevoked) {
            return IdentityPlanState(
                planTier = effectivePlan,
                planExpiresAt = planExpiresAt,
                verificationStatus = VerificationStatus.REVOKED,
                isOfficiallyVerified = false,
                isVerificationPausedByPlan = false,
                verifiedScope = "",
                rejectionReason = rejectionReason,
                detailedTier = BillingManager.TIER_FREE
            )
        }

        val parsedStatus = VerificationStatus.fromRaw(rawVerificationStatus)
        val hasExplicitStatus = !rawVerificationStatus.isNullOrBlank()
        val effectiveStatus = when {
            hasExplicitStatus -> parsedStatus
            rawIsVerifiedFlag -> VerificationStatus.APPROVED
            else -> VerificationStatus.NONE
        }

        val approvedByAdmin = effectiveStatus == VerificationStatus.APPROVED
        val inGrace = approvedByAdmin && !effectivePlan.isPaidOrCourtesy && verificationGraceUntil > nowMs
        val activeVerified = approvedByAdmin && (effectivePlan.isPaidOrCourtesy || inGrace)
        val pausedByPlan = approvedByAdmin && !effectivePlan.isPaidOrCourtesy && !inGrace

        return IdentityPlanState(
            planTier = effectivePlan,
            planExpiresAt = planExpiresAt,
            verificationStatus = effectiveStatus,
            isOfficiallyVerified = activeVerified,
            isVerificationPausedByPlan = pausedByPlan,
            verifiedScope = if (approvedByAdmin) verifiedScope else "",
            rejectionReason = if (effectiveStatus == VerificationStatus.REJECTED) rejectionReason else "",
            detailedTier = cleanDetailedTier,
            verificationGraceUntil = if (inGrace) verificationGraceUntil else 0L
        )
    }

    /**
     * Fin de la gracia de un documento: `users/{uid}` (último vencimiento de cortesía o Play) o una
     * proyección del servidor con `verificationGraceUntil` (`marketplace_stores`).
     */
    fun resolveGraceUntilFromDocument(doc: DocumentSnapshot?): Long {
        if (doc == null || !doc.exists()) return 0L
        val lastExpiry = maxOf(
            parseLong(doc.get("courtesy_expires_at")),
            parseLong(doc.get("verified_plan_expires_at"))
        )
        val projected = maxOf(graceUntilFromLastExpiry(lastExpiry), parseLong(doc.get("verificationGraceUntil")))
        if (projected > 0L) return projected
        // `user_directory/{uid}` no trae los vencimientos, pero su `isVerified` lo calcula solo el
        // servidor (el cliente no puede escribirlo) ya con la gracia aplicada: si dice ✓ con plan
        // vencido, está en gracia.
        val isServerProjection = doc.contains("publicPlanTier") && !doc.contains("courtesy_plan_tier")
        return if (isServerProjection && parseBool(doc.get("isVerified"))) Long.MAX_VALUE else 0L
    }

    /**
     * Resuelve el estado completo de plan + verificación directamente desde un documento `users/{uid}`
     * o `user_directory/{uid}` de Firestore.
     */
    fun resolveFromDocument(
        doc: DocumentSnapshot?,
        nowMs: Long = System.currentTimeMillis()
    ): IdentityPlanState {
        if (doc == null || !doc.exists()) return IdentityPlanState()
        val revoked = parseBool(doc.get("verification_revoked"))
        val courtesyTier = doc.getString("courtesy_plan_tier")
        val courtesyExp = parseLong(doc.get("courtesy_expires_at"))
        // `subscription_status`/`subscription_tier` los escribe el propio cliente: no cuentan.
        // El plan pagado sale de `verified_plan_*` (lo escribe el servidor tras verificar con Play)
        // o de `publicPlanTier` (proyección del servidor en user_directory).
        val subStatus: String? = null
        val subTier: String? = null
        val verifiedTier = doc.getString("verified_plan_tier")
        val verifiedExp = parseLong(doc.get("verified_plan_expires_at"))
        val hasVerifiedPlan = BillingManager.isPaidTier(verifiedTier.orEmpty()) && verifiedExp > nowMs
        val publicTier = if (hasVerifiedPlan) verifiedTier
            else doc.getString("publicPlanTier") ?: doc.getString("planTier")
        val publicExp = if (hasVerifiedPlan) verifiedExp
            else parseLong(doc.get("publicPlanExpiresAt") ?: doc.get("planExpiresAt"))

        val detailed = resolveDetailedTier(
            revoked = revoked,
            courtesyTier = courtesyTier,
            courtesyExpiresAt = courtesyExp,
            subscriptionStatus = subStatus,
            subscriptionTier = subTier,
            publicPlanTier = publicTier,
            publicPlanExpiresAt = publicExp,
            nowMs = nowMs
        )
        val plan = resolveEffectivePlanTier(
            revoked = revoked,
            courtesyTier = courtesyTier,
            courtesyExpiresAt = courtesyExp,
            subscriptionStatus = subStatus,
            subscriptionTier = subTier,
            publicPlanTier = publicTier,
            publicPlanExpiresAt = publicExp,
            nowMs = nowMs
        )
        val exp = resolveEffectivePlanExpiresAt(
            revoked = revoked,
            courtesyTier = courtesyTier,
            courtesyExpiresAt = courtesyExp,
            subscriptionStatus = subStatus,
            subscriptionTier = subTier,
            publicPlanTier = publicTier,
            publicPlanExpiresAt = publicExp,
            nowMs = nowMs
        )

        val rawStatus = doc.getString("verificationStatus") ?: doc.getString("verification_status")
        val explicitOfficialFlag = parseBool(doc.get("isVerifiedOfficial")) ||
            parseBool(doc.get("is_verified_official"))
        val legacyVerifiedFlag = parseBool(doc.get("isVerified")) ||
            parseBool(doc.get("is_verified"))

        // Compatibilidad limpia: si tiene `verificationStatus` explícito lo usamos; si es documento
        // antiguo sin `verificationStatus`, aceptamos `isVerified` solo cuando está marcado explícitamente.
        val rawVerifiedFlag = if (explicitOfficialFlag) true else legacyVerifiedFlag

        return resolveIdentityState(
            effectivePlan = plan,
            planExpiresAt = exp,
            rawVerificationStatus = rawStatus,
            rawIsVerifiedFlag = rawVerifiedFlag,
            isVerificationRevoked = revoked,
            verifiedScope = doc.getString("verifiedScope")?.trim().orEmpty(),
            rejectionReason = doc.getString("verificationRejectionReason")?.trim().orEmpty(),
            detailedTier = detailed,
            verificationGraceUntil = resolveGraceUntilFromDocument(doc),
            nowMs = nowMs
        )
    }

    /**
     * Resuelve el estado local cacheado (Room / listas offline) respetando expiración de cortesía en vivo.
     */
    fun resolveFromLocalCache(
        rawPlanTier: String?,
        planExpiresAt: Long,
        rawVerificationStatus: String?,
        rawIsVerified: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        verificationGraceUntil: Long = 0L
    ): IdentityPlanState {
        val detailed = resolveDetailedTier(
            publicPlanTier = rawPlanTier,
            publicPlanExpiresAt = planExpiresAt,
            nowMs = nowMs
        )
        val plan = resolveEffectivePlanTier(
            publicPlanTier = rawPlanTier,
            publicPlanExpiresAt = planExpiresAt,
            nowMs = nowMs
        )
        return resolveIdentityState(
            effectivePlan = plan,
            planExpiresAt = if (BillingManager.isPaidTier(detailed)) planExpiresAt else 0L,
            rawVerificationStatus = rawVerificationStatus,
            rawIsVerifiedFlag = rawIsVerified,
            isVerificationRevoked = VerificationStatus.fromRaw(rawVerificationStatus) == VerificationStatus.REVOKED,
            detailedTier = detailed,
            verificationGraceUntil = verificationGraceUntil,
            nowMs = nowMs
        )
    }

    /**
     * Evalúa si el usuario actual puede solicitar verificación (solo Pro o Premium activo).
     */
    fun canRequestVerification(planTier: PlanTier): Boolean = planTier.isPaidOrCourtesy

    fun getCurrentLocalPlanTier(context: Context): PlanTier {
        return PlanTier.fromRaw(BillingManager.getActiveTier(context))
    }

    fun getCurrentLocalDetailedTier(context: Context): String {
        return BillingManager.normalizeTier(BillingManager.getActiveTier(context))
    }

    fun getDetailedPlanDisplayName(rawTier: String?): String {
        return "Plan ${BillingManager.getDisplayName(rawTier.orEmpty())}"
    }

    /**
     * Aplica el marco circular del avatar según el nivel de plan y el marco personalizado opcional:
     * - Normal: borde morado (#7C3AED)
     * - Pro: aro azul exterior ancho (#2563EB) o cualquiera de los 10 colores sólidos elegidos
     * - Premium / Empresarial: aro dorado exterior ancho (#D97706) o cualquiera de los 10 sólidos /
     *   20 marcos degradados animados elegidos
     */
    fun applyAvatarRing(
        avatarCard: MaterialCardView?,
        planTier: PlanTier,
        size: AvatarSize = AvatarSize.LIST_COMPACT,
        isInactiveAccount: Boolean = false,
        outerGoldRingView: View? = null,
        customFrameId: String? = null
    ) {
        if (avatarCard == null) return
        val density = avatarCard.resources.displayMetrics.density

        if (isInactiveAccount) {
            AvatarFrameViewHelper.clearFrame(outerGoldRingView)
            outerGoldRingView?.visibility = View.GONE
            avatarCard.strokeColor = COLOR_MUTED_SLATE_STROKE
            avatarCard.strokeWidth = (1.5f * density).toInt()
            return
        }

        val effectiveCustomFrame = AvatarFrameCatalog.resolveEffectiveFrame(customFrameId, planTier)

        when (planTier) {
            PlanTier.PREMIUM -> {
                if (outerGoldRingView != null) {
                    outerGoldRingView.visibility = View.VISIBLE
                    if (effectiveCustomFrame != null) {
                        AvatarFrameViewHelper.applyFrame(outerGoldRingView, effectiveCustomFrame)
                    } else {
                        AvatarFrameViewHelper.clearFrame(outerGoldRingView)
                        outerGoldRingView.setBackgroundResource(R.drawable.bg_avatar_ring_premium_gold)
                    }
                    avatarCard.strokeColor = Color.TRANSPARENT
                    avatarCard.strokeWidth = 0
                } else {
                    avatarCard.strokeColor = effectiveCustomFrame?.primaryColor ?: COLOR_PREMIUM_GOLD_STROKE
                    val dp = if (size == AvatarSize.PROFILE_HERO) 4.5f else 3.5f
                    avatarCard.strokeWidth = (dp * density).toInt()
                }
            }
            PlanTier.PRO -> {
                if (outerGoldRingView != null) {
                    outerGoldRingView.visibility = View.VISIBLE
                    if (effectiveCustomFrame != null) {
                        AvatarFrameViewHelper.applyFrame(outerGoldRingView, effectiveCustomFrame)
                    } else {
                        AvatarFrameViewHelper.clearFrame(outerGoldRingView)
                        outerGoldRingView.setBackgroundResource(R.drawable.bg_avatar_ring_pro_blue)
                    }
                    avatarCard.strokeColor = Color.TRANSPARENT
                    avatarCard.strokeWidth = 0
                } else {
                    avatarCard.strokeColor = effectiveCustomFrame?.primaryColor ?: COLOR_PRO_BLUE_STROKE
                    val dp = if (size == AvatarSize.PROFILE_HERO) 4.5f else 3.5f
                    avatarCard.strokeWidth = (dp * density).toInt()
                }
            }
            PlanTier.NORMAL -> {
                AvatarFrameViewHelper.clearFrame(outerGoldRingView)
                outerGoldRingView?.visibility = View.GONE
                avatarCard.strokeColor = COLOR_NORMAL_PURPLE_STROKE
                val dp = if (size == AvatarSize.PROFILE_HERO) 2.0f else 1.5f
                avatarCard.strokeWidth = (dp * density).toInt()
            }
        }
    }

    /**
     * Resuelve el estado unificado de Plan + Verificación Oficial de un negocio
     * combinando su documento (`settings/{RUBRO}` o `marketplace_stores/{key}`)
     * y opcionalmente el perfil del titular (`users/{uid}` o `user_directory/{uid}`).
     *
     * Reglas canónicas:
     * 1. El plan (`PRO` / `PREMIUM`) deriva del titular o de `ownerPlanTier` proyectado.
     * 2. Tener Plan Pro o Empresarial JAMÁS otorga `✓` automáticamente.
     * 3. Si la verificación estaba aprobada pero el plan venció (`NORMAL`), la `✓` sigue
     *    [VERIFICATION_GRACE_DAYS] días; luego `isOfficiallyVerified` se pausa (`false`,
     *    `isVerificationPausedByPlan = true`).
     */
    fun resolveStoreIdentityState(
        storeDoc: DocumentSnapshot?,
        ownerDoc: DocumentSnapshot? = null,
        nowMs: Long = System.currentTimeMillis()
    ): IdentityPlanState {
        val storeRevoked = storeDoc != null && storeDoc.exists() && parseBool(storeDoc.get("verification_revoked"))
        val ownerRevoked = ownerDoc != null && ownerDoc.exists() && parseBool(ownerDoc.get("verification_revoked"))
        val anyRevoked = storeRevoked || ownerRevoked

        val ownerState = if (ownerDoc != null && ownerDoc.exists()) {
            resolveFromDocument(ownerDoc, nowMs)
        } else null

        val storePlanTierRaw = storeDoc?.getString("ownerPlanTier")
            ?: storeDoc?.getString("publicPlanTier")
            ?: storeDoc?.getString("subscription_tier")
        val storePlanExp = parseLong(
            storeDoc?.get("ownerPlanExpiresAt") ?: storeDoc?.get("publicPlanExpiresAt")
        )

        val effectiveDetailed = when {
            anyRevoked -> BillingManager.TIER_FREE
            ownerState != null -> ownerState.detailedTier
            else -> resolveDetailedTier(
                revoked = false,
                publicPlanTier = storePlanTierRaw,
                publicPlanExpiresAt = storePlanExp,
                nowMs = nowMs
            )
        }
        val effectivePlan = when {
            anyRevoked -> PlanTier.NORMAL
            ownerState != null -> ownerState.planTier
            else -> resolveEffectivePlanTier(
                revoked = false,
                publicPlanTier = storePlanTierRaw,
                publicPlanExpiresAt = storePlanExp,
                nowMs = nowMs
            )
        }
        val effectiveExp = when {
            anyRevoked -> 0L
            ownerState != null -> ownerState.planExpiresAt
            BillingManager.isPaidTier(effectiveDetailed) -> storePlanExp
            else -> 0L
        }

        if (anyRevoked) {
            return IdentityPlanState(
                planTier = effectivePlan,
                planExpiresAt = effectiveExp,
                verificationStatus = VerificationStatus.REVOKED,
                isOfficiallyVerified = false,
                isVerificationPausedByPlan = false,
                detailedTier = BillingManager.TIER_FREE
            )
        }

        val rawStoreStatus = storeDoc?.getString("verificationStatus")
            ?: storeDoc?.getString("verification_status")
        val rawOwnerStatus = ownerDoc?.getString("verificationStatus")
            ?: ownerDoc?.getString("verification_status")
        val storeExplicitOfficial = storeDoc != null && (
            parseBool(storeDoc.get("isVerifiedOfficial")) || parseBool(storeDoc.get("is_verified_official"))
        )
        val ownerExplicitOfficial = ownerDoc != null && (
            parseBool(ownerDoc.get("isVerifiedOfficial")) || parseBool(ownerDoc.get("is_verified_official"))
        )
        val storeLegacyVerified = storeDoc != null && (
            parseBool(storeDoc.get("is_verified")) || parseBool(storeDoc.get("isVerified"))
        )

        val effectiveRawStatus = when {
            !rawStoreStatus.isNullOrBlank() -> rawStoreStatus
            !rawOwnerStatus.isNullOrBlank() -> rawOwnerStatus
            storeExplicitOfficial || ownerExplicitOfficial -> VerificationStatus.APPROVED.rawCode
            ownerState?.verificationStatus == VerificationStatus.APPROVED -> VerificationStatus.APPROVED.rawCode
            else -> null
        }

        // Solo aceptamos el flag legacy `settings.is_verified` si ni la tienda ni el titular
        // tienen un `verificationStatus` explícito todavía (retrocompatibilidad limpia).
        val legacyFlag = if (effectiveRawStatus == null && rawOwnerStatus.isNullOrBlank()) {
            storeLegacyVerified
        } else {
            false
        }

        return resolveIdentityState(
            effectivePlan = effectivePlan,
            planExpiresAt = effectiveExp,
            rawVerificationStatus = effectiveRawStatus,
            rawIsVerifiedFlag = legacyFlag,
            isVerificationRevoked = false,
            verifiedScope = ownerState?.verifiedScope?.ifBlank { "STORE" } ?: "STORE",
            rejectionReason = ownerState?.rejectionReason.orEmpty(),
            detailedTier = effectiveDetailed,
            verificationGraceUntil = maxOf(
                resolveGraceUntilFromDocument(ownerDoc),
                resolveGraceUntilFromDocument(storeDoc)
            ),
            nowMs = nowMs
        )
    }

    /**
     * Resuelve la identidad visual de un `StoreModel` ya cargado en memoria (Mercado, Buscador, Recomendaciones),
     * aplicando validación de vencimiento en tiempo real y Opción A.
     */
    fun resolveFromStoreModel(
        ownerPlanTier: String?,
        ownerPlanExpiresAt: Long,
        rawVerificationStatus: String?,
        rawIsVerified: Boolean,
        nowMs: Long = System.currentTimeMillis(),
        verificationGraceUntil: Long = 0L
    ): IdentityPlanState {
        val detailed = resolveDetailedTier(
            publicPlanTier = ownerPlanTier,
            publicPlanExpiresAt = ownerPlanExpiresAt,
            nowMs = nowMs
        )
        val plan = resolveEffectivePlanTier(
            publicPlanTier = ownerPlanTier,
            publicPlanExpiresAt = ownerPlanExpiresAt,
            nowMs = nowMs
        )
        return resolveIdentityState(
            effectivePlan = plan,
            planExpiresAt = if (BillingManager.isPaidTier(detailed)) ownerPlanExpiresAt else 0L,
            rawVerificationStatus = rawVerificationStatus,
            rawIsVerifiedFlag = rawIsVerified,
            isVerificationRevoked = VerificationStatus.fromRaw(rawVerificationStatus) == VerificationStatus.REVOKED,
            detailedTier = detailed,
            verificationGraceUntil = verificationGraceUntil,
            nowMs = nowMs
        )
    }

    /**
     * Aplica la píldora de plan en negocios:
     * - Pro: azul (`PRO` en tarjetas compactas / `Plan Pro` en perfil de tienda)
     * - Premium / Empresarial: dorado (`👑 Empresarial` en tarjetas / `👑 Plan Empresarial` en perfil)
     * - Normal: oculto
     */
    fun applyStorePlanBadge(
        badgeView: TextView?,
        planTier: PlanTier,
        compact: Boolean = true
    ) {
        if (badgeView == null) return
        when (planTier) {
            PlanTier.PRO -> {
                badgeView.visibility = View.VISIBLE
                badgeView.text = if (compact) "PRO" else "Plan Pro"
                badgeView.setTextColor(COLOR_PRO_BLUE_TEXT)
                badgeView.setBackgroundResource(R.drawable.bg_pill_pro_blue)
            }
            PlanTier.PREMIUM -> {
                badgeView.visibility = View.VISIBLE
                badgeView.text = if (compact) "👑 Empresarial" else "👑 Plan Empresarial"
                badgeView.setTextColor(COLOR_PREMIUM_GOLD_TEXT)
                badgeView.setBackgroundResource(R.drawable.bg_pill_premium_gold)
            }
            PlanTier.NORMAL -> {
                badgeView.visibility = View.GONE
            }
        }
    }

    /**
     * Aplica un borde elegante a tarjetas de negocios según su plan (dorado para Empresarial,
     * azul para Pro, o sutil estándar para Normal).
     */
    fun applyStoreCardStroke(
        cardView: MaterialCardView?,
        planTier: PlanTier,
        defaultStrokeColor: Int
    ) {
        if (cardView == null) return
        val density = cardView.resources.displayMetrics.density
        when (planTier) {
            PlanTier.PREMIUM -> {
                cardView.strokeColor = 0xFFF59E0B.toInt()
                cardView.strokeWidth = (1.5f * density).toInt()
            }
            PlanTier.PRO -> {
                cardView.strokeColor = 0xFF93C5FD.toInt()
                cardView.strokeWidth = (1.5f * density).toInt()
            }
            PlanTier.NORMAL -> {
                cardView.strokeColor = defaultStrokeColor
                cardView.strokeWidth = (1f * density).toInt()
            }
        }
    }

    /**
     * Aplica la píldora oficial de plan (`PRO` azul / `👑 Premium` dorado) u oculta para `NORMAL`.
     */
    fun applyPlanBadge(
        badgeView: TextView?,
        planTier: PlanTier,
        compact: Boolean = true
    ) {
        if (badgeView == null) return
        when (planTier) {
            PlanTier.PRO -> {
                badgeView.visibility = View.VISIBLE
                badgeView.text = if (compact) "PRO" else "PRO"
                badgeView.setTextColor(COLOR_PRO_BLUE_TEXT)
                badgeView.setBackgroundResource(R.drawable.bg_pill_pro_blue)
            }
            PlanTier.PREMIUM -> {
                badgeView.visibility = View.VISIBLE
                badgeView.text = if (compact) "👑 Premium" else "👑 Premium"
                badgeView.setTextColor(COLOR_PREMIUM_GOLD_TEXT)
                badgeView.setBackgroundResource(R.drawable.bg_pill_premium_gold)
            }
            PlanTier.NORMAL -> {
                badgeView.visibility = View.GONE
            }
        }
    }

    /**
     * Aplica visibilidad del sello azul oficial `✓` (aprobado por el admin y plan activo o en gracia).
     */
    fun applyVerifiedBadge(verifiedIcon: ImageView?, isOfficiallyVerified: Boolean) {
        if (verifiedIcon == null) return
        verifiedIcon.visibility = if (isOfficiallyVerified) View.VISIBLE else View.GONE
    }

    fun getPlanDisplayName(planTier: PlanTier): String {
        return when (planTier) {
            PlanTier.PREMIUM -> "Plan Empresarial"
            PlanTier.PRO -> "Plan Pro"
            PlanTier.NORMAL -> "Plan Gratuito"
        }
    }

    fun applyPlanAccentTint(view: View?, planTier: PlanTier) {
        if (view == null) return
        val color = when (planTier) {
            PlanTier.PREMIUM -> COLOR_PREMIUM_GOLD_STROKE
            PlanTier.PRO -> COLOR_PRO_BLUE_STROKE
            PlanTier.NORMAL -> COLOR_NORMAL_PURPLE_STROKE
        }
        view.backgroundTintList = ColorStateList.valueOf(color)
    }

    private fun parseBool(raw: Any?): Boolean {
        return when (raw) {
            is Boolean -> raw
            is String -> raw.equals("true", ignoreCase = true)
            else -> false
        }
    }

    private fun parseLong(raw: Any?): Long {
        return when (raw) {
            is Number -> raw.toLong()
            is String -> raw.toLongOrNull() ?: 0L
            else -> 0L
        }
    }
}
