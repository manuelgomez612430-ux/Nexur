/**
 * Créditos IA de GoMezMart (1 crédito = 1 foto del Estudio IA).
 *
 * Billetera `ai_wallets/{uid}` (solo servidor escribe):
 *  - planCredits: regalo del plan del ciclo vigente. Se REEMPLAZA en cada ciclo (no se acumula).
 *  - purchasedCredits: packs comprados en Google Play. No caducan. Puede quedar negativo si
 *    Google anula una compra ya gastada (reembolso/contracargo); con total < costo no se genera.
 *
 * Bitácora `ai_ledger/{txId}`: cada movimiento con id determinista para que repetir una
 * operación nunca acredite ni cobre dos veces.
 *
 * Todo lo que toca Firestore o Play se inyecta (`db`, `now`, `playClient`) para poder probarlo
 * sin emuladores (ver test/aiCredits.test.js).
 */
const crypto = require("crypto");

const PACKAGE_NAME = "com.naxor.app";

/** Packs consumibles (INAPP) y los créditos que dan. */
const PACKS = Object.freeze({
  ai_credits_30: 30,
  ai_credits_90: 90,
  ai_credits_210: 210,
});

/** Suscripciones de Play → plan interno. */
const SUBSCRIPTION_TIERS = Object.freeze({
  verified_store_monthly: "PRO_15",
  business_vip_monthly: "VIP_30",
});

/** Regalos por plan: bienvenida (una sola vez por cuenta) y regalo de cada ciclo. */
const PLAN_GIFTS = Object.freeze({
  PRO_15: { welcome: 18, monthly: 6 },
  VIP_30: { welcome: 45, monthly: 15 },
});

const TIER_RANK = { FREE: 0, PRO_15: 1, VIP_30: 2 };

const STUDIO_COST = 3;
const STUDIO_DAILY_GENERATIONS = 20;

const LEDGER_TYPES = Object.freeze({
  WELCOME_GRANT: "WELCOME_GRANT",
  MONTHLY_PLAN_GRANT: "MONTHLY_PLAN_GRANT",
  PACK_PURCHASE: "PACK_PURCHASE",
  PACK_VOIDED: "PACK_VOIDED",
  STUDIO_SPEND: "STUDIO_SPEND",
  STUDIO_REFUND: "STUDIO_REFUND",
});

/** Error con código estable para el cliente (se traduce a HttpsError en index.js). */
class AiCreditsError extends Error {
  constructor(code, message, extra = {}) {
    super(message);
    this.code = code;
    this.extra = extra;
  }
}

/** Error de la API de Google Play con su estado HTTP. */
class PlayApiError extends Error {
  constructor(status, message) {
    super(message);
    this.status = status;
  }
}

function sha256(value) {
  return crypto.createHash("sha256").update(String(value), "utf8").digest("hex");
}

function toInt(value) {
  const n = Number(value);
  return Number.isFinite(n) ? Math.trunc(n) : 0;
}

/** Resumen público de la billetera. */
function walletView(data) {
  const planCredits = Math.max(0, toInt(data?.planCredits));
  const purchasedCredits = toInt(data?.purchasedCredits);
  return { planCredits, purchasedCredits, total: planCredits + purchasedCredits };
}

/**
 * De dónde sale un gasto: primero el regalo del plan (caduca), luego los comprados.
 * `ok` es false si el saldo total no alcanza.
 */
function computeSpend(wallet, amount) {
  const { planCredits, purchasedCredits, total } = walletView(wallet);
  const need = Math.max(0, toInt(amount));
  if (total < need) {
    return { ok: false, fromPlan: 0, fromPurchased: 0 };
  }
  const fromPlan = Math.min(planCredits, need);
  const fromPurchased = need - fromPlan;
  if (fromPurchased > Math.max(0, purchasedCredits)) {
    return { ok: false, fromPlan: 0, fromPurchased: 0 };
  }
  return { ok: true, fromPlan, fromPurchased };
}

/** Clave de día UTC (YYYY-MM-DD) y de mes (YYYY-MM). */
function dayKey(ms) {
  return new Date(ms).toISOString().slice(0, 10);
}
function monthKey(ms) {
  return new Date(ms).toISOString().slice(0, 7);
}

