import { useMemo } from "react";
import { inventoryCol, salesCol, STATUS_LABEL } from "../lib/data";
import { useLive } from "../lib/useLive";
import { fecha, isRemoved, soles, startOfDay, startOfMonth, toMillis } from "../lib/format";
import type { Order, Product, Sale } from "../lib/types";
import type { Page } from "../components/Sidebar";

const LOW_STOCK = 5;

export default function Dashboard({ uid, orders, onGo }: { uid: string; orders: Order[]; onGo: (p: Page) => void }) {
  const sales = useLive<Sale>(salesCol(uid), [uid]);
  const products = useLive<Product>(inventoryCol(uid), [uid]);

  const stats = useMemo(() => {
    const valid = sales.data.filter((s) => !isRemoved(s));
    const today = startOfDay();
    const month = startOfMonth();
    const sum = (arr: Sale[]) => arr.reduce((a, s) => a + (Number(s.total) || 0), 0);
    const profit = (arr: Sale[]) =>
      arr.reduce((a, s) => a + (Number(s.total) || 0) - (Number(s.costoUnitario) || 0) * (Number(s.cantidad) || 0), 0);
    const todaySales = valid.filter((s) => toMillis(s.timestamp) >= today);
    const monthSales = valid.filter((s) => toMillis(s.timestamp) >= month);

    // Ventas de los últimos 14 días para el gráfico
    const days = Array.from({ length: 14 }, (_, i) => {
      const d = new Date();
      d.setDate(d.getDate() - (13 - i));
      const from = startOfDay(d);
      const to = from + 86_400_000;
      return {
        label: d.toLocaleDateString("es-PE", { day: "2-digit", month: "short" }),
        total: sum(valid.filter((s) => { const t = toMillis(s.timestamp); return t >= from && t < to; })),
      };
    });

    const top = new Map<string, { name: string; qty: number; total: number }>();
    monthSales.forEach((s) => {
      const k = s.productId || s.nombreProducto || "—";
      const cur = top.get(k) ?? { name: s.nombreProducto || "Producto", qty: 0, total: 0 };
      cur.qty += Number(s.cantidad) || 0;
      cur.total += Number(s.total) || 0;
      top.set(k, cur);
    });

    const activeProducts = products.data.filter((p) => !isRemoved(p));
    return {
      today: sum(todaySales),
      todayCount: todaySales.length,
      month: sum(monthSales),
      monthProfit: profit(monthSales),
      days,
      top: [...top.values()].sort((a, b) => b.total - a.total).slice(0, 5),
      lowStock: activeProducts.filter((p) => Number(p.stock) <= LOW_STOCK).sort((a, b) => a.stock - b.stock),
      productCount: activeProducts.length,
    };
  }, [sales.data, products.data]);

  const pending = orders.filter((o) => o.status === "PENDING");
  const maxDay = Math.max(1, ...stats.days.map((d) => d.total));

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>Resumen de hoy</h1>
          <p className="muted">{new Date().toLocaleDateString("es-PE", { weekday: "long", day: "numeric", month: "long" })}</p>
        </div>
      </header>

      <section className="kpis">
        <Kpi tone="purple" label="Ventas de hoy" value={soles(stats.today)} sub={`${stats.todayCount} venta(s)`} />
        <Kpi label="Ventas del mes" value={soles(stats.month)} sub={`Ganancia estimada ${soles(stats.monthProfit)}`} />
        <Kpi label="Pedidos nuevos" value={String(pending.length)} sub="Esperando respuesta" onClick={() => onGo("pedidos")} alert={pending.length > 0} />
        <Kpi label="Productos" value={String(stats.productCount)} sub={`${stats.lowStock.length} con stock bajo`} onClick={() => onGo("productos")} />
      </section>

      <section className="grid-2">
        <div className="card">
          <h3>Ventas · últimos 14 días</h3>
          <div className="bars">
            {stats.days.map((d) => (
              <div className="bar-col" key={d.label} title={`${d.label}: ${soles(d.total)}`}>
                <div className="bar" style={{ height: `${Math.max(3, (d.total / maxDay) * 100)}%` }} />
                <span>{d.label.split(" ")[0]}</span>
              </div>
            ))}
          </div>
        </div>

        <div className="card">
          <h3>Más vendidos del mes</h3>
          {stats.top.length === 0 && <p className="muted">Aún no hay ventas este mes.</p>}
          <ol className="rank">
            {stats.top.map((t, i) => (
              <li key={i}><span className="rank-n">{i + 1}</span><span className="grow">{t.name}</span><span className="muted">{t.qty} u.</span><b>{soles(t.total)}</b></li>
            ))}
          </ol>
        </div>
      </section>

      <section className="grid-2">
        <div className="card">
          <h3>Pedidos recientes</h3>
          {orders.length === 0 && <p className="muted">Sin pedidos todavía.</p>}
          <ul className="list">
            {orders.slice(0, 6).map((o) => (
              <li key={o.id} onClick={() => onGo("pedidos")}>
                <span className="grow"><b>{o.buyerName || "Cliente"}</b><br /><span className="muted tiny">{fecha(o.timestamp)}</span></span>
                <span className={`pill s-${o.status}`}>{STATUS_LABEL[o.status] ?? o.status}</span>
                <b>{soles((o.totalAmount || 0) + (o.deliveryFee || 0))}</b>
              </li>
            ))}
          </ul>
        </div>
        <div className="card">
          <h3>Stock bajo (≤ {LOW_STOCK})</h3>
          {stats.lowStock.length === 0 && <p className="muted">Todo en orden 👌</p>}
          <ul className="list">
            {stats.lowStock.slice(0, 8).map((p) => (
              <li key={p.id}><span className="grow">{p.nombre}</span><span className={`pill ${p.stock <= 0 ? "s-CANCELLED" : "s-PENDING"}`}>{p.stock} u.</span></li>
            ))}
          </ul>
        </div>
      </section>
    </div>
  );
}

function Kpi(p: { label: string; value: string; sub: string; tone?: "purple"; onClick?: () => void; alert?: boolean }) {
  return (
    <div className={`kpi ${p.tone ?? ""} ${p.onClick ? "clickable" : ""} ${p.alert ? "alert" : ""}`} onClick={p.onClick}>
      <div className="kpi-label">{p.label}</div>
      <div className="kpi-value">{p.value}</div>
      <div className="kpi-sub">{p.sub}</div>
    </div>
  );
}
