package com.gomezmart.app.util

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NexiAgentEvolutionTest {

    @Test
    fun prioritizeAlerts_placesEmergenciesBeforeWarningsAndInfo() {
        val infoAlert = NexiAlert(
            id = "a1",
            module = NexiBusinessModule.HOTEL,
            severity = NexiAlertSeverity.INFO,
            badgeLabel = "INFO",
            bubbleShortText = "Tip",
            title = "Resumen",
            detailedMessage = "Todo bien"
        )
        val warningAlert = NexiAlert(
            id = "a2",
            module = NexiBusinessModule.HOTEL,
            severity = NexiAlertSeverity.WARNING,
            badgeLabel = "LIMPIEZA",
            bubbleShortText = "Hab. 2 sucia",
            title = "Hab. 2",
            detailedMessage = "Pendiente limpieza"
        )
        val emergencyAlert = NexiAlert(
            id = "a3",
            module = NexiBusinessModule.HOTEL,
            severity = NexiAlertSeverity.EMERGENCY,
            badgeLabel = "SALIDA VENCIDA",
            bubbleShortText = "⚠️ Hab. 1 vencida",
            title = "Hab. 1 · Manuel",
            detailedMessage = "Salida vencida",
            actions = listOf(
                NexiInlineAction(
                    label = "✅ Check-Out",
                    type = NexiInlineActionType.HOTEL_CHECK_OUT,
                    style = NexiActionStyle.DANGER,
                    requiresInlineForm = true
                ),
                NexiInlineAction(
                    label = "🌙 +1 Noche",
                    type = NexiInlineActionType.HOTEL_EXTEND_STAY,
                    style = NexiActionStyle.PRIMARY
                )
            )
        )

        val sorted = NexiAlertCenter.prioritizeAlerts(listOf(infoAlert, warningAlert, emergencyAlert))

        assertEquals(3, sorted.size)
        assertEquals("a3", sorted[0].id)
        assertEquals(NexiAlertSeverity.EMERGENCY, sorted[0].severity)
        assertEquals("a2", sorted[1].id)
        assertEquals("a1", sorted[2].id)
    }

    @Test
    fun inlineActions_doNotConsumeAiQuotaByDefault() {
        val checkOut = NexiInlineAction(
            label = "✅ Check-Out",
            type = NexiInlineActionType.HOTEL_CHECK_OUT,
            style = NexiActionStyle.DANGER,
            requiresInlineForm = true
        )
        val collectLoan = NexiInlineAction(
            label = "💰 Cobrar",
            type = NexiInlineActionType.LOANS_COLLECT_INSTALLMENT,
            style = NexiActionStyle.SUCCESS,
            requiresInlineForm = true
        )
        val quickSale = NexiInlineAction(
            label = "🛒 Venta Rápida",
            type = NexiInlineActionType.PRODUCTS_QUICK_SALE,
            style = NexiActionStyle.PRIMARY,
            requiresInlineForm = true
        )

        assertFalse(checkOut.consumesAiQuota)
        assertFalse(collectLoan.consumesAiQuota)
        assertFalse(quickSale.consumesAiQuota)
        assertTrue(checkOut.requiresInlineForm)
    }

    @Test
    fun nexiResponse_supportsInlineActionsAndUndoToken() {
        val undo = NexiUndoToken(label = "Deshacer extensión")
        val followUp = NexiInlineAction(
            label = "💰 Cobrar extensión",
            type = NexiInlineActionType.HOTEL_REGISTER_PAYMENT,
            amount = 80.0,
            requiresInlineForm = true
        )
        val response = NexiHotelBrain.NexiResponse(
            message = "Extensión aplicada",
            soundType = NexiHotelBrain.SoundType.SUCCESS,
            actionCompleted = true,
            inlineActions = listOf(followUp),
            undoToken = undo
        )

        assertTrue(response.actionCompleted)
        assertEquals(1, response.inlineActions.size)
        assertEquals("Deshacer extensión", response.undoToken?.label)
    }
}
