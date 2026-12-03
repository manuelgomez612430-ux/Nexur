# Plan corregido: Sistema de Créditos IA (GoMezMart)

Basado en el plan de Manuel (Gemini) + revisión de Claude el 2026-12-01.
Trabajar SIEMPRE en esta carpeta (Nexur). Otro hilo toca chats/sistemas: no editar archivos de chat
ni revertir cambios ajenos. Sin pruebas en emulador.

## Economía (verificada)
- gemini-3.1-flash-lite-image en Vertex: ~US$0.0336 por imagen 1K + ~US$0.0003 por imagen de entrada. 1 crédito = 1 foto.
- Neto Play Perú = precio / 1.18 (IGV lo retiene Google, no es opcional) × 0.85 (solo si la cuenta está inscrita en el nivel de comisión del 15 %) ≈ 72 %.
- Packs: ai_credits_30 S/10, ai_credits_90 S/25, ai_credits_210 S/55. Regalos: PRO 18 bienvenida / 6 mes; VIP 45 bienvenida / 15 mes.

## Correcciones al plan original (aplicarlas)
1. Ciclo de regalo mensual por PERIODO DE FACTURACIÓN de la suscripción, no por mes calendario.
   `planCycleKey` = id de la orden vigente de la suscripción (latestOrderId de subscriptionsv2, p. ej. GPA.xxxx..0, ..1).
   Con mes calendario, quien se suscribe el 31 recibe bienvenida + mensual en 2 días.
2. `planCredits` se REEMPLAZA en cada ciclo (no se acumula). El primer ciclo da la bienvenida (si no se reclamó), los siguientes el regalo mensual.
   Al subir de PRO a VIP a mitad de ciclo: dar la bienvenida VIP una sola vez (welcomeVipClaimed) y fijar planCredits = max(actual, 45).
3. Reembolso parcial: cobrar 1 crédito por foto generada con éxito. Reservar 3 al inicio y devolver los de las fotos fallidas (STUDIO_REFUND). Si 0 fotos → devolver 3.
4. Fallar CERRADO: si la transacción de créditos falla en Firestore, NO generar (hoy el cupo falla abierto).
5. Anti-fraude de compras:
   - En el cliente pasar `setObfuscatedAccountId(sha256(uid))` en BillingFlowParams. En servidor exigir que `obfuscatedExternalAccountId` coincida con sha256(uid) del llamante (evita reusar un token en otra cuenta).
   - Validar packageName `com.naxor.app`, productId de la lista blanca, purchaseState == 0 (comprado; rechazar pendientes), consumptionState.
   - Idempotencia: documento `ai_purchase_tokens/{sha256(purchaseToken)}` creado en la misma transacción que acredita; si existe, responder OK sin volver a acreditar (devolver alreadyRedeemed: true para que el cliente consuma).
   - El servidor también hace `purchases.products.acknowledge`; el cliente llama `consumeAsync` solo tras OK del servidor y reintenta pendientes en `queryPurchasesAsync` al abrir la app.
6. Reembolsos/contracargos (falta en el plan): Cloud Function programada diaria `reconcileVoidedAiPurchases` que lee `purchases.voidedpurchases.list` y descuenta los créditos del pack anulado (purchasedCredits puede quedar negativo; con saldo negativo no se puede generar). Registrar `PACK_VOIDED` en el ledger.
7. Token OAuth para androidpublisher con scope `https://www.googleapis.com/auth/androidpublisher` (usar google-auth-library GoogleAuth con scopes; el token de `admin.credential.applicationDefault()` no sirve para Play).
8. Cortesías Super Admin: reciben el regalo MENSUAL de su plan (6 o 15) pero NO la bienvenida. Ciclo de cortesía por mes calendario (no hay orden de Play).
9. Límite anti-ráfaga: 20 generaciones/día por usuario (persistente en ai_usage) + el rate limit en memoria actual. Eliminar el límite mensual de 15 y el bloqueo exclusivo VIP_30.
10. Hasta que Manuel termine la configuración en Play Console, `redeemAiCreditPurchase` y `syncAiPlanCredits` deben responder un error claro (`PLAY_API_NOT_CONFIGURED`) si la API de Play devuelve 401/403, sin acreditar nada.

