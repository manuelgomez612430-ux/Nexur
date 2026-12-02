package com.gomezmart.app

import android.app.Dialog
import android.content.Intent
import android.graphics.Color
import android.graphics.drawable.Drawable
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
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.DiffUtil
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.ListAdapter
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.databinding.ActivitySearchUsersBinding
import com.gomezmart.app.databinding.ItemUserSearchResultBinding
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
import com.gomezmart.app.util.GlideHelper
import com.gomezmart.app.util.IdentityGovernanceClient
import com.gomezmart.app.util.UserProfileSheetHelper
import com.gomezmart.app.util.UserRelationshipResolver
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await

class SearchUsersActivity : BaseActivity() {

    private lateinit var binding: ActivitySearchUsersBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private lateinit var adapter: UserSearchAdapter

    // Almacenamiento unificado de usuarios (UID -> Datos)
    private val allUsersMap = mutableMapOf<String, UserSearchResult>()
    private val blockedUids = mutableSetOf<String>()
    private val friendUids = mutableSetOf<String>()
    private val activeChatUids = mutableSetOf<String>()
    private val activeChatsByUid = mutableMapOf<String, UserRelationshipResolver.ExistingChatSummary>()
    private val incomingRequestsMap = mutableMapOf<String, FriendRequest>()
    private val outgoingRequestsMap = mutableMapOf<String, FriendRequest>()
    private var currentFilter = UserFilter.ALL

    private var directorySyncRegistration: ListenerRegistration? = null
    private var blockedRegistration: ListenerRegistration? = null
    private var friendsRegistration: ListenerRegistration? = null
    private var incomingReqRegistration: ListenerRegistration? = null
    private var outgoingReqRegistration: ListenerRegistration? = null
    private var roomObserveJob: kotlinx.coroutines.Job? = null
    private var chatsObserveJob: kotlinx.coroutines.Job? = null
    private var serverSearchJob: kotlinx.coroutines.Job? = null
    private var listenersStarted = false

    private enum class UserFilter { ALL, FRIENDS, REQUESTS, BUSINESSES, BUYERS }

    override fun shouldShowNexiHotelCompanion(): Boolean = false

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivitySearchUsersBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets para la cabecera y la lista inferior
        applyWindowInsets(binding.headerSearchUsers, applyTop = true, applyBottom = false)
        applyWindowInsetsHeight(binding.topHeaderBackgroundSearch, applyTop = true, applyBottom = false)
        applyWindowInsets(binding.rvUserSearchResults, applyTop = false, applyBottom = true)

        setupRecyclerView()
        setupListeners()

