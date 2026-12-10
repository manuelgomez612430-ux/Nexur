// Ejecutar: node --test functions/test/featured.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  createFeatured,
  resolvePricing,
  normalizeRequest,
  extendCampaign,
  playProductFor,
  DAY_MS,
} = require("../featured");
const { sha256 } = require("../aiCredits");

/** Firestore mínimo en memoria con subcolecciones, where encadenados y transacciones. */
function fakeDb() {
  const store = new Map();
  const clone = (d) => (d === undefined ? undefined : { ...d });
  const snap = (path) => {
    const data = store.get(path);
    return { exists: data !== undefined, id: path.split("/").pop(), data: () => clone(data) };
  };
  const write = (path, data, opts) => {
    const prev = store.get(path);
    store.set(path, opts && opts.merge && prev ? { ...prev, ...data } : { ...data });
  };
  const cmp = (v) => (v instanceof Date ? v.getTime() : v);
  const ops = {
    "==": (a, b) => cmp(a) === cmp(b),
    "<=": (a, b) => cmp(a) <= cmp(b),
    ">=": (a, b) => cmp(a) >= cmp(b),
    "<": (a, b) => cmp(a) < cmp(b),
  };
  const ref = (path) => ({
    path,
    id: path.split("/").pop(),
    get: async () => snap(path),
    set: async (data, opts) => write(path, data, opts),
    collection: (c) => collection(`${path}/${c}`),
  });
  function query(c, filters = [], order = null, max = Infinity) {
    const depth = c.split("/").length + 1;
    return {
      where: (f, op, v) => query(c, [...filters, [f, op, v]], order, max),
      orderBy: (f, dir = "asc") => query(c, filters, [f, dir], max),
      limit: (n) => query(c, filters, order, n),
      get: async () => {
        let docs = [...store.entries()]
          .filter(([p]) => p.startsWith(`${c}/`) && p.split("/").length === depth)
          .map(([p, data]) => ({ id: p.split("/").pop(), ref: ref(p), data: () => clone(data) }))
          .filter((d) => filters.every(([f, op, v]) => ops[op](d.data()[f], v)));
        if (order) {
          const [f, dir] = order;
          docs.sort((a, b) => (cmp(a.data()[f]) > cmp(b.data()[f]) ? 1 : -1) * (dir === "desc" ? -1 : 1));
        }
        return { docs: docs.slice(0, max), empty: docs.length === 0 };
      },
    };
  }
  function collection(c) {
    return { doc: (id) => ref(`${c}/${id}`), ...query(c) };
  }
  return {
    store,
    collection,
    async runTransaction(fn) {
      const pending = [];
      let wrote = false;
      const tx = {
        get: async (r) => {
          if (wrote) throw new Error("lectura después de escritura en la transacción");
          return snap(r.path);
        },
        set: (r, data, opts) => {
          wrote = true;
          pending.push([r.path, data, opts]);
        },
      };
      const result = await fn(tx);
      for (const [p, d, o] of pending) write(p, d, o);
      return result;
    },
    read: (p) => store.get(p),
    put: (p, d) => store.set(p, d),
  };
}

const UID = "ownerA";
const OTHER = "ownerB";
const T0 = Date.parse("2026-12-10T12:00:00Z");

