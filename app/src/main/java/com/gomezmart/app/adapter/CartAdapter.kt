package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.ProductEntity
import com.gomezmart.app.data.SaleEntity
import com.gomezmart.app.databinding.ItemCartProductBinding
import java.util.Locale
import com.gomezmart.app.util.tr

class CartAdapter(
    private var items: MutableList<SaleEntity>,
    private var products: MutableList<ProductEntity?>,
    private val onQtyChanged: () -> Unit,
    private val onRemove: (Int) -> Unit,
    private val onIncrease: (Int) -> Unit,
    private val onDecrease: (Int) -> Unit
) : RecyclerView.Adapter<CartAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemCartProductBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemCartProductBinding.inflate(LayoutInflater.from(parent.context), parent, false)
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val product = products.getOrNull(position)
        
        with(holder.binding) {
            tvCartProdName.text = item.nombreProducto
            tvCartProdPrice.text = "${com.gomezmart.app.util.CurrencyManager.format(item.precioVenta, root.context)} c/u"
            tvCartQty.text = item.cantidad.toString()
            tvCartSubtotal.text = com.gomezmart.app.util.CurrencyManager.format(item.total, root.context)

            // Lógica de Advertencia de Stock (Sincronizada con el producto real)
            if (product != null) {
                when {
                    item.cantidad > product.stock -> {
                        tvStockWarning.visibility = android.view.View.VISIBLE
                        tvStockWarning.text = tr(com.gomezmart.app.R.string.c_superaste_el_stock_disponible, product.stock)
                        tvStockWarning.setTextColor(android.graphics.Color.RED)
                    }
                    item.cantidad == product.stock -> {
                        tvStockWarning.visibility = android.view.View.VISIBLE
                        tvStockWarning.text = tr(com.gomezmart.app.R.string.c_stock_al_limite)
                        tvStockWarning.setTextColor(android.graphics.Color.parseColor("#F59E0B")) // Amber
                    }
                    else -> {
                        tvStockWarning.visibility = android.view.View.GONE
                    }
                }
            } else {
                tvStockWarning.visibility = android.view.View.GONE
            }

            btnCartPlus.setOnClickListener {
                onIncrease(holder.adapterPosition)
            }

            btnCartMinus.setOnClickListener {
                onDecrease(holder.adapterPosition)
            }
        }
    }

    override fun getItemCount() = items.size

    fun updateList(newList: List<SaleEntity>) {
        val diffCallback = object : DiffUtil.Callback() {
            override fun getOldListSize() = items.size
            override fun getNewListSize() = newList.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int) = items[oldPos].productId == newList[newPos].productId
            override fun areContentsTheSame(oldPos: Int, newPos: Int) = items[oldPos] == newList[newPos]
        }
        val diffResult = DiffUtil.calculateDiff(diffCallback)
        items.clear()
        items.addAll(newList)
        diffResult.dispatchUpdatesTo(this)
    }
}

