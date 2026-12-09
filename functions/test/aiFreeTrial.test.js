const test = require("node:test");
const assert = require("node:assert/strict");
const { createAiFreeTrial, FREE_TRIAL_CREDITS } = require("../aiFreeTrial");

/** Firestore mínimo en memoria con transacciones secuenciales. */
function fakeDb(initial = {}) {
  const store = new Map(Object.entries(initial));
  const ref = (path) => ({ path });
  const coll = (prefix) => ({
    doc: (id) => ({
      ...ref(`${prefix}/${id}`),
      get: async () => ({ exists: store.has(`${prefix}/${id}`), data: () => store.get(`${prefix}/${id}`) }),
      collection: (sub) => coll(`${prefix}/${id}/${sub}`),
    }),
    limit: () => ({
      get: async () => ({ empty: ![...store.keys()].some((k) => k.startsWith(prefix + "/") && k.split("/").length === prefix.split("/").length + 1) }),
    }),
  });
  const db = {
    store,
    collection: (c) => coll(c),
    async runTransaction(fn) {
      const writes = [];
      const tx = {
        get: async (r) => ({ exists: store.has(r.path), data: () => store.get(r.path) }),
        set: (r, data, opts) => writes.push(() => store.set(r.path, opts?.merge ? { ...(store.get(r.path) || {}), ...data } : data)),
        create: (r, data) => writes.push(() => {
          if (store.has(r.path)) throw new Error("ALREADY_EXISTS");
          store.set(r.path, data);
        }),
      };
      const out = await fn(tx);
      writes.forEach((w) => w());
      return out;
    },
  };
  return db;
}

test("regala 3 créditos una sola vez", async () => {
  const db = fakeDb({ "users/u1": { business_type: "PRODUCTS" }, "ai_wallets/u1": { planCredits: 2, rewardCredits: 1, purchasedCredits: 0 } });
  const svc = createAiFreeTrial({ db, now: () => 1000 });
  const first = await svc.claim("u1");
  assert.equal(first.status, "GRANTED");
  assert.equal(first.credits, FREE_TRIAL_CREDITS);
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, 4);
  assert.equal(db.store.get("ai_wallets/u1").planCredits, 2);
  assert.equal(db.store.get("ai_ledger/trial_u1").reason, "free_trial");
  assert.equal((await svc.claim("u1")).status, "ALREADY_CLAIMED");
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, 4);
});

test("dos taps simultáneos solo regalan una vez", async () => {
  const db = fakeDb({ "users/u1": { business_type: "PRODUCTS" } });
  const svc = createAiFreeTrial({ db });
  const out = await Promise.allSettled([svc.claim("u1"), svc.claim("u1")]);
  const granted = out.filter((r) => r.status === "fulfilled" && r.value.status === "GRANTED").length;
  assert.equal(granted, 1);
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, FREE_TRIAL_CREDITS);
});

test("sin negocio creado no hay prueba; con settings sí", async () => {
  const db = fakeDb({ "users/c": {}, "users/s": {}, "users/s/settings/PRODUCTS": { business_type: "PRODUCTS" } });
  const svc = createAiFreeTrial({ db });
  assert.equal((await svc.claim("c")).status, "NO_BUSINESS");
  assert.equal(db.store.has("ai_ledger/trial_c"), false);
  assert.equal((await svc.claim("s")).status, "GRANTED");
});

test("la bitácora bloquea aunque se borre la billetera", async () => {
  const db = fakeDb({ "users/u1": { business_type: "HOTEL" }, "ai_ledger/trial_u1": { type: "FREE_TRIAL" } });
  const svc = createAiFreeTrial({ db });
  assert.equal((await svc.claim("u1")).status, "ALREADY_CLAIMED");
  assert.equal(db.store.get("ai_wallets/u1").freeTrialClaimed, true);
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, undefined);
});

test("cuentas suspendidas o inexistentes no reciben", async () => {
  const db = fakeDb({ "users/b": { is_banned: true, business_type: "PRODUCTS" } });
  const svc = createAiFreeTrial({ db });
  assert.equal((await svc.claim("b")).status, "USER_INACTIVE");
  assert.equal((await svc.claim("nadie")).status, "UNKNOWN_USER");
  assert.equal((await svc.claim("")).status, "UNAUTHENTICATED");
});