function seed(db) {
  db.put(`marketplace_stores/${UID}_PRODUCTS`, { ownerUid: UID, name: "Tienda A", city: "Huancayo", cityNormalized: "huancayo", countryCode: "PE", logoUrl: "https://x/l.png" });
  db.put(`marketplace_stores/${UID}_HOTEL`, { ownerUid: UID, name: "Hotel A", city: "Huancayo", cityNormalized: "huancayo", countryCode: "PE" });
  db.put(`marketplace_stores/${OTHER}_PRODUCTS`, { ownerUid: OTHER, name: "Tienda B", city: "Lima", cityNormalized: "lima", countryCode: "PE" });
  for (const n of [1, 2, 3]) {
    db.put(`marketplace_products/${UID}_inventory_p${n}`, { ownerUid: UID, productId: `p${n}`, nombre: `Producto ${n}`, active: true, sourceCollection: "inventory", photoUrl: "https://x/p.png" });
  }
  db.put(`marketplace_products/${UID}_inventory_off`, { ownerUid: UID, productId: "off", nombre: "Apagado", active: false, sourceCollection: "inventory" });
  db.put(`marketplace_products/${UID}_inventory_ban`, { ownerUid: UID, productId: "ban", nombre: "Baneado", active: true, is_hidden_by_admin: true });
  db.put(`marketplace_products/${UID}_hotel_room_types_t1`, { ownerUid: UID, productId: "t1", nombre: "Suite", active: true, isHotel: true, sourceCollection: "hotel_room_types" });
  db.put(`marketplace_products/${OTHER}_inventory_q1`, { ownerUid: OTHER, productId: "q1", nombre: "Ajeno", active: true });
  db.put(`ai_wallets/${UID}`, { uid: UID, planCredits: 3, rewardCredits: 2, purchasedCredits: 10 });
}

function setup({ play = {}, now = () => T0 } = {}) {
  const db = fakeDb();
  seed(db);
  const notes = [];
  const calls = { ack: 0 };
  const playClient = {
    async getProductPurchase() {
      if (play.error) throw play.error;
      return play.product;
    },
    async acknowledgeProductPurchase() {
      calls.ack += 1;
    },
    async listVoidedPurchases() {
      return { voidedPurchases: play.voided || [] };
    },
  };
  const svc = createFeatured({ db, now, playClient, notify: async (uid, data) => notes.push({ uid, data }) });
  return { db, svc, notes, calls };
}

const P1 = `${UID}_inventory_p1`;
const P2 = `${UID}_inventory_p2`;

test("resolvePricing: valores por defecto y por kind desde app_config", () => {
  const d = resolvePricing({});
  assert.equal(d.creditsPer7Days.PRODUCT, 2);
  assert.equal(d.creditsPer30Days.PAGE, 8);
  assert.equal(d.maxInRow, 12);
  const c = resolvePricing({ creditsPer7Days: 3, creditsPer30Days: { PAGE: 20 }, maxPerZone: 5, creditsEnabled: false });
  assert.equal(c.creditsPer7Days.PAGE, 3);
  assert.equal(c.creditsPer30Days.PAGE, 20);
  assert.equal(c.creditsPer30Days.PRODUCT, 8);
  assert.equal(c.maxInRow, 5); // maxPerZone antiguo se lee como maxInRow
  assert.equal(resolvePricing({ maxInRow: 8, maxPerZone: 5 }).maxInRow, 8);
  assert.equal(c.creditsEnabled, false);
});

test("normalizeRequest valida tipo, días y selección", () => {
  assert.throws(() => normalizeRequest({ kind: "X", days: 7, targetIds: ["a"] }), /Tipo/);
  assert.throws(() => normalizeRequest({ kind: "PRODUCT", days: 10, targetIds: ["a"] }), /7 o 30/);
  assert.throws(() => normalizeRequest({ kind: "PRODUCT", days: 7, targetIds: [] }), /al menos/);
  assert.throws(() => normalizeRequest({ kind: "PRODUCT", days: 7, targetIds: ["a/b"] }), /no válido/);
  assert.throws(() => normalizeRequest({ kind: "PAGE", days: 7, targetIds: ["a", "b"] }), /una página/);
  assert.deepEqual(normalizeRequest({ kind: "product", days: "30", targetIds: ["a", "a", "b"] }).targetIds, ["a", "b"]);
  assert.equal(playProductFor("PAGE", 30), "featured_page_month");
});

