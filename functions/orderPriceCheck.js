/**
 * Control de precios de pedidos (`orders/{orderId}`).
 *
 * El comprador crea el pedido desde su teléfono con los precios que trae la app, así que una app
 * modificada podría mandar precios o total más bajos. Este módulo recalcula el subtotal con el
 * precio REAL del inventario de la tienda (`users/{storeId}/inventory|products/{productId}`) y deja
 * el resultado en el pedido como `priceCheck` para que la tienda lo vea. No bloquea el pedido.
 *
 * La copia buena se guarda también en `order_price_checks/{orderId}` (sin acceso desde la app): si
 * alguien cambia o borra `priceCheck` del pedido, el trigger lo vuelve a poner.
 *
 * Firestore se inyecta para probarlo sin emuladores (test/orderPriceCheck.test.js).
 */

const CHECKS_COLLECTION = "order_price_checks";
const PRODUCT_COLLECTIONS = ["inventory", "products"];
const PRICE_FIELDS = ["precioVenta", "precio", "price"];
const TOLERANCE = 0.01;
const MAX_ITEMS = 100;
const MAX_QUANTITY = 9999;

const STATUS = { OK: "OK", MISMATCH: "MISMATCH", UNVERIFIED: "UNVERIFIED" };

function toNumberOrNull(raw) {
  if (raw === null || raw === undefined || raw === "") return null;
  const n = typeof raw === "number" ? raw : Number(String(raw).replace(",", "."));
  return Number.isFinite(n) ? n : null;
}

/** Mismo orden de campos que usa el Mercado (precioVenta → precio → price). */
function realUnitPrice(productData) {
  for (const f of PRICE_FIELDS) {
    const n = toNumberOrNull(productData?.[f]);
    if (n !== null && n > 0) return n;
  }
  return null;
}

function round2(n) {
  return Math.round(n * 100) / 100;
}

/**
 * Compara el pedido con los precios reales. Pura.
 * @param {object} order datos del pedido
 * @param {Map<string, number|null>} realPrices productId → precio real (null = no encontrado)
 */
function evaluateOrder(order, realPrices) {
  const items = Array.isArray(order?.items) ? order.items.slice(0, MAX_ITEMS) : [];
  const declaredTotal = toNumberOrNull(order?.totalAmount) ?? 0;
  const issues = [];
  let expected = 0;
  let declaredSum = 0;
  let missing = 0;

  if (items.length === 0) issues.push({ reason: "NO_ITEMS" });

  for (const item of items) {
    const productId = String(item?.productId || "").trim();
    const qtyRaw = toNumberOrNull(item?.quantity);
    const declaredPrice = toNumberOrNull(item?.price) ?? 0;
    const quantityOk = qtyRaw !== null && Number.isInteger(qtyRaw) && qtyRaw >= 1 && qtyRaw <= MAX_QUANTITY;
    const quantity = quantityOk ? qtyRaw : 0;
    declaredSum += declaredPrice * quantity;
    if (!quantityOk) {
      issues.push({ productId, reason: "BAD_QUANTITY", quantity: qtyRaw });
      continue;
    }
    const real = productId ? realPrices.get(productId) : null;
    if (real === null || real === undefined) {
      missing += 1;
      issues.push({ productId, reason: "NOT_FOUND" });
      expected += declaredPrice * quantity; // sin dato real se asume el declarado
      continue;
    }
    expected += real * quantity;
    if (Math.abs(real - declaredPrice) > TOLERANCE) {
      issues.push({ productId, reason: "PRICE_DIFFERS", declaredPrice: round2(declaredPrice), realPrice: round2(real), quantity });
    }
  }

  expected = round2(expected);
  const difference = round2(declaredTotal - expected);
  if (Math.abs(declaredTotal - round2(declaredSum)) > TOLERANCE) {
    issues.push({ reason: "TOTAL_NOT_SUM_OF_ITEMS", declaredTotal: round2(declaredTotal), itemsSum: round2(declaredSum) });
  }

  const hardIssue = issues.some((i) => i.reason !== "NOT_FOUND");
  let status = STATUS.OK;
  if (hardIssue || Math.abs(difference) > TOLERANCE) status = STATUS.MISMATCH;
  else if (missing > 0) status = STATUS.UNVERIFIED;

  return {
    status,
    declaredTotal: round2(declaredTotal),
    expectedTotal: expected,
    difference,
    issues: issues.slice(0, 20),
  };
}

/** Lee los precios reales de los productos del pedido en el inventario de la tienda. */
async function loadRealPrices(db, storeId, items) {
  const ids = Array.from(
    new Set((Array.isArray(items) ? items.slice(0, MAX_ITEMS) : []).map((i) => String(i?.productId || "").trim()).filter(Boolean))
  );
  const prices = new Map();
  await Promise.all(
    ids.map(async (pid) => {
      if (pid.includes("/")) {
        prices.set(pid, null);
        return;
      }
      for (const coll of PRODUCT_COLLECTIONS) {
        const snap = await db.collection("users").doc(storeId).collection(coll).doc(pid).get();
        if (snap.exists) {
          prices.set(pid, realUnitPrice(snap.data()));
          return;
        }
      }
      prices.set(pid, null);
    })
  );
  return prices;
}

function sameCheck(a, b) {
  if (!a || !b) return false;
  return (
    a.status === b.status &&
    a.expectedTotal === b.expectedTotal &&
    a.declaredTotal === b.declaredTotal &&
    a.difference === b.difference &&
    a.checkedAt === b.checkedAt &&
    Object.keys(a).length === Object.keys(b).length &&
    JSON.stringify(a.issues || []) === JSON.stringify(b.issues || [])
  );
}

/**
 * Trigger de `orders/{orderId}`:
 * - al crearse: calcula `priceCheck`, lo guarda en el pedido y en order_price_checks;
 * - después: si `priceCheck` del pedido no coincide con la copia guardada, lo restaura.
 * Pedidos anteriores al despliegue (sin copia guardada) no se tocan.
 */
async function handleOrderWrite({ db, orderId, before, after, now = Date.now() }) {
  if (!orderId || !after) return { action: "NONE" };
  const checkRef = db.collection(CHECKS_COLLECTION).doc(orderId);
  const orderRef = db.collection("orders").doc(orderId);

  if (!before) {
    const storeId = String(after.storeId || "").trim();
    if (!storeId || storeId.includes("/")) return { action: "NONE", reason: "NO_STORE" };
    const prices = await loadRealPrices(db, storeId, after.items);
    const result = evaluateOrder(after, prices);
    const priceCheck = { ...result, checkedAt: now };
    await checkRef.set({ orderId, storeId, buyerId: String(after.buyerId || ""), ...priceCheck });
    await orderRef.update({ priceCheck });
    return { action: "CHECKED", priceCheck };
  }

  const saved = await checkRef.get();
  if (!saved.exists) return { action: "NONE", reason: "NO_SAVED_CHECK" };
  const data = saved.data() || {};
  const canonical = {
    status: data.status,
    declaredTotal: data.declaredTotal,
    expectedTotal: data.expectedTotal,
    difference: data.difference,
    issues: Array.isArray(data.issues) ? data.issues : [],
    checkedAt: data.checkedAt,
  };
  if (sameCheck(after.priceCheck, canonical)) return { action: "NONE" };
  await orderRef.update({ priceCheck: canonical });
  return { action: "RESTORED" };
}

module.exports = {
  CHECKS_COLLECTION,
  STATUS,
  TOLERANCE,
  realUnitPrice,
  evaluateOrder,
  loadRealPrices,
  handleOrderWrite,
};
