package com.gomezmart.app.dialog

import android.app.Activity
import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.R
import com.gomezmart.app.util.AvatarFrameCatalog
import com.gomezmart.app.util.AvatarFrameCatalog.AvatarFrameSpec
import com.gomezmart.app.util.AvatarFrameCatalog.FrameTier
import com.gomezmart.app.util.AvatarFrameViewHelper
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.UserPlanVisualHelper
import com.gomezmart.app.util.UserPlanVisualHelper.PlanTier
import com.gomezmart.app.util.tr

/**
 * Estudio interactivo de personalización de marco del logo del negocio.
 *
 * - Plan Profesional: 15 colores sólidos incluidos.
 * - Plan Empresarial: desbloquea los 45 aspectos (15 sólidos + 10 degradados estáticos +
 *   20 marcos degradados animados).
 * - Cualquier plan (incluyendo Plan Profesional y Plan Gratuito) puede tocar y probar
 *   TODOS los 45 marcos en vivo sobre su propio logo real en la vista previa superior.
 * - Si el marco seleccionado requiere un plan superior, no permite guardarlo y muestra
 *   directamente la acción para activar Plan Empresarial (o Profesional) antes de guardar.
 */
object StoreLogoFrameStudioDialog {

    private enum class FilterMode {
        ALL,
        SOLIDS,
        GRADIENTS,
        ANIMATED
    }

