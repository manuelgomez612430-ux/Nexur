import { useMemo, useState } from "react";
import { useCol } from "../../lib/app";
import { dia, fecha, startOfDay, toMillis } from "../../lib/format";
import type { MovementLog } from "../../lib/types";
import { Empty, PageHead, Skeleton } from "../../components/ui";

const TYPES: Record<string, string> = {
  SALE: "Ventas", SALE_VOIDED: "Anulaciones", EXPENSE: "Gastos", PRODUCT_CREATED: "Productos", PRODUCT_UPDATED: "Productos", PRODUCT_DELETED: "Productos",
  DEBT_ADDED: "Fiados", DEBT_PAYMENT: "Fiados", PAYMENT_REGISTERED: "Préstamos", LOAN_CREATED: "Préstamos", CHECK_IN: "Hotel", CHECK_OUT: "Hotel", HOTEL_PAYMENT: "Hotel",
};

export default function Movimientos() {
  const { data, loading } = useCol<MovementLog>("movement_logs");
  const [type, setType] = useState("");
  const [q, setQ] = useState("");
  const groups = useMemo(() => {
    const t = q.toLowerCase();
    const list = data
      .filter((l) => !type || (TYPES[l.type] ?? "Otros") === type)
      .filter((l) => !t || `${l.title} ${l.description}`.toLowerCase().includes(t))
      .sort((a, b) => toMillis(b.timestamp) - toMillis(a.timestamp))
      .slice(0, 400);
    const g = new Map<number, MovementLog[]>();
    list.forEach((l) => { const d = startOfDay(new Date(toMillis(l.timestamp))); g.set(d, [...(g.get(d) ?? []), l]); });
    return [...g.entries()];
  }, [data, type, q]);
  const cats = [...new Set(data.map((l) => TYPES[l.type] ?? "Otros"))];

  return (
    <div className="page narrow">
      <PageHead title="Movimientos" sub="Todo lo que pasa en tu negocio, desde la app y desde la PC." />
      <div className="toolbar">
        <input className="search" placeholder="Buscar…" value={q} onChange={(e) => setQ(e.target.value)} />
        <div className="chips"><button className={`chip ${!type ? "on" : ""}`} onClick={() => setType("")}>Todo</button>{cats.map((c) => <button key={c} className={`chip ${type === c ? "on" : ""}`} onClick={() => setType(c)}>{c}</button>)}</div>
      </div>
      {loading ? <Skeleton /> : groups.length === 0 ? <Empty icon="🕘" title="Sin movimientos" /> : groups.map(([d, items]) => (
        <section key={d} className="day-group">
          <h4>{d === startOfDay() ? "Hoy" : d === startOfDay() - 86_400_000 ? "Ayer" : dia(d)}</h4>
          <ul className="timeline card">
            {items.map((l) => (
              <li key={l.id}>
                <span className="tl-dot" style={{ background: l.colorHex || "var(--p500)" }} />
                <div className="grow"><b>{l.title}</b><div className="muted tiny">{l.description}</div></div>
                <div className="r"><b className="tiny">{l.value}</b><div className="muted tiny">{fecha(l.timestamp).split(" ").slice(-1)[0]}</div></div>
              </li>
            ))}
          </ul>
        </section>
      ))}
    </div>
  );
}