test("extendCampaign: activa extiende; vencida reinicia; aprobada sigue aprobada", () => {
  const until = T0 + 3 * DAY_MS;
  const ext = extendCampaign({ status: "ACTIVE", featuredUntil: new Date(until), startsAt: new Date(T0 - DAY_MS), review: "APPROVED" }, { nowMs: T0, days: 7 });
  assert.equal(ext.untilMs, until + 7 * DAY_MS);
  assert.equal(ext.review, "APPROVED");
  assert.equal(ext.extended, true);
  const fresh = extendCampaign({ status: "EXPIRED", featuredUntil: new Date(T0 - DAY_MS), review: "PENDING" }, { nowMs: T0, days: 30 });
  assert.equal(fresh.untilMs, T0 + 30 * DAY_MS);
  assert.equal(fresh.extended, false);
  assert.equal(extendCampaign(null, { nowMs: T0, days: 7 }).review, "PENDING");
});

test("compra con créditos: cobra 2 por producto, crea campañas PENDING y asiento FEATURED", async () => {
  const { db, svc } = setup();
  const r = await svc.purchaseWithCredits(UID, { kind: "PRODUCT", businessType: "PRODUCTS", targetIds: [P1, P2], days: 7, requestId: "req-000001" });
  assert.equal(r.ok, true);
  assert.equal(r.credits, 4);
  assert.equal(r.wallet.total, 11);
  // Primero el plan (3), luego anuncios (1 de 2).
  assert.equal(r.wallet.planCredits, 0);
  assert.equal(r.wallet.rewardCredits, 1);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.status, "ACTIVE");
  assert.equal(c.review, "PENDING");
  assert.equal(c.isFeatured, true);
  assert.equal(c.paidWith, "CREDITS");
  assert.equal(c.productKey, P1);
  assert.equal(c.productId, "p1");
  assert.equal(c.zoneKey, "PE|huancayo");
  assert.equal(c.featuredUntil.getTime(), T0 + 7 * DAY_MS);
  assert.deepEqual(c.creditsPaid, { plan: 2, reward: 0, purchased: 0 });
  const l = db.read(`ai_ledger/featured_${UID}_req-000001`);
  assert.equal(l.type, "FEATURED");
  assert.equal(l.amount, 4);
  // Repetir el mismo requestId no cobra dos veces.
  const again = await svc.purchaseWithCredits(UID, { kind: "PRODUCT", businessType: "PRODUCTS", targetIds: [P1, P2], days: 7, requestId: "req-000001" });
  assert.equal(again.alreadyApplied, true);
  assert.equal(db.read(`ai_wallets/${UID}`).purchasedCredits, 10);
});

test("comprar de nuevo extiende featuredUntil en vez de duplicar; 30 días cuesta 8", async () => {
  const { db, svc } = setup();
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-a00001" });
  const r = await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 30, requestId: "req-a00002" });
  assert.equal(r.credits, 8);
  assert.equal(r.campaigns[0].extended, true);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.featuredUntil.getTime(), T0 + 37 * DAY_MS);
  assert.equal(c.purchasesCount, 2);
  assert.equal([...db.store.keys()].filter((k) => k.startsWith("featured_campaigns/")).length, 1);
});

