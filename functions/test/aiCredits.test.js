// Ejecutar: node --test functions/test/aiCredits.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  computeSpend,
  planCycleGrant,
  parseSubscription,
  createAiCredits,
  sha256,
  PACKAGE_NAME,
} = require("../aiCredits");

/** Firestore mínimo en memoria: collection().doc().get/set y runTransaction serial. */
function fakeDb() {
  const store = new Map();
  const snap = (path) => {
    const data = store.get(path);
    return { exists: data !== undefined, data: () => (data === undefined ? undefined : { ...data }) };
  };
  const write = (path, data, opts) => {
    const prev = store.get(path);
    store.set(path, opts && opts.merge && prev ? { ...prev, ...data } : { ...data });
  };
  const ref = (path) => ({
    path,
    get: async () => snap(path),
    set: async (data, opts) => write(path, data, opts),
  });
  const db = {
    store,
    collection: (c) => ({ doc: (id) => ref(`${c}/${id}`) }),
    async runTransaction(fn) {
      const pending = [];
      const tx = {
        get: async (r) => snap(r.path),
        set: (r, data, opts) => pending.push([r.path, data, opts]),
      };
      const result = await fn(tx); // si lanza, no se escribe nada
      for (const [p, d, o] of pending) write(p, d, o);
      return result;
    },
    read: (path) => store.get(path),
  };
  return db;
}

const UID = "user_a";
const T0 = Date.parse("2026-12-01T12:00:00Z");

function setup({ play = {}, now = () => T0 } = {}) {
  const db = fakeDb();
  const calls = { ack: 0 };
  const playClient = {
    async getProductPurchase() {
      if (play.productError) throw play.productError;
      return play.product;
    },
    async acknowledgeProductPurchase() {
      calls.ack += 1;
    },
    async getSubscriptionV2() {
      if (play.subError) throw play.subError;
      return play.sub;
    },
    async listVoidedPurchases() {
      return { voidedPurchases: play.voided || [] };
    },
  };
  return { db, calls, credits: createAiCredits({ db, now, playClient }) };
}

const goodPurchase = (uid = UID, extra = {}) => ({
  purchaseState: 0,
  consumptionState: 0,
  acknowledgementState: 0,
  obfuscatedExternalAccountId: sha256(uid),
  orderId: "GPA.1111-2222-3333-44444",
  ...extra,
});

test("computeSpend gasta primero el regalo del plan y luego lo comprado", () => {
  assert.deepEqual(computeSpend({ planCredits: 2, purchasedCredits: 10 }, 3), { ok: true, fromPlan: 2, fromPurchased: 1 });
  assert.deepEqual(computeSpend({ planCredits: 5, purchasedCredits: 0 }, 3), { ok: true, fromPlan: 3, fromPurchased: 0 });
  assert.equal(computeSpend({ planCredits: 1, purchasedCredits: 1 }, 3).ok, false);
  // Saldo negativo por un pack anulado: no se puede generar.
  assert.equal(computeSpend({ planCredits: 4, purchasedCredits: -2 }, 3).ok, false);
});

test("canje de pack: acredita una vez y el segundo intento responde alreadyRedeemed", async () => {
  const { db, calls, credits } = setup({ play: { product: goodPurchase() } });
  const first = await credits.redeemPack(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "ai_credits_90" });
  assert.equal(first.alreadyRedeemed, false);
  assert.equal(first.wallet.purchasedCredits, 90);
  assert.equal(calls.ack, 1);
  const again = await credits.redeemPack(UID, { purchaseToken: "token-aaaaaaaaaa", productId: "ai_credits_90" });
  assert.equal(again.alreadyRedeemed, true);
  assert.equal(again.wallet.purchasedCredits, 90);
  assert.equal(db.read(`ai_ledger/pack_${sha256("token-aaaaaaaaaa")}`).type, "PACK_PURCHASE");
});

