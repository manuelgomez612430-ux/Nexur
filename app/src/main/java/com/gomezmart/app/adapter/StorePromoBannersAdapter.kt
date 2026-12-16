package com.gomezmart.app.adapter

import android.graphics.Color
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.LinearLayout
import android.widget.TextView
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.gomezmart.app.R
import com.gomezmart.app.data.StorePromoBanner
import com.gomezmart.app.util.tr

class StorePromoBannersAdapter(
    private val onPromoClick: (StorePromoBanner) -> Unit,
    private val onEditPromo: (StorePromoBanner) -> Unit,
    private val onDeletePromo: (StorePromoBanner) -> Unit
) : RecyclerView.Adapter<StorePromoBannersAdapter.ViewHolder>() {

    private var promos: List<StorePromoBanner> = emptyList()
    private var isEditMode: Boolean = false

    fun submitList(newPromos: List<StorePromoBanner>, editMode: Boolean) {
        promos = newPromos
        isEditMode = editMode
        notifyDataSetChanged()
    }

    class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
        val cardRoot: MaterialCardView = view.findViewById(R.id.cardPromoRoot)
        val cardBadge: MaterialCardView = view.findViewById(R.id.cardPromoBadge)
        val tvBadge: TextView = view.findViewById(R.id.tvPromoBadge)
        val tvExpires: TextView = view.findViewById(R.id.tvPromoExpires)
        val tvTitle: TextView = view.findViewById(R.id.tvPromoTitle)
        val tvSubtitle: TextView = view.findViewById(R.id.tvPromoSubtitle)
        val tvActionHint: TextView = view.findViewById(R.id.tvPromoActionHint)
        val layoutEditorActions: LinearLayout = view.findViewById(R.id.layoutPromoEditorActions)
        val btnEdit: MaterialButton = view.findViewById(R.id.btnEditPromo)
        val btnDelete: MaterialButton = view.findViewById(R.id.btnDeletePromo)
    }

    override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
        val v = LayoutInflater.from(parent.context).inflate(R.layout.item_store_promo_banner, parent, false)
        return ViewHolder(v)
    }

    override fun onBindViewHolder(holder: ViewHolder, position: Int) {
        val promo = promos[position]
        val (bgHex, strokeHex, badgeHex, actionHex) = when (promo.accentStyle) {
            StorePromoBanner.ACCENT_EMERALD -> listOf("#ECFDF5", "#A7F3D0", "#059669", "#047857")
            StorePromoBanner.ACCENT_AMBER -> listOf("#FFFBEB", "#FDE68A", "#D97706", "#B45309")
            StorePromoBanner.ACCENT_ROSE -> listOf("#FFF1F2", "#FECDD3", "#E11D48", "#BE123C")
            else -> listOf("#F5F3FF", "#DDD6FE", "#7C3AED", "#6D28D9")
        }

        holder.cardRoot.setCardBackgroundColor(Color.parseColor(bgHex))
        holder.cardRoot.strokeColor = Color.parseColor(strokeHex)
        holder.cardBadge.setCardBackgroundColor(Color.parseColor(badgeHex))
        holder.tvBadge.text = promo.badgeText.ifBlank { "OFERTA" }.uppercase()
        holder.tvTitle.text = promo.title
        holder.tvSubtitle.text = promo.subtitle
        holder.tvSubtitle.visibility = if (promo.subtitle.isBlank()) View.GONE else View.VISIBLE
        holder.tvExpires.text = promo.expiresLabel
        holder.tvExpires.visibility = if (promo.expiresLabel.isBlank()) View.GONE else View.VISIBLE

        holder.tvActionHint.setTextColor(Color.parseColor(actionHex))
        val hasLink = promo.linkedCategory.isNotBlank() || promo.linkedProductId.isNotBlank()
        holder.tvActionHint.text = when {
            promo.linkedProductId.isNotBlank() -> "Ver producto promocionado →"
            promo.linkedCategory.isNotBlank() -> "Ver ${promo.linkedCategory} →"
            else -> tr(R.string.c_ver_en_catalogo)
        }
        holder.tvActionHint.visibility = if (!isEditMode && (hasLink || true)) View.VISIBLE else View.GONE

        holder.layoutEditorActions.visibility = if (isEditMode) View.VISIBLE else View.GONE
        holder.btnEdit.setOnClickListener { onEditPromo(promo) }
        holder.btnDelete.setOnClickListener { onDeletePromo(promo) }
        holder.cardRoot.setOnClickListener {
            if (isEditMode) onEditPromo(promo) else onPromoClick(promo)
        }
    }

    override fun getItemCount(): Int = promos.size
}
