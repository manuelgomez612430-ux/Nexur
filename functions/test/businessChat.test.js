const test = require("node:test");
const assert = require("node:assert/strict");
const bc = require("../businessChat");
const catalog = require("../teamCatalog");

const NOW = 1797000000000;

test("ids de chat: negocio con prefijo biz_ y directo con uids ordenados", () => {
  assert.equal(bc.businessChatId("own", "cus"), "biz_own_cus");
  assert.equal(bc.directChatId("zz", "aa"), "aa_zz");
  assert.equal(bc.businessChatId("", "cus"), "");
});

test("pedido o tarjeta de producto de una versión vieja dirigido a la tienda → chat del negocio", () => {
  const base = { senderId: "cus", messageType: "ORDER_ALERT", productStoreId: "own", linkedOrderId: "o1" };
  assert.equal(bc.isBusinessBoundPending(base, "own"), true);
  assert.equal(bc.isBusinessBoundPending({ ...base, messageType: "PRODUCT_CARD", linkedOrderId: "" }, "own"), true);
});

test("se quedan en el chat personal: texto normal, respuestas del negocio, reacciones y ediciones", () => {
  assert.equal(bc.isBusinessBoundPending({ senderId: "amigo", message: "hola" }, "own"), false);
  // el negocio avisa al cliente: productStoreId = remitente, no destinatario
  assert.equal(bc.isBusinessBoundPending({ senderId: "own", productStoreId: "own", messageType: "ORDER_ALERT" }, "cus"), false);
  assert.equal(bc.isBusinessBoundPending({ senderId: "cus", productStoreId: "own", messageType: "REACTION" }, "own"), false);
  assert.equal(bc.isBusinessBoundPending({ senderId: "cus", productStoreId: "own", messageType: "MESSAGE_EDIT" }, "own"), false);
  assert.equal(bc.isBusinessBoundPending({ senderId: "own", productStoreId: "own", channel: "BUSINESS" }, "own"), false);
  assert.equal(bc.isBusinessBoundPending(null, "own"), false);
});

test("sanitiza: solo tipos permitidos, recorta textos y descarta campos extra", () => {
  const m = bc.sanitizeBusinessMessage(
    { message: " hola ", messageType: "text", senderId: "cus", senderName: "Ana", timestamp: NOW - 10, hacked: 1, linkedOrderId: "o1" },
    { messageId: "m1", side: "CUSTOMER", nowMs: NOW }
  );
  assert.equal(m.message, "hola");
  assert.equal(m.messageType, "TEXT");
  assert.equal(m.senderUid, "cus");
  assert.equal(m.linkedOrderId, "o1");
  assert.equal(m.hacked, undefined);
  assert.equal(bc.sanitizeBusinessMessage({ message: "x", messageType: "REACTION" }, { messageId: "m", side: "CUSTOMER", nowMs: NOW }), null);
  assert.equal(bc.sanitizeBusinessMessage({ message: "" }, { messageId: "m", side: "CUSTOMER", nowMs: NOW }), null);
  assert.equal(bc.sanitizeBusinessMessage({ message: "x" }, { messageId: "m", side: "OTRO", nowMs: NOW }), null);
  // una hora del teléfono muy adelantada no queda en el futuro
  const fut = bc.sanitizeBusinessMessage({ message: "x", timestamp: NOW + 86400000 }, { messageId: "m", side: "CUSTOMER", nowMs: NOW });
  assert.ok(fut.timestamp <= NOW + 5 * 60 * 1000);
});

test("mensaje del cliente: crea la conversación abierta, suma no leídos y reabre una terminada", () => {
  const ctx = { ownerUid: "own", customerUid: "cus", nowMs: NOW, customerChatId: "biz_own_cus" };
  const msg = { id: "m1", senderName: "Ana", message: "Hola", messageType: "ORDER_ALERT", timestamp: NOW, linkedOrderId: "o1" };
  const first = bc.threadPatchForCustomerMessage(null, msg, ctx);
  assert.equal(first.status, "OPEN");
  assert.equal(first.unreadForBusiness, 1);
  assert.equal(first.source, "ORDER");
  assert.equal(first.lastOrderId, "o1");
  assert.equal(first.customerChatId, "biz_own_cus");
  assert.equal(first.lastMessage, "📦 Hola");
  const again = bc.threadPatchForCustomerMessage({ ...first, status: "DONE", unreadForBusiness: 3 }, { ...msg, messageType: "TEXT" }, ctx);
  assert.equal(again.status, "OPEN");
  assert.equal(again.unreadForBusiness, 4);
  assert.equal(again.source, undefined); // no cambia el origen
});

