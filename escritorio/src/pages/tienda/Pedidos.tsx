import { useState } from "react";
import { useApp } from "../../lib/app";
import { useLive } from "../../lib/useLive";
import { setOrderStatus, storeOrdersQuery } from "../../lib/db";
import { fecha, phoneLink, soles, toMillis } from "../../lib/format";
import type { Order, OrderStatus } from "../../lib/types";
import { Empty, Kpi, PageHead, Pill, Skeleton, Tabs } from "../../components/ui";

const LABEL: Record<string, string> = { PENDING: "Nuevo", ACCEPTED: "Aceptado", EN_ROUTE: "En camino", DELIVERED: "Entregado", CANCELLED: "Cancelado", REJECTED: "Rechazado" };
const TONE: Record<string, string> = { PENDING: "amber", ACCEPTED: "blue", EN_ROUTE: "purple", DELIVERED: "green", CANCELLED: "red", REJECTED: "red" };
const NEXT: Partial<Record<OrderStatus, { label: string; next: OrderStatus }>> = {
  PENDING: { label: "✓ Aceptar pedido", next: "ACCEPTED" },
  ACCEPTED: { label: "🛵 Salir a entregar", next: "EN_ROUTE" },
  EN_ROUTE: { label: "✔ Marcar entregado", next: "DELIVERED" },
};
type Tab = "PENDING" | "ACTIVE" | "DONE" | "CLOSED";
const MATCH: Record<Tab, (s: OrderStatus) => boolean> = {
  PENDING: (s) => s === "PENDING",
  ACTIVE: (s) => s === "ACCEPTED" || s === "EN_ROUTE",
  DONE: (s) => s === "DELIVERED",
  CLOSED: (s) => s === "CANCELLED" || s === "REJECTED",
};

export default function Pedidos() {
  const app = useApp();
  const orders = useLive<Order>(`orders/${app.uid}`, () => storeOrdersQuery(app.uid));
  const [tab, setTab] = useState<Tab>("PENDING");
  const [busy, setBusy] = useState<string | null>(null);
  const list = orders.data.filter((o) => MATCH[tab](o.status));
  const count = (t: Tab) => orders.data.filter((o) => MATCH[t](o.status)).length;
  const delivered = orders.data.filter((o) => o.status === "DELIVERED");
  const month = new Date(new Date().getFullYear(), new Date().getMonth(), 1).getTime();
  const monthDelivered = delivered.filter((o) => toMillis(o.timestamp) >= month);

  const act = async (o: Order, next: OrderStatus) => {
    if ((next === "CANCELLED" || next === "REJECTED") && !(await app.confirm(next === "REJECTED" ? "¿Rechazar este pedido?" : "¿Cancelar este pedido?", "El cliente recibirá un aviso en su app.", { danger: true, okText: next === "REJECTED" ? "Rechazar" : "Cancelar pedido" }))) return;
    setBusy(o.id);
    await app.run(() => setOrderStatus(o, next, app.uid), `Pedido ${LABEL[next].toLowerCase()} ✅`);
    if (next === "EN_ROUTE") openMap(o);
    setBusy(null);
  };

  return (
    <div className="page">
      <PageHead title="Pedidos" sub="Del Mercado GoMezMart · se actualizan en tiempo real y te avisamos con sonido." />
      <section className="kpis">
        <Kpi tone={count("PENDING") ? "amber" : undefined} icon="🔔" label="Nuevos" value={count("PENDING")} alert={count("PENDING") > 0} />
        <Kpi icon="🛵" label="En proceso" value={count("ACTIVE")} />
        <Kpi icon="✅" label="Entregados este mes" value={monthDelivered.length} sub={soles(monthDelivered.reduce((a, o) => a + (o.totalAmount || 0), 0))} />
        <Kpi icon="🧾" label="Ticket promedio" value={soles(delivered.length ? delivered.reduce((a, o) => a + (o.totalAmount || 0), 0) / delivered.length : 0)} />
      </section>

      <Tabs value={tab} onChange={setTab} items={[
        { id: "PENDING", label: "Nuevos", count: count("PENDING") },
        { id: "ACTIVE", label: "En proceso", count: count("ACTIVE") },
        { id: "DONE", label: "Entregados", count: count("DONE") },
        { id: "CLOSED", label: "Cancelados", count: count("CLOSED") },
      ]} />

      {orders.error && <div className="error">No se pudieron cargar los pedidos: {orders.error}</div>}
      {orders.loading ? <Skeleton /> : list.length === 0 ? <Empty icon="🛵" title="No hay pedidos aquí" text={tab === "PENDING" ? "Cuando un cliente haga un pedido sonará una alerta." : undefined} /> : (
        <div className="orders">
          {list.map((o) => {
            const a = NEXT[o.status];
            const wa = phoneLink(o.buyerPhone);
            return (
              <article key={o.id} className={`order-card ${o.status === "PENDING" ? "fresh" : ""}`}>
                <div className="order-top">
                  <div className="avatar">{(o.buyerName || "C").charAt(0).toUpperCase()}</div>
                  <div className="grow">
                    <h3>{o.buyerName || "Cliente"}</h3>
                    <span className="muted tiny">{fecha(o.timestamp)} · #{o.id.slice(-6).toUpperCase()}</span>
                  </div>
                  <Pill tone={TONE[o.status]}>{LABEL[o.status] ?? o.status}</Pill>
                </div>
                <ul className="items">
                  {(o.items || []).map((it, i) => (
                    <li key={i}>
                      {it.photoUrl ? <img src={it.photoUrl} alt="" className="thumb xs" /> : null}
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
                  <span className="muted">Productos {soles(o.totalAmount)} + delivery {soles(o.deliveryFee)}</span>
                  <b>{soles((o.totalAmount || 0) + (o.deliveryFee || 0))}</b>
                </div>
                <div className="order-actions">
                  {Boolean(o.deliveryLat || o.deliveryAddress) && <button className="btn ghost sm" onClick={() => openMap(o)}>🗺 Mapa</button>}
                  {wa && <button className="btn ghost sm" onClick={() => window.open(wa, "_blank")}>💬 WhatsApp</button>}
                  <span className="grow" />
                  {o.status === "PENDING" && <button className="btn danger ghost sm" disabled={busy === o.id} onClick={() => act(o, "REJECTED")}>Rechazar</button>}
                  {(o.status === "ACCEPTED" || o.status === "EN_ROUTE") && <button className="btn danger ghost sm" disabled={busy === o.id} onClick={() => act(o, "CANCELLED")}>Cancelar</button>}
                  {a && <button className="btn primary sm" disabled={busy === o.id} onClick={() => act(o, a.next)}>{busy === o.id ? "…" : a.label}</button>}
                </div>
              </article>
            );
          })}
        </div>
      )}
    </div>
  );
}

function openMap(o: Order) {
  const dest = o.deliveryLat ? `${o.deliveryLat},${o.deliveryLng}` : encodeURIComponent(o.deliveryAddress || "");
  if (dest) window.open(`https://www.google.com/maps/dir/?api=1&destination=${dest}&travelmode=driving`, "_blank");
}
