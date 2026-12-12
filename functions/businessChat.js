/**
 * Chat del negocio (separado del chat personal del dueño).
 *
 * Problema: todo lo que un cliente escribía al negocio (botón Chatear de la página, pedidos, delivery)
 * llegaba al chat PERSONAL del dueño, mezclado con amigos y familia, y los colaboradores no podían
 * atenderlo.
 *
 * Modelo (el historial del negocio vive en el servidor porque lo comparte todo el equipo; el chat
 * personal sigue siendo local-first como siempre):
 *
 *   business_inbox/{dueño}/threads/{cliente}                  → una conversación por cliente
 *   business_inbox/{dueño}/threads/{cliente}/messages/{msgId}  → historial
 *
 * Quién escribe:
 *   - El cliente crea mensajes `side: "CUSTOMER"` en SU conversación (reglas).
 *   - El dueño o un colaborador con el permiso `chat.business` crea mensajes `side: "BUSINESS"` (reglas).
 *   - El documento de la conversación lo arma este módulo (trigger); el equipo solo cambia
 *     estado (OPEN/DONE), quién atiende y su marca de leído; el cliente solo su marca de leído.
 *
 * Qué hace el servidor (triggers):
 *   - Mensaje del cliente → actualiza la conversación, marca entregado (✓✓) en `chat_status` y avisa
 *     al dueño y a los colaboradores que atienden el chat.
 *   - Mensaje del negocio → lo deja en el buzón del cliente (`chat_inbox/{cliente}/pending`) como si lo
 *     enviara el negocio (remitente = dueño, nombre = negocio, "atendido por" = colaborador). Así el
 *     cliente lo recibe aunque tenga una versión vieja de la app.
 *   - Versiones viejas del cliente siguen escribiendo al buzón personal del dueño: los pedidos y las
 *     tarjetas de producto dirigidos a la tienda (`productStoreId == dueño`) se mueven aquí.
 *   - Marca de leído del equipo → ✓✓ azul para el cliente (`chat_status.lastReadAt.{dueño}`).
 *
 * El chat del negocio solo existe para negocios PUBLICADOS en el Mercado: los que tienen su ficha en
 * `marketplace_stores/{dueño}_{TIPO}` (el índice solo guarda páginas con `is_online` y no suspendidas).
 * Si el dueño no tiene ningún sistema publicado, los mensajes se quedan en su chat personal.
 */

const { buildChatPreview, collectRecipientTokens, findInvalidTokens } = require("./chatPush");

const BUSINESS_CHAT_PERMISSION = "chat.business";
const SIDE_CUSTOMER = "CUSTOMER";
const SIDE_BUSINESS = "BUSINESS";
const CHANNEL_BUSINESS = "BUSINESS";
const THREAD_STATUSES = ["OPEN", "DONE"];
const MESSAGE_TYPES = ["TEXT", "IMAGE", "PRODUCT_CARD", "ORDER_ALERT"];
const BUSINESS_TYPES = ["PRODUCTS", "HOTEL", "LOANS"];
const MAX_AGENT_PUSH = 20;
const PUBLISHED_INDEX = "marketplace_stores";
const PENDING_TTL_MS = 30 * 24 * 60 * 60 * 1000;
/** Primera versión de la app con la bandeja del negocio (1.5.83). Dueños con versiones viejas siguen como antes. */
const MIN_APP_VERSION_CODE = 96;
const FLAG_CACHE_MS = 60 * 1000;
let flagCache = { value: false, at: 0 };

function clean(raw, max = 200) {
  return String(raw == null ? "" : raw).trim().slice(0, max);
}

function num(raw) {
  const n = Number(raw);
  return Number.isFinite(n) ? n : 0;
}

/** Id del chat del negocio en el teléfono del cliente (versiones nuevas). Pura. */
function businessChatId(ownerUid, customerUid) {
  const o = clean(ownerUid, 128);
  const c = clean(customerUid, 128);
  return o && c ? `biz_${o}_${c}` : "";
}

/** Id del chat directo (el mismo que arma la app: uids ordenados). Pura. */
function directChatId(uidA, uidB) {
  const a = clean(uidA, 128);
  const b = clean(uidB, 128);
  if (!a || !b) return "";
  return a < b ? `${a}_${b}` : `${b}_${a}`;
}

