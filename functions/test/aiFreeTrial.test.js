const test = require("node:test");
const assert = require("node:assert/strict");
const { createAiFreeTrial, FREE_TRIAL_CREDITS } = require("../aiFreeTrial");

/** Firestore mínimo en memoria con transacciones secuenciales. */
function fakeDb(initial = {}) {
  const store = new Map(Object.entries(initial));
  const ref = (path) => ({ path });
  const db = {
    store,
    collection: (c) => ({ doc: (id) => ref(`${c}/${id}`) }),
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
  const db = fakeDb({ "users/u1": {}, "ai_wallets/u1": { planCredits: 2, rewardCredits: 1, purchasedCredits: 0 } });
  const svc = createAiFreeTrial({ db, now: () => 1000 });
  const first = await svc.claim("u1");
  assert.equal(first.status, "GRANTED");
  assert.equal(first.credits, FREE_TRIAL_CREDITS);
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, 4);
  assert.equal(db.store.get("ai_wallets/u1").planCredits, 2);
  assert.equal((await svc.claim("u1")).status, "ALREADY_CLAIMED");
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, 4);
});

test("la bitácora bloquea aunque se borre la billetera", async () => {
  const db = fakeDb({ "users/u1": {}, "ai_ledger/trial_u1": { type: "FREE_TRIAL" } });
  const svc = createAiFreeTrial({ db });
  assert.equal((await svc.claim("u1")).status, "ALREADY_CLAIMED");
  assert.equal(db.store.get("ai_wallets/u1").freeTrialClaimed, true);
  assert.equal(db.store.get("ai_wallets/u1").rewardCredits, undefined);
});

test("cuentas suspendidas o inexistentes no reciben", async () => {
  const db = fakeDb({ "users/b": { is_banned: true } });
  const svc = createAiFreeTrial({ db });
  assert.equal((await svc.claim("b")).status, "USER_INACTIVE");
  assert.equal((await svc.claim("nadie")).status, "UNKNOWN_USER");
  assert.equal((await svc.claim("")).status, "UNAUTHENTICATED");
});