test("créditos insuficientes: no cobra ni crea nada", async () => {
  const { db, svc } = setup();
  db.put(`ai_wallets/${UID}`, { planCredits: 1, purchasedCredits: 0 });
  await assert.rejects(svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-b00001" }), (e) => e.code === "INSUFFICIENT_CREDITS");
  assert.equal(db.read(`featured_campaigns/PRODUCT_${P1}`), undefined);
  assert.equal(db.read(`ai_wallets/${UID}`).planCredits, 1);
});

test("solo el dueño, productos publicados y no bloqueados", async () => {
  const { svc } = setup();
  const buy = (ids, extra = {}) => svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: ids, days: 7, requestId: "req-c00001", ...extra });
  await assert.rejects(buy([`${OTHER}_inventory_q1`]), (e) => e.code === "PERMISSION_DENIED");
  await assert.rejects(buy([`${UID}_inventory_off`]), (e) => e.code === "TARGET_NOT_PUBLISHED");
  await assert.rejects(buy([`${UID}_inventory_ban`]), (e) => e.code === "TARGET_NOT_PUBLISHED");
  await assert.rejects(buy(["noexiste"]), (e) => e.code === "PERMISSION_DENIED");
  await assert.rejects(buy([P1], { businessType: "HOTEL" }), (e) => e.code === "INVALID_ARGUMENT");
  await assert.rejects(
    svc.purchaseWithCredits(UID, { kind: "PAGE", targetIds: [`${OTHER}_PRODUCTS`], days: 7, requestId: "req-c00002" }),
    (e) => e.code === "PERMISSION_DENIED"
  );
});

test("cuenta baneada no compra; negocio oculto no se destaca", async () => {
  const { db, svc } = setup();
  db.put(`users/${UID}`, { is_banned: true });
  await assert.rejects(svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-d00001" }), (e) => e.code === "PERMISSION_DENIED");
  db.put(`users/${UID}`, {});
  db.put(`marketplace_stores/${UID}_PRODUCTS`, { ownerUid: UID, is_hidden_by_admin: true, city: "Huancayo", countryCode: "PE" });
  await assert.rejects(svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-d00002" }), (e) => e.code === "TARGET_BLOCKED");
});

test("destacar la página del hotel y del producto del hotel", async () => {
  const { db, svc } = setup();
  const r = await svc.purchaseWithCredits(UID, { kind: "PAGE", businessType: "HOTEL", targetIds: [`${UID}_HOTEL`], days: 30, requestId: "req-e00001" });
  assert.equal(r.credits, 8);
  const c = db.read(`featured_campaigns/PAGE_${UID}_HOTEL`);
  assert.equal(c.businessType, "HOTEL");
  assert.equal(c.productKey, null);
  assert.equal(c.targetName, "Hotel A");
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", businessType: "HOTEL", targetIds: [`${UID}_hotel_room_types_t1`], days: 7, requestId: "req-e00002" });
  assert.equal(db.read(`featured_campaigns/PRODUCT_${UID}_hotel_room_types_t1`).businessType, "HOTEL");
});

test("sin tope por ciudad: el destacado sale en todo el Mercado aunque la ciudad tenga muchos", async () => {
  const { db, svc } = setup();
  db.put("app_config/featured_pricing", { maxPerZone: 2 });
  for (const n of [1, 2, 3]) {
    db.put(`featured_campaigns/PRODUCT_x${n}`, { kind: "PRODUCT", zoneKey: "PE|huancayo", status: "ACTIVE", featuredUntil: new Date(T0 + DAY_MS) });
  }
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-f00001" });
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.featuredScope, "GLOBAL");
  const q = await svc.quote(UID, { kind: "PRODUCT", targetIds: [P1], days: 30 });
  assert.equal(q.maxInRow, 2);
  assert.equal(q.playPricesPen.featured_product_week, 5.9);
  assert.equal(q.playPricesPen.featured_page_month, 17.9);
});

const goodPurchase = (extra = {}) => ({
  purchaseState: 0,
  consumptionState: 0,
  acknowledgementState: 0,
  obfuscatedExternalAccountId: sha256(UID),
  orderId: "GPA.9999",
  quantity: 1,
  ...extra,
});

test("Play: intento + canje activa el destacado una sola vez y reconoce la compra", async () => {
  const { db, svc, calls } = setup();
  const intent = await svc.prepareIntent(UID, { kind: "PRODUCT", businessType: "PRODUCTS", targetIds: [P1], days: 30 });
  assert.equal(intent.productId, "featured_product_month");
  assert.equal(intent.intentId.length, 32);
  const play = { product: goodPurchase({ obfuscatedExternalProfileId: intent.intentId }) };
  const { svc: svc2 } = (() => {
    const s = createFeatured({
      db,
      now: () => T0,
      playClient: { getProductPurchase: async () => play.product, acknowledgeProductPurchase: async () => { calls.ack += 1; } },
    });
    return { svc: s };
  })();
  const r = await svc2.redeemPlayPurchase(UID, { purchaseToken: "token-1234567890", productId: "featured_product_month" });
  assert.equal(r.alreadyRedeemed, false);
  assert.deepEqual(r.campaignIds, [`PRODUCT_${P1}`]);
  assert.equal(calls.ack, 1);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.paidWith, "PLAY");
  assert.equal(c.playOrders[0].orderId, "GPA.9999");
  assert.equal(c.featuredUntil.getTime(), T0 + 30 * DAY_MS);
  assert.equal(db.read(`featured_intents/${intent.intentId}`).status, "REDEEMED");
  const again = await svc2.redeemPlayPurchase(UID, { purchaseToken: "token-1234567890", productId: "featured_product_month" });
  assert.equal(again.alreadyRedeemed, true);
  assert.equal(db.read(`featured_campaigns/PRODUCT_${P1}`).featuredUntil.getTime(), T0 + 30 * DAY_MS);
  // Otra cuenta no puede reclamar el mismo token.
  await assert.rejects(svc2.redeemPlayPurchase(OTHER, { purchaseToken: "token-1234567890", productId: "featured_product_month" }), (e) => e.code === "ACCOUNT_MISMATCH");
});