/**
 * Calcula el regalo de un ciclo. Pura: no toca Firestore.
 * - Mismo ciclo y mismo plan → nada (no hay doble regalo).
 * - Ciclo nuevo → bienvenida si corresponde (y está permitida), si no el regalo mensual.
 *   planCredits se reemplaza (bienvenida: nunca baja lo que ya tenía).
 * - Mismo ciclo pero sube de plan (PRO → VIP) → bienvenida VIP una sola vez con
 *   planCredits = max(actual, 45); si ya la reclamó, max(actual, mensual VIP).
 */
function planCycleGrant(wallet, { tier, cycleKey, allowWelcome }) {
  const gifts = PLAN_GIFTS[tier];
  if (!gifts || !cycleKey) return null;
  const current = Math.max(0, toInt(wallet?.planCredits));
  const prevTier = String(wallet?.planTier || "FREE");
  const prevCycle = String(wallet?.planCycleKey || "");
  const welcomeProClaimed = wallet?.welcomeProClaimed === true;
  const welcomeVipClaimed = wallet?.welcomeVipClaimed === true;

  const welcomeEligible =
    allowWelcome &&
    (tier === "VIP_30" ? !welcomeVipClaimed : !welcomeProClaimed && !welcomeVipClaimed);

  const sameCycle = prevCycle === cycleKey;
  if (sameCycle && prevTier === tier) return null;

  let type;
  let amount;
  let newPlanCredits;
  if (sameCycle) {
    // Cambio de plan dentro del mismo ciclo: solo una subida da algo.
    if ((TIER_RANK[tier] || 0) <= (TIER_RANK[prevTier] || 0)) {
      return { type: null, amount: 0, newPlanCredits: current, welcomeFlag: null };
    }
    if (welcomeEligible) {
      type = LEDGER_TYPES.WELCOME_GRANT;
      amount = gifts.welcome;
    } else {
      type = LEDGER_TYPES.MONTHLY_PLAN_GRANT;
      amount = gifts.monthly;
    }
    newPlanCredits = Math.max(current, amount);
  } else if (welcomeEligible) {
    type = LEDGER_TYPES.WELCOME_GRANT;
    amount = gifts.welcome;
    newPlanCredits = Math.max(current, amount);
  } else {
    type = LEDGER_TYPES.MONTHLY_PLAN_GRANT;
    amount = gifts.monthly;
    newPlanCredits = amount;
  }
  const welcomeFlag =
    type === LEDGER_TYPES.WELCOME_GRANT
      ? tier === "VIP_30"
        ? "welcomeVipClaimed"
        : "welcomeProClaimed"
      : null;
  return { type, amount, newPlanCredits, welcomeFlag };
}

/** Lee el plan vigente de una suscripción v2 de Play. Pura. */
function parseSubscription(sub, nowMs) {
  const state = String(sub?.subscriptionState || "");
  const entitledStates = new Set([
    "SUBSCRIPTION_STATE_ACTIVE",
    "SUBSCRIPTION_STATE_IN_GRACE_PERIOD",
    // Cancelada = no se renovará, pero sigue pagada hasta expiryTime.
    "SUBSCRIPTION_STATE_CANCELED",
  ]);
  let best = null;
  for (const item of Array.isArray(sub?.lineItems) ? sub.lineItems : []) {
    const tier = SUBSCRIPTION_TIERS[item?.productId];
    const expiresAt = Date.parse(item?.expiryTime || "");
    if (!tier || !Number.isFinite(expiresAt)) continue;
    if (!best || TIER_RANK[tier] > TIER_RANK[best.tier]) best = { tier, expiresAt };
  }
  const active = !!best && entitledStates.has(state) && best.expiresAt > nowMs;
  return {
    active,
    tier: best ? best.tier : null,
    expiresAt: best ? best.expiresAt : 0,
    orderId: String(sub?.latestOrderId || ""),
    obfuscatedAccountId: String(sub?.externalAccountIdentifiers?.obfuscatedExternalAccountId || ""),
  };
}

