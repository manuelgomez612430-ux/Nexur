package com.gomezmart.app.util

import com.gomezmart.app.data.ProductStoreConfig
import java.util.Calendar
import java.util.Locale
import kotlin.math.max

/**
 * Motor puro (testeable sin dependencias de Android) para:
 * 1. Calcular el estado en vivo de una tienda (Abierto / Cierra pronto / Cerrado / Solo pedidos / Pausado).
 * 2. Formatear horarios semanales agrupados de forma limpia.
 * 3. Calcular tarifa de envío y progreso hacia envío gratis.
 */
object ProductStoreScheduleHelper {

    enum class LiveStatusType {
        OPEN,
        CLOSING_SOON,
        CLOSED,
        ORDERS_ONLY,
        PAUSED
    }

    data class LiveStoreStatus(
        val type: LiveStatusType,
        val headline: String,
        val shortMarketplaceTag: String,
        val isOpenForImmediateDelivery: Boolean
    )

    data class ShippingQuote(
        val deliverySupported: Boolean,
        val fee: Double,
        val isFree: Boolean,
        val amountRemainingForFree: Double,
        val summaryLabel: String
    )

    private val dayLabelsShort = mapOf(
        "MON" to "Lun",
        "TUE" to "Mar",
        "WED" to "Mié",
        "THU" to "Jue",
        "FRI" to "Vie",
        "SAT" to "Sáb",
        "SUN" to "Dom"
    )

    /**
     * Evalúa el estado en vivo usando la hora actual del calendario dado.
     */
    fun evaluateLiveStatus(
        config: ProductStoreConfig,
        calendar: Calendar = Calendar.getInstance()
    ): LiveStoreStatus {
        return when (config.availabilityMode) {
            ProductStoreConfig.AVAILABILITY_PAUSED -> LiveStoreStatus(
                type = LiveStatusType.PAUSED,
                headline = "Pausado temporalmente · Solo consulta",
                shortMarketplaceTag = "Pausado",
                isOpenForImmediateDelivery = false
            )
            ProductStoreConfig.AVAILABILITY_ORDERS_ONLY -> {
                val prep = config.preparationTimeLabel.ifBlank { "Pedidos programados" }
                LiveStoreStatus(
                    type = LiveStatusType.ORDERS_ONLY,
                    headline = "Solo pedidos online · $prep",
                    shortMarketplaceTag = "Pedidos online",
                    isOpenForImmediateDelivery = true
                )
            }
            ProductStoreConfig.AVAILABILITY_OPEN_NOW -> {
                val prep = config.preparationTimeLabel.ifBlank { "Atendiendo" }
                LiveStoreStatus(
                    type = LiveStatusType.OPEN,
                    headline = "Abierto ahora · $prep",
                    shortMarketplaceTag = "Abierto",
                    isOpenForImmediateDelivery = true
                )
            }
            else -> evaluateAutoSchedule(config, calendar)
        }
    }

    private fun evaluateAutoSchedule(config: ProductStoreConfig, calendar: Calendar): LiveStoreStatus {
        val schedule = config.weeklySchedule.ifEmpty { ProductStoreConfig.defaultWeeklySchedule() }
        val dayIndex = calendarDayToIndex(calendar.get(Calendar.DAY_OF_WEEK))
        val todayKey = ProductStoreConfig.DAY_KEYS[dayIndex]
        val nowMinutes = calendar.get(Calendar.HOUR_OF_DAY) * 60 + calendar.get(Calendar.MINUTE)

        val todayRange = parseRangeMinutes(schedule[todayKey])
        if (todayRange != null) {
            val (openMin, closeMin) = todayRange
            if (nowMinutes in openMin until closeMin) {
                val remaining = closeMin - nowMinutes
                val closeStr = formatMinutes(closeMin)
                return if (remaining <= 45) {
                    LiveStoreStatus(
                        type = LiveStatusType.CLOSING_SOON,
                        headline = tr(com.gomezmart.app.R.string.c_cierra_pronto_hasta_las, closeStr),
                        shortMarketplaceTag = "Cierra $closeStr",
                        isOpenForImmediateDelivery = true
                    )
                } else {
                    LiveStoreStatus(
                        type = LiveStatusType.OPEN,
                        headline = tr(com.gomezmart.app.R.string.c_abierto_ahora_cierra_a_las, closeStr),
                        shortMarketplaceTag = "Abierto",
                        isOpenForImmediateDelivery = true
                    )
                }
            } else if (nowMinutes < openMin) {
                val openStr = formatMinutes(openMin)
                return LiveStoreStatus(
                    type = LiveStatusType.CLOSED,
                    headline = tr(com.gomezmart.app.R.string.c_cerrado_abre_hoy_a_las, openStr),
                    shortMarketplaceTag = "Abre $openStr",
                    isOpenForImmediateDelivery = false
                )
            }
        }

        // Buscar el próximo día abierto
        for (offset in 1..7) {
            val nextIdx = (dayIndex + offset) % 7
            val nextKey = ProductStoreConfig.DAY_KEYS[nextIdx]
            val nextRange = parseRangeMinutes(schedule[nextKey])
            if (nextRange != null) {
                val openStr = formatMinutes(nextRange.first)
                val dayText = if (offset == 1) "mañana" else dayLabelsShort[nextKey].orEmpty()
                return LiveStoreStatus(
                    type = LiveStatusType.CLOSED,
                    headline = tr(com.gomezmart.app.R.string.c_cerrado_abre_a_las, dayText, openStr),
                    shortMarketplaceTag = "Cerrado",
                    isOpenForImmediateDelivery = false
                )
            }
        }

        return LiveStoreStatus(
            type = LiveStatusType.ORDERS_ONLY,
            headline = tr(com.gomezmart.app.R.string.c_atencion_por_pedido_consultar_horario),
            shortMarketplaceTag = "Por pedido",
            isOpenForImmediateDelivery = true
        )
    }

