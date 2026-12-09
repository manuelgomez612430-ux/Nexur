package com.gomezmart.app

import android.Manifest
import android.app.Dialog
import android.app.NotificationManager
import android.animation.Animator
import android.animation.AnimatorSet
import android.animation.ObjectAnimator
import android.content.BroadcastReceiver
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Paint
import android.text.Editable
import android.text.TextWatcher
import android.view.HapticFeedbackConstants
import android.view.animation.AccelerateDecelerateInterpolator
import android.view.inputmethod.InputMethodManager
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.ItemTouchHelper
import com.gomezmart.app.util.ChatMessageReactionsHelper
import com.gomezmart.app.util.ChatTypingHelper
import com.gomezmart.app.util.NotificationHelper
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import com.google.android.material.button.MaterialButton
import android.widget.EditText
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.app.ActivityCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.LinearLayoutManager
import android.graphics.drawable.Drawable
import androidx.recyclerview.widget.RecyclerView
import androidx.viewbinding.ViewBinding
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target

import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.DocumentSnapshot
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import com.google.firebase.firestore.ListenerRegistration
import com.google.firebase.firestore.MetadataChanges
import com.google.firebase.firestore.Query
import com.google.firebase.firestore.SetOptions
import com.google.firebase.firestore.Source
import com.gomezmart.app.data.*
import com.gomezmart.app.databinding.*
import com.gomezmart.app.databinding.ItemChatMessageOrderAlertMeBinding
import com.gomezmart.app.databinding.ItemChatMessageOrderAlertOtherBinding
import com.gomezmart.app.network.SupabaseManager
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import java.io.FileOutputStream
import kotlinx.coroutines.withContext
import android.net.Uri
import android.provider.MediaStore
import android.widget.ProgressBar
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.FileProvider
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import com.google.android.gms.location.LocationServices
import com.google.firebase.Timestamp
import com.gomezmart.app.util.ChatMediaStorageHelper
import com.gomezmart.app.util.ChatRelayManager
import com.gomezmart.app.util.GlideHelper
import com.google.android.material.bottomsheet.BottomSheetDialog
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import androidx.lifecycle.repeatOnLifecycle
import java.text.SimpleDateFormat
import java.util.*
import java.io.File

/** Chats de pedido: mensajes en vivo (los más recientes) y tamaño de cada página anterior. */
private const val ORDER_LIVE_WINDOW = 40L
private const val ORDER_PAGE_SIZE = 40L
/** Tope de productos que el selector del chat pide al servidor cuando no hay inventario local. */
private const val PICKER_REMOTE_LIMIT = 30L

class ChatActivity : BaseActivity() {

    private lateinit var binding: ActivityChatBinding
    private val db = FirebaseFirestore.getInstance()
    private val auth = FirebaseAuth.getInstance()
    private var orderId: String = ""
    private var chatRegistration: ListenerRegistration? = null
    private var chatMetadataRegistration: ListenerRegistration? = null
    private var inboxRelayRegistration: ListenerRegistration? = null
    private var otherProfileRegistration: ListenerRegistration? = null
    private var otherRootProfileRegistration: ListenerRegistration? = null
    private var myProfileRegistration: ListenerRegistration? = null
    private var localMessagesJob: Job? = null
    private var localChatMetaJob: Job? = null
    private val systemChatRegistrations = mutableListOf<ListenerRegistration>()
    
