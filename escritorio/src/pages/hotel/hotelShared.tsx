import { useState } from "react";
import { useApp } from "../../lib/app";
import { logMovement, newId, put, putMany } from "../../lib/db";
import { daysBetween, fromInputDate, num, soles, startOfDay, toInputDate } from "../../lib/format";
import type { HotelBooking, HotelCharge, HotelClient, HotelPayment, HotelRoom } from "../../lib/types";
import { Field, Modal, Row } from "../../components/ui";

export const ROOM_STATUS: Record<string, { label: string; tone: string; icon: string }> = {
  FREE: { label: "Libre", tone: "green", icon: "🟢" },
  OCCUPIED: { label: "Ocupada", tone: "red", icon: "🛏" },
  DIRTY: { label: "Por limpiar", tone: "amber", icon: "🧹" },
  MAINTENANCE: { label: "Mantenimiento", tone: "gray", icon: "🛠" },
  RESERVED: { label: "Reservada", tone: "blue", icon: "📌" },
};
export const ROOM_TYPES = ["SIMPLE", "DOUBLE", "MATRIMONIAL", "SUITE"];
export const ROOM_TYPE_LABEL: Record<string, string> = { SIMPLE: "Simple", DOUBLE: "Doble", MATRIMONIAL: "Matrimonial", SUITE: "Suite" };
export const BOOKING_LABEL: Record<string, { label: string; tone: string }> = {
  CONFIRMED: { label: "Reservada", tone: "blue" },
  CHECKED_IN: { label: "Hospedado", tone: "purple" },
  CHECKED_OUT: { label: "Salió", tone: "gray" },
  CANCELLED: { label: "Cancelada", tone: "red" },
};

/** Saldo de una reserva: total + cargos extra − (adelanto + pagos) */
export function balanceOf(b: HotelBooking, charges: HotelCharge[], payments: HotelPayment[]) {
  const extra = charges.filter((c) => c.bookingId === b.id).reduce((a, c) => a + num(c.amount), 0);
  const paid = num(b.deposit) + payments.filter((p) => p.bookingId === b.id).reduce((a, p) => a + num(p.amount), 0);
  const total = num(b.totalAmount) + extra;
  return { extra, paid, total, due: Math.max(0, total - paid) };
}