test("Play: rechaza otra cuenta, pago pendiente, producto que no corresponde y pruebas sin ser admin", async () => {
  const mk = (product) => setup({ play: { product } });
  {
    const { svc } = mk(goodPurchase({ obfuscatedExternalAccountId: sha256(OTHER) }));
    await assert.rejects(svc.redeemPlayPurchase(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "featured_product_week", kind: "PRODUCT", targetIds: [P1] }), (e) => e.code === "ACCOUNT_MISMATCH");
  }
  {
    const { svc } = mk(goodPurchase({ purchaseState: 2 }));
    await assert.rejects(svc.redeemPlayPurchase(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "featured_product_week", kind: "PRODUCT", targetIds: [P1] }), (e) => e.code === "PURCHASE_NOT_COMPLETED");
  }
  {
    const { svc } = mk(goodPurchase({ purchaseType: 0 }));
    await assert.rejects(svc.redeemPlayPurchase(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "featured_product_week", kind: "PRODUCT", targetIds: [P1] }), (e) => e.code === "TEST_PURCHASE_NOT_ALLOWED");
  }
  {
    // Intento de página canjeado con un producto de "producto": no corresponde.
    const { svc, db } = mk(null);
    const intent = await svc.prepareIntent(UID, { kind: "PAGE", targetIds: [`${UID}_PRODUCTS`], days: 7 });
    const s2 = createFeatured({ db, now: () => T0, playClient: { getProductPurchase: async () => goodPurchase({ obfuscatedExternalProfileId: intent.intentId }) } });
    await assert.rejects(s2.redeemPlayPurchase(UID, { purchaseToken: "token-bbbbbbbbbb", productId: "featured_product_week" }), (e) => e.code === "INVALID_PURCHASE");
  }
  {
    const { svc } = mk(goodPurchase());
    await assert.rejects(svc.redeemPlayPurchase(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "otro" }), (e) => e.code === "INVALID_PRODUCT");
  }
});

test("Play sin intento: usa lo que envía la app; cantidad múltiple cubre varios productos", async () => {
  const { db, svc } = setup({ play: { product: goodPurchase({ quantity: 2 }) } });
  const r = await svc.redeemPlayPurchase(UID, { purchaseToken: "token-cccccccccc", productId: "featured_product_week", targetIds: [P1, P2, `${UID}_inventory_p3`] });
  assert.deepEqual(r.campaignIds, [`PRODUCT_${P1}`, `PRODUCT_${P2}`]);
  assert.deepEqual(r.unpaidTargetIds, [`${UID}_inventory_p3`]);
  assert.equal(db.read(`featured_purchase_tokens/${sha256("token-cccccccccc")}`).quantity, 2);
});

