/**
 * Topes diarios persistentes por uid en `ai_usage/{uid}_{feature}_{YYYY-MM-DD}` (solo servidor).
 * El límite en memoria (isRateLimited) se pierde entre instancias; este no.
 * Firestore se inyecta para probarlo sin emuladores (test/aiUsageQuota.test.js).
 */

/** Consultas a Nexi (nexiAiProxy) por usuario y día. */
const NEXI_PROXY_DAILY_LIMIT = 200;

/** ¿Es una sesión de invitado (Firebase Auth anónimo)? */
function isAnonymousToken(decoded) {
  return String(decoded?.firebase?.sign_in_provider || "") === "anonymous";
}

/**
 * Suma 1 al contador del día si no llegó al tope (transacción).
 * @returns {Promise<{allowed: boolean, used: number, limit: number}>}
 */
async function consumeDailyQuota(db, { uid, feature, limit, now = Date.now() }) {
  const day = new Date(now).toISOString().slice(0, 10);
  const ref = db.collection("ai_usage").doc(`${uid}_${feature}_${day}`);
  return db.runTransaction(async (tx) => {
    const snap = await tx.get(ref);
    const used = snap.exists ? Number((snap.data() || {}).count || 0) : 0;
    if (used >= limit) return { allowed: false, used, limit };
    tx.set(ref, { uid, feature, day, count: used + 1, updatedAt: now }, { merge: true });
    return { allowed: true, used: used + 1, limit };
  });
}

module.exports = { NEXI_PROXY_DAILY_LIMIT, isAnonymousToken, consumeDailyQuota };
