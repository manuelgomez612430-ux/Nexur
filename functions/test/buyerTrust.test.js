// Ejecutar: node --test functions/test/buyerTrust.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const bt = require("../buyerTrust");

const DELETE = Symbol("delete");
const DAY = 24 * 60 * 60 * 1000;

/** Firestore mínimo en memoria: docs anidados, merge, consultas where/limit y transacciones. */
function fakeDb() {
  const store = new Map();
  const apply = (path, data, merge) => {
    const prev = store.get(path);
    const next = merge && prev ? { ...prev } : {};
    for (const [k, v] of Object.entries(data)) {
      if (v === DELETE) delete next[k];
      else next[k] = v;
    }
    store.set(path, next);
  };
  const snapOf = (path) => {
    const d = store.get(path);
    return { exists: d !== undefined, id: path.split("/").pop(), data: () => (d === undefined ? undefined : structuredClone(d)) };
  };
  const ref = (path) => ({
    kind: "doc",
    path,
    id: path.split("/").pop(),
    get: async () => snapOf(path),
    set: async (d, o) => apply(path, d, o && o.merge),
    delete: async () => store.delete(path),
    collection: (c) => coll(`${path}/${c}`),
  });
  const ops = {
    "==": (a, b) => a === b,
    "<=": (a, b) => typeof a === "number" && a <= b,
  };
  const coll = (cpath) => {
    const depth = cpath.split("/").length + 1;
    const q = (filters = [], max = Infinity) => ({
      kind: "query",
      where: (f, op, v) => q([...filters, [f, op, v]], max),
      limit: (n) => q(filters, n),
      get: async () => {
        const docs = [...store.keys()]
          .filter((p) => p.startsWith(`${cpath}/`) && p.split("/").length === depth)
          .sort()
          .filter((p) => filters.every(([f, op, v]) => ops[op](store.get(p)[f], v)))
          .slice(0, max)
          .map((p) => ({ id: p.split("/").pop(), ref: ref(p), data: () => structuredClone(store.get(p)) }));
        return { docs, size: docs.length, empty: docs.length === 0 };
      },
    });
    return { doc: (id) => ref(`${cpath}/${id}`), ...q() };
  };
  return {
    store,
    collection: (c) => coll(c),
    async runTransaction(fn) {
      const pending = [];
      const tx = {
        get: async (r) => (r.kind === "query" ? r.get() : snapOf(r.path)),
        set: (r, d, o) => pending.push(() => apply(r.path, d, o && o.merge)),
        delete: (r) => pending.push(() => store.delete(r.path)),
      };
      const out = await fn(tx);
      pending.forEach((w) => w());
      return out;
    },
    read: (p) => store.get(p),
    put: (p, d) => store.set(p, d),
  };
}

function fakeAuth(phones = {}) {
  const users = new Map(Object.entries(phones).map(([uid, phoneNumber]) => [uid, { uid, phoneNumber }]));
  return {
    users,
    async getUser(uid) {
      if (!users.has(uid)) throw Object.assign(new Error("not found"), { code: "auth/user-not-found" });
      return users.get(uid);
    },
    async updateUser(uid, patch) {
      users.set(uid, { ...users.get(uid), ...patch });
    },
  };
}

function setup({ phones = {}, now = 1_800_000_000_000, fetchDni = null } = {}) {
  const db = fakeDb();
  const auth = fakeAuth(phones);
  let clock = now;
  const svc = bt.createBuyerTrust({
    db,
    auth,
    now: () => clock,
    fetchDni,
    serverTimestamp: () => "SERVER_TS",
    deleteField: () => DELETE,
  });
  return { db, auth, svc, tick: (ms) => (clock += ms), clock: () => clock };
}

async function rejects(promise, code, re) {
  await assert.rejects(promise, (err) => {
    assert.equal(err.code, code, err.message);
    if (re) assert.match(err.message, re);
    return true;
  });
}

/** Comprador listo: nombre, celular verificado y dirección. Tienda existente. */
async function readyBuyer(ctx, uid = "buyer1", phone = "+51987654321") {
  ctx.auth.users.set(uid, { uid, phoneNumber: phone });
  ctx.db.put(`users/${uid}`, { username: "ana_pe", name: "Ana" });
  ctx.db.put("users/store1", { businessName: "Bodega Sol" });
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS());
  await ctx.svc.saveProfile(uid, {
    firstName: "Ana",
    lastName: "Pérez",
    address: { street: "Av. Lima 123", district: "Miraflores", city: "Lima", countryCode: "PE", reference: "Frente al parque", lat: -12.1, lng: -77.03 },
  });
  await ctx.svc.confirmPhone(uid);
}

