import { useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { newId, putMany } from "../../lib/db";
import { fecha } from "../../lib/format";
import type { HotelMaintenance, HotelRoom } from "../../lib/types";
import { Empty, Field, Kpi, Modal, PageHead, Pill, Tabs } from "../../components/ui";

export default function Mantenimiento() {
  const app = useApp();
  const reports = useCol<HotelMaintenance>("hotel_maintenance");
  const rooms = useCol<HotelRoom>("hotel_rooms");
  const [tab, setTab] = useState<"PENDING" | "FIXED">("PENDING");
  const [form, setForm] = useState(false);
  const [roomId, setRoomId] = useState("");
  const [desc, setDesc] = useState("");
  const [who, setWho] = useState("");
  const [block, setBlock] = useState(true);

  const list = reports.data.filter((r) => (tab === "PENDING" ? r.status !== "FIXED" : r.status === "FIXED")).sort((a, b) => b.timestamp - a.timestamp);
  const roomNo = (id: string) => rooms.data.find((r) => r.id === id)?.number ?? "?";

  const create = async () => {
    const r = rooms.data.find((x) => x.id === roomId);
    if (!r || !desc.trim()) return app.toast("Elige la habitación y describe el problema", "error");
    const ok = await app.run(() => putMany(app.uid, [
      { name: "hotel_maintenance", id: newId(), data: { roomId, description: desc.trim(), status: "PENDING", reportedBy: who.trim() || "Recepción", timestamp: Date.now(), deleted: false } },
      ...(block && r.status !== "OCCUPIED" ? [{ name: "hotel_rooms", id: r.id, data: { status: "MAINTENANCE" } }] : []),
    ]).then(() => true), "Reporte creado");
    if (ok) { setForm(false); setDesc(""); setWho(""); }
  };

  const fix = async (m: HotelMaintenance) => {
    const r = rooms.data.find((x) => x.id === m.roomId);
    const others = reports.data.filter((x) => x.roomId === m.roomId && x.id !== m.id && x.status !== "FIXED");
    await app.run(() => putMany(app.uid, [
      { name: "hotel_maintenance", id: m.id, data: { status: "FIXED" } },
      ...(r && r.status === "MAINTENANCE" && others.length === 0 ? [{ name: "hotel_rooms", id: r.id, data: { status: "FREE", lastCleaned: Date.now() } }] : []),
    ]), "Marcado como reparado ✔");
  };

  return (
    <div className="page narrow">
      <PageHead title="Mantenimiento" sub="Averías y arreglos pendientes por habitación.">
        <button className="btn primary" onClick={() => { setRoomId(rooms.data[0]?.id ?? ""); setForm(true); }}>+ Reportar problema</button>
      </PageHead>
      <section className="kpis three">
        <Kpi tone={reports.data.some((r) => r.status !== "FIXED") ? "amber" : undefined} icon="🛠" label="Pendientes" value={reports.data.filter((r) => r.status !== "FIXED").length} />
        <Kpi icon="✔" tone="green" label="Reparados" value={reports.data.filter((r) => r.status === "FIXED").length} />
        <Kpi icon="🚫" label="Habitaciones bloqueadas" value={rooms.data.filter((r) => r.status === "MAINTENANCE").length} />
      </section>
      <Tabs value={tab} onChange={setTab} items={[{ id: "PENDING", label: "Pendientes" }, { id: "FIXED", label: "Reparados" }]} />
      {list.length === 0 ? <Empty icon="✨" title={tab === "PENDING" ? "Todo funciona bien" : "Sin historial"} /> : (
        <ul className="report-list">
          {list.map((m) => (
            <li key={m.id} className="card">
              <span className="room-badge">{roomNo(m.roomId)}</span>
              <div className="grow"><b>{m.description}</b><div className="muted tiny">{m.reportedBy || "—"} · {fecha(m.timestamp)}</div></div>
              {m.status === "FIXED" ? <Pill tone="green">Reparado</Pill> : <button className="btn primary sm" onClick={() => fix(m)}>✔ Reparado</button>}
            </li>
          ))}
        </ul>
      )}
      {form && (
        <Modal title="Reportar problema" onClose={() => setForm(false)} footer={<><span className="grow" /><button className="btn ghost" onClick={() => setForm(false)}>Cancelar</button><button className="btn primary" onClick={create}>Crear reporte</button></>}>
          <Field label="Habitación"><select value={roomId} onChange={(e) => setRoomId(e.target.value)}>{rooms.data.map((r) => <option key={r.id} value={r.id}>Hab. {r.number}</option>)}</select></Field>
          <Field label="¿Qué pasa?"><textarea autoFocus rows={3} value={desc} onChange={(e) => setDesc(e.target.value)} placeholder="Ej.: no hay agua caliente" /></Field>
          <Field label="Reportado por"><input value={who} onChange={(e) => setWho(e.target.value)} placeholder="Personal de limpieza" /></Field>
          <label className="check"><input type="checkbox" checked={block} onChange={(e) => setBlock(e.target.checked)} /> Bloquear la habitación hasta que se repare</label>
        </Modal>
      )}
    </div>
  );
}
