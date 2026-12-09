/**
 * Prueba gratuita del Estudio IA: 3 créditos (1 sesión de 3 fotos) UNA sola vez por cuenta.
 *
 * Anti-duplicado con dos marcas que solo escribe el servidor (reglas: write false):
 *  - `ai_ledger/trial_{uid}`: se crea con tx.create, así que un segundo intento falla aunque la
 *    billetera se borrara.
 *  - `ai_wallets/{uid}.freeTrialClaimed`: para que la app sepa si mostrar la oferta.
 * Reinstalar la app no cambia el uid, así que no vuelve a regalar.
 *
 * Los créditos van a `rewardCredits` (no caducan y no los pisa el regalo mensual del plan).
 */
const FREE_TRIAL_CREDITS = 3;

function toInt(v) {
  const n = Math.trunc(Number(v));
  return Number.isFinite(n) ? n : 0;
}

function isInactiveUser(userData) {
  const d = userData || {};
  const banned =
    d.is_banned === true ||
    String(d.is_banned || "").toLowerCase() === "true" ||
    d.isBanned === true ||
    String(d.isBanned || "").toLowerCase() === "true";
  const status = String(d.accountStatus || "ACTIVE").trim().toUpperCase();
  return banned || ["SUSPENDED", "DELETED", "MERGED"].includes(status);
}

/** ¿Tiene negocio? business_type en users/{uid} o algún documento en users/{uid}/settings. */
function rootHasBusiness(userData) {
  const d = userData || {};
  return String(d.business_type || d.businessType || "").trim().length > 0;
}

function createAiFreeTrial({ db, now = () => Date.now() }) {
  async function hasBusiness(uid, userData) {
    if (rootHasBusiness(userData)) return true;
    const snap = await db.collection("users").doc(uid).collection("settings").limit(1).get();
    return !snap.empty;
  }

  /** @returns {Promise<{status: string, credits?: number, total?: number}>} */
  async function claim(uid) {
    if (!uid) return { status: "UNAUTHENTICATED" };
    const walletRef = db.collection("ai_wallets").doc(uid);
    const ledgerRef = db.collection("ai_ledger").doc(`trial_${uid}`);
    const userRef = db.collection("users").doc(uid);
    const ts = now();
    // El Estudio IA es para vendedores: sin negocio creado no hay prueba (no gasta la marca).
    const userSnap = await userRef.get();
    if (!userSnap.exists) return { status: "UNKNOWN_USER" };
    if (!(await hasBusiness(uid, userSnap.data()))) return { status: "NO_BUSINESS" };
    // Todo lo que decide el regalo se relee dentro de la transacción: dos taps simultáneos
    // compiten por crear ai_ledger/trial_{uid} y solo uno puede (tx.create).
    return db.runTransaction(async (tx) => {
      const [wSnap, lSnap, uSnap] = await Promise.all([tx.get(walletRef), tx.get(ledgerRef), tx.get(userRef)]);
      if (!uSnap.exists) return { status: "UNKNOWN_USER" };
      if (isInactiveUser(uSnap.data())) return { status: "USER_INACTIVE" };
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      if (lSnap.exists || wallet.freeTrialClaimed === true) {
        if (!wallet.freeTrialClaimed) tx.set(walletRef, { uid, freeTrialClaimed: true }, { merge: true });
        return { status: "ALREADY_CLAIMED" };
      }
      const plan = Math.max(0, toInt(wallet.planCredits));
      const reward = Math.max(0, toInt(wallet.rewardCredits)) + FREE_TRIAL_CREDITS;
      const purchased = toInt(wallet.purchasedCredits);
      const total = plan + reward + purchased;
      tx.set(
        walletRef,
        { uid, rewardCredits: reward, freeTrialClaimed: true, freeTrialClaimedAt: ts, updatedAt: ts },
        { merge: true }
      );
      tx.create(ledgerRef, {
        uid,
        type: "FREE_TRIAL",
        reason: "free_trial",
        amount: FREE_TRIAL_CREDITS,
        planDelta: 0,
        purchasedDelta: 0,
        rewardDelta: FREE_TRIAL_CREDITS,
        balanceAfter: total,
        createdAt: ts,
      });
      return { status: "GRANTED", credits: FREE_TRIAL_CREDITS, total };
    });
  }

  return { claim };
}

module.exports = { FREE_TRIAL_CREDITS, createAiFreeTrial, isInactiveUser, rootHasBusiness };
