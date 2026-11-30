import { useMemo, useState } from "react";
import { useCol } from "../../lib/app";
import { dia, soles, startOfDay } from "../../lib/format";
import type { HotelBooking, HotelCharge, HotelClient, HotelPayment, HotelRoom } from "../../lib/types";
import { DataTable, Empty, Kpi, PageHead, Pill, Tabs, type Column } from "../../components/ui";
import { BOOKING_LABEL, BookingModal, CheckInModal, balanceOf } from "./hotelShared";

type Tab = "today" | "inhouse" | "future" | "history";

export default function Reservas() {
  const rooms = useCol<HotelRoom>("hotel_rooms");
  const bookings = useCol<HotelBooking>("hotel_bookings");
  const charges = useCol<HotelCharge>("hotel_charges");
  const payments = useCol<HotelPayment>("hotel_payments");
  const clients = useCol<HotelClient>("hotel_clients");
  const [tab, setTab] = useState<Tab>("inhouse");
  const [open, setOpen] = useState<HotelBooking | null>(null);
  const [newRes, setNewRes] = useState(false);
  const today = startOfDay(), tomorrow = today + 86_400_000;

  const filters: Record<Tab, (b: HotelBooking) => boolean> = {
    today: (b) => (b.status === "CONFIRMED" && b.checkInDate < tomorrow) || (b.status === "CHECKED_IN" && b.checkOutDate < tomorrow),
    inhouse: (b) => b.status === "CHECKED_IN",
    future: (b) => b.status === "CONFIRMED",
    history: (b) => b.status === "CHECKED_OUT" || b.status === "CANCELLED",
  };
  const rows = useMemo(() => bookings.data.filter(filters[tab]).sort((a, b) => (tab === "history" ? b.checkOutDate - a.checkOutDate : a.checkInDate - b.checkInDate)),
    // eslint-disable-next-line react-hooks/exhaustive-deps
    [bookings.data, tab]);
  const roomNo = (id: string) => rooms.data.find((r) => r.id === id)?.number ?? "?";

  const cols: Column<HotelBooking>[] = [
    { key: "h", label: "Hab.", sort: (b) => roomNo(b.roomId), csv: (b) => roomNo(b.roomId), render: (b) => <span className="room-badge">{roomNo(b.roomId)}</span> },
    { key: "g", label: "Huésped", sort: (b) => b.guestName, csv: (b) => b.guestName, render: (b) => <><b>{b.guestName}</b><div className="muted tiny">{[b.guestDoc, b.guestOrigin].filter(Boolean).join(" · ")}</div></> },
    { key: "in", label: "Llegada", sort: (b) => b.checkInDate, csv: (b) => dia(b.checkInDate), render: (b) => dia(b.checkInDate) },
    { key: "out", label: "Salida", sort: (b) => b.checkOutDate, csv: (b) => dia(b.checkOutDate), render: (b) => <span className={b.status === "CHECKED_IN" && b.checkOutDate < tomorrow ? "warn-t" : ""}>{dia(b.checkOutDate)}</span> },
    { key: "s", label: "Estado", render: (b) => <Pill tone={BOOKING_LABEL[b.status]?.tone}>{BOOKING_LABEL[b.status]?.label ?? b.status}</Pill> },
    { key: "t", label: "Total", align: "r", sort: (b) => balanceOf(b, charges.data, payments.data).total, csv: (b) => balanceOf(b, charges.data, payments.data).total, render: (b) => soles(balanceOf(b, charges.data, payments.data).total) },
    { key: "d", label: "Saldo", align: "r", sort: (b) => balanceOf(b, charges.data, payments.data).due, render: (b) => { const d = balanceOf(b, charges.data, payments.data).due; return d > 0.01 && b.status !== "CANCELLED" ? <b className="danger-t">{soles(d)}</b> : <span className="ok-t">Pagado</span>; } },
  ];

  const inhouse = bookings.data.filter(filters.inhouse);
  return (
    <div className="page">
      <PageHead title="Reservas" sub="Llegadas, huéspedes en casa, reservas futuras e historial.">
        <button className="btn primary" onClick={() => setNewRes(true)}>+ Nueva reserva</button>
      </PageHead>
      <section className="kpis">
        <Kpi tone="purple" icon="🛏" label="Huéspedes en casa" value={inhouse.length} />
        <Kpi icon="🧳" label="Llegan hoy" value={bookings.data.filter((b) => b.status === "CONFIRMED" && b.checkInDate < tomorrow).length} />
        <Kpi icon="🚪" label="Salen hoy" value={inhouse.filter((b) => b.checkOutDate < tomorrow).length} />
        <Kpi icon="💵" tone="red" label="Saldo por cobrar" value={soles(inhouse.reduce((a, b) => a + balanceOf(b, charges.data, payments.data).due, 0))} />
      </section>
      <Tabs<Tab> value={tab} onChange={setTab} items={[
        { id: "today", label: "Hoy", count: bookings.data.filter(filters.today).length },
        { id: "inhouse", label: "En casa", count: inhouse.length },
        { id: "future", label: "Reservas futuras", count: bookings.data.filter(filters.future).length },
        { id: "history", label: "Historial", count: bookings.data.filter(filters.history).length },
      ]} />
      <DataTable rows={rows} columns={cols} loading={bookings.loading} search={(b) => `${b.guestName} ${b.guestDoc} ${roomNo(b.roomId)}`} onRow={setOpen} exportName="reservas" empty={<Empty icon="🛎" title="Nada por aquí" />} />
      {open && <BookingModal booking={bookings.data.find((b) => b.id === open.id) ?? open} room={rooms.data.find((r) => r.id === open.roomId)} charges={charges.data} payments={payments.data} onClose={() => setOpen(null)} />}
      {newRes && <CheckInModal reserve rooms={rooms.data} clients={clients.data} onClose={() => setNewRes(false)} />}
    </div>
  );
}
