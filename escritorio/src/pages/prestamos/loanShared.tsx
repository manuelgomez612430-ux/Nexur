import { useMemo, useState } from "react";
import { useApp } from "../../lib/app";
import { logMovement, newId, putMany } from "../../lib/db";
import { dia, fecha, fromInputDate, num, phoneLink, soles, startOfDay, toInputDate } from "../../lib/format";
import type { Loan, LoanClient, LoanInstallment, LoanPayment } from "../../lib/types";
import { Field, Kpi, Modal, Pill, Progress, Row } from "../../components/ui";

export const FREQ: Record<string, string> = { DAILY: "Diario", WEEKLY: "Semanal", BIWEEKLY: "Quincenal", MONTHLY: "Mensual", NONE: "Pago único" };
export const LOAN_STATUS: Record<string, { label: string; tone: string }> = {
  ACTIVE: { label: "Activo", tone: "blue" }, PAID: { label: "Pagado", tone: "green" }, OVERDUE: { label: "En mora", tone: "red" }, REFINANCED: { label: "Refinanciado", tone: "gray" },
};

export function addStep(ms: number, freq: string, n: number) {
  const d = new Date(ms);
  if (freq === "WEEKLY") d.setDate(d.getDate() + 7 * n);
  else if (freq === "BIWEEKLY") d.setDate(d.getDate() + 15 * n);
  else if (freq === "MONTHLY") d.setMonth(d.getMonth() + n);
  else d.setDate(d.getDate() + n);
  return d.getTime();
}

export function loanInfo(loan: Loan, insts: LoanInstallment[]) {
  const mine = insts.filter((i) => i.loanId === loan.id).sort((a, b) => a.installmentNumber - b.installmentNumber);
  const paid = mine.reduce((a, i) => a + num(i.amountPaid), 0);
  const pending = mine.filter((i) => i.status !== "PAID");
  const due = pending.reduce((a, i) => a + num(i.amount) - num(i.amountPaid), 0);
  const overdue = pending.filter((i) => i.dueDate < startOfDay());
  const overdueAmount = overdue.reduce((a, i) => a + num(i.amount) - num(i.amountPaid), 0);
  const graceLimit = startOfDay() - num(loan.graceDays) * 86_400_000;
  const lateDays = overdue.length ? Math.max(0, Math.floor((graceLimit - overdue[0].dueDate) / 86_400_000)) : 0;
  const lateFee = lateDays * num(loan.lateFeeAmount);
  const status = loan.status === "PAID" || (mine.length > 0 && pending.length === 0) ? "PAID" : overdue.length ? "OVERDUE" : loan.status || "ACTIVE";
  return { insts: mine, paid, due, pending, overdue, overdueAmount, next: pending[0], status, lateFee, lateDays, progress: num(loan.totalToPay) ? paid / num(loan.totalToPay) : 0 };
}

