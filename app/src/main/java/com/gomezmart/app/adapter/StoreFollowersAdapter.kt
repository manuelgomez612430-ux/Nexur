package com.gomezmart.app.adapter

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.RecyclerView
import com.gomezmart.app.data.StoreFollower
import com.gomezmart.app.databinding.ItemStoreFollowerBinding
import com.gomezmart.app.util.GlideHelper
import com.google.firebase.auth.FirebaseAuth
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class StoreFollowersAdapter : RecyclerView.Adapter<StoreFollowersAdapter.ViewHolder>() {

    private var items = listOf<StoreFollower>()

    fun updateData(newList: List<StoreFollower>) {
        if (items == newList) return
        val diffCallback = object : DiffUtil.Callback() {
            override fun getOldListSize(): Int = items.size
            override fun getNewListSize(): Int = newList.size
            override fun areItemsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos].uid == newList[newPos].uid
            override fun areContentsTheSame(oldPos: Int, newPos: Int): Boolean = items[oldPos] == newList[newPos]
        }
        val diffResult = DiffUtil.calculateDiff(diffCallback)
        items = newList
        diffResult.dispatchUpdatesTo(this)
    }

    class ViewHolder(val b: ItemStoreFollowerBinding) : RecyclerView.ViewHolder(b.root)

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(
        ItemStoreFollowerBinding.inflate(LayoutInflater.from(parent.context), parent, false)
    )

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val item = items[position]
        val myUid = FirebaseAuth.getInstance().currentUser?.uid
        with(holder.b) {
            val displayName = item.name.ifBlank { "Usuario GoMezMart" }
            tvFollowerName.text = displayName
            tvFollowerInitial.text = displayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"
            tvFollowerSelfBadge.visibility = if (myUid != null && item.uid == myUid) View.VISIBLE else View.GONE
            val sdf = SimpleDateFormat("dd MMM yyyy", Locale.forLanguageTag("es-PE"))
            tvFollowerSince.text = if (item.followedAt > 0) "Sigue desde ${sdf.format(Date(item.followedAt))}" else tr(com.gomezmart.app.R.string.c_sigue_esta_tienda)
            GlideHelper.loadUserAvatar(
                context = ivFollowerPhoto.context,
                rawUrl = item.photoUrl,
                imageView = ivFollowerPhoto,
                fallbackInitialView = tvFollowerInitial
            )
        }
    }

    override fun getItemCount() = items.size
}
