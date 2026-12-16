package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.R
import com.gomezmart.app.data.LoanPlan
import com.gomezmart.app.data.LoanStoreConfig
import java.util.Locale
import com.gomezmart.app.util.tr

class LoanPlansAdapter(
    private val onSelectPlan: (LoanPlan) -> Unit,
    private val onEditPlan: (LoanPlan) -> Unit,
    private val onDeletePlan: (LoanPlan) -> Unit
) : RecyclerView.Adapter<LoanPlansAdapter.PlanViewHolder>() {

    private var plans: List<LoanPlan> = emptyList()
    private var currencySymbol: String = "S/"
    private var isEditMode: Boolean = false
    private var selectedPlanId: String? = null

    fun submitData(
        newPlans: List<LoanPlan>,
        symbol: String,
        editMode: Boolean,
        activePlanId: String?
    ) {
        plans = newPlans
        currencySymbol = symbol
        isEditMode = editMode
        selectedPlanId = activePlanId
        notifyDataSetChanged()
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): PlanViewHolder {
        val view = LayoutInflater.from(parent.context)
            .inflate(R.layout.item_loan_plan_card, parent, false)
        return PlanViewHolder(view)
    }

    override fun onBindViewHolder(holder: PlanViewHolder, position: Int) {
        holder.bind(plans[position])
    }

    override fun getItemCount(): Int = plans.size

    inner class PlanViewHolder(itemView: View) : RecyclerView.ViewHolder(itemView) {
        private val card: MaterialCardView = itemView.findViewById(R.id.cardLoanPlanItem)
        private val tvCategory: TextView = itemView.findViewById(R.id.tvLoanPlanCategory)
        private val tvHighlight: TextView = itemView.findViewById(R.id.tvLoanPlanHighlight)
        private val tvTitle: TextView = itemView.findViewById(R.id.tvLoanPlanTitle)
        private val tvSubtitle: TextView = itemView.findViewById(R.id.tvLoanPlanSubtitle)
        private val tvAmountRange: TextView = itemView.findViewById(R.id.tvLoanPlanAmountRange)
        private val tvTermRate: TextView = itemView.findViewById(R.id.tvLoanPlanTermRate)
        private val layoutOwnerActions: LinearLayout = itemView.findViewById(R.id.layoutLoanPlanOwnerActions)
        private val btnEdit: MaterialButton = itemView.findViewById(R.id.btnEditLoanPlanItem)
        private val btnDelete: MaterialButton = itemView.findViewById(R.id.btnDeleteLoanPlanItem)
        private val tvBuyerAction: TextView = itemView.findViewById(R.id.tvLoanPlanBuyerAction)

        fun bind(plan: LoanPlan) {
            val ctx = itemView.context
            val isSelected = !isEditMode && plan.id == selectedPlanId

            tvCategory.text = plan.getCategoryDisplay()
            if (plan.highlightTag.isNotBlank()) {
                tvHighlight.visibility = View.VISIBLE
                tvHighlight.text = plan.highlightTag
            } else {
                tvHighlight.visibility = View.GONE
            }

            tvTitle.text = plan.title
            tvSubtitle.text = plan.subtitle.ifBlank { tr(R.string.c_evaluacion_transparente_sin_pagos_por_ad) }
            tvAmountRange.text = String.format(
                Locale.US,
                "%s %s – %s %s",
                currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(plan.minAmount),
                currencySymbol, com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(plan.maxAmount)
            )

            val unitLabel = LoanStoreConfig.formatUnitLabel(plan.termUnit, plan.maxTermCount != 1)
            val periodShort = LoanStoreConfig.formatInterestPeriodShort(plan.interestPeriod)
            tvTermRate.text = String.format(
                Locale.US,
                "%d a %d %s · %.1f%%/%s",
                plan.minTermCount, plan.maxTermCount, unitLabel,
                plan.interestRatePercent, periodShort
            )

            card.strokeColor = ContextCompat.getColor(
                ctx,
                if (isSelected) R.color.purple_600 else R.color.marketplace_card_stroke
            )
            card.strokeWidth = ((if (isSelected) 2f else 1f) * ctx.resources.displayMetrics.density).toInt()
            card.setCardBackgroundColor(
                ContextCompat.getColor(ctx, if (isSelected) R.color.purple_50 else R.color.white)
            )

            if (isEditMode) {
                layoutOwnerActions.visibility = View.VISIBLE
                tvBuyerAction.visibility = View.GONE
                btnEdit.setOnClickListener { onEditPlan(plan) }
                btnDelete.setOnClickListener { onDeletePlan(plan) }
                card.setOnClickListener { onEditPlan(plan) }
            } else {
                layoutOwnerActions.visibility = View.GONE
                tvBuyerAction.visibility = View.VISIBLE
                tvBuyerAction.text = if (isSelected) tr(R.string.c_activo_en_simulador) else tr(R.string.c_toca_para_simular)
                card.setOnClickListener { onSelectPlan(plan) }
            }
        }
    }
}