/**
 * ¿Este mensaje que llegó al buzón PERSONAL del dueño en realidad es para su negocio?
 * Solo mensajes del cliente hacia la tienda: pedido o tarjeta de producto con `productStoreId`
 * igual al destinatario. Reacciones y ediciones no se mueven. Pura.
 *
 * La app del dueño (versión nueva) usa la misma regla para no guardarlos como chat personal.
 */
function isBusinessBoundPending(data, recipientUid) {
  if (!data || typeof data !== "object") return false;
  const recipient = clean(recipientUid, 128);
  const sender = clean(data.senderId, 128);
  if (!recipient || !sender || sender === recipient) return false;
  if (clean(data.channel, 20).toUpperCase() === CHANNEL_BUSINESS) return false; // ya viene del negocio
  const type = clean(data.messageType || "TEXT", 40).toUpperCase();
  if (type === "REACTION" || type === "MESSAGE_EDIT") return false;
  return clean(data.productStoreId, 128) === recipient;
}

/**
 * Normaliza un mensaje (del cliente o del negocio) a los campos que se guardan en la conversación.
 * Devuelve null si no es válido. Pura.
 */
function sanitizeBusinessMessage(raw, { messageId, side, nowMs }) {
  if (!raw || typeof raw !== "object") return null;
  if (side !== SIDE_CUSTOMER && side !== SIDE_BUSINESS) return null;
  const type = clean(raw.messageType || "TEXT", 40).toUpperCase();
  if (!MESSAGE_TYPES.includes(type)) return null;
  const message = clean(raw.message, 4000);
  const mediaUrl = clean(raw.mediaUrl || raw.tempMediaUrl || raw.imageUrl, 1000);
  if (!message && !(type === "IMAGE" && mediaUrl)) return null;
  const ts = num(raw.timestamp);
  const out = {
    id: clean(messageId, 128),
    side,
    senderUid: clean(raw.senderUid || raw.senderId, 128),
    senderName: clean(raw.senderName, 120),
    message,
    messageType: type,
    timestamp: ts > 0 ? Math.min(ts, nowMs + 5 * 60 * 1000) : nowMs,
  };
  if (mediaUrl) out.mediaUrl = mediaUrl;
  const optional = {
    productId: 128, productPhoto: 1000, productCategory: 120, productStoreName: 200,
    productStoreType: 40, linkedOrderId: 128, deliveryAddress: 400,
    replyToMessageId: 128, replyToSenderName: 120, replyToMessageText: 1000, replyToMessageType: 40,
  };
  for (const [key, max] of Object.entries(optional)) {
    const v = clean(raw[key], max);
    if (v) out[key] = v;
  }
  if (num(raw.productPrice) > 0) out.productPrice = num(raw.productPrice);
  if (num(raw.deliveryLat) !== 0 || num(raw.deliveryLng) !== 0) {
    out.deliveryLat = num(raw.deliveryLat);
    out.deliveryLng = num(raw.deliveryLng);
  }
  return out;
}

/** De qué tipo de negocio y de dónde vino la conversación. Pura. */
function resolveSource(msg) {
  if (msg.linkedOrderId) return "ORDER";
  if (msg.messageType === "PRODUCT_CARD") return "PRODUCT";
  return "PAGE";
}

function resolveBusinessType(msg, previous) {
  const t = clean(msg.productStoreType, 40).toUpperCase();
  if (BUSINESS_TYPES.includes(t)) return t;
  return clean(previous && previous.businessType, 40) || "PRODUCTS";
}

/**
 * Cambios del documento de conversación por un mensaje del CLIENTE. `previous` = documento actual
 * o null. Una conversación terminada (DONE) se vuelve a abrir. Pura.
 */
function threadPatchForCustomerMessage(previous, msg, ctx) {
  const prev = previous || {};
  const patch = {
    ownerUid: ctx.ownerUid,
    customerUid: ctx.customerUid,
    customerName: clean(msg.senderName, 120) || clean(prev.customerName, 120) || "Cliente",
    customerPhoto: clean(ctx.customerPhoto, 1000) || clean(prev.customerPhoto, 1000),
    customerChatId: clean(ctx.customerChatId, 200) || clean(prev.customerChatId, 200) ||
      directChatId(ctx.ownerUid, ctx.customerUid),
    businessType: resolveBusinessType(msg, prev),
    lastMessage: clean(buildChatPreview(msg.messageType, msg.message), 200),
    lastMessageType: msg.messageType,
    lastMessageAt: msg.timestamp,
    lastSenderSide: SIDE_CUSTOMER,
    unreadForBusiness: num(prev.unreadForBusiness) + 1,
    status: "OPEN",
    updatedAt: ctx.nowMs,
  };
  if (!previous) {
    patch.createdAt = ctx.nowMs;
    patch.source = resolveSource(msg);
    patch.unreadForCustomer = 0;
    patch.assignedTo = "";
    patch.assignedName = "";
  }
  if (msg.linkedOrderId) patch.lastOrderId = msg.linkedOrderId;
  return patch;
}