test("versión vieja del cliente: la conversación usa el chat directo", () => {
  const p = bc.threadPatchForCustomerMessage(null, { senderName: "Ana", message: "x", messageType: "TEXT", timestamp: NOW },
    { ownerUid: "own", customerUid: "cus", nowMs: NOW, customerChatId: "" });
  assert.equal(p.customerChatId, "cus_own");
});

test("respuesta del negocio: queda leída y asignada a quien respondió si nadie la atendía", () => {
  const ctx = { ownerUid: "own", customerUid: "cus", nowMs: NOW };
  const msg = { id: "r1", senderUid: "ag", senderName: "Luis", message: "Sí hay", messageType: "TEXT", timestamp: NOW };
  const p = bc.threadPatchForBusinessMessage({ unreadForBusiness: 2, unreadForCustomer: 0, assignedTo: "" }, msg, ctx);
  assert.equal(p.unreadForBusiness, 0);
  assert.equal(p.unreadForCustomer, 1);
  assert.equal(p.assignedTo, "ag");
  assert.equal(p.businessReadBy, "ag");
  const kept = bc.threadPatchForBusinessMessage({ assignedTo: "otro" }, msg, ctx);
  assert.equal(kept.assignedTo, undefined);
});

test("al cliente le llega como el negocio, con 'Atendido por'", () => {
  const msg = { id: "r1", senderUid: "ag", senderName: "Luis", message: "Va en camino", messageType: "ORDER_ALERT",
    timestamp: NOW, linkedOrderId: "o1", productId: "p1", productPhoto: "https://x/p.jpg" };
  const p = bc.buildCustomerPending(msg, { ownerUid: "own", customerUid: "cus", nowMs: NOW,
    customerChatId: "biz_own_cus", businessName: "Bodega Sol", businessLogo: "https://x/l.png" });
  assert.equal(p.senderId, "own");
  assert.equal(p.senderName, "Bodega Sol");
  assert.equal(p.senderTitle, "Atendido por Luis");
  assert.equal(p.chatId, "biz_own_cus");
  assert.equal(p.channel, "BUSINESS");
  assert.equal(p.businessOwnerUid, "own");
  assert.equal(p.productStoreId, "own");
  assert.equal(p.linkedOrderId, "o1");
  // el enrutador no lo vuelve a mover
  assert.equal(bc.isBusinessBoundPending(p, "cus"), false);
});

test("solo atienden miembros activos con el permiso chat.business", () => {
  assert.equal(bc.memberHandlesChat({ status: "ACTIVE", permissions: { "chat.business": true } }), true);
  assert.equal(bc.memberHandlesChat({ status: "SUSPENDED", permissions: { "chat.business": true } }), false);
  assert.equal(bc.memberHandlesChat({ status: "ACTIVE", permissions: { cash: true } }), false);
  assert.equal(bc.memberHandlesChat(null), false);
});

test("el permiso está en el catálogo, sirve en los tres negocios y lo traen los roles que atienden", () => {
  assert.ok(catalog.PERMISSIONS["chat.business"]);
  for (const t of ["HOTEL", "PRODUCTS", "LOANS"]) assert.ok(catalog.permissionAppliesTo("chat.business", [t]));
  assert.ok(catalog.ROLES.PRODUCTS.seller.permissions.includes("chat.business"));
  assert.ok(catalog.ROLES.HOTEL.frontdesk.permissions.includes("chat.business"));
  assert.ok(!catalog.ROLES.HOTEL.housekeeping.permissions.includes("chat.business"));
  assert.ok(!catalog.ROLES.PRODUCTS.finance.permissions.includes("chat.business"));
});

