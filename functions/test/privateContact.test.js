// Ejecutar: node --test functions/test/privateContact.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const pc = require("../privateContact");

const DELETE = Symbol("delete");

/** Firestore mínimo en memoria: docs anidados, transacciones y paginación por id. */
function fakeDb() {
  const store = new Map();
  const apply = (path, data, merge) => {
    const prev = store.get(path);
    const next = merge && prev ? { ...prev } : {};
    for (const [k, v] of Object.entries(data)) {
      if (v === DELETE) delete next[k];
      else next[k] = v;
    }
    store.set(path, next);
  };
  const snapOf = (path) => {
    const d = store.get(path);
    return { exists: d !== undefined, id: path.split("/").pop(), data: () => (d === undefined ? undefined : { ...d }) };
  };
  const ref = (path) => ({
    path,
    id: path.split("/").pop(),
    get: async () => snapOf(path),
    set: async (d, o) => apply(path, d, o && o.merge),
    update: async (d) => {
      if (!store.has(path)) throw new Error("NOT_FOUND");
      apply(path, d, true);
    },
    collection: (c) => coll(`${path}/${c}`),
  });
  const coll = (cpath) => {
    const depth = cpath.split("/").length + 1;
    const q = (after = null, max = Infinity) => ({
      orderBy: () => q(after, max),
      limit: (n) => q(after, n),
      startAfter: (id) => q(id, max),
      get: async () => {
        const docs = [...store.keys()]
          .filter((p) => p.startsWith(`${cpath}/`) && p.split("/").length === depth)
          .sort()
          .filter((p) => after === null || p.split("/").pop() > after)
          .slice(0, max)
          .map((p) => ({ id: p.split("/").pop(), ref: ref(p), data: () => ({ ...store.get(p) }) }));
        return { docs, empty: docs.length === 0 };
      },
    });
    return { doc: (id) => ref(`${cpath}/${id}`), ...q() };
  };
  return {
    store,
    collection: (c) => coll(c),
    async runTransaction(fn) {
      const pending = [];
      const tx = {
        get: async (r) => snapOf(r.path),
        set: (r, d, o) => pending.push(() => apply(r.path, d, o && o.merge)),
        update: (r, d) =>
          pending.push(() => {
            if (!store.has(r.path)) throw new Error("NOT_FOUND");
            apply(r.path, d, true);
          }),
      };
      const out = await fn(tx);
      pending.forEach((w) => w());
      return out;
    },
    read: (p) => store.get(p),
  };
}

test("planPiiMove: mueve PII, deja lo demás y no pisa un dato real con vacío", () => {
  const plan = pc.planPiiMove(
    { name: "Ana", email: "ana@x.com", phone: "", dni: "12345678", photoUrl: "p" },
    { phone: "+51999" }
  );
  assert.deepEqual(plan.removeKeys.sort(), ["dni", "email", "phone"]);
  assert.deepEqual(plan.privatePatch, { email: "ana@x.com", dni: "12345678" });
  assert.equal(plan.hasWork, true);
  assert.equal(pc.planPiiMove({ name: "Ana" }, {}).hasWork, false);
});

test("mergeContact: bóveda primero y respaldo campo a campo", () => {
  const c = pc.mergeContact({ phone: "+51999", email: "" }, { email: "old@x.com", phone: "+51111" }, { dni: "1" });
  assert.deepEqual(c, { phone: "+51999", email: "old@x.com", dni: "1" });
});

test("movePiiToPrivate: mueve de la raíz a private/contact y borra de la raíz; segunda vez no escribe", async () => {
  const db = fakeDb();
  db.store.set("users/u1", { name: "Ana", email: "ana@x.com", user_phone: "+51999", address: "Av 1" });
  const ref = db.collection("users").doc("u1");
  const r = await pc.movePiiToPrivate({ db, uid: "u1", publicRef: ref, deleteField: () => DELETE, now: 5 });
  assert.equal(r.moved, true);
  assert.deepEqual(db.read("users/u1"), { name: "Ana" });
  assert.deepEqual(db.read("users/u1/private/contact"), {
    email: "ana@x.com",
    user_phone: "+51999",
    address: "Av 1",
    uid: "u1",
    updatedAt: 5,
  });
  const snapshot = JSON.stringify([...db.store]);
  const again = await pc.movePiiToPrivate({ db, uid: "u1", publicRef: ref, deleteField: () => DELETE, now: 6 });
  assert.equal(again.moved, false);
  assert.equal(JSON.stringify([...db.store]), snapshot); // sin bucle: nada que mover, nada escrito
});

