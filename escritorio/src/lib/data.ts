import {
  addDoc, collection, deleteDoc, doc, orderBy, query, serverTimestamp, setDoc, updateDoc, where,
} from "firebase/firestore";
import { db } from "./firebase";
import type { Order, OrderStatus, Product } from "./types";

// ---- Rutas (idénticas a SyncManager.kt) ----
export const settingsCol = (uid: string) => collection(db, "users", uid, "settings");
export const inventoryCol = (uid: string) => collection(db, "users", uid, "inventory");
export const salesCol = (uid: string) => collection(db, "users", uid, "sales");
export const customersCol = (uid: string) => collection(db, "users", uid, "customers");
export const storeOrdersQuery = (uid: string) =>
  query(collection(db, "orders"), where("storeId", "==", uid), orderBy("timestamp", "desc"));

// ---- Productos ----
// Se escribe con merge y timestamp nuevo: la política de sincronización de la app
// (SyncCompatibilityPolicy) compara timestamps, así el celular acepta el cambio remoto.
export async function saveProduct(uid: string, p: Product) {
  const clean: Record<string, unknown> = {
    id: p.id,
    codigo: p.codigo ?? "",
    nombre: p.nombre.trim(),
    categoria: p.categoria ?? "",
    stock: Math.trunc(Number(p.stock) || 0),
    precioCosto: Number(p.precioCosto) || 0,
    precioVenta: Number(p.precioVenta) || 0,
    descripcion: p.descripcion ?? "",
    location: p.location ?? "",
    publishToMarketplace: Boolean(p.publishToMarketplace),
    timestamp: Date.now(),
  };
  await setDoc(doc(inventoryCol(uid), p.id), clean, { merge: true });
}

/** Igual que deleteProductFromCloud(): borra de inventory y del espejo products. */
export async function deleteProduct(uid: string, productId: string) {
  await deleteDoc(doc(inventoryCol(uid), productId));
  await deleteDoc(doc(db, "users", uid, "products", productId)).catch(() => {});
}

// ---- Pedidos (mismo flujo que DeliveriesActivity.kt) ----
const BUYER_NOTICE: Partial<Record<OrderStatus, (store: string) => { title: string; content: string }>> = {
  ACCEPTED: (s) => ({ title: "¡Pedido Aceptado! ✅", content: `Tu pedido en ${s} ha sido aceptado y se está preparando.` }),
  EN_ROUTE: (s) => ({ title: "¡Pedido en Camino! 🛵", content: `Tu pedido de ${s} ya salió y está en camino a tu ubicación.` }),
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

export const NEXT_ACTION: Partial<Record<OrderStatus, { label: string; next: OrderStatus }>> = {
  PENDING: { label: "Aceptar pedido", next: "ACCEPTED" },
  ACCEPTED: { label: "Salir a entregar", next: "EN_ROUTE" },
  EN_ROUTE: { label: "Marcar entregado", next: "DELIVERED" },
};

export const STATUS_LABEL: Record<string, string> = {
  PENDING: "Nuevo",
  ACCEPTED: "Aceptado",
  EN_ROUTE: "En camino",
  DELIVERED: "Entregado",
  CANCELLED: "Cancelado",
  REJECTED: "Rechazado",
};
