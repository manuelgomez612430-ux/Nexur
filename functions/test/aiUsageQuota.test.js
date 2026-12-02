// Ejecutar: node --test functions/test/aiUsageQuota.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const { consumeDailyQuota, isAnonymousToken, NEXI_PROXY_DAILY_LIMIT } = require("../aiUsageQuota");

function fakeDb() {
  const store = new Map();
  return {
    store,
    collection: (c) => ({ doc: (id) => ({ path: `${c}/${id}` }) }),
    async runTransaction(fn) {
      const pending = [];
      const out = await fn({
        get: async (r) => ({ exists: store.has(r.path), data: () => store.get(r.path) }),
        set: (r, d) => pending.push([r.path, d]),
      });
      for (const [p, d] of pending) store.set(p, { ...(store.get(p) || {}), ...d });
      return out;
    },
  };
}

test("tope diario de Nexi: 200 por defecto, se corta en el límite y reinicia al día siguiente", async () => {
  assert.equal(NEXI_PROXY_DAILY_LIMIT, 200);
  const db = fakeDb();
  const now = Date.parse("2026-12-02T10:00:00Z");
  for (let i = 1; i <= 3; i++) {
    const r = await consumeDailyQuota(db, { uid: "u", feature: "nexiProxy", limit: 3, now });
    assert.deepEqual(r, { allowed: true, used: i, limit: 3 });
  }
  const blocked = await consumeDailyQuota(db, { uid: "u", feature: "nexiProxy", limit: 3, now });
  assert.equal(blocked.allowed, false);
  assert.equal(db.store.get("ai_usage/u_nexiProxy_2026-12-02").count, 3);
  const tomorrow = await consumeDailyQuota(db, { uid: "u", feature: "nexiProxy", limit: 3, now: now + 86_400_000 });
  assert.equal(tomorrow.allowed, true);
  // Otro usuario tiene su propio contador.
  assert.equal((await consumeDailyQuota(db, { uid: "v", feature: "nexiProxy", limit: 3, now })).used, 1);
});

test("isAnonymousToken detecta sesiones de invitado", () => {
  assert.equal(isAnonymousToken({ firebase: { sign_in_provider: "anonymous" } }), true);
  assert.equal(isAnonymousToken({ firebase: { sign_in_provider: "google.com" } }), false);
  assert.equal(isAnonymousToken({ firebase: { sign_in_provider: "password" } }), false);
  assert.equal(isAnonymousToken({}), false);
});