test("movePiiToPrivate: una app antigua que reescribe '' no borra el dato de la bóveda", async () => {
  const db = fakeDb();
  db.store.set("users/u1/private/contact", { dni: "12345678", phone: "+51999" });
  db.store.set("users/u1/profile/info", { name: "Ana", dni: "", phone: "+51888" });
  const ref = db.collection("users").doc("u1").collection("profile").doc("info");
  await pc.movePiiToPrivate({ db, uid: "u1", publicRef: ref, deleteField: () => DELETE, now: 7 });
  assert.equal(db.read("users/u1/private/contact").dni, "12345678");
  assert.equal(db.read("users/u1/private/contact").phone, "+51888"); // un cambio real sí se copia
  assert.deepEqual(db.read("users/u1/profile/info"), { name: "Ana" });
});

test("movePiiToPrivate: documento borrado no se resucita", async () => {
  const db = fakeDb();
  const ref = db.collection("users").doc("gone");
  const r = await pc.movePiiToPrivate({ db, uid: "gone", publicRef: ref, deleteField: () => DELETE });
  assert.equal(r.moved, false);
  assert.equal(db.read("users/gone"), undefined);
  assert.equal(db.read("users/gone/private/contact"), undefined);
});

test("readContact y withContact: bóveda → profile/info → raíz", async () => {
  const db = fakeDb();
  db.store.set("users/u1", { name: "Ana", email: "root@x.com", dni: "1" });
  db.store.set("users/u1/profile/info", { phone: "+51111" });
  db.store.set("users/u1/private/contact", { email: "priv@x.com" });
  const c = await pc.readContact(db, "u1");
  assert.deepEqual(c, { email: "priv@x.com", phone: "+51111", dni: "1" });
  const w = await pc.withContact(db, "u1", { name: "Ana", email: "root@x.com" });
  assert.equal(w.email, "priv@x.com");
  assert.equal(w.name, "Ana");
});

test("migración paginada: dryRun no escribe; real mueve raíz y profile/info con cursor", async () => {
  const db = fakeDb();
  db.store.set("users/a", { name: "A", email: "a@x.com" });
  db.store.set("users/a/profile/info", { name: "A", phone: "+51111" });
  db.store.set("users/b", { name: "B" });
  db.store.set("users/c", { name: "C", dni: "333" });

  const before = JSON.stringify([...db.store]);
  const dry = await pc.runMigratePiiToPrivate({ db, deleteField: () => DELETE, pageSize: 2 });
  assert.equal(dry.dryRun, true);
  assert.equal(dry.scanned, 2);
  assert.equal(dry.usersWithPii, 1);
  assert.equal(dry.nextCursor, "b");
  assert.equal(JSON.stringify([...db.store]), before);

  const p1 = await pc.runMigratePiiToPrivate({ db, deleteField: () => DELETE, dryRun: false, pageSize: 2 });
  assert.equal(p1.docsMoved, 2);
  assert.equal(p1.nextCursor, "b");
  const p2 = await pc.runMigratePiiToPrivate({ db, deleteField: () => DELETE, dryRun: false, pageSize: 2, cursor: p1.nextCursor });
  assert.equal(p2.done, true);
  assert.equal(p2.usersWithPii, 1);
  assert.deepEqual(db.read("users/a"), { name: "A" });
  assert.deepEqual(db.read("users/a/profile/info"), { name: "A" });
  assert.equal(db.read("users/a/private/contact").email, "a@x.com");
  assert.equal(db.read("users/a/private/contact").phone, "+51111");
  assert.equal(db.read("users/c/private/contact").dni, "333");
  assert.equal(db.read("users/b/private/contact"), undefined);
});
