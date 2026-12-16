/**
 * Push de los comunicados globales (app_messages/{msgId} con sendPush = true).
 *
 * Antes se juntaban TODOS los tokens en memoria y recién al final se enviaba. Con muchos usuarios la
 * función (60 s por defecto) se cortaba antes de mandar nada, y como Firestore puede entregar el mismo
 * evento dos veces, un comunicado podía llegar repetido. Ahora:
 * - se envía página por página (400 usuarios), así lo ya leído sale aunque la función se corte;
 * - un token repetido en varias cuentas se envía una sola vez;
 * - el comunicado se "reclama" en una transacción (pushStartedAt) antes de enviar: un segundo evento
 *   del mismo documento no vuelve a mandarlo.
 *
 * Firestore y FCM se inyectan para probarlo sin emuladores (test/announcementPush.test.js).
 */

const PAGE_SIZE = 400;
const FCM_BATCH = 500;

/** Reclama el comunicado. Devuelve false si otro evento ya lo empezó o terminó. */
async function claimAnnouncement(db, ref, serverTimestamp) {
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(ref);
    const data = snap.exists ? snap.data() || {} : {};
    if (data.pushStartedAt || data.pushProcessedAt) return false;
    tx.update(ref, { pushStartedAt: serverTimestamp() });
    return true;
  });
}

function chunk(list, size) {
  const out = [];
  for (let i = 0; i < list.length; i += size) out.push(list.slice(i, i + size));
  return out;
}

/**
 * @param {object} p
 * @param {object} p.db Firestore (admin)
 * @param {object} p.messaging admin.messaging()
 * @param {object} p.ref referencia del documento app_messages/{msgId}
 * @param {object} p.data datos del comunicado
 * @param {string} p.msgId
 * @param {function} p.serverTimestamp () => FieldValue.serverTimestamp()
 * @param {function} p.isUserInactive (userData) => boolean
 * @param {function} p.collectTokens (deviceDocs, legacyToken) => string[]
 * @param {function} p.buildMessage (tokens) => mensaje para sendEachForMulticast
 */
async function sendAnnouncementPush(p) {
  const { db, messaging, ref, data, serverTimestamp, isUserInactive, collectTokens, buildMessage } = p;
  if (!data || data.sendPush !== true) return { skipped: "NO_PUSH" };
  if (!String(data.content || "").trim()) return { skipped: "EMPTY" };
  if (!(await claimAnnouncement(db, ref, serverTimestamp))) return { skipped: "ALREADY_SENT" };

  const audience = String(data.audience || "ALL").toUpperCase();
  let targetUids = null;
  if (audience === "STORE_OWNERS") {
    // select() sin campos: solo hace falta la ruta del documento (menos datos por la red).
    const settingsSnap = await db.collectionGroup("settings").select().get();
    targetUids = new Set();
    settingsSnap.forEach((doc) => {
      const parts = doc.ref.path.split("/");
      if (parts.length >= 2 && parts[0] === "users") targetUids.add(parts[1]);
    });
  }

  const seen = new Set();
  let sentCount = 0;
  let targetCount = 0;
  let lastUserDoc = null;

  for (;;) {
    let q = db.collection("users").orderBy("__name__").limit(PAGE_SIZE);
    if (lastUserDoc) q = q.startAfter(lastUserDoc);
    const page = await q.get();
    if (page.empty) break;

    const eligible = page.docs.filter((u) => (!targetUids || targetUids.has(u.id)) && !isUserInactive(u.data()));
    const pageTokens = [];
    await Promise.all(
      eligible.map(async (u) => {
        const uData = u.data() || {};
        const legacy = typeof uData.fcmToken === "string" ? uData.fcmToken.trim() : "";
        const devSnap = await u.ref.collection("devices").get().catch(() => null);
        const devices = devSnap ? devSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
        for (const t of collectTokens(devices, legacy)) {
          if (!seen.has(t)) {
            seen.add(t);
            pageTokens.push(t);
          }
        }
      })
    );

    for (const tokens of chunk(pageTokens, FCM_BATCH)) {
      targetCount += tokens.length;
      try {
        const resp = await messaging.sendEachForMulticast(buildMessage(tokens));
        sentCount += resp?.successCount || 0;
      } catch (err) {
        // Un lote fallido no corta a los demás usuarios.
        console.warn("announcementPush lote fallido:", err?.message || err);
      }
    }

    lastUserDoc = page.docs[page.docs.length - 1];
    if (page.docs.length < PAGE_SIZE) break;
  }

  await ref.update({
    pushSentCount: sentCount,
    pushTargetCount: targetCount,
    pushProcessedAt: serverTimestamp(),
  });
  return { sentCount, targetCount };
}

module.exports = { sendAnnouncementPush, claimAnnouncement, PAGE_SIZE, FCM_BATCH };