        when (intent.getStringExtra("INITIAL_FILTER")) {
            "FRIENDS" -> binding.chipFilterFriends.isChecked = true
            "REQUESTS" -> binding.chipFilterRequests.isChecked = true
        }
    }

    private fun setupRecyclerView() {
        adapter = UserSearchAdapter(
            onClick = { user -> showUserProfilePreview(user) },
            onQuickAction = { user -> handleQuickRowAction(user) },
            onAcceptRequest = { user -> acceptFriendRequest(user) },
            onRejectRequest = { user -> rejectFriendRequest(user) }
        )
        binding.rvUserSearchResults.layoutManager = LinearLayoutManager(this)
        binding.rvUserSearchResults.adapter = adapter
    }

    private fun showUserProfilePreview(user: UserSearchResult) {
        if (requireLoginForGuest("ver los datos de los usuarios")) return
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
        binding.cardPendingRequestsBanner.setOnClickListener {
            binding.chipFilterRequests.isChecked = true
        }

        binding.swipeRefreshUsers.setOnRefreshListener {
            lifecycleScope.launch {
                try {
                    com.gomezmart.app.data.UserDirectoryRepository.forceRefreshFromServer(this@SearchUsersActivity)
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
                if (query.length >= 2) {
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

        binding.chipGroupUserFilters.setOnCheckedStateChangeListener { _, checkedIds ->
            currentFilter = when (checkedIds.firstOrNull()) {
                R.id.chipFilterFriends -> UserFilter.FRIENDS
                R.id.chipFilterRequests -> UserFilter.REQUESTS
                R.id.chipFilterBusinesses -> UserFilter.BUSINESSES
                R.id.chipFilterBuyers -> UserFilter.BUYERS
                else -> UserFilter.ALL
            }
            refreshListView()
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
        directorySyncRegistration?.remove()
        directorySyncRegistration = com.gomezmart.app.data.UserDirectoryRepository.startRealtimeSync(this)

        // 3. Escuchar relaciones personales del usuario (bloqueados, amigos y solicitudes)
        blockedRegistration?.remove()
        friendsRegistration?.remove()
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

            outgoingReqRegistration = db.collection("friend_requests")
                .whereEqualTo("fromUid", myUid)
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
                        } else if (req.status == "ACCEPTED" && !friendUids.contains(req.toUid)) {
                            val myFriendRef = db.collection("users").document(myUid)
                                .collection("friends").document(req.toUid)
                            myFriendRef.set(
                                mapOf(
                                    "uid" to req.toUid,
                                    "name" to req.toName,
                                    "photoUrl" to (req.toPhoto ?: ""),
                                    "businessTitle" to (req.toTitle ?: "Comprador"),
                                    "since" to System.currentTimeMillis()
                                ),
                                com.google.firebase.firestore.SetOptions.merge()
                            )
                        }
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

    private fun handleQuickRowAction(user: UserSearchResult) {
        if (requireLoginForGuest("conectar con usuarios")) return
        val myUid = auth.currentUser?.uid ?: ""
        val title = user.businessTitle ?: ""
        val hasStore = hasPublishedStore(user)
        val isOwnerOrCollab = hasStore ||
            user.accountRole == "BUSINESS_OWNER" ||
            user.accountRole == "COLLABORATOR" ||
            title.contains("Colaborador", ignoreCase = true)

        val presentation = UserRelationshipResolver.resolveDirectoryRowPresentation(
            myUid = myUid,
            relation = getRelationStatus(user.uid),
            hasPublishedStore = hasStore,
            isOwnerOrCollaborator = isOwnerOrCollab,
            messagePrivacy = user.messagePrivacy,
            existingChat = activeChatsByUid[user.uid]
        )

        when (presentation.quickAction) {
            UserRelationshipResolver.RowQuickAction.OPEN_CHAT ->
                openChatWithUser(user, isMessageRequest = presentation.openAsMessageRequest)
            UserRelationshipResolver.RowQuickAction.OPEN_STORE ->
                openPublishedStoreForUser(user)
            UserRelationshipResolver.RowQuickAction.SEND_FRIEND_REQUEST ->
                promptSendFriendRequest(user)
            UserRelationshipResolver.RowQuickAction.CANCEL_FRIEND_REQUEST ->
                cancelFriendRequest(user)
            UserRelationshipResolver.RowQuickAction.ACCEPT_OR_REJECT_INCOMING_FRIEND ->
                acceptFriendRequest(user)
        }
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

    /** "Agregar amigo": envía la solicitud al instante, sin pedir mensaje. */
    private fun promptSendFriendRequest(user: UserSearchResult) {
        if (requireLoginForGuest("enviar solicitudes de amistad")) return
        val myUid = auth.currentUser?.uid ?: return
        val (myName, myPhoto, myTitle) = getMySenderProfile()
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
                val msg = if (status == FriendRelationStatus.FRIENDS) {
                    "¡Ahora tú y ${user.name} son amigos! 🤝✨"
                } else {
                    "✅ Solicitud enviada a ${user.name}. Te avisaremos cuando la acepte."
                }
                Toast.makeText(this@SearchUsersActivity, msg, Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this@SearchUsersActivity, "No se pudo enviar la solicitud", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun cancelFriendRequest(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        AlertDialog.Builder(this)
            .setTitle("Cancelar solicitud")
            .setMessage("¿Deseas cancelar la solicitud enviada a ${user.name}?")
            .setPositiveButton("Sí, cancelar") { _, _ ->
                lifecycleScope.launch {
                    SocialRepository.cancelFriendRequest(db, myUid, user.uid)
                        .onSuccess {
                            Toast.makeText(this@SearchUsersActivity, "Solicitud cancelada", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure {
                            Toast.makeText(this@SearchUsersActivity, "No se pudo cancelar", Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton("No", null)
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
                Toast.makeText(this@SearchUsersActivity, "¡Ahora son amigos con ${user.name}! 🤝", Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(this@SearchUsersActivity, "Error al aceptar solicitud", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun rejectFriendRequest(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            SocialRepository.rejectFriendRequest(db, myUid, user.uid)
                .onSuccess {
                    Toast.makeText(this@SearchUsersActivity, "Solicitud rechazada", Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(this@SearchUsersActivity, "Error al rechazar solicitud", Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun confirmRemoveFriend(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        AlertDialog.Builder(this)
            .setTitle("Eliminar de amigos")
            .setMessage("¿Deseas quitar a ${user.name} de tu lista de amigos?")
            .setPositiveButton("Eliminar") { _, _ ->
                lifecycleScope.launch {
                    SocialRepository.removeFriend(db, myUid, user.uid)
                        .onSuccess {
                            Toast.makeText(this@SearchUsersActivity, "${user.name} eliminado de tus amigos", Toast.LENGTH_SHORT).show()
                        }
                        .onFailure {
                            Toast.makeText(this@SearchUsersActivity, "No se pudo eliminar", Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton("Cancelar", null)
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
                val snap = db.collection("users").document(ownerUid).collection("settings").get().await()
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
                        "LOANS" -> "💰 Préstamos"
                        else -> "🛒 Tienda"
                    })
                }
                when {
                    stores.isEmpty() -> {
                        Toast.makeText(this@SearchUsersActivity, "Esta tienda ya no está publicada en el Mercado", Toast.LENGTH_SHORT).show()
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
                            .setTitle("Tiendas publicadas de ${user.name}")
                            .setItems(labels) { _, which ->
                                val (bType, sName, _) = stores[which]
                                val intent = Intent(this@SearchUsersActivity, StoreProfileActivity::class.java).apply {
                                    putExtra("STORE_ID", ownerUid)
                                    putExtra("STORE_NAME", sName)
                                    putExtra("FORCE_RUBRO", bType)
                                }
                                startActivityWithFade(intent)
                            }
                            .setNegativeButton("Cancelar", null)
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
        binding.pbLoadingSearch.visibility = View.GONE
        binding.swipeRefreshUsers.isRefreshing = false

        val query = binding.etSearchUserAdd.text.toString().trim()
        val normalizedQuery = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(query)

        // Cada UID único en Room representa una cuenta real: respetamos bloqueos y privacidad sin borrar homónimos
        val visibleUsers = allUsersMap.values.filter { user ->
            if (blockedUids.contains(user.uid)) return@filter false
            user.allowDirectorySearch ||
                friendUids.contains(user.uid) ||
                incomingRequestsMap.containsKey(user.uid) ||
                outgoingRequestsMap.containsKey(user.uid) ||
                activeChatUids.contains(user.uid)
        }

        val friendsCount = visibleUsers.count { getRelationStatus(it.uid) == FriendRelationStatus.FRIENDS }
        val requestsCount = visibleUsers.count { getRelationStatus(it.uid) == FriendRelationStatus.REQUEST_RECEIVED }
        val sentCount = visibleUsers.count { getRelationStatus(it.uid) == FriendRelationStatus.REQUEST_SENT }
        binding.chipFilterFriends.text = "🤝 Amigos ($friendsCount)"
        binding.chipFilterRequests.text = if (sentCount > 0) {
            "📩 Solicitudes ($requestsCount · $sentCount enviada${if (sentCount == 1) "" else "s"})"
        } else {
            "📩 Solicitudes ($requestsCount)"
        }

        // Banner rápido de solicitudes pendientes (solo cuando hay solicitudes y no estamos ya en ese filtro)
        if (requestsCount > 0 && currentFilter != UserFilter.REQUESTS) {
            binding.cardPendingRequestsBanner.visibility = View.VISIBLE
            binding.tvPendingRequestsBannerText.text = if (requestsCount == 1) {
                "Tienes 1 solicitud de amistad pendiente"
            } else {
                "Tienes $requestsCount solicitudes de amistad pendientes"
            }
        } else {
            binding.cardPendingRequestsBanner.visibility = View.GONE
        }

        val byCategory = when (currentFilter) {
            UserFilter.ALL -> visibleUsers
            UserFilter.FRIENDS -> visibleUsers.filter { getRelationStatus(it.uid) == FriendRelationStatus.FRIENDS }
            // Recibidas primero (por el orden de abajo) y luego las enviadas, que se pueden cancelar.
            UserFilter.REQUESTS -> visibleUsers.filter {
                val rel = getRelationStatus(it.uid)
                rel == FriendRelationStatus.REQUEST_RECEIVED || rel == FriendRelationStatus.REQUEST_SENT
            }
            UserFilter.BUSINESSES -> visibleUsers.filter { isBusinessUser(it) }
            UserFilter.BUYERS -> visibleUsers.filter { !isBusinessUser(it) }
        }

        // Privacidad Zero-PII: búsqueda sin tildes solo por nombre público, negocio o alias público válido (NUNCA por correo)
        val handleQuery = query.removePrefix("@").lowercase()
        val filtered = if (query.isEmpty()) {
            byCategory
        } else {
            byCategory.filter { user ->
                val normName = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.name)
                val normRole = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.businessTitle)
                val normBiz = com.gomezmart.app.util.UserProfileSyncHelper.normalizeForSearch(user.primaryBusinessName)
                // Buscar por @usuario solo entre amigos (puede salir del correo).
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
        }.sortedWith(
            compareByDescending<UserSearchResult> { getRelationStatus(it.uid) == FriendRelationStatus.REQUEST_RECEIVED }
                .thenByDescending { getRelationStatus(it.uid) == FriendRelationStatus.FRIENDS }
                .thenByDescending { activeChatUids.contains(it.uid) }
                .thenByDescending { it.isVerified || isBusinessUser(it) }
                .thenByDescending { !it.photoUrl.isNullOrBlank() }
                .thenBy { it.name.lowercase() }
        )

        val label = when (currentFilter) {
            UserFilter.ALL -> "Comunidad"
            UserFilter.FRIENDS -> "Mis amigos"
            UserFilter.REQUESTS -> "Solicitudes recibidas y enviadas"
            UserFilter.BUSINESSES -> "Negocios y tiendas"
            UserFilter.BUYERS -> "Compradores"
        }
        binding.tvTitleUserList.text = "$label (${filtered.size})"

        val myUid = auth.currentUser?.uid ?: ""
        val rows = filtered.map { user ->
            val relation = getRelationStatus(user.uid)
            val note = if (relation == FriendRelationStatus.REQUEST_RECEIVED) {
                incomingRequestsMap[user.uid]?.note.orEmpty()
            } else {
                ""
            }
            val hasStore = hasPublishedStore(user)
            val title = user.businessTitle ?: ""
            val isOwnerOrCollab = hasStore ||
                user.accountRole == "BUSINESS_OWNER" ||
                user.accountRole == "COLLABORATOR" ||
                title.contains("Colaborador", ignoreCase = true)
            val basePresentation = UserRelationshipResolver.resolveDirectoryRowPresentation(
                myUid = myUid,
                relation = relation,
                hasPublishedStore = hasStore,
                isOwnerOrCollaborator = isOwnerOrCollab,
                messagePrivacy = user.messagePrivacy,
                existingChat = activeChatsByUid[user.uid]
            )
            // En "Solicitudes", las enviadas siempre muestran "Cancelar" (aunque ya haya chat).
            val presentation = if (currentFilter == UserFilter.REQUESTS && relation == FriendRelationStatus.REQUEST_SENT) {
                basePresentation.copy(
                    quickAction = UserRelationshipResolver.RowQuickAction.CANCEL_FRIEND_REQUEST,
                    badgeText = "✕ Cancelar",
                    badgeStyle = UserRelationshipResolver.BadgeStyle.AMBER,
                    secondaryStatusHint = "⏳ Solicitud enviada · esperando respuesta"
                )
            } else basePresentation
            UserSearchRowUi(
                user = user,
                relation = relation,
                requestNote = note,
                hasPublishedStore = hasStore,
                presentation = presentation
            )
        }
        adapter.submitList(rows)

        val isEmpty = filtered.isEmpty()
        binding.layoutEmptyUsers.visibility = if (isEmpty) View.VISIBLE else View.GONE
        binding.swipeRefreshUsers.visibility = if (isEmpty) View.GONE else View.VISIBLE
        if (isEmpty) {
            binding.tvEmptyUsersTitle.text = when {
                query.isNotEmpty() -> "Sin resultados para \"$query\""
                currentFilter == UserFilter.FRIENDS -> "Aún no tienes amigos agregados"
                currentFilter == UserFilter.REQUESTS -> "No tienes solicitudes pendientes"
                else -> "No hay usuarios en esta categoría"
            }
            binding.tvEmptyUsersSubtitle.text = when {
                query.isNotEmpty() -> "Prueba con otro nombre o nombre de negocio, o cambia al filtro Todos."
                currentFilter == UserFilter.FRIENDS -> "Explora el directorio en 'Todos' y toca '+ Conectar' para agregar amigos."
                currentFilter == UserFilter.REQUESTS -> "Aquí verás las solicitudes de amistad que recibes y las que envías (puedes cancelarlas mientras no las acepten)."
                else -> "Desliza hacia abajo para actualizar la lista."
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
        incomingReqRegistration?.remove()
        outgoingReqRegistration?.remove()
    }

    private fun showFriendQrOptionsDialog() {
        if (requireLoginForGuest("usar tu Código QR de amistad")) return
        val options = arrayOf(
            "🪪 Mostrar mi Código QR de Amistad",
            "📷 Escanear QR de un Amigo"
        )
        AlertDialog.Builder(this)
            .setTitle("Conectar por Código QR 🤝")
            .setItems(options) { _, which ->
                if (which == 0) showMyFriendQrDialog() else startFriendQrScanner()
            }
            .setNegativeButton("Cerrar", null)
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
                text = "Pide a tu amigo que escanee este QR desde Comunidad y Usuarios. Tu teléfono y correo siguen protegidos 🔒."
                textSize = 12f
                gravity = android.view.Gravity.CENTER
                setTextColor(Color.parseColor("#64748B"))
            }
            container.addView(iv)
            container.addView(tvName)
            container.addView(tvHint)

            AlertDialog.Builder(this)
                .setTitle("Mi Código QR GoMezMart")
                .setView(container)
                .setPositiveButton("Listo", null)
                .show()
        } catch (e: Exception) {
            Toast.makeText(this, "No se pudo generar el QR: ${e.message}", Toast.LENGTH_SHORT).show()
        }
    }

    private fun startFriendQrScanner() {
        val options = com.google.mlkit.vision.codescanner.GmsBarcodeScannerOptions.Builder()
            .setBarcodeFormats(com.google.mlkit.vision.barcode.common.Barcode.FORMAT_QR_CODE)
            .enableAutoZoom()
            .build()

        com.google.mlkit.vision.codescanner.GmsBarcodeScanning.getClient(this, options).startScan()
            .addOnSuccessListener { barcode ->
                val raw = barcode.rawValue ?: ""
                val targetUid = when {
                    raw.startsWith("gomezmart://friend?uid=") -> raw.substringAfter("gomezmart://friend?uid=").substringBefore("&")
                    else -> ""
                }
                if (targetUid.isBlank()) {
                    Toast.makeText(this, "Código QR no válido para GoMezMart", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                if (targetUid == auth.currentUser?.uid) {
                    Toast.makeText(this, "Ese es tu propio código QR 😄", Toast.LENGTH_SHORT).show()
                    return@addOnSuccessListener
                }
                loadAndPreviewUserByUid(targetUid)
            }
            .addOnFailureListener {
                Toast.makeText(this, "No se pudo abrir el escáner QR", Toast.LENGTH_SHORT).show()
            }
    }

    private fun loadAndPreviewUserByUid(targetUid: String) {
        val existing = allUsersMap[targetUid]
        if (existing != null) {
            showUserProfilePreview(existing)
            return
        }

        val loading = AlertDialog.Builder(this)
            .setMessage("Buscando perfil del usuario...")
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
                    Toast.makeText(this@SearchUsersActivity, "Esta cuenta ya no está disponible", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val status = (mainDoc.getString("accountStatus") ?: profileDoc.getString("accountStatus") ?: "ACTIVE")
                    .uppercase(java.util.Locale.ROOT)
                val isBanned = (mainDoc.getBoolean("is_banned") == true) ||
                    (mainDoc.getBoolean("isBanned") == true) ||
                    (profileDoc.getBoolean("is_banned") == true)
                if (status in setOf("DELETED", "MERGED") || isBanned) {
                    Toast.makeText(this@SearchUsersActivity, "Esta cuenta ya no está disponible", Toast.LENGTH_SHORT).show()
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
                Toast.makeText(this@SearchUsersActivity, "No se encontró el usuario del QR", Toast.LENGTH_SHORT).show()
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

    data class UserSearchRowUi(
        val user: UserSearchResult,
        val relation: FriendRelationStatus,
        val requestNote: String,
        val hasPublishedStore: Boolean,
        val presentation: UserRelationshipResolver.DirectoryRowPresentation
    )

    private class UserSearchDiffCallback : DiffUtil.ItemCallback<UserSearchRowUi>() {
        override fun areItemsTheSame(oldItem: UserSearchRowUi, newItem: UserSearchRowUi): Boolean =
            oldItem.user.uid == newItem.user.uid

        override fun areContentsTheSame(oldItem: UserSearchRowUi, newItem: UserSearchRowUi): Boolean =
            oldItem == newItem
    }

    inner class UserSearchAdapter(
        private val onClick: (UserSearchResult) -> Unit,
        private val onQuickAction: (UserSearchResult) -> Unit,
        private val onAcceptRequest: (UserSearchResult) -> Unit,
        private val onRejectRequest: (UserSearchResult) -> Unit
    ) : ListAdapter<UserSearchRowUi, UserSearchAdapter.ViewHolder>(UserSearchDiffCallback()) {

        inner class ViewHolder(val b: ItemUserSearchResultBinding) : RecyclerView.ViewHolder(b.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ViewHolder(ItemUserSearchResultBinding.inflate(LayoutInflater.from(parent.context), parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val row = getItem(position)
            val user = row.user
            val title = user.businessTitle ?: ""
            val isOwner = user.accountRole == "BUSINESS_OWNER" ||
                (row.hasPublishedStore && !title.contains("Colaborador", ignoreCase = true))
            val isCollab = user.accountRole == "COLLABORATOR" ||
                title.contains("Colaborador", ignoreCase = true)

            // Fila 1: Nombre completo + Check verificado oficial; Fila 2: [Plan pill] · Rol limpio
            holder.b.tvSearchUserName.text = user.name
            com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(holder.b.ivSearchUserVerified, user.isVerified)
            com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(holder.b.tvSearchUserPlanBadge, user.planTier, compact = true)
            com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
                avatarCard = holder.b.cardSearchUserAvatar,
                planTier = user.planTier,
                size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                outerGoldRingView = holder.b.viewSearchUserGoldRing
            )

            val roleText = when {
                isOwner && title.isNotBlank() -> title
                isCollab && title.isNotBlank() -> title
                else -> "Comprador"
            }
            holder.b.tvSearchUserRole.text = roleText
            holder.b.tvSearchUserRole.background = null
            holder.b.tvSearchUserRole.setPadding(0, 0, 0, 0)

            val planVisible = holder.b.tvSearchUserPlanBadge.visibility == View.VISIBLE
            holder.b.tvSearchUserMetaDot.visibility = if (planVisible && roleText.isNotBlank()) View.VISIBLE else View.GONE

            when {
                isOwner -> holder.b.tvSearchUserRole.setTextColor(Color.parseColor("#B45309"))
                isCollab -> holder.b.tvSearchUserRole.setTextColor(Color.parseColor("#6D28D9"))
                else -> holder.b.tvSearchUserRole.setTextColor(Color.parseColor("#059669"))
            }

            if (row.presentation.secondaryStatusHint.isNotBlank()) {
                holder.b.tvSearchUserSecondaryStatus.visibility = View.VISIBLE
                holder.b.tvSearchUserSecondaryStatus.text = row.presentation.secondaryStatusHint
            } else {
                holder.b.tvSearchUserSecondaryStatus.visibility = View.GONE
            }

            if (row.presentation.quickAction == UserRelationshipResolver.RowQuickAction.ACCEPT_OR_REJECT_INCOMING_FRIEND) {
                holder.b.layoutFriendRequestRowActions.visibility = View.VISIBLE
                holder.b.tvSearchUserActionBadge.visibility = View.GONE
                if (row.requestNote.isNotBlank()) {
                    holder.b.tvSearchUserRequestNote.visibility = View.VISIBLE
                    holder.b.tvSearchUserRequestNote.text = "💬 \"${row.requestNote}\""
                } else {
                    holder.b.tvSearchUserRequestNote.visibility = View.GONE
                }
                holder.b.btnAcceptFriendRow.setOnClickListener { onAcceptRequest(user) }
                holder.b.btnRejectFriendRow.setOnClickListener { onRejectRequest(user) }
            } else {
                holder.b.layoutFriendRequestRowActions.visibility = View.GONE
                holder.b.tvSearchUserRequestNote.visibility = View.GONE
                holder.b.tvSearchUserActionBadge.visibility = View.VISIBLE
                holder.b.tvSearchUserActionBadge.text = row.presentation.badgeText

                when (row.presentation.badgeStyle) {
                    UserRelationshipResolver.BadgeStyle.EMERALD -> {
                        holder.b.tvSearchUserActionBadge.setTextColor(Color.parseColor("#047857"))
                        holder.b.tvSearchUserActionBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                    }
                    UserRelationshipResolver.BadgeStyle.AMBER -> {
                        holder.b.tvSearchUserActionBadge.setTextColor(Color.parseColor("#B45309"))
                        holder.b.tvSearchUserActionBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    }
                    UserRelationshipResolver.BadgeStyle.PURPLE -> {
                        holder.b.tvSearchUserActionBadge.setTextColor(Color.parseColor("#6D28D9"))
                        holder.b.tvSearchUserActionBadge.setBackgroundResource(R.drawable.bg_pill_purple_light)
                    }
                }
                holder.b.tvSearchUserActionBadge.setOnClickListener { onQuickAction(user) }
            }

            holder.b.tvSearchUserInitial.text = if (user.name.isNotEmpty()) user.name[0].uppercaseChar().toString() else "?"

            if (!user.photoUrl.isNullOrEmpty()) {
                holder.b.ivSearchUserPhoto.visibility = View.VISIBLE
                Glide.with(holder.itemView.context)
                    .load(user.photoUrl)
                    .apply(GlideHelper.getOptions(holder.itemView.context))
                    .circleCrop()
                    .into(holder.b.ivSearchUserPhoto)
            } else {
                Glide.with(holder.itemView.context).clear(holder.b.ivSearchUserPhoto)
                holder.b.ivSearchUserPhoto.setImageDrawable(null)
                holder.b.ivSearchUserPhoto.visibility = View.GONE
            }

            holder.itemView.setOnClickListener { onClick(user) }
        }
    }
}