/**
 * Cambios del documento de conversación por un mensaje del NEGOCIO: quien responde la deja leída y,
 * si nadie la atendía, queda asignada a esa persona. Pura.
 */
function threadPatchForBusinessMessage(previous, msg, ctx) {
  const prev = previous || {};
  const patch = {
    ownerUid: ctx.ownerUid,
    customerUid: ctx.customerUid,
    lastMessage: clean(buildChatPreview(msg.messageType, msg.message), 200),
    lastMessageType: msg.messageType,
    lastMessageAt: msg.timestamp,
    lastSenderSide: SIDE_BUSINESS,
    unreadForBusiness: 0,
    unreadForCustomer: num(prev.unreadForCustomer) + 1,
    businessReadAt: Math.max(num(prev.businessReadAt), msg.timestamp),
    businessReadBy: msg.senderUid,
    updatedAt: ctx.nowMs,
  };
  if (!clean(prev.assignedTo, 128)) {
    patch.assignedTo = msg.senderUid;
    patch.assignedName = msg.senderName;
  }
  if (!previous) {
    patch.createdAt = ctx.nowMs;
    patch.source = resolveSource(msg);
    patch.status = "OPEN";
    patch.customerName = "Cliente";
    patch.customerChatId = directChatId(ctx.ownerUid, ctx.customerUid);
    patch.businessType = resolveBusinessType(msg, prev);
  }
  if (msg.linkedOrderId) patch.lastOrderId = msg.linkedOrderId;
  return patch;
}

/**
 * Lo que recibe el cliente en su buzón cuando responde el negocio. El remitente es el DUEÑO (así las
 * versiones viejas lo muestran en la conversación de siempre) y el nombre es el del negocio.
 * Las claves extra (`channel`, `businessOwnerUid`, `agentName`) las usan solo las versiones nuevas. Pura.
 */
function buildCustomerPending(msg, ctx) {
  const pending = {
    id: msg.id,
    chatId: clean(ctx.customerChatId, 200) || directChatId(ctx.ownerUid, ctx.customerUid),
    senderId: ctx.ownerUid,
    senderName: clean(ctx.businessName, 120) || "Negocio",
    senderPhoto: clean(ctx.businessLogo, 1000),
    senderTitle: msg.senderName ? `Atendido por ${clean(msg.senderName, 80)}` : "Negocio",
    senderBizLogo: clean(ctx.businessLogo, 1000),
    message: msg.message,
    messageType: msg.messageType,
    timestamp: msg.timestamp,
    expiresAt: ctx.nowMs + PENDING_TTL_MS,
    requestStatus: "ACCEPTED",
    requestedBy: "",
    channel: CHANNEL_BUSINESS,
    businessOwnerUid: ctx.ownerUid,
    agentUid: msg.senderUid,
    agentName: clean(msg.senderName, 80),
  };
  if (msg.mediaUrl) pending.tempMediaUrl = msg.mediaUrl;
  for (const key of [
    "productId", "productPhoto", "productPrice", "productCategory", "productStoreName", "productStoreType",
    "linkedOrderId", "deliveryLat", "deliveryLng", "deliveryAddress",
    "replyToMessageId", "replyToSenderName", "replyToMessageText", "replyToMessageType",
  ]) {
    if (msg[key] !== undefined) pending[key] = msg[key];
  }
  if (msg.productId || msg.productPhoto) pending.productStoreId = ctx.ownerUid;
  return pending;
}

/**
 * ¿Se lleva este mensaje al chat del negocio, según los sistemas publicados del dueño?
 * - Si el mensaje dice de qué sistema es (`productStoreType`), ese sistema debe estar publicado.
 * - Si no lo dice, basta con que el dueño tenga algún sistema publicado; si tiene uno solo, la
 *   conversación queda marcada con ese sistema (préstamos u hospedaje en vez de tienda por defecto).
 * Devuelve `{ route, type }`. Pura.
 */
