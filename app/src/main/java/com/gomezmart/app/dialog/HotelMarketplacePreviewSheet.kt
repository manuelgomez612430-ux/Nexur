package com.gomezmart.app.dialog

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.util.Base64
import android.view.LayoutInflater
import android.view.View
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.fragment.app.FragmentActivity
import androidx.lifecycle.lifecycleScope
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.DiskCacheStrategy
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.ChatActivity
import com.gomezmart.app.R
import com.gomezmart.app.StoreProfileActivity
import com.gomezmart.app.data.HotelRoomEntity
import com.gomezmart.app.data.HotelRoomTypeEntity
import com.gomezmart.app.data.MarketplaceProduct
import com.gomezmart.app.databinding.BottomSheetHotelPreviewBinding
import com.gomezmart.app.util.CurrencyManager
import com.gomezmart.app.util.HotelMarketplaceHelper
import com.gomezmart.app.util.OwnBusinessGuard
import com.gomezmart.app.util.ProductMarketplacePolicy
import com.gomezmart.app.util.UserPlanVisualHelper
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.lang.ref.WeakReference
import java.util.Locale
import java.util.concurrent.ConcurrentHashMap
import com.gomezmart.app.util.tr

/**
 * Vista previa rápida y minimalista de un hospedaje desde el Mercado:
 * - Muestra portada (o degradado elegante si aún no subió portada), logo con aro de plan e insignia oficial.
 * - Muestra hasta 2 tipos de habitación lado a lado (con foto referencial si existe, o formato compacto
 *   minimalista si las habitaciones aún no tienen fotos).
 * - Ofrece exactamente 3 acciones: Ver página, Consultar (chat) y Cerrar.
 */
object HotelMarketplacePreviewSheet {

    data class HotelMedia(
        val logoUrl: String = "",
        val coverUrl: String = ""
    )

    private var activeDialogRef: WeakReference<BottomSheetDialog>? = null
    private val mediaCache = ConcurrentHashMap<String, HotelMedia>()

    fun getCachedMedia(storeId: String): HotelMedia? = mediaCache[storeId]

