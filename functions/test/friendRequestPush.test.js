// Ejecutar: node --test functions/test/friendRequestPush.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const { resolveFriendRequestPush, buildFriendPushMessage, sendFriendRequestPush } = require("../friendRequestPush");

const base = { fromUid: "ana", toUid: "beto", fromName: "Ana", toName: "Beto" };

test("solicitud nueva avisa al destinatario", () => {
  const p = resolveFriendRequestPush(null, { ...base, status: "PENDING" });
  assert.equal(p.recipientUid, "beto");
  assert.equal(p.kind, "RECEIVED");
  assert.equal(p.otherUid, "ana");
  assert.match(p.message, /Ana quiere ser tu amigo/);
});

test("reenviar tras cancelar vuelve a avisar; repetir PENDING no", () => {
  assert.ok(resolveFriendRequestPush({ ...base, status: "CANCELED" }, { ...base, status: "PENDING" }));
  assert.equal(resolveFriendRequestPush({ ...base, status: "PENDING" }, { ...base, status: "PENDING" }), null);
});

test("aceptada avisa a quien la envió", () => {
  const p = resolveFriendRequestPush({ ...base, status: "PENDING" }, { ...base, status: "ACCEPTED" });
  assert.equal(p.recipientUid, "ana");
  assert.equal(p.kind, "ACCEPTED");
  assert.match(p.title, /Beto aceptó tu solicitud/);
});

test("cancelar, rechazar o borrar no avisan", () => {
  const pending = { ...base, status: "PENDING" };
  assert.equal(resolveFriendRequestPush(pending, { ...base, status: "CANCELED" }), null);
  assert.equal(resolveFriendRequestPush(pending, { ...base, status: "REJECTED" }), null);
  assert.equal(resolveFriendRequestPush(pending, null), null);
  assert.equal(resolveFriendRequestPush(null, { ...base, toUid: "ana", status: "PENDING" }), null);
});

test("el mensaje es solo de datos y con tipo friend_request", () => {
  const p = resolveFriendRequestPush(null, { ...base, status: "PENDING" });
  const m = buildFriendPushMessage(p, "ana_beto");
  assert.equal(m.data.type, "friend_request");
  assert.equal(m.data.recipientUid, "beto");
  assert.equal(m.notification, undefined);
  for (const v of Object.values(m.data)) assert.equal(typeof v, "string");
});

const { resolveFriendshipWrites, applyFriendshipWrites } = require("../friendRequestPush");

test("al aceptar, el servidor crea las dos fichas de amistad", () => {
  const w = resolveFriendshipWrites(
    { ...base, status: "PENDING" },
    { ...base, status: "ACCEPTED", fromPhoto: "a.jpg", toTitle: "Dueño de Tienda" },
    123
  );
  assert.equal(w.length, 2);
  assert.deepEqual(w[0], {
    ownerUid: "ana",
    friendUid: "beto",
    data: { uid: "beto", name: "Beto", photoUrl: "", businessTitle: "Dueño de Tienda", since: 123 },
  });
  assert.deepEqual(w[1].ownerUid, "beto");
  assert.deepEqual(w[1].data.uid, "ana");
  assert.deepEqual(w[1].data.photoUrl, "a.jpg");
});

test("sin cambio a ACCEPTED (o ya aceptada, o datos inválidos) no se escribe nada", () => {
  assert.deepEqual(resolveFriendshipWrites(null, { ...base, status: "PENDING" }), []);
  assert.deepEqual(resolveFriendshipWrites({ ...base, status: "ACCEPTED" }, { ...base, status: "ACCEPTED" }), []);
  assert.deepEqual(resolveFriendshipWrites({ ...base, status: "PENDING" }, { ...base, status: "REJECTED" }), []);
  assert.deepEqual(resolveFriendshipWrites({ status: "PENDING" }, { fromUid: "x", toUid: "x", status: "ACCEPTED" }), []);
  assert.deepEqual(resolveFriendshipWrites({ ...base, status: "PENDING" }, null), []);
});

test("applyFriendshipWrites escribe en users/{a}/friends/{b} con merge", async () => {
  const writes = [];
  const db = {
    collection: (c) => ({
      doc: (id) => ({
        collection: (s) => ({ doc: (f) => ({ path: `${c}/${id}/${s}/${f}` }) }),
      }),
    }),
    batch: () => ({
      set: (ref, data, opts) => writes.push([ref.path, data, opts]),
      commit: async () => {},
    }),
  };
  const n = await applyFriendshipWrites(db, resolveFriendshipWrites({ ...base, status: "PENDING" }, { ...base, status: "ACCEPTED" }, 5));
  assert.equal(n, 2);
  assert.deepEqual(writes.map((w) => w[0]), ["users/ana/friends/beto", "users/beto/friends/ana"]);
  assert.equal(writes[0][2].merge, true);
});

test("sendFriendRequestPush sin tokens omite envío y nunca usa tópico público", async () => {
  const sent = [];
  const userRef = {
    get: async () => ({ exists: true, get: () => "" }),
    collection: () => ({ get: async () => ({ docs: [] }) }),
  };
  const fakeAdmin = {
    firestore: () => ({ collection: () => ({ doc: () => userRef }) }),
    messaging: () => ({
      send: async (m) => { sent.push(m); return "id"; },
      sendEachForMulticast: async () => ({ successCount: 0, failureCount: 0, responses: [] }),
    }),
  };
  const p = resolveFriendRequestPush(null, { ...base, status: "PENDING" });
  const res = await sendFriendRequestPush(fakeAdmin, p, "ana_beto");
  assert.equal(res.mode, "skipped");
  assert.equal(res.sent, 0);
  assert.equal(sent.length, 0);
});
