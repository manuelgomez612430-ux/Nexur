// Ejecutar: node --test functions/test/aiCredits.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  computeSpend,
  resolveTrustedActiveTier,
  computePackCredits,
  planCycleGrant,
  parseSubscription,
  createAiCredits,
  sha256,
  PACKAGE_NAME,
  assertAdmin,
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
  const ops = {
    "==": (a, b) => a === b,
    ">=": (a, b) => a >= b,
    "<": (a, b) => a < b,
  };
  function query(c, filters = [], order = null, max = Infinity) {
    return {
      where: (field, op, value) => query(c, [...filters, [field, op, value]], order, max),
      orderBy: (field, dir = "asc") => query(c, filters, [field, dir], max),
      limit: (n) => query(c, filters, order, n),
      get: async () => {
        let docs = [...store.entries()]
          .filter(([p]) => p.startsWith(`${c}/`) && p.split("/").length === 2)
          .map(([p, data]) => ({ id: p.split("/")[1], data: () => ({ ...data }) }))
          .filter((d) => filters.every(([fld, op, v]) => ops[op](d.data()[fld], v)));
        if (order) {
          const [fld, dir] = order;
          docs.sort((a, b) => (a.data()[fld] > b.data()[fld] ? 1 : -1) * (dir === "desc" ? -1 : 1));
        }
        return { docs: docs.slice(0, max) };
      },
    };
  }
  const db = {
    store,
    collection: (c) => ({ doc: (id) => ref(`${c}/${id}`), ...query(c) }),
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
  assert.deepEqual(computeSpend({ planCredits: 2, purchasedCredits: 10 }, 3), { ok: true, fromPlan: 2, fromReward: 0, fromPurchased: 1 });
  assert.deepEqual(computeSpend({ planCredits: 5, purchasedCredits: 0 }, 3), { ok: true, fromPlan: 3, fromReward: 0, fromPurchased: 0 });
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

test("cortesía: NO acredita créditos IA (ni mensual ni bienvenida)", async () => {
  const { credits } = setup();
  const userData = { courtesy_plan_tier: "PRO_15", courtesy_expires_at: T0 + 86_400_000 };
  const r = await credits.syncPlanCredits(UID, { userData });
  assert.equal(r.granted, false);
  assert.equal(r.source, "COURTESY");
  assert.equal(r.courtesyNoAiQuota, true);
  assert.equal(r.wallet.planCredits, 0);
});

test("sync de suscripción de Play: usa latestOrderId como ciclo y escribe verified_plan_*", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.5555..0",
    lineItems: [{ productId: "verified_store_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
    externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
  };
  const { db, credits } = setup({ play: { sub } });
  const r = await credits.syncPlanCredits(UID, { purchaseToken: "subtoken-1234567" });
  assert.equal(r.type, "WELCOME_GRANT");
  assert.equal(r.wallet.planCredits, 18);
  assert.equal(db.read(`users/${UID}`).verified_plan_tier, "PRO_15");
  assert.equal(db.read(`users/${UID}`).verified_plan_expires_at, Date.parse("2026-12-31T00:00:00Z"));
  assert.equal(db.read(`ai_sub_tokens/${sha256("subtoken-1234567")}`).uid, UID);
  // Otro usuario no puede reusar el mismo token (id ofuscado de otra cuenta).
  await assert.rejects(
    credits.syncPlanCredits("intruso", { purchaseToken: "subtoken-1234567" }),
    (e) => e.code === "ACCOUNT_MISMATCH"
  );
  assert.equal(db.read("users/intruso"), undefined);
});

test("suscripción sin id ofuscado y sin vincular: ACCOUNT_MISMATCH que pide soporte, sin plan ni créditos", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.6666..0",
    lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
  };
  const { db, credits } = setup({ play: { sub } });
  await assert.rejects(
    credits.syncPlanCredits(UID, { purchaseToken: "legacy-token-123" }),
    (e) => e.code === "ACCOUNT_MISMATCH" && /soporte/i.test(e.message)
  );
  assert.equal(db.read(`ai_sub_tokens/${sha256("legacy-token-123")}`), undefined);
  assert.equal(db.read(`users/${UID}`), undefined);
  assert.equal(db.read(`ai_wallets/${UID}`), undefined);
});

