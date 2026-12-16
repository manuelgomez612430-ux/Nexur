package com.gomezmart.app.util

import com.gomezmart.app.data.FriendRelationStatus
import com.gomezmart.app.data.MessagePrivacy

/**
 * Fuente única de verdad para resolver la coherencia entre:
 * - Estado de conversación (chats locales activos/históricos vs. solicitudes de mensaje)
 * - Estado de amistad (NONE / REQUEST_SENT / REQUEST_RECEIVED / FRIENDS)
 * - Privacidad de mensajería y tiendas publicadas
 *
 * Garantiza que la Lista de Comunidad, la Ficha de Perfil (Comunidad y Chat)
 * y ChatActivity jamás se contradigan ni degraden chats existentes de versiones anteriores.
 */
object UserRelationshipResolver {

    enum class ConversationState {
        /** Ya existe una conversación aceptada o historial real previo (incl. versiones anteriores). */
        ACTIVE_CHAT,
        /** No hay chat previo, pero puede escribir directo (son amigos o tiene tienda/colaboración). */
        DIRECT_ALLOWED,
        /** Existe una solicitud de mensaje pendiente enviada por mí. */
        MESSAGE_REQUEST_SENT,
        /** Existe una solicitud de mensaje pendiente enviada por la otra persona. */
        MESSAGE_REQUEST_RECEIVED,
        /** Sin chat previo ni amistad; permite enviar 1er mensaje como solicitud. */
        CAN_SEND_MESSAGE_REQUEST,
        /** Sin chat previo y su privacidad bloquea mensajes (FRIENDS_ONLY o NOBODY). */
        BLOCKED_BY_PRIVACY
    }

    enum class RowQuickAction {
        OPEN_CHAT,
        OPEN_STORE,
        SEND_FRIEND_REQUEST,
        CANCEL_FRIEND_REQUEST,
        ACCEPT_OR_REJECT_INCOMING_FRIEND
    }

    data class ExistingChatSummary(
        val exists: Boolean = false,
        val requestStatus: String = "ACCEPTED",
        val requestedBy: String = "",
        val hasMessageHistory: Boolean = false,
        val isDeletedLocally: Boolean = false
    )

    data class DirectoryRowPresentation(
        val quickAction: RowQuickAction,
        val badgeText: String,
        val badgeStyle: BadgeStyle,
        val secondaryStatusHint: String = "",
        val openAsMessageRequest: Boolean = false
    )

    enum class BadgeStyle {
        EMERALD,
        AMBER,
        PURPLE
    }

    data class ProfileMessageActionUi(
        val conversationState: ConversationState,
        val showButton: Boolean,
        val buttonText: String,
        val helperNotice: String = "",
        val openAsMessageRequest: Boolean = false
    )

    /**
     * Resuelve el estado real de mensajería respetando chats existentes/históricos.
     */
    fun resolveConversationState(
        myUid: String,
        relation: FriendRelationStatus,
        isOwnerOrCollaborator: Boolean,
        messagePrivacy: MessagePrivacy,
        existingChat: ExistingChatSummary?
    ): ConversationState {
        val chat = existingChat?.takeIf { it.exists && !it.isDeletedLocally }

        if (chat != null) {
            val status = chat.requestStatus.trim().uppercase()
            when {
                // Conversación ya aceptada o sin marca PENDING/REJECTED pero con historial previo
                status == "ACCEPTED" || (status != "PENDING" && status != "REJECTED" && chat.hasMessageHistory) -> {
                    return ConversationState.ACTIVE_CHAT
                }
                status == "PENDING" -> {
                    val isIncoming = chat.requestedBy.isNotBlank() && myUid.isNotBlank() && chat.requestedBy != myUid
                    return if (isIncoming) {
                        ConversationState.MESSAGE_REQUEST_RECEIVED
                    } else {
                        ConversationState.MESSAGE_REQUEST_SENT
                    }
                }
                // Si fue REJECTED anteriormente, cae a reglas normales (amigos/tienda/privacidad)
            }
        }

        if (relation == FriendRelationStatus.FRIENDS || isOwnerOrCollaborator) {
            return ConversationState.DIRECT_ALLOWED
        }

        return when (messagePrivacy) {
            MessagePrivacy.FRIENDS_ONLY,
            MessagePrivacy.NOBODY -> ConversationState.BLOCKED_BY_PRIVACY
            MessagePrivacy.EVERYONE_WITH_REQUEST -> ConversationState.CAN_SEND_MESSAGE_REQUEST
        }
    }

