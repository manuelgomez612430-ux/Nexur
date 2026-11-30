import { useMemo, useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { newId, put, putMany, remove } from "../../lib/db";
import { num, pct, soles, startOfDay, startOfMonth, toMillis } from "../../lib/format";
import type { HotelBooking, HotelCharge, HotelClient, HotelPayment, HotelRoom } from "../../lib/types";
import { Card, Empty, Field, Kpi, Modal, PageHead, Pill, Row } from "../../components/ui";
import { BookingModal, CheckInModal, ROOM_STATUS, ROOM_TYPE_LABEL, ROOM_TYPES, balanceOf } from "./hotelShared";

export default function HotelPanel({ go }: { go: (id: string) => void }) {
  const app = useApp();
  const rooms = useCol<HotelRoom>("hotel_rooms");
  const bookings = useCol<HotelBooking>("hotel_bookings");
  const charges = useCol<HotelCharge>("hotel_charges");
  const payments = useCol<HotelPayment>("hotel_payments");
  const clients = useCol<HotelClient>("hotel_clients");
  const [sel, setSel] = useState<HotelRoom | null>(null);
  const [checkIn, setCheckIn] = useState<HotelRoom | null>(null);
  const [editRoom, setEditRoom] = useState<HotelRoom | null>(null);
  const [booking, setBooking] = useState<HotelBooking | null>(null);
  const [status, setStatus] = useState("");

  const floors = useMemo(() => {
    const m = new Map<number, HotelRoom[]>();
    rooms.data.filter((r) => !status || r.status === status).forEach((r) => m.set(num(r.floor) || 1, [...(m.get(num(r.floor) || 1) ?? []), r]));
    return [...m.entries()].sort((a, b) => a[0] - b[0]).map(([f, rs]) => [f, rs.sort((a, b) => a.number.localeCompare(b.number, undefined, { numeric: true }))] as const);
  }, [rooms.data, status]);

  const active = bookings.data.filter((b) => b.status === "CHECKED_IN");
  const bookingOf = (r: HotelRoom) => active.find((b) => b.roomId === r.id) ?? bookings.data.find((b) => b.roomId === r.id && b.status === "CONFIRMED");
  const count = (s: string) => rooms.data.filter((r) => r.status === s).length;
  const occ = pct(count("OCCUPIED"), rooms.data.length);
  const today = startOfDay();
  const arrivals = bookings.data.filter((b) => b.status === "CONFIRMED" && b.checkInDate < today + 86_400_000);
  const departures = active.filter((b) => b.checkOutDate < today + 86_400_000);
  const monthIncome = payments.data.filter((p) => toMillis(p.timestamp) >= startOfMonth()).reduce((a, p) => a + num(p.amount), 0)
    + bookings.data.filter((b) => b.checkInDate >= startOfMonth() && b.status !== "CANCELLED").reduce((a, b) => a + num(b.deposit), 0);
  const pendingBalance = active.reduce((a, b) => a + balanceOf(b, charges.data, payments.data).due, 0);

  const setRoomStatus = (r: HotelRoom, s: string, msg: string) => app.run(() => put(app.uid, "hotel_rooms", r.id, { status: s, ...(s === "FREE" ? { lastCleaned: Date.now() } : {}) }), msg);

  return (
    <div className="page wide">
      <PageHead title="Panel del hotel" sub={`${rooms.data.length} habitaciones · ocupación ${occ}%`}>
        <button className="btn ghost" onClick={() => setEditRoom({ id: newId(), number: "", floor: 1, type: "SIMPLE", status: "FREE", baseRate: 0 })}>+ Habitación</button>
        <button className="btn ghost" onClick={() => go("reservas")}>📅 Reservas</button>
        <button className="btn primary" onClick={() => setCheckIn(rooms.data.find((r) => r.status === "FREE") ?? null)} disabled={!count("FREE")}>🛎 Check-in</button>
      </PageHead>

      <section className="kpis">
        <Kpi tone="purple" icon="🛏" label="Ocupación" value={`${occ}%`} sub={`${count("OCCUPIED")} de ${rooms.data.length} ocupadas`} />
        <Kpi icon="🟢" tone="green" label="Libres" value={count("FREE")} sub={`${count("DIRTY")} por limpiar · ${count("MAINTENANCE")} en mantenimiento`} />
        <Kpi icon="🧳" label="Llegadas / salidas hoy" value={`${arrivals.length} / ${departures.length}`} onClick={() => go("reservas")} />
        <Kpi icon="💵" label="Cobrado este mes" value={soles(monthIncome)} sub={`Saldo por cobrar ${soles(pendingBalance)}`} />
      </section>

      <div className="legend-row">
        <button className={`chip ${!status ? "on" : ""}`} onClick={() => setStatus("")}>Todas ({rooms.data.length})</button>
        {Object.entries(ROOM_STATUS).map(([k, v]) => <button key={k} className={`chip ${status === k ? "on" : ""}`} onClick={() => setStatus(status === k ? "" : k)}>{v.icon} {v.label} ({count(k)})</button>)}
      </div>

      {rooms.loading ? <div className="skeleton grid" /> : rooms.data.length === 0 ? (
        <Empty icon="🏨" title="Aún no hay habitaciones" text="Crea tus habitaciones para empezar a registrar huéspedes." action={<button className="btn primary" onClick={() => setEditRoom({ id: newId(), number: "", floor: 1, type: "SIMPLE", status: "FREE", baseRate: 0 })}>+ Crear habitación</button>} />
      ) : floors.map(([f, rs]) => (
        <section key={f} className="floor">
          <h4>Piso {f}</h4>
          <div className="rooms-grid">
            {rs.map((r) => {
              const b = bookingOf(r);
              const st = ROOM_STATUS[r.status] ?? ROOM_STATUS.FREE;
              return (
                <button key={r.id} className={`room s-${r.status}`} onClick={() => setSel(r)}>
                  <div className="room-top"><span className="room-n">{r.number}</span><span>{st.icon}</span></div>
                  <span className="room-type">{ROOM_TYPE_LABEL[r.type] ?? r.type} · {soles(r.baseRate)}</span>
                  <span className="room-guest ellipsis">{r.status === "OCCUPIED" || r.status === "RESERVED" ? b?.guestName ?? st.label : st.label}</span>
                  {r.status === "OCCUPIED" && b && <span className="room-out">Sale {new Date(b.checkOutDate).toLocaleDateString("es-PE", { day: "2-digit", month: "short" })}</span>}
                </button>
              );
            })}
          </div>
        </section>
      ))}

      {sel && (() => {
        const r = rooms.data.find((x) => x.id === sel.id) ?? sel;
        const b = bookingOf(r);
        return (
          <Modal title={`Habitación ${r.number}`} onClose={() => setSel(null)}>
            <div className="room-detail">
              <Pill tone={ROOM_STATUS[r.status]?.tone}>{ROOM_STATUS[r.status]?.icon} {ROOM_STATUS[r.status]?.label}</Pill>
              <span>{ROOM_TYPE_LABEL[r.type] ?? r.type} · Piso {r.floor} · {soles(r.baseRate)} / noche</span>
              {r.specificDescription || r.description ? <p className="muted tiny">{r.specificDescription || r.description}</p> : null}
            </div>
            {b && <Card title={b.status === "CHECKED_IN" ? "Huésped actual" : "Reserva"}><div className="row-between"><div><b>{b.guestName}</b><div className="muted tiny">Saldo {soles(balanceOf(b, charges.data, payments.data).due)}</div></div><button className="btn ghost sm" onClick={() => { setBooking(b); setSel(null); }}>Abrir ficha</button></div></Card>}
            <div className="action-list">
              {r.status === "FREE" && <button className="btn primary" onClick={() => { setCheckIn(r); setSel(null); }}>🛎 Hacer check-in</button>}
              {r.status === "DIRTY" && <button className="btn primary" onClick={() => { setRoomStatus(r, "FREE", "Habitación lista ✨"); setSel(null); }}>✨ Marcar como limpia</button>}
              {r.status === "MAINTENANCE" && <button className="btn primary" onClick={() => { setRoomStatus(r, "FREE", "Habitación habilitada"); setSel(null); }}>✔ Terminar mantenimiento</button>}
              {(r.status === "FREE" || r.status === "DIRTY") && <button className="btn ghost" onClick={() => { setRoomStatus(r, "MAINTENANCE", "Habitación en mantenimiento"); setSel(null); }}>🛠 Enviar a mantenimiento</button>}
              {r.status === "FREE" && <button className="btn ghost" onClick={() => { setRoomStatus(r, "DIRTY", "Marcada por limpiar"); setSel(null); }}>🧹 Marcar por limpiar</button>}
              <button className="btn ghost" onClick={() => { setEditRoom(r); setSel(null); }}>✎ Editar habitación</button>
            </div>
          </Modal>
        );
      })()}

      {checkIn && <CheckInModal room={checkIn} rooms={rooms.data} clients={clients.data} onClose={() => setCheckIn(null)} />}
      {booking && <BookingModal booking={bookings.data.find((x) => x.id === booking.id) ?? booking} room={rooms.data.find((r) => r.id === booking.roomId)} charges={charges.data} payments={payments.data} onClose={() => setBooking(null)} />}
      {editRoom && <RoomModal room={editRoom} isNew={!rooms.data.some((r) => r.id === editRoom.id)} existing={rooms.data} onClose={() => setEditRoom(null)} />}
    </div>
  );
}

function RoomModal({ room, isNew, existing, onClose }: { room: HotelRoom; isNew: boolean; existing: HotelRoom[]; onClose: () => void }) {
  const app = useApp();
  const [r, setR] = useState(room);
  const [bulk, setBulk] = useState("1");
  const save = async () => {
    if (!r.number.trim()) return app.toast("Escribe el número de habitación", "error");
    const n = Math.max(1, Math.min(30, Math.trunc(num(bulk))));
    const base = parseInt(r.number, 10);
    const ops = Array.from({ length: isNew ? n : 1 }, (_, i) => {
      const number = isNew && n > 1 && !isNaN(base) ? String(base + i) : r.number.trim();
      return { name: "hotel_rooms", id: i === 0 ? r.id : newId(), data: { number, floor: Math.trunc(num(r.floor)) || 1, type: r.type, status: r.status || "FREE", baseRate: num(r.baseRate), specificDescription: r.specificDescription ?? null, lastCleaned: r.lastCleaned ?? Date.now(), deleted: false } };
    });
    const dup = ops.find((o) => existing.some((e) => e.id !== o.id && e.number === o.data.number));
    if (dup) return app.toast(`Ya existe la habitación ${dup.data.number}`, "error");
    const ok = await app.run(() => putMany(app.uid, ops).then(() => true), isNew ? `${ops.length} habitación(es) creada(s)` : "Habitación actualizada");
    if (ok) onClose();
  };
  const del = async () => {
    if (r.status === "OCCUPIED") return app.toast("No puedes eliminar una habitación ocupada", "error");
    if (!(await app.confirm(`¿Eliminar la habitación ${r.number}?`, undefined, { danger: true, okText: "Eliminar" }))) return;
    await app.run(() => remove(app.uid, "hotel_rooms", r.id), "Habitación eliminada");
    onClose();
  };
  return (
    <Modal title={isNew ? "Nueva habitación" : `Editar habitación ${room.number}`} onClose={onClose}
      footer={<>{!isNew && <button className="btn danger ghost" onClick={del}>Eliminar</button>}<span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" onClick={save}>Guardar</button></>}>
      <Row>
        <Field label="Número"><input autoFocus value={r.number} onChange={(e) => setR({ ...r, number: e.target.value })} /></Field>
        <Field label="Piso"><input type="number" value={r.floor} onChange={(e) => setR({ ...r, floor: num(e.target.value) })} /></Field>
        {isNew && <Field label="Crear varias" hint="Ej.: 5 crea 101…105"><input type="number" min="1" max="30" value={bulk} onChange={(e) => setBulk(e.target.value)} /></Field>}
      </Row>
      <Row>
        <Field label="Tipo"><select value={r.type} onChange={(e) => setR({ ...r, type: e.target.value })}>{ROOM_TYPES.map((t) => <option key={t} value={t}>{ROOM_TYPE_LABEL[t]}</option>)}</select></Field>
        <Field label="Tarifa por noche (S/)"><input type="number" value={r.baseRate} onChange={(e) => setR({ ...r, baseRate: num(e.target.value) })} /></Field>
      </Row>
      <Field label="Descripción"><textarea rows={2} value={r.specificDescription ?? ""} onChange={(e) => setR({ ...r, specificDescription: e.target.value })} placeholder="TV, baño privado, agua caliente…" /></Field>
    </Modal>
  );
}
