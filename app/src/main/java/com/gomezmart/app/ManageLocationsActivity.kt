package com.gomezmart.app

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.location.Geocoder
import android.os.Bundle
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.UserLocation
import com.gomezmart.app.databinding.ActivityManageLocationsBinding
import com.gomezmart.app.databinding.ItemUserLocationBinding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.util.*
import com.gomezmart.app.util.tr

class ManageLocationsActivity : BaseActivity() {

    private lateinit var binding: ActivityManageLocationsBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private lateinit var adapter: LocationsAdapter

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityManageLocationsBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para evitar obstrucción por la barra de estado
        applyWindowInsets(binding.appBarManageLocations, applyTop = true, applyBottom = false)

        binding.btnBackManageLocations.setOnClickListener { finish() }
        
        setupRecyclerView()
        loadLocations()

        binding.btnAddLocation.setOnClickListener {
            if (requireLoginForGuest(tr(R.string.c_guardar_direcciones_en_tu_cuenta))) return@setOnClickListener
            startActivity(Intent(this, AddLocationActivity::class.java))
        }
    }

    private fun setupRecyclerView() {
        adapter = LocationsAdapter(
            onSetPrimary = { setAsPrimaryLocation(it) },
            onDelete = { showDeleteConfirmation(it) }
        )
        binding.rvUserLocations.layoutManager = LinearLayoutManager(this)
        binding.rvUserLocations.adapter = adapter
    }

    private fun loadLocations() {
        if (isGuestUser()) return
        val userId = auth.currentUser?.uid ?: return
        db.collection("users").document(userId).collection("locations")
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener
                val list = snapshot.documents.mapNotNull { it.toObject(UserLocation::class.java) }
                // Prioridad absoluta a la ubicación por defecto al inicio de la lista
                val sortedList = list.sortedWith(
                    compareByDescending<UserLocation> { it.isDefault }
                        .thenByDescending { it.timestamp }
                )
                adapter.submitList(sortedList)
            }
    }

    private fun setAsPrimaryLocation(location: UserLocation) {
        if (isGuestUser()) return
        val userId = auth.currentUser?.uid ?: return

        lifecycleScope.launch {
            try {
                // 1. Marcar como por defecto en Firestore la seleccionada y desmarcar las demás
                val colRef = db.collection("users").document(userId).collection("locations")
                val allDocs = colRef.get().await()

                val batch = db.batch()
                for (doc in allDocs.documents) {
                    val isTarget = doc.id == location.id
                    batch.update(doc.reference, "isDefault", isTarget)
                }
                batch.commit().await()

                // 2. Geocodificar y sincronizar ubicación completa (país, región, ciudad, lat/lng) con BuyerPrefs
                val resolved = if (location.latitude != 0.0 || location.longitude != 0.0) {
                    com.gomezmart.app.util.AppLocationEngine.reverseGeocodeToLocation(
                        context = this@ManageLocationsActivity,
                        lat = location.latitude,
                        lng = location.longitude,
                        fallbackAddress = location.address,
                        accuracyMode = com.gomezmart.app.util.AppLocationEngine.ACCURACY_PRECISE,
                        source = com.gomezmart.app.util.AppLocationEngine.SOURCE_SAVED_ADDRESS
                    )
                } else {
                    com.gomezmart.app.util.AppLocationEngine.getCachedLocation(this@ManageLocationsActivity)
                        .copy(
                            address = location.address,
                            source = com.gomezmart.app.util.AppLocationEngine.SOURCE_SAVED_ADDRESS
                        )
                }

                // 3. Guardar atómicamente en BuyerPrefs para actualizar el Mercado inmediatamente
                com.gomezmart.app.util.AppLocationEngine.saveLocation(
                    this@ManageLocationsActivity,
                    resolved.copy(address = location.address.ifEmpty { resolved.address })
                )

                Toast.makeText(this@ManageLocationsActivity, tr(R.string.c_ubicacion_principal_establecida), Toast.LENGTH_SHORT).show()

            } catch (e: Exception) {
                Toast.makeText(this@ManageLocationsActivity, tr(R.string.c_error_al_actualizar_prioridad), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showDeleteConfirmation(location: UserLocation) {
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_ubicacion))
            .setMessage(tr(R.string.c_estas_seguro_de_eliminar, location.title))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                val userId = auth.currentUser?.uid ?: return@setPositiveButton
                db.collection("users").document(userId).collection("locations").document(location.id).delete()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    inner class LocationsAdapter(
        private val onSetPrimary: (UserLocation) -> Unit,
        private val onDelete: (UserLocation) -> Unit
    ) : RecyclerView.Adapter<LocationsAdapter.ViewHolder>() {
        private var items = listOf<UserLocation>()

        fun submitList(newItems: List<UserLocation>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemUserLocationBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            return ViewHolder(ItemUserLocationBinding.inflate(LayoutInflater.from(parent.context), parent, false))
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val item = items[position]
            with(holder.b) {
                tvLocationTitle.text = item.title
                tvLocationAddress.text = item.address
                
                if (item.reference.isNotEmpty()) {
                    tvLocationReference.visibility = View.VISIBLE
                    tvLocationReference.text = tr(R.string.c_ref_2, item.reference)
                } else {
                    tvLocationReference.visibility = View.GONE
                }

                if (item.isDefault) {
                    tvDefaultBadge.visibility = View.VISIBLE
                    btnSetPriority.visibility = View.GONE
                    cardLocationItem.strokeColor = Color.parseColor("#7C3AED")
                } else {
                    tvDefaultBadge.visibility = View.GONE
                    btnSetPriority.visibility = View.VISIBLE
                    cardLocationItem.strokeColor = Color.parseColor("#E2E8F0")
                }

                btnSetPriority.setOnClickListener { onSetPrimary(item) }
                root.setOnClickListener { onSetPrimary(item) }
                btnDeleteLocation.setOnClickListener { onDelete(item) }
            }
        }

        override fun getItemCount() = items.size
    }
}