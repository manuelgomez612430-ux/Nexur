/**
 * Créditos IA de GoMezMart (1 crédito = 1 foto del Estudio IA).
 *
 * Billetera `ai_wallets/{uid}` (solo servidor escribe):
 *  - planCredits: regalo del plan del ciclo vigente. Se REEMPLAZA en cada ciclo (no se acumula).
 *  - rewardCredits: ganados viendo anuncios con recompensa (ver adRewards.js). No caducan.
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
const { buildPlanQuotaFields } = require("./identityGovernance");

const PACKAGE_NAME = "com.naxor.app";

/** Packs consumibles (INAPP) y los créditos que dan. */
const PACKS = Object.freeze({
  ai_credits_30: 30,
  ai_credits_90: 90,
  ai_credits_210: 210,
});

/** Suscripciones de Play → plan interno (nuevos 4 planes de pago + 2 legacy preservados). */
const SUBSCRIPTION_TIERS = Object.freeze({
  // Legacy Play Billing Product IDs
  verified_store_monthly: "PRO_15",
  business_vip_monthly: "VIP_30",
  // Nueva estructura de 5 planes GoMezMart
  plan_basic_monthly: "BASIC",
  plan_pro_monthly: "PRO",
  plan_business_monthly: "BUSINESS",
  plan_vip_monthly: "VIP",
});

/** Regalos por plan: bienvenida (una sola vez por cuenta) y regalo de cada ciclo. */
const PLAN_GIFTS = Object.freeze({
  // Legacy (preservado para 100 % compatibilidad con tests y suscripciones existentes)
  PRO_15: { welcome: 18, monthly: 6 },
  VIP_30: { welcome: 45, monthly: 15 },
  // Nueva estructura de 5 planes (FREE=0, BASIC=15, PRO=40, BUSINESS=100, VIP=250 IA/mes)
  BASIC: { welcome: 15, monthly: 15 },
  PRO: { welcome: 40, monthly: 40 },
  BUSINESS: { welcome: 100, monthly: 100 },
  PREMIUM: { welcome: 100, monthly: 100 },
  VIP: { welcome: 250, monthly: 250 },
});

/**
 * Opción A (2026-12-09): las recargas NO tienen bono por plan. Cada pack entrega exactamente
 * sus créditos (30 / 90 / 210). Se conserva la tabla (todo 0) por compatibilidad de exportes.
 */
const PACK_BONUS_PERCENT = Object.freeze({
  FREE: 0,
  BASIC: 0,
  PRO_15: 0,
  PRO: 0,
  VIP_30: 0,
  BUSINESS: 0,
  PREMIUM: 0,
  VIP: 0,
});

const TIER_RANK = Object.freeze({
  FREE: 0,
  BASIC: 1,
  PRO_15: 2,
  PRO: 2,
  VIP_30: 3,
  BUSINESS: 3,
  PREMIUM: 3,
  VIP: 4,
});

const STUDIO_COST = 3;
const STUDIO_DAILY_GENERATIONS = 20;

const LEDGER_TYPES = Object.freeze({
  WELCOME_GRANT: "WELCOME_GRANT",
  MONTHLY_PLAN_GRANT: "MONTHLY_PLAN_GRANT",
  PACK_PURCHASE: "PACK_PURCHASE",
  PACK_VOIDED: "PACK_VOIDED",
  SUB_VOIDED: "SUB_VOIDED",
  STUDIO_SPEND: "STUDIO_SPEND",
  STUDIO_REFUND: "STUDIO_REFUND",
  ADMIN_ADJUST: "ADMIN_ADJUST",
  AD_REWARD: "AD_REWARD",
  NEXI_SPEND: "NEXI_SPEND",
});

/** Nexi: 1 crédito por tarea con IA cuando ya no queda cuota diaria del plan; tope diario de seguridad. */
const NEXI_COST = 1;
const NEXI_DAILY_PAID_TASKS = 150;
/** Por defecto 1 crédito paga 5 tareas de Nexi (editable en app_config/nexi_pricing). */
const NEXI_TASKS_PER_CREDIT = 5;

/** Tarifa de Nexi saneada: apagada salvo enabled === true; límites para no regalar ni cobrar de más. */
function normalizeNexiPricing(raw) {
  const d = raw && typeof raw === "object" ? raw : {};
  const per = Number.isFinite(Number(d.tasksPerCredit)) ? Math.floor(Number(d.tasksPerCredit)) : NEXI_TASKS_PER_CREDIT;
  const daily = Number.isFinite(Number(d.dailyPaidTasks)) ? Math.floor(Number(d.dailyPaidTasks)) : NEXI_DAILY_PAID_TASKS;
  return {
    enabled: d.enabled === true,
    tasksPerCredit: Math.min(Math.max(per, 1), 50),
    dailyPaidTasks: Math.min(Math.max(daily, 1), 500),
  };
}

