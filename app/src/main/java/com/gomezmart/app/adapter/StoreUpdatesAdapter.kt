package com.gomezmart.app.adapter

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.StoreUpdate
import com.gomezmart.app.databinding.ItemStoreUpdateBinding
import com.gomezmart.app.util.GlideHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class StoreUpdatesAdapter(
    var fallbackStoreName: String = "",
    var fallbackStoreLogoUrl: String? = null,
    private val onClick: (StoreUpdate) -> Unit
) : RecyclerView.Adapter<StoreUpdatesAdapter.ViewHolder>() {

    private var items = listOf<StoreUpdate>()

    fun updateData(newList: List<StoreUpdate>) {
        if (items == newList) return
        val diffCallback = object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size
            override fun getNewListSize(): Int = newList.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos].id == newList[newPos].id
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos] == newList[newPos]
        }
        val diffResult = DiffUtil.calculateDiff(diffCallback)
        items = newList
        diffResult.dispatchUpdatesTo(this)
    }

    class ViewHolder(val b: ItemStoreUpdateBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemStoreUpdateBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        with(holder.b) {
            tvUpdateStoreName.text = item.storeName.ifBlank { fallbackStoreName }
            val sdf = SimpleDateFormat("dd MMM • HH:mm", Locale.forLanguageTag("es-PE"))
            tvUpdateTime.text = if (item.createdAt > 0) sdf.format(Date(item.createdAt)) else "Reciente"
            tvUpdateTitle.text = item.title
            tvUpdateMessage.text = item.message
            tvUpdateMessage.visibility = if (item.message.isBlank()) View.GONE else View.VISIBLE

            when (item.type) {
                "NEW_PRODUCT" -> {
                    tvUpdateTypeBadge.text = tr(R.string.c_producto)
                    tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                    tvUpdateTypeBadge.setTextColor(ContextCompat.getColor(root.context, R.color.emerald_700))
                }
                "PROMO" -> {
                    tvUpdateTypeBadge.text = tr(R.string.c_oferta)
                    tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvUpdateTypeBadge.setTextColor(Color.parseColor("#B45309"))
                }
                else -> {
                    tvUpdateTypeBadge.text = tr(R.string.c_anuncio)
                    tvUpdateTypeBadge.setBackgroundResource(R.drawable.bg_pill_purple_light)
                    tvUpdateTypeBadge.setTextColor(ContextCompat.getColor(root.context, R.color.purple_700))
                }
            }

            val logo = item.storeLogoUrl ?: fallbackStoreLogoUrl
            if (!logo.isNullOrBlank()) {
                Glide.with(ivUpdateStoreLogo)
                    .load(logo)
                    .apply(GlideHelper.getOptions(ivUpdateStoreLogo.context, showPlaceholder = false))
                    .circleCrop()
                    .into(ivUpdateStoreLogo)
            } else {
                ivUpdateStoreLogo.setImageResource(R.drawable.gomezmart_icon)
            }

            if (!item.imageUrl.isNullOrBlank()) {
                cardUpdateThumb.visibility = View.VISIBLE
                Glide.with(ivUpdateThumb)
                    .load(item.imageUrl)
                    .apply(GlideHelper.getOptions(ivUpdateThumb.context, showPlaceholder = false))
                    .centerCrop()
                    .into(ivUpdateThumb)
            } else {
                cardUpdateThumb.visibility = View.GONE
            }

            root.setOnClickListener { onClick(item) }
        }
    }

    override fun getItemCount() = items.size
}
