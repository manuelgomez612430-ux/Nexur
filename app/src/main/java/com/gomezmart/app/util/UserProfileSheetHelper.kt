package com.gomezmart.app.util

import android.app.Dialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.net.Uri
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.PopupMenu
import android.widget.ProgressBar
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import androidx.recyclerview.widget.RecyclerView
import com.bumptech.glide.Glide
import com.bumptech.glide.load.DataSource
import com.bumptech.glide.load.engine.GlideException
import com.bumptech.glide.request.RequestListener
import com.bumptech.glide.request.target.Target
import com.gomezmart.app.BaseActivity
import com.gomezmart.app.R
import com.gomezmart.app.StoreProfileActivity
import com.gomezmart.app.data.ChatDatabase
import com.gomezmart.app.data.FriendRelationStatus
import com.gomezmart.app.data.MessagePrivacy
import com.gomezmart.app.data.SocialRepository
import com.gomezmart.app.databinding.DialogUserProfilePreviewBinding
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.firebase.auth.FirebaseAuth
import com.google.firebase.firestore.FieldValue
import com.google.firebase.firestore.FirebaseFirestore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.tasks.await
import kotlinx.coroutines.withContext
import java.io.File
import java.util.Locale

/**
 * Controlador único y unificado para la ficha de perfil de usuario (`dialog_user_profile_preview.xml`).
 *
 * Se utiliza tanto desde Comunidad/Directorio (`Mode.DIRECTORY`) como desde el detalle de un chat
 * (`Mode.CHAT_INFO`), garantizando:
 * - Identidad visual idéntica (rol, verificado, Pro/VIP, tienda publicada).
 * - Privacidad real verificada en servidor (`IdentityGovernanceClient.fetchAuthorizedUserContact`) en ambos modos.
 * - Coherencia total entre Estado de Chat y Estado de Amistad (sin contradicciones ni degradación de chats históricos).
 * - Actualización en vivo de acciones sociales sin cerrar bruscamente el sheet.
 */
object UserProfileSheetHelper {

    enum class Mode {
        DIRECTORY,
        CHAT_INFO
    }

    data class ProfileInput(
        val uid: String,
        val displayName: String,
        val username: String? = null,
        val photoUrl: String? = null,
        val accountRole: String = "BUYER",
        val businessTitle: String? = null,
        val businessLogoUrl: String? = null,
        val primaryBusinessType: String = "",
        val primaryBusinessName: String = "",
        val primaryBusinessOnline: Boolean = false,
        val primaryBusinessOwnerUid: String = "",
        val publishedStoresCount: Int = 0,
        val shareContactWithFriends: Boolean = false,
        val messagePrivacy: MessagePrivacy = MessagePrivacy.EVERYONE_WITH_REQUEST,
        val isVerified: Boolean = false,
        val initialPlanTier: UserPlanVisualHelper.PlanTier = UserPlanVisualHelper.PlanTier.NORMAL,
        val initialRelation: FriendRelationStatus = FriendRelationStatus.NONE,
        val incomingRequestNote: String = "",
        val existingChat: UserRelationshipResolver.ExistingChatSummary? = null,
        val mode: Mode = Mode.DIRECTORY,
        val chatId: String = "",
        val isDirectChat: Boolean = true,
        val isSystemChat: Boolean = false
    )

    data class Callbacks(
        val onOpenChat: ((isMessageRequest: Boolean) -> Unit)? = null,
        val onOpenPublishedStore: ((ownerUid: String, businessType: String, businessName: String, storesCount: Int) -> Unit)? = null,
        val onDeleteChat: (() -> Unit)? = null,
        val onUserBlocked: ((targetUid: String) -> Unit)? = null,
        val onRelationChanged: ((targetUid: String, newRelation: FriendRelationStatus) -> Unit)? = null
    )