    fun show(
        activity: Activity,
        logoUrl: String?,
        currentFrameId: String,
        planTier: PlanTier,
        onSaveFrame: (frameId: String) -> Unit,
        onUpgradeRequested: (targetBillingTier: String) -> Unit,
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        val dialog = BottomSheetDialog(activity)
        val view = LayoutInflater.from(activity).inflate(R.layout.dialog_logo_frame_studio, null)
        dialog.setContentView(view)

        dialog.setOnShowListener {
            val bottomSheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            if (bottomSheet != null) {
                bottomSheet.setBackgroundColor(Color.TRANSPARENT)
                val behavior = BottomSheetBehavior.from(bottomSheet)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
                behavior.isDraggable = true
            }
        }

        // Views del header
        val tvPlanStatus = view.findViewById<TextView>(R.id.tvFrameStudioPlanStatus)
        val tvPlanPill = view.findViewById<TextView>(R.id.tvFrameStudioPlanPill)
        val btnClose = view.findViewById<View>(R.id.btnCloseFrameStudio)

        // Views de vista previa en vivo
        val viewPreviewRing = view.findViewById<View>(R.id.viewPreviewHeroRing)
        val cardPreviewLogo = view.findViewById<MaterialCardView>(R.id.cardPreviewHeroLogo)
        val ivPreviewLogo = view.findViewById<ImageView>(R.id.ivPreviewHeroLogo)
        val tvPreviewTierBadge = view.findViewById<TextView>(R.id.tvPreviewTierBadge)
        val tvPreviewFrameName = view.findViewById<TextView>(R.id.tvPreviewFrameName)
        val tvPreviewFrameSubtitle = view.findViewById<TextView>(R.id.tvPreviewFrameSubtitle)
        val tvPreviewAccessState = view.findViewById<TextView>(R.id.tvPreviewAccessState)
        val cardLockBanner = view.findViewById<MaterialCardView>(R.id.cardPreviewLockBanner)
        val tvLockBanner = view.findViewById<TextView>(R.id.tvPreviewLockBanner)

        // Filtros y grilla
        val btnFilterAll = view.findViewById<MaterialButton>(R.id.btnFilterAll)
        val btnFilterPro = view.findViewById<MaterialButton>(R.id.btnFilterPro)
        val btnFilterGradient = view.findViewById<MaterialButton>(R.id.btnFilterGradient)
        val btnFilterEnterprise = view.findViewById<MaterialButton>(R.id.btnFilterEnterprise)
        val rvFrames = view.findViewById<RecyclerView>(R.id.rvLogoFrames)

        // Acciones inferiores
        val btnResetDefault = view.findViewById<MaterialButton>(R.id.btnFrameResetDefault)
        val btnPrimaryAction = view.findViewById<MaterialButton>(R.id.btnFramePrimaryAction)

        // Estado del plan actual en cabecera
        when (planTier) {
            PlanTier.PREMIUM -> {
                tvPlanStatus.text = tr(R.string.c_plan_empresarial_activo_todos_los_45)
                tvPlanPill.text = tr(R.string.c_empresarial)
                tvPlanPill.setTextColor(UserPlanVisualHelper.COLOR_PREMIUM_GOLD_TEXT)
                tvPlanPill.setBackgroundResource(R.drawable.bg_pill_premium_gold)
            }
            PlanTier.PRO -> {
                tvPlanStatus.text = tr(R.string.c_plan_profesional_15_solidos_incluidos_vi)
                tvPlanPill.text = tr(R.string.c_pro)
                tvPlanPill.setTextColor(UserPlanVisualHelper.COLOR_PRO_BLUE_TEXT)
                tvPlanPill.setBackgroundResource(R.drawable.bg_pill_pro_blue)
            }
            PlanTier.NORMAL -> {
                tvPlanStatus.text = tr(R.string.c_modo_vista_previa_activa_pro_o)
                tvPlanPill.text = tr(R.string.c_gratis)
                tvPlanPill.setTextColor(0xFF475569.toInt())
                tvPlanPill.setBackgroundResource(R.drawable.bg_pill_purple_light)
            }
        }

        // Cargar el logo real del negocio en la vista previa
        if (!logoUrl.isNullOrBlank()) {
            Glide.with(ivPreviewLogo.context)
                .load(logoUrl)
                .apply(GlideHelper.getOptions(ivPreviewLogo.context, showPlaceholder = false))
                .circleCrop()
                .error(R.drawable.gomezmart_icon)
                .into(ivPreviewLogo)
        } else {
            ivPreviewLogo.setImageResource(R.drawable.gomezmart_icon)
        }

        var selectedSpec: AvatarFrameSpec? = AvatarFrameCatalog.findById(currentFrameId)

        lateinit var adapter: FrameOptionAdapter

        fun renderPreviewStage() {
            val spec = selectedSpec
            val density = activity.resources.displayMetrics.density

            if (spec == null) {
                AvatarFrameViewHelper.clearFrame(viewPreviewRing)
                when (planTier) {
                    PlanTier.PREMIUM -> {
                        viewPreviewRing.visibility = View.VISIBLE
                        viewPreviewRing.setBackgroundResource(R.drawable.bg_avatar_ring_premium_gold)
                        cardPreviewLogo.strokeWidth = 0
                    }
                    PlanTier.PRO -> {
                        viewPreviewRing.visibility = View.VISIBLE
                        viewPreviewRing.setBackgroundResource(R.drawable.bg_avatar_ring_pro_blue)
                        cardPreviewLogo.strokeWidth = 0
                    }
                    PlanTier.NORMAL -> {
                        viewPreviewRing.visibility = View.GONE
                        cardPreviewLogo.strokeColor = 0xFFCBD5E1.toInt()
                        cardPreviewLogo.strokeWidth = (2.5f * density).toInt()
                    }
                }
                tvPreviewTierBadge.text = tr(R.string.c_marco_original)
                tvPreviewTierBadge.setTextColor(0xFF475569.toInt())
                tvPreviewTierBadge.setBackgroundResource(R.drawable.bg_pill_purple_light)
                tvPreviewFrameName.text = tr(R.string.c_predeterminado_de_tu_plan)
                tvPreviewFrameSubtitle.text = when (planTier) {
                    PlanTier.PREMIUM -> "Aro dorado clásico de Plan Empresarial"
                    PlanTier.PRO -> "Aro azul clásico de Plan Profesional"
                    PlanTier.NORMAL -> "Sin marco personalizado"
                }
                tvPreviewAccessState.text = tr(R.string.c_listo_para_aplicar)
                tvPreviewAccessState.setTextColor(0xFF059669.toInt())
                cardLockBanner.visibility = View.GONE

                btnPrimaryAction.text = tr(R.string.c_usar_marco_original)
                btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(0xFF7C3AED.toInt())
                return
            }

            // Vista previa EN VIVO del marco elegido (incluso si está bloqueado por plan)
            viewPreviewRing.visibility = View.VISIBLE
            cardPreviewLogo.strokeWidth = 0
            AvatarFrameViewHelper.applyFrame(viewPreviewRing, spec)

            val isUnlocked = AvatarFrameCatalog.isUnlockedFor(spec, planTier)
            tvPreviewFrameName.text = spec.name
            tvPreviewFrameSubtitle.text = spec.subtitle

            when (spec.tier) {
                FrameTier.ENTERPRISE_ANIMATED -> {
                    tvPreviewTierBadge.text = tr(R.string.c_animado_plan_empresarial)
                    tvPreviewTierBadge.setTextColor(UserPlanVisualHelper.COLOR_PREMIUM_GOLD_TEXT)
                    tvPreviewTierBadge.setBackgroundResource(R.drawable.bg_pill_premium_gold)
                }
                FrameTier.ENTERPRISE_GRADIENT -> {
                    tvPreviewTierBadge.text = tr(R.string.c_degradado_plan_empresarial)
                    tvPreviewTierBadge.setTextColor(UserPlanVisualHelper.COLOR_PREMIUM_GOLD_TEXT)
                    tvPreviewTierBadge.setBackgroundResource(R.drawable.bg_pill_premium_gold)
                }
                FrameTier.PRO_SOLID -> {
                    tvPreviewTierBadge.text = tr(R.string.c_solido_plan_profesional)
                    tvPreviewTierBadge.setTextColor(UserPlanVisualHelper.COLOR_PRO_BLUE_TEXT)
                    tvPreviewTierBadge.setBackgroundResource(R.drawable.bg_pill_pro_blue)
                }
            }

            if (isUnlocked) {
                tvPreviewAccessState.text = if (spec.id == currentFrameId) {
                    "✅ Marco activo actualmente"
                } else {
                    "✅ Incluido en tu plan · Listo para guardar"
                }
                tvPreviewAccessState.setTextColor(0xFF059669.toInt())
                cardLockBanner.visibility = View.GONE

                btnPrimaryAction.text = tr(R.string.c_guardar_marco)
                btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(
                    if (spec.tier.isEnterpriseOnly) 0xFFD97706.toInt()
                    else 0xFF2563EB.toInt()
                )
            } else if (spec.tier.isEnterpriseOnly) {
                tvPreviewAccessState.text = tr(R.string.c_vista_previa_requiere_plan_empresarial)
                tvPreviewAccessState.setTextColor(0xFFB45309.toInt())
                cardLockBanner.visibility = View.VISIBLE
                cardLockBanner.setCardBackgroundColor(0xFFFFFBEB.toInt())
                cardLockBanner.strokeColor = 0xFFFDE68A.toInt()
                tvLockBanner.setTextColor(0xFF92400E.toInt())
                val typeLabel = if (spec.tier == FrameTier.ENTERPRISE_GRADIENT) {
                    "un degradado Empresarial"
                } else {
                    "un marco animado Empresarial"
                }
                tvLockBanner.text = if (planTier == PlanTier.PRO) {
                    "👑 Estás probando $typeLabel en tu logo. Para guardarlo, activa el Plan Empresarial y desbloquea los 10 degradados + 20 marcos animados."
                } else {
                    "👑 Vista previa Empresarial activa. Mejora al Plan Empresarial para guardar $typeLabel y desbloquear los 45 marcos."
                }
                btnPrimaryAction.text = tr(R.string.c_activar_plan_empresarial)
                btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(0xFFD97706.toInt())
            } else {
                tvPreviewAccessState.text = tr(R.string.c_vista_previa_requiere_plan_profesional)
                tvPreviewAccessState.setTextColor(0xFF1D4ED8.toInt())
                cardLockBanner.visibility = View.VISIBLE
                cardLockBanner.setCardBackgroundColor(0xFFEFF6FF.toInt())
                cardLockBanner.strokeColor = 0xFFBFDBFE.toInt()
                tvLockBanner.setTextColor(0xFF1E40AF.toInt())
                tvLockBanner.text = tr(R.string.c_estas_probando_un_marco_solido_del)
                btnPrimaryAction.text = tr(R.string.c_activar_plan_profesional)
                btnPrimaryAction.backgroundTintList = ColorStateList.valueOf(0xFF2563EB.toInt())
            }
        }

        fun updateFilterButtons(mode: FilterMode) {
            fun styleTab(btn: MaterialButton, active: Boolean, activeColor: Int) {
                if (active) {
                    btn.backgroundTintList = ColorStateList.valueOf(activeColor)
                    btn.setTextColor(Color.WHITE)
                    btn.strokeColor = ColorStateList.valueOf(activeColor)
                } else {
                    btn.backgroundTintList = ColorStateList.valueOf(Color.WHITE)
                    btn.setTextColor(0xFF475569.toInt())
                    btn.strokeColor = ColorStateList.valueOf(0xFFCBD5E1.toInt())
                }
            }
            styleTab(btnFilterAll, mode == FilterMode.ALL, 0xFF0F172A.toInt())
            styleTab(btnFilterPro, mode == FilterMode.SOLIDS, 0xFF2563EB.toInt())
            styleTab(btnFilterGradient, mode == FilterMode.GRADIENTS, 0xFFB45309.toInt())
            styleTab(btnFilterEnterprise, mode == FilterMode.ANIMATED, 0xFFD97706.toInt())

            val filtered = when (mode) {
                FilterMode.ALL -> AvatarFrameCatalog.ALL_FRAMES
                FilterMode.SOLIDS -> AvatarFrameCatalog.PRO_SOLID_FRAMES
                FilterMode.GRADIENTS -> AvatarFrameCatalog.ENTERPRISE_GRADIENT_FRAMES
                FilterMode.ANIMATED -> AvatarFrameCatalog.ENTERPRISE_ANIMATED_FRAMES
            }
            adapter.submitList(filtered, selectedSpec?.id)
            rvFrames.scrollToPosition(0)
        }

        adapter = FrameOptionAdapter(
            logoUrl = logoUrl,
            planTier = planTier,
            savedFrameId = currentFrameId,
        ) { spec ->
            selectedSpec = spec
            adapter.setSelectedId(spec.id)
            renderPreviewStage()
        }

        rvFrames.layoutManager = GridLayoutManager(activity, 3)
        rvFrames.adapter = adapter
        rvFrames.itemAnimator = null

        btnFilterAll.setOnClickListener { updateFilterButtons(FilterMode.ALL) }
        btnFilterPro.setOnClickListener { updateFilterButtons(FilterMode.SOLIDS) }
        btnFilterGradient.setOnClickListener { updateFilterButtons(FilterMode.GRADIENTS) }
        btnFilterEnterprise.setOnClickListener { updateFilterButtons(FilterMode.ANIMATED) }

        btnResetDefault.setOnClickListener {
            selectedSpec = null
            adapter.setSelectedId(null)
            renderPreviewStage()
        }

        btnPrimaryAction.setOnClickListener {
            val spec = selectedSpec
            if (spec == null) {
                dialog.dismiss()
                onSaveFrame("")
                return@setOnClickListener
            }

            if (AvatarFrameCatalog.isUnlockedFor(spec, planTier)) {
                dialog.dismiss()
                onSaveFrame(spec.id)
            } else {
                val targetTier = AvatarFrameCatalog.requiredBillingTierFor(spec)
                dialog.dismiss()
                onUpgradeRequested(targetTier)
            }
        }

        btnClose.setOnClickListener { dialog.dismiss() }

        dialog.setOnDismissListener {
            AvatarFrameViewHelper.clearFrame(viewPreviewRing)
        }

        updateFilterButtons(FilterMode.ALL)
        renderPreviewStage()
        dialog.show()
    }

