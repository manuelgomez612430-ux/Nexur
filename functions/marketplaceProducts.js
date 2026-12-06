/**
 * Índice público de productos del Mercado (`marketplace_products/{ownerUid}_{coleccion}_{productId}`)
 * y agregados de reseñas (estrellas) de tiendas y productos.
 *
 * Por qué existe (costos): antes cada comprador, cada vez que abría el Mercado, leía
 * 3 × 150 documentos de inventario de TODAS las tiendas (incluidos productos internos),
 * hasta 4 000 documentos de respaldo y 500 reseñas para calcular estrellas.
 * Con este índice el teléfono guarda los productos en su caché y solo pide al servidor
 * los que cambiaron (`updatedAt > cursor`).
 *
 * Reglas del índice:
 * - Solo productos elegibles (misma regla que `ProductMarketplacePolicy.kt`).
 * - Copia los campos de la tarjeta con los MISMOS nombres que el documento original, para que la app
 *   construya el producto con el mismo código.
 * - Un producto que deja de ser elegible NO se borra: queda como lápida (`active: false`) para que los
 *   teléfonos que sincronizan por cambios se enteren. `purgeMarketplaceProductTombstones` borra las
 *   lápidas viejas.
 * - Las estrellas (`average_rating`, `review_count`) las escribe solo el agregador de reseñas.
 */

const INDEX_COLLECTION = "marketplace_products";
const PRODUCT_COLLECTIONS = new Set(["inventory", "products", "hotel_rooms"]);
const MAX_PRODUCT_IMAGES = 3;
const MIN_NAME_LENGTH = 3;
const MAX_DESCRIPTION_LENGTH = 600;
const TOMBSTONE_TTL_MS = 30 * 24 * 60 * 60 * 1000;

/** Campos de la tarjeta que se copian tal cual (los lee `buildMarketplaceProductFromDoc`). */
const CARD_FIELDS = [
  "nombre",
  "name",
  "title",
  "categoria",
  "type",
  "precioVenta",
  "precio",
  "price",
  "baseRate",
  "descripcion",
  "description",
  "photoUrl",
  "extraPhotoUrls",
  "photoUrls",
  "cardAspectRatio",
  "publishToMarketplace",
  "aiEnhanced",
  "storeLogo",
  "storeLogoUrl",
  "logoUrl",
  "storeName",
  "number",
  "currencyCode",
];

function isTruthyFlag(raw) {
  if (raw === true) return true;
  if (typeof raw === "string") return raw.trim().toLowerCase() === "true";
  return false;
}

function isHiddenOrBanned(data) {
  return isTruthyFlag(data.is_hidden_by_admin) || isTruthyFlag(data.is_banned);
}

function firstDefined(data, keys) {
  for (const key of keys) {
    if (data[key] !== undefined && data[key] !== null) return data[key];
  }
  return null;
}

function toNumberOrNull(raw) {
  if (typeof raw !== "number") return null;
  return Number.isFinite(raw) ? raw : null;
}

/** Igual que `ProductMarketplacePolicy.decodeImageList` (JSON o separado por | o salto de línea). */
function decodeImageList(raw) {
  const trimmed = typeof raw === "string" ? raw.trim() : "";
  if (!trimmed) return [];
  let items;
  if (trimmed.startsWith("[")) {
    try {
      const parsed = JSON.parse(trimmed);
      items = Array.isArray(parsed) ? parsed : [];
    } catch (_) {
      return [];
    }
  } else {
    items = trimmed.split(/\||\n/);
  }
  const clean = [];
  for (const item of items) {
    if (item === null || item === undefined) continue;
    const s = String(item).trim();
    if (s && !clean.includes(s)) clean.push(s);
  }
  return clean.slice(0, MAX_PRODUCT_IMAGES);
}