    /**
     * Carga robusta de imágenes para tarjetas y vista previa de hospedajes:
     * soporta URLs HTTP(S), Data URIs Base64 (`data:image/...`), Base64 directo y archivos locales,
     * aplicando el fallback exacto indicado (`bg_hotel_cover_fallback` para portadas o `gomezmart_icon` para logos).
     */
    fun loadImageSmart(
        context: Context,
        rawUrl: String?,
        imageView: ImageView,
        fallbackRes: Int,
        progressBar: View? = null
    ) {
        val url = rawUrl?.trim().orEmpty()
        if (url.isEmpty()) {
            progressBar?.visibility = View.GONE
            imageView.setImageResource(fallbackRes)
            return
        }

        progressBar?.visibility = View.VISIBLE

        val rawBase64 = when {
            url.startsWith("data:image/", ignoreCase = true) && url.contains(",") -> url.substringAfter(",")
            url.length > 200 && !url.startsWith("http", ignoreCase = true) &&
                !url.startsWith("/") && !url.startsWith("file://", ignoreCase = true) -> url
            else -> null
        }

        val model: Any = when {
            rawBase64 != null -> runCatching { Base64.decode(rawBase64, Base64.DEFAULT) }.getOrElse { url }
            url.startsWith("/") || url.startsWith("file://", ignoreCase = true) -> {
                val f = File(url.removePrefix("file://"))
                if (f.exists()) f else url
            }
            else -> url
        }

        Glide.with(context)
            .load(model)
            .diskCacheStrategy(DiskCacheStrategy.ALL)
            .centerCrop()
            .placeholder(fallbackRes)
            .error(fallbackRes)
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean
                ): Boolean {
                    progressBar?.visibility = View.GONE
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    progressBar?.visibility = View.GONE
                    return false
                }
            })
            .into(imageView)
    }

    /**
     * Resuelve y cachea logo + portada reales del hospedaje desde `users/{storeId}/settings/HOTEL`
     * (y documentos hermanos de `settings` si alguno faltara, igual que `StoreProfileActivity`).
     */
    fun resolveHotelMediaAsync(
        scope: CoroutineScope,
        storeId: String,
        onResolved: (HotelMedia) -> Unit
    ) {
        if (storeId.isBlank() || storeId == "local") return
        val cached = mediaCache[storeId]
        if (cached != null && (cached.logoUrl.isNotBlank() || cached.coverUrl.isNotBlank())) {
            onResolved(cached)
            return
        }
        scope.launch {
            val resolved = withContext(Dispatchers.IO) { fetchHotelMediaFromFirestore(storeId) }
            if (resolved.logoUrl.isNotBlank() || resolved.coverUrl.isNotBlank()) {
                onResolved(resolved)
            }
        }
    }

    private suspend fun fetchHotelMediaFromFirestore(storeId: String): HotelMedia {
        val existing = mediaCache[storeId]
        if (existing != null && existing.logoUrl.isNotBlank() && existing.coverUrl.isNotBlank()) {
            return existing
        }
        val db = FirebaseFirestore.getInstance()
        var logo = existing?.logoUrl.orEmpty()
        var cover = existing?.coverUrl.orEmpty()

        val hotelDoc = runCatching {
            db.collection("users").document(storeId)
                .collection("settings").document("HOTEL")
                .get()
                .await()
        }.getOrNull()

        if (hotelDoc != null && hotelDoc.exists()) {
            if (logo.isBlank()) logo = extractLogoFromDoc(hotelDoc)
            if (cover.isBlank()) cover = extractCoverFromDoc(hotelDoc)
        }

        // Respaldo en documentos hermanos de `settings` (mismo criterio que StoreProfileActivity)
        if (logo.isBlank() || cover.isBlank()) {
            val siblingDocs = runCatching {
                db.collection("users").document(storeId)
                    .collection("settings")
                    .get()
                    .await()
                    .documents
            }.getOrDefault(emptyList())
            for (doc in siblingDocs) {
                if (logo.isBlank()) logo = extractLogoFromDoc(doc)
                if (cover.isBlank()) cover = extractCoverFromDoc(doc)
                if (logo.isNotBlank() && cover.isNotBlank()) break
            }
        }

        val result = HotelMedia(logoUrl = logo, coverUrl = cover)
        mediaCache[storeId] = result
        return result
    }

    private fun extractLogoFromDoc(doc: DocumentSnapshot): String {
        val fields = listOf("business_logo_url", "HOTEL_logo_url", "logoUrl", "businessLogoUrl")
        for (field in fields) {
            val v = doc.getString(field)?.trim().orEmpty()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    private fun extractCoverFromDoc(doc: DocumentSnapshot): String {
        val fields = listOf("business_cover_url", "HOTEL_cover_url", "coverUrl", "businessCoverUrl")
        for (field in fields) {
            val v = doc.getString(field)?.trim().orEmpty()
            if (v.isNotEmpty()) return v
        }
        return ""
    }

    fun show(
        activity: FragmentActivity,
        hotelCard: MarketplaceProduct,
        roomTypes: List<MarketplaceProduct>
    ) {
        if (activity.isFinishing || activity.isDestroyed) return

        activeDialogRef?.get()?.let { if (it.isShowing) it.dismiss() }

        val b = BottomSheetHotelPreviewBinding.inflate(LayoutInflater.from(activity))
        val dialog = BottomSheetDialog(activity).apply {
            setContentView(b.root)
            setOnShowListener {
                val sheet = findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
                sheet?.setBackgroundColor(Color.TRANSPARENT)
            }
            behavior.state = BottomSheetBehavior.STATE_EXPANDED
            behavior.skipCollapsed = true
        }
        activeDialogRef = WeakReference(dialog)

        val hotelName = hotelCard.name.ifBlank { hotelCard.storeName.ifBlank { "Hospedaje" } }
        val cachedMedia = mediaCache[hotelCard.storeId]

        // 1. Portada de fondo (soporta HTTP, Data URI, Base64 y fallback a caché/Firestore)
        val initialCover = hotelCard.photoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: hotelCard.resolvedPhotoUrls().firstOrNull()
            ?: cachedMedia?.coverUrl?.takeIf { it.isNotBlank() }
            ?: roomTypes.firstNotNullOfOrNull { it.resolvedPhotoUrls().firstOrNull() }

        if (!initialCover.isNullOrBlank()) {
            b.ivPreviewHotelCover.visibility = View.VISIBLE
            loadImageSmart(
                context = activity,
                rawUrl = initialCover,
                imageView = b.ivPreviewHotelCover,
                fallbackRes = R.drawable.bg_hotel_cover_fallback
            )
        } else {
            b.ivPreviewHotelCover.visibility = View.GONE
        }

        // 2. Logo + aro según plan + insignia oficial (sin filtrar por http)
        val initialLogo = hotelCard.storeLogoUrl?.trim()?.takeIf { it.isNotEmpty() }
            ?: cachedMedia?.logoUrl?.takeIf { it.isNotBlank() }

        loadImageSmart(
            context = activity,
            rawUrl = initialLogo,
            imageView = b.ivPreviewHotelLogo,
            fallbackRes = R.drawable.gomezmart_icon
        )

        val planTier = UserPlanVisualHelper.resolveEffectivePlanTier(
            publicPlanTier = hotelCard.storePlanTier,
            publicPlanExpiresAt = hotelCard.storePlanExpiresAt
        )
        UserPlanVisualHelper.applyAvatarRing(
            avatarCard = b.cardPreviewLogo,
            planTier = planTier,
            size = UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
            outerGoldRingView = b.viewPreviewPlanRing
        )
        UserPlanVisualHelper.applyVerifiedBadge(b.ivPreviewVerifiedBadge, hotelCard.isStoreVerified)

        // Si falta el logo o la portada real, hidratarlos de inmediato desde `users/{id}/settings/HOTEL`
        if ((initialLogo.isNullOrBlank() || initialCover.isNullOrBlank()) && hotelCard.storeId.isNotBlank()) {
            resolveHotelMediaAsync(activity.lifecycleScope, hotelCard.storeId) { media ->
                if (activity.isFinishing || activity.isDestroyed || !dialog.isShowing) return@resolveHotelMediaAsync
                if (initialLogo.isNullOrBlank() && media.logoUrl.isNotBlank()) {
                    loadImageSmart(
                        context = activity,
                        rawUrl = media.logoUrl,
                        imageView = b.ivPreviewHotelLogo,
                        fallbackRes = R.drawable.gomezmart_icon
                    )
                }
                if (initialCover.isNullOrBlank() && media.coverUrl.isNotBlank()) {
                    b.ivPreviewHotelCover.visibility = View.VISIBLE
                    loadImageSmart(
                        context = activity,
                        rawUrl = media.coverUrl,
                        imageView = b.ivPreviewHotelCover,
                        fallbackRes = R.drawable.bg_hotel_cover_fallback
                    )
                }
            }
        }

        // 3. Nombre + estado + calificación opcional
        b.tvPreviewHotelName.text = hotelName
        bindAvailabilityHeader(activity, b, hotelCard.isAvailable)
        if (hotelCard.reviewCount > 0) {
            b.tvPreviewHotelRating.visibility = View.VISIBLE
            b.tvPreviewHotelRating.text = "· ★ ${String.format(Locale.US, "%.1f", hotelCard.averageRating)} (${hotelCard.reviewCount})"
        } else {
            b.tvPreviewHotelRating.visibility = View.GONE
        }

        // Acción reutilizable para abrir la página completa del hospedaje
        val openStorePage: () -> Unit = {
            dialog.dismiss()
            val intent = Intent(activity, StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", hotelCard.storeId)
                putExtra("STORE_NAME", hotelName)
                putExtra("FORCE_RUBRO", "HOTEL")
            }
            if (activity is BaseActivity) {
                activity.startActivityWithFade(intent)
            } else {
                activity.startActivity(intent)
            }
        }

        // 4. Tipos de habitación lado a lado (máximo 2; si no vinieron precargados, los lee de Firestore)
        if (roomTypes.isNotEmpty()) {
            bindRoomTypes(activity, b, roomTypes, openStorePage)
        } else {
            b.tvPreviewRoomsLabel.visibility = View.VISIBLE
            b.pbPreviewRoomsLoading.visibility = View.VISIBLE
            b.layoutPreviewRoomsRow.visibility = View.GONE
            b.tvPreviewRoomsHint.visibility = View.GONE
            loadFallbackRoomTypes(activity, dialog, b, hotelCard.storeId, openStorePage)
        }

        // 5. Botones: Ver página, Consultar (chat) y Cerrar
        b.btnPreviewViewPage.setOnClickListener { openStorePage() }
        b.btnPreviewChat.setOnClickListener {
            openHotelChat(activity, dialog, hotelCard.storeId, hotelName)
        }
        b.btnPreviewClose.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    private fun bindAvailabilityHeader(
        activity: FragmentActivity,
        b: BottomSheetHotelPreviewBinding,
        isAvailable: Boolean
    ) {
        val dotColor = ContextCompat.getColor(
            activity,
            if (isAvailable) R.color.emerald_500 else R.color.slate_400
        )
        b.viewPreviewStatusDot.background = GradientDrawable().apply {
            shape = GradientDrawable.OVAL
            setColor(dotColor)
        }
        b.tvPreviewHotelStatus.text = if (isAvailable) "Disponible" else "Sin disponibilidad"
        b.tvPreviewHotelStatus.setTextColor(
            ContextCompat.getColor(
                activity,
                if (isAvailable) R.color.emerald_700 else R.color.slate_500
            )
        )
    }

    private fun bindRoomTypes(
        activity: FragmentActivity,
        b: BottomSheetHotelPreviewBinding,
        roomTypes: List<MarketplaceProduct>,
        onRoomCardClick: () -> Unit
    ) {
        b.pbPreviewRoomsLoading.visibility = View.GONE
        val selection = HotelMarketplaceHelper.selectPreviewRoomTypes(roomTypes)
        val displayed = selection.displayedTypes

        if (displayed.isEmpty()) {
            b.tvPreviewRoomsLabel.visibility = View.GONE
            b.layoutPreviewRoomsRow.visibility = View.GONE
            b.tvPreviewRoomsHint.visibility = View.VISIBLE
            b.tvPreviewRoomsHint.text = HotelMarketplaceHelper.buildPreviewHintText(0, 0)
            return
        }

        val anyHasPhoto = displayed.any { !it.resolvedPhotoUrls().firstOrNull().isNullOrBlank() }

        b.tvPreviewRoomsLabel.visibility = View.VISIBLE
        b.layoutPreviewRoomsRow.visibility = View.VISIBLE

        bindSingleRoomCard(
            activity = activity,
            card = b.cardRoomType1,
            photoHost = b.layoutRoomPhotoHost1,
            ivPhoto = b.ivRoomPhoto1,
            photoPlaceholder = b.layoutRoomPhotoPlaceholder1,
            tvName = b.tvRoomName1,
            tvPrice = b.tvRoomPrice1,
            room = displayed[0],
            showPhotoArea = anyHasPhoto,
            onClick = onRoomCardClick
        )

        if (displayed.size >= 2) {
            b.spaceBetweenRooms.visibility = View.VISIBLE
            bindSingleRoomCard(
                activity = activity,
                card = b.cardRoomType2,
                photoHost = b.layoutRoomPhotoHost2,
                ivPhoto = b.ivRoomPhoto2,
                photoPlaceholder = b.layoutRoomPhotoPlaceholder2,
                tvName = b.tvRoomName2,
                tvPrice = b.tvRoomPrice2,
                room = displayed[1],
                showPhotoArea = anyHasPhoto,
                onClick = onRoomCardClick
            )
        } else {
            b.spaceBetweenRooms.visibility = View.GONE
            b.cardRoomType2.visibility = View.GONE
        }

        b.tvPreviewRoomsHint.visibility = View.VISIBLE
        b.tvPreviewRoomsHint.text = HotelMarketplaceHelper.buildPreviewHintText(
            totalTypesCount = selection.totalCount,
            remainingCount = selection.remainingCount
        )
    }

    private fun bindSingleRoomCard(
        activity: FragmentActivity,
        card: View,
        photoHost: View,
        ivPhoto: ImageView,
        photoPlaceholder: View,
        tvName: TextView,
        tvPrice: TextView,
        room: MarketplaceProduct,
        showPhotoArea: Boolean,
        onClick: () -> Unit
    ) {
        card.visibility = View.VISIBLE
        tvName.text = room.name.ifBlank { "Habitación" }

        if (room.price > 0.0) {
            val formatted = CurrencyManager.format(room.price, activity)
            tvPrice.visibility = View.VISIBLE
            tvPrice.text = if (room.priceFrom) "Desde $formatted / noche" else "$formatted / noche"
        } else {
            tvPrice.visibility = View.VISIBLE
            tvPrice.text = tr(R.string.c_consultar_precio)
        }

        val photoUrl = room.resolvedPhotoUrls().firstOrNull()
        if (!showPhotoArea) {
            photoHost.visibility = View.GONE
        } else {
            photoHost.visibility = View.VISIBLE
            if (!photoUrl.isNullOrBlank()) {
                ivPhoto.visibility = View.VISIBLE
                photoPlaceholder.visibility = View.GONE
                loadImageSmart(
                    context = activity,
                    rawUrl = photoUrl,
                    imageView = ivPhoto,
                    fallbackRes = R.color.slate_100
                )
            } else {
                ivPhoto.visibility = View.GONE
                photoPlaceholder.visibility = View.VISIBLE
            }
        }

        card.setOnClickListener { onClick() }
    }

    /**
     * Carga los tipos de habitación directamente desde `users/{storeId}/hotel_rooms`
     * y `users/{storeId}/settings/HOTEL` (funciona aunque el negocio no haya subido fotos todavía),
     * con respaldo en `marketplace_products`.
     */
    private fun loadFallbackRoomTypes(
        activity: FragmentActivity,
        dialog: BottomSheetDialog,
        b: BottomSheetHotelPreviewBinding,
        storeId: String,
        onRoomCardClick: () -> Unit
    ) {
        if (storeId.isBlank()) {
            bindRoomTypes(activity, b, emptyList(), onRoomCardClick)
            return
        }
        activity.lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                val db = FirebaseFirestore.getInstance()
                val directTypes = runCatching {
                    coroutineScope {
                        val roomsJob = async {
                            runCatching {
                                db.collection("users").document(storeId)
                                    .collection("hotel_rooms")
                                    .limit(80)
                                    .get()
                                    .await()
                                    .documents
                                    .mapNotNull { doc ->
                                        if (doc.getBoolean("isDeleted") == true) return@mapNotNull null
                                        runCatching { doc.toObject(HotelRoomEntity::class.java) }.getOrNull()
                                    }
                            }.getOrDefault(emptyList())
                        }
                        val settingsJob = async {
                            runCatching {
                                val snap = db.collection("users").document(storeId)
                                    .collection("settings").document("HOTEL")
                                    .get()
                                    .await()
                                if (snap.exists()) {
                                    val foundLogo = extractLogoFromDoc(snap)
                                    val foundCover = extractCoverFromDoc(snap)
                                    if (foundLogo.isNotBlank() || foundCover.isNotBlank()) {
                                        val prev = mediaCache[storeId]
                                        mediaCache[storeId] = HotelMedia(
                                            logoUrl = foundLogo.ifBlank { prev?.logoUrl.orEmpty() },
                                            coverUrl = foundCover.ifBlank { prev?.coverUrl.orEmpty() }
                                        )
                                    }
                                }
                                @Suppress("UNCHECKED_CAST")
                                val rawMap = snap.get("hotel_room_types") as? Map<String, Any?> ?: return@runCatching emptyList()
                                rawMap.mapNotNull { (id, raw) ->
                                    val m = raw as? Map<*, *> ?: return@mapNotNull null
                                    if (m["isDeleted"] == true) return@mapNotNull null
                                    val name = (m["name"] as? String)?.trim().orEmpty()
                                    if (name.isBlank()) return@mapNotNull null
                                    HotelRoomTypeEntity(
                                        id = id,
                                        name = name,
                                        baseRate = (m["baseRate"] as? Number)?.toDouble() ?: 0.0,
                                        isDeleted = false
                                    )
                                }
                            }.getOrDefault(emptyList())
                        }
                        HotelMarketplaceHelper.aggregateRoomTypesFromRooms(
                            storeId = storeId,
                            rooms = roomsJob.await(),
                            configuredTypes = settingsJob.await()
                        )
                    }
                }.getOrDefault(emptyList())

                if (directTypes.isNotEmpty()) {
                    directTypes
                } else {
                    runCatching {
                        val snap = db.collection("marketplace_products")
                            .whereEqualTo("ownerUid", storeId)
                            .whereEqualTo("sourceCollection", "hotel_room_types")
                            .limit(10)
                            .get()
                            .await()
                        snap.documents.mapNotNull { doc ->
                            val name = doc.getString("nombre")?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                            val photos = ProductMarketplacePolicy.extractPhotoUrlsFromDocument(doc)
                            MarketplaceProduct(
                                id = doc.getString("productId").orEmpty().ifBlank { doc.id },
                                name = name,
                                category = name,
                                price = doc.getDouble("precio") ?: doc.getDouble("baseRate") ?: 0.0,
                                photoUrl = photos.firstOrNull(),
                                photoUrls = photos,
                                storeId = storeId,
                                storeType = "HOTEL",
                                roomTypeId = doc.getString("productId").orEmpty().ifBlank { doc.id },
                                priceFrom = doc.getBoolean("hasCustomRates") == true,
                                isAvailable = doc.getBoolean("available") != false,
                                hotelAvailable = doc.getBoolean("hotelAvailable") ?: (doc.getBoolean("available") != false)
                            )
                        }
                    }.getOrDefault(emptyList())
                }
            }

            if (!activity.isFinishing && !activity.isDestroyed && dialog.isShowing) {
                if (loaded.isNotEmpty()) {
                    bindAvailabilityHeader(activity, b, loaded.any { it.hotelAvailable || it.isAvailable })
                }
                bindRoomTypes(activity, b, loaded, onRoomCardClick)
            }
        }
    }

    private fun openHotelChat(
        activity: FragmentActivity,
        dialog: BottomSheetDialog,
        storeId: String,
        hotelName: String
    ) {
        val user = FirebaseAuth.getInstance().currentUser
        if (user == null || user.isAnonymous) {
            Toast.makeText(activity, tr(R.string.c_inicia_sesion_para_chatear_con_el), Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = user.uid
        if (storeId.isBlank() || storeId == myUid) {
            OwnBusinessGuard.notifyBlocked(activity, "chatear contigo mismo")
            return
        }

        dialog.dismiss()
        val chatId = if (myUid < storeId) "${myUid}_${storeId}" else "${storeId}_${myUid}"
        // Chat como cliente de este negocio: va a la bandeja del negocio, no al chat personal del dueño.
        com.gomezmart.app.businesschat.BusinessChatContext.mark(activity, storeId)
        val intent = Intent(activity, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_ID", storeId)
            putExtra("OTHER_USER_NAME", hotelName)
            putExtra("OTHER_USER_TITLE", "Dueño de $hotelName")
            putExtra("IS_DIRECT", true)
            putExtra("PREFILL_MESSAGE", "Hola, quisiera consultar disponibilidad y precios en $hotelName.")
        }
        if (activity is BaseActivity) {
            activity.startActivityWithFade(intent)
        } else {
            activity.startActivity(intent)
        }
    }
}
