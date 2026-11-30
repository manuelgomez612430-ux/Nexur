import { useMemo, useState } from "react";
import { useCol } from "../../lib/app";
import { newId } from "../../lib/db";
import { dia, num, phoneLink, soles, toMillis } from "../../lib/format";
import type { Customer, Debtor, Sale } from "../../lib/types";
import { DataTable, Empty, Kpi, PageHead, Pill, type Column } from "../../components/ui";
import { CrudModal } from "../../components/CrudModal";

export default function Clientes() {
  const customers = useCol<Customer>("customers");
  const sales = useCol<Sale>("sales");
  const debtors = useCol<Debtor>("debtors");
  const [edit, setEdit] = useState<Customer | null>(null);

  const stats = useMemo(() => {
    const m = new Map<string, { total: number; tickets: Set<string>; last: number }>();
    sales.data.forEach((s) => {
      if (!s.customerName) return;
      const k = s.customerName.trim().toLowerCase();
      const c = m.get(k) ?? { total: 0, tickets: new Set<string>(), last: 0 };
      c.total += num(s.total); c.tickets.add(s.transactionId || s.id); c.last = Math.max(c.last, toMillis(s.timestamp));
      m.set(k, c);
    });
    return m;
  }, [sales.data]);
  const st = (c: Customer) => stats.get(c.nombre.trim().toLowerCase());
  const debtOf = (c: Customer) => debtors.data.find((d) => d.nombre.trim().toLowerCase() === c.nombre.trim().toLowerCase());

  const cols: Column<Customer>[] = [
    { key: "n", label: "Cliente", sort: (c) => c.nombre.toLowerCase(), csv: (c) => c.nombre, render: (c) => <div className="who"><div className="avatar sm">{c.nombre.charAt(0).toUpperCase()}</div><div><b>{c.nombre}</b> {c.esVip && <Pill tone="amber">⭐ VIP</Pill>}<div className="muted tiny">{c.direccion || ""}</div></div></div> },
    { key: "t", label: "Teléfono", csv: (c) => c.telefono || "", render: (c) => c.telefono || <span className="muted">—</span> },
    { key: "c", label: "Compras", align: "r", sort: (c) => st(c)?.tickets.size ?? 0, render: (c) => st(c)?.tickets.size ?? 0 },
    { key: "g", label: "Total comprado", align: "r", sort: (c) => st(c)?.total ?? 0, csv: (c) => st(c)?.total ?? 0, render: (c) => <b>{soles(st(c)?.total ?? 0)}</b> },
    { key: "u", label: "Última compra", sort: (c) => st(c)?.last ?? 0, render: (c) => (st(c)?.last ? dia(st(c)!.last) : <span className="muted">—</span>) },
    { key: "d", label: "Deuda", align: "r", render: (c) => (debtOf(c) ? <Pill tone="red">{soles(debtOf(c)!.deudaTotal)}</Pill> : <span className="muted">—</span>) },
    { key: "w", label: "", align: "r", render: (c) => phoneLink(c.telefono) ? <button className="btn ghost sm" onClick={(e) => { e.stopPropagation(); window.open(phoneLink(c.telefono), "_blank"); }}>💬</button> : null },
  ];

  return (
    <div className="page">
      <PageHead title="Clientes" sub="Tu cartera de clientes con su historial de compras.">
        <button className="btn primary" onClick={() => setEdit({ id: newId(), nombre: "", telefono: "", direccion: "", notas: "", esVip: false, fechaRegistro: Date.now() })}>+ Nuevo cliente</button>
      </PageHead>
      <section className="kpis three">
        <Kpi icon="👥" label="Clientes" value={customers.data.length} />
        <Kpi icon="⭐" label="VIP" value={customers.data.filter((c) => c.esVip).length} />
        <Kpi icon="🏆" tone="purple" label="Mejor cliente" value={(() => { const b = [...customers.data].sort((a, b2) => (st(b2)?.total ?? 0) - (st(a)?.total ?? 0))[0]; return b && st(b) ? b.nombre : "—"; })()} />
      </section>
      <DataTable rows={customers.data} columns={cols} loading={customers.loading} search={(c) => `${c.nombre} ${c.telefono} ${c.direccion}`} onRow={setEdit} exportName="clientes"
        initialSort={{ key: "n", dir: 1 }} empty={<Empty icon="👥" title="Aún no hay clientes" text="Se agregan solos al vender con boleta/factura, o créalos aquí." />} />
      {edit && (
        <CrudModal<Customer> collection="customers" entityName="Cliente" item={edit} isNew={!customers.data.some((c) => c.id === edit.id)} title={edit.nombre || "Nuevo cliente"} onClose={() => setEdit(null)}
          fields={[
            { key: "nombre", label: "Nombre", required: true },
            { key: "telefono", label: "Teléfono", type: "tel", half: true },
            { key: "direccion", label: "Dirección", half: true },
            { key: "notas", label: "Notas", type: "textarea" },
            { key: "esVip", label: "⭐ Cliente VIP", type: "checkbox" },
          ]}
          beforeSave={(v) => ({ fechaRegistro: v.fechaRegistro || Date.now() })}
        />
      )}
    </div>
  );
}
