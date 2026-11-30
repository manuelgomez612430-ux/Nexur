import { useMemo, useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { logMovement, putMany } from "../../lib/db";
import { DAY, downloadCsv, fecha, num, soles, startOfDay, startOfMonth, toMillis } from "../../lib/format";
import type { Product, Sale } from "../../lib/types";
import { Bars, Card, DataTable, Empty, Kpi, Modal, PageHead, Pill, Tabs, type Column } from "../../components/ui";

interface Ticket { id: string; timestamp: number; lines: Sale[]; total: number; cost: number; pay: string; doc: string; number: string; customer: string }
type Range = "today" | "7" | "30" | "month" | "all";
const PAY: Record<string, string> = { EFECTIVO: "Efectivo", DIGITAL: "Yape/Plin", TARJETA: "Tarjeta" };
const DOC: Record<string, string> = { BOLETA: "Boleta", FACTURA: "Factura", NOTA_VENTA: "Nota de venta" };

export default function Ventas() {
  const app = useApp();
  const sales = useCol<Sale>("sales");
  const products = useCol<Product>("inventory");
  const [range, setRange] = useState<Range>("7");
  const [pay, setPay] = useState("");
  const [open, setOpen] = useState<Ticket | null>(null);

  const tickets = useMemo(() => {
    const from = range === "today" ? startOfDay() : range === "month" ? startOfMonth() : range === "all" ? 0 : startOfDay() - Number(range) * DAY;
    const map = new Map<string, Ticket>();
    sales.data.filter((s) => toMillis(s.timestamp) >= from && (!pay || (s.paymentMethod || "EFECTIVO") === pay)).forEach((s) => {
      const k = s.transactionId || s.id;
      const t = map.get(k) ?? { id: k, timestamp: toMillis(s.timestamp), lines: [], total: 0, cost: 0, pay: s.paymentMethod || "EFECTIVO", doc: s.documentType || "", number: s.series ? `${s.series}-${String(s.correlative ?? 0).padStart(6, "0")}` : "", customer: s.customerName || "" };
      t.lines.push(s); t.total += num(s.total); t.cost += num(s.costoUnitario) * num(s.cantidad);
      map.set(k, t);
    });
    return [...map.values()].sort((a, b) => b.timestamp - a.timestamp);
  }, [sales.data, range, pay]);

  const total = tickets.reduce((a, t) => a + t.total, 0);
  const cost = tickets.reduce((a, t) => a + t.cost, 0);
  const hours = useMemo(() => {
    const h = Array.from({ length: 16 }, (_, i) => ({ label: `${i + 6}h`, value: 0 }));
    tickets.forEach((t) => { const x = new Date(t.timestamp).getHours() - 6; if (x >= 0 && x < 16) h[x].value += t.total; });
    return h;
  }, [tickets]);

  const cols: Column<Ticket>[] = [
    { key: "f", label: "Fecha", sort: (t) => t.timestamp, csv: (t) => new Date(t.timestamp).toLocaleString("es-PE"), render: (t) => <span className="muted">{fecha(t.timestamp)}</span> },
    { key: "d", label: "Detalle", csv: (t) => t.lines.map((l) => `${l.cantidad}x ${l.nombreProducto}`).join(", "), render: (t) => <><b className="ellipsis">{t.lines.length === 1 ? t.lines[0].nombreProducto : `${t.lines.length} productos`}</b><div className="muted tiny ellipsis">{t.lines.map((l) => `${l.cantidad}× ${l.nombreProducto}`).join(", ")}</div></> },
    { key: "c", label: "Cliente", csv: (t) => t.customer, render: (t) => t.customer || <span className="muted">—</span> },
    { key: "doc", label: "Comprobante", csv: (t) => `${DOC[t.doc] ?? ""} ${t.number}`, render: (t) => t.doc ? <><Pill tone={t.doc === "FACTURA" ? "blue" : t.doc === "BOLETA" ? "purple" : "gray"}>{DOC[t.doc] ?? t.doc}</Pill><div className="muted tiny">{t.number}</div></> : <span className="muted">—</span> },
    { key: "p", label: "Pago", csv: (t) => PAY[t.pay] ?? t.pay, render: (t) => PAY[t.pay] ?? t.pay },
    { key: "t", label: "Total", align: "r", sort: (t) => t.total, csv: (t) => t.total.toFixed(2), render: (t) => <b>{soles(t.total)}</b> },
  ];

  const voidTicket = async (t: Ticket) => {
    if (!(await app.confirm("¿Anular esta venta?", "Se eliminará del historial y el stock de los productos se devolverá al inventario.", { danger: true, okText: "Anular venta" }))) return;
    const ops: { name: string; id: string; data: Record<string, unknown> }[] = t.lines.map((l) => ({ name: "sales", id: l.id, data: { deleted: true } }));
    const qtyBy = new Map<string, number>();
    t.lines.forEach((l) => l.productId && qtyBy.set(l.productId, (qtyBy.get(l.productId) ?? 0) + num(l.cantidad)));
    qtyBy.forEach((q, pid) => { const p = products.data.find((x) => x.id === pid); if (p) ops.push({ name: "inventory", id: pid, data: { stock: num(p.stock) + q, timestamp: Date.now() } }); });
    const ok = await app.run(async () => {
      await putMany(app.uid, ops);
      await logMovement(app.uid, "SALE_VOIDED", "Venta anulada", t.lines.map((l) => l.nombreProducto).join(", "), `- S/${t.total.toFixed(2)}`, "#EF4444");
      return true;
    }, "Venta anulada y stock devuelto");
    if (ok) setOpen(null);
  };

  const exportDetail = () => downloadCsv(`ventas-detalle-${new Date().toISOString().slice(0, 10)}.csv`, [
    ["Fecha", "Producto", "Categoría", "Cantidad", "Precio", "Costo unit.", "Total", "Pago", "Comprobante", "Cliente"],
    ...tickets.flatMap((t) => t.lines.map((l) => [new Date(t.timestamp).toLocaleString("es-PE"), l.nombreProducto || "", l.categoria || "", l.cantidad, num(l.precioVenta), num(l.costoUnitario), num(l.total), PAY[t.pay] ?? t.pay, `${DOC[t.doc] ?? ""} ${t.number}`, t.customer])),
  ]);

  return (
    <div className="page">
      <PageHead title="Ventas" sub="Registradas en la Caja de la PC y de la app.">
        <button className="btn ghost" onClick={exportDetail} disabled={!tickets.length}>⬇ Detalle por producto</button>
      </PageHead>
      <div className="toolbar">
        <Tabs<Range> value={range} onChange={setRange} items={[{ id: "today", label: "Hoy" }, { id: "7", label: "7 días" }, { id: "30", label: "30 días" }, { id: "month", label: "Este mes" }, { id: "all", label: "Todo" }]} />
        <select value={pay} onChange={(e) => setPay(e.target.value)}><option value="">Todos los pagos</option>{Object.entries(PAY).map(([k, v]) => <option key={k} value={k}>{v}</option>)}</select>
      </div>
      <section className="kpis">
        <Kpi tone="purple" icon="💵" label="Total vendido" value={soles(total)} sub={`${tickets.length} ticket(s)`} />
        <Kpi icon="💰" tone="green" label="Ganancia bruta" value={soles(total - cost)} sub={`Margen ${total ? (((total - cost) / total) * 100).toFixed(0) : 0}%`} />
        <Kpi icon="🧾" label="Ticket promedio" value={soles(tickets.length ? total / tickets.length : 0)} />
        <Kpi icon="📦" label="Unidades vendidas" value={tickets.reduce((a, t) => a + t.lines.reduce((x, l) => x + num(l.cantidad), 0), 0)} />
      </section>
      <Card title="Ventas por hora del día"><Bars data={hours} format={soles} /></Card>
      <DataTable rows={tickets} columns={cols} loading={sales.loading} search={(t) => `${t.customer} ${t.number} ${t.lines.map((l) => l.nombreProducto).join(" ")}`} onRow={setOpen} exportName="ventas" empty={<Empty icon="🧾" title="No hay ventas en este periodo" />} />

      {open && (
        <Modal title={`Venta · ${fecha(open.timestamp)}`} onClose={() => setOpen(null)}
          footer={<><button className="btn danger ghost" onClick={() => voidTicket(open)}>Anular venta</button><span className="grow" /><button className="btn ghost" onClick={() => window.print()}>🖨 Imprimir</button><button className="btn primary" onClick={() => setOpen(null)}>Cerrar</button></>}>
          <div className="ticket print-area">
            <div className="t-center"><b>{app.storeName}</b><div className="tiny">{DOC[open.doc] ?? "Venta"} {open.number}</div><div className="tiny">{new Date(open.timestamp).toLocaleString("es-PE")}</div></div>
            {open.customer && <div className="tiny">Cliente: {open.customer} {open.lines[0].customerDoc ? `· ${open.lines[0].customerDoc}` : ""}</div>}
            <hr />
            {open.lines.map((l) => <div key={l.id} className="t-line"><span>{l.cantidad} × {l.nombreProducto}</span><span>{soles(l.total)}</span></div>)}
            <hr />
            <div className="t-line big"><span>TOTAL</span><b>{soles(open.total)}</b></div>
            <div className="t-line tiny"><span>Pago</span><span>{PAY[open.pay] ?? open.pay}</span></div>
            <div className="t-line tiny muted"><span>Ganancia</span><span>{soles(open.total - open.cost)}</span></div>
          </div>
        </Modal>
      )}
    </div>
  );
}
