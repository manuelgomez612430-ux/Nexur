package com.gomezmart.app.fragment

import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.graphics.Typeface
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.fragment.app.Fragment
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.card.MaterialCardView
import com.google.firebase.Timestamp
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.gomezmart.app.*
import com.gomezmart.app.data.ChatDatabase
import com.gomezmart.app.data.DirectChat
import com.gomezmart.app.data.DirectoryUserEntity
import com.gomezmart.app.data.LocalChatEntity
import com.gomezmart.app.data.UserDirectoryRepository
import com.gomezmart.app.databinding.FragmentBuyerChatsBinding
import com.gomezmart.app.util.CanonicalUserIdentityResolver
import com.gomezmart.app.util.ChatBackupBottomSheetHelper
import com.gomezmart.app.util.ChatCloudRecoveryManager
import com.gomezmart.app.util.ChatRelayManager
import com.gomezmart.app.util.ChatRelayManager.toDirectChat
import com.gomezmart.app.util.NexiChatSyncBottomSheet
import com.gomezmart.app.util.SystemAnnouncementsRepository
import com.gomezmart.app.util.UserDeduplicationHelper
import com.gomezmart.app.util.UserPlanVisualHelper
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.*
import com.gomezmart.app.util.tr

class BuyerChatsFragment : Fragment() {

    private var _binding: FragmentBuyerChatsBinding? = null
    // Pestañas Personal | Negocio (chat del negocio separado del personal)
    private var businessInbox: com.gomezmart.app.businesschat.BusinessInboxController? = null
    private val binding get() = _binding!!

    private lateinit var activeChatsAdapter: ActiveChatsAdapter
    private lateinit var friendsListAdapter: FriendsListAdapter
    private lateinit var unifiedRequestsAdapter: UnifiedRequestsAdapter
    private val registrations = mutableListOf<ListenerRegistration>()
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()

    private data class LiveParticipantProfile(
        val name: String = "",
        val photoUrl: String = "",
        val title: String = "",
        val bizLogoUrl: String = "",
        val username: String = "",
        val accountStatus: String = "ACTIVE", // ACTIVE, DELETED, MERGED
        val mergedIntoUid: String = "",
        val planTier: UserPlanVisualHelper.PlanTier = UserPlanVisualHelper.PlanTier.NORMAL,
        val planExpiresAt: Long = 0L,
        val isVerified: Boolean = false
    )

    private val directoryProfilesByUid = mutableMapOf<String, DirectoryUserEntity>()
    private val otherDirProfiles = mutableMapOf<String, LiveParticipantProfile>()
    private val otherRootProfiles = mutableMapOf<String, LiveParticipantProfile>()
    private val otherUserProfiles = mutableMapOf<String, LiveParticipantProfile>()
    private val profileFetchesInFlight = mutableSetOf<String>()
    private var listenersPausedOnStop = false
    private var pauseListenersJob: Job? = null
    private var roomObserveJob: Job? = null
    private var directoryObserveJob: Job? = null
    private var typingObserveJob: Job? = null
    private var activeTypingChatIds: Set<String> = emptySet()
    private var isReceiverRegistered = false