test("suscripción sin id ofuscado ya vinculada (migración/admin) a quien llama: se acepta; a otro: no", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.7777..0",
    lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
  };
  const { db, credits } = setup({ play: { sub } });
  await db.collection("ai_sub_tokens").doc(sha256("legacy-token-456")).set({ uid: UID, source: "MIGRATION" });
  const r = await credits.syncPlanCredits(UID, { purchaseToken: "legacy-token-456" });
  assert.equal(r.tier, "VIP_30");
  assert.equal(r.type, "WELCOME_GRANT");
  assert.equal(db.read(`users/${UID}`).verified_plan_tier, "VIP_30");
  await assert.rejects(
    credits.syncPlanCredits("intruso", { purchaseToken: "legacy-token-456" }),
    (e) => e.code === "ACCOUNT_MISMATCH"
  );
});

test("suscripción pausada/en espera: verified_plan_expires_at no queda en el futuro", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ON_HOLD",
    latestOrderId: "GPA.8888..0",
    lineItems: [{ productId: "verified_store_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
    externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
  };
  const { db, credits } = setup({ play: { sub } });
  const r = await credits.syncPlanCredits(UID, { purchaseToken: "subtoken-onhold-1" });
  assert.equal(r.granted, false);
  assert.ok(db.read(`users/${UID}`).verified_plan_expires_at <= T0);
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
  assert.deepEqual(r.wallet, { planCredits: 0, rewardCredits: 0, purchasedCredits: 9, total: 9 });
  // 1 foto lograda → devolver 2; vuelve primero a comprados (1) y luego al plan (1).
  const after = await credits.refundCredits(UID, r.reservation, 2);
  assert.deepEqual(after, { planCredits: 1, rewardCredits: 0, purchasedCredits: 10, total: 11 });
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

test("solo SuperAdmin (admins/{uid}) puede usar las funciones del panel", async () => {
  const { db } = setup();
  await assert.rejects(assertAdmin(db, null), (e) => e.code === "UNAUTHENTICATED");
  await assert.rejects(assertAdmin(db, { uid: "intruso" }), (e) => e.code === "PERMISSION_DENIED");
  db.store.set("admins/jefe", { role: "SUPER" });
  await assertAdmin(db, { uid: "jefe" });
});

test("ajuste manual: límites, motivo obligatorio y bitácora ADMIN_ADJUST", async () => {
  const { db, credits } = setup();
  db.store.set(`ai_wallets/${UID}`, { planCredits: 4, purchasedCredits: 10 });
  const bad = [
    { amount: 501, bucket: "purchased", reason: "regalo" },
    { amount: 0, bucket: "purchased", reason: "regalo" },
    { amount: 2.5, bucket: "purchased", reason: "regalo" },
    { amount: 5, bucket: "otro", reason: "regalo" },
    { amount: 5, bucket: "purchased", reason: "ok" },
    { amount: -5, bucket: "plan", reason: "quitar de más" },
  ];
  for (const b of bad) {
    await assert.rejects(credits.adminAdjustCredits("jefe", { uid: UID, ...b }), (e) => e.code === "INVALID_ARGUMENT");
  }
  const r = await credits.adminAdjustCredits("jefe", {
    uid: UID, amount: 500, bucket: "purchased", reason: "Compensación por falla", requestId: "a1",
  });
  assert.deepEqual(r.wallet, { planCredits: 4, rewardCredits: 0, purchasedCredits: 510, total: 514 });
  const entry = db.read("ai_ledger/admin_a1");
  assert.equal(entry.type, "ADMIN_ADJUST");
  assert.equal(entry.adminUid, "jefe");
  assert.equal(entry.reason, "Compensación por falla");
  assert.equal(entry.purchasedDelta, 500);
  // Los comprados sí pueden quedar negativos (recuperar fraude).
  const neg = await credits.adminAdjustCredits("jefe", { uid: UID, amount: -500, bucket: "purchased", reason: "Fraude detectado" });
  assert.equal(neg.wallet.purchasedCredits, 10);
});

test("adminGetCredits devuelve billetera y los movimientos más recientes primero", async () => {
  const { db, credits } = setup();
  db.store.set(`ai_wallets/${UID}`, { planCredits: 6, purchasedCredits: 30, planTier: "PRO_15", welcomeProClaimed: true });
  db.store.set("ai_ledger/a", { uid: UID, type: "PACK_PURCHASE", amount: 30, createdAt: 1 });
  db.store.set("ai_ledger/b", { uid: UID, type: "STUDIO_SPEND", amount: 3, createdAt: 2 });
  db.store.set("ai_ledger/c", { uid: "otro", type: "STUDIO_SPEND", amount: 3, createdAt: 3 });
  const r = await credits.adminGetCredits(UID);
  assert.equal(r.wallet.total, 36);
  assert.equal(r.wallet.planTier, "PRO_15");
  assert.equal(r.wallet.welcomeProClaimed, true);
  assert.deepEqual(r.ledger.map((e) => e.id), ["b", "a"]);
});

test("estadísticas: packs, regalos, fotos, anulaciones, costo e ingreso", async () => {
  const { db, credits } = setup();
  const t = T0 - 1000;
  const put = (id, e) => db.store.set(`ai_ledger/${id}`, { uid: UID, createdAt: t, ...e });
  put("p1", { type: "PACK_PURCHASE", amount: 90, productId: "ai_credits_90" });
  put("p2", { type: "PACK_PURCHASE", amount: 30, productId: "ai_credits_30" });
  put("p3", { type: "PACK_PURCHASE", amount: 30, productId: "ai_credits_30" });
  put("v1", { type: "PACK_VOIDED", amount: 30, productId: "ai_credits_30" });
  put("w1", { type: "WELCOME_GRANT", amount: 45 });
  put("m1", { type: "MONTHLY_PLAN_GRANT", amount: 6 });
  put("s1", { type: "STUDIO_SPEND", amount: 3 });
  put("s2", { type: "STUDIO_SPEND", amount: 3 });
  put("r1", { type: "STUDIO_REFUND", amount: 1 });
  put("viejo", { type: "PACK_PURCHASE", amount: 210, productId: "ai_credits_210", createdAt: T0 - 40 * 86_400_000 });
  db.store.set("ai_wallets/moroso", { planCredits: 0, purchasedCredits: -3 });
  db.store.set("ai_wallets/ok", { planCredits: 5, purchasedCredits: -2 });
  const st = await credits.adminStats({ fromDays: 30 });
  assert.equal(st.packsSold, 3);
  assert.equal(st.creditsSold, 150);
  assert.equal(st.packs.ai_credits_30.sold, 2);
  assert.equal(st.grossRevenuePen, 45);
  assert.deepEqual(st.voided, { count: 1, credits: 30, grossPen: 10 });
  assert.deepEqual(st.creditsGifted, { welcome: 45, monthly: 6, total: 51 });
  assert.equal(st.creditsSpent, 6);
  assert.equal(st.creditsRefunded, 1);
  assert.equal(st.photosGenerated, 5);
  assert.equal(st.generations, 2);
  assert.equal(st.vertexCostUsd, 0.168);
  assert.equal(st.usersWithNegativeBalance, 1);
  assert.equal(st.negativeBalanceUids[0].uid, "moroso");
  // Valor no permitido cae a 7 días.
  assert.equal((await credits.adminStats({ fromDays: 99 })).fromDays, 7);
});

test("cortesía con courtesy_ai_welcome tampoco acredita IA", async () => {
  const { credits } = setup();
  const base = { courtesy_plan_tier: "VIP_30", courtesy_expires_at: T0 + 86_400_000, courtesy_ai_welcome: true };
  const w = await credits.syncPlanCredits(UID, { userData: base });
  assert.equal(w.granted, false);
  assert.equal(w.wallet.planCredits, 0);
});

test("packs sin bono (Opción A): 30/90/210 exactos con cualquier plan", () => {
  assert.equal(resolveTrustedActiveTier(null, T0), "FREE");
  assert.equal(resolveTrustedActiveTier({ verified_plan_tier: "PRO_15", verified_plan_expires_at: T0 + 1000 }, T0), "PRO_15");
  assert.equal(resolveTrustedActiveTier({ verified_plan_tier: "PRO_15", verified_plan_expires_at: T0 - 1 }, T0), "FREE");
  assert.equal(resolveTrustedActiveTier({ courtesy_plan_tier: "VIP_30", courtesy_expires_at: T0 + 1000, verification_revoked: true }, T0), "FREE");
  assert.equal(
    resolveTrustedActiveTier(
      { verified_plan_tier: "PRO_15", verified_plan_expires_at: T0 + 1000, courtesy_plan_tier: "VIP_30", courtesy_expires_at: T0 + 1000 },
      T0
    ),
    "VIP_30"
  );

  assert.deepEqual(computePackCredits("ai_credits_30", 1, "FREE"), { baseCredits: 30, bonusPercent: 0, bonusCredits: 0, totalCredits: 30 });
  assert.deepEqual(computePackCredits("ai_credits_90", 1, "PRO_15"), { baseCredits: 90, bonusPercent: 0, bonusCredits: 0, totalCredits: 90 });
  assert.deepEqual(computePackCredits("ai_credits_210", 1, "VIP_30"), { baseCredits: 210, bonusPercent: 0, bonusCredits: 0, totalCredits: 210 });
  assert.deepEqual(computePackCredits("ai_credits_210", 1, "VIP"), { baseCredits: 210, bonusPercent: 0, bonusCredits: 0, totalCredits: 210 });
});

test("redeemPack acredita el pack exacto con cualquier plan y la anulación lo revierte", async () => {
  const { db, credits } = setup({
    play: { product: goodPurchase(), voided: [{ purchaseToken: "token-vipbonus11" }] },
  });
  db.store.set(`users/${UID}`, { verified_plan_tier: "PRO_15", verified_plan_expires_at: T0 + 86_400_000 });
  const proRes = await credits.redeemPack(UID, { purchaseToken: "token-probonus11", productId: "ai_credits_90" });
  assert.equal(proRes.credits, 90);
  assert.equal(proRes.bonusCredits, 0);
  assert.equal(proRes.bonusPercent, 0);
  assert.equal(proRes.wallet.purchasedCredits, 90);

  db.store.set(`users/${UID}`, { verified_plan_tier: "VIP_30", verified_plan_expires_at: T0 + 86_400_000 });
  const vipRes = await credits.redeemPack(UID, { purchaseToken: "token-vipbonus11", productId: "ai_credits_30" });
  assert.equal(vipRes.credits, 30);
  assert.equal(vipRes.bonusCredits, 0);
  assert.equal(vipRes.bonusPercent, 0);
  assert.equal(vipRes.wallet.purchasedCredits, 120);

  const voidRes = await credits.reconcileVoidedPurchases();
  assert.equal(voidRes.applied, 1);
  // Al anular el pack de 30 se descuentan los 30.
  assert.equal(db.read(`ai_wallets/${UID}`).purchasedCredits, 90);
});

test("compra de prueba de Play (purchaseType 0): sin créditos salvo SuperAdmin", async () => {
  const { isTestPurchase } = require("../aiCredits");
  assert.equal(isTestPurchase({}), false);
  assert.equal(isTestPurchase({ purchaseType: 0 }), true);
  assert.equal(isTestPurchase({ purchaseType: 1 }), false); // código promocional sí cuenta

  const normal = setup({ play: { product: goodPurchase(UID, { purchaseType: 0 }) } });
  await assert.rejects(
    normal.credits.redeemPack(UID, { purchaseToken: "token-testbuy11", productId: "ai_credits_30" }),
    (e) => e.code === "TEST_PURCHASE_NOT_ALLOWED"
  );
  assert.equal(normal.db.read(`ai_wallets/${UID}`), undefined);
  assert.equal(normal.calls.ack, 0);

  const adm = setup({ play: { product: goodPurchase(UID, { purchaseType: 0 }) } });
  await adm.db.collection("admins").doc(UID).set({ role: "SUPER_ADMIN" });
  const r = await adm.credits.redeemPack(UID, { purchaseToken: "token-testbuy22", productId: "ai_credits_30" });
  assert.equal(r.wallet.purchasedCredits, 30);
  assert.equal(adm.db.read(`ai_purchase_tokens/${sha256("token-testbuy22")}`).testPurchase, true);
});

test("suscripción de prueba (testPurchase) rechazada para no-admin; aceptada para SuperAdmin", async () => {
  const testSub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.TEST..0",
    lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
    externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
    testPurchase: {},
  };
  const normal = setup({ play: { sub: testSub } });
  await assert.rejects(
    normal.credits.syncPlanCredits(UID, { purchaseToken: "subtoken-test-0001" }),
    (e) => e.code === "TEST_PURCHASE_NOT_ALLOWED"
  );
  assert.equal(normal.db.read(`ai_wallets/${UID}`), undefined);

  const adm = setup({ play: { sub: testSub } });
  await adm.db.collection("admins").doc(UID).set({ role: "SUPER" });
  const ok = await adm.credits.syncPlanCredits(UID, { purchaseToken: "subtoken-test-0002" });
  assert.equal(ok.tier, "VIP_30");
  assert.equal(ok.wallet.planCredits, 45);
});

test("syncPlanCredits bloquea usuarios baneados o con verificación revocada (incluso con token Play)", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.BAN..0",
    lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
    externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
  };
  const banned = setup({ play: { sub } });
  banned.db.store.set(`users/${UID}`, { is_banned: true });
  const r1 = await banned.credits.syncPlanCredits(UID, { purchaseToken: "subtoken-ban-0001" });
  assert.equal(r1.granted, false);
  assert.equal(r1.blocked, true);
  assert.equal(banned.db.read(`users/${UID}`).verified_plan_tier, undefined);

  const revoked = setup({ play: { sub } });
  revoked.db.store.set(`users/${UID}`, { verification_revoked: true });
  const r2 = await revoked.credits.syncPlanCredits(UID, { purchaseToken: "subtoken-ban-0002" });
  assert.equal(r2.granted, false);
  assert.equal(r2.blocked, true);
});

