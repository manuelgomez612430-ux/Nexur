// Ejecutar: node --test functions/test/hotelRoomTypesIndex.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const ht = require("../hotelRoomTypesIndex");
const mp = require("../marketplaceProducts");

const P1 = "https://cdn.example.com/1.jpg";
const P2 = "https://cdn.example.com/2.jpg";

const readyRoom = (extra = {}) => ({
  id: "r1",
  number: "101",
  type: "Matrimonial",
  roomTypeId: "t-mat",
  baseRate: 80,
  status: "FREE",
  photoUrl: P1,
  extraPhotoUrls: JSON.stringify([P2]),
  amenities: "Baño privado|TV",
  ...extra,
});

const TYPES = {
  "t-mat": { name: "Matrimonial", baseRate: 80, updatedAt: 1 },
  "t-sim": { name: "Simple", baseRate: 50, updatedAt: 1 },
};

test("una habitación cuenta solo con 2 fotos, características y precio", () => {
  assert.equal(ht.isRoomReady(readyRoom()), true);
  assert.equal(ht.isRoomReady(readyRoom({ extraPhotoUrls: "" })), false, "1 sola foto");
  assert.equal(ht.isRoomReady(readyRoom({ amenities: "", description: "" })), false, "sin descripción");
  assert.equal(ht.isRoomReady(readyRoom({ amenities: "", description: "Cama 2 plazas" })), true);
  assert.equal(ht.isRoomReady(readyRoom({ baseRate: 0 })), false);
  assert.equal(ht.isRoomReady(readyRoom({ isDeleted: true })), false);
  assert.equal(ht.isRoomReady(readyRoom({ is_hidden_by_admin: "true" })), false);
  assert.equal(ht.isRoomReady(readyRoom({ extraPhotoUrls: JSON.stringify([P1]) })), false, "fotos repetidas cuentan una vez");
});

test("se publica un ítem por tipo, no por habitación", () => {
  const rooms = [
    readyRoom({ id: "r1", number: "101" }),
    readyRoom({ id: "r2", number: "102", baseRate: 90 }),
    readyRoom({ id: "r3", number: "103", roomTypeId: "t-sim", type: "Simple", baseRate: 50, extraPhotoUrls: "" }),
  ];
  const out = ht.buildHotelRoomTypeProjections("u1", TYPES, rooms);
  const mat = out.get("t-mat");
  assert.ok(mat);
  assert.equal(mat.nombre, "Matrimonial");
  assert.equal(mat.number, "Matrimonial", "compatibilidad con apps viejas");
  assert.equal(mat.precio, 80, "precio desde = el menor");
  assert.equal(mat.priceFrom, true);
  assert.equal(mat.hasCustomRates, true);
  assert.equal(mat.available, true);
  assert.equal(mat.sourceCollection, "hotel_room_types");
  assert.equal(mat.isHotel, true);
  assert.equal(mat.photoUrl, P1);
  assert.deepEqual(JSON.parse(mat.extraPhotoUrls), [P2]);
  assert.equal(mat.descripcion, "Baño privado · TV");
  assert.equal("status" in mat, false, "no se publica el estado de cada habitación");
  assert.equal(out.get("t-sim"), null, "Simple no tiene habitaciones completas");
});

test("lleno: el tipo sigue publicado pero sin disponibilidad", () => {
  const out = ht.buildHotelRoomTypeProjections("u1", TYPES, [readyRoom({ status: "OCCUPIED" }), readyRoom({ id: "r2", status: "RESERVED" })]);
  assert.equal(out.get("t-mat").available, false);
});

test("el hospedaje está disponible si hay cualquier habitación libre, aunque le falten fotos", () => {
  const out = ht.buildHotelRoomTypeProjections("u1", TYPES, [
    readyRoom({ id: "r1", status: "OCCUPIED" }),
    readyRoom({ id: "r2", status: "FREE", extraPhotoUrls: "", amenities: "" }),
  ]);
  const mat = out.get("t-mat");
  assert.equal(mat.available, false, "el tipo publicado no tiene habitaciones completas libres");
  assert.equal(mat.hotelAvailable, true, "pero el hospedaje sí tiene habitaciones libres");
});

test("libre = estado FREE, igual que el panel y Nexi", () => {
  assert.equal(ht.isRoomFree({ status: "FREE" }), true);
  assert.equal(ht.isRoomFree({ status: "DIRTY" }), false);
  assert.equal(ht.isRoomFree({ status: "RESERVED" }), false);
});