    /**
     * Agrupa días consecutivos con el mismo horario para mostrar una línea limpia.
     * Ej: "Lun–Vie: 08:00–20:00 · Sáb: 08:30–19:00 · Dom: Cerrado"
     */
    fun formatWeeklyScheduleSummary(schedule: Map<String, String>): String {
        val effective = schedule.ifEmpty { ProductStoreConfig.defaultWeeklySchedule() }
        val ordered = ProductStoreConfig.DAY_KEYS.map { key ->
            val raw = effective[key]?.trim().orEmpty()
            val normalized = if (raw.equals("CLOSED", ignoreCase = true) || raw.isBlank()) {
                "Cerrado"
            } else {
                raw.replace("-", "–")
            }
            key to normalized
        }

        val groups = mutableListOf<String>()
        var i = 0
        while (i < ordered.size) {
            val startKey = ordered[i].first
            val value = ordered[i].second
            var j = i
            while (j + 1 < ordered.size && ordered[j + 1].second == value) {
                j++
            }
            val startLabel = dayLabelsShort[startKey] ?: startKey
            val endLabel = dayLabelsShort[ordered[j].first] ?: ordered[j].first
            val rangeLabel = if (i == j) startLabel else "$startLabel–$endLabel"
            groups.add("$rangeLabel: $value")
            i = j + 1
        }
        return groups.joinToString(" · ")
    }

    /**
     * Calcula la tarifa de envío y cuánto falta para envío gratis.
     */
    fun calculateShipping(
        subtotal: Double,
        config: ProductStoreConfig,
        currencySymbol: String = "S/"
    ): ShippingQuote {
        if (!config.offersDelivery) {
            return ShippingQuote(
                deliverySupported = false,
                fee = 0.0,
                isFree = true,
                amountRemainingForFree = 0.0,
                summaryLabel = if (config.offersStorePickup) tr(com.gomezmart.app.R.string.c_solo_retiro_en_tienda_gratis) else "Entrega a coordinar"
            )
        }

        val safeSubtotal = max(0.0, subtotal)
        val baseFee = max(0.0, config.deliveryFee)
        val freeMin = max(0.0, config.freeDeliveryMinAmount)

        if (baseFee <= 0.0) {
            return ShippingQuote(
                deliverySupported = true,
                fee = 0.0,
                isFree = true,
                amountRemainingForFree = 0.0,
                summaryLabel = "Envío gratis en zona de cobertura"
            )
        }

        if (freeMin > 0.0 && safeSubtotal >= freeMin) {
            return ShippingQuote(
                deliverySupported = true,
                fee = 0.0,
                isFree = true,
                amountRemainingForFree = 0.0,
                summaryLabel = "¡Envío GRATIS desbloqueado!"
            )
        }

        val remaining = if (freeMin > 0.0) max(0.0, freeMin - safeSubtotal) else 0.0
        val label = if (remaining > 0.0) {
            tr(com.gomezmart.app.R.string.c_envio_te_faltan_para_envio_gratis, CurrencyManager.format(baseFee, currencySymbol), CurrencyManager.format(remaining, currencySymbol))
        } else {
            tr(com.gomezmart.app.R.string.c_costo_de_envio, CurrencyManager.format(baseFee, currencySymbol))
        }

        return ShippingQuote(
            deliverySupported = true,
            fee = baseFee,
            isFree = false,
            amountRemainingForFree = remaining,
            summaryLabel = label
        )
    }

    /**
     * Valida el formato "HH:mm-HH:mm" o "CLOSED".
     */
    fun parseRangeMinutes(raw: String?): Pair<Int, Int>? {
        if (raw.isNullOrBlank()) return null
        val trimmed = raw.trim()
        if (trimmed.equals("CLOSED", ignoreCase = true)) return null
        val parts = trimmed.split("-", "–")
        if (parts.size != 2) return null
        val start = parseTimeToMinutes(parts[0].trim()) ?: return null
        val end = parseTimeToMinutes(parts[1].trim()) ?: return null
        if (end <= start) return null
        return start to end
    }

    private fun parseTimeToMinutes(hhmm: String): Int? {
        val parts = hhmm.split(":")
        if (parts.size != 2) return null
        val h = parts[0].toIntOrNull() ?: return null
        val m = parts[1].toIntOrNull() ?: return null
        if (h !in 0..23 || m !in 0..59) return null
        return h * 60 + m
    }

    private fun formatMinutes(totalMinutes: Int): String {
        val h = (totalMinutes / 60).coerceIn(0, 23)
        val m = (totalMinutes % 60).coerceIn(0, 59)
        return String.format(Locale.US, "%02d:%02d", h, m)
    }

    private fun calendarDayToIndex(calendarDayOfWeek: Int): Int = when (calendarDayOfWeek) {
        Calendar.MONDAY -> 0
        Calendar.TUESDAY -> 1
        Calendar.WEDNESDAY -> 2
        Calendar.THURSDAY -> 3
        Calendar.FRIDAY -> 4
        Calendar.SATURDAY -> 5
        Calendar.SUNDAY -> 6
        else -> 0
    }
}