function routeDecisionForPublished(data, publishedTypes) {
  const published = (publishedTypes || []).filter((t) => BUSINESS_TYPES.includes(t));
  const wanted = clean(data && data.productStoreType, 40).toUpperCase();
  if (BUSINESS_TYPES.includes(wanted)) {
    return published.includes(wanted) ? { route: true, type: wanted } : { route: false, type: "" };
  }
  if (published.length === 0) return { route: false, type: "" };
  return { route: true, type: published.length === 1 ? published[0] : "" };
}

/** ¿Este miembro del equipo atiende el chat del negocio? Pura. */
function memberHandlesChat(member) {
  if (!member || typeof member !== "object") return false;
  if (String(member.status || "") !== "ACTIVE") return false;
  const perms = member.permissions || {};
  return perms[BUSINESS_CHAT_PERMISSION] === true;
}

/** Aviso al equipo por un mensaje del cliente. Pura. */
function buildBusinessChatPushData(msg, ctx) {
  const customer = clean(msg.senderName, 60) || "Un cliente";
  const preview = clean(buildChatPreview(msg.messageType, msg.message), 160);
  const biz = clean(ctx.businessName, 60);
  return {
    type: "business_chat",
    title: biz ? `🏪 ${customer} · ${biz}` : `🏪 ${customer} escribió a tu negocio`,
    message: preview || "Nuevo mensaje",
    ownerUid: ctx.ownerUid,
    customerUid: ctx.customerUid,
    messageId: msg.id,
    messageType: msg.messageType,
  };
}

/** Cambios de `chat_status` para que el cliente vea ✓✓ (entregado) o ✓✓ azul (leído). Pura. */
function buildStatusAck({ ownerUid, customerUid, deliveredAt = 0, readAt = 0, lastMessageAt = 0 }) {
  const payload = { participants: [ownerUid, customerUid].sort() };
  if (deliveredAt > 0) payload.lastDeliveredAt = { [ownerUid]: deliveredAt };
  if (readAt > 0) {
    payload.lastReadAt = { [ownerUid]: readAt };
    payload.lastDeliveredAt = { [ownerUid]: Math.max(deliveredAt, readAt) };
  }
  if (lastMessageAt > 0) payload.lastMessageAt = lastMessageAt;
  return payload;
}

// ------------------------------------------------------------------------------------------------
// Con Firestore
// ------------------------------------------------------------------------------------------------

/** Nombre y logo del negocio. Busca en la página del tipo indicado y luego en las otras. Nunca falla. */
async function loadBusinessIdentity(db, ownerUid, businessType) {
  const order = [businessType, ...BUSINESS_TYPES.filter((t) => t !== businessType)].filter(Boolean);
  for (const type of order) {
    try {
      const snap = await db.collection("users").doc(ownerUid).collection("settings").doc(type).get();
      if (!snap.exists) continue;
      const d = snap.data() || {};
      const name = clean(d.business_name || d[`${type}_name`], 80);
      if (name) return { name, logo: clean(d.business_logo_url || d[`${type}_logo_url`], 1000) };
    } catch (_) {
      // sigue con el siguiente
    }
  }
  return { name: "", logo: "" };
}

/** Sistemas del dueño publicados en el Mercado (fichas de `marketplace_stores`). Nunca falla. */
async function loadPublishedBusinessTypes(db, ownerUid) {
  const uid = clean(ownerUid, 128);
  if (!uid) return [];
  const checks = await Promise.all(BUSINESS_TYPES.map((type) =>
    db.collection(PUBLISHED_INDEX).doc(`${uid}_${type}`).get()
      .then((snap) => (snap.exists ? type : ""))
      .catch(() => "")));
  return checks.filter(Boolean);
}

async function loadCustomerPhoto(db, customerUid) {
  try {
    const snap = await db.collection("users").doc(customerUid).get();
    const d = snap.exists ? snap.data() || {} : {};
    return clean(d.photoUrl || d.profileImageUrl || d.photo_url || d.photoURL, 1000);
  } catch (_) {
    return "";
  }
}

/** Dueño + colaboradores activos con permiso de chat (los que reciben el aviso). */
async function listChatRecipients(db, ownerUid) {
  const uids = [ownerUid];
  try {
    const snap = await db.collection("users").doc(ownerUid).collection("team")
      .where("status", "==", "ACTIVE").get();
    for (const doc of snap.docs) {
      if (doc.id !== ownerUid && memberHandlesChat(doc.data())) uids.push(doc.id);
      if (uids.length >= MAX_AGENT_PUSH) break;
    }
  } catch (_) {
    // sin equipo: solo el dueño
  }
  return uids;
}

