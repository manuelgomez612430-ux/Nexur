package com.gomezmart.app.util

import android.content.Context
import android.content.Intent
import com.gomezmart.app.VentasActivity
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.util.concurrent.ConcurrentHashMap

/**
 * Ejecutor unificado de habilidades agénticas de Nexi.
 * Compartido entre los botones inline de emergencias/atajos (0 consumo de cuota IA)
 * y las acciones devueltas por NexiAiAgent (voz / texto).
 */
object NexiActionExecutor {

    private val undoRegistry = ConcurrentHashMap<String, suspend () -> String>()

    private fun registerUndo(undoFn: (suspend () -> String)?): NexiUndoToken? {
        if (undoFn == null) return null
        // Evitar crecimiento indefinido en memoria
        if (undoRegistry.size > 20) {
            undoRegistry.clear()
        }
        val token = NexiUndoToken()
        undoRegistry[token.id] = undoFn
        return token
    }

    suspend fun executeUndo(context: Context, tokenId: String): NexiActionOutcome = withContext(Dispatchers.IO) {
        val undoFn = undoRegistry.remove(tokenId)
            ?: return@withContext NexiActionOutcome(
                success = false,
                message = tr(com.gomezmart.app.R.string.c_esta_accion_ya_no_se_puede),
                soundType = NexiHotelBrain.SoundType.ALERT
            )
        val msg = undoFn.invoke()
        try { NexiMemory.noteAppEvent(context, "[Deshecho] " + msg.take(160)) } catch (_: Exception) {}
        NexiAlertCenter.refreshAlerts(context)
        NexiActionOutcome(
            success = true,
            message = msg,
            soundType = NexiHotelBrain.SoundType.POP,
            dataChanged = true
        )
    }

    /** Ejecuta la acción y deja constancia en la memoria de Nexi de lo que de verdad pasó. */
    suspend fun execute(context: Context, action: NexiInlineAction): NexiActionOutcome {
        val outcome = executeAction(context, action)
        try {
            val what = action.label.ifBlank { action.type.name }
            NexiMemory.noteAppEvent(
                context,
                (if (outcome.success) "[Hecho] " else "[No se pudo] ") + what + " → " + outcome.message.lineSequence().firstOrNull().orEmpty().take(160)
            )
        } catch (_: Exception) {}
        return outcome
    }

