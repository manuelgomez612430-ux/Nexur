// Ejecutar: node --test functions/test/accountSwitch.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  createAccountSwitchApi,
  evaluateKey,
  hashSecret,
  sameHash,
  MAX_KEYS_PER_USER,
  UNUSED_KEY_TTL_MS,
} = require("../accountSwitch");

/** Firestore mínimo en memoria: solo lo que usa accountSwitch.js. */
function fakeDb() {
  const store = new Map();
  const ref = (id) => ({
    id,
    async get() {
      const data = store.get(id);
      return {
        exists: data !== undefined,
        ref: ref(id),
        data: () => (data ? { ...data } : undefined),
        get: (k) => (data ? data[k] : undefined),
      };
    },
    async set(d) { store.set(id, { ...d }); },
    async update(d) { store.set(id, { ...store.get(id), ...d }); },
    async delete() { store.delete(id); },
  });
  return {
    store,
    collection: () => ({
      doc: (id) => ref(id),
      where: (field, _op, value) => ({
        async get() {
          const docs = [...store.entries()]
            .filter(([, d]) => d[field] === value)
            .map(([id, d]) => ({ id, ref: ref(id), get: (k) => d[k], data: () => ({ ...d }) }));
          return { size: docs.length, docs };
        },
      }),
    }),
  };
}

function fakeAuth(users) {
  const issued = [];
  return {
    issued,
    async getUser(uid) {
      if (!users[uid]) {
        const err = new Error("no existe");
        err.code = "auth/user-not-found";
        throw err;
      }
      return users[uid];
    },
    async createCustomToken(uid, claims) {
      issued.push({ uid, claims });
      return `token-for-${uid}`;
    },
  };
}

function setup(users = { ana: { uid: "ana" } }) {
  let clock = 1_800_000_000_000;
  const db = fakeDb();
  const adminAuth = fakeAuth(users);
  const api = createAccountSwitchApi({ db, adminAuth, now: () => clock });
  return { db, adminAuth, api, advance: (ms) => { clock += ms; }, now: () => clock };
}

test("guardar la cuenta y volver a entrar con la llave", async () => {
  const { api, db, adminAuth } = setup();
  const { keyId, secret } = await api.register("ana", { deviceLabel: "Mi teléfono" });
  const saved = db.store.get(keyId);
  assert.equal(saved.uid, "ana");
  assert.equal(saved.secretHash, hashSecret(secret));
  assert.ok(!JSON.stringify(saved).includes(secret), "el secreto no se guarda en el servidor");

  const result = await api.issueToken({ keyId, secret });
  assert.equal(result.token, "token-for-ana");
  assert.equal(result.uid, "ana");
  assert.deepEqual(adminAuth.issued[0].claims, { via: "account_switch" });
});

test("un secreto equivocado no entra", async () => {
  const { api } = setup();
  const { keyId, secret } = await api.register("ana", {});
  const wrong = secret.slice(0, -2) + (secret.endsWith("AA") ? "BB" : "AA");
  await assert.rejects(api.issueToken({ keyId, secret: wrong }), { code: "KEY_INVALID" });
  await assert.rejects(api.issueToken({ keyId: "corta", secret }), { code: "KEY_INVALID" });
});

test("sin sesión no se puede guardar una cuenta", async () => {
  const { api } = setup();
  await assert.rejects(api.register(null, {}), { code: "UNAUTHENTICATED" });
});

test("cuenta borrada: no se recrea y la llave se elimina", async () => {
  const { api, db } = setup({ ana: { uid: "ana" } });
  const { keyId, secret } = await api.register("ana", {});
  // La cuenta ya no existe en Firebase Auth.
  const api2 = createAccountSwitchApi({ db, adminAuth: fakeAuth({}), now: () => Date.now() });
  await assert.rejects(api2.issueToken({ keyId, secret }), { code: "ACCOUNT_GONE" });
  assert.equal(db.store.has(keyId), false);
});

test("cambio de contraseña o cierre forzado de sesiones invalida la llave", async () => {
  const { api, db, now } = setup();
  const { keyId, secret } = await api.register("ana", {});
  const revokedUsers = { ana: { uid: "ana", tokensValidAfterTime: new Date(now() + 1000).toUTCString() } };
  const api2 = createAccountSwitchApi({ db, adminAuth: fakeAuth(revokedUsers), now: () => now() + 5000 });
  await assert.rejects(api2.issueToken({ keyId, secret }), { code: "KEY_REVOKED" });
  assert.equal(db.store.has(keyId), false);
});

test("cuenta deshabilitada: no entra pero la llave se conserva", async () => {
  const { api, db } = setup();
  const { keyId, secret } = await api.register("ana", {});
  const api2 = createAccountSwitchApi({ db, adminAuth: fakeAuth({ ana: { uid: "ana", disabled: true } }) });
  await assert.rejects(api2.issueToken({ keyId, secret }), { code: "ACCOUNT_DISABLED" });
  assert.equal(db.store.has(keyId), true);
});

test("llave sin usar 180 días caduca", async () => {
  const { api, advance } = setup();
  const { keyId, secret } = await api.register("ana", {});
  advance(UNUSED_KEY_TTL_MS + 1);
  await assert.rejects(api.issueToken({ keyId, secret }), { code: "KEY_EXPIRED" });
});

test("quitar del teléfono: con la llave o con sesión propia, nunca ajena", async () => {
  const { api, db } = setup({ ana: { uid: "ana" }, beto: { uid: "beto" } });
  const a = await api.register("ana", {});
  const b = await api.register("beto", {});
  await assert.rejects(api.revoke("beto", { keyId: a.keyId }), { code: "NOT_OWNER" });
  assert.deepEqual(await api.revoke(null, { keyId: a.keyId, secret: a.secret }), { revoked: true });
  assert.equal(db.store.has(a.keyId), false);
  assert.deepEqual(await api.revoke("beto", { keyId: b.keyId }), { revoked: true });
  assert.equal(db.store.size, 0);
  // Idempotente
  assert.deepEqual(await api.revoke("beto", { keyId: b.keyId }), { revoked: true });
});

test("volver a guardar reemplaza la llave anterior del teléfono y hay un máximo por cuenta", async () => {
  const { api, db, advance } = setup();
  const first = await api.register("ana", {});
  const second = await api.register("ana", { replaceKeyId: first.keyId });
  assert.equal(db.store.has(first.keyId), false);
  assert.equal(db.store.has(second.keyId), true);
  for (let i = 0; i < MAX_KEYS_PER_USER + 3; i++) {
    advance(1000);
    await api.register("ana", {});
  }
  const count = [...db.store.values()].filter((d) => d.uid === "ana").length;
  assert.equal(count, MAX_KEYS_PER_USER);
});

test("borrar la cuenta quita todas sus llaves", async () => {
  const { api, db } = setup({ ana: { uid: "ana" }, beto: { uid: "beto" } });
  await api.register("ana", {});
  await api.register("ana", {});
  await api.register("beto", {});
  assert.equal(await api.deleteAllForUid("ana"), 2);
  assert.equal([...db.store.values()].every((d) => d.uid === "beto"), true);
});

test("evaluateKey y sameHash", () => {
  assert.equal(evaluateKey({ createdAt: 10 }, { uid: "x" }, 20), null);
  assert.equal(sameHash(hashSecret("a"), hashSecret("a")), true);
  assert.equal(sameHash(hashSecret("a"), hashSecret("b")), false);
  assert.equal(sameHash("", ""), false);
});
