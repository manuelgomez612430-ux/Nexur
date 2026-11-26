package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ItemHotelGuestHistoryBinding
import java.util.Locale

data class GuestHistoryItem(
    val bookingId: String,
    val name: String,
    val doc: String,
    val origin: String,
    val nationality: String,
    val roomNumber: String,
    val floor: Int,
    val stayNights: Int,
    val extraCharges: Double,
    val totalAmount: Double,
    val timestamp: Long
)

class HotelGuestHistoryAdapter(
    private val onLongClick: (GuestHistoryItem) -> Unit
) : ListAdapter<GuestHistoryItem, HotelGuestHistoryAdapter.ViewHolder>(DiffCallback) {

    class ViewHolder(val binding: ItemHotelGuestHistoryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(ItemHotelGuestHistoryBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvGuestName.text = item.name
            tvGuestDoc.text = "Doc: ${item.doc}"
            tvRoomNumber.text = "Piso ${item.floor} - Hab ${item.roomNumber}"
            tvOrigin.text = if (item.origin.isNotEmpty()) item.origin else "-"
            tvStayDuration.text = "${item.stayNights} Noches"
            tvExtraCharges.text = com.gomezmart.app.util.CurrencyManager.format(item.extraCharges, root.context)
            tvTotalAmount.text = com.gomezmart.app.util.CurrencyManager.format(item.totalAmount, root.context)

            chipNationality.text = if (item.nationality == "FOREIGNER") "Extranjero" else "Nacional"
            
            root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }

    object DiffCallback : DiffUtil.ItemCallback<GuestHistoryItem>() {
        override fun areItemsTheSame(oldItem: GuestHistoryItem, newItem: GuestHistoryItem) = oldItem.bookingId == newItem.bookingId
        override fun areContentsTheSame(oldItem: GuestHistoryItem, newItem: GuestHistoryItem) = oldItem == newItem
    }
}
