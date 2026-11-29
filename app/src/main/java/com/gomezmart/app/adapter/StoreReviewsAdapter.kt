package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.gomezmart.app.R
import com.gomezmart.app.data.StoreReview
import com.gomezmart.app.databinding.ItemStoreReviewBinding
import com.gomezmart.app.util.GlideHelper
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class StoreReviewsAdapter(
    private val onEditReview: ((StoreReview) -> Unit)? = null,
    private val onReportReview: ((StoreReview) -> Unit)? = null
) : RecyclerView.Adapter<StoreReviewsAdapter.ViewHolder>() {

    private var items = listOf<StoreReview>()

    fun updateData(newList: List<StoreReview>) {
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

    class ViewHolder(val b: ItemStoreReviewBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemStoreReviewBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        with(holder.b) {
            tvReviewUserName.text = item.userName
            if (item.comment.isBlank()) {
                tvReviewComment.visibility = View.GONE
            } else {
                tvReviewComment.visibility = View.VISIBLE
                tvReviewComment.text = item.comment
            }
            val sdf = SimpleDateFormat("dd MMM yyyy", Locale.forLanguageTag("es-PE"))
            tvReviewDate.text = if (item.timestamp > 0) sdf.format(Date(item.timestamp)) else ""
            rbReviewStars.rating = item.rating.toFloat()
            if (!item.userPhotoUrl.isNullOrEmpty()) {
                Glide.with(ivReviewUserPhoto)
                    .load(item.userPhotoUrl)
                    .apply(GlideHelper.getOptions(ivReviewUserPhoto.context, showPlaceholder = false))
                    .circleCrop()
                    .into(ivReviewUserPhoto)
            } else {
                ivReviewUserPhoto.setImageResource(R.drawable.gomezmart_icon)
            }

            // Solo el autor puede editar su comentario; otros usuarios pueden reportarlo
            val currentUserId = FirebaseAuth.getInstance().currentUser?.uid
            val isOwnReview = currentUserId != null && item.userId == currentUserId
            if (isOwnReview && onEditReview != null) {
                btnEditReview.visibility = View.VISIBLE
                btnEditReview.setOnClickListener { onEditReview.invoke(item) }
            } else {
                btnEditReview.visibility = View.GONE
            }

            if (!isOwnReview && item.userId.isNotBlank() && onReportReview != null) {
                btnReportReview.visibility = View.VISIBLE
                btnReportReview.setOnClickListener { onReportReview.invoke(item) }
            } else {
                btnReportReview.visibility = View.GONE
            }
        }
    }

    override fun getItemCount() = items.size
}
