// Ejecutar: node --test functions/test/httpGuards.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const g = require("../httpGuards");

const req = (headers = {}) => ({ headers });

function fakeAuth(behavior) {
  const calls = [];
  return {
    calls,
    async verifyIdToken(token, checkRevoked) {
      calls.push([token, checkRevoked]);
      if (behavior === "ok") return { uid: "u1" };
      const err = new Error("x");
      err.code = behavior;
      throw err;
    },
  };
}

test("verifyBearerToken pide checkRevoked=true y distingue sesión revocada", async () => {
  const ok = fakeAuth("ok");
  const r = await g.verifyBearerToken(ok, req({ authorization: "Bearer abc" }));
  assert.deepEqual(r, { ok: true, decoded: { uid: "u1" } });
  assert.deepEqual(ok.calls, [["abc", true]]);

  assert.equal((await g.verifyBearerToken(fakeAuth("auth/id-token-revoked"), req({ authorization: "Bearer a" }))).code, "SESSION_REVOKED");
  assert.equal((await g.verifyBearerToken(fakeAuth("auth/user-disabled"), req({ authorization: "Bearer a" }))).code, "SESSION_REVOKED");
  assert.equal((await g.verifyBearerToken(fakeAuth("auth/argument-error"), req({ authorization: "Bearer a" }))).code, "INVALID_TOKEN");
  const none = fakeAuth("ok");
  assert.equal((await g.verifyBearerToken(none, req({}))).code, "NO_TOKEN");
  assert.equal(none.calls.length, 0);
});

test("App Check apagado por defecto: deja pasar sin cabecera o con token inválido", async () => {
  assert.equal(g.isAppCheckEnforced({}), false);
  assert.equal(g.isAppCheckEnforced({ NEXUR_ENFORCE_APP_CHECK: "TRUE" }), true);
  const bad = { verifyToken: async () => { throw new Error("bad"); } };
  assert.deepEqual(await g.checkAppCheck(req({}), { appCheck: bad, enforced: false }), { ok: true, verified: false, reason: "MISSING" });
  assert.deepEqual(
    await g.checkAppCheck(req({ "x-firebase-appcheck": "t" }), { appCheck: bad, enforced: false }),
    { ok: false, verified: false, reason: "INVALID" }
  );
});

test("App Check encendido: exige token válido", async () => {
  const good = { verifyToken: async () => ({ appId: "a" }) };
  const bad = { verifyToken: async () => { throw new Error("bad"); } };
  assert.equal((await g.checkAppCheck(req({}), { appCheck: good, enforced: true })).ok, false);
  assert.equal((await g.checkAppCheck(req({ "x-firebase-appcheck": "t" }), { appCheck: bad, enforced: true })).ok, false);
  assert.deepEqual(await g.checkAppCheck(req({ "x-firebase-appcheck": "t" }), { appCheck: good, enforced: true }), { ok: true, verified: true });
});
