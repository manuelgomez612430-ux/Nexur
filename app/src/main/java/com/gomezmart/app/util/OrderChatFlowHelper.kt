package com.gomezmart.app.util

import java.util.Locale

/**
 * Máquina de estados y reglas visuales canónicas para tarjetas de pedido en el chat,
 * repartos y seguimiento:
 * - Retiro en Local: `PENDING` → `ACCEPTED` → `READY_FOR_PICKUP` → `DELIVERED` (sin botón "Ver Ubicación").
 * - Delivery: `PENDING` → `ACCEPTED` → `EN_ROUTE` → `DELIVERED` (muestra "Ver Ubicación" solo si hay dirección/coordenadas).
 * - Comprador: puede cancelar solo mientras el pedido esté en `PENDING`.
 * - Estados finales (`DELIVERED`, `CANCELLED`): tarjeta bloqueada sin botones de acción.
 */
object OrderChatFlowHelper {

    const val STATUS_PENDING = "PENDING"
    const val STATUS_ACCEPTED = "ACCEPTED"
    const val STATUS_READY_FOR_PICKUP = "READY_FOR_PICKUP"
    const val STATUS_EN_ROUTE = "EN_ROUTE"
    const val STATUS_DELIVERED = "DELIVERED"
    const val STATUS_CANCELLED = "CANCELLED"
    /** «No se presentó»: final, lo pone el negocio desde Aceptado / Listo / En camino. */
    const val STATUS_NO_SHOW = "NO_SHOW"

    enum class StatusTone {
        NEUTRAL_PURPLE,
        INFO_AMBER,
        SUCCESS_GREEN,
        DANGER_RED
    }

    data class OrderActionSpec(
        val label: String,
        val targetStatus: String,
        val requiresConfirmation: Boolean = false,
        val isRejectionOrCancel: Boolean = false
    )

    data class OrderCardUiState(
        val effectiveStatus: String,
        val isPickup: Boolean,
        val isTerminal: Boolean,
        val headerLabel: String,
        val headerTone: StatusTone,
        val statusBannerText: String? = null,
        val statusBannerTone: StatusTone = StatusTone.NEUTRAL_PURPLE,
        val primaryAction: OrderActionSpec? = null,
        val secondaryDangerAction: OrderActionSpec? = null,
        val showLocationButton: Boolean = false,
        val locationButtonText: String = ""
    )

    fun normalizeStatus(raw: String?): String {
        return when (raw?.trim()?.uppercase(Locale.ROOT)) {
            STATUS_ACCEPTED -> STATUS_ACCEPTED
            STATUS_READY_FOR_PICKUP -> STATUS_READY_FOR_PICKUP
            STATUS_EN_ROUTE -> STATUS_EN_ROUTE
            STATUS_DELIVERED -> STATUS_DELIVERED
            STATUS_CANCELLED, "REJECTED" -> STATUS_CANCELLED
            STATUS_NO_SHOW -> STATUS_NO_SHOW
            else -> STATUS_PENDING
        }
    }

    /**
     * Determina si el pedido es Retiro en Local (sin envío a domicilio).
     */
    fun isLocalPickup(
        deliveryAddress: String?,
        deliveryLat: Double = 0.0,
        deliveryLng: Double = 0.0
    ): Boolean {
        val clean = deliveryAddress?.trim().orEmpty()
        val hasCoords = deliveryLat != 0.0 || deliveryLng != 0.0
        if (clean.isEmpty()) return !hasCoords

        val lower = clean.lowercase(Locale.ROOT)
        val mentionsPickup = lower == "retiro en local" ||
            lower.contains("retiro en local") ||
            lower.contains("recojo en local") ||
            lower.contains("recojo en tienda") ||
            lower.contains("retiro en tienda") ||
            lower == "pickup"
        return mentionsPickup && !hasCoords
    }

    /**
     * Solo se debe mostrar "Ver Ubicación" al vendedor cuando es Delivery real
     * con coordenadas válidas o una dirección física enviada por el cliente.
     */
    fun hasDeliverableLocation(
        deliveryAddress: String?,
        deliveryLat: Double = 0.0,
        deliveryLng: Double = 0.0
    ): Boolean {
        if (isLocalPickup(deliveryAddress, deliveryLat, deliveryLng)) return false
        return deliveryLat != 0.0 || deliveryLng != 0.0 || !deliveryAddress.isNullOrBlank()
    }

    fun isTerminalStatus(status: String?): Boolean {
        val s = normalizeStatus(status)
        return s == STATUS_DELIVERED || s == STATUS_CANCELLED || s == STATUS_NO_SHOW
    }