function mapPlayError(err) {
  const status = Number(err?.status || 0);
  if (status === 401 || status === 403) {
    return new AiCreditsError(
      "PLAY_API_NOT_CONFIGURED",
      "La verificación de compras con Google Play aún no está configurada. Tu compra está a salvo: se acreditará apenas se active."
    );
  }
  if (status === 400 || status === 404 || status === 410) {
    return new AiCreditsError("INVALID_PURCHASE", "Google Play no reconoce esta compra.");
  }
  return new AiCreditsError("PLAY_UNAVAILABLE", "No se pudo consultar Google Play. Inténtalo en un momento.");
}

/**
 * Crea las operaciones con dependencias inyectadas.
 * @param {object} deps
 * @param {object} deps.db Firestore (o un doble con collection().doc() y runTransaction()).
 * @param {() => number} [deps.now]
 * @param {object} [deps.playClient] { getProductPurchase, acknowledgeProductPurchase, getSubscriptionV2, listVoidedPurchases }
 */
function createAiCredits({ db, now = () => Date.now(), playClient = null }) {
  const walletRef = (uid) => db.collection("ai_wallets").doc(uid);
  const ledgerRef = (txId) => db.collection("ai_ledger").doc(txId);
  const usageRef = (uid, day) => db.collection("ai_usage").doc(`${uid}_productStudio_${day}`);

  function ledgerEntry(uid, type, amount, planDelta, purchasedDelta, after, extra = {}) {
    return {
      uid,
      type,
      amount,
      planDelta,
      purchasedDelta,
      balanceAfter: after.total,
      createdAt: now(),
      ...extra,
    };
  }

  /**
   * Reserva `amount` créditos para una generación del Estudio IA (falla cerrado: si la
   * transacción lanza, el llamador NO debe generar). Aplica además el tope diario persistente.
   */
  async function reserveCredits(uid, amount, requestId) {
    const ts = now();
    const day = dayKey(ts);
    return db.runTransaction(async (tx) => {
      const [wSnap, uSnap] = await Promise.all([tx.get(walletRef(uid)), tx.get(usageRef(uid, day))]);
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      const used = uSnap.exists ? toInt((uSnap.data() || {}).count) : 0;
      if (used >= STUDIO_DAILY_GENERATIONS) {
        return { ok: false, code: "DAILY_LIMIT", dailyUsed: used, dailyLimit: STUDIO_DAILY_GENERATIONS, wallet: walletView(wallet) };
      }
      const spend = computeSpend(wallet, amount);
      if (!spend.ok) {
        return { ok: false, code: "INSUFFICIENT_CREDITS", wallet: walletView(wallet) };
      }
      const before = walletView(wallet);
      const next = {
        planCredits: before.planCredits - spend.fromPlan,
        purchasedCredits: before.purchasedCredits - spend.fromPurchased,
      };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(usageRef(uid, day), { uid, feature: "productStudio", day, count: used + 1, updatedAt: ts }, { merge: true });
      tx.set(
        ledgerRef(`spend_${requestId}`),
        ledgerEntry(uid, LEDGER_TYPES.STUDIO_SPEND, amount, -spend.fromPlan, -spend.fromPurchased, after, { requestId })
      );
      return {
        ok: true,
        reservation: { requestId, amount, fromPlan: spend.fromPlan, fromPurchased: spend.fromPurchased },
        wallet: after,
      };
    });
  }

  /**
   * Devuelve `count` créditos de una reserva (fotos que fallaron). Vuelven primero a los
   * comprados (no caducan) y luego al plan, sin superar lo que salió de cada bolsa.
   * Idempotente por requestId.
   */
  async function refundCredits(uid, reservation, count, reason = "STUDIO_FAILED") {
    const n = Math.min(Math.max(0, toInt(count)), toInt(reservation?.amount));
    if (n <= 0) return null;
    const ts = now();
    return db.runTransaction(async (tx) => {
      const ref = ledgerRef(`refund_${reservation.requestId}`);
      const [wSnap, lSnap] = await Promise.all([tx.get(walletRef(uid)), tx.get(ref)]);
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      if (lSnap.exists) return walletView(wallet);
      const toPurchased = Math.min(n, toInt(reservation.fromPurchased));
      const toPlan = n - toPurchased;
      const before = walletView(wallet);
      const next = {
        planCredits: before.planCredits + toPlan,
        purchasedCredits: before.purchasedCredits + toPurchased,
      };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(
        ref,
        ledgerEntry(uid, LEDGER_TYPES.STUDIO_REFUND, n, toPlan, toPurchased, after, {
          requestId: reservation.requestId,
          reason,
        })
      );
      return after;
    });
  }

  /**
   * Aplica el regalo de un ciclo del plan (idempotente por uid+plan+ciclo).
   * @returns {{granted: boolean, type?: string, amount?: number, wallet: object}}
   */
  async function grantPlanCycle(uid, { tier, cycleKey, allowWelcome, source }) {
    const ts = now();
    return db.runTransaction(async (tx) => {
      const wSnap = await tx.get(walletRef(uid));
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      const grant = planCycleGrant(wallet, { tier, cycleKey, allowWelcome });
      if (!grant) return { granted: false, wallet: walletView(wallet) };
      const before = walletView(wallet);
      const next = { planCredits: grant.newPlanCredits, purchasedCredits: before.purchasedCredits };
      const after = walletView(next);
      const update = {
        uid,
        ...next,
        planTier: tier,
        planCycleKey: cycleKey,
        planSource: source || "PLAY",
        updatedAt: ts,
      };
      if (grant.welcomeFlag) update[grant.welcomeFlag] = true;
      tx.set(walletRef(uid), update, { merge: true });
      if (grant.type) {
        const txId = `plan_${sha256(`${uid}|${tier}|${cycleKey}`).slice(0, 32)}`;
        tx.set(
          ledgerRef(txId),
          ledgerEntry(uid, grant.type, grant.amount, grant.newPlanCredits - before.planCredits, 0, after, {
            planTier: tier,
            cycleKey,
            source: source || "PLAY",
          })
        );
      }
      return { granted: !!grant.type, type: grant.type, amount: grant.amount, wallet: after };
    });
  }

  /** Verifica con Play y acredita un pack. Idempotente por purchaseToken. */
  async function redeemPack(uid, { purchaseToken, productId }) {
    const token = String(purchaseToken || "").trim();
    const credits = PACKS[productId];
    if (!credits) throw new AiCreditsError("INVALID_PRODUCT", "Ese paquete de créditos no existe.");
    if (token.length < 10) throw new AiCreditsError("INVALID_PURCHASE", "Falta el comprobante de la compra.");
    if (!playClient) throw new AiCreditsError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");

    const tokenHash = sha256(token);
    const tokenRef = db.collection("ai_purchase_tokens").doc(tokenHash);

    // Si ya se acreditó, responder OK sin volver a consultar Play (el cliente debe consumir).
    const existing = await tokenRef.get();
    if (existing.exists) {
      const data = existing.data() || {};
      if (data.uid !== uid) throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta compra pertenece a otra cuenta.");
      const w = await walletRef(uid).get();
      return { ok: true, alreadyRedeemed: true, credits: toInt(data.credits), wallet: walletView(w.exists ? w.data() : {}) };
    }

    let purchase;
    try {
      purchase = await playClient.getProductPurchase(PACKAGE_NAME, productId, token);
    } catch (err) {
      throw mapPlayError(err);
    }
    if (toInt(purchase?.purchaseState) !== 0) {
      throw new AiCreditsError(
        "PURCHASE_NOT_COMPLETED",
        "El pago aún no se completa. Los créditos llegarán cuando Google Play lo confirme."
      );
    }
    if (String(purchase?.obfuscatedExternalAccountId || "") !== sha256(uid)) {
      throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta compra se hizo con otra cuenta de GoMezMart.");
    }

    const quantity = Math.max(1, toInt(purchase?.quantity) || 1);
    const total = credits * quantity;
    const ts = now();
    const result = await db.runTransaction(async (tx) => {
      const [tSnap, wSnap] = await Promise.all([tx.get(tokenRef), tx.get(walletRef(uid))]);
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      if (tSnap.exists) {
        const data = tSnap.data() || {};
        if (data.uid !== uid) throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta compra pertenece a otra cuenta.");
        return { ok: true, alreadyRedeemed: true, credits: toInt(data.credits), wallet: walletView(wallet) };
      }
      if (toInt(purchase?.consumptionState) === 1) {
        // Consumida en Play pero nunca acreditada por nosotros: no se acepta.
        throw new AiCreditsError("ALREADY_CONSUMED", "Esta compra ya fue usada.");
      }
      const before = walletView(wallet);
      const next = { planCredits: before.planCredits, purchasedCredits: before.purchasedCredits + total };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(tokenRef, {
        uid,
        productId,
        orderId: String(purchase?.orderId || ""),
        credits: total,
        voided: false,
        createdAt: ts,
      });
      tx.set(
        ledgerRef(`pack_${tokenHash}`),
        ledgerEntry(uid, LEDGER_TYPES.PACK_PURCHASE, total, 0, total, after, {
          productId,
          orderId: String(purchase?.orderId || ""),
        })
      );
      return { ok: true, alreadyRedeemed: false, credits: total, wallet: after };
    });

    if (!result.alreadyRedeemed && toInt(purchase?.acknowledgementState) !== 1 && playClient.acknowledgeProductPurchase) {
      try {
        await playClient.acknowledgeProductPurchase(PACKAGE_NAME, productId, token);
      } catch (err) {
        // El cliente consume (lo que también reconoce); no se pierde la compra.
        console.warn("No se pudo reconocer la compra de créditos en Play:", err?.message || err);
      }
    }
    return result;
  }

  /**
   * Sincroniza el regalo del plan: primero la suscripción de Play (si el cliente envía su
   * token), si no la cortesía del Super Admin (solo regalo mensual, por mes calendario).
   */
  async function syncPlanCredits(uid, { purchaseToken, userData } = {}) {
    const ts = now();
    const token = String(purchaseToken || "").trim();
    const userRef = db.collection("users").doc(uid);
    let play = null;

    if (token.length >= 10) {
      if (!playClient) throw new AiCreditsError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");
      let sub;
      try {
        sub = await playClient.getSubscriptionV2(PACKAGE_NAME, token);
      } catch (err) {
        throw mapPlayError(err);
      }
      play = parseSubscription(sub, ts);
      if (play.obfuscatedAccountId && play.obfuscatedAccountId !== sha256(uid)) {
        throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta suscripción pertenece a otra cuenta.");
      }
      // Suscripciones antiguas sin id ofuscado: el token queda ligado a la primera cuenta que lo usa.
      const claimRef = db.collection("ai_sub_tokens").doc(sha256(token));
      await db.runTransaction(async (tx) => {
        const snap = await tx.get(claimRef);
        if (snap.exists && (snap.data() || {}).uid !== uid) {
          throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta suscripción pertenece a otra cuenta.");
        }
        if (!snap.exists) tx.set(claimRef, { uid, createdAt: ts });
      });
      if (play.tier) {
        await userRef.set(
          { verified_plan_tier: play.tier, verified_plan_expires_at: play.expiresAt },
          { merge: true }
        );
      }
      if (play.active && play.orderId) {
        const res = await grantPlanCycle(uid, {
          tier: play.tier,
          cycleKey: play.orderId,
          allowWelcome: true,
          source: "PLAY",
        });
        return { ...res, tier: play.tier, source: "PLAY", expiresAt: play.expiresAt };
      }
    }

    let data = userData;
    if (!data) {
      const snap = await userRef.get();
      data = snap.exists ? snap.data() || {} : {};
    }
    const courtesyTier = String(data.courtesy_plan_tier || "").trim().toUpperCase();
    const courtesyExpires = toInt(data.courtesy_expires_at);
    if (PLAN_GIFTS[courtesyTier] && courtesyExpires > ts && data.verification_revoked !== true) {
      const res = await grantPlanCycle(uid, {
        tier: courtesyTier,
        cycleKey: `courtesy_${monthKey(ts)}`,
        allowWelcome: false,
        source: "COURTESY",
      });
      return { ...res, tier: courtesyTier, source: "COURTESY", expiresAt: courtesyExpires };
    }

    const w = await walletRef(uid).get();
    return { granted: false, tier: "FREE", source: null, wallet: walletView(w.exists ? w.data() : {}) };
  }

  /** Descuenta los packs anulados por Google (reembolso/contracargo). Idempotente. */
  async function applyVoidedPurchase(voided) {
    const token = String(voided?.purchaseToken || "").trim();
    if (!token) return { applied: false };
    const tokenHash = sha256(token);
    const tokenRef = db.collection("ai_purchase_tokens").doc(tokenHash);
    const ts = now();
    return db.runTransaction(async (tx) => {
      const tSnap = await tx.get(tokenRef);
      if (!tSnap.exists) return { applied: false };
      const data = tSnap.data() || {};
      if (data.voided === true) return { applied: false };
      const uid = data.uid;
      const credits = toInt(data.credits);
      const wSnap = await tx.get(walletRef(uid));
      const before = walletView(wSnap.exists ? wSnap.data() : {});
      const next = { planCredits: before.planCredits, purchasedCredits: before.purchasedCredits - credits };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(tokenRef, { voided: true, voidedAt: ts }, { merge: true });
      tx.set(
        ledgerRef(`void_${tokenHash}`),
        ledgerEntry(uid, LEDGER_TYPES.PACK_VOIDED, credits, 0, -credits, after, {
          productId: data.productId || null,
          orderId: String(voided?.orderId || data.orderId || ""),
        })
      );
      return { applied: true, uid, credits };
    });
  }

  async function reconcileVoidedPurchases({ lookbackDays = 30 } = {}) {
    if (!playClient?.listVoidedPurchases) throw new AiCreditsError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");
    const startTime = now() - lookbackDays * 24 * 60 * 60 * 1000;
    let pageToken;
    let applied = 0;
    let seen = 0;
    do {
      let page;
      try {
        page = await playClient.listVoidedPurchases(PACKAGE_NAME, { startTime, pageToken });
      } catch (err) {
        throw mapPlayError(err);
      }
      for (const v of page?.voidedPurchases || []) {
        seen += 1;
        const r = await applyVoidedPurchase(v);
        if (r.applied) applied += 1;
      }
      pageToken = page?.tokenPagination?.nextPageToken;
    } while (pageToken);
    return { seen, applied };
  }

  return {
    reserveCredits,
    refundCredits,
    grantPlanCycle,
    redeemPack,
    syncPlanCredits,
    applyVoidedPurchase,
    reconcileVoidedPurchases,
  };
}

