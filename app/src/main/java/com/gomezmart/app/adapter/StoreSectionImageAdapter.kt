package com.gomezmart.app.adapter

import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.gomezmart.app.util.GlideHelper
import java.io.File

class StoreSectionImageAdapter(
    private val urls: List<String>,
    private val onImageClick: ((Int) -> Unit)? = null
) : RecyclerView.Adapter<StoreSectionImageAdapter.ViewHolder>() {

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val iv = view as ImageView
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val iv = ImageView(parent.context).apply {
            layoutParams = ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
            scaleType = ImageView.ScaleType.CENTER_CROP
        }
        return ViewHolder(iv)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val url = urls[position]
        val context = holder.itemView.context
        val raw = url.trim()
        val filename = raw.substringAfterLast("/")
        val candidateFile = if (raw.isNotEmpty() && !raw.startsWith("http")) File(raw) else null
        val filesDir = context.filesDir
        val candidateInFiles = File(filesDir, filename)
        val candidateSecInFiles = File(filesDir, "sec_$filename")
        val localResolved = when {
            candidateFile?.exists() == true -> candidateFile
            candidateInFiles.exists() -> candidateInFiles
            candidateSecInFiles.exists() -> candidateSecInFiles
            else -> null
        }

        Glide.with(context)
            .load(localResolved ?: raw)
            .apply(GlideHelper.getOptions(context))
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .into(holder.iv)

        holder.iv.setOnClickListener {
            onImageClick?.invoke(position)
        }
    }

    override fun getItemCount() = urls.size
}