async function pushToUser(admin, uid, data) {
  const userRef = admin.firestore().collection("users").doc(uid);
  const [userSnap, devicesSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
  ]);
  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  if (tokens.length === 0) return 0;
  const batch = await admin.messaging().sendEachForMulticast({
    data: { ...data, recipientUid: uid },
    android: { priority: "high", ttl: 24 * 60 * 60 * 1000 },
    tokens,
  });
  const invalid = new Set(findInvalidTokens(tokens, batch.responses));
  if (invalid.size > 0) {
    await Promise.all(deviceDocs
      .filter((d) => invalid.has(String(d.token || "").trim()))
      .map((d) => userRef.collection("devices").doc(d.id).delete().catch(() => {})));
  }
  return batch.successCount;
}

/**
 * Trigger de `business_inbox/{dueño}/threads/{cliente}/messages/{msgId}` (creado).
 * Actualiza la conversación y entrega/avisa según quién escribió.
 */
async function handleBusinessMessageCreated(admin, { ownerUid, customerUid, messageId, data, nowMs = Date.now() }) {
  const db = admin.firestore();
  const side = clean(data && data.side, 20).toUpperCase();
  const msg = sanitizeBusinessMessage(data, { messageId, side, nowMs });
  if (!msg || !ownerUid || !customerUid || ownerUid === customerUid) return { skipped: "invalid" };
  // Las reglas ya lo exigen; se repite por si el mensaje vino del enrutador del servidor.
  if (side === SIDE_CUSTOMER && msg.senderUid !== customerUid) return { skipped: "sender_mismatch" };

  const threadRef = db.collection("business_inbox").doc(ownerUid).collection("threads").doc(customerUid);
  const biz = await loadBusinessIdentity(db, ownerUid, clean(msg.productStoreType, 40).toUpperCase());
  const customerPhoto = side === SIDE_CUSTOMER ? await loadCustomerPhoto(db, customerUid) : "";
  const ctx = {
    ownerUid, customerUid, nowMs, customerPhoto,
    customerChatId: clean(data.chatId, 200),
    businessName: biz.name, businessLogo: biz.logo,
  };

  let thread = null;
  await db.runTransaction(async (tx) => {
    const snap = await tx.get(threadRef);
    const previous = snap.exists ? snap.data() : null;
    const patch = side === SIDE_CUSTOMER
      ? threadPatchForCustomerMessage(previous, msg, ctx)
      : threadPatchForBusinessMessage(previous, msg, ctx);
    if (biz.name) patch.businessName = biz.name;
    if (biz.logo) patch.businessLogo = biz.logo;
    tx.set(threadRef, patch, { merge: true });
    thread = { ...(previous || {}), ...patch };
  });

  const chatId = clean(thread.customerChatId, 200) || directChatId(ownerUid, customerUid);
  if (side === SIDE_CUSTOMER) {
    // ✓✓ para el cliente: el mensaje ya está en la bandeja del negocio.
    await db.collection("chat_status").doc(chatId)
      .set(buildStatusAck({ ownerUid, customerUid, deliveredAt: Math.max(msg.timestamp, nowMs) }), { merge: true })
      .catch((e) => console.warn("businessChat: ack entregado", e.message));
    const recipients = await listChatRecipients(db, ownerUid);
    const pushData = buildBusinessChatPushData(msg, ctx);
    let sent = 0;
    for (const uid of recipients) {
      sent += await pushToUser(admin, uid, pushData).catch(() => 0);
    }
    return { side, recipients: recipients.length, sent };
  }

  // Respuesta del negocio → buzón del cliente (el trigger de chat_inbox le manda su push).
  // Si el cliente bloqueó al negocio, la respuesta queda en el historial pero no le llega.
  const blocked = await db.collection("users").doc(customerUid).collection("blocked_users").doc(ownerUid).get()
    .then((s) => s.exists).catch(() => false);
  if (blocked) return { side, delivered: false, reason: "blocked" };
  const pending = buildCustomerPending(msg, { ...ctx, customerChatId: chatId });
  await db.collection("chat_inbox").doc(customerUid).collection("pending").doc(msg.id).set(pending);
  await db.collection("chat_status").doc(chatId)
    .set(buildStatusAck({ ownerUid, customerUid, readAt: msg.timestamp, lastMessageAt: msg.timestamp }), { merge: true })
    .catch((e) => console.warn("businessChat: estado tras respuesta", e.message));
  return { side, delivered: true };
}

