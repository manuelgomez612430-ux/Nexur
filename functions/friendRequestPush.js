/**
 * Avisos push de solicitudes de amistad (`friend_requests/{fromUid_toUid}`), cada uno con su propia
 * notificación en la app (tipo "friend_request", distinta de los chats):
 *  - Nueva solicitud (queda PENDING)      → al destinatario: "👋 Nueva solicitud de amistad".
 *  - Solicitud aceptada (PENDING→ACCEPTED) → a quien la envió: "🤝 X aceptó tu solicitud".
 * Cancelar o rechazar no avisa a nadie.
 */
const { collectRecipientTokens, findInvalidTokens } = require("./chatPush");

function cleanName(raw, fallback) {
  const name = String(raw || "").trim();
  return name || fallback;
}

/**
 * Decide qué aviso corresponde a un cambio del documento. Pura (testeable).
 * @returns {null | {recipientUid, kind, otherUid, title, message}}
 */
function resolveFriendRequestPush(before, after) {
  if (!after) return null;
  const prevStatus = before ? String(before.status || "") : "";
  const status = String(after.status || "");
  const fromUid = String(after.fromUid || "").trim();
  const toUid = String(after.toUid || "").trim();
  if (!fromUid || !toUid || fromUid === toUid) return null;

  if (status === "PENDING" && prevStatus !== "PENDING") {
    const fromName = cleanName(after.fromName, "Alguien");
    return {
      recipientUid: toUid,
      kind: "RECEIVED",
      otherUid: fromUid,
      title: "👋 Nueva solicitud de amistad",
      message: `${fromName} quiere ser tu amigo en GoMezMart. Toca para aceptar o rechazar.`,
    };
  }
  if (status === "ACCEPTED" && prevStatus === "PENDING") {
    const toName = cleanName(after.toName, "Tu contacto");
    return {
      recipientUid: fromUid,
      kind: "ACCEPTED",
      otherUid: toUid,
      title: `🤝 ${toName} aceptó tu solicitud de amistad`,
      message: "Ahora son amigos en GoMezMart: ya pueden chatear directo.",
    };
  }
  return null;
}

function buildFriendPushMessage(push, requestId) {
  return {
    data: {
      type: "friend_request",
      kind: push.kind,
      title: push.title,
      message: push.message,
      otherUid: push.otherUid,
      recipientUid: push.recipientUid,
      requestId: String(requestId || ""),
    },
    android: { priority: "high", ttl: 3 * 24 * 60 * 60 * 1000 },
  };
}

async function sendFriendRequestPush(admin, push, requestId) {
  const db = admin.firestore();
  const userRef = db.collection("users").doc(push.recipientUid);
  const [userSnap, devicesSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
  ]);
  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  const message = buildFriendPushMessage(push, requestId);

  if (tokens.length === 0) {
    // Seguridad: nunca emitir avisos de amistad a tópicos FCM públicos (`user_{uid}`).
    return { mode: "skipped", reason: "no_tokens", sent: 0 };
  }
  const batch = await admin.messaging().sendEachForMulticast({ ...message, tokens });
  const invalid = new Set(findInvalidTokens(tokens, batch.responses));
  if (invalid.size > 0) {
    await Promise.all(
      deviceDocs
        .filter((d) => invalid.has(String(d.token || "").trim()))
        .map((d) => userRef.collection("devices").doc(d.id).delete().catch(() => {}))
    );
  }
  return { mode: "tokens", sent: batch.successCount, failed: batch.failureCount, removed: invalid.size };
}

/**
 * Amistad confirmada: cuando la solicitud pasa a ACCEPTED, el servidor crea las dos fichas
 * users/{a}/friends/{b} y users/{b}/friends/{a} (el cliente ya no puede escribirlas). Pura.
 * @returns {Array<{ownerUid: string, friendUid: string, data: object}>} vacío si no corresponde.
 */
function resolveFriendshipWrites(before, after, now = Date.now()) {
  if (!after) return [];
  const prevStatus = before ? String(before.status || "").toUpperCase() : "";
  const status = String(after.status || "").toUpperCase();
  if (status !== "ACCEPTED" || prevStatus === "ACCEPTED") return [];
  const fromUid = String(after.fromUid || "").trim();
  const toUid = String(after.toUid || "").trim();
  if (!fromUid || !toUid || fromUid === toUid) return [];
  const card = (uid, name, photo, title, fallbackName) => ({
    uid,
    name: cleanName(name, fallbackName).slice(0, 120),
    photoUrl: String(photo || "").trim().slice(0, 1000),
    businessTitle: cleanName(title, "Comprador").slice(0, 120),
    since: now,
  });
  return [
    // En la lista de quien envió la solicitud aparece el destinatario, y al revés.
    { ownerUid: fromUid, friendUid: toUid, data: card(toUid, after.toName, after.toPhoto, after.toTitle, "Amigo") },
    { ownerUid: toUid, friendUid: fromUid, data: card(fromUid, after.fromName, after.fromPhoto, after.fromTitle, "Amigo") },
  ];
}

/** Escribe las fichas de amistad (merge: no pisa campos que la app ya tuviera). */
async function applyFriendshipWrites(db, writes) {
  if (!writes.length) return 0;
  const batch = db.batch();
  for (const w of writes) {
    batch.set(db.collection("users").doc(w.ownerUid).collection("friends").doc(w.friendUid), w.data, { merge: true });
  }
  await batch.commit();
  return writes.length;
}

module.exports = {
  resolveFriendRequestPush,
  buildFriendPushMessage,
  sendFriendRequestPush,
  resolveFriendshipWrites,
  applyFriendshipWrites,
};
