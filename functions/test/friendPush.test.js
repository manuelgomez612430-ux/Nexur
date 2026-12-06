const test = require("node:test");
const assert = require("node:assert/strict");
const { resolveFriendRequestEvent, buildFriendPushMessage, sendFriendPush } = require("../friendPush");

const base = { fromUid: "a", toUid: "b", fromName: "Ana", toName: "Beto", note: "" };

test("solicitud nueva avisa al destinatario", () => {
  const evt = resolveFriendRequestEvent(null, { ...base, status: "PENDING" });
  assert.equal(evt.kind, "friend_request");
  assert.equal(evt.recipientUid, "b");
  assert.equal(evt.actorUid, "a");
});

test("reenviar tras cancelar vuelve a avisar; seguir PENDING no", () => {
  assert.equal(resolveFriendRequestEvent({ ...base, status: "CANCELED" }, { ...base, status: "PENDING" }).kind, "friend_request");
  assert.equal(resolveFriendRequestEvent({ ...base, status: "PENDING" }, { ...base, status: "PENDING", note: "x" }), null);
});

test("aceptar avisa a quien envió la solicitud", () => {
  const evt = resolveFriendRequestEvent({ ...base, status: "PENDING" }, { ...base, status: "ACCEPTED" });
  assert.equal(evt.kind, "friend_accepted");
  assert.equal(evt.recipientUid, "a");
  assert.equal(evt.actorName, "Beto");
});

test("cancelar, rechazar, borrar o datos inválidos no avisan", () => {
  assert.equal(resolveFriendRequestEvent({ ...base, status: "PENDING" }, { ...base, status: "CANCELED" }), null);
  assert.equal(resolveFriendRequestEvent({ ...base, status: "PENDING" }, { ...base, status: "REJECTED" }), null);
  assert.equal(resolveFriendRequestEvent({ ...base, status: "PENDING" }, null), null);
  assert.equal(resolveFriendRequestEvent(null, { ...base, toUid: "a", status: "PENDING" }), null);
  assert.equal(resolveFriendRequestEvent({ ...base, status: "ACCEPTED" }, { ...base, status: "ACCEPTED" }), null);
});

test("el mensaje es solo de datos, sin senderId y con el filtro de Comunidad", () => {
  const msg = buildFriendPushMessage(resolveFriendRequestEvent(null, { ...base, status: "PENDING", note: "hola" }));
  assert.equal(msg.notification, undefined);
  assert.equal(msg.data.type, "friend_request");
  assert.equal(msg.data.senderId, undefined);
  assert.equal(msg.data.communityFilter, "REQUESTS");
  assert.match(msg.data.message, /hola/);
  for (const v of Object.values(msg.data)) assert.equal(typeof v, "string");
  const ok = buildFriendPushMessage(resolveFriendRequestEvent({ ...base, status: "PENDING" }, { ...base, status: "ACCEPTED" }));
  assert.equal(ok.data.communityFilter, "FRIENDS");
  assert.equal(ok.data.title, "🤝 Beto aceptó tu solicitud de amistad");
});

function fakeAdmin({ devices = [], legacy = "", blocked = false }) {
  const calls = { multicast: [], topic: [] };
  const userRef = {
    get: async () => ({ exists: true, get: () => legacy }),
    collection: (name) => ({
      get: async () => ({ docs: devices.map((d) => ({ id: d.id, data: () => ({ token: d.token }) })) }),
      doc: () => ({ get: async () => ({ exists: name === "blocked_users" && blocked }), delete: async () => {} }),
    }),
    update: async () => {},
  };
  return {
    calls,
    firestore: Object.assign(() => ({ collection: () => ({ doc: () => userRef }) }), { FieldValue: { delete: () => null } }),
    messaging: () => ({
      send: async (m) => { calls.topic.push(m); return "id"; },
      sendEachForMulticast: async (m) => { calls.multicast.push(m); return { successCount: m.tokens.length, failureCount: 0, responses: m.tokens.map(() => ({ success: true })) }; },
    }),
  };
}

test("envía a los dispositivos y respeta el bloqueo", async () => {
  const evt = resolveFriendRequestEvent(null, { ...base, status: "PENDING" });
  const admin = fakeAdmin({ devices: [{ id: "d1", token: "t1" }], legacy: "old" });
  const res = await sendFriendPush(admin, evt);
  assert.equal(res.mode, "tokens");
  assert.deepEqual(admin.calls.multicast[0].tokens, ["t1", "old"]);

  const blockedAdmin = fakeAdmin({ devices: [{ id: "d1", token: "t1" }], blocked: true });
  const skipped = await sendFriendPush(blockedAdmin, evt);
  assert.equal(skipped.mode, "skipped");
  assert.equal(blockedAdmin.calls.multicast.length, 0);

  const noTokens = fakeAdmin({ devices: [], legacy: "" });
  const skippedNoTok = await sendFriendPush(noTokens, evt);
  assert.equal(skippedNoTok.mode, "skipped");
  assert.equal(skippedNoTok.reason, "no_tokens");
  assert.equal(noTokens.calls.topic.length, 0);
});
