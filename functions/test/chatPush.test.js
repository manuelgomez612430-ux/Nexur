// Ejecutar: node --test functions/test/chatPush.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  collectRecipientTokens,
  buildChatPushMessage,
  findInvalidTokens,
  sendChatPush,
} = require("../chatPush");

test("junta los tokens de todos los dispositivos y el heredado, sin repetir", () => {
  const tokens = collectRecipientTokens(
    [{ token: "a" }, { token: " b " }, { token: "a" }, { token: "" }, {}],
    "b"
  );
  assert.deepEqual(tokens, ["a", "b"]);
  assert.deepEqual(collectRecipientTokens([], ""), []);
  assert.deepEqual(collectRecipientTokens(null, "legacy"), ["legacy"]);
});

test("el push es solo de datos, prioridad alta y con el destinatario", () => {
  const msg = buildChatPushMessage({
    recipientUid: "u2",
    messageId: "m1",
    data: { senderName: "Ana", senderId: "u1", chatId: "u1_u2", message: "hola", messageType: "TEXT" },
  });
  assert.equal(msg.notification, undefined);
  assert.equal(msg.android.notification, undefined);
  assert.equal(msg.android.priority, "high");
  assert.equal(msg.data.type, "chat");
  assert.equal(msg.data.recipientUid, "u2");
  assert.equal(msg.data.message, "hola");
  assert.equal(msg.data.title, "Nuevo mensaje de Ana 💬");
  for (const v of Object.values(msg.data)) assert.equal(typeof v, "string");
});

test("vista previa y título según tipo y solicitud", () => {
  const img = buildChatPushMessage({ recipientUid: "u2", messageId: "m", data: { messageType: "IMAGE" } });
  assert.equal(img.data.message, "📷 Foto");
  assert.equal(img.data.title, "Nuevo mensaje de Alguien 💬");
  const req = buildChatPushMessage({
    recipientUid: "u2", messageId: "m", data: { senderName: "Ana", requestStatus: "pending", message: "hi" },
  });
  assert.equal(req.data.title, "📩 Solicitud de mensaje de Ana");
});

test("solo se borran los tokens que FCM marca como inválidos", () => {
  const invalid = findInvalidTokens(
    ["a", "b", "c", "d"],
    [
      { success: true },
      { success: false, error: { code: "messaging/registration-token-not-registered" } },
      { success: false, error: { code: "messaging/internal-error" } },
      { success: false, error: { code: "messaging/invalid-registration-token" } },
    ]
  );
  assert.deepEqual(invalid, ["b", "d"]);
});

function fakeAdmin({ legacy = "", devices = [], responses = [], chatPrefs = null }) {
  const calls = { multicast: [], send: [], deletedDevices: [], legacyRemoved: false };
  const devicesColl = {
    get: async () => ({ docs: devices.map((d) => ({ id: d.id, data: () => ({ token: d.token }) })) }),
    doc: (id) => ({ delete: async () => calls.deletedDevices.push(id) }),
  };
  const privateColl = {
    doc: () => ({ get: async () => ({ exists: chatPrefs !== null, data: () => chatPrefs }) }),
  };
  const userRef = {
    get: async () => ({ exists: true, get: (f) => (f === "fcmToken" ? legacy : undefined) }),
    collection: (name) => (name === "private" ? privateColl : devicesColl),
    update: async () => { calls.legacyRemoved = true; },
  };
  const firestore = () => ({ collection: () => ({ doc: () => userRef }) });
  firestore.FieldValue = { delete: () => "DELETE" };
  return {
    calls,
    admin: {
      firestore,
      messaging: () => ({
        send: async (m) => { calls.send.push(m); return "id"; },
        sendEachForMulticast: async (m) => {
          calls.multicast.push(m);
          const r = responses.length ? responses : m.tokens.map(() => ({ success: true }));
          return { responses: r, successCount: r.filter((x) => x.success).length, failureCount: r.filter((x) => !x.success).length };
        },
      }),
    },
  };
}

test("envía a todos los dispositivos y limpia los tokens muertos", async () => {
  const { admin, calls } = fakeAdmin({
    legacy: "old",
    devices: [{ id: "d1", token: "t1" }, { id: "d2", token: "t2" }],
    responses: [
      { success: true },
      { success: false, error: { code: "messaging/registration-token-not-registered" } },
      { success: false, error: { code: "messaging/invalid-registration-token" } },
    ],
  });
  const res = await sendChatPush(admin, { recipientUid: "u2", messageId: "m1", data: { senderName: "Ana" } });
  assert.deepEqual(calls.multicast[0].tokens, ["t1", "t2", "old"]);
  assert.deepEqual(calls.deletedDevices, ["d2"]);
  assert.equal(calls.legacyRemoved, true);
  assert.equal(res.removed, 2);
});

test("chat silenciado: se envía igual, con prioridad normal y marca muted", async () => {
  const { admin, calls } = fakeAdmin({
    devices: [{ id: "d1", token: "t1" }],
    chatPrefs: { muted: { ana: true, beto: false } },
  });
  const res = await sendChatPush(admin, { recipientUid: "u2", messageId: "m1", data: { senderId: "ana" } });
  assert.equal(res.muted, true);
  assert.equal(calls.multicast[0].data.muted, "1");
  assert.equal(calls.multicast[0].android.priority, "normal");
});

test("chat no silenciado mantiene prioridad alta", async () => {
  const { admin, calls } = fakeAdmin({
    devices: [{ id: "d1", token: "t1" }],
    chatPrefs: { muted: { beto: false } },
  });
  await sendChatPush(admin, { recipientUid: "u2", messageId: "m1", data: { senderId: "beto" } });
  assert.equal(calls.multicast[0].data.muted, "0");
  assert.equal(calls.multicast[0].android.priority, "high");
});

test("sin tokens NO envía a tópico público user_{uid}", async () => {
  const { admin, calls } = fakeAdmin({});
  const res = await sendChatPush(admin, { recipientUid: "u2", messageId: "m1", data: { message: "secreto" } });
  assert.equal(res.mode, "skipped");
  assert.equal(res.reason, "no_tokens");
  assert.equal(res.sent, 0);
  assert.equal(calls.send.length, 0);
  assert.equal(calls.multicast.length, 0);
});
