/**
 * Hospedajes en el Mercado: se publica un ítem por TIPO de habitación (plan), nunca habitaciones sueltas.
 *
 * - Los tipos viven en `users/{uid}/settings/HOTEL` → campo `hotel_room_types` (mapa id → {name, baseRate,
 *   updatedAt, isDeleted}); las habitaciones en `users/{uid}/hotel_rooms` con `roomTypeId`.
 * - Habitaciones antiguas sin `roomTypeId` se agrupan por nombre de tipo en tipos "legacy_<nombre>" para que
 *   el hospedaje siga visible hasta que el dueño actualice la app (que crea los tipos reales).
 * - Un tipo sale si al menos una de sus habitaciones cumple: no borrada, no oculta/suspendida, precio > 0,
 *   mínimo 2 fotos con URL y características o descripción (misma regla que
 *   `HotelRoomMarketplaceReadiness.kt`).
 * - La tarjeta muestra el precio "desde" (el menor de sus habitaciones listas) y `available` (si alguna de
 *   ellas está libre). Nunca la cantidad exacta de habitaciones libres.
 * - Entradas en `marketplace_products/{uid}_hotel_room_types_{typeId}` con `sourceCollection: "hotel_room_types"`.
 *   `number` lleva el nombre del tipo para que versiones viejas de la app muestren "Habitación <Tipo>".
 */

const mp = require("./marketplaceProducts");

const TYPES_COLLECTION = "hotel_room_types";
const MIN_PHOTOS = 2;
const MAX_PHOTOS = 3;

function isTruthy(raw) {
  return raw === true || (typeof raw === "string" && raw.trim().toLowerCase() === "true");
}

/** Igual que `HotelRoomMarketplaceReadiness.normalizeTypeName`. */
function normalizeTypeName(raw) {
  const clean = String(raw || "").trim();
  if (!clean) return "Simple";
  switch (clean.toUpperCase()) {
    case "SIMPLE":
      return "Simple";
    case "DOUBLE":
    case "DOBLE":
      return "Doble";
    case "MATRIMONIAL":
      return "Matrimonial";
    case "SUITE":
      return "Suite";
    default:
      return clean.charAt(0).toUpperCase() + clean.slice(1);
  }
}

function legacyTypeId(name) {
  const slug = normalizeTypeName(name)
    .normalize("NFD")
    .replace(/[̀-ͯ]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, "-")
    .replace(/^-+|-+$/g, "");
  return `legacy_${slug || "simple"}`;
}

function decodeAmenities(raw) {
  return String(raw || "")
    .split("|")
    .map((s) => s.trim())
    .filter(Boolean);
}

