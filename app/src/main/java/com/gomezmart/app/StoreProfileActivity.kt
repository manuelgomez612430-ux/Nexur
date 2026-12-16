package com.gomezmart.app

import android.Manifest
import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.animation.PropertyValuesHolder
import android.animation.ValueAnimator
import android.os.Build
import android.view.MotionEvent
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.animation.LinearInterpolator
import android.content.ClipData
import android.app.Dialog
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.util.Log
import android.util.TypedValue
import android.graphics.drawable.GradientDrawable
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.RelativeLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.core.widget.addTextChangedListener
import androidx.lifecycle.lifecycleScope
import com.gomezmart.app.util.CurrencyManager
import com.google.android.material.bottomsheet.BottomSheetDialog
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import androidx.viewpager2.widget.ViewPager2
import com.bumptech.glide.Glide
import com.google.android.material.tabs.TabLayout
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.Priority
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.load.resource.drawable.DrawableTransitionOptions
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.google.android.material.tabs.TabLayoutMediator
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.Query
import com.canhub.cropper.CropImageContract
import com.canhub.cropper.CropImageContractOptions
import com.canhub.cropper.CropImageOptions
import com.canhub.cropper.CropImageView
import com.google.android.material.textfield.TextInputEditText
import com.google.firebase.firestore.SetOptions
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.data.PaymentMethod
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.data.StoreFollower
import com.gomezmart.app.data.StoreModel
import com.gomezmart.app.data.StoreReview
import com.gomezmart.app.data.StoreSection
import com.gomezmart.app.data.StoreUpdate
import com.gomezmart.app.adapter.StoreFollowersAdapter
import com.gomezmart.app.adapter.StoreProductsAdapter
import com.gomezmart.app.adapter.StoreRecommendationsAdapter
import com.gomezmart.app.adapter.StoreReviewsAdapter
import androidx.activity.viewModels
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.repeatOnLifecycle
import com.gomezmart.app.viewmodel.StoreProfileViewModel
import com.gomezmart.app.adapter.StoreUpdatesAdapter
import com.gomezmart.app.adapter.StoreSectionImageAdapter
import com.gomezmart.app.dialog.StoreBackgroundStudioDialog
import com.gomezmart.app.dialog.StoreFullScreenGalleryDialog
import com.gomezmart.app.dialog.StoreSectionImagesDialog
import com.gomezmart.app.util.BillingManager
import com.gomezmart.app.databinding.ActivityStoreProfileBinding
import com.gomezmart.app.databinding.BottomSheetImageSourcePickerBinding
import com.gomezmart.app.databinding.BottomSheetStoreLogoOptionsBinding
import com.gomezmart.app.databinding.ItemMarketplaceGridProductBinding
import com.gomezmart.app.databinding.ItemStoreFollowerBinding
import com.gomezmart.app.databinding.ItemStoreHorizontalBinding
import com.gomezmart.app.databinding.ItemStoreReviewBinding
import com.gomezmart.app.databinding.ItemStoreUpdateBinding
import com.google.android.material.bottomsheet.BottomSheetBehavior
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.gomezmart.app.network.SupabaseManager
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.SocialShareHelper
import androidx.core.content.FileProvider
import android.location.Geocoder
import java.io.File
import java.io.FileOutputStream
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import org.osmdroid.util.GeoPoint
import org.osmdroid.views.CustomZoomButtonsController
import org.osmdroid.views.MapView
import org.osmdroid.views.overlay.Marker
import java.text.SimpleDateFormat
import java.util.*
import com.gomezmart.app.util.tr

class StoreProfileActivity : BaseActivity() {

    private lateinit var storeProfileBinding: ActivityStoreProfileBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private val viewModel: StoreProfileViewModel by viewModels()
    
    private var storeRegistration: ListenerRegistration? = null
    private var ownerIdentityRegistration: ListenerRegistration? = null
    private var productsRegistration: ListenerRegistration? = null
    private var updatesRegistration: ListenerRegistration? = null
    private var lastStoreSnapshot: com.google.firebase.firestore.DocumentSnapshot? = null
    private var lastOwnerSnapshot: com.google.firebase.firestore.DocumentSnapshot? = null
    private var storePlanTier: com.gomezmart.app.util.UserPlanVisualHelper.PlanTier =
        com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL
    private var storeIdentityState: com.gomezmart.app.util.UserPlanVisualHelper.IdentityPlanState =
        com.gomezmart.app.util.UserPlanVisualHelper.IdentityPlanState()
    
    private lateinit var reviewsAdapter: StoreReviewsAdapter
    private lateinit var recommendationsAdapter: StoreRecommendationsAdapter
    private lateinit var productsAdapter: StoreProductsAdapter
    private lateinit var storeUpdatesAdapter: StoreUpdatesAdapter
    private var currentStoreUpdates: List<StoreUpdate> = emptyList()
    private var allStoreProducts = mutableListOf<MarketplaceProduct>()
    private var storeId: String = ""
    private var isOwner: Boolean = false
    private var isClientPreviewMode: Boolean = false
    /** El dueño abrió su propio negocio desde una lista pública (Mercado, chats, buscador…): entra como cliente. */
    private var isSelfVisitorView: Boolean = false
    private val isEditingStore: Boolean get() = isOwner && !isClientPreviewMode
    private var activeSettingsDocId: String = "business"
    private var loanSectionController: com.gomezmart.app.view.LoanStoreSectionController? = null
    private var currentLoanConfig: com.gomezmart.app.data.LoanStoreConfig = com.gomezmart.app.data.LoanStoreConfig()
    private var currentLoanPlans: MutableList<com.gomezmart.app.data.LoanPlan> = mutableListOf()
    private var productSectionController: com.gomezmart.app.view.ProductStoreSectionController? = null
    private var currentProductConfig: com.gomezmart.app.data.ProductStoreConfig = com.gomezmart.app.data.ProductStoreConfig()
    private var currentStorePromos: MutableList<com.gomezmart.app.data.StorePromoBanner> = mutableListOf()
    private var billingManager: BillingManager? = null
    private var isStoreVerified: Boolean = false
    private var cachedAverageRating: Double = 0.0
    private var cachedReviewCount: Int = 0
    private var cachedFollowersCount: Int = 0
    private var currentReviewsList: List<StoreReview> = emptyList()
    private var currentFollowersList: List<StoreFollower> = emptyList()
    private var isFollowingStore: Boolean = false
    private var isFollowActionInFlight: Boolean = false
    private var followersSheetAdapter: StoreFollowersAdapter? = null
    private var followersSheetCountView: TextView? = null
    private var followersSheetEmptyView: TextView? = null
    private var followersSheetRecyclerView: RecyclerView? = null
    private var pendingOpenFollowersSheet: Boolean = false
    private var myReview: StoreReview? = null

    private var currentLat = 0.0
    private var currentLng = 0.0
    private var storePhone = ""
    private var storeLogoUrl: String? = null
    private var storeLogoPosition: String = "LEFT" // "LEFT", "CENTER", "RIGHT"
    private var storeLogoFrameId: String = ""
    private var storeCoverUrl: String? = null
    private var storeDisplayName: String = ""
    private var storeDisplayNameStyled: String = ""
    private var storeDescription: String = ""
    private var storeDescriptionStyled: String = ""
    private var isStoreDescExpanded: Boolean = false
    private var storeOwnerName: String = ""
    private var storeOwnerNameStyled: String = ""
    private var storeAddress: String = ""
    private var storeAddressStyled: String = ""
    private var isStoreOnline: Boolean = false
    private var isStoreBanned: Boolean = false
    private var storeBanReason: String = ""
    private var businessType = "PRODUCTS"
    private val paymentMethods = mutableListOf<PaymentMethod>()
    private val extraSections = mutableListOf<StoreSection>()

    // Cinta continua infinita de métodos de pago (Marquee)
    private var paymentMarqueeAnimator: ValueAnimator? = null
    private val paymentMarqueeHandler = Handler(Looper.getMainLooper())
    private var paymentMarqueeSingleWidth = 0
    private var isUserTouchingPaymentMarquee = false
    private var isPaymentMarqueeActive = false

    private var headerBgType: String = "NONE" // "NONE", "COLOR", "GRADIENT", "IMAGE"
    private var headerBgValue: String = ""
    private var headerBgOverlay: Double = 0.45
    private var headerTextTheme: String = "DARK" // "DARK" or "LIGHT"

    private var descBgType: String = "NONE" // "NONE", "COLOR", "GRADIENT", "IMAGE"
    private var descBgValue: String = ""
    private var descBgOverlay: Double = 0.45
    private var descTextTheme: String = "DARK" // "DARK" or "LIGHT"

    private var currentCropType = "" // "LOGO", "COVER", "SECTION", "HEADER_BG", "DESC_BG"
    private var currentTargetSectionId: String? = null
    private var cameraImageUri: Uri? = null

    private val cropImage = registerForActivityResult(CropImageContract()) { result ->
        if (result.isSuccessful) {
            val uriContent = result.uriContent ?: return@registerForActivityResult
            when (currentCropType) {
                "LOGO" -> uploadInlineImage(uriContent, "LOGO")
                "COVER" -> uploadInlineImage(uriContent, "COVER")
                "SECTION" -> uploadMultipleSectionImages(listOf(uriContent))
                "SECTION_REPLACE" -> replaceSectionImage(uriContent)
                "HEADER_BG" -> uploadInlineImage(uriContent, "HEADER_BG")
                "DESC_BG" -> uploadInlineImage(uriContent, "DESC_BG")
            }
        }
    }

    private val takePhotoLauncher = registerForActivityResult(ActivityResultContracts.TakePicture()) { success ->
        if (success && cameraImageUri != null) {
            startCrop(cameraImageUri!!, currentCropType)
        }
    }

    private val cameraPermissionLauncher = registerForActivityResult(ActivityResultContracts.RequestPermission()) { isGranted ->
        if (isGranted) {
            openCamera(currentCropType)
        } else {
            Toast.makeText(this, tr(R.string.c_se_requiere_permiso_de_camara_para), Toast.LENGTH_SHORT).show()
        }
    }

