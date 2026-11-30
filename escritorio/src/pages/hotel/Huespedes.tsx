import { useState } from "react";
import { useCol } from "../../lib/app";
import { newId } from "../../lib/db";
import { dia, num, phoneLink } from "../../lib/format";
import type { HotelBooking, HotelClient } from "../../lib/types";
import { DataTable, Empty, Kpi, PageHead, Pill, type Column } from "../../components/ui";
import { CrudModal } from "../../components/CrudModal";

const TAG: Record<string, { label: string; tone: string }> = { NORMAL: { label: "Normal", tone: "gray" }, VIP: { label: "⭐ VIP", tone: "amber" }, ALERT: { label: "⚠ Alerta", tone: "red" } };

export default function Huespedes() {
  const clients = useCol<HotelClient>("hotel_clients");
  const bookings = useCol<HotelBooking>("hotel_bookings");
  const [edit, setEdit] = useState<HotelClient | null>(null);
  const stays = (c: HotelClient) => bookings.data.filter((b) => (c.doc && b.guestDoc === c.doc) || b.guestName === c.name).length;

  const cols: Column<HotelClient>[] = [
    { key: "n", label: "Huésped", sort: (c) => c.name.toLowerCase(), csv: (c) => c.name, render: (c) => <div className="who"><div className="avatar sm">{c.name.charAt(0).toUpperCase()}</div><div><b>{c.name}</b><div className="muted tiny">{c.doc || "Sin documento"}</div></div></div> },
    { key: "o", label: "Procedencia", csv: (c) => c.origin || "", render: (c) => c.origin || <span className="muted">—</span> },
    { key: "nat", label: "Nacionalidad", csv: (c) => (c.nationality === "FOREIGNER" ? "Extranjero" : "Peruano"), render: (c) => (c.nationality === "FOREIGNER" ? "🌎 Extranjero" : "🇵🇪 Peruano") },
    { key: "t", label: "Etiqueta", render: (c) => <Pill tone={TAG[c.clientTag || "NORMAL"]?.tone}>{TAG[c.clientTag || "NORMAL"]?.label}</Pill> },
    { key: "v", label: "Visitas", align: "r", sort: (c) => Math.max(num(c.totalVisits), stays(c)), csv: (c) => Math.max(num(c.totalVisits), stays(c)), render: (c) => Math.max(num(c.totalVisits), stays(c)) },
    { key: "l", label: "Última visita", sort: (c) => num(c.lastVisitTimestamp), render: (c) => (c.lastVisitTimestamp ? dia(c.lastVisitTimestamp) : <span className="muted">—</span>) },
    { key: "w", label: "", align: "r", render: (c) => phoneLink(c.phone) ? <button className="btn ghost sm" onClick={(e) => { e.stopPropagation(); window.open(phoneLink(c.phone), "_blank"); }}>💬</button> : null },
  ];

  return (
    <div className="page">
      <PageHead title="Huéspedes" sub="Registro de huéspedes con su historial de visitas.">
        <button className="btn primary" onClick={() => setEdit({ id: newId(), name: "", doc: "", phone: "", origin: "", nationality: "NATIONAL", clientTag: "NORMAL", notes: "", totalVisits: 0, createdAt: Date.now() })}>+ Nuevo huésped</button>
      </PageHead>
      <section className="kpis three">
        <Kpi icon="🧳" label="Huéspedes registrados" value={clients.data.length} />
        <Kpi icon="🌎" label="Extranjeros" value={clients.data.filter((c) => c.nationality === "FOREIGNER").length} />
        <Kpi icon="⚠" tone={clients.data.some((c) => c.clientTag === "ALERT") ? "red" : undefined} label="Con alerta" value={clients.data.filter((c) => c.clientTag === "ALERT").length} />
      </section>
      <DataTable rows={clients.data} columns={cols} loading={clients.loading} search={(c) => `${c.name} ${c.doc} ${c.origin} ${c.phone}`} onRow={setEdit} exportName="huespedes" initialSort={{ key: "l", dir: -1 }}
        empty={<Empty icon="🧳" title="Sin huéspedes" text="Se registran solos al hacer check-in." />} />
      {edit && (
        <CrudModal<HotelClient> collection="hotel_clients" entityName="Huésped" item={edit} isNew={!clients.data.some((c) => c.id === edit.id)} title={edit.name || "Nuevo huésped"} onClose={() => setEdit(null)}
          fields={[
            { key: "name", label: "Nombre completo", required: true },
            { key: "doc", label: "DNI / Pasaporte", half: true },
            { key: "phone", label: "Teléfono", type: "tel", half: true },
            { key: "origin", label: "Procedencia", half: true },
            { key: "nationality", label: "Nacionalidad", type: "select", half: true, options: [{ value: "NATIONAL", label: "Peruano" }, { value: "FOREIGNER", label: "Extranjero" }] },
            { key: "clientTag", label: "Etiqueta", type: "select", options: [{ value: "NORMAL", label: "Normal" }, { value: "VIP", label: "⭐ VIP" }, { value: "ALERT", label: "⚠ Alerta (no aceptar / cuidado)" }] },
            { key: "notes", label: "Notas", type: "textarea" },
          ]}
          beforeSave={(v) => ({ updatedAt: Date.now(), createdAt: v.createdAt || Date.now(), totalVisits: num(v.totalVisits), lastVisitTimestamp: num(v.lastVisitTimestamp) })}
        />
      )}
    </div>
  );
}
