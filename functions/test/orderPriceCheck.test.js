// Ejecutar: node --test functions/test/orderPriceCheck.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const opc = require("../orderPriceCheck");

/** Firestore mínimo: rutas anidadas con collection().doc().get/set/update. */
function fakeDb(initial = {}) {
  const store = new Map(Object.entries(initial));
  const ref = (path) => ({
    path,
    collection: (c) => ({ doc: (id) => ref(`${path}/${c}/${id}`) }),
    get: async () => ({ exists: store.has(path), data: () => (store.has(path) ? JSON.parse(JSON.stringify(store.get(path))) : undefined) }),
    set: async (data) => store.set(path, JSON.parse(JSON.stringify(data))),
    update: async (data) => {
      if (!store.has(path)) throw new Error("NOT_FOUND");
      store.set(path, { ...store.get(path), ...JSON.parse(JSON.stringify(data)) });
    },
  });
  return { store, collection: (c) => ({ doc: (id) => ref(`${c}/${id}`) }) };
}

const item = (productId, price, quantity = 1) => ({ productId, price, quantity, productName: productId });

test("realUnitPrice usa precioVenta, luego precio, luego price", () => {
  assert.equal(opc.realUnitPrice({ precioVenta: 10, precio: 5 }), 10);
  assert.equal(opc.realUnitPrice({ precio: "7,5" }), 7.5);
  assert.equal(opc.realUnitPrice({ price: 0 }), null);
});

test("evaluateOrder: OK, precio rebajado, total alterado, cantidad inválida y producto no encontrado", () => {
  const prices = new Map([["a", 10], ["b", 2.5]]);
  const ok = opc.evaluateOrder({ items: [item("a", 10, 2), item("b", 2.5, 4)], totalAmount: 30 }, prices);
  assert.equal(ok.status, "OK");
  assert.equal(ok.expectedTotal, 30);

  const cheap = opc.evaluateOrder({ items: [item("a", 1, 2)], totalAmount: 2 }, prices);
  assert.equal(cheap.status, "MISMATCH");
  assert.equal(cheap.expectedTotal, 20);
  assert.equal(cheap.difference, -18);
  assert.equal(cheap.issues[0].reason, "PRICE_DIFFERS");

  const total = opc.evaluateOrder({ items: [item("a", 10, 1)], totalAmount: 1 }, prices);
  assert.equal(total.status, "MISMATCH");
  assert.ok(total.issues.some((i) => i.reason === "TOTAL_NOT_SUM_OF_ITEMS"));

  const qty = opc.evaluateOrder({ items: [item("a", 10, -3)], totalAmount: -30 }, prices);
  assert.equal(qty.status, "MISMATCH");
  assert.equal(qty.issues[0].reason, "BAD_QUANTITY");

  const missing = opc.evaluateOrder({ items: [item("zz", 4, 1)], totalAmount: 4 }, prices);
  assert.equal(missing.status, "UNVERIFIED");
  assert.equal(missing.difference, null);
  assert.equal(missing.unverifiedCount, 1);

  assert.equal(opc.evaluateOrder({ items: [], totalAmount: 0 }, prices).status, "MISMATCH");

  // deliveryFee negativo o inválido → MISMATCH; deliveryFee válido incluido en totalAmount → OK.
  const negFee = opc.evaluateOrder({ items: [item("a", 10, 1)], totalAmount: 5, deliveryFee: -5 }, prices);
  assert.equal(negFee.status, "MISMATCH");
  assert.ok(negFee.issues.some((i) => i.reason === "BAD_DELIVERY_FEE"));
  const okWithFee = opc.evaluateOrder({ items: [item("a", 10, 1)], totalAmount: 15, deliveryFee: 5 }, prices);
  assert.equal(okWithFee.status, "OK");
  assert.equal(okWithFee.expectedTotal, 15);
  assert.equal(okWithFee.deliveryFee, 5);

  // Más de MAX_ITEMS (100) no se trunca silenciosamente: marca MISMATCH.
  const many = Array.from({ length: 101 }, () => item("a", 10, 1));
  const tooMany = opc.evaluateOrder({ items: many, totalAmount: 1010 }, prices);
  assert.equal(tooMany.status, "MISMATCH");
  assert.ok(tooMany.issues.some((i) => i.reason === "TOO_MANY_ITEMS"));

  // Producto sin productId o con precio <= 0 → MISMATCH.
  const noId = opc.evaluateOrder({ items: [item("", 4, 1)], totalAmount: 4 }, prices);
  assert.equal(noId.status, "MISMATCH");
  assert.ok(noId.issues.some((i) => i.reason === "MISSING_PRODUCT_ID"));
});

test("handleOrderWrite: al crear marca el pedido, guarda la copia y restaura si lo alteran", async () => {
  const order = { buyerId: "buyer", storeId: "store", items: [item("p1", 3, 2), item("s1", 50, 1)], totalAmount: 56, status: "PENDING" };
  const db = fakeDb({
    "users/store/inventory/p1": { precioVenta: 3 },
    "users/store/products/s1": { precio: 80 },
    "orders/o1": order,
  });

  const r = await opc.handleOrderWrite({ db, orderId: "o1", before: null, after: order, now: 1000 });
  assert.equal(r.action, "CHECKED");
  const saved = db.store.get("orders/o1").priceCheck;
  assert.equal(saved.status, "MISMATCH");
  assert.equal(saved.expectedTotal, 86);
  assert.equal(db.store.get("order_price_checks/o1").storeId, "store");

  // Nuestra propia escritura no se repite.
  const after1 = db.store.get("orders/o1");
  assert.equal((await opc.handleOrderWrite({ db, orderId: "o1", before: order, after: after1 })).action, "NONE");

  // El comprador lo cambia a OK: se restaura.
  const tampered = { ...after1, priceCheck: { ...after1.priceCheck, status: "OK", difference: 0 } };
  db.store.set("orders/o1", tampered);
  assert.equal((await opc.handleOrderWrite({ db, orderId: "o1", before: after1, after: tampered })).action, "RESTORED");
  assert.equal(db.store.get("orders/o1").priceCheck.status, "MISMATCH");

  // Borrado del campo: también se restaura.
  const removed = { ...db.store.get("orders/o1") };
  delete removed.priceCheck;
  db.store.set("orders/o1", removed);
  assert.equal((await opc.handleOrderWrite({ db, orderId: "o1", before: after1, after: removed })).action, "RESTORED");
});

test("handleOrderWrite: pedidos viejos sin copia y pedidos borrados no se tocan", async () => {
  const db = fakeDb({ "orders/old": { storeId: "s", items: [], totalAmount: 0 } });
  const old = db.store.get("orders/old");
  assert.equal((await opc.handleOrderWrite({ db, orderId: "old", before: old, after: { ...old, status: "ACCEPTED" } })).action, "NONE");
  assert.equal(db.store.get("orders/old").priceCheck, undefined);
  assert.equal((await opc.handleOrderWrite({ db, orderId: "old", before: old, after: null })).action, "NONE");
});
