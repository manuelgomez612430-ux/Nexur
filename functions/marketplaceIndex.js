/**
 * Índice Público de Tiendas del Mercado (`marketplace_stores/{ownerUid}_{businessType}`)
 *
 * Mantenido exclusivamente por Cloud Functions (Admin SDK).
 * - Solo almacena tiendas PUBLICADAS (`is_online == true`), con nombre válido y no suspendidas.
 * - Normaliza campos geográficos (`countryCode` ISO-2, `regionNormalized`, `cityNormalized`)
 *   para habilitar consultas rápidas por alcance Local, Nacional y Global sin escanear borradores privados.
 * - Cero PII personal (no guarda correo personal ni credenciales).
 */

const roleGovernance = require("./roleGovernance");
const identityGovernance = require("./identityGovernance");

const COUNTRY_NAME_TO_CODE = {
  peru: "PE",
  pe: "PE",
  mexico: "MX",
  mx: "MX",
  colombia: "CO",
  co: "CO",
  chile: "CL",
  cl: "CL",
  argentina: "AR",
  ar: "AR",
  ecuador: "EC",
  ec: "EC",
  bolivia: "BO",
  bo: "BO",
  espana: "ES",
  spain: "ES",
  es: "ES",
  "estados unidos": "US",
  "united states": "US",
  usa: "US",
  eeuu: "US",
  us: "US",
  brasil: "BR",
  brazil: "BR",
  br: "BR",
  paraguay: "PY",
  py: "PY",
  uruguay: "UY",
  uy: "UY",
  venezuela: "VE",
  ve: "VE",
  panama: "PA",
  pa: "PA",
  "costa rica": "CR",
  cr: "CR",
  guatemala: "GT",
  gt: "GT",
  honduras: "HN",
  hn: "HN",
  "el salvador": "SV",
  sv: "SV",
  nicaragua: "NI",
  ni: "NI",
  "republica dominicana": "DO",
  "dominican republic": "DO",
  do: "DO",
  "puerto rico": "PR",
  pr: "PR",
  canada: "CA",
  ca: "CA",
  china: "CN",
  cn: "CN",
  taiwan: "TW",
  tw: "TW",
  japon: "JP",
  japan: "JP",
  jp: "JP",
  "corea del sur": "KR",
  "south korea": "KR",
  korea: "KR",
  kr: "KR",
  "reino unido": "GB",
  "united kingdom": "GB",
  uk: "GB",
  gb: "GB",
  alemania: "DE",
  germany: "DE",
  de: "DE",
  francia: "FR",
  france: "FR",
  fr: "FR",
  italia: "IT",
  italy: "IT",
  it: "IT",
  portugal: "PT",
  pt: "PT",
  india: "IN",
  in: "IN",
  australia: "AU",
  au: "AU",
};

const COUNTRY_CODE_TO_NAME = {
  PE: "Perú",
  MX: "México",
  CO: "Colombia",
  CL: "Chile",
  AR: "Argentina",
  EC: "Ecuador",
  BO: "Bolivia",
  ES: "España",
  US: "Estados Unidos",
  BR: "Brasil",
  PY: "Paraguay",
  UY: "Uruguay",
  VE: "Venezuela",
  PA: "Panamá",
  CR: "Costa Rica",
  GT: "Guatemala",
  HN: "Honduras",
  SV: "El Salvador",
  NI: "Nicaragua",
  DO: "República Dominicana",
  PR: "Puerto Rico",
  CA: "Canadá",
  CN: "China",
  TW: "Taiwán",
  JP: "Japón",
  KR: "Corea del Sur",
  GB: "Reino Unido",
  DE: "Alemania",
  FR: "Francia",
  IT: "Italia",
  PT: "Portugal",
  IN: "India",
  AU: "Australia",
};

const CURRENCY_TO_COUNTRY = {
  PEN: "PE",
  MXN: "MX",
  COP: "CO",
  CLP: "CL",
  ARS: "AR",
  BOB: "BO",
  BRL: "BR",
  PYG: "PY",
  UYU: "UY",
  VES: "VE",
  CRC: "CR",
  GTQ: "GT",
  HNL: "HN",
  NIO: "NI",
  DOP: "DO",
  CAD: "CA",
};

function normalizeGeoToken(raw) {
  return String(raw || "")
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9\s]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function resolveCountryCode(rawCountry, rawCode = "", currencyCode = "") {
  const codeCandidate = String(rawCode || "").trim().toUpperCase();
  if (/^[A-Z]{2}$/.test(codeCandidate)) {
    return codeCandidate;
  }
  const normalized = normalizeGeoToken(rawCountry);
  if (normalized && COUNTRY_NAME_TO_CODE[normalized]) {
    return COUNTRY_NAME_TO_CODE[normalized];
  }
  if (normalized) {
    for (const [key, code] of Object.entries(COUNTRY_NAME_TO_CODE)) {
      if (key.length > 2 && normalized.includes(key)) {
        return code;
      }
    }
  }
  const cur = String(currencyCode || "").trim().toUpperCase();
  if (cur && CURRENCY_TO_COUNTRY[cur]) {
    return CURRENCY_TO_COUNTRY[cur];
  }
  return "";
}