test("aviso al equipo y marcas ✓✓", () => {
  const d = bc.buildBusinessChatPushData({ id: "m1", senderName: "Ana", message: "Hola", messageType: "TEXT" },
    { ownerUid: "own", customerUid: "cus", businessName: "Bodega Sol" });
  assert.equal(d.type, "business_chat");
  assert.equal(d.title, "🏪 Ana · Bodega Sol");
  const ack = bc.buildStatusAck({ ownerUid: "own", customerUid: "cus", readAt: NOW });
  assert.deepEqual(ack.participants, ["cus", "own"]);
  assert.equal(ack.lastReadAt.own, NOW);
  assert.equal(ack.lastDeliveredAt.own, NOW);
});

// ------------------------------------------------------------ con Firestore falso

function fakeAdmin(seed = {}) {
  const store = new Map(Object.entries(seed));
  const sent = [];
  const ref = (p) => ({
    path: p,
    id: p.split("/").pop(),
    collection: (c) => col(`${p}/${c}`),
    get: async () => ({ exists: store.has(p), id: p.split("/").pop(), data: () => store.get(p), get: (k) => (store.get(p) || {})[k] }),
    set: async (v, o) => { store.set(p, o && o.merge ? deepMerge(store.get(p) || {}, v) : v); },
    create: async (v) => { if (store.has(p)) { const e = new Error("exists"); e.code = 6; throw e; } store.set(p, v); },
    delete: async () => { store.delete(p); },
  });
  const col = (p) => ({
    doc: (id) => ref(`${p}/${id}`),
    where: () => col(p),
    get: async () => ({ docs: [...store.keys()].filter((k) => k.startsWith(`${p}/`) && k.split("/").length === p.split("/").length + 1)
      .map((k) => ({ id: k.split("/").pop(), data: () => store.get(k) })) }),
  });
  const db = {
    collection: (c) => col(c),
    runTransaction: async (fn) => fn({ get: (r) => r.get(), set: (r, v, o) => r.set(v, o) }),
  };
  return {
    store, sent,
    firestore: () => db,
    messaging: () => ({ sendEachForMulticast: async (m) => { sent.push(m); return { successCount: m.tokens.length, failureCount: 0, responses: [] }; } }),
  };
}
function deepMerge(a, b) {
  const out = { ...a };
  for (const [k, v] of Object.entries(b)) out[k] = v && typeof v === "object" && !Array.isArray(v) ? deepMerge(a[k] || {}, v) : v;
  return out;
}

test("trigger: mensaje del cliente avisa al dueño y al colaborador con permiso, no al cajero", async () => {
  const admin = fakeAdmin({
    "users/own/settings/PRODUCTS": { business_name: "Bodega Sol" },
    "users/own/devices/d1": { token: "t-own" },
    "users/ag/devices/d1": { token: "t-ag" },
    "users/caj/devices/d1": { token: "t-caj" },
    "users/own/team/ag": { status: "ACTIVE", permissions: { "chat.business": true } },
    "users/own/team/caj": { status: "ACTIVE", permissions: { cash: true } },
  });
  const res = await bc.handleBusinessMessageCreated(admin, {
    ownerUid: "own", customerUid: "cus", messageId: "m1", nowMs: NOW,
    data: { side: "CUSTOMER", senderUid: "cus", senderName: "Ana", message: "Hola", messageType: "TEXT", timestamp: NOW, chatId: "biz_own_cus" },
  });
  assert.equal(res.recipients, 2);
  const tokens = admin.sent.flatMap((m) => m.tokens).sort();
  assert.deepEqual(tokens, ["t-ag", "t-own"]);
  const thread = admin.store.get("business_inbox/own/threads/cus");
  assert.equal(thread.businessName, "Bodega Sol");
  assert.equal(thread.unreadForBusiness, 1);
  assert.equal(admin.store.get("chat_status/biz_own_cus").lastDeliveredAt.own, NOW);
});

