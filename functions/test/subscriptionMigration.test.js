// Ejecutar: node --test functions/test/subscriptionMigration.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const { runMigrateSubscriptions } = require("../subscriptionMigration");
const { sha256 } = require("../aiCredits");

const DELETE = Symbol("delete");
const T0 = Date.parse("2026-12-01T12:00:00Z");

/** Firestore mínimo en memoria con get/set(merge)/update(FieldValue.delete). */
function fakeDb() {
  const store = new Map();
  const ref = (path) => ({
    path,
    get: async () => {
      const d = store.get(path);
      return { exists: d !== undefined, data: () => (d === undefined ? undefined : { ...d }) };
    },
    set: async (data, opts) => {
      const prev = store.get(path);
      store.set(path, opts && opts.merge && prev ? { ...prev, ...data } : { ...data });
    },
    update: async (data) => {
      const next = { ...(store.get(path) || {}) };
      for (const [k, v] of Object.entries(data)) {
        if (v === DELETE) delete next[k];
        else next[k] = v;
      }
      store.set(path, next);
    },
  });
  return {
    store,
    collection: (c) => ({ doc: (id) => ref(`${c}/${id}`) }),
    doc: (p) => ref(p),
    read: (p) => store.get(p),
  };
}

const activeSub = (productId, uid, extra = {}) => ({
  subscriptionState: "SUBSCRIPTION_STATE_ACTIVE",
  latestOrderId: "GPA.1",
  lineItems: [{ productId, expiryTime: "2026-12-31T00:00:00Z" }],
  ...(uid ? { externalAccountIdentifiers: { obfuscatedExternalAccountId: sha256(uid) } } : {}),
  ...extra,
});

/** Siembra documentos con purchase_token y devuelve las entradas como las leería la migración. */
function seed(db, docs) {
  const entries = [];
  for (const [path, token] of docs) {
    db.store.set(path, { purchase_token: token, subscription_status: "ACTIVE" });
    entries.push({ uid: path.split("/")[1], ref: db.doc(path), path, token });
  }
  return entries;
}

function play(map) {
  const calls = [];
  return {
    calls,
    async getSubscriptionV2(pkg, token) {
      calls.push(token);
      const r = map[token];
      if (r instanceof Error) throw r;
      if (!r) throw Object.assign(new Error("not found"), { status: 404 });
      return r;
    },
  };
}

test("dryRun (por defecto) no escribe nada y reporta lo que haría", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/ana", "tok-ana-1234567"],
    ["users/ana/settings/HOTEL", "tok-ana-1234567"],
  ]);
  const before = JSON.stringify([...db.store]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({ "tok-ana-1234567": activeSub("business_vip_monthly", "ana") }),
  });
  assert.equal(r.dryRun, true);
  assert.equal(r.linkedCount, 1);
  assert.equal(r.toDelete, 2);
  assert.equal(r.deleted, 0);
  assert.equal(JSON.stringify([...db.store]), before);
});

test("vincula token válido de un solo uid, crea la reclamación y borra purchase_token en todos los docs", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/ana", "tok-ana-1234567"],
    ["users/ana/settings/PRODUCTS", "tok-ana-1234567"],
    ["users/beto", "tok-beto-legacy"], // sin id ofuscado (compras antiguas): se acepta
  ]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({
      "tok-ana-1234567": activeSub("business_vip_monthly", "ana"),
      "tok-beto-legacy": activeSub("verified_store_monthly", null),
    }),
  });
  assert.equal(r.linkedCount, 2);
  assert.equal(r.deleted, 3);
  assert.equal(db.read("users/ana").verified_plan_tier, "VIP_30");
  assert.equal(db.read("users/ana").verified_plan_expires_at, Date.parse("2026-12-31T00:00:00Z"));
  assert.equal(db.read("users/beto").verified_plan_tier, "PRO_15");
  assert.equal(db.read(`ai_sub_tokens/${sha256("tok-ana-1234567")}`).uid, "ana");
  assert.equal(db.read(`ai_sub_tokens/${sha256("tok-beto-legacy")}`).uid, "beto");
  for (const p of ["users/ana", "users/ana/settings/PRODUCTS", "users/beto"]) {
    assert.equal("purchase_token" in db.read(p), false, p);
  }
  // El resto del documento sigue igual.
  assert.equal(db.read("users/ana").subscription_status, "ACTIVE");
});