/** Igual que `ProductMarketplacePolicy.collectAllPhotoUrls`. */
function collectAllPhotoUrls(data) {
  const combined = [];
  const add = (u) => {
    const s = String(u || "").trim();
    if (s && !combined.includes(s)) combined.push(s);
  };
  if (typeof data.photoUrl === "string") add(data.photoUrl);
  decodeImageList(data.extraPhotoUrls).forEach(add);
  if (Array.isArray(data.photoUrls)) data.photoUrls.forEach((u) => u !== null && add(u));
  return combined.slice(0, MAX_PRODUCT_IMAGES);
}

function isValidRemoteImageUrl(raw) {
  const s = String(raw || "").trim().toLowerCase();
  return s.startsWith("https://") || s.startsWith("http://") || s.startsWith("data:image/");
}

/**
 * Misma regla que `ProductMarketplacePolicy.isDocumentEligibleForPublicMarketplace`
 * más los filtros de moderación que aplica el Mercado (`isDocHiddenByAdmin`).
 */
function isEligibleForMarketplace(data, isHotel) {
  if (!data) return false;
  if (data.isDeleted === true) return false;
  if (isHiddenOrBanned(data)) return false;
  // Las habitaciones ya no se publican sueltas: se publica un ítem por tipo (ver hotelRoomTypesIndex.js).
  if (isHotel) return false;

  const publishField = typeof data.publishToMarketplace === "boolean" ? data.publishToMarketplace : null;
  if (publishField === false) return false;

  const name = firstDefined(data, ["nombre", "name", "title"]);
  const cleanName = typeof name === "string" ? name.trim() : "";
  const category = firstDefined(data, ["categoria", "type"]);
  const cleanCategory = typeof category === "string" ? category.trim() : "";
  const effectiveCategory = cleanCategory || (publishField === null ? "General" : "");
  const price =
    toNumberOrNull(data.precioVenta) ?? toNumberOrNull(data.precio) ?? toNumberOrNull(data.price) ?? 0;
  const hasPhoto = collectAllPhotoUrls(data).some(isValidRemoteImageUrl);

  return cleanName.length >= MIN_NAME_LENGTH && price > 0 && effectiveCategory.length > 0 && hasPhoto;
}

function indexDocId(ownerUid, collection, productId) {
  return `${ownerUid}_${collection}_${productId}`;
}

/**
 * Proyección de la tarjeta o `null` si el producto no debe estar en el Mercado.
 * Todas las claves de `CARD_FIELDS` van siempre (null si faltan) para que un `set` con merge
 * borre los valores que el dueño quitó.
 */
function buildMarketplaceProductProjection(ownerUid, collection, productId, data) {
  if (!ownerUid || !productId || !PRODUCT_COLLECTIONS.has(collection)) return null;
  const isHotel = collection === "hotel_rooms";
  if (!isEligibleForMarketplace(data, isHotel)) return null;

  const projection = {};
  for (const field of CARD_FIELDS) {
    const value = data[field];
    projection[field] = value === undefined ? null : value;
  }
  for (const field of ["descripcion", "description"]) {
    if (typeof projection[field] === "string" && projection[field].length > MAX_DESCRIPTION_LENGTH) {
      projection[field] = projection[field].slice(0, MAX_DESCRIPTION_LENGTH);
    }
  }
  projection.productId = String(productId);
  projection.ownerUid = String(ownerUid);
  projection.sourceCollection = collection;
  projection.isHotel = isHotel;
  return projection;
}

function stableStringify(value) {
  if (value === null || typeof value !== "object") return JSON.stringify(value);
  if (Array.isArray(value)) return `[${value.map(stableStringify).join(",")}]`;
  if (typeof value.toMillis === "function") return JSON.stringify(value.toMillis());
  const keys = Object.keys(value).sort();
  return `{${keys.map((k) => `${JSON.stringify(k)}:${stableStringify(value[k])}`).join(",")}}`;
}

function sameProjection(a, b) {
  return stableStringify(a) === stableStringify(b);
}

