package com.gomezmart.app.view

import android.content.Context
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.progressindicator.LinearProgressIndicator
import com.google.android.material.slider.Slider
import com.gomezmart.app.R
import com.gomezmart.app.adapter.LoanPlansAdapter
import com.gomezmart.app.data.LoanPlan
import com.gomezmart.app.data.LoanSimulationResult
import com.gomezmart.app.data.LoanStoreConfig
import com.gomezmart.app.dialog.LoanConditionsEditorDialog
import com.gomezmart.app.dialog.LoanEthicalTermsDialog
import com.gomezmart.app.dialog.LoanPlanEditorDialog
import com.gomezmart.app.dialog.LoanRequirementsEditorDialog
import com.gomezmart.app.util.LoanComplianceValidator
import com.gomezmart.app.util.LoanSimulatorCalculator
import java.util.Locale
import kotlin.math.max
import kotlin.math.roundToInt
import com.gomezmart.app.util.tr

/**
 * Controlador modular de los bloques financieros exclusivos del rubro LOANS
 * dentro de StoreProfileActivity (Modo Editor en vivo ↔ Modo Vista Previa / Comprador).
 */
class LoanStoreSectionController(
    private val context: Context,
    private val rootView: View,
    private val callbacks: Callbacks
) {

    interface Callbacks {
        fun onSaveLoanConfig(updatedConfig: LoanStoreConfig)
        fun onSaveLoanPlans(updatedPlans: List<LoanPlan>)
        fun onRequestLoan(simulation: LoanSimulationResult?, selectedPlan: LoanPlan?)
        fun onReportLoanStore()
        fun onEditStoreNameRequested()
        fun onEditContactOrAddressRequested()
        fun onEditLogoRequested()
        fun onEditCoverRequested()
    }

    private val layoutRoot: View = rootView

    // Compliance progress (editor)
    private val cardCompliance: MaterialCardView = rootView.findViewById(R.id.cardLoanComplianceProgress)
    private val cardComplianceIcon: MaterialCardView? = rootView.findViewById(R.id.cardLoanComplianceIcon)
    private val tvComplianceSubtitle: TextView? = rootView.findViewById(R.id.tvLoanComplianceSubtitle)
    private val cardComplianceBadge: MaterialCardView? = rootView.findViewById(R.id.cardLoanComplianceBadge)
    private val tvComplianceBadge: TextView = rootView.findViewById(R.id.tvLoanComplianceBadge)
    private val progressCompliance: LinearProgressIndicator = rootView.findViewById(R.id.progressLoanCompliance)
    private val layoutComplianceItems: LinearLayout = rootView.findViewById(R.id.layoutLoanComplianceItems)

    // Transparency grid
    private val tvEntitySubtitle: TextView = rootView.findViewById(R.id.tvLoanEntityTypeSubtitle)
    private val btnEditConditions: MaterialButton = rootView.findViewById(R.id.btnEditLoanConditionsInline)
    private val layoutConditionsEmpty: LinearLayout = rootView.findViewById(R.id.layoutLoanConditionsEmpty)
    private val layoutKpiGrid: LinearLayout = rootView.findViewById(R.id.layoutLoanKpiGrid)
    private val tvKpiAmount: TextView = rootView.findViewById(R.id.tvLoanKpiAmount)
    private val tvKpiTerm: TextView = rootView.findViewById(R.id.tvLoanKpiTerm)
    private val tvKpiRate: TextView = rootView.findViewById(R.id.tvLoanKpiRate)
    private val tvKpiAnnualRef: TextView = rootView.findViewById(R.id.tvLoanKpiAnnualRef)
    private val tvKpiResponse: TextView = rootView.findViewById(R.id.tvLoanKpiResponse)
    private val tvKpiFees: TextView = rootView.findViewById(R.id.tvLoanKpiFees)

    // Simulator
    private val cardSimulator: MaterialCardView = rootView.findViewById(R.id.cardLoanSimulator)
    private val tvSimulatorPlanBanner: TextView = rootView.findViewById(R.id.tvLoanSimulatorPlanBanner)
    private val btnEditSimulator: MaterialButton = rootView.findViewById(R.id.btnEditLoanSimulatorInline)
    private val btnSimMinus: MaterialButton = rootView.findViewById(R.id.btnSimAmountMinus)
    private val btnSimPlus: MaterialButton = rootView.findViewById(R.id.btnSimAmountPlus)
    private val tvSimAmount: TextView = rootView.findViewById(R.id.tvSimSelectedAmount)
    private val sliderAmount: Slider = rootView.findViewById(R.id.sliderLoanAmount)
    private val chipGroupTerms: ChipGroup = rootView.findViewById(R.id.chipGroupSimTerms)
    private val tvFreqLabel: TextView = rootView.findViewById(R.id.tvSimFrequencyLabel)
    private val hsvFrequencies: View = rootView.findViewById(R.id.hsvSimFrequencies)
    private val chipGroupFreqs: ChipGroup = rootView.findViewById(R.id.chipGroupSimFrequencies)
    private val tvSimInstallmentTitle: TextView = rootView.findViewById(R.id.tvSimInstallmentTitle)
    private val tvSimInstallmentAmount: TextView = rootView.findViewById(R.id.tvSimInstallmentAmount)
    private val tvSimCapital: TextView = rootView.findViewById(R.id.tvSimCapitalValue)
    private val tvSimInterest: TextView = rootView.findViewById(R.id.tvSimInterestValue)
    private val tvSimTotal: TextView = rootView.findViewById(R.id.tvSimTotalValue)
    private val tvSimExample: TextView = rootView.findViewById(R.id.tvSimRepresentativeExample)
    private val btnRequestSimulated: MaterialButton = rootView.findViewById(R.id.btnRequestSimulatedLoan)

    // Plans
    private val layoutPlansSection: LinearLayout = rootView.findViewById(R.id.layoutLoanPlansSection)
    private val btnAddPlan: MaterialButton = rootView.findViewById(R.id.btnAddLoanPlanInline)
    private val rvPlans: RecyclerView = rootView.findViewById(R.id.rvLoanPlans)
    private val tvPlansEmptyOwner: TextView = rootView.findViewById(R.id.tvLoanPlansEmptyOwner)

    // Requirements
    private val btnEditRequirements: MaterialButton = rootView.findViewById(R.id.btnEditLoanRequirementsInline)
    private val layoutRequirementsList: LinearLayout = rootView.findViewById(R.id.layoutLoanRequirementsList)
    private val tvRequirementsExtraNote: TextView = rootView.findViewById(R.id.tvLoanRequirementsExtraNote)

    // Safety Disclaimer
    private val tvDisclaimerLockedHint: TextView = rootView.findViewById(R.id.tvLoanDisclaimerLockedHint)
    private val btnReportIrregularity: MaterialButton = rootView.findViewById(R.id.btnReportLoanIrregularity)

    private var config: LoanStoreConfig = LoanStoreConfig()
    private var plans: MutableList<LoanPlan> = mutableListOf()
    private var selectedPlan: LoanPlan? = null
    private var isOwner: Boolean = false
    private var isEditMode: Boolean = false
    private var isVisibleForRubro: Boolean = false

    private var currentStoreName: String = ""
    private var currentStoreDesc: String = ""
    private var currentStorePhone: String = ""
    private var currentStoreAddress: String = ""
    private var currentStoreLogoUrl: String? = null
    private var currentStoreCoverUrl: String? = null

    // Simulator state
    private var simAmount: Double = 1000.0
    private var simTerm: Int = 3
    private var simFrequency: String = LoanStoreConfig.FREQ_MONTHLY
    private var lastSimulation: LoanSimulationResult? = null
    private var suppressSliderCallback: Boolean = false

    private val plansAdapter = LoanPlansAdapter(
        onSelectPlan = { plan ->
            selectedPlan = if (selectedPlan?.id == plan.id) null else plan
            rebuildSimulatorControls()
            refreshPlansList()
        },
        onEditPlan = { plan ->
            openPlanEditor(plan)
        },
        onDeletePlan = { plan ->
            AlertDialog.Builder(context)
                .setTitle(tr(R.string.c_eliminar_modalidad))
                .setMessage(tr(R.string.c_deseas_quitar_de_tu_pagina, plan.title))
                .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                    plans.removeAll { it.id == plan.id }
                    if (selectedPlan?.id == plan.id) selectedPlan = null
                    callbacks.onSaveLoanPlans(plans.toList())
                    refreshPlansList()
                    rebuildSimulatorControls()
                }
                .setNegativeButton(tr(R.string.c_cancelar), null)
                .show()
        }
    )

    init {
        rvPlans.layoutManager = LinearLayoutManager(context, LinearLayoutManager.HORIZONTAL, false)
        rvPlans.adapter = plansAdapter

        btnEditConditions.setOnClickListener { openConditionsEditor() }
        layoutConditionsEmpty.setOnClickListener { if (isEditMode) openConditionsEditor() }
        btnEditSimulator.setOnClickListener { openConditionsEditor() }
        btnAddPlan.setOnClickListener { openPlanEditor(null) }
        btnEditRequirements.setOnClickListener { openRequirementsEditor() }
        btnRequestSimulated.setOnClickListener {
            callbacks.onRequestLoan(lastSimulation, selectedPlan)
        }
        btnReportIrregularity.setOnClickListener {
            callbacks.onReportLoanStore()
        }

        sliderAmount.addOnChangeListener { _, value, _ ->
            if (suppressSliderCallback) return@addOnChangeListener
            simAmount = snapAmount(value.toDouble(), activeMinAmount(), activeMaxAmount())
            updateSimulationCalculation()
        }

        btnSimMinus.setOnClickListener {
            val step = computeAmountStep(activeMinAmount(), activeMaxAmount())
            val next = (simAmount - step).coerceIn(activeMinAmount(), activeMaxAmount())
            applySliderAmount(next)
            updateSimulationCalculation()
        }

        btnSimPlus.setOnClickListener {
            val step = computeAmountStep(activeMinAmount(), activeMaxAmount())
            val next = (simAmount + step).coerceIn(activeMinAmount(), activeMaxAmount())
            applySliderAmount(next)
            updateSimulationCalculation()
        }
    }

    fun setVisible(visible: Boolean) {
        isVisibleForRubro = visible
        layoutRoot.visibility = if (visible) View.VISIBLE else View.GONE
    }

    fun updateState(
        newConfig: LoanStoreConfig,
        newPlans: List<LoanPlan>,
        owner: Boolean,
        editMode: Boolean,
        storeName: String,
        storeDesc: String,
        storePhone: String,
        storeAddress: String,
        storeLogoUrl: String? = null,
        storeCoverUrl: String? = null
    ) {
        val conditionsChanged = config.minAmount != newConfig.minAmount ||
            config.maxAmount != newConfig.maxAmount ||
            config.minTermCount != newConfig.minTermCount ||
            config.maxTermCount != newConfig.maxTermCount ||
            config.termUnit != newConfig.termUnit ||
            config.interestRatePercent != newConfig.interestRatePercent ||
            config.interestPeriod != newConfig.interestPeriod ||
            config.interestCalculationMode != newConfig.interestCalculationMode ||
            config.allowedFrequencies != newConfig.allowedFrequencies ||
            config.currencyCode != newConfig.currencyCode

        config = newConfig
        plans = newPlans.toMutableList()
        if (selectedPlan != null && plans.none { it.id == selectedPlan?.id }) {
            selectedPlan = null
        }
        isOwner = owner
        isEditMode = editMode
        currentStoreName = storeName
        currentStoreDesc = storeDesc
        currentStorePhone = storePhone
        currentStoreAddress = storeAddress
        currentStoreLogoUrl = storeLogoUrl
        currentStoreCoverUrl = storeCoverUrl

        if (!isVisibleForRubro) return
        renderAll(rebuildSimulator = conditionsChanged || lastSimulation == null)
    }

    fun setEditMode(owner: Boolean, editMode: Boolean) {
        isOwner = owner
        isEditMode = editMode
        if (!isVisibleForRubro) return
        renderAll(rebuildSimulator = false)
    }

    fun getCurrentSimulation(): LoanSimulationResult? = lastSimulation
    fun getSelectedPlan(): LoanPlan? = selectedPlan

    fun openConditionsEditor() {
        LoanConditionsEditorDialog.show(context, config) { updated ->
            config = updated
            callbacks.onSaveLoanConfig(updated)
            renderAll(rebuildSimulator = true)
        }
    }

    fun openRequirementsEditor() {
        LoanRequirementsEditorDialog.show(
            context = context,
            currentChips = config.requirementChips,
            currentExtraNote = config.requirementsExtraNote
        ) { chips, note ->
            val updated = config.copy(requirementChips = chips, requirementsExtraNote = note)
            config = updated
            callbacks.onSaveLoanConfig(updated)
            renderAll(rebuildSimulator = false)
        }
    }

    fun openPlanEditor(existing: LoanPlan?) {
        LoanPlanEditorDialog.show(context, existing, config) { saved ->
            val idx = plans.indexOfFirst { it.id == saved.id }
            if (idx >= 0) {
                plans[idx] = saved
            } else {
                plans.add(saved)
            }
            callbacks.onSaveLoanPlans(plans.toList())
            refreshPlansList()
        }
    }

    fun openEthicalTermsDialog(onAccepted: () -> Unit) {
        LoanEthicalTermsDialog.show(context) {
            val updated = config.copy(
                ethicalTermsAccepted = true,
                ethicalTermsVersion = LoanStoreConfig.CURRENT_ETHICAL_TERMS_VERSION,
                ethicalTermsAcceptedAt = System.currentTimeMillis()
            )
            config = updated
            callbacks.onSaveLoanConfig(updated)
            renderAll(rebuildSimulator = false)
            onAccepted()
        }
    }

    private fun renderAll(rebuildSimulator: Boolean) {
        val editVis = if (isEditMode) View.VISIBLE else View.GONE

        // 1. Compliance card (solo modo editor)
        renderComplianceCard()

        // 2. Transparency KPIs
        btnEditConditions.visibility = editVis
        tvEntitySubtitle.text = if (config.isConditionsConfigured) config.getEntityBadgeLabel() else "Sin configurar"

        if (config.isConditionsConfigured) {
            layoutConditionsEmpty.visibility = View.GONE
            layoutKpiGrid.visibility = View.VISIBLE
            val sym = config.getCurrencySymbol()
            tvKpiAmount.text = "$sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(config.minAmount)} – $sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(config.maxAmount)}"
            val unitLabel = LoanStoreConfig.formatUnitLabel(config.termUnit, config.maxTermCount != 1)
            tvKpiTerm.text = "${config.minTermCount} a ${config.maxTermCount} $unitLabel"
            val periodShort = LoanStoreConfig.formatInterestPeriodShort(config.interestPeriod)
            tvKpiRate.text = "${com.gomezmart.app.util.CurrencyManager.formatNumber(config.interestRatePercent)}% / $periodShort"
            val annualRef = LoanSimulatorCalculator.toNominalAnnualRatePercent(config.interestRatePercent, config.interestPeriod)
            tvKpiAnnualRef.text = tr(R.string.c_anual_ref, com.gomezmart.app.util.CurrencyManager.formatNumber(annualRef))
            tvKpiResponse.text = config.responseTimeLabel.ifBlank { "—" }
            tvKpiFees.text = config.feesNote.ifBlank { "—" }
        } else {
            layoutConditionsEmpty.visibility = View.VISIBLE
            layoutKpiGrid.visibility = View.GONE
        }

        // 3. Simulator
        btnEditSimulator.visibility = editVis
        if (config.isConditionsConfigured) {
            cardSimulator.visibility = View.VISIBLE
            btnRequestSimulated.visibility = if (isEditMode) View.GONE else View.VISIBLE
            if (rebuildSimulator) {
                rebuildSimulatorControls()
            } else {
                updateSimulationCalculation()
            }
        } else {
            cardSimulator.visibility = View.GONE
            lastSimulation = null
        }

        // 4. Plans
        btnAddPlan.visibility = editVis
        refreshPlansList()

        // 5. Requirements
        btnEditRequirements.visibility = editVis
        renderRequirementsCard()

        // 6. Safety Disclaimer (inmutable)
        tvDisclaimerLockedHint.visibility = editVis
        btnReportIrregularity.visibility = if (!isOwner) View.VISIBLE else View.GONE
    }

    private fun renderComplianceCard() {
        if (!isEditMode) {
            cardCompliance.visibility = View.GONE
            return
        }
        cardCompliance.visibility = View.VISIBLE
        val summary = LoanComplianceValidator.evaluatePublishReadiness(
            storeName = currentStoreName,
            storeDescription = currentStoreDesc,
            storePhone = currentStorePhone,
            storeAddress = currentStoreAddress,
            config = config,
            storeLogoUrl = currentStoreLogoUrl,
            storeCoverUrl = currentStoreCoverUrl
        )
        PublishChecklistUiHelper.render(
            context = context,
            cardRoot = cardCompliance,
            cardIconBadge = cardComplianceIcon,
            tvSubtitle = tvComplianceSubtitle,
            cardCounterBadge = cardComplianceBadge,
            tvCounterBadge = tvComplianceBadge,
            progressIndicator = progressCompliance,
            itemsContainer = layoutComplianceItems,
            rows = summary.items.map { item ->
                PublishChecklistUiHelper.ChecklistRow(
                    id = item.id,
                    title = item.label,
                    subtitle = item.subtitle,
                    actionLabel = item.actionLabel,
                    completed = item.completed
                )
            },
            style = PublishChecklistUiHelper.LOANS_STYLE
        ) { itemId ->
            when (itemId) {
                "NAME" -> callbacks.onEditStoreNameRequested()
                "LOGO" -> callbacks.onEditLogoRequested()
                "COVER" -> callbacks.onEditCoverRequested()
                "CONDITIONS" -> openConditionsEditor()
                "REQUIREMENTS" -> openRequirementsEditor()
                "CONTACT" -> callbacks.onEditContactOrAddressRequested()
                "ETHICS" -> openEthicalTermsDialog {}
            }
        }
    }

    private fun refreshPlansList() {
        val showSection = isEditMode || plans.isNotEmpty()
        layoutPlansSection.visibility = if (showSection) View.VISIBLE else View.GONE
        tvPlansEmptyOwner.visibility = if (isEditMode && plans.isEmpty()) View.VISIBLE else View.GONE
        rvPlans.visibility = if (plans.isNotEmpty()) View.VISIBLE else View.GONE
        plansAdapter.submitData(
            newPlans = plans,
            symbol = config.getCurrencySymbol(),
            editMode = isEditMode,
            activePlanId = selectedPlan?.id
        )
    }

    private fun renderRequirementsCard() {
        layoutRequirementsList.removeAllViews()
        val d = context.resources.displayMetrics.density
        if (config.requirementChips.isEmpty() && config.requirementsExtraNote.isBlank()) {
            layoutRequirementsList.addView(TextView(context).apply {
                text = if (isEditMode) {
                    "Toca ✏️ Editar para marcar los requisitos que solicitas (DNI, recibo, negocio, etc.)."
                } else {
                    "Consulta los requisitos directamente con el titular."
                }
                textSize = 12.5f
                setTextColor(ContextCompat.getColor(context, R.color.slate_400))
            })
            tvRequirementsExtraNote.visibility = View.GONE
            return
        }

        config.requirementChips.forEach { key ->
            val label = LoanStoreConfig.getRequirementLabel(key)
            layoutRequirementsList.addView(TextView(context).apply {
                text = "✓  $label"
                textSize = 13f
                setTextColor(ContextCompat.getColor(context, R.color.slate_800))
                setPadding(0, (3 * d).toInt(), 0, (3 * d).toInt())
            })
        }

        if (config.requirementsExtraNote.isNotBlank()) {
            tvRequirementsExtraNote.visibility = View.VISIBLE
            tvRequirementsExtraNote.text = config.requirementsExtraNote
        } else {
            tvRequirementsExtraNote.visibility = View.GONE
        }
    }

    private fun activeMinAmount(): Double = max(1.0, selectedPlan?.minAmount ?: config.minAmount.takeIf { it > 0 } ?: 100.0)
    private fun activeMaxAmount(): Double = max(activeMinAmount(), selectedPlan?.maxAmount ?: config.maxAmount.takeIf { it > 0 } ?: activeMinAmount())
    private fun activeMinTerm(): Int = max(1, selectedPlan?.minTermCount ?: config.minTermCount)
    private fun activeMaxTerm(): Int = max(activeMinTerm(), selectedPlan?.maxTermCount ?: config.maxTermCount)
    private fun activeTermUnit(): String = selectedPlan?.termUnit ?: config.termUnit
    private fun activeInterestRate(): Double = selectedPlan?.interestRatePercent ?: config.interestRatePercent
    private fun activeInterestPeriod(): String = selectedPlan?.interestPeriod ?: config.interestPeriod

    private fun rebuildSimulatorControls() {
        val minA = activeMinAmount()
        val maxA = activeMaxAmount()

        tvSimulatorPlanBanner.text = if (selectedPlan != null) {
            "Simulando plan: ${selectedPlan!!.title}"
        } else {
            "Calcula una cuota aproximada al instante"
        }

        val initialAmt = if (simAmount in minA..maxA) {
            simAmount
        } else {
            snapAmount((minA + maxA) / 2.0, minA, maxA)
        }
        applySliderAmount(initialAmt)

        // Plazos
        val termOptions = LoanSimulatorCalculator.buildTermOptions(activeMinTerm(), activeMaxTerm())
        if (simTerm !in termOptions) {
            simTerm = termOptions[termOptions.size / 2]
        }
        chipGroupTerms.removeAllViews()
        val unit = activeTermUnit()
        termOptions.forEach { termValue ->
            val unitLabel = LoanStoreConfig.formatUnitLabel(unit, termValue != 1)
            val chip = Chip(context).apply {
                id = View.generateViewId()
                text = "$termValue $unitLabel"
                isCheckable = true
                isChecked = termValue == simTerm
                setOnCheckedChangeListener { _, isChecked ->
                    if (isChecked) {
                        simTerm = termValue
                        updateSimulationCalculation()
                    }
                }
            }
            chipGroupTerms.addView(chip)
        }

        // Frecuencias
        val freqs = config.allowedFrequencies.ifEmpty { listOf(LoanStoreConfig.FREQ_MONTHLY) }
        if (simFrequency !in freqs) {
            simFrequency = freqs.first()
        }
        if (freqs.size <= 1) {
            tvFreqLabel.visibility = View.GONE
            hsvFrequencies.visibility = View.GONE
        } else {
            tvFreqLabel.visibility = View.VISIBLE
            hsvFrequencies.visibility = View.VISIBLE
            chipGroupFreqs.removeAllViews()
            freqs.forEach { freq ->
                val chip = Chip(context).apply {
                    id = View.generateViewId()
                    text = LoanStoreConfig.formatFrequencyLabel(freq)
                    isCheckable = true
                    isChecked = freq == simFrequency
                    setOnCheckedChangeListener { _, isChecked ->
                        if (isChecked) {
                            simFrequency = freq
                            updateSimulationCalculation()
                        }
                    }
                }
                chipGroupFreqs.addView(chip)
            }
        }

        updateSimulationCalculation()
    }

    private fun applySliderAmount(targetAmount: Double) {
        val minA = activeMinAmount()
        val maxA = activeMaxAmount()
        val clamped = targetAmount.coerceIn(minA, maxA)
        simAmount = clamped

        suppressSliderCallback = true
        try {
            if (maxA > minA) {
                sliderAmount.visibility = View.VISIBLE
                sliderAmount.stepSize = 0f // Evita crashes de divisibilidad exacta en Material Slider
                sliderAmount.valueFrom = minA.toFloat()
                sliderAmount.valueTo = maxA.toFloat()
                sliderAmount.value = clamped.toFloat().coerceIn(minA.toFloat(), maxA.toFloat())
            } else {
                sliderAmount.visibility = View.GONE
            }
        } finally {
            suppressSliderCallback = false
        }
    }

    private fun updateSimulationCalculation() {
        val sym = config.getCurrencySymbol()
        tvSimAmount.text = String.format(Locale.US, "%s %,.0f", sym, simAmount)

        val res = LoanSimulatorCalculator.simulate(
            principal = simAmount,
            termCount = simTerm,
            termUnit = activeTermUnit(),
            frequency = simFrequency,
            interestRatePercent = activeInterestRate(),
            interestPeriod = activeInterestPeriod(),
            calculationMode = config.interestCalculationMode,
            currencySymbol = sym,
            feesNote = config.feesNote
        )
        lastSimulation = res

        val freqShort = when (res.frequency) {
            LoanStoreConfig.FREQ_WEEKLY -> "sem."
            LoanStoreConfig.FREQ_BIWEEKLY -> "quinc."
            else -> "mes"
        }
        val cuotaLabel = if (res.installmentCount == 1) "1 cuota" else "${res.installmentCount} cuotas ($freqShort)"
        tvSimInstallmentTitle.text = tr(R.string.c_cuota_estimada, cuotaLabel)
        tvSimInstallmentAmount.text = "$sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(res.installmentAmount)}"
        tvSimCapital.text = "$sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(res.principal)}"
        tvSimInterest.text = "$sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(res.totalInterest)}"
        tvSimTotal.text = "$sym ${com.gomezmart.app.util.CurrencyManager.formatNumberGrouped(res.totalPayable)}"
        tvSimExample.text = res.representativeExample
    }

    private fun computeAmountStep(minA: Double, maxA: Double): Double {
        val span = maxA - minA
        return when {
            span >= 10000 -> 500.0
            span >= 2000 -> 100.0
            span >= 500 -> 50.0
            span >= 100 -> 20.0
            else -> 10.0
        }
    }

    private fun snapAmount(raw: Double, minA: Double, maxA: Double): Double {
        val step = computeAmountStep(minA, maxA)
        val snapped = (raw / step).roundToInt() * step
        return snapped.coerceIn(minA, maxA)
    }
}