test("mismo token en varias cuentas: no se vincula a nadie y se reporta como conflicto", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/ana", "tok-compartido-1"],
    ["users/copion", "tok-compartido-1"],
  ]);
  const p = play({ "tok-compartido-1": activeSub("business_vip_monthly", null) });
  const r = await runMigrateSubscriptions({ db, entries, dryRun: false, now: () => T0, deleteField: () => DELETE, playClient: p });
  assert.equal(r.conflictsCount, 1);
  assert.deepEqual(r.conflicts[0].uids, ["ana", "copion"]);
  assert.equal(r.linkedCount, 0);
  assert.equal(p.calls.length, 0); // ni siquiera se consulta Play
  assert.equal(db.read("users/ana").verified_plan_tier, undefined);
  assert.equal(db.read("users/copion").verified_plan_tier, undefined);
  assert.equal(db.read(`ai_sub_tokens/${sha256("tok-compartido-1")}`), undefined);
  // El token se borra igual de los documentos públicos.
  assert.equal(r.deleted, 2);
  assert.equal("purchase_token" in db.read("users/copion"), false);
});

test("token ya reclamado por otra cuenta: conflicto, sin tocar la reclamación existente", async () => {
  const db = fakeDb();
  const entries = seed(db, [["users/copion", "tok-de-ana-999"]]);
  await db.collection("ai_sub_tokens").doc(sha256("tok-de-ana-999")).set({ uid: "ana" });
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({ "tok-de-ana-999": activeSub("business_vip_monthly", null) }),
  });
  assert.equal(r.conflictsCount, 1);
  assert.equal(r.conflicts[0].reason, "YA_RECLAMADO_POR_OTRA_CUENTA");
  assert.equal(db.read(`ai_sub_tokens/${sha256("tok-de-ana-999")}`).uid, "ana");
  assert.equal(db.read("users/copion").verified_plan_tier, undefined);
});

test("inválidos: Play no lo reconoce, id ofuscado ajeno o producto que no es plan", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/a", "tok-desconocido-1"],
    ["users/b", "tok-ajeno-123456"],
    ["users/c", "tok-otro-prod-12"],
  ]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({
      "tok-ajeno-123456": activeSub("business_vip_monthly", "otra_cuenta"),
      "tok-otro-prod-12": activeSub("producto_raro", "c"),
    }),
  });
  assert.equal(r.invalidCount, 3);
  assert.deepEqual(r.invalid.map((i) => i.reason).sort(), [
    "ID_OFUSCADO_DE_OTRA_CUENTA",
    "PLAY_NO_RECONOCE_EL_TOKEN",
    "PRODUCTO_NO_ES_UN_PLAN",
  ]);
  assert.equal(r.linkedCount, 0);
  assert.equal(r.deleted, 3);
  assert.equal(db.read("users/b").verified_plan_tier, undefined);
});

test("error temporal de Play: se reporta y NO se borra ese token (para reintentar)", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/a", "tok-temporal-123"],
    ["users/b", "tok-bueno-123456"],
  ]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({
      "tok-temporal-123": Object.assign(new Error("boom"), { status: 503 }),
      "tok-bueno-123456": activeSub("verified_store_monthly", "b"),
    }),
  });
  assert.equal(r.errorsCount, 1);
  assert.equal(r.deleted, 1);
  assert.equal(db.read("users/a").purchase_token, "tok-temporal-123");
  assert.equal("purchase_token" in db.read("users/b"), false);
});

test("sin permisos en Play (403) se detiene sin escribir", async () => {
  const db = fakeDb();
  const entries = seed(db, [["users/a", "tok-sin-permiso1"]]);
  await assert.rejects(
    runMigrateSubscriptions({
      db,
      entries,
      dryRun: false,
      now: () => T0,
      deleteField: () => DELETE,
      playClient: play({ "tok-sin-permiso1": Object.assign(new Error("x"), { status: 403 }) }),
    }),
    (e) => e.code === "PLAY_API_NOT_CONFIGURED"
  );
  assert.equal(db.read("users/a").purchase_token, "tok-sin-permiso1");
});