const STORE_SETTINGS = (cfg = {}, extra = {}) => ({
  business_city: "Lima",
  business_country_code: "PE",
  coverage_scope: "NATIONAL",
  product_store_config: { offers_delivery: true, offers_pickup: true, offers_national_shipping: false, delivery_fee: 5, ...cfg },
  ...extra,
});

const ORDER = (over = {}) => ({
  storeId: "store1",
  storeName: "Bodega Sol",
  items: [
    { productId: "p1", productName: "Arroz", price: 4.5, quantity: 2, category: "Abarrotes", photoUrl: "https://x/p.jpg" },
    { productId: "p2", productName: "Aceite", price: 9.9, quantity: 1 },
  ],
  deliveryType: "DELIVERY",
  deliveryFee: 5,
  paymentMethod: "CASH",
  note: "Tocar el timbre",
  committed: true,
  ...over,
});

// ------------------------------------------------------------------------------------------

test("normalizePhone y maskPhone: solo E.164", () => {
  assert.equal(bt.normalizePhone("+51 987-654-321"), "+51987654321");
  assert.equal(bt.normalizePhone("987654321"), "");
  assert.equal(bt.maskPhone("+51987654321"), "+51 ••• ••• 321");
});

test("namesMatch: ignora tildes y mayúsculas, pide nombre y apellido", () => {
  const reniec = { nombres: "ANA MARÍA", apellidoPaterno: "PÉREZ", apellidoMaterno: "QUISPE" };
  assert.equal(bt.namesMatch({ firstName: "ana", lastName: "Perez Quispe" }, reniec), true);
  assert.equal(bt.namesMatch({ firstName: "Ana María", lastName: "Quispe" }, reniec), true);
  assert.equal(bt.namesMatch({ firstName: "Luis", lastName: "Pérez" }, reniec), false);
  assert.equal(bt.namesMatch({ firstName: "Ana", lastName: "Gómez" }, reniec), false);
});

test("validateProfileInput: limpia y rechaza datos malos", () => {
  const ok = bt.validateProfileInput({ firstName: "  Ana  ", lastName: "Pérez", address: { street: "Jr. Cusco 45", district: "Lima", city: "Lima", countryCode: "pe", lat: "x" } });
  assert.equal(ok.firstName, "Ana");
  assert.deepEqual(ok.address, { street: "Jr. Cusco 45", district: "Lima", city: "Lima", countryCode: "PE", reference: "", lat: 0, lng: 0 });
  assert.throws(() => bt.validateProfileInput({ address: { street: "Jr. Cusco 45", district: "Lima", countryCode: "PE" } }), /ciudad/);
  assert.throws(() => bt.validateProfileInput({ address: { street: "Jr. Cusco 45", district: "Lima", city: "Lima" } }), /país/);
  assert.throws(() => bt.validateProfileInput({ firstName: "Cliente", lastName: "Pérez" }), /reales/);
  assert.throws(() => bt.validateProfileInput({ firstName: "Xd", lastName: "Pérez" }), /reales/);
  assert.throws(() => bt.validateProfileInput({ firstName: "Aaaa", lastName: "Pérez" }), /reales/);
  assert.throws(() => bt.validateProfileInput({ firstName: "Ana", lastName: "Pérez 2" }), /letras/);
  assert.throws(() => bt.validateProfileInput({ firstName: "A", lastName: "Pérez" }), /nombre/);
  assert.throws(() => bt.validateProfileInput({ firstName: "Ana", lastName: "P3r3z" }), /letras/);
  assert.throws(() => bt.validateProfileInput({ address: { street: "Av", district: "Lima" } }), /calle/);
  assert.deepEqual(bt.validateProfileInput({ address: null }), { address: null });
});

