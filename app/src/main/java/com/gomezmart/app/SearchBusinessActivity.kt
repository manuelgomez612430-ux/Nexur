package com.gomezmart.app

import android.content.Intent
import android.graphics.drawable.Drawable
import android.os.Bundle
import android.util.Log
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.gomezmart.app.data.AppDatabase
import com.gomezmart.app.data.StoreModel
import com.gomezmart.app.databinding.ActivitySearchBusinessBinding
import com.gomezmart.app.databinding.ItemStoreBinding
import com.gomezmart.app.util.GlideHelper
import com.google.firebase.firestore.DocumentSnapshot
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext

class SearchBusinessActivity : BaseActivity() {

    private lateinit var binding: ActivitySearchBusinessBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private lateinit var adapter: SearchStoreAdapter
    private var allStores = mutableListOf<StoreModel>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchBusinessBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para evitar que la barra superior o lista sean tapadas por la barra de estado/navegación
        applyWindowInsets(binding.appBarSearchBusiness, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.rvBusinesses, applyTop = false, applyBottom = true)

        setupToolbar()
        setupRecyclerView()
        loadStores()
        
        binding.etSearchBusiness.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                adapter.filter(s.toString())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        binding.btnMyCollabsSearch.setOnClickListener {
            showCollaborationsDialog()
        }
    }

    private fun showCollaborationsDialog() {
        if (requireLoginForGuest("ver tus colaboraciones")) return
        lifecycleScope.launch {
            try {
                val email = auth.currentUser?.email?.lowercase() ?: return@launch
                val accessKeys = db.collection("access_keys")
                    .whereEqualTo("email", email)
                    .get().await()
                
                if (accessKeys.isEmpty) {
                    Toast.makeText(this@SearchBusinessActivity, "No tienes invitaciones activas", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                
                val items = accessKeys.documents.map { doc -> 
                    "${doc.getString("businessName")} (${doc.getString("role")})" 
                }.toTypedArray()
                
                AlertDialog.Builder(this@SearchBusinessActivity)
                    .setTitle("Mis Colaboraciones")
                    .setItems(items) { _, which ->
                        val doc = accessKeys.documents[which]
                        switchToCollaborativeEnvironment(
                            doc.getString("ownerId") ?: "", 
                            doc.getString("businessType") ?: "HOTEL"
                        )
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@SearchBusinessActivity, "Error al cargar colaboraciones", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun switchToCollaborativeEnvironment(ownerId: String, businessType: String) {
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        
        lifecycleScope.launch {
            try {
                // 1. Limpiar solo datos operativos del negocio para no perder chats ni directorio local
                withContext(Dispatchers.IO) {
                    AppDatabase.getDatabase(this@SearchBusinessActivity).systemMaintenanceDao().clearBusinessDataOnly()
                }
                
                // 2. Establecer nuevo entorno y rubro
                prefs.edit().apply {
                    putBoolean("is_collaborator_mode", true)
                    putString("collaborator_owner_id", ownerId)
                    putString("business_type", businessType)
                    apply()
                }
                
                // Asegurar que el rol en AppPrefs sea SELLER para entrar al dashboard corporativo
                getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
                    .putString("user_role", "SELLER").apply()

                Toast.makeText(this@SearchBusinessActivity, "Entorno de equipo activado ✨", Toast.LENGTH_SHORT).show()

                // 3. Ir a MainActivity reiniciando el stack
                val intent = Intent(this@SearchBusinessActivity, MainActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@SearchBusinessActivity, "Error al activar entorno", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun setupToolbar() {
        binding.toolbarSearch.setNavigationOnClickListener { finish() }
    }

    private fun setupRecyclerView() {
        adapter = SearchStoreAdapter { store -> showJoinDialog(store) }
        binding.rvBusinesses.layoutManager = LinearLayoutManager(this)
        binding.rvBusinesses.adapter = adapter
    }

    private fun loadStores() {
        binding.pbLoading.visibility = View.VISIBLE
        lifecycleScope.launch {
            try {
                val storesSnap = com.gomezmart.app.util.StoreSettingsAccess.publishedSettingsGroup(db)
                    .limit(200)
                    .get().await()

                allStores.clear()
                val userDocsMap = mutableMapOf<String, MutableList<DocumentSnapshot>>()
                for (doc in storesSnap.documents) {
                    val pathParts = doc.reference.path.split("/")
                    if (pathParts.size < 2) continue
                    val sId = pathParts[1]
                    userDocsMap.getOrPut(sId) { mutableListOf() }.add(doc)
                }

                val myUid = auth.currentUser?.uid ?: ""

                val dirUsersByUid = runCatching {
                    com.gomezmart.app.data.AppDatabase.getDatabase(this@SearchBusinessActivity)
                        .directoryUserDao().getAllUsersOnce("").associateBy { it.uid }
                }.getOrDefault(emptyMap())

                val legacyFrameHydrationCandidates = mutableListOf<StoreModel>()

                for ((sId, docs) in userDocsMap) {
                    if (sId == myUid) continue // No mostrar mi propio negocio
                    
                    val rubroDoc = docs.find { it.id != "business" }
                    val businessDoc = docs.find { it.id == "business" }
                    val mainDoc = rubroDoc ?: businessDoc ?: continue

                    val isOnline = mainDoc.get("is_online")
                    val isPublished = when (isOnline) {
                        is Boolean -> isOnline
                        is String -> isOnline.toBoolean()
                        else -> false
                    }
                    if (!isPublished) continue

                    val sName = mainDoc.getString("business_name") ?: continue
                    if (sName.equals("Mi Negocio", ignoreCase = true) || sName.isEmpty()) continue

                    val sAddr = mainDoc.getString("business_address") ?: "Sin dirección"
                    val sLogo = mainDoc.getString("business_logo_url") ?: mainDoc.getString("logoUrl") ?: mainDoc.getString("businessLogoUrl")
                    val bType = mainDoc.getString("business_type") ?: mainDoc.id
                    val ownerDir = dirUsersByUid[sId]
                    val resolved = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                        ownerPlanTier = mainDoc.getString("ownerPlanTier") ?: ownerDir?.planTier,
                        ownerPlanExpiresAt = (mainDoc.get("ownerPlanExpiresAt") as? Number)?.toLong() ?: ownerDir?.planExpiresAt ?: 0L,
                        rawVerificationStatus = mainDoc.getString("verificationStatus") ?: ownerDir?.verificationStatus,
                        rawIsVerified = ownerDir?.isVerified ?: com.gomezmart.app.util.ModerationReportHelper.isGroupVerified(docs, bType)
                    )

                    val remoteFrame = mainDoc.getString("business_logo_frame")?.trim().orEmpty()
                        .ifBlank { mainDoc.getString("logoFrameId")?.trim().orEmpty() }
                        .ifBlank { businessDoc?.getString("business_logo_frame")?.trim().orEmpty() }
                        .ifBlank {
                            docs.firstNotNullOfOrNull {
                                it.getString("business_logo_frame")?.trim()?.takeIf { f -> f.isNotBlank() }
                            }.orEmpty()
                        }
                    val cachedFrame = com.gomezmart.app.fragment.BuyerMarketplaceFragment.getCachedStoreLogoFrame(sId, bType)
                    val resolvedFrame = remoteFrame.ifBlank { cachedFrame.orEmpty() }
                    if (remoteFrame.isNotBlank()) {
                        com.gomezmart.app.fragment.BuyerMarketplaceFragment.updateCachedStoreLogoFrame(sId, bType, remoteFrame)
                    }

                    val storeModel = StoreModel(
                        id = sId,
                        name = sName,
                        address = sAddr,
                        logoUrl = sLogo,
                        businessType = bType,
                        isVerified = resolved.isOfficiallyVerified,
                        ownerPlanTier = resolved.planTier.rawCode,
                        ownerPlanExpiresAt = resolved.planExpiresAt,
                        verificationStatus = resolved.verificationStatus.rawCode,
                        logoFrameId = resolvedFrame
                    )
                    allStores.add(storeModel)
                    if (resolvedFrame.isBlank() &&
                        cachedFrame == null &&
                        businessDoc == null &&
                        bType.equals("PRODUCTS", ignoreCase = true) &&
                        resolved.planTier.isPaidOrCourtesy
                    ) {
                        legacyFrameHydrationCandidates.add(storeModel)
                    }
                }
                
                adapter.setStores(allStores, binding.etSearchBusiness.text?.toString().orEmpty())

                if (legacyFrameHydrationCandidates.isNotEmpty()) {
                    hydrateLegacyBusinessLogoFrames(legacyFrameHydrationCandidates.take(16))
                }

            } catch (e: Exception) {
                Log.e("SearchBusiness", "Error loading stores: ${e.message}")
                Toast.makeText(this@SearchBusinessActivity, "Red GoMezMart no disponible en este momento", Toast.LENGTH_SHORT).show()
            } finally {
                binding.pbLoading.visibility = View.GONE
            }
        }
    }

    private fun hydrateLegacyBusinessLogoFrames(candidates: List<StoreModel>) {
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val semaphore = Semaphore(6)
                val foundByStoreId = java.util.concurrent.ConcurrentHashMap<String, String>()
                coroutineScope {
                    candidates.map { store ->
                        async {
                            semaphore.withPermit {
                                val res = runCatching {
                                    db.collection("users").document(store.id)
                                        .collection("settings").document("business")
                                        .get().await()
                                }
                                if (res.isSuccess) {
                                    val doc = res.getOrNull()
                                    val frame = if (doc != null && doc.exists()) {
                                        doc.getString("business_logo_frame")?.trim().orEmpty()
                                            .ifBlank { doc.getString("logoFrameId")?.trim().orEmpty() }
                                    } else ""
                                    com.gomezmart.app.fragment.BuyerMarketplaceFragment.updateCachedStoreLogoFrame(
                                        store.id,
                                        store.businessType,
                                        frame
                                    )
                                    if (frame.isNotBlank()) {
                                        foundByStoreId[store.id] = frame
                                    }
                                }
                            }
                        }
                    }.awaitAll()
                }
                if (foundByStoreId.isEmpty()) return@launch
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    var changed = false
                    for (i in allStores.indices) {
                        val s = allStores[i]
                        val frame = foundByStoreId[s.id] ?: continue
                        if (s.logoFrameId != frame) {
                            allStores[i] = s.copy(logoFrameId = frame)
                            changed = true
                        }
                    }
                    if (changed) {
                        adapter.setStores(allStores, binding.etSearchBusiness.text?.toString().orEmpty())
                    }
                }
            } catch (_: Exception) {
                // Mejor esfuerzo sin bloquear la búsqueda
            }
        }
    }

    private fun showJoinDialog(store: StoreModel) {
        if (requireLoginForGuest("solicitar unirte al equipo de un negocio")) return
        val builder = AlertDialog.Builder(this)
        builder.setTitle("Colaborar con ${store.name}")
        builder.setMessage("¿Deseas enviar una solicitud para unirte al equipo de este negocio?")
        
        val layout = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(60, 20, 60, 0)
        }
        
        val etName = EditText(this).apply { hint = "Tu nombre completo" }
        val etDni = EditText(this).apply { hint = "Tu DNI" }
        
        layout.addView(etName)
        layout.addView(etDni)
        builder.setView(layout)

        builder.setPositiveButton("Enviar Solicitud") { _, _ ->
            val name = etName.text.toString().trim()
            val dni = etDni.text.toString().trim()
            
            if (name.isNotEmpty() && dni.isNotEmpty()) {
                sendCollaboratorRequest(store, name, dni)
            } else {
                Toast.makeText(this, "Por favor, completa todos los datos", Toast.LENGTH_SHORT).show()
            }
        }
        builder.setNegativeButton("Cancelar", null)
        builder.show()
    }

    private fun sendCollaboratorRequest(store: StoreModel, name: String, dni: String) {
        val user = auth.currentUser ?: return
        val request = hashMapOf(
            "requesterId" to user.uid,
            "requesterEmail" to user.email,
            "requesterName" to name,
            "requesterDni" to dni,
            "status" to "PENDING",
            "businessName" to store.name,
            "timestamp" to System.currentTimeMillis()
        )

        lifecycleScope.launch {
            try {
                db.collection("users").document(store.id)
                    .collection("collaborator_requests").document(user.uid)
                    .set(request).await()
                
                Toast.makeText(this@SearchBusinessActivity, "Solicitud enviada con éxito ✨", Toast.LENGTH_LONG).show()
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@SearchBusinessActivity, "Error al enviar solicitud", Toast.LENGTH_SHORT).show()
            }
        }
    }

    inner class SearchStoreAdapter(private val onStoreClick: (StoreModel) -> Unit) : RecyclerView.Adapter<SearchStoreAdapter.ViewHolder>() {
        private var items = listOf<StoreModel>()
        private var filtered = listOf<StoreModel>()

        fun setStores(list: List<StoreModel>, currentQuery: String = "") {
            items = list.toList()
            filtered = if (currentQuery.isEmpty()) items else items.filter { it.name.lowercase().contains(currentQuery.lowercase()) }
            notifyDataSetChanged()
        }
        
        fun filter(q: String) {
            filtered = if (q.isEmpty()) items else items.filter { it.name.lowercase().contains(q.lowercase()) }
            notifyDataSetChanged()
        }

        inner class ViewHolder(val b: ItemStoreBinding) : RecyclerView.ViewHolder(b.root)
        
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = 
            ViewHolder(ItemStoreBinding.inflate(LayoutInflater.from(parent.context), parent, false))
            
        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val s = filtered[position]
            with(holder.b) {
                val identity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                    ownerPlanTier = s.ownerPlanTier,
                    ownerPlanExpiresAt = s.ownerPlanExpiresAt,
                    rawVerificationStatus = s.verificationStatus,
                    rawIsVerified = s.isVerified
                )
                tvStoreName.text = s.name
                ivStoreVerified.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                ivStoreLogoVerifiedOverlay.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                tvStoreVerifiedPill.visibility = if (identity.isOfficiallyVerified) View.VISIBLE else View.GONE
                com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
                    tvStorePlanBadge,
                    identity.planTier,
                    compact = true
                )
                com.gomezmart.app.util.UserPlanVisualHelper.applyStoreCardStroke(
                    cardStoreItem,
                    identity.planTier,
                    androidx.core.content.ContextCompat.getColor(root.context, R.color.slate_200)
                )
                if (identity.planTier.isPaidOrCourtesy) {
                    com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = cardStoreLogo,
                        planTier = identity.planTier,
                        size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        outerGoldRingView = viewStoreLogoOuterRing,
                        customFrameId = s.logoFrameId
                    )
                } else {
                    val density = root.resources.displayMetrics.density
                    com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(viewStoreLogoOuterRing)
                    viewStoreLogoOuterRing.visibility = View.GONE
                    cardStoreLogo.strokeColor = androidx.core.content.ContextCompat.getColor(root.context, R.color.slate_200)
                    cardStoreLogo.strokeWidth = (1f * density).toInt()
                }
                tvStoreCategory.text = "Negocio en GoMezMart"
                tvStoreAddress.text = "📍 ${s.address}"
                if (!s.logoUrl.isNullOrEmpty()) {
                    pbStoreLogoLoading.visibility = View.VISIBLE
                    Glide.with(ivStoreLogo.context)
                        .load(s.logoUrl)
                        .apply(GlideHelper.getOptions(ivStoreLogo.context, showPlaceholder = false))
                        .circleCrop()
                        .listener(object : RequestListener<Drawable> {
                            override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                                pbStoreLogoLoading.visibility = View.GONE
                                return false
                            }
                            override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                                pbStoreLogoLoading.visibility = View.GONE
                                return false
                            }
                        })
                        .into(ivStoreLogo)
                } else {
                    pbStoreLogoLoading.visibility = View.GONE
                    ivStoreLogo.setImageResource(R.drawable.gomezmart_icon)
                }
                root.setOnClickListener { onStoreClick(s) }
            }
        }
        override fun onViewRecycled(holder: ViewHolder) {
            super.onViewRecycled(holder)
            com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(holder.b.viewStoreLogoOuterRing)
        }

        override fun getItemCount() = filtered.size
    }
}