/**
 * Sincroniza un producto con el índice. No escribe nada si los campos de la tarjeta no cambiaron
 * (por ejemplo, una venta que solo baja el stock), así no se generan lecturas en los compradores.
 */
async function syncMarketplaceProduct(db, ownerUid, collection, productId, beforeData, afterData) {
  if (!PRODUCT_COLLECTIONS.has(collection)) return { action: "SKIP" };
  const before = beforeData ? buildMarketplaceProductProjection(ownerUid, collection, productId, beforeData) : null;
  const after = afterData ? buildMarketplaceProductProjection(ownerUid, collection, productId, afterData) : null;

  if (!before && !after) return { action: "SKIP" };
  if (before && after && sameProjection(before, after)) return { action: "UNCHANGED" };

  const ref = db.collection(INDEX_COLLECTION).doc(indexDocId(ownerUid, collection, productId));
  const now = Date.now();
  if (!after) {
    await ref.set({ active: false, updatedAt: now }, { merge: true });
    return { action: "TOMBSTONED" };
  }
  if (!after.currencyCode) {
    // Moneda original del anuncio: si el producto no la trae, la del negocio al publicarlo.
    after.currencyCode = await resolveBusinessCurrency(db, ownerUid, collection);
  }
  await ref.set({ ...after, active: true, updatedAt: now }, { merge: true });
  return { action: "UPSERTED" };
}

/** Moneda del negocio dueño (`settings/PRODUCTS` o `settings/HOTEL`); null si no se sabe. */
async function resolveBusinessCurrency(db, ownerUid, collection) {
  const type = collection === "hotel_rooms" ? "HOTEL" : "PRODUCTS";
  try {
    const snap = await db.collection("users").doc(ownerUid).collection("settings").doc(type).get();
    const data = (snap && snap.exists && snap.data()) || {};
    const code = String(data.currency_code || data.currencyCode || "").trim().toUpperCase();
    return /^[A-Z]{3}$/.test(code) ? code : null;
  } catch (_) {
    return null;
  }
}

/**
 * Promedio de reseñas igual que la app: una reseña por usuario (la más reciente), sin las ocultas por
 * moderación, calificación entre 1 y 5, redondeado a un decimal.
 */
function computeRatingAggregate(reviewDocs) {
  const latestByUser = new Map();
  for (const doc of reviewDocs) {
    const data = (typeof doc.data === "function" ? doc.data() : doc) || {};
    if (isHiddenOrBanned(data)) continue;
    const rawRating = Number(data.rating);
    if (!Number.isFinite(rawRating)) continue;
    const rating = Math.min(5, Math.max(1, Math.trunc(rawRating)));
    const userKey = (typeof data.userId === "string" && data.userId.trim()) || doc.id || "";
    const ts = Number(data.timestamp) || 0;
    const prev = latestByUser.get(userKey);
    if (!prev || ts >= prev.ts) latestByUser.set(userKey, { ts, rating });
  }
  const ratings = Array.from(latestByUser.values()).map((r) => r.rating);
  if (ratings.length === 0) return { averageRating: 0, reviewCount: 0 };
  const avg = ratings.reduce((a, b) => a + b, 0) / ratings.length;
  return { averageRating: Math.round(avg * 10) / 10, reviewCount: ratings.length };
}

/** Recalcula las estrellas de la tienda `ownerUid` en todas sus entradas de `marketplace_stores`. */
async function refreshStoreRating(db, ownerUid) {
  const [reviewsSnap, storesSnap] = await Promise.all([
    db.collection("users").doc(ownerUid).collection("reviews").get(),
    db.collection("marketplace_stores").where("ownerUid", "==", ownerUid).get(),
  ]);
  const aggregate = computeRatingAggregate(reviewsSnap.docs);
  if (storesSnap.empty) return { ...aggregate, updated: 0 };
  const batch = db.batch();
  const now = Date.now();
  storesSnap.docs.forEach((d) => {
    batch.set(
      d.ref,
      { averageRating: aggregate.averageRating, reviewCount: aggregate.reviewCount, ratingsUpdatedAt: now },
      { merge: true }
    );
  });
  await batch.commit();
  return { ...aggregate, updated: storesSnap.size };
}

