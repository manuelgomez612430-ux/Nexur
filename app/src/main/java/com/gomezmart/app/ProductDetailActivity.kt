package com.gomezmart.app

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.auth.FirebaseAuth
import android.Manifest
import android.content.pm.PackageManager
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.widget.EditText
import android.widget.ImageView
import android.widget.TextView
import androidx.core.content.ContextCompat
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.app.ActivityCompat
import android.content.Context
import com.google.gson.Gson
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.gms.location.LocationServices
import com.google.firebase.firestore.Query
import com.gomezmart.app.data.*
import com.gomezmart.app.databinding.ActivityProductDetailBinding
import com.gomezmart.app.databinding.ItemRecentlyViewedBinding
import com.gomezmart.app.databinding.ItemStoreReviewBinding
import com.gomezmart.app.util.FavoritesManager
import com.gomezmart.app.util.FloatingCartHelper
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.SocialShareHelper
import com.google.android.material.button.MaterialButton
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.*

class ProductDetailActivity : BaseActivity() {

    private lateinit var binding: ActivityProductDetailBinding
    private val db = FirebaseFirestore.getInstance()
    private val registrations = mutableListOf<ListenerRegistration>()
    
    private lateinit var similarAdapter: SmallProductAdapter
    private lateinit var recommendedAdapter: SmallProductAdapter
    private lateinit var productReviewsAdapter: ProductReviewsAdapter
    private var myProductReview: StoreReview? = null
    private var productReviewsRegistration: ListenerRegistration? = null
    private var currentLoadedPhotoUrl: String? = null

    private var currentProductId = ""
    private var currentProductName = ""
    private var currentProductPrice = 0.0
    private var currentProductCategory = ""
    private var currentProductDesc = ""
    private var currentProductPhoto: String? = null
    private var currentStoreId = ""
    private var currentStoreName = ""
    private var currentStoreAddr = ""
    private var currentStoreLogo: String? = null
    private var currentStoreType = "PRODUCTS"
    private var currentStoreVerified = false
    private var currentStorePlanTier = com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL
    private var currentStoreLogoFrameId: String = ""
    private var isProductVerifiedFromCloud = false

    private fun sanitizeExternalHttpsImageUrl(raw: String?): String? {
        val candidate = raw?.trim().orEmpty()
        if (candidate.isBlank()) return null
        if (!candidate.startsWith("https://", ignoreCase = true)) return null
        val host = runCatching { Uri.parse(candidate).host?.lowercase().orEmpty() }.getOrDefault("")
        val allowedHost = host == "gohjlkcwzduxqntrhlgv.supabase.co" ||
            host.endsWith(".supabase.co") ||
            host == "firebasestorage.googleapis.com" ||
            host == "storage.googleapis.com" ||
            host == "lh3.googleusercontent.com" ||
            host == "gomezmart.app" ||
            host == "www.gomezmart.app"
        return if (allowedHost) candidate else null
    }

    private var pendingProdId = ""
    private var pendingProdName = ""
    private var pendingPrice = 0.0
    private var pendingCat = ""
    private var pendingStoreId = ""
    private var pendingStoreName = ""
    private var pendingQty = 1

    private val mapSelectorLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val lat = result.data?.getDoubleExtra("LAT", 0.0) ?: 0.0
            val lng = result.data?.getDoubleExtra("LNG", 0.0) ?: 0.0
            val addr = result.data?.getStringExtra("ADDRESS") ?: "Nueva ubicación"
            createOrderFromDetail(pendingProdId, pendingProdName, pendingPrice, pendingCat, pendingStoreId, pendingStoreName, lat, lng, addr, "", pendingQty)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityProductDetailBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // CollapsingToolbarLayout (fitsSystemWindows="true") gestiona el inset superior de la barra fija y el statusBarScrim;
        // evitar paddingTop adicional sobre el Toolbar de altura fija para no empujar los botones sobre el contenido.
        applyWindowInsets(binding.layoutProductDetailBottomButtons, applyTop = false, applyBottom = true)

