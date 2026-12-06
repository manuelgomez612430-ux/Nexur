/**
 * Avisos push de amistad en Comunidad.
 *
 * - `friend_request`: alguien te envió una solicitud de amistad (estado pasa a PENDING).
 * - `friend_accepted`: aceptaron la solicitud que tú enviaste (PENDING -> ACCEPTED).
 *
 * Solo `data` (como el chat), así la app arma su propia notificación y al tocarla abre
 * Comunidad > Solicitudes o Amigos. Se usa `actorUid` y no `senderId` para que las versiones
 * anteriores de la app no lo confundan con un mensaje de chat.
 * No se avisa si el destinatario bloqueó a quien hizo la acción.
 */

const { collectRecipientTokens, findInvalidTokens } = require("./chatPush");

const str = (v) => String(v == null ? "" : v).trim();
const upper = (v) => str(v).toUpperCase();

/** Decide qué aviso corresponde a un cambio de `friend_requests/{id}` (o null si ninguno). */
function resolveFriendRequestEvent(before, after) {
  if (!after) return null;
  const fromUid = str(after.fromUid);
  const toUid = str(after.toUid);
  if (!fromUid || !toUid || fromUid === toUid) return null;
  const prev = before ? upper(before.status) : "";
  const next = upper(after.status);

  if (next === "PENDING" && prev !== "PENDING") {
    return {
      kind: "friend_request",
      recipientUid: toUid,
      actorUid: fromUid,
      actorName: str(after.fromName) || "Alguien",
      actorPhoto: str(after.fromPhoto),
      note: str(after.note),
    };
  }
  if (next === "ACCEPTED" && prev === "PENDING") {
    return {
      kind: "friend_accepted",
      recipientUid: fromUid,
      actorUid: toUid,
      actorName: str(after.toName) || "Tu contacto",
      actorPhoto: str(after.toPhoto),
      note: "",
    };
  }
  return null;
}

/** Mensaje FCM solo de datos; todos los valores de `data` son texto. */
function buildFriendPushMessage(evt) {
  const isRequest = evt.kind === "friend_request";
  const title = isRequest
    ? `👋 ${evt.actorName} te envió una solicitud de amistad`
    : `🤝 ${evt.actorName} aceptó tu solicitud de amistad`;
  const message = isRequest
    ? (evt.note ? `“${evt.note.slice(0, 140)}” · Toca para responder` : "Toca para aceptarla o rechazarla")
    : "Ya son amigos. Ahora pueden chatear directo.";
  return {
    data: {
      type: evt.kind,
      title,
      message,
      actorUid: str(evt.actorUid),
      actorName: str(evt.actorName),
      actorPhoto: str(evt.actorPhoto),
      recipientUid: str(evt.recipientUid),
      communityFilter: isRequest ? "REQUESTS" : "FRIENDS",
    },
    android: {
      priority: "high",
      ttl: 3 * 24 * 60 * 60 * 1000,
    },
  };
}

/** Envía el aviso a todos los dispositivos del destinatario. */
async function sendFriendPush(admin, evt) {
  const db = admin.firestore();
  const userRef = db.collection("users").doc(evt.recipientUid);
  const [userSnap, devicesSnap, blockedSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
    userRef.collection("blocked_users").doc(evt.actorUid).get().catch(() => null),
  ]);
  if (blockedSnap && blockedSnap.exists) return { mode: "skipped", reason: "blocked" };

  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  const message = buildFriendPushMessage(evt);

  if (tokens.length === 0) {
    // Seguridad: nunca emitir avisos de amistad a tópicos FCM públicos (`user_{uid}`).
    return { mode: "skipped", reason: "no_tokens", sent: 0, failed: 0, removed: 0 };
  }

  const batch = await admin.messaging().sendEachForMulticast({ ...message, tokens });
  const invalid = findInvalidTokens(tokens, batch.responses);
  if (invalid.length > 0) {
    const invalidSet = new Set(invalid);
    const cleanup = deviceDocs
      .filter((d) => invalidSet.has(str(d.token)))
      .map((d) => userRef.collection("devices").doc(d.id).delete());
    if (invalidSet.has(str(legacyToken))) {
      cleanup.push(userRef.update({ fcmToken: admin.firestore.FieldValue.delete() }));
    }
    await Promise.all(cleanup.map((p) => p.catch(() => {})));
  }
  return { mode: "tokens", sent: batch.successCount, failed: batch.failureCount, removed: invalid.length };
}

module.exports = { resolveFriendRequestEvent, buildFriendPushMessage, sendFriendPush };
