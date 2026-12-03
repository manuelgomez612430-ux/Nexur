package com.gomezmart.app

import android.Manifest
import android.app.Dialog
import android.app.NotificationManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import androidx.core.content.ContextCompat
import com.gomezmart.app.util.NotificationHelper
import android.content.pm.PackageManager
import android.graphics.Color
import android.os.Bundle
import android.util.Log
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.ImageView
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
    private var otherUserName: String = ""
    private var otherPlanTier: com.gomezmart.app.util.UserPlanVisualHelper.PlanTier =
        com.gomezmart.app.util.UserPlanVisualHelper.PlanTier.NORMAL
    private var otherIsVerified: Boolean = false
    private var otherAccountStatusCurrent: String = "ACTIVE"
    private var isMessageRequestIntent: Boolean = false
    private var chatRequestStatus: String = "ACCEPTED"
    private var chatRequestedBy: String = ""
    private var chatDocExists: Boolean = false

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
            otherUsername.isNotBlank() && otherTitle.isNotBlank() -> "$otherTitle · @$otherUsername"
            otherUsername.isNotBlank() -> "@$otherUsername"
            otherTitle.isNotEmpty() -> otherTitle
            else -> "Usuario"
        }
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

            // 3) En segundo plano (sin bloquear renderizado), drenar posibles mensajes en buzón
            launch(Dispatchers.IO) {
                try {
                    ChatRelayManager.pullPendingInboxNow(this@ChatActivity)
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
                val subtitle = if (oUsername.isNotBlank()) "$oTitle · @$oUsername" else oTitle
                binding.tvChatHeaderRole.text = subtitle
                updateRoleColor(oTitle)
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
    }

    private fun setupListeners() {
        binding.btnSendMessage.setOnClickListener {
            sendMessage()
        }
        binding.btnShareOptions.setOnClickListener {
            showShareOptions()
        }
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
        val userEmail = auth.currentUser?.email?.lowercase() ?: return
        lifecycleScope.launch {
            try {
                val accessKeys = db.collection("access_keys")
                    .whereEqualTo("email", userEmail)
                    .get().await()
                
                if (accessKeys.isEmpty) {
                    Toast.makeText(this@ChatActivity, "No tienes colaboraciones activas", Toast.LENGTH_SHORT).show()
                    return@launch
                }

                val items = accessKeys.documents.map { "${it.getString("businessName")} (${it.getString("role")})" }.toTypedArray()
                AlertDialog.Builder(this@ChatActivity)
                    .setTitle("¿De qué negocio compartir?")
                    .setItems(items) { _, which ->
                        val doc = accessKeys.documents[which]
                        val ownerId = doc.getString("ownerId") ?: ""
                        showProductPicker(ownerId)
                    }
                    .show()
            } catch (e: Exception) {}
        }
    }

    private fun showProductPicker(forcedOwnerId: String? = null) {
        val myUid = auth.currentUser?.uid ?: return
        val prefs = getSharedPreferences("BusinessPrefs", MODE_PRIVATE)
        val ownerId = forcedOwnerId ?: (if (prefs.getBoolean("is_collaborator_mode", false)) prefs.getString("collaborator_owner_id", myUid) else myUid)
        
        lifecycleScope.launch {
            try {
                val productsSnap = db.collection("users").document(ownerId!!).collection("inventory").get().await()
                val products = productsSnap.documents.mapNotNull { doc ->
                    val p = doc.toObject(ProductEntity::class.java)
                    p?.id = doc.id
                    p
                }
                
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

    private var photoFile: File? = null
    private fun checkCameraPermissionAndTake() {
        if (ActivityCompat.checkSelfPermission(this, Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            ActivityCompat.requestPermissions(this, arrayOf(Manifest.permission.CAMERA), 301)
        } else {
            launchCamera()
        }
    }

    private fun launchCamera() {
        val intent = Intent(MediaStore.ACTION_IMAGE_CAPTURE)
        photoFile = File(getExternalFilesDir(null), "chat_photo_${System.currentTimeMillis()}.jpg")
        val uri = FileProvider.getUriForFile(this, "$packageName.provider", photoFile!!)
        intent.putExtra(MediaStore.EXTRA_OUTPUT, uri)
        intent.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
        startActivityForResult(intent, 301)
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
                        otherTitle = binding.tvChatHeaderRole.text.toString(),
                        otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                        messageText = "📷 Imagen",
                        messageType = "IMAGE",
                        imageFile = compressedFile,
                        isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING"),
                        customPushBody = "Te ha enviado una foto 📸"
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
                isUploading = true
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
                    otherTitle = binding.tvChatHeaderRole.text.toString(),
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

        chatRegistration?.remove()
        chatRegistration = db.collection("orders").document(orderId).collection("messages")
            .orderBy("timestamp", Query.Direction.ASCENDING)
            .addSnapshotListener(MetadataChanges.INCLUDE) { snapshot, e ->
                if (e != null || snapshot == null) return@addSnapshotListener

                val rawList = snapshot.documents.mapNotNull { doc ->
                    try {
                        val msg = doc.toObject(ChatMessage::class.java)?.copy(id = doc.id)
                        if (msg != null && msg.timestamp == null) {
                            msg.copy(timestamp = System.currentTimeMillis())
                        } else {
                            msg
                        }
                    } catch (ex: Exception) {
                        null
                    }
                }

                lastMessagesSnapshot = rawList.sortedBy { msg ->
                    when (val t = msg.timestamp) {
                        is Timestamp -> t.toDate().time
                        is Long -> t
                        is Number -> t.toLong()
                        else -> System.currentTimeMillis()
                    }
                }

                refreshMessagesWithCurrentFilter()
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

        // 1. Escuchar mensajes globales del sistema
        val reg1 = db.collection("app_messages").orderBy("timestamp", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null) {
                    globalSystemMsgs = snapshot.documents.mapNotNull { doc ->
                        val title = doc.getString("title") ?: ""
                        val content = doc.getString("content") ?: ""
                        val fullText = if (title.isNotBlank()) "📢 $title\n\n$content" else content
                        val ts = doc.get("timestamp")
                        ChatMessage(
                            id = doc.id,
                            senderId = "SYSTEM_NOTIFICATIONS",
                            message = fullText,
                            timestamp = ts
                        )
                    }
                    refreshSystemChatUI()
                }
            }
        systemChatRegistrations.add(reg1)

        // 2. Escuchar mensajes privados del sistema dirigidos al usuario
        if (myUid.isNotEmpty()) {
            val reg2 = db.collection("users").document(myUid).collection("messages").orderBy("timestamp", Query.Direction.ASCENDING)
                .addSnapshotListener { snapshot, _ ->
                    if (snapshot != null) {
                        privateSystemMsgs = snapshot.documents.mapNotNull { doc ->
                            val type = doc.getString("type")
                            if (type == "CHAT") return@mapNotNull null
                            val title = doc.getString("title") ?: ""
                            val content = doc.getString("content") ?: ""
                            val fullText = if (title.isNotBlank()) "📢 $title\n\n$content" else content
                            val ts = doc.get("timestamp")
                            ChatMessage(
                                id = doc.id,
                                senderId = "SYSTEM_NOTIFICATIONS",
                                message = fullText,
                                timestamp = ts
                            )
                        }
                        refreshSystemChatUI()
                    }
                }
            systemChatRegistrations.add(reg2)
        }

        // 3. Escuchar mensajes directos en direct_chats/SYSTEM_ANNOUNCEMENTS_CHAT/messages
        val reg3 = db.collection("direct_chats").document("SYSTEM_ANNOUNCEMENTS_CHAT").collection("messages").orderBy("timestamp", Query.Direction.ASCENDING)
            .addSnapshotListener { snapshot, _ ->
                if (snapshot != null) {
                    directSystemMsgs = snapshot.documents.mapNotNull { doc ->
                        val msg = doc.toObject(ChatMessage::class.java)
                        msg?.copy(id = doc.id, senderId = "SYSTEM_NOTIFICATIONS")
                    }
                    refreshSystemChatUI()
                }
            }
        systemChatRegistrations.add(reg3)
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
                                "No se pudo reenviar. Verifica tu conexión.",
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
                    otherTitle = binding.tvChatHeaderRole.text.toString(),
                    otherBizLogo = intent.getStringExtra("OTHER_USER_BIZ_LOGO") ?: "",
                    messageText = text,
                    messageType = "TEXT",
                    isMessageRequest = (isMessageRequestIntent || chatRequestStatus == "PENDING")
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
            timestamp = FieldValue.serverTimestamp()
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

    private fun updateLinkedOrderStatus(orderId: String, status: String) {
        if (orderId.isEmpty()) return
        val loading = AlertDialog.Builder(this).setMessage("Actualizando pedido...").show()
        
        db.collection("orders").document(orderId).update("status", status)
            .addOnSuccessListener {
                loading.dismiss()
                Toast.makeText(this, "Pedido ${if(status == "ACCEPTED") "aceptado" else "rechazado"} ✅", Toast.LENGTH_SHORT).show()
                
                // Opcional: Enviar mensaje automático de confirmación
                val statusMsg = if(status == "ACCEPTED") "¡He aceptado tu pedido! 👨‍🍳 Se está preparando." else "Lo siento, he tenido que cancelar el pedido. 🚫"
                binding.etChatMessage.setText(statusMsg)
                sendMessage()
            }
            .addOnFailureListener {
                loading.dismiss()
                Toast.makeText(this, "Error al actualizar", Toast.LENGTH_SHORT).show()
            }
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
        chatRegistration?.remove()
        chatMetadataRegistration?.remove()
        inboxRelayRegistration?.remove()
        otherProfileRegistration?.remove()
        otherRootProfileRegistration?.remove()
        myProfileRegistration?.remove()
        localMessagesJob?.cancel()
        localChatMetaJob?.cancel()
        systemChatRegistrations.forEach { it.remove() }
        systemChatRegistrations.clear()
    }

    data class DateHeader(val title: String)

    inner class ChatAdapter(private val currentUserId: String) : RecyclerView.Adapter<RecyclerView.ViewHolder>() {
        
        private var messages = listOf<ChatMessage>()
        private var displayItems = mutableListOf<Any>() 

        /** Mensajes temporales que agregó la pantalla (fotos de chats de pedidos mientras se suben). */
        private val screenTemps = mutableListOf<ChatMessage>()

        fun submitList(newList: List<ChatMessage>) {
            // La lista nueva manda: cada mensaje con su estado actual y en su orden (ver ChatListMerge).
            val merged = com.gomezmart.app.util.ChatListMerge.merge(newList, screenTemps.toList()) { it.id }
            val stillTemp = merged.drop(newList.size)
            screenTemps.retainAll { t -> stillTemp.any { it.id == t.id } }
            messages = newList
            refreshDisplayItems(stillTemp)
            notifyDataSetChanged()
        }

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
        }

        override fun getItemViewType(position: Int): Int {
            val item = displayItems[position]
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
                else -> SeparatorViewHolder(inflater.inflate(R.layout.item_chat_separator, parent, false))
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
                                    val retryClick = View.OnClickListener { promptRetryFailedMessage(item) }
                                    holder.itemView.setOnClickListener(retryClick)
                                    ivStatus.setOnClickListener(retryClick)
                                } else {
                                    holder.itemView.setOnClickListener(null)
                                    ivStatus.setOnClickListener(null)
                                }
                            } else {
                                ivStatus.visibility = View.GONE
                                holder.itemView.setOnClickListener(null)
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
                                if (isDirectChat && item.senderId == currentUserId && item.deliveryStatus == "FAILED") {
                                    promptRetryFailedMessage(item)
                                } else if (!isUploadingNow && clickSource.isNotBlank()) {
                                    showFullScreenImageDialog(clickSource)
                                }
                            }
                        }
                    }
                }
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
            val tvText = holder.itemView.findViewById<TextView>(R.id.tvOrderAlertText)
            val btnAccept = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertAccept)
            val btnReject = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertReject)
            val btnLocation = holder.itemView.findViewById<MaterialButton>(R.id.btnOrderAlertLocation)

            val isMe = msg.senderId == currentUserId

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
            
            // Configurar botones según el rol
            if (isMe) {
                btnAccept?.visibility = View.GONE
                btnReject?.visibility = View.GONE
                btnLocation?.text = "Hacer Seguimiento 🛵"
            } else {
                btnAccept?.visibility = View.VISIBLE
                btnReject?.visibility = View.VISIBLE
                btnLocation?.text = "Ver Ubicación 📍"
            }

            btnAccept?.setOnClickListener {
                if (requireLoginForGuest("responder a este pedido")) return@setOnClickListener
                updateLinkedOrderStatus(msg.linkedOrderId, "ACCEPTED")
            }
            btnReject?.setOnClickListener {
                if (requireLoginForGuest("responder a este pedido")) return@setOnClickListener
                updateLinkedOrderStatus(msg.linkedOrderId, "CANCELLED")
            }
            btnLocation?.setOnClickListener {
                if (isMe && msg.linkedOrderId.isNotEmpty()) {
                    val intent = Intent(this@ChatActivity, OrderTrackingActivity::class.java).apply {
                        putExtra("ORDER_ID", msg.linkedOrderId)
                    }
                    startActivity(intent)
                } else {
                    openNavigation(msg.deliveryLat, msg.deliveryLng, msg.deliveryAddress)
                }
            }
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
                    category = msg.productCategory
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
                        linkedOrderId = orderId,
                        deliveryLat = lat,
                        deliveryLng = lng,
                        deliveryAddress = address
                    )
                    db.collection("orders").document(this@ChatActivity.orderId).collection("messages").document(reply.id).set(reply)
                }

                Toast.makeText(this@ChatActivity, "Pedido realizado con éxito ✅", Toast.LENGTH_LONG).show()
                
            } catch (e: Exception) {
                Toast.makeText(this@ChatActivity, "Error al crear pedido", Toast.LENGTH_SHORT).show()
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

                // Verificar si colabora en una tienda publicada de otro dueño
                val userEmail = (intent.getStringExtra("OTHER_USER_EMAIL")
                    ?: userRoot?.getString("email")
                    ?: "").trim().lowercase()
                if (userEmail.contains("@")) {
                    val keysSnap = db.collection("access_keys")
                        .whereEqualTo("email", userEmail)
                        .get().await()
                    for (keyDoc in keysSnap.documents) {
                        val storeOwnerId = (keyDoc.getString("ownerId") ?: keyDoc.getString("ownerUid") ?: "").trim()
                        val keyType = com.gomezmart.app.util.AccountRoleResolver.normalizeBusinessType(
                            keyDoc.getString("businessType"),
                            "HOTEL"
                        )
                        if (storeOwnerId.isBlank() || keyType.isEmpty()) continue
                        val ownerDoc = db.collection("users").document(storeOwnerId)
                            .collection("settings").document(keyType).get().await()
                        val rawOnline = ownerDoc.get("is_online") ?: ownerDoc.get("is_online_store")
                        val isOnline = (rawOnline as? Boolean == true) || rawOnline?.toString().equals("true", ignoreCase = true)
                        val isBanned = com.gomezmart.app.util.ModerationReportHelper.isDocBanned(ownerDoc)
                        val sName = (ownerDoc.getString("business_name") ?: keyDoc.getString("businessName") ?: "").trim()
                        if (ownerDoc.exists() && isOnline && !isBanned && com.gomezmart.app.util.AccountRoleResolver.isMeaningfulBusinessName(sName)) {
                            val intent = Intent(this@ChatActivity, StoreProfileActivity::class.java).apply {
                                putExtra("STORE_ID", storeOwnerId)
                                putExtra("STORE_NAME", sName)
                                putExtra("FORCE_RUBRO", keyType)
                            }
                            startActivityWithFade(intent)
                            return@launch
                        }
                    }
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
}