test("pendingLimit y deliveryRestriction", () => {
  const now = 100 * DAY;
  assert.equal(bt.pendingLimit({}, now), 2);
  assert.equal(bt.pendingLimit({ delivered: 3 }, now), 5);
  assert.equal(bt.pendingLimit({ delivered: 9, noShowDates: [now - 5 * DAY] }, now), 2);
  assert.equal(bt.pendingLimit({ delivered: 9, noShowDates: [now - 40 * DAY] }, now), 5);

  assert.equal(bt.deliveryRestriction({ noShowDates: [now - DAY] }, now).pickupOnly, false);
  const r = bt.deliveryRestriction({ noShowDates: [now - 10 * DAY, now - 2 * DAY] }, now);
  assert.equal(r.pickupOnly, true);
  assert.equal(r.until, now + 5 * DAY);
  assert.equal(bt.deliveryRestriction({ noShowDates: [now - 10 * DAY, now - 8 * DAY] }, now).pickupOnly, false);
});

test("sanitizeItems: total calculado en el servidor", () => {
  const { items, subtotal } = bt.sanitizeItems([{ productId: "a", price: "1.10", quantity: 3, photoUrl: "javascript:x" }]);
  assert.equal(subtotal, 3.3);
  assert.equal(items[0].photoUrl, undefined);
  assert.throws(() => bt.sanitizeItems([]), /vacío/);
  assert.throws(() => bt.sanitizeItems([{ productId: "a", price: -1, quantity: 1 }]), /inválido/);
  assert.throws(() => bt.sanitizeItems([{ productId: "a", price: 1, quantity: 0 }]), /inválido/);
});

test("statsDelta: cada pedido cuenta una sola vez", () => {
  assert.equal(bt.statsDelta("", "ACCEPTED", 1), null);
  assert.deepEqual(bt.statsDelta("", "DELIVERED", 1), { delivered: 1, noShow: 0, noShowAt: null });
  assert.equal(bt.statsDelta("DELIVERED", "DELIVERED", 1), null);
  assert.deepEqual(bt.statsDelta("DELIVERED", "NO_SHOW", 7), { delivered: -1, noShow: 1, noShowAt: 7 });
});

test("parseApisPeruDni: con y sin envoltorio data", () => {
  const flat = { dni: "12345678", nombres: "ANA", apellidoPaterno: "PEREZ", apellidoMaterno: "QUISPE" };
  assert.deepEqual(bt.parseApisPeruDni(flat), { nombres: "ANA", apellidoPaterno: "PEREZ", apellidoMaterno: "QUISPE" });
  assert.equal(bt.parseApisPeruDni({ success: true, data: flat }).nombres, "ANA");
  assert.equal(bt.parseApisPeruDni({ success: false, message: "x" }), null);
  assert.equal(bt.parseApisPeruDni(null), null);
});

// ------------------------------------------------------------------------------------------

test("confirmPhone: exige celular en Auth y marca phoneVerified", async () => {
  const ctx = setup({ phones: { u1: undefined } });
  await rejects(ctx.svc.confirmPhone("u1"), "failed-precondition", /SMS/);
  ctx.auth.users.set("u1", { uid: "u1", phoneNumber: "+51911111111" });
  const view = await ctx.svc.confirmPhone("u1");
  assert.equal(view.phoneVerified, true);
  assert.equal(view.phoneMasked, "+51 ••• ••• 111");
  const doc = ctx.db.read("users/u1/private/buyer");
  assert.equal(doc.phoneE164, "+51911111111");
  assert.equal(ctx.db.read(`buyer_phone_index/${bt.sha256("+51911111111")}`).uid, "u1");
});

test("confirmPhone: el mismo número no verifica dos cuentas", async () => {
  const ctx = setup({ phones: { u1: "+51922222222", u2: "+51922222222" } });
  await ctx.svc.confirmPhone("u1");
  await rejects(ctx.svc.confirmPhone("u2"), "already-exists", /otra cuenta/);
  // Si la primera cuenta ya no existe, el número se libera.
  ctx.auth.users.delete("u1");
  const view = await ctx.svc.confirmPhone("u2");
  assert.equal(view.phoneVerified, true);
});

test("confirmPhone: cambiar de número libera el índice anterior", async () => {
  const ctx = setup({ phones: { u1: "+51933333333" } });
  await ctx.svc.confirmPhone("u1");
  ctx.auth.users.set("u1", { uid: "u1", phoneNumber: "+51944444444" });
  await ctx.svc.confirmPhone("u1");
  assert.equal(ctx.db.read(`buyer_phone_index/${bt.sha256("+51933333333")}`), undefined);
  assert.equal(ctx.db.read(`buyer_phone_index/${bt.sha256("+51944444444")}`).uid, "u1");
});

