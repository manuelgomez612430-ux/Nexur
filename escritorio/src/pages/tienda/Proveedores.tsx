import { useState } from "react";
import { useCol } from "../../lib/app";
import { newId } from "../../lib/db";
import { phoneLink } from "../../lib/format";
import type { Provider } from "../../lib/types";
import { Empty, PageHead, Pill } from "../../components/ui";
import { CrudModal } from "../../components/CrudModal";

export default function Proveedores() {
  const { data, loading } = useCol<Provider>("providers");
  const [edit, setEdit] = useState<Provider | null>(null);
  const [q, setQ] = useState("");
  const t = q.toLowerCase();
  const list = data.filter((p) => !t || `${p.nombre} ${p.categoria} ${p.contacto}`.toLowerCase().includes(t)).sort((a, b) => a.nombre.localeCompare(b.nombre));

  return (
    <div className="page">
      <PageHead title="Proveedores" sub={`${data.length} proveedores registrados`}>
        <button className="btn primary" onClick={() => setEdit({ id: newId(), nombre: "", contacto: "", telefono: "", categoria: "", notas: "" })}>+ Nuevo proveedor</button>
      </PageHead>
      <div className="toolbar"><input className="search" placeholder="Buscar proveedor, rubro o contacto…" value={q} onChange={(e) => setQ(e.target.value)} /></div>
      {!loading && list.length === 0 ? <Empty icon="🚚" title="Sin proveedores" text="Registra a quién le compras mercadería para tener sus datos a la mano." /> : (
        <div className="cards-grid">
          {list.map((p) => (
            <div key={p.id} className="entity-card" onClick={() => setEdit(p)}>
              <div className="avatar">{p.nombre.charAt(0).toUpperCase()}</div>
              <div className="grow">
                <b>{p.nombre}</b>
                {p.categoria && <div><Pill tone="purple">{p.categoria}</Pill></div>}
                <div className="muted tiny">{[p.contacto, p.telefono].filter(Boolean).join(" · ") || "Sin contacto"}</div>
                {p.notas && <div className="tiny ellipsis">{p.notas}</div>}
              </div>
              {phoneLink(p.telefono) && <button className="btn ghost sm" onClick={(e) => { e.stopPropagation(); window.open(phoneLink(p.telefono), "_blank"); }}>💬 Pedir</button>}
            </div>
          ))}
        </div>
      )}
      {edit && (
        <CrudModal<Provider> collection="providers" entityName="Proveedor" item={edit} isNew={!data.some((p) => p.id === edit.id)} title={edit.nombre || "Nuevo proveedor"} onClose={() => setEdit(null)}
          fields={[
            { key: "nombre", label: "Empresa / nombre", required: true },
            { key: "categoria", label: "Rubro", half: true, placeholder: "Abarrotes, bebidas…" },
            { key: "contacto", label: "Persona de contacto", half: true },
            { key: "telefono", label: "Teléfono", type: "tel", half: true },
            { key: "notas", label: "Notas (días de visita, condiciones…)", type: "textarea" },
          ]} />
      )}
    </div>
  );
}
