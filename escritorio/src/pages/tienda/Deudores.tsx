import { useMemo, useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { logMovement, newId, put, putMany } from "../../lib/db";
import { dia, fecha, fromInputDate, num, phoneLink, soles, startOfDay, toInputDate, toMillis } from "../../lib/format";
import type { DebtDetail, Debtor } from "../../lib/types";
import { DataTable, Empty, Field, Kpi, Modal, PageHead, Pill, Row, type Column } from "../../components/ui";

export default function Deudores() {
  const debtors = useCol<Debtor>("debtors");
  const details = useCol<DebtDetail>("debt_details");
  const [open, setOpen] = useState<Debtor | null>(null);
  const [newDebt, setNewDebt] = useState(false);

  const total = debtors.data.reduce((a, d) => a + num(d.deudaTotal), 0);
  const overdue = debtors.data.filter((d) => d.fechaCobro && d.fechaCobro > 0 && d.fechaCobro < startOfDay());
  const today = debtors.data.filter((d) => d.fechaCobro && d.fechaCobro >= startOfDay() && d.fechaCobro < startOfDay() + 86_400_000);

  const cols: Column<Debtor>[] = [
    { key: "n", label: "Cliente", sort: (d) => d.nombre.toLowerCase(), csv: (d) => d.nombre, render: (d) => <div className="who"><div className="avatar sm">{d.nombre.charAt(0).toUpperCase()}</div><div><b>{d.nombre}</b><div className="muted tiny">{d.telefono || "Sin teléfono"}</div></div></div> },
    { key: "u", label: "Último movimiento", sort: (d) => num(d.ultimaActualizacion), render: (d) => <span className="muted">{fecha(d.ultimaActualizacion)}</span> },
    { key: "c", label: "Fecha de cobro", sort: (d) => num(d.fechaCobro), csv: (d) => (d.fechaCobro ? dia(d.fechaCobro) : ""), render: (d) => !d.fechaCobro ? <span className="muted">—</span> : <Pill tone={d.fechaCobro < startOfDay() ? "red" : d.fechaCobro < startOfDay() + 86_400_000 ? "amber" : "gray"}>{dia(d.fechaCobro)}</Pill> },
    { key: "d", label: "Debe", align: "r", sort: (d) => num(d.deudaTotal), csv: (d) => num(d.deudaTotal), render: (d) => <b className="danger-t">{soles(d.deudaTotal)}</b> },
  ];

  return (
    <div className="page">
      <PageHead title="Deudores (fiado)" sub="Lo que tus clientes te deben, con su historial de consumos y abonos.">
        <button className="btn primary" onClick={() => setNewDebt(true)}>+ Nueva deuda</button>
      </PageHead>
      <section className="kpis">
        <Kpi tone="red" icon="📒" label="Total por cobrar" value={soles(total)} sub={`${debtors.data.length} cliente(s)`} />
        <Kpi tone={overdue.length ? "amber" : undefined} icon="⏰" label="Cobros atrasados" value={overdue.length} sub={soles(overdue.reduce((a, d) => a + num(d.deudaTotal), 0))} />
        <Kpi icon="📅" label="Cobrar hoy" value={today.length} sub={soles(today.reduce((a, d) => a + num(d.deudaTotal), 0))} />
        <Kpi icon="📊" label="Deuda promedio" value={soles(debtors.data.length ? total / debtors.data.length : 0)} />
      </section>
      <DataTable rows={debtors.data} columns={cols} loading={debtors.loading} search={(d) => `${d.nombre} ${d.telefono}`} onRow={setOpen} exportName="deudores"
        initialSort={{ key: "d", dir: -1 }} empty={<Empty icon="🎉" title="Nadie te debe" text="Cuando fíes a un cliente regístralo aquí." />} />
      {open && <DebtorModal debtor={debtors.data.find((d) => d.id === open.id) ?? open} details={details.data.filter((x) => x.debtorId === open.id)} onClose={() => setOpen(null)} />}
      {newDebt && <NewDebt debtors={debtors.data} onClose={() => setNewDebt(false)} />}
    </div>
  );
}

function NewDebt({ debtors, onClose }: { debtors: Debtor[]; onClose: () => void }) {
  const app = useApp();
  const [name, setName] = useState("");
  const [phone, setPhone] = useState("");
  const [concept, setConcept] = useState("");
  const [amount, setAmount] = useState("");
  const [due, setDue] = useState("");
  const existing = debtors.find((d) => d.nombre.trim().toLowerCase() === name.trim().toLowerCase());
  const save = async () => {
    if (!name.trim() || num(amount) <= 0) return app.toast("Escribe el nombre y un monto mayor a 0", "error");
    const id = existing?.id ?? newId();
    const now = Date.now();
    const ok = await app.run(async () => {
      await putMany(app.uid, [
        { name: "debtors", id, data: { nombre: existing?.nombre ?? name.trim(), telefono: phone || existing?.telefono || "", deudaTotal: num(existing?.deudaTotal) + num(amount), fechaCobro: fromInputDate(due) || existing?.fechaCobro || 0, ultimaActualizacion: now, deleted: false } },
        { name: "debt_details", id: newId(), data: { debtorId: id, concepto: concept.trim() || "Consumo", monto: num(amount), fecha: now, deleted: false } },
      ]);
      await logMovement(app.uid, "DEBT_ADDED", "Fiado registrado", `${name.trim()} · ${concept || "Consumo"}`, `S/${num(amount).toFixed(2)}`, "#F59E0B");
      return true;
    }, "Deuda registrada");
    if (ok) onClose();
  };
  return (
    <Modal title="Nueva deuda" onClose={onClose} footer={<><span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" onClick={save}>Registrar</button></>}>
      <Row>
        <Field label="Cliente" hint={existing ? `Ya debe ${soles(existing.deudaTotal)}; se sumará a su cuenta.` : undefined}><input autoFocus list="deb-list" value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <datalist id="deb-list">{debtors.map((d) => <option key={d.id} value={d.nombre} />)}</datalist>
        <Field label="Teléfono"><input value={phone} onChange={(e) => setPhone(e.target.value)} placeholder={existing?.telefono} /></Field>
      </Row>
      <Field label="¿Qué se llevó?"><input value={concept} onChange={(e) => setConcept(e.target.value)} placeholder="Ej.: 2 kg de arroz, 1 aceite" /></Field>
      <Row>
        <Field label="Monto (S/)"><input type="number" step="0.10" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
        <Field label="Fecha de cobro (opcional)"><input type="date" value={due} onChange={(e) => setDue(e.target.value)} /></Field>
      </Row>
    </Modal>
  );
}

function DebtorModal({ debtor, details, onClose }: { debtor: Debtor; details: DebtDetail[]; onClose: () => void }) {
  const app = useApp();
  const [mode, setMode] = useState<"pay" | "add" | null>(null);
  const [amount, setAmount] = useState("");
  const [concept, setConcept] = useState("");
  const [due, setDue] = useState(toInputDate(debtor.fechaCobro || 0));
  const hist = useMemo(() => [...details].sort((a, b) => toMillis(b.fecha) - toMillis(a.fecha)), [details]);
  const wa = phoneLink(debtor.telefono);
  const reminder = `Hola ${debtor.nombre.split(" ")[0]}, te saluda ${app.storeName}. Te recordamos que tienes un saldo pendiente de ${soles(debtor.deudaTotal)}. ¡Gracias!`;

  const apply = async () => {
    const m = num(amount);
    if (m <= 0) return app.toast("Ingresa un monto mayor a 0", "error");
    if (mode === "pay" && m > num(debtor.deudaTotal) + 0.01) return app.toast(`El abono no puede ser mayor a la deuda (${soles(debtor.deudaTotal)})`, "error");
    const now = Date.now();
    const newTotal = mode === "pay" ? Math.max(0, num(debtor.deudaTotal) - m) : num(debtor.deudaTotal) + m;
    const ok = await app.run(async () => {
      await putMany(app.uid, [
        { name: "debtors", id: debtor.id, data: { deudaTotal: newTotal, ultimaActualizacion: now, deleted: newTotal <= 0.009 } },
        { name: "debt_details", id: newId(), data: { debtorId: debtor.id, concepto: mode === "pay" ? `Abono${concept ? ` · ${concept}` : ""}` : concept.trim() || "Consumo", monto: mode === "pay" ? -m : m, fecha: now, deleted: false } },
      ]);
      await logMovement(app.uid, mode === "pay" ? "DEBT_PAYMENT" : "DEBT_ADDED", mode === "pay" ? "Abono recibido" : "Fiado registrado", debtor.nombre, `${mode === "pay" ? "+" : ""} S/${m.toFixed(2)}`, mode === "pay" ? "#059669" : "#F59E0B");
      return true;
    }, mode === "pay" ? (newTotal <= 0.009 ? "¡Deuda saldada! 🎉" : "Abono registrado") : "Consumo agregado");
    if (ok) { if (newTotal <= 0.009) onClose(); setMode(null); setAmount(""); setConcept(""); }
  };

  const saveDue = (v: string) => { setDue(v); app.run(() => put(app.uid, "debtors", debtor.id, { fechaCobro: fromInputDate(v) }), "Fecha de cobro actualizada"); };

  return (
    <Modal title={debtor.nombre} onClose={onClose} wide>
      <div className="debt-head">
        <div><span className="muted">Debe</span><div className="big-amount danger-t">{soles(debtor.deudaTotal)}</div></div>
        <Field label="Fecha de cobro"><input type="date" value={due} onChange={(e) => saveDue(e.target.value)} /></Field>
        <div className="row-actions">
          {wa && <button className="btn ghost" onClick={() => window.open(`${wa}?text=${encodeURIComponent(reminder)}`, "_blank")}>💬 Recordar por WhatsApp</button>}
          <button className="btn ghost" onClick={() => setMode("add")}>+ Agregar consumo</button>
          <button className="btn primary" onClick={() => { setMode("pay"); setAmount(String(debtor.deudaTotal)); }}>💵 Registrar abono</button>
        </div>
      </div>
      {mode && (
        <div className="inline-form">
          <Row>
            <Field label={mode === "pay" ? "Monto del abono (S/)" : "Monto (S/)"}><input autoFocus type="number" step="0.10" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
            <Field label={mode === "pay" ? "Nota (opcional)" : "¿Qué se llevó?"}><input value={concept} onChange={(e) => setConcept(e.target.value)} /></Field>
          </Row>
          <div className="row-actions"><button className="btn ghost" onClick={() => setMode(null)}>Cancelar</button><button className="btn primary" onClick={apply}>{mode === "pay" ? "Confirmar abono" : "Agregar"}</button></div>
        </div>
      )}
      <h3 className="mt">Historial</h3>
      {hist.length === 0 ? <Empty icon="📒" title="Sin movimientos registrados" /> : (
        <ul className="timeline">
          {hist.map((h) => (
            <li key={h.id}>
              <span className="tl-dot" style={{ background: h.monto < 0 ? "#059669" : "#F59E0B" }} />
              <div className="grow"><b>{h.concepto}</b><div className="muted tiny">{fecha(h.fecha)}</div></div>
              <b className={h.monto < 0 ? "ok-t" : "danger-t"}>{h.monto < 0 ? "− " : "+ "}{soles(Math.abs(h.monto))}</b>
            </li>
          ))}
        </ul>
      )}
    </Modal>
  );
}