test("trigger: respuesta del negocio va al buzón del cliente como el negocio", async () => {
  const admin = fakeAdmin({
    "users/own/settings/PRODUCTS": { business_name: "Bodega Sol" },
    "business_inbox/own/threads/cus": { customerChatId: "biz_own_cus", unreadForBusiness: 1, assignedTo: "" },
  });
  await bc.handleBusinessMessageCreated(admin, {
    ownerUid: "own", customerUid: "cus", messageId: "r1", nowMs: NOW,
    data: { side: "BUSINESS", senderUid: "ag", senderName: "Luis", message: "Sí hay", messageType: "TEXT", timestamp: NOW },
  });
  const pending = admin.store.get("chat_inbox/cus/pending/r1");
  assert.equal(pending.senderId, "own");
  assert.equal(pending.senderName, "Bodega Sol");
  assert.equal(pending.chatId, "biz_own_cus");
  assert.equal(admin.store.get("business_inbox/own/threads/cus").assignedTo, "ag");
});

test("trigger: si el cliente bloqueó al negocio, la respuesta no le llega", async () => {
  const admin = fakeAdmin({ "users/cus/blocked_users/own": { at: 1 } });
  const res = await bc.handleBusinessMessageCreated(admin, {
    ownerUid: "own", customerUid: "cus", messageId: "r1", nowMs: NOW,
    data: { side: "BUSINESS", senderUid: "own", senderName: "Manuel", message: "Hola", timestamp: NOW },
  });
  assert.equal(res.reason, "blocked");
  assert.equal(admin.store.has("chat_inbox/cus/pending/r1"), false);
});

test("trigger: un cliente no puede firmar como otro cliente", async () => {
  const admin = fakeAdmin();
  const res = await bc.handleBusinessMessageCreated(admin, {
    ownerUid: "own", customerUid: "cus", messageId: "m1", nowMs: NOW,
    data: { side: "CUSTOMER", senderUid: "otro", message: "x", timestamp: NOW },
  });
  assert.equal(res.skipped, "sender_mismatch");
});

const FLAG_ON = { "app_config/global": { feature_flags: { business_chat: true } } };
const PUBLISHED_STORE = { "marketplace_stores/own_PRODUCTS": { ownerUid: "own" } };

test("decisión por sistemas publicados: sin publicar no hay chat del negocio", () => {
  assert.deepEqual(bc.routeDecisionForPublished({}, []), { route: false, type: "" });
  assert.deepEqual(bc.routeDecisionForPublished({ productStoreType: "LOANS" }, ["PRODUCTS"]), { route: false, type: "" });
  assert.deepEqual(bc.routeDecisionForPublished({ productStoreType: "loans" }, ["LOANS"]), { route: true, type: "LOANS" });
  // sin tipo en el mensaje: basta un sistema publicado; si es uno solo, la conversación lleva ese tipo
  assert.deepEqual(bc.routeDecisionForPublished({}, ["HOTEL"]), { route: true, type: "HOTEL" });
  assert.deepEqual(bc.routeDecisionForPublished({}, ["HOTEL", "PRODUCTS"]), { route: true, type: "" });
  assert.deepEqual(bc.routeDecisionForPublished({ productStoreType: "RARO" }, ["PRODUCTS"]), { route: true, type: "PRODUCTS" });
});

test("sistemas publicados: los lee del índice del Mercado", async () => {
  const admin = fakeAdmin({ "marketplace_stores/own_LOANS": { ownerUid: "own" }, "marketplace_stores/otro_HOTEL": {} });
  assert.deepEqual(await bc.loadPublishedBusinessTypes(admin.firestore(), "own"), ["LOANS"]);
  assert.deepEqual(await bc.loadPublishedBusinessTypes(admin.firestore(), ""), []);
});