/** Precio de lista en soles de cada pack (para el ingreso bruto estimado del panel). */
const PACK_PRICES_PEN = Object.freeze({ ai_credits_30: 10, ai_credits_90: 25, ai_credits_210: 55 });
/** Costo estimado de Vertex AI por foto 1K (gemini-3.1-flash-lite-image). */
const VERTEX_COST_PER_PHOTO_USD = 0.0336;
const ADMIN_ADJUST_MAX = 500;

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

/**
 * ¿Compra de prueba? Play (purchases.products.get) solo pone `purchaseType` en compras que no son
 * normales: 0 = prueba (license testing), 1 = código promocional, 2 = con recompensa.
 */
function isTestPurchase(purchase) {
  const raw = purchase?.purchaseType;
  if (raw === undefined || raw === null || raw === "") return false;
  return Number(raw) === 0;
}

/** ¿Suscripción de prueba (license testing en subscriptionsv2)? */
function isTestSubscription(sub) {
  return Boolean(sub && sub.testPurchase != null && typeof sub.testPurchase === "object");
}

function isUserBlockedFromPlan(userData) {
  if (!userData || typeof userData !== "object") return false;
  const banned =
    userData.is_banned === true ||
    String(userData.is_banned || "").toLowerCase() === "true" ||
    userData.isBanned === true ||
    String(userData.isBanned || "").toLowerCase() === "true";
  const revoked =
    userData.verification_revoked === true ||
    String(userData.verification_revoked || "").toLowerCase() === "true";
  const status = String(userData.accountStatus || "ACTIVE").trim().toUpperCase();
  return banned || revoked || ["DELETED", "MERGED", "SUSPENDED"].includes(status);
}

function toInt(value) {
  const n = Number(value);
  return Number.isFinite(n) ? Math.trunc(n) : 0;
}

/** Resumen público de la billetera. */
function walletView(data) {
  const planCredits = Math.max(0, toInt(data?.planCredits));
  const rewardCredits = Math.max(0, toInt(data?.rewardCredits));
  const purchasedCredits = toInt(data?.purchasedCredits);
  return { planCredits, rewardCredits, purchasedCredits, total: planCredits + rewardCredits + purchasedCredits };
}

/**
 * De dónde sale un gasto: primero el regalo del plan (caduca), luego los ganados con anuncios
 * y al final los comprados (los que costaron dinero al usuario).
 * `ok` es false si el saldo total no alcanza.
 */
function computeSpend(wallet, amount) {
  const { planCredits, rewardCredits, purchasedCredits, total } = walletView(wallet);
  const need = Math.max(0, toInt(amount));
  const none = { ok: false, fromPlan: 0, fromReward: 0, fromPurchased: 0 };
  if (total < need) return none;
  const fromPlan = Math.min(planCredits, need);
  const fromReward = Math.min(rewardCredits, need - fromPlan);
  const fromPurchased = need - fromPlan - fromReward;
  if (fromPurchased > Math.max(0, purchasedCredits)) return none;
  return { ok: true, fromPlan, fromReward, fromPurchased };
}

/**
 * Determina el plan vigente confiable a partir de `users/{uid}` (suscripción verificada por
 * Play o cortesía activa del SuperAdmin, nunca confía en campos editables por el cliente).
 */
function resolveTrustedActiveTier(userData, nowMs) {
  if (!userData || userData.verification_revoked === true) return "FREE";
  let best = "FREE";
  const verifiedTier = String(userData.verified_plan_tier || "").trim().toUpperCase();
  const verifiedExp = toInt(userData.verified_plan_expires_at);
  if (TIER_RANK[verifiedTier] > TIER_RANK[best] && verifiedExp > nowMs) {
    best = verifiedTier;
  }
  const courtesyTier = String(userData.courtesy_plan_tier || "").trim().toUpperCase();
  const courtesyExp = toInt(userData.courtesy_expires_at);
  if (TIER_RANK[courtesyTier] > TIER_RANK[best] && courtesyExp > nowMs) {
    best = courtesyTier;
  }
  return best;
}