    /**
     * Valida si la transición de estado es legal según el rol y la modalidad.
     * Se usa dentro de la transacción de Firestore para impedir acciones duplicadas o fuera de orden.
     */
    fun isValidTransition(
        currentStatusRaw: String?,
        nextStatusRaw: String?,
        isBuyer: Boolean,
        isPickup: Boolean
    ): Boolean {
        val current = normalizeStatus(currentStatusRaw)
        val next = normalizeStatus(nextStatusRaw)
        if (current == next) return false
        if (isTerminalStatus(current)) return false

        if (isBuyer) {
            return current == STATUS_PENDING && next == STATUS_CANCELLED
        }
        if (next == STATUS_NO_SHOW) {
            return current == STATUS_ACCEPTED || current == STATUS_READY_FOR_PICKUP || current == STATUS_EN_ROUTE
        }

        return when (current) {
            STATUS_PENDING -> next == STATUS_ACCEPTED || next == STATUS_CANCELLED
            STATUS_ACCEPTED -> when (next) {
                STATUS_READY_FOR_PICKUP -> isPickup
                STATUS_EN_ROUTE -> !isPickup
                STATUS_DELIVERED, STATUS_CANCELLED -> true
                else -> false
            }
            STATUS_READY_FOR_PICKUP -> next == STATUS_DELIVERED || next == STATUS_CANCELLED
            STATUS_EN_ROUTE -> next == STATUS_DELIVERED || next == STATUS_CANCELLED
            else -> false
        }
    }