    private class FrameOptionAdapter(
        private val logoUrl: String?,
        private val planTier: PlanTier,
        private val savedFrameId: String,
        private val onSelect: (AvatarFrameSpec) -> Unit,
    ) : RecyclerView.Adapter<FrameOptionAdapter.OptionViewHolder>() {

        private var items: List<AvatarFrameSpec> = emptyList()
        private var selectedId: String? = null

        fun submitList(newItems: List<AvatarFrameSpec>, currentSelectedId: String?) {
            items = newItems
            selectedId = currentSelectedId
            notifyDataSetChanged()
        }

        fun setSelectedId(newSelectedId: String?) {
            val oldId = selectedId
            selectedId = newSelectedId
            items.forEachIndexed { idx, spec ->
                if ((spec.id == oldId) || (spec.id == newSelectedId)) {
                    notifyItemChanged(idx)
                }
            }
        }

        class OptionViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
            val card: MaterialCardView = itemView.findViewById(R.id.cardFrameOption)
            val tvBadge: TextView = itemView.findViewById(R.id.tvOptionStatusBadge)
            val viewRing: View = itemView.findViewById(R.id.viewOptionRing)
            val ivMiniLogo: ImageView = itemView.findViewById(R.id.ivOptionMiniLogo)
            val tvName: TextView = itemView.findViewById(R.id.tvOptionName)
            val tvTierTag: TextView = itemView.findViewById(R.id.tvOptionTierTag)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): OptionViewHolder {
            val v = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_logo_frame_option, parent, false)
            return OptionViewHolder(v)
        }

        override fun onBindViewHolder(holder: OptionViewHolder, position: Int) {
            val spec = items[position]
            val ctx = holder.itemView.context
            val density = ctx.resources.displayMetrics.density
            val isSelected = spec.id == selectedId
            val isUnlocked = AvatarFrameCatalog.isUnlockedFor(spec, planTier)
            val isSaved = spec.id == savedFrameId && isUnlocked

            holder.tvName.text = spec.name
            when (spec.tier) {
                FrameTier.ENTERPRISE_ANIMATED -> {
                    holder.tvTierTag.text = tr(R.string.c_animado)
                    holder.tvTierTag.setTextColor(0xFFB45309.toInt())
                }
                FrameTier.ENTERPRISE_GRADIENT -> {
                    holder.tvTierTag.text = tr(R.string.c_degradado)
                    holder.tvTierTag.setTextColor(0xFFB45309.toInt())
                }
                FrameTier.PRO_SOLID -> {
                    holder.tvTierTag.text = tr(R.string.c_solido)
                    holder.tvTierTag.setTextColor(0xFF2563EB.toInt())
                }
            }

            // Aplicar el marco en vivo en la miniatura
            AvatarFrameViewHelper.applyFrame(holder.viewRing, spec)

            // Logo real dentro de cada miniatura
            if (!logoUrl.isNullOrBlank()) {
                Glide.with(ctx)
                    .load(logoUrl)
                    .apply(GlideHelper.getOptions(ctx, showPlaceholder = false))
                    .override(96, 96)
                    .circleCrop()
                    .error(R.drawable.gomezmart_icon)
                    .into(holder.ivMiniLogo)
            } else {
                holder.ivMiniLogo.setImageResource(R.drawable.gomezmart_icon)
            }

            // Badge superior derecho (bloqueado vs activo vs tier)
            when {
                isSaved -> {
                    holder.tvBadge.text = tr(R.string.c_activo_2)
                    holder.tvBadge.setTextColor(0xFF047857.toInt())
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_pro_blue)
                    holder.tvBadge.backgroundTintList = ColorStateList.valueOf(0xFFDCFCE7.toInt())
                }
                !isUnlocked && spec.tier.isEnterpriseOnly -> {
                    holder.tvBadge.text = "👑 🔒"
                    holder.tvBadge.setTextColor(UserPlanVisualHelper.COLOR_PREMIUM_GOLD_TEXT)
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_premium_gold)
                    holder.tvBadge.backgroundTintList = null
                }
                !isUnlocked -> {
                    holder.tvBadge.text = tr(R.string.c_pro_2)
                    holder.tvBadge.setTextColor(UserPlanVisualHelper.COLOR_PRO_BLUE_TEXT)
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_pro_blue)
                    holder.tvBadge.backgroundTintList = null
                }
                spec.tier.isEnterpriseOnly -> {
                    holder.tvBadge.text = tr(R.string.c_vip_2)
                    holder.tvBadge.setTextColor(UserPlanVisualHelper.COLOR_PREMIUM_GOLD_TEXT)
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_premium_gold)
                    holder.tvBadge.backgroundTintList = null
                }
                else -> {
                    holder.tvBadge.text = tr(R.string.c_pro)
                    holder.tvBadge.setTextColor(UserPlanVisualHelper.COLOR_PRO_BLUE_TEXT)
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_pro_blue)
                    holder.tvBadge.backgroundTintList = null
                }
            }

            // Resaltado de selección
            if (isSelected) {
                val stroke = if (spec.tier.isEnterpriseOnly) 0xFFD97706.toInt() else 0xFF2563EB.toInt()
                holder.card.strokeColor = stroke
                holder.card.strokeWidth = (2.2f * density).toInt()
                holder.card.setCardBackgroundColor(
                    if (spec.tier.isEnterpriseOnly) 0xFFFFFBEB.toInt() else 0xFFEFF6FF.toInt()
                )
            } else {
                holder.card.strokeColor = 0xFFE2E8F0.toInt()
                holder.card.strokeWidth = (1.2f * density).toInt()
                holder.card.setCardBackgroundColor(Color.WHITE)
            }

            holder.card.setOnClickListener { onSelect(spec) }
        }

        override fun onViewRecycled(holder: OptionViewHolder) {
            super.onViewRecycled(holder)
            AvatarFrameViewHelper.clearFrame(holder.viewRing)
        }

        override fun getItemCount(): Int = items.size
    }
}
