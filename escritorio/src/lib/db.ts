import {
  addDoc, collection, doc, orderBy, query, serverTimestamp, setDoc, updateDoc, where, writeBatch,
  type DocumentData, type Query,
} from "firebase/firestore";
import { db } from "./firebase";
import type { Order, OrderStatus } from "./types";

/**
 * Metadatos que exige SyncCompatibilityPolicy (syncSchemaVersion = 2) de la app Android:
 * con `syncUpdatedAt` más nuevo, el celular acepta el cambio remoto aunque tenga
 * trabajo offline pendiente. Sin él, el celular podría ignorar lo hecho desde la PC.
 */
const DEVICE_ID = (() => {
  try {
    const k = "nexur_desktop_device_id";
    let v = localStorage.getItem(k);
    if (!v) {
      v = "pc_" + Math.random().toString(16).slice(2, 14);
      localStorage.setItem(k, v);
    }
    return v;
  } catch {
    return "pc_desktop";
  }
})();

export const syncMeta = () => {
  const now = Date.now();
  return {
    updatedAt: now,
    syncUpdatedAt: now,
    // Hora del servidor: la usa la app Android para pedir solo lo que cambió (sincronización por cambios).
    syncServerAt: serverTimestamp(),
    syncSchemaVersion: 2,
    syncAppVersion: 0,
    syncDeviceId: DEVICE_ID,
  };
};

export const col = (uid: string, name: string) => collection(db, "users", uid, name);
export const ref = (uid: string, name: string, id: string) => doc(db, "users", uid, name, id);

/** Crea o actualiza (merge) un documento de negocio con los metadatos de sincronización. */
export async function put(uid: string, name: string, id: string, data: Record<string, unknown>) {
  await setDoc(ref(uid, name, id), { ...clean(data), id, ...syncMeta() }, { merge: true });
}

/** Borrado lógico: la app lo interpreta como APPLY_REMOTE_DELETE. */
export async function remove(uid: string, name: string, id: string) {
  await setDoc(ref(uid, name, id), { deleted: true, ...syncMeta() }, { merge: true });
}

/** Varias escrituras atómicas (venta + stock + historial, préstamo + cuotas...). */
export async function putMany(uid: string, ops: { name: string; id: string; data: Record<string, unknown> }[]) {
  for (let i = 0; i < ops.length; i += 400) {
    const batch = writeBatch(db);
    ops.slice(i, i + 400).forEach((o) =>
      batch.set(ref(uid, o.name, o.id), { ...clean(o.data), id: o.id, ...syncMeta() }, { merge: true })
    );
    await batch.commit();
  }
}

function clean(d: Record<string, unknown>) {
  const out: Record<string, unknown> = {};
  for (const [k, v] of Object.entries(d)) if (v !== undefined) out[k] = v;
  return out;
}

export const newId = () => crypto.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(16).slice(2)}`;

export async function logMovement(uid: string, type: string, title: string, description: string, value: string, colorHex = "#7C3AED") {
  const id = newId();
  await put(uid, "movement_logs", id, { type, title, description, value, colorHex, iconRes: 0, timestamp: Date.now(), deleted: false });
}

// ---------- Pedidos (colección global, igual que DeliveriesActivity) ----------
export const storeOrdersQuery = (uid: string): Query<DocumentData> =>
  query(collection(db, "orders"), where("storeId", "==", uid), orderBy("timestamp", "desc"));

const BUYER_NOTICE: Partial<Record<OrderStatus, (s: string) => { title: string; content: string }>> = {
  ACCEPTED: (s) => ({ title: "¡Pedido Aceptado! ✅", content: `Tu pedido en ${s} ha sido aceptado y se está preparando.` }),
  EN_ROUTE: (s) => ({ title: "¡Pedido en Camino! 🛵", content: `Tu pedido de ${s} ya salió y está en camino a tu ubicación.` }),
  DELIVERED: (s) => ({ title: "¡Pedido Entregado! 🎉", content: `Tu pedido de ${s} fue entregado. ¡Gracias por tu compra!` }),
  CANCELLED: (s) => ({ title: "Pedido Cancelado 🚫", content: `Lo sentimos, tu pedido en ${s} ha sido cancelado.` }),
  REJECTED: (s) => ({ title: "Pedido Cancelado 🚫", content: `Lo sentimos, tu pedido en ${s} ha sido cancelado.` }),
};

export async function setOrderStatus(order: Order, status: OrderStatus, myUid: string) {
  const updates: Record<string, unknown> = { status };
  if (status === "EN_ROUTE") updates.deliveryPersonId = myUid;
  await updateDoc(doc(db, "orders", order.id), updates);
  const notice = BUYER_NOTICE[status];
  if (notice && order.buyerId) {
    await addDoc(collection(db, "users", order.buyerId, "messages"), {
      ...notice(order.storeName || "la tienda"),
      timestamp: serverTimestamp(),
      type: "SYSTEM",
      senderId: myUid,
    }).catch(() => {});
  }
}
