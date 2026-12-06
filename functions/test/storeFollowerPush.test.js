// Ejecutar: node --test functions/test/storeFollowerPush.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const {
  resolveNewFollowerPush,
  buildNewFollowerPushMessage,
  sendNewFollowerPush,
} = require("../storeFollowerPush");

test("nuevo seguidor notifica al dueño con nombre del seguidor y de la página", () => {
  const push = resolveNewFollowerPush("owner1", "buyer1", {
    uid: "buyer1",
    name: "Willyam Gomez",
    storeName: "Hospedaje Ysabel",
    businessType: "HOTEL",
  });
  assert.equal(push.recipientUid, "owner1");
  assert.equal(push.followerUid, "buyer1");
  assert.equal(push.storeId, "owner1");
  assert.equal(push.storeName, "Hospedaje Ysabel");
  assert.equal(push.storeType, "HOTEL");
  assert.match(push.title, /Nuevo seguidor/);
  assert.match(push.message, /Willyam Gomez empezó a seguir a Hospedaje Ysabel/);
});

test("usa fallback de tienda y nombre genérico cuando faltan datos", () => {
  const withFallback = resolveNewFollowerPush(
    "owner1",
    "buyer2",
    { uid: "buyer2", name: "" },
    { storeName: "Tienda Central", businessType: "PRODUCTS" }
  );
  assert.match(withFallback.message, /Alguien empezó a seguir a Tienda Central/);
  assert.equal(withFallback.storeType, "PRODUCTS");

  const withoutStoreName = resolveNewFollowerPush("owner1", "buyer3", {
    uid: "buyer3",
    name: "Ana",
  });
  assert.match(withoutStoreName.message, /Ana empezó a seguir tu página en GoMezMart/);
});

test("ignora auto-seguimiento o datos incompletos", () => {
  assert.equal(resolveNewFollowerPush("owner1", "owner1", { name: "Dueño" }), null);
  assert.equal(resolveNewFollowerPush("", "buyer1", { name: "Ana" }), null);
  assert.equal(resolveNewFollowerPush("owner1", "", { name: "Ana" }), null);
  assert.equal(resolveNewFollowerPush("owner1", "buyer1", null), null);
});

test("el payload FCM es solo de datos con strings y tipo new_follower", () => {
  const push = resolveNewFollowerPush("owner1", "buyer1", {
    name: "Elieth",
    storeName: "Hotel Sol",
    businessType: "HOTEL",
  });
  const msg = buildNewFollowerPushMessage(push);
  assert.equal(msg.notification, undefined);
  assert.equal(msg.data.type, "new_follower");
  assert.equal(msg.data.recipientUid, "owner1");
  assert.equal(msg.data.followerUid, "buyer1");
  assert.equal(msg.data.storeId, "owner1");
  assert.equal(msg.data.storeName, "Hotel Sol");
  assert.equal(msg.data.storeType, "HOTEL");
  for (const v of Object.values(msg.data)) {
    assert.equal(typeof v, "string");
  }
});

test("sendNewFollowerPush sin tokens omite envío y nunca usa tópico público", async () => {
  const sent = [];
  const userRef = {
    get: async () => ({ exists: true, get: () => "", data: () => ({}) }),
    collection: () => ({ get: async () => ({ docs: [] }) }),
  };
  const fakeAdmin = {
    firestore: () => ({ collection: () => ({ doc: () => userRef }) }),
    messaging: () => ({
      send: async (m) => { sent.push(m); return "id"; },
      sendEachForMulticast: async () => ({ successCount: 0, failureCount: 0, responses: [] }),
    }),
  };
  const res = await sendNewFollowerPush(fakeAdmin, "owner1", "buyer1", { name: "Ana", storeName: "Tienda" });
  assert.equal(res.mode, "skipped");
  assert.equal(res.sent, 0);
  assert.equal(sent.length, 0);
});
