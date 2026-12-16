package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.CalculationEntity
import com.gomezmart.app.databinding.ItemHistorialBinding
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class HistorialAdapter(
    private var items: List<CalculationEntity>,
    private val onShare: (CalculationEntity) -> Unit,
    private val onLongClick: (CalculationEntity) -> Unit
) : RecyclerView.Adapter<HistorialAdapter.ViewHolder>() {

    class ViewHolder(val binding: ItemHistorialBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val binding = ItemHistorialBinding.inflate(
            LayoutInflater.from(parent.context), parent, false
        )
        return ViewHolder(binding)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        with(holder.binding) {
            tvHistorialNombre.text = item.nombre
            tvHistorialCategoria.text = item.categoria
            tvHistorialPrecio.text = com.gomezmart.app.util.CurrencyManager.format(item.precioSugerido, root.context)
            tvHistorialUnidades.text = tr(com.gomezmart.app.R.string.c_uds, item.unidades)
            
            val sdf = SimpleDateFormat("dd/MM/yyyy HH:mm", Locale.getDefault())
            tvHistorialFecha.text = sdf.format(Date(item.timestamp))

            btnShareTicket.setOnClickListener {
                onShare(item)
            }

            root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }

    override fun getItemCount() = items.size

    fun updateList(newList: List<CalculationEntity>) {
        items = newList
        notifyDataSetChanged()
    }
}