/** Cliente real de la Google Play Developer API (androidpublisher v3). */
function createPlayClient() {
  const { GoogleAuth } = require("google-auth-library");
  const auth = new GoogleAuth({ scopes: ["https://www.googleapis.com/auth/androidpublisher"] });
  const base = "https://androidpublisher.googleapis.com/androidpublisher/v3/applications";
  const enc = encodeURIComponent;

  async function call(method, url, params) {
    try {
      const client = await auth.getClient();
      const res = await client.request({ method, url, params });
      return res.data || {};
    } catch (err) {
      const status = Number(err?.response?.status || err?.code || 0);
      throw new PlayApiError(Number.isFinite(status) ? status : 0, err?.message || "Error de Google Play");
    }
  }

  return {
    getProductPurchase: (pkg, productId, token) =>
      call("GET", `${base}/${enc(pkg)}/purchases/products/${enc(productId)}/tokens/${enc(token)}`),
    acknowledgeProductPurchase: (pkg, productId, token) =>
      call("POST", `${base}/${enc(pkg)}/purchases/products/${enc(productId)}/tokens/${enc(token)}:acknowledge`),
    getSubscriptionV2: (pkg, token) =>
      call("GET", `${base}/${enc(pkg)}/purchases/subscriptionsv2/tokens/${enc(token)}`),
    listVoidedPurchases: (pkg, { startTime, pageToken } = {}) =>
      call("GET", `${base}/${enc(pkg)}/purchases/voidedpurchases`, {
        type: 0,
        maxResults: 1000,
        ...(startTime ? { startTime } : {}),
        ...(pageToken ? { token: pageToken } : {}),
      }),
  };
}

module.exports = {
  PACKAGE_NAME,
  PACKS,
  PLAN_GIFTS,
  SUBSCRIPTION_TIERS,
  STUDIO_COST,
  STUDIO_DAILY_GENERATIONS,
  LEDGER_TYPES,
  AiCreditsError,
  PlayApiError,
  sha256,
  walletView,
  computeSpend,
  planCycleGrant,
  parseSubscription,
  createAiCredits,
  createPlayClient,
};