/**
 * Calcula los créditos de un pack incluyendo el bono del plan (+10% Pro, +20% Empresarial).
 * Todos los packs son múltiplos de 30, así que el bono siempre resulta en productos completos.
 */
function computePackCredits(productId, quantity, tier) {
  const unit = PACKS[productId] || 0;
  const qty = Math.max(1, toInt(quantity) || 1);
  const baseCredits = unit * qty;
  const bonusPercent = PACK_BONUS_PERCENT[tier] || 0; // siempre 0 (Opción A)
  const bonusCredits = Math.floor((baseCredits * bonusPercent) / 100);
  return {
    baseCredits,
    bonusPercent,
    bonusCredits,
    totalCredits: baseCredits + bonusCredits,
  };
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
  const welcomeBasicClaimed = wallet?.welcomeBasicClaimed === true;
  const welcomeProClaimed = wallet?.welcomeProClaimed === true;
  const welcomeBusinessClaimed = wallet?.welcomeBusinessClaimed === true;
  const welcomeVipClaimed = wallet?.welcomeVipClaimed === true;

  const welcomeFlagForTier = (t) => {
    if (t === "VIP_30" || t === "VIP") return "welcomeVipClaimed";
    if (t === "BUSINESS" || t === "PREMIUM") return "welcomeBusinessClaimed";
    if (t === "BASIC") return "welcomeBasicClaimed";
    return "welcomeProClaimed";
  };

  const welcomeEligible = (() => {
    if (!allowWelcome) return false;
    if (tier === "VIP_30" || tier === "VIP") return !welcomeVipClaimed;
    if (tier === "BUSINESS" || tier === "PREMIUM") return !welcomeBusinessClaimed && !welcomeVipClaimed;
    if (tier === "BASIC") return !welcomeBasicClaimed && !welcomeProClaimed && !welcomeBusinessClaimed && !welcomeVipClaimed;
    return !welcomeProClaimed && !welcomeVipClaimed;
  })();

  const sameCycle = prevCycle === cycleKey;
  if (sameCycle && prevTier === tier) {
    // Mismo ciclo y plan: solo una bienvenida aún no reclamada (p. ej. cortesía con
    // courtesy_ai_welcome activada después del regalo mensual) puede sumar algo.
    if (!welcomeEligible) return null;
    return {
      type: LEDGER_TYPES.WELCOME_GRANT,
      amount: gifts.welcome,
      newPlanCredits: Math.max(current, gifts.welcome),
      welcomeFlag: welcomeFlagForTier(tier),
    };
  }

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
  const welcomeFlag = type === LEDGER_TYPES.WELCOME_GRANT ? welcomeFlagForTier(tier) : null;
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
    isTestPurchase: isTestSubscription(sub),
  };
}

