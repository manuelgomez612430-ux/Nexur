// Ejecutar: node --test functions/test/friendRequestPush.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const { resolveFriendRequestPush, buildFriendPushMessage } = require("../friendRequestPush");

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