test("reconcileVoidedPurchases revoca suscripciones anuladas (type: 1) y descuenta planCredits de Play", async () => {
  const sub = {
    subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
    latestOrderId: "GPA.SUBVOID..0",
    lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-12-31T00:00:00Z" }],
    externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
  };
  const subToken = "subtoken-void-9999";
  const { db, credits } = setup({ play: { sub, voided: [{ purchaseToken: subToken, orderId: "GPA.SUBVOID..0" }] } });
  await credits.syncPlanCredits(UID, { purchaseToken: subToken });
  assert.equal(db.read(`ai_wallets/${UID}`).planCredits, 45);
  assert.ok(db.read(`users/${UID}`).verified_plan_expires_at > T0);

  const rec = await credits.reconcileVoidedPurchases();
  assert.equal(rec.applied, 1);
  assert.equal(rec.appliedSubscriptions, 1);
  assert.equal(db.read(`ai_wallets/${UID}`).planCredits, 0);
  assert.ok(db.read(`users/${UID}`).verified_plan_expires_at <= T0);
  assert.equal(db.read(`ai_sub_tokens/${sha256(subToken)}`).voided, true);
  assert.equal(db.read(`ai_ledger/void_sub_${sha256(subToken)}`).type, "SUB_VOIDED");

  // Idempotente en segunda ejecución.
  const rec2 = await credits.reconcileVoidedPurchases();
  assert.equal(rec2.applied, 0);
});

