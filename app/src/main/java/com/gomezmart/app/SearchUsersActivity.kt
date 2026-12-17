package com.gomezmart.app

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.Typeface
import android.net.Uri
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.GridLayoutManager
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.databinding.ActivitySearchUsersBinding
import com.gomezmart.app.databinding.ItemCommunityFeaturedStoreBinding
import com.gomezmart.app.databinding.ItemCommunityPersonCardBinding
import com.gomezmart.app.databinding.ItemCommunitySectionHeaderBinding
import com.gomezmart.app.databinding.ItemCommunityStoreFullBinding
import com.gomezmart.app.databinding.ItemCommunityStoreUpdateBinding
import com.gomezmart.app.databinding.ItemCommunityStoresCarouselBinding
import com.gomezmart.app.databinding.DialogUserProfilePreviewBinding
import androidx.appcompat.app.AlertDialog
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.data.FriendRelationStatus
import com.gomezmart.app.data.FriendRequest
import com.gomezmart.app.data.MessagePrivacy
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.data.StoreUpdate
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.IdentityGovernanceClient
import com.gomezmart.app.util.UserProfileSheetHelper
import com.gomezmart.app.util.UserRelationshipResolver
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import com.gomezmart.app.util.tr

class SearchUsersActivity : BaseActivity() {

    private lateinit var binding: ActivitySearchUsersBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private lateinit var communityAdapter: CommunityHubAdapter

    // Almacenamiento unificado de usuarios (UID -> Datos)
    private val allUsersMap = mutableMapOf<String, UserSearchResult>()
    private val blockedUids = mutableSetOf<String>()
    private val friendUids = mutableSetOf<String>()
    private val followedStoreIds = mutableSetOf<String>()
    private val activeChatUids = mutableSetOf<String>()
    private val activeChatsByUid = mutableMapOf<String, UserRelationshipResolver.ExistingChatSummary>()
    private val incomingRequestsMap = mutableMapOf<String, FriendRequest>()
    private val outgoingRequestsMap = mutableMapOf<String, FriendRequest>()

    private var storeUpdatesList: List<StoreUpdate> = emptyList()
    private var updatesLoaded = false
    private var updatesLoading = false
    private var currentTab = CommunityTab.DISCOVER

    private var directorySyncRegistration: ListenerRegistration? = null
    private var blockedRegistration: ListenerRegistration? = null
    private var friendsRegistration: ListenerRegistration? = null
    private var followedStoresRegistration: ListenerRegistration? = null
    private var incomingReqRegistration: ListenerRegistration? = null
    private var outgoingReqRegistration: ListenerRegistration? = null
    private var roomObserveJob: kotlinx.coroutines.Job? = null
    private var chatsObserveJob: kotlinx.coroutines.Job? = null
    private var serverSearchJob: kotlinx.coroutines.Job? = null
    private var listenersStarted = false
    private val storeCoverInFlight = mutableSetOf<String>()

    private enum class CommunityTab { DISCOVER, STORES, UPDATES }

    companion object {
        private val storeCoverCache = mutableMapOf<String, String>()
    }

    override fun shouldShowNexiHotelCompanion(): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchUsersBinding.inflate(layoutInflater)
        setContentView(binding.root)

        applyWindowInsets(binding.headerSearchUsers, applyTop = true, applyBottom = false)
        applyWindowInsetsHeight(binding.topHeaderBackgroundSearch, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.rvUserSearchResults, applyTop = false, applyBottom = true)

        setupRecyclerView()
        setupListeners()
        updateTabVisuals()