test("verifyDni: compara con RENIEC, guarda DNI solo en private/contact y limita intentos", async () => {
  const calls = [];
  const ctx = setup({
    fetchDni: async (dni) => {
      calls.push(dni);
      return dni === "12345678" ? { nombres: "ANA", apellidoPaterno: "PEREZ", apellidoMaterno: "ROJAS" } : null;
    },
  });
  await rejects(ctx.svc.verifyDni("u1", "12345678"), "failed-precondition", /nombre/);
  await ctx.svc.saveProfile("u1", { firstName: "Ana", lastName: "Pérez" });
  await rejects(ctx.svc.verifyDni("u1", "1234"), "invalid-argument");

  const miss = await ctx.svc.verifyDni("u1", "87654321");
  assert.equal(miss.verified, false);
  assert.equal(miss.reason, "NOT_FOUND");

  const ok = await ctx.svc.verifyDni("u1", "12345678");
  assert.equal(ok.verified, true);
  assert.equal(ok.profile.identityVerified, true);
  assert.equal(ctx.db.read("users/u1/private/contact").dni, "12345678");
  const buyer = ctx.db.read("users/u1/private/buyer");
  assert.equal(buyer.dniLast4, "5678");
  assert.equal(JSON.stringify(buyer).includes("12345678"), false);

  // Otra cuenta no puede usar el mismo DNI.
  await ctx.svc.saveProfile("u2", { firstName: "Ana", lastName: "Pérez" });
  await rejects(ctx.svc.verifyDni("u2", "12345678"), "already-exists");

  // Máximo 3 intentos por día (ya van 2).
  assert.equal((await ctx.svc.verifyDni("u1", "12345678")).verified, true);
  await rejects(ctx.svc.verifyDni("u1", "12345678"), "resource-exhausted");
  ctx.tick(DAY);
  assert.equal((await ctx.svc.verifyDni("u1", "12345678")).verified, true);
});

test("verifyDni: nombre distinto no verifica; cambiar el nombre quita la insignia", async () => {
  const ctx = setup({ fetchDni: async () => ({ nombres: "LUIS", apellidoPaterno: "GOMEZ", apellidoMaterno: "" }) });
  await ctx.svc.saveProfile("u1", { firstName: "Ana", lastName: "Pérez" });
  const r = await ctx.svc.verifyDni("u1", "11112222");
  assert.equal(r.verified, false);
  assert.equal(r.reason, "NAME_MISMATCH");
  assert.equal(ctx.db.read("users/u1/private/contact"), undefined);

  await ctx.svc.saveProfile("u1", { firstName: "Luis", lastName: "Gómez" });
  assert.equal((await ctx.svc.verifyDni("u1", "11112222")).verified, true);
  const after = await ctx.svc.saveProfile("u1", { firstName: "Pedro", lastName: "Gómez" });
  assert.equal(after.identityVerified, false);
});

test("placeOrder: crea el pedido con los datos del perfil, no con los de la app", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  const r = await ctx.svc.placeOrder("buyer1", ORDER({ orderId: "order-0001", buyerName: "Falso", buyerPhone: "000", totalAmount: 0.01 }));
  assert.equal(r.duplicate, false);
  const o = ctx.db.read("orders/order-0001");
  assert.equal(o.buyerId, "buyer1");
  assert.equal(o.buyerName, "Ana Pérez");
  assert.equal(o.buyerNickname, "@ana_pe");
  assert.equal(o.buyerPhone, "+51987654321");
  assert.equal(o.totalAmount, 18.9);
  assert.equal(o.deliveryFee, 5);
  assert.equal(o.status, "PENDING");
  assert.equal(o.deliveryAddress, "Av. Lima 123");
  assert.equal(o.deliveryDistrict, "Miraflores");
  assert.equal(o.deliveryReference, "Frente al parque");
  assert.equal(o.paymentMethod, "CASH");
  assert.equal(o.buyerNote, "Tocar el timbre");
  assert.equal(o.placedVia, "server");
  assert.equal(o.buyerVerified, true);
  assert.deepEqual(o.buyerStats, { delivered: 0, noShow: 0, phoneVerified: true, identityVerified: false, emailVerified: false });
  assert.equal(o.timestamp, "SERVER_TS");

  // Reintento con el mismo id: no duplica.
  const again = await ctx.svc.placeOrder("buyer1", ORDER({ orderId: "order-0001" }));
  assert.equal(again.duplicate, true);
});