test("canje con cuenta ajena (obfuscatedId distinto) se rechaza sin acreditar", async () => {
  const { db, credits } = setup({ play: { product: goodPurchase("otra_cuenta") } });
  await assert.rejects(
    credits.redeemPack(UID, { purchaseToken: "token-bbbbbbbbbb", productId: "ai_credits_30" }),
    (e) => e.code === "ACCOUNT_MISMATCH"
  );
  assert.equal(db.read(`ai_wallets/${UID}`), undefined);
});

test("compra pendiente o de producto desconocido se rechaza", async () => {
  const { credits } = setup({ play: { product: goodPurchase(UID, { purchaseState: 2 }) } });
  await assert.rejects(
    credits.redeemPack(UID, { purchaseToken: "token-cccccccccc", productId: "ai_credits_30" }),
    (e) => e.code === "PURCHASE_NOT_COMPLETED"
  );
  await assert.rejects(
    credits.redeemPack(UID, { purchaseToken: "token-cccccccccc", productId: "ai_credits_999" }),
    (e) => e.code === "INVALID_PRODUCT"
  );
});

test("Play 401/403 responde PLAY_API_NOT_CONFIGURED sin acreditar", async () => {
  const { db, credits } = setup({ play: { productError: Object.assign(new Error("x"), { status: 403 }) } });
  await assert.rejects(
    credits.redeemPack(UID, { purchaseToken: "token-dddddddddd", productId: "ai_credits_30" }),
    (e) => e.code === "PLAY_API_NOT_CONFIGURED"
  );
  assert.equal(db.read(`ai_wallets/${UID}`), undefined);
});

test("bienvenida única y regalo por ciclo de facturación (sin doble regalo)", async () => {
  const { credits } = setup();
  const w1 = await credits.grantPlanCycle(UID, { tier: "VIP_30", cycleKey: "GPA.1..0", allowWelcome: true });
  assert.equal(w1.type, "WELCOME_GRANT");
  assert.equal(w1.wallet.planCredits, 45);
  const again = await credits.grantPlanCycle(UID, { tier: "VIP_30", cycleKey: "GPA.1..0", allowWelcome: true });
  assert.equal(again.granted, false);
  assert.equal(again.wallet.planCredits, 45);
  const renewal = await credits.grantPlanCycle(UID, { tier: "VIP_30", cycleKey: "GPA.1..1", allowWelcome: true });
  assert.equal(renewal.type, "MONTHLY_PLAN_GRANT");
  // Se reemplaza, no se acumula.
  assert.equal(renewal.wallet.planCredits, 15);
});

test("subir de PRO a VIP a mitad de ciclo da la bienvenida VIP una sola vez", () => {
  const pro = { planTier: "PRO_15", planCycleKey: "GPA.9..0", planCredits: 10, welcomeProClaimed: true };
  const g = planCycleGrant(pro, { tier: "VIP_30", cycleKey: "GPA.9..0", allowWelcome: true });
  assert.equal(g.type, "WELCOME_GRANT");
  assert.equal(g.newPlanCredits, 45);
  assert.equal(g.welcomeFlag, "welcomeVipClaimed");
  const claimed = { ...pro, welcomeVipClaimed: true, planCredits: 50 };
  const g2 = planCycleGrant(claimed, { tier: "VIP_30", cycleKey: "GPA.9..0", allowWelcome: true });
  assert.equal(g2.type, "MONTHLY_PLAN_GRANT");
  assert.equal(g2.newPlanCredits, 50);
});

test("cortesía: solo regalo mensual, sin bienvenida, por mes calendario", async () => {
  const { credits } = setup();
  const userData = { courtesy_plan_tier: "PRO_15", courtesy_expires_at: T0 + 86_400_000 };
  const r = await credits.syncPlanCredits(UID, { userData });
  assert.equal(r.type, "MONTHLY_PLAN_GRANT");
  assert.equal(r.wallet.planCredits, 6);
  const r2 = await credits.syncPlanCredits(UID, { userData });
  assert.equal(r2.granted, false);
});