function resolveCountryName(rawCountry, countryCode) {
  const clean = String(rawCountry || "").trim();
  const code = String(countryCode || "").trim().toUpperCase();
  if (clean && clean.length > 2) return clean;
  if (code && COUNTRY_CODE_TO_NAME[code]) {
    return COUNTRY_CODE_TO_NAME[code];
  }
  if (/^[A-Z]{2}$/.test(code)) {
    try {
      const display = new Intl.DisplayNames(["es"], { type: "region" }).of(code);
      if (display && display.toUpperCase() !== code) return display;
    } catch (_) {}
  }
  return clean || "";
}

function toFiniteNumber(val, fallback = 0) {
  const n = Number(val);
  return Number.isFinite(n) ? n : fallback;
}

function cleanCityLabel(raw) {
  return String(raw || "")
    .replace(/\b\d{4,}\b/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function extractCityFromAddress(address) {
  const clean = String(address || "").trim();
  if (!clean) return "";
  const parts = clean
    .split(",")
    .map((p) => cleanCityLabel(p))
    .filter((p) => p.length > 1);
  if (parts.length >= 2) {
    return parts[parts.length - 2];
  }
  return "";
}

function defaultCategoryForType(businessType) {
  switch (businessType) {
    case "HOTEL":
      return "Hospedaje y Hotel";
    case "LOANS":
      return "Servicios de Préstamos";
    default:
      return "Tienda";
  }
}

function buildMarketplaceStoreDoc(uid, businessType, settingsData, userData = {}) {
  const type = roleGovernance.normalizeBusinessType(settingsData?.business_type, businessType);
  if (!type || !roleGovernance.VALID_BUSINESS_TYPES.has(type)) return null;

  const isOnline =
    roleGovernance.parseBoolFlag(settingsData?.is_online) ||
    roleGovernance.parseBoolFlag(settingsData?.is_online_store) ||
    roleGovernance.parseBoolFlag(settingsData?.[`${type}_is_online`]);
  const isBanned =
    roleGovernance.parseBoolFlag(settingsData?.is_banned) ||
    roleGovernance.parseBoolFlag(settingsData?.isBanned) ||
    roleGovernance.parseBoolFlag(userData?.is_banned) ||
    roleGovernance.parseBoolFlag(userData?.isBanned);

  if (!isOnline || isBanned) return null;

  const name = String(
    settingsData?.business_name || settingsData?.[`${type}_name`] || ""
  ).trim();
  if (!roleGovernance.isMeaningfulBusinessName(name)) return null;

  const address = String(settingsData?.business_address || "").trim();
  const description = String(settingsData?.business_description || "").trim();
  const phone = String(settingsData?.business_phone || "").trim();
  const logoUrl = String(
    settingsData?.business_logo_url || settingsData?.[`${type}_logo_url`] || settingsData?.logoUrl || ""
  ).trim();
  const logoFrameId = String(
    settingsData?.business_logo_frame || settingsData?.logoFrameId || ""
  ).trim();
  const coverUrl = String(
    settingsData?.business_cover_url || settingsData?.coverUrl || ""
  ).trim();
  const category = String(
    settingsData?.business_category || defaultCategoryForType(type)
  ).trim();
  const ownerName = String(
    settingsData?.owner_name ||
      userData?.name ||
      userData?.user_full_name ||
      userData?.displayName ||
      ""
  ).trim();

  const currencyCode = String(
    settingsData?.currency_code || settingsData?.currencyCode || "PEN"
  )
    .trim()
    .toUpperCase();

  const rawCountry = String(settingsData?.business_country || "").trim();
  const countryCode = resolveCountryCode(
    rawCountry,
    settingsData?.business_country_code,
    currencyCode
  );
  const countryName = resolveCountryName(rawCountry, countryCode);

  const city =
    cleanCityLabel(settingsData?.business_city || "") || extractCityFromAddress(address);
  const region = String(settingsData?.business_region || settingsData?.business_state || "").trim();
  const postalCode = String(settingsData?.business_postal_code || "").trim();
  const latitude = toFiniteNumber(settingsData?.latitude, 0);
  const longitude = toFiniteNumber(settingsData?.longitude, 0);

  const rawScope = String(settingsData?.coverage_scope || "NATIONAL").trim().toUpperCase();
  const declaredScope = ["LOCAL", "NATIONAL", "GLOBAL"].includes(rawScope)
    ? rawScope
    : "NATIONAL";

  const productConfig =
    settingsData?.product_store_config && typeof settingsData.product_store_config === "object"
      ? settingsData.product_store_config
      : null;
  const loanConfig =
    settingsData?.loan_config && typeof settingsData.loan_config === "object"
      ? settingsData.loan_config
      : null;

  const offersDelivery = productConfig
    ? Boolean(productConfig.offers_delivery)
    : Boolean(settingsData?.offers_delivery);
  const offersPickup = productConfig
    ? productConfig.offers_pickup !== false
    : true;
  const offersNationalShipping = Boolean(
    productConfig?.offers_national_shipping || settingsData?.offers_national_shipping
  );
  // Envío internacional marcado en la logística de la tienda: cobertura mundial.
  const coverageScope =
    offersNationalShipping && productConfig?.offers_global_shipping === true ? "GLOBAL" : declaredScope;

  // La app guarda estos valores en snake_case (`average_rating`, `review_count`, `followers_count`).
  const averageRating = toFiniteNumber(settingsData?.average_rating ?? settingsData?.averageRating, 0);
  const reviewCount = Math.max(
    0,
    Math.round(toFiniteNumber(settingsData?.review_count ?? settingsData?.reviewCount, 0))
  );
  const followersCount = Math.max(
    0,
    Math.round(toFiniteNumber(settingsData?.followers_count ?? settingsData?.followersCount, 0))
  );
  const storePlanState = identityGovernance.resolveStorePlanAndVerification(
    settingsData,
    userData,
    Date.now()
  );
  const isVerified = storePlanState.isVerified;

  const creationDate = Math.round(
    toFiniteNumber(settingsData?.creation_date || settingsData?.creationDate, Date.now())
  );

  const storeKey = `${uid}_${type}`;
  const doc = {
    storeKey,
    ownerUid: uid,
    businessType: type,
    name,
    nameNormalized: normalizeGeoToken(name),
    category,
    description,
    address,
    phone,
    ownerName,
    logoUrl,
    logoFrameId,
    coverUrl,
    countryCode,
    countryName,
    region,
    regionNormalized: normalizeGeoToken(region),
    city,
    cityNormalized: normalizeGeoToken(city),
    postalCode,
    latitude,
    longitude,
    coverageScope,
    currencyCode,
    offersDelivery,
    offersPickup,
    offersNationalShipping,
    averageRating,
    reviewCount,
    followersCount,
    ownerPlanTier: storePlanState.ownerPlanTier,
    ownerPlanExpiresAt: storePlanState.ownerPlanExpiresAt,
    verificationStatus: storePlanState.verificationStatus,
    isVerified,
    // > 0 solo mientras la ✓ se mantiene por el periodo de gracia tras vencer el plan.
    verificationGraceUntil: storePlanState.verificationGraceUntil || 0,
    creationDate,
    updatedAt: Date.now(),
  };

  if (productConfig) {
    doc.product_store_config = productConfig;
  }
  if (loanConfig) {
    doc.loan_config = loanConfig;
  }
  return doc;
}

/**
 * Las estrellas calculadas en el servidor desde las reseñas (`ratingsUpdatedAt`, ver
 * marketplaceProducts.js) mandan sobre las copiadas de settings, que dependen de que alguien abra la tienda.
 */
function withServerRatings(storeDoc, existing) {
  if (!existing || !existing.ratingsUpdatedAt) return storeDoc;
  return {
    ...storeDoc,
    averageRating: toFiniteNumber(existing.averageRating, storeDoc.averageRating),
    reviewCount: Math.max(0, Math.round(toFiniteNumber(existing.reviewCount, storeDoc.reviewCount))),
    ratingsUpdatedAt: existing.ratingsUpdatedAt,
  };
}

async function syncMarketplaceStoreFromSettings(db, uid, businessType, afterData) {
  const type = roleGovernance.normalizeBusinessType(afterData?.business_type, businessType);
  if (!uid || !type || !roleGovernance.VALID_BUSINESS_TYPES.has(type)) return { action: "SKIP" };

  const storeKey = `${uid}_${type}`;
  const ref = db.collection("marketplace_stores").doc(storeKey);

  if (!afterData) {
    await ref.delete().catch(() => {});
    return { action: "DELETED", storeKey };
  }

  let userData = {};
  try {
    const userSnap = await db.collection("users").doc(uid).get();
    if (userSnap.exists) userData = userSnap.data() || {};
  } catch (_err) {}

  const storeDoc = buildMarketplaceStoreDoc(uid, type, afterData, userData);
  if (!storeDoc) {
    await ref.delete().catch(() => {});
    return { action: "DELETED", storeKey };
  }

  let existing = null;
  try {
    const existingSnap = await ref.get();
    if (existingSnap.exists) existing = existingSnap.data() || null;
  } catch (_err) {}
  await ref.set(withServerRatings(storeDoc, existing), { merge: false });
  return { action: "UPSERTED", storeKey, countryCode: storeDoc.countryCode, city: storeDoc.city };
}

async function backfillMarketplaceStores(db) {
  const [settingsSnap, usersSnap, existingStoresSnap] = await Promise.all([
    db.collectionGroup("settings").get(),
    db.collection("users").get(),
    db.collection("marketplace_stores").get(),
  ]);

  const usersById = new Map();
  usersSnap.docs.forEach((d) => usersById.set(d.id, d.data() || {}));

  const validKeys = new Set();
  const toUpsert = [];

  for (const doc of settingsSnap.docs) {
    const docId = String(doc.id || "").trim().toUpperCase();
    if (!roleGovernance.VALID_BUSINESS_TYPES.has(docId)) continue;
    const ownerUid = doc.ref.parent?.parent?.id;
    if (!ownerUid) continue;
    const userData = usersById.get(ownerUid) || {};
    const storeDoc = buildMarketplaceStoreDoc(ownerUid, docId, doc.data() || {}, userData);
    if (!storeDoc) continue;
    validKeys.add(storeDoc.storeKey);
    toUpsert.push(storeDoc);
  }

  const existingByKey = new Map();
  existingStoresSnap.docs.forEach((d) => existingByKey.set(d.id, d.data() || {}));

  const staleKeys = [];
  existingStoresSnap.docs.forEach((d) => {
    if (!validKeys.has(d.id)) {
      staleKeys.push(d.id);
    }
  });

  let batch = db.batch();
  let ops = 0;
  const flush = async () => {
    if (ops > 0) {
      await batch.commit();
      batch = db.batch();
      ops = 0;
    }
  };

  for (const store of toUpsert) {
    batch.set(
      db.collection("marketplace_stores").doc(store.storeKey),
      withServerRatings(store, existingByKey.get(store.storeKey)),
      { merge: false }
    );
    ops += 1;
    if (ops >= 400) await flush();
  }
  for (const key of staleKeys) {
    batch.delete(db.collection("marketplace_stores").doc(key));
    ops += 1;
    if (ops >= 400) await flush();
  }
  await flush();

  return {
    scannedSettings: settingsSnap.size,
    upserted: toUpsert.length,
    deletedStale: staleKeys.length,
    stores: toUpsert.map((s) => ({
      storeKey: s.storeKey,
      name: s.name,
      businessType: s.businessType,
      countryCode: s.countryCode,
      countryName: s.countryName,
      city: s.city,
      region: s.region,
    })),
  };
}

/**
 * Propaga cambios del plan o verificación de `users/{uid}` hacia todas las tiendas
 * publicadas de ese usuario en `marketplace_stores/{uid}_{RUBRO}`.
 */
async function syncOwnerMarketplaceStoresIdentity(db, uid, userData = {}) {
  if (!uid) return { updated: 0 };
  const snap = await db
    .collection("marketplace_stores")
    .where("ownerUid", "==", uid)
    .get()
    .catch(() => null);
  if (!snap || snap.empty) return { updated: 0 };

  const settingsSnap = await db
    .collection("users")
    .doc(uid)
    .collection("settings")
    .get()
    .catch(() => null);
  const settingsByType = new Map();
  if (settingsSnap && !settingsSnap.empty) {
    settingsSnap.docs.forEach((d) => {
      settingsByType.set(String(d.id || "").trim().toUpperCase(), d.data() || {});
    });
  }

  const now = Date.now();
  const batch = db.batch();
  let updated = 0;
  for (const storeDoc of snap.docs) {
    const data = storeDoc.data() || {};
    const bType = String(data.businessType || "").trim().toUpperCase();
    const settingsData = settingsByType.get(bType) || {};
    const storePlanState = identityGovernance.resolveStorePlanAndVerification(
      settingsData,
      userData,
      now
    );
    batch.set(
      storeDoc.ref,
      {
        ownerPlanTier: storePlanState.ownerPlanTier,
        ownerPlanExpiresAt: storePlanState.ownerPlanExpiresAt,
        verificationStatus: storePlanState.verificationStatus,
        isVerified: storePlanState.isVerified,
        verificationGraceUntil: storePlanState.verificationGraceUntil || 0,
        updatedAt: now,
      },
      { merge: true }
    );
    updated += 1;
  }
  if (updated > 0) {
    await batch.commit();
  }
  return { updated };
}

module.exports = {
  normalizeGeoToken,
  cleanCityLabel,
  resolveCountryCode,
  resolveCountryName,
  buildMarketplaceStoreDoc,
  withServerRatings,
  syncMarketplaceStoreFromSettings,
  syncOwnerMarketplaceStoresIdentity,
  backfillMarketplaceStores,
};