## Fase 1: Backend (functions/)
- Nuevo módulo `functions/aiCredits.js` con lógica pura y testeable (inyectar db/clock/playClient):
  - `computeSpend(wallet, amount)` → {fromPlan, fromPurchased} (plan primero).
  - `reserveCredits(uid, 3)`, `refundCredits(uid, n, reason)`, `grantPlanCycle(...)`, `redeemPack(...)`.
  - Ledger `ai_ledger/{txId}`: {uid, type, amount, planDelta, purchasedDelta, balanceAfter, productId?, orderId?, createdAt}. Tipos: WELCOME_GRANT, MONTHLY_PLAN_GRANT, PACK_PURCHASE, PACK_VOIDED, STUDIO_SPEND, STUDIO_REFUND.
  - txId de compra = `pack_${sha256(purchaseToken)}`.
- `index.js`: exports `redeemAiCreditPurchase` (onCall), `syncAiPlanCredits` (onCall), `reconcileVoidedAiPurchases` (onSchedule diario), y actualizar `generateProductStudioPhotos` (402 `INSUFFICIENT_CREDITS` con `wallet` {planCredits, purchasedCredits, total}; respuesta OK incluye `creditsCharged` y `wallet`).
- `syncAiPlanCredits` escribe `verified_plan_tier` / `verified_plan_expires_at` en users/{uid} (solo servidor).
- Dependencia: `google-auth-library` en functions/package.json.
- Tests en `functions/test/aiCredits.test.js` (mismo runner que los tests existentes): prioridad plan→comprados, idempotencia por token, bienvenida única, ciclo por orden (no doble regalo), reembolso parcial y total, cuenta ajena (obfuscatedId distinto) rechazada, pendiente rechazada.

## Reglas Firestore (PREPARAR, NO DESPLEGAR: requiere confirmación de Manuel)
- `ai_wallets/{uid}`: read si request.auth.uid == uid; write false.
- `ai_ledger/{txId}`: read si resource.data.uid == request.auth.uid; write false.
- `ai_purchase_tokens/*`: read/write false.
- Añadir `verified_plan_tier`, `verified_plan_expires_at` a reservedAuthorityFields.
- Tests en firestore-tests si existe el patrón.

## Fase 2: Billing (BillingManager.kt)
- Productos INAPP ai_credits_30/90/210; consultar ProductDetails (precio local formateado).
- Flujo de compra con obfuscatedAccountId = sha256(uid). Al PURCHASED → `redeemAiCreditPurchase` → si ok/alreadyRedeemed → `consumeAsync`. Recuperar pendientes al iniciar.
- Al activar/renovar PRO_15/VIP_30 (y al abrir la app una vez por día) → `syncAiPlanCredits`.

## Fase 3: Interfaz
- `AiCreditsManager.kt`: listener de ai_wallets/{uid} + últimos 20 de ai_ledger.
- `AiCreditsStoreSheet.kt` + layout: saldo total grande y desglose (del plan / comprados que no caducan), 3 tarjetas de packs con precio de Play y equivalencia ("30 créditos = 10 productos"), banner de regalos de planes con botón Ocultar visible (estilo `App.InfoPanelHideButton`, ícono `ic_info_panel_hide`) y pastilla semitransparente para volver a mostrarlo (recordar estado), historial colapsable. Marcos por plan: azul PRO, dorado Empresarial.
- Chip "✨ X créditos" en HomeFragment, HotelHomeFragment, LoansHomeFragment (solo gestores con ese sistema instalado; no abrir sistemas no instalados).
- AddProductActivity / ProductAiPhotoStudioSheet / AppRemoteConfigGuard: abrir Estudio IA a todos los gestores; mostrar saldo y "Costo: 3 créditos (1 por foto lograda)"; con saldo < 3 o 402 → abrir AiCreditsStoreSheet sin perder las fotos elegidas.
- dialog_store_verification_subscription.xml: destacar créditos de regalo de Pro y Empresarial.
- Tests unitarios: ProductAiPhotoStudioClient (402) y AiCreditsManager (parseo).

## Verificación
- `cd functions && npm test` (o el runner existente) en verde.
- `gradlew :app:assembleDebug :app:testDebugUnitTest` en verde.
- NO desplegar todavía `generateProductStudioPhotos` modificado: rompería a los VIP actuales con la app vieja (no tienen créditos). Desplegar junto con la versión nueva de la app. Las funciones nuevas (redeem/sync/reconcile) sí pueden desplegarse.