        initProductFromIntent()
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        registrations.forEach { it.remove() }
        registrations.clear()
        productReviewsRegistration?.remove()
        photoUploadNoticeShown = false
        initProductFromIntent()
    }

    private fun initProductFromIntent() {
        isProductVerifiedFromCloud = false
        currentLoadedPhotoUrl = null

        val deepLinkData: Uri? = intent.data
        val isExternalViewIntent = deepLinkData != null || intent.action == Intent.ACTION_VIEW
        val deepId = deepLinkData?.getQueryParameter("id") ?: ""
        val deepStore = deepLinkData?.getQueryParameter("store") ?: ""
        val deepType = deepLinkData?.getQueryParameter("type") ?: "PRODUCTS"
        val deepName = deepLinkData?.getQueryParameter("name") ?: ""
        val deepStoreName = deepLinkData?.getQueryParameter("sname") ?: ""
        val deepPhoto = deepLinkData?.getQueryParameter("photo") ?: ""

        currentProductId = intent.getStringExtra("PROD_ID")?.takeIf { it.isNotBlank() } ?: deepId
        currentProductName = intent.getStringExtra("PROD_NAME")?.takeIf { it.isNotBlank() }
            ?: deepName.takeIf { it.isNotBlank() }
            ?: if (deepId.isNotBlank()) "Cargando..." else "Producto"
        currentProductDesc = intent.getStringExtra("PROD_DESC") ?: "Sin descripción"
        // Nunca confiar en precios provenientes de deep links o Intents externos: esperar confirmación de Firestore.
        currentProductPrice = if (isExternalViewIntent) 0.0 else intent.getDoubleExtra("PROD_PRICE", 0.0).coerceAtLeast(0.0)
        currentProductCategory = intent.getStringExtra("PROD_CAT") ?: "General"
        // Aceptar únicamente URLs HTTPS de hosts válidos desde Intent/deep link para impedir exfiltración de archivos locales.
        currentProductPhoto = sanitizeExternalHttpsImageUrl(intent.getStringExtra("PROD_PHOTO"))
            ?: sanitizeExternalHttpsImageUrl(deepPhoto)
        currentStoreId = intent.getStringExtra("STORE_ID")?.takeIf { it.isNotBlank() } ?: deepStore
        currentStoreName = intent.getStringExtra("STORE_NAME")?.takeIf { it.isNotBlank() }
            ?: deepStoreName.takeIf { it.isNotBlank() }
            ?: "Tienda"
        currentStoreAddr = intent.getStringExtra("STORE_ADDR") ?: "Sin dirección"
        currentStoreLogo = sanitizeExternalHttpsImageUrl(intent.getStringExtra("STORE_LOGO"))
        val rawStoreType = (intent.getStringExtra("STORE_TYPE")?.takeIf { it.isNotBlank() } ?: deepType).uppercase()
        currentStoreType = if (rawStoreType in setOf("PRODUCTS", "HOTEL", "LOANS", "SERVICES")) rawStoreType else "PRODUCTS"
        // No confiar en insignias ni planes pasados por Intent: loadStoreRealtime resuelve la identidad real desde Firestore.
        currentStorePlanTier = com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL
        currentStoreVerified = false
        currentStoreLogoFrameId = ""

        setupToolbar()
        setupUI()
        setupRecyclerViews()
        setupListeners()
        
        if (currentProductId.isNotEmpty()) {
            saveToRecentlyViewed(MarketplaceProduct(
                id = currentProductId,
                name = currentProductName,
                category = currentProductCategory,
                price = currentProductPrice,
                description = currentProductDesc,
                photoUrl = currentProductPhoto,
                storeId = currentStoreId,
                storeName = currentStoreName,
                storeAddress = currentStoreAddr,
                storeLogoUrl = currentStoreLogo,
                storeType = currentStoreType
            ))
        }

        loadProductRealtime(currentProductId, currentStoreId, currentStoreType)
        loadStoreRealtime(currentStoreId, currentStoreType)
        loadSimilarAndRecommended(currentProductId, currentStoreId, currentProductCategory, currentStoreType, currentStoreLogo)
    }

    private fun saveToRecentlyViewed(product: MarketplaceProduct) {
        val appContext = applicationContext
        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val prefs = appContext.getSharedPreferences("BuyerPrefs", MODE_PRIVATE)
                val json = prefs.getString("recently_viewed", null)
                val gson = Gson()
                val list: MutableList<MarketplaceProduct> = if (json != null) gson.fromJson(json, Array<MarketplaceProduct>::class.java)?.toMutableList() ?: mutableListOf() else mutableListOf()
                list.removeAll { it.id == product.id }
                list.add(0, product)
                if (list.size > 10) list.removeAt(list.size - 1)
                prefs.edit().putString("recently_viewed", gson.toJson(list)).apply()
            } catch (e: Exception) {}
        }
    }

    private fun loadStoreRealtime(sId: String, sType: String, settingsDocOverride: String? = null) {
        if (sId.isEmpty()) return
        val normalizedType = sType.trim().uppercase(Locale.ROOT).ifBlank { "PRODUCTS" }
        val docId = settingsDocOverride ?: if (normalizedType == "SERVICES") "PRODUCTS" else normalizedType

        val reg = db.collection("users").document(sId).collection("settings").document(docId)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || !snapshot.exists()) {
                    if (docId != "business" && (normalizedType == "PRODUCTS" || normalizedType == "SERVICES")) {
                        loadStoreRealtime(sId, normalizedType, settingsDocOverride = "business")
                        return@addSnapshotListener
                    }
                    // Incluso si no existe el documento settings, resolvemos identidad y marco cacheado del titular.
                    resolveStoreIdentityAndApply(sId = sId, normalizedType = normalizedType, storeDoc = null, docId = docId)
                    return@addSnapshotListener
                }

                val viewerUid = FirebaseAuth.getInstance().currentUser?.uid
                val isOwnerViewing = viewerUid != null && viewerUid == sId
                if (!isOwnerViewing && com.gomezmart.app.util.ModerationReportHelper.isDocBanned(snapshot)) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@ProductDetailActivity, "Esta tienda no está disponible actualmente 🛡️", Toast.LENGTH_LONG).show()
                        finish()
                    }
                    return@addSnapshotListener
                }

                resolveStoreIdentityAndApply(sId = sId, normalizedType = normalizedType, storeDoc = snapshot, docId = docId)
            }
        registrations.add(reg)
    }

    private fun resolveStoreIdentityAndApply(
        sId: String,
        normalizedType: String,
        storeDoc: DocumentSnapshot?,
        docId: String
    ) {
        val viewerUid = FirebaseAuth.getInstance().currentUser?.uid
        val isOwnerViewing = viewerUid != null && viewerUid == sId

        lifecycleScope.launch(Dispatchers.IO) {
            val storeNameDoc = storeDoc?.getString("business_name")
                ?: storeDoc?.getString("hotel_name")
                ?: storeDoc?.getString("name")
            val storeAddrDoc = storeDoc?.getString("business_address")
                ?: storeDoc?.getString("address")
            val logoUrl = storeDoc?.getString("business_logo_url")

            val hasExplicitFrameInDoc = storeDoc != null &&
                (storeDoc.contains("business_logo_frame") || storeDoc.contains("logoFrameId"))
            var resolvedLogoFrame = (storeDoc?.getString("business_logo_frame")
                ?: storeDoc?.getString("logoFrameId"))?.trim().orEmpty()

            if (!hasExplicitFrameInDoc && docId != "business" &&
                (normalizedType == "PRODUCTS" || normalizedType == "SERVICES")
            ) {
                val legacyDoc = runCatching {
                    db.collection("users").document(sId).collection("settings").document("business").get().await()
                }.getOrNull()
                if (legacyDoc != null && legacyDoc.exists()) {
                    resolvedLogoFrame = (legacyDoc.getString("business_logo_frame")
                        ?: legacyDoc.getString("logoFrameId"))?.trim().orEmpty()
                }
            }
            if (!hasExplicitFrameInDoc && resolvedLogoFrame.isBlank()) {
                resolvedLogoFrame = com.gomezmart.app.fragment.BuyerMarketplaceFragment
                    .getCachedStoreLogoFrame(sId, normalizedType)?.trim().orEmpty()
            }
            if (!hasExplicitFrameInDoc && resolvedLogoFrame.isBlank() && isOwnerViewing) {
                val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                val typedKey = "${normalizedType}_logo_frame"
                resolvedLogoFrame = when {
                    prefs.contains(typedKey) -> prefs.getString(typedKey, "")?.trim().orEmpty()
                    normalizedType == "PRODUCTS" && prefs.contains("business_logo_frame") ->
                        prefs.getString("business_logo_frame", "")?.trim().orEmpty()
                    else -> ""
                }
            }
            if (hasExplicitFrameInDoc || resolvedLogoFrame.isNotBlank()) {
                com.gomezmart.app.fragment.BuyerMarketplaceFragment
                    .updateCachedStoreLogoFrame(sId, normalizedType, resolvedLogoFrame)
            }

            val ownerCollection = if (isOwnerViewing) "users" else "user_directory"
            var ownerDoc = runCatching {
                db.collection(ownerCollection).document(sId).get().await()
            }.getOrNull()
            if ((ownerDoc == null || !ownerDoc.exists()) && isOwnerViewing) {
                ownerDoc = runCatching {
                    db.collection("user_directory").document(sId).get().await()
                }.getOrNull()
            }

            var resolvedIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveStoreIdentityState(
                storeDoc = storeDoc,
                ownerDoc = ownerDoc
            )

            if (ownerDoc == null || !ownerDoc.exists()) {
                val dirUser = runCatching {
                    AppDatabase.getDatabase(this@ProductDetailActivity).directoryUserDao().getByUid(sId)
                }.getOrNull()
                if (dirUser != null) {
                    val dirIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromLocalCache(
                        rawPlanTier = dirUser.planTier,
                        planExpiresAt = dirUser.planExpiresAt,
                        rawVerificationStatus = dirUser.verificationStatus,
                        rawIsVerified = dirUser.isVerified
                    )
                    if (dirIdentity.planTier.isPaidOrCourtesy || dirIdentity.isOfficiallyVerified) {
                        resolvedIdentity = dirIdentity
                    }
                } else if (isOwnerViewing) {
                    val localPlan = com.gomezmart.app.util.UserPlanVisualHelper.getCurrentLocalPlanTier(this@ProductDetailActivity)
                    if (localPlan.isPaidOrCourtesy) {
                        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                        val localVerifStatus = prefs.getString("user_verification_status", null)
                        val localVerified = prefs.getBoolean("user_is_verified", false)
                        resolvedIdentity = com.gomezmart.app.util.UserPlanVisualHelper.resolveIdentityState(
                            effectivePlan = localPlan,
                            rawVerificationStatus = localVerifStatus,
                            rawIsVerifiedFlag = localVerified
                        )
                    }
                }
            }

            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                currentStorePlanTier = resolvedIdentity.planTier
                currentStoreLogoFrameId = resolvedLogoFrame
                currentStoreVerified = resolvedIdentity.isOfficiallyVerified
                applyStoreVerifiedUI(currentStoreVerified)
                if (!storeNameDoc.isNullOrBlank()) {
                    currentStoreName = storeNameDoc
                    binding.tvDetailStoreName.text = storeNameDoc
                }
                if (!storeAddrDoc.isNullOrBlank()) {
                    currentStoreAddr = storeAddrDoc
                }
                if (!logoUrl.isNullOrEmpty()) {
                    currentStoreLogo = logoUrl
                    binding.tvStoreEmojiPlaceholder.visibility = View.GONE
                    binding.ivDetailStoreLogo.visibility = View.VISIBLE
                    Glide.with(this@ProductDetailActivity)
                        .load(logoUrl)
                        .into(binding.ivDetailStoreLogo)
                }
            }
        }
    }

    private fun loadProductRealtime(id: String, sId: String, sType: String) {
        if (id.isEmpty()) return
        if (sId.isEmpty()) {
            lifecycleScope.launch(Dispatchers.IO) {
                val local = runCatching {
                    AppDatabase.getDatabase(this@ProductDetailActivity).productDao().getProductById(id)
                }.getOrNull()
                if (local != null) {
                    val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: ""
                    withContext(Dispatchers.Main) {
                        currentStoreId = myUid
                        loadProductRealtime(id, myUid, sType)
                        loadStoreRealtime(myUid, sType)
                    }
                    return@launch
                }
                
                db.collectionGroup("inventory")
                    .whereEqualTo(com.google.firebase.firestore.FieldPath.documentId(), id)
                    .limit(1)
                    .get()
                    .addOnSuccessListener { query ->
                        val doc = query.documents.firstOrNull() ?: return@addOnSuccessListener
                        val parentUserId = doc.reference.parent.parent?.id ?: return@addOnSuccessListener
                        currentStoreId = parentUserId
                        loadProductRealtime(id, parentUserId, sType)
                        loadStoreRealtime(parentUserId, sType)
                    }
            }
            return
        }

        val collectionName = if (sType == "HOTEL") "hotel_rooms" else "inventory"
        val reg = db.collection("users").document(sId).collection(collectionName).document(id)
            .addSnapshotListener { snapshot, e ->
                if (e != null || snapshot == null || !snapshot.exists()) return@addSnapshotListener

                val viewerUid = FirebaseAuth.getInstance().currentUser?.uid
                val isOwnerViewing = viewerUid != null && viewerUid == sId
                if (!isOwnerViewing && com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(snapshot)) {
                    if (!isFinishing && !isDestroyed) {
                        Toast.makeText(this@ProductDetailActivity, "Esta publicación fue retirada por moderación 🛡️", Toast.LENGTH_LONG).show()
                        finish()
                    }
                    return@addSnapshotListener
                }
                
                lifecycleScope.launch(Dispatchers.IO) {
                    val name = if (sType == "HOTEL") "Habitación ${snapshot.getString("number")}" else snapshot.getString("nombre") ?: ""
                    val descFromDoc = snapshot.getString("descripcion") ?: snapshot.getString("specificDescription") ?: snapshot.getString("description") ?: ""
                    val price = if (sType == "HOTEL") snapshot.getDouble("baseRate") ?: 0.0 else snapshot.getDouble("precioVenta") ?: 0.0
                    val cat = snapshot.getString("categoria") ?: snapshot.getString("type") ?: ""
                    val photoFromDoc = snapshot.getString("photoUrl")?.takeIf { it.isNotBlank() }
                        ?: snapshot.getString("photoPath")?.takeIf { it.isNotBlank() }
                        ?: snapshot.getString("photo")?.takeIf { it.isNotBlank() }
                        ?: snapshot.getString("image")?.takeIf { it.isNotBlank() }

                    // Buscar en la base local si falta foto o descripción, o si quien mira es el dueño
                    // (puede tener fotos guardadas que aún no se subieron a la nube).
                    val localProduct = if (isOwnerViewing || photoFromDoc.isNullOrEmpty() || descFromDoc.isBlank()) {
                        runCatching {
                            AppDatabase.getDatabase(this@ProductDetailActivity).productDao().getProductById(id)
                        }.getOrNull()
                    } else null

                    val photo = photoFromDoc
                        ?: localProduct?.photoUrl?.takeIf { it.isNotBlank() }
                        ?: localProduct?.photoPath?.takeIf { it.isNotBlank() }
                        ?: currentProductPhoto

                    // Galería 1-3 fotos + formato de tarjeta del producto.
                    val docGallery = runCatching {
                        com.gomezmart.app.util.ProductMarketplacePolicy.extractPhotoUrlsFromDocument(snapshot)
                    }.getOrDefault(emptyList())
                    // Para el dueño: fotos del inventario local (URL si ya se subió, si no el archivo local).
                    val ownerLocalGallery = if (isOwnerViewing && localProduct != null) {
                        com.gomezmart.app.util.ProductMarketplacePolicy.readSlots(localProduct)
                            .filterNot { it.isEmpty }
                            .map { slot ->
                                if (com.gomezmart.app.util.ProductMarketplacePolicy.isHttpUrl(slot.url)) slot.url else slot.path
                            }
                            .filter { it.isNotBlank() }
                    } else emptyList()
                    val galleryForUi = when {
                        ownerLocalGallery.size > docGallery.size -> ownerLocalGallery
                        docGallery.isNotEmpty() -> docGallery
                        else -> listOfNotNull(photo?.takeIf { it.isNotBlank() })
                    }
                    if (ownerLocalGallery.size > docGallery.size) {
                        android.util.Log.w(
                            "ProductDetail",
                            "Producto $id: ${ownerLocalGallery.size} fotos locales pero solo ${docGallery.size} en la nube (subida pendiente)"
                        )
                    }
                    val formatForUi = com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
                        .fromCode(snapshot.getString("cardAspectRatio"))
                    val uploadIssue = if (isOwnerViewing && sType != "HOTEL") {
                        com.gomezmart.app.util.ProductPhotoUploadNotice.getIssue(this@ProductDetailActivity, id)
                    } else null
                    withContext(Dispatchers.Main) {
                        if (sType != "HOTEL") bindPhotoGallery(galleryForUi, formatForUi)
                        if (uploadIssue != null && !photoUploadNoticeShown) {
                            photoUploadNoticeShown = true
                            com.google.android.material.snackbar.Snackbar.make(
                                binding.root,
                                com.gomezmart.app.util.ProductPhotoUploadNotice.message(uploadIssue),
                                com.google.android.material.snackbar.Snackbar.LENGTH_INDEFINITE
                            ).apply {
                                setTextMaxLines(5)
                                setAction("Entendido") { dismiss() }
                            }.show()
                        }
                    }

                    // Detalles del producto (talla, color, marca…). Productos sin tipo: sección oculta.
                    val remoteAttrs = snapshot.getString("productAttributes").orEmpty()
                    // El dueño ve lo de su inventario local (puede tener cambios aún sin subir).
                    val detailRows = when {
                        sType == "HOTEL" -> emptyList()
                        isOwnerViewing && localProduct != null ->
                            com.gomezmart.app.util.ProductTypeCatalog.displayRows(localProduct.productType, localProduct.productAttributes)
                        else -> com.gomezmart.app.util.ProductTypeCatalog.displayRows(snapshot.getString("productType"), remoteAttrs)
                    }

                    val desc = if (descFromDoc.isNotBlank()) {
                        descFromDoc
                    } else if (!localProduct?.descripcion.isNullOrBlank()) {
                        localProduct.descripcion
                    } else {
                        "Producto disponible en tienda. Puedes consultar detalles adicionales o coordinar entregas directamente con el vendedor usando el botón de Chat."
                    }
                    
                    withContext(Dispatchers.Main) {
                        isProductVerifiedFromCloud = true
                        if (name.isNotBlank()) {
                            currentProductName = name
                            binding.tvDetailName.text = name
                            binding.tvCollapsedToolbarTitle.text = name
                        }
                        if (cat.isNotBlank()) {
                            currentProductCategory = cat
                            binding.tvDetailCategory.text = cat
                        }
                        currentProductDesc = desc
                        binding.tvDetailDescription.text = desc
                        com.gomezmart.app.view.ProductDetailsSectionBinder.bind(binding.tvDetailDescription, detailRows)

                        if (price > 0) {
                            currentProductPrice = price
                            binding.tvDetailPrice.text = if (sType == "HOTEL") "${com.gomezmart.app.util.CurrencyManager.format(price, this@ProductDetailActivity)} la noche" else com.gomezmart.app.util.CurrencyManager.format(price, this@ProductDetailActivity)
                        }
                        
                        if (!photo.isNullOrEmpty() && (photo != currentLoadedPhotoUrl)) {
                            currentLoadedPhotoUrl = photo
                            currentProductPhoto = photo
                            // Si el carrusel ya está activo, evitar recargar sobre ivProductDetailImage
                            // para que pbProductDetailLoading no se muestre encima de las fotos.
                            if (galleryUrls.isEmpty()) {
                                GlideHelper.loadImageWithProgressBar(
                                    this@ProductDetailActivity,
                                    photo,
                                    binding.ivProductDetailImage,
                                    binding.pbProductDetailLoading,
                                    skipCache = false,
                                    overrideWidth = 1080,
                                    overrideHeight = 1080
                                )
                            }
                        } else if (photo.isNullOrEmpty() && currentLoadedPhotoUrl.isNullOrEmpty()) {
                            binding.pbProductDetailLoading.visibility = View.GONE
                        }

                        saveToRecentlyViewed(MarketplaceProduct(
                            id = currentProductId,
                            name = currentProductName,
                            category = currentProductCategory,
                            price = currentProductPrice,
                            description = currentProductDesc,
                            photoUrl = currentProductPhoto,
                            storeId = currentStoreId,
                            storeName = currentStoreName,
                            storeAddress = currentStoreAddr,
                            storeLogoUrl = currentStoreLogo,
                            storeType = currentStoreType
                        ))
                    }
                }
            }
        registrations.add(reg)
    }

    override fun onStop() {
        super.onStop()
        registrations.forEach { it.remove() }
        registrations.clear()
    }

    override fun onDestroy() {
        if (::binding.isInitialized) {
            com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(binding.viewDetailStoreLogoOuterRing)
        }
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // GALERÍA 1-3 FOTOS
    // ---------------------------------------------------------------------

    private var galleryUrls: List<String> = emptyList()
    /** El aviso de fotos sin publicar se muestra una sola vez por apertura de la pantalla. */
    private var photoUploadNoticeShown = false
    private var galleryFormat: com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat? = null
    private var galleryPageCallbackRegistered = false
    private val galleryAdapter by lazy {
        com.gomezmart.app.adapter.ProductDetailGalleryAdapter { position -> openFullScreenGallery(position) }
    }

    /** Ajusta la altura de la cabecera a la proporción del producto (1:1 o 16:9), con tope de 72% de pantalla. */
    private fun applyHeaderHeightForFormat(format: com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat) {
        val dm = resources.displayMetrics
        val target = com.gomezmart.app.util.ProductCardVisualHelper.heightForWidth(dm.widthPixels, format)
        // La cabecera (fitsSystemWindows) baja la foto el alto de la barra de estado: sin sumarlo,
        // esa franja de abajo quedaba tapada y la foto se veía recortada.
        val statusBarInset = androidx.core.view.ViewCompat.getRootWindowInsets(window.decorView)
            ?.getInsets(androidx.core.view.WindowInsetsCompat.Type.statusBars())?.top ?: 0
        val maxMedia = (dm.heightPixels * 0.72f).toInt()
        val mediaHeight = target.coerceAtMost(maxMedia)
        val lp = binding.appBarProductDetail.layoutParams
        if (lp.height != mediaHeight + statusBarInset) {
            lp.height = mediaHeight + statusBarInset
            binding.appBarProductDetail.layoutParams = lp
        }
        // CollapsingToolbarLayout vuelve a sumar el inset a sus hijos: con match_parent el marco
        // medía foto + 2×inset y la foto (centrada) quedaba con franja vacía arriba y recortada abajo.
        // Fijar el marco al alto exacto de la foto.
        val mediaLp = binding.frameProductDetailMedia.layoutParams
        if (mediaLp.height != mediaHeight) {
            mediaLp.height = mediaHeight
            binding.frameProductDetailMedia.layoutParams = mediaLp
        }
    }

    private fun bindPhotoGallery(
        urls: List<String>,
        format: com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
    ) {
        if (isFinishing || isDestroyed) return
        val clean = urls.map { it.trim() }.filter { it.isNotEmpty() }.distinct()
            .take(com.gomezmart.app.util.ProductMarketplacePolicy.MAX_PRODUCT_IMAGES)
        if (galleryFormat != format) {
            galleryFormat = format
            applyHeaderHeightForFormat(format)
            // Al abrir la pantalla los insets aún no existen: recalcular cuando la vista ya está adjunta.
            binding.root.post { galleryFormat?.let { if (!isFinishing && !isDestroyed) applyHeaderHeightForFormat(it) } }
        }
        if (clean.isEmpty() || clean == galleryUrls) return
        galleryUrls = clean

        binding.hostProductDetailGallery.visibility = View.VISIBLE
        binding.vpProductDetailGallery.visibility = View.VISIBLE
        binding.ivProductDetailImage.visibility = View.GONE
        binding.ivProductDetailImage.isClickable = false
        binding.pbProductDetailLoading.visibility = View.GONE
        if (binding.vpProductDetailGallery.adapter == null) {
            binding.vpProductDetailGallery.adapter = galleryAdapter
            (binding.vpProductDetailGallery.getChildAt(0) as? RecyclerView)?.isNestedScrollingEnabled = false
        }
        val multi = clean.size > 1
        binding.vpProductDetailGallery.offscreenPageLimit =
            if (multi) 1 else androidx.viewpager2.widget.ViewPager2.OFFSCREEN_PAGE_LIMIT_DEFAULT
        galleryAdapter.submitList(clean)

        binding.tvProductDetailPhotoCounter.visibility = if (multi) View.VISIBLE else View.GONE
        binding.layoutProductDetailDots.visibility = if (multi) View.VISIBLE else View.GONE
        renderGalleryDots(clean.size, binding.vpProductDetailGallery.currentItem.coerceIn(0, clean.size - 1))

        if (!galleryPageCallbackRegistered) {
            galleryPageCallbackRegistered = true
            binding.vpProductDetailGallery.registerOnPageChangeCallback(object :
                androidx.viewpager2.widget.ViewPager2.OnPageChangeCallback() {
                override fun onPageSelected(position: Int) {
                    if (isFinishing || isDestroyed) return
                    renderGalleryDots(galleryUrls.size, position)
                }
            })
        }
    }

    private fun renderGalleryDots(total: Int, selected: Int) {
        binding.tvProductDetailPhotoCounter.text = com.gomezmart.app.util.ProductCardVisualHelper.photoCountPill(selected, total)
        binding.tvProductDetailPhotoCounter.contentDescription = com.gomezmart.app.util.ProductCardVisualHelper.photoCountDescription(selected, total)
        val dots = binding.layoutProductDetailDots
        dots.removeAllViews()
        if (total <= 1) return
        val d = resources.displayMetrics.density
        for (i in 0 until total) {
            val dot = View(this).apply {
                val size = ((if (i == selected) 8 else 6) * d).toInt()
                layoutParams = android.widget.LinearLayout.LayoutParams(size, size).apply {
                    marginStart = (3 * d).toInt()
                    marginEnd = (3 * d).toInt()
                }
                background = android.graphics.drawable.GradientDrawable().apply {
                    shape = android.graphics.drawable.GradientDrawable.OVAL
                    setColor(if (i == selected) android.graphics.Color.parseColor("#7C3AED") else android.graphics.Color.parseColor("#CBD5E1"))
                }
            }
            dots.addView(dot)
        }
    }

    private fun openFullScreenGallery(position: Int) {
        val urls = galleryUrls.ifEmpty { listOfNotNull(currentProductPhoto?.takeIf { it.isNotBlank() }) }
        if (urls.isEmpty()) return
        com.gomezmart.app.dialog.StoreFullScreenGalleryDialog.show(this, urls, position)
    }

    private var appBarOffsetListener: com.google.android.material.appbar.AppBarLayout.OnOffsetChangedListener? = null
    private var lastCollapseProgress = -1f

    private fun setupToolbar() {
        binding.btnBackProductDetail.setOnClickListener { finish() }
        binding.toolbarProductDetail.setNavigationOnClickListener { finish() }

        appBarOffsetListener?.let { binding.appBarProductDetail.removeOnOffsetChangedListener(it) }
        lastCollapseProgress = -1f
        val maxCardElevationPx = 4f * resources.displayMetrics.density
        val listener = com.google.android.material.appbar.AppBarLayout.OnOffsetChangedListener { appBarLayout, verticalOffset ->
            val totalRange = appBarLayout.totalScrollRange
            if (totalRange <= 0) return@OnOffsetChangedListener
            val collapseRatio = (kotlin.math.abs(verticalOffset).toFloat() / totalRange.toFloat()).coerceIn(0f, 1f)
            val progress = ((collapseRatio - 0.78f) / 0.18f).coerceIn(0f, 1f)
            if (kotlin.math.abs(progress - lastCollapseProgress) < 0.005f) return@OnOffsetChangedListener
            lastCollapseProgress = progress

            binding.tvCollapsedToolbarTitle.alpha = progress
            binding.tvCollapsedToolbarTitle.visibility = if (progress > 0.01f) View.VISIBLE else View.INVISIBLE
            binding.viewToolbarCollapsedDivider.alpha = progress

            val cardElevation = maxCardElevationPx * (1f - progress)
            binding.btnBackProductDetail.cardElevation = cardElevation
            binding.btnReportProductHeader.cardElevation = cardElevation
            binding.btnShareProductHeader.cardElevation = cardElevation
        }
        appBarOffsetListener = listener
        binding.appBarProductDetail.addOnOffsetChangedListener(listener)
    }

    private fun setupUI() {
        binding.tvDetailName.text = currentProductName
        binding.tvCollapsedToolbarTitle.text = currentProductName
        binding.tvDetailCategory.text = currentProductCategory
        binding.tvDetailDescription.text = currentProductDesc
        binding.tvDetailPrice.text = if (currentStoreType == "HOTEL") "${com.gomezmart.app.util.CurrencyManager.format(currentProductPrice, this)} la noche" else com.gomezmart.app.util.CurrencyManager.format(currentProductPrice, this)
        binding.tvDetailStoreName.text = currentStoreName
        applyStoreVerifiedUI(currentStoreVerified)

        if (currentStoreType == "HOTEL") {
            binding.btnDetailDirectOrder.text = "Reservar 🛎️"
        } else {
            binding.btnDetailDirectOrder.text = "Hacer Pedido 🛵"
        }

        if (!currentStoreLogo.isNullOrEmpty()) {
            binding.tvStoreEmojiPlaceholder.visibility = View.GONE
            binding.ivDetailStoreLogo.visibility = View.VISIBLE
            Glide.with(this).load(currentStoreLogo).into(binding.ivDetailStoreLogo)
        } else {
            binding.tvStoreEmojiPlaceholder.visibility = View.VISIBLE
            binding.ivDetailStoreLogo.visibility = View.GONE
        }

        if (!currentProductPhoto.isNullOrEmpty()) {
            currentLoadedPhotoUrl = currentProductPhoto
            GlideHelper.loadImageWithProgressBar(
                this,
                currentProductPhoto,
                binding.ivProductDetailImage,
                binding.pbProductDetailLoading
            )
        } else {
            binding.pbProductDetailLoading.visibility = View.GONE
            binding.ivProductDetailImage.setImageResource(R.drawable.gomezmart_icon)
        }
        binding.ivProductDetailImage.setOnClickListener { openFullScreenGallery(0) }

        // Galería y formato que llegan desde la tarjeta (se refrescan luego con el documento real).
        if (currentStoreType != "HOTEL") {
            val initialFormat = com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
                .fromCode(intent.getStringExtra("PROD_ASPECT"))
            // Si la tarjeta no trajo la lista (favoritos, historial, chat), se usa al menos la portada,
            // para que la galería (sin recorte) se muestre desde el principio.
            val initialUrls = intent.getStringArrayListExtra("PROD_PHOTOS").orEmpty()
                .ifEmpty { listOfNotNull(currentProductPhoto?.takeIf { it.isNotBlank() }) }
            bindPhotoGallery(initialUrls, initialFormat)
        } else {
            galleryUrls = emptyList()
            binding.hostProductDetailGallery.visibility = View.GONE
            binding.vpProductDetailGallery.visibility = View.GONE
            binding.ivProductDetailImage.visibility = View.VISIBLE
        }
    }

    private fun applyStoreVerifiedUI(verified: Boolean) {
        val density = resources.displayMetrics.density
        com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(
            binding.ivDetailStoreVerified,
            verified
        )
        com.gomezmart.app.util.UserPlanVisualHelper.applyStorePlanBadge(
            badgeView = binding.tvDetailStorePlanBadge,
            planTier = currentStorePlanTier,
            compact = true
        )
        binding.tvDetailStoreStatus.text = when {
            verified && currentStoreType == "HOTEL" -> "Hospedaje verificado"
            verified -> "Tienda verificada"
            currentStoreType == "HOTEL" -> "Hospedaje en GoMezMart"
            else -> "Tienda en GoMezMart"
        }
        binding.tvDetailStoreStatus.setTextColor(
            if (verified) Color.parseColor("#1D4ED8")
            else ContextCompat.getColor(this, R.color.slate_500)
        )

        // Diseño discreto y uniforme: tarjeta blanca limpia; el aro sutil del logo mantiene prestigio sin saturar.
        binding.cardDetailStoreInfo.setCardBackgroundColor(ContextCompat.getColor(this, R.color.white))
        binding.cardDetailStoreInfo.strokeColor = ContextCompat.getColor(this, R.color.slate_200)
        binding.cardDetailStoreInfo.strokeWidth = (1f * density).toInt()

        if (currentStorePlanTier.isPaidOrCourtesy) {
            com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                avatarCard = binding.cardDetailStoreLogo,
                planTier = currentStorePlanTier,
                size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                outerGoldRingView = binding.viewDetailStoreLogoOuterRing,
                customFrameId = currentStoreLogoFrameId
            )
        } else {
            com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(binding.viewDetailStoreLogoOuterRing)
            binding.viewDetailStoreLogoOuterRing.visibility = View.GONE
            binding.cardDetailStoreLogo.strokeColor = ContextCompat.getColor(this, R.color.slate_200)
            binding.cardDetailStoreLogo.strokeWidth = (1f * density).toInt()
        }
    }

    private fun openStoreProfile(sId: String, sName: String, sType: String) {
        if (sId.isEmpty()) return
        val intent = Intent(this, StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", sId)
            putExtra("STORE_NAME", sName)
            putExtra("FORCE_RUBRO", sType)
        }
        startActivityWithFade(intent)
    }

    private fun openChatWithStore(sId: String, sName: String, sLogo: String?) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, "Inicia sesión para chatear con la tienda 🔐", Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = user.uid
        if (sId.isEmpty() || sId == myUid) {
            Toast.makeText(this, "Esta es tu propia tienda", Toast.LENGTH_SHORT).show()
            return
        }

        val chatId = if (myUid < sId) "${myUid}_${sId}" else "${sId}_${myUid}"
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_ID", sId)
            putExtra("OTHER_USER_NAME", sName)
            putExtra("OTHER_USER_PHOTO", sLogo)
            putExtra("OTHER_USER_TITLE", "Dueño de $sName")
            putExtra("OTHER_USER_BIZ_LOGO", sLogo)
            putExtra("IS_DIRECT", true)
        }
        startActivityWithFade(intent)
    }

    private fun setupRecyclerViews() {
        similarAdapter = SmallProductAdapter(
            onProductClick = { product -> navigateToProduct(product) },
            onSeeMoreStoreClick = { openStoreProfile(currentStoreId, currentStoreName, currentStoreType) }
        )
        binding.rvSimilarProducts.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvSimilarProducts.adapter = similarAdapter

        recommendedAdapter = SmallProductAdapter(
            onProductClick = { product -> navigateToProduct(product) }
        )
        binding.rvRecommendedProducts.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        binding.rvRecommendedProducts.adapter = recommendedAdapter

        productReviewsAdapter = ProductReviewsAdapter()
        binding.rvProductReviews.layoutManager = LinearLayoutManager(this)
        binding.rvProductReviews.adapter = productReviewsAdapter
    }

    private fun setupListeners() {
        binding.cardDetailStoreInfo.setOnClickListener {
            openStoreProfile(currentStoreId, currentStoreName, currentStoreType)
        }
        binding.btnDetailViewStore.setOnClickListener {
            openStoreProfile(currentStoreId, currentStoreName, currentStoreType)
        }
        binding.tvSimilarSeeCatalog.setOnClickListener {
            openStoreProfile(currentStoreId, currentStoreName, currentStoreType)
        }
        binding.btnDetailChatStore.setOnClickListener {
            openChatWithStore(currentStoreId, currentStoreName, currentStoreLogo)
        }
        binding.btnShareProductHeader.setOnClickListener {
            val currentName = binding.tvDetailName.text?.toString()?.takeIf { it.isNotBlank() } ?: currentProductName
            val currentPrice = com.gomezmart.app.util.CurrencyManager.parseAmount(binding.tvDetailPrice.text?.toString() ?: "").takeIf { it > 0 } ?: currentProductPrice
            val currentStoreNameFromView = binding.tvDetailStoreName.text?.toString()?.takeIf { it.isNotBlank() } ?: currentStoreName
            val currentCat = binding.tvDetailCategory.text?.toString()?.takeIf { it.isNotBlank() } ?: currentProductCategory

            SocialShareHelper.showShareProductDialog(
                activity = this,
                productId = currentProductId,
                productName = currentName,
                productPrice = currentPrice,
                productCategory = currentCat,
                productPhoto = currentLoadedPhotoUrl ?: currentProductPhoto,
                storeId = currentStoreId,
                storeName = currentStoreNameFromView,
                storeType = currentStoreType
            )
        }
        val currentUidForReport = FirebaseAuth.getInstance().currentUser?.uid
        val isOwnProduct = currentUidForReport != null && currentUidForReport == currentStoreId
        binding.btnReportProductHeader.visibility = if (isOwnProduct) View.GONE else View.VISIBLE
        binding.btnReportProductHeader.setOnClickListener {
            val prodName = binding.tvDetailName.text?.toString()?.takeIf { it.isNotBlank() } ?: currentProductName
            val collName = if (currentStoreType.equals("HOTEL", ignoreCase = true)) "hotel_rooms" else "inventory"
            com.gomezmart.app.util.ModerationReportHelper.showReportProductDialog(
                activity = this,
                storeOwnerUid = currentStoreId,
                productId = currentProductId,
                productName = prodName,
                businessType = currentStoreType,
                collectionName = collName
            )
        }
        binding.btnSubmitProductReview.setOnClickListener {
            if (requireLoginForGuest("calificar este producto")) return@setOnClickListener
            submitProductReview(currentStoreId, currentProductId, currentStoreType)
        }
        binding.etNewProductReviewComment.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && isGuestUser()) {
                binding.etNewProductReviewComment.clearFocus()
                requireLoginForGuest("calificar este producto")
            }
        }
        binding.btnCancelProductReview.setOnClickListener {
            resetProductReviewForm()
        }
        startProductReviewsListener(currentStoreId, currentProductId, currentStoreType)

        updateFavoriteUI(currentProductId)
        binding.btnDetailFavorite.setOnClickListener {
            // Animación de escala al presionar
            binding.btnDetailFavorite.animate()
                .scaleX(1.3f)
                .scaleY(1.3f)
                .setDuration(150)
                .withEndAction {
                    binding.btnDetailFavorite.animate()
                        .scaleX(1.0f)
                        .scaleY(1.0f)
                        .setDuration(150)
                        .start()
                }
                .start()

            val p = MarketplaceProduct(
                currentProductId,
                currentProductName,
                currentProductCategory,
                currentProductPrice,
                currentProductDesc,
                currentProductPhoto,
                currentStoreId,
                currentStoreName,
                currentStoreAddr,
                currentStoreLogo,
                currentStoreType
            )
            FavoritesManager.toggleFavorite(this, p)
            updateFavoriteUI(currentProductId)
        }

        if (currentStoreType == "HOTEL") {
            binding.btnDetailAddToCartOnly.visibility = View.GONE
        }
        
        binding.btnDetailAddToCartOnly.setOnClickListener {
            if (requireLoginForGuest("agregar al carrito")) return@setOnClickListener
            if (com.gomezmart.app.util.OwnBusinessGuard.isOwnBusiness(currentStoreId)) {
                com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "agregar tus productos al carrito")
                return@setOnClickListener
            }
            if (!isProductVerifiedFromCloud) {
                Toast.makeText(this, "Verificando precio y disponibilidad del producto...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            showQuantitySelectorDialog(currentProductName, currentProductPrice, "AGREGAR AL CARRITO") { qty ->
                if (CartManager.currentStoreId != currentStoreId && CartManager.getItems().isNotEmpty()) {
                    AlertDialog.Builder(this)
                        .setTitle("Cambiar de Tienda")
                        .setMessage("Tu carrito pertenece a otra tienda. ¿Deseas vaciarlo y comprar en $currentStoreName?")
                        .setPositiveButton("Sí, Cambiar") { _, _ ->
                            CartManager.clear()
                            repeat(qty) {
                                CartManager.addItemFromManualData(
                                    currentProductId,
                                    currentProductName,
                                    currentProductPrice,
                                    currentProductCategory,
                                    currentStoreId,
                                    currentStoreName,
                                    currentStoreLogo ?: "",
                                    currentProductPhoto
                                )
                            }
                            Toast.makeText(this, "Añadido al nuevo carrito 🛒", Toast.LENGTH_SHORT).show()
                            updateAddToCartUI()
                            FloatingCartHelper.show(this)
                        }
                        .setNegativeButton("No", null)
                        .show()
                } else {
                    repeat(qty) {
                        CartManager.addItemFromManualData(
                            currentProductId,
                            currentProductName,
                            currentProductPrice,
                            currentProductCategory,
                            currentStoreId,
                            currentStoreName,
                            currentStoreLogo ?: "",
                            currentProductPhoto
                        )
                    }
                    Toast.makeText(this, "Añadido al carrito 🛒", Toast.LENGTH_SHORT).show()
                    updateAddToCartUI()
                    FloatingCartHelper.show(this)
                }
            }
        }

        if (currentStoreType == "HOTEL") {
            binding.btnDetailDirectOrder.text = "Reservar 🛎️"
        }

        binding.btnDetailDirectOrder.setOnClickListener {
            if (requireLoginForGuest("realizar un pedido o reserva")) return@setOnClickListener
            if (com.gomezmart.app.util.OwnBusinessGuard.isOwnBusiness(currentStoreId)) {
                com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(
                    this,
                    if (currentStoreType == "HOTEL") "reservar en tu propio hospedaje" else "hacerte pedidos a ti mismo"
                )
                return@setOnClickListener
            }
            if (!isProductVerifiedFromCloud) {
                Toast.makeText(this, "Verificando precio y disponibilidad del producto...", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }

            if (currentStoreType == "HOTEL") {
                val intent = Intent().setClassName(packageName, "com.gomezmart.feature_hotel.HotelBookingRequestActivity").apply {
                    putExtra("ROOM_ID", currentProductId)
                    putExtra("ROOM_NAME", currentProductName)
                    putExtra("ROOM_PRICE", currentProductPrice)
                    putExtra("STORE_ID", currentStoreId)
                    putExtra("STORE_NAME", currentStoreName)
                }
                safeStartToolActivity(intent, "HOTEL")
                return@setOnClickListener
            }
            
            showQuantitySelectorDialog(currentProductName, currentProductPrice, "REALIZAR PEDIDO") { qty ->
                startProductOrderFlow(
                    currentProductId,
                    currentProductName,
                    currentProductPrice,
                    currentProductCategory,
                    currentStoreId,
                    currentStoreName,
                    qty
                )
            }
        }

        if (CartManager.getItems().any { it.productId == currentProductId }) {
            updateAddToCartUI()
        }

        // Dueño viendo su propio producto/habitación: se ve igual que un cliente, pero sin auto-compras
        if (isOwnProduct) {
            val guard = com.gomezmart.app.util.OwnBusinessGuard
            guard.lock(binding.btnDetailAddToCartOnly, "agregar tus productos al carrito")
            guard.lock(
                binding.btnDetailDirectOrder,
                if (currentStoreType == "HOTEL") "reservar en tu propio hospedaje" else "hacerte pedidos a ti mismo"
            )
            guard.lock(binding.btnDetailChatStore, "chatear contigo mismo")
            guard.lock(binding.btnSubmitProductReview, "calificar tu propio producto")
        }
    }

    private fun updateFavoriteUI(productId: String) {
        val isFav = FavoritesManager.isFavorite(this, productId)
        if (isFav) {
            binding.tvDetailFavoriteEmoji.text = "⭐"
            binding.tvDetailFavoriteEmoji.alpha = 1.0f
        } else {
            binding.tvDetailFavoriteEmoji.text = "☆"
            binding.tvDetailFavoriteEmoji.alpha = 0.4f
        }
    }

    private fun showQuantitySelectorDialog(prodName: String, price: Double, actionText: String, onConfirm: (Int) -> Unit) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_select_quantity, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()
        
        val tvValue = view.findViewById<TextView>(R.id.tvQtyDialogValue)
        val tvProductName = view.findViewById<TextView>(R.id.tvQtyDialogProductName)
        val tvTotal = view.findViewById<TextView>(R.id.tvQtyDialogTotal)
        val btnPlus = view.findViewById<View>(R.id.btnQtyDialogPlus)
        val btnMinus = view.findViewById<View>(R.id.btnQtyDialogMinus)
        val btnConfirm = view.findViewById<MaterialButton>(R.id.btnQtyDialogConfirm)
        val btnCancel = view.findViewById<View>(R.id.btnQtyDialogCancel)

        var currentQty = 1
        
        fun updateDialogUI() {
            tvValue.text = currentQty.toString()
            val total = price * currentQty
            tvTotal.text = com.gomezmart.app.util.CurrencyManager.format(total, this)
        }
        
        tvProductName.text = prodName
        btnConfirm.text = actionText
        updateDialogUI()
        
        btnPlus.setOnClickListener {
            currentQty++
            updateDialogUI()
        }
        
        btnMinus.setOnClickListener {
            if (currentQty > 1) {
                currentQty--
                updateDialogUI()
            }
        }
        
        btnConfirm.setOnClickListener {
            onConfirm(currentQty)
            dialog.dismiss()
        }
        
        btnCancel.setOnClickListener { dialog.dismiss() }
        
        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    private fun updateAddToCartUI() {
        binding.btnDetailAddToCartOnly.apply {
            text = "Añadido 🛒"
            setBackgroundColor(Color.parseColor("#059669")) // emerald_600
            setTextColor(Color.WHITE)
        }
    }

    private fun startProductOrderFlow(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, qty: Int) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, "Inicia sesión para pedir", Toast.LENGTH_SHORT).show()
            return
        }
        if (user.uid == sId) {
            Toast.makeText(this, "No puedes pedir en tu propio negocio", Toast.LENGTH_SHORT).show()
            return
        }

        showLocationSelection(prodId, prodName, price, cat, sId, sName, qty)
    }

    private fun showLocationSelection(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, qty: Int) {
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_location_selection, null)
        val dialog = AlertDialog.Builder(this).setView(view).create()

        view.findViewById<View>(R.id.btnLocCurrent).setOnClickListener {
            dialog.dismiss()
            useCurrentLocationForOrder(prodId, prodName, price, cat, sId, sName, qty)
        }
        view.findViewById<View>(R.id.btnLocSaved).setOnClickListener {
            dialog.dismiss()
            showRegisteredLocations(prodId, prodName, price, cat, sId, sName, qty)
        }
        view.findViewById<View>(R.id.btnLocNew).setOnClickListener {
            dialog.dismiss()
            openMapToSelectLocation(prodId, prodName, price, cat, sId, sName, qty)
        }
        view.findViewById<View>(R.id.btnLocPickup).setOnClickListener {
            dialog.dismiss()
            createOrderFromDetail(prodId, prodName, price, cat, sId, sName, 0.0, 0.0, "Retiro en Local", "", qty)
        }
        view.findViewById<View>(R.id.btnCancelLocation).setOnClickListener { dialog.dismiss() }

        dialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        dialog.show()
    }

    private fun useCurrentLocationForOrder(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, qty: Int) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 202)
            return
        }
        
        LocationServices.getFusedLocationProviderClient(this).lastLocation.addOnSuccessListener { loc ->
            if (loc != null) {
                createOrderFromDetail(prodId, prodName, price, cat, sId, sName, loc.latitude, loc.longitude, "Ubicación actual", "", qty)
            } else {
                Toast.makeText(this, "No se pudo obtener tu ubicación", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showRegisteredLocations(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, qty: Int) {
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        lifecycleScope.launch {
            try {
                val locsSnap = db.collection("users").document(myUid).collection("locations").get().await()
                if (locsSnap.isEmpty) {
                    Toast.makeText(this@ProductDetailActivity, "No tienes ubicaciones registradas", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                
                val names = locsSnap.documents.map { it.getString("title") ?: it.getString("name") ?: "Ubicación" }.toTypedArray()
                AlertDialog.Builder(this@ProductDetailActivity)
                    .setTitle("Tus ubicaciones")
                    .setItems(names) { _, which ->
                        val doc = locsSnap.documents[which]
                        val lat = doc.getDouble("lat") ?: doc.getDouble("latitude") ?: 0.0
                        val lng = doc.getDouble("lng") ?: doc.getDouble("longitude") ?: 0.0
                        val addr = doc.getString("address") ?: names[which]
                        val ref = doc.getString("reference") ?: ""
                        
                        createOrderFromDetail(prodId, prodName, price, cat, sId, sName, lat, lng, addr, ref, qty)
                    }
                    .show()
            } catch (e: Exception) {}
        }
    }

    private fun openMapToSelectLocation(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, qty: Int) {
        pendingProdId = prodId
        pendingProdName = prodName
        pendingPrice = price
        pendingCat = cat
        pendingStoreId = sId
        pendingStoreName = sName
        pendingQty = qty
        
        val intent = Intent(this, BusinessMapSelectorActivity::class.java)
        mapSelectorLauncher.launch(intent)
    }

    private fun createOrderFromDetail(prodId: String, prodName: String, price: Double, cat: String, sId: String, sName: String, lat: Double, lng: Double, address: String, reference: String, qty: Int) {
        val myUid = FirebaseAuth.getInstance().currentUser?.uid ?: return
        
        lifecycleScope.launch {
            try {
                val myName = getSharedPreferences("AppPrefs", MODE_PRIVATE).getString("user_full_name", "Comprador") ?: "Comprador"
                val orderId = UUID.randomUUID().toString()
                
                val prodPhoto = (currentLoadedPhotoUrl ?: currentProductPhoto).orEmpty()
                val item = CartItem(
                    productId = prodId,
                    productName = prodName,
                    price = price,
                    quantity = qty,
                    category = cat,
                    photoUrl = prodPhoto.takeIf { it.isNotBlank() }
                )

                val order = OrderModel(
                    id = orderId,
                    buyerId = myUid,
                    buyerName = myName,
                    storeId = sId,
                    storeName = sName,
                    items = listOf(item),
                    totalAmount = price * qty,
                    status = "PENDING",
                    timestamp = FieldValue.serverTimestamp(),
                    deliveryAddress = address,
                    deliveryReference = reference,
                    deliveryLat = lat,
                    deliveryLng = lng
                )

                db.collection("orders").document(orderId).set(order).await()
                
                val chatId = com.gomezmart.app.util.ChatRelayManager.buildDirectChatId(myUid, sId)
                withContext(Dispatchers.IO) {
                    com.gomezmart.app.util.ChatRelayManager.sendDirectMessage(
                        context = applicationContext,
                        chatId = chatId,
                        otherUid = sId,
                        otherName = sName,
                        messageText = "¡He realizado un pedido de $prodName! 🛵 Destino: $address",
                        messageType = "ORDER_ALERT",
                        productId = prodId,
                        productPhoto = prodPhoto,
                        productPrice = price * qty,
                        productCategory = cat,
                        productStoreId = sId,
                        productStoreName = sName,
                        linkedOrderId = orderId,
                        deliveryLat = lat,
                        deliveryLng = lng,
                        deliveryAddress = address,
                        pushType = "order"
                    )
                }

                Toast.makeText(this@ProductDetailActivity, "Pedido realizado con éxito ✅", Toast.LENGTH_LONG).show()
                finish()
                
            } catch (e: Exception) {
                Toast.makeText(this@ProductDetailActivity, "Error al crear pedido", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun loadSimilarAndRecommended(currentProdId: String, sId: String, category: String, sType: String, sLogo: String? = null) {
        val currentName = intent.getStringExtra("PROD_NAME") ?: ""
        val storeName = intent.getStringExtra("STORE_NAME") ?: "Tienda"
        val storeLogo = sLogo ?: intent.getStringExtra("STORE_LOGO")
        
        lifecycleScope.launch {
            if (sId.isNotEmpty()) {
                try {
                    val collectionName = if (sType == "HOTEL") "hotel_rooms" else "inventory"
                    val storeInvRef = db.collection("users").document(sId).collection(collectionName)
                    val similarSnap = storeInvRef.get().await()
                
                val similarList = mutableListOf<MarketplaceProduct>()
                for (doc in similarSnap.documents) {
                    if (doc.id == currentProdId || doc.getBoolean("isDeleted") == true) continue
                    similarList.add(mapToMarketplace(doc, sId, storeName, "", sType)) 
                }
                
                val sortedSimilar = similarList.sortedByDescending { 
                    it.name.lowercase().contains(currentName.lowercase()) || currentName.lowercase().contains(it.name.lowercase()) 
                }

                val displayList = sortedSimilar.take(8)

                if (displayList.isNotEmpty()) {
                    binding.layoutSimilarHeader.visibility = View.VISIBLE
                    binding.rvSimilarProducts.visibility = View.VISIBLE
                    similarAdapter.updateData(displayList)
                } else {
                    binding.layoutSimilarHeader.visibility = View.GONE
                    binding.rvSimilarProducts.visibility = View.GONE
                }
                } catch (e: Exception) {
                    Log.e("ProductDetail", "Error similares: ${e.message}")
                }
            }

            try {
                val settingsSnap = db.collectionGroup("settings")
                    .whereEqualTo("is_online", true)
                    .limit(150)
                    .get().await()

                val publishedStoresById = mutableMapOf<String, Pair<String, String>>()
                for (sDoc in settingsSnap.documents) {
                    if (com.gomezmart.app.util.ModerationReportHelper.isDocBanned(sDoc)) continue
                    val pathParts = sDoc.reference.path.split("/")
                    if (pathParts.size < 2) continue
                    val ownerUid = pathParts[1]
                    val bType = (sDoc.getString("business_type") ?: sDoc.id).uppercase(Locale.ROOT)
                    val matchesType = if (sType == "HOTEL") {
                        bType == "HOTEL"
                    } else {
                        bType != "HOTEL" && bType != "LOANS"
                    }
                    if (!matchesType) continue
                    val bName = sDoc.getString("business_name") ?: continue
                    if (bName.isBlank() || bName.equals("Mi Negocio", ignoreCase = true)) continue
                    val bAddr = sDoc.getString("business_address") ?: ""
                    publishedStoresById[ownerUid] = bName to bAddr
                }

                if (publishedStoresById.isNotEmpty()) {
                    val collGroup = if (sType == "HOTEL") "hotel_rooms" else "inventory"
                    val allInvSnap = db.collectionGroup(collGroup).limit(50).get().await()
                    val recList = mutableListOf<MarketplaceProduct>()
                    
                    for (doc in allInvSnap.documents) {
                        if (doc.id == currentProdId || doc.getBoolean("isDeleted") == true) continue
                        if (com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(doc)) continue
                        
                        val pathParts = doc.reference.path.split("/")
                        val foundStoreId = if (pathParts.size >= 2) pathParts[1] else ""
                        val storeInfo = publishedStoresById[foundStoreId] ?: continue
                        
                        if (foundStoreId != sId && foundStoreId.isNotEmpty()) {
                            recList.add(mapToMarketplace(doc, foundStoreId, storeInfo.first, storeInfo.second, sType))
                        }
                    }

                    val filteredRecs = recList.filter { it.category == category }.toMutableList()
                    if (filteredRecs.size < 5) {
                        filteredRecs.addAll(recList.filter { it.category != category }.take(5 - filteredRecs.size))
                    }

                    if (filteredRecs.isNotEmpty()) {
                        binding.tvRecommendedTitle.visibility = View.VISIBLE
                        binding.rvRecommendedProducts.visibility = View.VISIBLE
                        recommendedAdapter.updateData(filteredRecs.distinctBy { it.id }.take(10))
                    }
                }
            } catch (e: Exception) {
                Log.e("ProductDetail", "Error recomendados: ${e.message}")
            }
        }
    }

    private fun startProductReviewsListener(sId: String, prodId: String, sType: String) {
        if (sId.isEmpty() || prodId.isEmpty()) return
        val collectionName = if (sType == "HOTEL") "hotel_rooms" else "inventory"
        
        productReviewsRegistration?.remove()
        photoUploadNoticeShown = false
        productReviewsRegistration = db.collection("users").document(sId)
            .collection(collectionName).document(prodId).collection("reviews")
            .orderBy("timestamp", com.google.firebase.firestore.Query.Direction.DESCENDING)
            .limit(50)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot == null) return@addSnapshotListener
                val reviews = snapshot.documents.mapNotNull { doc ->
                    if (com.gomezmart.app.util.ModerationReportHelper.isDocHiddenByAdmin(doc)) {
                        return@mapNotNull null
                    }
                    doc.toObject(StoreReview::class.java)?.let { r ->
                        if (r.id.isBlank()) r.copy(id = doc.id) else r
                    }
                }
                    .sortedByDescending { it.timestamp }
                    .distinctBy { it.userId.ifBlank { it.id } }
                productReviewsAdapter.updateData(reviews)

                if (reviews.isNotEmpty()) {
                    val avg = reviews.map { it.rating }.average()
                    val roundedAvg = kotlin.math.round(avg * 10.0) / 10.0
                    binding.tvProductAverageRating.text = "★ ${String.format(Locale.US, "%.1f", avg)} (${reviews.size} opiniones)"
                    binding.tvNoProductReviews.visibility = View.GONE
                    binding.rvProductReviews.visibility = View.VISIBLE
                    db.collection("users").document(sId).collection(collectionName).document(prodId)
                        .update(mapOf("average_rating" to roundedAvg, "review_count" to reviews.size))
                } else {
                    binding.tvProductAverageRating.text = "Sin calificaciones aún"
                    binding.tvNoProductReviews.visibility = View.VISIBLE
                    binding.rvProductReviews.visibility = View.GONE
                }

                val currentUserId = FirebaseAuth.getInstance().currentUser?.uid
                myProductReview = reviews.find { it.userId == currentUserId }

                if (isGuestUser()) {
                    binding.cardAddProductReview.visibility = View.GONE
                } else if (myProductReview != null) {
                    binding.cardAddProductReview.visibility = View.VISIBLE
                    binding.btnSubmitProductReview.text = "ACTUALIZAR CALIFICACIÓN"
                } else {
                    binding.cardAddProductReview.visibility = View.VISIBLE
                    binding.btnSubmitProductReview.text = "PUBLICAR CALIFICACIÓN"
                    binding.btnCancelProductReview.visibility = View.GONE
                }
            }
        
        productReviewsRegistration?.let { registrations.add(it) }
    }

    private fun submitProductReview(sId: String, prodId: String, sType: String) {
        if (requireLoginForGuest("calificar este producto")) return
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, "Inicia sesión para calificar este producto 🔐", Toast.LENGTH_SHORT).show()
            return
        }
        if (user.uid == sId) {
            com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "calificar tu propio producto")
            return
        }

        val comment = binding.etNewProductReviewComment.text.toString().trim()
        val rating = binding.rbNewProductReview.rating.toInt().coerceIn(1, 5)

        val collectionName = if (sType == "HOTEL") "hotel_rooms" else "inventory"
        val reviewId = user.uid
        val review = StoreReview(
            id = reviewId,
            userId = user.uid,
            userName = user.displayName ?: "Comprador GoMezMart",
            userPhotoUrl = user.photoUrl?.toString(),
            comment = comment,
            rating = rating,
            timestamp = System.currentTimeMillis()
        )

        db.collection("users").document(sId)
            .collection(collectionName).document(prodId).collection("reviews")
            .document(reviewId)
            .set(review)
            .addOnSuccessListener {
                Toast.makeText(this, "¡Calificación guardada! ✨", Toast.LENGTH_SHORT).show()
                resetProductReviewForm()
            }
            .addOnFailureListener {
                Toast.makeText(this, "Error al guardar calificación", Toast.LENGTH_SHORT).show()
            }
    }

    private fun resetProductReviewForm() {
        binding.etNewProductReviewComment.setText("")
        binding.rbNewProductReview.rating = 5f
        binding.btnCancelProductReview.visibility = View.GONE
        binding.btnSubmitProductReview.text = if (myProductReview != null) "ACTUALIZAR CALIFICACIÓN" else "PUBLICAR CALIFICACIÓN"
    }

    private fun startEditProductReview(review: StoreReview) {
        if (requireLoginForGuest("editar tu calificación")) return
        binding.etNewProductReviewComment.setText(review.comment)
        binding.rbNewProductReview.rating = review.rating.toFloat()
        binding.btnCancelProductReview.visibility = View.VISIBLE
        binding.btnSubmitProductReview.text = "ACTUALIZAR CALIFICACIÓN"
        
        binding.nsvProductDetail.smoothScrollTo(0, binding.cardAddProductReview.top)
    }

    inner class ProductReviewsAdapter : RecyclerView.Adapter<ProductReviewsAdapter.ViewHolder>() {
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

        inner class ViewHolder(val b: ItemStoreReviewBinding) : RecyclerView.ViewHolder(b.root)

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
                rbReviewStars.rating = item.rating.toFloat()

                val sdf = SimpleDateFormat("dd/MM/yyyy", Locale.getDefault())
                tvReviewDate.text = if (item.timestamp > 0) sdf.format(Date(item.timestamp)) else ""

                if (!item.userPhotoUrl.isNullOrEmpty()) {
                    Glide.with(ivReviewUserPhoto.context)
                        .load(item.userPhotoUrl)
                        .apply(GlideHelper.getOptions(ivReviewUserPhoto.context, showPlaceholder = false))
                        .circleCrop()
                        .into(ivReviewUserPhoto)
                } else {
                    ivReviewUserPhoto.setImageResource(R.drawable.gomezmart_icon)
                }

                val currentUserId = FirebaseAuth.getInstance().currentUser?.uid
                val isOwnReview = currentUserId != null && item.userId == currentUserId
                btnEditReview.visibility = if (isOwnReview) View.VISIBLE else View.GONE
                btnEditReview.setOnClickListener { startEditProductReview(item) }

                if (!isOwnReview && item.userId.isNotBlank()) {
                    btnReportReview.visibility = View.VISIBLE
                    btnReportReview.setOnClickListener {
                        val collName = if (currentStoreType.equals("HOTEL", ignoreCase = true)) "hotel_rooms" else "inventory"
                        val reviewDocId = item.id.ifBlank { item.userId }
                        com.gomezmart.app.util.ModerationReportHelper.showReportReviewDialog(
                            activity = this@ProductDetailActivity,
                            reviewAuthorUid = item.userId,
                            reviewAuthorName = item.userName.ifBlank { "Usuario" },
                            reviewDocPath = "users/$currentStoreId/$collName/$currentProductId/reviews/$reviewDocId",
                            reviewPreview = item.comment,
                            businessType = currentStoreType
                        )
                    }
                } else {
                    btnReportReview.visibility = View.GONE
                }
            }
        }

        override fun getItemCount() = items.size
    }

    private fun mapToMarketplace(doc: DocumentSnapshot, sId: String, sName: String, sAddr: String, sType: String): MarketplaceProduct {
        val name = if (sType == "HOTEL") "Habitación ${doc.getString("number")}" else doc.getString("nombre") ?: "Producto"
        val desc = doc.getString("descripcion") ?: doc.getString("specificDescription") ?: doc.getString("description") ?: ""
        val price = if (sType == "HOTEL") doc.getDouble("baseRate") ?: 0.0 else doc.getDouble("precioVenta") ?: 0.0
        val cat = doc.getString("categoria") ?: doc.getString("type") ?: "General"

        return MarketplaceProduct(
            id = doc.id,
            name = name,
            category = cat,
            price = price,
            description = desc,
            photoUrl = doc.getString("photoUrl"),
            storeId = sId,
            storeName = sName,
            storeAddress = sAddr,
            storeType = sType,
            averageRating = doc.getDouble("average_rating") ?: 0.0,
            reviewCount = (doc.getLong("review_count") ?: 0L).toInt()
        )
    }

    private fun navigateToProduct(p: MarketplaceProduct) {
        val intent = Intent(this, ProductDetailActivity::class.java).apply {
            putExtra("PROD_ID", p.id)
            putExtra("PROD_NAME", p.name)
            putExtra("PROD_DESC", p.description)
            putExtra("PROD_PRICE", p.price)
            putExtra("PROD_CAT", p.category)
            putExtra("PROD_PHOTO", p.photoUrl)
            putExtra("STORE_ID", p.storeId)
            putExtra("STORE_NAME", p.storeName.ifBlank { currentStoreName })
            putExtra("STORE_ADDR", p.storeAddress)
            putExtra("STORE_LOGO", p.storeLogoUrl)
            putExtra("STORE_TYPE", p.storeType)
        }
        startActivityWithFade(intent)
        finish()
    }

    inner class SmallProductAdapter(
        private val onProductClick: (MarketplaceProduct) -> Unit,
        @Suppress("UNUSED_PARAMETER") private val onSeeMoreStoreClick: (() -> Unit)? = null
    ) : RecyclerView.Adapter<SmallProductAdapter.ViewHolder>() {
        private var items = listOf<MarketplaceProduct>()

        fun updateData(newList: List<MarketplaceProduct>) {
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

        inner class ViewHolder(val b: ItemRecentlyViewedBinding) : RecyclerView.ViewHolder(b.root)
        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) = ViewHolder(ItemRecentlyViewedBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val p = items[position]
            with(holder.b) {
                tvRecentProductName.text = p.name
                tvRecentProductPrice.text = if (p.storeType == "HOTEL") {
                    "${com.gomezmart.app.util.CurrencyManager.format(p.price, root.context)} / noche"
                } else {
                    com.gomezmart.app.util.CurrencyManager.format(p.price, root.context)
                }
                tvRecentProductPrice.setTextColor(ContextCompat.getColor(root.context, R.color.slate_900))

                if (p.reviewCount > 0) {
                    tvRecentProductRating.visibility = View.VISIBLE
                    tvRecentProductRating.text = "★ ${String.format(Locale.US, "%.1f", p.averageRating)} (${p.reviewCount})"
                    tvRecentProductRating.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    tvRecentProductRating.setTextColor(Color.parseColor("#B45309"))
                } else {
                    tvRecentProductRating.visibility = View.GONE
                }

                ivRecentProductImage.setPadding(0, 0, 0, 0)
                ivRecentProductImage.scaleType = ImageView.ScaleType.FIT_CENTER
                ivRecentProductImage.setBackgroundColor(Color.TRANSPARENT)

                com.gomezmart.app.util.ProductCardVisualHelper.loadProductImage(
                    imageView = ivRecentProductImage,
                    model = p.photoUrl?.takeIf { it.isNotBlank() },
                    preferThumbnail = true
                )
                root.setOnClickListener { onProductClick(p) }
            }
        }
        override fun getItemCount() = items.size
    }
}
