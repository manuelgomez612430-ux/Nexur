import { useMemo, useState } from "react";
import { salesCol } from "../lib/data";
import { useLive } from "../lib/useLive";
import { fecha, isRemoved, soles, startOfDay, toMillis } from "../lib/format";
import type { Sale } from "../lib/types";

const RANGES = [
  { id: "today", label: "Hoy", days: 0 },
  { id: "7", label: "7 días", days: 7 },
  { id: "30", label: "30 días", days: 30 },
  { id: "all", label: "Todo", days: -1 },
];

export default function Ventas({ uid }: { uid: string }) {
  const { data, loading, error } = useLive<Sale>(salesCol(uid), [uid]);
  const [range, setRange] = useState("7");
  const [q, setQ] = useState("");

  const list = useMemo(() => {
    const r = RANGES.find((x) => x.id === range)!;
    const from = r.days < 0 ? 0 : startOfDay() - r.days * 86_400_000;
    const term = q.toLowerCase().trim();
    return data
      .filter((s) => !isRemoved(s) && toMillis(s.timestamp) >= from)
      .filter((s) => !term || (s.nombreProducto || "").toLowerCase().includes(term) || (s.customerName || "").toLowerCase().includes(term))
      .sort((a, b) => toMillis(b.timestamp) - toMillis(a.timestamp));
  }, [data, range, q]);

  const total = list.reduce((a, s) => a + (Number(s.total) || 0), 0);
  const profit = list.reduce((a, s) => a + (Number(s.total) || 0) - (Number(s.costoUnitario) || 0) * (Number(s.cantidad) || 0), 0);

  const exportCsv = () => {
    const rows = [["Fecha", "Producto", "Cantidad", "Total", "Método", "Cliente", "Comprobante"]];
    list.forEach((s) => rows.push([
      new Date(toMillis(s.timestamp)).toLocaleString("es-PE"), s.nombreProducto || "", String(s.cantidad), String(s.total),
      s.paymentMethod || "", s.customerName || "", [s.documentType, s.series, s.correlative].filter(Boolean).join(" "),
    ]));
    const csv = "﻿" + rows.map((r) => r.map((c) => `"${String(c).replace(/"/g, '""')}"`).join(";")).join("\r\n");
    const a = document.createElement("a");
    a.href = URL.createObjectURL(new Blob([csv], { type: "text/csv;charset=utf-8" }));
    a.download = `ventas-${new Date().toISOString().slice(0, 10)}.csv`;
    a.click();
  };

  return (
    <div className="page">
      <header className="page-head">
        <div><h1>Ventas</h1><p className="muted">Registradas desde la app y sincronizadas en la nube.</p></div>
        <button className="btn ghost" onClick={exportCsv} disabled={!list.length}>Exportar a Excel (CSV)</button>
      </header>

      <div className="toolbar">
        <div className="tabs compact">
          {RANGES.map((r) => <button key={r.id} className={`tab ${range === r.id ? "active" : ""}`} onClick={() => setRange(r.id)}>{r.label}</button>)}
        </div>
        <input className="search" placeholder="Buscar producto o cliente…" value={q} onChange={(e) => setQ(e.target.value)} />
      </div>

      <section className="kpis three">
        <div className="kpi purple"><div className="kpi-label">Total vendido</div><div className="kpi-value">{soles(total)}</div><div className="kpi-sub">{list.length} venta(s)</div></div>
        <div className="kpi"><div className="kpi-label">Ganancia estimada</div><div className="kpi-value">{soles(profit)}</div><div className="kpi-sub">Total − costo unitario</div></div>
        <div className="kpi"><div className="kpi-label">Ticket promedio</div><div className="kpi-value">{soles(list.length ? total / list.length : 0)}</div><div className="kpi-sub">por venta</div></div>
      </section>

      {error && <div className="error">{error}</div>}
      {!loading && list.length === 0 && <div className="empty">No hay ventas en este periodo.</div>}

      <div className="table-wrap">
        <table className="table">
          <thead><tr><th>Fecha</th><th>Producto</th><th className="r">Cant.</th><th className="r">Total</th><th>Método</th><th>Cliente</th><th>Comprobante</th></tr></thead>
          <tbody>
            {list.map((s) => (
              <tr key={s.id}>
                <td className="muted">{fecha(s.timestamp)}</td>
                <td><b>{s.nombreProducto || "—"}</b></td>
                <td className="r">{s.cantidad}</td>
                <td className="r"><b>{soles(s.total)}</b></td>
                <td>{s.paymentMethod || <span className="muted">—</span>}</td>
                <td>{s.customerName || <span className="muted">—</span>}</td>
                <td className="muted tiny">{[s.documentType, s.series, s.correlative].filter(Boolean).join(" ") || "—"}</td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}