test("enrutador: dueño sin negocio publicado en el Mercado → el pedido se queda en su chat personal", async () => {
  const data = { id: "m7", senderId: "cus", message: "Hola", messageType: "TEXT", productStoreId: "own" };
  bc._resetFlagCacheForTests();
  const none = fakeAdmin({ ...FLAG_ON, "users/own": { appVersionCode: bc.MIN_APP_VERSION_CODE }, "chat_inbox/own/pending/m7": data });
  assert.equal(await bc.routePendingToBusiness(none, { recipientUid: "own", messageId: "m7", data }), false);
  assert.equal(none.store.has("chat_inbox/own/pending/m7"), true);
  // tienda publicada pero el mensaje es del sistema de préstamos, que no lo está
  bc._resetFlagCacheForTests();
  const loans = { ...data, productStoreType: "LOANS" };
  const other = fakeAdmin({ ...FLAG_ON, ...PUBLISHED_STORE, "users/own": { appVersionCode: bc.MIN_APP_VERSION_CODE }, "chat_inbox/own/pending/m7": loans });
  assert.equal(await bc.routePendingToBusiness(other, { recipientUid: "own", messageId: "m7", data: loans }), false);
  // solo préstamos publicado: entra y la conversación queda como préstamos
  bc._resetFlagCacheForTests();
  const onlyLoans = fakeAdmin({ ...FLAG_ON, "marketplace_stores/own_LOANS": {}, "users/own": { appVersionCode: bc.MIN_APP_VERSION_CODE }, "chat_inbox/own/pending/m7": data });
  assert.equal(await bc.routePendingToBusiness(onlyLoans, { recipientUid: "own", messageId: "m7", data }), true);
  assert.equal(onlyLoans.store.get("business_inbox/own/threads/cus/messages/m7").productStoreType, "LOANS");
  bc._resetFlagCacheForTests();
});

test("enrutador: apagado (bandera) o dueño con app vieja → el pedido se queda en su chat como antes", async () => {
  const data = { id: "m8", senderId: "cus", message: "Pedido", messageType: "ORDER_ALERT", productStoreId: "own" };
  bc._resetFlagCacheForTests();
  const off = fakeAdmin({ "users/own": { appVersionCode: 99 }, "chat_inbox/own/pending/m8": data });
  assert.equal(await bc.routePendingToBusiness(off, { recipientUid: "own", messageId: "m8", data }), false);
  assert.equal(off.store.has("chat_inbox/own/pending/m8"), true);
  bc._resetFlagCacheForTests();
  const oldApp = fakeAdmin({ ...FLAG_ON, "users/own": { appVersionCode: 95 }, "chat_inbox/own/pending/m8": data });
  assert.equal(await bc.routePendingToBusiness(oldApp, { recipientUid: "own", messageId: "m8", data }), false);
  assert.equal(oldApp.store.has("chat_inbox/own/pending/m8"), true);
  bc._resetFlagCacheForTests();
});

test("enrutador: pedido de versión vieja sale del buzón personal y entra al del negocio (idempotente)", async () => {
  const data = { id: "m9", senderId: "cus", senderName: "Ana", message: "Pedido", messageType: "ORDER_ALERT",
    productStoreId: "own", linkedOrderId: "o1", timestamp: NOW, expiresAt: NOW + 1, requestStatus: "ACCEPTED" };
  bc._resetFlagCacheForTests();
  const admin = fakeAdmin({ ...FLAG_ON, ...PUBLISHED_STORE, "users/own": { appVersionCode: bc.MIN_APP_VERSION_CODE }, "chat_inbox/own/pending/m9": data });
  assert.equal(await bc.routePendingToBusiness(admin, { recipientUid: "own", messageId: "m9", data }), true);
  assert.equal(admin.store.has("chat_inbox/own/pending/m9"), false);
  const copy = admin.store.get("business_inbox/own/threads/cus/messages/m9");
  assert.equal(copy.side, "CUSTOMER");
  assert.equal(copy.expiresAt, undefined);
  assert.equal(await bc.routePendingToBusiness(admin, { recipientUid: "own", messageId: "m9", data }), true);
  assert.equal(await bc.routePendingToBusiness(admin, { recipientUid: "own", messageId: "x", data: { senderId: "amigo", message: "hola" } }), false);
});

test("lectura del equipo → ✓✓ azul solo si avanzó", async () => {
  const admin = fakeAdmin();
  const r = await bc.handleThreadUpdated(admin, { ownerUid: "own", customerUid: "cus",
    before: { businessReadAt: 1 }, after: { businessReadAt: NOW, customerChatId: "biz_own_cus" } });
  assert.equal(r.readAt, NOW);
  assert.equal(admin.store.get("chat_status/biz_own_cus").lastReadAt.own, NOW);
  const s = await bc.handleThreadUpdated(admin, { ownerUid: "own", customerUid: "cus", before: { businessReadAt: NOW }, after: { businessReadAt: NOW, status: "DONE" } });
  assert.equal(s.skipped, "no_read_change");
});