/** Recalcula las estrellas de un producto en su entrada del índice (si existe). */
async function refreshProductRating(db, ownerUid, collection, productId) {
  if (!PRODUCT_COLLECTIONS.has(collection)) return { updated: 0 };
  const reviewsSnap = await db
    .collection("users")
    .doc(ownerUid)
    .collection(collection)
    .doc(productId)
    .collection("reviews")
    .get();
  const aggregate = computeRatingAggregate(reviewsSnap.docs);
  const ref = db.collection(INDEX_COLLECTION).doc(indexDocId(ownerUid, collection, productId));
  try {
    await ref.update({
      average_rating: aggregate.averageRating,
      review_count: aggregate.reviewCount,
      updatedAt: Date.now(),
    });
    return { ...aggregate, updated: 1 };
  } catch (err) {
    // NOT_FOUND: el producto no está publicado en el Mercado; no se crea una entrada huérfana.
    if (err && (err.code === 5 || err.code === "not-found")) return { ...aggregate, updated: 0 };
    throw err;
  }
}

async function commitInBatches(db, ops) {
  let batch = db.batch();
  let count = 0;
  for (const op of ops) {
    op(batch);
    count += 1;
    if (count >= 400) {
      await batch.commit();
      batch = db.batch();
      count = 0;
    }
  }
  if (count > 0) await batch.commit();
}

/**
 * Llena el índice desde cero (una sola vez tras desplegar) y calcula las estrellas de tiendas
 * y productos. Lee todo el inventario: NO llamarlo desde la app.
 */