test("adminAdjustCredits es idempotente cuando se repite requestId", async () => {
  const { db, credits } = setup();
  db.store.set(`ai_wallets/${UID}`, { planCredits: 0, purchasedCredits: 10 });
  const first = await credits.adminAdjustCredits("jefe", {
    uid: UID, amount: 20, bucket: "purchased", reason: "Compensación duplicada", requestId: "req-dup-1",
  });
  assert.equal(first.alreadyApplied, false);
  assert.equal(first.wallet.purchasedCredits, 30);
  const second = await credits.adminAdjustCredits("jefe", {
    uid: UID, amount: 20, bucket: "purchased", reason: "Compensación duplicada", requestId: "req-dup-1",
  });
  assert.equal(second.alreadyApplied, true);
  assert.equal(second.wallet.purchasedCredits, 30);
  assert.equal(db.read(`ai_wallets/${UID}`).purchasedCredits, 30);
});

test("5 planes Play Billing: mapeo de productIds, créditos IA mensuales y proyección de cuotas en users/{uid}", async () => {
  const cases = [
    { productId: "plan_basic_monthly", tier: "BASIC", credits: 15, storage: 150, colab: 0, sunat: 250 },
    { productId: "plan_pro_monthly", tier: "PRO", credits: 40, storage: 500, colab: 2, sunat: 500 },
    { productId: "plan_business_monthly", tier: "BUSINESS", credits: 100, storage: 1536, colab: 5, sunat: 1500 },
    { productId: "plan_vip_monthly", tier: "VIP", credits: 250, storage: 5120, colab: 15, sunat: 5000 },
  ];
  for (const c of cases) {
    const sub = {
      subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
      latestOrderId: `GPA.${c.tier}..0`,
      lineItems: [{ productId: c.productId, expiryTime: "2026-12-31T00:00:00Z" }],
      externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(UID) },
    };
    const { db, credits } = setup({ play: { sub } });
    const r = await credits.syncPlanCredits(UID, { purchaseToken: `subtoken-${c.tier}-123456` });
    assert.equal(r.tier, c.tier);
    assert.equal(r.wallet.planCredits, c.credits);
    const u = db.read(`users/${UID}`);
    assert.equal(u.verified_plan_tier, c.tier);
    assert.equal(u.storage_limit_mb, c.storage);
    assert.equal(u.max_collaborators, c.colab);
    assert.equal(u.sunat_quota_monthly, c.sunat);
  }
});