    private val newChatMessageReceiver = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            if (_binding != null) {
                applyCurrentChatsFilter()
            }
        }
    }

    data class ChatRowItem(
        val chat: DirectChat,
        val isPinned: Boolean = false,
        val isMuted: Boolean = false,
        val lastMessageSenderId: String = "",
        val lastMessageStatus: String = "SENT",
        val lastMessageType: String = "TEXT",
        val otherUsername: String = "",
        val otherAccountStatus: String = "ACTIVE",
        val mergedIntoUid: String = "",
        val otherPlanTier: String = "FREE",
        val otherPlanExpiresAt: Long = 0L,
        val otherIsVerified: Boolean = false
    )

    private enum class ChatsTab { ALL, UNREAD, FRIENDS }
    private var currentChatsTab = ChatsTab.ALL
    private var allActiveRows = listOf<ChatRowItem>()
    private var allMessageRequestRows = listOf<ChatRowItem>()
    private var localDirectRows = listOf<ChatRowItem>()
    private var allFriends = listOf<com.gomezmart.app.data.FriendProfile>()
    private var incomingFriendRequests = listOf<com.gomezmart.app.data.FriendRequest>()
    private var outgoingFriendRequests = listOf<com.gomezmart.app.data.FriendRequest>()
    private val blockedUids = mutableSetOf<String>()

    private var globalSystemEntries: List<Pair<Long, String>> = emptyList()
    private var privateSystemEntries: List<Pair<Long, String>> = emptyList()
    private var unregisterSystemReadCallback: (() -> Unit)? = null

    private class CachedParticipant(
        val dir: LiveParticipantProfile?,
        val root: LiveParticipantProfile?,
        val fetchedAt: Long
    )

    companion object {
        private const val PROFILE_CACHE_TTL_MS = 15 * 60_000L
        private const val LISTENER_PAUSE_DELAY_MS = 2 * 60_000L
        private const val PROFILE_BATCH_SIZE = 30
        /** Perfiles de contactos leídos en esta sesión de la app (vive mientras viva el proceso). */
        private val sessionProfileCache = java.util.concurrent.ConcurrentHashMap<String, CachedParticipant>()

        private var lastCachedUid: String? = null
        private var cachedActiveRows: List<ChatRowItem>? = null
        private var cachedMessageRequests: List<ChatRowItem>? = null
        private var cachedFriends: List<com.gomezmart.app.data.FriendProfile>? = null
        private var cachedFriendRequests: List<com.gomezmart.app.data.FriendRequest>? = null
        private var cachedOutgoingFriendRequests: List<com.gomezmart.app.data.FriendRequest>? = null
    }

    override fun onCreateView(inflater: LayoutInflater, container: ViewGroup?, savedInstanceState: Bundle?): View {
        _binding = FragmentBuyerChatsBinding.inflate(inflater, container, false)
        return binding.root
    }

    override fun onViewCreated(view: View, savedInstanceState: Bundle?) {
        super.onViewCreated(view, savedInstanceState)

        val base = activity as? BaseActivity
        base?.applyWindowInsets(binding.headerBuyerChats, applyTop = true, applyBottom = false, applyHorizontal = true)
        base?.applyWindowInsets(binding.layoutChatsSection, applyTop = false, applyBottom = false, applyHorizontal = true)
        base?.applyWindowInsets(binding.layoutBusinessSection, applyTop = false, applyBottom = false, applyHorizontal = true)
        businessInbox = com.gomezmart.app.businesschat.BusinessInboxController(requireContext(), binding).also { it.setup() }

        if (activity is MailboxActivity || arguments?.getBoolean("SHOW_BACK_BUTTON") == true) {
            binding.btnBackBuyerChats.visibility = View.VISIBLE
            binding.btnBackBuyerChats.setOnClickListener { activity?.finish() }
            val fabBaseMargin = (18 * resources.displayMetrics.density).toInt()
            androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(binding.fabNewChatCommunity) { v, insets ->
                val navBottom = insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.navigationBars()).bottom
                val lp = v.layoutParams as? ViewGroup.MarginLayoutParams
                if (lp != null) {
                    lp.bottomMargin = fabBaseMargin + navBottom
                    v.layoutParams = lp
                }
                insets
            }
        } else {
            binding.btnBackBuyerChats.visibility = View.GONE
        }

        val isGuest = base?.isGuestUser() == true
        if (isGuest) {
            binding.cardGuestInfoBanner.visibility = View.VISIBLE
            binding.btnGuestLoginBanner.setOnClickListener {
                val intent = Intent(requireContext(), LoginActivity::class.java)
                intent.flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK
                startActivity(intent)
                activity?.finish()
            }
        } else {
            binding.cardGuestInfoBanner.visibility = View.GONE
        }

        setupRecyclerViews()
        setupListeners()
        refreshBackupBanner()
        loadActiveChats()

        val initialTab = arguments?.getString("INITIAL_TAB")
            ?: activity?.intent?.getStringExtra("INITIAL_TAB")
        when (initialTab?.uppercase()) {
            "REQUESTS", "FRIENDS" -> binding.chipChatsFriends.isChecked = true
        }
        openBusinessTabOnStart = initialTab?.uppercase() == "BUSINESS"
    }

    private var openBusinessTabOnStart = false

    // En modo invitado la tarjeta "Inicia sesión para chatear" va centrada; el estado vacío no se muestra encima.
    private fun isGuestMode(): Boolean = (activity as? BaseActivity)?.isGuestUser() == true

    private fun refreshBackupBanner() {
        if (_binding == null) return
        val prefs = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val quotaWarning = prefs.getBoolean("chat_backup_quota_warning", false)
        binding.cardChatBackupBanner.visibility = if (quotaWarning) View.VISIBLE else View.GONE
        refreshCloudSyncHintBanner()
    }

    private fun refreshCloudSyncHintBanner() {
        if (_binding == null) return
        val base = activity as? BaseActivity
        val isGuest = base?.isGuestUser() == true || auth.currentUser == null || auth.currentUser?.isAnonymous == true
        if (isGuest || currentChatsTab != ChatsTab.ALL) {
            binding.cardCloudSyncHint.visibility = View.GONE
            return
        }
        // Solo si en esta instalación no se cerró ni se sincronizó ya, y existe una copia de seguridad
        // en la nube con más chats de los que hay en el teléfono (p. ej. tras instalar o reinstalar).
        val ctx = requireContext()
        val myUid = auth.currentUser?.uid.orEmpty()
        if (myUid.isBlank() || isCloudSyncHintClosed(ctx, myUid)) {
            binding.cardCloudSyncHint.visibility = View.GONE
            return
        }
        val backupChats = cloudBackupChatsCount
        if (backupChats == null) {
            binding.cardCloudSyncHint.visibility = View.GONE
            checkCloudBackupForMissingChats(myUid)
            return
        }
        val showHint = backupChats > localDirectRows.size
        binding.cardCloudSyncHint.visibility = if (showHint) View.VISIBLE else View.GONE
        if (showHint) {
            val missing = backupChats - localDirectRows.size
            binding.tvCloudSyncHintTitle.text = if (localDirectRows.isEmpty()) {
                tr(com.gomezmart.app.R.string.c_no_ves_tus_mensajes_anteriores)
            } else {
                tr(com.gomezmart.app.R.string.c_tienes_chats_en_tu_copia_de)
            }
            binding.tvCloudSyncHintSubtitle.text = if (missing == 1) {
                tr(com.gomezmart.app.R.string.c_encontramos_1_chat_en_tu_copia)
            } else {
                tr(com.gomezmart.app.R.string.c_encontramos_chats_en_tu_copia_de, missing)
            }
        }
    }

    /** Chats que tiene la copia de seguridad del usuario en la nube (null = aún no se consultó). */
    private var cloudBackupChatsCount: Int? = null
    private var cloudBackupCheckRunning = false

    private fun checkCloudBackupForMissingChats(myUid: String) {
        if (cloudBackupCheckRunning) return
        cloudBackupCheckRunning = true
        val appCtx = requireContext().applicationContext
        viewLifecycleOwner.lifecycleScope.launch {
            val count = withContext(Dispatchers.IO) {
                com.gomezmart.app.util.ChatBackupManager.syncRemoteBackupMetadata(appCtx)
                val prefs = appCtx.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
                if (prefs.getLong("chat_backup_bytes", 0L) > 0L) prefs.getInt("chat_backup_chats_count", 0) else 0
            }
            cloudBackupCheckRunning = false
            if (auth.currentUser?.uid != myUid) return@launch
            cloudBackupChatsCount = count
            refreshCloudSyncHintBanner()
        }
    }

    /**
     * La marca de "cerrado" vive en `noBackupFilesDir`, que Android no copia a la nube: al reinstalar
     * la app el aviso puede volver a aparecer si se detecta una copia con chats que faltan.
     */
    private fun cloudSyncHintFlag(ctx: Context, uid: String) = java.io.File(ctx.noBackupFilesDir, "cloud_sync_hint_closed_$uid")

    private fun isCloudSyncHintClosed(ctx: Context, uid: String): Boolean = cloudSyncHintFlag(ctx, uid).exists()

    private fun closeCloudSyncHint() {
        val ctx = context ?: return
        val uid = auth.currentUser?.uid.orEmpty()
        if (uid.isNotBlank()) runCatching { cloudSyncHintFlag(ctx, uid).createNewFile() }
        _binding?.cardCloudSyncHint?.visibility = View.GONE
    }

    private fun setupRecyclerViews() {
        activeChatsAdapter = ActiveChatsAdapter(
            onClick = { row -> openExistingChat(row.chat) },
            onLongClick = { row -> showChatOptionsSheet(row) }
        )
        friendsListAdapter = FriendsListAdapter(
            onFriendClick = { item ->
                if (!item.isPendingRequest) {
                    openChatWithUser(
                        UserSearchResult(
                            uid = item.uid,
                            name = item.name,
                            photoUrl = item.photoUrl,
                            businessTitle = item.businessTitle,
                            businessLogoUrl = null
                        )
                    )
                }
            },
            onFriendLongClick = { item ->
                if (!item.isPendingRequest) showFriendOptionsDialog(item)
            },
            onAcceptRequest = { item -> acceptFriendRequestFromChats(item) },
            onRejectRequest = { item -> rejectFriendRequestFromChats(item) },
            onCancelRequest = { item -> cancelOutgoingFriendRequestFromChats(item) }
        )
        unifiedRequestsAdapter = UnifiedRequestsAdapter()

        binding.rvChats.layoutManager = LinearLayoutManager(requireContext())
        binding.rvChats.adapter = activeChatsAdapter
    }

    private fun setupListeners() {
        binding.fabNewChatCommunity.setOnClickListener {
            startActivity(Intent(requireContext(), SearchUsersActivity::class.java))
        }

        binding.rowPendingRequestsStrip.setOnClickListener {
            binding.chipChatsFriends.isChecked = true
        }

        binding.btnEmptyOpenCommunity.setOnClickListener {
            startActivity(Intent(requireContext(), SearchUsersActivity::class.java))
        }

        val launchNexiCloudSync = View.OnClickListener {
            activity?.let { act ->
                NexiChatSyncBottomSheet.show(act, autoStart = true) {
                    refreshCloudSyncHintBanner()
                    applyCurrentChatsFilter()
                }
            }
        }
        // Desde el aviso: recuperar y no volver a mostrarlo en esta instalación
        val restoreFromHint = View.OnClickListener { v ->
            closeCloudSyncHint()
            launchNexiCloudSync.onClick(v)
        }
        binding.cardCloudSyncHint.setOnClickListener(restoreFromHint)
        binding.btnQuickCloudSync.setOnClickListener(restoreFromHint)
        binding.btnCloseCloudSyncHint.setOnClickListener { closeCloudSyncHint() }
        binding.btnEmptySyncCloud.setOnClickListener(launchNexiCloudSync)

        val openBackupSheet = View.OnClickListener {
            val prefs = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            prefs.edit().putBoolean("chat_backup_quota_warning", false).apply()
            refreshBackupBanner()
            activity?.let { act ->
                ChatBackupBottomSheetHelper.show(act) {
                    refreshCloudSyncHintBanner()
                    applyCurrentChatsFilter()
                }
            }
        }
        binding.btnChatBackupSettings.setOnClickListener(openBackupSheet)
        binding.cardChatBackupBanner.setOnClickListener(openBackupSheet)

        binding.chipGroupChatsTabs.setOnCheckedStateChangeListener { _, checkedIds ->
            currentChatsTab = when (checkedIds.firstOrNull()) {
                R.id.chipChatsUnread -> ChatsTab.UNREAD
                R.id.chipChatsFriends -> ChatsTab.FRIENDS
                else -> ChatsTab.ALL
            }
            binding.etSearchUserChat.hint = when (currentChatsTab) {
                ChatsTab.FRIENDS -> tr(com.gomezmart.app.R.string.c_buscar_amigos_o_solicitudes)
                ChatsTab.UNREAD -> tr(com.gomezmart.app.R.string.c_buscar_en_no_leidos)
                ChatsTab.ALL -> tr(com.gomezmart.app.R.string.c_buscar_chats_o_personas)
            }
            applyCurrentChatsFilter()
        }

        binding.etSearchUserChat.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyCurrentChatsFilter()
            }
            override fun afterTextChanged(s: Editable?) {}
        })
    }

    private fun buildEffectiveParticipantProfile(uid: String): LiveParticipantProfile? {
        val roomDir = directoryProfilesByUid[uid]
        val liveDir = otherDirProfiles[uid]
        val liveRoot = otherRootProfiles[uid]
        if (roomDir == null && liveDir == null && liveRoot == null) return null

        val rootStatus = liveRoot?.accountStatus?.uppercase()?.trim().orEmpty()
        val dirStatus = (liveDir?.accountStatus ?: roomDir?.accountStatus)?.uppercase()?.trim().orEmpty()
        val finalStatus = when {
            rootStatus == "DELETED" || rootStatus == "MERGED" -> rootStatus
            dirStatus.isNotBlank() -> dirStatus
            rootStatus.isNotBlank() -> rootStatus
            else -> "ACTIVE"
        }

        val finalTitle = liveDir?.title?.takeIf { it.isNotBlank() }
            ?: roomDir?.businessTitle?.takeIf { it.isNotBlank() }
            ?: liveRoot?.title?.takeIf { it.isNotBlank() }
            ?: "Comprador"

        // Prioridad estricta de autoridad para nombre: user_directory (live > Room) > users/{uid} canónico.
        // Nunca permite que un `displayName` obsoleto en `users/{uid}` pise el nombre canónico del directorio.
        val finalName = CanonicalUserIdentityResolver.resolveBestPeerName(
            directoryName = liveDir?.name?.takeIf { it.isNotBlank() } ?: roomDir?.displayName,
            userRootName = liveRoot?.name,
            fallbackName = null,
            title = finalTitle,
            defaultFallback = ""
        )

        val finalPhoto = liveDir?.photoUrl?.takeIf { it.isNotBlank() }
            ?: roomDir?.photoUrl?.takeIf { it.isNotBlank() }
            ?: liveRoot?.photoUrl.orEmpty()

        val finalBizLogo = liveDir?.bizLogoUrl?.takeIf { it.isNotBlank() }
            ?: roomDir?.businessLogoUrl?.takeIf { it.isNotBlank() }
            ?: liveRoot?.bizLogoUrl.orEmpty()

        val finalUsername = liveDir?.username?.takeIf { it.isNotBlank() }
            ?: roomDir?.username?.takeIf { it.isNotBlank() }
            ?: liveRoot?.username.orEmpty()

        val finalMerged = liveRoot?.mergedIntoUid?.takeIf { it.isNotBlank() }
            ?: roomDir?.mergedIntoUid?.takeIf { it.isNotBlank() }
            ?: liveDir?.mergedIntoUid.orEmpty()

        // Para Plan y Verificación: `users/{uid}` (liveRoot) es la autoridad más inmediata, luego `user_directory` y Room.
        val resolvedPlanTier: UserPlanVisualHelper.PlanTier
        val resolvedPlanExpiresAt: Long
        val resolvedIsVerified: Boolean
        when {
            liveRoot != null -> {
                resolvedPlanTier = liveRoot.planTier
                resolvedPlanExpiresAt = liveRoot.planExpiresAt
                resolvedIsVerified = liveRoot.isVerified
            }
            liveDir != null -> {
                resolvedPlanTier = liveDir.planTier
                resolvedPlanExpiresAt = liveDir.planExpiresAt
                resolvedIsVerified = liveDir.isVerified
            }
            roomDir != null -> {
                val roomState = UserPlanVisualHelper.resolveFromLocalCache(
                    rawPlanTier = roomDir.planTier,
                    planExpiresAt = roomDir.planExpiresAt,
                    rawVerificationStatus = roomDir.verificationStatus,
                    rawIsVerified = roomDir.isVerified
                )
                resolvedPlanTier = roomState.planTier
                resolvedPlanExpiresAt = roomState.planExpiresAt
                resolvedIsVerified = roomState.isOfficiallyVerified
            }
            else -> {
                resolvedPlanTier = UserPlanVisualHelper.PlanTier.NORMAL
                resolvedPlanExpiresAt = 0L
                resolvedIsVerified = false
            }
        }

        return LiveParticipantProfile(
            name = finalName,
            photoUrl = finalPhoto,
            title = finalTitle,
            bizLogoUrl = finalBizLogo,
            username = finalUsername,
            accountStatus = finalStatus,
            mergedIntoUid = finalMerged,
            planTier = resolvedPlanTier,
            planExpiresAt = resolvedPlanExpiresAt,
            isVerified = resolvedIsVerified
        )
    }

    private fun refreshMergedProfileAndPersist(myUid: String, uid: String, persistToRoom: Boolean) {
        val merged = buildEffectiveParticipantProfile(uid) ?: return
        otherUserProfiles[uid] = merged
        if (persistToRoom && myUid.isNotBlank() && myUid != "GUEST") {
            val appCtx = context?.applicationContext
            if (appCtx != null) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        ChatDatabase.getInstance(appCtx).chatDao().updateOtherCanonicalIdentity(
                            ownerUid = myUid,
                            otherUid = uid,
                            name = merged.name,
                            photo = merged.photoUrl,
                            title = merged.title.ifBlank { "Comprador" },
                            bizLogo = merged.bizLogoUrl,
                            username = merged.username,
                            accountStatus = merged.accountStatus,
                            mergedIntoUid = merged.mergedIntoUid,
                            planTier = merged.planTier.rawCode,
                            planExpiresAt = merged.planExpiresAt,
                            isVerified = merged.isVerified
                        )
                    } catch (_: Exception) {}
                }
            }
        }
        if (_binding != null) {
            activeChatsAdapter.notifyDataSetChanged()
        }
    }

    /** Perfil (nombre, foto, plan...) a partir de un documento de `user_directory` o `users`. */
    private fun parseParticipantProfile(snapshot: com.google.firebase.firestore.DocumentSnapshot, fromDirectory: Boolean): LiveParticipantProfile {
        val name = if (fromDirectory) CanonicalUserIdentityResolver.resolveFromDirectoryDocument(snapshot)
            else CanonicalUserIdentityResolver.resolveFromUserDocument(snapshot)
        val photo = if (fromDirectory) {
            snapshot.getString("photoUrl") ?: snapshot.getString("profilePhoto") ?: snapshot.getString("user_photo_url") ?: ""
        } else {
            snapshot.getString("photoUrl") ?: snapshot.getString("user_photo_url") ?: snapshot.getString("profilePhoto") ?: ""
        }
        val title = snapshot.getString("roleLabel") ?: snapshot.getString("businessTitle") ?: ""
        val bizLogo = snapshot.getString("businessLogoUrl") ?: snapshot.getString("logoUrl") ?: ""
        val username = snapshot.getString("username")?.trim()?.lowercase()?.removePrefix("@").orEmpty()
        val rawStatus = snapshot.getString("accountStatus")?.uppercase()?.trim().orEmpty()
        val mergedInto = snapshot.getString("mergedIntoUid")?.trim().orEmpty()
        val identity = UserPlanVisualHelper.resolveFromDocument(snapshot)
        return LiveParticipantProfile(
            name = name,
            photoUrl = photo,
            title = title,
            bizLogoUrl = bizLogo,
            username = username,
            accountStatus = rawStatus.ifBlank { "ACTIVE" },
            mergedIntoUid = mergedInto,
            planTier = identity.planTier,
            planExpiresAt = identity.planExpiresAt,
            isVerified = identity.isOfficiallyVerified
        )
    }

    /**
     * Completa nombre/foto/plan de los contactos SIN listeners por fila (antes: 2 listeners en vivo
     * por contacto). La fila ya se pinta con lo guardado en Room/bandeja; aquí solo se refresca:
     *  - caché de sesión (15 min) compartida entre aperturas de la pestaña;
     *  - lo vencido se pide en bloques de 30 con `whereIn(documentId)` sobre `user_directory`;
     *  - `users/{uid}` solo para quien no aparece en el directorio (posible cuenta borrada).
     */
    private fun refreshOtherUserProfiles(uids: List<String>) {
        val myUid = auth.currentUser?.uid ?: return
        val distinct = uids.filter { it.isNotBlank() && it != myUid && it != "AI_ASSISTANT" && it != "SYSTEM_NOTIFICATIONS" }.distinct()
        if (distinct.isEmpty()) return

        val now = System.currentTimeMillis()
        val stale = mutableListOf<String>()
        for (uid in distinct) {
            val cached = sessionProfileCache[uid]
            if (cached != null) {
                var changed = false
                if (cached.dir != null && otherDirProfiles[uid] != cached.dir) { otherDirProfiles[uid] = cached.dir; changed = true }
                if (cached.root != null && otherRootProfiles[uid] != cached.root) { otherRootProfiles[uid] = cached.root; changed = true }
                if (changed) refreshMergedProfileAndPersist(myUid, uid, persistToRoom = false)
            }
            val expired = cached == null || now - cached.fetchedAt !in 0 until PROFILE_CACHE_TTL_MS
            if (expired && profileFetchesInFlight.add(uid)) stale.add(uid)
        }
        if (stale.isEmpty()) return

        val anonymous = auth.currentUser?.isAnonymous == true
        viewLifecycleOwner.lifecycleScope.launch {
            try {
                val fetched = withContext(Dispatchers.IO) { fetchParticipantProfiles(stale, anonymous) }
                val fetchedAt = System.currentTimeMillis()
                for (uid in stale) {
                    val result = fetched[uid] ?: continue // Falló la red: se reintenta en la próxima pasada.
                    val dir = result.dir
                    val root = when {
                        result.root != null -> result.root
                        result.rootConfirmedMissing -> (otherRootProfiles[uid] ?: otherUserProfiles[uid] ?: LiveParticipantProfile())
                            .copy(accountStatus = "DELETED")
                        else -> null
                    }
                    sessionProfileCache[uid] = CachedParticipant(dir, root, fetchedAt)
                    if (_binding == null) continue
                    if (dir != null) otherDirProfiles[uid] = dir else otherDirProfiles.remove(uid)
                    if (root != null) otherRootProfiles[uid] = root
                    refreshMergedProfileAndPersist(myUid, uid, persistToRoom = dir != null || root != null)
                }
            } finally {
                profileFetchesInFlight.removeAll(stale.toSet())
            }
        }
    }

    private class FetchedParticipant(
        val dir: LiveParticipantProfile?,
        val root: LiveParticipantProfile?,
        val rootConfirmedMissing: Boolean
    )

    /** Devuelve solo los uid que se pudieron consultar; los que fallaron no aparecen. */
    private suspend fun fetchParticipantProfiles(uids: List<String>, anonymous: Boolean): Map<String, FetchedParticipant> {
        val dirDocs = mutableMapOf<String, com.google.firebase.firestore.DocumentSnapshot>()
        val answered = mutableSetOf<String>()
        for (chunk in uids.chunked(PROFILE_BATCH_SIZE)) {
            try {
                if (anonymous) {
                    // Las cuentas anónimas no pueden listar el directorio: lectura individual.
                    chunk.forEach { uid ->
                        val doc = db.collection("user_directory").document(uid).get().await()
                        if (doc.exists()) dirDocs[uid] = doc
                        answered.add(uid)
                    }
                } else {
                    val snap = db.collection("user_directory")
                        .whereIn(com.google.firebase.firestore.FieldPath.documentId(), chunk)
                        .get().await()
                    snap.documents.forEach { dirDocs[it.id] = it }
                    answered.addAll(chunk)
                }
            } catch (_: Exception) {}
        }

        val result = mutableMapOf<String, FetchedParticipant>()
        for (uid in answered) {
            val dirDoc = dirDocs[uid]
            if (dirDoc != null) {
                result[uid] = FetchedParticipant(parseParticipantProfile(dirDoc, fromDirectory = true), null, false)
                continue
            }
            // Sin ficha en el directorio: la raíz dice si la cuenta existe (las reglas no dejan listar `users`).
            try {
                val rootDoc = db.collection("users").document(uid).get().await()
                result[uid] = if (rootDoc.exists()) {
                    FetchedParticipant(null, parseParticipantProfile(rootDoc, fromDirectory = false), false)
                } else {
                    FetchedParticipant(null, null, rootConfirmedMissing = !rootDoc.metadata.isFromCache)
                }
            } catch (_: Exception) {}
        }
        return result
    }

    private fun applyCurrentChatsFilter() {
        if (_binding == null) return
        val myUid = auth.currentUser?.uid ?: "GUEST"
        val query = binding.etSearchUserChat.text.toString().trim()
        updateSocialCounters()

        if (currentChatsTab == ChatsTab.FRIENDS) {
            binding.btnEmptySyncCloud.visibility = View.GONE
            refreshCloudSyncHintBanner()

            val incomingFriendItems = getDistinctIncomingFriendRequests()
                .map { req ->
                    val dir = directoryProfilesByUid[req.fromUid]
                    val resolvedPlan = dir?.let {
                        UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = it.planTier,
                            planExpiresAt = it.planExpiresAt,
                            rawVerificationStatus = it.verificationStatus,
                            rawIsVerified = it.isVerified
                        )
                    }
                    val resolvedTitle = dir?.businessTitle?.takeIf { it.isNotBlank() } ?: req.fromTitle ?: "Comprador"
                    val resolvedName = CanonicalUserIdentityResolver.resolveBestPeerName(
                        directoryName = dir?.displayName,
                        fallbackName = req.fromName,
                        title = resolvedTitle
                    )
                    FriendListItem(
                        uid = req.fromUid,
                        name = resolvedName,
                        photoUrl = dir?.photoUrl?.takeIf { it.isNotBlank() } ?: req.fromPhoto,
                        businessTitle = resolvedTitle,
                        note = req.note,
                        requestDirection = FriendRequestDirection.INCOMING,
                        planTier = resolvedPlan?.planTier ?: UserPlanVisualHelper.PlanTier.NORMAL,
                        isVerified = resolvedPlan?.isOfficiallyVerified == true
                    )
                }
                .filter { item ->
                    query.isEmpty() ||
                        item.name.contains(query, ignoreCase = true) ||
                        item.businessTitle.orEmpty().contains(query, ignoreCase = true) ||
                        item.note.contains(query, ignoreCase = true)
                }

            val messageReqRows = allMessageRequestRows
                .filter { row ->
                    val otherUid = row.chat.participants.firstOrNull { it != myUid } ?: ""
                    !blockedUids.contains(otherUid)
                }
                .filter { row ->
                    if (query.isEmpty()) return@filter true
                    val chat = row.chat
                    val otherUid = chat.participants.firstOrNull { it != myUid } ?: ""
                    val live = otherUserProfiles[otherUid]
                    val name = live?.name?.takeIf { it.isNotBlank() } ?: chat.participantNames[otherUid] ?: ""
                    val title = live?.title?.takeIf { it.isNotBlank() } ?: chat.participantTitles[otherUid] ?: ""
                    name.contains(query, ignoreCase = true) ||
                        title.contains(query, ignoreCase = true) ||
                        chat.lastMessage.contains(query, ignoreCase = true)
                }

            val outgoingFriendItems = getDistinctOutgoingFriendRequests()
                .map { req ->
                    val dir = directoryProfilesByUid[req.toUid]
                    val resolvedPlan = dir?.let {
                        UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = it.planTier,
                            planExpiresAt = it.planExpiresAt,
                            rawVerificationStatus = it.verificationStatus,
                            rawIsVerified = it.isVerified
                        )
                    }
                    val resolvedTitle = dir?.businessTitle?.takeIf { it.isNotBlank() } ?: req.toTitle ?: "Comprador"
                    val resolvedName = CanonicalUserIdentityResolver.resolveBestPeerName(
                        directoryName = dir?.displayName,
                        fallbackName = req.toName,
                        title = resolvedTitle
                    )
                    FriendListItem(
                        uid = req.toUid,
                        name = resolvedName,
                        photoUrl = dir?.photoUrl?.takeIf { it.isNotBlank() } ?: req.toPhoto,
                        businessTitle = resolvedTitle,
                        note = req.note,
                        requestDirection = FriendRequestDirection.OUTGOING,
                        planTier = resolvedPlan?.planTier ?: UserPlanVisualHelper.PlanTier.NORMAL,
                        isVerified = resolvedPlan?.isOfficiallyVerified == true
                    )
                }
                .filter { item ->
                    query.isEmpty() ||
                        item.name.contains(query, ignoreCase = true) ||
                        item.businessTitle.orEmpty().contains(query, ignoreCase = true)
                }

            val friendItems = allFriends
                .filter { !blockedUids.contains(it.uid) }
                .map { f ->
                    val dir = directoryProfilesByUid[f.uid]
                    val resolvedPlan = dir?.let {
                        UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = it.planTier,
                            planExpiresAt = it.planExpiresAt,
                            rawVerificationStatus = it.verificationStatus,
                            rawIsVerified = it.isVerified
                        )
                    }
                    val resolvedTitle = dir?.businessTitle?.takeIf { it.isNotBlank() } ?: f.businessTitle ?: "Comprador"
                    val resolvedName = CanonicalUserIdentityResolver.resolveBestPeerName(
                        directoryName = dir?.displayName,
                        fallbackName = f.name,
                        title = resolvedTitle
                    )
                    FriendListItem(
                        uid = f.uid,
                        name = resolvedName,
                        photoUrl = dir?.photoUrl?.takeIf { it.isNotBlank() } ?: f.photoUrl,
                        businessTitle = resolvedTitle,
                        note = "",
                        requestDirection = FriendRequestDirection.NONE,
                        planTier = resolvedPlan?.planTier ?: UserPlanVisualHelper.PlanTier.NORMAL,
                        isVerified = resolvedPlan?.isOfficiallyVerified == true
                    )
                }
                .sortedBy { it.name.lowercase() }
                .filter {
                    query.isEmpty() ||
                        it.name.contains(query, ignoreCase = true) ||
                        it.businessTitle.orEmpty().contains(query, ignoreCase = true)
                }

            val dedupFriends = mutableListOf<FriendListItem>()
            for (item in friendItems) {
                val exIdx = dedupFriends.indexOfFirst { ex ->
                    UserDeduplicationHelper.isSamePerson(
                        uid1 = ex.uid, name1 = ex.name, email1 = null, phone1 = null,
                        uid2 = item.uid, name2 = item.name, email2 = null, phone2 = null
                    )
                }
                if (exIdx < 0) {
                    dedupFriends.add(item)
                } else {
                    val ex = dedupFriends[exIdx]
                    if (!item.photoUrl.isNullOrBlank() && ex.photoUrl.isNullOrBlank()) {
                        dedupFriends[exIdx] = item
                    }
                }
            }

            val entries = mutableListOf<PendingRequestEntry>()
            if (incomingFriendItems.isNotEmpty()) {
                entries.add(PendingRequestEntry.SectionHeader("SOLICITUDES RECIBIDAS (${incomingFriendItems.size})"))
                incomingFriendItems.forEach { entries.add(PendingRequestEntry.FriendReq(it)) }
            }
            if (messageReqRows.isNotEmpty()) {
                entries.add(PendingRequestEntry.SectionHeader("SOLICITUDES DE MENSAJE (${messageReqRows.size})"))
                messageReqRows.forEach { entries.add(PendingRequestEntry.MessageReq(it)) }
            }
            if (outgoingFriendItems.isNotEmpty()) {
                entries.add(PendingRequestEntry.SectionHeader("SOLICITUDES ENVIADAS (${outgoingFriendItems.size})"))
                outgoingFriendItems.forEach { entries.add(PendingRequestEntry.FriendReq(it)) }
            }
            if (dedupFriends.isNotEmpty()) {
                entries.add(PendingRequestEntry.SectionHeader("TUS AMIGOS (${dedupFriends.size})"))
                dedupFriends.forEach { entries.add(PendingRequestEntry.FriendReq(it)) }
            }

            if (binding.rvChats.adapter !== unifiedRequestsAdapter) {
                binding.rvChats.adapter = unifiedRequestsAdapter
            }
            unifiedRequestsAdapter.submitList(entries)

            val isEmpty = entries.isEmpty()
            binding.layoutEmptyChats.visibility = if (isEmpty && !isGuestMode()) View.VISIBLE else View.GONE
            if (isEmpty) {
                binding.tvEmptyChatsEmoji.text = "🤝"
                binding.tvEmptyChatsTitle.text = if (query.isNotEmpty()) "Sin resultados" else tr(com.gomezmart.app.R.string.c_aun_no_tienes_amigos)
                binding.tvEmptyChatsSubtitle.text = if (query.isNotEmpty()) {
                    "Prueba buscando otro nombre."
                } else {
                    tr(com.gomezmart.app.R.string.c_conecta_con_personas_en_comunidad_o)
                }
                binding.btnEmptyOpenCommunity.visibility = if (query.isEmpty()) View.VISIBLE else View.GONE
            } else {
                binding.btnEmptyOpenCommunity.visibility = View.GONE
            }
            return
        }

        binding.btnEmptyOpenCommunity.visibility = View.GONE
        binding.btnEmptySyncCloud.visibility = View.GONE
        refreshCloudSyncHintBanner()
        val baseList = when (currentChatsTab) {
            ChatsTab.UNREAD -> allActiveRows.filter { row ->
                val unread = (row.chat.unreadCount[myUid] as? Number)?.toInt() ?: 0
                unread > 0
            }
            else -> allActiveRows
        }.filter { row ->
            val otherUid = row.chat.participants.firstOrNull { it != myUid } ?: ""
            !blockedUids.contains(otherUid)
        }

        val filtered = if (query.isEmpty()) {
            baseList
        } else {
            baseList.filter { row ->
                val chat = row.chat
                val otherUid = chat.participants.firstOrNull { it != myUid } ?: ""
                val live = otherUserProfiles[otherUid]
                val name = live?.name?.takeIf { it.isNotBlank() } ?: chat.participantNames[otherUid] ?: ""
                val title = live?.title?.takeIf { it.isNotBlank() } ?: chat.participantTitles[otherUid] ?: ""
                val handle = live?.username?.takeIf { it.isNotBlank() } ?: row.otherUsername
                val lastMsg = chat.lastMessage
                val cleanQ = query.removePrefix("@")
                name.contains(query, ignoreCase = true) ||
                    (handle.isNotBlank() && handle.contains(cleanQ, ignoreCase = true)) ||
                    title.contains(query, ignoreCase = true) ||
                    lastMsg.contains(query, ignoreCase = true)
            }
        }

        if (binding.rvChats.adapter !== activeChatsAdapter) {
            binding.rvChats.adapter = activeChatsAdapter
        }
        activeChatsAdapter.submitList(filtered)

        val isEmpty = filtered.isEmpty()
        binding.layoutEmptyChats.visibility = if (isEmpty && !isGuestMode()) View.VISIBLE else View.GONE
        if (isEmpty) {
            when (currentChatsTab) {
                ChatsTab.UNREAD -> {
                    binding.tvEmptyChatsEmoji.text = "✅"
                    binding.tvEmptyChatsTitle.text = tr(com.gomezmart.app.R.string.c_todo_al_dia)
                    binding.tvEmptyChatsSubtitle.text = tr(com.gomezmart.app.R.string.c_no_tienes_mensajes_sin_leer_en)
                }
                else -> {
                    binding.tvEmptyChatsEmoji.text = "💬"
                    binding.tvEmptyChatsTitle.text = if (query.isNotEmpty()) "Sin resultados" else tr(com.gomezmart.app.R.string.c_aun_no_tienes_chats)
                    binding.tvEmptyChatsSubtitle.text = if (query.isNotEmpty()) {
                        tr(com.gomezmart.app.R.string.c_prueba_buscando_otro_nombre_o_mensaje)
                    } else {
                        tr(com.gomezmart.app.R.string.c_si_ya_tenias_mensajes_antes_sincroniza)
                    }
                    val isSignedIn = auth.currentUser != null && auth.currentUser?.isAnonymous != true
                    binding.btnEmptySyncCloud.visibility = if (query.isEmpty() && isSignedIn) View.VISIBLE else View.GONE
                }
            }
        }
    }

    private fun buildSystemChatRow(myUid: String): ChatRowItem {
        val ctx = context
        val lastRead = if (ctx != null) SyncManager.getLastSystemChatReadTime(ctx) else 0L
        val allSys = (globalSystemEntries + privateSystemEntries)
            .filter { it.first > 0L }
            .sortedByDescending { it.first }

        val unreadCount = allSys.count { it.first > lastRead }
        val latestEntry = allSys.firstOrNull()
        val preview = latestEntry?.second?.takeIf { it.isNotBlank() }
            ?: tr(com.gomezmart.app.R.string.c_avisos_comunicados_oficiales_e_informaci)
        val latestTs = latestEntry?.first ?: 0L

        val chat = DirectChat(
            id = "SYSTEM_ANNOUNCEMENTS_CHAT",
            participants = listOf(myUid, "SYSTEM_NOTIFICATIONS"),
            participantNames = mapOf("SYSTEM_NOTIFICATIONS" to "Sistema GoMezMart", myUid to (auth.currentUser?.displayName ?: "Usuario")),
            participantPhotos = mapOf("SYSTEM_NOTIFICATIONS" to ""),
            participantTitles = mapOf("SYSTEM_NOTIFICATIONS" to ""),
            participantBusinessLogos = mapOf("SYSTEM_NOTIFICATIONS" to ""),
            lastMessage = preview,
            lastMessageTime = latestTs,
            unreadCount = if (unreadCount > 0) mapOf(myUid to unreadCount) else emptyMap()
        )
        return ChatRowItem(chat = chat, isPinned = true, isMuted = false)
    }

    private fun rebuildCombinedChatsList(myUid: String) {
        if (_binding == null) return
        val systemRow = buildSystemChatRow(myUid)

        val pinnedRows = localDirectRows.filter { it.isPinned }
            .sortedByDescending { UserDeduplicationHelper.getChatTimestamp(it.chat) }
        val regularRows = localDirectRows.filterNot { it.isPinned }
            .sortedByDescending { UserDeduplicationHelper.getChatTimestamp(it.chat) }

        val fullList = mutableListOf<ChatRowItem>()
        fullList.add(systemRow)
        fullList.addAll(pinnedRows)
        fullList.addAll(regularRows)

        allActiveRows = fullList
        cachedActiveRows = allActiveRows

        val unreadTotalChats = fullList.count { row ->
            val unread = (row.chat.unreadCount[myUid] as? Number)?.toInt() ?: 0
            unread > 0
        }
        binding.chipChatsUnread.text = if (unreadTotalChats > 0) tr(com.gomezmart.app.R.string.c_no_leidos_2, unreadTotalChats) else tr(com.gomezmart.app.R.string.c_no_leidos)

        applyCurrentChatsFilter()
    }

    private fun systemEntryOf(doc: com.google.firebase.firestore.DocumentSnapshot): Pair<Long, String> {
        val title = doc.getString("title")?.trim().orEmpty()
        val content = doc.getString("content")?.trim().orEmpty()
        val preview = when {
            title.isNotBlank() && content.isNotBlank() -> "$title: $content"
            title.isNotBlank() -> title
            else -> content
        }
        val ts = SyncManager.extractTimestampMillis(doc.get("timestamp"))
            .takeIf { it > 0L }
            ?: SyncManager.extractTimestampMillis(doc.get("createdAt"))
        return ts to preview
    }

    private fun applySystemAnnouncements(myUid: String, snap: SystemAnnouncementsRepository.Snapshot) {
        if (_binding == null) return
        globalSystemEntries = snap.global.map { systemEntryOf(it) }
        privateSystemEntries = snap.private
            .filter { (it.getString("type") ?: "").uppercase() != "CHAT" }
            .map { systemEntryOf(it) }
        rebuildCombinedChatsList(myUid)
    }

    private fun loadSystemAnnouncements(myUid: String, maxAgeMs: Long) {
        val privateUid = if (myUid.isNotEmpty() && myUid != "GUEST" && auth.currentUser?.isAnonymous != true) myUid else ""
        SystemAnnouncementsRepository.peek(privateUid)?.let { applySystemAnnouncements(myUid, it) }
        viewLifecycleOwner.lifecycleScope.launch {
            val snap = runCatching { SystemAnnouncementsRepository.load(db, privateUid, maxAgeMs) }.getOrNull() ?: return@launch
            applySystemAnnouncements(myUid, snap)
        }
    }

    private fun loadActiveChats() {
        val myUid = auth.currentUser?.uid ?: "GUEST"

        if (myUid != lastCachedUid) {
            cachedActiveRows = null
            cachedMessageRequests = null
            cachedFriends = null
            cachedFriendRequests = null
            cachedOutgoingFriendRequests = null
            globalSystemEntries = emptyList()
            privateSystemEntries = emptyList()
            localDirectRows = emptyList()
            sessionProfileCache.clear()
            lastCachedUid = myUid
        }

        val systemRow = buildSystemChatRow(myUid)
        if (cachedActiveRows != null) {
            localDirectRows = cachedActiveRows!!.filter { it.chat.id != "SYSTEM_ANNOUNCEMENTS_CHAT" }
            allActiveRows = cachedActiveRows!!
            if (cachedMessageRequests != null) allMessageRequestRows = cachedMessageRequests!!
            if (cachedFriends != null) allFriends = cachedFriends!!
            if (cachedFriendRequests != null) incomingFriendRequests = cachedFriendRequests!!
            if (cachedOutgoingFriendRequests != null) outgoingFriendRequests = cachedOutgoingFriendRequests!!
            binding.rvChats.adapter = activeChatsAdapter
            activeChatsAdapter.submitList(allActiveRows)
            binding.layoutEmptyChats.visibility = View.GONE
            updateSocialCounters()
            applyCurrentChatsFilter()
        } else {
            val initialList = listOf(systemRow)
            allActiveRows = initialList
            activeChatsAdapter.submitList(initialList)
            binding.rvChats.adapter = activeChatsAdapter
            binding.layoutEmptyChats.visibility = View.GONE
        }

        registrations.forEach { it.remove() }
        registrations.clear()
        roomObserveJob?.cancel()
        directoryObserveJob?.cancel()
        typingObserveJob?.cancel()
        unregisterSystemReadCallback?.invoke()
        unregisterSystemReadCallback = SyncManager.registerSystemReadCallback {
            activity?.runOnUiThread {
                if (_binding != null) rebuildCombinedChatsList(myUid)
            }
        }

        // Comunicados del sistema: lectura única acotada con caché (antes, listeners vivos sin límite
        // sobre `app_messages` y `users/{uid}/messages`).
        loadSystemAnnouncements(myUid, SystemAnnouncementsRepository.LIST_MAX_AGE_MS)

        if (myUid.isNotEmpty() && myUid != "GUEST" && auth.currentUser?.isAnonymous != true) {

            val blockedReg = db.collection("users").document(myUid).collection("blocked_users")
                .addSnapshotListener { snap, _ ->
                    if (_binding == null) return@addSnapshotListener
                    blockedUids.clear()
                    snap?.documents?.forEach { blockedUids.add(it.id) }
                    applyCurrentChatsFilter()
                }
            registrations.add(blockedReg)

            val friendsReg = db.collection("users").document(myUid).collection("friends")
                .addSnapshotListener { snap, _ ->
                    if (_binding == null) return@addSnapshotListener
                    val rawFriends = snap?.documents?.mapNotNull { doc ->
                        val name = doc.getString("name") ?: return@mapNotNull null
                        com.gomezmart.app.data.FriendProfile(
                            uid = doc.id,
                            name = name,
                            photoUrl = doc.getString("photoUrl"),
                            businessTitle = doc.getString("businessTitle") ?: "Comprador",
                            since = doc.getLong("since") ?: 0L
                        )
                    } ?: emptyList()
                    allFriends = UserDeduplicationHelper.deduplicateFriends(rawFriends)
                    cachedFriends = allFriends
                    updateSocialCounters()
                    if (currentChatsTab == ChatsTab.FRIENDS) {
                        applyCurrentChatsFilter()
                    }
                }
            registrations.add(friendsReg)

            val friendReqReg = db.collection("friend_requests")
                .whereEqualTo("toUid", myUid)
                .whereEqualTo("status", "PENDING")
                .addSnapshotListener { snap, _ ->
                    if (_binding == null) return@addSnapshotListener
                    incomingFriendRequests = snap?.documents?.mapNotNull { doc ->
                        doc.toObject(com.gomezmart.app.data.FriendRequest::class.java)?.copy(id = doc.id)
                    } ?: emptyList()
                    cachedFriendRequests = incomingFriendRequests
                    updateSocialCounters()
                    if (currentChatsTab == ChatsTab.FRIENDS) applyCurrentChatsFilter()
                }
            registrations.add(friendReqReg)

            val outgoingFriendReqReg = db.collection("friend_requests")
                .whereEqualTo("fromUid", myUid)
                .whereEqualTo("status", "PENDING")
                .addSnapshotListener { snap, _ ->
                    if (_binding == null) return@addSnapshotListener
                    outgoingFriendRequests = snap?.documents?.mapNotNull { doc ->
                        doc.toObject(com.gomezmart.app.data.FriendRequest::class.java)?.copy(id = doc.id)
                    } ?: emptyList()
                    cachedOutgoingFriendRequests = outgoingFriendRequests
                    updateSocialCounters()
                    if (currentChatsTab == ChatsTab.FRIENDS) applyCurrentChatsFilter()
                }
            registrations.add(outgoingFriendReqReg)

            // Las fichas de amistad (users/{uid}/friends) las crea el servidor al aceptar una
            // solicitud; el cliente ya no las escribe (las reglas lo impiden).

            // Escucha del buzón temporal de entrada para volcar mensajes a ChatDatabase al instante
            ChatRelayManager.startInboxRelayListener(requireContext())?.let {
                registrations.add(it)
            }

            // Sincronizar marca de lectura del sistema y consolidar posibles duplicados locales en background
            viewLifecycleOwner.lifecycleScope.launch(Dispatchers.IO) {
                try {
                    com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(requireContext())
                    SyncManager.syncSystemChatReadTimeFromCloud(requireContext(), myUid)
                    ChatCloudRecoveryManager.consolidateLocalDuplicateChats(requireContext(), myUid)
                } catch (_: Exception) {}
            }

            // Sincronización SSOT del directorio global -> Room `directory_users` (compartida con Comunidad)
            registrations.add(UserDirectoryRepository.startRealtimeSync(requireContext()))
            directoryObserveJob = viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    UserDirectoryRepository.observeDirectory(requireContext(), myUid).collectLatest { entities ->
                        if (_binding == null) return@collectLatest
                        directoryProfilesByUid.clear()
                        entities.forEach { entity ->
                            directoryProfilesByUid[entity.uid] = entity
                            buildEffectiveParticipantProfile(entity.uid)?.let { merged ->
                                otherUserProfiles[entity.uid] = merged
                            }
                        }
                        if (currentChatsTab == ChatsTab.FRIENDS) {
                            applyCurrentChatsFilter()
                        } else {
                            activeChatsAdapter.notifyDataSetChanged()
                        }
                    }
                }
            }

            // Observar ChatDatabase dedicada como fuente única de verdad (carga instantánea 0 ms)
            val dao = ChatDatabase.getInstance(requireContext()).chatDao()
            roomObserveJob = viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    dao.observeActiveChats(myUid).collectLatest { entities ->
                        if (_binding == null) return@collectLatest
                        processLocalRoomChats(myUid, entities)
                    }
                }
            }

            // Observar estado en vivo de "escribiendo..." para mostrarlo en la bandeja estilo WhatsApp
            typingObserveJob = viewLifecycleOwner.lifecycleScope.launch {
                viewLifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) {
                    ChatRelayManager.typingChatIds.collectLatest { typingIds ->
                        if (_binding == null) return@collectLatest
                        if (activeTypingChatIds != typingIds) {
                            activeTypingChatIds = typingIds
                            activeChatsAdapter.notifyDataSetChanged()
                        }
                    }
                }
            }
        }
    }

    private fun processLocalRoomChats(myUid: String, entities: List<LocalChatEntity>) {
        val visibleEntities = entities.filter { entity ->
            if (blockedUids.contains(entity.otherUid)) return@filter false
            if (entity.requestStatus == "REJECTED") return@filter false
            // Ocultar filas fantasma vacías sin mensajes reales ni no leídos
            if (entity.lastMessageText.isBlank() && entity.unreadCount == 0 && entity.requestStatus != "PENDING") {
                return@filter false
            }
            entity.clearedUntil == 0L || entity.lastMessageTime > entity.clearedUntil
        }

        val incomingReqs = visibleEntities.filter {
            it.requestStatus == "PENDING" && it.requestedBy.isNotEmpty() && it.requestedBy != myUid
        }.sortedByDescending { it.lastMessageTime }

        val mainEntities = visibleEntities.filterNot {
            it.requestStatus == "PENDING" && it.requestedBy.isNotEmpty() && it.requestedBy != myUid
        }

        val mainMetaById = mainEntities.associateBy { it.chatId }
        val deduplicatedMain = UserDeduplicationHelper.deduplicateChats(
            mainEntities.map { it.toDirectChat(myUid) },
            myUid
        )

        localDirectRows = deduplicatedMain.map { chat ->
            val meta = mainMetaById[chat.id]
            ChatRowItem(
                chat = chat,
                isPinned = meta?.isPinned ?: false,
                isMuted = meta?.isMuted ?: false,
                lastMessageSenderId = meta?.lastMessageSenderId ?: "",
                lastMessageStatus = meta?.lastMessageStatus ?: "SENT",
                lastMessageType = meta?.lastMessageType ?: "TEXT",
                otherUsername = meta?.otherUsername ?: "",
                otherAccountStatus = meta?.otherAccountStatus ?: "ACTIVE",
                mergedIntoUid = meta?.mergedIntoUid ?: "",
                otherPlanTier = meta?.otherPlanTier ?: "FREE",
                otherPlanExpiresAt = meta?.otherPlanExpiresAt ?: 0L,
                otherIsVerified = meta?.otherIsVerified ?: false
            )
        }
        rebuildCombinedChatsList(myUid)

        refreshOtherUserProfiles(visibleEntities.map { it.otherUid })

        val reqMetaById = incomingReqs.associateBy { it.chatId }
        val deduplicatedReqs = UserDeduplicationHelper.deduplicateChats(
            incomingReqs.map { it.toDirectChat(myUid) },
            myUid
        )
        allMessageRequestRows = deduplicatedReqs.map { chat ->
            val meta = reqMetaById[chat.id]
            ChatRowItem(
                chat = chat,
                isPinned = meta?.isPinned ?: false,
                isMuted = meta?.isMuted ?: false,
                lastMessageSenderId = meta?.lastMessageSenderId ?: "",
                lastMessageStatus = meta?.lastMessageStatus ?: "DELIVERED",
                lastMessageType = meta?.lastMessageType ?: "TEXT",
                otherUsername = meta?.otherUsername ?: "",
                otherAccountStatus = meta?.otherAccountStatus ?: "ACTIVE",
                mergedIntoUid = meta?.mergedIntoUid ?: "",
                otherPlanTier = meta?.otherPlanTier ?: "FREE",
                otherPlanExpiresAt = meta?.otherPlanExpiresAt ?: 0L,
                otherIsVerified = meta?.otherIsVerified ?: false
            )
        }
        cachedMessageRequests = allMessageRequestRows
        updateSocialCounters()

        applyCurrentChatsFilter()
    }

    override fun onStart() {
        super.onStart()
        // Volver rápido (por ejemplo desde un chat) no corta nada; si ya se cortaron, se reconectan.
        pauseListenersJob?.cancel()
        pauseListenersJob = null
        if (listenersPausedOnStop && _binding != null) {
            listenersPausedOnStop = false
            loadActiveChats()
        }
        if (!isReceiverRegistered) {
            val filter = android.content.IntentFilter("com.gomezmart.app.NEW_CHAT_MESSAGE")
            androidx.core.content.ContextCompat.registerReceiver(
                requireContext(),
                newChatMessageReceiver,
                filter,
                androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isReceiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        businessInbox?.start(openBusiness = openBusinessTabOnStart)
        openBusinessTabOnStart = false
        refreshBackupBanner()
        val myUid = auth.currentUser?.uid ?: "GUEST"
        if (allActiveRows.isNotEmpty()) {
            rebuildCombinedChatsList(myUid)
        }
    }

    override fun onStop() {
        super.onStop()
        // Abrir un chat también pasa por onStop: cortar ahí obligaría a re-suscribir (y releer) al volver.
        // Solo si la pestaña sigue oculta más de 2 minutos (app en segundo plano) se cortan los listeners.
        pauseListenersJob?.cancel()
        pauseListenersJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(LISTENER_PAUSE_DELAY_MS)
            if (registrations.isNotEmpty()) {
                registrations.forEach { it.remove() }
                registrations.clear()
                listenersPausedOnStop = true
            }
        }
        if (isReceiverRegistered) {
            try {
                requireContext().unregisterReceiver(newChatMessageReceiver)
            } catch (_: Exception) {}
            isReceiverRegistered = false
        }
    }

    private fun openChatWithUser(user: UserSearchResult) {
        val myUid = auth.currentUser?.uid ?: return
        val chatId = ChatRelayManager.buildDirectChatId(myUid, user.uid)
        val intent = Intent(requireContext(), ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chatId)
            putExtra("OTHER_USER_NAME", user.name)
            putExtra("OTHER_USER_ID", user.uid)
            putExtra("OTHER_USER_PHOTO", user.photoUrl)
            putExtra("OTHER_USER_TITLE", user.businessTitle)
            putExtra("OTHER_USER_BIZ_LOGO", user.businessLogoUrl)
            putExtra("IS_DIRECT", true)
        }
        (activity as? BaseActivity)?.startActivityWithFade(intent)
    }

    private fun openExistingChat(chat: DirectChat) {
        val base = activity as? BaseActivity
        if (chat.id == "AI_ASSISTANT_CHAT") {
            if (base?.requireLoginForGuest(tr(com.gomezmart.app.R.string.c_usar_el_asesor_ia)) == true) return
            val intent = Intent(requireContext(), AiChatActivity::class.java)
            base?.startActivityWithFade(intent)
            return
        }

        val myUid = auth.currentUser?.uid ?: "GUEST"
        val otherUid = chat.participants.firstOrNull { it != myUid } ?: chat.participants.lastOrNull() ?: ""
        val liveProfile = otherUserProfiles[otherUid]
        val otherName = liveProfile?.name?.takeIf { it.isNotBlank() }
            ?: chat.participantNames[otherUid]
            ?: if (otherUid == "SYSTEM_NOTIFICATIONS") "Sistema GoMezMart" else "Chat"
        val otherPhoto = liveProfile?.photoUrl?.takeIf { it.isNotBlank() } ?: chat.participantPhotos[otherUid] ?: ""
        val otherTitle = liveProfile?.title?.takeIf { it.isNotBlank() }
            ?: chat.participantTitles[otherUid]
            ?: if (otherUid == "SYSTEM_NOTIFICATIONS") "Comunicados Oficiales" else ""
        val otherUsername = liveProfile?.username.orEmpty()
        val otherAccountStatus = liveProfile?.accountStatus.orEmpty().ifBlank { "ACTIVE" }
        val otherBizLogo = chat.participantBusinessLogos[otherUid] ?: ""
        val matchingRow = (allActiveRows + allMessageRequestRows).firstOrNull { it.chat.id == chat.id }
        val effectiveState = if (liveProfile != null) {
            UserPlanVisualHelper.resolveFromLocalCache(
                rawPlanTier = liveProfile.planTier.rawCode,
                planExpiresAt = liveProfile.planExpiresAt,
                rawVerificationStatus = if (liveProfile.isVerified) "APPROVED" else "NONE",
                rawIsVerified = liveProfile.isVerified
            )
        } else {
            UserPlanVisualHelper.resolveFromLocalCache(
                rawPlanTier = matchingRow?.otherPlanTier,
                planExpiresAt = matchingRow?.otherPlanExpiresAt ?: 0L,
                rawVerificationStatus = null,
                rawIsVerified = matchingRow?.otherIsVerified == true
            )
        }

        val intent = Intent(requireContext(), ChatActivity::class.java).apply {
            putExtra("ORDER_ID", chat.id)
            putExtra("OTHER_USER_NAME", otherName)
            putExtra("OTHER_USER_USERNAME", otherUsername)
            putExtra("OTHER_ACCOUNT_STATUS", otherAccountStatus)
            putExtra("OTHER_USER_ID", otherUid)
            putExtra("OTHER_USER_PHOTO", otherPhoto)
            putExtra("OTHER_USER_TITLE", otherTitle)
            putExtra("OTHER_USER_BIZ_LOGO", otherBizLogo)
            putExtra("OTHER_USER_PLAN_TIER", effectiveState.planTier.rawCode)
            putExtra("OTHER_USER_VERIFIED", effectiveState.isOfficiallyVerified)
            putExtra("IS_DIRECT", true)
            if (chat.id == "SYSTEM_ANNOUNCEMENTS_CHAT" || otherUid == "SYSTEM_NOTIFICATIONS") {
                putExtra("IS_READ_ONLY_SYSTEM", true)
            }
        }
        (activity as? BaseActivity)?.startActivityWithFade(intent)
    }

    override fun onDestroyView() {
        super.onDestroyView()
        businessInbox?.stop()
        businessInbox = null
        pauseListenersJob?.cancel()
        pauseListenersJob = null
        listenersPausedOnStop = false
        roomObserveJob?.cancel()
        directoryObserveJob?.cancel()
        typingObserveJob?.cancel()
        unregisterSystemReadCallback?.invoke()
        unregisterSystemReadCallback = null
        registrations.forEach { it.remove() }
        registrations.clear()
        profileFetchesInFlight.clear()
        otherDirProfiles.clear()
        otherRootProfiles.clear()
        _binding = null
    }

    private fun getDistinctIncomingFriendRequests(): List<com.gomezmart.app.data.FriendRequest> {
        return incomingFriendRequests.filter { req ->
            req.fromUid.isNotBlank() && !blockedUids.contains(req.fromUid) && allFriends.none { friend ->
                UserDeduplicationHelper.isSamePerson(
                    uid1 = friend.uid, name1 = friend.name, email1 = null, phone1 = null,
                    uid2 = req.fromUid, name2 = req.fromName, email2 = null, phone2 = null
                )
            }
        }
    }

    private fun getDistinctOutgoingFriendRequests(): List<com.gomezmart.app.data.FriendRequest> {
        return outgoingFriendRequests.filter { req ->
            req.toUid.isNotBlank() && !blockedUids.contains(req.toUid) && allFriends.none { friend ->
                UserDeduplicationHelper.isSamePerson(
                    uid1 = friend.uid, name1 = friend.name, email1 = null, phone1 = null,
                    uid2 = req.toUid, name2 = req.toName, email2 = null, phone2 = null
                )
            }
        }
    }

    private fun updateSocialCounters() {
        if (_binding == null) return
        val myUid = auth.currentUser?.uid ?: "GUEST"
        val friendsCount = allFriends.count { !blockedUids.contains(it.uid) }
        val incomingFriendsCount = getDistinctIncomingFriendRequests().size
        val outgoingFriendsCount = getDistinctOutgoingFriendRequests().size
        val messageReqsCount = allMessageRequestRows.count { row ->
            val otherUid = row.chat.participants.firstOrNull { it != myUid } ?: ""
            !blockedUids.contains(otherUid)
        }
        val pendingTotal = incomingFriendsCount + outgoingFriendsCount + messageReqsCount

        binding.chipChatsFriends.text = when {
            pendingTotal > 0 -> "Amigos • $pendingTotal"
            friendsCount > 0 -> "Amigos ($friendsCount)"
            else -> "Amigos"
        }

        val query = binding.etSearchUserChat.text?.toString()?.trim().orEmpty()
        val showStrip = currentChatsTab == ChatsTab.ALL && query.isEmpty() && pendingTotal > 0
        binding.rowPendingRequestsStrip.visibility = if (showStrip) View.VISIBLE else View.GONE
        if (showStrip) {
            binding.tvPendingRequestsCountBadge.text = if (pendingTotal > 99) "99+" else pendingTotal.toString()
            val parts = mutableListOf<String>()
            val receivedTotal = incomingFriendsCount + messageReqsCount
            if (receivedTotal > 0) {
                parts.add(if (receivedTotal == 1) "1 recibida" else "$receivedTotal recibidas")
            }
            if (outgoingFriendsCount > 0) {
                parts.add(if (outgoingFriendsCount == 1) "1 enviada" else "$outgoingFriendsCount enviadas")
            }
            binding.tvPendingRequestsStripSubtitle.text = parts.joinToString(" · ").ifEmpty { tr(com.gomezmart.app.R.string.c_toca_para_revisar) }
        }
    }

    private fun getMyBasicProfile(): Triple<String, String?, String?> {
        val prefs = requireContext().getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
        val myUid = auth.currentUser?.uid ?: ""
        val rawName = prefs.getString("user_full_name", auth.currentUser?.displayName)
        val myName = com.gomezmart.app.util.UserNameGenerator.getOrGenerateName(requireContext(), rawName, myUid)
        val myPhoto = prefs.getString("user_photo_url", auth.currentUser?.photoUrl?.toString())
        val myTitle = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(requireContext()).roleLabel
        return Triple(myName, myPhoto, myTitle)
    }

    private fun acceptFriendRequestFromChats(item: FriendListItem) {
        val myUid = auth.currentUser?.uid ?: return
        val (myName, myPhoto, myTitle) = getMyBasicProfile()
        lifecycleScope.launch {
            com.gomezmart.app.data.SocialRepository.acceptFriendRequest(
                db = db,
                myUid = myUid,
                myName = myName,
                myPhoto = myPhoto,
                myTitle = myTitle,
                otherUid = item.uid,
                otherName = item.name,
                otherPhoto = item.photoUrl,
                otherTitle = item.businessTitle
            ).onSuccess {
                com.gomezmart.app.util.NotificationHelper.cancelFriendRequestNotification(requireContext(), item.uid)
                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_ahora_son_amigos_con, item.name), Toast.LENGTH_SHORT).show()
            }.onFailure {
                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_error_al_aceptar_solicitud), Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun rejectFriendRequestFromChats(item: FriendListItem) {
        val myUid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            com.gomezmart.app.data.SocialRepository.rejectFriendRequest(db, myUid, item.uid)
                .onSuccess {
                    com.gomezmart.app.util.NotificationHelper.cancelFriendRequestNotification(requireContext(), item.uid)
                    Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_solicitud_rechazada_2), Toast.LENGTH_SHORT).show()
                }
                .onFailure {
                    Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_error_al_rechazar_solicitud), Toast.LENGTH_SHORT).show()
                }
        }
    }

    private fun cancelOutgoingFriendRequestFromChats(item: FriendListItem) {
        val myUid = auth.currentUser?.uid ?: return
        AlertDialog.Builder(requireContext())
            .setTitle(tr(com.gomezmart.app.R.string.c_cancelar_solicitud))
            .setMessage(tr(com.gomezmart.app.R.string.c_deseas_cancelar_la_solicitud_de_amistad, item.name))
            .setPositiveButton(tr(com.gomezmart.app.R.string.c_si_cancelar)) { _, _ ->
                lifecycleScope.launch {
                    com.gomezmart.app.data.SocialRepository.cancelFriendRequest(db, myUid, item.uid)
                        .onSuccess {
                            Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_solicitud_cancelada), Toast.LENGTH_SHORT).show()
                        }
                        .onFailure {
                            Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_no_se_pudo_cancelar_la_solicitud), Toast.LENGTH_SHORT).show()
                        }
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_volver), null)
            .show()
    }

    private fun showFriendOptionsDialog(item: FriendListItem) {
        val options = arrayOf("Enviar mensaje 💬", tr(com.gomezmart.app.R.string.c_eliminar_de_amigos))
        AlertDialog.Builder(requireContext())
            .setTitle(item.name)
            .setItems(options) { _, which ->
                if (which == 0) {
                    openChatWithUser(
                        UserSearchResult(item.uid, item.name, item.photoUrl, item.businessTitle, null)
                    )
                } else {
                    val myUid = auth.currentUser?.uid ?: return@setItems
                    lifecycleScope.launch {
                        com.gomezmart.app.data.SocialRepository.removeFriend(db, myUid, item.uid)
                            .onSuccess {
                                Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_eliminado_de_tus_amigos, item.name), Toast.LENGTH_SHORT).show()
                            }
                    }
                }
            }
            .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
            .show()
    }

    enum class FriendRequestDirection { NONE, INCOMING, OUTGOING }

    data class FriendListItem(
        val uid: String,
        val name: String,
        val photoUrl: String?,
        val businessTitle: String?,
        val note: String = "",
        val requestDirection: FriendRequestDirection = FriendRequestDirection.NONE,
        val planTier: UserPlanVisualHelper.PlanTier = UserPlanVisualHelper.PlanTier.NORMAL,
        val isVerified: Boolean = false
    ) {
        val isPendingRequest: Boolean
            get() = requestDirection != FriendRequestDirection.NONE
    }

    sealed class PendingRequestEntry {
        data class SectionHeader(val title: String) : PendingRequestEntry()
        data class FriendReq(val item: FriendListItem) : PendingRequestEntry()
        data class MessageReq(val row: ChatRowItem) : PendingRequestEntry()
    }

    inner class UnifiedRequestsAdapter : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        private var entries = listOf<PendingRequestEntry>()
        fun submitList(list: List<PendingRequestEntry>) {
            entries = list
            notifyDataSetChanged()
        }

        private inner class HeaderViewHolder(val titleView: TextView) : RecyclerView.ViewHolder(titleView)

        override fun getItemViewType(position: Int): Int = when (entries[position]) {
            is PendingRequestEntry.SectionHeader -> 0
            is PendingRequestEntry.FriendReq -> 1
            is PendingRequestEntry.MessageReq -> 2
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            return when (viewType) {
                0 -> {
                    val d = parent.resources.displayMetrics.density
                    val tv = TextView(parent.context).apply {
                        layoutParams = RecyclerView.LayoutParams(
                            RecyclerView.LayoutParams.MATCH_PARENT,
                            RecyclerView.LayoutParams.WRAP_CONTENT
                        )
                        setPadding((18 * d).toInt(), (12 * d).toInt(), (18 * d).toInt(), (4 * d).toInt())
                        textSize = 11f
                        setTextColor(Color.parseColor("#64748B"))
                        setTypeface(null, Typeface.BOLD)
                        letterSpacing = 0.04f
                    }
                    HeaderViewHolder(tv)
                }
                1 -> friendsListAdapter.onCreateViewHolder(parent, 0)
                else -> activeChatsAdapter.onCreateViewHolder(parent, 0)
            }
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            when (val entry = entries[position]) {
                is PendingRequestEntry.SectionHeader -> (holder as HeaderViewHolder).titleView.text = entry.title
                is PendingRequestEntry.FriendReq -> friendsListAdapter.bindItem(holder as FriendsListAdapter.ViewHolder, entry.item)
                is PendingRequestEntry.MessageReq -> activeChatsAdapter.bindRow(holder as ActiveChatsAdapter.ViewHolder, entry.row)
            }
        }

        override fun getItemCount(): Int = entries.size
    }

    inner class FriendsListAdapter(
        private val onFriendClick: (FriendListItem) -> Unit,
        private val onFriendLongClick: (FriendListItem) -> Unit,
        private val onAcceptRequest: (FriendListItem) -> Unit,
        private val onRejectRequest: (FriendListItem) -> Unit,
        private val onCancelRequest: (FriendListItem) -> Unit
    ) : RecyclerView.Adapter<FriendsListAdapter.ViewHolder>() {
        private var items = listOf<FriendListItem>()
        fun submitList(list: List<FriendListItem>) { items = list; notifyDataSetChanged() }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val tvName: TextView = view.findViewById(R.id.tvSearchUserName)
            val ivVerified: ImageView? = view.findViewById(R.id.ivSearchUserVerified)
            val tvPlanBadge: TextView? = view.findViewById(R.id.tvSearchUserPlanBadge)
            val tvMetaDot: TextView? = view.findViewById(R.id.tvSearchUserMetaDot)
            val tvRole: TextView = view.findViewById(R.id.tvSearchUserRole)
            val tvSecondaryStatus: TextView? = view.findViewById(R.id.tvSearchUserSecondaryStatus)
            val tvNote: TextView = view.findViewById(R.id.tvSearchUserRequestNote)
            val tvInitial: TextView = view.findViewById(R.id.tvSearchUserInitial)
            val ivPhoto: ImageView = view.findViewById(R.id.ivSearchUserPhoto)
            val cardAvatar: MaterialCardView? = view.findViewById(R.id.cardSearchUserAvatar)
            val viewGoldRing: View? = view.findViewById(R.id.viewSearchUserGoldRing)
            val ivArrow: ImageView = view.findViewById(R.id.ivSearchUserArrow)
            val tvBadge: TextView = view.findViewById(R.id.tvSearchUserActionBadge)
            val layoutReqActions: View = view.findViewById(R.id.layoutFriendRequestRowActions)
            val btnAccept: View = view.findViewById(R.id.btnAcceptFriendRow)
            val btnReject: View = view.findViewById(R.id.btnRejectFriendRow)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_user_search_result, parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            bindItem(holder, items[position])
        }

        fun bindItem(holder: ViewHolder, item: FriendListItem) {
            holder.tvName.text = item.name
            val title = item.businessTitle ?: "Comprador"
            holder.tvRole.text = if (item.requestDirection == FriendRequestDirection.INCOMING) {
                tr(com.gomezmart.app.R.string.c_solicitud_de_amistad)
            } else {
                title
            }
            holder.tvRole.background = null
            holder.tvRole.setPadding(0, 0, 0, 0)

            UserPlanVisualHelper.applyVerifiedBadge(holder.ivVerified, item.isVerified)
            UserPlanVisualHelper.applyPlanBadge(holder.tvPlanBadge, item.planTier, compact = true)
            UserPlanVisualHelper.applyAvatarRing(
                avatarCard = holder.cardAvatar,
                planTier = item.planTier,
                size = UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                outerGoldRingView = holder.viewGoldRing
            )
            val planVisible = holder.tvPlanBadge?.visibility == View.VISIBLE
            holder.tvMetaDot?.visibility = if (planVisible && holder.tvRole.text.isNotBlank()) View.VISIBLE else View.GONE

            when {
                item.requestDirection == FriendRequestDirection.INCOMING ->
                    holder.tvRole.setTextColor(Color.parseColor("#B45309"))
                title.contains("Dueño", ignoreCase = true) || title.contains("Gestionando", ignoreCase = true) ->
                    holder.tvRole.setTextColor(Color.parseColor("#B45309"))
                title.contains("Colaborador", ignoreCase = true) ->
                    holder.tvRole.setTextColor(Color.parseColor("#6D28D9"))
                else -> holder.tvRole.setTextColor(Color.parseColor("#059669"))
            }

            holder.tvInitial.text = if (item.name.isNotEmpty()) item.name[0].uppercaseChar().toString() else "?"
            com.gomezmart.app.util.GlideHelper.loadUserAvatar(
                context = holder.itemView.context,
                rawUrl = item.photoUrl,
                imageView = holder.ivPhoto,
                fallbackInitialView = holder.tvInitial
            )

            holder.ivArrow.visibility = View.GONE
            when (item.requestDirection) {
                FriendRequestDirection.INCOMING -> {
                    holder.tvSecondaryStatus?.visibility = View.GONE
                    holder.layoutReqActions.visibility = View.VISIBLE
                    holder.tvBadge.visibility = View.GONE
                    if (item.note.isNotBlank()) {
                        holder.tvNote.visibility = View.VISIBLE
                        holder.tvNote.text = "💬 \"${item.note}\""
                    } else {
                        holder.tvNote.visibility = View.GONE
                    }
                    holder.btnAccept.setOnClickListener { onAcceptRequest(item) }
                    holder.btnReject.setOnClickListener { onRejectRequest(item) }
                }
                FriendRequestDirection.OUTGOING -> {
                    holder.layoutReqActions.visibility = View.GONE
                    holder.tvNote.visibility = View.GONE
                    holder.tvSecondaryStatus?.visibility = View.VISIBLE
                    holder.tvSecondaryStatus?.text = tr(com.gomezmart.app.R.string.c_solicitud_enviada_esperando_respuesta)
                    holder.tvBadge.visibility = View.VISIBLE
                    holder.tvBadge.text = tr(com.gomezmart.app.R.string.c_cancelar_2)
                    holder.tvBadge.setTextColor(Color.parseColor("#B45309"))
                    holder.tvBadge.setBackgroundResource(R.drawable.bg_pill_amber_light)
                    holder.tvBadge.setOnClickListener { onCancelRequest(item) }
                }
                FriendRequestDirection.NONE -> {
                    holder.tvSecondaryStatus?.visibility = View.GONE
                    holder.layoutReqActions.visibility = View.GONE
                    holder.tvNote.visibility = View.GONE
                    holder.tvBadge.visibility = View.GONE
                    holder.ivArrow.visibility = View.VISIBLE
                }
            }

            holder.itemView.setOnClickListener { onFriendClick(item) }
            holder.itemView.setOnLongClickListener {
                onFriendLongClick(item)
                true
            }
        }

        override fun getItemCount() = items.size
    }

    data class UserSearchResult(val uid: String, val name: String, val photoUrl: String?, val businessTitle: String?, val businessLogoUrl: String?)

    private fun formatChatListTime(ts: Long): String {
        if (ts <= 0L) return ""
        val now = Calendar.getInstance()
        val msgCal = Calendar.getInstance().apply { timeInMillis = ts }
        val sameYear = now.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR)
        if (sameYear && now.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR)) {
            return SimpleDateFormat("h:mm a", Locale.getDefault()).format(Date(ts)).lowercase(Locale.getDefault())
        }
        val yesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }
        if (yesterday.get(Calendar.YEAR) == msgCal.get(Calendar.YEAR) &&
            yesterday.get(Calendar.DAY_OF_YEAR) == msgCal.get(Calendar.DAY_OF_YEAR)
        ) {
            return "Ayer"
        }
        val diffDays = ((now.timeInMillis - ts) / (24L * 60L * 60L * 1000L))
        return if (diffDays in 0..6) {
            SimpleDateFormat("EEE", Locale.getDefault()).format(Date(ts)).replaceFirstChar { it.uppercase() }
        } else {
            SimpleDateFormat("d MMM", Locale.getDefault()).format(Date(ts))
        }
    }

    inner class ActiveChatsAdapter(
        private val onClick: (ChatRowItem) -> Unit,
        private val onLongClick: (ChatRowItem) -> Unit
    ) : RecyclerView.Adapter<ActiveChatsAdapter.ViewHolder>() {
        private var items = listOf<ChatRowItem>()
        fun submitList(list: List<ChatRowItem>) { items = list; notifyDataSetChanged() }

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val rootCard: MaterialCardView? = view as? MaterialCardView
            val tvName: TextView = view.findViewById(R.id.tvChatUserName)
            val tvHandle: TextView? = view.findViewById(R.id.tvChatUserHandle)
            val tvLastMsg: TextView = view.findViewById(R.id.tvChatLastMessage)
            val tvTime: TextView = view.findViewById(R.id.tvChatTime)
            val tvInitial: TextView = view.findViewById(R.id.tvChatUserInitial)
            val ivPhoto: ImageView = view.findViewById(R.id.ivChatUserPhoto)
            val viewAvatarBg: View? = view.findViewById(R.id.viewChatAvatarBg)
            val viewGoldRing: View? = view.findViewById(R.id.viewChatListGoldRing)
            val cardAvatar: MaterialCardView? = view.findViewById(R.id.cardChatListAvatar)
            val ivVerified: ImageView? = view.findViewById(R.id.ivChatUserVerified)
            val layoutIdentityMeta: View? = view.findViewById(R.id.layoutChatIdentityMeta)
            val tvPlanBadge: TextView? = view.findViewById(R.id.tvChatUserPlanBadge)
            val tvMetaDot: TextView? = view.findViewById(R.id.tvChatMetaDot)
            val roleTv: TextView? = view.findViewById(R.id.tvChatUserRole)
            val unreadBadge: TextView? = view.findViewById(R.id.tvUnreadBadgeItem)
            val avatarContainer: View? = view.findViewById(R.id.layoutChatListAvatarContainer)
            val bizLogoCard: View? = view.findViewById(R.id.cardChatListBizLogo)
            val bizLogoIv: ImageView? = view.findViewById(R.id.ivChatListBizLogo)
            val ivPinned: ImageView? = view.findViewById(R.id.ivChatPinned)
            val ivMuted: ImageView? = view.findViewById(R.id.ivChatMuted)
            val ivTick: ImageView? = view.findViewById(R.id.ivChatStatusTick)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int) =
            ViewHolder(LayoutInflater.from(parent.context).inflate(R.layout.item_active_chat, parent, false))

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            bindRow(holder, items[position])
        }

        fun bindRow(holder: ViewHolder, row: ChatRowItem) {
            val chat = row.chat
            val myUid = auth.currentUser?.uid ?: "GUEST"
            val otherUid = chat.participants.firstOrNull { it != myUid } ?: chat.participants.lastOrNull() ?: ""
            val liveProfile = otherUserProfiles[otherUid]
            val accountStatus = liveProfile?.accountStatus?.takeIf { it.isNotBlank() } ?: row.otherAccountStatus
            val isDeletedAccount = accountStatus == "DELETED"
            val isMergedAccount = accountStatus == "MERGED"

            val rawName = liveProfile?.name?.takeIf { it.isNotBlank() } ?: chat.participantNames[otherUid] ?: when (otherUid) {
                "AI_ASSISTANT" -> "Nexi • Asesor IA"
                "SYSTEM_NOTIFICATIONS" -> "Sistema GoMezMart"
                else -> "Usuario"
            }
            val name = UserDeduplicationHelper.cleanDisplayName(rawName)
            val title = liveProfile?.title?.takeIf { it.isNotBlank() } ?: chat.participantTitles[otherUid] ?: when (otherUid) {
                "AI_ASSISTANT" -> "Asesor IA"
                "SYSTEM_NOTIFICATIONS" -> ""
                else -> "Comprador"
            }
            val bizLogo = chat.participantBusinessLogos[otherUid]
            val unread = (chat.unreadCount[myUid] as? Number)?.toInt() ?: 0

            holder.tvName.text = name
            holder.tvName.setTextColor(
                if (isDeletedAccount || isMergedAccount) Color.parseColor("#64748B") else Color.parseColor("#0F172A")
            )

            // Sublínea de aviso solo para cuentas eliminadas/migradas (sin ruido de @handle en la bandeja)
            holder.tvHandle?.let { handleTv ->
                when {
                    isDeletedAccount -> {
                        handleTv.visibility = View.VISIBLE
                        handleTv.text = tr(com.gomezmart.app.R.string.c_cuenta_no_disponible_manten_pulsado_para)
                        handleTv.setTextColor(Color.parseColor("#94A3B8"))
                    }
                    isMergedAccount -> {
                        handleTv.visibility = View.VISIBLE
                        handleTv.text = tr(com.gomezmart.app.R.string.c_cuenta_migrada_manten_pulsado_para_borra)
                        handleTv.setTextColor(Color.parseColor("#94A3B8"))
                    }
                    else -> {
                        handleTv.visibility = View.GONE
                    }
                }
            }

            val isOtherTyping = chat.id in activeTypingChatIds &&
                !isDeletedAccount &&
                !isMergedAccount &&
                otherUid != "SYSTEM_NOTIFICATIONS" &&
                otherUid != "AI_ASSISTANT"

            val previewBody = when {
                isOtherTyping -> "escribiendo..."
                chat.requestStatus == "PENDING" && chat.requestedBy == myUid -> "⏳ Solicitud enviada: ${chat.lastMessage}"
                chat.requestStatus == "PENDING" -> "📩 Solicitud: ${chat.lastMessage}"
                row.lastMessageSenderId == myUid && chat.lastMessage.isNotBlank() -> "Tú: ${chat.lastMessage}"
                else -> chat.lastMessage
            }
            holder.tvLastMsg.text = previewBody

            // Tipografía y fondo sutil según estado (escribiendo / no leído / fijado)
            if (isOtherTyping) {
                holder.tvLastMsg.setTypeface(null, Typeface.BOLD)
                holder.tvLastMsg.setTextColor(Color.parseColor("#059669"))
                holder.tvTime.setTextColor(if (unread > 0) Color.parseColor("#7C3AED") else Color.parseColor("#059669"))
                holder.tvTime.setTypeface(null, Typeface.BOLD)
            } else if (unread > 0) {
                holder.tvLastMsg.setTypeface(null, Typeface.BOLD)
                holder.tvLastMsg.setTextColor(Color.parseColor("#0F172A"))
                holder.tvTime.setTextColor(Color.parseColor("#7C3AED"))
                holder.tvTime.setTypeface(null, Typeface.BOLD)
            } else {
                holder.tvLastMsg.setTypeface(null, Typeface.NORMAL)
                holder.tvLastMsg.setTextColor(Color.parseColor("#64748B"))
                holder.tvTime.setTextColor(Color.parseColor("#94A3B8"))
                holder.tvTime.setTypeface(null, Typeface.NORMAL)
            }

            holder.rootCard?.let { card ->
                when {
                    otherUid == "SYSTEM_NOTIFICATIONS" -> {
                        card.setCardBackgroundColor(Color.parseColor("#FAF5FF"))
                        card.strokeColor = Color.parseColor("#E9D5FF")
                    }
                    isDeletedAccount || isMergedAccount -> {
                        card.setCardBackgroundColor(Color.parseColor("#F8FAFC"))
                        card.strokeColor = Color.parseColor("#E2E8F0")
                    }
                    unread > 0 -> {
                        card.setCardBackgroundColor(Color.WHITE)
                        card.strokeColor = Color.parseColor("#DDD6FE")
                    }
                    else -> {
                        card.setCardBackgroundColor(Color.WHITE)
                        card.strokeColor = Color.parseColor("#EEF2F6")
                    }
                }
            }

            // Ticks vectoriales de entrega/lectura en fila cuando el último mensaje es mío
            val tickIv = holder.ivTick
            if (tickIv != null) {
                if (!isOtherTyping && row.lastMessageSenderId == myUid && otherUid != "SYSTEM_NOTIFICATIONS") {
                    com.gomezmart.app.util.MessageStatusViewHelper.bind(
                        iconView = tickIv,
                        rawStatus = row.lastMessageStatus,
                        isReadFlag = row.lastMessageStatus == "READ",
                        surface = com.gomezmart.app.util.MessageStatusViewHelper.Surface.LIGHT_CARD
                    )
                } else {
                    tickIv.visibility = View.GONE
                }
            }

            // Iconos de fijado / silenciado
            holder.ivPinned?.visibility = if (row.isPinned || otherUid == "SYSTEM_NOTIFICATIONS") View.VISIBLE else View.GONE
            holder.ivMuted?.visibility = if (row.isMuted) View.VISIBLE else View.GONE

            // Fila 2: Rol en texto limpio (sin caja) junto a la píldora de plan
            val roleTv = holder.roleTv
            if (roleTv != null) {
                if (otherUid == "SYSTEM_NOTIFICATIONS" || (!isDeletedAccount && !isMergedAccount && title.isBlank())) {
                    roleTv.visibility = View.GONE
                } else {
                    roleTv.visibility = View.VISIBLE
                    val cleanTitle = when {
                        isDeletedAccount -> "Cuenta eliminada"
                        isMergedAccount -> "Cuenta unificada"
                        otherUid == "AI_ASSISTANT" -> "Asesor IA"
                        else -> title
                    }
                    roleTv.text = cleanTitle
                    roleTv.background = null
                    roleTv.setPadding(0, 0, 0, 0)

                    val textHex = when {
                        isDeletedAccount -> "#64748B"
                        isMergedAccount -> "#4F46E5"
                        cleanTitle.contains("Prestamista", ignoreCase = true) ||
                            cleanTitle.contains("Cobrador", ignoreCase = true) ||
                            cleanTitle.contains("Préstamo", ignoreCase = true) ||
                            cleanTitle.contains("Financiero", ignoreCase = true) -> "#059669"
                        cleanTitle.contains("Hotel", ignoreCase = true) ||
                            cleanTitle.contains("Huésped", ignoreCase = true) ||
                            cleanTitle.contains("Recepcionista", ignoreCase = true) ||
                            cleanTitle.contains("Reserva", ignoreCase = true) -> "#1D4ED8"
                        cleanTitle.contains("Dueño", ignoreCase = true) ||
                            cleanTitle.contains("Vendedor", ignoreCase = true) ||
                            cleanTitle.contains("Gestionando", ignoreCase = true) ||
                            cleanTitle.contains("Tienda", ignoreCase = true) -> "#B45309"
                        cleanTitle.contains("Comprador", ignoreCase = true) ||
                            cleanTitle.contains("Cliente", ignoreCase = true) -> "#059669"
                        cleanTitle.contains("Proveedor", ignoreCase = true) -> "#C2410C"
                        cleanTitle.contains("IA", ignoreCase = true) -> "#0284C7"
                        cleanTitle.contains("Colaborador", ignoreCase = true) -> "#6D28D9"
                        else -> "#64748B"
                    }
                    roleTv.setTextColor(Color.parseColor(textHex))
                }
            }

            // Badge de no leídos
            val unreadBadge = holder.unreadBadge
            if (unreadBadge != null) {
                if (unread > 0) {
                    unreadBadge.visibility = View.VISIBLE
                    unreadBadge.text = if (unread > 99) "99+" else unread.toString()
                } else {
                    unreadBadge.visibility = View.GONE
                }
            }

            // Avatar (atenuado para cuentas eliminadas/unificadas)
            holder.avatarContainer?.visibility = View.VISIBLE
            holder.avatarContainer?.alpha = when {
                isDeletedAccount -> 0.45f
                isMergedAccount -> 0.6f
                else -> 1.0f
            }
            when (otherUid) {
                "AI_ASSISTANT" -> {
                    holder.viewGoldRing?.visibility = View.GONE
                    holder.cardAvatar?.strokeWidth = 0
                    UserPlanVisualHelper.applyPlanBadge(holder.tvPlanBadge, UserPlanVisualHelper.PlanTier.NORMAL)
                    UserPlanVisualHelper.applyVerifiedBadge(holder.ivVerified, false)
                    holder.viewAvatarBg?.visibility = View.VISIBLE
                    holder.viewAvatarBg?.setBackgroundResource(R.drawable.bg_avatar_ai_gradient)
                    holder.tvInitial.text = ""
                    holder.ivPhoto.visibility = View.VISIBLE
                    holder.ivPhoto.setImageResource(R.drawable.ic_nexi_avatar)
                    holder.cardAvatar?.setCardBackgroundColor(Color.TRANSPARENT)
                }
                "SYSTEM_NOTIFICATIONS" -> {
                    holder.viewGoldRing?.visibility = View.GONE
                    holder.cardAvatar?.strokeWidth = 0
                    UserPlanVisualHelper.applyPlanBadge(holder.tvPlanBadge, UserPlanVisualHelper.PlanTier.NORMAL)
                    UserPlanVisualHelper.applyVerifiedBadge(holder.ivVerified, false)
                    holder.viewAvatarBg?.visibility = View.VISIBLE
                    holder.viewAvatarBg?.setBackgroundResource(R.drawable.bg_avatar_system_gradient)
                    holder.tvInitial.text = "📢"
                    holder.tvInitial.textSize = 20f
                    holder.tvInitial.setTextColor(Color.WHITE)
                    holder.ivPhoto.visibility = View.GONE
                    holder.cardAvatar?.setCardBackgroundColor(Color.TRANSPARENT)
                }
                else -> {
                    holder.viewAvatarBg?.visibility = View.GONE
                    holder.cardAvatar?.setCardBackgroundColor(
                        if (isDeletedAccount) Color.parseColor("#E2E8F0") else Color.parseColor("#F3E8FF")
                    )

                    val isInactive = isDeletedAccount || isMergedAccount
                    val identityState = if (liveProfile != null) {
                        UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = liveProfile.planTier.rawCode,
                            planExpiresAt = liveProfile.planExpiresAt,
                            rawVerificationStatus = if (liveProfile.isVerified) "APPROVED" else "NONE",
                            rawIsVerified = liveProfile.isVerified
                        )
                    } else {
                        UserPlanVisualHelper.resolveFromLocalCache(
                            rawPlanTier = row.otherPlanTier,
                            planExpiresAt = row.otherPlanExpiresAt,
                            rawVerificationStatus = null,
                            rawIsVerified = row.otherIsVerified
                        )
                    }

                    UserPlanVisualHelper.applyAvatarRing(
                        avatarCard = holder.cardAvatar,
                        planTier = identityState.planTier,
                        size = UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
                        isInactiveAccount = isInactive,
                        outerGoldRingView = holder.viewGoldRing
                    )
                    UserPlanVisualHelper.applyPlanBadge(
                        badgeView = holder.tvPlanBadge,
                        planTier = if (isInactive) UserPlanVisualHelper.PlanTier.NORMAL else identityState.planTier,
                        compact = true
                    )
                    UserPlanVisualHelper.applyVerifiedBadge(
                        verifiedIcon = holder.ivVerified,
                        isOfficiallyVerified = !isInactive && identityState.isOfficiallyVerified
                    )

                    val initial = if (name.isNotEmpty()) name[0].uppercaseChar().toString() else "?"
                    holder.tvInitial.text = initial
                    holder.tvInitial.textSize = 19f
                    holder.tvInitial.setTextColor(
                        if (isDeletedAccount) Color.parseColor("#64748B") else Color.parseColor("#7C3AED")
                    )

                    val photo = liveProfile?.photoUrl?.takeIf { it.isNotBlank() } ?: chat.participantPhotos[otherUid]
                    com.gomezmart.app.util.GlideHelper.loadUserAvatar(
                        context = holder.itemView.context,
                        rawUrl = photo,
                        imageView = holder.ivPhoto,
                        fallbackInitialView = holder.tvInitial
                    )
                }
            }

            // Sincronizar fila 2 ([Plan] · Rol) sin espacios muertos
            val planVisible = holder.tvPlanBadge?.visibility == View.VISIBLE
            val roleVisible = holder.roleTv?.visibility == View.VISIBLE
            holder.tvMetaDot?.visibility = if (planVisible && roleVisible) View.VISIBLE else View.GONE
            holder.layoutIdentityMeta?.visibility = if (planVisible || roleVisible) View.VISIBLE else View.GONE

            val bizLogoCard = holder.bizLogoCard
            val bizLogoIv = holder.bizLogoIv
            if (bizLogoCard != null && bizLogoIv != null) {
                if (!bizLogo.isNullOrEmpty()) {
                    bizLogoCard.visibility = View.VISIBLE
                    Glide.with(holder.itemView.context).load(bizLogo).circleCrop().into(bizLogoIv)
                } else {
                    bizLogoCard.visibility = View.GONE
                }
            }

            val ts = when (val t = chat.lastMessageTime) {
                is Timestamp -> t.toDate().time
                is Number -> t.toLong()
                else -> 0L
            }
            holder.tvTime.text = formatChatListTime(ts)

            holder.itemView.setOnClickListener { onClick(row) }
            holder.itemView.setOnLongClickListener {
                onLongClick(row)
                true
            }
        }

        override fun getItemCount() = items.size
    }

    private fun showChatOptionsSheet(row: ChatRowItem) {
        val chat = row.chat
        if (chat.id == "SYSTEM_ANNOUNCEMENTS_CHAT" || chat.id == "AI_ASSISTANT_CHAT") {
            Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_este_canal_oficial_siempre_permanece_fij), Toast.LENGTH_SHORT).show()
            return
        }
        val myUid = auth.currentUser?.uid ?: return
        val otherUid = chat.participants.firstOrNull { it != myUid } ?: ""
        val liveProfile = otherUserProfiles[otherUid]
        val liveName = liveProfile?.name?.takeIf { it.isNotBlank() }
        val otherName = liveName ?: chat.participantNames[otherUid] ?: "Chat"
        val accountStatus = liveProfile?.accountStatus?.takeIf { it.isNotBlank() } ?: row.otherAccountStatus
        val unread = (chat.unreadCount[myUid] as? Number)?.toInt() ?: 0

        val sheet = BottomSheetDialog(requireContext())
        val view = layoutInflater.inflate(R.layout.dialog_chat_item_options, null)
        sheet.setContentView(view)

        val handleTag = (liveProfile?.username?.takeIf { it.isNotBlank() } ?: row.otherUsername)
            .takeIf { it.isNotBlank() }?.let { " (@$it)" }.orEmpty()
        view.findViewById<TextView>(R.id.tvChatOptionSheetTitle).text = "$otherName$handleTag"
        val btnPin = view.findViewById<MaterialButton>(R.id.btnOptionPinChat)
        val btnMute = view.findViewById<MaterialButton>(R.id.btnOptionMuteChat)
        val btnReadUnread = view.findViewById<MaterialButton>(R.id.btnOptionMarkReadUnread)
        val btnClear = view.findViewById<MaterialButton>(R.id.btnOptionClearMessages)
        val btnDelete = view.findViewById<MaterialButton>(R.id.btnOptionDeleteChat)

        btnPin.text = if (row.isPinned) "📌  Desfijar chat" else "📌  Fijar chat arriba"
        btnMute.text = if (row.isMuted) "🔔  Activar notificaciones" else "🔕  Silenciar notificaciones"
        btnReadUnread.text = if (unread > 0) tr(com.gomezmart.app.R.string.c_marcar_como_leido_2) else tr(com.gomezmart.app.R.string.c_marcar_como_no_leido)
        if (accountStatus == "DELETED" || accountStatus == "MERGED") {
            btnDelete.text = tr(com.gomezmart.app.R.string.c_eliminar_conversacion_obsoleta)
        }

        val dao = ChatDatabase.getInstance(requireContext()).chatDao()

        btnPin.setOnClickListener {
            sheet.dismiss()
            lifecycleScope.launch(Dispatchers.IO) {
                dao.setPinned(myUid, chat.id, !row.isPinned)
            }
        }

        btnMute.setOnClickListener {
            sheet.dismiss()
            lifecycleScope.launch(Dispatchers.IO) {
                dao.setMuted(myUid, chat.id, !row.isMuted)
                // El servidor también lo sabe: sigue entregando, pero sin despertar el teléfono ni avisar
                ChatRelayManager.syncChatMutedToCloud(myUid, otherUid, !row.isMuted)
                if (!row.isMuted) com.gomezmart.app.util.NotificationHelper.cancelChatNotification(requireContext().applicationContext, otherUid)
            }
        }

        btnReadUnread.setOnClickListener {
            sheet.dismiss()
            if (unread > 0) {
                ChatRelayManager.markChatAsRead(requireContext(), chat.id, otherUid)
            } else {
                lifecycleScope.launch(Dispatchers.IO) {
                    dao.updateUnreadCount(myUid, chat.id, 1)
                }
            }
        }

        btnClear.setOnClickListener {
            sheet.dismiss()
            AlertDialog.Builder(requireContext())
                .setTitle(tr(com.gomezmart.app.R.string.c_vaciar_mensajes))
                .setMessage(tr(com.gomezmart.app.R.string.c_se_borraran_los_mensajes_y_fotos))
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_vaciar)) { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        ChatRelayManager.clearChatHistoryLocally(requireContext(), chat.id)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_mensajes_vaciados), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
                .show()
        }

        btnDelete.setOnClickListener {
            sheet.dismiss()
            AlertDialog.Builder(requireContext())
                .setTitle(tr(com.gomezmart.app.R.string.c_eliminar_chat))
                .setMessage(tr(com.gomezmart.app.R.string.c_se_borrara_de_este_telefono_y))
                .setPositiveButton(tr(com.gomezmart.app.R.string.c_eliminar_2)) { _, _ ->
                    lifecycleScope.launch(Dispatchers.IO) {
                        ChatRelayManager.deleteChatLocally(requireContext(), chat.id)
                        withContext(Dispatchers.Main) {
                            Toast.makeText(requireContext(), tr(com.gomezmart.app.R.string.c_chat_eliminado_2), Toast.LENGTH_SHORT).show()
                        }
                    }
                }
                .setNegativeButton(tr(com.gomezmart.app.R.string.c_cancelar), null)
                .show()
        }

        sheet.show()
    }
}
