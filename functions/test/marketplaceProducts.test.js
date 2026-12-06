// Ejecutar: node --test functions/test/marketplaceProducts.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const mp = require("../marketplaceProducts");

const PHOTO = "https://cdn.example.com/p.webp";
const goodProduct = (extra = {}) => ({
  nombre: "Zapatillas",
  categoria: "Calzado",
  precioVenta: 120,
  photoUrl: PHOTO,
  publishToMarketplace: true,
  stock: 5,
  ...extra,
});

test("elegibilidad igual que ProductMarketplacePolicy", () => {
  assert.equal(mp.isEligibleForMarketplace(goodProduct(), false), true);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ publishToMarketplace: false }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ precioVenta: 0 }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ nombre: "ab" }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ photoUrl: "" }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ isDeleted: true }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ is_hidden_by_admin: "true" }), false), false);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ is_banned: true }), false), false);
  // Publicado explícitamente: exige categoría real.
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ categoria: " " }), false), false);
  // Legacy (sin el campo): la categoría vacía vale como "General".
  const legacy = goodProduct({ categoria: "" });
  delete legacy.publishToMarketplace;
  assert.equal(mp.isEligibleForMarketplace(legacy, false), true);
  // Foto solo en la lista extra (JSON) o en photoUrls.
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ photoUrl: null, extraPhotoUrls: `["${PHOTO}"]` }), false), true);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ photoUrl: null, photoUrls: [PHOTO] }), false), true);
  assert.equal(mp.isEligibleForMarketplace(goodProduct({ photoUrl: null, extraPhotoUrls: "[roto" }), false), false);
  // Habitaciones: ya no se publican sueltas (se publica un ítem por tipo, ver hotelRoomTypesIndex.test.js).
  assert.equal(mp.isEligibleForMarketplace({ number: "101" }, true), false);
  assert.equal(mp.isEligibleForMarketplace({ number: "101", isDeleted: true }, true), false);
});

test("la proyección copia solo campos de tarjeta, con null para los ausentes", () => {
  const p = mp.buildMarketplaceProductProjection("u1", "inventory", "p1", goodProduct({ costo: 50 }));
  assert.equal(p.nombre, "Zapatillas");
  assert.equal(p.productId, "p1");
  assert.equal(p.ownerUid, "u1");
  assert.equal(p.sourceCollection, "inventory");
  assert.equal(p.isHotel, false);
  assert.equal(p.descripcion, null);
  assert.equal("costo" in p, false, "no se publica el costo");
  assert.equal("stock" in p, false, "el stock no va al índice");
  assert.equal(mp.buildMarketplaceProductProjection("u1", "sales", "p1", goodProduct()), null);
});

function fakeDb() {
  const writes = [];
  return {
    writes,
    collection: (name) => ({
      doc: (id) => ({
        set: async (data, opts) => writes.push({ path: `${name}/${id}`, data, opts }),
      }),
    }),
  };
}

test("una venta que solo cambia el stock no escribe en el índice", async () => {
  const db = fakeDb();
  const r = await mp.syncMarketplaceProduct(db, "u1", "inventory", "p1", goodProduct({ stock: 5 }), goodProduct({ stock: 4 }));
  assert.equal(r.action, "UNCHANGED");
  assert.equal(db.writes.length, 0);
});

test("alta, cambio de precio y baja (lápida)", async () => {
  const db = fakeDb();
  assert.equal((await mp.syncMarketplaceProduct(db, "u1", "inventory", "p1", null, goodProduct())).action, "UPSERTED");
  assert.equal(db.writes[0].path, "marketplace_products/u1_inventory_p1");
  assert.equal(db.writes[0].data.active, true);
  assert.equal(typeof db.writes[0].data.updatedAt, "number");

  assert.equal(
    (await mp.syncMarketplaceProduct(db, "u1", "inventory", "p1", goodProduct(), goodProduct({ precioVenta: 99 }))).action,
    "UPSERTED"
  );
  assert.equal(db.writes[1].data.precioVenta, 99);

  assert.equal((await mp.syncMarketplaceProduct(db, "u1", "inventory", "p1", goodProduct(), null)).action, "TOMBSTONED");
  assert.deepEqual(Object.keys(db.writes[2].data).sort(), ["active", "updatedAt"]);
  assert.equal(db.writes[2].data.active, false);

  // Producto interno que sigue interno: nada que hacer.
  const internal = goodProduct({ publishToMarketplace: false });
  assert.equal((await mp.syncMarketplaceProduct(db, "u1", "inventory", "p2", internal, internal)).action, "SKIP");
  assert.equal(db.writes.length, 3);
});

test("estrellas: una por usuario (la más reciente), sin ocultas, redondeadas", () => {
  const reviews = [
    { id: "a", data: () => ({ userId: "x", rating: 1, timestamp: 1 }) },
    { id: "b", data: () => ({ userId: "x", rating: 5, timestamp: 2 }) },
    { id: "c", data: () => ({ userId: "y", rating: 4, timestamp: 1 }) },
    { id: "d", data: () => ({ userId: "z", rating: 1, timestamp: 1, is_hidden_by_admin: true }) },
    { id: "e", data: () => ({ userId: "w", rating: 9, timestamp: 1 }) },
  ];
  assert.deepEqual(mp.computeRatingAggregate(reviews), { averageRating: 4.7, reviewCount: 3 });
  assert.deepEqual(mp.computeRatingAggregate([]), { averageRating: 0, reviewCount: 0 });
});

test("cada anuncio del índice guarda su moneda original", async () => {
  const writes = [];
  const settings = { PRODUCTS: { currency_code: "mxn" } };
  const db = {
    collection: (name) => ({
      doc: (id) => ({
        set: async (data) => writes.push({ path: `${name}/${id}`, data }),
        collection: () => ({
          doc: (type) => ({ get: async () => ({ exists: !!settings[type], data: () => settings[type] }) }),
        }),
      }),
    }),
  };
  await mp.syncMarketplaceProduct(db, "u1", "inventory", "p1", null, goodProduct());
  assert.equal(writes[0].data.currencyCode, "MXN");
  // Si el producto ya trae su moneda, se respeta.
  await mp.syncMarketplaceProduct(db, "u1", "inventory", "p2", null, goodProduct({ currencyCode: "USD" }));
  assert.equal(writes[1].data.currencyCode, "USD");
});