    private val pickLogoLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { startCrop(it, "LOGO") }
    }

    private val pickCoverLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { startCrop(it, "COVER") }
    }

    private val pickHeaderBgLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { startCrop(it, "HEADER_BG") }
    }

    private val pickDescBgLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        uri?.let { startCrop(it, "DESC_BG") }
    }

    private val pickSectionImagesLauncher = registerForActivityResult(ActivityResultContracts.GetMultipleContents()) { uris ->
        if (uris.isNotEmpty()) {
            uploadMultipleSectionImages(uris)
        }
    }

    private val mapSelectorLauncher = registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        if (result.resultCode == RESULT_OK) {
            val data = result.data
            val lat = data?.getDoubleExtra("LAT", 0.0) ?: 0.0
            val lng = data?.getDoubleExtra("LNG", 0.0) ?: 0.0
            val addr = data?.getStringExtra("ADDRESS")?.trim().orEmpty()
            val city = data?.getStringExtra("CITY")?.trim().orEmpty()
            val region = data?.getStringExtra("REGION")?.trim().orEmpty()
            val country = data?.getStringExtra("COUNTRY")?.trim().orEmpty()
            val countryCode = data?.getStringExtra("COUNTRY_CODE")?.trim().orEmpty()
            val postalCode = data?.getStringExtra("POSTAL_CODE")?.trim().orEmpty()
            saveInlineLocation(lat, lng, addr, city, region, country, countryCode, postalCode)
        }
    }

    private var storeMapView: MapView? = null
    private var mapInitJob: Job? = null
    private val carouselHandlers = mutableListOf<Pair<Handler, Runnable>>()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        storeProfileBinding = ActivityStoreProfileBinding.inflate(layoutInflater)
        setContentView(storeProfileBinding.root)

        // Manejar insets para evitar que la barra superior o el botón flotante choquen con las barras del sistema
        applyWindowInsets(storeProfileBinding.nsvStoreProfile, applyTop = true, applyBottom = false)
        applyWindowInsetsMargins(storeProfileBinding.layoutBottomActionBar, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(storeProfileBinding.btnOwnerVerifiedBadgeStatus, applyTop = false, applyBottom = true)

        val deepLinkData = intent.data
        val deepStoreId = deepLinkData?.getQueryParameter("id")
        val deepStoreType = deepLinkData?.getQueryParameter("type")
        val deepStoreName = deepLinkData?.getQueryParameter("name")

        storeId = intent.getStringExtra("STORE_ID") ?: deepStoreId ?: auth.currentUser?.uid ?: ""
        if (storeId.isEmpty()) {
            Toast.makeText(this, tr(R.string.c_tienda_no_disponible), Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        val storeName = intent.getStringExtra("STORE_NAME") ?: deepStoreName ?: ""
        storeDisplayName = storeName
        val currentUid = auth.currentUser?.uid
        // La propiedad del negocio se determina EXCLUSIVAMENTE por el UID autenticado, jamás por un extra del Intent.
        isOwner = !currentUid.isNullOrBlank() && storeId == currentUid
        // Solo el panel del dueño (IS_OWNER) abre el editor si realmente es el dueño autenticado.
        isSelfVisitorView = isOwner && !intent.getBooleanExtra("IS_OWNER", false)
        isClientPreviewMode = isSelfVisitorView
        applyWindowInsetsMargins(storeProfileBinding.cardOwnSelfVisitBar, applyTop = false, applyBottom = true)
        applyWindowInsetsMargins(storeProfileBinding.cardOwnSelfVisitPill, applyTop = false, applyBottom = true)
        if (isOwner) {
            showLoadingOverlay()
        } else {
            storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.GONE
        }
        val rawForcedRubro = (intent.getStringExtra("FORCE_RUBRO") ?: deepStoreType)?.trim()
        val forcedRubro = rawForcedRubro?.takeIf {
            it in setOf("PRODUCTS", "HOTEL", "LOANS", "SERVICES", "business")
        }
        if (!forcedRubro.isNullOrEmpty()) {
            businessType = forcedRubro
            activeSettingsDocId = forcedRubro
        }
        if (intent.getBooleanExtra("OPEN_FOLLOWERS", false)) {
            pendingOpenFollowersSheet = true
        }
        setupLoanSectionController()
        setupProductSectionController()
        
        storeProfileBinding.btnBackStoreProfile.setOnClickListener { finish() }
        storeProfileBinding.btnReportStoreProfile.visibility = if (isOwner) View.GONE else View.VISIBLE
        storeProfileBinding.btnReportStoreProfile.setOnClickListener {
            val name = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() }.ifBlank { "Tienda GoMezMart" }
            com.gomezmart.app.util.ModerationReportHelper.showReportStoreDialog(
                activity = this,
                storeOwnerUid = storeId,
                storeName = name,
                businessType = businessType
            )
        }
        storeProfileBinding.btnShareStoreProfile.setOnClickListener {
            val name = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() }.ifBlank { "Tienda GoMezMart" }
            val addr = storeAddress.ifBlank { storeProfileBinding.tvProfileStoreAddress.text.toString() }
            SocialShareHelper.shareStoreExternal(
                activity = this,
                storeId = storeId,
                storeName = name,
                storeLogo = storeLogoUrl,
                storeType = businessType,
                storeAddress = addr
            )
        }
        storeProfileBinding.btnChatStoreOwner.setOnClickListener {
            openChatWithStoreOwner(storeId, storeDisplayName.ifEmpty { "Tienda" })
        }
        storeProfileBinding.layoutStoreRatingSummary.setOnClickListener {
            storeProfileBinding.nsvStoreProfile.smoothScrollTo(0, storeProfileBinding.tvReviewsSectionTitle.top)
        }
        storeProfileBinding.tvStoreFollowersPill.setOnClickListener {
            showFollowersBottomSheetDialog()
        }
        storeProfileBinding.ivVerifiedBadgeStore.setOnClickListener {
            showVerifiedBadgeInfoDialog()
        }
        storeProfileBinding.pillStoreVerified.setOnClickListener {
            showVerifiedBadgeInfoDialog()
        }
        storeProfileBinding.ivProfileLogoVerifiedSeal.setOnClickListener {
            showVerifiedBadgeInfoDialog()
        }
        storeProfileBinding.btnFollowStore.visibility = View.VISIBLE
        storeProfileBinding.btnFollowStore.setOnClickListener {
            if (isOwner) {
                com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "seguirte a ti mismo")
            } else {
                toggleFollowStore()
            }
        }
        if (isOwner) {
            billingManager = BillingManager(this) { _, _ ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        recomputeStoreIdentityAndUI()
                    }
                }
            }
            billingManager?.startConnection()
            setupOwnerLiveEditorUI()
            prePopulateFromLocalCache()
        }

        setupReviewsRecyclerView()
        setupRecommendationsRecyclerView()
        setupProductsRecyclerView()
        observeViewModel()
        startStoreListener(storeId, forcedRubro)
        startOwnerIdentityListener(storeId)
        startReviewsListener(storeId)
        startFollowersListener(storeId)

        storeProfileBinding.btnSubmitReview.setOnClickListener { 
            if (requireLoginForGuest(tr(R.string.c_publicar_un_comentario_o_resena))) return@setOnClickListener
            submitReview() 
        }
        
        storeProfileBinding.etNewReviewComment.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus && isGuestUser()) {
                storeProfileBinding.etNewReviewComment.clearFocus()
                requireLoginForGuest(tr(R.string.c_publicar_un_comentario_o_resena))
            }
        }
        
        storeProfileBinding.btnCancelReview.setOnClickListener {
            if (myReview != null || isGuestUser()) {
                storeProfileBinding.cardAddReview.visibility = View.GONE
            }
            storeProfileBinding.etNewReviewComment.setText("")
            storeProfileBinding.rbNewReview.rating = 5f
        }

        val onEmptyReviewAction = {
            if (isGuestUser()) {
                requireLoginForGuest(tr(R.string.c_publicar_un_comentario_o_resena))
            } else if (!isOwner && storeProfileBinding.cardAddReview.visibility == View.VISIBLE) {
                storeProfileBinding.nsvStoreProfile.smoothScrollTo(0, storeProfileBinding.cardAddReview.top)
                storeProfileBinding.etNewReviewComment.requestFocus()
            }
        }
        storeProfileBinding.btnEmptyReviewCta.setOnClickListener { onEmptyReviewAction() }
        storeProfileBinding.cardEmptyReviews.setOnClickListener {
            if (!isOwner) onEmptyReviewAction()
        }
        
        storeProfileBinding.tvProfileStoreAddress.setOnClickListener {
            if (isEditingStore) showInlineAddressOptions() else openGoogleMaps()
        }
        storeProfileBinding.btnHowToGetThere.setOnClickListener { openGoogleMaps() }

        storeProfileBinding.btnContactWhatsApp.setOnClickListener {
            if (isOwner) {
                com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "escribirte a ti mismo")
                return@setOnClickListener
            }
            if (storePhone.isNotEmpty()) {
                val formatted = CurrencyManager.formatWhatsAppNumber(storePhone, this)
                val url = "https://api.whatsapp.com/send?phone=$formatted"
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(url))
                startActivity(intent)
            }
        }

        if (!isOwner) {
            storeProfileBinding.cardBottomCatalogButton.setOnClickListener {
                if (businessType == "LOANS") openLoanPreRequestSheet() else showCatalogBottomSheetDialog()
            }
            storeProfileBinding.btnOpenStoreCatalog.setOnClickListener {
                if (businessType == "LOANS") openLoanPreRequestSheet() else showCatalogBottomSheetDialog()
            }
            setupScrollAnimationForCatalogButton()
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        storeRegistration?.remove()
        productsRegistration?.remove()
        updatesRegistration?.remove()

        val deepLinkData = intent.data
        val deepStoreId = deepLinkData?.getQueryParameter("id")
        val deepStoreType = deepLinkData?.getQueryParameter("type")
        val deepStoreName = deepLinkData?.getQueryParameter("name")

        storeId = intent.getStringExtra("STORE_ID") ?: deepStoreId ?: auth.currentUser?.uid ?: ""
        if (storeId.isNotEmpty()) {
            val storeName = intent.getStringExtra("STORE_NAME") ?: deepStoreName ?: ""
            storeDisplayName = storeName
            val currentUid = auth.currentUser?.uid
            isOwner = !currentUid.isNullOrBlank() && storeId == currentUid
            isSelfVisitorView = isOwner && !intent.getBooleanExtra("IS_OWNER", false)
            isClientPreviewMode = isSelfVisitorView
            val rawForcedRubro = (intent.getStringExtra("FORCE_RUBRO") ?: deepStoreType)?.trim()
            val forcedRubro = rawForcedRubro?.takeIf {
                it in setOf("PRODUCTS", "HOTEL", "LOANS", "SERVICES", "business")
            }
            if (!forcedRubro.isNullOrEmpty()) {
                businessType = forcedRubro
                activeSettingsDocId = forcedRubro
            }
            applyEditorOrPreviewVisibility()
            updateOwnerPublishButtonUI()
            applyOwnSelfVisitBar()
            if (isOwner) {
                showLoadingOverlay()
            } else {
                storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.GONE
            }
            if (intent.getBooleanExtra("OPEN_FOLLOWERS", false)) {
                pendingOpenFollowersSheet = true
            }
            startStoreListener(storeId, forcedRubro)
        }
    }

    private fun setupProductsRecyclerView() {
        productsAdapter = StoreProductsAdapter { product ->
            openProductDetail(product)
        }
        storeProfileBinding.rvStoreProductsProfile.layoutManager = com.gomezmart.app.util.ProductGridSpacingDecoration.staggeredTwoColumns()
        com.gomezmart.app.util.ProductGridSpacingDecoration.applyTo(storeProfileBinding.rvStoreProductsProfile, 10f)
        storeProfileBinding.rvStoreProductsProfile.adapter = productsAdapter
    }

    private fun openProductDetail(p: MarketplaceProduct) {
        val intent = Intent(this, ProductDetailActivity::class.java).apply {
            putExtra("PROD_ID", p.id)
            putExtra("PROD_NAME", p.name)
            putExtra("PROD_DESC", p.description)
            putExtra("PROD_PRICE", p.price)
            putExtra("PROD_CAT", p.category)
            putExtra("PROD_PHOTO", p.photoUrl)
            putExtra("PROD_ASPECT", p.cardAspectRatio)
            putStringArrayListExtra("PROD_PHOTOS", ArrayList(p.resolvedPhotoUrls()))
            putExtra("STORE_ID", storeId)
            putExtra("STORE_NAME", storeProfileBinding.tvProfileStoreName.text.toString())
            putExtra("STORE_ADDR", storeProfileBinding.tvProfileStoreAddress.text.toString())
            putExtra("STORE_TYPE", businessType)
        }
        startActivityWithFade(intent)
    }

    private companion object {
        const val STORE_CATALOG_QUERY_LIMIT = 1000L
    }

    private var lastStoreProductsId: String? = null
    private var lastStoreProductsType: String? = null
    private fun loadStoreProducts(sId: String, sType: String) {
        if (sId.isEmpty()) return
        if (sType == "LOANS") {
            productsRegistration?.remove()
            allStoreProducts.clear()
            storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE
            return
        }
        if (productsRegistration != null && sId == lastStoreProductsId && sType == lastStoreProductsType) return
        lastStoreProductsId = sId
        lastStoreProductsType = sType
        val coll = if (sType == "HOTEL") "hotel_rooms" else "inventory"
        
        productsRegistration?.remove()
        productsRegistration = db.collection("users").document(sId).collection(coll)
            // Los borrados (isDeleted) también ocupan el límite: con 100 se perdían productos
            // vigentes en tiendas con inventario grande o con muchos borrados.
            .limit(STORE_CATALOG_QUERY_LIMIT)
            .addSnapshotListener { snapshot, e ->
                if (e != null) {
                    android.util.Log.e("StoreProfile", "No se pudo cargar el catálogo de $sId/$coll", e)
                }
                if (snapshot == null) return@addSnapshotListener
                if (snapshot.size() >= STORE_CATALOG_QUERY_LIMIT) {
                    android.util.Log.w("StoreProfile", "El catálogo de $sId llegó al límite de $STORE_CATALOG_QUERY_LIMIT documentos")
                }
                
                // Productos solo de inventario o incompletos: el público no los ve.
                var hiddenInternalCount = 0
                val hotelRooms = mutableListOf<HotelRoomCard>()

                // Filtramos localmente para ser compatibles con cualquier versión de datos
                val productList = snapshot.documents.mapNotNull { doc ->
                    if (doc.getBoolean("isDeleted") == true) return@mapNotNull null

                    val avgRat = doc.getDouble("average_rating") ?: 0.0
                    val revCnt = (doc.getLong("review_count") ?: 0L).toInt()
                    if (sType == "HOTEL") {
                        val number = doc.getString("number") ?: return@mapNotNull null
                        val room = runCatching { doc.toObject(com.gomezmart.app.data.HotelRoomEntity::class.java) }
                            .getOrNull() ?: return@mapNotNull null
                        val urls = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.photoSlots(room)
                            .map { it.url }
                            .filter { com.gomezmart.app.util.ProductMarketplacePolicy.isHttpUrl(it) }
                        val points = com.gomezmart.app.util.HotelRoomAmenities.decode(room.amenities)
                        val description = listOfNotNull(
                            points.takeIf { it.isNotEmpty() }?.joinToString(" · "),
                            room.specificDescription?.takeIf { it.isNotBlank() },
                            room.description?.takeIf { it.isNotBlank() && points.isEmpty() }
                        ).joinToString("\n")
                        hotelRooms.add(
                            HotelRoomCard(
                                room = room,
                                product = MarketplaceProduct(
                                    id = doc.id,
                                    name = "Habitación $number",
                                    category = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.normalizeTypeName(room.type),
                                    price = room.baseRate,
                                    description = description,
                                    photoUrl = urls.firstOrNull() ?: room.photoUrl,
                                    photoUrls = urls,
                                    storeId = sId,
                                    storeName = storeDisplayName,
                                    storeAddress = storeAddress,
                                    storeLogoUrl = storeLogoUrl,
                                    storeType = "HOTEL",
                                    averageRating = avgRat,
                                    reviewCount = revCnt
                                )
                            )
                        )
                        null
                    } else {
                        val stockVal = (doc.getLong("stock") ?: -1L).toInt()
                        val eligible = runCatching {
                            com.gomezmart.app.util.ProductMarketplacePolicy.isDocumentEligibleForPublicMarketplace(doc)
                        }.getOrDefault(false)
                        if (!eligible) {
                            hiddenInternalCount++
                            return@mapNotNull null
                        }
                        val urls = com.gomezmart.app.util.ProductMarketplacePolicy.extractPhotoUrlsFromDocument(doc)
                        MarketplaceProduct(
                            id = doc.id,
                            name = doc.getString("nombre") ?: "Producto",
                            category = doc.getString("categoria")?.takeIf { it.isNotBlank() } ?: "General",
                            price = doc.getDouble("precioVenta") ?: 0.0,
                            description = doc.getString("descripcion") ?: "",
                            photoUrl = urls.firstOrNull() ?: doc.getString("photoUrl"),
                            photoUrls = urls,
                            cardAspectRatio = com.gomezmart.app.util.ProductMarketplacePolicy.CardFormat
                                .fromCode(doc.getString("cardAspectRatio")).code,
                            publishToMarketplace = doc.getBoolean("publishToMarketplace") ?: true,
                            marketplaceEligible = true,
                            aiEnhanced = doc.getBoolean("aiEnhanced") ?: false,
                            storeId = sId,
                            storeName = storeDisplayName,
                            storeAddress = storeAddress,
                            storeLogoUrl = storeLogoUrl,
                            storeType = sType,
                            averageRating = avgRat,
                            reviewCount = revCnt,
                            isStoreVerified = isStoreVerified,
                            stock = stockVal
                        )
                    }
                }
                
                if (sType == "HOTEL") {
                    hotelRoomCards = hotelRooms
                    renderHotelRooms()
                    return@addSnapshotListener
                }

                allStoreProducts.clear()
                allStoreProducts.addAll(productList)
                storeHiddenInternalCount = hiddenInternalCount
                productsAdapter.updateData(productList)
                if (sType == "PRODUCTS") {
                    productSectionController?.updateProductsOnly(productList)
                }
                refreshInternalOnlyBanner()
                renderCatalogCount(productList)
            }
    }

    private fun renderCatalogCount(list: List<MarketplaceProduct>) {
        if (list.isNotEmpty() && (!isOwner || isClientPreviewMode)) {
            storeProfileBinding.tvCatalogBadgeCount.visibility = View.VISIBLE
            storeProfileBinding.tvCatalogBadgeCount.text = list.size.toString()
        } else {
            storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE
        }
        storeProfileBinding.tvNoStoreProducts.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
        storeProfileBinding.rvStoreProductsProfile.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
    }

    /** Habitación leída de la nube junto con su tarjeta para la página. */
    private data class HotelRoomCard(
        val room: com.gomezmart.app.data.HotelRoomEntity,
        val product: MarketplaceProduct
    ) {
        /** Libre: misma regla que el panel del hotel y Nexi (estado FREE). */
        val isFree: Boolean get() = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isRoomFree(room.status)
        val isPublic: Boolean get() = isFree && com.gomezmart.app.util.HotelRoomMarketplaceReadiness.isReady(room)
    }

    private var hotelRoomCards: List<HotelRoomCard> = emptyList()

    /** Habitaciones que se listan con detalle a un cliente: libres y con fotos y características. */
    private val publicHotelRooms: List<MarketplaceProduct>
        get() = hotelRoomCards.filter { it.isPublic }.map { it.product }

    private val hotelPublicAvailability: com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability
        get() = com.gomezmart.app.util.HotelRoomMarketplaceReadiness.publicAvailability(
            freeRooms = hotelRoomCards.count { it.isFree },
            freeReadyRooms = hotelRoomCards.count { it.isPublic }
        )

    /**
     * Pinta las habitaciones del hospedaje: el dueño en el editor ve todas; un cliente (o el dueño
     * en vista de cliente) solo las libres y completas. "Disponible"/"Lleno" depende solo de si hay
     * habitaciones libres (igual que el panel y Nexi), no de las fotos.
     */
    private fun renderHotelRooms() {
        if (businessType != "HOTEL") return
        val visible = if (isEditingStore) hotelRoomCards.map { it.product } else publicHotelRooms
        updateHotelAvailabilityStatus(hotelRoomCards.any { it.isFree })
        refreshHiddenFreeRoomsHint()
        allStoreProducts.clear()
        allStoreProducts.addAll(visible)
        storeHiddenInternalCount = 0
        productsAdapter.updateData(visible)
        refreshInternalOnlyBanner()
        // Sin número exacto de habitaciones libres: solo "Disponible" / "Lleno"
        storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE
        storeProfileBinding.tvNoStoreProducts.visibility = if (visible.isEmpty()) View.VISIBLE else View.GONE
        storeProfileBinding.rvStoreProductsProfile.visibility = if (visible.isEmpty()) View.GONE else View.VISIBLE
        applyHotelCatalogButtonLabel()
    }

    /**
     * Botón de abajo para clientes: "Ver habitaciones disponibles" (hay libres con fotos), "Consultar
     * disponibilidad" (hay libres pero sin detalle publicado: abre el chat) o "Lleno".
     */
    private fun applyHotelCatalogButtonLabel() {
        if (businessType != "HOTEL") return
        val availability = hotelPublicAvailability
        val (icon, label, color) = when (availability) {
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.SHOW_ROOMS ->
                Triple("🛎️", "VER HABITACIONES DISPONIBLES", R.color.purple_600)
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.ASK_BY_CHAT ->
                Triple("💬", "CONSULTAR DISPONIBILIDAD", R.color.purple_600)
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.FULL ->
                Triple("🚫", "LLENO", R.color.slate_500)
        }
        if (!isOwner) {
            storeProfileBinding.tvCatalogButtonIcon.text = icon
            storeProfileBinding.tvCatalogButtonText.text = label
            storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, color))
        }
        if (isOwner && isClientPreviewMode) {
            storeProfileBinding.btnOwnSelfVisitBrowse.text = when (availability) {
                com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.SHOW_ROOMS -> "🛎️ Ver habitaciones disponibles"
                com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.ASK_BY_CHAT -> "💬 Consultar disponibilidad"
                com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.FULL -> "🚫 Lleno"
            }
        }
    }

    /**
     * true si no hay habitaciones para listar (y ya se resolvió): con libres sin detalle se abre el chat
     * para consultar; si está lleno, se avisa. En esos casos el catálogo no se abre.
     */
    private fun blockIfHotelFull(): Boolean {
        if (businessType != "HOTEL" || isEditingStore) return false
        return when (hotelPublicAvailability) {
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.SHOW_ROOMS -> false
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.ASK_BY_CHAT -> {
                openChatWithStoreOwner(storeId, storeDisplayName.ifBlank { "Hospedaje" }, "¡Hola! Quisiera consultar la disponibilidad de habitaciones.")
                true
            }
            com.gomezmart.app.util.HotelRoomMarketplaceReadiness.PublicAvailability.FULL -> {
                Toast.makeText(this, tr(R.string.c_lleno_por_ahora_escribele_al_hospedaje), Toast.LENGTH_LONG).show()
                true
            }
        }
    }

    /**
     * Solo para el dueño en vista de cliente: aviso (ocultable, con píldora para volver a verlo) de que
     * tiene habitaciones libres que los clientes no ven porque les faltan fotos o características.
     */
    private fun refreshHiddenFreeRoomsHint() {
        val card = storeProfileBinding.cardHiddenFreeRoomsHint
        val pill = storeProfileBinding.tvShowHiddenFreeRoomsHint
        val hidden = hotelRoomCards.count { it.isFree && !it.isPublic }
        if (businessType != "HOTEL" || !isOwner || !isClientPreviewMode || hidden == 0) {
            card.visibility = View.GONE
            pill.visibility = View.GONE
            return
        }
        storeProfileBinding.tvHiddenFreeRoomsHint.text = if (hidden == 1) {
            "Tienes 1 habitación libre que tus clientes no ven porque le faltan fotos (mínimo ${com.gomezmart.app.util.HotelRoomMarketplaceReadiness.MIN_PHOTOS}) o características."
        } else {
            "Tienes $hidden habitaciones libres que tus clientes no ven porque les faltan fotos (mínimo ${com.gomezmart.app.util.HotelRoomMarketplaceReadiness.MIN_PHOTOS}) o características."
        }
        val prefs = getSharedPreferences("store_profile_ui", MODE_PRIVATE)
        val collapsed = prefs.getBoolean("hidden_free_rooms_hint_collapsed", false)
        card.visibility = if (collapsed) View.GONE else View.VISIBLE
        pill.visibility = if (collapsed) View.VISIBLE else View.GONE
        storeProfileBinding.btnHideHiddenFreeRoomsHint.setOnClickListener {
            prefs.edit().putBoolean("hidden_free_rooms_hint_collapsed", true).apply()
            refreshHiddenFreeRoomsHint()
        }
        pill.setOnClickListener {
            prefs.edit().putBoolean("hidden_free_rooms_hint_collapsed", false).apply()
            refreshHiddenFreeRoomsHint()
        }
        storeProfileBinding.btnCompleteHiddenFreeRooms.setOnClickListener {
            // Las habitaciones se completan en el panel del hotel (Habitaciones)
            Toast.makeText(this, tr(R.string.c_abre_habitaciones_en_tu_panel_del), Toast.LENGTH_LONG).show()
        }
    }

    private var storeHiddenInternalCount = 0

    /** Banner del dueño: "Tienes X productos solo en inventario" (oculto en vista previa de cliente). */
    private fun refreshInternalOnlyBanner() {
        val count = if (isOwner && !isClientPreviewMode) storeHiddenInternalCount else 0
        productSectionController?.setInternalOnlyCount(count)
    }

    private var hotelStatusPulseAnimator: AnimatorSet? = null

    private fun updateHotelAvailabilityStatus(isAvailable: Boolean) {
        val card = storeProfileBinding.cardHotelAvailability
        val tv = storeProfileBinding.tvHotelAvailability
        val dot = storeProfileBinding.viewHotelStatusDot
        val pulse = storeProfileBinding.viewHotelStatusPulse

        val colorMain = if (isAvailable) Color.parseColor("#16A34A") else Color.parseColor("#DC2626")
        val colorBg = if (isAvailable) Color.parseColor("#F0FDF4") else Color.parseColor("#FEF2F2")
        val colorStroke = if (isAvailable) Color.parseColor("#86EFAC") else Color.parseColor("#FECACA")
        val textStatus = if (isAvailable) "Disponible" else "Lleno"

        card.setCardBackgroundColor(colorBg)
        card.strokeColor = colorStroke
        tv.setTextColor(colorMain)
        tv.text = textStatus

        val dotDrawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(colorMain)
        }
        val pulseDrawable = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(colorMain)
        }

        dot.background = dotDrawable
        pulse.background = pulseDrawable

        hotelStatusPulseAnimator?.cancel()
        pulse.scaleX = 1f
        pulse.scaleY = 1f
        pulse.alpha = 0.35f

        // Animación suave de 2 pulsos sólo al actualizar el estado para evitar sobrecarga del RenderThread / Skia
        val scaleX = ObjectAnimator.ofFloat(pulse, "scaleX", 0.85f, 1.25f).apply {
            repeatCount = 1
            repeatMode = ValueAnimator.REVERSE
        }
        val scaleY = ObjectAnimator.ofFloat(pulse, "scaleY", 0.85f, 1.25f).apply {
            repeatCount = 1
            repeatMode = ValueAnimator.REVERSE
        }
        val alpha = ObjectAnimator.ofFloat(pulse, "alpha", 0.45f, 0.15f).apply {
            repeatCount = 1
            repeatMode = ValueAnimator.REVERSE
        }

        hotelStatusPulseAnimator = AnimatorSet().apply {
            playTogether(scaleX, scaleY, alpha)
            duration = 750
            interpolator = AccelerateDecelerateInterpolator()
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) {
                    pulse.scaleX = 1f
                    pulse.scaleY = 1f
                    pulse.alpha = 0.35f
                }
            })
            start()
        }
    }

    private fun updateLoanAvailabilityStatus(config: com.gomezmart.app.data.LoanStoreConfig) {
        val card = storeProfileBinding.cardHotelAvailability
        val tv = storeProfileBinding.tvHotelAvailability
        val dot = storeProfileBinding.viewHotelStatusDot
        val pulse = storeProfileBinding.viewHotelStatusPulse

        card.visibility = View.VISIBLE
        val (colorMain, colorBg, colorStroke, label) = when (config.availabilityStatus) {
            com.gomezmart.app.data.LoanStoreConfig.AVAILABILITY_APPOINTMENT -> listOf(
                Color.parseColor("#B45309"),
                Color.parseColor("#FFFBEB"),
                Color.parseColor("#FCD34D"),
                "Solo con cita · ${config.responseTimeLabel.ifBlank { "Consultar" }}"
            )
            com.gomezmart.app.data.LoanStoreConfig.AVAILABILITY_PAUSED -> listOf(
                Color.parseColor("#DC2626"),
                Color.parseColor("#FEF2F2"),
                Color.parseColor("#FECACA"),
                "Cupos pausados temporalmente"
            )
            else -> listOf(
                Color.parseColor("#16A34A"),
                Color.parseColor("#F0FDF4"),
                Color.parseColor("#86EFAC"),
                "Evaluando solicitudes · ${config.responseTimeLabel.ifBlank { "Hoy" }}"
            )
        }

        val cMain = colorMain as Int
        card.setCardBackgroundColor(colorBg as Int)
        card.strokeColor = colorStroke as Int
        tv.setTextColor(cMain)
        tv.text = label as String

        dot.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(cMain)
        }
        pulse.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(cMain)
        }
        card.setOnClickListener {
            if (isEditingStore) {
                loanSectionController?.openConditionsEditor()
            }
        }
    }

    private fun updateProductStoreAvailabilityStatus(config: com.gomezmart.app.data.ProductStoreConfig) {
        val card = storeProfileBinding.cardHotelAvailability
        val tv = storeProfileBinding.tvHotelAvailability
        val dot = storeProfileBinding.viewHotelStatusDot
        val pulse = storeProfileBinding.viewHotelStatusPulse

        card.visibility = View.VISIBLE
        val liveStatus = com.gomezmart.app.util.ProductStoreScheduleHelper.evaluateLiveStatus(config)
        val (colorMain, colorBg, colorStroke) = when (liveStatus.type) {
            com.gomezmart.app.util.ProductStoreScheduleHelper.LiveStatusType.OPEN -> Triple(
                Color.parseColor("#16A34A"),
                Color.parseColor("#F0FDF4"),
                Color.parseColor("#BBF7D0")
            )
            com.gomezmart.app.util.ProductStoreScheduleHelper.LiveStatusType.CLOSING_SOON -> Triple(
                Color.parseColor("#B45309"),
                Color.parseColor("#FFFBEB"),
                Color.parseColor("#FCD34D")
            )
            com.gomezmart.app.util.ProductStoreScheduleHelper.LiveStatusType.ORDERS_ONLY -> Triple(
                Color.parseColor("#6D28D9"),
                Color.parseColor("#F5F3FF"),
                Color.parseColor("#DDD6FE")
            )
            else -> Triple(
                Color.parseColor("#DC2626"),
                Color.parseColor("#FEF2F2"),
                Color.parseColor("#FECACA")
            )
        }

        card.setCardBackgroundColor(colorBg)
        card.strokeColor = colorStroke
        tv.text = liveStatus.headline
        tv.setTextColor(colorMain)

        dot.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(colorMain)
        }
        pulse.background = android.graphics.drawable.GradientDrawable().apply {
            shape = android.graphics.drawable.GradientDrawable.OVAL
            setColor(colorMain)
        }
        card.setOnClickListener {
            if (isEditingStore) {
                productSectionController?.openLogisticsEditor()
            } else {
                productSectionController?.openLogisticsDetailsSheet()
            }
        }
    }

    private fun openChatWithStoreOwner(sId: String, sName: String, prefillMessage: String = "") {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null) {
            Toast.makeText(this, tr(R.string.c_inicia_sesion_para_chatear_con_el_2), Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = user.uid
        if (sId.isEmpty() || sId == myUid) {
            com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "chatear contigo mismo")
            return
        }

        val chatId = if (myUid < sId) "${myUid}_${sId}" else "${sId}_${myUid}"
        val roleTitle = "Dueño de $sName"
        // Chat como cliente de este negocio: va a la bandeja del negocio, no al chat personal del dueño.
        com.gomezmart.app.businesschat.BusinessChatContext.mark(this, sId)
        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_ID", sId)
            putExtra("OTHER_USER_NAME", sName)
            putExtra("OTHER_USER_TITLE", roleTitle)
            putExtra("IS_DIRECT", true)
            if (prefillMessage.isNotBlank()) {
                putExtra("PREFILL_MESSAGE", prefillMessage)
            }
        }
        startActivityWithFade(intent)
    }

    private fun showCatalogBottomSheetDialog(initialCategory: String? = null) {
        if (isFinishing || isDestroyed) return
        if (blockIfHotelFull()) return

        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_store_catalog, null)
        dialog.setContentView(view)

        val tvStoreName = view.findViewById<TextView>(R.id.tvCatalogStoreName)
        val tvProductCount = view.findViewById<TextView>(R.id.tvCatalogProductCount)
        val btnClose = view.findViewById<ImageButton>(R.id.btnCloseCatalog)
        val etSearch = view.findViewById<EditText>(R.id.etSearchCatalog)
        val hsvCategories = view.findViewById<View>(R.id.hsvCatalogCategories)
        val chipGroupCategories = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.chipGroupCatalogCategories)
        val layoutQuickControls = view.findViewById<View>(R.id.layoutCatalogQuickControls)
        val chipInStock = view.findViewById<com.google.android.material.chip.Chip>(R.id.chipCatalogInStockOnly)
        val chipSort = view.findViewById<com.google.android.material.chip.Chip>(R.id.chipCatalogSort)
        val rvGrid = view.findViewById<RecyclerView>(R.id.rvCatalogGrid)
        val tvEmpty = view.findViewById<TextView>(R.id.tvEmptyCatalog)
        val cardCartBar = view.findViewById<View>(R.id.cardCatalogCartBar)
        val tvCartSummary = view.findViewById<TextView>(R.id.tvCatalogCartSummary)

        val isHotel = businessType == "HOTEL"
        val sName = storeProfileBinding.tvProfileStoreName.text.toString().ifEmpty { if (isHotel) "Hospedaje" else "Tienda" }
        tvStoreName.text = if (isHotel) "Habitaciones: $sName" else "Catálogo: $sName"
        tvProductCount.text = if (isHotel) "${allStoreProducts.size} habitaciones disponibles" else "${allStoreProducts.size} productos disponibles"
        if (isHotel) {
            etSearch.hint = tr(R.string.c_buscar_habitacion)
            tvEmpty.text = tr(R.string.c_no_hay_habitaciones_disponibles_aun)
            val catalogAdapter = StoreProductsAdapter { product ->
                dialog.dismiss()
                openProductDetail(product)
            }
            rvGrid.layoutManager = com.gomezmart.app.util.ProductGridSpacingDecoration.staggeredTwoColumns()
            com.gomezmart.app.util.ProductGridSpacingDecoration.applyTo(rvGrid, 10f)
            rvGrid.adapter = catalogAdapter
            catalogAdapter.updateData(allStoreProducts)
            tvEmpty.visibility = if (allStoreProducts.isEmpty()) View.VISIBLE else View.GONE
            rvGrid.visibility = if (allStoreProducts.isEmpty()) View.GONE else View.VISIBLE
            etSearch.addTextChangedListener { text ->
                val query = text.toString().trim().lowercase(Locale.getDefault())
                val filtered = if (query.isEmpty()) allStoreProducts else allStoreProducts.filter {
                    it.name.lowercase(Locale.getDefault()).contains(query) ||
                    it.category.lowercase(Locale.getDefault()).contains(query) ||
                    it.description.lowercase(Locale.getDefault()).contains(query)
                }
                catalogAdapter.updateData(filtered)
                tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
                rvGrid.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
            }
        } else {
            etSearch.hint = tr(R.string.c_buscar_producto)
            tvEmpty.text = tr(R.string.c_no_se_encontraron_productos_con_ese)

            var selectedCat = initialCategory?.trim().orEmpty()
            var onlyInStock = false
            var sortIndex = 0
            val sortLabels = listOf("↕ Orden: Destacados", "↕ Menor precio", "↕ Mayor precio", "↕ Mejor calificados")
            val featuredSet = currentProductConfig.featuredProductIds.toSet()

            fun refreshCartBar() {
                if (!isEditingStore && com.gomezmart.app.data.CartManager.getCountForStore(storeId) > 0) {
                    val count = com.gomezmart.app.data.CartManager.getCountForStore(storeId)
                    val total = CurrencyManager.format(com.gomezmart.app.data.CartManager.getTotalForStore(storeId), this)
                    tvCartSummary.text = tr(R.string.c_producto_s, count, total)
                    cardCartBar.visibility = View.VISIBLE
                } else {
                    cardCartBar.visibility = View.GONE
                }
            }

            val catalogAdapter = com.gomezmart.app.adapter.StorefrontShowcaseAdapter(
                onProductClick = { product ->
                    dialog.dismiss()
                    openProductDetail(product)
                },
                onQuickAddCart = { product ->
                    quickAddProductToCart(product)
                    refreshCartBar()
                },
                onTogglePinFeatured = { product ->
                    val ids = currentProductConfig.featuredProductIds.toMutableList()
                    if (ids.contains(product.id)) ids.remove(product.id) else {
                        if (ids.size >= com.gomezmart.app.data.ProductStoreConfig.MAX_FEATURED_PRODUCTS) ids.removeAt(0)
                        ids.add(product.id)
                    }
                    val updated = currentProductConfig.copy(featuredProductIds = ids)
                    currentProductConfig = updated
                    saveStoreFields(mapOf("product_store_config" to updated.toFirestoreMap())) {
                        refreshProductBlocksUI()
                    }
                },
                onViewAllCatalogClick = {}
            )

            rvGrid.layoutManager = com.gomezmart.app.util.ProductGridSpacingDecoration.staggeredTwoColumns()
            rvGrid.adapter = catalogAdapter

            fun applyCatalogFilters() {
                val query = etSearch.text?.toString()?.trim()?.lowercase(Locale.getDefault()).orEmpty()
                var list = allStoreProducts.toList()
                if (selectedCat.isNotBlank()) {
                    list = list.filter { it.category.equals(selectedCat, ignoreCase = true) }
                }
                if (onlyInStock) {
                    list = list.filter { it.stock != 0 }
                }
                if (query.isNotEmpty()) {
                    list = list.filter {
                        it.name.lowercase(Locale.getDefault()).contains(query) ||
                        it.category.lowercase(Locale.getDefault()).contains(query) ||
                        it.description.lowercase(Locale.getDefault()).contains(query)
                    }
                }
                list = when (sortIndex) {
                    1 -> list.sortedBy { it.price }
                    2 -> list.sortedByDescending { it.price }
                    3 -> list.sortedByDescending { it.averageRating }
                    else -> list.sortedByDescending { if (featuredSet.contains(it.id)) 1 else 0 }
                }

                tvProductCount.text = tr(R.string.c_de_productos, list.size, allStoreProducts.size)
                catalogAdapter.submitData(
                    visibleProducts = list,
                    featuredProductIds = currentProductConfig.featuredProductIds.toSet(),
                    editMode = false,
                    extraCountInCatalog = 0
                )
                tvEmpty.visibility = if (list.isEmpty()) View.VISIBLE else View.GONE
                rvGrid.visibility = if (list.isEmpty()) View.GONE else View.VISIBLE
            }

            val categories = allStoreProducts.map { it.category.ifBlank { "General" } }.distinct().sorted()
            if (categories.isNotEmpty()) {
                hsvCategories.visibility = View.VISIBLE
                chipGroupCategories.removeAllViews()
                chipGroupCategories.addView(com.google.android.material.chip.Chip(this).apply {
                    text = "Todos"
                    isCheckable = true
                    isChecked = selectedCat.isBlank()
                    setOnClickListener {
                        selectedCat = ""
                        applyCatalogFilters()
                    }
                })
                categories.forEach { cat ->
                    chipGroupCategories.addView(com.google.android.material.chip.Chip(this).apply {
                        text = cat
                        isCheckable = true
                        isChecked = selectedCat.equals(cat, ignoreCase = true)
                        setOnClickListener {
                            selectedCat = cat
                            applyCatalogFilters()
                        }
                    })
                }
            }

            layoutQuickControls.visibility = if (allStoreProducts.isNotEmpty()) View.VISIBLE else View.GONE
            chipInStock.setOnCheckedChangeListener { _, checked ->
                onlyInStock = checked
                applyCatalogFilters()
            }
            chipSort.text = sortLabels[sortIndex]
            chipSort.setOnClickListener {
                sortIndex = (sortIndex + 1) % sortLabels.size
                chipSort.text = sortLabels[sortIndex]
                applyCatalogFilters()
            }
            etSearch.addTextChangedListener { applyCatalogFilters() }

            cardCartBar.setOnClickListener {
                dialog.dismiss()
                if (isOwner) {
                    com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "comprarte a ti mismo")
                } else {
                    startActivity(Intent(this, CartCheckoutActivity::class.java).apply {
                        putExtra("STORE_ID", storeId)
                        putExtra("STORE_NAME", storeDisplayName)
                        putExtra("STORE_LOGO", storeLogoUrl ?: "")
                    })
                }
            }

            applyCatalogFilters()
            refreshCartBar()
        }

        btnClose.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    private fun setupRecommendationsRecyclerView() {
        recommendationsAdapter = StoreRecommendationsAdapter { recommendedStore ->
            val intent = Intent(this, StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", recommendedStore.id)
                putExtra("STORE_NAME", recommendedStore.name)
                putExtra("FORCE_RUBRO", recommendedStore.businessType)
            }
            startActivityWithFade(intent)
        }
        storeProfileBinding.rvStoreRecommendations.layoutManager = LinearLayoutManager(this, LinearLayoutManager.HORIZONTAL, false)
        storeProfileBinding.rvStoreRecommendations.adapter = recommendationsAdapter
    }

    private var lastRecommendedType = ""
    private fun loadRecommendations(type: String) {
        val normalizedType = type.trim().uppercase(Locale.ROOT).ifBlank { "PRODUCTS" }
        if (normalizedType == lastRecommendedType) return // Evitar recargas innecesarias
        lastRecommendedType = normalizedType

        lifecycleScope.launch {
            try {
                val dirUsersByUid = withContext(Dispatchers.IO) {
                    runCatching {
                        com.gomezmart.app.data.AppDatabase.getDatabase(this@StoreProfileActivity)
                            .directoryUserDao().getAllUsersOnce("").associateBy { it.uid }
                    }.getOrDefault(emptyMap())
                }

                fun matchesRubro(candidateTypeRaw: String?): Boolean {
                    val candidate = candidateTypeRaw?.trim()?.uppercase(Locale.ROOT).orEmpty().ifBlank { "PRODUCTS" }
                    return when (normalizedType) {
                        "HOTEL" -> candidate == "HOTEL"
                        "LOANS" -> candidate == "LOANS"
                        else -> candidate != "HOTEL" && candidate != "LOANS"
                    }
                }

                val parsedFromIndex = runCatching {
                    val mktSnap = db.collection("marketplace_stores")
                        .limit(50)
                        .get()
                        .await()
                    mktSnap.documents.mapNotNull { doc ->
                        val sId = doc.getString("ownerUid")?.trim().orEmpty()
                        if (sId.isEmpty() || sId == storeId) return@mapNotNull null
                        if (com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)) return@mapNotNull null

                        val sType = doc.getString("businessType")?.trim()?.uppercase(Locale.ROOT).orEmpty().ifBlank { "PRODUCTS" }
                        if (!matchesRubro(sType)) return@mapNotNull null

                        val name = doc.getString("name")?.trim().orEmpty()
                        if (name.isEmpty() || name.equals("Mi Negocio", ignoreCase = true)) return@mapNotNull null

                        val ownerDir = dirUsersByUid[sId]
                        val resolvedRec = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                            ownerPlanTier = doc.getString("ownerPlanTier")?.takeIf { it.isNotBlank() } ?: ownerDir?.planTier,
                            ownerPlanExpiresAt = (doc.get("ownerPlanExpiresAt") as? Number)?.toLong() ?: ownerDir?.planExpiresAt ?: 0L,
                            rawVerificationStatus = doc.getString("verificationStatus")?.takeIf { it.isNotBlank() } ?: ownerDir?.verificationStatus,
                            rawIsVerified = ownerDir?.isVerified ?: (doc.getBoolean("isVerified") ?: false),
                            verificationGraceUntil = (doc.get("verificationGraceUntil") as? Number)?.toLong() ?: 0L
                        )

                        StoreModel(
                            id = sId,
                            name = name,
                            businessType = sType,
                            logoUrl = doc.getString("logoUrl")?.takeIf { it.isNotBlank() },
                            address = doc.getString("address").orEmpty(),
                            creationDate = (doc.get("creationDate") as? Number)?.toLong() ?: 0L,
                            averageRating = (doc.get("averageRating") as? Number)?.toDouble() ?: 0.0,
                            reviewCount = (doc.get("reviewCount") as? Number)?.toInt() ?: 0,
                            isVerified = resolvedRec.isOfficiallyVerified,
                            ownerPlanTier = resolvedRec.planTier.rawCode,
                            ownerPlanExpiresAt = resolvedRec.planExpiresAt,
                            verificationStatus = resolvedRec.verificationStatus.rawCode,
                            logoFrameId = (doc.getString("logoFrameId") ?: doc.getString("business_logo_frame")).orEmpty().trim(),
                            verificationGraceUntil = resolvedRec.verificationGraceUntil
                        )
                    }
                }.getOrDefault(emptyList())

                val rawCandidates = if (parsedFromIndex.isNotEmpty()) {
                    parsedFromIndex
                } else {
                    // Respaldo seguro sin whereEqualTo compuesto (evita FAILED_PRECONDITION por índice collectionGroup)
                    val storesSnap = com.gomezmart.app.util.StoreSettingsAccess.publishedSettingsGroup(db)
                        .limit(50)
                        .get()
                        .await()
                    storesSnap.documents.mapNotNull { doc ->
                        val pathParts = doc.reference.path.split("/")
                        if (pathParts.size < 2) return@mapNotNull null
                        val sId = pathParts[1]
                        if (sId.isEmpty() || sId == storeId) return@mapNotNull null

                        val isOnlineRaw = doc.get("is_online")
                        val isPublished = when (isOnlineRaw) {
                            is Boolean -> isOnlineRaw
                            is String -> isOnlineRaw.equals("true", ignoreCase = true)
                            else -> false
                        }
                        if (!isPublished || com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)) return@mapNotNull null

                        val docType = (doc.getString("business_type") ?: doc.id).trim().uppercase(Locale.ROOT)
                        val resolvedType = if (docType == "HOTEL" || docType == "LOANS") docType else "PRODUCTS"
                        if (!matchesRubro(resolvedType)) return@mapNotNull null

                        val name = doc.getString("business_name")?.trim().orEmpty()
                        if (name.isEmpty() || name.equals("Mi Negocio", ignoreCase = true)) return@mapNotNull null

                        val ownerDir = dirUsersByUid[sId]
                        val resolvedRec = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromStoreModel(
                            ownerPlanTier = doc.getString("ownerPlanTier") ?: ownerDir?.planTier,
                            ownerPlanExpiresAt = (doc.get("ownerPlanExpiresAt") as? Number)?.toLong() ?: ownerDir?.planExpiresAt ?: 0L,
                            rawVerificationStatus = doc.getString("verificationStatus") ?: ownerDir?.verificationStatus,
                            rawIsVerified = ownerDir?.isVerified ?: com.gomezmart.app.util.ModerationReportHelper.isEffectiveVerified(doc)
                        )

                        StoreModel(
                            id = sId,
                            name = name,
                            businessType = resolvedType,
                            logoUrl = doc.getString("business_logo_url")?.takeIf { it.isNotBlank() },
                            address = doc.getString("business_address").orEmpty(),
                            creationDate = (doc.get("creation_date") as? Number)?.toLong() ?: 0L,
                            averageRating = (doc.get("average_rating") as? Number)?.toDouble() ?: 0.0,
                            reviewCount = (doc.get("review_count") as? Number)?.toInt() ?: 0,
                            isVerified = resolvedRec.isOfficiallyVerified,
                            ownerPlanTier = resolvedRec.planTier.rawCode,
                            ownerPlanExpiresAt = resolvedRec.planExpiresAt,
                            verificationStatus = resolvedRec.verificationStatus.rawCode,
                            logoFrameId = doc.getString("business_logo_frame").orEmpty().trim()
                        )
                    }
                }

                val recommendations = rawCandidates
                    .distinctBy { it.id }
                    .sortedByDescending { it.creationDate }
                    .take(8)

                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    recommendationsAdapter.updateData(recommendations)
                    if (recommendations.isEmpty()) {
                        storeProfileBinding.layoutRecommendationsSection.visibility = View.GONE
                        storeProfileBinding.rvStoreRecommendations.visibility = View.GONE
                        storeProfileBinding.tvNoRecommendations.visibility = View.GONE
                    } else {
                        storeProfileBinding.tvLabelRecommendations.text = when (normalizedType) {
                            "HOTEL" -> "OTROS HOSPEDAJES RECOMENDADOS"
                            "LOANS" -> "OTRAS FINANCIERAS RECOMENDADAS"
                            else -> "OTROS NEGOCIOS RECOMENDADOS"
                        }
                        storeProfileBinding.layoutRecommendationsSection.visibility = View.VISIBLE
                        storeProfileBinding.rvStoreRecommendations.visibility = View.VISIBLE
                        storeProfileBinding.tvNoRecommendations.visibility = View.GONE
                    }
                }
            } catch (_: Exception) {
                withContext(Dispatchers.Main) {
                    if (isFinishing || isDestroyed) return@withContext
                    storeProfileBinding.layoutRecommendationsSection.visibility = View.GONE
                    storeProfileBinding.rvStoreRecommendations.visibility = View.GONE
                    storeProfileBinding.tvNoRecommendations.visibility = View.GONE
                }
            }
        }
    }

    private val availablePaymentOptions = listOf(
        "Yape",
        "Plin",
        "BCP (Banco de Crédito)",
        "BBVA",
        "Interbank",
        "Banco de la Nación",
        "Efectivo",
        "Tarjeta de Crédito / Débito",
        "Transferencia Bancaria",
        "Pago Contra Entrega"
    )

    private fun showPaymentMethodsDialog() {
        if (paymentMethods.isEmpty()) return
        val methodsListStr = paymentMethods.joinToString("\n• ") { it.title }

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_metodos_de_pago_aceptados))
            .setMessage(tr(R.string.c_este_negocio_acepta_los_siguientes_medio, methodsListStr))
            .setPositiveButton(tr(R.string.c_ir_al_chat)) { _, _ ->
                if (storeId.isNotEmpty()) {
                    openChatWithStoreOwner(storeId, storeDisplayName.ifEmpty { "Vendedor" })
                }
            }
            .setNeutralButton(tr(R.string.c_whatsapp)) { _, _ ->
                if (storePhone.isNotEmpty()) {
                    try {
                        val formatted = CurrencyManager.formatWhatsAppNumber(storePhone, this)
                        val url = "https://api.whatsapp.com/send?phone=$formatted"
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                    } catch (_: Exception) {
                        Toast.makeText(this, tr(R.string.c_no_se_pudo_abrir_whatsapp), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this, tr(R.string.c_el_vendedor_no_ha_registrado_whatsapp), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun stopPaymentMarquee() {
        paymentMarqueeAnimator?.cancel()
        paymentMarqueeAnimator = null
        paymentMarqueeHandler.removeCallbacksAndMessages(null)
    }

    private fun startPaymentMarquee() {
        stopPaymentMarquee()
        if (!isPaymentMarqueeActive || paymentMarqueeSingleWidth <= 0 || isFinishing || isDestroyed) return
        val hsv = storeProfileBinding.hsvPaymentMethods
        val singleWidth = paymentMarqueeSingleWidth

        // Normalizar la posición de scroll actual dentro del conjunto central [singleWidth, singleWidth * 2)
        val currentScroll = hsv.scrollX
        val normalizedScroll = singleWidth + (((currentScroll - singleWidth) % singleWidth + singleWidth) % singleWidth)
        hsv.scrollTo(normalizedScroll, 0)

        val targetScroll = singleWidth * 2
        val remainingDistance = (targetScroll - normalizedScroll).coerceAtLeast(1)

        // Velocidad constante suave (~30 dp por segundo para una lectura elegante tipo cinta de presentación)
        val speedDpPerSec = 30f
        val speedPxPerMs = (speedDpPerSec * resources.displayMetrics.density) / 1000f
        val durationMs = (remainingDistance / speedPxPerMs).toLong().coerceIn(100L, 60000L)

        val animator = ValueAnimator.ofInt(normalizedScroll, targetScroll).apply {
            duration = durationMs
            interpolator = LinearInterpolator()
            addUpdateListener { anim ->
                if (isUserTouchingPaymentMarquee || !isPaymentMarqueeActive) return@addUpdateListener
                val value = anim.animatedValue as Int
                if (value < targetScroll) {
                    hsv.scrollTo(value, 0)
                }
            }
            addListener(object : AnimatorListenerAdapter() {
                private var isCancelled = false
                override fun onAnimationCancel(animation: Animator) {
                    isCancelled = true
                }
                override fun onAnimationEnd(animation: Animator) {
                    if (!isCancelled && isPaymentMarqueeActive && !isUserTouchingPaymentMarquee && !isFinishing && !isDestroyed) {
                        hsv.scrollTo(singleWidth, 0)
                        startPaymentMarquee()
                    }
                }
            })
        }
        paymentMarqueeAnimator = animator
        animator.start()
    }

    private fun createPaymentItemView(method: PaymentMethod, density: Float): View {
        val titleLower = method.title.lowercase(Locale.ROOT)
        val rawTitle = method.title.replace("🟣 ", "").replace("🟢 ", "").replace("💵 ", "").replace("💳 ", "").replace("🏦 ", "").replace("🤝 ", "")

        val drawableRes = when {
            titleLower.contains("yape") -> R.drawable.logo_yape
            titleLower.contains("plin") -> R.drawable.logo_plin
            titleLower.contains("interbank") -> R.drawable.logo_interbank
            titleLower.contains("bbva") -> R.drawable.logo_bbva
            titleLower.contains("naci") -> R.drawable.logo_banco_de_la_nacion
            titleLower.contains("bcp") || titleLower.contains("crédito") || titleLower.contains("credito") ->
                R.drawable.logo_bcp
            else -> 0
        }

        return if (drawableRes != 0) {
            // Todos los logos con la misma altura y sin recortes (antes Yape/Plin iban a 50dp y el resto a 36dp)
            ImageView(this).apply {
                adjustViewBounds = true
                setImageResource(drawableRes)
                scaleType = ImageView.ScaleType.FIT_CENTER
                contentDescription = rawTitle
                setOnClickListener {
                    if (isEditingStore) showManagePaymentMethodsDialog() else showPaymentMethodsDialog()
                }
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    (40 * density).toInt()
                ).apply {
                    gravity = Gravity.CENTER_VERTICAL
                    marginEnd = (16 * density).toInt()
                }
            }
        } else {
            LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setBackgroundResource(R.drawable.bg_pill_purple_light)
                setPadding(28, 14, 28, 14)
                setOnClickListener {
                    if (isEditingStore) showManagePaymentMethodsDialog() else showPaymentMethodsDialog()
                }
                val tvName = TextView(this@StoreProfileActivity).apply {
                    text = rawTitle
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    isSingleLine = true
                    maxLines = 1
                    setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.purple_700))
                }
                addView(tvName)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginEnd = (14 * density).toInt()
                }
            }
        }
    }

    private fun renderPublicPaymentMethods() {
        stopPaymentMarquee()
        isPaymentMarqueeActive = false
        paymentMarqueeSingleWidth = 0

        val container = storeProfileBinding.layoutPaymentIconsContainer
        val hsv = storeProfileBinding.hsvPaymentMethods
        container.removeAllViews()

        if (paymentMethods.isEmpty()) {
            if (isEditingStore) {
                storeProfileBinding.layoutPublicPaymentMethods.visibility = View.VISIBLE
                val tvHint = TextView(this).apply {
                    text = tr(R.string.c_sin_metodos_de_pago_configurados_toca)
                    textSize = 12f
                    setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_400))
                    setOnClickListener { showManagePaymentMethodsDialog() }
                }
                container.addView(tvHint)
            } else {
                storeProfileBinding.layoutPublicPaymentMethods.visibility = View.GONE
            }
            return
        }

        storeProfileBinding.layoutPublicPaymentMethods.visibility = View.VISIBLE
        val density = resources.displayMetrics.density

        // Agregar primero un conjunto base para medir su ancho exacto
        paymentMethods.forEach { method ->
            container.addView(createPaymentItemView(method, density))
        }

        hsv.post {
            if (isFinishing || isDestroyed) return@post
            val count = paymentMethods.size
            if (count == 0 || container.childCount < count) return@post

            val lastChildInFirstSet = container.getChildAt(count - 1)
            val singleSetWidth = lastChildInFirstSet.right
            val hsvWidth = hsv.width.takeIf { it > 0 } ?: (resources.displayMetrics.widthPixels - (48 * density).toInt())

            // Condición solicitada: si hay más de 4 métodos o si los logos alcanzan/superan el ancho de la pantalla
            val shouldAnimateMarquee = count >= 4 || singleSetWidth >= (hsvWidth - (16 * density).toInt())

            if (!shouldAnimateMarquee) {
                isPaymentMarqueeActive = false
                hsv.scrollTo(0, 0)
                hsv.setOnTouchListener(null)
                return@post
            }

            // Activar cinta continua infinita
            isPaymentMarqueeActive = true
            paymentMarqueeSingleWidth = singleSetWidth

            // Duplicar conjuntos suficientes para que el recorrido sea infinito y sin cortes
            val copiesNeeded = Math.max(3, (hsvWidth / singleSetWidth.coerceAtLeast(1)) + 3)
            repeat(copiesNeeded - 1) {
                paymentMethods.forEach { method ->
                    container.addView(createPaymentItemView(method, density))
                }
            }

            // Configurar interactividad táctil fluida (swipe hacia adelante / atrás)
            hsv.setOnTouchListener { _, event ->
                when (event.actionMasked) {
                    MotionEvent.ACTION_DOWN -> {
                        isUserTouchingPaymentMarquee = true
                        storeProfileBinding.nsvStoreProfile.requestDisallowInterceptTouchEvent(true)
                        stopPaymentMarquee()
                    }
                    MotionEvent.ACTION_MOVE -> {
                        storeProfileBinding.nsvStoreProfile.requestDisallowInterceptTouchEvent(true)
                        if (paymentMarqueeSingleWidth > 0 && isPaymentMarqueeActive) {
                            val sw = paymentMarqueeSingleWidth
                            if (hsv.scrollX < sw / 2) {
                                hsv.scrollBy(sw, 0)
                            } else if (hsv.scrollX > sw * 2 + (sw / 2)) {
                                hsv.scrollBy(-sw, 0)
                            }
                        }
                    }
                    MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                        isUserTouchingPaymentMarquee = false
                        storeProfileBinding.nsvStoreProfile.requestDisallowInterceptTouchEvent(false)
                        paymentMarqueeHandler.removeCallbacksAndMessages(null)
                        paymentMarqueeHandler.postDelayed({
                            if (!isUserTouchingPaymentMarquee && isPaymentMarqueeActive && !isFinishing && !isDestroyed) {
                                startPaymentMarquee()
                            }
                        }, 1200L)
                    }
                }
                false
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                hsv.setOnScrollChangeListener { _, scrollX, _, _, _ ->
                    if (paymentMarqueeSingleWidth > 0 && isPaymentMarqueeActive) {
                        val sw = paymentMarqueeSingleWidth
                        if (scrollX < sw / 2) {
                            hsv.scrollBy(sw, 0)
                        } else if (scrollX > sw * 2 + (sw / 2)) {
                            hsv.scrollBy(-sw, 0)
                        }
                    }
                }
            }

            // Iniciar en el conjunto central y arrancar la animación continua
            hsv.scrollTo(singleSetWidth, 0)
            startPaymentMarquee()
        }
    }

    private fun openGoogleMaps() {
        if (currentLat != 0.0 && currentLng != 0.0) {
            // "google.navigation:q=lat,lng" abre directamente la navegación en Google Maps
            val uri = Uri.parse("google.navigation:q=$currentLat,$currentLng")
            val intent = Intent(Intent.ACTION_VIEW, uri)
            intent.setPackage("com.google.android.apps.maps")
            
            try {
                startActivity(intent)
            } catch (e: Exception) {
                // Fallback: Abrir en el navegador si no hay Google Maps instalado
                val webUri = "https://www.google.com/maps/dir/?api=1&destination=$currentLat,$currentLng"
                startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(webUri)))
            }
        } else {
            Toast.makeText(this, tr(R.string.c_ubicacion_del_negocio_no_disponible), Toast.LENGTH_SHORT).show()
        }
    }

    private fun applyMapLocation(mapView: MapView, lat: Double, lng: Double, businessName: String) {
        val point = GeoPoint(lat, lng)
        mapView.controller.setZoom(17.0)
        mapView.controller.setCenter(point)

        mapView.overlays.clear()
        val marker = Marker(mapView)
        marker.position = point
        marker.title = businessName
        marker.setAnchor(Marker.ANCHOR_CENTER, Marker.ANCHOR_BOTTOM)
        mapView.overlays.add(marker)
    }

    private fun updateMapLocation(lat: Double, lng: Double, businessName: String) {
        currentLat = lat
        currentLng = lng
        if ((businessType == "LOANS" && currentLoanConfig.hideExactAddress) ||
            (businessType == "PRODUCTS" && currentProductConfig.isOnlineOnly) ||
            (lat == 0.0 && lng == 0.0)
        ) {
            storeProfileBinding.cardStoreMap.visibility = View.GONE
            return
        }

        storeProfileBinding.cardStoreMap.visibility = View.VISIBLE
        val existingMap = storeMapView
        if (existingMap != null) {
            applyMapLocation(existingMap, lat, lng, businessName)
            return
        }

        if (mapInitJob?.isActive == true) return
        mapInitJob = lifecycleScope.launch {
            withContext(Dispatchers.IO) {
                GomezmartApplication.ensureOsmConfigured(applicationContext)
            }
            kotlinx.coroutines.delay(450)
            if (isFinishing || isDestroyed) return@launch
            try {
                val createdMap = MapView(this@StoreProfileActivity).apply {
                    layoutParams = ViewGroup.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.MATCH_PARENT
                    )
                    setMultiTouchControls(true)
                    zoomController.setVisibility(CustomZoomButtonsController.Visibility.NEVER)
                }
                storeProfileBinding.mapContainerStoreProfile.removeAllViews()
                storeProfileBinding.mapContainerStoreProfile.addView(createdMap)
                storeMapView = createdMap
                applyMapLocation(createdMap, currentLat, currentLng, storeDisplayName)
                createdMap.onResume()
            } catch (e: Exception) {
                Log.e("StoreProfile", "Error creando MapView diferido: ${e.message}")
            }
        }
    }

    private fun clearCarouselHandlers() {
        try {
            carouselHandlers.forEach { (handler, runnable) -> handler.removeCallbacks(runnable) }
            carouselHandlers.clear()
        } catch (_: Exception) {}
    }

    private var lastRawExtraSections: List<Map<String, Any>> = emptyList()

    private fun setupOwnerLiveEditorUI() {
        storeProfileBinding.btnEditStoreProfile.visibility = View.GONE

        storeProfileBinding.btnOwnerVerifiedBadgeStatus.setOnClickListener {
            if (isStoreVerified) {
                showVerifiedStoreInfoDialog()
            } else {
                com.gomezmart.app.util.VerificationRequestHelper.openOrPrompt(
                    activity = this,
                    preferredScope = "STORE",
                    preferredBusinessType = businessType,
                    preferredBusinessName = storeDisplayName
                ) {
                    updateVerifiedBadgeUI()
                }
            }
        }

        storeProfileBinding.btnOwnerMoreOptions.setOnClickListener { anchor ->
            showOwnerMoreOptionsMenu(anchor)
        }
        applyWindowInsetsMargins(storeProfileBinding.btnOwnerPromotePage, applyTop = false, applyBottom = true)
        storeProfileBinding.btnOwnerPromotePage.setOnClickListener {
            com.gomezmart.app.featured.FeaturedPromoteActivity.start(this, businessType)
        }

        storeProfileBinding.flCoverContainer.setOnClickListener {
            if (isEditingStore) {
                if (storeCoverUrl.isNullOrEmpty()) showImagePickerOptions("COVER")
                else showMainImageOptions("COVER")
            }
        }
        storeProfileBinding.btnUploadCoverInline.setOnClickListener { showImagePickerOptions("COVER") }
        storeProfileBinding.cardProfileLogo.setOnClickListener {
            if (isEditingStore) {
                showMainImageOptions("LOGO")
            }
        }
        storeProfileBinding.btnUploadLogoInline.setOnClickListener {
            if (isEditingStore) {
                showMainImageOptions("LOGO")
            } else {
                showImagePickerOptions("LOGO")
            }
        }

        storeProfileBinding.btnEditNameInline.setOnClickListener {
            showEditTextFieldDialog(
                title = "Nombre del Negocio",
                hint = "Ej. Hotel Las Palmas",
                initialValue = storeDisplayName,
                initialStyledHtml = storeDisplayNameStyled,
                multiline = false,
                enableColorPicker = true
            ) { newValue, styledHtml ->
                if (newValue.isBlank()) {
                    Toast.makeText(this, tr(R.string.c_el_nombre_no_puede_estar_vacio), Toast.LENGTH_SHORT).show()
                } else {
                    saveStoreFields(
                        mapOf(
                            "business_name" to newValue,
                            "business_name_styled" to styledHtml
                        )
                    )
                }
            }
        }
        storeProfileBinding.tvProfileStoreName.setOnClickListener {
            if (isEditingStore) storeProfileBinding.btnEditNameInline.performClick()
        }

        storeProfileBinding.btnEditHeaderBgInline.setOnClickListener {
            showCustomHeaderBackgroundDialog()
        }

        storeProfileBinding.btnEditDescBgInline.setOnClickListener {
            showCustomDescBackgroundDialog()
        }

        storeProfileBinding.btnEditDescInline.setOnClickListener {
            showEditTextFieldDialog(
                title = "Descripción del Negocio",
                hint = "Describe tus servicios, atención, horarios o especialidades...",
                initialValue = storeDescription,
                initialStyledHtml = storeDescriptionStyled,
                multiline = true,
                enableColorPicker = true
            ) { newValue, styledHtml ->
                saveStoreFields(
                    mapOf(
                        "business_description" to newValue,
                        "business_description_styled" to styledHtml
                    )
                )
            }
        }
        storeProfileBinding.tvProfileStoreDesc.setOnClickListener {
            if (isEditingStore) {
                storeProfileBinding.btnEditDescInline.performClick()
            } else if (storeProfileBinding.tvToggleStoreDesc.visibility == View.VISIBLE) {
                isStoreDescExpanded = !isStoreDescExpanded
                applyStoreDescriptionCollapseState()
            }
        }
        storeProfileBinding.tvToggleStoreDesc.setOnClickListener {
            isStoreDescExpanded = !isStoreDescExpanded
            applyStoreDescriptionCollapseState()
        }

        storeProfileBinding.btnEditOwnerInline.setOnClickListener {
            showEditTextFieldDialog(
                title = "Fundador / Dueño",
                hint = "Nombre del propietario o encargado",
                initialValue = storeOwnerName,
                initialStyledHtml = storeOwnerNameStyled,
                multiline = false,
                enableColorPicker = true
            ) { newValue, styledHtml ->
                saveStoreFields(
                    mapOf(
                        "business_owner_name" to newValue,
                        "business_owner_name_styled" to styledHtml
                    )
                )
            }
        }

        storeProfileBinding.btnEditAddressInline.setOnClickListener {
            showInlineAddressOptions()
        }

        storeProfileBinding.btnEditPaymentMethodsInline.setOnClickListener {
            showManagePaymentMethodsDialog()
        }

        storeProfileBinding.btnAddExtraSectionBottom.setOnClickListener {
            showAddOrEditSectionDialog(null)
        }

        storeProfileBinding.cardBottomPreviewButton.visibility = View.VISIBLE
        storeProfileBinding.cardBottomPreviewButton.setOnClickListener {
            toggleClientPreviewMode()
        }
        storeProfileBinding.btnTogglePreviewMode.setOnClickListener {
            toggleClientPreviewMode()
        }

        applyEditorOrPreviewVisibility()
        updateOwnerPublishButtonUI()
    }

    private fun toggleClientPreviewMode() {
        isClientPreviewMode = !isClientPreviewMode
        applyEditorOrPreviewVisibility()
        renderHotelRooms()
        refreshInternalOnlyBanner()
        refreshStoreTextAndPlaceholdersUI()
        renderPublicPaymentMethods()
        renderExtraSections(lastRawExtraSections)
        updateOwnerPublishButtonUI()
        val msg = if (isClientPreviewMode) {
            "👁️ Vista previa activada: así ven tu página los clientes"
        } else {
            "✏️ Modo edición activado"
        }
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
    }

    private fun applyEditorOrPreviewVisibility() {
        if (!isOwner) return
        val editVis = if (isEditingStore) View.VISIBLE else View.GONE
        val clientVis = if (isClientPreviewMode) View.VISIBLE else View.GONE

        storeProfileBinding.cardLiveBuilderBanner.visibility = editVis
        storeProfileBinding.btnOwnerMoreOptions.visibility = editVis
        storeProfileBinding.btnUploadCoverInline.visibility = editVis
        storeProfileBinding.btnUploadLogoInline.visibility = editVis
        storeProfileBinding.btnEditNameInline.visibility = editVis
        storeProfileBinding.btnEditHeaderBgInline.visibility = editVis
        storeProfileBinding.btnEditDescInline.visibility = editVis
        storeProfileBinding.btnEditDescBgInline.visibility = editVis
        storeProfileBinding.btnEditOwnerInline.visibility = editVis
        storeProfileBinding.btnEditAddressInline.visibility = editVis
        storeProfileBinding.btnEditPaymentMethodsInline.visibility = editVis
        storeProfileBinding.layoutExtraSectionsHeaderOwner.visibility = editVis
        storeProfileBinding.btnAddExtraSectionBottom.visibility = editVis

        if (isEditingStore) {
            storeProfileBinding.layoutPublicPaymentMethods.visibility = View.VISIBLE
            if (paymentMethods.isEmpty()) {
                renderPublicPaymentMethods()
            }
        }

        storeProfileBinding.btnFollowStore.visibility = View.VISIBLE
        storeProfileBinding.btnChatStoreOwner.visibility = clientVis
        storeProfileBinding.cardAddReview.visibility = clientVis
        storeProfileBinding.btnContactWhatsApp.visibility = if (isClientPreviewMode && storePhone.isNotEmpty()) View.VISIBLE else View.GONE
        loanSectionController?.setEditMode(isOwner, isEditingStore)
        productSectionController?.setEditMode(isOwner, isEditingStore)
        updateVerifiedBadgeUI()

        // Vista de cliente sobre el propio negocio: botones visibles pero atenuados (al tocarlos avisan)
        val lockedAlpha = if (isClientPreviewMode) 0.45f else 1f
        storeProfileBinding.btnFollowStore.alpha = lockedAlpha
        storeProfileBinding.btnChatStoreOwner.alpha = lockedAlpha
        storeProfileBinding.btnSubmitReview.alpha = lockedAlpha
        storeProfileBinding.btnContactWhatsApp.alpha = lockedAlpha
        applyOwnSelfVisitBar()
    }

    /**
     * Cuando el dueño ve su negocio como cliente, la barra de compra se reemplaza por un aviso fijo
     * con "Ver catálogo" (solo para mirar) y "Editar mi negocio" (abre el editor).
     */
    private val ownSelfVisitPrefs by lazy { getSharedPreferences("store_profile_ui", MODE_PRIVATE) }
    private var isOwnSelfVisitCollapsed: Boolean
        get() = ownSelfVisitPrefs.getBoolean("own_self_visit_bar_collapsed", false)
        set(value) = ownSelfVisitPrefs.edit().putBoolean("own_self_visit_bar_collapsed", value).apply()

    private fun setMainContentBottomPadding(dp: Int) {
        val content = storeProfileBinding.layoutMainProfileContent
        val px = (dp * resources.displayMetrics.density).toInt()
        if (content.paddingBottom != px) {
            content.setPadding(content.paddingLeft, content.paddingTop, content.paddingRight, px)
        }
    }

    /** Muestra la barra completa o la píldora mínima según el estado recordado (con animación suave). */
    private fun renderOwnSelfVisitCollapse(animate: Boolean) {
        val bar = storeProfileBinding.cardOwnSelfVisitBar
        val pill = storeProfileBinding.cardOwnSelfVisitPill
        val (toShow, toHide) = if (isOwnSelfVisitCollapsed) pill to bar else bar to pill
        // Espacio al final del contenido: mínimo con la píldora, amplio con la barra completa
        setMainContentBottomPadding(if (isOwnSelfVisitCollapsed) 64 else 170)
        toHide.animate().cancel()
        toShow.animate().cancel()
        if (!animate) {
            toHide.visibility = View.GONE
            toShow.alpha = 1f
            toShow.translationY = 0f
            toShow.visibility = View.VISIBLE
            return
        }
        val drop = 24f * resources.displayMetrics.density
        toHide.animate().alpha(0f).translationY(drop).setStartDelay(0).setDuration(160).withEndAction {
            toHide.visibility = View.GONE
            toHide.alpha = 1f
            toHide.translationY = 0f
        }.start()
        toShow.alpha = 0f
        toShow.translationY = drop
        toShow.visibility = View.VISIBLE
        toShow.animate().alpha(1f).translationY(0f).setStartDelay(80).setDuration(200).start()
    }

    private fun applyOwnSelfVisitBar() {
        val show = isOwner && isClientPreviewMode
        storeProfileBinding.layoutBottomActionBar.visibility = if (show) View.GONE else View.VISIBLE
        if (!show) {
            storeProfileBinding.cardOwnSelfVisitBar.visibility = View.GONE
            storeProfileBinding.cardOwnSelfVisitPill.visibility = View.GONE
            setMainContentBottomPadding(120)
            return
        }
        renderOwnSelfVisitCollapse(animate = false)
        storeProfileBinding.btnOwnSelfVisitCollapse.setOnClickListener {
            isOwnSelfVisitCollapsed = true
            renderOwnSelfVisitCollapse(animate = true)
        }
        storeProfileBinding.cardOwnSelfVisitPill.setOnClickListener {
            isOwnSelfVisitCollapsed = false
            renderOwnSelfVisitCollapse(animate = true)
        }

        val (whatLabel, browseLabel) = when (businessType) {
            "HOTEL" -> "tu hospedaje" to "🛎️ Ver habitaciones"
            "LOANS" -> "tu servicio" to "💬 Simular préstamo"
            else -> "tu tienda" to "🛍️ Ver catálogo"
        }
        storeProfileBinding.tvOwnSelfVisitTitle.text = tr(R.string.c_estas_viendo_como_lo_ven_tus, whatLabel)
        storeProfileBinding.tvOwnSelfVisitSubtitle.text = when (businessType) {
            "HOTEL" -> "Es tu propio negocio: seguir, reservar, chatear y calificar están desactivados."
            "LOANS" -> "Es tu propio negocio: seguir, solicitar préstamos, chatear y calificar están desactivados."
            else -> "Es tu propio negocio: seguir, comprar, pedir delivery y calificar están desactivados."
        }
        storeProfileBinding.btnOwnSelfVisitBrowse.text = browseLabel
        applyHotelCatalogButtonLabel()
        storeProfileBinding.btnOwnSelfVisitBrowse.setOnClickListener {
            if (businessType == "LOANS") openLoanPreRequestSheet() else showCatalogBottomSheetDialog()
        }
        storeProfileBinding.btnOwnSelfVisitEdit.setOnClickListener {
            if (isClientPreviewMode) toggleClientPreviewMode()
        }
    }

    private fun startOwnerIdentityListener(ownerUid: String) {
        if (ownerUid.isBlank()) return
        ownerIdentityRegistration?.remove()

        // Precarga instantánea offline desde Room o preferencias locales del dueño
        lifecycleScope.launch(Dispatchers.IO) {
            val cachedDir = runCatching {
                com.gomezmart.app.data.AppDatabase.getDatabase(this@StoreProfileActivity)
                    .directoryUserDao().getByUid(ownerUid)
            }.getOrNull()
            withContext(Dispatchers.Main) {
                if (isFinishing || isDestroyed) return@withContext
                if (lastOwnerSnapshot == null && cachedDir != null) {
                    val cachedState = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromLocalCache(
                        rawPlanTier = cachedDir.planTier,
                        planExpiresAt = cachedDir.planExpiresAt,
                        rawVerificationStatus = cachedDir.verificationStatus,
                        rawIsVerified = cachedDir.isVerified
                    )
                    storeIdentityState = cachedState
                    storePlanTier = cachedState.planTier
                    isStoreVerified = cachedState.isOfficiallyVerified
                    updateVerifiedBadgeUI()
                } else if (isOwner && lastOwnerSnapshot == null) {
                    recomputeStoreIdentityAndUI()
                }
            }
        }

        val collection = if (isOwner) "users" else "user_directory"
        ownerIdentityRegistration = db.collection(collection).document(ownerUid)
            .addSnapshotListener { snap, err ->
                if (err != null) return@addSnapshotListener
                if (snap != null && snap.exists()) {
                    lastOwnerSnapshot = snap
                    if (isOwner) {
                        BillingManager.syncFromUserDocument(this, snap)
                    }
                    recomputeStoreIdentityAndUI()
                }
            }
    }

    private fun recomputeStoreIdentityAndUI() {
        val resolved = if (lastStoreSnapshot != null || lastOwnerSnapshot != null) {
            val base = com.gomezmart.app.util.UserPlanVisualHelper.resolveStoreIdentityState(
                storeDoc = lastStoreSnapshot,
                ownerDoc = lastOwnerSnapshot
            )
            if (isOwner && lastOwnerSnapshot == null) {
                val localPlan = com.gomezmart.app.util.UserPlanVisualHelper.getCurrentLocalPlanTier(this)
                val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
                val localVerifStatus = prefs.getString("user_verification_status", null)
                val localVerified = prefs.getBoolean("user_is_verified", false)
                com.gomezmart.app.util.UserPlanVisualHelper.resolveIdentityState(
                    effectivePlan = localPlan,
                    rawVerificationStatus = localVerifStatus,
                    rawIsVerifiedFlag = localVerified
                )
            } else {
                base
            }
        } else if (isOwner) {
            val localPlan = com.gomezmart.app.util.UserPlanVisualHelper.getCurrentLocalPlanTier(this)
            val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
            com.gomezmart.app.util.UserPlanVisualHelper.resolveIdentityState(
                effectivePlan = localPlan,
                rawVerificationStatus = prefs.getString("user_verification_status", null),
                rawIsVerifiedFlag = prefs.getBoolean("user_is_verified", false)
            )
        } else {
            storeIdentityState
        }

        storeIdentityState = resolved
        storePlanTier = resolved.planTier
        isStoreVerified = resolved.isOfficiallyVerified
        updateVerifiedBadgeUI()
    }

    private fun updateVerifiedBadgeUI() {
        val density = resources.displayMetrics.density
        // En la página del negocio la verificación se muestra una sola vez: el sello sobre el logo.
        // Sin check junto al nombre ni píldora "Verificado" en la cabecera. En el editor el sello se
        // oculta porque en esa esquina del logo va el botón de cambiar foto.
        storeProfileBinding.ivVerifiedBadgeStore.visibility = View.GONE
        storeProfileBinding.pillStoreVerified.visibility = View.GONE
        storeProfileBinding.ivProfileLogoVerifiedSeal.visibility =
            if (isStoreVerified && !isEditingStore) View.VISIBLE else View.GONE

        // Tampoco píldora de plan (el plan ya se nota por el aro del logo): la fila de insignias no ocupa espacio.
        storeProfileBinding.tvStorePlanBadge.visibility = View.GONE
        storeProfileBinding.layoutStoreIdentityBadges.visibility = View.GONE

        // Aro exterior ancho en el logo del negocio (sin ocupar espacio dentro del círculo de la foto)
        if (storePlanTier.isPaidOrCourtesy) {
            com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                avatarCard = storeProfileBinding.cardProfileLogo,
                planTier = storePlanTier,
                size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
                outerGoldRingView = storeProfileBinding.viewProfileLogoOuterRing,
                customFrameId = storeLogoFrameId
            )
        } else {
            com.gomezmart.app.util.AvatarFrameViewHelper.clearFrame(storeProfileBinding.viewProfileLogoOuterRing)
            storeProfileBinding.viewProfileLogoOuterRing.visibility = View.GONE
            storeProfileBinding.cardProfileLogo.strokeColor = ContextCompat.getColor(this, R.color.slate_200)
            storeProfileBinding.cardProfileLogo.strokeWidth = (2.5f * density).toInt()
        }

        if (isStoreVerified) {
            storeProfileBinding.tvStoreVerifiedPillLabel.text = when (businessType.uppercase(Locale.ROOT)) {
                "HOTEL" -> "Hospedaje Verificado por GoMezMart"
                "LOANS" -> "Financiera Verificada por GoMezMart"
                else -> "Tienda Verificada por GoMezMart"
            }
        }

        storeProfileBinding.btnOwnerPromotePage.visibility =
            if (isOwner && isEditingStore && businessType in setOf("PRODUCTS", "HOTEL", "LOANS")) View.VISIBLE else View.GONE
        if (isOwner && isEditingStore && !isStoreVerified) {
            val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
            val activePlan = if (storePlanTier.isPaidOrCourtesy) {
                storePlanTier
            } else {
                com.gomezmart.app.util.UserPlanVisualHelper.getCurrentLocalPlanTier(this)
            }
            val rawVerifStatus = if (storeIdentityState.verificationStatus != com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.NONE) {
                storeIdentityState.verificationStatus
            } else {
                com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.fromRaw(
                    prefs.getString("user_verification_status", null)
                )
            }
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.visibility = View.VISIBLE
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.text = when {
                storeIdentityState.isVerificationPausedByPlan ->
                    "⏸️ Verificación pausada · Renueva tu plan"
                !com.gomezmart.app.util.UserPlanVisualHelper.canRequestVerification(activePlan) ->
                    "⭐ Hazte Pro o Empresarial para verificar tu tienda"
                rawVerifStatus == com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.PENDING ->
                    "⏳ Verificación oficial en revisión"
                rawVerifStatus == com.gomezmart.app.util.UserPlanVisualHelper.VerificationStatus.REJECTED ->
                    "🛡️ Volver a solicitar Verificación Oficial"
                else ->
                    "🛡️ Solicitar Verificación Oficial"
            }
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.setTextColor(ContextCompat.getColor(this, R.color.sky_700))
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.sky_200))
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.white))
        } else {
            storeProfileBinding.btnOwnerVerifiedBadgeStatus.visibility = View.GONE
        }
    }

    private fun showSubscriptionBottomSheet(defaultTier: String = BillingManager.TIER_BUSINESS) {
        com.gomezmart.app.dialog.SubscriptionPlansBottomSheet.show(
            this,
            billingManager,
            BillingManager.normalizeTier(defaultTier)
        )
    }

    private fun showVerifiedBadgeInfoDialog() {
        val entityLabel = when (businessType.uppercase(Locale.ROOT)) {
            "HOTEL" -> "Este hospedaje"
            "LOANS" -> "Esta financiera"
            else -> "Esta tienda"
        }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_negocio_oficial_verificado))
            .setMessage(tr(R.string.c_cuenta_con_la_insignia_azul_oficial, entityLabel))
            .setIcon(R.drawable.ic_verified_official)
            .setPositiveButton(tr(R.string.c_entendido), null)
            .show()
    }

    private fun showVerifiedStoreInfoDialog() {
        val tier = BillingManager.getActiveTier(this)
        val isVip = tier == BillingManager.TIER_VIP_30
        val builder = AlertDialog.Builder(this)
            .setTitle(if (isVip) "¡Plan Empresarial VIP Activo! 👑" else "¡Tu Tienda es Oficial! 🛡️")
            .setMessage(
                if (isVip) {
                    "Tu negocio cuenta con el Plan Empresarial VIP (1.5 GB en la Nube y créditos IA cada mes). Para salir primero en el Mercado usa \"Destacar página\"."
                } else {
                    "Tu negocio cuenta con el Plan Profesional (250 MB en la Nube e Insignia Oficial activa). Tus clientes compran con total confianza."
                }
            )
            .setIcon(R.drawable.ic_verified_official)
            .setPositiveButton(tr(R.string.c_excelente), null)
        if (!isVip) {
            builder.setNeutralButton(tr(R.string.c_ver_plan_vip_s_30)) { _, _ ->
                BillingManager.showSubscriptionBottomSheet(this, billingManager, BillingManager.TIER_VIP_30)
            }
        }
        builder.show()
    }

    private fun refreshStoreTextAndPlaceholdersUI() {
        val cleanName = storeDisplayName
        val desc = storeDescription
        val addr = storeAddress
        val owner = storeOwnerName

        if (headerTextTheme == "LIGHT" && headerBgType != "NONE") {
            storeProfileBinding.tvProfileStoreName.setTextColor(
                if (cleanName.isBlank() && isEditingStore) Color.parseColor("#CBD5E1") else Color.WHITE
            )
            storeProfileBinding.tvProfileStoreName.setShadowLayer(6f, 1f, 2f, Color.parseColor("#80000000"))
        } else {
            storeProfileBinding.tvProfileStoreName.setTextColor(
                ContextCompat.getColor(this, if (cleanName.isBlank() && isEditingStore) R.color.slate_400 else R.color.slate_900)
            )
            storeProfileBinding.tvProfileStoreName.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
        storeProfileBinding.tvProfileStoreName.text = if (cleanName.isNotBlank()) {
            com.gomezmart.app.util.RichTextColorHelper.parseStyledText(storeDisplayNameStyled, cleanName)
        } else if (isEditingStore) {
            "Nombre del negocio"
        } else {
            "Tienda GoMezMart"
        }

        if (descTextTheme == "LIGHT" && descBgType != "NONE") {
            storeProfileBinding.tvProfileStoreDesc.setTextColor(
                if (desc.isBlank() && isEditingStore) Color.parseColor("#CBD5E1") else Color.WHITE
            )
            storeProfileBinding.tvProfileStoreDesc.setShadowLayer(4f, 1f, 1.5f, Color.parseColor("#80000000"))
        } else {
            storeProfileBinding.tvProfileStoreDesc.setTextColor(
                ContextCompat.getColor(this, if (desc.isBlank() && isEditingStore) R.color.slate_400 else R.color.slate_700)
            )
            storeProfileBinding.tvProfileStoreDesc.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
        storeProfileBinding.tvProfileStoreDesc.text = if (desc.isNotBlank()) {
            com.gomezmart.app.util.RichTextColorHelper.parseStyledText(storeDescriptionStyled, desc)
        } else if (isEditingStore) {
            "Agrega una descripción atractiva de tu negocio..."
        } else {
            "Sin descripción disponible."
        }

        storeProfileBinding.tvProfileStoreAddress.text = if (addr.isNotBlank()) {
            android.text.SpannableStringBuilder("📍 ").append(
                com.gomezmart.app.util.RichTextColorHelper.parseStyledText(storeAddressStyled, addr)
            )
        } else if (isEditingStore) {
            "Dirección de tu negocio (toca ✏️ Ubicación)"
        } else {
            "📍 Ubicación no especificada"
        }

        storeProfileBinding.tvProfileOwnerName.text = if (owner.isNotBlank()) {
            com.gomezmart.app.util.RichTextColorHelper.parseStyledText(storeOwnerNameStyled, owner)
        } else if (isEditingStore) {
            "Nombre del Fundador / Dueño"
        } else {
            "Propietario GoMezMart"
        }

        if (storeLogoUrl.isNullOrEmpty()) {
            storeProfileBinding.layoutLogoPlaceholder.visibility = if (isEditingStore) View.VISIBLE else View.GONE
        }
        if (storeCoverUrl.isNullOrEmpty()) {
            storeProfileBinding.layoutCoverPlaceholder.visibility = if (isEditingStore) View.VISIBLE else View.GONE
        }
        applyStoreDescriptionCollapseState()
    }

    private fun applyStoreDescriptionCollapseState() {
        val tv = storeProfileBinding.tvProfileStoreDesc
        val toggle = storeProfileBinding.tvToggleStoreDesc

        val isLightOnDark = descTextTheme == "LIGHT" && descBgType != "NONE"
        if (isLightOnDark) {
            toggle.setTextColor(Color.WHITE)
            toggle.setShadowLayer(4f, 1f, 1.5f, Color.parseColor("#80000000"))
        } else {
            toggle.setTextColor(ContextCompat.getColor(this, R.color.purple_600))
            toggle.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }

        if (isEditingStore || storeDescription.isBlank()) {
            tv.maxLines = Int.MAX_VALUE
            tv.ellipsize = null
            toggle.visibility = View.GONE
            return
        }

        if (isStoreDescExpanded) {
            tv.maxLines = Int.MAX_VALUE
            tv.ellipsize = null
            tv.post {
                if (isFinishing || isDestroyed) return@post
                if (isEditingStore) {
                    toggle.visibility = View.GONE
                    return@post
                }
                val exceeds = tv.lineCount > 4
                toggle.visibility = if (exceeds) View.VISIBLE else View.GONE
                toggle.text = tr(R.string.c_ver_menos)
            }
        } else {
            tv.maxLines = 4
            tv.ellipsize = android.text.TextUtils.TruncateAt.END
            tv.post {
                if (isFinishing || isDestroyed) return@post
                if (isEditingStore) {
                    tv.maxLines = Int.MAX_VALUE
                    tv.ellipsize = null
                    toggle.visibility = View.GONE
                    return@post
                }
                val layout = tv.layout
                val isTruncated = layout != null && (
                    layout.lineCount > 4 ||
                        (layout.lineCount > 0 && layout.getEllipsisCount(layout.lineCount - 1) > 0)
                    )
                toggle.visibility = if (isTruncated) View.VISIBLE else View.GONE
                toggle.text = tr(R.string.c_ver_mas)
            }
        }
    }

    private fun updateOwnerPublishButtonUI() {
        if (!isOwner) return
        storeProfileBinding.cardBottomPreviewButton.visibility = View.VISIBLE
        if (isClientPreviewMode) {
            storeProfileBinding.tvPreviewButtonIcon.text = "✏️"
            storeProfileBinding.tvPreviewButtonText.text = tr(R.string.c_editar)
            storeProfileBinding.cardBottomPreviewButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.purple_50))

            if (businessType == "HOTEL") {
                storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.purple_600))
                storeProfileBinding.tvCatalogButtonIcon.text = "🛎️"
                storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_ver_habitaciones)
            } else if (businessType == "LOANS") {
                storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.purple_600))
                storeProfileBinding.tvCatalogButtonIcon.text = "💬"
                storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_solicitar_prestamo)
            } else {
                storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.purple_600))
                storeProfileBinding.tvCatalogButtonIcon.text = "🛍️"
                storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_ver_catalogo_virtual)
            }
            if (businessType != "LOANS" && allStoreProducts.isNotEmpty()) {
                storeProfileBinding.tvCatalogBadgeCount.visibility = View.VISIBLE
                storeProfileBinding.tvCatalogBadgeCount.text = allStoreProducts.size.toString()
            } else {
                storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE
            }
            storeProfileBinding.cardBottomCatalogButton.setOnClickListener {
                if (businessType == "LOANS") openLoanPreRequestSheet() else showCatalogBottomSheetDialog()
            }
            storeProfileBinding.btnOpenStoreCatalog.setOnClickListener {
                if (businessType == "LOANS") openLoanPreRequestSheet() else showCatalogBottomSheetDialog()
            }
            return
        }

        // Modo Edición / Constructor en vivo
        storeProfileBinding.tvPreviewButtonIcon.text = "👁️"
        storeProfileBinding.tvPreviewButtonText.text = tr(R.string.c_vista_previa)
        storeProfileBinding.cardBottomPreviewButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.white))
        storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE

        val systemLabel = when (businessType) {
            "HOTEL" -> "HOTEL"
            "LOANS" -> "SERVICIO"
            else -> "TIENDA"
        }

        if (isStoreBanned) {
            storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.red_600))
            storeProfileBinding.tvCatalogButtonIcon.text = "⚠️"
            storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_suspendida)
            storeProfileBinding.tvLiveBuilderBannerTitle.text = tr(R.string.c_tu_pagina_fue_suspendida_temporalmente)
            storeProfileBinding.tvLiveBuilderBannerSub.text = if (storeBanReason.isNotEmpty()) {
                "Motivo: $storeBanReason. Toca el botón rojo para contactar a soporte."
            } else {
                "Está oculta del Mercado por revisión de moderación. Toca el botón rojo para contactar a soporte."
            }
        } else if (isStoreOnline) {
            storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.emerald_600))
            storeProfileBinding.tvCatalogButtonIcon.text = "🌐"
            storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_en_linea, systemLabel)
            storeProfileBinding.tvLiveBuilderBannerTitle.text = when (businessType) {
                "HOTEL" -> "🌐 Tu hotel está publicado · Rol Dueño activo"
                "LOANS" -> "🌐 Tu página financiera está publicada · Rol Dueño activo"
                else -> "🌐 Tu tienda está publicada · Rol Dueño activo"
            }
            storeProfileBinding.tvLiveBuilderBannerSub.text = tr(R.string.c_los_clientes_pueden_visitarte_desde_el)
        } else {
            storeProfileBinding.cardBottomCatalogButton.setCardBackgroundColor(ContextCompat.getColor(this, R.color.purple_600))
            storeProfileBinding.tvCatalogButtonIcon.text = "🚀"
            storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_publicar, systemLabel)
            storeProfileBinding.tvLiveBuilderBannerTitle.text = when (businessType) {
                "HOTEL" -> "🛠️ Borrador privado · Prepara tu hotel sin prisa"
                "LOANS" -> "🛠️ Borrador privado · Prepara tu página sin prisa"
                else -> "🛠️ Borrador privado · Prepara tu tienda sin prisa"
            }
            storeProfileBinding.tvLiveBuilderBannerSub.text = tr(R.string.c_nadie_ve_esta_pagina_ni_cambia)
        }
        storeProfileBinding.cardBottomCatalogButton.setOnClickListener {
            handleOwnerPublishClick()
        }
        storeProfileBinding.btnOpenStoreCatalog.setOnClickListener {
            handleOwnerPublishClick()
        }
    }

    private fun handleOwnerPublishClick() {
        if (requireLoginForGuest(tr(R.string.c_publicar_tu_pagina_en_el_mercado))) return
        if (isStoreBanned) {
            val detail = if (storeBanReason.isNotEmpty()) {
                "Tu página está suspendida temporalmente del Mercado.\n\nMotivo: $storeBanReason"
            } else {
                "Tu página está suspendida temporalmente por revisión de moderación."
            }
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_pagina_suspendida))
                .setMessage(detail)
                .setPositiveButton(tr(R.string.c_entendido), null)
                .setNeutralButton(tr(R.string.c_contactar_soporte)) { _, _ ->
                    showReportErrorDialog(this)
                }
                .show()
            return
        }
        val isHotel = businessType == "HOTEL"
        val isLoans = businessType == "LOANS"
        val systemName = when (businessType) {
            "HOTEL" -> "hotel"
            "LOANS" -> "servicio financiero"
            else -> "tienda"
        }
        val systemLabel = when (businessType) {
            "HOTEL" -> "Hotel"
            "LOANS" -> "Servicio"
            else -> "Tienda"
        }

        if (!isStoreOnline) {
            if (storeDisplayName.isBlank() || storeDisplayName.equals("Mi Negocio", ignoreCase = true)) {
                Toast.makeText(this, tr(R.string.c_primero_edita_el_nombre_de_tu, systemName), Toast.LENGTH_LONG).show()
                storeProfileBinding.btnEditNameInline.performClick()
                return
            }

            if (isLoans) {
                val summary = com.gomezmart.app.util.LoanComplianceValidator.evaluatePublishReadiness(
                    storeName = storeDisplayName,
                    storeDescription = storeDescription,
                    storePhone = storePhone,
                    storeAddress = storeAddress,
                    config = currentLoanConfig,
                    storeLogoUrl = storeLogoUrl,
                    storeCoverUrl = storeCoverUrl
                )
                val firstIncomplete = summary.items.firstOrNull { !it.completed }
                if (firstIncomplete != null && firstIncomplete.id != "ETHICS") {
                    Toast.makeText(this, "⚠️ ${summary.blockingErrors.firstOrNull() ?: "Completa los requisitos antes de publicar"}", Toast.LENGTH_LONG).show()
                    when (firstIncomplete.id) {
                        "NAME" -> storeProfileBinding.btnEditNameInline.performClick()
                        "LOGO" -> showImagePickerOptions("LOGO")
                        "COVER" -> showImagePickerOptions("COVER")
                        "CONDITIONS" -> loanSectionController?.openConditionsEditor()
                        "REQUIREMENTS" -> loanSectionController?.openRequirementsEditor()
                        "CONTACT" -> showInlineAddressOptions()
                    }
                    return
                }
                if (summary.blockingErrors.any { it.contains("frases prohibidas", ignoreCase = true) }) {
                    Toast.makeText(this, "⚠️ ${summary.blockingErrors.first()}", Toast.LENGTH_LONG).show()
                    return
                }
                if (!currentLoanConfig.ethicalTermsAccepted) {
                    loanSectionController?.openEthicalTermsDialog {
                        showPublishConfirmationDialog(systemName, systemLabel, isHotel = false)
                    }
                    return
                }
            } else if (businessType == "PRODUCTS") {
                val summary = com.gomezmart.app.util.ProductStoreComplianceValidator.evaluatePublishReadiness(
                    storeName = storeDisplayName,
                    storeDescription = storeDescription,
                    storePhone = storePhone,
                    storeAddress = storeAddress,
                    activeProductsCount = allStoreProducts.count { it.price > 0.0 },
                    config = currentProductConfig,
                    promos = currentStorePromos,
                    storeLogoUrl = storeLogoUrl,
                    storeCoverUrl = storeCoverUrl
                )
                if (summary.blockingErrors.any { it.contains("prohibidos", ignoreCase = true) }) {
                    Toast.makeText(this, "⚠️ ${summary.blockingErrors.first()}", Toast.LENGTH_LONG).show()
                    return
                }
                val firstIncomplete = summary.items.firstOrNull { !it.completed }
                if (firstIncomplete != null && firstIncomplete.id != "TERMS") {
                    Toast.makeText(this, "⚠️ ${summary.blockingErrors.firstOrNull() ?: "Completa los requisitos antes de publicar"}", Toast.LENGTH_LONG).show()
                    when (firstIncomplete.id) {
                        "IDENTITY" -> storeProfileBinding.btnEditNameInline.performClick()
                        "LOGO" -> showImagePickerOptions("LOGO")
                        "COVER" -> showImagePickerOptions("COVER")
                        "CATALOG" -> startActivity(Intent(this, AddProductActivity::class.java))
                        "LOGISTICS" -> productSectionController?.openLogisticsEditor()
                        "POLICY" -> productSectionController?.openPoliciesEditor()
                    }
                    return
                }
                if (!currentProductConfig.commerceTermsAccepted) {
                    productSectionController?.openCommerceTermsDialog {
                        showPublishConfirmationDialog(systemName, systemLabel, isHotel = false)
                    }
                    return
                }
            } else if (isHotel) {
                if (storeLogoUrl.isNullOrBlank()) {
                    Toast.makeText(this, tr(R.string.c_sube_el_logo_de_tu_hotel), Toast.LENGTH_LONG).show()
                    showImagePickerOptions("LOGO")
                    return
                }
                if (storeCoverUrl.isNullOrBlank()) {
                    Toast.makeText(this, tr(R.string.c_sube_una_foto_de_portada_para), Toast.LENGTH_LONG).show()
                    showImagePickerOptions("COVER")
                    return
                }
            }

            showPublishConfirmationDialog(systemName, systemLabel, isHotel)
        } else {
            val catalogOption = when {
                isHotel -> "🛎️ Ver habitaciones del hotel"
                isLoans -> "👁️ Ver vista previa de clientes"
                else -> "🛍️ Ver mi catálogo"
            }
            val shareOption = when {
                isHotel -> "🔗 Compartir enlace de mi hotel"
                isLoans -> "🔗 Compartir enlace de mi servicio"
                else -> "🔗 Compartir mi catálogo virtual"
            }
            val options = arrayOf(catalogOption, shareOption, "⏸️ Ocultar del Mercado temporalmente")
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_tu_esta_en_linea, systemName))
                .setItems(options) { _, which ->
                    when (which) {
                        0 -> if (isLoans) toggleClientPreviewMode() else showCatalogBottomSheetDialog()
                        1 -> storeProfileBinding.btnShareStoreProfile.performClick()
                        2 -> {
                            AlertDialog.Builder(this)
                                .setTitle(tr(R.string.c_ocultar_del_mercado_temporalmente))
                                .setMessage(
                                    tr(R.string.c_tu_dejara_de_mostrarse_en_el, systemName) +
                                    "Mientras no tengas otra tienda publicada, tu perfil público volverá temporalmente a \"Comprador\" y se ocultará el botón de tienda para otros usuarios.\n\n" +
                                    "Tus productos, fotos y datos privados siguen intactos. En cuanto vuelvas a publicarla recuperarás automáticamente tu rol de Dueño."
                                )
                                .setPositiveButton(tr(R.string.c_si_ocultar)) { _, _ ->
                                    saveStoreFields(mapOf("is_online" to false)) {
                                        isStoreOnline = false
                                        updateOwnerPublishButtonUI()
                                        Toast.makeText(
                                            this,
                                            tr(R.string.c_tu_se_oculto_del_mercado_modo, systemName),
                                            Toast.LENGTH_LONG
                                        ).show()
                                    }
                                }
                                .setNegativeButton(tr(R.string.c_cancelar), null)
                                .show()
                        }
                    }
                }
                .setNegativeButton(tr(R.string.c_cerrar), null)
                .show()
        }
    }

    private fun showPublishConfirmationDialog(systemName: String, systemLabel: String, isHotel: Boolean) {
        val density = resources.displayMetrics.density
        val dialogView = android.widget.LinearLayout(this).apply {
            orientation = android.widget.LinearLayout.VERTICAL
            val pad = (20 * density).toInt()
            setPadding(pad, pad, pad, 0)
        }

        val tvInfo = android.widget.TextView(this).apply {
            text = when {
                isHotel -> "Tu hotel '$storeDisplayName' se publicará en el Mercado en Línea de GoMezMart.\nLos huéspedes podrán encontrar tu hospedaje, consultar las habitaciones disponibles y comunicarse contigo para reservar.\n\n👑 Al publicar, tu perfil público activará oficialmente el rol de Dueño de $storeDisplayName."
                businessType == "LOANS" -> "Tu servicio financiero '$storeDisplayName' se publicará en el Mercado en Línea de GoMezMart.\nLos solicitantes podrán simular cuotas con tus tasas transparentes y contactarte de forma segura por chat.\n\n👑 Al publicar, tu perfil público activará oficialmente el rol de Dueño de $storeDisplayName."
                else -> "Tu $systemName '$storeDisplayName' se publicará en el Mercado en Línea de GoMezMart.\nTus clientes podrán explorar tu catálogo y hacer pedidos.\n\n👑 Al publicar, tu perfil público activará oficialmente el rol de Dueño de $storeDisplayName."
            }
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_700))
            setLineSpacing(4f, 1f)
        }
        dialogView.addView(tvInfo)

        var etAddress: android.widget.EditText? = null
        if (storeAddress.isBlank()) {
            val tvAddrLabel = android.widget.TextView(this).apply {
                text = tr(R.string.c_direccion_o_ciudad_del, systemLabel)
                textSize = 12.5f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.purple_700))
                val topM = (16 * density).toInt()
                setPadding(0, topM, 0, (6 * density).toInt())
            }
            dialogView.addView(tvAddrLabel)

            val suggestedAddr = when {
                storeDisplayName.contains(" - ") -> storeDisplayName.substringAfter(" - ").trim()
                storeDisplayName.contains(", ") -> storeDisplayName.substringAfter(", ").trim()
                else -> ""
            }

            etAddress = android.widget.EditText(this).apply {
                hint = tr(R.string.c_ej_requena_peru_o_av_principal)
                if (suggestedAddr.isNotEmpty()) setText(suggestedAddr)
                textSize = 14f
                setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_900))
            }
            dialogView.addView(etAddress)
        }

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_publicar_en_el_mercado, systemLabel))
            .setView(dialogView)
            .setPositiveButton(tr(R.string.c_publicar_ahora)) { _, _ ->
                val newAddr = etAddress?.text?.toString()?.trim() ?: storeAddress
                val fieldsToSave = mutableMapOf<String, Any>("is_online" to true)
                if (newAddr.isNotBlank()) {
                    fieldsToSave["business_address"] = newAddr
                    storeAddress = newAddr
                }
                saveStoreFields(fieldsToSave) {
                    isStoreOnline = true
                    updateOwnerPublishButtonUI()
                    refreshStoreTextAndPlaceholdersUI()
                    AlertDialog.Builder(this@StoreProfileActivity)
                        .setTitle(tr(R.string.c_negocio_publicado_en_el_mercado))
                        .setMessage(
                            tr(R.string.c_tu_ya_esta_visible_para_clientes, systemName, storeDisplayName) +
                            "👑 Tu perfil público ahora muestra oficialmente \"Dueño de $storeDisplayName\" y los usuarios podrán visitar tu página desde el Mercado, Directorio y Chats."
                        )
                        .setPositiveButton(tr(R.string.c_genial), null)
                        .show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showEditTextFieldDialog(
        title: String,
        hint: String,
        initialValue: String,
        initialStyledHtml: String = "",
        multiline: Boolean,
        enableColorPicker: Boolean = true,
        onSave: (plainText: String, styledHtml: String) -> Unit
    ) {
        val scrollView = android.widget.ScrollView(this).apply {
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(52, 24, 52, 12)
        }
        val et = EditText(this).apply {
            this.hint = hint
            if (multiline) {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                minLines = 2
                maxLines = 5
                gravity = Gravity.TOP or Gravity.START
            } else {
                inputType = android.text.InputType.TYPE_CLASS_TEXT or
                        android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                        android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
                maxLines = 1
            }
            setText(initialValue, TextView.BufferType.SPANNABLE)
            setSelection(text.length)
        }
        com.gomezmart.app.util.SpanishInputHelper.configureEditText(et)
        container.addView(et)

        if (enableColorPicker) {
            val colorPanel = com.gomezmart.app.util.RichTextColorHelper.createWordColorEditorPanel(
                context = this,
                editText = et,
                initialStyledHtml = initialStyledHtml
            )
            container.addView(colorPanel)
        }

        scrollView.addView(container)

        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setView(scrollView)
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                val editable = et.text
                val plain = com.gomezmart.app.util.RichTextColorHelper.extractPlainText(editable)
                val styled = if (enableColorPicker && editable != null) {
                    com.gomezmart.app.util.RichTextColorHelper.toStyledHtml(editable)
                } else {
                    ""
                }
                onSave(plain, styled)
            }
            .create()
        com.gomezmart.app.util.SpanishInputHelper.attachToDialog(dialog)
        dialog.show()
    }

    private fun showInlineAddressOptions() {
        val options = arrayOf("🗺️ Seleccionar en el Mapa GPS", "✍️ Escribir dirección manualmente")
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_ubicacion_del_negocio))
            .setItems(options) { _, which ->
                if (which == 0) {
                    mapSelectorLauncher.launch(Intent(this, BusinessMapSelectorActivity::class.java))
                } else {
                    showEditTextFieldDialog(
                        title = "Dirección del Negocio",
                        hint = "Ej. Av. Principal 123, Centro",
                        initialValue = storeAddress,
                        initialStyledHtml = storeAddressStyled,
                        multiline = false,
                        enableColorPicker = true
                    ) { newAddr, styledAddr ->
                        saveStoreFields(
                            mapOf(
                                "business_address" to newAddr,
                                "business_address_styled" to styledAddr
                            )
                        )
                    }
                }
            }
            .show()
    }

    private fun saveInlineLocation(
        lat: Double,
        lng: Double,
        addressFromMap: String,
        cityFromMap: String = "",
        regionFromMap: String = "",
        countryFromMap: String = "",
        countryCodeFromMap: String = "",
        postalCodeFromMap: String = ""
    ) {
        lifecycleScope.launch(Dispatchers.IO) {
            val resolved = if (lat != 0.0 || lng != 0.0) {
                com.gomezmart.app.util.AppLocationEngine.reverseGeocodeToLocation(
                    context = this@StoreProfileActivity,
                    lat = lat,
                    lng = lng,
                    fallbackAddress = addressFromMap,
                    accuracyMode = com.gomezmart.app.util.AppLocationEngine.ACCURACY_PRECISE,
                    source = com.gomezmart.app.util.AppLocationEngine.SOURCE_GPS
                )
            } else {
                com.gomezmart.app.util.AppLocationEngine.getCachedLocation(this@StoreProfileActivity)
            }

            val detectedCity = com.gomezmart.app.util.MarketplaceGeoHelper.cleanCityLabel(
                cityFromMap.ifEmpty { resolved.cleanCity }
            )
            val detectedRegion = regionFromMap.ifEmpty { resolved.region }
            val detectedPostalCode = postalCodeFromMap.ifEmpty { resolved.postalCode }
            val detectedCountryCode = com.gomezmart.app.util.MarketplaceGeoHelper.resolveCountryCode(
                countryFromMap.ifEmpty { resolved.country },
                countryCodeFromMap.ifEmpty { resolved.countryCode }
            )
            val detectedCountry = com.gomezmart.app.util.MarketplaceGeoHelper.resolveCountryName(
                countryFromMap.ifEmpty { resolved.country },
                detectedCountryCode
            )

            val fields = mutableMapOf<String, Any>(
                "latitude" to lat,
                "longitude" to lng,
                "business_city" to detectedCity,
                "business_city_normalized" to com.gomezmart.app.util.MarketplaceGeoHelper.normalizeGeo(detectedCity),
                "business_region" to detectedRegion,
                "business_region_normalized" to com.gomezmart.app.util.MarketplaceGeoHelper.normalizeGeo(detectedRegion),
                "business_postal_code" to detectedPostalCode,
                "business_country" to detectedCountry,
                "business_country_code" to detectedCountryCode
            )
            val finalAddress = addressFromMap.ifEmpty { resolved.address }
            if (finalAddress.isNotEmpty()) {
                fields["business_address"] = finalAddress
            }
            withContext(Dispatchers.Main) {
                saveStoreFields(fields)
            }
        }
    }

    private fun startCrop(uri: Uri, type: String) {
        currentCropType = type
        val options = CropImageOptions().apply {
            guidelines = CropImageView.Guidelines.ON
            activityTitle = "Ajustar Imagen"
            borderCornerOffset = 20f
            borderCornerThickness = 6f
            borderCornerLength = 20f
            allowRotation = true
            allowFlipping = true
            if (type == "LOGO") {
                cropShape = CropImageView.CropShape.OVAL
                fixAspectRatio = true
                aspectRatioX = 1
                aspectRatioY = 1
            } else if (type == "HEADER_BG" || type == "DESC_BG") {
                cropShape = CropImageView.CropShape.RECTANGLE
                fixAspectRatio = false
            } else {
                cropShape = CropImageView.CropShape.RECTANGLE
                fixAspectRatio = false
                aspectRatioX = 16
                aspectRatioY = 9
            }
            showProgressBar = true
            activityMenuIconColor = Color.WHITE
            backgroundColor = Color.parseColor("#CC000000")
        }
        cropImage.launch(CropImageContractOptions(uri, options))
    }

    private fun showMainImageOptions(type: String) {
        val isLogo = type == "LOGO"
        val dialog = BottomSheetDialog(this)
        val b = BottomSheetStoreLogoOptionsBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val baseBottomPadding = b.layoutLogoOptionsRoot.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.layoutLogoOptionsRoot) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPadding + navBottom)
            insets
        }

        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            sheet?.let {
                val behavior = BottomSheetBehavior.from(it)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        b.btnCloseLogoSheet.setOnClickListener { dialog.dismiss() }

        if (isLogo) {
            val hasLogo = !storeLogoUrl.isNullOrEmpty()
            b.tvLogoSheetTitle.text = tr(R.string.c_gestionar_logo)
            b.tvLogoSheetSubtitle.text = tr(R.string.c_imagen_marco_y_posicion_en_tu)
            b.tvOptUploadTitle.text = if (hasLogo) "Cambiar logo" else "Subir logo"

            if (hasLogo) {
                b.ivLogoPreviewPlaceholder.visibility = View.GONE
                b.ivLogoPreviewMini.visibility = View.VISIBLE
                Glide.with(this)
                    .load(storeLogoUrl)
                    .centerCrop()
                    .into(b.ivLogoPreviewMini)
            } else {
                b.ivLogoPreviewPlaceholder.visibility = View.VISIBLE
                b.ivLogoPreviewMini.visibility = View.GONE
            }

            b.cardOptUploadLogo.setOnClickListener {
                dialog.dismiss()
                showImagePickerOptions("LOGO")
            }

            b.cardOptCropLogo.visibility = if (hasLogo) View.VISIBLE else View.GONE
            b.cardOptCropLogo.setOnClickListener {
                dialog.dismiss()
                editCurrentMainImage("LOGO")
            }

            val currentFrameName = com.gomezmart.app.util.AvatarFrameCatalog.findById(storeLogoFrameId)?.name ?: "Original"
            b.tvOptFrameSubtitle.text = tr(R.string.c_marco_actual, currentFrameName)
            b.cardOptLogoFrame.visibility = View.VISIBLE
            b.cardOptLogoFrame.setOnClickListener {
                dialog.dismiss()
                openLogoFrameStudio()
            }

            b.layoutLogoPositionSection.visibility = View.VISIBLE
            val strokeNormal = (1.2f * resources.displayMetrics.density).toInt().coerceAtLeast(1)
            val strokeSelected = (1.8f * resources.displayMetrics.density).toInt().coerceAtLeast(2)

            fun stylePosCard(
                card: com.google.android.material.card.MaterialCardView,
                dot: View,
                label: TextView,
                selected: Boolean
            ) {
                card.setCardBackgroundColor(Color.parseColor(if (selected) "#F5F3FF" else "#F8FAFC"))
                card.strokeColor = Color.parseColor(if (selected) "#7C3AED" else "#E2E8F0")
                card.strokeWidth = if (selected) strokeSelected else strokeNormal
                dot.backgroundTintList = ColorStateList.valueOf(Color.parseColor(if (selected) "#7C3AED" else "#94A3B8"))
                label.setTextColor(Color.parseColor(if (selected) "#5B21B6" else "#475569"))
            }

            fun renderPositionSelection(pos: String) {
                val normalized = pos.uppercase(Locale.ROOT)
                stylePosCard(b.cardPosLeft, b.dotPosLeft, b.tvPosLeft, normalized == "LEFT" || (normalized != "CENTER" && normalized != "RIGHT"))
                stylePosCard(b.cardPosCenter, b.dotPosCenter, b.tvPosCenter, normalized == "CENTER")
                stylePosCard(b.cardPosRight, b.dotPosRight, b.tvPosRight, normalized == "RIGHT")
            }

            fun selectLogoPosition(selectedPos: String) {
                if (storeLogoPosition.equals(selectedPos, ignoreCase = true)) return
                storeLogoPosition = selectedPos
                renderPositionSelection(selectedPos)
                applyLogoPositionUI(selectedPos)
                saveStoreFields(mapOf("business_logo_position" to selectedPos))
            }

            renderPositionSelection(storeLogoPosition)
            b.cardPosLeft.setOnClickListener { selectLogoPosition("LEFT") }
            b.cardPosCenter.setOnClickListener { selectLogoPosition("CENTER") }
            b.cardPosRight.setOnClickListener { selectLogoPosition("RIGHT") }
        } else {
            val hasCover = !storeCoverUrl.isNullOrEmpty()
            b.tvLogoSheetTitle.text = tr(R.string.c_gestionar_portada)
            b.tvLogoSheetSubtitle.text = tr(R.string.c_cambia_o_recorta_la_imagen_principal)
            b.tvOptUploadTitle.text = if (hasCover) "Cambiar portada" else "Subir portada"
            b.cardLogoPreviewMini.radius = 12f * resources.displayMetrics.density

            if (hasCover) {
                b.ivLogoPreviewPlaceholder.visibility = View.GONE
                b.ivLogoPreviewMini.visibility = View.VISIBLE
                Glide.with(this)
                    .load(storeCoverUrl)
                    .centerCrop()
                    .into(b.ivLogoPreviewMini)
            } else {
                b.ivLogoPreviewPlaceholder.visibility = View.VISIBLE
                b.ivLogoPreviewMini.visibility = View.GONE
            }

            b.cardOptUploadLogo.setOnClickListener {
                dialog.dismiss()
                showImagePickerOptions(type)
            }

            b.cardOptCropLogo.visibility = if (hasCover) View.VISIBLE else View.GONE
            b.cardOptCropLogo.setOnClickListener {
                dialog.dismiss()
                editCurrentMainImage(type)
            }

            b.cardOptLogoFrame.visibility = View.GONE
            b.layoutLogoPositionSection.visibility = View.GONE
        }

        dialog.show()
    }

    private fun editCurrentMainImage(type: String) {
        val currentUrl = if (type == "LOGO") storeLogoUrl else storeCoverUrl
        if (!currentUrl.isNullOrEmpty()) {
            Toast.makeText(this, tr(R.string.c_preparando_imagen), Toast.LENGTH_SHORT).show()
            lifecycleScope.launch(Dispatchers.IO) {
                try {
                    val cropTempDir = File(filesDir, "crop_temp").apply { mkdirs() }
                    val tempFile = File(cropTempDir, "temp_crop_${type.lowercase()}_${System.currentTimeMillis()}.png")
                    if (currentUrl.startsWith("http://") || currentUrl.startsWith("https://")) {
                        val downloadedFile = Glide.with(this@StoreProfileActivity)
                            .downloadOnly()
                            .load(currentUrl)
                            .submit()
                            .get()
                        downloadedFile.copyTo(tempFile, overwrite = true)
                    } else {
                        val sourceFile = if (currentUrl.startsWith("file://")) File(Uri.parse(currentUrl).path!!) else File(currentUrl)
                        if (sourceFile.exists()) {
                            sourceFile.copyTo(tempFile, overwrite = true)
                        } else {
                            val inputStream = contentResolver.openInputStream(Uri.parse(currentUrl))
                            val outputStream = FileOutputStream(tempFile)
                            inputStream?.use { input -> outputStream.use { output -> input.copyTo(output) } }
                        }
                    }

                    val localUri = FileProvider.getUriForFile(
                        this@StoreProfileActivity,
                        "$packageName.provider",
                        tempFile
                    )
                    withContext(Dispatchers.Main) {
                        startCrop(localUri, type)
                    }
                } catch (e: Exception) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_error_al_cargar_la_imagen_para), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        } else {
            Toast.makeText(this, tr(R.string.c_no_hay_imagen_para_editar), Toast.LENGTH_SHORT).show()
        }
    }

    private fun openLogoFrameStudio() {
        val effectivePlan = if (storePlanTier.isPaidOrCourtesy) {
            storePlanTier
        } else {
            com.gomezmart.app.util.UserPlanVisualHelper.getCurrentLocalPlanTier(this)
        }
        com.gomezmart.app.dialog.StoreLogoFrameStudioDialog.show(
            activity = this,
            logoUrl = storeLogoUrl,
            currentFrameId = storeLogoFrameId,
            planTier = effectivePlan,
            onSaveFrame = { frameId ->
                storeLogoFrameId = frameId
                updateVerifiedBadgeUI()
                saveStoreFields(mapOf("business_logo_frame" to frameId)) {
                    val msg = if (frameId.isBlank()) {
                        "Marco original restaurado ✨"
                    } else {
                        val frameName = com.gomezmart.app.util.AvatarFrameCatalog.findById(frameId)?.name ?: "Marco"
                        "Marco \"$frameName\" guardado ✨"
                    }
                    Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
                }
            },
            onUpgradeRequested = { targetBillingTier ->
                showSubscriptionBottomSheet(targetBillingTier)
            }
        )
    }

    private fun applyLogoPositionUI(position: String) {
        val container = storeProfileBinding.flLogoOuterContainer
        val params = container.layoutParams as? RelativeLayout.LayoutParams ?: return
        val margin20 = (20 * resources.displayMetrics.density).toInt()

        params.removeRule(RelativeLayout.ALIGN_PARENT_START)
        params.removeRule(RelativeLayout.ALIGN_PARENT_LEFT)
        params.removeRule(RelativeLayout.CENTER_HORIZONTAL)
        params.removeRule(RelativeLayout.ALIGN_PARENT_END)
        params.removeRule(RelativeLayout.ALIGN_PARENT_RIGHT)

        when (position.uppercase(Locale.ROOT)) {
            "CENTER" -> {
                params.addRule(RelativeLayout.CENTER_HORIZONTAL, RelativeLayout.TRUE)
                params.marginStart = 0
                params.marginEnd = 0
            }
            "RIGHT" -> {
                params.addRule(RelativeLayout.ALIGN_PARENT_END, RelativeLayout.TRUE)
                params.marginStart = 0
                params.marginEnd = margin20
            }
            else -> {
                params.addRule(RelativeLayout.ALIGN_PARENT_START, RelativeLayout.TRUE)
                params.marginStart = margin20
                params.marginEnd = 0
            }
        }
        container.layoutParams = params
    }

    private fun loadHeaderBackgroundImage(source: String?) {
        val raw = source.orEmpty().trim()
        val localBgFile = File(filesDir, "header_bg_live.jpg")

        val rawBase64 = when {
            raw.startsWith("data:image/") && raw.contains(",") -> raw.substringAfter(",")
            raw.length > 500 && !raw.startsWith("http") && !raw.startsWith("/") && !raw.startsWith("content:") && !raw.startsWith("file:") -> raw
            else -> null
        }

        try {
            when {
                rawBase64 != null -> {
                    val bytes = Base64.decode(rawBase64, Base64.DEFAULT)
                    Glide.with(this)
                        .asBitmap()
                        .load(bytes)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                }
                raw.startsWith("http://") || raw.startsWith("https://") -> {
                    Glide.with(this)
                        .load(raw)
                        .diskCacheStrategy(DiskCacheStrategy.ALL)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                }
                raw.startsWith("content://") || raw.startsWith("file://") -> {
                    Glide.with(this)
                        .load(Uri.parse(raw))
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                }
                raw.isNotEmpty() && File(raw).exists() -> {
                    Glide.with(this)
                        .load(File(raw))
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                }
                localBgFile.exists() -> {
                    Glide.with(this)
                        .load(localBgFile)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                }
                else -> {
                    storeProfileBinding.ivHeaderCustomBg.setImageDrawable(null)
                    storeProfileBinding.ivHeaderCustomBg.visibility = View.GONE
                }
            }
        } catch (e: Exception) {
            Log.e("StoreProfile", "Error al cargar imagen de cabecera: ${e.message}")
            if (localBgFile.exists()) {
                try {
                    Glide.with(this)
                        .load(localBgFile)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivHeaderCustomBg)
                } catch (_: Exception) {}
            }
        }
    }

    private fun applyHeaderBackgroundUI(
        bgType: String?,
        bgValue: String?,
        overlayAlpha: Double?,
        textTheme: String?
    ) {
        val type = bgType ?: "NONE"
        val value = bgValue.orEmpty()
        val theme = if (type == "NONE") "DARK" else (textTheme ?: if (type == "IMAGE" || type == "GRADIENT") "LIGHT" else "DARK")

        when (type) {
            "COLOR" -> {
                storeProfileBinding.ivHeaderCustomBg.visibility = View.GONE
                storeProfileBinding.ivHeaderCustomBg.setImageDrawable(null)
                storeProfileBinding.viewHeaderBgOverlay.visibility = View.GONE
                try {
                    val color = Color.parseColor(if (value.startsWith("#")) value else "#$value")
                    storeProfileBinding.cardStoreHeaderBox.setCardBackgroundColor(color)
                    storeProfileBinding.cardStoreHeaderBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics)
                } catch (_: Exception) {
                    storeProfileBinding.cardStoreHeaderBox.setCardBackgroundColor(Color.TRANSPARENT)
                }
            }
            "GRADIENT" -> {
                storeProfileBinding.viewHeaderBgOverlay.visibility = View.GONE
                val gradient = createHeaderGradient(value)
                storeProfileBinding.ivHeaderCustomBg.visibility = View.VISIBLE
                storeProfileBinding.ivHeaderCustomBg.setImageDrawable(gradient)
                storeProfileBinding.cardStoreHeaderBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreHeaderBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics)
            }
            "IMAGE" -> {
                storeProfileBinding.ivHeaderCustomBg.visibility = View.VISIBLE
                storeProfileBinding.viewHeaderBgOverlay.visibility = View.VISIBLE
                storeProfileBinding.cardStoreHeaderBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreHeaderBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, resources.displayMetrics)

                val alpha = (overlayAlpha ?: 0.45).toFloat().coerceIn(0.1f, 0.9f)
                storeProfileBinding.viewHeaderBgOverlay.alpha = alpha
                storeProfileBinding.viewHeaderBgOverlay.setBackgroundColor(Color.BLACK)

                loadHeaderBackgroundImage(value)
            }
            else -> {
                storeProfileBinding.ivHeaderCustomBg.visibility = View.GONE
                storeProfileBinding.ivHeaderCustomBg.setImageDrawable(null)
                storeProfileBinding.viewHeaderBgOverlay.visibility = View.GONE
                storeProfileBinding.cardStoreHeaderBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreHeaderBox.cardElevation = 0f
            }
        }

        if (theme == "LIGHT") {
            storeProfileBinding.tvProfileStoreCategory.setTextColor(Color.parseColor("#F3E8FF"))
            if (storeDisplayName.isNotBlank()) {
                storeProfileBinding.tvProfileStoreName.setTextColor(Color.WHITE)
            } else {
                storeProfileBinding.tvProfileStoreName.setTextColor(Color.parseColor("#CBD5E1"))
            }
            storeProfileBinding.tvProfileStoreName.setShadowLayer(6f, 1f, 2f, Color.parseColor("#80000000"))
            storeProfileBinding.tvStoreFollowersPill.setTextColor(Color.parseColor("#F8FAFC"))
            storeProfileBinding.tvStoreFollowersPill.setShadowLayer(4f, 1f, 1f, Color.parseColor("#80000000"))
            storeProfileBinding.tvStoreAverageRatingPill.setTextColor(Color.parseColor("#FDE68A"))
        } else {
            storeProfileBinding.tvProfileStoreCategory.setTextColor(ContextCompat.getColor(this, R.color.purple_600))
            if (storeDisplayName.isNotBlank()) {
                storeProfileBinding.tvProfileStoreName.setTextColor(ContextCompat.getColor(this, R.color.slate_900))
            } else {
                storeProfileBinding.tvProfileStoreName.setTextColor(ContextCompat.getColor(this, R.color.slate_400))
            }
            storeProfileBinding.tvProfileStoreName.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            storeProfileBinding.tvStoreFollowersPill.setTextColor(ContextCompat.getColor(this, R.color.purple_700))
            storeProfileBinding.tvStoreFollowersPill.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
            storeProfileBinding.tvStoreAverageRatingPill.setTextColor(Color.parseColor("#B45309"))
        }
    }

    private fun loadDescBackgroundImage(urlOrPath: String) {
        val raw = urlOrPath.trim()
        val localBgFile = File(filesDir, "desc_bg_live.jpg")

        val rawBase64 = when {
            raw.startsWith("data:image/") && raw.contains(",") -> raw.substringAfter(",")
            raw.length > 500 && !raw.startsWith("http") && !raw.startsWith("/") && !raw.startsWith("content:") && !raw.startsWith("file:") -> raw
            else -> null
        }

        try {
            when {
                rawBase64 != null -> {
                    val bytes = Base64.decode(rawBase64, Base64.DEFAULT)
                    Glide.with(this)
                        .asBitmap()
                        .load(bytes)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                }
                raw.startsWith("http://") || raw.startsWith("https://") -> {
                    Glide.with(this)
                        .load(raw)
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                }
                raw.startsWith("content://") || raw.startsWith("file://") -> {
                    Glide.with(this)
                        .load(Uri.parse(raw))
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                }
                raw.isNotEmpty() && File(raw).exists() -> {
                    Glide.with(this)
                        .load(File(raw))
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                }
                localBgFile.exists() -> {
                    Glide.with(this)
                        .load(localBgFile)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                }
                else -> {
                    storeProfileBinding.ivDescCustomBg.setImageDrawable(null)
                    storeProfileBinding.ivDescCustomBg.visibility = View.GONE
                }
            }
        } catch (e: Exception) {
            Log.e("StoreProfile", "Error al cargar imagen de fondo de descripción: ${e.message}")
            if (localBgFile.exists()) {
                try {
                    Glide.with(this)
                        .load(localBgFile)
                        .diskCacheStrategy(DiskCacheStrategy.NONE)
                        .skipMemoryCache(true)
                        .centerCrop()
                        .into(storeProfileBinding.ivDescCustomBg)
                } catch (_: Exception) {}
            }
        }
    }

    private fun applyLogoImageUI(effectiveLogo: String?) {
        val glide = Glide.with(this@StoreProfileActivity)
        val rubroPrefix = businessType.lowercase(Locale.ROOT)
        val scopedLogo = File(filesDir, "${rubroPrefix}_logo_live.png")
        val legacyLogo = File(filesDir, "logo_live.png")
        val localLogo = when {
            scopedLogo.exists() -> scopedLogo
            businessType == "PRODUCTS" || businessType == "business" || businessType.isBlank() -> legacyLogo
            else -> scopedLogo
        }
        if (!effectiveLogo.isNullOrEmpty()) {
            storeProfileBinding.layoutLogoPlaceholder.visibility = View.GONE
            storeProfileBinding.pbLogoLoading.visibility = View.VISIBLE
            storeProfileBinding.ivProfileStoreLogo.alpha = 0f
            glide.load(effectiveLogo)
                .apply(GlideHelper.getOptions(this@StoreProfileActivity))
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        storeProfileBinding.pbLogoLoading.visibility = View.GONE
                        storeProfileBinding.ivProfileStoreLogo.alpha = 1f
                        if (localLogo.exists() && effectiveLogo != localLogo.absolutePath) {
                            try {
                                Glide.with(this@StoreProfileActivity)
                                    .load(localLogo)
                                    .circleCrop()
                                    .into(storeProfileBinding.ivProfileStoreLogo)
                            } catch (_: Exception) {}
                        }
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        storeProfileBinding.pbLogoLoading.visibility = View.GONE
                        storeProfileBinding.ivProfileStoreLogo.animate().alpha(1f).setDuration(400).start()
                        return false
                    }
                })
                .circleCrop()
                .into(storeProfileBinding.ivProfileStoreLogo)
        } else {
            storeProfileBinding.ivProfileStoreLogo.setImageDrawable(null)
            storeProfileBinding.layoutLogoPlaceholder.visibility = if (isEditingStore) View.VISIBLE else View.GONE
        }
    }

    private fun applyCoverImageUI(effectiveCover: String?) {
        val glide = Glide.with(this@StoreProfileActivity)
        val rubroPrefix = businessType.lowercase(Locale.ROOT)
        val scopedCover = File(filesDir, "${rubroPrefix}_cover_live.png")
        val legacyCover = File(filesDir, "cover_live.png")
        val localCover = when {
            scopedCover.exists() -> scopedCover
            businessType == "PRODUCTS" || businessType == "business" || businessType.isBlank() -> legacyCover
            else -> scopedCover
        }
        if (!effectiveCover.isNullOrEmpty()) {
            storeProfileBinding.layoutCoverPlaceholder.visibility = View.GONE
            storeProfileBinding.pbCoverLoading.visibility = View.VISIBLE
            storeProfileBinding.ivStoreCover.alpha = 0f
            glide.load(effectiveCover)
                .apply(GlideHelper.getOptions(this@StoreProfileActivity))
                .listener(object : RequestListener<Drawable> {
                    override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                        storeProfileBinding.pbCoverLoading.visibility = View.GONE
                        storeProfileBinding.ivStoreCover.alpha = 1f
                        if (localCover.exists() && effectiveCover != localCover.absolutePath) {
                            try {
                                Glide.with(this@StoreProfileActivity)
                                    .load(localCover)
                                    .centerCrop()
                                    .into(storeProfileBinding.ivStoreCover)
                            } catch (_: Exception) {}
                        }
                        return false
                    }
                    override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                        storeProfileBinding.pbCoverLoading.visibility = View.GONE
                        storeProfileBinding.ivStoreCover.animate().alpha(1f).setDuration(400).start()
                        return false
                    }
                })
                .centerCrop()
                .into(storeProfileBinding.ivStoreCover)
        } else {
            storeProfileBinding.ivStoreCover.setImageDrawable(null)
            storeProfileBinding.layoutCoverPlaceholder.visibility = if (isEditingStore) View.VISIBLE else View.GONE
        }
    }

    private fun getFirstNonEmptyPref(prefs: android.content.SharedPreferences, vararg keys: String): String {
        for (k in keys) {
            val v = prefs.getString(k, "") ?: ""
            if (v.isNotBlank()) return v
        }
        return ""
    }

    private fun prePopulateFromLocalCache() {
        if (!isOwner) return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val prefix = if (businessType.isNotEmpty()) businessType else "business"
        val isHotel = prefix == "HOTEL"
        val isLoans = prefix == "LOANS"

        val savedName = if (isHotel) prefs.getString("HOTEL_name", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_name", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_name", "business_name")

        val savedNameStyled = if (isHotel) prefs.getString("HOTEL_name_styled", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_name_styled", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_name_styled", "business_name_styled")

        val savedDesc = if (isHotel) prefs.getString("HOTEL_description", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_description", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_description", "business_description")

        val savedDescStyled = if (isHotel) prefs.getString("HOTEL_description_styled", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_description_styled", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_description_styled", "business_description_styled")

        val savedAddr = if (isHotel) prefs.getString("HOTEL_address", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_address", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_address", "business_address")

        val savedAddrStyled = if (isHotel) prefs.getString("HOTEL_address_styled", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_address_styled", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_address_styled", "business_address_styled")

        val savedPhone = if (isHotel) prefs.getString("HOTEL_phone", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_phone", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_phone", "business_phone")

        val savedOwner = if (isHotel) prefs.getString("HOTEL_owner_name", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_owner_name", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_owner_name", "business_owner_name")

        val savedOwnerStyled = if (isHotel) prefs.getString("HOTEL_owner_name_styled", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_owner_name_styled", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_owner_name_styled", "business_owner_name_styled")

        val savedLogo = if (isHotel) prefs.getString("HOTEL_logo_url", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_logo_url", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_logo_url", "business_logo_url")

        val savedLogoFrame = if (isHotel) prefs.getString("HOTEL_logo_frame", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_logo_frame", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_logo_frame", "business_logo_frame")

        val savedCover = if (isHotel) prefs.getString("HOTEL_cover_url", "") ?: ""
            else if (isLoans) prefs.getString("LOANS_cover_url", "") ?: ""
            else getFirstNonEmptyPref(prefs, "PRODUCTS_cover_url", "business_cover_url")

        val savedOnline = if (isHotel) prefs.getBoolean("HOTEL_is_online", false)
            else if (isLoans) prefs.getBoolean("LOANS_is_online", false)
            else com.gomezmart.app.util.StorePublishPrefs.isOnline(prefs, "PRODUCTS")
        if (savedOnline) {
            isStoreOnline = true
        }

        val isScopedProducts = !isHotel && !isLoans
        val hType = if (isScopedProducts) {
            getFirstNonEmptyPref(prefs, "${prefix}_header_bg_type", "header_bg_type").ifBlank { "NONE" }
        } else {
            prefs.getString("${prefix}_header_bg_type", "NONE") ?: "NONE"
        }
        val hVal = if (isScopedProducts) {
            getFirstNonEmptyPref(prefs, "${prefix}_header_bg_value", "header_bg_value")
        } else {
            prefs.getString("${prefix}_header_bg_value", "") ?: ""
        }
        val dType = if (isScopedProducts) {
            getFirstNonEmptyPref(prefs, "${prefix}_desc_bg_type", "desc_bg_type").ifBlank { "NONE" }
        } else {
            prefs.getString("${prefix}_desc_bg_type", "NONE") ?: "NONE"
        }
        val dVal = if (isScopedProducts) {
            getFirstNonEmptyPref(prefs, "${prefix}_desc_bg_value", "desc_bg_value")
        } else {
            prefs.getString("${prefix}_desc_bg_value", "") ?: ""
        }

        if (savedName.isNotBlank() && storeDisplayName.isBlank()) {
            storeDisplayName = savedName
            storeDisplayNameStyled = savedNameStyled
        }
        if (savedDesc.isNotBlank() && storeDescription.isBlank()) {
            storeDescription = savedDesc
            storeDescriptionStyled = savedDescStyled
        }
        if (savedAddr.isNotBlank() && storeAddress.isBlank()) {
            storeAddress = savedAddr
            storeAddressStyled = savedAddrStyled
        }
        if (savedPhone.isNotBlank() && storePhone.isBlank()) {
            storePhone = savedPhone
        }
        if (savedOwner.isNotBlank() && storeOwnerName.isBlank()) {
            storeOwnerName = savedOwner
            storeOwnerNameStyled = savedOwnerStyled
        }
        if (!savedLogo.isNullOrEmpty() && storeLogoUrl.isNullOrEmpty()) {
            storeLogoUrl = savedLogo
        }
        if (savedLogoFrame.isNotBlank() && storeLogoFrameId.isBlank()) {
            storeLogoFrameId = savedLogoFrame
            updateVerifiedBadgeUI()
        }
        if (!savedCover.isNullOrEmpty() && storeCoverUrl.isNullOrEmpty()) {
            storeCoverUrl = savedCover
        }
        if (hType != "NONE" && headerBgType == "NONE") {
            headerBgType = hType
            headerBgValue = hVal
            applyHeaderBackgroundUI(headerBgType, headerBgValue, 0.45, "DARK")
        }
        if (dType != "NONE" && descBgType == "NONE") {
            descBgType = dType
            descBgValue = dVal
            applyDescBackgroundUI(descBgType, descBgValue, 0.45, "DARK")
        }

        refreshStoreTextAndPlaceholdersUI()

        val rubroLower = prefix.lowercase(Locale.ROOT)
        val scopedLocalLogo = File(filesDir, "${rubroLower}_logo_live.png")
        val legacyLocalLogo = File(filesDir, "logo_live.png")
        val effectiveLogo = when {
            savedLogo.isNotBlank() -> savedLogo
            scopedLocalLogo.exists() -> scopedLocalLogo.absolutePath
            isScopedProducts && legacyLocalLogo.exists() -> legacyLocalLogo.absolutePath
            else -> null
        }
        if (!effectiveLogo.isNullOrEmpty() && (storeLogoUrl.isNullOrEmpty() || storeProfileBinding.ivProfileStoreLogo.drawable == null)) {
            applyLogoImageUI(effectiveLogo)
        }

        val scopedLocalCover = File(filesDir, "${rubroLower}_cover_live.png")
        val legacyLocalCover = File(filesDir, "cover_live.png")
        val effectiveCover = when {
            savedCover.isNotBlank() -> savedCover
            scopedLocalCover.exists() -> scopedLocalCover.absolutePath
            isScopedProducts && legacyLocalCover.exists() -> legacyLocalCover.absolutePath
            else -> null
        }
        if (!effectiveCover.isNullOrEmpty() && (storeCoverUrl.isNullOrEmpty() || storeProfileBinding.ivStoreCover.drawable == null)) {
            applyCoverImageUI(effectiveCover)
        }

        if (isScopedProducts) {
            val cachedSectionsJson = prefs.getString("cached_store_extra_sections", "") ?: ""
            if (cachedSectionsJson.isNotBlank() && extraSections.isEmpty()) {
                val sectionsList = deserializeSectionsFromJson(cachedSectionsJson)
                if (sectionsList.isNotEmpty()) {
                    renderExtraSections(sectionsList)
                }
            }

            val cachedPaymentsJson = prefs.getString("cached_store_payment_methods", "") ?: ""
            if (cachedPaymentsJson.isNotBlank() && paymentMethods.isEmpty()) {
                val methods = deserializePaymentMethods(cachedPaymentsJson)
                if (methods.isNotEmpty()) {
                    paymentMethods.clear()
                    paymentMethods.addAll(methods)
                    renderPublicPaymentMethods()
                }
            }
        }
    }

    private fun applyDescBackgroundUI(
        bgType: String?,
        bgValue: String?,
        overlayAlpha: Double?,
        textTheme: String?
    ) {
        val type = bgType ?: "NONE"
        val value = bgValue.orEmpty()
        val theme = if (type == "NONE") "DARK" else (textTheme ?: if (type == "IMAGE" || type == "GRADIENT") "LIGHT" else "DARK")

        val padDp = if (type == "NONE") 0 else 14
        val padPx = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, padDp.toFloat(), resources.displayMetrics).toInt()
        storeProfileBinding.layoutStoreDescBoxContent.setPadding(padPx, padPx, padPx, padPx)

        when (type) {
            "COLOR" -> {
                storeProfileBinding.ivDescCustomBg.visibility = View.GONE
                storeProfileBinding.ivDescCustomBg.setImageDrawable(null)
                storeProfileBinding.viewDescBgOverlay.visibility = View.GONE
                try {
                    val color = Color.parseColor(if (value.startsWith("#")) value else "#$value")
                    storeProfileBinding.cardStoreDescBox.setCardBackgroundColor(color)
                    storeProfileBinding.cardStoreDescBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics)
                } catch (_: Exception) {
                    storeProfileBinding.cardStoreDescBox.setCardBackgroundColor(Color.TRANSPARENT)
                }
            }
            "GRADIENT" -> {
                storeProfileBinding.viewDescBgOverlay.visibility = View.GONE
                val gradient = createHeaderGradient(value)
                storeProfileBinding.ivDescCustomBg.visibility = View.VISIBLE
                storeProfileBinding.ivDescCustomBg.setImageDrawable(gradient)
                storeProfileBinding.cardStoreDescBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreDescBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 2f, resources.displayMetrics)
            }
            "IMAGE" -> {
                storeProfileBinding.ivDescCustomBg.visibility = View.VISIBLE
                storeProfileBinding.viewDescBgOverlay.visibility = View.VISIBLE
                storeProfileBinding.cardStoreDescBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreDescBox.cardElevation = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 3f, resources.displayMetrics)

                val alpha = (overlayAlpha ?: 0.45).toFloat().coerceIn(0.1f, 0.9f)
                storeProfileBinding.viewDescBgOverlay.alpha = alpha
                storeProfileBinding.viewDescBgOverlay.setBackgroundColor(Color.BLACK)

                loadDescBackgroundImage(value)
            }
            else -> {
                storeProfileBinding.ivDescCustomBg.visibility = View.GONE
                storeProfileBinding.ivDescCustomBg.setImageDrawable(null)
                storeProfileBinding.viewDescBgOverlay.visibility = View.GONE
                storeProfileBinding.cardStoreDescBox.setCardBackgroundColor(Color.TRANSPARENT)
                storeProfileBinding.cardStoreDescBox.cardElevation = 0f
            }
        }

        if (theme == "LIGHT") {
            if (storeDescription.isNotBlank()) {
                storeProfileBinding.tvProfileStoreDesc.setTextColor(Color.WHITE)
            } else {
                storeProfileBinding.tvProfileStoreDesc.setTextColor(Color.parseColor("#CBD5E1"))
            }
            storeProfileBinding.tvProfileStoreDesc.setShadowLayer(4f, 1f, 1.5f, Color.parseColor("#80000000"))
        } else {
            if (storeDescription.isNotBlank()) {
                storeProfileBinding.tvProfileStoreDesc.setTextColor(ContextCompat.getColor(this, R.color.slate_700))
            } else {
                storeProfileBinding.tvProfileStoreDesc.setTextColor(ContextCompat.getColor(this, R.color.slate_400))
            }
            storeProfileBinding.tvProfileStoreDesc.setShadowLayer(0f, 0f, 0f, Color.TRANSPARENT)
        }
        applyStoreDescriptionCollapseState()
    }

    private fun createHeaderGradient(gradientId: String): Drawable {
        val radius = TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, 20f, resources.displayMetrics)
        return StoreBackgroundStudioDialog.createHeaderGradient(gradientId, radius)
    }

    private fun showCustomHeaderBackgroundDialog() {
        showLiveBackgroundStudio(target = "HEADER", startCategory = "AUTO")
    }

    private fun showCustomDescBackgroundDialog() {
        showLiveBackgroundStudio(target = "DESC", startCategory = "AUTO")
    }

    private fun showLiveBackgroundStudio(target: String = "HEADER", startCategory: String = "AUTO") {
        if (isFinishing || isDestroyed || !isOwner) return

        val isDesc = target == "DESC"
        val targetCard = if (isDesc) storeProfileBinding.cardStoreDescBox else storeProfileBinding.cardStoreHeaderBox
        val initialType = if (isDesc) descBgType else headerBgType
        val initialValue = if (isDesc) descBgValue else headerBgValue
        val initialOverlay = if (isDesc) descBgOverlay else headerBgOverlay
        val initialTheme = if (isDesc) descTextTheme else headerTextTheme

        StoreBackgroundStudioDialog.show(
            activity = this,
            target = target,
            startCategory = startCategory,
            initialType = initialType,
            initialValue = initialValue,
            initialOverlay = initialOverlay,
            initialTheme = initialTheme,
            targetCard = targetCard,
            scrollView = storeProfileBinding.nsvStoreProfile,
            filesDir = filesDir,
            onApplyLive = { type, value, overlay, theme ->
                if (isDesc) applyDescBackgroundUI(type, value, overlay, theme)
                else applyHeaderBackgroundUI(type, value, overlay, theme)
            },
            onSave = { selectedType, selectedValue, selectedOverlay, selectedTheme ->
                if (isDesc) {
                    descBgType = selectedType
                    descBgValue = selectedValue
                    descBgOverlay = selectedOverlay
                    descTextTheme = selectedTheme
                    saveStoreFields(
                        mapOf(
                            "desc_bg_type" to descBgType,
                            "desc_bg_value" to descBgValue,
                            "desc_bg_overlay" to descBgOverlay,
                            "desc_text_theme" to descTextTheme
                        )
                    )
                    Toast.makeText(this, tr(R.string.c_fondo_de_descripcion_guardado), Toast.LENGTH_SHORT).show()
                } else {
                    headerBgType = selectedType
                    headerBgValue = selectedValue
                    headerBgOverlay = selectedOverlay
                    headerTextTheme = selectedTheme
                    saveStoreFields(
                        mapOf(
                            "header_bg_type" to headerBgType,
                            "header_bg_value" to headerBgValue,
                            "header_bg_overlay" to headerBgOverlay,
                            "header_text_theme" to headerTextTheme
                        )
                    )
                    Toast.makeText(this, tr(R.string.c_fondo_de_cabecera_guardado), Toast.LENGTH_SHORT).show()
                }
            },
            onRequestImagePicker = { pickerType ->
                showImagePickerOptions(pickerType)
            },
            onRequestHexColor = { currentHex, onApplied ->
                showCustomHexColorInputDialog(target, currentHex, onApplied)
            },
            onDismissReset = {
                if (isDesc) {
                    descBgType = initialType
                    descBgValue = initialValue
                    descBgOverlay = initialOverlay
                    descTextTheme = initialTheme
                    applyDescBackgroundUI(initialType, initialValue, initialOverlay, initialTheme)
                } else {
                    headerBgType = initialType
                    headerBgValue = initialValue
                    headerBgOverlay = initialOverlay
                    headerTextTheme = initialTheme
                    applyHeaderBackgroundUI(initialType, initialValue, initialOverlay, initialTheme)
                }
            }
        )
    }

    private fun showCustomHexColorInputDialog(
        target: String = "HEADER",
        initialHex: String = "#",
        onApplied: ((String, String) -> Unit)? = null
    ) {
        val et = EditText(this).apply {
            hint = tr(R.string.c_ejemplo_3b82f6_o_111827)
            setText(if (initialHex.startsWith("#")) initialHex else "#")
            setSelection(text.length)
        }
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_color_personalizado_hex))
            .setView(et)
            .setPositiveButton(tr(R.string.c_aplicar)) { _, _ ->
                val hex = et.text.toString().trim()
                try {
                    val parsed = Color.parseColor(if (hex.startsWith("#")) hex else "#$hex")
                    val darkness = 1.0 - (0.299 * Color.red(parsed) + 0.587 * Color.green(parsed) + 0.114 * Color.blue(parsed)) / 255.0
                    val theme = if (darkness > 0.45) "LIGHT" else "DARK"
                    if (onApplied != null) {
                        onApplied(hex, theme)
                    } else {
                        if (target == "DESC") {
                            descBgType = "COLOR"
                            descBgValue = hex
                            descTextTheme = theme
                            applyDescBackgroundUI("COLOR", hex, descBgOverlay, theme)
                            saveStoreFields(
                                mapOf(
                                    "desc_bg_type" to "COLOR",
                                    "desc_bg_value" to hex,
                                    "desc_text_theme" to theme
                                )
                            )
                        } else {
                            headerBgType = "COLOR"
                            headerBgValue = hex
                            headerTextTheme = theme
                            applyHeaderBackgroundUI("COLOR", hex, headerBgOverlay, theme)
                            saveStoreFields(
                                mapOf(
                                    "header_bg_type" to "COLOR",
                                    "header_bg_value" to hex,
                                    "header_text_theme" to theme
                                )
                            )
                        }
                        Toast.makeText(this, tr(R.string.c_fondo_aplicado), Toast.LENGTH_SHORT).show()
                    }
                } catch (_: Exception) {
                    Toast.makeText(this, tr(R.string.c_codigo_de_color_no_valido), Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun showImagePickerOptions(type: String) {
        val dialog = BottomSheetDialog(this)
        val b = BottomSheetImageSourcePickerBinding.inflate(layoutInflater)
        dialog.setContentView(b.root)

        val baseBottomPadding = b.layoutImageSourceRoot.paddingBottom
        ViewCompat.setOnApplyWindowInsetsListener(b.layoutImageSourceRoot) { v, insets ->
            val navBottom = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            v.setPadding(v.paddingLeft, v.paddingTop, v.paddingRight, baseBottomPadding + navBottom)
            insets
        }

        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
            sheet?.let {
                val behavior = BottomSheetBehavior.from(it)
                behavior.state = BottomSheetBehavior.STATE_EXPANDED
                behavior.skipCollapsed = true
            }
        }

        b.tvImageSourceTitle.text = when (type) {
            "LOGO" -> "Subir logo del negocio"
            "COVER" -> "Subir imagen de portada"
            "HEADER_BG" -> "Fondo de cabecera"
            "DESC_BG" -> "Fondo de descripción"
            else -> "Agregar fotos a la sección"
        }

        if (type == "SECTION") {
            b.tvPickGallerySub.text = tr(R.string.c_seleccion_multiple)
        }

        b.btnCloseImageSource.setOnClickListener { dialog.dismiss() }
        b.cardPickFromGallery.setOnClickListener {
            dialog.dismiss()
            openGallery(type)
        }
        b.cardPickFromCamera.setOnClickListener {
            dialog.dismiss()
            openCamera(type)
        }

        dialog.show()
    }

    private fun openGallery(type: String) {
        when (type) {
            "LOGO" -> pickLogoLauncher.launch("image/*")
            "COVER" -> pickCoverLauncher.launch("image/*")
            "SECTION" -> pickSectionImagesLauncher.launch("image/*")
            "HEADER_BG" -> pickHeaderBgLauncher.launch("image/*")
            "DESC_BG" -> pickDescBgLauncher.launch("image/*")
        }
    }

    private fun openCamera(type: String) {
        currentCropType = type
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            cameraPermissionLauncher.launch(Manifest.permission.CAMERA)
            return
        }
        try {
            val captureDir = File(filesDir, "camera_captures").apply { mkdirs() }
            val photoFile = File(captureDir, "camera_capture_${System.currentTimeMillis()}.jpg")
            cameraImageUri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile)
            takePhotoLauncher.launch(cameraImageUri!!)
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_error_al_abrir_camara, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun saveImageLocally(uri: Uri, fileName: String): String? {
        return try {
            val inputStream = contentResolver.openInputStream(uri)
            val file = File(filesDir, fileName)
            val outputStream = FileOutputStream(file)
            inputStream?.copyTo(outputStream)
            inputStream?.close()
            outputStream.close()
            file.absolutePath
        } catch (e: Exception) { null }
    }

    private fun uploadInlineImage(uri: Uri, type: String) {
        val docId = activeSettingsDocId.takeIf { it != "business" } ?: businessType
        if (type == "LOGO") {
            storeProfileBinding.pbLogoLoading.visibility = View.VISIBLE
            storeProfileBinding.layoutLogoPlaceholder.visibility = View.GONE
            Glide.with(this).load(uri).circleCrop().into(storeProfileBinding.ivProfileStoreLogo)
        } else if (type == "COVER") {
            storeProfileBinding.pbCoverLoading.visibility = View.VISIBLE
            storeProfileBinding.layoutCoverPlaceholder.visibility = View.GONE
            Glide.with(this).load(uri).centerCrop().into(storeProfileBinding.ivStoreCover)
        } else if (type == "HEADER_BG") {
            Toast.makeText(this, tr(R.string.c_aplicando_foto_de_fondo), Toast.LENGTH_SHORT).show()
            headerBgType = "IMAGE"
            headerBgOverlay = 0.45
            headerTextTheme = "LIGHT"
            storeProfileBinding.ivHeaderCustomBg.visibility = View.VISIBLE
            storeProfileBinding.viewHeaderBgOverlay.visibility = View.VISIBLE
            storeProfileBinding.viewHeaderBgOverlay.alpha = 0.45f
            storeProfileBinding.viewHeaderBgOverlay.setBackgroundColor(Color.BLACK)
            loadHeaderBackgroundImage(uri.toString())
            applyHeaderBackgroundUI("IMAGE", uri.toString(), 0.45, "LIGHT")
        } else if (type == "DESC_BG") {
            Toast.makeText(this, tr(R.string.c_aplicando_foto_de_fondo), Toast.LENGTH_SHORT).show()
            descBgType = "IMAGE"
            descBgOverlay = 0.45
            descTextTheme = "LIGHT"
            storeProfileBinding.ivDescCustomBg.visibility = View.VISIBLE
            storeProfileBinding.viewDescBgOverlay.visibility = View.VISIBLE
            storeProfileBinding.viewDescBgOverlay.alpha = 0.45f
            storeProfileBinding.viewDescBgOverlay.setBackgroundColor(Color.BLACK)
            loadDescBackgroundImage(uri.toString())
            applyDescBackgroundUI("IMAGE", uri.toString(), 0.45, "LIGHT")
        }

        lifecycleScope.launch(Dispatchers.IO) {
            val bucket = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET
            val remotePath = when (type) {
                "LOGO" -> "logos/$storeId/$docId.png"
                "COVER" -> "covers/$storeId/$docId.png"
                "HEADER_BG" -> "header_bg/$storeId/${docId}_${System.currentTimeMillis()}.jpg"
                "DESC_BG" -> "desc_bg/$storeId/${docId}_${System.currentTimeMillis()}.jpg"
                else -> "misc/$storeId/${System.currentTimeMillis()}.png"
            }
            val prefix = businessType.lowercase(Locale.ROOT)
            val localFileName = when (type) {
                "LOGO" -> "${prefix}_logo_live.png"
                "COVER" -> "${prefix}_cover_live.png"
                "HEADER_BG" -> "${prefix}_header_bg_live.jpg"
                "DESC_BG" -> "${prefix}_desc_bg_live.jpg"
                else -> "${prefix}_misc_live.png"
            }
            val localPath = saveImageLocally(uri, localFileName)
            val uploadedUrl = localPath?.let { SupabaseManager.uploadImage(bucket, remotePath, File(it)) }
            withContext(Dispatchers.Main) {
                storeProfileBinding.pbLogoLoading.visibility = View.GONE
                storeProfileBinding.pbCoverLoading.visibility = View.GONE
                if (!uploadedUrl.isNullOrEmpty()) {
                    if (type == "HEADER_BG") {
                        headerBgType = "IMAGE"
                        headerBgValue = uploadedUrl
                        headerBgOverlay = 0.45
                        headerTextTheme = "LIGHT"
                        applyHeaderBackgroundUI("IMAGE", uploadedUrl, 0.45, "LIGHT")
                        saveStoreFields(
                            mapOf(
                                "header_bg_type" to "IMAGE",
                                "header_bg_value" to uploadedUrl,
                                "header_bg_overlay" to 0.45,
                                "header_text_theme" to "LIGHT"
                            )
                        )
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_fondo_de_cabecera_guardado), Toast.LENGTH_SHORT).show()
                    } else if (type == "DESC_BG") {
                        descBgType = "IMAGE"
                        descBgValue = uploadedUrl
                        descBgOverlay = 0.45
                        descTextTheme = "LIGHT"
                        applyDescBackgroundUI("IMAGE", uploadedUrl, 0.45, "LIGHT")
                        saveStoreFields(
                            mapOf(
                                "desc_bg_type" to "IMAGE",
                                "desc_bg_value" to uploadedUrl,
                                "desc_bg_overlay" to 0.45,
                                "desc_text_theme" to "LIGHT"
                            )
                        )
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_fondo_de_descripcion_guardado), Toast.LENGTH_SHORT).show()
                    } else {
                        val field = if (type == "LOGO") "business_logo_url" else "business_cover_url"
                        if (type == "LOGO") {
                            storeLogoUrl = uploadedUrl
                        } else {
                            storeCoverUrl = uploadedUrl
                        }
                        saveStoreFields(mapOf(field to uploadedUrl)) {
                            refreshLoanBlocksUI()
                            refreshProductBlocksUI()
                        }
                    }
                } else {
                    if (type == "HEADER_BG") {
                        val localBg = File(filesDir, "header_bg_live.jpg")
                        if (localBg.exists()) {
                            headerBgType = "IMAGE"
                            headerBgValue = localBg.absolutePath
                            applyHeaderBackgroundUI("IMAGE", localBg.absolutePath, 0.45, "LIGHT")
                            Toast.makeText(this@StoreProfileActivity, tr(R.string.c_fondo_de_cabecera_aplicado_localmente), Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@StoreProfileActivity, tr(R.string.c_no_se_pudo_subir_la_imagen), Toast.LENGTH_SHORT).show()
                        }
                    } else if (type == "DESC_BG") {
                        val localBg = File(filesDir, "desc_bg_live.jpg")
                        if (localBg.exists()) {
                            descBgType = "IMAGE"
                            descBgValue = localBg.absolutePath
                            applyDescBackgroundUI("IMAGE", localBg.absolutePath, 0.45, "LIGHT")
                            Toast.makeText(this@StoreProfileActivity, tr(R.string.c_fondo_de_descripcion_aplicado_localmente), Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(this@StoreProfileActivity, tr(R.string.c_no_se_pudo_subir_la_imagen), Toast.LENGTH_SHORT).show()
                        }
                    } else {
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_no_se_pudo_subir_la_imagen), Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
    }

    private var currentReplacingImageIndex: Int = -1

    private fun editSectionImage(url: String, sectionId: String, imageIndex: Int) {
        if (url.isBlank()) return
        currentTargetSectionId = sectionId
        currentReplacingImageIndex = imageIndex
        currentCropType = "SECTION_REPLACE"

        Toast.makeText(this, tr(R.string.c_preparando_foto_para_recortar), Toast.LENGTH_SHORT).show()

        lifecycleScope.launch(Dispatchers.IO) {
            try {
                val cropTempDir = File(filesDir, "crop_temp").apply { mkdirs() }
                val tempFile = File(cropTempDir, "temp_crop_sec_${System.currentTimeMillis()}.png")
                if (url.startsWith("http://") || url.startsWith("https://")) {
                    val downloadedFile = Glide.with(this@StoreProfileActivity)
                        .downloadOnly()
                        .load(url)
                        .submit()
                        .get()
                    downloadedFile.copyTo(tempFile, overwrite = true)
                } else {
                    val sourceFile = if (url.startsWith("file://")) File(Uri.parse(url).path!!) else File(url)
                    if (sourceFile.exists()) {
                        sourceFile.copyTo(tempFile, overwrite = true)
                    } else {
                        val inputStream = contentResolver.openInputStream(Uri.parse(url))
                        val outputStream = FileOutputStream(tempFile)
                        inputStream?.use { input -> outputStream.use { output -> input.copyTo(output) } }
                    }
                }

                val localUri = FileProvider.getUriForFile(
                    this@StoreProfileActivity,
                    "$packageName.provider",
                    tempFile
                )
                withContext(Dispatchers.Main) {
                    startCrop(localUri, "SECTION_REPLACE")
                }
            } catch (e: Exception) {
                Log.e("StoreProfileActivity", "Error al preparar imagen para recortar: ${e.message}", e)
                withContext(Dispatchers.Main) {
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_error_al_abrir_la_foto_para), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun replaceSectionImage(uri: Uri) {
        val secId = currentTargetSectionId ?: return
        val imgIdx = currentReplacingImageIndex
        val idx = extraSections.indexOfFirst { it.id == secId }
        if (idx == -1 || imgIdx < 0) return

        Toast.makeText(this, tr(R.string.c_guardando_imagen_recortada), Toast.LENGTH_SHORT).show()

        lifecycleScope.launch(Dispatchers.IO) {
            val bucket = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET
            val localPath = saveImageLocally(uri, "sec_${UUID.randomUUID()}.png")
            val uploadedUrl = localPath?.let {
                SupabaseManager.uploadImage(bucket, "sections/$storeId/${UUID.randomUUID()}.png", File(it))
            }
            withContext(Dispatchers.Main) {
                if (!uploadedUrl.isNullOrEmpty()) {
                    val sec = extraSections[idx]
                    val urls = sec.imageUrls.toMutableList()
                    if (imgIdx < urls.size) {
                        urls[imgIdx] = uploadedUrl
                        extraSections[idx] = sec.copy(imageUrls = urls)
                        val updatedRaw = extraSections.map { s ->
                            mapOf(
                                "id" to s.id,
                                "title" to s.title,
                                "description" to s.description,
                                "titleStyled" to s.titleStyled,
                                "descriptionStyled" to s.descriptionStyled,
                                "imageUrls" to s.imageUrls,
                                "aspectRatio" to s.aspectRatio
                            )
                        }
                        lastRawExtraSections = updatedRaw
                        persistExtraSections()
                        renderExtraSections(lastRawExtraSections)
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_foto_actualizada), Toast.LENGTH_SHORT).show()
                    }
                } else {
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_no_se_pudo_guardar_la_foto_2), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun uploadMultipleSectionImages(uris: List<Uri>) {
        if (uris.isEmpty()) return
        if (!BillingManager.hasCloudSpaceAvailable(this)) {
            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_espacio_en_la_nube_lleno_15))
                .setMessage(tr(R.string.c_has_alcanzado_el_limite_de_15))
                .setPositiveButton(tr(R.string.c_ver_planes_3)) { _, _ ->
                    showSubscriptionBottomSheet()
                }
                .setNegativeButton(tr(R.string.c_ahora_no), null)
                .show()
            return
        }
        val secId = currentTargetSectionId ?: return
        val index = extraSections.indexOfFirst { it.id == secId }
        if (index == -1) return
        val total = uris.size

        val density = resources.displayMetrics.density
        val dialogCard = com.google.android.material.card.MaterialCardView(this).apply {
            radius = (24 * density)
            cardElevation = (8 * density)
            setCardBackgroundColor(Color.WHITE)
        }

        val dialogView = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            val pad = (24 * density).toInt()
            setPadding(pad, pad, pad, pad)
            gravity = Gravity.CENTER_HORIZONTAL
        }

        val tvStatusTitle = TextView(this).apply {
            text = tr(R.string.c_subiendo_fotografias)
            textSize = 17f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_900))
            gravity = Gravity.CENTER
        }

        val tvCounter = TextView(this).apply {
            text = tr(R.string.c_agregando_foto_1_de, total)
            textSize = 14f
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.purple_700))
            setTypeface(null, Typeface.BOLD)
            gravity = Gravity.CENTER
            setPadding(0, (12 * density).toInt(), 0, (16 * density).toInt())
        }

        val progressBar = com.google.android.material.progressindicator.LinearProgressIndicator(this).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            isIndeterminate = false
            max = 100
            progress = 0
            trackCornerRadius = (8 * density).toInt()
            trackThickness = (10 * density).toInt()
            setIndicatorColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.purple_600))
            trackColor = ContextCompat.getColor(this@StoreProfileActivity, R.color.purple_50)
        }

        val tvPercent = TextView(this).apply {
            text = "0%"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_600))
            gravity = Gravity.CENTER
            setPadding(0, (10 * density).toInt(), 0, 0)
        }

        dialogView.addView(tvStatusTitle)
        dialogView.addView(tvCounter)
        dialogView.addView(progressBar)
        dialogView.addView(tvPercent)
        dialogCard.addView(dialogView)

        val progressDialog = AlertDialog.Builder(this)
            .setView(dialogCard)
            .setCancelable(false)
            .create()

        progressDialog.window?.setBackgroundDrawableResource(android.R.color.transparent)
        progressDialog.show()

        lifecycleScope.launch(Dispatchers.IO) {
            val uploadedUrls = mutableListOf<String>()
            val bucket = com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET

            uris.forEachIndexed { i, uri ->
                val currentNum = i + 1
                val startPercent = ((i * 100) / total).coerceIn(0, 100)

                withContext(Dispatchers.Main) {
                    tvCounter.text = tr(R.string.c_agregando_foto_de, currentNum, total)
                    progressBar.setProgress(startPercent, true)
                    tvPercent.text = "$startPercent%"
                }

                val localPath = saveImageLocally(uri, "sec_${UUID.randomUUID()}.png")
                val uploadedUrl = localPath?.let {
                    SupabaseManager.uploadImage(bucket, "sections/$storeId/${UUID.randomUUID()}.png", File(it))
                }
                if (!uploadedUrl.isNullOrEmpty()) {
                    uploadedUrls.add(uploadedUrl)
                }

                val endPercent = ((currentNum * 100) / total).coerceIn(0, 100)
                withContext(Dispatchers.Main) {
                    progressBar.setProgress(endPercent, true)
                    tvPercent.text = "$endPercent%"
                }
            }

            withContext(Dispatchers.Main) {
                kotlinx.coroutines.delay(300)
                try { progressDialog.dismiss() } catch (_: Exception) {}

                if (uploadedUrls.isNotEmpty()) {
                    val idx = extraSections.indexOfFirst { it.id == secId }
                    if (idx != -1) {
                        val sec = extraSections[idx]
                        extraSections[idx] = sec.copy(imageUrls = sec.imageUrls + uploadedUrls)
                        val updatedRaw = extraSections.map { s ->
                            mapOf(
                                "id" to s.id,
                                "title" to s.title,
                                "description" to s.description,
                                "titleStyled" to s.titleStyled,
                                "descriptionStyled" to s.descriptionStyled,
                                "imageUrls" to s.imageUrls,
                                "aspectRatio" to s.aspectRatio
                            )
                        }
                        lastRawExtraSections = updatedRaw
                        persistExtraSections()
                        renderExtraSections(lastRawExtraSections)
                    }
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_foto_s_agregadas_a_la_seccion, uploadedUrls.size), Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_no_se_pudieron_subir_las_fotos), Toast.LENGTH_SHORT).show()
                }
            }
        }
    }

    private fun serializeSectionsToJson(sections: List<StoreSection>): String {
        val arr = org.json.JSONArray()
        for (s in sections) {
            val obj = org.json.JSONObject()
            obj.put("id", s.id)
            obj.put("title", s.title)
            obj.put("titleStyled", s.titleStyled)
            obj.put("description", s.description)
            obj.put("descriptionStyled", s.descriptionStyled)
            obj.put("aspectRatio", s.aspectRatio)
            val urlArr = org.json.JSONArray()
            s.imageUrls.forEach { urlArr.put(it) }
            obj.put("imageUrls", urlArr)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun deserializeSectionsFromJson(jsonStr: String): List<Map<String, Any>> {
        if (jsonStr.isBlank()) return emptyList()
        return try {
            val arr = org.json.JSONArray(jsonStr)
            val list = mutableListOf<Map<String, Any>>()
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                val urls = mutableListOf<String>()
                val urlArr = obj.optJSONArray("imageUrls")
                if (urlArr != null) {
                    for (j in 0 until urlArr.length()) {
                        urls.add(urlArr.getString(j))
                    }
                }
                list.add(
                    mapOf(
                        "id" to obj.optString("id", UUID.randomUUID().toString()),
                        "title" to obj.optString("title", ""),
                        "titleStyled" to obj.optString("titleStyled", ""),
                        "description" to obj.optString("description", ""),
                        "descriptionStyled" to obj.optString("descriptionStyled", ""),
                        "aspectRatio" to obj.optString("aspectRatio", "16:9"),
                        "imageUrls" to urls
                    )
                )
            }
            list
        } catch (_: Exception) {
            emptyList()
        }
    }

    private fun persistExtraSections() {
        val rawList = extraSections.map { s ->
            mapOf(
                "id" to s.id,
                "title" to s.title,
                "description" to s.description,
                "titleStyled" to s.titleStyled,
                "descriptionStyled" to s.descriptionStyled,
                "imageUrls" to s.imageUrls,
                "aspectRatio" to s.aspectRatio
            )
        }
        try {
            val json = serializeSectionsToJson(extraSections)
            getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                .putString("cached_store_extra_sections", json)
                .apply()
        } catch (_: Exception) {}
        saveStoreFields(mapOf("extraSections" to rawList))
    }

    private fun serializePaymentMethods(methods: List<PaymentMethod>): String {
        val arr = org.json.JSONArray()
        for (m in methods) {
            val obj = org.json.JSONObject()
            obj.put("type", m.type)
            obj.put("title", m.title)
            obj.put("accountInfo", m.accountInfo)
            arr.put(obj)
        }
        return arr.toString()
    }

    private fun deserializePaymentMethods(jsonStr: String): List<PaymentMethod> {
        if (jsonStr.isBlank()) return emptyList()
        val list = mutableListOf<PaymentMethod>()
        try {
            val arr = org.json.JSONArray(jsonStr)
            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                list.add(
                    PaymentMethod(
                        type = obj.optString("type", "BANK"),
                        title = obj.optString("title", ""),
                        accountInfo = obj.optString("accountInfo", "")
                    )
                )
            }
        } catch (_: Exception) {}
        return list
    }

    private fun savePaymentMethodsToCache(methods: List<PaymentMethod>) {
        try {
            val json = serializePaymentMethods(methods)
            getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                .putString("cached_store_payment_methods", json)
                .apply()
        } catch (_: Exception) {}
    }

    private fun showAddOrEditSectionDialog(existing: StoreSection?) {
        val scrollView = android.widget.ScrollView(this).apply {
            isFillViewport = true
        }
        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(52, 24, 52, 12)
        }
        val etTitle = EditText(this).apply {
            hint = tr(R.string.c_titulo_de_la_seccion_ej_nuestras)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            maxLines = 1
            setText(existing?.title.orEmpty(), TextView.BufferType.SPANNABLE)
        }
        val etDesc = EditText(this).apply {
            hint = tr(R.string.c_descripcion_o_detalles_de_esta_seccion)
            inputType = android.text.InputType.TYPE_CLASS_TEXT or
                    android.text.InputType.TYPE_TEXT_FLAG_MULTI_LINE or
                    android.text.InputType.TYPE_TEXT_FLAG_CAP_SENTENCES or
                    android.text.InputType.TYPE_TEXT_FLAG_AUTO_CORRECT
            setText(existing?.description.orEmpty(), TextView.BufferType.SPANNABLE)
            minLines = 2
            maxLines = 4
            gravity = Gravity.TOP or Gravity.START
        }
        com.gomezmart.app.util.SpanishInputHelper.configureEditText(etTitle)
        com.gomezmart.app.util.SpanishInputHelper.configureEditText(etDesc)
        container.addView(etTitle)
        container.addView(etDesc)

        val titleColorPanel = com.gomezmart.app.util.RichTextColorHelper.createWordColorEditorPanel(
            context = this,
            editText = etTitle,
            initialStyledHtml = existing?.titleStyled
        )
        val descColorPanel = com.gomezmart.app.util.RichTextColorHelper.createWordColorEditorPanel(
            context = this,
            editText = etDesc,
            initialStyledHtml = existing?.descriptionStyled
        ).apply { visibility = View.GONE }

        etTitle.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                titleColorPanel.visibility = View.VISIBLE
                descColorPanel.visibility = View.GONE
            }
        }
        etDesc.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                titleColorPanel.visibility = View.GONE
                descColorPanel.visibility = View.VISIBLE
            }
        }

        container.addView(titleColorPanel)
        container.addView(descColorPanel)
        scrollView.addView(container)

        val builder = AlertDialog.Builder(this)
            .setTitle(if (existing == null) "Nueva Sección" else "Editar Sección")
            .setView(scrollView)
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                val title = com.gomezmart.app.util.RichTextColorHelper.extractPlainText(etTitle.text)
                val desc = com.gomezmart.app.util.RichTextColorHelper.extractPlainText(etDesc.text)
                val titleStyled = etTitle.text?.let { com.gomezmart.app.util.RichTextColorHelper.toStyledHtml(it) }.orEmpty()
                val descStyled = etDesc.text?.let { com.gomezmart.app.util.RichTextColorHelper.toStyledHtml(it) }.orEmpty()
                if (title.isEmpty() && desc.isEmpty()) return@setPositiveButton
                if (existing == null) {
                    extraSections.add(
                        StoreSection(
                            id = UUID.randomUUID().toString(),
                            title = title,
                            description = desc,
                            titleStyled = titleStyled,
                            descriptionStyled = descStyled
                        )
                    )
                } else {
                    val idx = extraSections.indexOfFirst { it.id == existing.id }
                    if (idx != -1) {
                        extraSections[idx] = extraSections[idx].copy(
                            title = title,
                            description = desc,
                            titleStyled = titleStyled,
                            descriptionStyled = descStyled
                        )
                    }
                }
                persistExtraSections()
            }

        if (existing != null) {
            builder.setNeutralButton(tr(R.string.c_eliminar_3)) { _, _ ->
                extraSections.removeAll { it.id == existing.id }
                persistExtraSections()
            }
        }
        val dialog = builder.create()
        com.gomezmart.app.util.SpanishInputHelper.attachToDialog(dialog)
        dialog.show()
    }

    private fun showManagePaymentMethodsDialog() {
        val currentTitles = paymentMethods.map { it.title }
        val checkedItems = BooleanArray(availablePaymentOptions.size) { i ->
            currentTitles.contains(availablePaymentOptions[i])
        }

        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_metodos_de_pago_que_aceptas))
            .setMultiChoiceItems(
                availablePaymentOptions.toTypedArray(),
                checkedItems
            ) { _, which, isChecked ->
                checkedItems[which] = isChecked
            }
            .setPositiveButton(tr(R.string.c_guardar)) { _, _ ->
                paymentMethods.clear()
                availablePaymentOptions.forEachIndexed { index, optionTitle ->
                    if (checkedItems[index]) {
                        paymentMethods.add(PaymentMethod(type = "METHOD", title = optionTitle, accountInfo = ""))
                    }
                }
                savePaymentMethodsToCache(paymentMethods)
                saveStoreFields(mapOf("paymentMethods" to paymentMethods))
                renderPublicPaymentMethods()
                Toast.makeText(this, tr(R.string.c_metodos_de_pago_actualizados), Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun saveStoreFields(fields: Map<String, Any>, onComplete: (() -> Unit)? = null) {
        if (storeId.isEmpty()) return
        val docId = (activeSettingsDocId.takeIf { it != "business" } ?: businessType).ifEmpty { "PRODUCTS" }
        val payload = fields.toMutableMap()
        payload["business_type"] = docId
        if (!payload.containsKey("business_category")) {
            payload["business_category"] = when (docId) {
                "HOTEL" -> "HOSPEDAJE / TURISMO"
                "LOANS" -> "SERVICIOS FINANCIEROS"
                else -> "TIENDA DE PRODUCTOS"
            }
        }

        val userDoc = db.collection("users").document(storeId)
        userDoc.collection("settings").document(docId)
            .set(payload, SetOptions.merge())
            .addOnSuccessListener {
                if (docId == "business") {
                    userDoc.collection("settings").document("business")
                        .set(payload, SetOptions.merge())
                }

                val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                prefs.putBoolean("${docId}_hide_create_page_intro", true)
                if (docId == "PRODUCTS" || docId == "business") {
                    prefs.putBoolean("business_hide_create_page_intro", true)
                }

                (fields["business_name"] as? String)?.let {
                    prefs.putString("${docId}_name", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_name", it)
                }
                (fields["business_name_styled"] as? String)?.let {
                    prefs.putString("${docId}_name_styled", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_name_styled", it)
                }
                (fields["business_description"] as? String)?.let {
                    prefs.putString("${docId}_description", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_description", it)
                }
                (fields["business_description_styled"] as? String)?.let {
                    prefs.putString("${docId}_description_styled", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_description_styled", it)
                }
                (fields["business_owner_name"] as? String)?.let {
                    prefs.putString("${docId}_owner_name", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_owner_name", it)
                }
                (fields["business_phone"] as? String)?.let {
                    prefs.putString("${docId}_phone", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_phone", it)
                }
                (fields["business_address"] as? String)?.let {
                    prefs.putString("${docId}_address", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_address", it)
                }
                (fields["business_logo_url"] as? String)?.let {
                    prefs.putString("${docId}_logo_url", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_logo_url", it)
                }
                (fields["business_logo_frame"] as? String)?.let {
                    prefs.putString("${docId}_logo_frame", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_logo_frame", it)
                    com.gomezmart.app.fragment.BuyerMarketplaceFragment.updateCachedStoreLogoFrame(storeId, docId, it)
                    com.gomezmart.app.fragment.BuyerMarketplaceFragment.needsMarketplaceRefresh = true
                }
                (fields["business_cover_url"] as? String)?.let {
                    prefs.putString("${docId}_cover_url", it)
                    if (docId == "PRODUCTS" || docId == "business") prefs.putString("business_cover_url", it)
                }
                (fields["header_bg_type"] as? String)?.let { prefs.putString("${docId}_header_bg_type", it) }
                (fields["header_bg_value"] as? String)?.let { prefs.putString("${docId}_header_bg_value", it) }
                (fields["desc_bg_type"] as? String)?.let { prefs.putString("${docId}_desc_bg_type", it) }
                (fields["desc_bg_value"] as? String)?.let { prefs.putString("${docId}_desc_bg_value", it) }
                @Suppress("UNCHECKED_CAST")
                (fields["paymentMethods"] as? List<*>)?.let { list ->
                    val methods = list.mapNotNull { item ->
                        when (item) {
                            is PaymentMethod -> item
                            is Map<*, *> -> PaymentMethod(
                                type = item["type"] as? String ?: "BANK",
                                title = item["title"] as? String ?: "",
                                accountInfo = item["accountInfo"] as? String ?: ""
                            )
                            else -> null
                        }
                    }
                    if (methods.isNotEmpty() && docId != "LOANS") {
                        savePaymentMethodsToCache(methods)
                    }
                }
                (fields["is_online"] as? Boolean)?.let { isOnlineVal ->
                    prefs.putBoolean("${docId}_is_online", isOnlineVal)
                    if (docId == "PRODUCTS" || docId == "business") {
                        prefs.putBoolean("is_online_store", isOnlineVal)
                    }
                    com.gomezmart.app.fragment.BuyerMarketplaceFragment.needsMarketplaceRefresh = true
                }
                prefs.apply()
                if (isOwner && (fields.containsKey("is_online") || fields.containsKey("business_name") || fields.containsKey("business_logo_url"))) {
                    val currentUid = auth.currentUser?.uid
                    val currentEmail = auth.currentUser?.email
                    if (!currentUid.isNullOrBlank() && currentUid == storeId) {
                        lifecycleScope.launch {
                            try {
                                com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                                    context = this@StoreProfileActivity,
                                    db = db,
                                    uid = currentUid,
                                    userEmail = currentEmail,
                                    force = true
                                )
                            } catch (_: Exception) {}
                        }
                    }
                }
                if (docId == "LOANS") {
                    (fields["business_name"] as? String)?.let { storeDisplayName = it }
                    (fields["business_description"] as? String)?.let { storeDescription = it }
                    (fields["business_address"] as? String)?.let { storeAddress = it }
                    (fields["business_phone"] as? String)?.let { storePhone = it }
                    refreshLoanBlocksUI()
                }
                onComplete?.invoke()
            }
            .addOnFailureListener { e ->
                Toast.makeText(this, tr(R.string.c_error_al_guardar, e.message), Toast.LENGTH_SHORT).show()
            }
    }

    private fun renderExtraSections(sections: List<Map<String, Any>>) {
        var effectiveSections = sections
        if (effectiveSections.isEmpty()) {
            if (extraSections.isNotEmpty()) {
                return
            }
            if (businessType != "LOANS") {
                val cachedJson = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("cached_store_extra_sections", "") ?: ""
                if (cachedJson.isNotBlank()) {
                    val recovered = deserializeSectionsFromJson(cachedJson)
                    if (recovered.isNotEmpty()) {
                        effectiveSections = recovered
                    }
                }
            }
        }
        lastRawExtraSections = effectiveSections
        clearCarouselHandlers()
        storeProfileBinding.layoutExtraSectionsProfile.removeAllViews()
        extraSections.clear()
        effectiveSections.forEachIndexed { secIndex, m ->
            val id = m["id"] as? String ?: UUID.randomUUID().toString()
            val title = m["title"] as? String ?: ""
            val desc = m["description"] as? String ?: ""
            val titleStyled = m["titleStyled"] as? String ?: ""
            val descStyled = m["descriptionStyled"] as? String ?: ""
            val urls = (m["imageUrls"] as? List<*>)?.map { it.toString() } ?: emptyList()
            val secObj = StoreSection(
                id = id,
                title = title,
                description = desc,
                titleStyled = titleStyled,
                descriptionStyled = descStyled,
                imageUrls = urls
            )
            extraSections.add(secObj)

            if (title.isNotEmpty() || desc.isNotEmpty() || urls.isNotEmpty() || isEditingStore) {
                val itemView = LayoutInflater.from(this).inflate(R.layout.item_store_extra_section, storeProfileBinding.layoutExtraSectionsProfile, false)
                val tvTitle = itemView.findViewById<TextView>(R.id.tvSectionTitle)
                val tvDesc = itemView.findViewById<TextView>(R.id.tvSectionContent)
                val vpImages = itemView.findViewById<ViewPager2>(R.id.vpSectionImages)
                val cardCarousel = itemView.findViewById<View>(R.id.cardSectionCarousel)

                tvTitle.text = if (title.isNotEmpty()) {
                    com.gomezmart.app.util.RichTextColorHelper.parseStyledText(titleStyled, title)
                } else if (isEditingStore) {
                    "Título de la sección"
                } else {
                    ""
                }
                tvDesc.text = if (desc.isNotEmpty()) {
                    com.gomezmart.app.util.RichTextColorHelper.parseStyledText(descStyled, desc)
                } else if (isEditingStore) {
                    "Toca para editar el contenido o agregar fotos..."
                } else {
                    ""
                }
                if (tvTitle.text.isEmpty()) tvTitle.visibility = View.GONE
                if (tvDesc.text.isEmpty()) tvDesc.visibility = View.GONE

                val layoutActions = itemView.findViewById<View>(R.id.layoutSectionActions)
                val btnManageImages = itemView.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnManageSectionImages)
                val btnEditSec = itemView.findViewById<View>(R.id.btnEditSection)
                val btnMoveUp = itemView.findViewById<View>(R.id.btnMoveSectionUp)
                val btnMoveDown = itemView.findViewById<View>(R.id.btnMoveSectionDown)

                if (isEditingStore) {
                    layoutActions?.visibility = View.VISIBLE
                    btnEditSec?.setOnClickListener {
                        showAddOrEditSectionDialog(secObj)
                    }

                    btnManageImages?.visibility = View.VISIBLE
                    if (urls.isNotEmpty()) {
                        btnManageImages?.text = tr(R.string.c_fotos, urls.size)
                        btnManageImages?.setOnClickListener {
                            showManageSectionImagesDialog(secObj)
                        }
                    } else {
                        btnManageImages?.text = tr(R.string.c_fotos_2)
                        btnManageImages?.setOnClickListener {
                            currentTargetSectionId = id
                            showImagePickerOptions("SECTION")
                        }
                    }

                    if (sections.size > 1) {
                        btnMoveUp?.visibility = if (secIndex > 0) View.VISIBLE else View.GONE
                        btnMoveDown?.visibility = if (secIndex < sections.size - 1) View.VISIBLE else View.GONE

                        btnMoveUp?.setOnClickListener {
                            if (secIndex > 0) {
                                java.util.Collections.swap(extraSections, secIndex, secIndex - 1)
                                persistExtraSections()
                                renderExtraSections(lastRawExtraSections)
                            }
                        }
                        btnMoveDown?.setOnClickListener {
                            if (secIndex < sections.size - 1) {
                                java.util.Collections.swap(extraSections, secIndex, secIndex + 1)
                                persistExtraSections()
                                renderExtraSections(lastRawExtraSections)
                            }
                        }
                    } else {
                        btnMoveUp?.visibility = View.GONE
                        btnMoveDown?.visibility = View.GONE
                    }
                } else {
                    layoutActions?.visibility = View.GONE
                }

                if (urls.isNotEmpty()) {
                    cardCarousel.visibility = View.VISIBLE
                    val imageAdapter = StoreSectionImageAdapter(urls) { clickedPos ->
                        if (isEditingStore) {
                            showManageSectionImagesDialog(secObj)
                        } else {
                            val pos = clickedPos.coerceIn(0, urls.size - 1)
                            showFullScreenGalleryDialog(urls, pos)
                        }
                    }
                    vpImages.adapter = imageAdapter

                    val dotsContainer = itemView.findViewById<LinearLayout>(R.id.layoutDotsIndicator)
                    setupAnimatedDotsIndicator(dotsContainer, vpImages, urls.size)

                    if (urls.size > 1) {
                        val handler = Handler(Looper.getMainLooper())
                        val runnable = object : Runnable {
                            override fun run() {
                                if (isFinishing || isDestroyed || !vpImages.isAttachedToWindow) return
                                // Solo cambiar si el usuario no está tocando/arrastrando el ViewPager en ese instante
                                if (vpImages.scrollState == ViewPager2.SCROLL_STATE_IDLE) {
                                    val current = vpImages.currentItem
                                    val next = (current + 1) % urls.size
                                    vpImages.setCurrentItem(next, true)
                                }
                                handler.postDelayed(this, 5000)
                            }
                        }
                        carouselHandlers.add(handler to runnable)
                        handler.postDelayed(runnable, 5000)
                    }
                } else {
                    cardCarousel.visibility = View.GONE
                }

                storeProfileBinding.layoutExtraSectionsProfile.addView(itemView)
            }
        }
    }

    private fun setupAnimatedDotsIndicator(container: LinearLayout?, viewPager: ViewPager2, count: Int) {
        if (container == null) return
        container.removeAllViews()
        if (count <= 1) {
            container.visibility = View.GONE
            return
        }
        container.visibility = View.VISIBLE

        val density = resources.displayMetrics.density
        val dotInactiveWidth = (11 * density).toInt()
        val dotActiveWidth = (26 * density).toInt()
        val dotHeight = (11 * density).toInt()
        val dotMargin = (5 * density).toInt()

        val dotViews = mutableListOf<View>()

        for (i in 0 until count) {
            val dot = View(this).apply {
                val w = if (i == viewPager.currentItem) dotActiveWidth else dotInactiveWidth
                layoutParams = LinearLayout.LayoutParams(w, dotHeight).apply {
                    setMargins(dotMargin, 0, dotMargin, 0)
                }
                background = ContextCompat.getDrawable(
                    this@StoreProfileActivity,
                    if (i == viewPager.currentItem) R.drawable.bg_dot_active_shape else R.drawable.bg_dot_inactive_shape
                )
            }
            dotViews.add(dot)
            container.addView(dot)
        }

        viewPager.registerOnPageChangeCallback(object : ViewPager2.OnPageChangeCallback() {
            private var lastSelectedPosition = viewPager.currentItem

            override fun onPageSelected(position: Int) {
                if (position == lastSelectedPosition || position !in dotViews.indices) return

                val oldDot = dotViews[lastSelectedPosition]
                val newDot = dotViews[position]
                lastSelectedPosition = position

                val animOld = ValueAnimator.ofInt(oldDot.width, dotInactiveWidth).apply {
                    duration = 250
                    addUpdateListener { anim ->
                        val p = oldDot.layoutParams
                        p.width = anim.animatedValue as Int
                        oldDot.layoutParams = p
                    }
                }
                oldDot.background = ContextCompat.getDrawable(this@StoreProfileActivity, R.drawable.bg_dot_inactive_shape)

                val animNew = ValueAnimator.ofInt(newDot.width, dotActiveWidth).apply {
                    duration = 250
                    addUpdateListener { anim ->
                        val p = newDot.layoutParams
                        p.width = anim.animatedValue as Int
                        newDot.layoutParams = p
                    }
                }
                newDot.background = ContextCompat.getDrawable(this@StoreProfileActivity, R.color.purple_600.let { R.drawable.bg_dot_active_shape })

                animOld.start()
                animNew.start()
            }
        })
    }

    private fun showManageSectionImagesDialog(section: StoreSection) {
        val secIdx = extraSections.indexOfFirst { it.id == section.id }
        if (secIdx == -1) return

        StoreSectionImagesDialog.show(
            activity = this,
            section = extraSections[secIdx],
            onUpdateSectionImages = { newUrls ->
                extraSections[secIdx] = extraSections[secIdx].copy(imageUrls = newUrls)
                val updatedRaw = extraSections.map { s ->
                    mapOf(
                        "id" to s.id,
                        "title" to s.title,
                        "description" to s.description,
                        "titleStyled" to s.titleStyled,
                        "descriptionStyled" to s.descriptionStyled,
                        "imageUrls" to s.imageUrls,
                        "aspectRatio" to s.aspectRatio
                    )
                }
                lastRawExtraSections = updatedRaw
                persistExtraSections()
                renderExtraSections(lastRawExtraSections)
            },
            onCropImage = { url, sectionId, index ->
                editSectionImage(url, sectionId, index)
            },
            onAddAnotherPhoto = { sectionId ->
                currentTargetSectionId = sectionId
                showImagePickerOptions("SECTION")
            }
        )
    }

    private fun showFullScreenGalleryDialog(urls: List<String>, initialPosition: Int = 0) {
        StoreFullScreenGalleryDialog.show(this, urls, initialPosition)
    }

    private fun setupReviewsRecyclerView() {
        reviewsAdapter = StoreReviewsAdapter(
            onEditReview = { review ->
                startEditReview(review)
            },
            onReportReview = { review ->
                val targetStoreId = storeId.ifBlank { return@StoreReviewsAdapter }
                val reviewDocId = review.id.ifBlank { review.userId }
                com.gomezmart.app.util.ModerationReportHelper.showReportReviewDialog(
                    activity = this,
                    reviewAuthorUid = review.userId,
                    reviewAuthorName = review.userName.ifBlank { "Usuario" },
                    reviewDocPath = "users/$targetStoreId/reviews/$reviewDocId",
                    reviewPreview = review.comment,
                    businessType = businessType
                )
            }
        )
        storeProfileBinding.rvStoreReviews.layoutManager = LinearLayoutManager(this)
        storeProfileBinding.rvStoreReviews.adapter = reviewsAdapter
    }

    private var lastStoreData: String = ""
    private var isResolvingSettingsFallback: Boolean = false
    private var isMergingSiblingSettings: Boolean = false
    private var hasShownUnavailableDialog: Boolean = false

    private fun isDocPublishedOnline(doc: com.google.firebase.firestore.DocumentSnapshot): Boolean {
        val rawOnline = doc.get("is_online") ?: doc.get("is_online_store")
        val online = when (rawOnline) {
            is Boolean -> rawOnline
            is String -> rawOnline.equals("true", ignoreCase = true)
            else -> false
        }
        if (!online) return false
        if (com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)) return false
        val name = (doc.getString("business_name")
            ?: doc.getString("${doc.id}_name")
            ?: doc.getString("name")
            ?: "").trim()
        return com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(name)
    }

    private fun showStoreUnavailableAndFinish(reason: String = "Esta tienda aún no está publicada en el Mercado.") {
        if (isFinishing || isDestroyed || hasShownUnavailableDialog) return
        hasShownUnavailableDialog = true
        dismissLoadingOverlay()
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_tienda_no_disponible_2))
            .setMessage(reason)
            .setCancelable(false)
            .setPositiveButton(tr(R.string.c_volver)) { _, _ -> finish() }
            .show()
    }

    private fun startStoreListener(sId: String, forcedRubro: String?) {
        if (sId.isEmpty()) return
        storeRegistration?.remove()

        // Si no llegó FORCE_RUBRO (ej. deep link legacy o notificación antigua), resolver primero
        // el documento real en `users/{sId}/settings/*` en vez de atascarse en `settings/business` en caché.
        if (forcedRubro.isNullOrBlank()) {
            if (!isResolvingSettingsFallback) {
                isResolvingSettingsFallback = true
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val userRoot = runCatching {
                            db.collection("users").document(sId).get().await()
                        }.getOrNull()
                        val preferredType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(
                            userRoot?.getString("primaryBusinessType")
                        )
                        val allSettings = try {
                            com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, sId, isOwner)
                                .get(com.google.firebase.firestore.Source.SERVER).await()
                        } catch (_: Exception) {
                            com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, sId, isOwner).get().await()
                        }
                        val docs = allSettings.documents.filter { it.data?.isNotEmpty() == true }
                        val publishedDocs = docs.filter { isDocPublishedOnline(it) }

                        val candidateDoc = if (!isOwner) {
                            // Para visitantes: SOLO abrir documentos realmente publicados y válidos
                            publishedDocs.firstOrNull { it.id.equals(preferredType, ignoreCase = true) }
                                ?: publishedDocs.firstOrNull { it.id == "HOTEL" }
                                ?: publishedDocs.firstOrNull { it.id == "PRODUCTS" }
                                ?: publishedDocs.firstOrNull { it.id == "LOANS" }
                                ?: publishedDocs.firstOrNull()
                        } else {
                            // Para el dueño: priorizar publicado o su configuración existente
                            publishedDocs.firstOrNull { it.id.equals(preferredType, ignoreCase = true) }
                                ?: docs.firstOrNull { it.id.equals(preferredType, ignoreCase = true) }
                                ?: docs.firstOrNull { it.id == "HOTEL" }
                                ?: docs.firstOrNull { it.id == "PRODUCTS" }
                                ?: docs.firstOrNull { it.id == "LOANS" }
                                ?: docs.firstOrNull { it.id == "business" }
                                ?: docs.firstOrNull()
                        }

                        withContext(Dispatchers.Main) {
                            isResolvingSettingsFallback = false
                            if (candidateDoc != null) {
                                activeSettingsDocId = candidateDoc.id
                                businessType = candidateDoc.getString("business_type")
                                    ?.takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") }
                                    ?: candidateDoc.id.takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") }
                                    ?: "PRODUCTS"
                                startStoreListener(sId, candidateDoc.id)
                            } else if (!isOwner) {
                                showStoreUnavailableAndFinish()
                            } else {
                                activeSettingsDocId = "PRODUCTS"
                                applyBlankOrDefaultOwnerState()
                                dismissLoadingOverlay()
                            }
                        }
                    } catch (_: Exception) {
                        withContext(Dispatchers.Main) {
                            isResolvingSettingsFallback = false
                            if (!isOwner) {
                                showStoreUnavailableAndFinish("No se pudo cargar esta tienda. Revisa tu conexión a internet.")
                            } else {
                                activeSettingsDocId = "PRODUCTS"
                                applyBlankOrDefaultOwnerState()
                                dismissLoadingOverlay()
                            }
                        }
                    }
                }
            }
            return
        }

        val docId = forcedRubro
        val intentName = intent.getStringExtra("STORE_NAME") ?: ""

        // MetadataChanges.INCLUDE evita congelamiento cuando el doc no existe en caché local ni en servidor
        storeRegistration = db.collection("users").document(sId)
            .collection("settings").document(docId)
            .addSnapshotListener(com.google.firebase.firestore.MetadataChanges.INCLUDE) { doc, e ->
                if (e != null) {
                    if (!isOwner) {
                        val notPublished = (e as? com.google.firebase.firestore.FirebaseFirestoreException)?.code ==
                            com.google.firebase.firestore.FirebaseFirestoreException.Code.PERMISSION_DENIED
                        showStoreUnavailableAndFinish(
                            if (notPublished) "Esta página todavía no está publicada."
                            else "No se pudo conectar con el servidor. Revisa tu conexión a internet."
                        )
                    } else {
                        showLoadingError("No se pudo conectar con el servidor. Revisa tu conexión a internet.")
                    }
                    return@addSnapshotListener
                }
                if (doc == null || !doc.exists()) {
                    if (doc?.metadata?.isFromCache == true) {
                        return@addSnapshotListener
                    }
                    if (!isOwner) {
                        showStoreUnavailableAndFinish()
                    } else {
                        activeSettingsDocId = docId
                        applyBlankOrDefaultOwnerState()
                        dismissLoadingOverlay()
                    }
                    return@addSnapshotListener
                }
                isResolvingSettingsFallback = false
                // Visita a la página para el rendimiento del dueño (una por sesión; el dueño no cuenta).
                if (!isOwner) com.gomezmart.app.featured.BusinessMetrics.pageVisit(sId, doc.id)

                // La página guardada en el servidor manda: si no tiene nombre/dirección, se descarta lo que
                // quedó en caché local de ESTE sistema (p. ej. el nombre de la financiera copiado por error
                // a la página del hotel). Así cada sistema muestra solo sus propios datos.
                if (isOwner && doc.id in setOf("HOTEL", "LOANS") &&
                    !doc.metadata.isFromCache && !doc.metadata.hasPendingWrites()
                ) {
                    val serverName = doc.getString("business_name") ?: doc.getString("${doc.id}_name") ?: doc.getString("name")
                    val serverAddr = doc.getString("business_address")
                    val sp = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
                    val edit = sp.edit()
                    var changed = false
                    if (serverName.isNullOrBlank() && !sp.getString("${doc.id}_name", null).isNullOrBlank()) {
                        storeDisplayName = ""
                        storeDisplayNameStyled = ""
                        edit.remove("${doc.id}_name").remove("${doc.id}_name_styled")
                        changed = true
                    }
                    if (serverAddr.isNullOrBlank() && !sp.getString("${doc.id}_address", null).isNullOrBlank()) {
                        storeAddress = ""
                        storeAddressStyled = ""
                        edit.remove("${doc.id}_address").remove("${doc.id}_address_styled")
                        changed = true
                    }
                    if (changed) {
                        edit.apply()
                        refreshStoreTextAndPlaceholdersUI()
                    }
                }

                val currentData = doc.data.toString()
                if (currentData == lastStoreData) return@addSnapshotListener
                lastStoreData = currentData
                activeSettingsDocId = doc.id

                cachedAverageRating = doc.getDouble("average_rating") ?: 0.0
                cachedReviewCount = (doc.getLong("review_count") ?: 0L).toInt()
                cachedFollowersCount = (doc.getLong("followers_count") ?: 0L).toInt()
                if (currentReviewsList.isEmpty() && cachedReviewCount > 0) {
                    updateRatingSummaryPill(cachedAverageRating, cachedReviewCount)
                }
                if (currentFollowersList.isEmpty() && cachedFollowersCount > 0) {
                    updateFollowersSummaryPill(cachedFollowersCount)
                }

                val rawName = doc.getString("business_name")
                    ?: doc.getString("${doc.id}_name")
                    ?: doc.getString("name")
                    ?: intentName
                val cleanName = if (rawName.equals("Mi Negocio", ignoreCase = true)) {
                    if (intentName.isNotBlank() && !intentName.equals("Mi Negocio", ignoreCase = true)) intentName else ""
                } else {
                    rawName
                }
                val desc = doc.getString("business_description") ?: ""
                val addr = doc.getString("business_address") ?: ""
                val logo = doc.getString("business_logo_url")
                val cover = doc.getString("business_cover_url")
                val owner = doc.getString("business_owner_name") ?: ""
                val bType = doc.getString("business_type")?.takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") }
                    ?: forcedRubro.takeIf { it in setOf("PRODUCTS", "HOTEL", "LOANS") }
                    ?: doc.id.takeIf { it != "business" }
                    ?: "PRODUCTS"
                val rawOnline = doc.get("is_online") ?: doc.get("is_online_store")
                isStoreOnline = when (rawOnline) {
                    is Boolean -> rawOnline
                    is String -> rawOnline.equals("true", ignoreCase = true)
                    else -> false
                }
                isStoreBanned = com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)
                storeBanReason = com.gomezmart.app.util.ModerationReportHelper.getBanReason(doc)
                if (isStoreBanned && !isOwner) {
                    showStoreUnavailableAndFinish("Esta tienda no está disponible temporalmente.")
                    return@addSnapshotListener
                }
                if (!isOwner && (!isStoreOnline || !com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(cleanName))) {
                    showStoreUnavailableAndFinish()
                    return@addSnapshotListener
                }
                lastStoreSnapshot = doc
                storeLogoFrameId = doc.getString("business_logo_frame").orEmpty()
                recomputeStoreIdentityAndUI()
                var rubro = doc.getString("business_category") ?: "Tienda"
                
                if (bType == "PRODUCTS" && (rubro == "Tienda" || rubro.isEmpty())) {
                    rubro = "TIENDA DE PRODUCTOS"
                } else if (bType == "HOTEL" && (rubro == "Tienda" || rubro.isEmpty())) {
                    rubro = "HOSPEDAJE / TURISMO"
                } else if (bType == "LOANS" && (rubro == "Tienda" || rubro.isEmpty())) {
                    rubro = "SERVICIOS FINANCIEROS"
                }
                
                businessType = bType
                val phone = doc.getString("business_phone") ?: ""
                val addrStyled = doc.getString("business_address_styled") ?: ""
                val ownerStyled = doc.getString("business_owner_name_styled") ?: ""
                val nameStyled = doc.getString("business_name_styled") ?: ""
                val descStyled = doc.getString("business_description_styled") ?: ""

                val authoritativeServer = !doc.metadata.isFromCache && !doc.metadata.hasPendingWrites()
                if (phone.isNotEmpty() || !isOwner || authoritativeServer) {
                    storePhone = phone
                }
                if (!logo.isNullOrEmpty() || !isOwner || authoritativeServer) {
                    storeLogoUrl = logo
                }
                storeLogoPosition = doc.getString("business_logo_position") ?: "LEFT"
                applyLogoPositionUI(storeLogoPosition)
                if (!cover.isNullOrEmpty() || !isOwner || authoritativeServer) {
                    storeCoverUrl = cover
                }
                if (cleanName.isNotBlank() || !isOwner || storeDisplayName.isBlank() || authoritativeServer) {
                    storeDisplayName = cleanName
                    storeDisplayNameStyled = nameStyled
                }
                if (desc.isNotBlank() || !isOwner || storeDescription.isBlank() || authoritativeServer) {
                    storeDescription = desc
                    storeDescriptionStyled = descStyled
                }
                if (owner.isNotBlank() || !isOwner || storeOwnerName.isBlank() || authoritativeServer) {
                    storeOwnerName = owner
                    storeOwnerNameStyled = ownerStyled
                }
                if (addr.isNotBlank() || !isOwner || storeAddress.isBlank() || authoritativeServer) {
                    storeAddress = addr
                    storeAddressStyled = addrStyled
                }
                if (isOwner && authoritativeServer) {
                    val spEdit = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                    if (cleanName.isBlank()) spEdit.remove("${doc.id}_name").remove("${doc.id}_name_styled")
                    if (desc.isBlank()) spEdit.remove("${doc.id}_description").remove("${doc.id}_description_styled")
                    if (addr.isBlank()) spEdit.remove("${doc.id}_address").remove("${doc.id}_address_styled")
                    if (phone.isBlank()) spEdit.remove("${doc.id}_phone")
                    if (owner.isBlank()) spEdit.remove("${doc.id}_owner_name").remove("${doc.id}_owner_name_styled")
                    if (logo.isNullOrBlank()) spEdit.remove("${doc.id}_logo_url")
                    if (cover.isNullOrBlank()) spEdit.remove("${doc.id}_cover_url")
                    spEdit.putString("${doc.id}_logo_frame", storeLogoFrameId)
                    if (doc.id == "PRODUCTS" || doc.id == "business") {
                        spEdit.putString("business_logo_frame", storeLogoFrameId)
                    }
                    spEdit.apply()
                    com.gomezmart.app.fragment.BuyerMarketplaceFragment.updateCachedStoreLogoFrame(storeId, bType, storeLogoFrameId)
                }

                headerBgType = doc.getString("header_bg_type") ?: "NONE"
                headerBgValue = doc.getString("header_bg_value") ?: ""
                headerBgOverlay = doc.getDouble("header_bg_overlay") ?: 0.45
                headerTextTheme = doc.getString("header_text_theme") ?: if (headerBgType == "IMAGE" || headerBgType == "GRADIENT") "LIGHT" else "DARK"
                applyHeaderBackgroundUI(headerBgType, headerBgValue, headerBgOverlay, headerTextTheme)

                descBgType = doc.getString("desc_bg_type") ?: "NONE"
                descBgValue = doc.getString("desc_bg_value") ?: ""
                descBgOverlay = doc.getDouble("desc_bg_overlay") ?: 0.45
                descTextTheme = doc.getString("desc_text_theme") ?: if (descBgType == "IMAGE" || descBgType == "GRADIENT") "LIGHT" else "DARK"
                applyDescBackgroundUI(descBgType, descBgValue, descBgOverlay, descTextTheme)

                if (isOwner && (cleanName.isNotBlank() || desc.isNotBlank() || !logo.isNullOrEmpty() || !cover.isNullOrEmpty())) {
                    getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                        .putBoolean("${bType}_hide_create_page_intro", true)
                        .apply()
                }

                storeProfileBinding.tvProfileStoreCategory.text = rubro
                refreshStoreTextAndPlaceholdersUI()

                storeProfileBinding.btnContactWhatsApp.visibility = if (storePhone.isNotEmpty() && !isEditingStore) View.VISIBLE else View.GONE
                
                if (bType == "HOTEL") {
                    storeProfileBinding.cardHotelAvailability.visibility = View.VISIBLE
                    applyHotelCatalogButtonLabel()
                } else if (bType == "LOANS") {
                    @Suppress("UNCHECKED_CAST")
                    val rawLoanConfig = doc.get("loan_config") as? Map<String, Any>
                    val legacyLoanReqs = doc.getString("loan_requirements") ?: ""
                    val activeCurrencyCode = CurrencyManager.getCurrency(this).code
                    currentLoanConfig = com.gomezmart.app.data.LoanStoreConfig.fromFirestoreMap(
                        map = rawLoanConfig,
                        legacyRequirements = legacyLoanReqs,
                        defaultCurrencyCode = activeCurrencyCode
                    )
                    @Suppress("UNCHECKED_CAST")
                    val rawLoanPlans = doc.get("loan_plans") as? List<Map<String, Any>> ?: emptyList()
                    currentLoanPlans.clear()
                    rawLoanPlans.mapNotNullTo(currentLoanPlans) {
                        com.gomezmart.app.data.LoanPlan.fromFirestoreMap(it)
                    }
                    if (!isOwner) {
                        storeProfileBinding.tvCatalogButtonIcon.text = "💬"
                        storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_solicitar_prestamo)
                        storeProfileBinding.tvCatalogBadgeCount.visibility = View.GONE
                    }
                } else {
                    @Suppress("UNCHECKED_CAST")
                    val rawProdCfg = doc.get("product_store_config") as? Map<String, Any>
                    currentProductConfig = com.gomezmart.app.data.ProductStoreConfig.fromFirestoreMap(rawProdCfg)
                    @Suppress("UNCHECKED_CAST")
                    val rawPromos = doc.get("store_promos") as? List<Map<String, Any>> ?: emptyList()
                    currentStorePromos.clear()
                    rawPromos.mapNotNullTo(currentStorePromos) {
                        com.gomezmart.app.data.StorePromoBanner.fromFirestoreMap(it)
                    }
                    updateProductStoreAvailabilityStatus(currentProductConfig)
                    if (!isOwner) {
                        storeProfileBinding.tvCatalogButtonIcon.text = "🛍️"
                        storeProfileBinding.tvCatalogButtonText.text = tr(R.string.c_ver_catalogo_virtual)
                    }
                }
                refreshLoanBlocksUI()
                refreshProductBlocksUI()
                updateOwnerPublishButtonUI()

                val rubroPrefix = bType.lowercase(Locale.ROOT)
                val isLegacyProducts = bType == "PRODUCTS" || bType == "business"
                val scopedLogo = File(filesDir, "${rubroPrefix}_logo_live.png")
                val legacyLogo = File(filesDir, "logo_live.png")
                val localLogo = if (scopedLogo.exists()) scopedLogo else if (isLegacyProducts) legacyLogo else scopedLogo
                val effectiveLogo = if (!logo.isNullOrEmpty()) logo
                    else storeLogoUrl.takeIf { !it.isNullOrEmpty() }
                    ?: if (isOwner && isLegacyProducts && localLogo.exists()) localLogo.absolutePath else null
                applyLogoImageUI(effectiveLogo)
                
                val scopedCover = File(filesDir, "${rubroPrefix}_cover_live.png")
                val legacyCover = File(filesDir, "cover_live.png")
                val localCover = if (scopedCover.exists()) scopedCover else if (isLegacyProducts) legacyCover else scopedCover
                val effectiveCover = if (!cover.isNullOrEmpty()) cover
                    else storeCoverUrl.takeIf { !it.isNullOrEmpty() }
                    ?: if (isOwner && isLegacyProducts && localCover.exists()) localCover.absolutePath else null
                applyCoverImageUI(effectiveCover)

                val lat = doc.getDouble("latitude") ?: 0.0
                val lng = doc.getDouble("longitude") ?: 0.0
                updateMapLocation(lat, lng, cleanName.ifEmpty { "Mi Negocio" })

                val rawExtras = doc.get("extraSections") as? List<Map<String, Any>> ?: emptyList()
                if (rawExtras.isNotEmpty()) {
                    renderExtraSections(rawExtras)
                } else if (extraSections.isEmpty() || authoritativeServer) {
                    if (isLegacyProducts && !authoritativeServer) {
                        val cachedSectionsJson = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("cached_store_extra_sections", "") ?: ""
                        if (cachedSectionsJson.isNotBlank()) {
                            val recovered = deserializeSectionsFromJson(cachedSectionsJson)
                            renderExtraSections(recovered)
                        } else {
                            renderExtraSections(emptyList())
                        }
                    } else {
                        renderExtraSections(emptyList())
                    }
                }

                val payments = doc.get("paymentMethods") as? List<Map<String, Any>>
                if (!payments.isNullOrEmpty()) {
                    paymentMethods.clear()
                    payments.forEach { m ->
                        paymentMethods.add(PaymentMethod(
                            type = m["type"] as? String ?: "BANK",
                            title = m["title"] as? String ?: "",
                            accountInfo = m["accountInfo"] as? String ?: ""
                        ))
                    }
                    renderPublicPaymentMethods()
                    if (isLegacyProducts) savePaymentMethodsToCache(paymentMethods)
                } else if (paymentMethods.isEmpty() || authoritativeServer) {
                    paymentMethods.clear()
                    if (isLegacyProducts && !authoritativeServer) {
                        val cachedPaymentsJson = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).getString("cached_store_payment_methods", "") ?: ""
                        if (cachedPaymentsJson.isNotBlank()) {
                            val methods = deserializePaymentMethods(cachedPaymentsJson)
                            if (methods.isNotEmpty()) {
                                paymentMethods.addAll(methods)
                            }
                        }
                    }
                    renderPublicPaymentMethods()
                }

                val themeMap = doc.get("theme") as? Map<String, Any>
                if (themeMap != null) applyDynamicTheme(themeMap)

                loadStoreProducts(sId, bType)

                if (bType != lastRecommendedType) {
                    loadRecommendations(bType)
                }

                // Sincronización y curación multi-documento:
                // Nunca fusionar documentos entre rubros independientes (LOANS, página recién reiniciada o PRODUCTS ya configurado)
                val wasExplicitlyReset = (doc.getLong("page_reset_at") ?: 0L) > 0L
                val skipMergeForIsolation = bType == "LOANS" || wasExplicitlyReset || (bType == "PRODUCTS" && currentProductConfig.isConfigured)
                val needsSiblingMerge = isOwner && !skipMergeForIsolation && (rawExtras.isEmpty() ||
                        cover.isNullOrEmpty() ||
                        logo.isNullOrEmpty() ||
                        desc.length < 30 ||
                        addr.isEmpty() ||
                        phone.isEmpty() ||
                        owner.isEmpty() ||
                        payments.isNullOrEmpty() ||
                        (lat == 0.0 && lng == 0.0) ||
                        (headerBgType == "NONE" && headerBgValue.isEmpty()) ||
                        (descBgType == "NONE" && descBgValue.isEmpty()) ||
                        cleanName.endsWith("-") ||
                        cleanName.length < 5)

                if (needsSiblingMerge && !isMergingSiblingSettings) {
                    isMergingSiblingSettings = true
                    lifecycleScope.launch(Dispatchers.IO) {
                        try {
                            val allSettings = com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, sId, isOwner).get().await()
                            // Cada sistema tiene su propia página: nunca se rellenan datos con la página de OTRO
                            // sistema (antes el hotel tomaba el nombre y la dirección de la financiera). Solo la
                            // tienda de productos puede recuperar datos del documento heredado "business".
                            val siblingDocs = allSettings.documents.filter {
                                it.id != doc.id && (it.data?.isNotEmpty() == true) &&
                                    doc.id == "PRODUCTS" && (it.id == "business" || it.id == "business_info")
                            }

                            val bestExtras = if (rawExtras.isEmpty()) {
                                siblingDocs.mapNotNull { it.get("extraSections") as? List<Map<String, Any>> }
                                    .firstOrNull { it.isNotEmpty() } ?: emptyList()
                            } else rawExtras

                            val bestPayments = if (payments.isNullOrEmpty()) {
                                siblingDocs.mapNotNull { it.get("paymentMethods") as? List<Map<String, Any>> }
                                    .firstOrNull { it.isNotEmpty() } ?: emptyList()
                            } else payments ?: emptyList()

                            val bestCover = if (cover.isNullOrEmpty()) {
                                siblingDocs.mapNotNull { it.getString("business_cover_url") }.firstOrNull { it.isNotEmpty() }
                            } else cover

                            val bestLogo = if (logo.isNullOrEmpty()) {
                                siblingDocs.mapNotNull { it.getString("business_logo_url") }.firstOrNull { it.isNotEmpty() }
                            } else logo

                            val bestDescDoc = if (desc.length < 30) {
                                siblingDocs.maxByOrNull { it.getString("business_description")?.length ?: 0 }
                            } else null
                            val bestDesc = bestDescDoc?.getString("business_description")?.takeIf { it.length > desc.length } ?: desc
                            val bestDescStyled = bestDescDoc?.getString("business_description_styled")?.takeIf { (bestDescDoc.getString("business_description")?.length ?: 0) > desc.length } ?: doc.getString("business_description_styled") ?: ""

                            val bestAddrDoc = if (addr.isEmpty()) {
                                siblingDocs.firstOrNull { !it.getString("business_address").isNullOrEmpty() }
                            } else null
                            val bestAddr = bestAddrDoc?.getString("business_address") ?: addr
                            val bestAddrStyled = bestAddrDoc?.getString("business_address_styled") ?: doc.getString("business_address_styled") ?: ""

                            val bestPhone = if (phone.isEmpty()) {
                                siblingDocs.mapNotNull { it.getString("business_phone") }.firstOrNull { it.isNotEmpty() } ?: phone
                            } else phone

                            val bestOwnerDoc = if (owner.isEmpty()) {
                                siblingDocs.firstOrNull { !it.getString("business_owner_name").isNullOrEmpty() }
                            } else null
                            val bestOwner = bestOwnerDoc?.getString("business_owner_name") ?: owner
                            val bestOwnerStyled = bestOwnerDoc?.getString("business_owner_name_styled") ?: doc.getString("business_owner_name_styled") ?: ""

                            val bestLocDoc = if (lat == 0.0 && lng == 0.0) {
                                siblingDocs.firstOrNull { (it.getDouble("latitude") ?: 0.0) != 0.0 }
                            } else null
                            val bestLat = bestLocDoc?.getDouble("latitude") ?: lat
                            val bestLng = bestLocDoc?.getDouble("longitude") ?: lng

                            val bestHeaderDoc = if (headerBgType == "NONE" && headerBgValue.isEmpty()) {
                                siblingDocs.firstOrNull { (it.getString("header_bg_type") ?: "NONE") != "NONE" || !it.getString("header_bg_value").isNullOrEmpty() }
                            } else null
                            val bestHType = bestHeaderDoc?.getString("header_bg_type") ?: headerBgType
                            val bestHVal = bestHeaderDoc?.getString("header_bg_value") ?: headerBgValue
                            val bestHOverlay = bestHeaderDoc?.getDouble("header_bg_overlay") ?: doc.getDouble("header_bg_overlay") ?: 0.45
                            val bestHTheme = bestHeaderDoc?.getString("header_text_theme") ?: doc.getString("header_text_theme")

                            val bestDescBgDoc = if (descBgType == "NONE" && descBgValue.isEmpty()) {
                                siblingDocs.firstOrNull { (it.getString("desc_bg_type") ?: "NONE") != "NONE" || !it.getString("desc_bg_value").isNullOrEmpty() }
                            } else null
                            val bestDType = bestDescBgDoc?.getString("desc_bg_type") ?: descBgType
                            val bestDVal = bestDescBgDoc?.getString("desc_bg_value") ?: descBgValue
                            val bestDOverlay = bestDescBgDoc?.getDouble("desc_bg_overlay") ?: doc.getDouble("desc_bg_overlay") ?: 0.45
                            val bestDTheme = bestDescBgDoc?.getString("desc_text_theme") ?: doc.getString("desc_text_theme")

                            val bestNameDoc = if (cleanName.endsWith("-") || cleanName.length < 5) {
                                siblingDocs.firstOrNull {
                                    val n = it.getString("business_name") ?: ""
                                    n.isNotBlank() && !n.endsWith("-") && n.length > cleanName.length
                                }
                            } else null
                            val bestName = bestNameDoc?.getString("business_name") ?: cleanName
                            val bestNameStyled = bestNameDoc?.getString("business_name_styled") ?: doc.getString("business_name_styled") ?: ""

                            val healPayload = mutableMapOf<String, Any>()
                            if (bestExtras.isNotEmpty() && rawExtras.isEmpty()) healPayload["extraSections"] = bestExtras
                            if (bestPayments.isNotEmpty() && payments.isNullOrEmpty()) healPayload["paymentMethods"] = bestPayments
                            if (!bestCover.isNullOrEmpty() && cover.isNullOrEmpty()) healPayload["business_cover_url"] = bestCover
                            if (!bestLogo.isNullOrEmpty() && logo.isNullOrEmpty()) healPayload["business_logo_url"] = bestLogo
                            if (bestDesc.length > desc.length) {
                                healPayload["business_description"] = bestDesc
                                healPayload["business_description_styled"] = bestDescStyled
                            }
                            if (bestAddr.isNotEmpty() && addr.isEmpty()) {
                                healPayload["business_address"] = bestAddr
                                if (bestAddrStyled.isNotEmpty()) healPayload["business_address_styled"] = bestAddrStyled
                            }
                            if (bestPhone.isNotEmpty() && phone.isEmpty()) {
                                healPayload["business_phone"] = bestPhone
                            }
                            if (bestOwner.isNotEmpty() && owner.isEmpty()) {
                                healPayload["business_owner_name"] = bestOwner
                                if (bestOwnerStyled.isNotEmpty()) healPayload["business_owner_name_styled"] = bestOwnerStyled
                            }
                            if (bestLat != 0.0 && lat == 0.0) {
                                healPayload["latitude"] = bestLat
                                healPayload["longitude"] = bestLng
                            }
                            if (bestHType != "NONE" && headerBgType == "NONE") {
                                healPayload["header_bg_type"] = bestHType
                                healPayload["header_bg_value"] = bestHVal
                                healPayload["header_bg_overlay"] = bestHOverlay
                                bestHTheme?.let { healPayload["header_text_theme"] = it }
                            }
                            if (bestDType != "NONE" && descBgType == "NONE") {
                                healPayload["desc_bg_type"] = bestDType
                                healPayload["desc_bg_value"] = bestDVal
                                healPayload["desc_bg_overlay"] = bestDOverlay
                                bestDTheme?.let { healPayload["desc_text_theme"] = it }
                            }
                            if (bestName.length > cleanName.length) {
                                healPayload["business_name"] = bestName
                                healPayload["business_name_styled"] = bestNameStyled
                            }

                            withContext(Dispatchers.Main) {
                                isMergingSiblingSettings = false
                                if (healPayload.isNotEmpty()) {
                                    if (bestExtras.isNotEmpty() && extraSections.isEmpty()) {
                                        renderExtraSections(bestExtras)
                                    }
                                    if (bestPayments.isNotEmpty() && paymentMethods.isEmpty()) {
                                        paymentMethods.clear()
                                        bestPayments.forEach { m ->
                                            paymentMethods.add(
                                                PaymentMethod(
                                                    type = m["type"] as? String ?: "BANK",
                                                    title = m["title"] as? String ?: "",
                                                    accountInfo = m["accountInfo"] as? String ?: ""
                                                )
                                            )
                                        }
                                        renderPublicPaymentMethods()
                                        savePaymentMethodsToCache(paymentMethods)
                                    }
                                    if (!bestCover.isNullOrEmpty() && (storeCoverUrl.isNullOrEmpty() || storeProfileBinding.ivStoreCover.drawable == null)) {
                                        storeCoverUrl = bestCover
                                        applyCoverImageUI(bestCover)
                                    }
                                    if (!bestLogo.isNullOrEmpty() && (storeLogoUrl.isNullOrEmpty() || storeProfileBinding.ivProfileStoreLogo.drawable == null)) {
                                        storeLogoUrl = bestLogo
                                        applyLogoImageUI(bestLogo)
                                    }
                                    if (bestDesc.length > storeDescription.length) {
                                        storeDescription = bestDesc
                                        storeDescriptionStyled = bestDescStyled
                                    }
                                    if (bestAddr.isNotEmpty() && storeAddress.isEmpty()) {
                                        storeAddress = bestAddr
                                        storeAddressStyled = bestAddrStyled
                                    }
                                    if (bestPhone.isNotEmpty() && storePhone.isEmpty()) {
                                        storePhone = bestPhone
                                    }
                                    if (bestOwner.isNotEmpty() && storeOwnerName.isEmpty()) {
                                        storeOwnerName = bestOwner
                                        storeOwnerNameStyled = bestOwnerStyled
                                    }
                                    if (bestLat != 0.0) {
                                        updateMapLocation(bestLat, bestLng, storeDisplayName.ifEmpty { "Mi Negocio" })
                                    }
                                    if (bestHType != "NONE" && headerBgType == "NONE") {
                                        headerBgType = bestHType
                                        headerBgValue = bestHVal
                                        headerBgOverlay = bestHOverlay
                                        headerTextTheme = bestHTheme ?: "DARK"
                                        applyHeaderBackgroundUI(headerBgType, headerBgValue, headerBgOverlay, headerTextTheme)
                                    }
                                    if (bestDType != "NONE" && descBgType == "NONE") {
                                        descBgType = bestDType
                                        descBgValue = bestDVal
                                        descBgOverlay = bestDOverlay
                                        descTextTheme = bestDTheme ?: "DARK"
                                        applyDescBackgroundUI(descBgType, descBgValue, descBgOverlay, descTextTheme)
                                    }
                                    if (bestName.length > storeDisplayName.length) {
                                        storeDisplayName = bestName
                                        storeDisplayNameStyled = bestNameStyled
                                    }

                                    refreshStoreTextAndPlaceholdersUI()

                                    db.collection("users").document(sId).collection("settings").document(doc.id)
                                        .set(healPayload, SetOptions.merge())
                                    db.collection("users").document(sId).collection("settings").document("business")
                                        .set(healPayload, SetOptions.merge())

                                    val sp = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                                    (healPayload["business_name"] as? String)?.let {
                                        sp.putString("${doc.id}_name", it)
                                        sp.putString("business_name", it)
                                    }
                                    (healPayload["business_name_styled"] as? String)?.let {
                                        sp.putString("${doc.id}_name_styled", it)
                                        sp.putString("business_name_styled", it)
                                    }
                                    (healPayload["business_description"] as? String)?.let {
                                        sp.putString("${doc.id}_description", it)
                                        sp.putString("business_description", it)
                                    }
                                    (healPayload["business_description_styled"] as? String)?.let {
                                        sp.putString("${doc.id}_description_styled", it)
                                        sp.putString("business_description_styled", it)
                                    }
                                    (healPayload["business_address"] as? String)?.let {
                                        sp.putString("${doc.id}_address", it)
                                        sp.putString("business_address", it)
                                    }
                                    (healPayload["business_address_styled"] as? String)?.let {
                                        sp.putString("${doc.id}_address_styled", it)
                                        sp.putString("business_address_styled", it)
                                    }
                                    (healPayload["business_phone"] as? String)?.let {
                                        sp.putString("${doc.id}_phone", it)
                                        sp.putString("business_phone", it)
                                    }
                                    (healPayload["business_owner_name"] as? String)?.let {
                                        sp.putString("${doc.id}_owner_name", it)
                                        sp.putString("business_owner_name", it)
                                    }
                                    (healPayload["business_cover_url"] as? String)?.let {
                                        sp.putString("${doc.id}_cover_url", it)
                                        sp.putString("business_cover_url", it)
                                    }
                                    (healPayload["business_logo_url"] as? String)?.let {
                                        sp.putString("${doc.id}_logo_url", it)
                                        sp.putString("business_logo_url", it)
                                    }
                                    sp.apply()
                                }
                            }
                        } catch (_: Exception) {
                            withContext(Dispatchers.Main) { isMergingSiblingSettings = false }
                        }
                    }
                }

                dismissLoadingOverlay()
            }
    }

    private fun showOwnerMoreOptionsMenu(anchor: View) {
        if (!isOwner || !isEditingStore) return
        val popup = androidx.appcompat.widget.PopupMenu(this, anchor, Gravity.END)
        val previewItem = popup.menu.add(0, 1, 0, "👁️ Vista previa como cliente")
        val promoteItem = popup.menu.add(0, 3, 0, "⭐ Destacar página")
        val statsItem = popup.menu.add(0, 4, 0, "📈 Rendimiento en el Mercado")
        val resetLabel = android.text.SpannableString("Reiniciar página desde cero").apply {
            setSpan(
                android.text.style.ForegroundColorSpan(ContextCompat.getColor(this@StoreProfileActivity, R.color.red_600)),
                0,
                length,
                android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
            )
        }
        val resetItem = popup.menu.add(0, 2, 1, resetLabel)
        popup.setOnMenuItemClickListener { item ->
            when (item.itemId) {
                previewItem.itemId -> {
                    toggleClientPreviewMode()
                    true
                }
                resetItem.itemId -> {
                    confirmAndResetStorePage()
                    true
                }
                promoteItem.itemId -> {
                    com.gomezmart.app.featured.FeaturedPromoteActivity.start(
                        this, businessType, open = com.gomezmart.app.featured.FeaturedPromoteActivity.OPEN_PAGE
                    )
                    true
                }
                statsItem.itemId -> {
                    com.gomezmart.app.featured.FeaturedPromoteActivity.start(
                        this, businessType, tab = com.gomezmart.app.featured.FeaturedPromoteActivity.TAB_STATS
                    )
                    true
                }
                else -> false
            }
        }
        popup.show()
    }

    private fun confirmAndResetStorePage() {
        if (!isOwner) return
        val wasOnline = isStoreOnline
        val dp = resources.displayMetrics.density

        val container = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding((22 * dp).toInt(), (12 * dp).toInt(), (22 * dp).toInt(), (4 * dp).toInt())
        }

        val summaryMessage = buildString {
            append("Esta acción borrará toda la información visual de esta página pública (nombre, logo, portada, descripción, ubicación, contacto, métodos de pago, secciones y configuración) para dejarla como nueva.")
            if (wasOnline) {
                append("\n\nAdemás, tu página dejará de estar publicada en el Mercado hasta que la vuelvas a publicar.")
            }
            append("\n\nTus registros internos del negocio (productos, clientes, préstamos o habitaciones) no se borrarán.")
        }

        val tvMessage = TextView(this).apply {
            text = summaryMessage
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_700))
            textSize = 13.5f
            setLineSpacing(4 * dp, 1f)
        }
        container.addView(tvMessage)

        val cbConfirm = android.widget.CheckBox(this).apply {
            text = tr(R.string.c_entiendo_que_se_borraran_los_datos)
            setTextColor(ContextCompat.getColor(this@StoreProfileActivity, R.color.slate_900))
            textSize = 13f
            layoutParams = LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (14 * dp).toInt()
            }
        }
        container.addView(cbConfirm)

        val dialog = AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_reiniciar_pagina_desde_cero))
            .setView(container)
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .setPositiveButton(tr(R.string.c_reiniciar_pagina)) { _, _ ->
                executeResetStorePage(wasOnline)
            }
            .create()

        dialog.setOnShowListener {
            val positiveBtn = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
            positiveBtn.isEnabled = false
            positiveBtn.setTextColor(ContextCompat.getColor(this, R.color.slate_400))
            cbConfirm.setOnCheckedChangeListener { _, isChecked ->
                positiveBtn.isEnabled = isChecked
                positiveBtn.setTextColor(
                    ContextCompat.getColor(
                        this,
                        if (isChecked) R.color.red_600 else R.color.slate_400
                    )
                )
            }
        }
        dialog.show()
    }

    private fun executeResetStorePage(wasOnline: Boolean) {
        if (!isOwner || storeId.isEmpty()) return
        val docId = (activeSettingsDocId.takeIf { it != "business" } ?: businessType).ifEmpty { "PRODUCTS" }
        val blankLoanConfig = com.gomezmart.app.data.LoanStoreConfig(
            currencyCode = CurrencyManager.getCurrency(this).code
        )
        val blankProductConfig = com.gomezmart.app.data.ProductStoreConfig()
        val resetFields = mutableMapOf<String, Any>(
            "business_type" to docId,
            "business_name" to "",
            "business_name_styled" to "",
            "business_description" to "",
            "business_description_styled" to "",
            "business_address" to "",
            "business_address_styled" to "",
            "business_phone" to "",
            "business_owner_name" to "",
            "business_owner_name_styled" to "",
            "business_logo_url" to "",
            "business_cover_url" to "",
            "business_logo_frame" to "",
            "header_bg_type" to "NONE",
            "header_bg_value" to "",
            "header_bg_overlay" to 0.45,
            "header_text_theme" to "DARK",
            "desc_bg_type" to "NONE",
            "desc_bg_value" to "",
            "desc_bg_overlay" to 0.45,
            "desc_text_theme" to "DARK",
            "latitude" to 0.0,
            "longitude" to 0.0,
            "extraSections" to emptyList<Map<String, Any>>(),
            "paymentMethods" to emptyList<Map<String, Any>>(),
            "is_online" to false,
            "is_online_store" to false,
            "page_reset_at" to System.currentTimeMillis()
        )
        if (docId == "LOANS") {
            resetFields["loan_config"] = blankLoanConfig.toFirestoreMap()
            resetFields["loan_plans"] = emptyList<Map<String, Any>>()
            resetFields["loan_requirements"] = ""
            resetFields["business_category"] = "SERVICIOS FINANCIEROS"
        } else if (docId == "PRODUCTS") {
            resetFields["product_store_config"] = blankProductConfig.toFirestoreMap()
            resetFields["store_promos"] = emptyList<Map<String, Any>>()
            resetFields["business_category"] = "TIENDA DE PRODUCTOS"
        } else if (docId == "HOTEL") {
            resetFields["business_category"] = "HOSPEDAJE / TURISMO"
        }

        val settingsRef = db.collection("users").document(storeId).collection("settings")
        settingsRef.document(docId)
            .set(resetFields, SetOptions.merge())
            .addOnSuccessListener {
                if (activeSettingsDocId == "business" || docId == "PRODUCTS") {
                    if (activeSettingsDocId == "business") {
                        settingsRef.document("business").set(resetFields, SetOptions.merge())
                    }
                    val sp = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
                    listOf(
                        "business_name", "business_name_styled",
                        "business_description", "business_description_styled",
                        "business_address", "business_address_styled",
                        "business_phone", "business_owner_name", "business_owner_name_styled",
                        "business_logo_url", "business_logo_frame", "business_cover_url"
                    ).forEach { sp.remove(it) }
                    sp.putBoolean("is_online_store", false)
                    sp.apply()
                    savePaymentMethodsToCache(emptyList())
                }

                com.gomezmart.app.fragment.BuyerMarketplaceFragment.needsMarketplaceRefresh = true
                if (wasOnline) {
                    val currentUid = auth.currentUser?.uid
                    val currentEmail = auth.currentUser?.email
                    if (!currentUid.isNullOrBlank() && currentUid == storeId) {
                        lifecycleScope.launch {
                            try {
                                com.gomezmart.app.util.AccountRoleResolver.recomputeFromCloudAndPersist(
                                    context = this@StoreProfileActivity,
                                    db = db,
                                    uid = currentUid,
                                    userEmail = currentEmail,
                                    force = true
                                )
                            } catch (_: Exception) {}
                        }
                    }
                }

                lastStoreData = ""
                applyBlankOrDefaultOwnerState()
                Toast.makeText(this, tr(R.string.c_pagina_reiniciada_como_nueva), Toast.LENGTH_SHORT).show()
            }
            .addOnFailureListener {
                Toast.makeText(this, tr(R.string.c_no_se_pudo_reiniciar_la_pagina), Toast.LENGTH_SHORT).show()
            }
    }

    private fun applyBlankOrDefaultOwnerState() {
        val bType = intent.getStringExtra("FORCE_RUBRO") ?: businessType
        businessType = bType
        isStoreOnline = false
        storeDisplayName = ""
        storeDisplayNameStyled = ""
        storeDescription = ""
        storeDescriptionStyled = ""
        storeAddress = ""
        storeAddressStyled = ""
        storePhone = ""
        storeOwnerName = ""
        storeOwnerNameStyled = ""
        storeLogoUrl = null
        storeCoverUrl = null
        storeLogoFrameId = ""
        headerBgType = "NONE"
        headerBgValue = ""
        headerTextTheme = "DARK"
        descBgType = "NONE"
        descBgValue = ""
        descTextTheme = "DARK"
        currentLat = 0.0
        currentLng = 0.0
        extraSections.clear()
        lastRawExtraSections = emptyList()
        paymentMethods.clear()

        if (isOwner && bType.isNotBlank()) {
            val sp = getSharedPreferences("BusinessPrefs", MODE_PRIVATE).edit()
            listOf(
                "name", "name_styled", "description", "description_styled",
                "address", "address_styled", "phone", "owner_name", "owner_name_styled",
                "logo_url", "logo_frame", "cover_url",
                "header_bg_type", "header_bg_value", "desc_bg_type", "desc_bg_value"
            ).forEach { key ->
                sp.remove("${bType}_$key")
            }
            sp.putBoolean("${bType}_is_online", false)
            sp.apply()
            com.gomezmart.app.fragment.BuyerMarketplaceFragment.updateCachedStoreLogoFrame(storeId, bType, "")
            val lower = bType.lowercase(Locale.ROOT)
            runCatching { File(filesDir, "${lower}_logo_live.png").delete() }
            runCatching { File(filesDir, "${lower}_cover_live.png").delete() }
        }

        storeProfileBinding.tvProfileStoreCategory.text = when (bType) {
            "HOTEL" -> "HOSPEDAJE / TURISMO"
            "LOANS" -> "SERVICIOS FINANCIEROS"
            else -> "TIENDA DE PRODUCTOS"
        }
        if (bType == "LOANS") {
            currentLoanConfig = com.gomezmart.app.data.LoanStoreConfig(
                currencyCode = CurrencyManager.getCurrency(this).code
            )
            currentLoanPlans.clear()
        } else if (bType == "PRODUCTS") {
            currentProductConfig = com.gomezmart.app.data.ProductStoreConfig()
            currentStorePromos.clear()
        }
        applyLogoImageUI(null)
        applyCoverImageUI(null)
        updateVerifiedBadgeUI()
        applyHeaderBackgroundUI("NONE", "", 0.45, "DARK")
        applyDescBackgroundUI("NONE", "", 0.45, "DARK")
        updateMapLocation(0.0, 0.0, "")
        renderExtraSections(emptyList())
        refreshStoreTextAndPlaceholdersUI()
        refreshLoanBlocksUI()
        refreshProductBlocksUI()
        renderPublicPaymentMethods()
        updateOwnerPublishButtonUI()
        dismissLoadingOverlay()
    }

    private fun setupLoanSectionController() {
        val blocksRoot = storeProfileBinding.root.findViewById<View>(R.id.includeLoanStoreBlocks) ?: return
        loanSectionController = com.gomezmart.app.view.LoanStoreSectionController(
            context = this,
            rootView = blocksRoot,
            callbacks = object : com.gomezmart.app.view.LoanStoreSectionController.Callbacks {
                override fun onSaveLoanConfig(updatedConfig: com.gomezmart.app.data.LoanStoreConfig) {
                    currentLoanConfig = updatedConfig
                    val fields = mutableMapOf<String, Any>(
                        "loan_config" to updatedConfig.toFirestoreMap(),
                        "loan_requirements" to buildLegacyRequirementsString(updatedConfig)
                    )
                    if (updatedConfig.hideExactAddress) {
                        val zone = updatedConfig.publicZoneLabel.ifBlank { storeAddress.ifBlank { "Zona de cobertura local" } }
                        fields["business_address"] = "Zona de cobertura: $zone"
                        fields["latitude"] = 0.0
                        fields["longitude"] = 0.0
                        storeAddress = "Zona de cobertura: $zone"
                    } else if (updatedConfig.publicZoneLabel.isNotBlank() && storeAddress.isBlank()) {
                        fields["business_address"] = updatedConfig.publicZoneLabel
                        storeAddress = updatedConfig.publicZoneLabel
                    }
                    saveStoreFields(fields) {
                        refreshStoreTextAndPlaceholdersUI()
                        refreshLoanBlocksUI()
                        updateMapLocation(if (updatedConfig.hideExactAddress) 0.0 else currentLat, if (updatedConfig.hideExactAddress) 0.0 else currentLng, storeDisplayName)
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_condiciones_guardadas), Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onSaveLoanPlans(updatedPlans: List<com.gomezmart.app.data.LoanPlan>) {
                    currentLoanPlans.clear()
                    currentLoanPlans.addAll(updatedPlans)
                    saveStoreFields(mapOf("loan_plans" to updatedPlans.map { it.toFirestoreMap() })) {
                        refreshLoanBlocksUI()
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_modalidades_actualizadas), Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onRequestLoan(
                    simulation: com.gomezmart.app.data.LoanSimulationResult?,
                    selectedPlan: com.gomezmart.app.data.LoanPlan?
                ) {
                    openLoanPreRequestSheet()
                }

                override fun onReportLoanStore() {
                    val name = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() }.ifBlank { "Financiera GoMezMart" }
                    com.gomezmart.app.util.ModerationReportHelper.showReportStoreDialog(
                        activity = this@StoreProfileActivity,
                        storeOwnerUid = storeId,
                        storeName = name,
                        businessType = "LOANS"
                    )
                }

                override fun onEditStoreNameRequested() {
                    storeProfileBinding.btnEditNameInline.performClick()
                }

                override fun onEditContactOrAddressRequested() {
                    showInlineAddressOptions()
                }

                override fun onEditLogoRequested() {
                    showImagePickerOptions("LOGO")
                }

                override fun onEditCoverRequested() {
                    showImagePickerOptions("COVER")
                }
            }
        )
        refreshLoanBlocksUI()
    }

    private fun buildLegacyRequirementsString(config: com.gomezmart.app.data.LoanStoreConfig): String {
        val parts = config.requirementChips.map { "• ${com.gomezmart.app.data.LoanStoreConfig.getRequirementLabel(it)}" }.toMutableList()
        if (config.requirementsExtraNote.isNotBlank()) {
            parts.add(config.requirementsExtraNote)
        }
        return parts.joinToString("\n")
    }

    private fun refreshLoanBlocksUI() {
        val isLoans = businessType == "LOANS"
        loanSectionController?.setVisible(isLoans)
        if (!isLoans) return

        storeProfileBinding.tvProfileStoreCategory.text = if (currentLoanConfig.isConditionsConfigured) {
            currentLoanConfig.getEntityBadgeLabel()
        } else {
            "SERVICIOS FINANCIEROS"
        }
        updateLoanAvailabilityStatus(currentLoanConfig)

        if (currentLoanConfig.hideExactAddress) {
            val zone = currentLoanConfig.publicZoneLabel.ifBlank { storeAddress.removePrefix("Zona de cobertura:").trim() }
            if (zone.isNotBlank()) {
                storeProfileBinding.tvProfileStoreAddress.text = tr(R.string.c_zona_de_cobertura_direccion_protegida, zone)
            }
            storeProfileBinding.cardStoreMap.visibility = View.GONE
        }

        loanSectionController?.updateState(
            newConfig = currentLoanConfig,
            newPlans = currentLoanPlans.toList(),
            owner = isOwner,
            editMode = isEditingStore,
            storeName = storeDisplayName,
            storeDesc = storeDescription,
            storePhone = storePhone,
            storeAddress = storeAddress,
            storeLogoUrl = storeLogoUrl,
            storeCoverUrl = storeCoverUrl
        )
    }

    private fun openLoanPreRequestSheet() {
        if (!isOwner && requireLoginForGuest(tr(R.string.c_solicitar_informacion_de_prestamo_2))) return
        val name = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() }.ifBlank { "Servicio Financiero" }
        com.gomezmart.app.dialog.LoanPreRequestBottomSheet.show(
            context = this,
            storeName = name,
            simulation = loanSectionController?.getCurrentSimulation(),
            selectedPlan = loanSectionController?.getSelectedPlan(),
            hasWhatsApp = storePhone.isNotBlank(),
            isPreviewDemo = isOwner,
            onSendViaChat = { msg ->
                openChatWithStoreOwner(storeId, name, msg)
            },
            onSendViaWhatsApp = { msg ->
                if (storePhone.isNotBlank()) {
                    val formatted = CurrencyManager.formatWhatsAppNumber(storePhone, this)
                    val url = "https://api.whatsapp.com/send?phone=$formatted&text=${Uri.encode(msg)}"
                    startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
                }
            }
        )
    }

    private fun setupProductSectionController() {
        val blocksRoot = storeProfileBinding.root.findViewById<View>(R.id.includeProductStoreBlocks) ?: return
        productSectionController = com.gomezmart.app.view.ProductStoreSectionController(
            context = this,
            rootView = blocksRoot,
            callbacks = object : com.gomezmart.app.view.ProductStoreSectionController.Callbacks {
                override fun onSaveProductStoreConfig(updatedConfig: com.gomezmart.app.data.ProductStoreConfig) {
                    currentProductConfig = updatedConfig
                    val fields = mutableMapOf<String, Any>(
                        "product_store_config" to updatedConfig.toFirestoreMap()
                    )
                    if (updatedConfig.isOnlineOnly) {
                        val zone = updatedConfig.deliveryZoneLabel.ifBlank { storeAddress.ifBlank { "Envíos a domicilio" } }
                        fields["business_address"] = "Tienda online · $zone"
                        fields["latitude"] = 0.0
                        fields["longitude"] = 0.0
                        storeAddress = "Tienda online · $zone"
                    }
                    saveStoreFields(fields) {
                        refreshStoreTextAndPlaceholdersUI()
                        refreshProductBlocksUI()
                        updateMapLocation(
                            if (updatedConfig.isOnlineOnly) 0.0 else currentLat,
                            if (updatedConfig.isOnlineOnly) 0.0 else currentLng,
                            storeDisplayName
                        )
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_configuracion_de_tienda_guardada), Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onSaveStorePromos(updatedPromos: List<com.gomezmart.app.data.StorePromoBanner>) {
                    currentStorePromos.clear()
                    currentStorePromos.addAll(updatedPromos)
                    saveStoreFields(mapOf("store_promos" to updatedPromos.map { it.toFirestoreMap() })) {
                        refreshProductBlocksUI()
                        Toast.makeText(this@StoreProfileActivity, tr(R.string.c_promociones_actualizadas), Toast.LENGTH_SHORT).show()
                    }
                }

                override fun onProductClicked(product: MarketplaceProduct) {
                    openProductDetail(product)
                }

                override fun onQuickAddToCart(product: MarketplaceProduct) {
                    quickAddProductToCart(product)
                }

                override fun onOpenFullCatalog(initialCategory: String?) {
                    showCatalogBottomSheetDialog(initialCategory)
                }

                override fun onAddNewProductRequested() {
                    startActivity(Intent(this@StoreProfileActivity, AddProductActivity::class.java))
                }

                override fun onReportProductStore() {
                    val name = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() }.ifBlank { "Tienda GoMezMart" }
                    com.gomezmart.app.util.ModerationReportHelper.showReportStoreDialog(
                        activity = this@StoreProfileActivity,
                        storeOwnerUid = storeId,
                        storeName = name,
                        businessType = "PRODUCTS"
                    )
                }

                override fun onEditStoreNameRequested() {
                    storeProfileBinding.btnEditNameInline.performClick()
                }

                override fun onEditLogoRequested() {
                    showImagePickerOptions("LOGO")
                }

                override fun onEditCoverRequested() {
                    showImagePickerOptions("COVER")
                }
            }
        )
        refreshProductBlocksUI()
    }

    private fun refreshProductBlocksUI() {
        val isProducts = businessType == "PRODUCTS"
        productSectionController?.setVisible(isProducts)
        if (!isProducts) return

        storeProfileBinding.tvProfileStoreCategory.text = if (currentProductConfig.isConfigured && currentProductConfig.businessCategoryLabel.isNotBlank()) {
            currentProductConfig.getEntityBadgeLabel()
        } else {
            "TIENDA DE PRODUCTOS"
        }
        updateProductStoreAvailabilityStatus(currentProductConfig)

        if (currentProductConfig.isOnlineOnly) {
            val zone = currentProductConfig.deliveryZoneLabel.ifBlank { storeAddress.removePrefix("Tienda online ·").trim() }
            if (zone.isNotBlank()) {
                storeProfileBinding.tvProfileStoreAddress.text = tr(R.string.c_tienda_online_cobertura, zone)
            }
            storeProfileBinding.cardStoreMap.visibility = View.GONE
        }

        productSectionController?.updateState(
            storeId = storeId,
            newConfig = currentProductConfig,
            newPromos = currentStorePromos.toList(),
            storeProducts = allStoreProducts.toList(),
            owner = isOwner,
            editMode = isEditingStore,
            storeName = storeDisplayName,
            storeDesc = storeDescription,
            storePhone = storePhone,
            storeAddress = storeAddress,
            storeLogoUrl = storeLogoUrl,
            storeCoverUrl = storeCoverUrl
        )
        refreshInternalOnlyBanner()
    }

    private fun quickAddProductToCart(product: MarketplaceProduct) {
        if (isOwner) {
            com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "agregar tus productos al carrito")
            return
        }
        val enriched = product.copy(
            storeId = storeId,
            storeName = storeDisplayName.ifBlank { storeProfileBinding.tvProfileStoreName.text.toString() },
            storeLogoUrl = storeLogoUrl
        )
        com.gomezmart.app.data.CartManager.addItemFromMarketplace(enriched)
        com.gomezmart.app.data.CartManager.save(this)
        com.gomezmart.app.util.FloatingCartHelper.show(this)
        com.gomezmart.app.util.FloatingCartHelper.updateBadge()
        productSectionController?.refreshFreeShippingProgress()
        Toast.makeText(this, tr(R.string.c_agregado, product.name), Toast.LENGTH_SHORT).show()
    }

    private var loadingLogoAnimator: ObjectAnimator? = null
    private var isFirstLoadDismissed = false
    private var loadingOverlayStartTime: Long = 0L

    private fun showLoadingOverlay() {
        if (!isOwner) {
            storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.GONE
            return
        }
        loadingOverlayStartTime = System.currentTimeMillis()
        isFirstLoadDismissed = false
        storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.VISIBLE
        storeProfileBinding.layoutFullPageLoadingOverlay.alpha = 1f
        storeProfileBinding.pbFullPageLoading.visibility = View.VISIBLE
        storeProfileBinding.btnRetryLoadingEditor.visibility = View.GONE
        if (isSelfVisitorView) {
            storeProfileBinding.tvLoadingTitle.text = tr(R.string.c_abriendo_tu_negocio)
            storeProfileBinding.tvLoadingSubtitle.text = tr(R.string.c_asi_lo_ven_tus_clientes)
        } else {
            storeProfileBinding.tvLoadingTitle.text = tr(R.string.c_cargando_editor_de_negocio_virtual)
            storeProfileBinding.tvLoadingSubtitle.text = tr(R.string.c_sincronizando_secciones_y_datos_con_la)
        }

        val scaleX = PropertyValuesHolder.ofFloat(View.SCALE_X, 1.0f, 1.08f, 1.0f)
        val scaleY = PropertyValuesHolder.ofFloat(View.SCALE_Y, 1.0f, 1.08f, 1.0f)
        loadingLogoAnimator?.cancel()
        loadingLogoAnimator = ObjectAnimator.ofPropertyValuesHolder(storeProfileBinding.cardLoadingLogo, scaleX, scaleY).apply {
            duration = 1400
            repeatCount = ValueAnimator.INFINITE
            repeatMode = ValueAnimator.RESTART
            start()
        }

        storeProfileBinding.btnRetryLoadingEditor.setOnClickListener {
            showLoadingOverlay()
            startStoreListener(storeId, businessType)
        }
    }

    private fun dismissLoadingOverlay() {
        if (!isOwner) {
            storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.GONE
            return
        }
        if (isFirstLoadDismissed) return
        isFirstLoadDismissed = true

        val elapsed = System.currentTimeMillis() - loadingOverlayStartTime
        val remaining = (600L - elapsed).coerceAtLeast(0L)

        lifecycleScope.launch {
            if (remaining > 0L) {
                kotlinx.coroutines.delay(remaining)
            }
            if (isFinishing || isDestroyed) return@launch

            loadingLogoAnimator?.cancel()
            storeProfileBinding.layoutFullPageLoadingOverlay.animate()
                .alpha(0f)
                .setDuration(250)
                .withEndAction {
                    if (!isDestroyed && !isFinishing) {
                        storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.GONE
                    }
                }
                .start()
        }
    }

    private fun showLoadingError(message: String) {
        isFirstLoadDismissed = false
        storeProfileBinding.layoutFullPageLoadingOverlay.visibility = View.VISIBLE
        storeProfileBinding.layoutFullPageLoadingOverlay.alpha = 1f
        storeProfileBinding.pbFullPageLoading.visibility = View.GONE
        storeProfileBinding.btnRetryLoadingEditor.visibility = View.VISIBLE
        storeProfileBinding.tvLoadingTitle.text = tr(R.string.c_sin_conexion_a_internet_2)
        storeProfileBinding.tvLoadingSubtitle.text = message
        loadingLogoAnimator?.cancel()
    }

    private fun applyDynamicTheme(theme: Map<String, Any>) {
        val primary = theme["primaryColor"] as? String ?: "#7C3AED"
        val text = theme["textColor"] as? String ?: "#0F172A"
        val bg = theme["backgroundColor"] as? String ?: "#FFFFFF"
        val font = theme["fontStyle"] as? String ?: "MODERN"
        val decor = theme["decorations"] as? String ?: "CIRCLES"

        try {
            val primaryColor = Color.parseColor(primary)
            val textColor = Color.parseColor(text)
            val bgColor = Color.parseColor(bg)

            storeProfileBinding.nsvStoreProfile.setBackgroundColor(bgColor)
            if (headerBgType == "NONE") {
                storeProfileBinding.tvProfileStoreName.setTextColor(textColor)
            }
            if (descBgType == "NONE") {
                storeProfileBinding.tvProfileStoreDesc.setTextColor(textColor)
            }
            
            val typeface = when(font) {
                "CLASSIC" -> Typeface.SERIF
                "BOLD" -> Typeface.DEFAULT_BOLD
                else -> Typeface.SANS_SERIF
            }
            storeProfileBinding.tvProfileStoreName.typeface = typeface

            if (decor == "CIRCLES" || decor == "MIXED") {
                storeProfileBinding.viewDecor1.visibility = View.VISIBLE
                storeProfileBinding.viewDecor2.visibility = View.VISIBLE
                val circleColor = (primaryColor and 0x00FFFFFF) or 0x0D000000 
                storeProfileBinding.viewDecor1.backgroundTintList = ColorStateList.valueOf(circleColor)
                storeProfileBinding.viewDecor2.backgroundTintList = ColorStateList.valueOf(circleColor)
            } else {
                storeProfileBinding.viewDecor1.visibility = View.GONE
                storeProfileBinding.viewDecor2.visibility = View.GONE
            }
        } catch (e: Exception) {}
    }

    private fun observeViewModel() {
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                launch {
                    viewModel.reviews.collect { reviews ->
                        currentReviewsList = reviews
                        reviewsAdapter.updateData(reviews)
                        val isEmptyReviews = reviews.isEmpty()
                        storeProfileBinding.cardEmptyReviews.visibility = if (isEmptyReviews) View.VISIBLE else View.GONE
                        storeProfileBinding.tvNoReviews.visibility = if (isEmptyReviews) View.VISIBLE else View.GONE
                        if (isEmptyReviews) {
                            when {
                                isOwner -> {
                                    storeProfileBinding.tvNoReviews.text = tr(R.string.c_aun_no_tienes_resenas)
                                    storeProfileBinding.tvNoReviewsSubtitle.text = tr(R.string.c_cuando_tus_clientes_califiquen_tu_negoci)
                                    storeProfileBinding.btnEmptyReviewCta.visibility = View.GONE
                                }
                                isGuestUser() -> {
                                    storeProfileBinding.tvNoReviews.text = tr(R.string.c_se_el_primero_en_calificar_este)
                                    storeProfileBinding.tvNoReviewsSubtitle.text = tr(R.string.c_inicia_sesion_para_compartir_tu_experien)
                                    storeProfileBinding.btnEmptyReviewCta.text = tr(R.string.c_iniciar_sesion_para_calificar)
                                    storeProfileBinding.btnEmptyReviewCta.visibility = View.VISIBLE
                                }
                                else -> {
                                    storeProfileBinding.tvNoReviews.text = tr(R.string.c_se_el_primero_en_calificar_este)
                                    storeProfileBinding.tvNoReviewsSubtitle.text = tr(R.string.c_tu_opinion_ayuda_a_otros_compradores)
                                    storeProfileBinding.btnEmptyReviewCta.text = tr(R.string.c_escribir_resena)
                                    storeProfileBinding.btnEmptyReviewCta.visibility = View.VISIBLE
                                }
                            }
                        }

                        val reviewCount = reviews.size
                        val avgRating = if (reviews.isNotEmpty()) reviews.map { it.rating }.average() else 0.0
                        updateRatingSummaryPill(avgRating, reviewCount)

                        if (isOwner && (reviewCount != cachedReviewCount || kotlin.math.abs(avgRating - cachedAverageRating) > 0.05)) {
                            viewModel.syncStoreRatingToSettings(storeId, activeSettingsDocId, avgRating, reviewCount)
                            cachedAverageRating = kotlin.math.round(avgRating * 10.0) / 10.0
                            cachedReviewCount = reviewCount
                        }

                        val currentUserId = auth.currentUser?.uid
                        myReview = reviews.find { it.userId == currentUserId }

                        if (isGuestUser() || isOwner) {
                            storeProfileBinding.cardAddReview.visibility = View.GONE
                        } else if (myReview != null) {
                            storeProfileBinding.cardAddReview.visibility = View.GONE
                        } else {
                            storeProfileBinding.cardAddReview.visibility = View.VISIBLE
                            storeProfileBinding.btnSubmitReview.text = tr(R.string.c_publicar_calificacion)
                        }
                    }
                }
                launch {
                    viewModel.followers.collect { followers ->
                        currentFollowersList = followers
                        val count = followers.size
                        updateFollowersSummaryPill(count)

                        followersSheetAdapter?.updateData(followers)
                        followersSheetCountView?.text = if (count == 1) "1 seguidor" else "$count seguidores"
                        followersSheetEmptyView?.visibility = if (followers.isEmpty()) View.VISIBLE else View.GONE
                        followersSheetRecyclerView?.visibility = if (followers.isEmpty()) View.GONE else View.VISIBLE

                        if (pendingOpenFollowersSheet) {
                            pendingOpenFollowersSheet = false
                            showFollowersBottomSheetDialog()
                        }

                        if (isOwner && count != cachedFollowersCount) {
                            viewModel.syncStoreFollowersToSettings(storeId, activeSettingsDocId, count)
                            cachedFollowersCount = count
                        }
                    }
                }
                launch {
                    viewModel.isFollowing.collect { isFollowing ->
                        isFollowingStore = isFollowing
                        updateFollowButtonState()
                    }
                }
                launch {
                    viewModel.isFollowActionInFlight.collect { inFlight ->
                        isFollowActionInFlight = inFlight
                        storeProfileBinding.btnFollowStore.isEnabled = !inFlight
                    }
                }
            }
        }
    }

    private fun startReviewsListener(sId: String) {
        viewModel.startReviewsListener(sId)
    }

    private fun updateRatingSummaryPill(avgRating: Double, reviewCount: Int) {
        if (reviewCount > 0) {
            val formattedAvg = String.format(Locale.US, "%.1f", avgRating)
            storeProfileBinding.tvStoreAverageRatingPill.text = "★ $formattedAvg ($reviewCount)"
            storeProfileBinding.tvReviewsSectionTitle.text = tr(R.string.c_resenas_y_comentarios, reviewCount)
        } else {
            storeProfileBinding.tvStoreAverageRatingPill.text = tr(R.string.c_se_el_primero_en_calificar)
            storeProfileBinding.tvReviewsSectionTitle.text = tr(R.string.c_resenas_y_comentarios_2)
        }
    }

    private var isCatalogButtonHidden = false

    private fun setupScrollAnimationForCatalogButton() {
        storeProfileBinding.nsvStoreProfile.setOnScrollChangeListener { _, _, scrollY, _, _ ->
            val reviewsTop = storeProfileBinding.tvReviewsSectionTitle.top
            val nsvHeight = storeProfileBinding.nsvStoreProfile.height
            val scrollThreshold = reviewsTop - (nsvHeight * 0.7f)

            if (scrollY >= scrollThreshold && reviewsTop > 0) {
                if (!isCatalogButtonHidden) {
                    isCatalogButtonHidden = true
                    val slideDistance = (storeProfileBinding.layoutBottomActionBar.width.coerceAtLeast(300) + 150).toFloat()
                    storeProfileBinding.layoutBottomActionBar.animate()
                        .translationX(slideDistance)
                        .alpha(0f)
                        .setDuration(300)
                        .start()
                }
            } else {
                if (isCatalogButtonHidden) {
                    isCatalogButtonHidden = false
                    storeProfileBinding.layoutBottomActionBar.animate()
                        .translationX(0f)
                        .alpha(1f)
                        .setDuration(300)
                        .start()
                }
            }
        }
    }

    private fun submitReview() {
        if (requireLoginForGuest(tr(R.string.c_calificar_esta_tienda))) return
        if (isOwner) {
            com.gomezmart.app.util.OwnBusinessGuard.notifyBlocked(this, "calificar tu propio negocio")
            return
        }
        val user = auth.currentUser ?: return
        val comment = storeProfileBinding.etNewReviewComment.text.toString().trim()
        val rating = storeProfileBinding.rbNewReview.rating.toInt().coerceIn(1, 5)

        val reviewId = user.uid
        val review = StoreReview(
            id = reviewId,
            userId = user.uid,
            userName = user.displayName ?: "Usuario GoMezMart",
            userPhotoUrl = user.photoUrl?.toString(),
            comment = comment,
            rating = rating,
            timestamp = System.currentTimeMillis()
        )

        viewModel.submitReview(
            storeId = storeId,
            review = review,
            settingsDocId = activeSettingsDocId,
            onSuccess = {
                Toast.makeText(this, tr(R.string.c_calificacion_guardada_2), Toast.LENGTH_SHORT).show()
                storeProfileBinding.etNewReviewComment.setText("")
                storeProfileBinding.rbNewReview.rating = 5f
                storeProfileBinding.cardAddReview.visibility = View.GONE
            },
            onError = { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun startEditReview(review: StoreReview) {
        if (requireLoginForGuest(tr(R.string.c_editar_tu_calificacion))) return
        storeProfileBinding.etNewReviewComment.setText(review.comment)
        storeProfileBinding.rbNewReview.rating = review.rating.toFloat()
        storeProfileBinding.cardAddReview.visibility = View.VISIBLE
        storeProfileBinding.btnSubmitReview.text = tr(R.string.c_actualizar_calificacion)

        storeProfileBinding.nsvStoreProfile.smoothScrollTo(0, storeProfileBinding.cardAddReview.top)
    }

    private fun startFollowersListener(sId: String) {
        viewModel.startFollowersListener(sId, auth.currentUser?.uid)
    }

    private fun updateFollowersSummaryPill(count: Int) {
        val label = if (count == 1) "seguidor" else "seguidores"
        storeProfileBinding.tvStoreFollowersPill.text = "👥 $count $label"
    }

    private fun updateFollowButtonState() {
        val btn = storeProfileBinding.btnFollowStore
        if (isFollowingStore) {
            btn.text = tr(R.string.c_siguiendo_2)
            btn.setTextColor(ContextCompat.getColor(this, R.color.emerald_700))
            btn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.emerald_50))
            btn.strokeWidth = (1 * resources.displayMetrics.density).toInt()
            btn.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.emerald_600))
        } else {
            btn.text = tr(R.string.c_seguir)
            btn.setTextColor(ContextCompat.getColor(this, R.color.white))
            btn.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
            btn.strokeWidth = 0
        }
    }

    private fun toggleFollowStore() {
        if (requireLoginForGuest(tr(R.string.c_seguir_esta_tienda_y_recibir_sus))) return
        if (isOwner || storeId.isBlank()) return
        val user = auth.currentUser ?: return
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val resolvedName = appPrefs.getString("user_full_name", null)
            ?.takeIf { it.isNotBlank() }
            ?: user.displayName.orEmpty()
        val resolvedPhoto = appPrefs.getString("user_photo_url", null)
            ?.takeIf { it.isNotBlank() }
            ?: user.photoUrl?.toString()

        viewModel.toggleFollowStore(
            buyerUid = user.uid,
            buyerDisplayName = resolvedName,
            buyerPhotoUrl = resolvedPhoto,
            storeId = storeId,
            storeName = storeDisplayName,
            storeLogoUrl = storeLogoUrl,
            businessType = businessType,
            settingsDocId = activeSettingsDocId,
            onSuccess = { following ->
                val msg = if (following) "Ahora sigues a $storeDisplayName 🔔" else "Dejaste de seguir a $storeDisplayName"
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            },
            onError = { msg ->
                Toast.makeText(this, msg, Toast.LENGTH_SHORT).show()
            }
        )
    }

    private fun showFollowersBottomSheetDialog() {
        if (isFinishing || isDestroyed) return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_store_followers, null)
        dialog.setContentView(view)

        val tvTitle = view.findViewById<TextView>(R.id.tvFollowersDialogTitle)
        val tvCount = view.findViewById<TextView>(R.id.tvFollowersDialogCount)
        val btnClose = view.findViewById<ImageButton>(R.id.btnCloseFollowers)
        val etSearch = view.findViewById<EditText>(R.id.etSearchFollowers)
        val rvFollowers = view.findViewById<RecyclerView>(R.id.rvStoreFollowers)
        val tvEmpty = view.findViewById<TextView>(R.id.tvEmptyFollowers)

        tvTitle.text = tr(R.string.c_lista_de_seguidores)
        val total = currentFollowersList.size
        tvCount.text = if (total == 1) "1 seguidor" else "$total seguidores"

        val adapter = StoreFollowersAdapter()
        rvFollowers.layoutManager = LinearLayoutManager(this)
        rvFollowers.adapter = adapter
        adapter.updateData(currentFollowersList)

        followersSheetAdapter = adapter
        followersSheetCountView = tvCount
        followersSheetEmptyView = tvEmpty
        followersSheetRecyclerView = rvFollowers

        tvEmpty.visibility = if (currentFollowersList.isEmpty()) View.VISIBLE else View.GONE
        rvFollowers.visibility = if (currentFollowersList.isEmpty()) View.GONE else View.VISIBLE

        etSearch.addTextChangedListener { editable ->
            val q = editable.toString().trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) {
                currentFollowersList
            } else {
                currentFollowersList.filter { it.name.lowercase(Locale.getDefault()).contains(q) }
            }
            adapter.updateData(filtered)
            tvEmpty.visibility = if (filtered.isEmpty()) View.VISIBLE else View.GONE
            rvFollowers.visibility = if (filtered.isEmpty()) View.GONE else View.VISIBLE
        }

        btnClose.setOnClickListener { dialog.dismiss() }
        dialog.setOnDismissListener {
            followersSheetAdapter = null
            followersSheetCountView = null
            followersSheetEmptyView = null
            followersSheetRecyclerView = null
        }
        dialog.show()
    }

    private fun setupStoreUpdatesRecyclerView() {
        storeUpdatesAdapter = StoreUpdatesAdapter(
            fallbackStoreName = storeDisplayName,
            fallbackStoreLogoUrl = storeLogoUrl
        ) { update ->
            if (!update.productId.isNullOrBlank()) {
                val matched = allStoreProducts.firstOrNull { it.id == update.productId }
                if (matched != null) {
                    openProductDetail(matched)
                    return@StoreUpdatesAdapter
                }
            }
            if (update.message.isNotBlank()) {
                AlertDialog.Builder(this)
                    .setTitle(update.title.ifBlank { storeDisplayName })
                    .setMessage(update.message)
                    .setPositiveButton(tr(R.string.c_cerrar), null)
                    .show()
            }
        }
    }

    private fun startUpdatesListener(sId: String) {
    }

    private fun showPublishStoreUpdateDialog() {
        if (isFinishing || isDestroyed || !isOwner) return
        val dialog = BottomSheetDialog(this)
        val view = LayoutInflater.from(this).inflate(R.layout.dialog_publish_store_update, null)
        dialog.setContentView(view)

        val cgType = view.findViewById<com.google.android.material.chip.ChipGroup>(R.id.cgUpdateType)
        val etTitle = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etUpdateTitle)
        val etMessage = view.findViewById<com.google.android.material.textfield.TextInputEditText>(R.id.etUpdateMessage)
        val btnConfirm = view.findViewById<com.google.android.material.button.MaterialButton>(R.id.btnPublishStoreUpdateConfirm)

        btnConfirm.setOnClickListener {
            val title = etTitle.text?.toString()?.trim().orEmpty()
            val message = etMessage.text?.toString()?.trim().orEmpty()
            if (title.isEmpty()) {
                etTitle.error = tr(R.string.c_ingresa_un_titulo_para_la_novedad)
                return@setOnClickListener
            }
            val type = if (cgType.checkedChipId == R.id.chipTypePromo) "PROMO" else "ANNOUNCEMENT"
            btnConfirm.isEnabled = false
            btnConfirm.text = tr(R.string.c_publicando)

            lifecycleScope.launch {
                val res = SocialRepository.publishStoreUpdate(
                    db = db,
                    storeId = storeId,
                    storeName = storeDisplayName,
                    storeLogoUrl = storeLogoUrl,
                    storeType = businessType,
                    type = type,
                    title = title,
                    message = message
                )
                res.onSuccess {
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_novedad_publicada_para_tus_seguidores), Toast.LENGTH_SHORT).show()
                    dialog.dismiss()
                }.onFailure {
                    btnConfirm.isEnabled = true
                    btnConfirm.text = tr(R.string.c_publicar_novedad)
                    Toast.makeText(this@StoreProfileActivity, tr(R.string.c_error_al_publicar_novedad), Toast.LENGTH_SHORT).show()
                }
            }
        }
        dialog.show()
    }

    override fun onResume() {
        super.onResume()
        storeMapView?.onResume()
        if (isPaymentMarqueeActive && paymentMarqueeSingleWidth > 0) {
            startPaymentMarquee()
        }
    }

    override fun onPause() {
        stopPaymentMarquee()
        hotelStatusPulseAnimator?.cancel()
        loadingLogoAnimator?.cancel()
        clearCarouselHandlers()
        storeMapView?.onPause()
        super.onPause()
    }

    override fun onDestroy() {
        super.onDestroy()
        stopPaymentMarquee()
        hotelStatusPulseAnimator?.cancel()
        clearCarouselHandlers()
        mapInitJob?.cancel()
        storeMapView?.onDetach()
        storeMapView = null
        billingManager?.destroy()
        billingManager = null
        storeRegistration?.remove()
        ownerIdentityRegistration?.remove()
        productsRegistration?.remove()
        updatesRegistration?.remove()
    }
}
