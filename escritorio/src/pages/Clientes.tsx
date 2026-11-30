import { useMemo, useState } from "react";
import { customersCol, salesCol } from "../lib/data";
import { useLive } from "../lib/useLive";
import { isRemoved, soles } from "../lib/format";
import type { Customer, Sale } from "../lib/types";

export default function Clientes({ uid }: { uid: string }) {
  const customers = useLive<Customer>(customersCol(uid), [uid]);
  const sales = useLive<Sale>(salesCol(uid), [uid]);
  const [q, setQ] = useState("");

  const spentByName = useMemo(() => {
    const m = new Map<string, { total: number; count: number }>();
    sales.data.filter((s) => !isRemoved(s) && s.customerName).forEach((s) => {
      const k = s.customerName!.trim().toLowerCase();
      const cur = m.get(k) ?? { total: 0, count: 0 };
      cur.total += Number(s.total) || 0;
      cur.count += 1;
      m.set(k, cur);
    });
    return m;
  }, [sales.data]);

  const term = q.toLowerCase().trim();
  const list = customers.data
    .filter((c) => !isRemoved(c))
    .filter((c) => !term || (c.nombre || "").toLowerCase().includes(term) || (c.telefono || "").includes(term))
    .sort((a, b) => (a.nombre || "").localeCompare(b.nombre || ""));

  return (
    <div className="page">
      <header className="page-head">
        <div><h1>Clientes</h1><p className="muted">{list.length} clientes registrados en tu negocio.</p></div>
      </header>
      <div className="toolbar">
        <input className="search" placeholder="Buscar por nombre o teléfono…" value={q} onChange={(e) => setQ(e.target.value)} />
      </div>
      {customers.error && <div className="error">{customers.error}</div>}
      {!customers.loading && list.length === 0 && <div className="empty">Aún no hay clientes registrados.</div>}
      <div className="cards-grid">
        {list.map((c) => {
          const s = spentByName.get((c.nombre || "").trim().toLowerCase());
          const phone = (c.telefono || "").replace(/\D/g, "");
          return (
            <div key={c.id} className="client-card">
              <div className="avatar">{(c.nombre || "?").charAt(0).toUpperCase()}</div>
              <div className="grow">
                <b>{c.nombre || "Sin nombre"}</b>
                <div className="muted tiny">{c.telefono || "Sin teléfono"}</div>
                {s && <div className="tiny">{s.count} compra(s) · {soles(s.total)}</div>}
              </div>
              {phone && <button className="btn ghost sm" onClick={() => window.open(`https://wa.me/${phone.length === 9 ? "51" + phone : phone}`, "_blank")}>WhatsApp</button>}
            </div>
          );
        })}
      </div>
    </div>
  );
}