async function backfillMarketplaceProducts(db, { dryRun = false } = {}) {
  const [inventorySnap, productsSnap, roomsSnap, reviewsSnap, existingSnap, storesSnap] = await Promise.all([
    db.collectionGroup("inventory").get(),
    db.collectionGroup("products").get(),
    db.collectionGroup("hotel_rooms").get(),
    db.collectionGroup("reviews").get(),
    db.collection(INDEX_COLLECTION).get(),
    db.collection("marketplace_stores").get(),
  ]);

  // Reseñas agrupadas por destino: tienda (users/{uid}/reviews) o producto (users/{uid}/{coll}/{pid}/reviews).
  const storeReviews = new Map();
  const productReviews = new Map();
  for (const doc of reviewsSnap.docs) {
    const parts = doc.ref.path.split("/");
    if (parts.length === 4 && parts[0] === "users" && parts[2] === "reviews") {
      if (!storeReviews.has(parts[1])) storeReviews.set(parts[1], []);
      storeReviews.get(parts[1]).push(doc);
    } else if (parts.length === 6 && parts[0] === "users" && parts[4] === "reviews") {
      const key = indexDocId(parts[1], parts[2], parts[3]);
      if (!productReviews.has(key)) productReviews.set(key, []);
      productReviews.get(key).push(doc);
    }
  }

  const now = Date.now();
  const validIds = new Set();
  const ops = [];
  const scanned = { inventory: 0, products: 0, hotel_rooms: 0 };
  for (const [collection, snap] of [
    ["inventory", inventorySnap],
    ["products", productsSnap],
    ["hotel_rooms", roomsSnap],
  ]) {
    for (const doc of snap.docs) {
      const parts = doc.ref.path.split("/");
      if (parts.length !== 4 || parts[0] !== "users") continue;
      scanned[collection] += 1;
      const ownerUid = parts[1];
      const projection = buildMarketplaceProductProjection(ownerUid, collection, doc.id, doc.data() || {});
      if (!projection) continue;
      const id = indexDocId(ownerUid, collection, doc.id);
      const rating = computeRatingAggregate(productReviews.get(id) || []);
      validIds.add(id);
      const payload = {
        ...projection,
        average_rating: rating.averageRating,
        review_count: rating.reviewCount,
        active: true,
        updatedAt: now,
      };
      ops.push((b) => b.set(db.collection(INDEX_COLLECTION).doc(id), payload, { merge: true }));
    }
  }

  // Hospedajes: un ítem por tipo de habitación (las habitaciones sueltas quedan como lápida abajo).
  const hotelTypes = require("./hotelRoomTypesIndex");
  const roomsByOwner = new Map();
  for (const doc of roomsSnap.docs) {
    const parts = doc.ref.path.split("/");
    if (parts.length !== 4 || parts[0] !== "users") continue;
    if (!roomsByOwner.has(parts[1])) roomsByOwner.set(parts[1], []);
    roomsByOwner.get(parts[1]).push({ id: doc.id, ...(doc.data() || {}) });
  }
  let hotelTypesIndexed = 0;
  for (const [ownerUid, rooms] of roomsByOwner) {
    const settingsSnap = await db.collection("users").doc(ownerUid).collection("settings").doc("HOTEL").get();
    const typesMap = (settingsSnap.exists && settingsSnap.get(hotelTypes.TYPES_COLLECTION)) || {};
    const projections = hotelTypes.buildHotelRoomTypeProjections(ownerUid, typesMap, rooms);
    for (const [typeId, projection] of projections) {
      if (!projection) continue;
      const id = indexDocId(ownerUid, hotelTypes.TYPES_COLLECTION, typeId);
      validIds.add(id);
      hotelTypesIndexed += 1;
      ops.push((b) => b.set(db.collection(INDEX_COLLECTION).doc(id), { ...projection, active: true, updatedAt: now }, { merge: true }));
    }
  }

  let tombstoned = 0;
  for (const doc of existingSnap.docs) {
    if (validIds.has(doc.id) || doc.get("active") === false) continue;
    tombstoned += 1;
    ops.push((b) => b.set(doc.ref, { active: false, updatedAt: now }, { merge: true }));
  }

  let storesRated = 0;
  for (const doc of storesSnap.docs) {
    const ownerUid = doc.get("ownerUid");
    if (!ownerUid) continue;
    const rating = computeRatingAggregate(storeReviews.get(ownerUid) || []);
    storesRated += 1;
    ops.push((b) =>
      b.set(
        doc.ref,
        { averageRating: rating.averageRating, reviewCount: rating.reviewCount, ratingsUpdatedAt: now },
        { merge: true }
      )
    );
  }

  if (!dryRun) await commitInBatches(db, ops);
  return {
    dryRun,
    scanned,
    indexed: validIds.size,
    hotelTypesIndexed,
    tombstoned,
    storesRated,
    reviewsScanned: reviewsSnap.size,
  };
}

/** Borra lápidas de más de 30 días (los teléfonos hacen una carga completa al menos cada 24 h). */
async function purgeTombstones(db, now = Date.now()) {
  const cutoff = now - TOMBSTONE_TTL_MS;
  let deleted = 0;
  for (let round = 0; round < 10; round += 1) {
    const snap = await db
      .collection(INDEX_COLLECTION)
      .where("active", "==", false)
      .where("updatedAt", "<", cutoff)
      .limit(400)
      .get();
    if (snap.empty) break;
    const batch = db.batch();
    snap.docs.forEach((d) => batch.delete(d.ref));
    await batch.commit();
    deleted += snap.size;
    if (snap.size < 400) break;
  }
  return { deleted };
}

module.exports = {
  INDEX_COLLECTION,
  PRODUCT_COLLECTIONS,
  CARD_FIELDS,
  decodeImageList,
  collectAllPhotoUrls,
  isEligibleForMarketplace,
  indexDocId,
  buildMarketplaceProductProjection,
  sameProjection,
  syncMarketplaceProduct,
  computeRatingAggregate,
  refreshStoreRating,
  refreshProductRating,
  backfillMarketplaceProducts,
  purgeTombstones,
};