test("habitaciones antiguas sin tipo se agrupan por nombre", () => {
  const rooms = [
    readyRoom({ id: "a", roomTypeId: undefined, type: "SIMPLE", baseRate: 50 }),
    readyRoom({ id: "b", roomTypeId: undefined, type: "simple", baseRate: 55 }),
  ];
  const out = ht.buildHotelRoomTypeProjections("u1", {}, rooms);
  assert.deepEqual([...out.keys()], ["legacy_simple"]);
  assert.equal(out.get("legacy_simple").nombre, "Simple");
  assert.equal(out.get("legacy_simple").precio, 50);
});

test("tipos borrados no se publican", () => {
  const out = ht.buildHotelRoomTypeProjections("u1", { "t-mat": { name: "Matrimonial", isDeleted: true } }, [readyRoom()]);
  assert.equal(out.size, 0);
});

test("las habitaciones sueltas ya no son elegibles en el índice de productos", () => {
  assert.equal(mp.isEligibleForMarketplace(readyRoom(), true), false);
  assert.equal(mp.buildMarketplaceProductProjection("u1", "hotel_rooms", "r1", readyRoom()), null);
});

test("solo se recalcula si cambia algo que afecta a la tarjeta", () => {
  assert.equal(ht.roomChangeAffectsTypes(readyRoom(), readyRoom({ lastCleaned: 5, isSynced: true })), false);
  assert.equal(ht.roomChangeAffectsTypes(readyRoom(), readyRoom({ status: "OCCUPIED" })), true);
  assert.equal(ht.roomChangeAffectsTypes(null, readyRoom()), true);
  assert.equal(ht.roomTypesChanged({ hotel_room_types: TYPES }, { hotel_room_types: TYPES, other: 1 }), false);
  assert.equal(ht.roomTypesChanged({ hotel_room_types: TYPES }, { hotel_room_types: {} }), true);
});

// --- syncHotelRoomTypes con un Firestore falso en memoria ---
function fakeDb(initial) {
  const docs = new Map(Object.entries(initial));
  const writes = [];
  const snap = (path) => ({
    id: path.split("/").pop(),
    ref: refFor(path),
    exists: docs.has(path),
    data: () => docs.get(path),
    get: (k) => (docs.get(path) || {})[k],
  });
  function refFor(path) {
    return {
      path,
      get: async () => snap(path),
      collection: (c) => colFor(`${path}/${c}`),
      doc: (id) => refFor(`${path}/${id}`),
    };
  }
  function colFor(path, filters = []) {
    return {
      doc: (id) => refFor(`${path}/${id}`),
      where: (field, _op, value) => colFor(path, [...filters, [field, value]]),
      get: async () => {
        const out = [...docs.keys()]
          .filter((p) => p.startsWith(`${path}/`) && p.split("/").length === path.split("/").length + 1)
          .filter((p) => filters.every(([f, v]) => (docs.get(p) || {})[f] === v))
          .map(snap);
        return { docs: out, empty: out.length === 0, size: out.length };
      },
    };
  }
  return {
    writes,
    docs,
    collection: (c) => colFor(c),
    batch: () => ({
      set: (ref, data) => writes.push({ path: ref.path, data }),
      commit: async () => {
        for (const w of writes.splice(0)) {
          docs.set(w.path, { ...(docs.get(w.path) || {}), ...w.data });
          writes.committed = (writes.committed || 0) + 1;
        }
      },
    }),
  };
}

test("syncHotelRoomTypes publica tipos y retira habitaciones sueltas", async () => {
  const db = fakeDb({
    "users/u1/settings/HOTEL": { hotel_room_types: TYPES },
    "users/u1/hotel_rooms/r1": readyRoom(),
    "marketplace_products/u1_hotel_rooms_r1": { ownerUid: "u1", isHotel: true, active: true, sourceCollection: "hotel_rooms" },
  });
  const res = await ht.syncHotelRoomTypes(db, "u1");
  assert.deepEqual(res, { upserted: 1, tombstoned: 1 });
  assert.equal(db.docs.get("marketplace_products/u1_hotel_room_types_t-mat").active, true);
  assert.equal(db.docs.get("marketplace_products/u1_hotel_rooms_r1").active, false);

  // Segunda pasada sin cambios: no escribe nada
  const again = await ht.syncHotelRoomTypes(db, "u1");
  assert.deepEqual(again, { upserted: 0, tombstoned: 0 });
});

test("syncHotelRoomTypes pone lápida al tipo que deja de cumplir", async () => {
  const db = fakeDb({
    "users/u1/settings/HOTEL": { hotel_room_types: TYPES },
    "users/u1/hotel_rooms/r1": readyRoom({ extraPhotoUrls: "" }),
    "marketplace_products/u1_hotel_room_types_t-mat": { ownerUid: "u1", isHotel: true, active: true },
  });
  const res = await ht.syncHotelRoomTypes(db, "u1");
  assert.deepEqual(res, { upserted: 0, tombstoned: 1 });
  assert.equal(db.docs.get("marketplace_products/u1_hotel_room_types_t-mat").active, false);
});
