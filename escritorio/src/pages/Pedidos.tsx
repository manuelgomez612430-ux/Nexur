import { useState } from "react";
import { auth } from "../lib/firebase";
import { NEXT_ACTION, setOrderStatus, STATUS_LABEL } from "../lib/data";
import { fecha, soles } from "../lib/format";
import type { Order, OrderStatus } from "../lib/types";

const TABS: { id: string; label: string; match: (s: OrderStatus) => boolean }[] = [
  { id: "PENDING", label: "Nuevos", match: (s) => s === "PENDING" },
  { id: "ACTIVE", label: "En proceso", match: (s) => s === "ACCEPTED" || s === "EN_ROUTE" },
  { id: "DONE", label: "Entregados", match: (s) => s === "DELIVERED" },
  { id: "CLOSED", label: "Cancelados", match: (s) => s === "CANCELLED" || s === "REJECTED" },
];

export default function Pedidos({ orders }: { uid: string; orders: { data: Order[]; loading: boolean; error: string | null } }) {
  const [tab, setTab] = useState("PENDING");
  const [busy, setBusy] = useState<string | null>(null);
  const [msg, setMsg] = useState("");

  const current = TABS.find((t) => t.id === tab)!;
  const list = orders.data.filter((o) => current.match(o.status));

  const act = async (o: Order, next: OrderStatus) => {
    if ((next === "CANCELLED" || next === "REJECTED") && !confirm("¿Seguro que quieres cancelar este pedido? El cliente será notificado.")) return;
    setBusy(o.id);
    try {
      await setOrderStatus(o, next, auth.currentUser!.uid);
      setMsg("Pedido actualizado con éxito ✅");
      if (next === "EN_ROUTE") openMap(o);
    } catch (e) {
      setMsg("Error: " + (e as Error).message);
    } finally {
      setBusy(null);
      setTimeout(() => setMsg(""), 3000);
    }
  };

  return (
    <div className="page">
      <header className="page-head">
        <div><h1>Pedidos</h1><p className="muted">Se actualizan en tiempo real, igual que en tu celular.</p></div>
      </header>

      <div className="tabs">
        {TABS.map((t) => {
          const n = orders.data.filter((o) => t.match(o.status)).length;
          return (
            <button key={t.id} className={`tab ${tab === t.id ? "active" : ""}`} onClick={() => setTab(t.id)}>
              {t.label} <span className="count">{n}</span>
            </button>
          );
        })}
      </div>

      {msg && <div className="toast">{msg}</div>}
      {orders.error && <div className="error">No se pudieron cargar los pedidos: {orders.error}</div>}
      {!orders.loading && list.length === 0 && <div className="empty">No hay pedidos en esta sección.</div>}

      <div className="orders">
        {list.map((o) => {
          const action = NEXT_ACTION[o.status];
          return (
            <article key={o.id} className={`order-card ${o.status === "PENDING" ? "fresh" : ""}`}>
              <div className="order-top">
                <div>
                  <h3>{o.buyerName || "Cliente"}</h3>
                  <span className="muted tiny">{fecha(o.timestamp)} · #{o.id.slice(-6).toUpperCase()}</span>
                </div>
                <span className={`pill s-${o.status}`}>{STATUS_LABEL[o.status] ?? o.status}</span>
              </div>

              <ul className="items">
                {(o.items || []).map((it, i) => (
                  <li key={i}>
                    <span className="qty">{it.quantity ?? 1}×</span>
                    <span className="grow">{it.productName || "Producto"}</span>
                    <span>{soles(it.total ?? (it.price ?? 0) * (it.quantity ?? 1))}</span>
                  </li>
                ))}
              </ul>

              <div className="order-meta">
                {o.deliveryAddress && <div>📍 {o.deliveryAddress}{o.deliveryReference ? ` — ${o.deliveryReference}` : ""}</div>}
                {o.buyerPhone && <div>📞 {o.buyerPhone}</div>}
              </div>

              <div className="order-total">
                <span className="muted">Delivery {soles(o.deliveryFee)}</span>
                <b>Total {soles((o.totalAmount || 0) + (o.deliveryFee || 0))}</b>
              </div>

              <div className="order-actions">
                {Boolean(o.deliveryLat || o.deliveryAddress) && <button className="btn ghost" onClick={() => openMap(o)}>Ver en mapa</button>}
                {o.buyerPhone && <button className="btn ghost" onClick={() => openWhatsApp(o)}>WhatsApp</button>}
                {o.status === "PENDING" && <button className="btn danger" disabled={busy === o.id} onClick={() => act(o, "REJECTED")}>Rechazar</button>}
                {(o.status === "ACCEPTED" || o.status === "EN_ROUTE") && <button className="btn danger ghost" disabled={busy === o.id} onClick={() => act(o, "CANCELLED")}>Cancelar</button>}
                {action && <button className="btn primary" disabled={busy === o.id} onClick={() => act(o, action.next)}>{busy === o.id ? "…" : action.label}</button>}
              </div>
            </article>
          );
        })}
      </div>
    </div>
  );
}

function openMap(o: Order) {
  const dest = o.deliveryLat ? `${o.deliveryLat},${o.deliveryLng}` : encodeURIComponent(o.deliveryAddress || "");
  if (dest) window.open(`https://www.google.com/maps/dir/?api=1&destination=${dest}&travelmode=driving`, "_blank");
}

function openWhatsApp(o: Order) {
  let phone = (o.buyerPhone || "").replace(/\D/g, "");
  if (phone.length === 9) phone = "51" + phone; // números peruanos
  window.open(`https://wa.me/${phone}`, "_blank");
}