/** URLs de fotos de la habitación (principal + `extraPhotoUrls`), solo http(s), sin repetir, máx. 3. */
function roomPhotoUrls(room) {
  const urls = [];
  const add = (u) => {
    const s = String(u || "").trim();
    if (/^https?:\/\//i.test(s) && !urls.includes(s)) urls.push(s);
  };
  add(room.photoUrl);
  mp.decodeImageList(room.extraPhotoUrls).forEach(add);
  return urls.slice(0, MAX_PHOTOS);
}

function roomRate(room) {
  return typeof room.baseRate === "number" && Number.isFinite(room.baseRate) ? room.baseRate : 0;
}

function hasDescription(room) {
  return (
    decodeAmenities(room.amenities).length > 0 ||
    String(room.description || "").trim().length > 0 ||
    String(room.specificDescription || "").trim().length > 0
  );
}

/** Misma regla que la app para que una habitación cuente en el Mercado. */
function isRoomReady(room) {
  if (!room || room.isDeleted === true) return false;
  if (isTruthy(room.is_hidden_by_admin) || isTruthy(room.is_banned)) return false;
  return roomRate(room) > 0 && roomPhotoUrls(room).length >= MIN_PHOTOS && hasDescription(room);
}

/** Misma regla que la app (`HotelRoomMarketplaceReadiness.isRoomFree`): libre = estado FREE. */
function isRoomFree(room) {
  return String((room && room.status) || "").toUpperCase() === "FREE";
}

/**
 * Tipos activos del dueño: los guardados en `settings/HOTEL` más tipos "legacy" para habitaciones sin tipo.
 * Devuelve Map typeId → { name, baseRate }.
 */
function collectTypes(typesMap, rooms) {
  const types = new Map();
  for (const [id, raw] of Object.entries(typesMap || {})) {
    if (!raw || typeof raw !== "object" || raw.isDeleted === true) continue;
    const name = String(raw.name || "").trim();
    if (!name) continue;
    types.set(id, { name, baseRate: Number(raw.baseRate) || 0 });
  }
  for (const room of rooms) {
    if (room.roomTypeId && types.has(room.roomTypeId)) continue;
    if (room.roomTypeId) continue; // tipo borrado o desconocido: no se publica
    const id = legacyTypeId(room.type);
    if (!types.has(id)) types.set(id, { name: normalizeTypeName(room.type), baseRate: 0 });
  }
  return types;
}

function typeIdOfRoom(room) {
  return room.roomTypeId || legacyTypeId(room.type);
}

/**
 * Proyecciones del índice para todos los tipos del dueño: Map typeId → proyección o null (no publicable).
 * `rooms` = datos de `hotel_rooms` (cada uno con su `id`).
 */
function buildHotelRoomTypeProjections(ownerUid, typesMap, rooms) {
  const activeRooms = (rooms || []).filter((r) => r && r.isDeleted !== true);
  const types = collectTypes(typesMap, activeRooms);
  // "Disponible"/"Lleno" del hospedaje: cualquier habitación libre, tenga o no fotos (igual que el panel)
  const hotelAvailable = activeRooms.some(isRoomFree);
  const result = new Map();
  for (const [typeId, type] of types) {
    const ready = activeRooms.filter((r) => typeIdOfRoom(r) === typeId && isRoomReady(r));
    if (ready.length === 0) {
      result.set(typeId, null);
      continue;
    }
    // Foto de portada: preferir una habitación libre
    const cover = ready.find(isRoomFree) || ready[0];
    const photos = roomPhotoUrls(cover);
    const priceFrom = Math.min(...ready.map(roomRate));
    const points = [];
    ready.forEach((r) => decodeAmenities(r.amenities).forEach((a) => !points.includes(a) && points.push(a)));
    const description = (points.length > 0 ? points.join(" · ") : String(cover.description || "").trim()).slice(0, 600);

    const projection = {};
    for (const field of mp.CARD_FIELDS) projection[field] = null;
    Object.assign(projection, {
      nombre: type.name,
      name: type.name,
      categoria: type.name,
      type: type.name,
      precio: priceFrom,
      baseRate: priceFrom,
      descripcion: description,
      description,
      photoUrl: photos[0] || null,
      extraPhotoUrls: photos.length > 1 ? JSON.stringify(photos.slice(1)) : null,
      photoUrls: photos,
      cardAspectRatio: "1:1",
      publishToMarketplace: true,
      // Compatibilidad: versiones viejas de la app muestran "Habitación <number>".
      number: type.name,
      productId: String(typeId),
      ownerUid: String(ownerUid),
      sourceCollection: TYPES_COLLECTION,
      isHotel: true,
      roomTypeId: String(typeId),
      priceFrom: true,
      hasCustomRates: ready.some((r) => roomRate(r) !== priceFrom),
      available: ready.some(isRoomFree),
      hotelAvailable,
    });
    result.set(typeId, projection);
  }
  return result;
}

/**
 * Recalcula y escribe las entradas de tipos de un hospedaje, y retira (lápida) las entradas antiguas
 * por habitación suelta. Solo escribe lo que cambió.
 */
async function syncHotelRoomTypes(db, ownerUid) {
  if (!ownerUid) return { upserted: 0, tombstoned: 0 };
  const userRef = db.collection("users").doc(ownerUid);
  const [settingsSnap, roomsSnap, existingSnap] = await Promise.all([
    userRef.collection("settings").doc("HOTEL").get(),
    userRef.collection("hotel_rooms").get(),
    db.collection(mp.INDEX_COLLECTION).where("ownerUid", "==", ownerUid).where("isHotel", "==", true).get(),
  ]);
  const typesMap = (settingsSnap.exists && settingsSnap.get(TYPES_COLLECTION)) || {};
  const rooms = roomsSnap.docs.map((d) => ({ id: d.id, ...(d.data() || {}) }));
  const projections = buildHotelRoomTypeProjections(ownerUid, typesMap, rooms);

  const existing = new Map(existingSnap.docs.map((d) => [d.id, d]));
  const now = Date.now();
  const ops = [];
  let upserted = 0;
  let tombstoned = 0;

  for (const [typeId, projection] of projections) {
    const id = mp.indexDocId(ownerUid, TYPES_COLLECTION, typeId);
    const prev = existing.get(id);
    existing.delete(id);
    if (projection) {
      const prevData = prev ? prev.data() || {} : null;
      const prevProjection = prevData
        ? Object.fromEntries(Object.keys(projection).map((k) => [k, prevData[k] === undefined ? null : prevData[k]]))
        : null;
      if (prevData && prevData.active === true && mp.sameProjection(prevProjection, projection)) continue;
      upserted += 1;
      ops.push((b) => b.set(db.collection(mp.INDEX_COLLECTION).doc(id), { ...projection, active: true, updatedAt: now }, { merge: true }));
    } else if (prev && prev.get("active") !== false) {
      tombstoned += 1;
      ops.push((b) => b.set(prev.ref, { active: false, updatedAt: now }, { merge: true }));
    }
  }
  // Lo que quede activo es de habitaciones sueltas (modelo anterior) o de tipos que ya no existen.
  for (const doc of existing.values()) {
    if (doc.get("active") === false) continue;
    tombstoned += 1;
    ops.push((b) => b.set(doc.ref, { active: false, updatedAt: now }, { merge: true }));
  }

  if (ops.length > 0) {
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
  return { upserted, tombstoned };
}

/** ¿Cambió algo de `hotel_room_types` entre dos versiones de `settings/HOTEL`? */
function roomTypesChanged(beforeData, afterData) {
  return (
    mp.sameProjection({ t: (beforeData || {})[TYPES_COLLECTION] || null }, { t: (afterData || {})[TYPES_COLLECTION] || null }) ===
    false
  );
}

/** ¿El cambio de una habitación puede alterar su tipo publicado? (evita recalcular por cambios irrelevantes) */
function roomChangeAffectsTypes(beforeData, afterData) {
  const keys = [
    "roomTypeId",
    "type",
    "baseRate",
    "status",
    "isDeleted",
    "photoUrl",
    "extraPhotoUrls",
    "amenities",
    "description",
    "specificDescription",
    "is_hidden_by_admin",
    "is_banned",
  ];
  const pick = (d) => Object.fromEntries(keys.map((k) => [k, d && d[k] !== undefined ? d[k] : null]));
  return !mp.sameProjection(pick(beforeData), pick(afterData));
}

module.exports = {
  TYPES_COLLECTION,
  MIN_PHOTOS,
  normalizeTypeName,
  legacyTypeId,
  roomPhotoUrls,
  isRoomReady,
  isRoomFree,
  buildHotelRoomTypeProjections,
  syncHotelRoomTypes,
  roomTypesChanged,
  roomChangeAffectsTypes,
};
