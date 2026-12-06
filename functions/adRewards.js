/**
 * Créditos IA por ver anuncios con recompensa (AdMob).
 *
 * Cada anuncio visto suma 1 "punto"; al juntar `viewsPerCredit` puntos se acredita 1 crédito
 * (= 1 foto del Estudio IA) en `ai_wallets/{uid}.rewardCredits`. Cuántos anuncios valen un
 * crédito se calcula con el eCPM real (lo que paga AdMob por 1000 anuncios) más un margen, para
 * que cada foto regalada salga pagada por los anuncios:
 *
 *   viewsPerCredit = ceil(costoPorFoto × (1 + margen) / (eCPM / 1000))
 *
 * Todo se ajusta sin publicar la app en `app_config/ai_ad_rewards` (ver DEFAULT_CONFIG).
 *
 * Seguridad: la app NUNCA acredita. Solo lo hace el callback de verificación del lado del
 * servidor (SSV) que Google envía firmado con ECDSA; aquí se verifica la firma con las claves
 * públicas de AdMob. Idempotente por transaction_id, con tope diario por usuario.
 * https://developers.google.com/admob/android/ssv
 */
const crypto = require("crypto");
const { walletView, LEDGER_TYPES, VERTEX_COST_PER_PHOTO_USD } = require("./aiCredits");

const VERIFIER_KEYS_URL = "https://www.gstatic.com/admob/reward/verifier-keys.json";
const KEYS_CACHE_MS = 12 * 60 * 60 * 1000; // Google pide no guardar las claves más de 24 h.
const KEYS_MIN_REFETCH_MS = 60 * 1000;
const CONFIG_CACHE_MS = 5 * 60 * 1000;
const CUSTOM_DATA_TAG = "ai_credits";

/** Valores por defecto (se pueden cambiar en app_config/ai_ad_rewards). */
const DEFAULT_CONFIG = Object.freeze({
  enabled: true,
  /** Lo que paga AdMob por 1000 anuncios con recompensa vistos (USD). Ajustar con el dato real. */
  ecpmUsd: 3,
  /** Ganancia sobre el costo de la foto. */
  marginPercent: 20,
  /** Costo de generar 1 foto (USD). */
  costPerPhotoUsd: VERTEX_COST_PER_PHOTO_USD,
  /** Si es > 0, manda sobre el cálculo con eCPM. */
  viewsPerCredit: 0,
  /** Anuncios con recompensa por usuario y día (UTC). */
  dailyViewCap: 45,
  /** Unidades de anuncio aceptadas (solo el número tras la "/"). Vacío = cualquiera de la cuenta. */
  adUnitIds: [],
  /** Antigüedad máxima del callback (Google reintenta durante un tiempo). */
  maxCallbackAgeHours: 72,
});

function clampInt(v, min, max, fallback) {
  const n = Math.trunc(Number(v));
  if (!Number.isFinite(n)) return fallback;
  return Math.min(max, Math.max(min, n));
}

function clampNum(v, min, max, fallback) {
  const n = Number(v);
  if (!Number.isFinite(n)) return fallback;
  return Math.min(max, Math.max(min, n));
}

/** Normaliza la configuración leída de Firestore (nunca confía en valores fuera de rango). */
function normalizeConfig(raw) {
  const r = raw || {};
  const d = DEFAULT_CONFIG;
  const cfg = {
    enabled: r.enabled === undefined ? d.enabled : r.enabled === true,
    ecpmUsd: clampNum(r.ecpmUsd, 0.1, 100, d.ecpmUsd),
    marginPercent: clampNum(r.marginPercent, 0, 500, d.marginPercent),
    costPerPhotoUsd: clampNum(r.costPerPhotoUsd, 0.001, 1, d.costPerPhotoUsd),
    viewsPerCredit: clampInt(r.viewsPerCredit, 0, 100, 0),
    dailyViewCap: clampInt(r.dailyViewCap, 1, 300, d.dailyViewCap),
    adUnitIds: Array.isArray(r.adUnitIds) ? r.adUnitIds.map((x) => String(x).split("/").pop().trim()).filter(Boolean) : [],
    maxCallbackAgeHours: clampInt(r.maxCallbackAgeHours, 1, 24 * 14, d.maxCallbackAgeHours),
  };
  cfg.viewsPerCredit = cfg.viewsPerCredit > 0 ? Math.max(2, cfg.viewsPerCredit) : computeViewsPerCredit(cfg);
  return cfg;
}