/** ¿Está encendido el chat del negocio? (`app_config/global.feature_flags.business_chat`, caché 1 min). */
async function isBusinessChatEnabled(db, nowMs = Date.now()) {
  if (nowMs - flagCache.at < FLAG_CACHE_MS) return flagCache.value;
  let value = false;
  try {
    const snap = await db.collection("app_config").doc("global").get();
    const flags = (snap.exists && snap.get("feature_flags")) || {};
    value = flags.business_chat === true || String(flags.business_chat).toLowerCase() === "true";
  } catch (_) {
    value = flagCache.value;
  }
  flagCache = { value, at: nowMs };
  return value;
}

/** ¿La app del dueño ya tiene la bandeja del negocio? (si no, sus pedidos siguen en su chat como antes). */
function ownerAppSupportsBusinessChat(userData) {
  const code = Number(userData && userData.appVersionCode);
  return Number.isFinite(code) && code >= MIN_APP_VERSION_CODE;
}

/**
 * Versiones viejas del cliente: si el mensaje que llegó al buzón personal del dueño es para la tienda,
 * se copia a la bandeja del negocio y se quita del buzón personal. Devuelve true si lo movió.
 */
async function routePendingToBusiness(admin, { recipientUid, messageId, data }) {
  if (!isBusinessBoundPending(data, recipientUid)) return false;
  const db = admin.firestore();
  if (!(await isBusinessChatEnabled(db))) return false;
  const ownerSnap = await db.collection("users").doc(recipientUid).get().catch(() => null);
  if (!ownerAppSupportsBusinessChat(ownerSnap && ownerSnap.exists ? ownerSnap.data() : null)) return false;
  // Sin negocio publicado en el Mercado no hay chat del negocio: se queda en el chat personal.
  const decision = routeDecisionForPublished(data, await loadPublishedBusinessTypes(db, recipientUid));
  if (!decision.route) return false;
  const customerUid = clean(data.senderId, 128);
  const msgRef = db.collection("business_inbox").doc(recipientUid)
    .collection("threads").doc(customerUid).collection("messages").doc(messageId);
  const copy = { ...data, side: SIDE_CUSTOMER, senderUid: customerUid, routedFrom: "chat_inbox" };
  if (decision.type && !clean(copy.productStoreType, 40)) copy.productStoreType = decision.type;
  delete copy.expiresAt;
  delete copy.requestStatus;
  delete copy.requestedBy;
  await msgRef.create(copy).catch((e) => {
    if (e && e.code !== 6) throw e; // 6 = ALREADY_EXISTS (reintento del trigger)
  });
  await db.collection("chat_inbox").doc(recipientUid).collection("pending").doc(messageId).delete()
    .catch(() => {});
  return true;
}

/**
 * Trigger de la conversación (actualizada): si el equipo la leyó, el cliente ve ✓✓ azul.
 */
async function handleThreadUpdated(admin, { ownerUid, customerUid, before, after }) {
  const prevRead = num(before && before.businessReadAt);
  const readAt = num(after && after.businessReadAt);
  if (!after || readAt <= prevRead) return { skipped: "no_read_change" };
  const chatId = clean(after.customerChatId, 200) || directChatId(ownerUid, customerUid);
  await admin.firestore().collection("chat_status").doc(chatId)
    .set(buildStatusAck({ ownerUid, customerUid, readAt }), { merge: true });
  return { readAt };
}

module.exports = {
  BUSINESS_CHAT_PERMISSION,
  MIN_APP_VERSION_CODE,
  isBusinessChatEnabled,
  ownerAppSupportsBusinessChat,
  _resetFlagCacheForTests: () => { flagCache = { value: false, at: 0 }; },
  SIDE_CUSTOMER,
  SIDE_BUSINESS,
  CHANNEL_BUSINESS,
  THREAD_STATUSES,
  MESSAGE_TYPES,
  businessChatId,
  directChatId,
  isBusinessBoundPending,
  sanitizeBusinessMessage,
  threadPatchForCustomerMessage,
  threadPatchForBusinessMessage,
  buildCustomerPending,
  memberHandlesChat,
  routeDecisionForPublished,
  loadPublishedBusinessTypes,
  buildBusinessChatPushData,
  buildStatusAck,
  loadBusinessIdentity,
  listChatRecipients,
  handleBusinessMessageCreated,
  routePendingToBusiness,
  handleThreadUpdated,
};