test("Play con más unidades que productos: las sobrantes suman días", async () => {
  const { db, svc } = setup({ play: { product: goodPurchase({ quantity: 3 }) } });
  const r = await svc.redeemPlayPurchase(UID, { purchaseToken: "token-eeeeeeeeee", productId: "featured_product_week", targetIds: [P1] });
  assert.deepEqual(r.unpaidTargetIds, []);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.paidDays, 21);
  assert.equal(c.playOrders[0].units, 3);
  assert.equal(db.read(`featured_purchase_tokens/${sha256("token-eeeeeeeeee")}`).pricePen, 17.7);
});

test("reembolso de Play (voided) apaga la campaña una sola vez", async () => {
  const { db, svc } = setup({ play: { product: goodPurchase(), voided: [{ purchaseToken: "token-dddddddddd", orderId: "GPA.9999" }] } });
  await svc.redeemPlayPurchase(UID, { purchaseToken: "token-dddddddddd", productId: "featured_product_week", targetIds: [P1] });
  const r = await svc.reconcileVoidedPurchases();
  assert.equal(r.applied, 1);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.isFeatured, false);
  assert.equal(c.status, "REMOVED");
  assert.equal(c.removedReason, "PLAY_REFUNDED");
  assert.equal((await svc.reconcileVoidedPurchases()).applied, 0);
});

test("panel: rechazar quita, devuelve créditos a su bolsa, avisa al dueño y bloquea recomprar", async () => {
  const { db, svc, notes } = setup();
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 30, requestId: "req-g00001" });
  const before = db.read(`ai_wallets/${UID}`);
  const r = await svc.adminReview("admin1", { id: `PRODUCT_${P1}`, decision: "REJECT", reason: "Foto engañosa" });
  assert.equal(r.refunded, 8);
  const after = db.read(`ai_wallets/${UID}`);
  assert.equal(after.planCredits - before.planCredits + after.rewardCredits - before.rewardCredits + after.purchasedCredits - before.purchasedCredits, 8);
  assert.equal(after.planCredits, 3);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.status, "REMOVED");
  assert.equal(c.review, "REJECTED");
  assert.equal(c.isFeatured, false);
  assert.deepEqual(c.creditsPaid, { plan: 0, reward: 0, purchased: 0 });
  assert.equal(notes.length, 1);
  assert.match(notes[0].data.message, /Foto engañosa/);
  assert.equal(db.read(`ai_ledger/featured_refund_PRODUCT_${P1}_1`).type, "FEATURED_REFUND");
  // Rechazar de nuevo no devuelve otra vez.
  const r2 = await svc.adminReview("admin1", { id: `PRODUCT_${P1}`, decision: "REJECT", reason: "Foto engañosa" });
  assert.equal(r2.refunded, 0);
  await assert.rejects(svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-g00002" }), (e) => e.code === "TARGET_REJECTED");
  // Aprobar luego la vuelve a mostrar si le queda tiempo.
  await svc.adminReview("admin1", { id: `PRODUCT_${P1}`, decision: "APPROVE" });
  const back = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(back.status, "ACTIVE");
  assert.equal(back.isFeatured, true);
  assert.equal(back.review, "APPROVED");
});

