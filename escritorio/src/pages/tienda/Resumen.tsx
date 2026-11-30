import { useMemo } from "react";
import { useApp, useCol } from "../../lib/app";
import { useLive } from "../../lib/useLive";
import { storeOrdersQuery } from "../../lib/db";
import { DAY, fecha, num, pct, soles, startOfDay, startOfMonth, toMillis } from "../../lib/format";
import type { Debtor, Expense, MovementLog, Order, Product, Sale } from "../../lib/types";
import { Bars, Card, Donut, Empty, Kpi, PageHead, PALETTE, Pill } from "../../components/ui";

const LOW = 5;
const PAY_LABEL: Record<string, string> = { EFECTIVO: "Efectivo", DIGITAL: "Yape/Plin", TARJETA: "Tarjeta" };

export default function Resumen({ go }: { go: (id: string) => void }) {
  const { uid, storeName } = useApp();
  const sales = useCol<Sale>("sales");
  const products = useCol<Product>("inventory");
  const expenses = useCol<Expense>("expenses");
  const debtors = useCol<Debtor>("debtors");
  const logs = useCol<MovementLog>("movement_logs");
  const orders = useLive<Order>(`orders/${uid}`, () => storeOrdersQuery(uid));

  const s = useMemo(() => {
    const today = startOfDay(), month = startOfMonth();
    const prevMonthStart = startOfMonth(new Date(new Date().getFullYear(), new Date().getMonth() - 1, 1));
    const dayOfMonth = new Date().getDate();
    const sum = (a: Sale[]) => a.reduce((x, v) => x + num(v.total), 0);
    const cost = (a: Sale[]) => a.reduce((x, v) => x + num(v.costoUnitario) * num(v.cantidad), 0);
    const ts = (v: Sale) => toMillis(v.timestamp);
    const todayS = sales.data.filter((v) => ts(v) >= today);
    const yestS = sales.data.filter((v) => ts(v) >= today - DAY && ts(v) < today);
    const monthS = sales.data.filter((v) => ts(v) >= month);
    const prevS = sales.data.filter((v) => ts(v) >= prevMonthStart && ts(v) < prevMonthStart + dayOfMonth * DAY);
    const monthExp = expenses.data.filter((e) => toMillis(e.fecha) >= month && e.paid !== false && !e.personal).reduce((x, e) => x + num(e.monto), 0);
    const tickets = (a: Sale[]) => new Set(a.map((v) => v.transactionId || v.id)).size;

    const days = Array.from({ length: 14 }, (_, i) => {
      const from = today - (13 - i) * DAY;
      return { label: new Date(from).toLocaleDateString("es-PE", { day: "2-digit" }), value: sum(sales.data.filter((v) => ts(v) >= from && ts(v) < from + DAY)) };
    });

    const byPay = new Map<string, number>();
    monthS.forEach((v) => byPay.set(v.paymentMethod || "EFECTIVO", (byPay.get(v.paymentMethod || "EFECTIVO") ?? 0) + num(v.total)));

    const top = new Map<string, { name: string; qty: number; total: number }>();
    monthS.forEach((v) => {
      const k = v.productId || v.nombreProducto || "—";
      const c = top.get(k) ?? { name: v.nombreProducto || "Producto", qty: 0, total: 0 };
      c.qty += num(v.cantidad); c.total += num(v.total); top.set(k, c);
    });

    const monthTotal = sum(monthS);
    const prevTotal = sum(prevS);
    return {
      today: sum(todayS), todayTickets: tickets(todayS), yesterday: sum(yestS),
      month: monthTotal, monthCost: cost(monthS), monthExp, prevTotal,
      growth: prevTotal ? Math.round(((monthTotal - prevTotal) / prevTotal) * 100) : null,
      days,
      pay: [...byPay.entries()].map(([k, v], i) => ({ label: PAY_LABEL[k] ?? k, value: v, color: PALETTE[i] })),
      top: [...top.values()].sort((a, b) => b.total - a.total).slice(0, 6),
      low: products.data.filter((p) => num(p.stock) <= LOW).sort((a, b) => a.stock - b.stock),
      inventoryValue: products.data.reduce((x, p) => x + num(p.precioCosto) * Math.max(0, num(p.stock)), 0),
      debt: debtors.data.reduce((x, d) => x + num(d.deudaTotal), 0),
      expiring: products.data.filter((p) => p.expirationDate && p.expirationDate > 0 && p.expirationDate < Date.now() + 15 * DAY),
    };
  }, [sales.data, products.data, expenses.data, debtors.data]);

  const pending = orders.data.filter((o) => o.status === "PENDING");
  const profit = s.month - s.monthCost - s.monthExp;
  const hour = new Date().getHours();
  const hello = hour < 12 ? "Buenos días" : hour < 19 ? "Buenas tardes" : "Buenas noches";
  const recent = [...logs.data].sort((a, b) => toMillis(b.timestamp) - toMillis(a.timestamp)).slice(0, 7);

  return (
    <div className="page">
      <PageHead title={`${hello} 👋`} sub={`${storeName} · ${new Date().toLocaleDateString("es-PE", { weekday: "long", day: "numeric", month: "long" })}`}>
        <button className="btn ghost" onClick={() => go("productos")}>+ Producto</button>
        <button className="btn primary" onClick={() => go("caja")}>🧾 Nueva venta <kbd>F2</kbd></button>
      </PageHead>

      {pending.length > 0 && (
        <div className="banner" onClick={() => go("pedidos")}>
          <span className="banner-ic">🛵</span>
          <div className="grow"><b>Tienes {pending.length} pedido(s) esperando respuesta</b><div className="tiny">El cliente está esperando. Acéptalo o recházalo cuanto antes.</div></div>
          <button className="btn primary sm">Ver pedidos</button>
        </div>
      )}

      <section className="kpis">
        <Kpi tone="purple" icon="💵" label="Ventas de hoy" value={soles(s.today)} sub={`${s.todayTickets} ticket(s) · ayer ${soles(s.yesterday)}`} />
        <Kpi icon="📈" label="Ventas del mes" value={soles(s.month)}
          sub={s.growth === null ? "Primer mes con datos" : <span className={s.growth >= 0 ? "up" : "down"}>{s.growth >= 0 ? "▲" : "▼"} {Math.abs(s.growth)}% vs. mes anterior</span>} />
        <Kpi icon="💰" tone={profit >= 0 ? "green" : "red"} label="Utilidad del mes" value={soles(profit)} sub={`Ventas − costo ${soles(s.monthCost)} − gastos ${soles(s.monthExp)}`} />
        <Kpi icon="📒" label="Te deben (fiado)" value={soles(s.debt)} sub="Toca para cobrar" onClick={() => go("deudores")} />
      </section>

      <section className="grid-3">
        <Card title="Ventas · últimos 14 días" className="span-2">
          <Bars data={s.days} format={soles} />
        </Card>
        <Card title="Medios de pago (mes)">
          {s.pay.length ? <Donut parts={s.pay} center={<><b>{soles(s.month)}</b><span className="tiny muted">este mes</span></>} /> : <Empty icon="💳" title="Sin ventas este mes" />}
        </Card>
      </section>

      <section className="grid-3">
        <Card title="Más vendidos del mes">
          {s.top.length === 0 ? <Empty icon="🏆" title="Aún no hay ventas" /> : (
            <ol className="rank">
              {s.top.map((t, i) => (
                <li key={i}><span className="rank-n">{i + 1}</span><span className="grow ellipsis">{t.name}</span><span className="muted tiny">{t.qty} u.</span><b>{soles(t.total)}</b></li>
              ))}
            </ol>
          )}
        </Card>
        <Card title={`Stock bajo (≤ ${LOW})`} actions={<button className="link" onClick={() => go("productos")}>Ver todo</button>}>
          {s.low.length === 0 ? <Empty icon="👌" title="Todo en orden" /> : (
            <ul className="list">
              {s.low.slice(0, 7).map((p) => <li key={p.id}><span className="grow ellipsis">{p.nombre}</span><Pill tone={p.stock <= 0 ? "red" : "amber"}>{p.stock <= 0 ? "Agotado" : `${p.stock} u.`}</Pill></li>)}
            </ul>
          )}
          {s.expiring.length > 0 && <div className="note warn">⏰ {s.expiring.length} producto(s) vencen en menos de 15 días</div>}
        </Card>
        <Card title="Actividad reciente" actions={<button className="link" onClick={() => go("movimientos")}>Ver todo</button>}>
          {recent.length === 0 ? <Empty icon="🕘" title="Sin movimientos" /> : (
            <ul className="timeline">
              {recent.map((l) => (
                <li key={l.id}>
                  <span className="tl-dot" style={{ background: l.colorHex || "var(--p500)" }} />
                  <div className="grow"><b>{l.title}</b><div className="muted tiny ellipsis">{l.description}</div></div>
                  <div className="r"><b className="tiny">{l.value}</b><div className="muted tiny">{fecha(l.timestamp)}</div></div>
                </li>
              ))}
            </ul>
          )}
        </Card>
      </section>

      <section className="kpis three">
        <Kpi icon="📦" label="Productos" value={products.data.length} sub={`Valor (costo): ${soles(s.inventoryValue)}`} onClick={() => go("productos")} />
        <Kpi icon="💸" label="Gastos del mes" value={soles(s.monthExp)} sub={`${pct(s.monthExp, s.month)}% de las ventas`} onClick={() => go("gastos")} />
        <Kpi icon="🛵" label="Pedidos" value={orders.data.length} sub={`${pending.length} nuevos · ${orders.data.filter((o) => o.status === "DELIVERED").length} entregados`} onClick={() => go("pedidos")} />
      </section>
    </div>
  );
}