/** Check-in inmediato o reserva futura (misma lógica que la app: booking + estado de habitación + ficha del huésped). */
export function CheckInModal({ room, rooms, clients, reserve, onClose }: { room?: HotelRoom; rooms: HotelRoom[]; clients: HotelClient[]; reserve?: boolean; onClose: () => void }) {
  const app = useApp();
  const free = rooms.filter((r) => r.status === "FREE" || r.id === room?.id || reserve);
  const [roomId, setRoomId] = useState(room?.id ?? free[0]?.id ?? "");
  const r = rooms.find((x) => x.id === roomId);
  const [g, setG] = useState({ name: "", doc: "", phone: "", origin: "", nationality: "NACIONAL" });
  const [from, setFrom] = useState(toInputDate(Date.now()));
  const [to, setTo] = useState(toInputDate(Date.now() + 86_400_000));
  const [rate, setRate] = useState(String(r?.baseRate ?? ""));
  const [deposit, setDeposit] = useState("");
  const [notes, setNotes] = useState("");
  const nights = daysBetween(fromInputDate(from), fromInputDate(to));
  const total = nights * num(rate || r?.baseRate);

  const pickClient = (doc: string) => {
    const c = clients.find((x) => x.doc && x.doc === doc);
    setG((x) => ({ ...x, doc, ...(c ? { name: c.name, phone: c.phone || "", origin: c.origin || "", nationality: c.nationality === "FOREIGNER" ? "EXTRANJERO" : "NACIONAL" } : {}) }));
  };
  const known = clients.find((x) => x.doc && x.doc === g.doc);

  const save = async () => {
    if (!r) return app.toast("Elige una habitación", "error");
    if (!g.name.trim()) return app.toast("Escribe el nombre del huésped", "error");
    if (fromInputDate(to) <= fromInputDate(from)) return app.toast("La salida debe ser posterior a la llegada", "error");
    const now = Date.now();
    const checkIn = reserve ? fromInputDate(from) : now;
    const bookingId = newId();
    const clientId = known?.id ?? newId();
    const ops = [
      { name: "hotel_bookings", id: bookingId, data: {
        roomId: r.id, guestName: g.name.trim(), guestDoc: g.doc.trim(), guestPhone: g.phone.trim(), guestOrigin: g.origin.trim() || null,
        guestNationality: g.nationality, checkInDate: checkIn, checkOutDate: fromInputDate(to), arrivalTime: null, deposit: num(deposit),
        initialNightsPaid: num(rate) > 0 ? Math.floor(num(deposit) / num(rate)) : 0, totalAmount: total, status: reserve ? "CONFIRMED" : "CHECKED_IN",
        notes: notes.trim() || null, timestamp: now, deleted: false } },
      { name: "hotel_clients", id: clientId, data: {
        name: g.name.trim(), doc: g.doc.trim(), phone: g.phone.trim(), origin: g.origin.trim(), nationality: g.nationality === "EXTRANJERO" ? "FOREIGNER" : "NATIONAL",
        notes: known?.notes ?? "", clientTag: known?.clientTag ?? "NORMAL", totalVisits: num(known?.totalVisits) + (reserve ? 0 : 1),
        lastVisitTimestamp: reserve ? num(known?.lastVisitTimestamp) : now, createdAt: known?.createdAt ?? now, updatedAt: now, deleted: false } },
    ];
    const roomStatus = reserve ? (fromInputDate(from) <= startOfDay() + 86_400_000 && r.status === "FREE" ? "RESERVED" : r.status) : "OCCUPIED";
    if (roomStatus !== r.status) ops.push({ name: "hotel_rooms", id: r.id, data: { status: roomStatus } as never });
    const ok = await app.run(async () => {
      await putMany(app.uid, ops as { name: string; id: string; data: Record<string, unknown> }[]);
      await logMovement(app.uid, reserve ? "BOOKING" : "CHECK_IN", reserve ? "Reserva registrada" : "Check-in", `${g.name.trim()} · Hab. ${r.number}`, soles(total), "#7C3AED");
      return true;
    }, reserve ? "Reserva registrada" : `Check-in en la habitación ${r.number} ✅`);
    if (ok) onClose();
  };

  return (
    <Modal title={reserve ? "Nueva reserva" : `Check-in${r ? ` · Habitación ${r.number}` : ""}`} onClose={onClose} wide
      footer={<><span className="muted">{nights} noche(s) × {soles(num(rate))} = <b>{soles(total)}</b></span><span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" onClick={save}>{reserve ? "Reservar" : "Registrar ingreso"}</button></>}>
      <Row>
        <Field label="Habitación">
          <select value={roomId} onChange={(e) => { setRoomId(e.target.value); setRate(String(rooms.find((x) => x.id === e.target.value)?.baseRate ?? "")); }}>
            {(reserve ? rooms : free).map((x) => <option key={x.id} value={x.id}>Hab. {x.number} · {ROOM_TYPE_LABEL[x.type] ?? x.type} · {soles(x.baseRate)} {reserve ? `(${ROOM_STATUS[x.status]?.label})` : ""}</option>)}
          </select>
        </Field>
        <Field label="Tarifa por noche (S/)"><input type="number" value={rate} onChange={(e) => setRate(e.target.value)} /></Field>
      </Row>
      <Row>
        <Field label="DNI / Pasaporte" hint={known ? `Huésped frecuente · ${known.totalVisits ?? 0} visita(s)${known.clientTag === "ALERT" ? " · ⚠ Con alerta" : known.clientTag === "VIP" ? " · ⭐ VIP" : ""}` : undefined}>
          <input autoFocus value={g.doc} onChange={(e) => pickClient(e.target.value)} list="guest-docs" />
        </Field>
        <datalist id="guest-docs">{clients.map((c) => <option key={c.id} value={c.doc}>{c.name}</option>)}</datalist>
        <Field label="Nombre completo"><input value={g.name} onChange={(e) => setG({ ...g, name: e.target.value })} /></Field>
      </Row>
      <Row>
        <Field label="Teléfono"><input value={g.phone} onChange={(e) => setG({ ...g, phone: e.target.value })} /></Field>
        <Field label="Procedencia"><input value={g.origin} onChange={(e) => setG({ ...g, origin: e.target.value })} placeholder="Ciudad de origen" /></Field>
        <Field label="Nacionalidad"><select value={g.nationality} onChange={(e) => setG({ ...g, nationality: e.target.value })}><option value="NACIONAL">Peruano</option><option value="EXTRANJERO">Extranjero</option></select></Field>
      </Row>
      <Row>
        <Field label="Llegada"><input type="date" value={from} disabled={!reserve} onChange={(e) => setFrom(e.target.value)} /></Field>
        <Field label="Salida"><input type="date" value={to} onChange={(e) => setTo(e.target.value)} /></Field>
        <Field label="Adelanto (S/)"><input type="number" value={deposit} onChange={(e) => setDeposit(e.target.value)} placeholder="0.00" /></Field>
      </Row>
      <Field label="Notas"><input value={notes} onChange={(e) => setNotes(e.target.value)} /></Field>
    </Modal>
  );
}

/** Ficha de una reserva: cargos, pagos, extender estadía, check-out y cancelación. */
export function BookingModal({ booking, room, charges, payments, onClose }: { booking: HotelBooking; room?: HotelRoom; charges: HotelCharge[]; payments: HotelPayment[]; onClose: () => void }) {
  const app = useApp();
  const bal = balanceOf(booking, charges, payments);
  const [form, setForm] = useState<"charge" | "pay" | "extend" | null>(null);
  const [amount, setAmount] = useState("");
  const [concept, setConcept] = useState("");
  const [newOut, setNewOut] = useState(toInputDate(booking.checkOutDate));
  const rate = num(room?.baseRate) || (num(booking.totalAmount) / daysBetween(booking.checkInDate, booking.checkOutDate));
  const myCharges = charges.filter((c) => c.bookingId === booking.id);
  const myPays = payments.filter((p) => p.bookingId === booking.id);

  const submit = async () => {
    const now = Date.now();
    if (form === "extend") {
      const out = fromInputDate(newOut);
      if (out <= booking.checkInDate) return app.toast("Fecha inválida", "error");
      const total = daysBetween(booking.checkInDate, out) * rate;
      await app.run(() => put(app.uid, "hotel_bookings", booking.id, { checkOutDate: out, totalAmount: total, timestamp: now }), "Estadía actualizada");
    } else {
      if (num(amount) <= 0) return app.toast("Monto inválido", "error");
      if (form === "charge") await app.run(() => put(app.uid, "hotel_charges", newId(), { bookingId: booking.id, concept: concept.trim() || "Consumo", amount: num(amount), timestamp: now, deleted: false }), "Cargo agregado");
      else await app.run(async () => {
        await put(app.uid, "hotel_payments", newId(), { bookingId: booking.id, amount: num(amount), nightsPaid: rate ? Math.floor(num(amount) / rate) : 0, timestamp: now, deleted: false });
        await logMovement(app.uid, "HOTEL_PAYMENT", "Pago de hospedaje", `${booking.guestName} · Hab. ${room?.number ?? ""}`, `+ S/${num(amount).toFixed(2)}`, "#059669");
      }, "Pago registrado");
    }
    setForm(null); setAmount(""); setConcept("");
  };

  const checkIn = async () => {
    await app.run(() => putMany(app.uid, [
      { name: "hotel_bookings", id: booking.id, data: { status: "CHECKED_IN", checkInDate: Date.now(), timestamp: Date.now() } },
      ...(room ? [{ name: "hotel_rooms", id: room.id, data: { status: "OCCUPIED" } }] : []),
    ]), "Check-in registrado");
    onClose();
  };
  const checkOut = async () => {
    if (bal.due > 0.01 && !(await app.confirm(`Queda un saldo de ${soles(bal.due)}`, "¿Registrar la salida igualmente?", { okText: "Registrar salida" }))) return;
    await app.run(async () => {
      await putMany(app.uid, [
        { name: "hotel_bookings", id: booking.id, data: { status: "CHECKED_OUT", timestamp: Date.now() } },
        ...(room ? [{ name: "hotel_rooms", id: room.id, data: { status: "DIRTY" } }] : []),
      ]);
      await logMovement(app.uid, "CHECK_OUT", "Check-out", `${booking.guestName} · Hab. ${room?.number ?? ""}`, soles(bal.total), "#64748B");
    }, "Salida registrada · habitación por limpiar 🧹");
    onClose();
  };
  const cancel = async () => {
    if (!(await app.confirm("¿Cancelar la reserva?", undefined, { danger: true, okText: "Cancelar reserva" }))) return;
    await app.run(() => putMany(app.uid, [
      { name: "hotel_bookings", id: booking.id, data: { status: "CANCELLED", timestamp: Date.now() } },
      ...(room && room.status === "RESERVED" ? [{ name: "hotel_rooms", id: room.id, data: { status: "FREE" } }] : []),
    ]), "Reserva cancelada");
    onClose();
  };

  const active = booking.status === "CHECKED_IN" || booking.status === "CONFIRMED";
  return (
    <Modal title={`${booking.guestName} · Hab. ${room?.number ?? "?"}`} onClose={onClose} wide
      footer={<>{booking.status === "CONFIRMED" && <button className="btn danger ghost" onClick={cancel}>Cancelar reserva</button>}<span className="grow" />
        {booking.status === "CONFIRMED" && <button className="btn primary" onClick={checkIn}>Registrar llegada</button>}
        {booking.status === "CHECKED_IN" && <button className="btn primary" onClick={checkOut}>Registrar salida (check-out)</button>}</>}>
      <div className="booking-grid">
        <div><span className="muted tiny">Documento</span><b>{booking.guestDoc || "—"}</b></div>
        <div><span className="muted tiny">Teléfono</span><b>{booking.guestPhone || "—"}</b></div>
        <div><span className="muted tiny">Llegada</span><b>{new Date(booking.checkInDate).toLocaleDateString("es-PE")}</b></div>
        <div><span className="muted tiny">Salida</span><b>{new Date(booking.checkOutDate).toLocaleDateString("es-PE")}</b></div>
        <div><span className="muted tiny">Noches</span><b>{daysBetween(booking.checkInDate, booking.checkOutDate)}</b></div>
        <div><span className="muted tiny">Procedencia</span><b>{booking.guestOrigin || "—"}</b></div>
      </div>
      <div className="balance-box">
        <div><span>Hospedaje</span><b>{soles(booking.totalAmount)}</b></div>
        <div><span>Cargos extra</span><b>{soles(bal.extra)}</b></div>
        <div><span>Pagado</span><b className="ok-t">{soles(bal.paid)}</b></div>
        <div className="due"><span>Saldo</span><b className={bal.due > 0 ? "danger-t" : "ok-t"}>{soles(bal.due)}</b></div>
      </div>
      {active && (
        <div className="row-actions">
          <button className="btn ghost" onClick={() => setForm("charge")}>+ Cargo (consumo, lavandería…)</button>
          <button className="btn ghost" onClick={() => setForm("extend")}>📅 Cambiar salida</button>
          <button className="btn primary" onClick={() => { setForm("pay"); setAmount(bal.due ? bal.due.toFixed(2) : ""); }}>💵 Registrar pago</button>
        </div>
      )}
      {form && (
        <div className="inline-form">
          {form === "extend" ? <Field label="Nueva fecha de salida"><input type="date" value={newOut} onChange={(e) => setNewOut(e.target.value)} /></Field> : (
            <Row>
              {form === "charge" && <Field label="Concepto"><input autoFocus value={concept} onChange={(e) => setConcept(e.target.value)} placeholder="Ej.: Desayuno" /></Field>}
              <Field label="Monto (S/)"><input autoFocus={form === "pay"} type="number" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
            </Row>
          )}
          <div className="row-actions"><button className="btn ghost" onClick={() => setForm(null)}>Cancelar</button><button className="btn primary" onClick={submit}>Guardar</button></div>
        </div>
      )}
      <div className="grid-2 mt">
        <div><h4>Cargos</h4>{myCharges.length === 0 ? <p className="muted tiny">Sin cargos extra</p> : <ul className="list">{myCharges.map((c) => <li key={c.id}><span className="grow">{c.concept}</span><b>{soles(c.amount)}</b></li>)}</ul>}</div>
        <div><h4>Pagos</h4>{num(booking.deposit) > 0 && <ul className="list"><li><span className="grow">Adelanto</span><b>{soles(booking.deposit)}</b></li></ul>}{myPays.length === 0 && !num(booking.deposit) ? <p className="muted tiny">Sin pagos</p> : <ul className="list">{myPays.map((p) => <li key={p.id}><span className="grow">{new Date(p.timestamp).toLocaleString("es-PE")}</span><b>{soles(p.amount)}</b></li>)}</ul>}</div>
      </div>
      {booking.notes && <p className="note">📝 {booking.notes}</p>}
    </Modal>
  );
}
