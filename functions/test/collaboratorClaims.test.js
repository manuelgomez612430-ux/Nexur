// Ejecutar: node --test functions/test/collaboratorClaims.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const cc = require("../collaboratorClaims");

function fakeAuth(users) {
  const calls = [];
  const list = Object.values(users);
  return {
    calls,
    async getUserByEmail(email) {
      const u = list.find((x) => x.email === email);
      if (!u) {
        const err = new Error("not found");
        err.code = "auth/user-not-found";
        throw err;
      }
      return u;
    },
    async setCustomUserClaims(uid, claims) {
      calls.push([uid, claims]);
      users[uid].customClaims = claims;
    },
    async listUsers() {
      return { users: list, pageToken: undefined };
    },
  };
}

function fakeDb(docs) {
  return {
    collectionGroup(name) {
      assert.equal(name, "collaborators");
      return {
        async get() {
          return {
            docs: Object.entries(docs).map(([path, data]) => ({ ref: { path }, data: () => data })),
          };
        },
      };
    },
  };
}

test("isActiveCollaboratorDoc: activo por defecto, revocado no", () => {
  assert.equal(cc.isActiveCollaboratorDoc({}), true);
  assert.equal(cc.isActiveCollaboratorDoc({ status: "active" }), true);
  assert.equal(cc.isActiveCollaboratorDoc({ status: "REVOKED" }), false);
  assert.equal(cc.isActiveCollaboratorDoc({ status: "suspended" }), false);
  assert.equal(cc.isActiveCollaboratorDoc(null), false);
});

test("buildClaimsWithStores conserva claims, pone role y quita stores vacío", () => {
  assert.deepEqual(cc.buildClaimsWithStores({ admin: true }, ["b", "a", "a"]), { admin: true, role: "authenticated", stores: ["a", "b"] });
  assert.deepEqual(cc.buildClaimsWithStores({ role: "authenticated", stores: ["a"], x: 1 }, []), { role: "authenticated", x: 1 });
  assert.equal(cc.buildClaimsWithStores({ role: "authenticated", stores: ["a", "b"] }, ["b", "a"]), null);
  const many = Array.from({ length: 40 }, (_, i) => `owner${String(i).padStart(2, "0")}`);
  assert.equal(cc.buildClaimsWithStores({}, many).stores.length, cc.MAX_STORES);
});

test("syncCollaboratorClaim: agrega al activo verificado y quita al revocar", async () => {
  const users = { c1: { uid: "c1", email: "col@x.com", emailVerified: true, customClaims: { role: "authenticated" } } };
  const auth = fakeAuth(users);
  let r = await cc.syncCollaboratorClaim({ auth, ownerUid: "owner1", email: "COL@x.com", afterData: { status: "ACTIVE" } });
  assert.equal(r.changed, true);
  assert.deepEqual(users.c1.customClaims, { role: "authenticated", stores: ["owner1"] });

  r = await cc.syncCollaboratorClaim({ auth, ownerUid: "owner1", email: "col@x.com", afterData: { status: "ACTIVE" } });
  assert.equal(r.changed, false);

  r = await cc.syncCollaboratorClaim({ auth, ownerUid: "owner1", email: "col@x.com", afterData: { status: "REVOKED" } });
  assert.equal(r.changed, true);
  assert.deepEqual(users.c1.customClaims, { role: "authenticated" });

  // Documento borrado (afterData null) también quita
  await cc.syncCollaboratorClaim({ auth, ownerUid: "owner2", email: "col@x.com", afterData: { status: "ACTIVE" } });
  await cc.syncCollaboratorClaim({ auth, ownerUid: "owner2", email: "col@x.com", afterData: null });
  assert.deepEqual(users.c1.customClaims, { role: "authenticated" });
});

test("syncCollaboratorClaim: email sin verificar no recibe acceso", async () => {
  const users = { c1: { uid: "c1", email: "col@x.com", emailVerified: false, customClaims: {} } };
  const auth = fakeAuth(users);
  const r = await cc.syncCollaboratorClaim({ auth, ownerUid: "owner1", email: "col@x.com", afterData: { status: "ACTIVE" } });
  assert.equal(users.c1.customClaims.stores, undefined);
  assert.equal(r.reason, "EMAIL_NOT_VERIFIED");
});

test("syncCollaboratorClaim: email sin cuenta no falla", async () => {
  const auth = fakeAuth({});
  const r = await cc.syncCollaboratorClaim({ auth, ownerUid: "o", email: "nadie@x.com", afterData: {} });
  assert.deepEqual(r, { changed: false, reason: "USER_NOT_FOUND" });
});

test("runBackfillCollaboratorStores: recalcula desde la fuente y limpia sobrantes", async () => {
  const users = {
    c1: { uid: "c1", email: "a@x.com", emailVerified: true, customClaims: { admin: true } },
    c2: { uid: "c2", email: "b@x.com", emailVerified: false, customClaims: {} },
    c3: { uid: "c3", email: "c@x.com", emailVerified: true, customClaims: { role: "authenticated", stores: ["viejo"] } },
  };
  const db = fakeDb({
    "users/o1/collaborators/a@x.com": { email: "a@x.com", status: "ACTIVE" },
    "users/o2/collaborators/a@x.com": { status: "ACTIVE" },
    "users/o3/collaborators/a@x.com": { status: "REVOKED" },
    "users/o1/collaborators/b@x.com": { status: "ACTIVE" },
    "users/o1/collaborators/zz@x.com": { status: "ACTIVE" },
  });

  const auth = fakeAuth(users);
  const dry = await cc.runBackfillCollaboratorStores({ auth, db, dryRun: true });
  assert.equal(auth.calls.length, 0);
  assert.equal(dry.updated, 1);
  assert.equal(dry.cleared, 1);
  assert.equal(dry.notFound, 1);
  assert.equal(dry.notVerified, 1);

  const real = await cc.runBackfillCollaboratorStores({ auth, db, dryRun: false });
  assert.equal(real.dryRun, false);
  assert.deepEqual(users.c1.customClaims, { admin: true, role: "authenticated", stores: ["o1", "o2"] });
  assert.equal(users.c2.customClaims.stores, undefined);
  assert.deepEqual(users.c3.customClaims, { role: "authenticated" });
});