const SUB_NOT_LINKED_MESSAGE =
  "No pudimos confirmar que esta suscripción sea de tu cuenta. Escríbenos a soporte desde Ayuda y la vinculamos.";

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
        rewardCredits: before.rewardCredits - spend.fromReward,
        purchasedCredits: before.purchasedCredits - spend.fromPurchased,
      };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(usageRef(uid, day), { uid, feature: "productStudio", day, count: used + 1, updatedAt: ts }, { merge: true });
      tx.set(
        ledgerRef(`spend_${requestId}`),
        ledgerEntry(uid, LEDGER_TYPES.STUDIO_SPEND, amount, -spend.fromPlan, -spend.fromPurchased, after, {
          requestId,
          rewardDelta: -spend.fromReward,
        })
      );
      return {
        ok: true,
        reservation: {
          requestId,
          amount,
          fromPlan: spend.fromPlan,
          fromReward: spend.fromReward,
          fromPurchased: spend.fromPurchased,
        },
        wallet: after,
      };
    });
  }

  /** Tarifa de Nexi editable sin publicar app: app_config/nexi_pricing. */
  async function readNexiPricing() {
    try {
      const snap = await db.collection("app_config").doc("nexi_pricing").get();
      return normalizeNexiPricing(snap.exists ? snap.data() : null);
    } catch (_) {
      return normalizeNexiPricing(null);
    }
  }

  /**
   * Cobra una tarea de Nexi con IA cuando el plan ya no tiene cuota diaria. 1 crédito paga
   * `tasksPerCredit` tareas. Apagado mientras app_config/nexi_pricing.enabled no sea true.
   * Idempotente por requestId: reintentar la misma tarea no cobra dos veces.
   */
  async function spendForNexi(uid, requestId) {
    const id = String(requestId || "").trim();
    if (!/^[A-Za-z0-9_-]{8,80}$/.test(id)) {
      throw new AiCreditsError("INVALID_REQUEST", "Solicitud inválida.");
    }
    const pricing = await readNexiPricing();
    if (!pricing.enabled) return { ok: false, code: "DISABLED" };
    const ts = now();
    const day = dayKey(ts);
    const uRef = db.collection("ai_usage").doc(`${uid}_nexi_${day}`);
    const lRef = ledgerRef(`nexi_${uid}_${id}`);
    return db.runTransaction(async (tx) => {
      const [wSnap, uSnap, lSnap] = await Promise.all([tx.get(walletRef(uid)), tx.get(uRef), tx.get(lRef)]);
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      if (lSnap.exists) return { ok: true, alreadyCharged: true, wallet: walletView(wallet) };
      const used = uSnap.exists ? toInt((uSnap.data() || {}).count) : 0;
      if (used >= pricing.dailyPaidTasks) {
        return { ok: false, code: "DAILY_LIMIT", dailyUsed: used, dailyLimit: pricing.dailyPaidTasks, wallet: walletView(wallet) };
      }
      // 1 crédito paga un bloque de `tasksPerCredit` tareas: si quedan tareas prepagadas no se cobra.
      const prepaid = toInt(wallet.nexiPrepaidTasks);
      if (prepaid > 0) {
        tx.set(walletRef(uid), { uid, nexiPrepaidTasks: prepaid - 1, updatedAt: ts }, { merge: true });
        tx.set(uRef, { uid, feature: "nexi", day, count: used + 1, updatedAt: ts }, { merge: true });
        tx.set(lRef, { uid, type: "NEXI_PREPAID", requestId: id, createdAt: ts });
        return { ok: true, charged: 0, prepaidLeft: prepaid - 1, wallet: walletView(wallet) };
      }
      const spend = computeSpend(wallet, NEXI_COST);
      if (!spend.ok) return { ok: false, code: "INSUFFICIENT_CREDITS", wallet: walletView(wallet) };
      const before = walletView(wallet);
      const next = {
        planCredits: before.planCredits - spend.fromPlan,
        rewardCredits: before.rewardCredits - spend.fromReward,
        purchasedCredits: before.purchasedCredits - spend.fromPurchased,
      };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, nexiPrepaidTasks: pricing.tasksPerCredit - 1, updatedAt: ts }, { merge: true });
      tx.set(uRef, { uid, feature: "nexi", day, count: used + 1, updatedAt: ts }, { merge: true });
      tx.set(
        lRef,
        ledgerEntry(uid, LEDGER_TYPES.NEXI_SPEND, NEXI_COST, -spend.fromPlan, -spend.fromPurchased, after, {
          requestId: id,
          rewardDelta: -spend.fromReward,
        })
      );
      return { ok: true, charged: NEXI_COST, prepaidLeft: pricing.tasksPerCredit - 1, wallet: after };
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
      const toReward = Math.min(n - toPurchased, Math.max(0, toInt(reservation.fromReward)));
      const toPlan = n - toPurchased - toReward;
      const before = walletView(wallet);
      const next = {
        planCredits: before.planCredits + toPlan,
        rewardCredits: before.rewardCredits + toReward,
        purchasedCredits: before.purchasedCredits + toPurchased,
      };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(
        ref,
        ledgerEntry(uid, LEDGER_TYPES.STUDIO_REFUND, n, toPlan, toPurchased, after, {
          requestId: reservation.requestId,
          reason,
          rewardDelta: toReward,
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
      const next = { planCredits: grant.newPlanCredits, rewardCredits: before.rewardCredits, purchasedCredits: before.purchasedCredits };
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
    // Compras de prueba (cuentas de "pruebas de licencia" de Play: purchaseType 0) no cuestan dinero:
    // solo un SuperAdmin (admins/{uid}) recibe créditos con ellas, para probar el flujo.
    const testPurchase = isTestPurchase(purchase);
    if (testPurchase) {
      const adminSnap = await db.collection("admins").doc(uid).get();
      if (!adminSnap.exists) {
        throw new AiCreditsError(
          "TEST_PURCHASE_NOT_ALLOWED",
          "Esta es una compra de prueba de Google Play y no entrega créditos."
        );
      }
    }

    const quantity = Math.max(1, toInt(purchase?.quantity) || 1);
    const ts = now();
    const userRef = db.collection("users").doc(uid);
    const result = await db.runTransaction(async (tx) => {
      const [tSnap, wSnap, uSnap] = await Promise.all([tx.get(tokenRef), tx.get(walletRef(uid)), tx.get(userRef)]);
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
      const activeTier = resolveTrustedActiveTier(uSnap.exists ? uSnap.data() : {}, ts);
      const calc = computePackCredits(productId, quantity, activeTier);
      const total = calc.totalCredits;
      const before = walletView(wallet);
      const next = { planCredits: before.planCredits, rewardCredits: before.rewardCredits, purchasedCredits: before.purchasedCredits + total };
      const after = walletView(next);
      tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      tx.set(tokenRef, {
        uid,
        productId,
        orderId: String(purchase?.orderId || ""),
        credits: total,
        baseCredits: calc.baseCredits,
        bonusCredits: calc.bonusCredits,
        bonusPercent: calc.bonusPercent,
        planTier: activeTier,
        testPurchase,
        voided: false,
        createdAt: ts,
      });
      tx.set(
        ledgerRef(`pack_${tokenHash}`),
        ledgerEntry(uid, LEDGER_TYPES.PACK_PURCHASE, total, 0, total, after, {
          productId,
          orderId: String(purchase?.orderId || ""),
          baseCredits: calc.baseCredits,
          bonusCredits: calc.bonusCredits,
          bonusPercent: calc.bonusPercent,
          planTier: activeTier,
        })
      );
      return {
        ok: true,
        alreadyRedeemed: false,
        credits: total,
        baseCredits: calc.baseCredits,
        bonusCredits: calc.bonusCredits,
        bonusPercent: calc.bonusPercent,
        wallet: after,
      };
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
    let data = userData;
    if (!data) {
      const snap = await userRef.get();
      data = snap.exists ? snap.data() || {} : {};
    }
    if (isUserBlockedFromPlan(data)) {
      const w = await walletRef(uid).get();
      return { granted: false, tier: "FREE", source: null, blocked: true, wallet: walletView(w.exists ? w.data() : {}) };
    }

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
      if (play.isTestPurchase) {
        const adminSnap = await db.collection("admins").doc(uid).get();
        if (!adminSnap.exists) {
          throw new AiCreditsError(
            "TEST_PURCHASE_NOT_ALLOWED",
            "Esta es una suscripción de prueba de Google Play y no entrega créditos."
          );
        }
      }
      if (play.obfuscatedAccountId && play.obfuscatedAccountId !== sha256(uid)) {
        throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta suscripción pertenece a otra cuenta.");
      }
      const claimRef = db.collection("ai_sub_tokens").doc(sha256(token));
      await db.runTransaction(async (tx) => {
        const snap = await tx.get(claimRef);
        const owner = snap.exists ? (snap.data() || {}).uid : null;
        if (snap.exists && owner !== uid) {
          throw new AiCreditsError("ACCOUNT_MISMATCH", "Esta suscripción pertenece a otra cuenta.");
        }
        if (!play.obfuscatedAccountId && !snap.exists) {
          // Suscripción antigua sin id ofuscado: ya no vale "el primero que la usa se la queda".
          // Solo se acepta si la migración o un SuperAdmin la vinculó antes a esta cuenta.
          throw new AiCreditsError("ACCOUNT_MISMATCH", SUB_NOT_LINKED_MESSAGE);
        }
        if (!snap.exists) tx.set(claimRef, { uid, createdAt: ts, source: "PLAY_OBFUSCATED_ID", testPurchase: play.isTestPurchase });
      });
      if (play.tier) {
        await userRef.set(
          {
            verified_plan_tier: play.tier,
            // Si Play ya no la da por vigente (pausada, en espera, revocada), no cuenta como plan.
            verified_plan_expires_at: play.active ? play.expiresAt : Math.min(play.expiresAt, ts),
            ...buildPlanQuotaFields(play.active ? play.tier : "FREE"),
          },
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

    // La CORTESÍA da el plan (almacenamiento, colaboradores, etc.) pero NO créditos IA mensuales
    // ni de bienvenida: la IA cuesta dinero real por foto. Un pago manual distinto de cortesía
    // podría acreditar cuota en el futuro con su propio source (no se mezcla con este).
    const courtesyTier = String(data.courtesy_plan_tier || "").trim().toUpperCase();
    const courtesyExpires = toInt(data.courtesy_expires_at);
    if (PLAN_GIFTS[courtesyTier] && courtesyExpires > ts && data.verification_revoked !== true) {
      const w = await walletRef(uid).get();
      return {
        granted: false,
        tier: courtesyTier,
        source: "COURTESY",
        expiresAt: courtesyExpires,
        courtesyNoAiQuota: true,
        wallet: walletView(w.exists ? w.data() : {}),
      };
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
      const next = { planCredits: before.planCredits, rewardCredits: before.rewardCredits, purchasedCredits: before.purchasedCredits - credits };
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

  /** Revoca suscripciones anuladas/reembolsadas por Google Play (`type: 1`). Idempotente. */
  async function applyVoidedSubscription(voided) {
    const token = String(voided?.purchaseToken || "").trim();
    if (!token) return { applied: false };
    const tokenHash = sha256(token);
    const subRef = db.collection("ai_sub_tokens").doc(tokenHash);
    const ts = now();
    return db.runTransaction(async (tx) => {
      const sSnap = await tx.get(subRef);
      if (!sSnap.exists) return { applied: false };
      const data = sSnap.data() || {};
      if (data.voided === true) return { applied: false };
      const uid = data.uid;
      if (!uid) return { applied: false };
      const userRef = db.collection("users").doc(uid);
      const [uSnap, wSnap] = await Promise.all([tx.get(userRef), tx.get(walletRef(uid))]);
      const userData = uSnap.exists ? uSnap.data() || {} : {};
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      const before = walletView(wallet);
      const revokePlanCredits = wallet.planSource === "PLAY" ? before.planCredits : 0;
      const next = {
        planCredits: before.planCredits - revokePlanCredits,
        rewardCredits: before.rewardCredits,
        purchasedCredits: before.purchasedCredits,
      };
      const after = walletView(next);
      tx.set(
        userRef,
        {
          verified_plan_expires_at: Math.min(toInt(userData.verified_plan_expires_at) || ts, ts),
          verified_plan_voided_at: ts,
        },
        { merge: true }
      );
      if (revokePlanCredits > 0) {
        tx.set(walletRef(uid), { uid, ...next, updatedAt: ts }, { merge: true });
      }
      tx.set(subRef, { voided: true, voidedAt: ts, voidedOrderId: String(voided?.orderId || "") }, { merge: true });
      tx.set(
        ledgerRef(`void_sub_${tokenHash}`),
        ledgerEntry(uid, LEDGER_TYPES.SUB_VOIDED, revokePlanCredits, -revokePlanCredits, 0, after, {
          orderId: String(voided?.orderId || ""),
        })
      );
      return { applied: true, uid, credits: revokePlanCredits, kind: "SUBSCRIPTION" };
    });
  }

  async function reconcileVoidedPurchases({ lookbackDays = 30 } = {}) {
    if (!playClient?.listVoidedPurchases) throw new AiCreditsError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");
    const startTime = now() - lookbackDays * 24 * 60 * 60 * 1000;
    const seenTokens = new Set();
    let applied = 0;
    let appliedSubscriptions = 0;

    for (const type of [0, 1]) {
      let pageToken;
      do {
        let page;
        try {
          page = await playClient.listVoidedPurchases(PACKAGE_NAME, { startTime, pageToken, type });
        } catch (err) {
          throw mapPlayError(err);
        }
        for (const v of page?.voidedPurchases || []) {
          const tok = String(v?.purchaseToken || "").trim();
          if (tok) seenTokens.add(sha256(tok));
          if (type === 0) {
            const r = await applyVoidedPurchase(v);
            if (r.applied) applied += 1;
          } else {
            const r = await applyVoidedSubscription(v);
            if (r.applied) {
              applied += 1;
              appliedSubscriptions += 1;
            }
          }
        }
        pageToken = page?.tokenPagination?.nextPageToken;
      } while (pageToken);
    }
    return { seen: seenTokens.size, applied, appliedSubscriptions };
  }

  /** Panel admin: billetera completa + últimos movimientos del usuario. */
  async function adminGetCredits(uid, { limit = 50 } = {}) {
    const target = String(uid || "").trim();
    if (!target) throw new AiCreditsError("INVALID_ARGUMENT", "Falta el uid del usuario.");
    const [wSnap, ledgerSnap] = await Promise.all([
      walletRef(target).get(),
      db.collection("ai_ledger").where("uid", "==", target).orderBy("createdAt", "desc").limit(limit).get(),
    ]);
    const raw = wSnap.exists ? wSnap.data() || {} : {};
    return {
      uid: target,
      exists: wSnap.exists,
      wallet: {
        ...walletView(raw),
        planTier: raw.planTier || null,
        planCycleKey: raw.planCycleKey || null,
        planSource: raw.planSource || null,
        welcomeProClaimed: raw.welcomeProClaimed === true,
        welcomeVipClaimed: raw.welcomeVipClaimed === true,
        updatedAt: toInt(raw.updatedAt) || null,
      },
      ledger: ledgerSnap.docs.map((d) => ({ id: d.id, ...(d.data() || {}) })),
    };
  }

  /**
   * Panel admin: ajuste manual en una bolsa (plan o comprados). |amount| <= 500 y motivo de
   * 5+ caracteres. El plan no puede quedar en negativo; los comprados sí (recuperar fraude).
   */
  async function adminAdjustCredits(adminUid, { uid, amount, bucket, reason, requestId }) {
    const target = String(uid || "").trim();
    const delta = Number(amount);
    const why = String(reason || "").trim();
    if (!target) throw new AiCreditsError("INVALID_ARGUMENT", "Falta el uid del usuario.");
    if (!Number.isInteger(delta) || delta === 0 || Math.abs(delta) > ADMIN_ADJUST_MAX) {
      throw new AiCreditsError("INVALID_ARGUMENT", `El ajuste debe ser un entero distinto de 0 y de máximo ${ADMIN_ADJUST_MAX}.`);
    }
    if (bucket !== "purchased" && bucket !== "plan") {
      throw new AiCreditsError("INVALID_ARGUMENT", 'La bolsa debe ser "purchased" o "plan".');
    }
    if (why.length < 5) throw new AiCreditsError("INVALID_ARGUMENT", "Escribe un motivo de al menos 5 caracteres.");
    const ts = now();
    const cleanReqId = requestId ? String(requestId).trim().slice(0, 128) : "";
    const txId = `admin_${cleanReqId || crypto.randomUUID()}`;
    const lRef = ledgerRef(txId);
    return db.runTransaction(async (tx) => {
      const [wSnap, lSnap] = await Promise.all([tx.get(walletRef(target)), tx.get(lRef)]);
      const before = walletView(wSnap.exists ? wSnap.data() : {});
      if (cleanReqId && lSnap.exists) {
        return { ok: true, alreadyApplied: true, txId, uid: target, bucket, amount: delta, wallet: before };
      }
      const next = { planCredits: before.planCredits, rewardCredits: before.rewardCredits, purchasedCredits: before.purchasedCredits };
      if (bucket === "plan") {
        if (before.planCredits + delta < 0) {
          throw new AiCreditsError("INVALID_ARGUMENT", `El usuario solo tiene ${before.planCredits} créditos del plan.`);
        }
        next.planCredits += delta;
      } else {
        next.purchasedCredits += delta;
      }
      const after = walletView(next);
      tx.set(walletRef(target), { uid: target, ...next, updatedAt: ts }, { merge: true });
      tx.set(
        lRef,
        ledgerEntry(target, LEDGER_TYPES.ADMIN_ADJUST, delta,
          bucket === "plan" ? delta : 0, bucket === "purchased" ? delta : 0, after,
          { adminUid, reason: why, bucket })
      );
      return { ok: true, alreadyApplied: false, txId, uid: target, bucket, amount: delta, wallet: after };
    });
  }

  /** Panel admin: totales de los últimos 1, 7 o 30 días a partir de ai_ledger. */
  async function adminStats({ fromDays = 7 } = {}) {
    const days = [1, 7, 30].includes(Number(fromDays)) ? Number(fromDays) : 7;
    const since = now() - days * 24 * 60 * 60 * 1000;
    const [ledgerSnap, negativeSnap] = await Promise.all([
      db.collection("ai_ledger").where("createdAt", ">=", since).get(),
      db.collection("ai_wallets").where("purchasedCredits", "<", 0).get(),
    ]);
    const packs = {};
    for (const id of Object.keys(PACKS)) packs[id] = { sold: 0, credits: 0, grossPen: 0 };
    const out = {
      fromDays: days,
      since,
      packs,
      packsSold: 0,
      creditsSold: 0,
      grossRevenuePen: 0,
      creditsGifted: { welcome: 0, monthly: 0, total: 0 },
      creditsSpent: 0,
      creditsRefunded: 0,
      creditsFromAds: 0,
      photosGenerated: 0,
      generations: 0,
      voided: { count: 0, credits: 0, grossPen: 0 },
      adminAdjustments: { count: 0, net: 0 },
      vertexCostUsd: 0,
      usersWithNegativeBalance: 0,
      negativeBalanceUids: [],
    };
    for (const doc of ledgerSnap.docs) {
      const e = doc.data() || {};
      const amount = toInt(e.amount);
      switch (e.type) {
        case LEDGER_TYPES.PACK_PURCHASE: {
          const p = packs[e.productId] || (packs[e.productId || "otro"] = { sold: 0, credits: 0, grossPen: 0 });
          p.sold += 1;
          p.credits += amount;
          p.grossPen += PACK_PRICES_PEN[e.productId] || 0;
          out.packsSold += 1;
          out.creditsSold += amount;
          out.grossRevenuePen += PACK_PRICES_PEN[e.productId] || 0;
          break;
        }
        case LEDGER_TYPES.PACK_VOIDED:
          out.voided.count += 1;
          out.voided.credits += amount;
          out.voided.grossPen += PACK_PRICES_PEN[e.productId] || 0;
          break;
        case LEDGER_TYPES.WELCOME_GRANT:
          out.creditsGifted.welcome += amount;
          break;
        case LEDGER_TYPES.MONTHLY_PLAN_GRANT:
          out.creditsGifted.monthly += amount;
          break;
        case LEDGER_TYPES.STUDIO_SPEND:
          out.creditsSpent += amount;
          out.generations += 1;
          break;
        case LEDGER_TYPES.STUDIO_REFUND:
          out.creditsRefunded += amount;
          break;
        case LEDGER_TYPES.NEXI_SPEND:
          out.creditsSpent += amount;
          out.nexiTasks = (out.nexiTasks || 0) + 1;
          break;
        case LEDGER_TYPES.AD_REWARD:
          out.creditsFromAds += amount;
          break;
        case LEDGER_TYPES.ADMIN_ADJUST:
          out.adminAdjustments.count += 1;
          out.adminAdjustments.net += amount;
          break;
        default:
          break;
      }
    }
    out.creditsGifted.total = out.creditsGifted.welcome + out.creditsGifted.monthly;
    // 1 crédito = 1 foto lograda.
    out.photosGenerated = Math.max(0, out.creditsSpent - out.creditsRefunded);
    out.vertexCostUsd = Math.round(out.photosGenerated * VERTEX_COST_PER_PHOTO_USD * 10000) / 10000;
    const negatives = negativeSnap.docs
      .map((d) => ({ uid: d.id, ...walletView(d.data() || {}) }))
      .filter((w) => w.total < 0);
    out.usersWithNegativeBalance = negatives.length;
    out.negativeBalanceUids = negatives.slice(0, 50);
    return out;
  }

  return {
    adminGetCredits,
    adminAdjustCredits,
    adminStats,
    reserveCredits,
    refundCredits,
    spendForNexi,
    grantPlanCycle,
    redeemPack,
    syncPlanCredits,
    applyVoidedPurchase,
    applyVoidedSubscription,
    reconcileVoidedPurchases,
  };
}

/**
 * Verifica que quien llama sea SuperAdmin (documento admins/{uid}), igual que assertSuperAdmin
 * de index.js, pero con el db inyectado para poder probarlo.
 */
async function assertAdmin(db, auth) {
  if (!auth || !auth.uid) throw new AiCreditsError("UNAUTHENTICATED", "Debes iniciar sesión.");
  const snap = await db.collection("admins").doc(auth.uid).get();
  if (!snap.exists) throw new AiCreditsError("PERMISSION_DENIED", "Solo SuperAdmin puede ejecutar esta operación.");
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
    listVoidedPurchases: (pkg, { startTime, pageToken, type = 0 } = {}) =>
      call("GET", `${base}/${enc(pkg)}/purchases/voidedpurchases`, {
        type: type === 1 ? 1 : 0,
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
  PACK_BONUS_PERCENT,
  SUBSCRIPTION_TIERS,
  STUDIO_COST,
  STUDIO_DAILY_GENERATIONS,
  NEXI_COST,
  NEXI_DAILY_PAID_TASKS,
  NEXI_TASKS_PER_CREDIT,
  normalizeNexiPricing,
  LEDGER_TYPES,
  PACK_PRICES_PEN,
  VERTEX_COST_PER_PHOTO_USD,
  ADMIN_ADJUST_MAX,
  AiCreditsError,
  PlayApiError,
  SUB_NOT_LINKED_MESSAGE,
  mapPlayError,
  sha256,
  isTestPurchase,
  isTestSubscription,
  isUserBlockedFromPlan,
  walletView,
  computeSpend,
  resolveTrustedActiveTier,
  computePackCredits,
  planCycleGrant,
  parseSubscription,
  createAiCredits,
  createPlayClient,
  assertAdmin,
};
