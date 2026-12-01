/**
 * Push de mensajes de chat (fase 1 del plan de chat).
 *
 * - Solo `data` (sin bloque `notification`): así Android siempre llama a `onMessageReceived`, la app
 *   descarga el mensaje, confirma la entrega (✓✓) y crea ella misma la notificación, también con la app
 *   cerrada. Las versiones anteriores de la app ya muestran la notificación a partir de `data`.
 * - A todos los dispositivos de la cuenta (`users/{uid}/devices/{deviceId}.token`) más el token heredado
 *   `users/{uid}.fcmToken`; si no hay ninguno, al tópico `user_{uid}`.
 * - Borra los tokens que FCM informa como inválidos.
 */

const INVALID_TOKEN_CODES = new Set([
  "messaging/registration-token-not-registered",
  "messaging/invalid-registration-token",
]);

const MAX_TOKENS = 20;

function buildChatPreview(messageType, rawText) {
  const type = String(messageType || "TEXT").toUpperCase();
  const text = String(rawText || "").trim();
  if (type === "IMAGE") return "📷 Foto";
  if (type === "PRODUCT_CARD") return text ? `🛍️ ${text}` : "🛍️ Producto";
  if (type === "ORDER_ALERT") return text ? `📦 ${text}` : "📦 Pedido";
  return text || "Tienes un nuevo mensaje";
}

/** Tokens únicos de la cuenta: los de cada dispositivo primero y luego el heredado. */
function collectRecipientTokens(deviceDocs, legacyToken) {
  const tokens = [];
  const seen = new Set();
  const add = (raw) => {
    const token = String(raw || "").trim();
    if (!token || seen.has(token)) return;
    seen.add(token);
    tokens.push(token);
  };
  for (const d of deviceDocs || []) add(d && d.token);
  add(legacyToken);
  return tokens.slice(0, MAX_TOKENS);
}

/** Mensaje FCM solo de datos; todos los valores de `data` deben ser texto. */
function buildChatPushMessage({ recipientUid, messageId, data }) {
  const senderName = String(data.senderName || "Alguien").trim() || "Alguien";
  const requestStatus = String(data.requestStatus || "ACCEPTED").toUpperCase();
  const messageType = String(data.messageType || "TEXT").toUpperCase();
  const title =
    requestStatus === "PENDING"
      ? `📩 Solicitud de mensaje de ${senderName}`
      : `Nuevo mensaje de ${senderName} 💬`;

  return {
    data: {
      type: "chat",
      title,
      message: buildChatPreview(messageType, data.message),
      chatId: String(data.chatId || "").trim(),
      senderId: String(data.senderId || "").trim(),
      senderName,
      senderPhoto: String(data.senderPhoto || "").trim(),
      messageId: String(messageId || ""),
      messageType,
      recipientUid: String(recipientUid || ""),
    },
    android: {
      priority: "high",
      ttl: 24 * 60 * 60 * 1000,
    },
  };
}

/** Tokens a borrar según la respuesta de `sendEachForMulticast`. */
function findInvalidTokens(tokens, responses) {
  const invalid = [];
  (responses || []).forEach((resp, i) => {
    const code = resp && !resp.success && resp.error && resp.error.code;
    if (code && INVALID_TOKEN_CODES.has(code) && tokens[i]) invalid.push(tokens[i]);
  });
  return invalid;
}

/**
 * Envía el push del mensaje `chat_inbox/{recipientUid}/pending/{messageId}`.
 * Devuelve un resumen para el log.
 */
async function sendChatPush(admin, { recipientUid, messageId, data }) {
  const db = admin.firestore();
  const userRef = db.collection("users").doc(recipientUid);
  const [userSnap, devicesSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
  ]);
  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  const message = buildChatPushMessage({ recipientUid, messageId, data });

  if (tokens.length === 0) {
    await admin.messaging().send({ ...message, topic: `user_${recipientUid}` });
    return { mode: "topic", sent: 1, failed: 0, removed: 0 };
  }

  const batch = await admin.messaging().sendEachForMulticast({ ...message, tokens });
  const invalid = findInvalidTokens(tokens, batch.responses);
  if (invalid.length > 0) {
    const invalidSet = new Set(invalid);
    const cleanup = deviceDocs
      .filter((d) => invalidSet.has(String(d.token || "").trim()))
      .map((d) => userRef.collection("devices").doc(d.id).delete());
    if (invalidSet.has(String(legacyToken).trim())) {
      cleanup.push(userRef.update({ fcmToken: admin.firestore.FieldValue.delete() }));
    }
    await Promise.all(cleanup.map((p) => p.catch(() => {})));
  }
  return {
    mode: "tokens",
    sent: batch.successCount,
    failed: batch.failureCount,
    removed: invalid.length,
  };
}

module.exports = {
  buildChatPreview,
  collectRecipientTokens,
  buildChatPushMessage,
  findInvalidTokens,
  sendChatPush,
};
