package com.gomezmart.app.expenses

import android.graphics.Color
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.bottomsheet.BottomSheetDialogFragment
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.R
import com.gomezmart.app.data.ExpenseCategoryEntity
import com.gomezmart.app.databinding.BottomSheetCategoryEditorBinding
import com.gomezmart.app.util.CurrencyManager
import kotlinx.coroutines.launch
import java.util.UUID
import com.gomezmart.app.util.tr

class CategoryEditorBottomSheet : BottomSheetDialogFragment() {

    private var _binding: BottomSheetCategoryEditorBinding? = null
    private val binding get() = _binding!!

    private val repository by lazy { UnifiedExpenseRepository(requireContext()) }

    private var existingCategory: ExpenseCategoryEntity? = null
    private var targetSystem: ExpenseSystemContext = ExpenseSystemContext.PRODUCTS
    private var isPersonal: Boolean = false
    private var selectedColorHex: String = ExpenseCategoryCatalog.colorPalette.first()
    private var selectedIconKey: String = ExpenseCategoryCatalog.iconOptions.first().key

    var onCategorySaved: ((ExpenseCategoryEntity) -> Unit)? = null
    var onCategoryDeleted: ((String) -> Unit)? = null

    companion object {
        private const val ARG_SYSTEM = "arg_system"
        private const val ARG_PERSONAL = "arg_personal"

        fun newInstance(
            system: ExpenseSystemContext,
            isPersonal: Boolean,
            existing: ExpenseCategoryEntity? = null
        ): CategoryEditorBottomSheet {
            return CategoryEditorBottomSheet().apply {
                this.existingCategory = existing
                arguments = Bundle().apply {
                    putString(ARG_SYSTEM, system.code)
                    putBoolean(ARG_PERSONAL, isPersonal)
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        targetSystem = ExpenseSystemContext.fromCode(arguments?.getString(ARG_SYSTEM))
        isPersonal = arguments?.getBoolean(ARG_PERSONAL, false) ?: false
        existingCategory?.let {
            selectedColorHex = ExpenseCategoryCatalog.resolveColorHex(it.colorHex, it.name)
            selectedIconKey = it.iconKey.ifBlank { ExpenseCategoryCatalog.inferKeyAndColor(it.name).first }
        }
    }

    override fun onCreateView(
        inflater: LayoutInflater,
        container: ViewGroup?,
        savedInstanceState: Bundle?
    ): View {
        _binding = BottomSheetCategoryEditorBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        (dialog as? BottomSheetDialog)?.behavior?.apply {
            state = BottomSheetBehavior.STATE_EXPANDED
            skipCollapsed = true
        }

        ViewCompat.setOnApplyWindowInsetsListener(binding.root) { v, insets ->
            val nav = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val basePad = (20 * resources.displayMetrics.density).toInt()
            v.setPadding(basePad, basePad, basePad, basePad + nav)
            insets
        }

        binding.tilCatBudget.prefixText = CurrencyManager.getPrefix(requireContext())

        existingCategory?.let { cat ->
            binding.tvCategoryEditorTitle.text = tr(R.string.c_editar_categoria)
            binding.etCatName.setText(cat.name)
            if (cat.monthlyBudget > 0.0) {
                binding.etCatBudget.setText(ExpenseCalculatorEngine.formatEditableResult(cat.monthlyBudget))
            }
            if (cat.isCustom) {
                binding.btnDeleteCategory.visibility = View.VISIBLE
            }
        }

        val iconAdapter = IconPickerAdapter()
        val colorAdapter = ColorPickerAdapter { newColor ->
            selectedColorHex = newColor
            iconAdapter.notifyDataSetChanged()
        }

        binding.rvCatColors.layoutManager = LinearLayoutManager(requireContext(), LinearLayoutManager.HORIZONTAL, false)
        binding.rvCatColors.adapter = colorAdapter

        binding.rvCatIcons.layoutManager = GridLayoutManager(requireContext(), 5)
        binding.rvCatIcons.adapter = iconAdapter

        binding.btnCancelCategory.setOnClickListener { dismiss() }

        binding.btnDeleteCategory.setOnClickListener {
            val cat = existingCategory ?: return@setOnClickListener
            lifecycleScope.launch {
                repository.deleteCustomCategory(cat.id)
                onCategoryDeleted?.invoke(cat.id)
                dismiss()
            }
        }

        binding.btnSaveCategory.setOnClickListener {
            val name = binding.etCatName.text?.toString()?.trim().orEmpty()
            if (name.isEmpty()) {
                Toast.makeText(requireContext(), tr(R.string.c_escribe_un_nombre_para_la_categoria), Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            val budget = binding.etCatBudget.text?.toString()?.replace(",", ".")?.toDoubleOrNull() ?: 0.0
            val saved = ExpenseCategoryEntity(
                id = existingCategory?.id ?: "custom_${UUID.randomUUID()}",
                name = name,
                iconKey = selectedIconKey,
                colorHex = selectedColorHex,
                isPersonal = isPersonal,
                businessSystem = if (isPersonal) "ALL" else targetSystem.code,
                monthlyBudget = budget.coerceAtLeast(0.0),
                sortOrder = existingCategory?.sortOrder ?: 50,
                isCustom = existingCategory?.isCustom ?: true,
                updatedAt = System.currentTimeMillis(),
                isSynced = false,
                isDeleted = false
            )
            lifecycleScope.launch {
                repository.saveCustomCategory(saved)
                onCategorySaved?.invoke(saved)
                dismiss()
            }
        }
    }

    override fun onDestroyView() {
        super.onDestroyView()
        _binding = null
    }

    private inner class ColorPickerAdapter(
        private val onPick: (String) -> Unit
    ) : RecyclerView.Adapter<ColorPickerAdapter.VH>() {

        private val colors = ExpenseCategoryCatalog.colorPalette

        inner class VH(val card: MaterialCardView) : RecyclerView.ViewHolder(card)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val size = (34 * parent.resources.displayMetrics.density).toInt()
            val margin = (6 * parent.resources.displayMetrics.density).toInt()
            val card = MaterialCardView(parent.context).apply {
                layoutParams = RecyclerView.LayoutParams(size, size).apply {
                    marginEnd = margin
                    topMargin = margin / 2
                    bottomMargin = margin / 2
                }
                radius = size / 2f
                cardElevation = 0f
                isClickable = true
                isFocusable = true
            }
            return VH(card)
        }

        override fun getItemCount(): Int = colors.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val hex = colors[position]
            val parsed = runCatching { Color.parseColor(hex) }.getOrDefault(Color.GRAY)
            val isSelected = hex.equals(selectedColorHex, ignoreCase = true)
            holder.card.setCardBackgroundColor(parsed)
            holder.card.strokeWidth = if (isSelected) (3 * holder.card.resources.displayMetrics.density).toInt() else 0
            holder.card.strokeColor = Color.parseColor("#0F172A")
            holder.card.setOnClickListener {
                val prev = colors.indexOfFirst { it.equals(selectedColorHex, true) }
                onPick(hex)
                if (prev >= 0) notifyItemChanged(prev)
                val pos = holder.adapterPosition
                if (pos >= 0) notifyItemChanged(pos)
            }
        }
    }

    private inner class IconPickerAdapter : RecyclerView.Adapter<IconPickerAdapter.VH>() {

        private val icons = ExpenseCategoryCatalog.iconOptions

        inner class VH(view: View) : RecyclerView.ViewHolder(view) {
            val card: MaterialCardView = view.findViewById(R.id.cardCategoryIcon)
            val icon: ImageView = view.findViewById(R.id.ivCategoryIcon)
            val label: TextView = view.findViewById(R.id.tvCategoryName)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): VH {
            val view = LayoutInflater.from(parent.context)
                .inflate(R.layout.item_expense_category_grid, parent, false)
            return VH(view)
        }

        override fun getItemCount(): Int = icons.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val opt = icons[position]
            val isSelected = opt.key == selectedIconKey
            val accent = runCatching { Color.parseColor(selectedColorHex) }.getOrDefault(Color.parseColor("#7C3AED"))

            holder.label.text = opt.label
            holder.icon.setImageResource(opt.resId)
            if (isSelected) {
                holder.card.setCardBackgroundColor(accent)
                holder.card.strokeColor = accent
                holder.icon.setColorFilter(Color.WHITE)
            } else {
                holder.card.setCardBackgroundColor(Color.argb(28, Color.red(accent), Color.green(accent), Color.blue(accent)))
                holder.card.strokeColor = Color.TRANSPARENT
                holder.icon.setColorFilter(accent)
            }
            holder.itemView.setOnClickListener {
                val prev = icons.indexOfFirst { it.key == selectedIconKey }
                selectedIconKey = opt.key
                if (prev >= 0) notifyItemChanged(prev)
                val pos = holder.adapterPosition
                if (pos >= 0) notifyItemChanged(pos)
            }
        }
    }
}