    fun show(
        activity: BaseActivity,
        input: ProfileInput,
        callbacks: Callbacks = Callbacks()
    ) {
        if (input.uid.isBlank()) return
        val auth = FirebaseAuth.getInstance()
        val myUid = auth.currentUser?.uid ?: ""
        val db = FirebaseFirestore.getInstance()

        val binding = DialogUserProfilePreviewBinding.inflate(activity.layoutInflater)
        val dialog = BottomSheetDialog(activity)
        dialog.setContentView(binding.root)

        // Estado mutable vivo dentro del sheet
        var currentDisplayName = UserDeduplicationHelper.cleanDisplayName(input.displayName)
            .ifBlank { input.displayName.trim().ifBlank { "Usuario" } }
        var currentRelation = input.initialRelation
        var currentIncomingNote = input.incomingRequestNote
        var currentPhotoUrl = input.photoUrl?.trim().orEmpty()
        var currentUsername = input.username?.trim().orEmpty()
        var currentAccountRole = input.accountRole
        var currentBusinessTitle = input.businessTitle?.trim().orEmpty()
        var currentBizLogoUrl = input.businessLogoUrl?.trim().orEmpty()
        var currentPrimaryBizType = input.primaryBusinessType
        var currentPrimaryBizName = input.primaryBusinessName
        var currentPrimaryBizOnline = input.primaryBusinessOnline
        var currentPrimaryBizOwnerUid = input.primaryBusinessOwnerUid.ifBlank { input.uid }
        var currentPublishedStoresCount = input.publishedStoresCount
        var currentShareContactWithFriends = input.shareContactWithFriends
        var currentMessagePrivacy = input.messagePrivacy
        var currentIsVerified = input.isVerified
        var currentPlanTier = input.initialPlanTier
        var currentExistingChat = input.existingChat
        var isSocialActionBusy = false

        val isSpecialSystemTarget = input.isSystemChat ||
            input.uid == "AI_ASSISTANT" ||
            input.uid == "SYSTEM_NOTIFICATIONS" ||
            input.uid == myUid

        // 1. Botón cerrar
        binding.btnPreviewClose.setOnClickListener { dialog.dismiss() }

        // 2. Menú discreto ⋮ (Reportar, Bloquear y en chat: Eliminar chat)
        if (!isSpecialSystemTarget && myUid.isNotBlank()) {
            binding.btnPreviewMoreActions.visibility = View.VISIBLE
            binding.btnPreviewMoreActions.setOnClickListener { anchor ->
                val popup = PopupMenu(activity, anchor)
                var idx = 0
                val idReport = ++idx
                val idBlock = ++idx
                val idDeleteChat = ++idx

                popup.menu.add(0, idReport, 0, "🚩 Reportar usuario")
                popup.menu.add(0, idBlock, 1, "🚫 Bloquear usuario")
                if (input.mode == Mode.CHAT_INFO && callbacks.onDeleteChat != null) {
                    popup.menu.add(0, idDeleteChat, 2, "🗑️ Eliminar chat")
                }

                popup.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        idReport -> {
                            dialog.dismiss()
                            ModerationReportHelper.showReportUserDialog(
                                activity = activity,
                                targetUid = input.uid,
                                targetName = input.displayName,
                                chatId = input.chatId
                            )
                            true
                        }
                        idBlock -> {
                            AlertDialog.Builder(activity)
                                .setTitle("¿Bloquear a ${input.displayName}?")
                                .setMessage("Ya no podrás recibir ni enviar mensajes a este usuario y desaparecerá de tu lista.")
                                .setPositiveButton("Bloquear") { _, _ ->
                                    activity.lifecycleScope.launch {
                                        runCatching {
                                            db.collection("users").document(myUid)
                                                .collection("blocked_users").document(input.uid)
                                                .set(
                                                    mapOf(
                                                        "blockedAt" to FieldValue.serverTimestamp(),
                                                        "userName" to input.displayName
                                                    )
                                                ).await()
                                        }.onSuccess {
                                            dialog.dismiss()
                                            Toast.makeText(activity, "${input.displayName} fue bloqueado", Toast.LENGTH_SHORT).show()
                                            callbacks.onUserBlocked?.invoke(input.uid)
                                        }.onFailure {
                                            Toast.makeText(activity, "No se pudo bloquear al usuario", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                }
                                .setNegativeButton("Cancelar", null)
                                .show()
                            true
                        }
                        idDeleteChat -> {
                            AlertDialog.Builder(activity)
                                .setTitle("¿Eliminar este chat?")
                                .setMessage("Se borrará de este teléfono y de tu copia de seguridad en la nube, con sus fotos. No se podrá recuperar. La otra persona conserva su propia copia.")
                                .setPositiveButton("Eliminar") { _, _ ->
                                    dialog.dismiss()
                                    callbacks.onDeleteChat?.invoke()
                                }
                                .setNegativeButton("Cancelar", null)
                                .show()
                            true
                        }
                        else -> false
                    }
                }
                popup.show()
            }
        } else {
            binding.btnPreviewMoreActions.visibility = View.GONE
        }

        // Helper para pintar identidad, rol, tienda y chips
        fun hasPublishedStoreNow(): Boolean {
            return currentPrimaryBizOnline &&
                currentPrimaryBizType in setOf("PRODUCTS", "HOTEL", "LOANS") &&
                currentPrimaryBizOwnerUid.isNotBlank()
        }

        fun isOwnerOrCollabNow(): Boolean {
            val isOwner = currentAccountRole == "BUSINESS_OWNER" ||
                (hasPublishedStoreNow() && !currentBusinessTitle.contains("Colaborador", ignoreCase = true))
            val isCollab = currentAccountRole == "COLLABORATOR" ||
                currentBusinessTitle.contains("Colaborador", ignoreCase = true)
            return hasPublishedStoreNow() || isOwner || isCollab
        }

        fun renderAvatar() {
            val initial = currentDisplayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"
            binding.tvPreviewUserInitial.text = initial
            if (currentPhotoUrl.isNotEmpty()) {
                binding.ivPreviewUserPhoto.visibility = View.VISIBLE
                binding.pbPreviewUserPhotoLoading.visibility = View.VISIBLE
                Glide.with(activity)
                    .load(currentPhotoUrl)
                    .apply(GlideHelper.getOptions(activity))
                    .circleCrop()
                    .listener(object : RequestListener<Drawable> {
                        override fun onLoadFailed(
                            e: GlideException?,
                            model: Any?,
                            target: Target<Drawable>,
                            isFirstResource: Boolean
                        ): Boolean {
                            binding.pbPreviewUserPhotoLoading.visibility = View.GONE
                            binding.ivPreviewUserPhoto.visibility = View.GONE
                            binding.cardPreviewUserPhoto.setOnClickListener(null)
                            return false
                        }

                        override fun onResourceReady(
                            resource: Drawable,
                            model: Any,
                            target: Target<Drawable>?,
                            dataSource: DataSource,
                            isFirstResource: Boolean
                        ): Boolean {
                            binding.pbPreviewUserPhotoLoading.visibility = View.GONE
                            return false
                        }
                    })
                    .into(binding.ivPreviewUserPhoto)

                binding.cardPreviewUserPhoto.setOnClickListener {
                    showFullScreenImageDialog(activity, currentPhotoUrl)
                }
            } else {
                binding.pbPreviewUserPhotoLoading.visibility = View.GONE
                binding.ivPreviewUserPhoto.visibility = View.GONE
                binding.cardPreviewUserPhoto.setOnClickListener(null)
            }
        }

        fun openStore() {
            dialog.dismiss()
            if (callbacks.onOpenPublishedStore != null) {
                callbacks.onOpenPublishedStore.invoke(
                    currentPrimaryBizOwnerUid,
                    currentPrimaryBizType,
                    currentPrimaryBizName.ifBlank { currentDisplayName },
                    currentPublishedStoresCount
                )
            } else {
                openPublishedStoreDefault(
                    activity = activity,
                    db = db,
                    ownerUid = currentPrimaryBizOwnerUid,
                    primaryType = currentPrimaryBizType,
                    primaryName = currentPrimaryBizName.ifBlank { currentDisplayName },
                    publishedStoresCount = currentPublishedStoresCount,
                    userDisplayName = currentDisplayName
                )
            }
        }

        fun renderIdentityAndBusiness() {
            binding.tvPreviewUserName.text = currentDisplayName
            binding.tvPreviewUserInitial.text = currentDisplayName.trim().firstOrNull()?.uppercaseChar()?.toString() ?: "U"
            UserPlanVisualHelper.applyVerifiedBadge(binding.ivPreviewVerifiedBadge, currentIsVerified)
            UserPlanVisualHelper.applyPlanBadge(binding.tvPreviewPlanBadge, currentPlanTier, compact = false)
            UserPlanVisualHelper.applyAvatarRing(
                avatarCard = binding.cardPreviewUserPhoto,
                planTier = currentPlanTier,
                size = UserPlanVisualHelper.AvatarSize.PROFILE_HERO,
                isInactiveAccount = isSpecialSystemTarget,
                outerGoldRingView = binding.viewPreviewGoldRing
            )

            if (IdentityGovernanceClient.isSafePublicHandle(currentUsername, currentDisplayName)) {
                binding.tvPreviewUserHandle.visibility = View.VISIBLE
                binding.tvPreviewUserHandle.text = "@${currentUsername.removePrefix("@")}"
            } else {
                binding.tvPreviewUserHandle.visibility = View.GONE
            }

            val hasStore = hasPublishedStoreNow()
            val isOwner = currentAccountRole == "BUSINESS_OWNER" ||
                (hasStore && !currentBusinessTitle.contains("Colaborador", ignoreCase = true))
            val isCollab = currentAccountRole == "COLLABORATOR" ||
                currentBusinessTitle.contains("Colaborador", ignoreCase = true)

            binding.tvPreviewUserRole.text = when {
                isOwner && currentBusinessTitle.isNotBlank() -> "👑 $currentBusinessTitle"
                isCollab && currentBusinessTitle.isNotBlank() -> "🤝 $currentBusinessTitle"
                else -> "🛒 Comprador"
            }

            when {
                isOwner -> {
                    binding.tvPreviewUserRole.setTextColor(Color.parseColor("#B45309"))
                    binding.tvPreviewUserRole.setBackgroundResource(R.drawable.bg_pill_amber_light)
                }
                isCollab -> {
                    binding.tvPreviewUserRole.setTextColor(Color.parseColor("#6D28D9"))
                    binding.tvPreviewUserRole.setBackgroundResource(R.drawable.bg_pill_purple_light)
                }
                else -> {
                    binding.tvPreviewUserRole.setTextColor(Color.parseColor("#047857"))
                    binding.tvPreviewUserRole.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                }
            }

            if (hasStore) {
                binding.cardPreviewBusinessInfo.visibility = View.VISIBLE
                binding.tvPreviewBusinessIcon.text = when (currentPrimaryBizType) {
                    "HOTEL" -> "🏨"
                    "LOANS" -> "💰"
                    else -> "🏪"
                }
                binding.tvPreviewBusinessName.text = currentPrimaryBizName.ifBlank {
                    when {
                        currentBusinessTitle.contains(" de ") -> currentBusinessTitle.substringAfter(" de ")
                        currentBusinessTitle.contains(" en ") -> currentBusinessTitle.substringAfter(" en ")
                        else -> "Ver tienda publicada"
                    }
                }
                binding.tvPreviewBusinessCta.text = if (currentPublishedStoresCount > 1) {
                    "$currentPublishedStoresCount tiendas publicadas · Toca para elegir"
                } else {
                    when (currentPrimaryBizType) {
                        "HOTEL" -> "Visitar hospedaje en el Mercado"
                        "LOANS" -> "Visitar página financiera en el Mercado"
                        else -> "Visitar tienda en el Mercado"
                    }
                }
                binding.cardPreviewBusinessInfo.setOnClickListener { openStore() }

                if (currentBizLogoUrl.isNotEmpty()) {
                    binding.cardPreviewBizLogo.visibility = View.VISIBLE
                    Glide.with(activity)
                        .load(currentBizLogoUrl)
                        .apply(GlideHelper.getOptions(activity))
                        .circleCrop()
                        .into(binding.ivPreviewBizLogo)
                    binding.cardPreviewBizLogo.setOnClickListener { openStore() }
                } else {
                    binding.cardPreviewBizLogo.visibility = View.GONE
                }
            } else {
                binding.cardPreviewBusinessInfo.visibility = View.GONE
                binding.cardPreviewBizLogo.visibility = View.GONE
            }
        }

        // Helper para consultar y pintar contacto autorizado (idéntico en Comunidad y Chat)
        fun refreshAuthorizedContact() {
            if (isSpecialSystemTarget) {
                binding.cardContactInfo.visibility = View.GONE
                binding.layoutPreviewPrivacyFooter.visibility = View.GONE
                return
            }

            val shouldQuery = hasPublishedStoreNow() ||
                (currentRelation == FriendRelationStatus.FRIENDS && currentShareContactWithFriends)

            if (!shouldQuery) {
                binding.cardContactInfo.visibility = View.GONE
                binding.layoutPreviewPrivacyFooter.visibility = View.VISIBLE
                binding.tvPreviewPrivacyFooter.text = "Contacto privado · Comunicación por chat seguro"
                return
            }

            activity.lifecycleScope.launch {
                val contact = IdentityGovernanceClient.fetchAuthorizedUserContact(input.uid)
                if (!dialog.isShowing) return@launch

                if (!contact.authorized) {
                    binding.cardContactInfo.visibility = View.GONE
                    binding.layoutPreviewPrivacyFooter.visibility = View.VISIBLE
                    binding.tvPreviewPrivacyFooter.text = "Contacto privado · Comunicación por chat seguro"
                    return@launch
                }

                val isCommercialOnly = contact.contactType == "BUSINESS"
                val displayEmail = if (isCommercialOnly) "" else contact.personalEmail.trim()
                val displayPhone = when {
                    contact.businessPhone.isNotBlank() -> contact.businessPhone.trim()
                    contact.personalPhone.isNotBlank() -> contact.personalPhone.trim()
                    else -> ""
                }
                val displayAddress = contact.businessAddress.trim()

                val hasPhoneRow = displayPhone.isNotBlank()
                val hasEmailOrAddressRow = displayEmail.isNotBlank() || (isCommercialOnly && displayAddress.isNotBlank())

                if (!hasPhoneRow && !hasEmailOrAddressRow) {
                    binding.cardContactInfo.visibility = View.GONE
                    binding.layoutPreviewPrivacyFooter.visibility = View.VISIBLE
                    binding.tvPreviewPrivacyFooter.text = if (hasPublishedStoreNow()) {
                        "Usa el chat para comunicarte con este negocio"
                    } else {
                        "Contacto privado · Comunicación por chat seguro"
                    }
                    return@launch
                }

                binding.layoutPreviewPrivacyFooter.visibility = View.GONE
                binding.cardContactInfo.visibility = View.VISIBLE
                binding.tvPreviewContactHeader.text = when (contact.contactType) {
                    "BUSINESS" -> "CONTACTO COMERCIAL DE LA TIENDA"
                    "BUSINESS_AND_FRIEND" -> "CONTACTO COMERCIAL Y DE AMISTAD"
                    else -> "CONTACTO COMPARTIDO ENTRE AMIGOS"
                }

                if (hasPhoneRow) {
                    binding.layoutContactPhoneRow.visibility = View.VISIBLE
                    binding.tvPreviewPhoneLabel.text = if (contact.businessPhone.isNotBlank()) {
                        "Teléfono comercial · Toca para copiar"
                    } else {
                        "Teléfono · Toca para copiar"
                    }
                    binding.tvPreviewUserPhone.text = displayPhone
                    binding.layoutContactPhoneRow.setOnClickListener {
                        copyToClipboard(activity, "Teléfono", displayPhone)
                    }
                    binding.btnPreviewCallUser.setOnClickListener {
                        runCatching {
                            activity.startActivity(Intent(Intent.ACTION_DIAL, Uri.parse("tel:$displayPhone")))
                        }
                    }
                    val waNumber = UserRelationshipResolver.normalizeWhatsAppPhone(displayPhone)
                    if (waNumber.isNotEmpty()) {
                        binding.btnPreviewWhatsAppUser.visibility = View.VISIBLE
                        binding.btnPreviewWhatsAppUser.setOnClickListener {
                            runCatching {
                                val waUri = Uri.parse("https://wa.me/$waNumber")
                                activity.startActivity(Intent(Intent.ACTION_VIEW, waUri))
                            }.onFailure {
                                Toast.makeText(activity, "No se pudo abrir WhatsApp", Toast.LENGTH_SHORT).show()
                            }
                        }
                    } else {
                        binding.btnPreviewWhatsAppUser.visibility = View.GONE
                    }
                } else {
                    binding.layoutContactPhoneRow.visibility = View.GONE
                }

                if (hasEmailOrAddressRow) {
                    binding.layoutContactEmailRow.visibility = View.VISIBLE
                    val valueToCopy = if (displayEmail.isNotBlank()) {
                        binding.tvPreviewEmailLabel.text = "Correo · Toca para copiar"
                        binding.tvPreviewUserEmail.text = displayEmail
                        displayEmail
                    } else {
                        binding.tvPreviewEmailLabel.text = "Dirección comercial · Toca para copiar"
                        binding.tvPreviewUserEmail.text = displayAddress
                        displayAddress
                    }
                    binding.layoutContactEmailRow.setOnClickListener {
                        copyToClipboard(
                            activity,
                            if (displayEmail.isNotBlank()) "Correo" else "Dirección",
                            valueToCopy
                        )
                    }
                } else {
                    binding.layoutContactEmailRow.visibility = View.GONE
                }

                binding.dividerContactRows.visibility =
                    if (hasPhoneRow && hasEmailOrAddressRow) View.VISIBLE else View.GONE
            }
        }

        // Helper para pintar barra de acciones (Chat + Amistad) en vivo sin cerrar el sheet
        lateinit var renderActions: () -> Unit

        fun getMySenderProfile(): Triple<String, String?, String?> {
            val appPrefs = activity.getSharedPreferences("AppPrefs", Context.MODE_PRIVATE)
            val rawName = appPrefs.getString("user_full_name", auth.currentUser?.displayName)
            val myName = UserNameGenerator.getOrGenerateName(activity, rawName, myUid)
            val myPhoto = appPrefs.getString("user_photo_url", auth.currentUser?.photoUrl?.toString())
            val myTitle = AccountRoleResolver.readCachedRole(activity).roleLabel
            return Triple(myName, myPhoto, myTitle)
        }

        fun promptSendFriendRequestInline() {
            if (myUid.isBlank() || isSocialActionBusy) return
            val editText = EditText(activity).apply {
                hint = "Mensaje opcional (ej. ¡Hola, conectemos!)"
                maxLines = 2
            }
            val container = FrameLayout(activity).apply {
                val pad = (16 * activity.resources.displayMetrics.density).toInt()
                setPadding(pad, pad / 2, pad, 0)
                addView(editText)
            }
            AlertDialog.Builder(activity)
                .setTitle("Agregar a ${input.displayName}")
                .setMessage("Al ser amigos podrán chatear directo y compartir contacto según su privacidad.")
                .setView(container)
                .setPositiveButton("Enviar solicitud") { _, _ ->
                    isSocialActionBusy = true
                    renderActions()
                    val (myName, myPhoto, myTitle) = getMySenderProfile()
                    val note = editText.text.toString().trim()
                    activity.lifecycleScope.launch {
                        val res = SocialRepository.sendFriendRequest(
                            db = db,
                            myUid = myUid,
                            myName = myName,
                            myPhoto = myPhoto,
                            myTitle = myTitle,
                            targetUid = input.uid,
                            targetName = input.displayName,
                            targetPhoto = currentPhotoUrl.takeIf { it.isNotBlank() },
                            targetTitle = currentBusinessTitle.ifBlank { "Comprador" },
                            note = note
                        )
                        isSocialActionBusy = false
                        res.onSuccess { newStatus ->
                            currentRelation = newStatus
                            callbacks.onRelationChanged?.invoke(input.uid, newStatus)
                            val msg = if (newStatus == FriendRelationStatus.FRIENDS) {
                                "¡Ahora son amigos! 🤝"
                            } else {
                                "Solicitud de amistad enviada"
                            }
                            Toast.makeText(activity, msg, Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) {
                                renderActions()
                                refreshAuthorizedContact()
                            }
                        }.onFailure {
                            Toast.makeText(activity, "No se pudo enviar la solicitud", Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) renderActions()
                        }
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        fun confirmCancelFriendRequestInline() {
            if (myUid.isBlank() || isSocialActionBusy) return
            AlertDialog.Builder(activity)
                .setTitle("Cancelar solicitud de amistad")
                .setMessage("¿Deseas cancelar la solicitud de amistad enviada a ${input.displayName}?")
                .setPositiveButton("Sí, cancelar") { _, _ ->
                    isSocialActionBusy = true
                    renderActions()
                    activity.lifecycleScope.launch {
                        val res = SocialRepository.cancelFriendRequest(db, myUid, input.uid)
                        isSocialActionBusy = false
                        res.onSuccess {
                            currentRelation = FriendRelationStatus.NONE
                            callbacks.onRelationChanged?.invoke(input.uid, FriendRelationStatus.NONE)
                            Toast.makeText(activity, "Solicitud de amistad cancelada", Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) renderActions()
                        }.onFailure {
                            Toast.makeText(activity, "No se pudo cancelar", Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) renderActions()
                        }
                    }
                }
                .setNegativeButton("No", null)
                .show()
        }

        fun acceptIncomingFriendInline() {
            if (myUid.isBlank() || isSocialActionBusy) return
            isSocialActionBusy = true
            renderActions()
            val (myName, myPhoto, myTitle) = getMySenderProfile()
            activity.lifecycleScope.launch {
                val res = SocialRepository.acceptFriendRequest(
                    db = db,
                    myUid = myUid,
                    myName = myName,
                    myPhoto = myPhoto,
                    myTitle = myTitle,
                    otherUid = input.uid,
                    otherName = input.displayName,
                    otherPhoto = currentPhotoUrl.takeIf { it.isNotBlank() },
                    otherTitle = currentBusinessTitle.ifBlank { "Comprador" }
                )
                isSocialActionBusy = false
                res.onSuccess {
                    currentRelation = FriendRelationStatus.FRIENDS
                    currentIncomingNote = ""
                    callbacks.onRelationChanged?.invoke(input.uid, FriendRelationStatus.FRIENDS)
                    Toast.makeText(activity, "¡Ahora son amigos! 🤝", Toast.LENGTH_SHORT).show()
                    if (dialog.isShowing) {
                        renderActions()
                        refreshAuthorizedContact()
                    }
                }.onFailure {
                    Toast.makeText(activity, "Error al aceptar solicitud", Toast.LENGTH_SHORT).show()
                    if (dialog.isShowing) renderActions()
                }
            }
        }

        fun rejectIncomingFriendInline() {
            if (myUid.isBlank() || isSocialActionBusy) return
            isSocialActionBusy = true
            renderActions()
            activity.lifecycleScope.launch {
                val res = SocialRepository.rejectFriendRequest(db, myUid, input.uid)
                isSocialActionBusy = false
                res.onSuccess {
                    currentRelation = FriendRelationStatus.NONE
                    currentIncomingNote = ""
                    callbacks.onRelationChanged?.invoke(input.uid, FriendRelationStatus.NONE)
                    Toast.makeText(activity, "Solicitud rechazada", Toast.LENGTH_SHORT).show()
                    if (dialog.isShowing) renderActions()
                }.onFailure {
                    Toast.makeText(activity, "Error al rechazar solicitud", Toast.LENGTH_SHORT).show()
                    if (dialog.isShowing) renderActions()
                }
            }
        }

        fun confirmRemoveFriendInline() {
            if (myUid.isBlank() || isSocialActionBusy) return
            AlertDialog.Builder(activity)
                .setTitle("Quitar de amigos")
                .setMessage("¿Deseas eliminar a ${input.displayName} de tu lista de amigos? Tus chats anteriores se conservan.")
                .setPositiveButton("Eliminar") { _, _ ->
                    isSocialActionBusy = true
                    renderActions()
                    activity.lifecycleScope.launch {
                        val res = SocialRepository.removeFriend(db, myUid, input.uid)
                        isSocialActionBusy = false
                        res.onSuccess {
                            currentRelation = FriendRelationStatus.NONE
                            callbacks.onRelationChanged?.invoke(input.uid, FriendRelationStatus.NONE)
                            Toast.makeText(activity, "${input.displayName} eliminado de tus amigos", Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) {
                                renderActions()
                                refreshAuthorizedContact()
                            }
                        }.onFailure {
                            Toast.makeText(activity, "No se pudo eliminar", Toast.LENGTH_SHORT).show()
                            if (dialog.isShowing) renderActions()
                        }
                    }
                }
                .setNegativeButton("Cancelar", null)
                .show()
        }

        renderActions = {
            if (isSpecialSystemTarget) {
                binding.tvPreviewRelationBadge.visibility = View.GONE
                binding.cardPreviewIncomingFriend.visibility = View.GONE
                binding.layoutPreviewPrimaryActions.visibility = View.GONE
                binding.tvPreviewMessagePrivacyNotice.visibility = View.GONE
            } else {
                // Chip compacto de relación
                if (currentRelation == FriendRelationStatus.FRIENDS) {
                    binding.tvPreviewRelationBadge.visibility = View.VISIBLE
                    binding.tvPreviewRelationBadge.text = "✓ Amigos"
                    binding.tvPreviewRelationBadge.setTextColor(Color.parseColor("#047857"))
                    binding.tvPreviewRelationBadge.setBackgroundResource(R.drawable.bg_pill_emerald_light)
                } else {
                    binding.tvPreviewRelationBadge.visibility = View.GONE
                }

                // Banner de solicitud de amistad recibida
                if (currentRelation == FriendRelationStatus.REQUEST_RECEIVED) {
                    binding.cardPreviewIncomingFriend.visibility = View.VISIBLE
                    if (currentIncomingNote.isNotBlank()) {
                        binding.tvPreviewFriendNote.visibility = View.VISIBLE
                        binding.tvPreviewFriendNote.text = "“$currentIncomingNote”"
                    } else {
                        binding.tvPreviewFriendNote.visibility = View.GONE
                    }
                    binding.btnPreviewAcceptIncoming.isEnabled = !isSocialActionBusy
                    binding.btnPreviewRejectIncoming.isEnabled = !isSocialActionBusy
                    binding.btnPreviewAcceptIncoming.setOnClickListener { acceptIncomingFriendInline() }
                    binding.btnPreviewRejectIncoming.setOnClickListener { rejectIncomingFriendInline() }
                } else {
                    binding.cardPreviewIncomingFriend.visibility = View.GONE
                }

                // Botón de Chat (solo en modo DIRECTORY)
                var showMessageBtn = false
                if (input.mode == Mode.DIRECTORY && callbacks.onOpenChat != null) {
                    val msgUi = UserRelationshipResolver.resolveProfileMessageAction(
                        myUid = myUid,
                        relation = currentRelation,
                        isOwnerOrCollaborator = isOwnerOrCollabNow(),
                        messagePrivacy = currentMessagePrivacy,
                        existingChat = currentExistingChat
                    )
                    showMessageBtn = msgUi.showButton
                    binding.btnPreviewSendMessage.visibility = if (showMessageBtn) View.VISIBLE else View.GONE
                    if (showMessageBtn) {
                        binding.btnPreviewSendMessage.text = msgUi.buttonText
                        binding.btnPreviewSendMessage.setOnClickListener {
                            dialog.dismiss()
                            callbacks.onOpenChat.invoke(msgUi.openAsMessageRequest)
                        }
                    }
                    if (msgUi.helperNotice.isNotBlank()) {
                        binding.tvPreviewMessagePrivacyNotice.visibility = View.VISIBLE
                        binding.tvPreviewMessagePrivacyNotice.text = msgUi.helperNotice
                    } else {
                        binding.tvPreviewMessagePrivacyNotice.visibility = View.GONE
                    }
                } else {
                    binding.btnPreviewSendMessage.visibility = View.GONE
                    binding.tvPreviewMessagePrivacyNotice.visibility = View.GONE
                }

                // Botón de Amistad (disponible en AMBOS modos: DIRECTORY y CHAT_INFO, excepto cuando ya está el banner de solicitud recibida)
                val showFriendBtn = currentRelation != FriendRelationStatus.REQUEST_RECEIVED && myUid.isNotBlank()
                binding.btnPreviewFriendAction.visibility = if (showFriendBtn) View.VISIBLE else View.GONE
                binding.btnPreviewFriendAction.isEnabled = !isSocialActionBusy

                if (showFriendBtn) {
                    when (currentRelation) {
                        FriendRelationStatus.NONE -> {
                            binding.btnPreviewFriendAction.text = if (isSocialActionBusy) "Enviando..." else "+ Agregar amigo"
                            binding.btnPreviewFriendAction.setTextColor(ContextCompat.getColor(activity, R.color.purple_800))
                            binding.btnPreviewFriendAction.backgroundTintList = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_50))
                            binding.btnPreviewFriendAction.strokeColor = ColorStateList.valueOf(ContextCompat.getColor(activity, R.color.purple_200))
                            binding.btnPreviewFriendAction.setOnClickListener { promptSendFriendRequestInline() }
                        }
                        FriendRelationStatus.REQUEST_SENT -> {
                            binding.btnPreviewFriendAction.text = if (isSocialActionBusy) "Cancelando..." else "⏳ Amistad enviada"
                            binding.btnPreviewFriendAction.setTextColor(Color.parseColor("#B45309"))
                            binding.btnPreviewFriendAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#FEF3C7"))
                            binding.btnPreviewFriendAction.strokeColor = ColorStateList.valueOf(Color.parseColor("#FCD34D"))
                            binding.btnPreviewFriendAction.setOnClickListener { confirmCancelFriendRequestInline() }
                        }
                        FriendRelationStatus.FRIENDS -> {
                            binding.btnPreviewFriendAction.text = if (isSocialActionBusy) "Actualizando..." else "✓ Amigos"
                            binding.btnPreviewFriendAction.setTextColor(Color.parseColor("#047857"))
                            binding.btnPreviewFriendAction.backgroundTintList = ColorStateList.valueOf(Color.parseColor("#ECFDF5"))
                            binding.btnPreviewFriendAction.strokeColor = ColorStateList.valueOf(Color.parseColor("#A7F3D0"))
                            binding.btnPreviewFriendAction.setOnClickListener { confirmRemoveFriendInline() }
                        }
                        FriendRelationStatus.REQUEST_RECEIVED -> Unit
                    }
                }

                binding.spaceBetweenPrimaryActions.visibility =
                    if (showMessageBtn && showFriendBtn) View.VISIBLE else View.GONE
                binding.layoutPreviewPrimaryActions.visibility =
                    if (showMessageBtn || showFriendBtn) View.VISIBLE else View.GONE
            }
        }

        // Pintado inicial inmediato (0ms)
        renderAvatar()
        renderIdentityAndBusiness()
        renderActions()
        refreshAuthorizedContact()

        // 3. Sección exclusiva de Chat (fotos compartidas solo si existen + almacenamiento con Limpiar real)
        if (input.mode == Mode.CHAT_INFO && !isSpecialSystemTarget) {
            binding.layoutChatDetailsSection.visibility = View.VISIBLE
            bindChatDetailsSection(
                activity = activity,
                binding = binding,
                dialog = dialog,
                db = db,
                myUid = myUid,
                chatId = input.chatId,
                isDirectChat = input.isDirectChat
            )
        } else {
            binding.layoutChatDetailsSection.visibility = View.GONE
        }

        // 4. Enriquecimiento unificado en vivo desde Firestore (nombre canónico, Pro/VIP, verificado, tienda real y relación)
        if (!isSpecialSystemTarget) {
            activity.lifecycleScope.launch {
                runCatching {
                    val dirDoc = runCatching {
                        db.collection("user_directory").document(input.uid).get().await()
                    }.getOrNull()
                    val userDoc = db.collection("users").document(input.uid).get().await()
                    if (!dialog.isShowing || (!userDoc.exists() && (dirDoc == null || !dirDoc.exists()))) return@runCatching

                    val canonicalName = CanonicalUserIdentityResolver.resolveBestPeerName(
                        directoryName = CanonicalUserIdentityResolver.resolveFromDirectoryDocument(dirDoc),
                        userRootName = CanonicalUserIdentityResolver.resolveFromUserDocument(userDoc),
                        fallbackName = currentDisplayName,
                        title = currentBusinessTitle,
                        defaultFallback = currentDisplayName
                    )
                    if (canonicalName.isNotBlank()) {
                        currentDisplayName = canonicalName
                    }

                    // Plan (Normal / Pro / Premium) y Verificación Oficial completamente desacoplados
                    val identityState = UserPlanVisualHelper.resolveFromDocument(if (userDoc.exists()) userDoc else dirDoc!!)
                    currentPlanTier = identityState.planTier
                    currentIsVerified = identityState.isOfficiallyVerified

                    // Sincronizar metadatos públicos más recientes (clave en modo CHAT_INFO)
                    val remotePhoto = (dirDoc?.getString("photoUrl")?.takeIf { it.isNotBlank() }
                        ?: userDoc.getString("photoUrl"))?.trim().orEmpty()
                    if (remotePhoto.isNotEmpty() && remotePhoto != currentPhotoUrl) {
                        currentPhotoUrl = remotePhoto
                        renderAvatar()
                    }
                    val remoteUsername = userDoc.getString("username")?.trim().orEmpty()
                    if (remoteUsername.isNotEmpty()) currentUsername = remoteUsername

                    val remoteRole = userDoc.getString("accountRole")?.trim()?.uppercase(Locale.ROOT).orEmpty()
                    if (remoteRole.isNotEmpty()) currentAccountRole = remoteRole

                    val remoteTitle = userDoc.getString("businessTitle")?.trim().orEmpty()
                    if (remoteTitle.isNotEmpty()) currentBusinessTitle = remoteTitle

                    val remoteBizType = userDoc.getString("primaryBusinessType")?.trim()?.uppercase(Locale.ROOT).orEmpty()
                    val remoteBizOnline = (userDoc.getBoolean("primaryBusinessOnline") == true) &&
                        remoteBizType in setOf("PRODUCTS", "HOTEL", "LOANS")
                    currentPrimaryBizOnline = remoteBizOnline
                    currentPrimaryBizType = if (remoteBizOnline) remoteBizType else ""
                    currentPrimaryBizName = if (remoteBizOnline) userDoc.getString("primaryBusinessName")?.trim().orEmpty() else ""
                    currentPrimaryBizOwnerUid = if (remoteBizOnline) {
                        userDoc.getString("primaryBusinessOwnerUid")?.trim().orEmpty().ifBlank { input.uid }
                    } else {
                        ""
                    }
                    currentPublishedStoresCount = if (remoteBizOnline) {
                        ((userDoc.getLong("publishedStoresCount") ?: 1L).toInt()).coerceAtLeast(1)
                    } else {
                        0
                    }
                    currentBizLogoUrl = if (remoteBizOnline) {
                        userDoc.getString("businessLogoUrl")?.trim().orEmpty()
                    } else {
                        ""
                    }

                    userDoc.getBoolean("shareContactWithFriends")?.let { currentShareContactWithFriends = it }
                    userDoc.getString("messagePrivacy")?.let { currentMessagePrivacy = MessagePrivacy.fromValue(it) }

                    // En modo CHAT_INFO, cargar también estado real de amistad para mantener 100% coherencia
                    if (input.mode == Mode.CHAT_INFO && myUid.isNotBlank()) {
                        val friendDoc = db.collection("users").document(myUid)
                            .collection("friends").document(input.uid).get().await()
                        if (friendDoc.exists()) {
                            currentRelation = FriendRelationStatus.FRIENDS
                        } else {
                            val inReq = db.collection("friend_requests").document("${input.uid}_${myUid}").get().await()
                            if (inReq.exists() && inReq.getString("status") == "PENDING") {
                                currentRelation = FriendRelationStatus.REQUEST_RECEIVED
                                currentIncomingNote = inReq.getString("note")?.trim().orEmpty()
                            } else {
                                val outReq = db.collection("friend_requests").document("${myUid}_${input.uid}").get().await()
                                currentRelation = if (outReq.exists() && outReq.getString("status") == "PENDING") {
                                    FriendRelationStatus.REQUEST_SENT
                                } else {
                                    FriendRelationStatus.NONE
                                }
                            }
                        }
                    }

                    // Verificar también en Room si ya existe chat local en modo DIRECTORY (respaldo si aún no llegó el Flow)
                    if (input.mode == Mode.DIRECTORY && currentExistingChat == null && myUid.isNotBlank()) {
                        val chatId = ChatRelayManager.buildDirectChatId(myUid, input.uid)
                        val localChat = withContext(Dispatchers.IO) {
                            runCatching {
                                ChatDatabase.getInstance(activity).chatDao().getChat(myUid, chatId)
                            }.getOrNull()
                        }
                        if (localChat != null && !localChat.isDeletedLocally) {
                            currentExistingChat = UserRelationshipResolver.ExistingChatSummary(
                                exists = true,
                                requestStatus = localChat.requestStatus,
                                requestedBy = localChat.requestedBy,
                                hasMessageHistory = localChat.lastMessageText.isNotBlank() || localChat.lastMessageTime > 0L,
                                isDeletedLocally = localChat.isDeletedLocally
                            )
                        }
                    }

                    if (dialog.isShowing) {
                        renderIdentityAndBusiness()
                        renderActions()
                        refreshAuthorizedContact()
                    }
                }
            }
        }

        dialog.setOnShowListener {
            val sheet = dialog.findViewById<View>(com.google.android.material.R.id.design_bottom_sheet)
            sheet?.setBackgroundColor(Color.TRANSPARENT)
        }
        dialog.show()
    }

    private fun bindChatDetailsSection(
        activity: BaseActivity,
        binding: DialogUserProfilePreviewBinding,
        dialog: BottomSheetDialog,
        db: FirebaseFirestore,
        myUid: String,
        chatId: String,
        isDirectChat: Boolean
    ) {
        fun refreshStorageAndMedia() {
            activity.lifecycleScope.launch(Dispatchers.IO) {
                var totalBytes = 0L
                val chatMediaDir = if (isDirectChat && myUid.isNotBlank() && chatId.isNotBlank()) {
                    ChatMediaStorageHelper.getChatMediaDir(activity, myUid, chatId)
                } else {
                    null
                }
                if (chatMediaDir != null && chatMediaDir.exists()) {
                    chatMediaDir.walkTopDown().forEach { if (it.isFile) totalBytes += it.length() }
                }

                val photoUrls = if (isDirectChat && myUid.isNotBlank() && chatId.isNotBlank()) {
                    runCatching {
                        ChatDatabase.getInstance(activity).chatDao()
                            .getMessagesForChat(myUid, chatId)
                            .filter { it.messageType == "IMAGE" }
                            .mapNotNull { m ->
                                m.localMediaPath?.takeIf { File(it).exists() } ?: m.remoteMediaTempUrl
                            }
                            .filter { it.isNotBlank() }
                    }.getOrDefault(emptyList())
                } else {
                    emptyList()
                }

                withContext(Dispatchers.Main) {
                    if (!dialog.isShowing) return@withContext
                    if (totalBytes > 0L) {
                        val sizeText = ChatMediaStorageHelper.formatSize(totalBytes)
                        binding.tvStorageUsed.text = "$sizeText en archivos locales de este chat"
                        binding.btnClearChatMedia.visibility = View.VISIBLE
                        binding.btnClearChatMedia.setOnClickListener {
                            AlertDialog.Builder(activity)
                                .setTitle("Limpiar archivos locales")
                                .setMessage("Se borrarán las imágenes/archivos en caché de este chat ($sizeText) para liberar espacio. Tus mensajes de texto se mantendrán intactos.")
                                .setPositiveButton("Limpiar") { _, _ ->
                                    activity.lifecycleScope.launch(Dispatchers.IO) {
                                        chatMediaDir?.walkTopDown()?.forEach { file ->
                                            if (file.isFile) runCatching { file.delete() }
                                        }
                                        withContext(Dispatchers.Main) {
                                            Toast.makeText(activity, "Espacio liberado ($sizeText)", Toast.LENGTH_SHORT).show()
                                            refreshStorageAndMedia()
                                        }
                                    }
                                }
                                .setNegativeButton("Cancelar", null)
                                .show()
                        }
                    } else {
                        binding.tvStorageUsed.text = "Sin archivos multimedia locales (0 KB)"
                        binding.btnClearChatMedia.visibility = View.GONE
                    }

                    if (isDirectChat) {
                        bindSharedPhotosList(activity, binding, photoUrls)
                    }
                }
            }
        }

        refreshStorageAndMedia()

        if (!isDirectChat && chatId.isNotBlank()) {
            db.collection("orders").document(chatId).collection("messages")
                .whereEqualTo("type", "IMAGE")
                .get()
                .addOnSuccessListener { snap ->
                    if (!dialog.isShowing) return@addOnSuccessListener
                    val photoUrls = snap.documents
                        .mapNotNull { it.getString("imageUrl") }
                        .filter { it.isNotBlank() }
                    bindSharedPhotosList(activity, binding, photoUrls)
                }
        }
    }

    private fun bindSharedPhotosList(
        activity: BaseActivity,
        binding: DialogUserProfilePreviewBinding,
        photoUrls: List<String>
    ) {
        if (photoUrls.isNotEmpty()) {
            binding.layoutSharedPhotosSection.visibility = View.VISIBLE
            binding.tvSharedPhotosTitle.text = "Fotos compartidas (${photoUrls.size})"
            binding.rvSharedPhotos.adapter = SharedMediaThumbAdapter(photoUrls) { url ->
                showFullScreenImageDialog(activity, url)
            }
        } else {
            binding.layoutSharedPhotosSection.visibility = View.GONE
        }
    }

    private fun openPublishedStoreDefault(
        activity: BaseActivity,
        db: FirebaseFirestore,
        ownerUid: String,
        primaryType: String,
        primaryName: String,
        publishedStoresCount: Int,
        userDisplayName: String
    ) {
        if (publishedStoresCount <= 1 && primaryType in setOf("PRODUCTS", "HOTEL", "LOANS")) {
            val intent = Intent(activity, StoreProfileActivity::class.java).apply {
                putExtra("STORE_ID", ownerUid)
                putExtra("STORE_NAME", primaryName)
                putExtra("FORCE_RUBRO", primaryType)
            }
            activity.startActivity(intent)
            return
        }

        activity.lifecycleScope.launch {
            try {
                val snap = db.collection("users").document(ownerUid).collection("settings").get().await()
                val stores = snap.documents.mapNotNull { doc ->
                    val bType = AccountRoleResolver.normalizeBusinessType(doc.getString("business_type"), doc.id)
                    if (bType.isEmpty()) return@mapNotNull null
                    val rawOnline = doc.get("is_online") ?: doc.get("is_online_store")
                    val isOnline = (rawOnline as? Boolean == true) || rawOnline?.toString().equals("true", ignoreCase = true)
                    val isBanned = ModerationReportHelper.isDocBanned(doc)
                    val sName = (doc.getString("business_name") ?: doc.getString("${bType}_name") ?: "").trim()
                    if (!isOnline || isBanned || !AccountRoleResolver.isMeaningfulBusinessName(sName)) return@mapNotNull null
                    Triple(
                        bType,
                        sName,
                        when (bType) {
                            "HOTEL" -> "🏨 Hospedaje"
                            "LOANS" -> "💰 Préstamos"
                            else -> "🛒 Tienda"
                        }
                    )
                }
                when {
                    stores.isEmpty() -> {
                        Toast.makeText(activity, "Esta tienda ya no está publicada en el Mercado", Toast.LENGTH_SHORT).show()
                    }
                    stores.size == 1 -> {
                        val (bType, sName, _) = stores.first()
                        val intent = Intent(activity, StoreProfileActivity::class.java).apply {
                            putExtra("STORE_ID", ownerUid)
                            putExtra("STORE_NAME", sName)
                            putExtra("FORCE_RUBRO", bType)
                        }
                        activity.startActivity(intent)
                    }
                    else -> {
                        val labels = stores.map { "${it.third} · ${it.second}" }.toTypedArray()
                        AlertDialog.Builder(activity)
                            .setTitle("Tiendas publicadas de $userDisplayName")
                            .setItems(labels) { _, which ->
                                val (bType, sName, _) = stores[which]
                                val intent = Intent(activity, StoreProfileActivity::class.java).apply {
                                    putExtra("STORE_ID", ownerUid)
                                    putExtra("STORE_NAME", sName)
                                    putExtra("FORCE_RUBRO", bType)
                                }
                                activity.startActivity(intent)
                            }
                            .setNegativeButton("Cancelar", null)
                            .show()
                    }
                }
            } catch (_: Exception) {
                if (primaryType.isNotBlank()) {
                    val intent = Intent(activity, StoreProfileActivity::class.java).apply {
                        putExtra("STORE_ID", ownerUid)
                        putExtra("STORE_NAME", primaryName)
                        putExtra("FORCE_RUBRO", primaryType)
                    }
                    activity.startActivity(intent)
                }
            }
        }
    }

    private fun copyToClipboard(context: Context, label: String, text: String) {
        runCatching {
            val clipboard = context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager
            clipboard.setPrimaryClip(ClipData.newPlainText(label, text))
            Toast.makeText(context, "$label copiado", Toast.LENGTH_SHORT).show()
        }
    }

    fun showFullScreenImageDialog(activity: BaseActivity, imageUrl: String?) {
        if (imageUrl.isNullOrBlank()) return
        val dialog = Dialog(activity, android.R.style.Theme_Black_NoTitleBar_Fullscreen)
        val view = activity.layoutInflater.inflate(R.layout.dialog_full_screen_image, null)
        dialog.setContentView(view)

        val ivFull = view.findViewById<ImageView>(R.id.ivFullScreenPhoto)
        val pbFull = view.findViewById<ProgressBar>(R.id.pbFullScreenPhoto)
        val btnClose = view.findViewById<View>(R.id.btnCloseFullScreenPhoto)

        Glide.with(activity)
            .load(imageUrl)
            .listener(object : RequestListener<Drawable> {
                override fun onLoadFailed(
                    e: GlideException?,
                    model: Any?,
                    target: Target<Drawable>,
                    isFirstResource: Boolean
                ): Boolean {
                    pbFull.visibility = View.GONE
                    return false
                }

                override fun onResourceReady(
                    resource: Drawable,
                    model: Any,
                    target: Target<Drawable>?,
                    dataSource: DataSource,
                    isFirstResource: Boolean
                ): Boolean {
                    pbFull.visibility = View.GONE
                    return false
                }
            })
            .into(ivFull)

        btnClose.setOnClickListener { dialog.dismiss() }
        view.setOnClickListener { dialog.dismiss() }
        dialog.show()
    }

    private class SharedMediaThumbAdapter(
        private val urls: List<String>,
        private val onPhotoClick: (String) -> Unit
    ) : RecyclerView.Adapter<SharedMediaThumbAdapter.ViewHolder>() {

        class ViewHolder(view: View) : RecyclerView.ViewHolder(view) {
            val iv: ImageView = view.findViewById(R.id.ivChatMessageImage)
        }

        override fun onCreateViewHolder(parent: ViewGroup, viewType: Int): ViewHolder {
            val v = LayoutInflater.from(parent.context).inflate(R.layout.item_chat_image, parent, false)
            val density = parent.resources.displayMetrics.density
            v.layoutParams = RecyclerView.LayoutParams((92 * density).toInt(), (92 * density).toInt()).apply {
                marginEnd = (8 * density).toInt()
            }
            return ViewHolder(v)
        }

        override fun onBindViewHolder(holder: ViewHolder, position: Int) {
            val url = urls[position]
            Glide.with(holder.itemView.context)
                .load(url)
                .apply(GlideHelper.getOptions(holder.itemView.context))
                .centerCrop()
                .into(holder.iv)
            holder.itemView.setOnClickListener { onPhotoClick(url) }
        }

        override fun getItemCount(): Int = urls.size
    }
}
