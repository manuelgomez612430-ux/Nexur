// Ejecutar: node --test functions/test/businessSync.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const bs = require("../businessSync");

const ts = (seconds, nanoseconds = 0) => ({ seconds, nanoseconds, toMillis: () => seconds * 1000 });

test("decisión de sello y registro de borrado", () => {
  // App vieja / escritorio: no trae syncServerAt.
  assert.equal(bs.decideSyncAction(null, { total: 10 }), "STAMP");
  // App vieja actualiza un documento ya sellado sin tocar el sello.
  assert.equal(bs.decideSyncAction({ syncServerAt: ts(5) }, { syncServerAt: ts(5), total: 2 }), "STAMP");
  // App nueva (o el propio sello de la función): trae una hora nueva.
  assert.equal(bs.decideSyncAction({ syncServerAt: ts(5) }, { syncServerAt: ts(6) }), "SKIP");
  assert.equal(bs.decideSyncAction(null, { syncServerAt: ts(6) }), "SKIP");
  // Borrado.
  assert.equal(bs.decideSyncAction({ syncServerAt: ts(5) }, null), "LOG_DELETE");
  assert.equal(bs.decideSyncAction(null, null), "SKIP");
});

function fakeDb() {
  const ops = [];
  const docRef = (path) => ({
    set: async (data) => ops.push({ op: "set", path, data }),
    update: async (data) => ops.push({ op: "update", path, data }),
    delete: async () => ops.push({ op: "delete", path }),
    collection: (name) => ({ doc: (id) => docRef(`${path}/${name}/${id}`) }),
  });
  return { ops, collection: (name) => ({ doc: (id) => docRef(`${name}/${id}`) }) };
}
const FieldValue = { serverTimestamp: () => "SERVER_TS" };

test("borrar una venta deja el registro en sync_deletions", async () => {
  const db = fakeDb();
  const r = await bs.handleBusinessDocWrite(db, FieldValue, {
    uid: "u1", collection: "sales", docId: "s1", before: { total: 1 }, after: null,
  });
  assert.equal(r.action, "LOG_DELETE");
  assert.deepEqual(db.ops, [
    { op: "set", path: "users/u1/sync_deletions/sales__s1", data: { collection: "sales", docId: "s1", syncServerAt: "SERVER_TS" } },
  ]);
});

test("escritura sin sello recibe la hora del servidor; otras colecciones se ignoran", async () => {
  const db = fakeDb();
  await bs.handleBusinessDocWrite(db, FieldValue, { uid: "u1", collection: "loans", docId: "l1", before: null, after: { monto: 5 } });
  assert.deepEqual(db.ops, [{ op: "update", path: "users/u1/loans/l1", data: { syncServerAt: "SERVER_TS" } }]);

  const r = await bs.handleBusinessDocWrite(db, FieldValue, { uid: "u1", collection: "reviews", docId: "x", before: null, after: {} });
  assert.equal(r.action, "IGNORED");
  assert.equal(db.ops.length, 1);
});

test("recrear una caja con el mismo id quita su registro de borrado", async () => {
  const db = fakeDb();
  await bs.handleBusinessDocWrite(db, FieldValue, {
    uid: "u1", collection: "cash_sessions", docId: "7", before: null, after: { syncServerAt: ts(9) },
  });
  assert.deepEqual(db.ops, [{ op: "delete", path: "users/u1/sync_deletions/cash_sessions__7" }]);
});