    /**
     * Resuelve el botón y aviso de mensajería para la ficha de perfil (modo Comunidad).
     */
    fun resolveProfileMessageAction(
        myUid: String,
        relation: FriendRelationStatus,
        isOwnerOrCollaborator: Boolean,
        messagePrivacy: MessagePrivacy,
        existingChat: ExistingChatSummary?
    ): ProfileMessageActionUi {
        val state = resolveConversationState(
            myUid = myUid,
            relation = relation,
            isOwnerOrCollaborator = isOwnerOrCollaborator,
            messagePrivacy = messagePrivacy,
            existingChat = existingChat
        )

        return when (state) {
            ConversationState.ACTIVE_CHAT -> ProfileMessageActionUi(
                conversationState = state,
                showButton = true,
                buttonText = "Abrir chat",
                helperNotice = "",
                openAsMessageRequest = false
            )
            ConversationState.DIRECT_ALLOWED -> ProfileMessageActionUi(
                conversationState = state,
                showButton = true,
                buttonText = "Mensaje",
                helperNotice = "",
                openAsMessageRequest = false
            )
            ConversationState.MESSAGE_REQUEST_SENT -> ProfileMessageActionUi(
                conversationState = state,
                showButton = true,
                buttonText = "Ver solicitud",
                helperNotice = "Tu primer mensaje espera aceptación",
                openAsMessageRequest = true
            )
            ConversationState.MESSAGE_REQUEST_RECEIVED -> ProfileMessageActionUi(
                conversationState = state,
                showButton = true,
                buttonText = "Ver mensaje",
                helperNotice = "Te envió una solicitud de mensaje",
                openAsMessageRequest = true
            )
            ConversationState.CAN_SEND_MESSAGE_REQUEST -> ProfileMessageActionUi(
                conversationState = state,
                showButton = true,
                buttonText = "Escribir",
                helperNotice = "El primer mensaje irá a sus solicitudes de chat",
                openAsMessageRequest = true
            )
            ConversationState.BLOCKED_BY_PRIVACY -> ProfileMessageActionUi(
                conversationState = state,
                showButton = false,
                buttonText = "",
                helperNotice = if (messagePrivacy == MessagePrivacy.NOBODY) {
                    tr(com.gomezmart.app.R.string.c_este_usuario_no_acepta_mensajes_nuevos)
                } else {
                    tr(com.gomezmart.app.R.string.c_agrega_como_amigo_para_enviarle_mensajes)
                },
                openAsMessageRequest = false
            )
        }
    }

    /**
     * Resuelve qué mostrar en cada fila de la lista de Comunidad para eliminar contradicciones
     * (por ejemplo: ya tienen chat activo + solicitud de amistad pendiente).
     */
    fun resolveDirectoryRowPresentation(
        myUid: String,
        relation: FriendRelationStatus,
        hasPublishedStore: Boolean,
        isOwnerOrCollaborator: Boolean,
        messagePrivacy: MessagePrivacy,
        existingChat: ExistingChatSummary?
    ): DirectoryRowPresentation {
        if (relation == FriendRelationStatus.REQUEST_RECEIVED) {
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.ACCEPT_OR_REJECT_INCOMING_FRIEND,
                badgeText = "Aceptar",
                badgeStyle = BadgeStyle.EMERALD
            )
        }

        val convState = resolveConversationState(
            myUid = myUid,
            relation = relation,
            isOwnerOrCollaborator = isOwnerOrCollaborator,
            messagePrivacy = messagePrivacy,
            existingChat = existingChat
        )

        if (relation == FriendRelationStatus.FRIENDS) {
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.OPEN_CHAT,
                badgeText = "💬 Chat",
                badgeStyle = BadgeStyle.EMERALD,
                openAsMessageRequest = false
            )
        }

        // Si ya existe conversación activa (p. ej. de versiones anteriores), el botón rápido
        // SIEMPRE permite entrar al chat; y si además hay solicitud de amistad enviada, se muestra
        // como micro-etiqueta clara debajo del rol sin tapar el acceso al chat.
        if (convState == ConversationState.ACTIVE_CHAT) {
            val hint = if (relation == FriendRelationStatus.REQUEST_SENT) {
                "⏳ Amistad enviada"
            } else {
                ""
            }
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.OPEN_CHAT,
                badgeText = "💬 Chat",
                badgeStyle = BadgeStyle.EMERALD,
                secondaryStatusHint = hint,
                openAsMessageRequest = false
            )
        }

        if (convState == ConversationState.MESSAGE_REQUEST_RECEIVED) {
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.OPEN_CHAT,
                badgeText = "📩 Mensaje",
                badgeStyle = BadgeStyle.PURPLE,
                secondaryStatusHint = if (relation == FriendRelationStatus.REQUEST_SENT) "⏳ Amistad enviada" else "",
                openAsMessageRequest = true
            )
        }

        if (relation == FriendRelationStatus.REQUEST_SENT) {
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.CANCEL_FRIEND_REQUEST,
                badgeText = "⏳ Amistad",
                badgeStyle = BadgeStyle.AMBER
            )
        }

        if (hasPublishedStore) {
            return DirectoryRowPresentation(
                quickAction = RowQuickAction.OPEN_STORE,
                badgeText = "🏪 Tienda",
                badgeStyle = BadgeStyle.PURPLE
            )
        }

        return DirectoryRowPresentation(
            quickAction = RowQuickAction.SEND_FRIEND_REQUEST,
            badgeText = "+ Conectar",
            badgeStyle = BadgeStyle.PURPLE
        )
    }

    /**
     * Determina si un chat cargado en ChatActivity ya es una conversación histórica establecida
     * (por ejemplo de versiones anteriores donde ambos participaron), para jamás degradarlo a PENDING.
     */
    fun shouldForceAcceptedConversation(
        myUid: String,
        localRequestStatus: String?,
        messageSenderIds: Collection<String>
    ): Boolean {
        if (localRequestStatus.equals("ACCEPTED", ignoreCase = true)) return true
        if (myUid.isBlank()) return false
        val hasMine = messageSenderIds.any { it == myUid }
        val hasOther = messageSenderIds.any {
            it.isNotBlank() && it != myUid && it != "SYSTEM" && it != "SYSTEM_NOTIFICATIONS"
        }
        return hasMine && hasOther
    }

    /**
     * Normaliza un teléfono para enlace `https://wa.me/...` (soporta números peruanos de 9 dígitos
     * y números con código de país internacional).
     */
    fun normalizeWhatsAppPhone(rawPhone: String): String {
        val trimmed = rawPhone.trim()
        if (trimmed.isEmpty()) return ""
        val digits = trimmed.filter { it.isDigit() }
        if (digits.length < 7) return ""
        return when {
            trimmed.startsWith("+") -> digits
            digits.length == 9 && digits.startsWith("9") -> "51$digits"
            else -> digits
        }
    }
}