/** Nuevo préstamo: préstamo + cronograma de cuotas + desembolso (pago tipo 1), como LoanDetailsActivity. */
export function NewLoanModal({ clients, clientId, onClose }: { clients: LoanClient[]; clientId?: string; onClose: () => void }) {
  const app = useApp();
  const [cid, setCid] = useState(clientId ?? "");
  const [newClient, setNewClient] = useState({ name: "", doc: "", phone: "" });
  const [amount, setAmount] = useState("");
  const [rate, setRate] = useState("20");
  const [count, setCount] = useState("24");
  const [freq, setFreq] = useState("DAILY");
  const [start, setStart] = useState(toInputDate(Date.now() + 86_400_000));
  const [fee, setFee] = useState("0");
  const [grace, setGrace] = useState("0");
  const [collateral, setCollateral] = useState("");

  const n = Math.max(1, Math.trunc(num(count)));
  const total = Math.round(num(amount) * (1 + num(rate) / 100) * 100) / 100;
  const quota = Math.round((total / n) * 100) / 100;
  const schedule = useMemo(() => Array.from({ length: n }, (_, i) => ({
    n: i + 1, due: addStep(fromInputDate(start), n > 1 ? freq : "NONE", i), amount: i === n - 1 ? Math.round((total - quota * (n - 1)) * 100) / 100 : quota,
  })), [n, start, freq, total, quota]);

  const save = async () => {
    if (num(amount) <= 0) return app.toast("Ingresa el monto a prestar", "error");
    if (!cid && !newClient.name.trim()) return app.toast("Elige o crea un cliente", "error");
    const now = Date.now();
    const clientIdFinal = cid || newId();
    const loanId = newId();
    const ops: { name: string; id: string; data: Record<string, unknown> }[] = [];
    if (!cid) ops.push({ name: "loan_clients", id: clientIdFinal, data: { name: newClient.name.trim(), doc: newClient.doc.trim(), phone: newClient.phone.trim(), address: null, score: 100, deleted: false } });
    ops.push({ name: "loans", id: loanId, data: {
      clientId: clientIdFinal, amount: num(amount), interestRate: num(rate), totalToPay: total, installmentsCount: n, frequency: n > 1 ? freq : "NONE",
      startDate: fromInputDate(start), createdAt: now, status: "ACTIVE", lateFeeAmount: num(fee), graceDays: Math.trunc(num(grace)),
      collateralDescription: collateral.trim() || null, personal: false, deleted: false } });
    schedule.forEach((s) => ops.push({ name: "loan_installments", id: newId(), data: { loanId, installmentNumber: s.n, amount: s.amount, amountPaid: 0, lateFeePaid: 0, dueDate: s.due, status: "PENDING", deleted: false } }));
    ops.push({ name: "loan_payments", id: newId(), data: { loanId, installmentId: null, amount: num(amount), lateFeeAmount: 0, type: 1, accountId: "", accountName: "", timestamp: now, montoAbonado: 0, deleted: false } });
    const name = cid ? clients.find((c) => c.id === cid)?.name : newClient.name;
    const ok = await app.run(async () => {
      await putMany(app.uid, ops);
      await logMovement(app.uid, "LOAN_CREATED", "Préstamo otorgado", `${name} · ${n} cuota(s) ${FREQ[n > 1 ? freq : "NONE"].toLowerCase()}`, `- S/${num(amount).toFixed(2)}`, "#0EA5E9");
      return true;
    }, "Préstamo registrado ✅");
    if (ok) onClose();
  };

  return (
    <Modal title="Nuevo préstamo" onClose={onClose} wide
      footer={<><span className="muted">Total a cobrar <b>{soles(total)}</b> · ganancia <b className="ok-t">{soles(total - num(amount))}</b></span><span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" onClick={save}>Desembolsar</button></>}>
      <div className="form-split">
        <div className="form-main">
          <Field label="Cliente">
            <select value={cid} onChange={(e) => setCid(e.target.value)}>
              <option value="">➕ Cliente nuevo…</option>
              {clients.map((c) => <option key={c.id} value={c.id}>{c.name}{c.doc ? ` · ${c.doc}` : ""}</option>)}
            </select>
          </Field>
          {!cid && (
            <Row>
              <Field label="Nombre"><input value={newClient.name} onChange={(e) => setNewClient({ ...newClient, name: e.target.value })} /></Field>
              <Field label="DNI"><input value={newClient.doc} onChange={(e) => setNewClient({ ...newClient, doc: e.target.value })} /></Field>
              <Field label="Teléfono"><input value={newClient.phone} onChange={(e) => setNewClient({ ...newClient, phone: e.target.value })} /></Field>
            </Row>
          )}
          <Row>
            <Field label="Monto a prestar (S/)"><input autoFocus type="number" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
            <Field label="Interés total (%)"><input type="number" value={rate} onChange={(e) => setRate(e.target.value)} /></Field>
          </Row>
          <Row>
            <Field label="N.º de cuotas"><input type="number" min="1" value={count} onChange={(e) => setCount(e.target.value)} /></Field>
            <Field label="Frecuencia"><select value={freq} onChange={(e) => setFreq(e.target.value)} disabled={n === 1}>{["DAILY", "WEEKLY", "BIWEEKLY", "MONTHLY"].map((f) => <option key={f} value={f}>{FREQ[f]}</option>)}</select></Field>
            <Field label="Primera cuota"><input type="date" value={start} onChange={(e) => setStart(e.target.value)} /></Field>
          </Row>
          <Row>
            <Field label="Mora por día (S/)"><input type="number" value={fee} onChange={(e) => setFee(e.target.value)} /></Field>
            <Field label="Días de gracia"><input type="number" value={grace} onChange={(e) => setGrace(e.target.value)} /></Field>
          </Row>
          <Field label="Garantía (opcional)"><input value={collateral} onChange={(e) => setCollateral(e.target.value)} placeholder="Ej.: TV Samsung 50''" /></Field>
        </div>
        <div className="form-side">
          <div className="sim">
            <div className="sim-row"><span>Cuota</span><b>{soles(quota)}</b></div>
            <div className="sim-row"><span>Cuotas</span><b>{n} · {FREQ[n > 1 ? freq : "NONE"]}</b></div>
            <div className="sim-row"><span>Termina</span><b>{dia(schedule[schedule.length - 1]?.due)}</b></div>
          </div>
          <div className="schedule">
            {schedule.slice(0, 40).map((s) => <div key={s.n} className="sim-row tiny"><span>#{s.n} · {dia(s.due)}</span><span>{soles(s.amount)}</span></div>)}
            {schedule.length > 40 && <div className="muted tiny">… y {schedule.length - 40} más</div>}
          </div>
        </div>
      </div>
    </Modal>
  );
}

/** Ficha del préstamo con cronograma y registro de pagos repartidos entre cuotas (processUnifiedPayment). */
export function LoanModal({ loan, client, insts, payments, onClose }: { loan: Loan; client?: LoanClient; insts: LoanInstallment[]; payments: LoanPayment[]; onClose: () => void }) {
  const app = useApp();
  const info = loanInfo(loan, insts);
  const [pay, setPay] = useState(false);
  const [amount, setAmount] = useState("");
  const [lateFee, setLateFee] = useState(String(info.lateFee || ""));
  const [account, setAccount] = useState("Efectivo");
  const myPays = payments.filter((p) => p.loanId === loan.id).sort((a, b) => b.timestamp - a.timestamp);
  const wa = phoneLink(client?.phone);

  const register = async () => {
    const amt = num(amount);
    const fee = Math.min(num(lateFee), amt);
    if (amt <= 0) return app.toast("Monto inválido", "error");
    if (amt - fee > info.due + 0.01) return app.toast(`No puede cobrar más de la deuda (${soles(info.due)})`, "error");
    let remaining = amt - fee;
    const ops: { name: string; id: string; data: Record<string, unknown> }[] = [];
    const now = Date.now();
    let first = true;
    const updated = new Map<string, number>();
    for (const inst of info.pending) {
      if (remaining <= 0.0001) break;
      const debt = num(inst.amount) - num(inst.amountPaid);
      const part = Math.min(debt, remaining);
      const newPaid = Math.round((num(inst.amountPaid) + part) * 100) / 100;
      updated.set(inst.id, newPaid);
      ops.push({ name: "loan_installments", id: inst.id, data: { amountPaid: newPaid, lateFeePaid: num(inst.lateFeePaid) + (first ? fee : 0), status: newPaid >= num(inst.amount) - 0.01 ? "PAID" : "PARTIAL" } });
      ops.push({ name: "loan_payments", id: newId(), data: { loanId: loan.id, installmentId: inst.id, amount: Math.round(part * 100) / 100, lateFeeAmount: first ? fee : 0, type: 0, accountId: "", accountName: account, timestamp: now, montoAbonado: Math.round(part * 100) / 100, deleted: false } });
      remaining -= part;
      first = false;
    }
    if (ops.length === 0 && fee > 0) ops.push({ name: "loan_payments", id: newId(), data: { loanId: loan.id, installmentId: null, amount: 0, lateFeeAmount: fee, type: 0, accountName: account, timestamp: now, deleted: false } });
    const allPaid = info.insts.every((i) => i.status === "PAID" || (updated.get(i.id) ?? 0) >= num(i.amount) - 0.01);
    if (allPaid) ops.push({ name: "loans", id: loan.id, data: { status: "PAID" } });
    const ok = await app.run(async () => {
      await putMany(app.uid, ops);
      await logMovement(app.uid, "PAYMENT_REGISTERED", "Abono Registrado", `Abono de ${client?.name ?? "cliente"} ➔ ${account} • ${amt.toFixed(2)}`, `S/${amt.toFixed(2)}`, "#059669");
      return true;
    }, allPaid ? "¡Préstamo cancelado por completo! 🎉" : "Pago registrado");
    if (ok) { setPay(false); setAmount(""); }
  };

  const reminder = `Hola ${client?.name?.split(" ")[0] ?? ""}, te recordamos tu cuota de ${soles(info.next ? num(info.next.amount) - num(info.next.amountPaid) : 0)} con vencimiento ${info.next ? dia(info.next.dueDate) : ""}. Saldo total: ${soles(info.due)}. ¡Gracias!`;

  return (
    <Modal title={`Préstamo · ${client?.name ?? "Cliente"}`} onClose={onClose} wide
      footer={<>{wa && <button className="btn ghost" onClick={() => window.open(`${wa}?text=${encodeURIComponent(reminder)}`, "_blank")}>💬 Recordar por WhatsApp</button>}<span className="grow" />{info.status !== "PAID" && <button className="btn primary" onClick={() => { setPay(true); setAmount(info.next ? String(Math.round((num(info.next.amount) - num(info.next.amountPaid) + info.lateFee) * 100) / 100) : ""); }}>💵 Registrar pago</button>}</>}>
      <section className="kpis">
        <Kpi label="Prestado" value={soles(loan.amount)} sub={`${loan.interestRate}% interés`} />
        <Kpi label="Total a pagar" value={soles(loan.totalToPay)} sub={`${loan.installmentsCount} cuota(s) · ${FREQ[loan.frequency] ?? loan.frequency}`} />
        <Kpi tone="green" label="Cobrado" value={soles(info.paid)} />
        <Kpi tone={info.overdue.length ? "red" : "purple"} label="Saldo" value={soles(info.due)} sub={info.overdue.length ? `${info.overdue.length} cuota(s) vencidas${info.lateFee ? ` · mora ${soles(info.lateFee)}` : ""}` : undefined} />
      </section>
      <Progress value={info.paid} max={num(loan.totalToPay)} tone={info.status === "PAID" ? "green" : "purple"} />
      <div className="muted tiny mt">Inicio {dia(loan.startDate)} · <Pill tone={LOAN_STATUS[info.status]?.tone}>{LOAN_STATUS[info.status]?.label}</Pill>{loan.collateralDescription ? ` · Garantía: ${loan.collateralDescription}` : ""}</div>

      {pay && (
        <div className="inline-form">
          <Row>
            <Field label="Monto recibido (S/)"><input autoFocus type="number" value={amount} onChange={(e) => setAmount(e.target.value)} /></Field>
            <Field label="De eso, mora (S/)"><input type="number" value={lateFee} onChange={(e) => setLateFee(e.target.value)} /></Field>
            <Field label="Recibido en"><select value={account} onChange={(e) => setAccount(e.target.value)}>{["Efectivo", "Yape", "Plin", "BCP", "Interbank", "BBVA", "Otro"].map((x) => <option key={x}>{x}</option>)}</select></Field>
          </Row>
          <div className="row-actions"><span className="muted tiny grow">Se aplica a las cuotas más antiguas primero.</span><button className="btn ghost" onClick={() => setPay(false)}>Cancelar</button><button className="btn primary" onClick={register}>Confirmar pago</button></div>
        </div>
      )}

      <div className="grid-2 mt">
        <div>
          <h4>Cronograma</h4>
          <div className="table-wrap scroll-y">
            <table className="table compact">
              <thead><tr><th>#</th><th>Vence</th><th className="r">Cuota</th><th className="r">Pagado</th><th>Estado</th></tr></thead>
              <tbody>
                {info.insts.map((i) => (
                  <tr key={i.id} className={i.status !== "PAID" && i.dueDate < startOfDay() ? "row-late" : ""}>
                    <td>{i.installmentNumber}</td><td>{dia(i.dueDate)}</td><td className="r">{soles(i.amount)}</td><td className="r">{soles(i.amountPaid)}</td>
                    <td>{i.status === "PAID" ? <Pill tone="green">Pagada</Pill> : i.dueDate < startOfDay() ? <Pill tone="red">Vencida</Pill> : i.status === "PARTIAL" ? <Pill tone="amber">Parcial</Pill> : <Pill tone="gray">Pendiente</Pill>}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
        </div>
        <div>
          <h4>Pagos y desembolsos</h4>
          <ul className="timeline scroll-y">
            {myPays.map((p) => (
              <li key={p.id}>
                <span className="tl-dot" style={{ background: p.type === 1 ? "#0EA5E9" : "#059669" }} />
                <div className="grow"><b>{p.type === 1 ? "Desembolso" : "Pago"}</b><div className="muted tiny">{fecha(p.timestamp)}{p.accountName ? ` · ${p.accountName}` : ""}{num(p.lateFeeAmount) ? ` · mora ${soles(p.lateFeeAmount)}` : ""}</div></div>
                <b className={p.type === 1 ? "" : "ok-t"}>{p.type === 1 ? "−" : "+"} {soles(num(p.amount) + num(p.lateFeeAmount))}</b>
              </li>
            ))}
          </ul>
        </div>
      </div>
    </Modal>
  );
}
