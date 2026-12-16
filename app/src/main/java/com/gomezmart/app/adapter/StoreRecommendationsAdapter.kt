package com.gomezmart.app.adapter

import android.graphics.drawable.Drawable
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.R
import com.gomezmart.app.data.StoreModel
import com.gomezmart.app.databinding.ItemStoreHorizontalBinding
import com.gomezmart.app.util.GlideHelper
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class StoreRecommendationsAdapter(
    private val onClick: (StoreModel) -> Unit
) : RecyclerView.Adapter<StoreRecommendationsAdapter.ViewHolder>() {

    private var items = listOf<StoreModel>()

    fun updateData(newList: List<StoreModel>) {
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

    class ViewHolder(val b: ItemStoreHorizontalBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemStoreHorizontalBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val s = items[position]
        with(holder.b) {
            val identity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                ownerPlanTier = s.ownerPlanTier,
                ownerPlanExpiresAt = s.ownerPlanExpiresAt,
                rawVerificationStatus = s.verificationStatus,
                rawIsVerified = s.isVerified,
                verificationGraceUntil = s.verificationGraceUntil
            )
            tvStoreNameSmall.text = s.name
            ivStoreVerifiedSmall.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
            ivStoreLogoVerifiedOverlay.visibility = View.GONE
            com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
                tvStorePlanBadgeSmall,
                identity.planTier,
                compact = true
            )
            com.gomezmart.app.util.UserPlanVisualHelper.applyStoreCardStroke(
                cardStoreHorizontal,
                identity.planTier,
                ContextCompat.getColor(root.context, R.color.marketplace_card_stroke)
            )
            if (identity.planTier.isPaidOrCourtesy) {
                com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                    avatarCard = cardStoreLogoSmall,
                    planTier = identity.planTier,
                    size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                    outerGoldRingView = viewStoreLogoSmallOuterRing,
                    customFrameId = s.logoFrameId
                )
            } else {
                val density = root.resources.displayMetrics.density
                com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(viewStoreLogoSmallOuterRing)
                viewStoreLogoSmallOuterRing.visibility = View.GONE
                cardStoreLogoSmall.strokeColor = ContextCompat.getColor(root.context, R.color.slate_200)
                cardStoreLogoSmall.strokeWidth = (1f * density).toInt()
            }
            tvStoreDateSmall.text = when (s.businessType.uppercase(Locale.ROOT)) {
                "HOTEL" -> "Hotelería"
                "LOANS" -> "Préstamos"
                else -> "Productos"
            }
            tvStoreRatingSmall.visibility = View.VISIBLE
            if (s.reviewCount > 0) {
                tvStoreRatingSmall.text = "★ ${String.format(Locale.US, "%.1f", s.averageRating)} (${s.reviewCount})"
                tvStoreRatingSmall.setBackgroundResource(R.drawable.bg_pill_amber_light)
                tvStoreRatingSmall.setTextColor(ContextCompat.getColor(root.context, R.color.amber_700))
            } else {
                tvStoreRatingSmall.text = tr(R.string.c_nuevo)
                tvStoreRatingSmall.setBackgroundResource(R.drawable.bg_pill_purple_light)
                tvStoreRatingSmall.setTextColor(ContextCompat.getColor(root.context, R.color.purple_700))
            }

            if (!s.logoUrl.isNullOrEmpty()) {
                pbStoreLogoSmallLoading.visibility = View.VISIBLE
                Glide.with(ivStoreLogoSmall.context)
                    .load(s.logoUrl)
                    .apply(GlideHelper.getOptions(ivStoreLogoSmall.context, showPlaceholder = false))
                    .override(120, 120)
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                            pbStoreLogoSmallLoading.visibility = View.GONE
                            return false
                        }
                        override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                            pbStoreLogoSmallLoading.visibility = View.GONE
                            return false
                        }
                    })
                    .into(ivStoreLogoSmall)
            } else {
                pbStoreLogoSmallLoading.visibility = View.GONE
            }

            root.setOnClickListener { onClick(s) }
        }
    }

    override fun onViewRecycled(holder: ViewHolder) {
        super.onViewRecycled(holder)
        com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(holder.b.viewStoreLogoSmallOuterRing)
    }

    override fun getItemCount() = items.size
}