/** Anuncios necesarios para que 1 foto quede pagada con el margen pedido (mínimo 2). */
function computeViewsPerCredit({ ecpmUsd, marginPercent, costPerPhotoUsd }) {
  const revenuePerView = ecpmUsd / 1000;
  const target = costPerPhotoUsd * (1 + marginPercent / 100);
  return Math.max(2, Math.ceil(target / revenuePerView - 1e-9));
}

/**
 * Separa el callback de AdMob: el mensaje firmado es la query tal cual llegó, hasta antes de
 * "&signature=". `signature` y `key_id` siempre son los dos últimos parámetros.
 */
function parseSsvQuery(rawQuery) {
  const query = String(rawQuery || "").replace(/^\?/, "");
  const idx = query.indexOf("&signature=");
  if (idx <= 0) return null;
  const message = query.slice(0, idx);
  const params = new URLSearchParams(query);
  const signature = params.get("signature") || "";
  const keyId = params.get("key_id") || "";
  if (!signature || !keyId) return null;
  return {
    message,
    signature,
    keyId,
    adNetwork: params.get("ad_network") || "",
    adUnit: params.get("ad_unit") || "",
    customData: params.get("custom_data") || "",
    rewardAmount: Number(params.get("reward_amount") || 0),
    rewardItem: params.get("reward_item") || "",
    timestamp: Number(params.get("timestamp") || 0),
    transactionId: params.get("transaction_id") || "",
    userId: params.get("user_id") || "",
  };
}

/** Verifica la firma ECDSA (DER, base64 web-safe) con la clave PEM de AdMob. */
function verifySignature(message, signatureB64Url, pem) {
  try {
    const sig = Buffer.from(String(signatureB64Url).replace(/-/g, "+").replace(/_/g, "/"), "base64");
    return crypto.verify("sha256", Buffer.from(message, "utf8"), { key: pem, dsaEncoding: "der" }, sig);
  } catch (_) {
    return false;
  }
}

function sha(value) {
  return crypto.createHash("sha256").update(String(value), "utf8").digest("hex");
}

/** Cliente de claves públicas de AdMob con caché en memoria. */
function createKeyStore({ fetchKeys, now = () => Date.now() }) {
  let keys = new Map();
  let fetchedAt = 0;
  async function refresh() {
    const json = await fetchKeys();
    const next = new Map();
    for (const k of json?.keys || []) {
      if (k && k.keyId !== undefined && k.pem) next.set(String(k.keyId), String(k.pem));
    }
    if (next.size > 0) keys = next;
    fetchedAt = now();
  }
  return {
    async get(keyId) {
      const id = String(keyId);
      const age = now() - fetchedAt;
      if (!fetchedAt || age > KEYS_CACHE_MS || (!keys.has(id) && age > KEYS_MIN_REFETCH_MS)) {
        await refresh();
      }
      return keys.get(id) || null;
    },
  };
}

async function fetchAdmobKeys() {
  const res = await fetch(VERIFIER_KEYS_URL);
  if (!res.ok) throw new Error(`AdMob keys HTTP ${res.status}`);
  return res.json();
}