test("placeOrder: retiro en tienda no usa dirección ni cobra envío", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  await ctx.svc.saveProfile("buyer1", { address: null });
  await rejects(ctx.svc.placeOrder("buyer1", ORDER()), "failed-precondition", /dirección/);
  const r = await ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "PICKUP", deliveryFee: 99 }));
  const o = ctx.db.read(`orders/${r.orderId}`);
  assert.equal(o.deliveryAddress, "Retiro en Local");
  assert.equal(o.deliveryFee, 0);
  assert.equal(o.deliveryLat, 0);
});

test("placeOrder: exige celular verificado, compromiso y datos válidos", async () => {
  const ctx = setup();
  ctx.db.put("users/store1", {});
  await ctx.svc.saveProfile("b1", { firstName: "Ana", lastName: "Pérez" });
  await rejects(ctx.svc.placeOrder("b1", ORDER()), "failed-precondition", /perfil/);
  await readyBuyer(ctx);
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ committed: false })), "failed-precondition", /comprometo/);
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ paymentMethod: "BITCOIN" })), "invalid-argument");
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "DRONE" })), "invalid-argument");
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ storeId: "buyer1" })), "failed-precondition", /propio/);
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ storeId: "nope" })), "failed-precondition", /negocio/);
});

test("placeOrder: el negocio puede bloquear al comprador", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  ctx.db.put("users/store1/blocked_users/buyer1", { at: 1 });
  await rejects(ctx.svc.placeOrder("buyer1", ORDER()), "permission-denied", /no recibe/);
});

test("placeOrder: cuenta nueva máx. 2 pendientes; con 3 entregas sin fallas hasta 5", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  await ctx.svc.placeOrder("buyer1", ORDER());
  await ctx.svc.placeOrder("buyer1", ORDER());
  await rejects(ctx.svc.placeOrder("buyer1", ORDER()), "resource-exhausted", /esperando/);

  const buyer = ctx.db.read("users/buyer1/private/buyer");
  ctx.db.put("users/buyer1/private/buyer", { ...buyer, delivered: 3 });
  await ctx.svc.placeOrder("buyer1", ORDER());
  await ctx.svc.placeOrder("buyer1", ORDER());
  await ctx.svc.placeOrder("buyer1", ORDER());
  await rejects(ctx.svc.placeOrder("buyer1", ORDER()), "resource-exhausted");
});

test("placeOrder: con 2 'no se presentó' en 30 días solo retiro por 7 días", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  const buyer = ctx.db.read("users/buyer1/private/buyer");
  ctx.db.put("users/buyer1/private/buyer", { ...buyer, noShow: 2, noShowDates: [ctx.clock() - 3 * DAY, ctx.clock() - DAY] });
  await assert.rejects(ctx.svc.placeOrder("buyer1", ORDER()), (e) => e.details.reason === "PICKUP_ONLY");
  await ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "PICKUP" }));
  ctx.tick(7 * DAY);
  await ctx.svc.placeOrder("buyer1", ORDER());
});

test("handleOrderWrite: pedido de versión vieja queda como 'sin verificar'", async () => {
  const ctx = setup();
  ctx.db.put("users/old/private/buyer", { delivered: 4, noShow: 1 });
  const after = { buyerId: "old", storeId: "store1", status: "PENDING" };
  ctx.db.put("orders/o1", after);
  const r = await ctx.svc.handleOrderWrite({ orderId: "o1", before: null, after });
  assert.equal(r.flaggedLegacy, true);
  const o = ctx.db.read("orders/o1");
  assert.equal(o.buyerUnverified, true);
  assert.deepEqual(o.buyerStats, { delivered: 4, noShow: 1, phoneVerified: false, identityVerified: false });

  const srv = await ctx.svc.handleOrderWrite({ orderId: "o2", before: null, after: { ...after, placedVia: "server" } });
  assert.equal(srv.flaggedLegacy, false);
});