test("sync de suscripción de Play: usa latestOrderId como ciclo y escribe verified_plan_*", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.5555..0",
    lineItems: [{ productId: "verified_store_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
  };
  const { db, credits } = setup({ play: { sub } });
  const r = await credits.syncPlanCredits(UID, { purchaseToken: "subtoken-1234567" });
  assert.equal(r.type, "WELCOME_GRANT");
  assert.equal(r.wallet.planCredits, 18);
  assert.equal(db.read(`users/${UID}`).verified_plan_tier, "PRO_15");
  // Otro usuario no puede reusar el mismo token.
  await assert.rejects(
    credits.syncPlanCredits("intruso", { purchaseToken: "subtoken-1234567" }),
    (e) => e.code === "ACCOUNT_MISMATCH"
  );
});

test("parseSubscription: vencida no da plan activo", () => {
  const p = parseSubscription(
    {
      subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
      lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-11-01T00:00:00Z" }],
    },
    T0
  );
  assert.equal(p.active, false);
  assert.equal(p.tier, "VIP_30");
});

test("reserva de 3 y reembolso parcial (2 fotos fallidas) y total (0 fotos)", async () => {
  const { db, credits } = setup();
  db.store.set(`ai_wallets/${UID}`, { planCredits: 2, purchasedCredits: 10 });
  const r = await credits.reserveCredits(UID, 3, "req1");
  assert.equal(r.ok, true);
  assert.deepEqual(r.wallet, { planCredits: 0, purchasedCredits: 9, total: 9 });
  // 1 foto lograda → devolver 2; vuelve primero a comprados (1) y luego al plan (1).
  const after = await credits.refundCredits(UID, r.reservation, 2);
  assert.deepEqual(after, { planCredits: 1, purchasedCredits: 10, total: 11 });
  // Reembolso idempotente.
  const again = await credits.refundCredits(UID, r.reservation, 2);
  assert.equal(again.total, 11);

  const r2 = await credits.reserveCredits(UID, 3, "req2");
  const full = await credits.refundCredits(UID, r2.reservation, 3);
  assert.equal(full.total, 11);
});

test("sin saldo suficiente → INSUFFICIENT_CREDITS; tope diario de 20", async () => {
  const { db, credits } = setup();
  const r = await credits.reserveCredits(UID, 3, "x");
  assert.equal(r.ok, false);
  assert.equal(r.code, "INSUFFICIENT_CREDITS");
  db.store.set(`ai_wallets/${UID}`, { planCredits: 0, purchasedCredits: 500 });
  db.store.set(`ai_usage/${UID}_productStudio_2026-12-01`, { count: 20 });
  const r2 = await credits.reserveCredits(UID, 3, "y");
  assert.equal(r2.code, "DAILY_LIMIT");
});

test("compra anulada por Google descuenta el pack (puede quedar negativo) una sola vez", async () => {
  const { db, credits } = setup({ play: { product: goodPurchase(), voided: [{ purchaseToken: "token-eeeeeeeeee" }] } });
  await credits.redeemPack(UID, { purchaseToken: "token-eeeeeeeeee", productId: "ai_credits_30" });
  const spent = await credits.reserveCredits(UID, 3, "z");
  assert.equal(spent.wallet.purchasedCredits, 27);
  const r = await credits.reconcileVoidedPurchases();
  assert.equal(r.applied, 1);
  assert.equal(db.read(`ai_wallets/${UID}`).purchasedCredits, -3);
  const again = await credits.reconcileVoidedPurchases();
  assert.equal(again.applied, 0);
  assert.equal(db.read(`ai_ledger/void_${sha256("token-eeeeeeeeee")}`).type, "PACK_VOIDED");
  assert.equal(PACKAGE_NAME, "com.naxor.app");
});
