package com.gomezmart.app.dialog

import android.app.Activity
import android.app.Dialog
import android.graphics.drawable.Drawable
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.R
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.view.ZoomableImageView
import com.gomezmart.app.util.tr

object StoreFullScreenGalleryDialog {

    fun show(activity: Activity, urls: List<String>, initialPosition: Int = 0) {
        if (activity.isFinishing || activity.isDestroyed || urls.isEmpty()) return

        val total = urls.size
        val startPos = initialPosition.coerceIn(0, total - 1)

        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = activity.layoutInflater.inflate(R.layout.dialog_full_screen_image, null)
        dialog.setContentView(view)

        val vpGallery = view.findViewById<ViewPager2>(R.id.vpFullScreenGallery)
        val ivFull = view.findViewById<ImageView>(R.id.ivFullScreenPhoto)
        val pbFull = view.findViewById<ProgressBar>(R.id.pbFullScreenPhoto)
        val tvCounter = view.findViewById<TextView>(R.id.tvFullScreenPhotoCounter)
        val btnClose = view.findViewById<View>(R.id.btnCloseFullScreenPhoto)

        btnClose.setOnClickListener { dialog.dismiss() }

        if (total == 1) {
            vpGallery.visibility = View.GONE
            ivFull.visibility = View.VISIBLE
            tvCounter.visibility = View.GONE
            pbFull.visibility = View.VISIBLE
            Glide.with(activity)
                .load(ProductCardVisualHelper.resolveModel(urls[0], urls[0]))
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(
                        e: GlideException?,
                        model: Any?,
                        target: Target<Drawable>,
                        isFirstResource: Boolean
                    ): Boolean {
                        pbFull.visibility = View.GONE
                        Toast.makeText(activity, tr(R.string.c_no_se_pudo_cargar_la_foto), Toast.LENGTH_SHORT).show()
                        return false
                    }

                    override fun onResourceReady(
                        resource: Drawable,
                        model: Any,
                        target: Target<Drawable>?,
                        dataSource: DataSource,
                        isFirstResource: Boolean
                    ): Boolean {
                        pbFull.visibility = View.GONE
                        return false
                    }
                })
                .into(ivFull)
        } else {
            vpGallery.visibility = View.VISIBLE
            ivFull.visibility = View.GONE
            pbFull.visibility = View.GONE
            tvCounter.visibility = View.VISIBLE
            tvCounter.text = "${startPos + 1} / $total"

            val galleryAdapter = object : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
                inner class Holder(v: View) : RecyclerView.ViewHolder(v)

                override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
                    // Zoom por pellizco / doble toque en cada foto de la galería.
                    val iv = ZoomableImageView(parent.context).apply {
                        layoutParams = ViewGroup.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    }
                    return Holder(iv)
                }

                override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
                    val iv = holder.itemView as ZoomableImageView
                    Glide.with(holder.itemView)
                        .load(ProductCardVisualHelper.resolveModel(urls[position], urls[position]))
                        .error(R.drawable.gomezmart_icon)
                        .into(iv)
                }

                override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
                    (holder.itemView as? ZoomableImageView)?.resetZoom()
                }

                override fun getItemCount() = urls.size
            }

            vpGallery.adapter = galleryAdapter
            vpGallery.offscreenPageLimit = 1
            vpGallery.setCurrentItem(startPos, false)

            vpGallery.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    tvCounter.text = "${position + 1} / $total"
                }
            })
        }

        dialog.show()
    }
}
