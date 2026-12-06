/**
 * Aviso push al dueño cuando alguien entra a su equipo con un código (tipo "team_joined").
 * Va solo al dueño (sus dispositivos o, si no hay, al tópico user_{uid}). Nunca bloquea la unión.
 */
const { collectRecipientTokens, findInvalidTokens } = require("./chatPush");
const { ROLES } = require("./teamCatalog");

const BUSINESS_LABEL = { HOTEL: "Hotel", PRODUCTS: "Productos", LOANS: "Préstamos" };

/** Arma el aviso. Pura (testeable). */
function buildTeamJoinedPush({ ownerUid, memberUid, memberName, businessType, role, businessName }) {
  const owner = String(ownerUid || "").trim();
  const member = String(memberUid || "").trim();
  if (!owner || !member || owner === member) return null;
  const name = String(memberName || "").trim().slice(0, 60) || "Un colaborador";
  const roleLabel = ROLES[businessType]?.[role]?.label || "Equipo";
  const biz = String(businessName || "").trim() || BUSINESS_LABEL[businessType] || "tu negocio";
  return {
    recipientUid: owner,
    data: {
      type: "team_joined",
      title: "👥 Nuevo miembro en tu equipo",
      message: `${name} se unió a ${biz} como ${roleLabel}.`,
      businessType: String(businessType || ""),
      memberUid: member,
      recipientUid: owner,
    },
  };
}

async function sendTeamJoinedPush(admin, push) {
  if (!push) return { sent: 0 };
  return sendDataPushToUser(admin, push.recipientUid, push.data);
}

/**
 * Aviso de solo datos a una cuenta: a sus dispositivos registrados o, si no hay, al tópico
 * user_{uid}. Borra los tokens que FCM da por inválidos.
 */
async function sendDataPushToUser(admin, recipientUid, data) {
  const push = { recipientUid, data: { ...data, recipientUid } };
  const db = admin.firestore();
  const userRef = db.collection("users").doc(push.recipientUid);
  const [userSnap, devicesSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
  ]);
  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  const message = { data: push.data, android: { priority: "high", ttl: 24 * 60 * 60 * 1000 } };
  if (tokens.length === 0) {
    // Seguridad: nunca emitir avisos de negocio/nómina a tópicos FCM públicos (`user_{uid}`).
    return { mode: "skipped", reason: "no_tokens", sent: 0, failed: 0 };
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
  return { mode: "tokens", sent: batch.successCount, failed: batch.failureCount };
}

/** Aviso del trabajo en equipo (tareas, pagos, actividad) a varias cuentas. Los valores van como texto. */
async function sendTeamWorkPush(admin, uids, data) {
  const clean = Object.fromEntries(Object.entries(data || {}).map(([k, v]) => [k, v == null ? "" : String(v)]));
  const results = await Promise.allSettled([...new Set(uids)].map((uid) => sendDataPushToUser(admin, uid, clean)));
  return { sent: results.filter((r) => r.status === "fulfilled").length };
}

module.exports = { buildTeamJoinedPush, sendTeamJoinedPush, sendDataPushToUser, sendTeamWorkPush };