        when (intent.getStringExtra("INITIAL_FILTER")?.uppercase()) {
            "FRIENDS", "REQUESTS" -> {
                val targetTab = if (intent.getStringExtra("INITIAL_FILTER").equals("FRIENDS", true)) "FRIENDS" else "REQUESTS"
                startActivity(Intent(this, MailboxActivity::class.java).apply {
                    putExtra("INITIAL_TAB", targetTab)
                })
                finish()
                return
            }
            "STORES", "BUSINESSES" -> selectTab(CommunityTab.STORES)
            "UPDATES", "NOVEDADES" -> selectTab(CommunityTab.UPDATES)
        }
    }

    private fun setupRecyclerView() {
        communityAdapter = CommunityHubAdapter(
            onPersonClick = { user -> showUserProfilePreview(user) },
            onPersonPrimaryAction = { user -> handlePersonSocialAction(user) },
            onStoreClick = { user -> openPublishedStoreForUser(user) },
            onStoreFollowToggle = { user -> toggleFollowStore(user) },
            onSeeAllStores = { selectTab(CommunityTab.STORES) },
            onUpdateClick = { update -> openStoreUpdateDestination(update) }
        )
        val gridLm = GridLayoutManager(this, 2)
        gridLm.spanSizeLookup = object : GridLayoutManager.SpanSizeLookup() {
            override fun getSpanSize(position: Int): Int {
                return if (communityAdapter.isTwoColumnCard(position)) 1 else 2
            }
        }
        binding.rvUserSearchResults.layoutManager = gridLm
        binding.rvUserSearchResults.adapter = communityAdapter
    }

    private fun showUserProfilePreview(user: UserSearchResult) {
        if (requireLoginForGuest(tr(R.string.c_ver_los_datos_de_los_usuarios))) return
        val relation = getRelationStatus(user.uid)
        val incomingNote = incomingRequestsMap[user.uid]?.note.orEmpty()

        UserProfileSheetHelper.show(
            activity = this,
            input = UserProfileSheetHelper.ProfileInput(
                uid = user.uid,
                displayName = user.name,
                username = user.username,
                photoUrl = user.photoUrl,
                accountRole = user.accountRole,
                businessTitle = user.businessTitle,
                businessLogoUrl = user.businessLogoUrl,
                primaryBusinessType = user.primaryBusinessType,
                primaryBusinessName = user.primaryBusinessName,
                primaryBusinessOnline = user.primaryBusinessOnline,
                primaryBusinessOwnerUid = user.primaryBusinessOwnerUid,
                publishedStoresCount = user.publishedStoresCount,
                shareContactWithFriends = user.shareContactWithFriends,
                messagePrivacy = user.messagePrivacy,
                isVerified = user.isVerified,
                initialPlanTier = user.planTier,
                initialRelation = relation,
                incomingRequestNote = incomingNote,
                existingChat = activeChatsByUid[user.uid],
                mode = UserProfileSheetHelper.Mode.DIRECTORY
            ),
            callbacks = UserProfileSheetHelper.Callbacks(
                onOpenChat = { isMessageRequest ->
                    openChatWithUser(user, isMessageRequest = isMessageRequest)
                },
                onOpenPublishedStore = { _, _, _, _ ->
                    openPublishedStoreForUser(user)
                },
                onUserBlocked = { targetUid ->
                    blockedUids.add(targetUid)
                    refreshListView()
                },
                onRelationChanged = { targetUid, newRelation ->
                    when (newRelation) {
                        FriendRelationStatus.FRIENDS -> {
                            friendUids.add(targetUid)
                            incomingRequestsMap.remove(targetUid)
                            outgoingRequestsMap.remove(targetUid)
                        }
                        FriendRelationStatus.NONE -> {
                            friendUids.remove(targetUid)
                            incomingRequestsMap.remove(targetUid)
                            outgoingRequestsMap.remove(targetUid)
                        }
                        else -> Unit
                    }
                    refreshListView()
                }
            )
        )
    }

    private fun setupListeners() {
        binding.btnBackSearchUsers.setOnClickListener { finish() }
        binding.btnFriendQrCode.setOnClickListener { showFriendQrOptionsDialog() }

        binding.tabCommunityDiscover.setOnClickListener { selectTab(CommunityTab.DISCOVER) }
        binding.tabCommunityStores.setOnClickListener { selectTab(CommunityTab.STORES) }
        binding.tabCommunityUpdates.setOnClickListener { selectTab(CommunityTab.UPDATES) }

        binding.btnEmptyCommunityAction.setOnClickListener {
            if (requireLoginForGuest(tr(R.string.c_ver_a_las_personas_y_negocios))) return@setOnClickListener
            selectTab(CommunityTab.STORES)
        }

        binding.swipeRefreshUsers.setOnRefreshListener {
            lifecycleScope.launch {
                try {
                    if (isGuestUser()) {
                        refreshListView()
                    } else if (currentTab == CommunityTab.UPDATES) {
                        loadFollowedStoreUpdates(force = true)
                    } else {
                        storeCoverCache.clear()
                        com.gomezmart.app.data.UserDirectoryRepository.refreshFromServerIfAllowed(this@SearchUsersActivity)
                        refreshListView()
                    }
                } finally {
                    binding.swipeRefreshUsers.isRefreshing = false
                }
            }
        }

        binding.btnClearSearchUser.setOnClickListener {
            binding.etSearchUserAdd.setText("")
        }

        binding.etSearchUserAdd.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                binding.btnClearSearchUser.visibility = if (s.isNullOrEmpty()) View.GONE else View.VISIBLE
                refreshListView()
                val query = s?.toString()?.trim().orEmpty()
                serverSearchJob?.cancel()
                if (query.length >= 2 && currentTab != CommunityTab.UPDATES && !isGuestUser()) {
                    serverSearchJob = lifecycleScope.launch {
                        kotlinx.coroutines.delay(250L)
                        com.gomezmart.app.data.UserDirectoryRepository.searchDirectOnServer(
                            this@SearchUsersActivity,
                            query
                        )
                    }
                }
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun selectTab(tab: CommunityTab) {
        if (currentTab == tab && (tab != CommunityTab.UPDATES || updatesLoaded)) return
        currentTab = tab
        updateTabVisuals()
        binding.etSearchUserAdd.hint = when (tab) {
            CommunityTab.DISCOVER -> tr(R.string.c_buscar_personas_o_negocios)
            CommunityTab.STORES -> tr(R.string.c_buscar_tiendas_o_servicios)
            CommunityTab.UPDATES -> tr(R.string.c_buscar_en_novedades)
        }
        if (tab == CommunityTab.UPDATES && !updatesLoaded) {
            loadFollowedStoreUpdates(force = false)
        }
        refreshListView()
    }

    private fun updateTabVisuals() {
        val activeColor = ContextCompat.getColor(this, R.color.purple_700)
        val inactiveColor = ContextCompat.getColor(this, R.color.slate_500)

        fun styleTab(label: TextView, indicator: View, active: Boolean) {
            label.setTextColor(if (active) activeColor else inactiveColor)
            label.setTypeface(null, if (active) Typeface.BOLD else Typeface.NORMAL)
            indicator.visibility = if (active) View.VISIBLE else View.INVISIBLE
        }

        styleTab(binding.tvTabDiscover, binding.indicatorTabDiscover, currentTab == CommunityTab.DISCOVER)
        styleTab(binding.tvTabStores, binding.indicatorTabStores, currentTab == CommunityTab.STORES)
        styleTab(binding.tvTabUpdates, binding.indicatorTabUpdates, currentTab == CommunityTab.UPDATES)
    }

    private fun loadFollowedStoreUpdates(force: Boolean) {
        val myUid = auth.currentUser?.uid.orEmpty()
        if (myUid.isBlank() || isGuestUser()) {
            updatesLoaded = true
            storeUpdatesList = emptyList()
            refreshListView()
            return
        }
        if (updatesLoading && !force) return
        updatesLoading = true
        if (currentTab == CommunityTab.UPDATES && storeUpdatesList.isEmpty()) {
            binding.pbLoadingSearch.visibility = View.VISIBLE
        }
        lifecycleScope.launch {
            try {
                val (ids, updates) = SocialRepository.fetchFollowedStoresData(db, myUid)
                if (ids.isNotEmpty()) {
                    followedStoreIds.addAll(ids)
                }
                storeUpdatesList = updates
                updatesLoaded = true
            } catch (_: Exception) {
                updatesLoaded = true
            } finally {
                updatesLoading = false
                binding.pbLoadingSearch.visibility = View.GONE
                binding.swipeRefreshUsers.isRefreshing = false
                refreshListView()
            }
        }
    }

    override fun onStart() {
        super.onStart()
        if (!listenersStarted) {
            listenersStarted = true
            startRealtimeListeners()
        }
    }

    override fun onResume() {
        super.onResume()
        // No destruimos ni vaciamos allUsersMap en onResume; Room + Sync en vivo mantienen la lista al instante
        if (!listenersStarted) {
            listenersStarted = true
            startRealtimeListeners()
        }
    }

    private fun startRealtimeListeners() {
        val myUid = auth.currentUser?.uid ?: ""
        if (allUsersMap.isEmpty()) {
            binding.pbLoadingSearch.visibility = View.VISIBLE
        }

        // Timeout de seguridad para ocultar el cargador rápidamente
        lifecycleScope.launch {
            kotlinx.coroutines.delay(1500)
            binding.pbLoadingSearch.visibility = View.GONE
            binding.swipeRefreshUsers.isRefreshing = false
        }

        // 1. Observar Room como fuente única de verdad del directorio (pinta en 0ms sin borrar datos)
        roomObserveJob?.cancel()
        roomObserveJob = lifecycleScope.launch {
            com.gomezmart.app.data.UserDirectoryRepository
                .observeDirectory(this@SearchUsersActivity, myUid)
                .collect { entities ->
                    allUsersMap.clear()
                    entities.forEach { entity ->
                        val resolvedPlan = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = entity.planTier,
                            planExpiresAt = entity.planExpiresAt,
                            rawVerificationStatus = entity.verificationStatus,
                            rawIsVerified = entity.isVerified
                        )
                        allUsersMap[entity.uid] = UserSearchResult(
                            uid = entity.uid,
                            name = entity.displayName,
                            username = entity.username.takeIf { it.isNotBlank() },
                            photoUrl = entity.photoUrl.takeIf { it.isNotBlank() },
                            accountRole = entity.accountRole,
                            businessTitle = entity.businessTitle.ifBlank { "Comprador" },
                            businessLogoUrl = entity.businessLogoUrl.takeIf { it.isNotBlank() },
                            primaryBusinessType = entity.primaryBusinessType,
                            primaryBusinessName = entity.primaryBusinessName,
                            primaryBusinessOnline = entity.primaryBusinessOnline,
                            primaryBusinessOwnerUid = entity.primaryBusinessOwnerUid,
                            publishedStoresCount = entity.publishedStoresCount,
                            allowDirectorySearch = entity.allowDirectorySearch,
                            shareContactWithFriends = entity.shareContactWithFriends,
                            messagePrivacy = MessagePrivacy.fromValue(entity.messagePrivacy),
                            isVerified = resolvedPlan.isOfficiallyVerified,
                            planTier = resolvedPlan.planTier,
                            lastActiveAt = entity.lastActiveAt
                        )
                    }
                    refreshListView()
                }
        }

        // 2. Activar sincronización incremental en tiempo real hacia Room (user_directory + users)
        // Los invitados no pueden recorrer `user_directory` (reglas: list solo cuentas registradas):
        // no se sincroniza, solo daría PERMISSION_DENIED.
        directorySyncRegistration?.remove()
        directorySyncRegistration = if (isGuestUser()) null
            else com.gomezmart.app.data.UserDirectoryRepository.startRealtimeSync(this)

        // 3. Escuchar relaciones personales del usuario (bloqueados, amigos, tiendas seguidas y solicitudes)
        blockedRegistration?.remove()
        friendsRegistration?.remove()
        followedStoresRegistration?.remove()
        incomingReqRegistration?.remove()
        outgoingReqRegistration?.remove()

        if (myUid.isNotEmpty()) {
            blockedRegistration = db.collection("users").document(myUid)
                .collection("blocked_users")
                .addSnapshotListener { snapshot, _ ->
                    blockedUids.clear()
                    snapshot?.documents?.forEach { blockedUids.add(it.id) }
                    refreshListView()
                }

            followedStoresRegistration = db.collection("users").document(myUid)
                .collection("followed_stores")
                .addSnapshotListener { snapshot, _ ->
                    followedStoreIds.clear()
                    snapshot?.documents?.forEach { doc ->
                        val sId = doc.getString("storeId")?.takeIf { it.isNotBlank() } ?: doc.id
                        if (sId.isNotBlank()) followedStoreIds.add(sId)
                    }
                    refreshListView()
                }

            friendsRegistration = db.collection("users").document(myUid)
                .collection("friends")
                .addSnapshotListener { snapshot, _ ->
                    friendUids.clear()
                    val docs = snapshot?.documents ?: emptyList()
                    docs.forEach { doc -> friendUids.add(doc.id) }
                    lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                        docs.forEach { doc ->
                            val fUid = doc.id
                            val name = doc.getString("name") ?: "Amigo"
                            com.gomezmart.app.data.UserDirectoryRepository.upsertKnownContact(
                                context = this@SearchUsersActivity,
                                uid = fUid,
                                name = name,
                                photoUrl = doc.getString("photoUrl"),
                                businessTitle = doc.getString("businessTitle") ?: "Comprador"
                            )
                        }
                    }
                    refreshListView()
                }

            incomingReqRegistration = db.collection("friend_requests")
                .whereEqualTo("toUid", myUid)
                .whereEqualTo("status", "PENDING")
                .addSnapshotListener { snapshot, _ ->
                    incomingRequestsMap.clear()
                    val docs = snapshot?.documents ?: emptyList()
                    docs.forEach { doc ->
                        val req = doc.toObject(FriendRequest::class.java)?.copy(id = doc.id) ?: return@forEach
                        if (req.fromUid.isNotBlank()) {
                            incomingRequestsMap[req.fromUid] = req
                            if (req.fromName.isNotBlank()) {
                                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    com.gomezmart.app.data.UserDirectoryRepository.upsertKnownContact(
                                        context = this@SearchUsersActivity,
                                        uid = req.fromUid,
                                        name = req.fromName,
                                        photoUrl = req.fromPhoto,
                                        businessTitle = req.fromTitle ?: "Comprador"
                                    )
                                }
                            }
                        }
                    }
                    refreshListView()
                }

            // Solo se usan las PENDING: antes se leían también todas las aceptadas/rechazadas históricas.
            outgoingReqRegistration = db.collection("friend_requests")
                .whereEqualTo("fromUid", myUid)
                .whereEqualTo("status", "PENDING")
                .addSnapshotListener { snapshot, _ ->
                    outgoingRequestsMap.clear()
                    snapshot?.documents?.forEach { doc ->
                        val req = doc.toObject(FriendRequest::class.java)?.copy(id = doc.id) ?: return@forEach
                        if (req.toUid.isBlank()) return@forEach
                        if (req.status == "PENDING") {
                            outgoingRequestsMap[req.toUid] = req
                            if (req.toName.isNotBlank()) {
                                lifecycleScope.launch(kotlinx.coroutines.Dispatchers.IO) {
                                    com.gomezmart.app.data.UserDirectoryRepository.upsertKnownContact(
                                        context = this@SearchUsersActivity,
                                        uid = req.toUid,
                                        name = req.toName,
                                        photoUrl = req.toPhoto,
                                        businessTitle = req.toTitle ?: "Comprador"
                                    )
                                }
                            }
                        }
                        // ACCEPTED: la ficha de amistad la crea el servidor (onFriendRequestWritten).
                    }
                    refreshListView()
                }

            // 4. Observar chats locales activos en tiempo real para coherencia total Lista <-> Perfil <-> Chat
            chatsObserveJob?.cancel()
            chatsObserveJob = lifecycleScope.launch {
                try {
                    com.gomezmart.app.data.ChatDatabase.getInstance(this@SearchUsersActivity)
                        .chatDao().observeActiveChats(myUid).collect { localChats ->
                            activeChatUids.clear()
                            activeChatsByUid.clear()
                            localChats.forEach { chat ->
                                if (chat.otherUid.isNotBlank() && chat.otherAccountStatus == "ACTIVE" && !chat.isDeletedLocally) {
                                    val summary = UserRelationshipResolver.ExistingChatSummary(
                                        exists = true,
                                        requestStatus = chat.requestStatus,
                                        requestedBy = chat.requestedBy,
                                        hasMessageHistory = chat.lastMessageText.isNotBlank() || chat.lastMessageTime > 0L,
                                        isDeletedLocally = chat.isDeletedLocally
                                    )
                                    val prev = activeChatsByUid[chat.otherUid]
                                    // Si hay más de un registro, priorizar siempre el que ya está ACCEPTED
                                    if (prev == null || (prev.requestStatus != "ACCEPTED" && summary.requestStatus == "ACCEPTED")) {
                                        activeChatsByUid[chat.otherUid] = summary
                                    }
                                    activeChatUids.add(chat.otherUid)
                                }
                            }
                            refreshListView()
                        }
                } catch (_: Exception) {}
            }
        }
    }

    private fun getRelationStatus(uid: String): FriendRelationStatus {
        val isFriend = friendUids.contains(uid)
        val isIncoming = incomingRequestsMap.containsKey(uid)
        val isOutgoing = outgoingRequestsMap.containsKey(uid)
        return when {
            isFriend -> FriendRelationStatus.FRIENDS
            isIncoming -> FriendRelationStatus.REQUEST_RECEIVED
            isOutgoing -> FriendRelationStatus.REQUEST_SENT
            else -> FriendRelationStatus.NONE
        }
    }

    private fun handlePersonSocialAction(user: UserSearchResult) {
        if (requireLoginForGuest(tr(R.string.c_conectar_con_usuarios))) return
        when (getRelationStatus(user.uid)) {
            FriendRelationStatus.NONE -> promptSendFriendRequest(user)
            FriendRelationStatus.REQUEST_SENT -> cancelFriendRequest(user)
            FriendRelationStatus.REQUEST_RECEIVED -> acceptFriendRequest(user)
            FriendRelationStatus.FRIENDS -> openChatWithUser(user, isMessageRequest = false)
        }
    }

    private fun toggleFollowStore(user: UserSearchResult) {
        if (requireLoginForGuest(tr(R.string.c_seguir_tiendas))) return
        val myUid = auth.currentUser?.uid ?: return
        val storeId = user.primaryBusinessOwnerUid.ifBlank { user.uid }
        if (storeId.isBlank() || storeId == myUid) {
            Toast.makeText(this, tr(R.string.c_este_es_tu_propio_negocio), Toast.LENGTH_SHORT).show()
            return
        }
        val wasFollowing = followedStoreIds.contains(storeId)
        if (wasFollowing) {
            followedStoreIds.remove(storeId)
        } else {
            followedStoreIds.add(storeId)
        }
        updatesLoaded = false
        refreshListView()

        val (myName, myPhoto, _) = getMySenderProfile()
        val storeName = user.primaryBusinessName.ifBlank { user.name }
        val storeLogo = user.businessLogoUrl ?: user.photoUrl
        val bizType = user.primaryBusinessType.ifBlank { "PRODUCTS" }

        lifecycleScope.launch {
            val res = if (wasFollowing) {
                SocialRepository.unfollowStore(db, myUid, storeId)
            } else {
                SocialRepository.followStore(
                    db = db,
                    buyerUid = myUid,
                    buyerName = myName,
                    buyerPhoto = myPhoto,
                    storeId = storeId,
                    storeName = storeName,
                    storeLogoUrl = storeLogo,
                    businessType = bizType
                )
            }
            res.onSuccess {
                val msg = if (wasFollowing) tr(R.string.c_dejaste_de_seguir_a, storeName) else "Siguiendo a $storeName ✨"
                Toast.makeText(this@SearchUsersActivity, msg, Toast.LENGTH_SHORT).show()
            }.onFailure {
                // Revertir estado optimista si falló
                if (wasFollowing) followedStoreIds.add(storeId) else followedStoreIds.remove(storeId)
                refreshListView()
                Toast.makeText(this@SearchUsersActivity, tr(R.string.c_no_se_pudo_actualizar_el_seguimiento), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openStoreUpdateDestination(update: StoreUpdate) {
        val intent = Intent(this, StoreProfileActivity::class.java).apply {
            putExtra("STORE_ID", update.storeId)
            putExtra("STORE_NAME", update.storeName)
            putExtra("FORCE_RUBRO", update.storeType)
        }
        startActivityWithFade(intent)
    }

    private fun getMySenderProfile(): Triple<String, String?, String?> {
        val appPrefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val myUid = auth.currentUser?.uid ?: ""
        val rawName = appPrefs.getString("user_full_name", auth.currentUser?.displayName)
        val myName = com.gomezmart.app.util.UserNameGenerator.getOrGenerateName(this, rawName, myUid)
        val myPhoto = appPrefs.getString("user_photo_url", auth.currentUser?.photoUrl?.toString())
        val myTitle = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this).roleLabel
        return Triple(myName, myPhoto, myTitle)
    }

    /** "Agregar a amigos": envía la solicitud al instante y cambia el botón a gris "Cancelar solicitud". */
    private fun promptSendFriendRequest(user: UserSearchResult) {
        if (requireLoginForGuest(tr(R.string.c_enviar_solicitudes_de_amistad))) return
        val myUid = auth.currentUser?.uid ?: return
        val (myName, myPhoto, myTitle) = getMySenderProfile()

        // Actualización optimista inmediata para que el botón pase al instante a "Cancelar solicitud" (gris)
        val optimisticReq = FriendRequest(
            id = "${myUid}_${user.uid}",
            fromUid = myUid,
            toUid = user.uid,
            fromName = myName,
            fromPhoto = myPhoto,
            fromTitle = myTitle,
            toName = user.name,
            toPhoto = user.photoUrl,
            toTitle = user.businessTitle,
            status = "PENDING",
            createdAt = System.currentTimeMillis(),
            updatedAt = System.currentTimeMillis()
        )
        outgoingRequestsMap[user.uid] = optimisticReq
        refreshListView()

        lifecycleScope.launch {
            val result = SocialRepository.sendFriendRequest(
                db = db,
                myUid = myUid,
                myName = myName,
                myPhoto = myPhoto,
                myTitle = myTitle,
                targetUid = user.uid,
                targetName = user.name,
                targetPhoto = user.photoUrl,
                targetTitle = user.businessTitle
            )
            result.onSuccess { status ->
                if (status == FriendRelationStatus.FRIENDS) {
                    outgoingRequestsMap.remove(user.uid)
                    incomingRequestsMap.remove(user.uid)
                    friendUids.add(user.uid)
                    com.gomezmart.app.util.NotificationHelper.cancelFriendRequestNotification(
                        this@SearchUsersActivity,
                        user.uid
                    )
                    refreshListView()
                }
                val msg = if (status == FriendRelationStatus.FRIENDS) {
                    tr(R.string.c_ahora_tu_y_son_amigos, user.name)
                } else {
                    tr(R.string.c_solicitud_enviada_a_te_avisaremos_cuando, user.name)
                }
                Toast.makeText(this@SearchUsersActivity, msg, Toast.LENGTH_SHORT).show()
            }.onFailure {
                outgoingRequestsMap.remove(user.uid)
                refreshListView()
                Toast.makeText(this@SearchUsersActivity, tr(R.string.c_no_se_pudo_enviar_la_solicitud), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cancelFriendRequest(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_cancelar_solicitud))
            .setMessage(tr(R.string.c_deseas_cancelar_la_solicitud_enviada_a, user.name))
            .setPositiveButton(tr(R.string.c_si_cancelar)) { _, _ ->
                val previousReq = outgoingRequestsMap.remove(user.uid)
                refreshListView()
                lifecycleScope.launch {
                    SocialRepository.cancelFriendRequest(db, myUid, user.uid)
                        .onSuccess {
                            Toast.makeText(this@SearchUsersActivity, tr(R.string.c_solicitud_cancelada), Toast.LENGTH_SHORT).show()
                        }
                        .onFailure {
                            if (previousReq != null) {
                                outgoingRequestsMap[user.uid] = previousReq
                                refreshListView()
                            }
                            Toast.makeText(this@SearchUsersActivity, tr(R.string.c_no_se_pudo_cancelar), Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton(tr(R.string.c_no), null)
            .show()
    }

    private fun acceptFriendRequest(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        val (myName, myPhoto, myTitle) = getMySenderProfile()
        lifecycleScope.launch {
            SocialRepository.acceptFriendRequest(
                db = db,
                myUid = myUid,
                myName = myName,
                myPhoto = myPhoto,
                myTitle = myTitle,
                otherUid = user.uid,
                otherName = user.name,
                otherPhoto = user.photoUrl,
                otherTitle = user.businessTitle
            ).onSuccess {
                com.gomezmart.app.util.NotificationHelper.cancelFriendRequestNotification(
                    this@SearchUsersActivity,
                    user.uid
                )
                Toast.makeText(this@SearchUsersActivity, tr(R.string.c_ahora_son_amigos_con, user.name), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this@SearchUsersActivity, tr(R.string.c_error_al_aceptar_solicitud), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun rejectFriendRequest(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            SocialRepository.rejectFriendRequest(db, myUid, user.uid)
                .onSuccess {
                    Toast.makeText(this@SearchUsersActivity, tr(R.string.c_solicitud_rechazada_2), Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(this@SearchUsersActivity, tr(R.string.c_error_al_rechazar_solicitud), Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun confirmRemoveFriend(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_eliminar_de_amigos))
            .setMessage(tr(R.string.c_deseas_quitar_a_de_tu_lista, user.name))
            .setPositiveButton(tr(R.string.c_eliminar_2)) { _, _ ->
                lifecycleScope.launch {
                    SocialRepository.removeFriend(db, myUid, user.uid)
                        .onSuccess {
                            Toast.makeText(this@SearchUsersActivity, tr(R.string.c_eliminado_de_tus_amigos, user.name), Toast.LENGTH_SHORT).show()
                        }
                        .onFailure {
                            Toast.makeText(this@SearchUsersActivity, tr(R.string.c_no_se_pudo_eliminar), Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton(tr(R.string.c_cancelar), null)
            .show()
    }

    private fun hasPublishedStore(user: UserSearchResult): Boolean {
        return user.primaryBusinessOnline &&
            user.primaryBusinessType in setOf("PRODUCTS", "HOTEL", "LOANS") &&
            user.primaryBusinessOwnerUid.isNotBlank()
    }

    private fun isBusinessUser(user: UserSearchResult): Boolean {
        return hasPublishedStore(user)
    }

    private fun openPublishedStoreForUser(user: UserSearchResult) {
        val ownerUid = user.primaryBusinessOwnerUid.ifBlank { user.uid }
        val primaryType = user.primaryBusinessType
        val primaryName = user.primaryBusinessName.ifBlank { user.name }

        if (user.publishedStoresCount <= 1 && primaryType in setOf("PRODUCTS", "HOTEL", "LOANS")) {
            val intent = Intent(this, StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", ownerUid)
                putExtra("STORE_NAME", primaryName)
                putExtra("FORCE_RUBRO", primaryType)
            }
            startActivityWithFade(intent)
            return
        }

        // Si el usuario tiene 2 o más tiendas publicadas, mostrar selector limpio
        lifecycleScope.launch {
            try {
                val snap = com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, ownerUid).get().await()
                val stores = snap.documents.mapNotNull { doc ->
                    val bType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(
                        doc.getString("business_type"),
                        doc.id
                    )
                    if (bType.isEmpty()) return@mapNotNull null
                    val rawOnline = doc.get("is_online") ?: doc.get("is_online_store")
                    val isOnline = (rawOnline as? Boolean == true) || rawOnline?.toString().equals("true", ignoreCase = true)
                    val isBanned = com.gomezmart.app.util.ModerationReportHelper.isDocBanned(doc)
                    val sName = (doc.getString("business_name") ?: doc.getString("${bType}_name") ?: "").trim()
                    if (!isOnline || isBanned || !com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(sName)) {
                        return@mapNotNull null
                    }
                    Triple(bType, sName, when (bType) {
                        "HOTEL" -> "🏨 Hospedaje"
                        "LOANS" -> tr(R.string.c_prestamos)
                        else -> "🛒 Tienda"
                    })
                }
                when {
                    stores.isEmpty() -> {
                        Toast.makeText(this@SearchUsersActivity, tr(R.string.c_esta_tienda_ya_no_esta_publicada), Toast.LENGTH_SHORT).show()
                    }
                    stores.size == 1 -> {
                        val (bType, sName, _) = stores.first()
                        val intent = Intent(this@SearchUsersActivity, StoreProfileActivity::class.java).apply {
                            putExtra("STORE_ID", ownerUid)
                            putExtra("STORE_NAME", sName)
                            putExtra("FORCE_RUBRO", bType)
                        }
                        startActivityWithFade(intent)
                    }
                    else -> {
                        val labels = stores.map { "${it.third} · ${it.second}" }.toTypedArray()
                        AlertDialog.Builder(this@SearchUsersActivity)
                            .setTitle(tr(R.string.c_tiendas_publicadas_de, user.name))
                            .setItems(labels) { _, which ->
                                val (bType, sName, _) = stores[which]
                                val intent = Intent(this@SearchUsersActivity, StoreProfileActivity::class.java).apply {
                                    putExtra("STORE_ID", ownerUid)
                                    putExtra("STORE_NAME", sName)
                                    putExtra("FORCE_RUBRO", bType)
                                }
                                startActivityWithFade(intent)
                            }
                            .setNegativeButton(tr(R.string.c_cancelar), null)
                            .show()
                    }
                }
            } catch (_: Exception) {
                val intent = Intent(this@SearchUsersActivity, StoreProfileActivity::class.java).apply {
                    putExtra("STORE_ID", ownerUid)
                    putExtra("STORE_NAME", primaryName)
                    if (primaryType.isNotBlank()) putExtra("FORCE_RUBRO", primaryType)
                }
                startActivityWithFade(intent)
            }
        }
    }

    private fun refreshListView() {
        if (!updatesLoading) {
            binding.pbLoadingSearch.visibility = View.GONE
        }
        binding.swipeRefreshUsers.isRefreshing = false

        // Modo invitado: el directorio solo lo ven cuentas registradas. En lugar de la copia vieja
        // e incompleta que quedó de la última sesión, se pide iniciar sesión.
        if (isGuestUser()) {
            communityAdapter.submitList(emptyList())
            binding.layoutEmptyUsers.visibility = View.VISIBLE
            binding.swipeRefreshUsers.visibility = View.GONE
            binding.tvEmptyUsersEmoji.text = "🔒"
            binding.tvEmptyUsersTitle.text = tr(R.string.c_inicia_sesion_para_ver_la_comunidad)
            binding.tvEmptyUsersSubtitle.text =
                tr(R.string.c_como_invitado_no_puedes_ver_la)
            binding.btnEmptyCommunityAction.text = tr(R.string.c_crear_cuenta_ingresar)
            binding.btnEmptyCommunityAction.visibility = View.VISIBLE
            return
        }
        binding.btnEmptyCommunityAction.text = tr(R.string.c_explorar_tiendas)

        val query = binding.etSearchUserAdd.text.toString().trim()
        val normalizedQuery = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(query)

        // Pestaña 3: Novedades (Feed de tiendas seguidas)
        if (currentTab == CommunityTab.UPDATES) {
            val filteredUpdates = if (query.isEmpty()) {
                storeUpdatesList
            } else {
                storeUpdatesList.filter { u ->
                    u.storeName.contains(query, ignoreCase = true) ||
                        u.title.contains(query, ignoreCase = true) ||
                        u.message.contains(query, ignoreCase = true)
                }
            }

            val items = filteredUpdates.map { CommunityItem.UpdatePost(it) }
            communityAdapter.submitList(items)

            val isEmpty = items.isEmpty() && !updatesLoading
            binding.layoutEmptyUsers.visibility = if (isEmpty) View.VISIBLE else View.GONE
            binding.swipeRefreshUsers.visibility = if (isEmpty) View.GONE else View.VISIBLE
            if (isEmpty) {
                binding.tvEmptyUsersEmoji.text = if (query.isNotEmpty()) "🔍" else "✨"
                binding.tvEmptyUsersTitle.text = when {
                    query.isNotEmpty() -> tr(R.string.c_sin_novedades_para, query)
                    followedStoreIds.isEmpty() -> tr(R.string.c_aun_no_sigues_ninguna_tienda)
                    else -> "Sin novedades recientes"
                }
                binding.tvEmptyUsersSubtitle.text = when {
                    query.isNotEmpty() -> tr(R.string.c_prueba_buscando_otra_tienda_o_palabra)
                    followedStoreIds.isEmpty() -> tr(R.string.c_sigue_negocios_en_la_pestana_tiendas)
                    else -> tr(R.string.c_cuando_las_tiendas_que_sigues_publiquen)
                }
                binding.btnEmptyCommunityAction.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
            } else {
                binding.btnEmptyCommunityAction.visibility = View.GONE
            }
            return
        }

        binding.btnEmptyCommunityAction.visibility = View.GONE

        val visibleUsers = allUsersMap.values.filter { user ->
            if (blockedUids.contains(user.uid)) return@filter false
            user.allowDirectorySearch ||
                friendUids.contains(user.uid) ||
                incomingRequestsMap.containsKey(user.uid) ||
                outgoingRequestsMap.containsKey(user.uid) ||
                activeChatUids.contains(user.uid)
        }

        val handleQuery = query.removePrefix("@").lowercase()
        val matchingUsers = if (query.isEmpty()) {
            visibleUsers
        } else {
            visibleUsers.filter { user ->
                val normName = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.name)
                val normRole = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.businessTitle)
                val normBiz = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.primaryBusinessName)
                val safeHandle = IdentityGovernanceClient.visibleHandleFor(
                    rawHandle = user.username,
                    displayName = user.name,
                    isFriend = friendUids.contains(user.uid)
                )?.lowercase().orEmpty()
                val matchesHandle = safeHandle.isNotEmpty() && handleQuery.isNotEmpty() && safeHandle.contains(handleQuery)
                matchesHandle ||
                    normName.contains(normalizedQuery) ||
                    normRole.contains(normalizedQuery) ||
                    (normBiz.isNotEmpty() && normBiz.contains(normalizedQuery))
            }
        }

        // Un mismo negocio puede figurar en varias cuentas (el dueño y sus colaboradores llevan el
        // mismo primaryBusinessOwnerUid): se muestra una sola vez, preferentemente la del dueño.
        val businesses = matchingUsers
            .filter { isBusinessUser(it) }
            .groupBy { biz ->
                biz.primaryBusinessOwnerUid.ifBlank { biz.uid } to biz.primaryBusinessType.uppercase(java.util.Locale.ROOT)
            }
            .values
            .map { group ->
                group.firstOrNull { it.uid == it.primaryBusinessOwnerUid.ifBlank { it.uid } } ?: group.first()
            }
            .sortedWith(
                compareByDescending<UserSearchResult> { followedStoreIds.contains(it.primaryBusinessOwnerUid.ifBlank { it.uid }) }
                    .thenByDescending { it.isVerified }
                    .thenByDescending { it.planTier != com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL }
                    .thenByDescending { !(it.businessLogoUrl ?: it.photoUrl).isNullOrBlank() }
                    .thenBy { it.primaryBusinessName.ifBlank { it.name }.lowercase() }
            )

        val people = matchingUsers
            .filter { !isBusinessUser(it) }
            .sortedWith(
                compareByDescending<UserSearchResult> { getRelationStatus(it.uid) == FriendRelationStatus.REQUEST_RECEIVED }
                    .thenByDescending { getRelationStatus(it.uid) == FriendRelationStatus.NONE }
                    .thenByDescending { it.isVerified }
                    .thenByDescending { !it.photoUrl.isNullOrBlank() }
                    .thenBy { it.name.lowercase() }
            )

        val items = mutableListOf<CommunityItem>()
        when (currentTab) {
            CommunityTab.STORES -> {
                businesses.forEach { biz ->
                    val storeId = biz.primaryBusinessOwnerUid.ifBlank { biz.uid }
                    val coverUrl = resolveOrFetchStoreCover(biz)
                    items.add(CommunityItem.StoreFullCard(biz, followedStoreIds.contains(storeId), coverUrl))
                }
            }
            CommunityTab.DISCOVER -> {
                if (query.isEmpty()) {
                    if (businesses.isNotEmpty()) {
                        items.add(
                            CommunityItem.SectionHeader(
                                id = "sec_featured_stores",
                                title = "Negocios destacados",
                                actionText = if (businesses.size > 1) tr(R.string.c_ver_todos_2) else null
                            )
                        )
                        val storeCards = businesses.take(12).map { biz ->
                            val storeId = biz.primaryBusinessOwnerUid.ifBlank { biz.uid }
                            val coverUrl = resolveOrFetchStoreCover(biz)
                            FeaturedStoreUi(biz, followedStoreIds.contains(storeId), coverUrl)
                        }
                        items.add(CommunityItem.StoresCarousel(storeCards))
                    }
                    if (people.isNotEmpty()) {
                        items.add(
                            CommunityItem.SectionHeader(
                                id = "sec_people",
                                title = tr(R.string.c_personas_en_gomezmart),
                                actionText = null
                            )
                        )
                        people.forEach { person ->
                            items.add(CommunityItem.PersonCard(person, getRelationStatus(person.uid)))
                        }
                    }
                } else {
                    if (businesses.isNotEmpty()) {
                        items.add(CommunityItem.SectionHeader("sec_search_stores", "Tiendas", null))
                        businesses.forEach { biz ->
                            val storeId = biz.primaryBusinessOwnerUid.ifBlank { biz.uid }
                            val coverUrl = resolveOrFetchStoreCover(biz)
                            items.add(CommunityItem.StoreFullCard(biz, followedStoreIds.contains(storeId), coverUrl))
                        }
                    }
                    if (people.isNotEmpty()) {
                        items.add(CommunityItem.SectionHeader("sec_search_people", "Personas", null))
                        people.forEach { person ->
                            items.add(CommunityItem.PersonCard(person, getRelationStatus(person.uid)))
                        }
                    }
                }
            }
            CommunityTab.UPDATES -> Unit
        }

        communityAdapter.submitList(items)

        val isEmpty = items.isEmpty()
        binding.layoutEmptyUsers.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.swipeRefreshUsers.visibility = if (isEmpty) View.GONE else View.VISIBLE
        if (isEmpty) {
            binding.tvEmptyUsersEmoji.text = if (currentTab == CommunityTab.STORES) "🏪" else "🔍"
            binding.tvEmptyUsersTitle.text = when {
                query.isNotEmpty() -> tr(R.string.c_sin_resultados_para, query)
                currentTab == CommunityTab.STORES -> tr(R.string.c_aun_no_hay_tiendas_publicadas)
                else -> tr(R.string.c_no_encontramos_personas_aun)
            }
            binding.tvEmptyUsersSubtitle.text = when {
                query.isNotEmpty() -> tr(R.string.c_prueba_con_otro_nombre_o_negocio)
                currentTab == CommunityTab.STORES -> tr(R.string.c_desliza_hacia_abajo_para_actualizar)
                else -> tr(R.string.c_desliza_hacia_abajo_para_actualizar_comu)
            }
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        roomObserveJob?.cancel()
        chatsObserveJob?.cancel()
        serverSearchJob?.cancel()
        directorySyncRegistration?.remove()
        blockedRegistration?.remove()
        friendsRegistration?.remove()
        followedStoresRegistration?.remove()
        incomingReqRegistration?.remove()
        outgoingReqRegistration?.remove()
    }

    private fun showFriendQrOptionsDialog() {
        if (requireLoginForGuest(tr(R.string.c_usar_tu_codigo_qr_de_amistad))) return
        val options = arrayOf(
            tr(R.string.c_mostrar_mi_codigo_qr_de_amistad),
            tr(R.string.c_escanear_qr_de_un_amigo)
        )
        AlertDialog.Builder(this)
            .setTitle(tr(R.string.c_conectar_por_codigo_qr))
            .setItems(options) { _, which ->
                if (which == 0) showMyFriendQrDialog() else startFriendQrScanner()
            }
            .setNegativeButton(tr(R.string.c_cerrar), null)
            .show()
    }

    private fun showMyFriendQrDialog() {
        val myUid = auth.currentUser?.uid ?: return
        val (myName, _, _) = getMySenderProfile()
        val qrContent = "gomezmart://friend?uid=$myUid"

        try {
            val size = 560
            val bitMatrix = com.google.zxing.MultiFormatWriter().encode(
                qrContent,
                com.google.zxing.BarcodeFormat.QR_CODE,
                size,
                size
            )
            val bitmap = android.graphics.Bitmap.createBitmap(size, size, android.graphics.Bitmap.Config.RGB_565)
            for (x in 0 until size) {
                for (y in 0 until size) {
                    bitmap.setPixel(x, y, if (bitMatrix[x, y]) Color.BLACK else Color.WHITE)
                }
            }

            val container = android.widget.LinearLayout(this).apply {
                orientation = android.widget.LinearLayout.VERTICAL
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                val pad = (20 * resources.displayMetrics.density).toInt()
                setPadding(pad, pad, pad, pad / 2)
            }
            val iv = ImageView(this).apply {
                setImageBitmap(bitmap)
                val imgSize = (220 * resources.displayMetrics.density).toInt()
                layoutParams = android.widget.LinearLayout.LayoutParams(imgSize, imgSize)
            }
            val tvName = TextView(this).apply {
                text = myName
                textSize = 17f
                setTypeface(null, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
                setPadding(0, 16, 0, 4)
            }
            val tvHint = TextView(this).apply {
                text = tr(R.string.c_pide_a_tu_amigo_que_escanee)
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setTextColor(Color.parseColor("#64748B"))
            }
            container.addView(iv)
            container.addView(tvName)
            container.addView(tvHint)

            AlertDialog.Builder(this)
                .setTitle(tr(R.string.c_mi_codigo_qr_gomezmart))
                .setView(container)
                .setPositiveButton(tr(R.string.c_listo), null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, tr(R.string.c_no_se_pudo_generar_el_qr, e.message), Toast.LENGTH_SHORT).show()
        }
    }

    private fun startFriendQrScanner() {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()

        com.gomezmart.app.util.CodeScannerHelper.startScan(this, options)
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue ?: ""
                val targetUid = when {
                    raw.startsWith("gomezmart://friend?uid=") -> raw.substringAfter("gomezmart://friend?uid=").substringBefore("&")
                    else -> ""
                }
                if (targetUid.isBlank()) {
                    Toast.makeText(this, tr(R.string.c_codigo_qr_no_valido_para_gomezmart), Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                if (targetUid == auth.currentUser?.uid) {
                    Toast.makeText(this, tr(R.string.c_ese_es_tu_propio_codigo_qr), Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                loadAndPreviewUserByUid(targetUid)
            }
    }

    private fun loadAndPreviewUserByUid(targetUid: String) {
        val existing = allUsersMap[targetUid]
        if (existing != null) {
            showUserProfilePreview(existing)
            return
        }

        val loading = AlertDialog.Builder(this)
            .setMessage(tr(R.string.c_buscando_perfil_del_usuario))
            .setCancelable(false)
            .show()

        lifecycleScope.launch {
            try {
                val dirDoc = runCatching {
                    db.collection("user_directory").document(targetUid).get().await()
                }.getOrNull()
                val mainDoc = db.collection("users").document(targetUid).get().await()
                val profileDoc = db.collection("users").document(targetUid)
                    .collection("profile").document("info").get().await()
                loading.dismiss()

                if (!mainDoc.exists() && !profileDoc.exists() && (dirDoc == null || !dirDoc.exists())) {
                    Toast.makeText(this@SearchUsersActivity, tr(R.string.c_esta_cuenta_ya_no_esta_disponible), Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val status = (mainDoc.getString("accountStatus") ?: profileDoc.getString("accountStatus") ?: "ACTIVE")
                    .uppercase(java.util.Locale.ROOT)
                val isBanned = (mainDoc.getBoolean("is_banned") == true) ||
                    (mainDoc.getBoolean("isBanned") == true) ||
                    (profileDoc.getBoolean("is_banned") == true)
                if (status in setOf("DELETED", "MERGED") || isBanned) {
                    Toast.makeText(this@SearchUsersActivity, tr(R.string.c_esta_cuenta_ya_no_esta_disponible), Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val name = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveBestPeerName(
                    directoryName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromDirectoryDocument(dirDoc),
                    userRootName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(mainDoc),
                    fallbackName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(profileDoc),
                    defaultFallback = "Usuario GoMezMart"
                )
                val username = mainDoc.getString("username")
                    ?: profileDoc.getString("username")
                val photo = profileDoc.getString("photoUrl")
                    ?: mainDoc.getString("photoUrl")
                val title = profileDoc.getString("businessTitle")
                    ?: mainDoc.getString("businessTitle")
                    ?: "Comprador"
                val logo = profileDoc.getString("businessLogoUrl")
                    ?: mainDoc.getString("businessLogoUrl")
                val shareContact = profileDoc.getBoolean("shareContactWithFriends")
                    ?: mainDoc.getBoolean("shareContactWithFriends")
                    ?: false
                val msgPrivacy = MessagePrivacy.fromValue(
                    profileDoc.getString("messagePrivacy") ?: mainDoc.getString("messagePrivacy")
                )

                val accountRole = (mainDoc.getString("accountRole") ?: profileDoc.getString("accountRole") ?: "BUYER")
                    .uppercase(java.util.Locale.ROOT)
                val primaryBizType = (mainDoc.getString("primaryBusinessType") ?: profileDoc.getString("primaryBusinessType") ?: "")
                    .uppercase(java.util.Locale.ROOT)
                val primaryBizName = (mainDoc.getString("primaryBusinessName") ?: profileDoc.getString("primaryBusinessName") ?: "").trim()
                val primaryBizOnline = (mainDoc.getBoolean("primaryBusinessOnline")
                    ?: profileDoc.getBoolean("primaryBusinessOnline")
                    ?: false) && primaryBizType in setOf("PRODUCTS", "HOTEL", "LOANS")
                val primaryBizOwnerUid = (mainDoc.getString("primaryBusinessOwnerUid")
                    ?: profileDoc.getString("primaryBusinessOwnerUid")
                    ?: if (primaryBizOnline && accountRole == "BUSINESS_OWNER") targetUid else "").trim()
                val publishedStoresCount = ((mainDoc.getLong("publishedStoresCount")
                    ?: profileDoc.getLong("publishedStoresCount")
                    ?: if (primaryBizOnline) 1L else 0L)).toInt()

                val user = UserSearchResult(
                    uid = targetUid,
                    name = name,
                    username = username?.takeIf { it.isNotBlank() },
                    photoUrl = photo,
                    accountRole = accountRole,
                    businessTitle = title,
                    businessLogoUrl = if (primaryBizOnline) logo else null,
                    primaryBusinessType = if (primaryBizOnline) primaryBizType else "",
                    primaryBusinessName = if (primaryBizOnline) primaryBizName else "",
                    primaryBusinessOnline = primaryBizOnline,
                    primaryBusinessOwnerUid = if (primaryBizOnline) primaryBizOwnerUid else "",
                    publishedStoresCount = if (primaryBizOnline) publishedStoresCount else 0,
                    shareContactWithFriends = shareContact,
                    messagePrivacy = msgPrivacy
                )
                allUsersMap[targetUid] = user
                showUserProfilePreview(user)
            } catch (e: Exception) {
                loading.dismiss()
                Toast.makeText(this@SearchUsersActivity, tr(R.string.c_no_se_encontro_el_usuario_del), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun openChatWithUser(user: UserSearchResult, isMessageRequest: Boolean = false) {
        val myUid = auth.currentUser?.uid ?: return
        val chatId = if (myUid < user.uid) "${myUid}_${user.uid}" else "${user.uid}_${myUid}"

        val intent = Intent(this, ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_NAME", user.name)
            putExtra("OTHER_USER_USERNAME", user.username ?: "")
            putExtra("OTHER_USER_ID", user.uid)
            putExtra("OTHER_USER_PHOTO", user.photoUrl)
            putExtra("OTHER_USER_TITLE", user.businessTitle)
            putExtra("OTHER_USER_BIZ_LOGO", user.businessLogoUrl)
            putExtra("IS_DIRECT", true)
            putExtra("IS_MESSAGE_REQUEST", isMessageRequest)
        }
        startActivity(intent)
        finish()
    }

    data class UserSearchResult(
        val uid: String,
        val name: String,
        val photoUrl: String?,
        val accountRole: String = "BUYER",
        val businessTitle: String?,
        val businessLogoUrl: String?,
        val primaryBusinessType: String = "",
        val primaryBusinessName: String = "",
        val primaryBusinessOnline: Boolean = false,
        val primaryBusinessOwnerUid: String = "",
        val publishedStoresCount: Int = 0,
        val allowDirectorySearch: Boolean = true,
        val shareContactWithFriends: Boolean = false,
        val messagePrivacy: MessagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
        val username: String? = null,
        val isVerified: Boolean = false,
        val planTier: com.gomezmart.app.util.UserPlanVisualHelper.PlanTier = com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL,
        val lastActiveAt: Long = 0L
    )

    private fun extractCoverFromSettingsDoc(doc: com.google.firebase.firestore.DocumentSnapshot?): String {
        if (doc == null || !doc.exists()) return ""
        val fields = listOf(
            "business_cover_url",
            "HOTEL_cover_url",
            "PRODUCTS_cover_url",
            "LOANS_cover_url",
            "coverUrl",
            "businessCoverUrl"
        )
        for (field in fields) {
            val v = doc.getString(field)?.trim().orEmpty()
            if (v.isNotEmpty()) return v
        }
        val headerType = doc.getString("header_bg_type")?.trim().orEmpty()
        if (headerType.equals("IMAGE", ignoreCase = true)) {
            val headerVal = doc.getString("header_bg_value")?.trim().orEmpty()
            if (headerVal.isNotEmpty()) return headerVal
        }
        return ""
    }

    private fun resolveOrFetchStoreCover(user: UserSearchResult): String {
        val storeId = user.primaryBusinessOwnerUid.ifBlank { user.uid }
        if (storeId.isBlank()) return ""
        storeCoverCache[storeId]?.let { return it }
        if (storeCoverInFlight.add(storeId)) {
            val primaryType = user.primaryBusinessType.ifBlank { "PRODUCTS" }
            lifecycleScope.launch {
                val found = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                    var cover = ""
                    val primaryDoc = runCatching {
                        db.collection("users").document(storeId)
                            .collection("settings").document(primaryType)
                            .get().await()
                    }.getOrNull()
                    cover = extractCoverFromSettingsDoc(primaryDoc)

                    if (cover.isBlank()) {
                        val siblingDocs = runCatching {
                            com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, storeId)
                                .get().await()
                                .documents
                        }.getOrDefault(emptyList())
                        for (doc in siblingDocs) {
                            cover = extractCoverFromSettingsDoc(doc)
                            if (cover.isNotBlank()) break
                        }
                    }
                    cover
                }
                storeCoverCache[storeId] = found
                storeCoverInFlight.remove(storeId)
                if (found.isNotBlank() && !isFinishing && !isDestroyed) {
                    refreshListView()
                }
            }
        }
        return ""
    }

    data class FeaturedStoreUi(
        val user: UserSearchResult,
        val isFollowing: Boolean,
        val coverUrl: String = ""
    )

    sealed class CommunityItem {
        data class SectionHeader(val id: String, val title: String, val actionText: String?) : CommunityItem()
        data class StoresCarousel(val stores: List<FeaturedStoreUi>) : CommunityItem()
        data class StoreFullCard(val user: UserSearchResult, val isFollowing: Boolean, val coverUrl: String = "") : CommunityItem()
        data class PersonCard(val user: UserSearchResult, val relation: FriendRelationStatus) : CommunityItem()
        data class UpdatePost(val update: StoreUpdate) : CommunityItem()
    }

    private class CommunityItemDiffCallback : DiffUtil.ItemCallback<CommunityItem>() {
        override fun areItemsTheSame(oldItem: CommunityItem, newItem: CommunityItem): Boolean {
            return when {
                oldItem is CommunityItem.SectionHeader && newItem is CommunityItem.SectionHeader -> oldItem.id == newItem.id
                oldItem is CommunityItem.StoresCarousel && newItem is CommunityItem.StoresCarousel -> true
                oldItem is CommunityItem.StoreFullCard && newItem is CommunityItem.StoreFullCard -> oldItem.user.uid == newItem.user.uid
                oldItem is CommunityItem.PersonCard && newItem is CommunityItem.PersonCard -> oldItem.user.uid == newItem.user.uid
                oldItem is CommunityItem.UpdatePost && newItem is CommunityItem.UpdatePost -> oldItem.update.id == newItem.update.id
                else -> false
            }
        }

        override fun areContentsTheSame(oldItem: CommunityItem, newItem: CommunityItem): Boolean = oldItem == newItem
    }

    private fun businessTypeLabel(type: String): String = when (type.uppercase()) {
        "HOTEL" -> "🏨 Hospedaje"
        "LOANS" -> tr(R.string.c_prestamos)
        else -> "🛒 Tienda"
    }

    private fun formatRelativeTime(ts: Long): String {
        if (ts <= 0L) return "Reciente"
        val diffMs = System.currentTimeMillis() - ts
        if (diffMs < 60_000L) return "Ahora"
        val mins = diffMs / 60_000L
        if (mins < 60L) return "Hace ${mins} min"
        val hours = mins / 60L
        if (hours < 24L) return "Hace ${hours} h"
        val days = hours / 24L
        if (days == 1L) return "Ayer"
        if (days < 7L) return "Hace ${days} d"
        return SimpleDateFormat("d MMM", Locale.forLanguageTag("es-PE")).format(Date(ts))
    }

    inner class FeaturedStoresCarouselAdapter(
        private val onStoreClick: (UserSearchResult) -> Unit,
        private val onStoreFollowToggle: (UserSearchResult) -> Unit
    ) : RecyclerView.Adapter<FeaturedStoresCarouselAdapter.VH>() {

        private var items = listOf<FeaturedStoreUi>()
        fun submit(list: List<FeaturedStoreUi>) {
            items = list
            notifyDataSetChanged()
        }

        inner class VH(val b: ItemCommunityFeaturedStoreBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            VH(ItemCommunityFeaturedStoreBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun getItemCount(): Int = items.size

        override fun onBindViewHolder(holder: VH, position: Int) {
            val item = items[position]
            val user = item.user
            val storeName = user.primaryBusinessName.ifBlank { user.name }
            val photoUrl = user.businessLogoUrl ?: user.photoUrl

            holder.b.tvFeaturedStoreName.text = storeName
            holder.b.tvFeaturedStoreCategory.text = businessTypeLabel(user.primaryBusinessType)
            com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(holder.b.ivFeaturedStoreVerified, user.isVerified)
            com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(holder.b.tvStoreCardPlanPill, user.planTier, compact = true)
            com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                avatarCard = holder.b.cardFeaturedStoreAvatar,
                planTier = user.planTier,
                size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                outerGoldRingView = holder.b.viewFeaturedStoreGoldRing
            )

            holder.b.tvFeaturedStoreInitial.text = storeName.firstOrNull()?.uppercaseChar()?.toString() ?: "T"
            if (item.coverUrl.isNotBlank()) {
                holder.b.ivFeaturedStoreCover.visibility = View.VISIBLE
                holder.b.viewStoreCardCoverScrim.visibility = View.VISIBLE
                com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                    context = holder.itemView.context,
                    rawUrl = item.coverUrl,
                    imageView = holder.b.ivFeaturedStoreCover,
                    fallbackRes = R.drawable.bg_hotel_cover_fallback
                )
            } else {
                Glide.with(holder.itemView.context).clear(holder.b.ivFeaturedStoreCover)
                holder.b.ivFeaturedStoreCover.setImageDrawable(null)
                holder.b.ivFeaturedStoreCover.visibility = View.GONE
                holder.b.viewStoreCardCoverScrim.visibility = View.GONE
            }

            GlideHelper.loadUserAvatar(
                context = holder.itemView.context,
                rawUrl = photoUrl,
                imageView = holder.b.ivFeaturedStorePhoto,
                fallbackInitialView = holder.b.tvFeaturedStoreInitial
            )

            if (item.isFollowing) {
                holder.b.btnFeaturedStoreFollow.text = tr(R.string.c_siguiendo)
                holder.b.btnFeaturedStoreFollow.setBackgroundResource(R.drawable.bg_pill_slate_light)
                holder.b.btnFeaturedStoreFollow.setTextColor(Color.parseColor("#475569"))
            } else {
                holder.b.btnFeaturedStoreFollow.text = tr(R.string.c_seguir)
                holder.b.btnFeaturedStoreFollow.setBackgroundResource(R.drawable.bg_pill_purple_solid)
                holder.b.btnFeaturedStoreFollow.setTextColor(Color.WHITE)
            }

            holder.b.btnFeaturedStoreFollow.setOnClickListener { onStoreFollowToggle(user) }
            holder.itemView.setOnClickListener { onStoreClick(user) }
        }
    }

    inner class CommunityHubAdapter(
        private val onPersonClick: (UserSearchResult) -> Unit,
        private val onPersonPrimaryAction: (UserSearchResult) -> Unit,
        private val onStoreClick: (UserSearchResult) -> Unit,
        private val onStoreFollowToggle: (UserSearchResult) -> Unit,
        private val onSeeAllStores: () -> Unit,
        private val onUpdateClick: (StoreUpdate) -> Unit
    ) : ListAdapter<CommunityItem, RecyclerView.ViewHolder>(CommunityItemDiffCallback()) {

        fun isTwoColumnCard(position: Int): Boolean {
            if (position !in 0 until itemCount) return false
            return getItem(position) is CommunityItem.PersonCard
        }

        override fun getItemViewType(position: Int): Int = when (getItem(position)) {
            is CommunityItem.SectionHeader -> 0
            is CommunityItem.StoresCarousel -> 1
            is CommunityItem.StoreFullCard -> 2
            is CommunityItem.PersonCard -> 3
            is CommunityItem.UpdatePost -> 4
        }

        inner class HeaderVH(val b: ItemCommunitySectionHeaderBinding) : RecyclerView.ViewHolder(b.root)
        inner class CarouselVH(val b: ItemCommunityStoresCarouselBinding) : RecyclerView.ViewHolder(b.root) {
            val carouselAdapter = FeaturedStoresCarouselAdapter(onStoreClick, onStoreFollowToggle)
            init {
                b.rvFeaturedStoresCarousel.layoutManager = LinearLayoutManager(
                    b.root.context,
                    LinearLayoutManager.HORIZONTAL,
                    false
                )
                b.rvFeaturedStoresCarousel.adapter = carouselAdapter
            }
        }
        inner class StoreFullVH(val b: ItemCommunityStoreFullBinding) : RecyclerView.ViewHolder(b.root)
        inner class PersonVH(val b: ItemCommunityPersonCardBinding) : RecyclerView.ViewHolder(b.root)
        inner class UpdateVH(val b: ItemCommunityStoreUpdateBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                0 -> HeaderVH(ItemCommunitySectionHeaderBinding.inflate(inflater, parent, false))
                1 -> CarouselVH(ItemCommunityStoresCarouselBinding.inflate(inflater, parent, false))
                2 -> StoreFullVH(ItemCommunityStoreFullBinding.inflate(inflater, parent, false))
                3 -> PersonVH(ItemCommunityPersonCardBinding.inflate(inflater, parent, false))
                else -> UpdateVH(ItemCommunityStoreUpdateBinding.inflate(inflater, parent, false))
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val item = getItem(position)) {
                is CommunityItem.SectionHeader -> {
                    val h = holder as HeaderVH
                    h.b.tvCommunitySectionTitle.text = item.title
                    if (!item.actionText.isNullOrBlank()) {
                        h.b.tvCommunitySectionAction.visibility = View.VISIBLE
                        h.b.tvCommunitySectionAction.text = item.actionText
                        h.b.tvCommunitySectionAction.setOnClickListener { onSeeAllStores() }
                    } else {
                        h.b.tvCommunitySectionAction.visibility = View.GONE
                    }
                }

                is CommunityItem.StoresCarousel -> {
                    val h = holder as CarouselVH
                    h.carouselAdapter.submit(item.stores)
                }

                is CommunityItem.StoreFullCard -> {
                    val h = holder as StoreFullVH
                    val user = item.user
                    val storeName = user.primaryBusinessName.ifBlank { user.name }
                    val photoUrl = user.businessLogoUrl ?: user.photoUrl

                    h.b.tvStoreFullName.text = storeName
                    com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(h.b.ivStoreFullVerified, user.isVerified)
                    com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(h.b.tvStoreFullPlanBadge, user.planTier, compact = true)
                    com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = h.b.cardStoreFullAvatar,
                        planTier = user.planTier,
                        size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        outerGoldRingView = h.b.viewStoreFullGoldRing
                    )

                    h.b.tvStoreFullType.text = tr(R.string.c_por, businessTypeLabel(user.primaryBusinessType), user.name)
                    h.b.tvStoreFullOwner.text = if (user.publishedStoresCount > 1) {
                        "${user.publishedStoresCount} negocios publicados · Ver ›"
                    } else {
                        "Ver tienda publicada ›"
                    }

                    h.b.tvStoreFullInitial.text = storeName.firstOrNull()?.uppercaseChar()?.toString() ?: "T"
                    if (item.coverUrl.isNotBlank()) {
                        h.b.ivStoreFullCover.visibility = View.VISIBLE
                        h.b.viewStoreFullCoverScrim.visibility = View.VISIBLE
                        com.gomezmart.app.dialog.HotelMarketplacePreviewSheet.loadImageSmart(
                            context = h.itemView.context,
                            rawUrl = item.coverUrl,
                            imageView = h.b.ivStoreFullCover,
                            fallbackRes = R.drawable.bg_hotel_cover_fallback
                        )
                    } else {
                        Glide.with(h.itemView.context).clear(h.b.ivStoreFullCover)
                        h.b.ivStoreFullCover.setImageDrawable(null)
                        h.b.ivStoreFullCover.visibility = View.GONE
                        h.b.viewStoreFullCoverScrim.visibility = View.GONE
                    }

                    GlideHelper.loadUserAvatar(
                        context = h.itemView.context,
                        rawUrl = photoUrl,
                        imageView = h.b.ivStoreFullPhoto,
                        fallbackInitialView = h.b.tvStoreFullInitial
                    )

                    if (item.isFollowing) {
                        h.b.btnStoreFullFollow.text = tr(R.string.c_siguiendo)
                        h.b.btnStoreFullFollow.setBackgroundResource(R.drawable.bg_pill_slate_light)
                        h.b.btnStoreFullFollow.setTextColor(Color.parseColor("#475569"))
                    } else {
                        h.b.btnStoreFullFollow.text = tr(R.string.c_seguir)
                        h.b.btnStoreFullFollow.setBackgroundResource(R.drawable.bg_pill_purple_solid)
                        h.b.btnStoreFullFollow.setTextColor(Color.WHITE)
                    }

                    h.b.btnStoreFullFollow.setOnClickListener { onStoreFollowToggle(user) }
                    h.itemView.setOnClickListener { onStoreClick(user) }
                }

                is CommunityItem.PersonCard -> {
                    val h = holder as PersonVH
                    val user = item.user
                    h.b.tvPersonName.text = user.name
                    com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(h.b.ivPersonVerified, user.isVerified)
                    com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(h.b.tvPersonPlanBadge, user.planTier, compact = true)
                    com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = h.b.cardPersonAvatar,
                        planTier = user.planTier,
                        size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        outerGoldRingView = h.b.viewPersonCardGoldRing
                    )

                    val roleLabel = user.businessTitle?.takeIf { it.isNotBlank() } ?: "Comprador"
                    h.b.tvPersonRole.text = roleLabel
                    h.b.tvPersonInitial.text = user.name.firstOrNull()?.uppercaseChar()?.toString() ?: "?"

                    GlideHelper.loadUserAvatar(
                        context = h.itemView.context,
                        rawUrl = user.photoUrl,
                        imageView = h.b.ivPersonPhoto,
                        fallbackInitialView = h.b.tvPersonInitial
                    )

                    when (item.relation) {
                        FriendRelationStatus.NONE -> {
                            h.b.btnPersonPrimaryAction.text = tr(R.string.c_agregar_a_amigos)
                            h.b.btnPersonPrimaryAction.setBackgroundResource(R.drawable.bg_pill_purple_solid)
                            h.b.btnPersonPrimaryAction.setTextColor(Color.WHITE)
                        }
                        FriendRelationStatus.REQUEST_SENT -> {
                            h.b.btnPersonPrimaryAction.text = tr(R.string.c_cancelar_solicitud)
                            h.b.btnPersonPrimaryAction.setBackgroundResource(R.drawable.bg_pill_slate_light)
                            h.b.btnPersonPrimaryAction.setTextColor(Color.parseColor("#475569"))
                        }
                        FriendRelationStatus.REQUEST_RECEIVED -> {
                            h.b.btnPersonPrimaryAction.text = tr(R.string.c_aceptar)
                            h.b.btnPersonPrimaryAction.setBackgroundResource(R.drawable.bg_pill_emerald_solid)
                            h.b.btnPersonPrimaryAction.setTextColor(Color.WHITE)
                        }
                        FriendRelationStatus.FRIENDS -> {
                            h.b.btnPersonPrimaryAction.text = tr(R.string.c_mensaje)
                            h.b.btnPersonPrimaryAction.setBackgroundResource(R.drawable.bg_pill_purple_light)
                            h.b.btnPersonPrimaryAction.setTextColor(Color.parseColor("#6D28D9"))
                        }
                    }

                    h.b.btnPersonPrimaryAction.setOnClickListener { onPersonPrimaryAction(user) }
                    h.itemView.setOnClickListener { onPersonClick(user) }
                }

                is CommunityItem.UpdatePost -> {
                    val h = holder as UpdateVH
                    val u = item.update
                    val storeName = u.storeName.ifBlank { "Tienda GoMezMart" }
                    h.b.tvFeedStoreName.text = storeName
                    h.b.tvFeedTime.text = formatRelativeTime(u.createdAt)
                    h.b.tvFeedTitle.text = u.title
                    h.b.tvFeedMessage.text = u.message
                    h.b.tvFeedMessage.visibility = if (u.message.isBlank()) View.GONE else View.VISIBLE

                    when (u.type.uppercase()) {
                        "NEW_PRODUCT" -> {
                            h.b.tvFeedTypeBadge.text = tr(R.string.c_producto)
                            h.b.tvFeedTypeBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                            h.b.tvFeedTypeBadge.setTextColor(Color.parseColor("#047857"))
                            h.b.tvFeedCta.text = tr(R.string.c_ver_producto_2)
                        }
                        "PROMO" -> {
                            h.b.tvFeedTypeBadge.text = tr(R.string.c_oferta)
                            h.b.tvFeedTypeBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                            h.b.tvFeedTypeBadge.setTextColor(Color.parseColor("#B45309"))
                            h.b.tvFeedCta.text = tr(R.string.c_ver_oferta)
                        }
                        else -> {
                            h.b.tvFeedTypeBadge.text = tr(R.string.c_anuncio)
                            h.b.tvFeedTypeBadge.setBackgroundResource(R.drawable.bg_pill_purple_light)
                            h.b.tvFeedTypeBadge.setTextColor(Color.parseColor("#6D28D9"))
                            h.b.tvFeedCta.text = tr(R.string.c_ver_tienda)
                        }
                    }

                    h.b.tvFeedStoreInitial.text = storeName.firstOrNull()?.uppercaseChar()?.toString() ?: "T"
                    if (!u.storeLogoUrl.isNullOrBlank()) {
                        h.b.ivFeedStoreLogo.visibility = View.VISIBLE
                        Glide.with(h.itemView.context)
                            .load(u.storeLogoUrl)
                            .apply(GlideHelper.getOptions(h.itemView.context))
                            .circleCrop()
                            .into(h.b.ivFeedStoreLogo)
                    } else {
                        Glide.with(h.itemView.context).clear(h.b.ivFeedStoreLogo)
                        h.b.ivFeedStoreLogo.setImageDrawable(null)
                        h.b.ivFeedStoreLogo.visibility = View.GONE
                    }

                    if (!u.imageUrl.isNullOrBlank()) {
                        h.b.cardFeedImage.visibility = View.VISIBLE
                        Glide.with(h.itemView.context)
                            .load(u.imageUrl)
                            .apply(GlideHelper.getOptions(h.itemView.context))
                            .centerCrop()
                            .into(h.b.ivFeedImage)
                    } else {
                        Glide.with(h.itemView.context).clear(h.b.ivFeedImage)
                        h.b.ivFeedImage.setImageDrawable(null)
                        h.b.cardFeedImage.visibility = View.GONE
                    }

                    if (u.productPrice > 0.0) {
                        h.b.tvFeedPrice.visibility = View.VISIBLE
                        h.b.viewFeedFooterSpacer.visibility = View.GONE
                        h.b.tvFeedPrice.text = com.gomezmart.app.util.CurrencyManager.format(u.productPrice, h.itemView.context)
                    } else {
                        h.b.tvFeedPrice.visibility = View.GONE
                        h.b.viewFeedFooterSpacer.visibility = View.VISIBLE
                    }

                    h.itemView.setOnClickListener { onUpdateClick(u) }
                    h.b.tvFeedCta.setOnClickListener { onUpdateClick(u) }
                }
            }
        }
    }
}
