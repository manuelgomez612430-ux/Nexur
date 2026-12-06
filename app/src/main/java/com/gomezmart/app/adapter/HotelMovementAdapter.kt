package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.databinding.ItemMovementMiniBinding
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class HotelMovementItem(
    val id: String,
    val type: String, // CHARGE, PAYMENT
    val concept: String,
    val amount: Double,
    val timestamp: Long,
    val photoUrl: String = "",
    val photoPath: String = ""
)

class HotelMovementAdapter : ListAdapter<HotelMovementItem, HotelMovementAdapter.ViewHolder>(DiffCallback) {

    class ViewHolder(val binding: ItemMovementMiniBinding) : RecyclerView.ViewHolder(binding.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        return ViewHolder(ItemMovementMiniBinding.inflate(LayoutInflater.from(parent.context), parent, false))
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = getItem(position)
        with(holder.binding) {
            tvMiniTitle.text = item.concept
            val sdf = SimpleDateFormat("dd MMM · hh:mm a", Locale("es", "PE"))
            tvMiniTime.text = sdf.format(Date(item.timestamp)).replace(".", "")

            val localFile = item.photoPath.trim().takeIf { it.isNotEmpty() }?.let { File(it) }?.takeIf { it.exists() }
            val photoSource: Any? = when {
                localFile != null -> localFile
                item.photoUrl.trim().isNotEmpty() -> item.photoUrl.trim()
                else -> null
            }

            if (item.type == "CHARGE") {
                tvMiniValue.text = "+ ${com.gomezmart.app.util.CurrencyManager.format(item.amount, root.context)}"
                tvMiniValue.setTextColor(root.context.getColor(R.color.red_600))
                if (photoSource != null) {
                    ivMiniIcon.visibility = View.GONE
                    ivMiniPhoto.visibility = View.VISIBLE
                    cardMiniIcon.setCardBackgroundColor(root.context.getColor(R.color.slate_100))
                    Glide.with(ivMiniPhoto.context)
                        .load(photoSource)
                        .centerCrop()
                        .placeholder(R.drawable.ic_launcher_foreground)
                        .error(android.R.drawable.ic_input_add)
                        .into(ivMiniPhoto)
                } else {
                    Glide.with(ivMiniPhoto.context).clear(ivMiniPhoto)
                    ivMiniPhoto.visibility = View.GONE
                    ivMiniIcon.visibility = View.VISIBLE
                    ivMiniIcon.setImageResource(android.R.drawable.ic_input_add)
                    cardMiniIcon.setCardBackgroundColor(root.context.getColor(R.color.orange_600))
                }
            } else {
                Glide.with(ivMiniPhoto.context).clear(ivMiniPhoto)
                ivMiniPhoto.visibility = View.GONE
                ivMiniIcon.visibility = View.VISIBLE
                tvMiniValue.text = "- ${com.gomezmart.app.util.CurrencyManager.format(item.amount, root.context)}"
                tvMiniValue.setTextColor(root.context.getColor(R.color.emerald_600))
                ivMiniIcon.setImageResource(android.R.drawable.ic_menu_send)
                cardMiniIcon.setCardBackgroundColor(root.context.getColor(R.color.emerald_600))
            }
        }
    }

    companion object DiffCallback : DiffUtil.ItemCallback<HotelMovementItem>() {
        override fun areItemsTheSame(oldItem: HotelMovementItem, newItem: HotelMovementItem) = oldItem.id == newItem.id
        override fun areContentsTheSame(oldItem: HotelMovementItem, newItem: HotelMovementItem) = oldItem == newItem
    }
}
