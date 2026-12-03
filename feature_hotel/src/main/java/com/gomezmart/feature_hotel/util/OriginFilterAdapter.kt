package com.gomezmart.feature_hotel.util

import android.content.Context
import android.widget.ArrayAdapter
import android.widget.Filter

/** Adaptador de procedencias que busca sin importar tildes ni mayúsculas, en cualquier parte del texto. */
class OriginFilterAdapter(
    context: Context,
    private val allItems: List<String>
) : ArrayAdapter<String>(context, android.R.layout.simple_list_item_1, ArrayList(allItems)) {

    private val filter = object : Filter() {
        override fun performFiltering(constraint: CharSequence?): FilterResults {
            val q = GuestOriginCatalog.key(constraint?.toString().orEmpty())
            val result = if (q.isEmpty()) allItems else {
                val keyed = allItems.map { it to GuestOriginCatalog.key(it) }
                keyed.filter { it.second.startsWith(q) }.map { it.first } +
                    keyed.filter { !it.second.startsWith(q) && it.second.contains(q) }.map { it.first }
            }
            return FilterResults().apply { values = result; count = result.size }
        }

        @Suppress("UNCHECKED_CAST")
        override fun publishResults(constraint: CharSequence?, results: FilterResults?) {
            clear()
            addAll((results?.values as? List<String>).orEmpty())
            notifyDataSetChanged()
        }
    }

    override fun getFilter(): Filter = filter
}
