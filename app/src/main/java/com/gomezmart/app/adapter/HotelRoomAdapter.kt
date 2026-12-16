package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.databinding.ItemFloorHeaderBinding
import com.gomezmart.app.databinding.ItemHotelRoomBinding
import java.io.File
import java.util.Locale
import com.gomezmart.app.util.tr

data class RoomListItem(
    val entity: HotelRoomEntity,
    val hasPendingFailure: Boolean = false,
    val hasReservation: Boolean = false,
    val failureDescription: String? = null,
    val pendingDebt: Double = 0.0
)

sealed class RoomListType {
    data class Header(val floor: Int) : RoomListType()
    data class Room(val data: RoomListItem) : RoomListType()
}

class HotelRoomAdapter(
    private val onAction: (HotelRoomEntity) -> Unit,
    private val onSecondAction: ((HotelRoomEntity) -> Unit)? = null,
    private val onThirdAction: ((HotelRoomEntity) -> Unit)? = null,
    private val onPhotoClick: ((HotelRoomEntity) -> Unit)? = null,
    private val isCollaborator: Boolean = false,
    private val onCardClick: (HotelRoomEntity, Boolean, Boolean) -> Unit // Entidad, falla, reserva
) : ListAdapter<RoomListType, RecyclerView.ViewHolder>(DiffCallback) {

    private companion object {
        const val TYPE_HEADER = 0
        const val TYPE_ROOM = 1
    }

    class RoomViewHolder(val binding: ItemHotelRoomBinding) : RecyclerView.ViewHolder(binding.root)
    class HeaderViewHolder(val binding: ItemFloorHeaderBinding) : RecyclerView.ViewHolder(binding.root)

    override fun getItemViewType(position: Int): Int {
        return when (getItem(position)) {
            is RoomListType.Header -> TYPE_HEADER
            is RoomListType.Room -> TYPE_ROOM
        }
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
        val inflater = LayoutInflater.from(parent.context)
        return when (viewType) {
            TYPE_HEADER -> HeaderViewHolder(ItemFloorHeaderBinding.inflate(inflater, parent, false))
            else -> RoomViewHolder(ItemHotelRoomBinding.inflate(inflater, parent, false))
        }
    }

    private var startOfTodayMs: Long = computeStartOfToday()

    private fun computeStartOfToday(): Long {
        return java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis
    }

    override fun submitList(list: List<RoomListType>?) {
        startOfTodayMs = computeStartOfToday()
        super.submitList(list)
    }

    override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
        val item = getItem(position)
        if (holder is HeaderViewHolder && item is RoomListType.Header) {
            holder.binding.tvFloorHeader.text = tr(R.string.c_piso, item.floor)
        } else if (holder is RoomViewHolder && item is RoomListType.Room) {
            val roomData = item.data
            val room = roomData.entity
            with(holder.binding) {
                val needsCleaning = room.lastCleaned < startOfTodayMs

                // --- Lógica Unificada de Alertas en el Título ---
                val statusText = StringBuilder("Habitación ${room.number}")
                var titleColor = root.context.getColor(R.color.slate_900)

                if (roomData.hasPendingFailure) {
                    statusText.append(" 🛠️ (!)")
                    titleColor = root.context.getColor(R.color.red_600)
                } else if (needsCleaning || room.status == "DIRTY" || room.status == "MAINTENANCE") {
                    statusText.append(" 🧹 (!)")
                    titleColor = root.context.getColor(R.color.orange_600)
                } else if (room.status == "OCCUPIED") {
                    titleColor = root.context.getColor(R.color.emerald_600)
                }

                tvRoomNumber.text = statusText.toString()
                tvRoomNumber.setTextColor(titleColor)

                tvRoomType.text = room.type
                tvRoomPrice.text = com.gomezmart.app.util.CurrencyManager.format(room.baseRate, root.context)

                val emoji = when (room.type.uppercase()) {
                    "SIMPLE" -> "🛏️"
                    "DOBLE" -> "👥"
                    "MATRIMONIAL" -> "❤️"
                    "SUITE" -> "🌟"
                    else -> "🏢"
                }
                tvRoomEmoji.text = emoji

                val localFile = room.photoPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                val remoteUrl = room.photoUrl?.takeIf { it.isNotBlank() }
                val photoModel: Any? = localFile ?: remoteUrl

                if (photoModel != null) {
                    ivRoomThumb.visibility = View.VISIBLE
                    tvRoomEmoji.visibility = View.GONE
                    tvRoomPhotoBadge.visibility = View.GONE
                    Glide.with(root.context).load(photoModel).centerCrop().into(ivRoomThumb)
                } else {
                    Glide.with(root.context).clear(ivRoomThumb)
                    ivRoomThumb.visibility = View.GONE
                    tvRoomEmoji.visibility = View.VISIBLE
                    tvRoomPhotoBadge.visibility = if (!isCollaborator && onPhotoClick != null) View.VISIBLE else View.GONE
                }

                val handlePhotoTap = View.OnClickListener {
                    if (!isCollaborator && onPhotoClick != null) {
                        onPhotoClick.invoke(room)
                    } else {
                        onCardClick(room, roomData.hasPendingFailure, roomData.hasReservation)
                    }
                }
                cardRoomThumb.setOnClickListener(handlePhotoTap)
                tvRoomPhotoBadge.setOnClickListener(handlePhotoTap)

                // Barra lateral indicadora de estado
                val indicatorColor = when {
                    roomData.hasPendingFailure -> root.context.getColor(R.color.red_600)
                    room.status == "OCCUPIED" -> root.context.getColor(R.color.red_500)
                    room.status == "DIRTY" || room.status == "MAINTENANCE" || needsCleaning -> root.context.getColor(R.color.orange_500)
                    roomData.hasReservation || room.status == "RESERVED" -> root.context.getColor(R.color.sky_600)
                    else -> root.context.getColor(R.color.emerald_500)
                }
                viewStatusIndicator.setBackgroundColor(indicatorColor)

                // Botón Reparado (🛠️)
                if (roomData.hasPendingFailure) {
                    btnThirdAction.text = tr(R.string.c_reparado)
                    btnThirdAction.visibility = View.VISIBLE
                    btnThirdAction.setBackgroundColor(root.context.getColor(R.color.sky_50))
                    btnThirdAction.setTextColor(root.context.getColor(R.color.sky_600))
                    btnThirdAction.setOnClickListener { onThirdAction?.invoke(room) }
                } else {
                    btnThirdAction.visibility = View.GONE
                    btnThirdAction.setOnClickListener(null)
                }

                when (com.gomezmart.app.util.HotelRoomMarketplaceReadiness.normalizeRoomStatus(room.status)) {
                    "FREE" -> {
                        if (roomData.hasReservation) {
                            chipRoomStatus.text = tr(R.string.c_reservada)
                            chipRoomStatus.setChipBackgroundColorResource(R.color.sky_600)
                            chipRoomStatus.setTextColor(root.context.getColor(R.color.white))

                            btnRoomAction.text = tr(R.string.c_reservada_2)
                            btnRoomAction.icon = null
                            btnRoomAction.setBackgroundColor(root.context.getColor(R.color.slate_100))
                            btnRoomAction.setTextColor(root.context.getColor(R.color.slate_400))
                            btnRoomAction.isEnabled = false
                        } else {
                            chipRoomStatus.text = tr(R.string.c_libre)
                            chipRoomStatus.setChipBackgroundColorResource(R.color.emerald_50)
                            chipRoomStatus.setTextColor(root.context.getColor(R.color.emerald_600))

                            btnRoomAction.text = tr(R.string.c_hospedar)
                            btnRoomAction.setIconResource(android.R.drawable.ic_input_add)
                            btnRoomAction.setBackgroundColor(root.context.getColor(R.color.emerald_50))
                            btnRoomAction.setTextColor(root.context.getColor(R.color.emerald_600))
                            btnRoomAction.setIconTintResource(R.color.emerald_600)
                            btnRoomAction.isEnabled = true
                        }

                        if (needsCleaning) {
                            btnSecondAction.text = tr(R.string.c_aseado)
                            btnSecondAction.visibility = View.VISIBLE
                            btnSecondAction.setBackgroundColor(root.context.getColor(R.color.orange_50))
                            btnSecondAction.setTextColor(root.context.getColor(R.color.orange_600))
                            btnSecondAction.setOnClickListener { onSecondAction?.invoke(room) }
                        } else {
                            btnSecondAction.visibility = View.GONE
                            btnSecondAction.setOnClickListener(null)
                        }
                    }
                    "OCCUPIED" -> {
                        if (roomData.pendingDebt > 0.01) {
                            chipRoomStatus.text = tr(R.string.c_debe, com.gomezmart.app.util.CurrencyManager.format(roomData.pendingDebt, root.context))
                            chipRoomStatus.setChipBackgroundColorResource(R.color.red_600)
                            chipRoomStatus.setTextColor(root.context.getColor(R.color.white))
                        } else {
                            chipRoomStatus.text = tr(R.string.c_ocupada)
                            chipRoomStatus.setChipBackgroundColorResource(R.color.emerald_600)
                            chipRoomStatus.setTextColor(root.context.getColor(R.color.white))
                        }

                        btnRoomAction.text = tr(R.string.c_gestionar)
                        btnRoomAction.setIconResource(android.R.drawable.ic_menu_manage)
                        btnRoomAction.setBackgroundColor(root.context.getColor(R.color.vibrant_purple))
                        btnRoomAction.setTextColor(root.context.getColor(R.color.white))
                        btnRoomAction.setIconTintResource(R.color.white)
                        btnRoomAction.isEnabled = true

                        if (needsCleaning) {
                            btnSecondAction.text = tr(R.string.c_aseado)
                            btnSecondAction.visibility = View.VISIBLE
                            btnSecondAction.setBackgroundColor(root.context.getColor(R.color.orange_50))
                            btnSecondAction.setTextColor(root.context.getColor(R.color.orange_600))
                            btnSecondAction.setOnClickListener { onSecondAction?.invoke(room) }
                        } else {
                            btnSecondAction.visibility = View.GONE
                            btnSecondAction.setOnClickListener(null)
                        }
                    }
                    "DIRTY", "MAINTENANCE" -> {
                        val statusLabel = if (room.status == "DIRTY") "SUCIA" else "POR ASEAR"
                        val statusColor = if (room.status == "DIRTY") R.color.orange_600 else R.color.vibrant_purple

                        chipRoomStatus.text = statusLabel
                        chipRoomStatus.setChipBackgroundColorResource(statusColor)
                        chipRoomStatus.setTextColor(root.context.getColor(R.color.white))

                        btnRoomAction.text = tr(R.string.c_hospedar)
                        btnRoomAction.setIconResource(android.R.drawable.ic_input_add)
                        btnRoomAction.setBackgroundColor(root.context.getColor(R.color.emerald_50))
                        btnRoomAction.setTextColor(root.context.getColor(R.color.emerald_600))
                        btnRoomAction.setIconTintResource(R.color.emerald_600)
                        btnRoomAction.isEnabled = true

                        btnSecondAction.text = tr(R.string.c_aseado)
                        btnSecondAction.visibility = View.VISIBLE
                        btnSecondAction.setBackgroundColor(root.context.getColor(R.color.orange_50))
                        btnSecondAction.setTextColor(root.context.getColor(R.color.orange_600))
                        btnSecondAction.setOnClickListener { onSecondAction?.invoke(room) }
                    }
                    "RESERVED" -> {
                        chipRoomStatus.text = tr(R.string.c_reservada)
                        chipRoomStatus.setChipBackgroundColorResource(R.color.sky_600)
                        chipRoomStatus.setTextColor(root.context.getColor(R.color.white))

                        btnRoomAction.text = tr(R.string.c_hospedar)
                        btnRoomAction.setIconResource(android.R.drawable.ic_input_add)
                        btnRoomAction.setBackgroundColor(root.context.getColor(R.color.emerald_50))
                        btnRoomAction.setTextColor(root.context.getColor(R.color.emerald_600))
                        btnRoomAction.setIconTintResource(R.color.emerald_600)
                        btnRoomAction.isEnabled = true

                        btnSecondAction.visibility = View.GONE
                        btnSecondAction.setOnClickListener(null)
                    }
                }
                btnRoomAction.setOnClickListener { onAction(room) }
                root.setOnClickListener { onCardClick(room, roomData.hasPendingFailure, roomData.hasReservation) }
            }
        }
    }

    object DiffCallback : DiffUtil.ItemCallback<RoomListType>() {
        override fun areItemsTheSame(oldItem: RoomListType, newItem: RoomListType): Boolean {
            return if (oldItem is RoomListType.Header && newItem is RoomListType.Header) oldItem.floor == newItem.floor
            else if (oldItem is RoomListType.Room && newItem is RoomListType.Room) oldItem.data.entity.id == newItem.data.entity.id
            else false
        }
        override fun areContentsTheSame(oldItem: RoomListType, newItem: RoomListType) = oldItem == newItem
    }
}
