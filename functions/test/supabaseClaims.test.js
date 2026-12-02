// Ejecutar: node --test functions/test/supabaseClaims.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const sc = require("../supabaseClaims");

function fakeAuth(users) {
  const calls = [];
  return {
    calls,
    async getUser(uid) {
      if (!users[uid]) throw new Error("auth/user-not-found");
      return users[uid];
    },
    async setCustomUserClaims(uid, claims) {
      calls.push([uid, claims]);
      users[uid].customClaims = claims;
    },
  };
}

test("mergeRoleClaim conserva los claims existentes y no cambia si ya está", () => {
  assert.deepEqual(sc.mergeRoleClaim({ admin: true }), { admin: true, role: "authenticated" });
  assert.deepEqual(sc.mergeRoleClaim(undefined), { role: "authenticated" });
  assert.equal(sc.mergeRoleClaim({ role: "authenticated", x: 1 }), null);
});

test("ensureRoleClaim: cuenta con correo recibe el rol una sola vez", async () => {
  const auth = fakeAuth({ u1: { uid: "u1", email: "a@x.com", providerData: [{ providerId: "password" }], customClaims: { stores: ["o1"] } } });
  const token = { uid: "u1", firebase: { sign_in_provider: "password" } };
  assert.deepEqual(await sc.ensureRoleClaim(auth, "u1", token), { changed: true });
  assert.deepEqual(auth.calls[0], ["u1", { stores: ["o1"], role: "authenticated" }]);
  assert.deepEqual(await sc.ensureRoleClaim(auth, "u1", token), { changed: false });
  assert.equal(auth.calls.length, 1);
});

test("ensureRoleClaim: invitados anónimos no reciben el rol", async () => {
  const auth = fakeAuth({ g1: { uid: "g1", providerData: [] } });
  const r1 = await sc.ensureRoleClaim(auth, "g1", { firebase: { sign_in_provider: "anonymous" } });
  assert.equal(r1.reason, "ANONYMOUS");
  // Aunque el token no lo diga, una cuenta sin proveedor ni correo/teléfono tampoco.
  const r2 = await sc.ensureRoleClaim(auth, "g1", { firebase: { sign_in_provider: "custom" } });
  assert.equal(r2.reason, "ANONYMOUS");
  assert.equal(auth.calls.length, 0);
  assert.equal((await sc.ensureRoleClaim(auth, "", {})).reason, "UNAUTHENTICATED");
});

test("runBackfillRoleClaims: dryRun no escribe; real pone el rol a las cuentas con proveedor y pagina", async () => {
  const users = {
    a: { uid: "a", email: "a@x.com", providerData: [{}], customClaims: { stores: ["o"] } },
    b: { uid: "b", providerData: [], customClaims: null }, // anónima
    c: { uid: "c", phoneNumber: "+51", providerData: [], customClaims: { role: "authenticated" } },
  };
  const auth = fakeAuth(users);
  const ids = Object.keys(users);
  auth.listUsers = async (max, token) => {
    const start = token ? Number(token) : 0;
    const slice = ids.slice(start, start + max).map((id) => users[id]);
    return { users: slice, pageToken: start + max < ids.length ? String(start + max) : undefined };
  };
  const dry = await sc.runBackfillRoleClaims({ auth, maxResults: 2 });
  assert.equal(dry.updated, 1);
  assert.equal(dry.anonymous, 1);
  assert.equal(dry.nextPageToken, "2");
  assert.equal(auth.calls.length, 0);

  const p1 = await sc.runBackfillRoleClaims({ auth, dryRun: false, maxResults: 2 });
  const p2 = await sc.runBackfillRoleClaims({ auth, dryRun: false, maxResults: 2, pageToken: p1.nextPageToken });
  assert.equal(p2.done, true);
  assert.equal(p2.alreadyOk, 1);
  assert.deepEqual(users.a.customClaims, { stores: ["o"], role: "authenticated" });
  assert.equal(users.b.customClaims, null);
});
