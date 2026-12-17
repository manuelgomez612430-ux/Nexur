package com.gomezmart.app.util

import android.content.Intent
import java.util.UUID

enum class NexiAlertSeverity(val priority: Int) {
    EMERGENCY(3),
    WARNING(2),
    INFO(1)
}

enum class NexiBusinessModule {
    HOTEL,
    PRODUCTS,
    LOANS
}

enum class NexiActionStyle {
    DANGER,
    PRIMARY,
    SUCCESS,
    SECONDARY,
    WHATSAPP,
    LINK
}

enum class NexiInlineActionType {
    // Hotel inline agent skills
    HOTEL_CHECK_OUT,
    HOTEL_EXTEND_STAY,
    HOTEL_REGISTER_PAYMENT,
    HOTEL_ADD_CHARGE,
    HOTEL_MARK_CLEAN,
    HOTEL_MARK_DIRTY,
    HOTEL_RESOLVE_MAINTENANCE,
    HOTEL_QUICK_CHECK_IN,
    HOTEL_OVERVIEW,
    HOTEL_WHATSAPP_GUEST,
    HOTEL_CALL_GUEST,
    HOTEL_SEND_RECEIPT_WHATSAPP,
    HOTEL_OPEN_ROOM,
    HOTEL_OPEN_BOOKINGS,
    HOTEL_OPEN_MAINTENANCE,
    HOTEL_REGISTER_EXPENSE,
    HOTEL_CREATE_RESERVATION,
    HOTEL_CANCEL_RESERVATION,
    HOTEL_MOVE_RESERVATION,

    // Products inline agent skills
    PRODUCTS_QUICK_SALE,
    PRODUCTS_PAY_DEBTOR,
    PRODUCTS_RESTOCK_PRODUCT,
    PRODUCTS_CREATE_PRODUCT,
    PRODUCTS_CREDIT_SALE,
    PRODUCTS_UPDATE_PRODUCT,
    PRODUCTS_MULTI_SALE,
    PRODUCTS_CLOSE_CASH,
    PRODUCTS_SHARE_LAST_RECEIPT,
    PRODUCTS_SET_CLOSE_REMINDER,
    PRODUCTS_ADVANCE_ORDER,
    GENERAL_SET_GOAL,
    PRODUCTS_SCAN_INVOICE,
    GENERAL_OPEN_CHAT,
    PRODUCTS_PHOTO_SEARCH,
    PRODUCTS_PHOTO_LIST,
    GENERAL_APPLY_SETTING,
    GENERAL_WHATSAPP_MESSAGE,
    GENERAL_TEAM_TASK,
    GENERAL_MONTH_REPORT,
    GENERAL_REPLY_CUSTOMER,
    PRODUCTS_EDIT_PRODUCT_PHOTO,
    PRODUCTS_PAY_COMMITMENT,
    PRODUCTS_REGISTER_EXPENSE,
    PRODUCTS_CASH_SUMMARY,
    PRODUCTS_LOW_STOCK_LIST,
    PRODUCTS_WHATSAPP_DEBTOR,
    PRODUCTS_OPEN_SALES,
    PRODUCTS_OPEN_DEBTORS,
    PRODUCTS_OPEN_INVENTORY,
    PRODUCTS_OPEN_COMMITMENTS,

    // Loans inline agent skills
    LOANS_COLLECT_INSTALLMENT,
    LOANS_POSTPONE_INSTALLMENT,
    LOANS_REGISTER_EXPENSE,
    LOANS_CLIENT_SUMMARY,
    LOANS_TODAY_SUMMARY,
    LOANS_WHATSAPP_CLIENT,
    LOANS_CALL_CLIENT,
    LOANS_OPEN_COLLECTIONS,
    LOANS_OPEN_NEW_LOAN,
    LOANS_CREATE_LOAN,
    LOANS_REGISTER_CLIENT
}

data class NexiInlineAction(
    val id: String = UUID.randomUUID().toString(),
    val label: String,
    val type: NexiInlineActionType,
    val style: NexiActionStyle = NexiActionStyle.PRIMARY,
    val roomId: String? = null,
    val roomNumber: String? = null,
    val bookingId: String? = null,
    val entityId: String? = null,
    val entityName: String? = null,
    val phone: String? = null,
    val amount: Double = 0.0,
    val baseRate: Double = 0.0,
    val extraDays: Int = 1,
    val quantity: Int = 1,
    val paymentMethod: String = "EFECTIVO",
    val concept: String? = null,
    val receiptText: String? = null,
    val requiresInlineForm: Boolean = false,
    val consumesAiQuota: Boolean = false
)

data class NexiAlert(
    val id: String,
    val module: NexiBusinessModule,
    val severity: NexiAlertSeverity,
    val badgeLabel: String,
    val bubbleShortText: String,
    val title: String,
    val detailedMessage: String,
    val metadataLine: String? = null,
    val entityId: String? = null,
    val roomId: String? = null,
    val roomNumber: String? = null,
    val bookingId: String? = null,
    val guestOrClientName: String? = null,
    val phone: String? = null,
    val pendingBalance: Double = 0.0,
    val baseRate: Double = 0.0,
    val actions: List<NexiInlineAction> = emptyList()
)

data class NexiUndoToken(
    val id: String = UUID.randomUUID().toString(),
    val label: String = "Deshacer"
)

data class NexiActionOutcome(
    val success: Boolean,
    val message: String,
    val reactionType: NexiHotelBrain.ReactionType = NexiHotelBrain.ReactionType.NONE,
    val soundType: NexiHotelBrain.SoundType = NexiHotelBrain.SoundType.POP,
    val dataChanged: Boolean = false,
    val followUpActions: List<NexiInlineAction> = emptyList(),
    val undoToken: NexiUndoToken? = null,
    val openIntent: Intent? = null,
    val shouldDismissSheet: Boolean = false
)

data class NexiChatEntry(
    val id: String = UUID.randomUUID().toString(),
    val isUser: Boolean,
    val text: String,
    val badge: String? = null,
    val isError: Boolean = false,
    val timestamp: Long = System.currentTimeMillis()
)