test("handleOrderWrite: reputación cuenta entregas y 'no se presentó' una vez", async () => {
  const ctx = setup();
  const base = { buyerId: "b1", storeId: "s1", placedVia: "server" };
  ctx.db.put("orders/o1", { ...base, status: "DELIVERED" });
  await ctx.svc.handleOrderWrite({ orderId: "o1", before: { ...base, status: "EN_ROUTE" }, after: { ...base, status: "DELIVERED" } });
  // El mismo evento repetido (reintento del trigger) no suma dos veces.
  await ctx.svc.handleOrderWrite({ orderId: "o1", before: { ...base, status: "EN_ROUTE" }, after: { ...base, status: "DELIVERED" } });
  assert.equal(ctx.db.read("users/b1/private/buyer").delivered, 1);

  ctx.db.put("orders/o2", { ...base, status: "NO_SHOW" });
  await ctx.svc.handleOrderWrite({ orderId: "o2", before: { ...base, status: "READY_FOR_PICKUP" }, after: { ...base, status: "NO_SHOW" } });
  const b = ctx.db.read("users/b1/private/buyer");
  assert.equal(b.noShow, 1);
  assert.equal(b.noShowDates.length, 1);

  const o2 = ctx.db.read("orders/o2");
  assert.equal(typeof o2.piiPurgeAt, "number");
  assert.equal(o2.piiPurgeAt - o2.closedAt, bt.PII_RETENTION_MS);
});

test("purgeExpiredOrderPii: a los 30 días borra celular y dirección exacta, deja el distrito", async () => {
  const ctx = setup();
  const order = {
    buyerId: "b1",
    status: "DELIVERED",
    placedVia: "server",
    buyerName: "Ana Pérez",
    buyerPhone: "+51987654321",
    deliveryType: "DELIVERY",
    deliveryAddress: "Av. Lima 123",
    deliveryDistrict: "Miraflores",
    deliveryReference: "Frente al parque",
    deliveryLat: -12.1,
    deliveryLng: -77.03,
  };
  ctx.db.put("orders/o1", order);
  await ctx.svc.handleOrderWrite({ orderId: "o1", before: { ...order, status: "EN_ROUTE" }, after: order });
  assert.equal((await ctx.svc.purgeExpiredOrderPii()).purged, 0);

  ctx.tick(bt.PII_RETENTION_MS + 1);
  assert.equal((await ctx.svc.purgeExpiredOrderPii()).purged, 1);
  const o = ctx.db.read("orders/o1");
  assert.equal(o.buyerPhone, "");
  assert.equal(o.deliveryAddress, "Miraflores");
  assert.equal(o.deliveryReference, "");
  assert.equal(o.deliveryLat, 0);
  assert.equal(o.piiPurged, true);
  assert.equal("piiPurgeAt" in o, false);

  // Ya purgado: el trigger no lo vuelve a programar.
  const r = await ctx.svc.handleOrderWrite({ orderId: "o1", before: order, after: o });
  assert.equal(r.purgeScheduled, false);
});

test("deleteProfile: borra datos personales pero conserva reputación y bloqueo del número", async () => {
  const ctx = setup({ fetchDni: async () => ({ nombres: "ANA", apellidoPaterno: "PEREZ", apellidoMaterno: "" }) });
  await readyBuyer(ctx);
  await ctx.svc.verifyDni("buyer1", "12345678");
  const buyer = ctx.db.read("users/buyer1/private/buyer");
  ctx.db.put("users/buyer1/private/buyer", { ...buyer, delivered: 2, noShow: 1, noShowDates: [1] });

  const view = await ctx.svc.deleteProfile("buyer1");
  assert.equal(view.ready, false);
  const after = ctx.db.read("users/buyer1/private/buyer");
  assert.equal(after.firstName, undefined);
  assert.equal(after.phoneE164, undefined);
  assert.equal(after.address, undefined);
  assert.equal(after.delivered, 2);
  assert.equal(after.noShow, 1);
  assert.equal(ctx.db.read("users/buyer1/private/contact").dni, undefined);
  assert.equal(ctx.auth.users.get("buyer1").phoneNumber, null);

  // Otra cuenta no puede quedarse con ese número para empezar de cero.
  ctx.auth.users.set("other", { uid: "other", phoneNumber: "+51987654321" });
  await rejects(ctx.svc.confirmPhone("other"), "already-exists");
  // La misma cuenta sí puede volver a verificarlo.
  ctx.auth.users.set("buyer1", { uid: "buyer1", phoneNumber: "+51987654321" });
  assert.equal((await ctx.svc.confirmPhone("buyer1")).phoneVerified, true);
});