    private suspend fun executeAction(context: Context, action: NexiInlineAction): NexiActionOutcome = withContext(Dispatchers.IO) {
        when (action.type) {
            // ======================== HOTEL ========================
            NexiInlineActionType.HOTEL_CHECK_OUT -> {
                val bookingId = action.bookingId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_para_registrar))
                val res = NexiBusinessOperations.performHotelCheckOut(
                    context = context,
                    bookingId = bookingId,
                    collectAmount = action.amount,
                    paymentMethod = action.paymentMethod
                )
                if (!res.success) return@withContext failure(res.message)
                // Con equipo, el servidor ya pidió la limpieza al quedar la habitación por limpiar.
                val teamCleaning = com.gomezmart.app.team.TeamWork.cachedEnabled(
                    context, com.gomezmart.app.team.TeamWork.currentOwnerUid(context), "HOTEL"
                )
                val remainingAlerts = NexiAlertCenter.refreshAlerts(context)
                val followUps = mutableListOf<NexiInlineAction>()
                if (!action.roomId.isNullOrBlank()) {
                    followUps.add(
                        NexiInlineAction(
                            label = "✨ Marcar Hab. ${action.roomNumber ?: ""} Limpia",
                            type = NexiInlineActionType.HOTEL_MARK_CLEAN,
                            style = NexiActionStyle.SUCCESS,
                            roomId = action.roomId,
                            roomNumber = action.roomNumber
                        )
                    )
                }
                if (!res.receiptText.isNullOrBlank()) {
                    followUps.add(
                        NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_enviar_nota_de_venta_whatsapp),
                            type = NexiInlineActionType.HOTEL_SEND_RECEIPT_WHATSAPP,
                            style = NexiActionStyle.WHATSAPP,
                            phone = res.phone ?: action.phone,
                            receiptText = res.receiptText
                        )
                    )
                }
                val suffix = buildNextEmergencySuffix(remainingAlerts)
                NexiActionOutcome(
                    success = true,
                    message = res.message +
                        (if (teamCleaning) "\n🧹 Pedí la limpieza: avisé a Limpieza y a administración." else "") + suffix,
                    reactionType = if (action.amount > 0.01) NexiHotelBrain.ReactionType.MONEY else NexiHotelBrain.ReactionType.CLEAN,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    followUpActions = followUps,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_EXTEND_STAY -> {
                val bookingId = action.bookingId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_a_extender))
                val res = NexiBusinessOperations.extendHotelStay(context, bookingId, action.extraDays.coerceAtLeast(1))
                if (!res.success) return@withContext failure(res.message)
                val remainingAlerts = NexiAlertCenter.refreshAlerts(context)
                val followUps = mutableListOf<NexiInlineAction>()
                if (action.baseRate > 0.0) {
                    followUps.add(
                        NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_cobrar_extension),
                            type = NexiInlineActionType.HOTEL_REGISTER_PAYMENT,
                            style = NexiActionStyle.SUCCESS,
                            roomId = action.roomId,
                            roomNumber = action.roomNumber,
                            bookingId = bookingId,
                            entityName = action.entityName,
                            amount = action.baseRate * action.extraDays.coerceAtLeast(1),
                            requiresInlineForm = true
                        )
                    )
                }
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remainingAlerts),
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    followUpActions = followUps,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_REGISTER_PAYMENT -> {
                val bookingId = action.bookingId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_para_registrar_2))
                val res = NexiBusinessOperations.registerHotelPayment(
                    context = context,
                    bookingId = bookingId,
                    amount = action.amount,
                    paymentMethod = action.paymentMethod
                )
                if (!res.success) return@withContext failure(res.message)
                NexiAlertCenter.refreshAlerts(context)
                val followUps = listOf(
                    NexiInlineAction(
                        label = "✅ Dar salida ahora",
                        type = NexiInlineActionType.HOTEL_CHECK_OUT,
                        style = NexiActionStyle.PRIMARY,
                        roomId = action.roomId,
                        roomNumber = action.roomNumber,
                        bookingId = bookingId,
                        entityName = action.entityName,
                        phone = res.phone ?: action.phone,
                        amount = 0.0,
                        requiresInlineForm = true
                    )
                )
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    followUpActions = followUps,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_ADD_CHARGE -> {
                val bookingId = action.bookingId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_reserva_para_cargar))
                val res = NexiBusinessOperations.addHotelCharge(
                    context = context,
                    bookingId = bookingId,
                    concept = action.concept ?: "Consumo extra",
                    amount = action.amount
                )
                if (!res.success) return@withContext failure(res.message)
                NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_MARK_CLEAN -> {
                val res = NexiBusinessOperations.markHotelRoomClean(
                    context = context,
                    roomId = action.roomId,
                    roomNumber = action.roomNumber
                )
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.CLEAN,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_RESOLVE_MAINTENANCE -> {
                val reportId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_el_reporte_de_averia))
                val res = NexiBusinessOperations.resolveMaintenanceReport(context, reportId)
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.CLEAN,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.HOTEL_OVERVIEW -> {
                val resp = NexiHotelBrain.getHotelOverview(context)
                NexiActionOutcome(
                    success = true,
                    message = resp.message,
                    soundType = NexiHotelBrain.SoundType.POP,
                    followUpActions = listOf(
                        NexiInlineAction(
                            label = "🔑 Hospedar",
                            type = NexiInlineActionType.HOTEL_QUICK_CHECK_IN,
                            style = NexiActionStyle.PRIMARY,
                            requiresInlineForm = true
                        )
                    )
                )
            }

            NexiInlineActionType.HOTEL_WHATSAPP_GUEST -> {
                val guest = action.entityName ?: "estimado huésped"
                val roomTxt = action.roomNumber?.let { "Habitación $it" } ?: "tu habitación"
                val balTxt = if (action.amount > 0.01) {
                    tr(com.gomezmart.app.R.string.c_el_saldo_pendiente_es_de, CurrencyManager.format(action.amount, context))
                } else ""
                val text = tr(com.gomezmart.app.R.string.c_hola_te_escribimos_de_recepcion_respecto, guest, roomTxt, balTxt)
                val intent = NexiBusinessOperations.buildWhatsAppIntent(context, action.phone, text)
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_whatsapp_para_contactar_a, guest),
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = intent
                )
            }

            NexiInlineActionType.HOTEL_SEND_RECEIPT_WHATSAPP -> {
                val receipt = action.receiptText ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_hay_comprobante_generado))
                val intent = NexiBusinessOperations.buildWhatsAppIntent(context, action.phone, receipt)
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_whatsapp_con_el_comprobante_lis),
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    openIntent = intent
                )
            }

            NexiInlineActionType.HOTEL_CALL_GUEST, NexiInlineActionType.LOANS_CALL_CLIENT -> {
                val intent = NexiBusinessOperations.buildDialIntent(action.phone)
                    ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_hay_numero_de_telefono_registrado))
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_marcador_para_llamar_a, action.entityName ?: "contacto"),
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = intent
                )
            }

            NexiInlineActionType.HOTEL_OPEN_ROOM -> {
                val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelManageRoomActivity").apply {
                    putExtra("ROOM_ID", action.roomId)
                    putExtra("ROOM_NUMBER", action.roomNumber)
                }
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_ficha_completa_de_hab, action.roomNumber ?: ""),
                    openIntent = intent,
                    shouldDismissSheet = true
                )
            }

            NexiInlineActionType.HOTEL_OPEN_BOOKINGS -> {
                val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelBookingsActivity")
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_reservas_y_salidas),
                    openIntent = intent,
                    shouldDismissSheet = true
                )
            }

            NexiInlineActionType.HOTEL_OPEN_MAINTENANCE -> {
                val intent = Intent().setClassName(context.packageName, "com.gomezmart.feature_hotel.HotelMaintenanceActivity")
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_mantenimiento_y_averias),
                    openIntent = intent,
                    shouldDismissSheet = true
                )
            }

            NexiInlineActionType.HOTEL_REGISTER_EXPENSE -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos))
                }
                if (action.amount <= 0.0) return@withContext failure(tr(com.gomezmart.app.R.string.c_el_monto_del_gasto_debe_ser))
                val exec = NexiHotelBrain.registerExpense(
                    context = context,
                    amount = action.amount,
                    concept = action.concept?.takeIf { it.isNotBlank() } ?: tr(com.gomezmart.app.R.string.c_gasto_operativo_de_hotel),
                    category = "Hotel",
                    businessSystem = "HOTEL"
                )
                NexiActionOutcome(
                    success = exec.actionCompleted,
                    message = exec.message,
                    reactionType = if (exec.actionCompleted) NexiHotelBrain.ReactionType.MONEY else NexiHotelBrain.ReactionType.NONE,
                    soundType = exec.soundType,
                    dataChanged = exec.actionCompleted
                )
            }

            // ======================== PRODUCTS ========================
            NexiInlineActionType.PRODUCTS_QUICK_SALE -> {
                val prodId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_selecciona_un_producto_para_vender))
                val res = NexiBusinessOperations.performQuickSale(
                    context = context,
                    productId = prodId,
                    quantity = action.quantity.coerceAtLeast(1),
                    paymentMethod = action.paymentMethod
                )
                if (!res.success) return@withContext failure(res.message)
                NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_PAY_DEBTOR -> {
                val debtorId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_al_cliente_deudor))
                val res = NexiBusinessOperations.payDebtorBalance(
                    context = context,
                    debtorId = debtorId,
                    amount = action.amount
                )
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_modificar_el))
                }
                val prodId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_el_producto_a_reponer))
                val res = NexiBusinessOperations.restockProduct(context, prodId, action.quantity.coerceAtLeast(1))
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.CLEAN,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_CREATE_PRODUCT -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_agregar_productos))
                }
                val (res, productId) = NexiBusinessOperations.createProduct(
                    context,
                    name = action.entityName.orEmpty(),
                    price = action.amount,
                    cost = action.baseRate,
                    stock = action.quantity,
                    category = action.concept.orEmpty()
                )
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message + tr(com.gomezmart.app.R.string.c_le_agregamos_una_foto_sin_foto),
                    reactionType = NexiHotelBrain.ReactionType.CLEAN,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction),
                    followUpActions = listOfNotNull(productId?.let {
                        NexiInlineAction(
                            label = "📸 Agregar foto",
                            type = NexiInlineActionType.PRODUCTS_EDIT_PRODUCT_PHOTO,
                            style = NexiActionStyle.PRIMARY,
                            entityId = it,
                            entityName = action.entityName
                        )
                    })
                )
            }

            NexiInlineActionType.PRODUCTS_MULTI_SALE -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender))
                }
                val res = NexiStoreOperations.multiSale(context, NexiStoreOperations.decodeItems(action.receiptText), action.paymentMethod)
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_CLOSE_CASH -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_cerrar_la))
                }
                val res = NexiStoreOperations.closeCash(context, action.amount, action.concept.orEmpty())
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.GENERAL_APPLY_SETTING -> {
                val spec = action.concept.orEmpty()
                val (msg, restart) = if (spec.startsWith("lang:") || spec.startsWith("cur:")) NexiSettings.apply(context, spec) else NexiSkillsMore.apply(context, spec)
                NexiActionOutcome(success = true, message = msg, soundType = NexiHotelBrain.SoundType.SUCCESS, openIntent = restart)
            }

            NexiInlineActionType.GENERAL_WHATSAPP_MESSAGE -> {
                val text = action.concept?.trim().orEmpty()
                if (text.isEmpty()) return@withContext failure("El mensaje está vacío.")
                NexiActionOutcome(
                    success = true,
                    message = "Abriendo WhatsApp" + (action.entityName?.let { " para $it" } ?: "") + ". Tú lo envías.",
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = NexiBusinessOperations.buildWhatsAppIntent(context, action.phone, text)
                )
            }

            NexiInlineActionType.GENERAL_REPLY_CUSTOMER -> {
                val owner = com.gomezmart.app.businesschat.BusinessChat.inboxOwnerUid(context)
                    ?: return@withContext failure("Tu negocio no tiene el chat del Mercado activo.")
                val customer = action.entityId ?: return@withContext failure("No encontré esa conversación.")
                com.gomezmart.app.businesschat.BusinessChat.sendReply(context, owner, customer, action.concept.orEmpty())
                    ?: return@withContext failure("No se pudo enviar la respuesta.")
                com.gomezmart.app.businesschat.BusinessChat.markRead(context, owner, customer)
                NexiActionOutcome(success = true, message = "✅ Respuesta enviada a **${action.entityName ?: "tu cliente"}**.", soundType = NexiHotelBrain.SoundType.SUCCESS)
            }

            NexiInlineActionType.GENERAL_TEAM_TASK -> {
                val owner = com.gomezmart.app.team.TeamWork.currentOwnerUid(context) ?: return@withContext failure("Inicia sesión para asignar tareas.")
                val bType = com.gomezmart.app.team.TeamWork.currentBusinessType(context)
                val title = action.concept?.trim().orEmpty().take(140)
                if (title.isEmpty()) return@withContext failure("Escribe la tarea.")
                val res = com.gomezmart.app.team.TeamWork.createTask(
                    owner, bType, action.receiptText ?: NexiSkills.guessTaskKind(bType, title), title,
                    assigneeUid = action.entityId, fromNexi = true
                )
                if (!res.ok) return@withContext failure(res.message.ifBlank { "No se pudo crear la tarea." })
                NexiActionOutcome(
                    success = true,
                    message = "👥 Tarea asignada" + (action.entityName?.let { " a **$it**" } ?: "") + ": $title. Te aviso cuando la termine.",
                    soundType = NexiHotelBrain.SoundType.SUCCESS
                )
            }

            NexiInlineActionType.GENERAL_MONTH_REPORT -> {
                val bType = action.receiptText ?: NexiMemory.currentBusiness(context)
                val intent = try { NexiSkills.monthReport(context, bType) } catch (e: Exception) {
                    return@withContext failure("No se pudo crear el reporte.")
                }
                NexiActionOutcome(success = true, message = "📄 Reporte del mes listo. Elige dónde compartirlo.", soundType = NexiHotelBrain.SoundType.SUCCESS, openIntent = intent)
            }

            NexiInlineActionType.GENERAL_SET_GOAL -> {
                val bType = action.concept ?: "PRODUCTS"
                val before = NexiGoals.getGoal(context, bType)
                if (action.amount > 0) NexiGoals.setGoal(context, bType, action.amount) else NexiGoals.clearGoal(context, bType)
                val progress = if (action.amount > 0) NexiGoals.progressLine(context, bType) else null
                NexiActionOutcome(
                    success = true,
                    message = progress ?: "Meta del mes quitada.",
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    undoToken = registerUndo {
                        if (before != null) NexiGoals.setGoal(context, bType, before) else NexiGoals.clearGoal(context, bType)
                        "↩️ Meta restaurada."
                    }
                )
            }

            NexiInlineActionType.PRODUCTS_SET_CLOSE_REMINDER -> {
                if (action.quantity in 0..23) {
                    NexiCloseReminder.set(context, action.quantity, action.extraDays.coerceIn(0, 59))
                    NexiActionOutcome(
                        success = true,
                        message = "⏰ Listo: todos los días a las **${NexiCloseReminder.label(action.quantity, action.extraDays)}** te aviso para cerrar la caja.",
                        soundType = NexiHotelBrain.SoundType.SUCCESS
                    )
                } else {
                    NexiCloseReminder.disable(context)
                    NexiActionOutcome(success = true, message = "Aviso de cierre de caja apagado.", soundType = NexiHotelBrain.SoundType.POP)
                }
            }

            NexiInlineActionType.PRODUCTS_ADVANCE_ORDER -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender))
                }
                val orderId = action.entityId ?: return@withContext failure("No encontré ese pedido.")
                val res = NexiOrders.advance(context, orderId)
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(success = true, message = res.message, soundType = NexiHotelBrain.SoundType.SUCCESS, dataChanged = true)
            }

            NexiInlineActionType.HOTEL_CANCEL_RESERVATION, NexiInlineActionType.HOTEL_MOVE_RESERVATION -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_BOOKINGS) &&
                    !com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_FRONTDESK)
                ) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_hacer_reservas))
                }
                val bookingId = action.bookingId ?: return@withContext failure("No encontré esa reserva.")
                val res = if (action.type == NexiInlineActionType.HOTEL_CANCEL_RESERVATION) {
                    NexiHotelOperations.cancelReservation(context, bookingId)
                } else {
                    val checkIn = NexiHotelOperations.parseDate(action.receiptText) ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_la_fecha_no_es_valida))
                    NexiHotelOperations.moveReservation(context, bookingId, checkIn, action.extraDays, action.roomNumber)
                }
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_SHARE_LAST_RECEIPT -> {
                val items = NexiStoreOperations.lastTransaction(context)
                if (items.isEmpty()) return@withContext failure("No encontré ventas en los últimos 30 días.")
                val intent = NexiStoreOperations.receiptShareIntent(context, items)
                    ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_error_al_generar_comprobante))
                NexiActionOutcome(
                    success = true,
                    message = "📄 Comprobante listo: elige por dónde enviarlo.",
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = intent
                )
            }

            NexiInlineActionType.HOTEL_CREATE_RESERVATION -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_BOOKINGS) &&
                    !com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.HOTEL_FRONTDESK)
                ) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_hacer_reservas))
                }
                val roomId = action.roomId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_habitacion))
                val checkIn = NexiHotelOperations.parseDate(action.receiptText) ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_la_fecha_no_es_valida))
                val res = NexiHotelOperations.createReservation(
                    context, roomId, action.entityName.orEmpty(), action.phone.orEmpty(), checkIn, action.extraDays, action.amount
                )
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_CREDIT_SALE -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_SELL)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_vender))
                }
                val prodId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_el_producto))
                val res = NexiStoreOperations.creditSale(context, prodId, action.quantity.coerceAtLeast(1), action.concept.orEmpty())
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_UPDATE_PRODUCT -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.PRODUCTS_CATALOG)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_modificar_el))
                }
                val prodId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_el_producto))
                val res = NexiStoreOperations.updateProduct(context, prodId, action.entityName.orEmpty(), action.amount, action.baseRate, action.quantity, action.receiptText.orEmpty())
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_EDIT_PRODUCT_PHOTO -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_la_ficha_de_para_tomar, action.entityName.orEmpty()),
                openIntent = Intent(context, com.gomezmart.app.AddProductActivity::class.java)
                    .putExtra(com.gomezmart.app.AddProductActivity.EXTRA_PRODUCT_ID, action.entityId),
                shouldDismissSheet = true
            )

            NexiInlineActionType.PRODUCTS_PAY_COMMITMENT -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_pagar_compromisos))
                }
                val commitId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_ese_compromiso))
                val res = NexiBusinessOperations.markCommitmentPaid(context, commitId)
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.PRODUCTS_REGISTER_EXPENSE -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.EXPENSES)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos_2))
                }
                if (action.amount <= 0.0) return@withContext failure(tr(com.gomezmart.app.R.string.c_el_monto_del_gasto_debe_ser))
                val exec = NexiHotelBrain.registerExpense(
                    context = context,
                    amount = action.amount,
                    concept = action.concept?.takeIf { it.isNotBlank() } ?: "Gasto operativo",
                    category = "Negocio",
                    businessSystem = "PRODUCTS"
                )
                NexiActionOutcome(
                    success = exec.actionCompleted,
                    message = exec.message,
                    reactionType = if (exec.actionCompleted) NexiHotelBrain.ReactionType.MONEY else NexiHotelBrain.ReactionType.NONE,
                    soundType = exec.soundType,
                    dataChanged = exec.actionCompleted
                )
            }

            NexiInlineActionType.PRODUCTS_CASH_SUMMARY -> {
                val summary = NexiBusinessOperations.getProductsCashSummary(context)
                NexiActionOutcome(
                    success = true,
                    message = summary,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.POP,
                    followUpActions = listOf(
                        NexiInlineAction(
                            label = tr(com.gomezmart.app.R.string.c_venta_rapida),
                            type = NexiInlineActionType.PRODUCTS_QUICK_SALE,
                            style = NexiActionStyle.PRIMARY,
                            requiresInlineForm = true
                        )
                    )
                )
            }

            NexiInlineActionType.PRODUCTS_LOW_STOCK_LIST -> {
                val db = com.gomezmart.app.data.AppDatabase.getDatabase(context)
                val agotados = db.productDao().getAgotados()
                val bajos = db.productDao().getPocoStock()
                val sb = StringBuilder(tr(com.gomezmart.app.R.string.c_productos_por_agotarse_2))
                if (agotados.isEmpty() && bajos.isEmpty()) {
                    sb.append(tr(com.gomezmart.app.R.string.c_excelente_no_tienes_productos_agotados_n))
                } else {
                    if (agotados.isNotEmpty()) {
                        sb.append("🔴 **Agotados (${agotados.size}):** ${agotados.take(5).joinToString(", ") { it.nombre }}\n")
                    }
                    if (bajos.isNotEmpty()) {
                        sb.append("🟡 **Pocas unidades (${bajos.size}):** ${bajos.take(5).joinToString(", ") { "${it.nombre} (${it.stock})" }}")
                    }
                }
                val followUps = (agotados + bajos).take(2).map { p ->
                    NexiInlineAction(
                        label = "📦 Reponer ${p.nombre.take(14)}",
                        type = NexiInlineActionType.PRODUCTS_RESTOCK_PRODUCT,
                        style = NexiActionStyle.PRIMARY,
                        entityId = p.id,
                        entityName = p.nombre,
                        quantity = 10,
                        requiresInlineForm = true
                    )
                }
                NexiActionOutcome(
                    success = true,
                    message = sb.toString(),
                    soundType = NexiHotelBrain.SoundType.POP,
                    followUpActions = followUps
                )
            }

            NexiInlineActionType.PRODUCTS_WHATSAPP_DEBTOR -> {
                val name = action.entityName ?: "estimado cliente"
                val amt = CurrencyManager.format(action.amount, context)
                val text = tr(com.gomezmart.app.R.string.c_hola_te_saludamos_cordialmente_para_reco, name, amt)
                val intent = NexiBusinessOperations.buildWhatsAppIntent(context, action.phone, text)
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_whatsapp_para_recordar_el_saldo, name),
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = intent
                )
            }

            NexiInlineActionType.PRODUCTS_OPEN_SALES -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_punto_de_venta),
                openIntent = Intent(context, VentasActivity::class.java),
                shouldDismissSheet = true
            )

            NexiInlineActionType.PRODUCTS_OPEN_DEBTORS -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_deudores),
                openIntent = Intent(context, com.gomezmart.app.DeudoresActivity::class.java),
                shouldDismissSheet = true
            )

            NexiInlineActionType.PRODUCTS_OPEN_INVENTORY -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_inventario),
                openIntent = Intent(context, VentasActivity::class.java),
                shouldDismissSheet = true
            )

            NexiInlineActionType.PRODUCTS_OPEN_COMMITMENTS -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_compromisos),
                openIntent = Intent(context, com.gomezmart.app.CommitmentsActivity::class.java),
                shouldDismissSheet = true
            )

            // ======================== LOANS ========================
            NexiInlineActionType.LOANS_COLLECT_INSTALLMENT -> {
                val instId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_cuota_a_cobrar))
                val res = NexiBusinessOperations.collectLoanInstallment(
                    context = context,
                    installmentId = instId,
                    amountToPay = action.amount,
                    accountName = action.paymentMethod
                )
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.LOANS_POSTPONE_INSTALLMENT -> {
                val canPostpone = com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_COLLECT) ||
                    com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)
                if (!canPostpone) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_prorrogar_cuotas))
                }
                val instId = action.entityId ?: return@withContext failure(tr(com.gomezmart.app.R.string.c_no_encontre_la_cuota_a_prorrogar))
                val res = NexiBusinessOperations.postponeLoanInstallment(context, instId, action.extraDays.coerceAtLeast(1))
                if (!res.success) return@withContext failure(res.message)
                val remaining = NexiAlertCenter.refreshAlerts(context)
                NexiActionOutcome(
                    success = true,
                    message = res.message + buildNextEmergencySuffix(remaining),
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.LOANS_REGISTER_CLIENT -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_cliente))
                }
                val res = NexiLoanClientOperations.registerClient(context, action.entityName.orEmpty(), action.phone.orEmpty(), action.concept.orEmpty())
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.LOANS_CREATE_LOAN -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_MANAGE)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_prestam))
                }
                val res = NexiLoanOperations.createOrIncreaseLoan(
                    context,
                    clientName = action.entityName.orEmpty(),
                    amount = action.amount,
                    interestPercent = action.baseRate,
                    installments = action.quantity,
                    frequency = action.concept ?: "DAILY"
                )
                if (!res.success) return@withContext failure(res.message)
                NexiActionOutcome(
                    success = true,
                    message = res.message,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true,
                    undoToken = registerUndo(res.undoAction)
                )
            }

            NexiInlineActionType.LOANS_REGISTER_EXPENSE -> {
                if (!com.gomezmart.app.team.TeamAccess.can(context, com.gomezmart.app.team.TeamPermissions.LOANS_EXPENSES)) {
                    return@withContext failure(tr(com.gomezmart.app.R.string.c_no_tienes_permiso_para_registrar_gastos_3))
                }
                if (action.amount <= 0.0) return@withContext failure(tr(com.gomezmart.app.R.string.c_el_monto_del_gasto_debe_ser))
                val desc = action.concept?.takeIf { it.isNotBlank() } ?: "Gasto operativo"
                val db = com.gomezmart.app.data.AppDatabase.getDatabase(context)
                val expense = com.gomezmart.app.data.LoanExpenseEntity(
                    concept = desc,
                    category = "Operativo",
                    amount = action.amount,
                    timestamp = System.currentTimeMillis(),
                    isPersonal = false
                )
                db.loanDao().insertExpense(expense)
                try {
                    val sm = com.gomezmart.app.SyncManager(context.applicationContext)
                    val log = com.gomezmart.app.data.MovementLogEntity(
                        type = "EXPENSE_QUICK",
                        title = tr(com.gomezmart.app.R.string.c_gasto_registrado_por_nexi),
                        description = "Operativo: $desc",
                        value = CurrencyManager.format(action.amount, context),
                        colorHex = "#DC2626",
                        iconRes = android.R.drawable.ic_menu_send
                    )
                    db.movementLogDao().insert(log)
                    sm.syncLogToCloud(log)
                    sm.syncLoanExpenseToCloud(expense)
                    sm.scheduleOfflineSync()
                } catch (_: Exception) {}
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_gasto_registrado, desc, CurrencyManager.format(action.amount, context)),
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.SUCCESS,
                    dataChanged = true
                )
            }

            NexiInlineActionType.LOANS_TODAY_SUMMARY -> {
                val summary = NexiBusinessOperations.getLoansTodaySummary(context)
                NexiActionOutcome(
                    success = true,
                    message = summary,
                    reactionType = NexiHotelBrain.ReactionType.MONEY,
                    soundType = NexiHotelBrain.SoundType.POP
                )
            }

            NexiInlineActionType.LOANS_WHATSAPP_CLIENT -> {
                val name = action.entityName ?: "estimado cliente"
                val amt = CurrencyManager.format(action.amount, context)
                val cuotaLabel = action.concept ?: "tu cuota"
                val text = tr(com.gomezmart.app.R.string.c_hola_te_recordamos_cordialmente_el_pago, name, cuotaLabel, amt)
                val intent = NexiBusinessOperations.buildWhatsAppIntent(context, action.phone, text)
                NexiActionOutcome(
                    success = true,
                    message = tr(com.gomezmart.app.R.string.c_abriendo_whatsapp_para_enviar_recordator, name),
                    soundType = NexiHotelBrain.SoundType.POP,
                    openIntent = intent
                )
            }

            NexiInlineActionType.LOANS_OPEN_COLLECTIONS -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_cobros_de_hoy),
                openIntent = Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.LoansCollectionsActivity"),
                shouldDismissSheet = true
            )

            NexiInlineActionType.LOANS_OPEN_NEW_LOAN -> NexiActionOutcome(
                success = true,
                message = tr(com.gomezmart.app.R.string.c_abriendo_nuevo_prestamo),
                openIntent = Intent().setClassName(context.packageName, "com.gomezmart.feature_loans.AddLoanActivity"),
                shouldDismissSheet = true
            )

            else -> failure(tr(com.gomezmart.app.R.string.c_accion_aun_no_disponible))
        }
    }

    private fun buildNextEmergencySuffix(alerts: List<NexiAlert>): String {
        val emergencies = alerts.filter { it.severity == NexiAlertSeverity.EMERGENCY }
        return when {
            emergencies.isEmpty() -> tr(com.gomezmart.app.R.string.c_sin_emergencias_pendientes)
            emergencies.size == 1 -> "\n\n⚠️ Queda **1 emergencia pendiente**: ${emergencies.first().title}."
            else -> "\n\n⚠️ Quedan **${emergencies.size} emergencias pendientes** arriba."
        }
    }

    private fun failure(msg: String) = NexiActionOutcome(
        success = false,
        message = msg,
        soundType = NexiHotelBrain.SoundType.ALERT
    )
}