    /**
     * Resuelve exactamente qué encabezado, banner y botones debe mostrar la tarjeta del pedido en el chat.
     */
    fun resolveCardUiState(
        rawStatus: String?,
        isBuyer: Boolean,
        deliveryAddress: String?,
        deliveryLat: Double,
        deliveryLng: Double,
        cancelledBy: String = "",
        cancellationReason: String = ""
    ): OrderCardUiState {
        val status = normalizeStatus(rawStatus)
        val isPickup = isLocalPickup(deliveryAddress, deliveryLat, deliveryLng)
        val hasLocation = hasDeliverableLocation(deliveryAddress, deliveryLat, deliveryLng)
        val cleanReason = cancellationReason.trim()
        val wasBuyerCancel = cancelledBy.equals("BUYER", ignoreCase = true)

        if (isBuyer) {
            return when (status) {
                STATUS_PENDING -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = isPickup,
                    isTerminal = false,
                    headerLabel = "PEDIDO ENVIADO · PENDIENTE ⏳",
                    headerTone = StatusTone.NEUTRAL_PURPLE,
                    statusBannerText = tr(com.gomezmart.app.R.string.c_esperando_confirmacion_del_negocio),
                    statusBannerTone = StatusTone.INFO_AMBER,
                    primaryAction = null,
                    secondaryDangerAction = OrderActionSpec(
                        label = "Cancelar pedido",
                        targetStatus = STATUS_CANCELLED,
                        requiresConfirmation = true,
                        isRejectionOrCancel = true
                    ),
                    showLocationButton = false
                )
                STATUS_ACCEPTED -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = isPickup,
                    isTerminal = false,
                    headerLabel = "PEDIDO ACEPTADO ✅",
                    headerTone = StatusTone.SUCCESS_GREEN,
                    statusBannerText = if (isPickup) {
                        tr(com.gomezmart.app.R.string.c_aceptado_te_avisaremos_cuando_este_listo)
                    } else {
                        tr(com.gomezmart.app.R.string.c_aceptado_preparando_tu_pedido_para_envio)
                    },
                    statusBannerTone = StatusTone.SUCCESS_GREEN,
                    showLocationButton = !isPickup,
                    locationButtonText = "Hacer Seguimiento 🛵"
                )
                STATUS_READY_FOR_PICKUP -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = true,
                    isTerminal = false,
                    headerLabel = "LISTO PARA RECOGER 📦",
                    headerTone = StatusTone.SUCCESS_GREEN,
                    statusBannerText = tr(com.gomezmart.app.R.string.c_tu_pedido_ya_esta_listo_puedes),
                    statusBannerTone = StatusTone.SUCCESS_GREEN,
                    showLocationButton = false
                )
                STATUS_EN_ROUTE -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = false,
                    isTerminal = false,
                    headerLabel = "PEDIDO EN CAMINO 🛵",
                    headerTone = StatusTone.INFO_AMBER,
                    statusBannerText = tr(com.gomezmart.app.R.string.c_tu_pedido_ya_va_en_camino),
                    statusBannerTone = StatusTone.INFO_AMBER,
                    showLocationButton = !isPickup,
                    locationButtonText = "Hacer Seguimiento 🛵"
                )
                STATUS_DELIVERED -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = isPickup,
                    isTerminal = true,
                    headerLabel = "PEDIDO ENTREGADO ✅",
                    headerTone = StatusTone.SUCCESS_GREEN,
                    statusBannerText = tr(com.gomezmart.app.R.string.c_pedido_completado_y_entregado),
                    statusBannerTone = StatusTone.SUCCESS_GREEN,
                    showLocationButton = false
                )
                STATUS_NO_SHOW -> OrderCardUiState(
                    effectiveStatus = status,
                    isPickup = isPickup,
                    isTerminal = true,
                    headerLabel = "NO SE PRESENTÓ 🚷",
                    headerTone = StatusTone.DANGER_RED,
                    statusBannerText = tr(com.gomezmart.app.R.string.c_el_negocio_indico_que_no_recibiste),
                    statusBannerTone = StatusTone.DANGER_RED,
                    showLocationButton = false
                )
                else -> {
                    val base = if (wasBuyerCancel) tr(com.gomezmart.app.R.string.c_cancelaste_este_pedido) else tr(com.gomezmart.app.R.string.c_pedido_rechazado_por_el_negocio)
                    val banner = if (cleanReason.isNotEmpty()) "$base · $cleanReason" else base
                    OrderCardUiState(
                        effectiveStatus = STATUS_CANCELLED,
                        isPickup = isPickup,
                        isTerminal = true,
                        headerLabel = if (wasBuyerCancel) "PEDIDO CANCELADO 🚫" else "PEDIDO RECHAZADO 🚫",
                        headerTone = StatusTone.DANGER_RED,
                        statusBannerText = banner,
                        statusBannerTone = StatusTone.DANGER_RED,
                        showLocationButton = false
                    )
                }
            }
        }

        // Vista del Vendedor / Colaborador
        return when (status) {
            STATUS_PENDING -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = isPickup,
                isTerminal = false,
                headerLabel = "NUEVO PEDIDO RECIBIDO 🔔",
                headerTone = StatusTone.NEUTRAL_PURPLE,
                primaryAction = OrderActionSpec(
                    label = "Aceptar Pedido ✅",
                    targetStatus = STATUS_ACCEPTED,
                    requiresConfirmation = false
                ),
                secondaryDangerAction = OrderActionSpec(
                    label = "Rechazar Pedido",
                    targetStatus = STATUS_CANCELLED,
                    requiresConfirmation = true,
                    isRejectionOrCancel = true
                ),
                showLocationButton = hasLocation,
                locationButtonText = "Ver Ubicación 📍"
            )
            STATUS_ACCEPTED -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = isPickup,
                isTerminal = false,
                headerLabel = "PEDIDO ACEPTADO ✅",
                headerTone = StatusTone.SUCCESS_GREEN,
                statusBannerText = if (isPickup) {
                    tr(com.gomezmart.app.R.string.c_en_preparacion_retiro_en_local)
                } else {
                    tr(com.gomezmart.app.R.string.c_en_preparacion_envio_por_delivery)
                },
                statusBannerTone = StatusTone.SUCCESS_GREEN,
                primaryAction = if (isPickup) {
                    OrderActionSpec(
                        label = tr(com.gomezmart.app.R.string.c_listo_para_recoger_2),
                        targetStatus = STATUS_READY_FOR_PICKUP,
                        requiresConfirmation = false
                    )
                } else {
                    OrderActionSpec(
                        label = "Enviar / En camino 🛵",
                        targetStatus = STATUS_EN_ROUTE,
                        requiresConfirmation = false
                    )
                },
                secondaryDangerAction = OrderActionSpec(
                    label = "Anular pedido",
                    targetStatus = STATUS_CANCELLED,
                    requiresConfirmation = true,
                    isRejectionOrCancel = true
                ),
                showLocationButton = hasLocation,
                locationButtonText = "Ver Ubicación 📍"
            )
            STATUS_READY_FOR_PICKUP -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = true,
                isTerminal = false,
                headerLabel = "LISTO PARA RECOGER 📦",
                headerTone = StatusTone.SUCCESS_GREEN,
                statusBannerText = tr(com.gomezmart.app.R.string.c_cliente_avisado_esperando_recojo_en_loca),
                statusBannerTone = StatusTone.INFO_AMBER,
                primaryAction = OrderActionSpec(
                    label = "Confirmar entrega ✅",
                    targetStatus = STATUS_DELIVERED,
                    requiresConfirmation = true
                ),
                secondaryDangerAction = OrderActionSpec(
                    label = "Anular pedido",
                    targetStatus = STATUS_CANCELLED,
                    requiresConfirmation = true,
                    isRejectionOrCancel = true
                ),
                showLocationButton = false
            )
            STATUS_EN_ROUTE -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = false,
                isTerminal = false,
                headerLabel = "PEDIDO EN CAMINO 🛵",
                headerTone = StatusTone.INFO_AMBER,
                statusBannerText = tr(com.gomezmart.app.R.string.c_en_ruta_hacia_el_cliente),
                statusBannerTone = StatusTone.INFO_AMBER,
                primaryAction = OrderActionSpec(
                    label = "Confirmar entrega ✅",
                    targetStatus = STATUS_DELIVERED,
                    requiresConfirmation = true
                ),
                secondaryDangerAction = OrderActionSpec(
                    label = "Anular pedido",
                    targetStatus = STATUS_CANCELLED,
                    requiresConfirmation = true,
                    isRejectionOrCancel = true
                ),
                showLocationButton = hasLocation,
                locationButtonText = "Ver Ubicación 📍"
            )
            STATUS_DELIVERED -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = isPickup,
                isTerminal = true,
                headerLabel = "PEDIDO ENTREGADO ✅",
                headerTone = StatusTone.SUCCESS_GREEN,
                statusBannerText = tr(com.gomezmart.app.R.string.c_pedido_finalizado_y_entregado),
                statusBannerTone = StatusTone.SUCCESS_GREEN,
                showLocationButton = false
            )
            STATUS_NO_SHOW -> OrderCardUiState(
                effectiveStatus = status,
                isPickup = isPickup,
                isTerminal = true,
                headerLabel = "NO SE PRESENTÓ 🚷",
                headerTone = StatusTone.DANGER_RED,
                statusBannerText = tr(com.gomezmart.app.R.string.c_el_cliente_no_se_presento_quedo),
                statusBannerTone = StatusTone.DANGER_RED,
                showLocationButton = false
            )
            else -> {
                val base = if (wasBuyerCancel) tr(com.gomezmart.app.R.string.c_el_cliente_cancelo_este_pedido) else "🚫 Pedido rechazado"
                val banner = if (cleanReason.isNotEmpty()) "$base · $cleanReason" else base
                OrderCardUiState(
                    effectiveStatus = STATUS_CANCELLED,
                    isPickup = isPickup,
                    isTerminal = true,
                    headerLabel = if (wasBuyerCancel) "PEDIDO CANCELADO 🚫" else "PEDIDO RECHAZADO 🚫",
                    headerTone = StatusTone.DANGER_RED,
                    statusBannerText = banner,
                    statusBannerTone = StatusTone.DANGER_RED,
                    showLocationButton = false
                )
            }
        }
    }

    fun buildAutoChatMessage(
        nextStatusRaw: String,
        isPickup: Boolean,
        isBuyer: Boolean,
        reason: String = ""
    ): String {
        val status = normalizeStatus(nextStatusRaw)
        val cleanReason = reason.trim()
        return when (status) {
            STATUS_ACCEPTED -> if (isPickup) {
                tr(com.gomezmart.app.R.string.c_he_aceptado_tu_pedido_te_avisare)
            } else {
                tr(com.gomezmart.app.R.string.c_he_aceptado_tu_pedido_lo_estamos)
            }
            STATUS_READY_FOR_PICKUP ->
                tr(com.gomezmart.app.R.string.c_tu_pedido_ya_esta_listo_puedes_2)
            STATUS_EN_ROUTE ->
                tr(com.gomezmart.app.R.string.c_tu_pedido_ya_esta_en_camino)
            STATUS_DELIVERED ->
                tr(com.gomezmart.app.R.string.c_pedido_entregado_gracias_por_tu_compra)
            STATUS_NO_SHOW ->
                tr(com.gomezmart.app.R.string.c_marque_este_pedido_como_no_se)
            STATUS_CANCELLED -> if (isBuyer) {
                if (cleanReason.isNotEmpty()) tr(com.gomezmart.app.R.string.c_he_cancelado_mi_pedido_motivo, cleanReason)
                else tr(com.gomezmart.app.R.string.c_he_cancelado_mi_pedido)
            } else {
                if (cleanReason.isNotEmpty()) tr(com.gomezmart.app.R.string.c_lo_siento_el_pedido_fue_rechazado, cleanReason)
                else tr(com.gomezmart.app.R.string.c_lo_siento_no_pudimos_procesar_este)
            }
            else -> ""
        }
    }

    fun formatBadgeForList(statusRaw: String?): String {
        return when (normalizeStatus(statusRaw)) {
            STATUS_PENDING -> "PENDIENTE"
            STATUS_ACCEPTED -> "ACEPTADO"
            STATUS_READY_FOR_PICKUP -> "LISTO PARA RECOGER"
            STATUS_EN_ROUTE -> "EN CAMINO"
            STATUS_DELIVERED -> "ENTREGADO"
            STATUS_CANCELLED -> "CANCELADO"
            STATUS_NO_SHOW -> tr(com.gomezmart.app.R.string.c_no_se_presento_3)
            else -> statusRaw.orEmpty()
        }
    }
}