// ------------------------------------------------------------------------------------------
// Fase 1: correo verificado, nombre real, tipos de entrega según la tienda y carrito multitienda

test("looksLikeRealName: rechaza apodos y rellenos", () => {
  for (const ok of ["Ana", "José Luis", "María del Carmen", "O'Neill", "Ñahui"]) assert.equal(bt.looksLikeRealName(ok), true, ok);
  for (const bad of ["xd", "Cliente", "asdf", "jjjj", "Xrtz", "user"]) assert.equal(bt.looksLikeRealName(bad), false, bad);
});

test("allowedDeliveryTypes: retiro, delivery local, envío nacional y global", () => {
  const lima = { street: "Av. Lima 1", district: "Centro", city: "Lima", countryCode: "PE" };
  const cusco = { ...lima, city: "Cusco" };
  const chile = { ...lima, city: "Santiago", countryCode: "CL" };
  const pickupOnly = bt.storeDeliveryProfile(STORE_SETTINGS({ offers_delivery: false }));
  assert.deepEqual(bt.allowedDeliveryTypes(pickupOnly, lima), { PICKUP: true, DELIVERY: false, SHIPPING: false });
  const local = bt.storeDeliveryProfile(STORE_SETTINGS());
  assert.equal(bt.allowedDeliveryTypes(local, lima).DELIVERY, true);
  assert.equal(bt.allowedDeliveryTypes(local, cusco).DELIVERY, false);
  const national = bt.storeDeliveryProfile(STORE_SETTINGS({ offers_national_shipping: true }));
  assert.equal(bt.allowedDeliveryTypes(national, cusco).SHIPPING, true);
  assert.equal(bt.allowedDeliveryTypes(national, chile).SHIPPING, false);
  const global = bt.storeDeliveryProfile(STORE_SETTINGS({ offers_national_shipping: true }, { coverage_scope: "GLOBAL" }));
  assert.equal(bt.allowedDeliveryTypes(global, chile).SHIPPING, true);
});

test("placeOrder: con correo verificado basta (el SMS es opcional)", async () => {
  const ctx = setup();
  ctx.auth.users.set("mail1", { uid: "mail1", email: "ana@x.com", emailVerified: true });
  ctx.db.put("users/store1", { businessName: "Bodega Sol" });
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS());
  await ctx.svc.saveProfile("mail1", { firstName: "Ana", lastName: "Pérez" });
  const view = await ctx.svc.getProfile("mail1");
  assert.equal(view.ready, true);
  assert.equal(view.emailVerified, true);
  assert.equal(view.emailMasked, "an•••@x.com");
  const r = await ctx.svc.placeOrder("mail1", ORDER({ deliveryType: "PICKUP" }));
  const o = ctx.db.read(`orders/${r.orderId}`);
  assert.equal(o.buyerPhone, "");
  assert.equal(o.buyerPhoneVerified, false);
  assert.equal(o.buyerStats.emailVerified, true);

  // Sin correo verificado ni celular: no puede pedir.
  ctx.auth.users.set("mail2", { uid: "mail2", email: "b@x.com", emailVerified: false });
  await ctx.svc.saveProfile("mail2", { firstName: "Bea", lastName: "Rojas" });
  await rejects(ctx.svc.placeOrder("mail2", ORDER({ deliveryType: "PICKUP" })), "failed-precondition", /verificado/);
});

test("placeOrder: respeta lo que ofrece la tienda", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS({ offers_delivery: false }));
  await assert.rejects(ctx.svc.placeOrder("buyer1", ORDER()), (e) => e.details.reason === "DELIVERY_NOT_AVAILABLE");
  await assert.rejects(ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "SHIPPING" })), /no hace envíos/);
  await ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "PICKUP" }));

  // Tienda de otra ciudad con envío nacional: delivery no, envío sí.
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS({ offers_national_shipping: true }, { business_city: "Arequipa" }));
  await assert.rejects(ctx.svc.placeOrder("buyer1", ORDER()), /solo para su ciudad/);
  const r = await ctx.svc.placeOrder("buyer1", ORDER({ deliveryType: "SHIPPING", deliveryFee: 12 }));
  const o = ctx.db.read(`orders/${r.orderId}`);
  assert.equal(o.deliveryType, "SHIPPING");
  assert.equal(o.deliveryFee, 0); // el envío nacional se coordina con la tienda
  assert.equal(o.deliveryCity, "Lima");
  assert.equal(o.deliveryCountry, "PE");
});