test("5 planes: subida en mismo ciclo (BASIC -> PRO -> BUSINESS -> VIP) y bonos de packs", () => {
  let wallet = { planTier: "BASIC", planCycleKey: "GPA.UP..0", planCredits: 15, welcomeBasicClaimed: true };
  const toPro = planCycleGrant(wallet, { tier: "PRO", cycleKey: "GPA.UP..0", allowWelcome: true });
  assert.equal(toPro.newPlanCredits, 40);
  wallet = { ...wallet, planTier: "PRO", planCredits: 40, welcomeProClaimed: true };
  const toBiz = planCycleGrant(wallet, { tier: "BUSINESS", cycleKey: "GPA.UP..0", allowWelcome: true });
  assert.equal(toBiz.newPlanCredits, 100);
  wallet = { ...wallet, planTier: "BUSINESS", planCredits: 100, welcomeBusinessClaimed: true };
  const toVip = planCycleGrant(wallet, { tier: "VIP", cycleKey: "GPA.UP..0", allowWelcome: true });
  assert.equal(toVip.newPlanCredits, 250);

  assert.equal(resolveTrustedActiveTier({ verified_plan_tier: "BASIC", verified_plan_expires_at: T0 + 1000 }, T0), "BASIC");
  assert.equal(resolveTrustedActiveTier({ verified_plan_tier: "VIP", verified_plan_expires_at: T0 + 1000 }, T0), "VIP");
  assert.equal(computePackCredits("ai_credits_90", 1, "PRO").bonusPercent, 0);
  assert.equal(computePackCredits("ai_credits_90", 1, "BUSINESS").bonusPercent, 0);
  assert.equal(computePackCredits("ai_credits_90", 1, "VIP").bonusPercent, 0);
});