    private var isReceiverRegistered = false
    private val newChatMessageReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val incomingChatId = intent?.getStringExtra("chatId")
            if (incomingChatId.isNullOrEmpty() || incomingChatId == orderId) {
                refreshMessagesWithCurrentFilter()
            }
        }
    }
    
    private var isSystemChat: Boolean = false
    private var globalSystemMsgs = listOf<ChatMessage>()
    private var privateSystemMsgs = listOf<ChatMessage>()
    private var directSystemMsgs = listOf<ChatMessage>()
    
    private var lastClearedAt: Long = 0L
    private lateinit var adapter: ChatAdapter

    private var isDirectChat: Boolean = false
    private var otherUserId: String = ""
    /** ¿Somos amigos? Solo entonces se muestra su @usuario (puede salir del correo). */
    private var otherIsFriendForHandle: Boolean = false
    private var otherFriendRegistration: com.google.firebase.firestore.ListenerRegistration? = null
    private var otherUserName: String = ""
    private var otherPlanTier: com.gomezmart.app.util.UserPlanVisualHelper.PlanTier =
        com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL
    private var otherIsVerified: Boolean = false
    private var otherAccountStatusCurrent: String = "ACTIVE"
    private var isMessageRequestIntent: Boolean = false
    private var chatRequestStatus: String = "ACCEPTED"
    private var chatRequestedBy: String = ""
    private var chatDocExists: Boolean = false
    private val orderPreviewCache = mutableMapOf<String, OrderModel>()
    private val orderPreviewInFlight = mutableSetOf<String>()
    private val orderLiveListeners = mutableMapOf<String, com.google.firebase.firestore.ListenerRegistration>()
    private val orderUpdatingIds = mutableSetOf<String>()

    // Estado estilo WhatsApp: Selección en sitio, Responder, Editar, resaltar cita y "escribiendo..."
    private var selectedMessageId: String? = null
    private var selectedMessage: ChatMessage? = null
    private lateinit var selectionBackCallback: androidx.activity.OnBackPressedCallback
    private var replyingToMessage: ChatMessage? = null
    private var editingMessage: ChatMessage? = null
    private var highlightedMessageId: String? = null
    private var normalHeaderSubtitle: String = ""
    private var normalHeaderRoleKey: String = ""
    private var isOtherUserTyping: Boolean = false
    private var amITypingSent: Boolean = false
    private var lastTypingHeartbeatMs: Long = 0L
    private var typingIdleStopJob: Job? = null
    private var remoteTypingObserveJob: Job? = null

    private val galleryLauncher = registerForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            val file = copyUriToFile(uri)
            if (file != null) {
                uploadChatImage(file)
            } else {
                Toast.makeText(this, "Error al procesar la imagen seleccionada", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun copyUriToFile(uri: Uri): File? {
        return try {
            val inputStream = contentResolver.openInputStream(uri) ?: return null
            val tempFile = File(getExternalFilesDir(null), "chat_gallery_${System.currentTimeMillis()}.jpg")
            val outputStream = tempFile.outputStream()
            inputStream.copyTo(outputStream)
            inputStream.close()
            outputStream.close()
            tempFile
        } catch (e: Exception) {
            Log.e("ChatActivity", "Error al copiar URI: ${e.message}")
            null
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        binding = ActivityChatBinding.inflate(layoutInflater)
        setContentView(binding.root)

        // Manejar insets de cabecera y teclado (IME)
        applyWindowInsets(binding.appBarChat, applyTop = true, applyBottom = false)

        ViewCompat.setOnApplyWindowInsetsListener(binding.layoutChatInput) { v, insets ->
            val imeHeight = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val navBarHeight = insets.getInsets(WindowInsetsCompat.Type.navigationBars()).bottom
            val bottomInset = if (imeHeight > 0) imeHeight else navBarHeight

            val params = v.layoutParams as? ViewGroup.MarginLayoutParams
            if (params != null && params.bottomMargin != bottomInset) {
                params.bottomMargin = bottomInset
                v.layoutParams = params
            }
            insets
        }

        binding.etChatMessage.setOnFocusChangeListener { _, hasFocus ->
            if (hasFocus) {
                clearMessageSelection()
                binding.rvChatMessages.postDelayed({
                    if (::adapter.isInitialized && adapter.itemCount > 0) {
                        binding.rvChatMessages.smoothScrollToPosition(adapter.itemCount - 1)
                    }
                }, 200)
            }
        }

        orderId = intent.getStringExtra("ORDER_ID") ?: ""
        otherUserId = intent.getStringExtra("OTHER_USER_ID") ?: ""
        otherUserName = intent.getStringExtra("OTHER_USER_NAME") ?: "Chat"
        val otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: ""
        val otherTitle = intent.getStringExtra("OTHER_USER_TITLE") ?: ""
        val otherUsername = intent.getStringExtra("OTHER_USER_USERNAME") ?: ""
        val otherAccountStatus = intent.getStringExtra("OTHER_ACCOUNT_STATUS") ?: "ACTIVE"
        otherAccountStatusCurrent = otherAccountStatus
        otherPlanTier = com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.fromRaw(
            intent.getStringExtra("OTHER_USER_PLAN_TIER")
        )
        otherIsVerified = intent.getBooleanExtra("OTHER_USER_VERIFIED", false)
        val otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: ""
        isSystemChat = orderId == "SYSTEM_ANNOUNCEMENTS_CHAT" || otherUserId == "SYSTEM_NOTIFICATIONS" || intent.getBooleanExtra("IS_READ_ONLY_SYSTEM", false)
        isDirectChat = intent.getBooleanExtra("IS_DIRECT", false) || orderId.contains("_") || isSystemChat
        if (isDirectChat && !isSystemChat && otherUserId.isNotBlank()) {
            otherUserId = ChatRelayManager.canonicalizeOtherUid(otherUserId)
            val currentUid = auth.currentUser?.uid
            if (!currentUid.isNullOrBlank() && otherUserId.isNotBlank()) {
                orderId = ChatRelayManager.buildDirectChatId(currentUid, otherUserId)
            }
        }
        // Sin id de chat (notificación o enlace incompleto) Firestore lanza IllegalArgumentException
        // con document(""): cerrar la pantalla en vez de cerrar la app.
        if (orderId.isBlank()) {
            Toast.makeText(this, "No se pudo abrir este chat", Toast.LENGTH_SHORT).show()
            finish()
            return
        }
        isMessageRequestIntent = intent.getBooleanExtra("IS_MESSAGE_REQUEST", false)
        if (isMessageRequestIntent) {
            chatRequestStatus = "PENDING"
            chatRequestedBy = auth.currentUser?.uid ?: ""
        }

        binding.tvChatHeaderName.text = otherUserName
        val initialSubtitle = when {
            otherAccountStatus == "DELETED" -> "Cuenta eliminada"
            otherAccountStatus == "MERGED" -> "Cuenta unificada"
            // El @usuario solo se muestra si son amigos (se confirma al cargar el perfil, más abajo).
            otherTitle.isNotEmpty() -> otherTitle
            else -> "Usuario"
        }
        normalHeaderSubtitle = initialSubtitle
        normalHeaderRoleKey = initialSubtitle
        binding.tvChatHeaderRole.text = initialSubtitle
        binding.tvChatHeaderInitial.text = if (otherUserName.isNotEmpty()) otherUserName[0].uppercaseChar().toString() else "?"
        updateRoleColor(binding.tvChatHeaderRole.text.toString())
        applyOtherHeaderPlanVisuals()

        if (isDirectChat && !isSystemChat && orderId.isNotBlank()) {
            val myUid = auth.currentUser?.uid.orEmpty()
            if (myUid.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        val localMeta = com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity)
                            .chatDao().getChat(myUid, orderId)
                        if (localMeta != null) {
                            val cachedState = com.gomezmart.app.util.UserPlanVisualHelper.resolveFromLocalCache(
                                rawPlanTier = localMeta.otherPlanTier,
                                planExpiresAt = localMeta.otherPlanExpiresAt,
                                rawVerificationStatus = null,
                                rawIsVerified = localMeta.otherIsVerified
                            )
                            withContext(Dispatchers.Main) {
                                otherPlanTier = cachedState.planTier
                                otherIsVerified = cachedState.isOfficiallyVerified
                                applyOtherHeaderPlanVisuals()
                            }
                        }
                    } catch (_: Exception) {}
                }
            }
        }

        if (otherAccountStatus == "DELETED" || otherAccountStatus == "MERGED") {
            binding.btnSendMessage.visibility = View.GONE
            binding.btnShareOptions.visibility = View.GONE
            binding.etChatMessage.isEnabled = false
            binding.etChatMessage.hint = if (otherAccountStatus == "DELETED") {
                "Esta cuenta fue eliminada (solo lectura)"
            } else {
                "Esta cuenta fue unificada (solo lectura)"
            }
        }

        if (isSystemChat || otherUserId == "AI_ASSISTANT" || otherUserId == "SYSTEM_NOTIFICATIONS") {
            binding.layoutChatHeaderAvatarContainer.visibility = View.GONE
            binding.btnSendMessage.visibility = View.GONE
            binding.btnShareOptions.visibility = View.GONE
            binding.etChatMessage.isEnabled = false
            binding.etChatMessage.isFocusable = false
            binding.etChatMessage.isClickable = false
            binding.etChatMessage.hint = "🔒 Canal oficial solo de lectura (Sistema)"
        } else {
            binding.layoutChatHeaderAvatarContainer.visibility = View.VISIBLE
            val prefillMsg = intent.getStringExtra("PREFILL_MESSAGE")?.trim().orEmpty()
            if (prefillMsg.isNotEmpty() && binding.etChatMessage.text.isNullOrBlank()) {
                binding.etChatMessage.setText(prefillMsg)
                binding.etChatMessage.setSelection(prefillMsg.length)
            }
        }
        
        if (otherPhoto.isNotEmpty()) {
            binding.ivChatHeaderPhoto.visibility = View.VISIBLE
            Glide.with(this).load(otherPhoto)
                .apply(GlideHelper.getOptions(this))
                .circleCrop().into(binding.ivChatHeaderPhoto)
        } else {
            binding.ivChatHeaderPhoto.visibility = View.GONE
        }
        
        if (otherBizLogo.isNotEmpty()) {
            binding.cardChatHeaderBizLogo.visibility = View.VISIBLE
            Glide.with(this).load(otherBizLogo)
                .apply(GlideHelper.getOptions(this))
                .circleCrop().into(binding.ivChatHeaderBizLogo)
        } else {
            binding.cardChatHeaderBizLogo.visibility = View.GONE
        }

        val headerClickListener = View.OnClickListener {
            showUserProfilePreviewDialog()
        }
        binding.ivChatHeaderPhoto.setOnClickListener(headerClickListener)
        binding.tvChatHeaderName.setOnClickListener(headerClickListener)
        binding.tvChatHeaderRole.setOnClickListener(headerClickListener)
        binding.cardChatHeaderBizLogo.setOnClickListener(headerClickListener)
        binding.tvChatHeaderPlanBadge.setOnClickListener(headerClickListener)
        binding.ivChatHeaderVerified.setOnClickListener(headerClickListener)

        binding.toolbarChat.setNavigationOnClickListener { finish() }

        setupMessageSelectionControls()
        clearNotificationsFromThisUser()
        checkUserRoleForSharing()
        setupRecyclerView()
        setupListeners()
        
        if (isDirectChat) {
            loadInitialUnreadCountAndStartListener()
            fetchParticipantProfiles()
        } else {
            startChatListener()
        }
    }

    private fun clearNotificationsFromThisUser() {
        if (otherUserId.isNotEmpty()) {
            NotificationHelper.clearChatHistory(otherUserId)
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(otherUserId.hashCode())
        }
        if (otherUserName.isNotEmpty()) {
            NotificationHelper.clearChatHistory(otherUserName)
            val manager = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            manager.cancel(otherUserName.hashCode())
        }
    }

    private fun loadInitialUnreadCountAndStartListener() {
        if (isSystemChat) {
            startChatListener()
            return
        }
        val myUid = auth.currentUser?.uid
        if (myUid.isNullOrEmpty()) {
            startChatListener()
            return
        }

        // 1) Abrir el observador local de ChatDatabase INMEDIATAMENTE (0 ms de espera de red, estilo WhatsApp)
        startChatListener()

        // 2) Leer marca local de no leídos para ubicar el separador con precisión y marcar como leído
        lifecycleScope.launch {
            try {
                val localChat = withContext(Dispatchers.IO) {
                    com.gomezmart.app.data.ChatDatabaseMigrator.migrateFromLegacyAppDatabaseIfNeeded(this@ChatActivity)
                    com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity).chatDao().getChat(myUid, orderId)
                }
                if (localChat != null) {
                    chatDocExists = true
                    chatRequestStatus = localChat.requestStatus
                    chatRequestedBy = localChat.requestedBy
                    if (localChat.requestStatus == "ACCEPTED") {
                        isMessageRequestIntent = false
                    }
                    if (localChat.unreadCount > 0) {
                        initialUnreadCount = localChat.unreadCount
                        unreadSeparatorBoundaryTs = localChat.lastReadByMeAt
                        refreshMessagesWithCurrentFilter()
                    } else {
                        initialUnreadCount = 0
                        unreadSeparatorBoundaryTs = -1L
                    }
                    // Si el chat local ya guarda el nombre real de la persona (vs nombre de tienda), mostrarlo al instante
                    val preferredName = ChatRelayManager.resolvePreferredContactName(
                        existingName = localChat.otherName,
                        incomingName = otherUserName,
                        incomingTitle = binding.tvChatHeaderRole.text.toString()
                    )
                    if (preferredName.isNotBlank() && preferredName != otherUserName) {
                        otherUserName = preferredName
                        binding.tvChatHeaderName.text = otherUserName
                        binding.tvChatHeaderInitial.text = otherUserName[0].uppercaseChar().toString()
                    }
                }
            } catch (_: Exception) {}

            resetUnreadCount()

            // 3) En segundo plano (sin bloquear renderizado), drenar buzón solo si el listener global no está activo
            launch(Dispatchers.IO) {
                try {
                    ChatRelayManager.pullPendingInboxIfListenerInactive(this@ChatActivity)
                } catch (_: Exception) {}
            }
        }
    }

    private fun resetUnreadCount() {
        if (isSystemChat) {
            SyncManager.markSystemChatAsRead(this)
            NotificationHelper.clearSystemAnnouncementNotifications(this)
            return
        }
        if (isDirectChat && orderId.isNotEmpty()) {
            ChatRelayManager.markChatAsRead(this, orderId, otherUserId)
        }
    }

    private var currentMyProfile: Map<String, Any>? = null
    private var otherDirectorySnapshot: DocumentSnapshot? = null
    private var otherRootSnapshot: DocumentSnapshot? = null

    private fun fetchParticipantProfiles() {
        if (isSystemChat) return
        val myUid = auth.currentUser?.uid ?: return

        // 1. Escuchar MI PROPIO perfil (para mantener consistencia de metadatos locales)
        myProfileRegistration = db.collection("users").document(myUid).collection("profile").document("info")
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null && snapshot.exists()) {
                    currentMyProfile = snapshot.data
                }
            }

        // 2. Reconciliación determinística sin race condition:
        // `user_directory/{otherUserId}` (SSOT público) > `users/{otherUserId}` (respaldo + plan/verificación + estado cuenta).
        fun applyMergedOtherIdentity() {
            val dirSnap = otherDirectorySnapshot
            val rootSnap = otherRootSnapshot
            val dirExists = dirSnap != null && dirSnap.exists()
            val rootExists = rootSnap != null && rootSnap.exists()

            if (!dirExists && rootSnap != null && !rootExists && !rootSnap.metadata.isFromCache) {
                otherAccountStatusCurrent = "DELETED"
                applyOtherHeaderPlanVisuals()
                binding.tvChatHeaderRole.text = "Cuenta eliminada"
                updateRoleColor("Cuenta eliminada")
                binding.btnSendMessage.visibility = View.GONE
                binding.btnShareOptions.visibility = View.GONE
                binding.etChatMessage.isEnabled = false
                binding.etChatMessage.hint = "Esta cuenta fue eliminada (solo lectura)"
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity).chatDao().updateOtherIdentityStatus(
                            ownerUid = myUid,
                            otherUid = otherUserId,
                            username = "",
                            accountStatus = "DELETED"
                        )
                    } catch (_: Exception) {}
                }
                return
            }
            if (!dirExists && !rootExists) return

            val dirName = if (dirExists) com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromDirectoryDocument(dirSnap) else ""
            val rootName = if (rootExists) com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveFromUserDocument(rootSnap) else ""

            val oTitle = (if (dirExists) dirSnap?.getString("roleLabel") ?: dirSnap?.getString("businessTitle") else null)
                ?.takeIf { it.isNotBlank() }
                ?: (if (rootExists) rootSnap?.getString("roleLabel") ?: rootSnap?.getString("businessTitle") else null)
                    ?.takeIf { it.isNotBlank() }
                ?: intent.getStringExtra("OTHER_USER_TITLE")?.takeIf { it.isNotBlank() }
                ?: "Comprador"

            val resolvedName = com.gomezmart.app.util.CanonicalUserIdentityResolver.resolveBestPeerName(
                directoryName = dirName,
                userRootName = rootName,
                fallbackName = otherUserName,
                title = oTitle,
                defaultFallback = otherUserName.ifBlank { "Usuario" }
            )

            val oPhoto = (if (dirExists) dirSnap?.getString("photoUrl") ?: dirSnap?.getString("profilePhoto") else null)
                ?.takeIf { it.isNotBlank() }
                ?: (if (rootExists) rootSnap?.getString("photoUrl") ?: rootSnap?.getString("user_photo_url") ?: rootSnap?.getString("profilePhoto") else null)
                    ?.takeIf { it.isNotBlank() }
                ?: intent.getStringExtra("OTHER_USER_PHOTO").orEmpty()

            val oBizLogo = (if (dirExists) dirSnap?.getString("businessLogoUrl") ?: dirSnap?.getString("logoUrl") else null)
                ?.takeIf { it.isNotBlank() }
                ?: (if (rootExists) rootSnap?.getString("businessLogoUrl") ?: rootSnap?.getString("logoUrl") else null)
                    ?.takeIf { it.isNotBlank() }
                ?: intent.getStringExtra("OTHER_USER_BIZ_LOGO").orEmpty()

            val oUsername = (if (dirExists) dirSnap?.getString("username") else null)
                ?.trim()?.lowercase()?.removePrefix("@")?.takeIf { it.isNotBlank() }
                ?: (if (rootExists) rootSnap?.getString("username") else null)
                    ?.trim()?.lowercase()?.removePrefix("@").orEmpty()

            // Privacidad: el @usuario solo lo ven los amigos.
            val shownHandle = com.gomezmart.app.util.IdentityGovernanceClient.visibleHandleFor(
                rawHandle = oUsername,
                displayName = resolvedName,
                isFriend = otherIsFriendForHandle
            )

            val rootStatus = (if (rootExists) rootSnap?.getString("accountStatus") else null)?.uppercase()?.trim().orEmpty()
            val dirStatus = (if (dirExists) dirSnap?.getString("accountStatus") else null)?.uppercase()?.trim().orEmpty()
            val oStatus = when {
                rootStatus == "DELETED" || rootStatus == "MERGED" -> rootStatus
                dirStatus.isNotBlank() -> dirStatus
                rootStatus.isNotBlank() -> rootStatus
                else -> "ACTIVE"
            }
            val mergedInto = (if (rootExists) rootSnap?.getString("mergedIntoUid") else null)?.trim().orEmpty()

            if (resolvedName.isNotBlank()) {
                otherUserName = resolvedName
                binding.tvChatHeaderName.text = otherUserName
                binding.tvChatHeaderInitial.text = otherUserName[0].uppercaseChar().toString()
            }

            val planSource = when {
                rootExists -> rootSnap
                dirExists -> dirSnap
                else -> null
            }
            val identityState = planSource?.let { com.gomezmart.app.util.UserPlanVisualHelper.resolveFromDocument(it) }
            if (identityState != null) {
                otherPlanTier = identityState.planTier
                otherIsVerified = identityState.isOfficiallyVerified
            }

            if (oStatus == "DELETED" || oStatus == "MERGED") {
                otherAccountStatusCurrent = oStatus
                applyOtherHeaderPlanVisuals()
                binding.tvChatHeaderRole.text = if (oStatus == "DELETED") "Cuenta eliminada" else "Cuenta unificada"
                updateRoleColor(binding.tvChatHeaderRole.text.toString())
                binding.btnSendMessage.visibility = View.GONE
                binding.btnShareOptions.visibility = View.GONE
                binding.etChatMessage.isEnabled = false
                binding.etChatMessage.hint = if (oStatus == "DELETED") {
                    "Esta cuenta fue eliminada (solo lectura)"
                } else {
                    "Esta cuenta fue unificada (solo lectura)"
                }
            } else {
                otherAccountStatusCurrent = "ACTIVE"
                applyOtherHeaderPlanVisuals()
                val subtitle = if (shownHandle != null) "$oTitle · @$shownHandle" else oTitle
                normalHeaderSubtitle = subtitle
                normalHeaderRoleKey = oTitle
                applyHeaderTypingState()
            }

            if (oPhoto.isNotBlank()) {
                binding.ivChatHeaderPhoto.visibility = View.VISIBLE
                Glide.with(this@ChatActivity).load(oPhoto)
                    .apply(GlideHelper.getOptions(this@ChatActivity))
                    .circleCrop().into(binding.ivChatHeaderPhoto)
            }

            if (oBizLogo.isNotEmpty()) {
                binding.cardChatHeaderBizLogo.visibility = View.VISIBLE
                Glide.with(this@ChatActivity).load(oBizLogo)
                    .apply(GlideHelper.getOptions(this@ChatActivity))
                    .circleCrop().into(binding.ivChatHeaderBizLogo)
            }

            if (orderId.isNotEmpty() && isDirectChat) {
                lifecycleScope.launch(Dispatchers.IO) {
                    try {
                        com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity).chatDao()
                            .updateOtherCanonicalIdentity(
                                ownerUid = myUid,
                                otherUid = otherUserId,
                                name = otherUserName,
                                photo = oPhoto,
                                title = oTitle,
                                bizLogo = oBizLogo,
                                username = oUsername,
                                accountStatus = oStatus,
                                mergedIntoUid = mergedInto,
                                planTier = (identityState?.planTier ?: otherPlanTier).rawCode,
                                planExpiresAt = identityState?.planExpiresAt ?: 0L,
                                isVerified = identityState?.isOfficiallyVerified ?: otherIsVerified
                            )
                    } catch (_: Exception) {}
                }
            }
        }

        // Privacidad: el @usuario del otro solo se muestra si son amigos.
        otherFriendRegistration?.remove()
        otherFriendRegistration = db.collection("users").document(myUid)
            .collection("friends").document(otherUserId)
            .addSnapshotListener { snapshot, _ ->
                val isFriend = snapshot?.exists() == true
                if (isFriend != otherIsFriendForHandle) {
                    otherIsFriendForHandle = isFriend
                    applyMergedOtherIdentity()
                }
            }

        otherProfileRegistration?.remove()
        otherProfileRegistration = db.collection("user_directory").document(otherUserId)
            .addSnapshotListener { snapshot, _ ->
                otherDirectorySnapshot = snapshot
                applyMergedOtherIdentity()
            }

        otherRootProfileRegistration?.remove()
        otherRootProfileRegistration = db.collection("users").document(otherUserId)
            .addSnapshotListener { snapshot, _ ->
                otherRootSnapshot = snapshot
                applyMergedOtherIdentity()
            }
    }

    private fun updateRoleColor(title: String) {
        val color = when {
            title.contains("Dueño", ignoreCase = true) || title.contains("Gestionando", ignoreCase = true) -> Color.parseColor("#B45309")
            title.contains("Colaborador", ignoreCase = true) -> Color.parseColor("#6D28D9")
            title.contains("Comprador", ignoreCase = true) -> Color.parseColor("#047857")
            else -> Color.parseColor("#64748B")
        }
        binding.tvChatHeaderRole.setTextColor(color)
    }

    // Eliminamos la versión antigua de syncChatMetadata


    private fun setupRecyclerView() {
        adapter = ChatAdapter(auth.currentUser?.uid ?: "")
        val layoutManager = LinearLayoutManager(this)
        layoutManager.stackFromEnd = true
        binding.rvChatMessages.layoutManager = layoutManager
        binding.rvChatMessages.adapter = adapter

        // AUTO-SCROLL ROBUSTO: Al añadir nuevos mensajes, bajar al fondo automáticamente
        adapter.registerAdapterDataObserver(object : RecyclerView.AdapterDataObserver() {
            override fun onItemRangeInserted(positionStart: Int, itemCount: Int) {
                binding.rvChatMessages.post {
                    binding.rvChatMessages.scrollToPosition(adapter.itemCount - 1)
                }
            }
        })

        // Deslizar hacia la derecha para responder (estilo WhatsApp)
        attachSwipeToReplyHelper()

        // Si el usuario desplaza el chat con un mensaje seleccionado, la píldora flotante sigue el scroll suavemente
        binding.rvChatMessages.addOnScrollListener(object : RecyclerView.OnScrollListener() {
            override fun onScrolled(recyclerView: RecyclerView, dx: Int, dy: Int) {
                // Chats de pedido: al llegar arriba del todo se pide la página anterior.
                if (dy < 0 && !recyclerView.canScrollVertically(-1)) loadOlderOrderMessages()
                if (selectedMessageId != null && binding.cardFloatingReactionBar.visibility == View.VISIBLE && dy != 0) {
                    val nextY = binding.cardFloatingReactionBar.translationY - dy
                    val minY = binding.appBarChat.bottom.toFloat() + (4f * resources.displayMetrics.density)
                    val maxY = (binding.layoutChatInput.top - binding.cardFloatingReactionBar.height).toFloat()
                    if (nextY < minY || nextY > maxY) {
                        binding.cardFloatingReactionBar.visibility = View.GONE
                    } else {
                        binding.cardFloatingReactionBar.translationY = nextY
                    }
                }
            }
        })

        // Tocar espacio vacío del chat cancela la selección activa
        val emptyTapDetector = android.view.GestureDetector(
            this,
            object : android.view.GestureDetector.SimpleOnGestureListener() {
                override fun onSingleTapUp(e: android.view.MotionEvent): Boolean {
                    if (selectedMessageId != null && binding.rvChatMessages.findChildViewUnder(e.x, e.y) == null) {
                        clearMessageSelection()
                        return true
                    }
                    return false
                }
            }
        )
        binding.rvChatMessages.addOnItemTouchListener(object : RecyclerView.SimpleOnItemTouchListener() {
            override fun onInterceptTouchEvent(rv: RecyclerView, e: android.view.MotionEvent): Boolean {
                if (selectedMessageId != null) {
                    emptyTapDetector.onTouchEvent(e)
                }
                return false
            }
        })
    }

    private fun attachSwipeToReplyHelper() {
        val density = resources.displayMetrics.density
        val maxSwipePx = 72f * density
        val triggerPx = 54f * density
        val circleRadius = 18f * density
        val iconSize = (20f * density).toInt()
        val circlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#EDE9FE")
        }
        val replyDrawable = ContextCompat.getDrawable(this, R.drawable.ic_reply_24)?.mutate()?.apply {
            setTint(ContextCompat.getColor(this@ChatActivity, R.color.purple_600))
        }

        val callback = object : ItemTouchHelper.Callback() {
            private var swipeTriggered = false
            private var activeSwipeMsg: ChatMessage? = null

            override fun getMovementFlags(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder): Int {
                if (!canSendInThisChat()) return 0
                val pos = viewHolder.adapterPosition
                val msg = adapter.getMessageAt(pos) ?: return 0
                if (msg.deliveryStatus == "FAILED") return 0
                return makeMovementFlags(0, ItemTouchHelper.RIGHT)
            }

            override fun onMove(
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                target: RecyclerView.ViewHolder
            ) = false

            override fun onSwiped(viewHolder: RecyclerView.ViewHolder, direction: Int) {
                // Nunca se descarta el mensaje; se responde al soltar
            }

            override fun getSwipeThreshold(viewHolder: RecyclerView.ViewHolder): Float = 10f

            override fun getSwipeEscapeVelocity(defaultValue: Float): Float = Float.MAX_VALUE

            override fun onChildDraw(
                c: Canvas,
                recyclerView: RecyclerView,
                viewHolder: RecyclerView.ViewHolder,
                dX: Float,
                dY: Float,
                actionState: Int,
                isCurrentlyActive: Boolean
            ) {
                val clampedDx = dX.coerceIn(0f, maxSwipePx)
                viewHolder.itemView.translationX = clampedDx

                val progress = (clampedDx / triggerPx).coerceIn(0f, 1f)
                if (progress > 0.08f) {
                    val itemView = viewHolder.itemView
                    val centerX = itemView.left + (clampedDx * 0.5f).coerceAtLeast(circleRadius + 8f * density)
                    val centerY = itemView.top + itemView.height / 2f
                    val alpha = (progress * 255).toInt().coerceIn(0, 255)
                    circlePaint.alpha = alpha
                    val scale = 0.72f + 0.28f * progress
                    c.drawCircle(centerX, centerY, circleRadius * scale, circlePaint)
                    replyDrawable?.let { icon ->
                        icon.alpha = alpha
                        val half = ((iconSize * scale) / 2f).toInt()
                        icon.setBounds(
                            (centerX - half).toInt(),
                            (centerY - half).toInt(),
                            (centerX + half).toInt(),
                            (centerY + half).toInt()
                        )
                        icon.draw(c)
                    }
                }

                if (isCurrentlyActive) {
                    if (clampedDx >= triggerPx && !swipeTriggered) {
                        swipeTriggered = true
                        activeSwipeMsg = adapter.getMessageAt(viewHolder.adapterPosition)
                        viewHolder.itemView.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    } else if (clampedDx < triggerPx * 0.5f && swipeTriggered) {
                        swipeTriggered = false
                        activeSwipeMsg = null
                    }
                } else if (swipeTriggered) {
                    val targetMsg = activeSwipeMsg
                    swipeTriggered = false
                    activeSwipeMsg = null
                    if (targetMsg != null) {
                        binding.rvChatMessages.post { startReplyTo(targetMsg) }
                    }
                }
            }

            override fun clearView(recyclerView: RecyclerView, viewHolder: RecyclerView.ViewHolder) {
                super.clearView(recyclerView, viewHolder)
                viewHolder.itemView.translationX = 0f
                swipeTriggered = false
                activeSwipeMsg = null
            }
        }
        ItemTouchHelper(callback).attachToRecyclerView(binding.rvChatMessages)
    }

    private fun setupListeners() {
        binding.btnSendMessage.setOnClickListener {
            sendMessage()
        }
        binding.btnCancelComposeContext.setOnClickListener {
            clearComposeContext()
        }
        binding.btnShareOptions.setOnClickListener {
            showShareOptions()
        }
        binding.etChatMessage.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                onMessageInputChanged(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })
        binding.btnAcceptMessageRequest.setOnClickListener {
            acceptMessageRequest()
        }
        binding.btnRejectMessageRequest.setOnClickListener {
            rejectMessageRequest()
        }
        binding.btnBlockMessageRequest.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("Bloquear a $otherUserName 🚫")
                .setMessage("No volverás a recibir mensajes ni solicitudes de este usuario.")
                .setPositiveButton("Bloquear") { _, _ ->
                    lifecycleScope.launch {
                        ChatRelayManager.rejectMessageRequest(this@ChatActivity, orderId)
                    }
                    executeBlockUserProcess()
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }
        updateMessageRequestUi()
    }

    private fun checkUserRoleForSharing() {
        if (isSystemChat || otherUserId == "AI_ASSISTANT" || otherUserId == "SYSTEM_NOTIFICATIONS") {
            binding.btnShareOptions.visibility = View.GONE
        } else {
            binding.btnShareOptions.visibility = View.VISIBLE
        }
    }

    private fun showShareOptions() {
        if (requireLoginForGuest("compartir imágenes o productos en el chat")) return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val businessType = prefs.getString("business_type", "") ?: ""
        val isCollab = prefs.getBoolean("is_collaborator_mode", false)
        val canShareCatalog = businessType.isNotEmpty() || isCollab

        val dialog = BottomSheetDialog(this)
        val view = layoutInflater.inflate(R.layout.dialog_chat_share_options, null)
        dialog.setContentView(view)

        val btnCamera = view.findViewById<View>(R.id.btnOptionCamera)
        val btnGallery = view.findViewById<View>(R.id.btnOptionGallery)
        val btnCatalog = view.findViewById<View>(R.id.btnOptionCatalog)

        btnCatalog.visibility = if (canShareCatalog) View.VISIBLE else View.GONE

        btnCamera.setOnClickListener {
            dialog.dismiss()
            checkCameraPermissionAndTake()
        }

        btnGallery.setOnClickListener {
            dialog.dismiss()
            galleryLauncher.launch("image/*")
        }

        btnCatalog.setOnClickListener {
            dialog.dismiss()
            if (isCollab) {
                showCollaborationPicker()
            } else {
                showProductPicker()
            }
        }

        dialog.show()
    }

    private fun showCollaborationPicker() {
        val uid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            val list = com.gomezmart.app.team.TeamRepository.loadMyMemberships(db, uid)
            if (list.isEmpty()) {
                Toast.makeText(this@ChatActivity, "No tienes colaboraciones activas", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val items = list.map { "${it.businessName} (${it.roleLabel})" }.toTypedArray()
            AlertDialog.Builder(this@ChatActivity)
                .setTitle("¿De qué negocio compartir?")
                .setItems(items) { _, which -> showProductPicker(list[which].ownerUid) }
                .show()
        }
    }

    private fun showProductPicker(forcedOwnerId: String? = null) {
        val myUid = auth.currentUser?.uid ?: return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val ownerId = forcedOwnerId ?: (if (prefs.getBoolean("is_collaborator_mode", false)) prefs.getString("collaborator_owner_id", myUid) else myUid)
        
        lifecycleScope.launch {
            try {
                val products = loadPickerProducts(ownerId ?: myUid, myUid)
                
                if (products.isEmpty()) {
                    Toast.makeText(this@ChatActivity, "No hay productos disponibles", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val productNames = products.map { p -> "${p.nombre} (${p.stock} disp.)" }.toTypedArray()
                val selectedItems = mutableListOf<Int>()

                AlertDialog.Builder(this@ChatActivity)
                    .setTitle("Selecciona productos para enviar")
                    .setMultiChoiceItems(productNames, null) { _, which, isChecked ->
                        if (isChecked) selectedItems.add(which) else selectedItems.remove(which)
                    }
                    .setPositiveButton("Enviar") { _, _ ->
                        selectedItems.forEach { idx ->
                            val p = products[idx]
                            sendProductCard(p)
                        }
                    }
                    .setNegativeButton("Cancelar", null)
                    .show()
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity, "Error al cargar stock", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /**
     * Productos para el selector del chat. El inventario propio sale de Room (0 lecturas, inmediato).
     * Firestore solo para el inventario de otro dueño (colaboración) o si Room está vacío, y siempre
     * caché local primero y como mucho PICKER_REMOTE_LIMIT documentos del servidor.
     */
    private suspend fun loadPickerProducts(ownerId: String, myUid: String): List<ProductEntity> {
        if (ownerId == myUid) {
            val local = withContext(Dispatchers.IO) {
                runCatching { com.gomezmart.app.data.AppDatabase.getDatabase(this@ChatActivity).productDao().allProducts }
                    .getOrDefault(emptyList())
            }
            if (local.isNotEmpty()) return local
        }
        val ref = db.collection("users").document(ownerId).collection("inventory").limit(PICKER_REMOTE_LIMIT)
        fun parse(snap: com.google.firebase.firestore.QuerySnapshot) = snap.documents.mapNotNull { doc ->
            if (doc.getBoolean("isDeleted") == true) return@mapNotNull null
            doc.toObject(ProductEntity::class.java)?.also { it.id = doc.id }
        }
        val cached = runCatching { parse(ref.get(Source.CACHE).await()) }.getOrDefault(emptyList())
        if (cached.isNotEmpty()) return cached
        if (!com.gomezmart.app.network.NetworkConnectivityMonitor.isCurrentlyOnlineValidated(this@ChatActivity)) return emptyList()
        return parse(ref.get(Source.SERVER).await())
    }

    private var photoFile: File? = null
    private fun checkCameraPermissionAndTake() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 301)
        } else {
            launchCamera()
        }
    }

    private fun launchCamera() {
        // Antes: sin carpeta externa (memoria llena o desmontada) o sin app de cámara, la app se cerraba.
        try {
            val dir = getExternalFilesDir(android.os.Environment.DIRECTORY_PICTURES)
                ?: throw IllegalStateException("Carpeta de fotos no disponible")
            dir.mkdirs()
            val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
            photoFile = File(dir, "chat_photo_${System.currentTimeMillis()}.jpg")
            val uri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile!!)
            intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
            intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
            startActivityForResult(intent, 301)
        } catch (e: Exception) {
            com.gomezmart.app.util.ErrorReporter.report("ChatCamera", e, "No se pudo abrir la cámara del chat")
            Toast.makeText(this, "No se pudo abrir la cámara de este teléfono.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onRequestPermissionsResult(requestCode: Int, permissions: Array<out String>, grantResults: IntArray) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults)
        if (requestCode != 301) return
        // Antes, al conceder el permiso no pasaba nada y había que volver a tocar el botón.
        if (com.gomezmart.app.util.CameraPermissionRules.isGranted(grantResults)) {
            launchCamera()
        } else {
            Toast.makeText(this, "Sin permiso de cámara no se pueden tomar fotos. Actívalo en Ajustes.", Toast.LENGTH_LONG).show()
        }
    }

    override fun onActivityResult(requestCode: Int, resultCode: Int, data: Intent?) {
        super.onActivityResult(requestCode, resultCode, data)
        if (requestCode == 301 && resultCode == RESULT_OK) {
            photoFile?.let { uploadChatImage(it) }
        }
    }

    private fun compressImageFile(inputFile: File): File {
        return try {
            val options = BitmapFactory.Options().apply {
                inJustDecodeBounds = true
            }
            BitmapFactory.decodeFile(inputFile.absolutePath, options)
            
            var scale = 1
            val maxDimension = 1280
            while (options.outWidth / scale / 2 >= maxDimension && options.outHeight / scale / 2 >= maxDimension) {
                scale *= 2
            }
            
            val scaleOptions = BitmapFactory.Options().apply {
                inSampleSize = scale
            }
            val bitmap = BitmapFactory.decodeFile(inputFile.absolutePath, scaleOptions) ?: return inputFile
            
            val compressedFile = File(cacheDir, "chat_compressed_${System.currentTimeMillis()}.jpg")
            FileOutputStream(compressedFile).use { out ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 80, out)
            }
            bitmap.recycle()
            compressedFile
        } catch (e: Exception) {
            Log.e("ChatActivity", "Error al comprimir imagen: ${e.message}")
            inputFile
        }
    }

    private fun uploadChatImage(file: File) {
        if (requireLoginForGuest("enviar imágenes")) return
        val myUid = auth.currentUser?.uid ?: return
        val messageId = UUID.randomUUID().toString()
        val replyTarget = replyingToMessage
        if (replyTarget != null) {
            clearComposeContext()
        }
        val replySenderName = replyTarget?.let { resolveSenderDisplayName(it) }.orEmpty()
        val replySnippet = replyTarget?.let {
            ChatMessageReactionsHelper.buildMessageSnippet(it.type, it.message)
        }.orEmpty()
        
        lifecycleScope.launch {
            val compressedFile = withContext(Dispatchers.IO) { compressImageFile(file) }
            initialUnreadCount = 0
            unreadSeparatorBoundaryTs = -1L

            if (isDirectChat && !isSystemChat) {
                val res = withContext(Dispatchers.IO) {
                    ChatRelayManager.sendDirectMessage(
                        context = this@ChatActivity,
                        chatId = orderId,
                        otherUid = otherUserId,
                        otherName = otherUserName,
                        otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: "",
                        otherTitle = normalHeaderRoleKey.ifBlank { binding.tvChatHeaderRole.text.toString() },
                        otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                        messageText = "📷 Imagen",
                        messageType = "IMAGE",
                        imageFile = compressedFile,
                        isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING"),
                        customPushBody = "Te ha enviado una foto 📸",
                        replyToMessageId = replyTarget?.id.orEmpty(),
                        replyToSenderId = replyTarget?.senderId.orEmpty(),
                        replyToSenderName = replySenderName,
                        replyToMessageText = replySnippet,
                        replyToMessageType = replyTarget?.type.orEmpty()
                    )
                }
                if (res.isFailure) {
                    Toast.makeText(
                        this@ChatActivity,
                        "No se pudo enviar la imagen. Toca la imagen para reintentar.",
                        Toast.LENGTH_LONG
                    ).show()
                }
                return@launch
            }

            // Chats comerciales vinculados a pedidos (`orders/{orderId}/messages`)
            val localMessage = ChatMessage(
                id = messageId,
                senderId = myUid,
                message = "📷 Imagen",
                timestamp = Date(),
                type = "IMAGE",
                localPath = compressedFile.absolutePath,
                isUploading = true,
                replyToMessageId = replyTarget?.id.orEmpty(),
                replyToSenderId = replyTarget?.senderId.orEmpty(),
                replyToSenderName = replySenderName,
                replyToMessageText = replySnippet,
                replyToMessageType = replyTarget?.type.orEmpty()
            )

            adapter.addTempMessage(localMessage)
            binding.rvChatMessages.scrollToPosition(adapter.itemCount - 1)
            refreshMessagesWithCurrentFilter()

            try {
                // Ruta con el uid de quien sube primero: las políticas de Storage solo dejan
                // escribir en carpetas cuyo segundo segmento es el uid del token (ver supabase/storage-policies.sql).
                val path = "chat_images/$myUid/$orderId/${UUID.randomUUID()}.jpg"
                val url = withContext(Dispatchers.IO) {
                    SupabaseManager.uploadImage(com.gomezmart.app.network.SupabaseManager.USER_IMAGES_BUCKET, path, compressedFile)
                }

                if (url != null) {
                    val finalMessage = localMessage.copy(
                        imageUrl = url,
                        timestamp = FieldValue.serverTimestamp(),
                        isUploading = false,
                        localPath = null
                    )
                    db.collection("orders").document(orderId).collection("messages").document(messageId)
                        .set(finalMessage)
                        .addOnSuccessListener {
                            adapter.markAsUploaded(messageId, url)
                        }
                } else {
                    adapter.removeTempMessage(messageId)
                    Toast.makeText(this@ChatActivity, "Error al subir imagen. Inténtalo nuevamente.", Toast.LENGTH_SHORT).show()
                }
            } catch (e: Exception) {
                adapter.removeTempMessage(messageId)
                Toast.makeText(this@ChatActivity, "Error al subir imagen: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun sendProductCard(p: ProductEntity) {
        if (requireLoginForGuest("compartir productos")) return
        if (orderId.isEmpty()) return
        val user = auth.currentUser ?: return
        initialUnreadCount = 0
        unreadSeparatorBoundaryTs = -1L

        if (isDirectChat && !isSystemChat) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = ChatRelayManager.sendDirectMessage(
                    context = this@ChatActivity,
                    chatId = orderId,
                    otherUid = otherUserId,
                    otherName = otherUserName,
                    otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: "",
                    otherTitle = normalHeaderRoleKey.ifBlank { binding.tvChatHeaderRole.text.toString() },
                    otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                    messageText = p.nombre ?: "",
                    messageType = "PRODUCT_CARD",
                    productId = p.id,
                    productPhoto = p.photoUrl ?: "",
                    productPrice = p.precioVenta,
                    productCategory = p.categoria ?: "",
                    isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING"),
                    customPushBody = "Te ha compartido un producto: ${p.nombre}"
                )
                if (res.isFailure) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@ChatActivity,
                            "No se pudo enviar el producto. Toca el botón para reintentar.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            return
        }

        val messageId = UUID.randomUUID().toString()
        val message = ChatMessage(
            id = messageId,
            senderId = user.uid,
            message = p.nombre ?: "",
            timestamp = FieldValue.serverTimestamp(),
            type = "PRODUCT_CARD",
            productId = p.id,
            productPhoto = p.photoUrl ?: "",
            productPrice = p.precioVenta,
            productCategory = p.categoria ?: ""
        )

        refreshMessagesWithCurrentFilter()

        db.collection("orders").document(orderId).collection("messages").document(messageId)
            .set(message)
    }

    private fun startChatListener() {
        if (orderId.isEmpty()) return

        if (isSystemChat) {
            startSystemChatListener()
            return
        }
        
        val myUid = auth.currentUser?.uid ?: return

        if (isDirectChat) {
            val chatDao = com.gomezmart.app.data.ChatDatabase.getInstance(this).chatDao()

            // Escuchar buzón temporal mientras el chat esté abierto
            inboxRelayRegistration?.remove()
            inboxRelayRegistration = ChatRelayManager.startInboxRelayListener(this)

            // Escuchar estado de entregas/lecturas y solicitudes (✓ / ✓✓ / ACCEPTED)
            chatMetadataRegistration?.remove()
            chatMetadataRegistration = ChatRelayManager.observeChatStatus(
                context = this,
                chatId = orderId,
                otherUid = otherUserId
            ) { reqStatus, reqBy ->
                runOnUiThread {
                    if (!isFinishing && !isDestroyed) {
                        chatRequestStatus = reqStatus
                        if (reqStatus == "ACCEPTED") isMessageRequestIntent = false
                        if (reqBy.isNotEmpty()) chatRequestedBy = reqBy
                        updateMessageRequestUi()
                    }
                }
            }

            // Observar metadatos del chat en Room
            localChatMetaJob?.cancel()
            localChatMetaJob = lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    chatDao.observeChat(myUid, orderId).collectLatest { localChat ->
                        if (localChat != null) {
                            chatDocExists = true
                            chatRequestStatus = localChat.requestStatus
                            if (localChat.requestStatus == "ACCEPTED") {
                                isMessageRequestIntent = false
                            }
                            chatRequestedBy = localChat.requestedBy
                            lastClearedAt = localChat.clearedUntil
                            updateMessageRequestUi()
                        } else {
                            chatDocExists = false
                            updateMessageRequestUi()
                        }
                    }
                }
            }

            // Observar mensajes en Room
            localMessagesJob?.cancel()
            localMessagesJob = lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    chatDao.observeMessages(myUid, orderId).collectLatest { localMsgs ->
                        lastMessagesSnapshot = localMsgs.map { it.toChatMessage() }
                        refreshMessagesWithCurrentFilter()
                    }
                }
            }

            // Observar indicador en tiempo real de "escribiendo..." estilo WhatsApp
            remoteTypingObserveJob?.cancel()
            remoteTypingObserveJob = lifecycleScope.launch {
                repeatOnLifecycle(Lifecycle.State.STARTED) {
                    ChatRelayManager.typingChatIds.collectLatest { typingIds ->
                        val nowTyping = orderId in typingIds && canInteractWithMessages()
                        if (nowTyping != isOtherUserTyping) {
                            isOtherUserTyping = nowTyping
                            applyHeaderTypingState()
                            if (::adapter.isInitialized) {
                                val lm = binding.rvChatMessages.layoutManager as? LinearLayoutManager
                                val nearBottom = lm == null ||
                                    adapter.itemCount == 0 ||
                                    lm.findLastVisibleItemPosition() >= adapter.itemCount - 2
                                adapter.setOtherTyping(nowTyping)
                                if (nowTyping && nearBottom && adapter.itemCount > 0) {
                                    binding.rvChatMessages.smoothScrollToPosition(adapter.itemCount - 1)
                                }
                            }
                        }
                    }
                }
            }
            return
        }

        // Chats de pedidos (`orders/{orderId}/messages`) se mantienen en Firestore
        chatMetadataRegistration?.remove()
        chatMetadataRegistration = db.collection("orders").document(orderId).addSnapshotListener { chatDoc, _ ->
            if (chatDoc != null && chatDoc.exists()) {
                chatDocExists = true
                val clearedMap = chatDoc.get("clearedUntil") as? Map<String, Long>
                val newClearedAt = clearedMap?.get(myUid) ?: 0L
                if (newClearedAt != lastClearedAt) {
                    lastClearedAt = newClearedAt
                    refreshMessagesWithCurrentFilter()
                }
            } else {
                chatDocExists = false
            }
        }

        // Solo los últimos ORDER_LIVE_WINDOW mensajes en vivo; lo anterior se pide por páginas al subir.
        orderMessagesById.clear()
        orderOlderCursor = null
        hasOlderOrderMessages = true
        chatRegistration?.remove()
        chatRegistration = db.collection("orders").document(orderId).collection("messages")
            .orderBy("timestamp", Query.Direction.DESCENDING)
            .limit(ORDER_LIVE_WINDOW)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener
                // La ventana solo avanza: el último documento de la primera respuesta es el cursor de páginas.
                if (orderOlderCursor == null) {
                    orderOlderCursor = snapshot.documents.lastOrNull()
                    if (snapshot.size() < ORDER_LIVE_WINDOW) hasOlderOrderMessages = false
                }
                // Se acumula por id: un mensaje que sale de la ventana por llegar otros nuevos no desaparece.
                snapshot.documents.forEach { doc -> parseOrderMessage(doc)?.let { orderMessagesById[doc.id] = it } }
                publishOrderMessages()
            }
    }

    private val orderMessagesById = LinkedHashMap<String, ChatMessage>()
    private var orderOlderCursor: DocumentSnapshot? = null
    private var hasOlderOrderMessages = true
    private var isLoadingOlderOrderMessages = false
    private var keepScrollAnchorId: String? = null

    private fun parseOrderMessage(doc: DocumentSnapshot): ChatMessage? = try {
        val msg = doc.toObject(ChatMessage::class.java)?.copy(id = doc.id)
        if (msg != null && msg.timestamp == null) msg.copy(timestamp = System.currentTimeMillis()) else msg
    } catch (ex: Exception) {
        null
    }

    private fun publishOrderMessages() {
        lastMessagesSnapshot = orderMessagesById.values.sortedBy { msg ->
            when (val t = msg.timestamp) {
                is Timestamp -> t.toDate().time
                is Long -> t
                is Number -> t.toLong()
                else -> System.currentTimeMillis()
            }
        }
        refreshMessagesWithCurrentFilter()
    }

    /** Página anterior de un chat de pedido (al llegar arriba del todo). */
    private fun loadOlderOrderMessages() {
        if (isDirectChat || isSystemChat || orderId.isEmpty()) return
        val cursor = orderOlderCursor ?: return
        if (!hasOlderOrderMessages || isLoadingOlderOrderMessages) return
        isLoadingOlderOrderMessages = true
        val anchorId = lastMessagesSnapshot.firstOrNull()?.id
        lifecycleScope.launch {
            try {
                val page = db.collection("orders").document(orderId).collection("messages")
                    .orderBy("timestamp", Query.Direction.DESCENDING)
                    .startAfter(cursor)
                    .limit(ORDER_PAGE_SIZE)
                    .get().await()
                if (page.size() < ORDER_PAGE_SIZE) hasOlderOrderMessages = false
                page.documents.lastOrNull()?.let { orderOlderCursor = it }
                page.documents.forEach { doc ->
                    if (!orderMessagesById.containsKey(doc.id)) parseOrderMessage(doc)?.let { orderMessagesById[doc.id] = it }
                }
                if (page.size() > 0 && !isFinishing && !isDestroyed) {
                    keepScrollAnchorId = anchorId
                    publishOrderMessages()
                }
            } catch (_: Exception) {
                // Sin red: se reintenta al volver a subir.
            } finally {
                isLoadingOlderOrderMessages = false
            }
        }
    }

    private var lastMessagesSnapshot: List<ChatMessage> = emptyList()

    private fun refreshMessagesWithCurrentFilter() {
        val visibleMessages = lastMessagesSnapshot.filter { msg ->
            val msgTs = when (val t = msg.timestamp) {
                is Timestamp -> t.toDate().time
                is Long -> t
                is Number -> t.toLong()
                else -> System.currentTimeMillis()
            }
            // Filtro estricto: solo mensajes posteriores al borrado
            lastClearedAt == 0L || msgTs > lastClearedAt
        }

        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && isDirectChat) {
            resetUnreadCount()
        }

        // Blindaje para conversaciones históricas de versiones anteriores:
        // Si ya existe intercambio bidireccional real, jamás degradar el chat a solicitud pendiente.
        val myUidSafe = auth.currentUser?.uid ?: ""
        if (isDirectChat && !isSystemChat &&
            (isMessageRequestIntent || chatRequestStatus == "PENDING") &&
            com.gomezmart.app.util.UserRelationshipResolver.shouldForceAcceptedConversation(
                myUid = myUidSafe,
                localRequestStatus = chatRequestStatus,
                messageSenderIds = lastMessagesSnapshot.map { it.senderId }
            )
        ) {
            isMessageRequestIntent = false
            chatRequestStatus = "ACCEPTED"
            if (myUidSafe.isNotBlank() && orderId.isNotBlank()) {
                lifecycleScope.launch(Dispatchers.IO) {
                    runCatching {
                        com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity)
                            .chatDao().updateRequestStatus(myUidSafe, orderId, "ACCEPTED")
                    }
                }
            }
        }

        adapter.submitList(visibleMessages)
        updateMessageRequestUi()

        // Tras cargar una página anterior se mantiene a la vista el mensaje que estaba arriba.
        val anchorId = keepScrollAnchorId
        if (anchorId != null) {
            keepScrollAnchorId = null
            val anchorPos = adapter.displayIndexOf(anchorId)
            if (anchorPos >= 0) {
                (binding.rvChatMessages.layoutManager as? LinearLayoutManager)?.scrollToPositionWithOffset(anchorPos, 0)
                return
            }
        }

        // AUTO-SCROLL INTELIGENTE Y RÁPIDO
        if (visibleMessages.isNotEmpty()) {
            binding.rvChatMessages.post {
                if (::adapter.isInitialized && adapter.itemCount > 0) {
                    binding.rvChatMessages.scrollToPosition(adapter.itemCount - 1)
                }
            }
        }
    }

    private fun updateMessageRequestUi() {
        if (isSystemChat || otherUserId == "AI_ASSISTANT" || otherUserId == "SYSTEM_NOTIFICATIONS") return
        if (!isDirectChat) {
            binding.cardMessageRequestBanner.visibility = View.GONE
            return
        }

        val myUid = auth.currentUser?.uid ?: ""
        when (chatRequestStatus) {
            "REJECTED" -> {
                binding.cardMessageRequestBanner.visibility = View.VISIBLE
                binding.layoutMessageRequestActions.visibility = View.GONE
                binding.tvMessageRequestTitle.text = "🚫 Solicitud rechazada"
                binding.tvMessageRequestSubtitle.text = "Esta conversación está cerrada."
                binding.etChatMessage.isEnabled = false
                binding.etChatMessage.hint = "No puedes enviar mensajes aquí"
                binding.btnSendMessage.isEnabled = false
                binding.btnShareOptions.visibility = View.GONE
            }
            "PENDING" -> {
                val isRecipient = if (chatRequestedBy.isNotEmpty()) {
                    chatRequestedBy != myUid
                } else {
                    lastMessagesSnapshot.any { it.senderId.isNotEmpty() && it.senderId != myUid }
                }
                binding.cardMessageRequestBanner.visibility = View.VISIBLE
                if (isRecipient) {
                    binding.layoutMessageRequestActions.visibility = View.VISIBLE
                    binding.tvMessageRequestTitle.text = "📩 Solicitud de mensaje de $otherUserName"
                    binding.tvMessageRequestSubtitle.text = "Si aceptas, podrá escribirte y el chat pasará a tu bandeja principal."
                    binding.etChatMessage.isEnabled = false
                    binding.etChatMessage.hint = "Acepta la solicitud arriba para responder"
                    binding.btnSendMessage.isEnabled = false
                    binding.btnShareOptions.visibility = View.GONE
                } else {
                    binding.layoutMessageRequestActions.visibility = View.GONE
                    val alreadySent = lastMessagesSnapshot.any { it.senderId == myUid }
                    if (alreadySent) {
                        binding.tvMessageRequestTitle.text = "⏳ Solicitud de mensaje enviada"
                        binding.tvMessageRequestSubtitle.text = "Podrás seguir escribiendo cuando $otherUserName acepte tu solicitud."
                        binding.etChatMessage.isEnabled = false
                        binding.etChatMessage.hint = "Esperando aceptación de solicitud..."
                        binding.btnSendMessage.isEnabled = false
                        binding.btnShareOptions.visibility = View.GONE
                    } else {
                        binding.tvMessageRequestTitle.text = "💬 Enviar solicitud de mensaje"
                        binding.tvMessageRequestSubtitle.text = "Puedes enviar 1 mensaje inicial. $otherUserName decidirá si acepta chatear contigo."
                        binding.etChatMessage.isEnabled = true
                        binding.etChatMessage.hint = "Escribe tu mensaje de presentación..."
                        binding.btnSendMessage.isEnabled = true
                        binding.btnShareOptions.visibility = View.GONE
                    }
                }
            }
            else -> {
                binding.cardMessageRequestBanner.visibility = View.GONE
                binding.layoutMessageRequestActions.visibility = View.GONE
                binding.etChatMessage.isEnabled = true
                binding.etChatMessage.hint = "Escribe un mensaje..."
                binding.btnSendMessage.isEnabled = true
                checkUserRoleForSharing()
            }
        }
    }

    private fun acceptMessageRequest() {
        if (orderId.isEmpty()) return
        lifecycleScope.launch {
            ChatRelayManager.acceptMessageRequest(this@ChatActivity, orderId)
            chatRequestStatus = "ACCEPTED"
            updateMessageRequestUi()
            Toast.makeText(this@ChatActivity, "Solicitud aceptada ✅", Toast.LENGTH_SHORT).show()
        }
    }

    private fun rejectMessageRequest() {
        if (orderId.isEmpty()) return
        lifecycleScope.launch {
            ChatRelayManager.rejectMessageRequest(this@ChatActivity, orderId)
            Toast.makeText(this@ChatActivity, "Solicitud rechazada", Toast.LENGTH_SHORT).show()
            finish()
        }
    }

    private fun startSystemChatListener() {
        val myUid = auth.currentUser?.uid ?: ""

        systemChatRegistrations.forEach { it.remove() }
        systemChatRegistrations.clear()

        // Comunicados: lectura única acotada (últimos 20 por fuente) con caché compartida con la lista de
        // chats. Antes eran 3 listeners en vivo sobre colecciones completas que crecen sin fin.
        val privateUid = if (auth.currentUser?.isAnonymous == true) "" else myUid
        com.gomezmart.app.util.SystemAnnouncementsRepository.peek(privateUid)?.let { applySystemAnnouncements(it) }
        lifecycleScope.launch {
            val snap = runCatching {
                com.gomezmart.app.util.SystemAnnouncementsRepository.load(
                    db, privateUid, com.gomezmart.app.util.SystemAnnouncementsRepository.CHAT_MAX_AGE_MS
                )
            }.getOrNull() ?: return@launch
            if (!isFinishing && !isDestroyed) applySystemAnnouncements(snap)
        }
    }

    private fun systemMessageOf(doc: DocumentSnapshot): ChatMessage {
        val title = doc.getString("title") ?: ""
        val content = doc.getString("content") ?: ""
        val fullText = if (title.isNotBlank()) "📢 $title\n\n$content" else content
        return ChatMessage(
            id = doc.id,
            senderId = "SYSTEM_NOTIFICATIONS",
            message = fullText,
            timestamp = doc.get("timestamp")
        )
    }

    private fun applySystemAnnouncements(snap: com.gomezmart.app.util.SystemAnnouncementsRepository.Snapshot) {
        globalSystemMsgs = snap.global.map { systemMessageOf(it) }
        privateSystemMsgs = snap.private.filter { it.getString("type") != "CHAT" }.map { systemMessageOf(it) }
        directSystemMsgs = snap.direct.mapNotNull { doc ->
            runCatching { doc.toObject(ChatMessage::class.java) }.getOrNull()?.copy(id = doc.id, senderId = "SYSTEM_NOTIFICATIONS")
        }
        refreshSystemChatUI()
    }

    private fun refreshSystemChatUI() {
        val allSystemMsgs = (globalSystemMsgs + privateSystemMsgs + directSystemMsgs)
            .distinctBy { it.id }
            .sortedBy { msg ->
                when (val t = msg.timestamp) {
                    is Timestamp -> t.toDate().time
                    is Long -> t
                    else -> 0L
                }
            }

        val maxTs = allSystemMsgs.maxOfOrNull { msg ->
            when (val t = msg.timestamp) {
                is Timestamp -> t.toDate().time
                is Number -> t.toLong()
                else -> 0L
            }
        } ?: 0L
        if (!isFinishing && !isDestroyed) {
            SyncManager.markSystemChatAsRead(this, maxTs)
            NotificationHelper.clearSystemAnnouncementNotifications(this)
        }

        adapter.submitList(allSystemMsgs)
        if (allSystemMsgs.isNotEmpty()) {
            binding.rvChatMessages.post {
                binding.rvChatMessages.scrollToPosition(adapter.itemCount - 1)
            }
        }
    }

    private var initialUnreadCount: Int = 0
    private var unreadSeparatorBoundaryTs: Long = -1L

    private fun promptRetryFailedMessage(msg: ChatMessage) {
        if (!isDirectChat || orderId.isEmpty()) return
        AlertDialog.Builder(this)
            .setTitle("Mensaje no enviado")
            .setMessage("Este mensaje falló al enviarse y solo está guardado en tu dispositivo. ¿Deseas reintentar el envío ahora?")
            .setPositiveButton("Reintentar") { _, _ ->
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = ChatRelayManager.retryFailedMessage(this@ChatActivity, orderId, msg.id)
                    withContext(Dispatchers.Main) {
                        if (res.isSuccess) {
                            Toast.makeText(this@ChatActivity, "Mensaje enviado ✓", Toast.LENGTH_SHORT).show()
                        } else {
                            Toast.makeText(
                                this@ChatActivity,
                                res.exceptionOrNull()?.message ?: "No se pudo reenviar. Verifica tu conexión.",
                                Toast.LENGTH_LONG
                            ).show()
                        }
                    }
                }
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun sendMessage() {
        if (isSystemChat) return
        if (requireLoginForGuest("enviar mensajes a usuarios")) return
        val text = binding.etChatMessage.text.toString().trim()
        if (text.isEmpty() || orderId.isEmpty()) return

        val user = auth.currentUser ?: return

        // Modo edición de mensaje existente
        val targetToEdit = editingMessage
        if (targetToEdit != null) {
            if (text == targetToEdit.message.trim()) {
                clearComposeContext()
                return
            }
            clearComposeContext()
            if (isDirectChat) {
                lifecycleScope.launch(Dispatchers.IO) {
                    val res = ChatRelayManager.sendMessageEdit(
                        context = this@ChatActivity,
                        chatId = orderId,
                        otherUid = otherUserId,
                        targetMessageId = targetToEdit.id,
                        newText = text
                    )
                    withContext(Dispatchers.Main) {
                        if (res.isFailure) {
                            Toast.makeText(
                                this@ChatActivity,
                                "Editado localmente. Se sincronizará al volver la conexión.",
                                Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } else {
                val now = System.currentTimeMillis()
                db.collection("orders").document(orderId).collection("messages")
                    .document(targetToEdit.id)
                    .update(
                        mapOf(
                            "message" to text,
                            "isEdited" to true,
                            "editedAt" to now
                        )
                    )
                    .addOnFailureListener {
                        Toast.makeText(this, "No se pudo editar el mensaje", Toast.LENGTH_SHORT).show()
                    }
            }
            return
        }

        if (isDirectChat) {
            if (chatRequestStatus == "REJECTED") {
                Toast.makeText(this, "Esta solicitud fue rechazada", Toast.LENGTH_SHORT).show()
                return
            }
            if (chatRequestStatus == "PENDING") {
                if (chatDocExists && chatRequestedBy.isNotEmpty() && chatRequestedBy != user.uid) {
                    Toast.makeText(this, "Acepta la solicitud arriba para responder", Toast.LENGTH_SHORT).show()
                    return
                }
                if (lastMessagesSnapshot.any { it.senderId == user.uid }) {
                    Toast.makeText(this, "Espera a que acepte tu solicitud de mensaje", Toast.LENGTH_SHORT).show()
                    return
                }
            }
        }

        val replyTarget = replyingToMessage
        if (replyTarget != null) {
            clearComposeContext()
        }
        val replySenderName = replyTarget?.let { resolveSenderDisplayName(it) }.orEmpty()
        val replySnippet = replyTarget?.let {
            ChatMessageReactionsHelper.buildMessageSnippet(it.type, it.message)
        }.orEmpty()

        stopMyTypingImmediately()
        binding.etChatMessage.setText("")
        initialUnreadCount = 0
        unreadSeparatorBoundaryTs = -1L

        if (isDirectChat) {
            lifecycleScope.launch(Dispatchers.IO) {
                val res = ChatRelayManager.sendDirectMessage(
                    context = this@ChatActivity,
                    chatId = orderId,
                    otherUid = otherUserId,
                    otherName = otherUserName,
                    otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: "",
                    otherTitle = normalHeaderRoleKey.ifBlank { binding.tvChatHeaderRole.text.toString() },
                    otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                    messageText = text,
                    messageType = "TEXT",
                    isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING"),
                    replyToMessageId = replyTarget?.id.orEmpty(),
                    replyToSenderId = replyTarget?.senderId.orEmpty(),
                    replyToSenderName = replySenderName,
                    replyToMessageText = replySnippet,
                    replyToMessageType = replyTarget?.type.orEmpty()
                )
                if (res.isFailure) {
                    withContext(Dispatchers.Main) {
                        Toast.makeText(
                            this@ChatActivity,
                            "No se pudo enviar el mensaje. Toca el ! rojo para reintentar.",
                            Toast.LENGTH_LONG
                        ).show()
                    }
                }
            }
            return
        }

        val messageId = UUID.randomUUID().toString()
        val message = ChatMessage(
            id = messageId,
            senderId = user.uid,
            message = text,
            timestamp = FieldValue.serverTimestamp(),
            replyToMessageId = replyTarget?.id.orEmpty(),
            replyToSenderId = replyTarget?.senderId.orEmpty(),
            replyToSenderName = replySenderName,
            replyToMessageText = replySnippet,
            replyToMessageType = replyTarget?.type.orEmpty()
        )
        refreshMessagesWithCurrentFilter()

        db.collection("orders").document(orderId).collection("messages").document(messageId)
            .set(message)
            .addOnFailureListener { e ->
                Log.e("ChatActivity", "Error al enviar mensaje: ${e.message}")
            }

        db.collection("orders").document(orderId)
            .update("lastMessage", text, "lastMessageTime", FieldValue.serverTimestamp())
    }

    private fun sendNotificationToOtherUser(lastMessage: String) {
        val myUid = auth.currentUser?.uid ?: return
        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val myName = prefs.getString("user_full_name", auth.currentUser?.displayName ?: "Usuario") ?: "Usuario"
        val myPhoto = prefs.getString("user_photo_url", "") ?: ""

        val notifTitle = if (chatRequestStatus == "PENDING" || isMessageRequestIntent) {
            "📩 Solicitud de mensaje de $myName"
        } else {
            "Nuevo mensaje de $myName 💬"
        }

        val notificationMsg = mapOf(
            "title" to notifTitle,
            "content" to lastMessage,
            "timestamp" to FieldValue.serverTimestamp(),
            "type" to "CHAT",
            "senderId" to myUid,
            "chatId" to orderId,
            "senderPhoto" to myPhoto
        )

        db.collection("users").document(otherUserId).collection("messages").add(notificationMsg)

        // Enviar notificación Push instantánea vía Google Play Services (FCM) al usuario destino
        com.gomezmart.app.network.FcmHelper.sendPushNotification(
            targetUserId = otherUserId,
            title = notifTitle,
            message = lastMessage,
            type = "chat",
            chatId = orderId,
            senderId = myUid,
            senderPhoto = myPhoto
        )
    }

    private fun updateChatMetadata(lastMessage: String) {
        val myUid = auth.currentUser?.uid ?: return
        if (orderId.isEmpty() || otherUserId.isEmpty()) return

        val prefs = getSharedPreferences("AppPrefs", MODE_PRIVATE)
        val myName = prefs.getString("user_full_name", auth.currentUser?.displayName ?: "Usuario") ?: "Usuario"
        val myPhoto = prefs.getString("user_photo_url", "") ?: ""
        
        val myTitle = com.gomezmart.app.util.AccountRoleResolver.readCachedRole(this).roleLabel

        val otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: ""
        val otherTitle = intent.getStringExtra("OTHER_USER_TITLE") ?: ""
        val participants = listOf(myUid, otherUserId).sorted()
        
        val chatRef = db.collection("direct_chats").document(orderId)

        val data = mutableMapOf<String, Any>(
            "id" to orderId,
            "participants" to participants,
            "lastMessage" to lastMessage,
            "lastMessageTime" to FieldValue.serverTimestamp(),
            "unreadCount.$otherUserId" to FieldValue.increment(1),
            "participantNames.$myUid" to myName,
            "participantTitles.$myUid" to myTitle,
            "participantEmails.$myUid" to (prefs.getString("user_email", auth.currentUser?.email) ?: ""),
            "participantPhones.$myUid" to (prefs.getString("user_phone", "") ?: "")
        )
        if (myPhoto.isNotEmpty()) {
            data["participantPhotos.$myUid"] = myPhoto
        }
        if (otherUserName.isNotEmpty() && otherUserName != "Chat") {
            data["participantNames.$otherUserId"] = otherUserName
        }
        if (otherPhoto.isNotEmpty()) {
            data["participantPhotos.$otherUserId"] = otherPhoto
        }
        if (otherTitle.isNotEmpty()) {
            data["participantTitles.$otherUserId"] = otherTitle
        }

        if (isMessageRequestIntent || chatRequestStatus == "PENDING") {
            data["requestStatus"] = "PENDING"
            data["requestedBy"] = chatRequestedBy.takeIf { it.isNotEmpty() } ?: myUid
            data["chatType"] = "MESSAGE_REQUEST"
        } else {
            data["requestStatus"] = chatRequestStatus
        }

        chatRef.set(data, SetOptions.merge())
            .addOnFailureListener { e ->
                Log.e("ChatActivity", "Error updating chat metadata: ${e.message}")
            }
    }

    private fun openNavigation(lat: Double, lng: Double, address: String) {
        val gmmIntentUri = if (lat != 0.0) {
            Uri.parse("google.navigation:q=$lat,$lng")
        } else {
            Uri.parse("geo:0,0?q=${Uri.encode(address)}")
        }
        
        val mapIntent = Intent(Intent.ACTION_VIEW, gmmIntentUri)
        mapIntent.setPackage("com.google.android.apps.maps")
        if (mapIntent.resolveActivity(packageManager) != null) {
            startActivity(mapIntent)
        } else {
            val webUri = if (lat != 0.0) {
                Uri.parse("https://www.google.com/maps/dir/?api=1&destination=$lat,$lng")
            } else {
                Uri.parse("https://www.google.com/maps/search/?api=1&query=${Uri.encode(address)}")
            }
            startActivity(Intent(Intent.ACTION_VIEW, webUri))
        }
    }

    private fun ensureLiveOrderObserver(linkedOrderId: String) {
        if (linkedOrderId.isBlank() || orderLiveListeners.containsKey(linkedOrderId)) return
        val reg = db.collection("orders").document(linkedOrderId)
            .addSnapshotListener { snap, e ->
                if (e != null || snap == null || !snap.exists()) return@addSnapshotListener
                if (isFinishing || isDestroyed) return@addSnapshotListener
                val order = snap.toObject(OrderModel::class.java)?.copy(id = snap.id) ?: return@addSnapshotListener
                if (orderPreviewCache[linkedOrderId] != order) {
                    orderPreviewCache[linkedOrderId] = order
                    if (::adapter.isInitialized) adapter.notifyDataSetChanged()
                }
            }
        orderLiveListeners[linkedOrderId] = reg
    }

    private fun showOrderCancelOrRejectDialog(
        linkedOrderId: String,
        isBuyer: Boolean,
        isPickup: Boolean
    ) {
        val title = if (isBuyer) "Cancelar pedido" else "Rechazar / Anular pedido"
        val options = if (isBuyer) {
            arrayOf("Cambié de opinión", "Pedí por error", "Tarda demasiado", "Cancelar sin motivo")
        } else {
            arrayOf("Sin stock disponible", "Local cerrado", "No puedo atender ahora", "Rechazar sin motivo")
        }
        AlertDialog.Builder(this)
            .setTitle(title)
            .setItems(options) { _, which ->
                val reason = if (which == options.lastIndex) "" else options[which]
                transitionLinkedOrderStatus(
                    linkedOrderId = linkedOrderId,
                    targetStatus = com.gomezmart.app.util.OrderChatFlowHelper.STATUS_CANCELLED,
                    isBuyer = isBuyer,
                    isPickup = isPickup,
                    reason = reason
                )
            }
            .setNegativeButton("Volver", null)
            .show()
    }

    private fun showOrderConfirmDeliveredDialog(linkedOrderId: String, isPickup: Boolean) {
        val message = if (isPickup) {
            "¿Confirmas que el cliente ya recogió su pedido en el local?"
        } else {
            "¿Confirmas que el pedido fue entregado al cliente?"
        }
        AlertDialog.Builder(this)
            .setTitle("Confirmar entrega ✅")
            .setMessage(message)
            .setPositiveButton("Sí, entregado") { _, _ ->
                transitionLinkedOrderStatus(
                    linkedOrderId = linkedOrderId,
                    targetStatus = com.gomezmart.app.util.OrderChatFlowHelper.STATUS_DELIVERED,
                    isBuyer = false,
                    isPickup = isPickup
                )
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun transitionLinkedOrderStatus(
        linkedOrderId: String,
        targetStatus: String,
        isBuyer: Boolean,
        isPickup: Boolean,
        reason: String = ""
    ) {
        if (linkedOrderId.isBlank()) return
        val myUid = auth.currentUser?.uid ?: return
        if (!orderUpdatingIds.add(linkedOrderId)) return
        if (::adapter.isInitialized) adapter.notifyDataSetChanged()

        val orderRef = db.collection("orders").document(linkedOrderId)
        val cleanReason = reason.trim()

        db.runTransaction { tx ->
            val snap = tx.get(orderRef)
            if (!snap.exists()) {
                throw IllegalStateException("ORDER_NOT_FOUND")
            }
            val currentOrder = snap.toObject(OrderModel::class.java)?.copy(id = snap.id)
                ?: throw IllegalStateException("ORDER_NOT_FOUND")
            val effectivePickup = if (
                currentOrder.deliveryAddress.isBlank() &&
                currentOrder.deliveryLat == 0.0 &&
                currentOrder.deliveryLng == 0.0
            ) {
                isPickup
            } else {
                com.gomezmart.app.util.OrderChatFlowHelper.isLocalPickup(
                    deliveryAddress = currentOrder.deliveryAddress,
                    deliveryLat = currentOrder.deliveryLat,
                    deliveryLng = currentOrder.deliveryLng
                )
            }
            val valid = com.gomezmart.app.util.OrderChatFlowHelper.isValidTransition(
                currentStatusRaw = currentOrder.status,
                nextStatusRaw = targetStatus,
                isBuyer = isBuyer,
                isPickup = effectivePickup
            )
            if (!valid) {
                throw IllegalStateException("INVALID_TRANSITION")
            }

            val updates = mutableMapOf<String, Any>("status" to targetStatus)
            if (!isBuyer && targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_EN_ROUTE) {
                updates["deliveryPersonId"] = myUid
            }
            if (targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_CANCELLED) {
                updates["cancelledBy"] = if (isBuyer) "BUYER" else "SELLER"
                if (cleanReason.isNotEmpty()) {
                    updates["cancellationReason"] = cleanReason
                }
            }

            tx.update(orderRef, updates)
            currentOrder.copy(
                status = targetStatus,
                deliveryPersonId = if (!isBuyer && targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_EN_ROUTE) {
                    myUid
                } else {
                    currentOrder.deliveryPersonId
                },
                cancelledBy = if (targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_CANCELLED) {
                    if (isBuyer) "BUYER" else "SELLER"
                } else {
                    currentOrder.cancelledBy
                },
                cancellationReason = if (targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_CANCELLED && cleanReason.isNotEmpty()) {
                    cleanReason
                } else {
                    currentOrder.cancellationReason
                }
            )
        }.addOnSuccessListener { updatedOrder ->
            orderUpdatingIds.remove(linkedOrderId)
            orderPreviewCache[linkedOrderId] = updatedOrder
            if (!isFinishing && !isDestroyed && ::adapter.isInitialized) {
                adapter.notifyDataSetChanged()
            }

            val toastMsg = when (targetStatus) {
                com.gomezmart.app.util.OrderChatFlowHelper.STATUS_ACCEPTED -> "Pedido aceptado ✅"
                com.gomezmart.app.util.OrderChatFlowHelper.STATUS_READY_FOR_PICKUP -> "Cliente avisado: listo para recoger 📦"
                com.gomezmart.app.util.OrderChatFlowHelper.STATUS_EN_ROUTE -> "Pedido marcado en camino 🛵"
                com.gomezmart.app.util.OrderChatFlowHelper.STATUS_DELIVERED -> "Entrega confirmada ✅"
                com.gomezmart.app.util.OrderChatFlowHelper.STATUS_CANCELLED ->
                    if (isBuyer) "Pedido cancelado 🚫" else "Pedido rechazado 🚫"
                else -> "Pedido actualizado ✅"
            }
            Toast.makeText(this, toastMsg, Toast.LENGTH_SHORT).show()

            val updatedIsPickup = if (
                updatedOrder.deliveryAddress.isBlank() &&
                updatedOrder.deliveryLat == 0.0 &&
                updatedOrder.deliveryLng == 0.0
            ) {
                isPickup
            } else {
                com.gomezmart.app.util.OrderChatFlowHelper.isLocalPickup(
                    deliveryAddress = updatedOrder.deliveryAddress,
                    deliveryLat = updatedOrder.deliveryLat,
                    deliveryLng = updatedOrder.deliveryLng
                )
            }
            val autoMsg = com.gomezmart.app.util.OrderChatFlowHelper.buildAutoChatMessage(
                nextStatusRaw = targetStatus,
                isPickup = updatedIsPickup,
                isBuyer = isBuyer,
                reason = cleanReason
            )
            if (autoMsg.isNotBlank()) {
                sendProgrammaticOrderStatusMessage(autoMsg)
            }
        }.addOnFailureListener { e ->
            orderUpdatingIds.remove(linkedOrderId)
            if (!isFinishing && !isDestroyed && ::adapter.isInitialized) {
                adapter.notifyDataSetChanged()
            }
            val code = (e as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name
            val msg = if (e.message?.contains("INVALID_TRANSITION") == true) {
                "Este pedido ya cambió de estado"
            } else {
                if (com.gomezmart.app.util.OrderErrorMessages.shouldReport(code)) {
                    com.gomezmart.app.util.ErrorReporter.report("OrderChat", e, "No se pudo cambiar el pedido a $targetStatus ($code)")
                }
                com.gomezmart.app.util.OrderErrorMessages.updateFailure(code)
            }
            Toast.makeText(this, msg, Toast.LENGTH_LONG).show()
        }
    }

    private fun sendProgrammaticOrderStatusMessage(text: String) {
        if (isSystemChat || text.isBlank() || orderId.isEmpty()) return
        val user = auth.currentUser ?: return

        if (isDirectChat) {
            lifecycleScope.launch(Dispatchers.IO) {
                ChatRelayManager.sendDirectMessage(
                    context = this@ChatActivity,
                    chatId = orderId,
                    otherUid = otherUserId,
                    otherName = otherUserName,
                    otherPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: "",
                    otherTitle = normalHeaderRoleKey.ifBlank { binding.tvChatHeaderRole.text.toString() },
                    otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                    messageText = text,
                    messageType = "TEXT",
                    isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING")
                )
            }
            return
        }

        val messageId = UUID.randomUUID().toString()
        val message = ChatMessage(
            id = messageId,
            senderId = user.uid,
            message = text,
            timestamp = FieldValue.serverTimestamp()
        )
        db.collection("orders").document(orderId).collection("messages").document(messageId)
            .set(message)
            .addOnFailureListener { e ->
                Log.e("ChatActivity", "Error al enviar estado automático: ${e.message}")
            }
        db.collection("orders").document(orderId)
            .update("lastMessage", text, "lastMessageTime", FieldValue.serverTimestamp())
    }

    override fun onStart() {
        super.onStart()
        if (!isReceiverRegistered) {
            ContextCompat.registerReceiver(
                this,
                newChatMessageReceiver,
                IntentFilter("com.gomezmart.app.NEW_CHAT_MESSAGE"),
                ContextCompat.RECEIVER_NOT_EXPORTED
            )
            isReceiverRegistered = true
        }
    }

    override fun onResume() {
        super.onResume()
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .putString("current_chat_id", orderId)
            .apply()
        
        clearNotificationsFromThisUser()
        resetUnreadCount() // Limpiar contador al volver al chat
    }

    override fun onPause() {
        super.onPause()
        stopMyTypingImmediately()
        // commit: que la marca de "chat abierto" se borre ya, aunque el sistema cierre la app enseguida
        getSharedPreferences("AppPrefs", MODE_PRIVATE).edit()
            .remove("current_chat_id")
            .commit()
        
        resetUnreadCount() // Asegurar que al salir se marquen como leídos
    }

    override fun onStop() {
        super.onStop()
        if (isReceiverRegistered) {
            try {
                unregisterReceiver(newChatMessageReceiver)
            } catch (_: Exception) {}
            isReceiverRegistered = false
        }
    }

    override fun onDestroy() {
        super.onDestroy()
        stopMyTypingImmediately()
        typingIdleStopJob?.cancel()
        remoteTypingObserveJob?.cancel()
        chatRegistration?.remove()
        chatMetadataRegistration?.remove()
        inboxRelayRegistration?.remove()
        otherProfileRegistration?.remove()
        otherRootProfileRegistration?.remove()
        otherFriendRegistration?.remove()
        myProfileRegistration?.remove()
        localMessagesJob?.cancel()
        localChatMetaJob?.cancel()
        systemChatRegistrations.forEach { it.remove() }
        systemChatRegistrations.clear()
        orderLiveListeners.values.forEach { it.remove() }
        orderLiveListeners.clear()
    }

    data class DateHeader(val title: String)
    private object TypingIndicatorItem

    inner class ChatAdapter(private val currentUserId: String) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        
        private var messages = listOf<ChatMessage>()
        private var displayItems = mutableListOf<Any>()
        private var showTypingBubble: Boolean = false

        /** Posición del mensaje en la lista visible, o -1 (para ubicar la barra de reacciones). */
        fun positionOfMessage(messageId: String): Int =
            displayItems.indexOfFirst { (it as? ChatMessage)?.id == messageId }

        /** Mensajes temporales que agregó la pantalla (fotos de chats de pedidos mientras se suben). */
        private val screenTemps = mutableListOf<ChatMessage>()

        fun setOtherTyping(isTyping: Boolean) {
            if (showTypingBubble == isTyping) return
            showTypingBubble = isTyping
            if (isTyping) {
                if (displayItems.lastOrNull() !== TypingIndicatorItem) {
                    displayItems.add(TypingIndicatorItem)
                    notifyItemInserted(displayItems.size - 1)
                }
            } else {
                val idx = displayItems.indexOfFirst { it === TypingIndicatorItem }
                if (idx != -1) {
                    displayItems.removeAt(idx)
                    notifyItemRemoved(idx)
                }
            }
        }

        fun submitList(newList: List<ChatMessage>) {
            // La lista nueva manda: cada mensaje con su estado actual y en su orden (ver ChatListMerge).
            val merged = com.gomezmart.app.util.ChatListMerge.merge(newList, screenTemps.toList()) { it.id }
            val stillTemp = merged.drop(newList.size)
            screenTemps.retainAll { t -> stillTemp.any { it.id == t.id } }
            messages = newList
            refreshDisplayItems(stillTemp)
            notifyDataSetChanged()
        }

        fun displayIndexOf(id: String): Int = displayItems.indexOfFirst { it is ChatMessage && it.id == id }

        fun addTempMessage(msg: ChatMessage) {
            screenTemps.removeAll { it.id == msg.id }
            screenTemps.add(msg)
            displayItems.add(msg)
            notifyItemInserted(displayItems.size - 1)
        }

        fun removeTempMessage(id: String) {
            screenTemps.removeAll { it.id == id }
            val idx = displayItems.indexOfFirst { it is ChatMessage && it.id == id }
            if (idx != -1) {
                displayItems.removeAt(idx)
                notifyItemRemoved(idx)
            }
        }

        fun markAsUploaded(id: String, url: String) {
            val idx = displayItems.indexOfFirst { it is ChatMessage && it.id == id }
            if (idx != -1) {
                val msg = displayItems[idx] as ChatMessage
                displayItems[idx] = msg.copy(isUploading = false, imageUrl = url, localPath = null)
                screenTemps.replaceAll { if (it.id == id) it.copy(isUploading = false, imageUrl = url, localPath = null) else it }
                notifyItemChanged(idx)
            }
        }

        fun getMessageAt(position: Int): ChatMessage? {
            if (position < 0 || position >= displayItems.size) return null
            return displayItems[position] as? ChatMessage
        }

        fun findAdapterPositionByMessageId(messageId: String): Int {
            if (messageId.isBlank()) return -1
            return displayItems.indexOfFirst { it is ChatMessage && it.id == messageId }
        }

        private fun formatDateHeader(timestamp: Any?): String {
            if (timestamp == null) return ""
            val date: Date = when (timestamp) {
                is Timestamp -> timestamp.toDate()
                is Date -> timestamp
                is Long -> Date(timestamp)
                else -> return ""
            }

            val calMessage = Calendar.getInstance().apply { time = date }
            val calToday = Calendar.getInstance()
            val calYesterday = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -1) }

            val isSameYearToday = calMessage.get(Calendar.YEAR) == calToday.get(Calendar.YEAR)
            val isToday = isSameYearToday && calMessage.get(Calendar.DAY_OF_YEAR) == calToday.get(Calendar.DAY_OF_YEAR)

            val isSameYearYesterday = calMessage.get(Calendar.YEAR) == calYesterday.get(Calendar.YEAR)
            val isYesterday = isSameYearYesterday && calMessage.get(Calendar.DAY_OF_YEAR) == calYesterday.get(Calendar.DAY_OF_YEAR)

            return when {
                isToday -> "Hoy"
                isYesterday -> "Ayer"
                else -> {
                    val sdf = SimpleDateFormat("d-MM-yyyy", Locale.getDefault())
                    sdf.format(date)
                }
            }
        }

        private fun refreshDisplayItems(uploading: List<Any> = emptyList()) {
            displayItems.clear()
            var lastDateKey = ""
            var separatorInserted = false
            val shouldShowUnreadSeparator = initialUnreadCount > 0 && unreadSeparatorBoundaryTs >= 0L

            for (msg in messages) {
                val dateKey = formatDateHeader(msg.timestamp)
                if (dateKey.isNotEmpty() && dateKey != lastDateKey) {
                    displayItems.add(DateHeader(dateKey))
                    lastDateKey = dateKey
                }
                if (shouldShowUnreadSeparator && !separatorInserted) {
                    val msgTs = ChatRelayManager.extractMillis(msg.timestamp)
                    if (msg.senderId != currentUserId && msgTs > unreadSeparatorBoundaryTs) {
                        displayItems.add("SEPARATOR")
                        separatorInserted = true
                    }
                }
                displayItems.add(msg)
            }
            
            for (up in uploading) {
                if (up is ChatMessage) {
                    val dateKey = formatDateHeader(up.timestamp)
                    if (dateKey.isNotEmpty() && dateKey != lastDateKey) {
                        displayItems.add(DateHeader(dateKey))
                        lastDateKey = dateKey
                    }
                    displayItems.add(up)
                }
            }

            if (showTypingBubble) {
                displayItems.add(TypingIndicatorItem)
            }
        }

        override fun getItemViewType(position: Int): Int {
            val item = displayItems[position]
            if (item === TypingIndicatorItem) return 10
            if (item is DateHeader) return 9
            if (item is String) return 2 // Separator
            val msg = item as ChatMessage
            val isMe = msg.senderId == currentUserId
            
            return when (msg.type) {
                "PRODUCT_CARD" -> if (isMe) 3 else 4
                "IMAGE" -> if (isMe) 5 else 6
                "ORDER_ALERT" -> if (isMe) 7 else 8
                else -> if (isMe) 0 else 1
            }
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): RecyclerView.ViewHolder {
            val inflater = LayoutInflater.from(parent.context)
            return when (viewType) {
                0 -> MessageViewHolder(ItemChatMessageMeBinding.inflate(inflater, parent, false))
                1 -> MessageViewHolder(ItemChatMessageOtherBinding.inflate(inflater, parent, false))
                3 -> ProductViewHolder(ItemChatMessageProductMeBinding.inflate(inflater, parent, false))
                4 -> ProductViewHolder(ItemChatMessageProductOtherBinding.inflate(inflater, parent, false))
                5 -> ImageViewHolder(ItemChatMessageImageMeBinding.inflate(inflater, parent, false))
                6 -> ImageViewHolder(ItemChatMessageImageOtherBinding.inflate(inflater, parent, false))
                7 -> OrderAlertViewHolder(ItemChatMessageOrderAlertMeBinding.inflate(inflater, parent, false).root)
                8 -> OrderAlertViewHolder(ItemChatMessageOrderAlertOtherBinding.inflate(inflater, parent, false).root)
                9 -> DateHeaderViewHolder(inflater.inflate(R.layout.item_date_header, parent, false))
                10 -> TypingIndicatorViewHolder(inflater.inflate(R.layout.item_chat_typing_indicator, parent, false))
                else -> SeparatorViewHolder(inflater.inflate(R.layout.item_chat_separator, parent, false))
            }
        }

        override fun onViewRecycled(holder: RecyclerView.ViewHolder) {
            super.onViewRecycled(holder)
            if (holder is TypingIndicatorViewHolder) {
                holder.stopAnimation()
            }
        }

        private fun formatTime(timestamp: Any?): String {
            if (timestamp == null) return ""
            val date: Date = when (timestamp) {
                is Timestamp -> timestamp.toDate()
                is Date -> timestamp
                is Long -> Date(timestamp)
                else -> return ""
            }
            val sdf = SimpleDateFormat("h:mm a", Locale.getDefault())
            return sdf.format(date).lowercase(Locale.getDefault())
        }

        override fun onBindViewHolder(holder: RecyclerView.ViewHolder, position: Int) {
            val item = displayItems[position]
            if (item === TypingIndicatorItem && holder is TypingIndicatorViewHolder) {
                holder.startAnimation()
                return
            }
            if (item is DateHeader) {
                val tv = holder.itemView.findViewById<TextView>(R.id.tvDateHeader)
                tv?.text = item.title
                return
            }
            if (item is ChatMessage) {
                val tvTime = holder.itemView.findViewById<TextView>(R.id.tvMessageTime)
                if (tvTime != null) {
                    tvTime.text = formatTime(item.timestamp)
                }

                bindCommonMessageEnhancements(holder, item)

                when (holder) {
                    is MessageViewHolder -> {
                        val tv = holder.itemView.findViewById<TextView>(R.id.tvMessageText)
                        tv?.text = item.message
                        val ivStatus = holder.itemView.findViewById<ImageView>(R.id.ivMessageStatus)
                        if (ivStatus != null) {
                            if (item.senderId == currentUserId) {
                                val status = if (item.isRead) "READ" else item.deliveryStatus
                                com.gomezmart.app.util.MessageStatusViewHelper.bind(
                                    iconView = ivStatus,
                                    rawStatus = status,
                                    isReadFlag = item.isRead,
                                    surface = com.gomezmart.app.util.MessageStatusViewHelper.Surface.DARK_BUBBLE
                                )
                                if (isDirectChat && status == "FAILED") {
                                    val retryClick = View.OnClickListener {
                                        if (selectedMessageId != null) {
                                            clearMessageSelection()
                                        } else {
                                            promptRetryFailedMessage(item)
                                        }
                                    }
                                    holder.itemView.setOnClickListener(retryClick)
                                    ivStatus.setOnClickListener(retryClick)
                                } else {
                                    holder.itemView.setOnClickListener {
                                        if (selectedMessageId != null) clearMessageSelection()
                                    }
                                    ivStatus.setOnClickListener(null)
                                }
                            } else {
                                ivStatus.visibility = View.GONE
                                holder.itemView.setOnClickListener {
                                    if (selectedMessageId != null) clearMessageSelection()
                                }
                            }
                        }
                    }
                    is ProductViewHolder -> {
                        bindProductCard(holder, item)
                    }
                    is OrderAlertViewHolder -> {
                        bindOrderAlert(holder, item)
                    }
                    is ImageViewHolder -> {
                        val iv = holder.itemView.findViewById<ImageView>(R.id.ivChatMessageImage)
                        val pb = holder.itemView.findViewById<ProgressBar>(R.id.pbImageUpload)
                        val ivStatus = holder.itemView.findViewById<ImageView>(R.id.ivMessageStatus)

                        if (ivStatus != null) {
                            if (item.senderId == currentUserId) {
                                com.gomezmart.app.util.MessageStatusViewHelper.bind(
                                    iconView = ivStatus,
                                    rawStatus = item.deliveryStatus,
                                    isReadFlag = item.isRead,
                                    surface = com.gomezmart.app.util.MessageStatusViewHelper.Surface.DARK_BUBBLE
                                )
                            } else {
                                ivStatus.visibility = View.GONE
                            }
                        }

                        if (iv != null) {
                            val localFile = item.localPath?.takeIf { it.isNotBlank() }?.let { File(it) }?.takeIf { it.exists() }
                            val loadTarget: Any = localFile ?: item.imageUrl

                            Glide.with(holder.itemView.context)
                                .load(loadTarget)
                                .apply(GlideHelper.getOptions(holder.itemView.context))
                                .into(iv)
                                
                            val isUploadingNow = item.deliveryStatus == "UPLOADING"
                            iv.alpha = if (isUploadingNow) 0.5f else 1.0f
                            pb?.visibility = if (isUploadingNow) View.VISIBLE else View.GONE

                            val clickSource = localFile?.absolutePath ?: item.imageUrl
                            iv.setOnClickListener {
                                if (selectedMessageId != null) {
                                    clearMessageSelection()
                                } else if (isDirectChat && item.senderId == currentUserId && item.deliveryStatus == "FAILED") {
                                    promptRetryFailedMessage(item)
                                } else if (!isUploadingNow && clickSource.isNotBlank()) {
                                    showFullScreenImageDialog(clickSource)
                                }
                            }
                            iv.setOnLongClickListener {
                                it.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                                selectMessageForActions(item, it)
                                true
                            }
                        }
                    }
                }
            }
        }

        private fun bindCommonMessageEnhancements(holder: RecyclerView.ViewHolder, item: ChatMessage) {
            // 1. Etiqueta de Reenviado
            val forwardedView = holder.itemView.findViewById<View>(R.id.layoutForwardedTag)
            forwardedView?.visibility = if (item.isForwarded) View.VISIBLE else View.GONE

            // 2. Bloque de cita (Respuesta a otro mensaje)
            val replyQuoteCard = holder.itemView.findViewById<View>(R.id.layoutReplyQuote)
            if (replyQuoteCard != null) {
                if (item.replyToMessageId.isNotBlank()) {
                    replyQuoteCard.visibility = View.VISIBLE
                    val tvReplySender = holder.itemView.findViewById<TextView>(R.id.tvReplySender)
                    val tvReplyPreview = holder.itemView.findViewById<TextView>(R.id.tvReplyPreview)
                    val senderLabel = when {
                        item.replyToSenderId == currentUserId -> "Tú"
                        item.replyToSenderName.isNotBlank() -> item.replyToSenderName
                        else -> otherUserName.ifBlank { "Usuario" }
                    }
                    tvReplySender?.text = senderLabel
                    tvReplyPreview?.text = item.replyToMessageText.ifBlank {
                        ChatMessageReactionsHelper.buildMessageSnippet(item.replyToMessageType, "")
                    }
                    replyQuoteCard.setOnClickListener {
                        scrollToAndHighlightMessage(item.replyToMessageId)
                    }
                } else {
                    replyQuoteCard.visibility = View.GONE
                    replyQuoteCard.setOnClickListener(null)
                }
            }

            // 3. Etiqueta de Editado
            val tvEdited = holder.itemView.findViewById<TextView>(R.id.tvEditedLabel)
            tvEdited?.visibility = if (item.isEdited) View.VISIBLE else View.GONE

            // 4. Píldora flotante de reacciones estilo WhatsApp
            val cardReaction = holder.itemView.findViewById<com.google.android.material.card.MaterialCardView>(R.id.cardReactionBadge)
            val tvReaction = holder.itemView.findViewById<TextView>(R.id.tvReactionBadge)
            if (cardReaction != null && tvReaction != null) {
                val pillText = ChatMessageReactionsHelper.formatReactionPill(item.reactions)
                if (pillText.isNotBlank()) {
                    cardReaction.visibility = View.VISIBLE
                    tvReaction.text = pillText
                    val iReacted = item.reactions.containsKey(currentUserId)
                    cardReaction.setCardBackgroundColor(
                        if (iReacted) Color.parseColor("#FAF5FF") else Color.WHITE
                    )
                    cardReaction.strokeColor = if (iReacted) {
                        Color.parseColor("#C4B5FD")
                    } else {
                        ContextCompat.getColor(holder.itemView.context, R.color.slate_200)
                    }
                    cardReaction.setOnClickListener {
                        showReactionDetailsSheet(item)
                    }
                } else {
                    cardReaction.visibility = View.GONE
                    cardReaction.setOnClickListener(null)
                }
            }

            // 5. Resaltado de selección en sitio + pulsación prolongada estilo WhatsApp (sin ventana modal)
            val isSelected = selectedMessageId != null && selectedMessageId == item.id
            if (isSelected) {
                holder.itemView.setBackgroundResource(R.drawable.bg_chat_message_selected)
            } else {
                holder.itemView.background = null
            }

            val bubbleView = holder.itemView.findViewById<View>(R.id.cardMessageBubble)
            val longClickListener = View.OnLongClickListener { v ->
                v.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                selectMessageForActions(item, bubbleView ?: holder.itemView)
                true
            }
            holder.itemView.setOnLongClickListener(longClickListener)
            bubbleView?.setOnLongClickListener(longClickListener)
            bubbleView?.setOnClickListener {
                if (selectedMessageId != null) {
                    clearMessageSelection()
                }
            }

            // 6. Pulso visual si se saltó a este mensaje desde una cita
            if (highlightedMessageId != null && highlightedMessageId == item.id) {
                highlightedMessageId = null
                val targetView = holder.itemView.findViewById<View>(R.id.cardMessageBubble) ?: holder.itemView
                targetView.animate().cancel()
                targetView.scaleX = 1f
                targetView.scaleY = 1f
                targetView.animate()
                    .scaleX(1.04f)
                    .scaleY(1.04f)
                    .setDuration(150L)
                    .withEndAction {
                        targetView.animate()
                            .scaleX(1f)
                            .scaleY(1f)
                            .setDuration(220L)
                            .start()
                    }
                    .start()
            }
        }

        private fun bindProductCard(holder: ProductViewHolder, msg: ChatMessage) {
            val tvName = holder.itemView.findViewById<TextView>(R.id.tvProductCardName)
            val tvPrice = holder.itemView.findViewById<TextView>(R.id.tvProductCardPrice)
            val ivPhoto = holder.itemView.findViewById<ImageView>(R.id.ivProductCardPhoto)
            val btnOrder = holder.itemView.findViewById<MaterialButton>(R.id.btnProductCardOrder)

            tvName?.text = msg.message
            tvPrice?.text = com.gomezmart.app.util.CurrencyManager.format(msg.productPrice, holder.itemView.context)
            
            if (msg.productPhoto.isNotEmpty() && ivPhoto != null) {
                Glide.with(holder.itemView.context)
                    .load(msg.productPhoto)
                    .apply(GlideHelper.getOptions(holder.itemView.context))
                    .into(ivPhoto)
            }

            // Si fue recomendado por un amigo (desde otra tienda), abrir el detalle del producto
            val isFriendRecommendation = msg.productStoreId.isNotEmpty() && msg.productStoreId != msg.senderId
            val isMe = msg.senderId == currentUserId

            val ivStatus = holder.itemView.findViewById<ImageView>(R.id.ivMessageStatus)
            if (ivStatus != null) {
                if (isMe) {
                    com.gomezmart.app.util.MessageStatusViewHelper.bind(
                        iconView = ivStatus,
                        rawStatus = msg.deliveryStatus,
                        isReadFlag = msg.isRead,
                        surface = com.gomezmart.app.util.MessageStatusViewHelper.Surface.LIGHT_CARD
                    )
                } else {
                    ivStatus.visibility = View.GONE
                }
            }

            if (isDirectChat && isMe && msg.deliveryStatus == "FAILED") {
                btnOrder?.alpha = 1.0f
                btnOrder?.text = "REINTENTAR !"
                val retryClick = View.OnClickListener { promptRetryFailedMessage(msg) }
                btnOrder?.setOnClickListener(retryClick)
                holder.itemView.setOnClickListener(retryClick)
            } else if (isFriendRecommendation) {
                btnOrder?.alpha = 1.0f
                btnOrder?.text = "VER PRODUCTO 🔍"
                val openProductDetail = View.OnClickListener {
                    val intent = Intent(holder.itemView.context, ProductDetailActivity::class.java).apply {
                        putExtra("PROD_ID", msg.productId)
                        putExtra("PROD_NAME", msg.message)
                        putExtra("PROD_PRICE", msg.productPrice)
                        putExtra("PROD_CAT", msg.productCategory)
                        putExtra("PROD_PHOTO", msg.productPhoto)
                        putExtra("STORE_ID", msg.productStoreId)
                        putExtra("STORE_NAME", msg.productStoreName.ifEmpty { "Tienda" })
                        putExtra("STORE_TYPE", msg.productStoreType.ifEmpty { "PRODUCTS" })
                    }
                    startActivityWithFade(intent)
                }
                btnOrder?.setOnClickListener(openProductDetail)
                holder.itemView.setOnClickListener(openProductDetail)
            } else if (isMe) {
                btnOrder?.alpha = 0.5f
                btnOrder?.text = "ENVIADO 📦"
                btnOrder?.setOnClickListener(null)
                holder.itemView.setOnClickListener(null)
            } else {
                btnOrder?.alpha = 1.0f
                btnOrder?.text = "PEDIR 🛵"
                btnOrder?.setOnClickListener {
                    startProductOrderFlow(msg)
                }
                holder.itemView.setOnClickListener(null)
            }
        }

        private fun bindOrderAlert(holder: OrderAlertViewHolder, msg: ChatMessage) {
            val tvHeader = holder.itemView.findViewById<TextView>(R.id.tvOrderAlertHeader)
            val tvText = holder.itemView.findViewById<TextView>(R.id.tvOrderAlertText)
            val layoutItems = holder.itemView.findViewById<LinearLayout>(R.id.layoutOrderAlertItems)
            val tvStatusBanner = holder.itemView.findViewById<TextView>(R.id.tvOrderAlertStatusBanner)
            val btnAccept = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertAccept)
            val btnReject = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertReject)
            val btnLocation = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertLocation)

            val isMe = msg.senderId == currentUserId
            val linkedId = msg.linkedOrderId.trim()
            if (linkedId.isNotEmpty()) {
                ensureLiveOrderObserver(linkedId)
            }

            val ivStatus = holder.itemView.findViewById<ImageView>(R.id.ivMessageStatus)
            if (ivStatus != null) {
                if (isMe) {
                    com.gomezmart.app.util.MessageStatusViewHelper.bind(
                        iconView = ivStatus,
                        rawStatus = msg.deliveryStatus,
                        isReadFlag = msg.isRead,
                        surface = com.gomezmart.app.util.MessageStatusViewHelper.Surface.DARK_BUBBLE
                    )
                } else {
                    ivStatus.visibility = View.GONE
                }
            }

            // Personalizar mensaje para que no parezca que el receptor lo escribió
            if (isMe) {
                tvText?.text = msg.message
            } else {
                val name = otherUserName.ifEmpty { "Un cliente" }
                tvText?.text = msg.message.replace("¡He realizado", "¡$name ha realizado")
            }

            // Mostrar foto(s) y resumen de productos del pedido dentro de la tarjeta
            if (layoutItems != null) {
                bindOrderAlertProductPreview(layoutItems, msg, isMe)
            }

            val cachedOrder = linkedId.takeIf { it.isNotEmpty() }?.let { orderPreviewCache[it] }
            val effectiveAddress = cachedOrder?.deliveryAddress?.ifBlank { msg.deliveryAddress } ?: msg.deliveryAddress
            val effectiveLat = cachedOrder?.deliveryLat?.takeIf { it != 0.0 } ?: msg.deliveryLat
            val effectiveLng = cachedOrder?.deliveryLng?.takeIf { it != 0.0 } ?: msg.deliveryLng

            val uiState = com.gomezmart.app.util.OrderChatFlowHelper.resolveCardUiState(
                rawStatus = cachedOrder?.status,
                isBuyer = isMe,
                deliveryAddress = effectiveAddress,
                deliveryLat = effectiveLat,
                deliveryLng = effectiveLng,
                cancelledBy = cachedOrder?.cancelledBy.orEmpty(),
                cancellationReason = cachedOrder?.cancellationReason.orEmpty()
            )
            val isUpdating = linkedId.isNotEmpty() && linkedId in orderUpdatingIds
            val ctx = holder.itemView.context

            // Encabezado dinámico según estado real del pedido
            tvHeader?.text = uiState.headerLabel
            if (!isMe && tvHeader != null) {
                val headerColor = when (uiState.headerTone) {
                    com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.SUCCESS_GREEN ->
                        ContextCompat.getColor(ctx, R.color.emerald_700)
                    com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.INFO_AMBER ->
                        ContextCompat.getColor(ctx, R.color.amber_700)
                    com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.DANGER_RED ->
                        ContextCompat.getColor(ctx, R.color.red_600)
                    com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.NEUTRAL_PURPLE ->
                        ContextCompat.getColor(ctx, R.color.purple_600)
                }
                tvHeader.setTextColor(headerColor)
            }

            // Banner de estado en vivo / bloqueo final
            if (tvStatusBanner != null) {
                val bannerText = uiState.statusBannerText
                if (bannerText.isNullOrBlank()) {
                    tvStatusBanner.visibility = View.GONE
                } else {
                    tvStatusBanner.visibility = View.VISIBLE
                    tvStatusBanner.text = bannerText
                    val (bgRes, fgRes) = when (uiState.statusBannerTone) {
                        com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.SUCCESS_GREEN ->
                            R.color.emerald_50 to R.color.emerald_800
                        com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.INFO_AMBER ->
                            R.color.amber_50 to R.color.amber_700
                        com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.DANGER_RED ->
                            R.color.red_50 to R.color.red_700
                        com.gomezmart.app.util.OrderChatFlowHelper.StatusTone.NEUTRAL_PURPLE ->
                            R.color.purple_50 to R.color.purple_800
                    }
                    androidx.core.view.ViewCompat.setBackgroundTintList(
                        tvStatusBanner,
                        android.content.res.ColorStateList.valueOf(ContextCompat.getColor(ctx, bgRes))
                    )
                    tvStatusBanner.setTextColor(ContextCompat.getColor(ctx, fgRes))
                }
            }

            // Acción principal del vendedor (Aceptar -> Listo para recoger / En camino -> Confirmar entrega)
            val primaryAction = uiState.primaryAction
            if (btnAccept != null) {
                if (primaryAction != null && linkedId.isNotEmpty()) {
                    btnAccept.visibility = View.VISIBLE
                    btnAccept.isEnabled = !isUpdating
                    btnAccept.alpha = if (isUpdating) 0.65f else 1.0f
                    btnAccept.text = if (isUpdating) "Actualizando..." else primaryAction.label
                    val primaryTintRes = when (primaryAction.targetStatus) {
                        com.gomezmart.app.util.OrderChatFlowHelper.STATUS_READY_FOR_PICKUP,
                        com.gomezmart.app.util.OrderChatFlowHelper.STATUS_DELIVERED -> R.color.emerald_600
                        else -> R.color.purple_600
                    }
                    btnAccept.backgroundTintList = android.content.res.ColorStateList.valueOf(
                        ContextCompat.getColor(ctx, primaryTintRes)
                    )
                    btnAccept.setOnClickListener {
                        if (requireLoginForGuest("responder a este pedido")) return@setOnClickListener
                        if (primaryAction.requiresConfirmation &&
                            primaryAction.targetStatus == com.gomezmart.app.util.OrderChatFlowHelper.STATUS_DELIVERED
                        ) {
                            showOrderConfirmDeliveredDialog(linkedId, uiState.isPickup)
                        } else {
                            transitionLinkedOrderStatus(
                                linkedOrderId = linkedId,
                                targetStatus = primaryAction.targetStatus,
                                isBuyer = isMe,
                                isPickup = uiState.isPickup
                            )
                        }
                    }
                } else {
                    btnAccept.visibility = View.GONE
                    btnAccept.setOnClickListener(null)
                }
            }

            // Acción de rechazo/anulación del vendedor o cancelación del comprador (solo en PENDING)
            val dangerAction = uiState.secondaryDangerAction
            if (btnReject != null) {
                if (dangerAction != null && linkedId.isNotEmpty()) {
                    btnReject.visibility = View.VISIBLE
                    btnReject.isEnabled = !isUpdating
                    btnReject.alpha = if (isUpdating) 0.65f else 1.0f
                    btnReject.text = if (isUpdating) "Actualizando..." else dangerAction.label
                    btnReject.setOnClickListener {
                        if (requireLoginForGuest("actualizar este pedido")) return@setOnClickListener
                        showOrderCancelOrRejectDialog(
                            linkedOrderId = linkedId,
                            isBuyer = isMe,
                            isPickup = uiState.isPickup
                        )
                    }
                } else {
                    btnReject.visibility = View.GONE
                    btnReject.setOnClickListener(null)
                }
            }

            // Ver Ubicación (vendedor) o Seguimiento (comprador) — solo para Delivery activo
            if (btnLocation != null) {
                if (uiState.showLocationButton && linkedId.isNotEmpty()) {
                    btnLocation.visibility = View.VISIBLE
                    btnLocation.isEnabled = !isUpdating
                    btnLocation.text = uiState.locationButtonText
                    btnLocation.setOnClickListener {
                        if (isMe) {
                            val intent = Intent(this@ChatActivity, OrderTrackingActivity::class.java).apply {
                                putExtra("ORDER_ID", linkedId)
                            }
                            startActivity(intent)
                        } else {
                            openNavigation(effectiveLat, effectiveLng, effectiveAddress)
                        }
                    }
                } else {
                    btnLocation.visibility = View.GONE
                    btnLocation.setOnClickListener(null)
                }
            }
        }

        private fun bindOrderAlertProductPreview(container: LinearLayout, msg: ChatMessage, isMe: Boolean) {
            val linkedId = msg.linkedOrderId.trim()
            val bindTag = linkedId.ifEmpty { msg.id }
            container.tag = bindTag

            val cachedOrder = linkedId.takeIf { it.isNotEmpty() }?.let { orderPreviewCache[it] }
            if (cachedOrder != null && cachedOrder.items.isNotEmpty()) {
                renderOrderPreviewItems(
                    container = container,
                    order = cachedOrder,
                    fallbackPhoto = msg.productPhoto,
                    isMe = isMe
                )
                return
            }

            // Vista previa inmediata si el mensaje ya trae la foto del producto principal
            if (msg.productPhoto.isNotBlank()) {
                renderSingleFallbackPreview(container, msg, isMe)
            } else {
                container.removeAllViews()
                container.visibility = View.GONE
            }

            // Cargar el documento `orders/{linkedOrderId}` (también recupera fotos en pedidos antiguos)
            if (linkedId.isNotEmpty() && orderPreviewInFlight.add(linkedId)) {
                db.collection("orders").document(linkedId).get()
                    .addOnSuccessListener { snap ->
                        val order = snap.toObject(OrderModel::class.java)
                        if (order != null && order.items.isNotEmpty()) {
                            orderPreviewCache[linkedId] = order
                            if (!isFinishing && !isDestroyed) {
                                if (container.tag == bindTag && container.isAttachedToWindow) {
                                    renderOrderPreviewItems(
                                        container = container,
                                        order = order,
                                        fallbackPhoto = msg.productPhoto,
                                        isMe = isMe
                                    )
                                } else {
                                    notifyDataSetChanged()
                                }
                            }
                        }
                    }
                    .addOnCompleteListener {
                        orderPreviewInFlight.remove(linkedId)
                    }
            }
        }

        private fun renderOrderPreviewItems(
            container: LinearLayout,
            order: OrderModel,
            fallbackPhoto: String,
            isMe: Boolean
        ) {
            val ctx = container.context
            val d = ctx.resources.displayMetrics.density
            container.removeAllViews()
            container.visibility = View.VISIBLE

            val boxCard = com.google.android.material.card.MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                radius = 14 * d
                cardElevation = 0f
                setCardBackgroundColor(
                    if (isMe) android.graphics.Color.parseColor("#24FFFFFF")
                    else ContextCompat.getColor(ctx, R.color.slate_50)
                )
                strokeWidth = if (isMe) 0 else (1 * d).toInt()
                if (!isMe) strokeColor = ContextCompat.getColor(ctx, R.color.slate_200)
            }

            val inner = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                val p = (10 * d).toInt()
                setPadding(p, p, p, p)
            }

            val maxVisible = 3
            val visibleItems = order.items.take(maxVisible)
            visibleItems.forEachIndexed { idx, item ->
                val row = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = android.view.Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT
                    ).apply {
                        if (idx > 0) topMargin = (8 * d).toInt()
                    }
                }

                val thumbSize = (50 * d).toInt()
                val thumbCard = com.google.android.material.card.MaterialCardView(ctx).apply {
                    layoutParams = LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                        marginEnd = (10 * d).toInt()
                    }
                    radius = 10 * d
                    cardElevation = 0f
                    setCardBackgroundColor(ContextCompat.getColor(ctx, R.color.white))
                    strokeWidth = (1 * d).toInt()
                    strokeColor = if (isMe) android.graphics.Color.parseColor("#44FFFFFF")
                    else ContextCompat.getColor(ctx, R.color.slate_200)
                }
                val ivThumb = ImageView(ctx).apply {
                    layoutParams = FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT
                    )
                    scaleType = ImageView.ScaleType.CENTER_CROP
                }
                thumbCard.addView(ivThumb)
                com.gomezmart.app.util.OrderProductPhotoHelper.loadOrderItemPhoto(
                    imageView = ivThumb,
                    photoUrl = item.photoUrl,
                    storeId = order.storeId.ifBlank { if (isMe) otherUserId else currentUserId },
                    productId = item.productId,
                    fallbackPhotoUrl = if (idx == 0) fallbackPhoto else null
                )

                val infoCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
                }
                val tvTitle = TextView(ctx).apply {
                    text = item.productName.ifBlank { "Producto" }
                    textSize = 13f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    maxLines = 2
                    ellipsize = android.text.TextUtils.TruncateAt.END
                    setTextColor(
                        if (isMe) ContextCompat.getColor(ctx, R.color.white)
                        else ContextCompat.getColor(ctx, R.color.slate_900)
                    )
                }
                val priceFormatted = com.gomezmart.app.util.CurrencyManager.format(item.price * item.quantity, ctx)
                val tvMeta = TextView(ctx).apply {
                    text = "Cant: x${item.quantity} · $priceFormatted"
                    textSize = 11.5f
                    setTextColor(
                        if (isMe) android.graphics.Color.parseColor("#E2FFFFFF")
                        else ContextCompat.getColor(ctx, R.color.slate_500)
                    )
                }
                infoCol.addView(tvTitle)
                infoCol.addView(tvMeta)

                row.addView(thumbCard)
                row.addView(infoCol)
                inner.addView(row)
            }

            if (order.items.size > maxVisible) {
                val extra = order.items.size - maxVisible
                val tvMore = TextView(ctx).apply {
                    text = "+ $extra producto(s) más en este pedido"
                    textSize = 11f
                    setPadding(0, (6 * d).toInt(), 0, 0)
                    setTextColor(
                        if (isMe) android.graphics.Color.parseColor("#E2FFFFFF")
                        else ContextCompat.getColor(ctx, R.color.purple_600)
                    )
                }
                inner.addView(tvMore)
            }

            val totalVal = order.totalAmount + order.deliveryFee
            if (totalVal > 0.0) {
                val tvTotal = TextView(ctx).apply {
                    val formatted = com.gomezmart.app.util.CurrencyManager.format(totalVal, ctx)
                    text = "Total: $formatted"
                    textSize = 12f
                    setTypeface(typeface, android.graphics.Typeface.BOLD)
                    setPadding(0, (8 * d).toInt(), 0, 0)
                    setTextColor(
                        if (isMe) ContextCompat.getColor(ctx, R.color.white)
                        else ContextCompat.getColor(ctx, R.color.purple_700)
                    )
                }
                inner.addView(tvTotal)
            }

            boxCard.addView(inner)
            container.addView(boxCard)
        }

        private fun renderSingleFallbackPreview(container: LinearLayout, msg: ChatMessage, isMe: Boolean) {
            val ctx = container.context
            val d = ctx.resources.displayMetrics.density
            container.removeAllViews()
            container.visibility = View.VISIBLE

            val boxCard = com.google.android.material.card.MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                )
                radius = 14 * d
                cardElevation = 0f
                setCardBackgroundColor(
                    if (isMe) android.graphics.Color.parseColor("#24FFFFFF")
                    else ContextCompat.getColor(ctx, R.color.slate_50)
                )
            }
            val row = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                val p = (10 * d).toInt()
                setPadding(p, p, p, p)
            }
            val thumbSize = (50 * d).toInt()
            val thumbCard = com.google.android.material.card.MaterialCardView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(thumbSize, thumbSize).apply {
                    marginEnd = (10 * d).toInt()
                }
                radius = 10 * d
                cardElevation = 0f
            }
            val ivThumb = ImageView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
                scaleType = ImageView.ScaleType.CENTER_CROP
            }
            thumbCard.addView(ivThumb)
            com.gomezmart.app.util.OrderProductPhotoHelper.loadOrderItemPhoto(
                imageView = ivThumb,
                photoUrl = msg.productPhoto,
                storeId = msg.productStoreId,
                productId = msg.productId
            )
            val tvInfo = TextView(ctx).apply {
                text = if (msg.productPrice > 0.0) {
                    "Producto del pedido · ${com.gomezmart.app.util.CurrencyManager.format(msg.productPrice, ctx)}"
                } else {
                    "Producto del pedido"
                }
                textSize = 12.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(
                    if (isMe) ContextCompat.getColor(ctx, R.color.white)
                    else ContextCompat.getColor(ctx, R.color.slate_800)
                )
            }
            row.addView(thumbCard)
            row.addView(tvInfo)
            boxCard.addView(row)
            container.addView(boxCard)
        }

        override fun getItemCount() = displayItems.size

        inner class MessageViewHolder(b: ViewBinding) : RecyclerView.ViewHolder(b.root)
        
        inner class ProductViewHolder(b: ViewBinding) : RecyclerView.ViewHolder(b.root) {
            val cardBinding: ItemChatProductCardBinding by lazy {
                ItemChatProductCardBinding.bind(itemView.findViewById(R.id.cardProductCard))
            }
        }

        inner class OrderAlertViewHolder(view: View) : RecyclerView.ViewHolder(view)

        inner class ImageViewHolder(b: ViewBinding) : RecyclerView.ViewHolder(b.root)
        
        inner class DateHeaderViewHolder(v: View) : RecyclerView.ViewHolder(v)

        inner class SeparatorViewHolder(v: View) : RecyclerView.ViewHolder(v)

        inner class TypingIndicatorViewHolder(v: View) : RecyclerView.ViewHolder(v) {
            private val dot1: View = v.findViewById(R.id.viewTypingDot1)
            private val dot2: View = v.findViewById(R.id.viewTypingDot2)
            private val dot3: View = v.findViewById(R.id.viewTypingDot3)
            private var animators: List<Animator> = emptyList()

            fun startAnimation() {
                stopAnimation()
                val bouncePx = -5.5f * itemView.resources.displayMetrics.density
                val dots = listOf(dot1, dot2, dot3)
                val running = mutableListOf<Animator>()
                dots.forEachIndexed { index, dot ->
                    dot.translationY = 0f
                    dot.alpha = 0.45f
                    val moveAnim = ObjectAnimator.ofFloat(dot, View.TRANSLATION_Y, 0f, bouncePx, 0f).apply {
                        duration = 620L
                        startDelay = index * 150L
                        repeatCount = ObjectAnimator.INFINITE
                        repeatMode = ObjectAnimator.RESTART
                        interpolator = AccelerateDecelerateInterpolator()
                    }
                    val alphaAnim = ObjectAnimator.ofFloat(dot, View.ALPHA, 0.4f, 1.0f, 0.4f).apply {
                        duration = 620L
                        startDelay = index * 150L
                        repeatCount = ObjectAnimator.INFINITE
                        repeatMode = ObjectAnimator.RESTART
                        interpolator = AccelerateDecelerateInterpolator()
                    }
                    val set = AnimatorSet().apply {
                        playTogether(moveAnim, alphaAnim)
                        start()
                    }
                    running.add(set)
                }
                animators = running
            }

            fun stopAnimation() {
                animators.forEach { it.cancel() }
                animators = emptyList()
                dot1.translationY = 0f
                dot2.translationY = 0f
                dot3.translationY = 0f
                dot1.alpha = 0.6f
                dot2.alpha = 0.6f
                dot3.alpha = 0.6f
            }
        }
    }

    private fun startProductOrderFlow(msg: ChatMessage) {
        if (requireLoginForGuest("realizar pedidos")) return
        val options = arrayOf("A domicilio 🛵")
        AlertDialog.Builder(this)
            .setTitle("Realizar pedido de ${msg.message}")
            .setItems(options) { _, _ ->
                showLocationSelection(msg)
            }
            .show()
    }

    private fun showLocationSelection(msg: ChatMessage) {
        val locOptions = arrayOf("Ubicación actual 📍", "Ubicación registrada 🏠", "Nueva ubicación 🗺️")
        AlertDialog.Builder(this)
            .setTitle("¿A dónde enviamos tu pedido?")
            .setItems(locOptions) { _, which ->
                when (which) {
                    0 -> useCurrentLocationForOrder(msg)
                    1 -> showRegisteredLocations(msg)
                    2 -> openMapToSelectLocation(msg)
                }
            }
            .show()
    }

    private fun useCurrentLocationForOrder(msg: ChatMessage) {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.ACCESS_FINE_LOCATION), 202)
            return
        }
        
        LocationServices.getFusedLocationProviderClient(this).lastLocation.addOnSuccessListener { loc ->
            if (loc != null) {
                createOrderFromChat(msg, loc.latitude, loc.longitude, "Ubicación actual")
            } else {
                Toast.makeText(this, "No se pudo obtener tu ubicación", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showRegisteredLocations(msg: ChatMessage) {
        val myUid = auth.currentUser?.uid ?: return
        lifecycleScope.launch {
            try {
                val locsSnap = db.collection("users").document(myUid).collection("locations").get().await()
                if (locsSnap.isEmpty) {
                    Toast.makeText(this@ChatActivity, "No tienes ubicaciones registradas", Toast.LENGTH_SHORT).show()
                    return@launch
                }
                
                val names = locsSnap.documents.map { it.getString("name") ?: "Ubicación" }.toTypedArray()
                AlertDialog.Builder(this@ChatActivity)
                    .setTitle("Tus ubicaciones")
                    .setItems(names) { _, which ->
                        val doc = locsSnap.documents[which]
                        createOrderFromChat(msg, doc.getDouble("lat") ?: 0.0, doc.getDouble("lng") ?: 0.0, names[which])
                    }
                    .show()
            } catch (e: Exception) {}
        }
    }

    private fun openMapToSelectLocation(msg: ChatMessage) {
        // Por ahora, usamos un selector de dirección simple o abrimos la actividad de mapa si existe
        val intent = Intent(this, BusinessMapSelectorActivity::class.java)
        // Necesitaríamos onActivityResult, pero vamos a simplificar por ahora con un Address Input
        val et = EditText(this).apply { hint = "Ingresa la dirección de entrega" }
        AlertDialog.Builder(this)
            .setTitle("Nueva ubicación")
            .setView(et)
            .setPositiveButton("Pedir") { _, _ ->
                val addr = et.text.toString().trim()
                if (addr.isNotEmpty()) createOrderFromChat(msg, 0.0, 0.0, addr)
            }
            .setNegativeButton("Cancelar", null)
            .show()
    }

    private fun createOrderFromChat(msg: ChatMessage, lat: Double, lng: Double, address: String) {
        val myUid = auth.currentUser?.uid ?: return
        val storeId = msg.senderId // El que envió el producto es la tienda
        
        lifecycleScope.launch {
            try {
                val myName = getSharedPreferences("AppPrefs", MODE_PRIVATE).getString("user_full_name", "Comprador") ?: "Comprador"
                val orderId = UUID.randomUUID().toString()
                
                val item = CartItem(
                    productId = msg.productId,
                    productName = msg.message,
                    price = msg.productPrice,
                    quantity = 1,
                    category = msg.productCategory,
                    photoUrl = msg.productPhoto.takeIf { it.isNotBlank() }
                )

                val order = OrderModel(
                    id = orderId,
                    buyerId = myUid,
                    buyerName = myName,
                    storeId = storeId,
                    items = listOf(item),
                    totalAmount = msg.productPrice,
                    status = "PENDING",
                    timestamp = FieldValue.serverTimestamp(),
                    deliveryAddress = address,
                    deliveryLat = lat,
                    deliveryLng = lng
                )

                db.collection("orders").document(orderId).set(order).await()
                
                // Avisar al vendedor en el chat
                if (isDirectChat) {
                    ChatRelayManager.sendDirectMessage(
                        context = this@ChatActivity,
                        chatId = this@ChatActivity.orderId,
                        otherUid = storeId,
                        otherName = otherUserName,
                        messageText = "¡He realizado un pedido de ${msg.message}! 🛵 Destino: $address",
                        messageType = "ORDER_ALERT",
                        productId = msg.productId,
                        productPhoto = msg.productPhoto,
                        productPrice = msg.productPrice,
                        productCategory = msg.productCategory,
                        productStoreId = storeId,
                        linkedOrderId = orderId,
                        deliveryLat = lat,
                        deliveryLng = lng,
                        deliveryAddress = address,
                        pushType = "order"
                    )
                } else {
                    val reply = ChatMessage(
                        id = UUID.randomUUID().toString(),
                        senderId = myUid,
                        message = "¡He realizado un pedido de ${msg.message}! 🛵 Destino: $address",
                        timestamp = FieldValue.serverTimestamp(),
                        type = "ORDER_ALERT",
                        productId = msg.productId,
                        productPhoto = msg.productPhoto,
                        productPrice = msg.productPrice,
                        productCategory = msg.productCategory,
                        productStoreId = storeId,
                        linkedOrderId = orderId,
                        deliveryLat = lat,
                        deliveryLng = lng,
                        deliveryAddress = address
                    )
                    db.collection("orders").document(this@ChatActivity.orderId).collection("messages").document(reply.id).set(reply)
                }

                Toast.makeText(this@ChatActivity, "Pedido realizado con éxito ✅", Toast.LENGTH_LONG).show()
                
            } catch (e: Exception) {
                if (e is kotlinx.coroutines.CancellationException) throw e
                val code = (e as? com.google.firebase.firestore.FirebaseFirestoreException)?.code?.name
                if (com.gomezmart.app.util.OrderErrorMessages.shouldReport(code)) {
                    com.gomezmart.app.util.ErrorReporter.report("OrderChat", e, "No se pudo crear el pedido desde el chat ($code)")
                }
                Toast.makeText(this@ChatActivity, "No se pudo crear el pedido. Inténtalo de nuevo.", Toast.LENGTH_LONG).show()
            }
        }
    }

    private fun applyOtherHeaderPlanVisuals() {
        val isSpecial = isSystemChat || otherUserId == "AI_ASSISTANT" || otherUserId == "SYSTEM_NOTIFICATIONS"
        if (isSpecial) {
            binding.viewChatHeaderGoldRing.visibility = View.GONE
            binding.ivChatHeaderVerified.visibility = View.GONE
            binding.tvChatHeaderPlanBadge.visibility = View.GONE
            return
        }
        val isInactive = otherAccountStatusCurrent == "DELETED" || otherAccountStatusCurrent == "MERGED"
        com.gomezmart.app.util.UserPlanVisualHelper.applyAvatarRing(
            avatarCard = binding.cardChatHeaderAvatar,
            planTier = otherPlanTier,
            size = com.gomezmart.app.util.UserPlanVisualHelper.AvatarSize.LIST_COMPACT,
            isInactiveAccount = isInactive,
            outerGoldRingView = binding.viewChatHeaderGoldRing
        )
        com.gomezmart.app.util.UserPlanVisualHelper.applyPlanBadge(
            badgeView = binding.tvChatHeaderPlanBadge,
            planTier = if (isInactive) com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL else otherPlanTier,
            compact = true
        )
        com.gomezmart.app.util.UserPlanVisualHelper.applyVerifiedBadge(
            verifiedIcon = binding.ivChatHeaderVerified,
            isOfficiallyVerified = !isInactive && otherIsVerified
        )
    }

    private fun showUserProfilePreviewDialog() {
        if (requireLoginForGuest("ver los datos de los usuarios")) return
        if (otherUserId.isEmpty()) return

        val currentPhoto = intent.getStringExtra("OTHER_USER_PHOTO") ?: ""
        val currentTitle = intent.getStringExtra("OTHER_USER_TITLE") ?: ""
        val currentUsername = intent.getStringExtra("OTHER_USER_USERNAME") ?: ""
        val otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: ""

        com.gomezmart.app.util.UserProfileSheetHelper.show(
            activity = this,
            input = com.gomezmart.app.util.UserProfileSheetHelper.ProfileInput(
                uid = otherUserId,
                displayName = otherUserName,
                username = currentUsername.takeIf { it.isNotBlank() },
                photoUrl = currentPhoto.takeIf { it.isNotBlank() },
                businessTitle = currentTitle.takeIf { it.isNotBlank() },
                businessLogoUrl = otherBizLogo.takeIf { it.isNotBlank() },
                isVerified = otherIsVerified,
                initialPlanTier = otherPlanTier,
                mode = com.gomezmart.app.util.UserProfileSheetHelper.Mode.CHAT_INFO,
                chatId = orderId,
                isDirectChat = isDirectChat,
                isSystemChat = isSystemChat
            ),
            callbacks = com.gomezmart.app.util.UserProfileSheetHelper.Callbacks(
                onOpenPublishedStore = { _, _, _, _ ->
                    fetchAndOpenStoreProfile(otherUserId)
                },
                onDeleteChat = {
                    if (!requireLoginForGuest("eliminar este chat")) {
                        executeChatDeletionProcess()
                    }
                },
                onUserBlocked = {
                    finish()
                }
            )
        )
    }

    private fun fetchAndOpenStoreProfile(targetUserId: String) {
        if (targetUserId.isEmpty()) return

        lifecycleScope.launch {
            try {
                val userRoot = runCatching {
                    db.collection("users").document(targetUserId).get().await()
                }.getOrNull()
                val preferredType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(
                    userRoot?.getString("primaryBusinessType")
                )

                val allSettings = com.gomezmart.app.util.StoreSettingsAccess.visibleSettings(db, targetUserId)
                    .get().await()

                val publishedStores = allSettings.documents.mapNotNull { doc ->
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
                    Pair(bType, sName)
                }

                val primaryStore = publishedStores.firstOrNull { it.first == preferredType }
                    ?: publishedStores.firstOrNull { it.first == "HOTEL" }
                    ?: publishedStores.firstOrNull { it.first == "PRODUCTS" }
                    ?: publishedStores.firstOrNull { it.first == "LOANS" }

                if (primaryStore != null) {
                    val intent = Intent(this@ChatActivity, StoreProfileActivity::class.java).apply {
                        putExtra("STORE_ID", targetUserId)
                        putExtra("STORE_NAME", primaryStore.second)
                        putExtra("FORCE_RUBRO", primaryStore.first)
                    }
                    startActivityWithFade(intent)
                    return@launch
                }

                Toast.makeText(
                    this@ChatActivity,
                    "Este usuario no tiene una tienda publicada en este momento",
                    Toast.LENGTH_SHORT
                ).show()
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity, "No se pudo cargar la tienda", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun executeChatDeletionProcess() {
        val progressDialog = AlertDialog.Builder(this)
            .setTitle("Eliminando chat... ⏳")
            .setMessage("Borrando mensajes y fotos de este teléfono y de tu copia en la nube. Por favor espera.")
            .setCancelable(false)
            .create()

        progressDialog.show()

        lifecycleScope.launch {
            try {
                if (isDirectChat) {
                    withContext(Dispatchers.IO) {
                        ChatRelayManager.deleteChatLocally(this@ChatActivity, orderId)
                    }
                    lastClearedAt = System.currentTimeMillis()
                    refreshMessagesWithCurrentFilter()
                    progressDialog.dismiss()
                    Toast.makeText(this@ChatActivity, "Chat eliminado 🗑️", Toast.LENGTH_SHORT).show()
                    finish()
                    return@launch
                }

                val messagesRef = db.collection("orders").document(orderId).collection("messages")
                val snapshot = messagesRef.get().await()
                val batch = db.batch()
                for (doc in snapshot.documents) {
                    batch.delete(doc.reference)
                }
                batch.commit().await()

                db.collection("orders").document(orderId)
                    .update("lastMessage", "Historial eliminado", "lastMessageTime", FieldValue.serverTimestamp())
                    .await()

                withContext(Dispatchers.IO) {
                    val filesDir = getExternalFilesDir(null)
                    filesDir?.listFiles()?.forEach {
                        if (it.name.startsWith("chat_")) {
                            it.delete()
                        }
                    }
                }

                lastClearedAt = System.currentTimeMillis()
                refreshMessagesWithCurrentFilter()

                progressDialog.dismiss()
                Toast.makeText(this@ChatActivity, "Chat eliminado con éxito 🗑️", Toast.LENGTH_SHORT).show()
                finish()

            } catch (e: Exception) {
                progressDialog.dismiss()
                Toast.makeText(this@ChatActivity, "Error al eliminar el chat: ${e.message}", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun executeBlockUserProcess() {
        val myUid = auth.currentUser?.uid ?: return
        if (otherUserId.isEmpty()) return

        lifecycleScope.launch {
            try {
                db.collection("users").document(myUid)
                    .collection("blocked_users").document(otherUserId)
                    .set(mapOf(
                        "blockedAt" to FieldValue.serverTimestamp(),
                        "userName" to otherUserName
                    )).await()

                Toast.makeText(this@ChatActivity, "Usuario $otherUserName bloqueado 🚫", Toast.LENGTH_SHORT).show()
                finish()
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity, "Error al bloquear usuario", Toast.LENGTH_SHORT).show()
            }
        }
    }

    private fun showFullScreenImageDialog(imageUrl: String) {
        if (imageUrl.isEmpty()) return
        val dialog = Dialog(this, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = layoutInflater.inflate(R.layout.dialog_full_screen_image, null)
        dialog.setContentView(view)

        val ivFull = view.findViewById<ImageView>(R.id.ivFullScreenPhoto)
        val pbFull = view.findViewById<ProgressBar>(R.id.pbFullScreenPhoto)
        val btnClose = view.findViewById<View>(R.id.btnCloseFullScreenPhoto)

        val source: Any = if (imageUrl.startsWith("/")) File(imageUrl) else imageUrl
        Glide.with(this)
            .load(source)
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(e: GlideException?, model: Any?, target: Target<Drawable>, isFirstResource: Boolean): Boolean {
                    pbFull.visibility = View.GONE
                    return false
                }

                override fun onResourceReady(resource: Drawable, model: Any, target: Target<Drawable>?, dataSource: DataSource, isFirstResource: Boolean): Boolean {
                    pbFull.visibility = View.GONE
                    return false
                }
            })
            .into(ivFull)

        btnClose.setOnClickListener { dialog.dismiss() }
        view.setOnClickListener { dialog.dismiss() }

        dialog.show()
    }

    inner class SharedPhotosAdapter(
        private val urls: List<String>,
        private val onPhotoClick: (String) -> Unit
    ) : RecyclerView.Adapter<SharedPhotosAdapter.ViewHolder>() {

        inner class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val iv: ImageView = view.findViewById(R.id.ivChatMessageImage)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = layoutInflater.inflate(R.layout.item_chat_image, parent, false)
            v.layoutParams = ViewGroup.LayoutParams(
                (100 * resources.displayMetrics.density).toInt(),
                (100 * resources.displayMetrics.density).toInt()
            )
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val url = urls[position]
            Glide.with(holder.itemView.context)
                .load(url)
                .apply(GlideHelper.getOptions(holder.itemView.context))
                .circleCrop()
                .into(holder.iv)

            holder.itemView.setOnClickListener { onPhotoClick(url) }
        }

        override fun getItemCount() = urls.size
    }

    // ==================== FUNCIONES ESTILO WHATSAPP ====================
    // Reaccionar, Responder, Editar y Reenviar mensajes

    private fun canInteractWithMessages(): Boolean {
        return !isSystemChat &&
            otherUserId != "AI_ASSISTANT" &&
            otherUserId != "SYSTEM_NOTIFICATIONS" &&
            otherAccountStatusCurrent != "DELETED" &&
            otherAccountStatusCurrent != "MERGED"
    }

    private fun canSendInThisChat(): Boolean {
        return canInteractWithMessages() && chatRequestStatus != "REJECTED"
    }

    private fun resolveSenderDisplayName(msg: ChatMessage): String {
        val myUid = auth.currentUser?.uid.orEmpty()
        return if (msg.senderId == myUid) "Tú" else otherUserName.ifBlank { "Usuario" }
    }

    private fun startReplyTo(msg: ChatMessage) {
        if (!canSendInThisChat()) return
        editingMessage = null
        replyingToMessage = msg

        binding.layoutComposeContextBar.visibility = View.VISIBLE
        binding.viewComposeContextDivider.visibility = View.VISIBLE
        binding.viewComposeContextAccent.backgroundTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
        binding.tvComposeContextTitle.text = "Respondiendo a ${resolveSenderDisplayName(msg)}"
        binding.tvComposeContextTitle.setTextColor(ContextCompat.getColor(this, R.color.purple_700))
        binding.tvComposeContextSnippet.text = ChatMessageReactionsHelper.buildMessageSnippet(msg.type, msg.message)

        binding.btnSendMessage.setImageResource(android.R.drawable.ic_menu_send)
        binding.btnSendMessage.imageTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
        checkUserRoleForSharing()

        focusMessageInput()
    }

    private fun startEditMessage(msg: ChatMessage) {
        if (!canSendInThisChat()) return
        val myUid = auth.currentUser?.uid.orEmpty()
        if (msg.senderId != myUid || msg.type != "TEXT") return

        replyingToMessage = null
        editingMessage = msg

        binding.layoutComposeContextBar.visibility = View.VISIBLE
        binding.viewComposeContextDivider.visibility = View.VISIBLE
        binding.viewComposeContextAccent.backgroundTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.emerald_600))
        binding.tvComposeContextTitle.text = "Editando mensaje"
        binding.tvComposeContextTitle.setTextColor(ContextCompat.getColor(this, R.color.emerald_700))
        binding.tvComposeContextSnippet.text = msg.message

        binding.etChatMessage.setText(msg.message)
        binding.etChatMessage.setSelection(msg.message.length)
        binding.btnSendMessage.setImageResource(R.drawable.ic_check_circle_24)
        binding.btnSendMessage.imageTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.emerald_600))
        binding.btnShareOptions.visibility = View.GONE

        focusMessageInput()
    }

    private fun clearComposeContext() {
        val wasEditing = editingMessage != null
        replyingToMessage = null
        editingMessage = null
        binding.layoutComposeContextBar.visibility = View.GONE
        binding.viewComposeContextDivider.visibility = View.GONE
        binding.btnSendMessage.setImageResource(android.R.drawable.ic_menu_send)
        binding.btnSendMessage.imageTintList =
            android.content.res.ColorStateList.valueOf(ContextCompat.getColor(this, R.color.purple_600))
        checkUserRoleForSharing()
        if (wasEditing) {
            binding.etChatMessage.setText("")
        }
    }

    private fun focusMessageInput() {
        binding.etChatMessage.requestFocus()
        binding.etChatMessage.post {
            try {
                val imm = getSystemService(Context.INPUT_METHOD_SERVICE) as? InputMethodManager
                imm?.showSoftInput(binding.etChatMessage, InputMethodManager.SHOW_IMPLICIT)
            } catch (_: Exception) {
            }
        }
    }

    private fun scrollToAndHighlightMessage(targetMessageId: String) {
        if (!::adapter.isInitialized || targetMessageId.isBlank()) return
        val pos = adapter.findAdapterPositionByMessageId(targetMessageId)
        if (pos == -1) {
            Toast.makeText(this, "El mensaje original ya no está en este historial", Toast.LENGTH_SHORT).show()
            return
        }
        highlightedMessageId = targetMessageId
        binding.rvChatMessages.smoothScrollToPosition(pos)
        binding.rvChatMessages.postDelayed({
            if (!isFinishing && !isDestroyed && ::adapter.isInitialized) {
                adapter.notifyItemChanged(pos)
            }
        }, 260L)
    }

    private fun setupMessageSelectionControls() {
        selectionBackCallback = object : androidx.activity.OnBackPressedCallback(false) {
            override fun handleOnBackPressed() {
                clearMessageSelection()
            }
        }
        onBackPressedDispatcher.addCallback(this, selectionBackCallback)

        binding.btnSelectionClose.setOnClickListener {
            clearMessageSelection()
        }

        binding.btnSelectionReply.setOnClickListener {
            val msg = selectedMessage ?: return@setOnClickListener
            clearMessageSelection()
            startReplyTo(msg)
        }

        binding.btnSelectionEdit.setOnClickListener {
            val msg = selectedMessage ?: return@setOnClickListener
            clearMessageSelection()
            startEditMessage(msg)
        }

        binding.btnSelectionCopy.setOnClickListener {
            val msg = selectedMessage ?: return@setOnClickListener
            clearMessageSelection()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as? ClipboardManager
            clipboard?.setPrimaryClip(ClipData.newPlainText("Mensaje", msg.message))
            Toast.makeText(this, "Texto copiado", Toast.LENGTH_SHORT).show()
        }

        binding.btnSelectionForward.setOnClickListener {
            val msg = selectedMessage ?: return@setOnClickListener
            clearMessageSelection()
            showForwardMessageSheet(msg)
        }
    }

    private fun selectMessageForActions(msg: ChatMessage, anchorView: View) {
        val myUid = auth.currentUser?.uid.orEmpty()
        val canReactOrReply = canSendInThisChat() && msg.deliveryStatus != "FAILED"
        val canEdit = canReactOrReply && msg.senderId == myUid && msg.type == "TEXT"
        val canCopy = msg.type != "IMAGE" && msg.message.isNotBlank()
        val canForward = !isSystemChat && msg.deliveryStatus != "UPLOADING" && msg.deliveryStatus != "FAILED"

        if (!canReactOrReply && !canCopy && !canForward) return

        // Si se mantiene presionado el mismo mensaje ya seleccionado, deseleccionar
        if (selectedMessageId == msg.id) {
            clearMessageSelection()
            return
        }

        selectedMessageId = msg.id
        selectedMessage = msg
        selectionBackCallback.isEnabled = true

        // 1. Mostrar barra contextual superior estilo WhatsApp
        binding.tvSelectionCount.text = "1"
        binding.btnSelectionReply.visibility = if (canReactOrReply) View.VISIBLE else View.GONE
        binding.btnSelectionEdit.visibility = if (canEdit) View.VISIBLE else View.GONE
        binding.btnSelectionCopy.visibility = if (canCopy) View.VISIBLE else View.GONE
        binding.btnSelectionForward.visibility = if (canForward) View.VISIBLE else View.GONE

        if (binding.layoutChatSelectionBar.visibility != View.VISIBLE) {
            binding.layoutChatSelectionBar.alpha = 0f
            binding.layoutChatSelectionBar.visibility = View.VISIBLE
            binding.layoutChatSelectionBar.animate()
                .alpha(1f)
                .setDuration(150L)
                .start()
        }

        // 2. Resaltar el mensaje seleccionado en sitio
        adapter.notifyDataSetChanged()

        // 3. Mostrar píldora flotante de reacciones rápidas sobre el mensaje seleccionado
        if (canReactOrReply) {
            showFloatingReactionBar(msg, anchorView)
        } else {
            binding.cardFloatingReactionBar.visibility = View.GONE
        }
    }

    private fun showFloatingReactionBar(msg: ChatMessage, anchorView: View) {
        val myUid = auth.currentUser?.uid.orEmpty()
        val myReaction = msg.reactions[myUid].orEmpty()
        val density = resources.displayMetrics.density
        val emojiSizePx = (40 * density).toInt()

        fun createEmojiButton(emoji: String, weighted: Boolean = false): TextView {
            val isSelected = emoji == myReaction
            return TextView(this).apply {
                text = emoji
                textSize = 22f
                gravity = android.view.Gravity.CENTER
                layoutParams = if (weighted) {
                    LinearLayout.LayoutParams(0, emojiSizePx, 1f)
                } else {
                    LinearLayout.LayoutParams(emojiSizePx, emojiSizePx)
                }
                if (isSelected) {
                    setBackgroundResource(R.drawable.bg_circle_surface)
                    backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#DDD6FE"))
                } else {
                    val typed = android.util.TypedValue()
                    context.theme.resolveAttribute(android.R.attr.selectableItemBackgroundBorderless, typed, true)
                    setBackgroundResource(typed.resourceId)
                }
                setOnClickListener {
                    clearMessageSelection()
                    toggleReactionOnMessage(msg, emoji)
                }
            }
        }

        binding.layoutFloatingQuickEmojis.removeAllViews()
        binding.layoutFloatingExtraEmojis.removeAllViews()
        binding.layoutFloatingExtraEmojis.visibility = View.GONE

        ChatMessageReactionsHelper.QUICK_REACTIONS.forEach { emoji ->
            binding.layoutFloatingQuickEmojis.addView(createEmojiButton(emoji, weighted = false))
        }

        // Botón "+" para expandir más emojis directamente en la píldora flotante
        val btnExpand = ImageView(this).apply {
            setImageResource(R.drawable.ic_add_rounded_24)
            imageTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#6D28D9"))
            setBackgroundResource(R.drawable.bg_circle_surface)
            backgroundTintList = android.content.res.ColorStateList.valueOf(Color.parseColor("#EDE9FE"))
            val pad = (7 * density).toInt()
            setPadding(pad, pad, pad, pad)
            val size = (32 * density).toInt()
            layoutParams = LinearLayout.LayoutParams(size, size).apply {
                marginStart = (4 * density).toInt()
            }
            contentDescription = "Más reacciones"
            setOnClickListener {
                val isVisible = binding.layoutFloatingExtraEmojis.visibility == View.VISIBLE
                binding.layoutFloatingExtraEmojis.visibility = if (isVisible) View.GONE else View.VISIBLE
                animate().rotation(if (isVisible) 0f else 45f).setDuration(150L).start()
                binding.cardFloatingReactionBar.post {
                    positionFloatingReactionBar(resolveCurrentBubble(msg.id) ?: anchorView)
                }
            }
        }
        binding.layoutFloatingQuickEmojis.addView(btnExpand)

        ChatMessageReactionsHelper.EXTRA_REACTIONS.chunked(6).forEach { rowEmojis ->
            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (3 * density).toInt() }
            }
            rowEmojis.forEach { emoji ->
                row.addView(createEmojiButton(emoji, weighted = true))
            }
            binding.layoutFloatingExtraEmojis.addView(row)
        }

        val bar = binding.cardFloatingReactionBar
        bar.animate().cancel()
        bar.alpha = 0f
        bar.scaleX = 0.88f
        bar.scaleY = 0.88f
        bar.visibility = View.VISIBLE
        // La selección re-vincula la lista (notifyDataSetChanged): la vista tocada puede haberse
        // reciclado o movido. Se espera al siguiente layout y se busca la burbuja ACTUAL del mensaje.
        val targetId = msg.id
        binding.rvChatMessages.post {
            if (selectedMessageId != targetId || bar.visibility != View.VISIBLE) return@post
            positionFloatingReactionBar(resolveCurrentBubble(targetId) ?: anchorView)
            bar.animate()
                .alpha(1f)
                .scaleX(1f)
                .scaleY(1f)
                .setDuration(160L)
                .setInterpolator(android.view.animation.OvershootInterpolator(1.1f))
                .start()
        }
    }

    /** Burbuja visible del mensaje [messageId] tras el último layout de la lista. */
    private fun resolveCurrentBubble(messageId: String): View? {
        if (!::adapter.isInitialized) return null
        val pos = adapter.positionOfMessage(messageId)
        if (pos < 0) return null
        val holder = binding.rvChatMessages.findViewHolderForAdapterPosition(pos) ?: return null
        return holder.itemView.findViewById<View>(R.id.cardMessageBubble) ?: holder.itemView
    }

    private fun positionFloatingReactionBar(anchorView: View) {
        val bar = binding.cardFloatingReactionBar
        if (bar.visibility != View.VISIBLE) return

        val density = resources.displayMetrics.density
        val gapPx = 10f * density
        val minTop = binding.appBarChat.bottom.toFloat() + (8f * density)

        bar.measure(
            View.MeasureSpec.makeMeasureSpec(binding.root.width, View.MeasureSpec.AT_MOST),
            View.MeasureSpec.makeMeasureSpec(binding.root.height, View.MeasureSpec.AT_MOST)
        )
        // Altura medida AHORA: bar.height guarda la del último layout (p. ej. con el panel de más
        // emojis abierto) y dejaba la barra muy por encima del mensaje.
        val barHeight = bar.measuredHeight.toFloat()
        val maxTop = (binding.layoutChatInput.top.toFloat() - barHeight - (8f * density)).coerceAtLeast(minTop)

        if (!anchorView.isAttachedToWindow) {
            bar.translationY = minTop - bar.top
            return
        }

        // Coordenadas en el padre REAL de la barra (no en la raíz): con insets/edge-to-edge el padre
        // puede estar desplazado y la barra quedaba muy por encima del mensaje.
        val parentView = (bar.parent as? View) ?: binding.root
        val parentLoc = IntArray(2)
        val anchorLoc = IntArray(2)
        parentView.getLocationInWindow(parentLoc)
        anchorView.getLocationInWindow(anchorLoc)

        val anchorTop = (anchorLoc[1] - parentLoc[1]).toFloat()
        val anchorBottom = anchorTop + anchorView.height.toFloat()

        val preferredAbove = anchorTop - barHeight - gapPx
        val preferredBelow = anchorBottom + gapPx
        val targetY = when {
            preferredAbove >= minTop -> preferredAbove.coerceAtMost(maxTop)
            preferredBelow <= maxTop -> preferredBelow.coerceAtLeast(minTop)
            else -> minTop
        }
        // translationY se suma a la posición de layout de la barra (top + margen).
        bar.translationY = targetY - bar.top
    }

    private fun clearMessageSelection() {
        if (selectedMessageId == null && binding.layoutChatSelectionBar.visibility != View.VISIBLE) return
        selectedMessageId = null
        selectedMessage = null
        if (this::selectionBackCallback.isInitialized) {
            selectionBackCallback.isEnabled = false
        }

        binding.layoutChatSelectionBar.animate().cancel()
        binding.layoutChatSelectionBar.visibility = View.GONE

        binding.cardFloatingReactionBar.animate().cancel()
        binding.cardFloatingReactionBar.visibility = View.GONE
        binding.layoutFloatingExtraEmojis.visibility = View.GONE

        if (this::adapter.isInitialized) {
            adapter.notifyDataSetChanged()
        }
    }

    private fun toggleReactionOnMessage(msg: ChatMessage, emoji: String) {
        if (requireLoginForGuest("reaccionar a mensajes")) return
        val myUid = auth.currentUser?.uid ?: return

        if (isDirectChat) {
            lifecycleScope.launch(Dispatchers.IO) {
                ChatRelayManager.sendMessageReaction(
                    context = this@ChatActivity,
                    chatId = orderId,
                    otherUid = otherUserId,
                    targetMessageId = msg.id,
                    emoji = emoji
                )
            }
            return
        }

        // Reacciones en chats vinculados a pedidos
        val existing = msg.reactions[myUid].orEmpty()
        val updateValue: Any = if (existing == emoji) FieldValue.delete() else emoji
        db.collection("orders").document(orderId).collection("messages").document(msg.id)
            .update("reactions.$myUid", updateValue)
            .addOnFailureListener {
                Toast.makeText(this, "No se pudo actualizar la reacción", Toast.LENGTH_SHORT).show()
            }
    }

    private fun showReactionDetailsSheet(msg: ChatMessage) {
        if (msg.reactions.isEmpty()) return
        val myUid = auth.currentUser?.uid.orEmpty()
        val density = resources.displayMetrics.density

        val dialog = BottomSheetDialog(this)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundResource(R.drawable.bg_top_rounded_white)
            setPadding(0, (10 * density).toInt(), 0, (20 * density).toInt())
        }

        val handle = View(this).apply {
            setBackgroundResource(R.drawable.bg_bottom_sheet_handle)
            layoutParams = LinearLayout.LayoutParams((40 * density).toInt(), (4 * density).toInt()).apply {
                gravity = android.view.Gravity.CENTER_HORIZONTAL
                bottomMargin = (14 * density).toInt()
            }
        }
        root.addView(handle)

        val countLabel = if (msg.reactions.size == 1) "1 reacción" else "${msg.reactions.size} reacciones"
        val tvTitle = TextView(this).apply {
            text = countLabel
            textSize = 17f
            setTypeface(typeface, android.graphics.Typeface.BOLD)
            setTextColor(Color.parseColor("#0F172A"))
            setPadding((20 * density).toInt(), 0, (20 * density).toInt(), (12 * density).toInt())
        }
        root.addView(tvTitle)

        // Mostrar primero la propia reacción si existe
        val sortedEntries = msg.reactions.entries.sortedByDescending { it.key == myUid }
        sortedEntries.forEach { (uid, emoji) ->
            val isMine = uid == myUid
            val card = com.google.android.material.card.MaterialCardView(this).apply {
                radius = 14 * density
                cardElevation = 0f
                setCardBackgroundColor(if (isMine) Color.parseColor("#FAF5FF") else Color.parseColor("#F8FAFC"))
                strokeWidth = (1 * density).toInt()
                strokeColor = if (isMine) Color.parseColor("#E9D5FF") else Color.parseColor("#E2E8F0")
                layoutParams = LinearLayout.LayoutParams(
                    LinearLayout.LayoutParams.MATCH_PARENT,
                    LinearLayout.LayoutParams.WRAP_CONTENT
                ).apply {
                    marginStart = (16 * density).toInt()
                    marginEnd = (16 * density).toInt()
                    bottomMargin = (8 * density).toInt()
                }
                if (isMine && canSendInThisChat()) {
                    isClickable = true
                    isFocusable = true
                    setOnClickListener {
                        dialog.dismiss()
                        toggleReactionOnMessage(msg, emoji)
                    }
                }
            }

            val row = LinearLayout(this).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = android.view.Gravity.CENTER_VERTICAL
                setPadding((14 * density).toInt(), (12 * density).toInt(), (14 * density).toInt(), (12 * density).toInt())
            }

            val textCol = LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                layoutParams = LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f)
            }
            val tvName = TextView(this).apply {
                text = if (isMine) "Tú" else otherUserName.ifBlank { "Usuario" }
                textSize = 14.5f
                setTypeface(typeface, android.graphics.Typeface.BOLD)
                setTextColor(Color.parseColor("#0F172A"))
            }
            textCol.addView(tvName)

            if (isMine && canSendInThisChat()) {
                val tvHint = TextView(this).apply {
                    text = "Toca para quitar tu reacción"
                    textSize = 12f
                    setTextColor(Color.parseColor("#64748B"))
                }
                textCol.addView(tvHint)
            }

            val tvEmoji = TextView(this).apply {
                text = emoji
                textSize = 24f
            }

            row.addView(textCol)
            row.addView(tvEmoji)
            card.addView(row)
            root.addView(card)
        }

        dialog.setContentView(root)
        dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)
        dialog.show()
    }

    private fun showForwardMessageSheet(msg: ChatMessage) {
        if (requireLoginForGuest("reenviar mensajes")) return
        val myUid = auth.currentUser?.uid ?: return

        val dialog = BottomSheetDialog(this)
        val sheetBinding = BottomSheetForwardChatPickerBinding.inflate(layoutInflater)
        dialog.setContentView(sheetBinding.root)
        dialog.window?.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            ?.setBackgroundColor(Color.TRANSPARENT)

        sheetBinding.tvForwardPreview.text =
            ChatMessageReactionsHelper.buildMessageSnippet(msg.type, msg.message)
        sheetBinding.btnCloseForwardSheet.setOnClickListener { dialog.dismiss() }

        val selectedChatIds = LinkedHashSet<String>()
        var allTargets = listOf<LocalChatEntity>()

        fun updateSelectionUi() {
            val count = selectedChatIds.size
            sheetBinding.btnConfirmForward.isEnabled = count > 0
            sheetBinding.tvForwardSelectedSummary.text = when (count) {
                0 -> "Selecciona uno o más chats"
                1 -> "1 chat seleccionado"
                else -> "$count chats seleccionados"
            }
            sheetBinding.btnConfirmForward.text = if (count > 1) "Reenviar ($count)" else "Reenviar"
        }

        val forwardAdapter = ForwardTargetAdapter(selectedChatIds) { chat ->
            if (!selectedChatIds.add(chat.chatId)) {
                selectedChatIds.remove(chat.chatId)
            }
            updateSelectionUi()
        }

        sheetBinding.rvForwardTargets.layoutManager = LinearLayoutManager(this)
        sheetBinding.rvForwardTargets.adapter = forwardAdapter

        fun applyFilter(query: String) {
            val q = query.trim().lowercase(Locale.getDefault())
            val filtered = if (q.isEmpty()) {
                allTargets
            } else {
                allTargets.filter { chat ->
                    chat.otherName.lowercase(Locale.getDefault()).contains(q) ||
                        chat.otherTitle.lowercase(Locale.getDefault()).contains(q) ||
                        chat.otherUsername.lowercase(Locale.getDefault()).contains(q)
                }
            }
            forwardAdapter.submitList(filtered)
            val isEmpty = filtered.isEmpty()
            sheetBinding.rvForwardTargets.visibility = if (isEmpty) View.GONE else View.VISIBLE
            sheetBinding.tvForwardEmpty.visibility = if (isEmpty) View.VISIBLE else View.GONE
            if (isEmpty && allTargets.isNotEmpty()) {
                sheetBinding.tvForwardEmpty.text = "No se encontraron chats con \"$query\"."
            } else if (isEmpty) {
                sheetBinding.tvForwardEmpty.text = "No hay chats disponibles para reenviar."
            }
        }

        sheetBinding.etForwardSearch.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, start: Int, count: Int, after: Int) {}
            override fun onTextChanged(s: CharSequence?, start: Int, before: Int, count: Int) {
                applyFilter(s?.toString().orEmpty())
            }
            override fun afterTextChanged(s: Editable?) {}
        })

        lifecycleScope.launch {
            val loaded = withContext(Dispatchers.IO) {
                try {
                    com.gomezmart.app.data.ChatDatabase.getInstance(this@ChatActivity)
                        .chatDao()
                        .getAllActiveChats(myUid)
                        .filter { chat ->
                            chat.chatId != "SYSTEM_ANNOUNCEMENTS_CHAT" &&
                                chat.chatId != "AI_ASSISTANT_CHAT" &&
                                chat.otherUid.isNotBlank() &&
                                chat.otherUid != "SYSTEM_NOTIFICATIONS" &&
                                chat.otherUid != "AI_ASSISTANT" &&
                                chat.otherAccountStatus != "DELETED" &&
                                chat.otherAccountStatus != "MERGED"
                        }
                } catch (_: Exception) {
                    emptyList()
                }
            }
            allTargets = loaded
            applyFilter(sheetBinding.etForwardSearch.text?.toString().orEmpty())
        }

        sheetBinding.btnConfirmForward.setOnClickListener {
            val chosenChats = allTargets.filter { it.chatId in selectedChatIds }
            if (chosenChats.isEmpty()) return@setOnClickListener
            sheetBinding.btnConfirmForward.isEnabled = false
            sheetBinding.btnConfirmForward.text = "Enviando..."

            lifecycleScope.launch {
                var sentCount = 0
                withContext(Dispatchers.IO) {
                    chosenChats.forEach { targetChat ->
                        val result = ChatRelayManager.forwardDirectMessage(
                            context = this@ChatActivity,
                            targetChat = targetChat,
                            sourceMessage = msg
                        )
                        if (result.isSuccess) sentCount++
                    }
                }
                dialog.dismiss()
                if (sentCount > 0) {
                    val toastText = if (sentCount == 1) {
                        "Mensaje reenviado a ${chosenChats.first().otherName}"
                    } else {
                        "Mensaje reenviado a $sentCount chats"
                    }
                    Toast.makeText(this@ChatActivity, toastText, Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this@ChatActivity, "No se pudo reenviar el mensaje", Toast.LENGTH_SHORT).show()
                }
            }
        }

        dialog.show()
    }

    private inner class ForwardTargetAdapter(
        private val selectedIds: Set<String>,
        private val onToggle: (LocalChatEntity) -> Unit
    ) : RecyclerView.Adapter<ForwardTargetAdapter.TargetViewHolder>() {

        private var items = listOf<LocalChatEntity>()

        fun submitList(newItems: List<LocalChatEntity>) {
            items = newItems
            notifyDataSetChanged()
        }

        inner class TargetViewHolder(val itemBinding: ItemForwardChatTargetBinding) :
            RecyclerView.ViewHolder(itemBinding.root)

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): TargetViewHolder {
            val b = ItemForwardChatTargetBinding.inflate(LayoutInflater.from(parent.context), parent, false)
            return TargetViewHolder(b)
        }

        override fun onBindViewHolder(holder: TargetViewHolder, position: Int) {
            val chat = items[position]
            val b = holder.itemBinding
            val isSelected = chat.chatId in selectedIds
            val displayName = chat.otherName.ifBlank { "Usuario" }

            b.tvForwardName.text = displayName
            b.tvForwardSubtitle.text = when {
                chat.chatId == orderId -> "Este chat"
                chat.otherTitle.isNotBlank() -> chat.otherTitle
                else -> "Chat directo"
            }
            b.tvForwardInitial.text = displayName.first().uppercaseChar().toString()

            if (chat.otherPhotoUrl.isNotBlank()) {
                b.ivForwardAvatar.visibility = View.VISIBLE
                Glide.with(b.ivForwardAvatar.context)
                    .load(chat.otherPhotoUrl)
                    .circleCrop()
                    .into(b.ivForwardAvatar)
            } else {
                b.ivForwardAvatar.visibility = View.GONE
            }

            b.ivForwardCheck.visibility = if (isSelected) View.VISIBLE else View.INVISIBLE
            b.cardForwardTarget.setCardBackgroundColor(
                if (isSelected) Color.parseColor("#FAF5FF") else Color.parseColor("#F8FAFC")
            )
            b.cardForwardTarget.strokeColor = if (isSelected) {
                ContextCompat.getColor(this@ChatActivity, R.color.purple_600)
            } else {
                Color.parseColor("#E2E8F0")
            }

            b.cardForwardTarget.setOnClickListener {
                onToggle(chat)
                val pos = holder.adapterPosition
                if (pos != RecyclerView.NO_POSITION) {
                    notifyItemChanged(pos)
                }
            }
        }

        override fun getItemCount() = items.size
    }

    // ==================== INDICADOR "ESCRIBIENDO..." ESTILO WHATSAPP ====================

    private fun applyHeaderTypingState() {
        if (isOtherUserTyping && canInteractWithMessages()) {
            binding.tvChatHeaderRole.text = "escribiendo..."
            binding.tvChatHeaderRole.setTextColor(Color.parseColor("#059669"))
            binding.tvChatHeaderRole.setTypeface(null, android.graphics.Typeface.BOLD)
        } else {
            val fallback = normalHeaderSubtitle.ifBlank { "Usuario" }
            binding.tvChatHeaderRole.text = fallback
            binding.tvChatHeaderRole.setTypeface(null, android.graphics.Typeface.NORMAL)
            updateRoleColor(normalHeaderRoleKey.ifBlank { fallback })
        }
    }

    private fun onMessageInputChanged(text: String) {
        if (!isDirectChat || !canSendInThisChat() || editingMessage != null) {
            stopMyTypingImmediately()
            return
        }
        val clean = text.trim()
        if (clean.isEmpty()) {
            stopMyTypingImmediately()
            return
        }
        val now = System.currentTimeMillis()
        if (ChatTypingHelper.shouldSendHeartbeat(amITypingSent, lastTypingHeartbeatMs, now)) {
            amITypingSent = true
            lastTypingHeartbeatMs = now
            ChatRelayManager.setTypingStatus(this, orderId, otherUserId, isTyping = true)
        }
        typingIdleStopJob?.cancel()
        typingIdleStopJob = lifecycleScope.launch {
            kotlinx.coroutines.delay(ChatTypingHelper.IDLE_STOP_DELAY_MS)
            stopMyTypingImmediately()
        }
    }

    private fun stopMyTypingImmediately() {
        typingIdleStopJob?.cancel()
        typingIdleStopJob = null
        if (amITypingSent) {
            amITypingSent = false
            lastTypingHeartbeatMs = 0L
            if (isDirectChat && orderId.isNotBlank() && otherUserId.isNotBlank()) {
                ChatRelayManager.setTypingStatus(this, orderId, otherUserId, isTyping = false)
            }
        }
    }
}