test("suscripción vencida: se vincula pero el plan no queda vigente; con dos tokens gana el vigente", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/a", "tok-vencido-1234"],
    ["users/a/settings/HOTEL", "tok-vigente-1234"],
  ]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({
      "tok-vencido-1234": {
        subscriptionState: "SUBSCRIPTION_STATE_EXPIRED",
        lineItems: [{ productId: "business_vip_monthly", expiryTime: "2026-11-01T00:00:00Z" }],
      },
      "tok-vigente-1234": activeSub("verified_store_monthly", "a"),
    }),
  });
  assert.equal(r.linkedCount, 2);
  assert.equal(db.read("users/a").verified_plan_tier, "PRO_15");
  assert.ok(db.read("users/a").verified_plan_expires_at > T0);
});

/** Doble con paginación de users y getAll, como lo usa collectTokenEntries en producción. */
function pagedDb(docs) {
  const store = new Map(Object.entries(docs));
  const ref = (path) => ({
    path,
    id: path.split("/").pop(),
    collection: (c) => ({ doc: (id) => ref(`${path}/${c}/${id}`) }),
    get: async () => snap(path),
    update: async () => {},
    set: async () => {},
  });
  const snap = (path) => ({ exists: store.has(path), ref: ref(path), data: () => store.get(path) });
  const users = (after = null, max = Infinity) => ({
    orderBy: () => users(after, max),
    limit: (n) => users(after, n),
    startAfter: (d) => users(d.id, max),
    get: async () => {
      const ids = [...store.keys()].filter((p) => /^users\/[^/]+$/.test(p)).map((p) => p.slice(6)).sort();
      const list = ids.filter((id) => after === null || id > after).slice(0, max);
      const pageDocs = list.map((id) => ({ id, ref: ref(`users/${id}`), data: () => store.get(`users/${id}`) }));
      return { docs: pageDocs, empty: pageDocs.length === 0 };
    },
  });
  return {
    collection: (c) => (c === "users" ? users() : { doc: (id) => ref(`${c}/${id}`) }),
    getAll: async (...refs) => refs.map((r) => snap(r.path)),
  };
}

test("collectTokenEntries: recorre todas las páginas, users y settings, y cuenta ACTIVE sin token", async () => {
  const { collectTokenEntries } = require("../subscriptionMigration");
  const db = pagedDb({
    "users/a": { purchase_token: "tok-a" },
    "users/b": { subscription_status: "ACTIVE", subscription_tier: "VIP_30" },
    "users/c": { subscription_status: "ACTIVE" },
    "users/c/settings/HOTEL": { purchase_token: "tok-c" },
    "users/d": { name: "sin plan" },
    "users/e": { subscription_status: "active" },
  });
  const stats = {};
  const entries = await collectTokenEntries(db, { pageSize: 2, stats });
  assert.deepEqual(entries.map((e) => e.path).sort(), ["users/a", "users/c/settings/HOTEL"]);
  assert.equal(stats.usersScanned, 5);
  assert.equal(stats.settingsDocsScanned, 1);
  // c tiene token en settings: no cuenta como "ACTIVE sin token".
  assert.deepEqual(stats.activeWithoutToken.sort(), ["b", "e"]);
});

test("migración soporta los 4 nuevos productIds y proyecta cuotas en users/{uid}", async () => {
  const db = fakeDb();
  const entries = seed(db, [
    ["users/vipUser", "tok-vip-new-123456"],
    ["users/bizUser", "tok-biz-new-123456"],
  ]);
  const r = await runMigrateSubscriptions({
    db,
    entries,
    dryRun: false,
    now: () => T0,
    deleteField: () => DELETE,
    playClient: play({
      "tok-vip-new-123456": activeSub("plan_vip_monthly", "vipUser"),
      "tok-biz-new-123456": activeSub("plan_business_monthly", "bizUser"),
    }),
  });
  assert.equal(r.linkedCount, 2);
  assert.equal(db.read("users/vipUser").verified_plan_tier, "VIP");
  assert.equal(db.read("users/vipUser").storage_limit_mb, 5120);
  assert.equal(db.read("users/vipUser").max_collaborators, 15);
  assert.equal(db.read("users/vipUser").sunat_quota_monthly, 5000);
  assert.equal(db.read("users/bizUser").verified_plan_tier, "BUSINESS");
  assert.equal(db.read("users/bizUser").storage_limit_mb, 1536);
  assert.equal(db.read("users/bizUser").max_collaborators, 5);
  assert.equal(db.read("users/bizUser").sunat_quota_monthly, 1500);
});