test("panel: rechazo de algo pagado con Play queda marcado para reembolso manual", async () => {
  const { db, svc } = setup({ play: { product: goodPurchase() } });
  await svc.redeemPlayPurchase(UID, { purchaseToken: "token-eeeeeeeeee", productId: "featured_product_week", targetIds: [P1] });
  const r = await svc.adminReview("admin1", { id: `PRODUCT_${P1}`, decision: "REJECT", reason: "No permitido" });
  assert.equal(r.manualPlayRefundNeeded, true);
  assert.equal(db.read(`featured_campaigns/PRODUCT_${P1}`).manualPlayRefundNeeded, true);
  await assert.rejects(svc.adminReview("admin1", { id: `PRODUCT_${P1}`, decision: "REJECT", reason: "" }), /motivo/);
});

test("panel: lista con filtros y métricas", async () => {
  const { db, svc } = setup();
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1, P2], days: 7, requestId: "req-h00001" });
  db.put(`featured_metrics/PRODUCT_${P1}`, { impressionsCount: 40, clicksCount: 3 });
  await svc.adminReview("admin1", { id: `PRODUCT_${P2}`, decision: "APPROVE" });
  const pending = await svc.adminList({ review: "PENDING" });
  assert.equal(pending.campaigns.length, 1);
  assert.equal(pending.campaigns[0].impressions, 40);
  assert.equal(pending.campaigns[0].clicks, 3);
  assert.equal((await svc.adminList({})).campaigns.length, 2);
  await assert.rejects(svc.adminList({ status: "RARO" }), /no válido/);
});

test("vencidas: expireCampaigns las marca EXPIRED", async () => {
  let t = T0;
  const { db, svc } = setup({ now: () => t });
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-i00001" });
  t = T0 + 8 * DAY_MS;
  const r = await svc.expireCampaigns();
  assert.equal(r.expired, 1);
  const c = db.read(`featured_campaigns/PRODUCT_${P1}`);
  assert.equal(c.status, "EXPIRED");
  assert.equal(c.isFeatured, false);
  // Comprar otra vez reinicia desde hoy.
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-i00002" });
  assert.equal(db.read(`featured_campaigns/PRODUCT_${P1}`).featuredUntil.getTime(), t + 7 * DAY_MS);
});

test("vendedor: sus destacados con métricas y estadísticas del negocio", async () => {
  const { db, svc } = setup();
  await svc.purchaseWithCredits(UID, { kind: "PRODUCT", targetIds: [P1], days: 7, requestId: "req-j00001" });
  db.put(`featured_metrics/PRODUCT_${P1}`, { impressionsCount: 9, clicksCount: 2 });
  const mine = await svc.myStats(UID, { businessType: "PRODUCTS" });
  assert.equal(mine.campaigns.length, 1);
  assert.equal(mine.campaigns[0].impressions, 9);
  assert.equal(mine.campaigns[0].running, true);
  assert.equal(mine.campaigns[0].playOrders, undefined);
  assert.equal((await svc.myStats(OTHER)).campaigns.length, 0);

  db.put(`store_metrics/${UID}_PRODUCTS/days/20261210`, { pageVisits: 5, productViews: 7, productClicks: 1 });
  db.put(`store_metrics/${UID}_PRODUCTS/days/20261209`, { pageVisits: 1 });
  db.put(`product_metrics/${P2}`, { viewsCount: 10, clicksCount: 4 });
  const stats = await svc.businessStats(UID, { businessType: "PRODUCTS", days: 7 });
  assert.deepEqual(stats.totals, { pageVisits: 6, productViews: 7, productClicks: 1 });
  assert.equal(stats.series.length, 7);
  assert.equal(stats.products[0].productKey, P2);
  assert.equal(stats.products.some((p) => p.productKey.includes("hotel")), false);
  await assert.rejects(svc.businessStats(UID, { businessType: "X" }), /no válido/);
});

test("cotización: costo total, saldo y producto de Play", async () => {
  const { svc } = setup();
  const q = await svc.quote(UID, { kind: "PRODUCT", targetIds: [P1, P2], days: 30 });
  assert.equal(q.totalCredits, 16);
  assert.equal(q.wallet.total, 15);
  assert.equal(q.playProductId, "featured_product_month");
});
