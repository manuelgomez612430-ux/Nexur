package com.gomezmart.app.adapter

import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.util.ProductCardVisualHelper
import com.gomezmart.app.util.tr

/** Páginas del carrusel de fotos (1 a 3) del detalle de producto. */
class ProductDetailGalleryAdapter(
    private val onPhotoClick: (position: Int) -> Unit
) : ListAdapter<String, ProductDetailGalleryAdapter.Holder>(DIFF) {

    class Holder(val imageView: ImageView) : RecyclerView.ViewHolder(imageView)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): Holder {
        val iv = ImageView(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.FIT_CENTER
            setBackgroundColor(ProductCardVisualHelper.LEGACY_BACKGROUND)
            contentDescription = tr(com.gomezmart.app.R.string.c_foto_del_producto)
        }
        return Holder(iv)
    }

    override fun onBindViewHolder(holder: Holder, position: Int) {
        val url = getItem(position)
        ProductCardVisualHelper.loadProductImage(holder.imageView, ProductCardVisualHelper.resolveModel(url, url))
        holder.imageView.setOnClickListener {
            val pos = currentList.indexOf(url)
            if (pos >= 0) onPhotoClick(pos)
        }
    }

    companion object {
        private val DIFF = object : DiffUtil.ItemCallback<String>() {
            override fun areItemsTheSame(oldItem: String, newItem: String) = oldItem == newItem
            override fun areContentsTheSame(oldItem: String, newItem: String) = oldItem == newItem
        }
    }
}
