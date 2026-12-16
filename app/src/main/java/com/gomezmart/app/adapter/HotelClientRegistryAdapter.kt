package com.gomezmart.app.adapter

import android.content.res.ColorStateList
import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.HotelClientEntity
import com.gomezmart.app.databinding.ItemHotelClientRegistryBinding
import com.gomezmart.app.util.CurrencyManager
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

data class ClientRegistryRow(
    val rowId: String,
    val client: HotelClientEntity,
    val bookingId: String? = null,
    val isStayBookRow: Boolean = false,
    val displayMeta: String,
    val badgeText: String,
    val badgeHighlightMoney: Boolean = false,
    val dateTimestamp: Long,
    val totalSpent: Double,
    val stayRoomLabel: String = "",
    val stayNights: Int = 0
)

class HotelClientRegistryAdapter(
    private val onClick: (ClientRegistryRow) -> Unit,
    private val onLongClick: (ClientRegistryRow) -> Unit
) : ListAdapter<ClientRegistryRow, HotelClientRegistryAdapter.ViewHolder>(DiffCallback) {

    private val shortDateFormat = SimpleDateFormat("dd MMM", Locale("es", "PE"))

    class ViewHolder(val binding: ItemHotelClientRegistryBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(
            ItemHotelClientRegistryBinding.inflate(
                LayoutInflater.from(parent.context),
                parent,
                false
            )
        )
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        val ctx = holder.binding.root.context
        with(holder.binding) {
            tvClientInitials.text = extractInitials(item.client.name)
            tvClientName.text = item.client.name.ifBlank { "Sin nombre" }
            tvClientMeta.text = item.displayMeta

            when (item.client.clientTag.uppercase(Locale.ROOT)) {
                "VIP" -> {
                    tvClientTagBadge.visibility = View.VISIBLE
                    tvClientTagBadge.text = tr(com.gomezmart.app.R.string.c_vip)
                    tvClientTagBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                    tvClientTagBadge.setTextColor(Color.parseColor("#B45309"))
                    tvClientInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                    tvClientInitials.setTextColor(Color.parseColor("#B45309"))
                    cardClientRow.strokeColor = Color.parseColor("#FDE68A")
                }
                "ALERT" -> {
                    tvClientTagBadge.visibility = View.VISIBLE
                    tvClientTagBadge.text = tr(com.gomezmart.app.R.string.c_alerta)
                    tvClientTagBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                    tvClientTagBadge.setTextColor(Color.parseColor("#DC2626"))
                    tvClientInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEE2E2"))
                    tvClientInitials.setTextColor(Color.parseColor("#DC2626"))
                    cardClientRow.strokeColor = Color.parseColor("#FCA5A5")
                }
                else -> {
                    tvClientTagBadge.visibility = View.GONE
                    tvClientInitials.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
                    tvClientInitials.setTextColor(Color.parseColor("#5B21B6"))
                    cardClientRow.strokeColor = Color.parseColor("#E2E8F0")
                }
            }

            if (item.badgeHighlightMoney) {
                tvClientBadge.text = CurrencyManager.format(item.totalSpent, ctx)
                tvClientBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))
                tvClientBadge.setTextColor(Color.parseColor("#059669"))
            } else {
                tvClientBadge.text = item.badgeText
                tvClientBadge.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#F3E8FF"))
                tvClientBadge.setTextColor(Color.parseColor("#6D28D9"))
            }

            tvClientDate.text = if (item.dateTimestamp > 0L) {
                shortDateFormat.format(Date(item.dateTimestamp)).replace(".", "")
            } else {
                "Manual"
            }

            root.setOnClickListener { onClick(item) }
            root.setOnLongClickListener {
                onLongClick(item)
                true
            }
        }
    }

    private fun extractInitials(name: String): String {
        val parts = name.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        return when {
            parts.isEmpty() -> "?"
            parts.size == 1 -> parts[0].take(2).uppercase()
            else -> "${parts[0].first()}${parts[1].first()}".uppercase()
        }
    }

    object DiffCallback : DiffUtil.ItemCallback<ClientRegistryRow>() {
        override fun areItemsTheSame(oldItem: ClientRegistryRow, newItem: ClientRegistryRow): Boolean {
            return oldItem.rowId == newItem.rowId
        }

        override fun areContentsTheSame(oldItem: ClientRegistryRow, newItem: ClientRegistryRow): Boolean {
            return oldItem == newItem
        }
    }
}