test("Nexi: apagado por defecto; 1 crédito paga un bloque de tareas, idempotente y sin saldo falla", async () => {
  const { db, credits } = setup();
  const off = await credits.spendForNexi(UID, "nexiTask0000");
  assert.equal(off.code, "DISABLED");
  db.store.set("app_config/nexi_pricing", { enabled: true, tasksPerCredit: 3 });
  const none = await credits.spendForNexi(UID, "nexiTask0001");
  assert.equal(none.ok, false);
  assert.equal(none.code, "INSUFFICIENT_CREDITS");
  db.store.set(`ai_wallets/${UID}`, { planCredits: 1, purchasedCredits: 5 });
  const r = await credits.spendForNexi(UID, "nexiTask0002");
  assert.equal(r.ok, true);
  assert.equal(r.charged, 1);
  assert.equal(r.wallet.total, 5);
  assert.equal(r.wallet.planCredits, 0);
  const again = await credits.spendForNexi(UID, "nexiTask0002");
  assert.equal(again.alreadyCharged, true);
  // Las 2 tareas siguientes ya están pagadas; la 4.ª cobra otro crédito.
  assert.equal((await credits.spendForNexi(UID, "nexiTask0003")).charged, 0);
  assert.equal((await credits.spendForNexi(UID, "nexiTask0004")).charged, 0);
  const fourth = await credits.spendForNexi(UID, "nexiTask0005");
  assert.equal(fourth.charged, 1);
  assert.equal(fourth.wallet.total, 4);
  await assert.rejects(() => credits.spendForNexi(UID, "x"));
});

test("Nexi: tarifa saneada", () => {
  const { normalizeNexiPricing } = require("../aiCredits");
  assert.deepEqual(normalizeNexiPricing(null), { enabled: false, tasksPerCredit: 5, dailyPaidTasks: 150 });
  assert.deepEqual(normalizeNexiPricing({ enabled: "true", tasksPerCredit: 0, dailyPaidTasks: 9999 }), { enabled: false, tasksPerCredit: 1, dailyPaidTasks: 500 });
});