test("placeOrder: un carrito con varias tiendas cuenta como un solo pedido pendiente", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  for (const sid of ["store2", "store3"]) {
    ctx.db.put(`users/${sid}`, { businessName: sid });
    ctx.db.put(`users/${sid}/settings/PRODUCTS`, STORE_SETTINGS());
  }
  await ctx.svc.placeOrder("buyer1", ORDER({ checkoutId: "checkout-aaa1" }));
  await ctx.svc.placeOrder("buyer1", ORDER({ checkoutId: "checkout-aaa1", storeId: "store2" }));
  await ctx.svc.placeOrder("buyer1", ORDER({ checkoutId: "checkout-aaa1", storeId: "store3" }));
  // Segundo carrito: entra (2 grupos); el tercero no.
  await ctx.svc.placeOrder("buyer1", ORDER({ checkoutId: "checkout-bbb2" }));
  await rejects(ctx.svc.placeOrder("buyer1", ORDER({ checkoutId: "checkout-ccc3" })), "resource-exhausted");
});

test("deliveryFeeFor y orderOptions: el costo lo pone la tienda, no la app", async () => {
  const store = bt.storeDeliveryProfile(STORE_SETTINGS({ delivery_fee: 6, free_delivery_min_amount: 50 }));
  assert.equal(bt.deliveryFeeFor(store, "DELIVERY", 20), 6);
  assert.equal(bt.deliveryFeeFor(store, "DELIVERY", 50), 0);
  assert.equal(bt.deliveryFeeFor(store, "PICKUP", 20), 0);

  const ctx = setup();
  await readyBuyer(ctx);
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS({ delivery_fee: 7 }));
  const r = await ctx.svc.placeOrder("buyer1", ORDER({ deliveryFee: 0.5 }));
  assert.equal(ctx.db.read(`orders/${r.orderId}`).deliveryFee, 7);

  ctx.db.put("users/store2/settings/PRODUCTS", STORE_SETTINGS({ offers_delivery: false }, { business_city: "Cusco" }));
  const opts = await ctx.svc.orderOptions("buyer1", { storeIds: ["store1", "store2", "store1", "a/b"] });
  assert.equal(opts.stores.length, 2);
  assert.deepEqual(opts.stores[0].allowed, { PICKUP: true, DELIVERY: true, SHIPPING: false });
  assert.equal(opts.stores[0].deliveryFee, 7);
  assert.deepEqual(opts.stores[1].allowed, { PICKUP: true, DELIVERY: false, SHIPPING: false });
  assert.equal(opts.hasAddress, true);
});

test("envío internacional marcado en la logística de la tienda", () => {
  const chile = { street: "Av. 1", district: "Centro", city: "Santiago", countryCode: "CL" };
  const store = bt.storeDeliveryProfile(STORE_SETTINGS({ offers_national_shipping: true, offers_global_shipping: true }));
  assert.equal(store.shipsGlobal, true);
  assert.equal(bt.allowedDeliveryTypes(store, chile).SHIPPING, true);
  const national = bt.storeDeliveryProfile(STORE_SETTINGS({ offers_national_shipping: true }));
  assert.equal(bt.allowedDeliveryTypes(national, chile).SHIPPING, false);
});

test("placeOrder: una tienda en pausa no recibe pedidos y getOrderOptions lo avisa", async () => {
  const ctx = setup();
  await readyBuyer(ctx);
  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS({ availability_mode: "PAUSED" }));
  await rejects(ctx.svc.placeOrder("buyer1", ORDER()), "failed-precondition", /pausa/);
  const opts = await ctx.svc.orderOptions("buyer1", { storeIds: ["store1"] });
  assert.equal(opts.stores[0].paused, true);

  ctx.db.put("users/store1/settings/PRODUCTS", STORE_SETTINGS({ availability_mode: "AUTO_SCHEDULE" }));
  const r = await ctx.svc.placeOrder("buyer1", ORDER());
  assert.equal(r.duplicate, false);
  assert.equal((await ctx.svc.orderOptions("buyer1", { storeIds: ["store1"] })).stores[0].paused, false);
  assert.equal(bt.isStorePaused({}), false);
});