function createAdRewards({ db, keyStore, now = () => Date.now() }) {
  let cachedConfig = null;
  let configAt = 0;

  async function getConfig() {
    if (cachedConfig && now() - configAt < CONFIG_CACHE_MS) return cachedConfig;
    const snap = await db.collection("app_config").doc("ai_ad_rewards").get();
    const raw = snap.exists ? snap.data() || {} : {};
    cachedConfig = normalizeConfig(raw);
    configAt = now();
    return cachedConfig;
  }

  /**
   * Suma 1 anuncio visto. Idempotente por transactionId. Devuelve qué pasó (nunca lanza por
   * duplicados o tope: AdMob solo necesita un 200).
   */
  async function grantAdView(uid, { transactionId, adUnit = "", timestampMs = 0 }) {
    const cfg = await getConfig();
    if (!cfg.enabled) return { status: "DISABLED" };
    const ts = now();
    const day = new Date(ts).toISOString().slice(0, 10);
    const viewRef = db.collection("ai_ad_views").doc(sha(transactionId).slice(0, 40));
    const walletRef = db.collection("ai_wallets").doc(uid);
    const usageRef = db.collection("ai_usage").doc(`${uid}_adReward_${day}`);
    const userRef = db.collection("users").doc(uid);

    return db.runTransaction(async (tx) => {
      const [vSnap, wSnap, uSnap, userSnap] = await Promise.all([
        tx.get(viewRef),
        tx.get(walletRef),
        tx.get(usageRef),
        tx.get(userRef),
      ]);
      if (vSnap.exists) return { status: "DUPLICATE" };
      if (!userSnap.exists) return { status: "UNKNOWN_USER" };
      const userData = userSnap.data() || {};
      const isBanned =
        userData.is_banned === true ||
        String(userData.is_banned || "").toLowerCase() === "true" ||
        userData.isBanned === true ||
        String(userData.isBanned || "").toLowerCase() === "true";
      const accountStatus = String(userData.accountStatus || "ACTIVE").trim().toUpperCase();
      if (isBanned || ["SUSPENDED", "DELETED", "MERGED"].includes(accountStatus)) {
        return { status: "USER_INACTIVE" };
      }
      const usedToday = uSnap.exists ? Math.max(0, Math.trunc(Number((uSnap.data() || {}).count) || 0)) : 0;
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      const viewDoc = { uid, adUnit: String(adUnit).slice(0, 120), adTimestamp: timestampMs || null, createdAt: ts };

      if (usedToday >= cfg.dailyViewCap) {
        tx.set(viewRef, { ...viewDoc, credited: false, reason: "DAILY_CAP" });
        return { status: "DAILY_CAP", usedToday, dailyViewCap: cfg.dailyViewCap };
      }

      const progressBefore = Math.max(0, Math.trunc(Number(wallet.adProgress) || 0));
      let progress = progressBefore + 1;
      let credits = 0;
      while (progress >= cfg.viewsPerCredit) {
        progress -= cfg.viewsPerCredit;
        credits += 1;
      }
      const before = walletView(wallet);
      const next = {
        planCredits: before.planCredits,
        rewardCredits: before.rewardCredits + credits,
        purchasedCredits: before.purchasedCredits,
      };
      const after = walletView(next);
      tx.set(
        walletRef,
        {
          uid,
          ...next,
          adProgress: progress,
          adViewsPerCredit: cfg.viewsPerCredit,
          adViewsDay: day,
          adViewsToday: usedToday + 1,
          adDailyCap: cfg.dailyViewCap,
          adViewsTotal: Math.max(0, Math.trunc(Number(wallet.adViewsTotal) || 0)) + 1,
          updatedAt: ts,
        },
        { merge: true }
      );
      tx.set(usageRef, { uid, feature: "adReward", day, count: usedToday + 1, updatedAt: ts }, { merge: true });
      tx.set(viewRef, { ...viewDoc, credited: credits > 0 });
      if (credits > 0) {
        tx.set(db.collection("ai_ledger").doc(`ad_${sha(transactionId).slice(0, 32)}`), {
          uid,
          type: LEDGER_TYPES.AD_REWARD,
          amount: credits,
          planDelta: 0,
          purchasedDelta: 0,
          rewardDelta: credits,
          balanceAfter: after.total,
          viewsPerCredit: cfg.viewsPerCredit,
          createdAt: ts,
        });
      }
      return {
        status: credits > 0 ? "CREDITED" : "PROGRESS",
        credits,
        progress,
        viewsPerCredit: cfg.viewsPerCredit,
        usedToday: usedToday + 1,
        wallet: after,
      };
    });
  }

  /**
   * Atiende el callback SSV de AdMob. Devuelve { httpStatus, body } para que el handler HTTP sea
   * una línea. Firma inválida → 403; todo lo demás válido → 200 (AdMob deja de reintentar).
   */
  async function handleCallback(rawQuery) {
    const parsed = parseSsvQuery(rawQuery);
    if (!parsed) return { httpStatus: 400, body: { ok: false, error: "BAD_REQUEST" } };
    let pem = null;
    try {
      pem = await keyStore.get(parsed.keyId);
    } catch (err) {
      // Sin claves no se puede verificar: 503 para que AdMob reintente más tarde.
      return { httpStatus: 503, body: { ok: false, error: "KEYS_UNAVAILABLE" } };
    }
    if (!pem || !verifySignature(parsed.message, parsed.signature, pem)) {
      return { httpStatus: 403, body: { ok: false, error: "BAD_SIGNATURE" } };
    }
    if (!parsed.userId || !parsed.transactionId) {
      // La prueba "Verificar URL" de la consola de AdMob no trae usuario.
      return { httpStatus: 200, body: { ok: true, status: "VERIFIED_NO_USER" } };
    }
    let cfg;
    try {
      cfg = await getConfig();
    } catch (_) {
      // Fail-closed: si falla leer app_config/ai_ad_rewards no se usa respaldo vacío.
      return { httpStatus: 503, body: { ok: false, error: "CONFIG_UNAVAILABLE" } };
    }
    if (!cfg.enabled) {
      return { httpStatus: 200, body: { ok: true, status: "DISABLED" } };
    }
    // Fail-closed: las claves públicas de AdMob son globales para todos los editores.
    // Sin adUnitIds configurados explícitamente, nunca acreditar.
    if (cfg.adUnitIds.length === 0) {
      return { httpStatus: 403, body: { ok: false, error: "AD_UNITS_NOT_CONFIGURED" } };
    }
    const unitNumber = parsed.adUnit.split("/").pop();
    if (!unitNumber || !cfg.adUnitIds.includes(unitNumber)) {
      return { httpStatus: 200, body: { ok: true, status: "OTHER_AD_UNIT" } };
    }
    if (parsed.customData !== CUSTOM_DATA_TAG) {
      return { httpStatus: 200, body: { ok: true, status: "OTHER_REWARD" } };
    }
    if (!/^[A-Za-z0-9]{10,128}$/.test(parsed.userId)) {
      return { httpStatus: 200, body: { ok: true, status: "INVALID_USER" } };
    }
    const maxAgeMs = cfg.maxCallbackAgeHours * 60 * 60 * 1000;
    const nowMs = now();
    if (!Number.isFinite(parsed.timestamp) || parsed.timestamp <= 0 || parsed.timestamp > nowMs + 5 * 60 * 1000) {
      return { httpStatus: 200, body: { ok: true, status: "INVALID_TIMESTAMP" } };
    }
    if (nowMs - parsed.timestamp > maxAgeMs) {
      return { httpStatus: 200, body: { ok: true, status: "TOO_OLD" } };
    }
    const result = await grantAdView(parsed.userId, {
      transactionId: parsed.transactionId,
      adUnit: parsed.adUnit,
      timestampMs: parsed.timestamp,
    });
    return { httpStatus: 200, body: { ok: true, status: result.status } };
  }

  return { getConfig, grantAdView, handleCallback };
}

module.exports = {
  DEFAULT_CONFIG,
  CUSTOM_DATA_TAG,
  VERIFIER_KEYS_URL,
  normalizeConfig,
  computeViewsPerCredit,
  parseSsvQuery,
  verifySignature,
  createKeyStore,
  fetchAdmobKeys,
  createAdRewards,
};
