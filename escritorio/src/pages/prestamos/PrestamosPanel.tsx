import { useMemo, useState } from "react";
import { useCol } from "../../lib/app";
import { DAY, num, soles, startOfDay, startOfMonth, toMillis } from "../../lib/format";
import type { Loan, LoanClient, LoanInstallment, LoanPayment } from "../../lib/types";
import { Bars, Card, Donut, Empty, Kpi, PageHead } from "../../components/ui";
import { LoanModal, NewLoanModal, loanInfo } from "./loanShared";

export default function PrestamosPanel({ go }: { go: (id: string) => void }) {
  const loans = useCol<Loan>("loans");
  const insts = useCol<LoanInstallment>("loan_installments");
  const pays = useCol<LoanPayment>("loan_payments");
  const clients = useCol<LoanClient>("loan_clients");
  const [create, setCreate] = useState(false);
  const [open, setOpen] = useState<Loan | null>(null);

  const s = useMemo(() => {
    const infos = loans.data.map((l) => ({ l, i: loanInfo(l, insts.data) }));
    const active = infos.filter((x) => x.i.status !== "PAID");
    const incoming = pays.data.filter((p) => p.type !== 1);
    const today = startOfDay();
    const collectedToday = incoming.filter((p) => toMillis(p.timestamp) >= today).reduce((a, p) => a + num(p.amount) + num(p.lateFeeAmount), 0);
    const collectedMonth = incoming.filter((p) => toMillis(p.timestamp) >= startOfMonth()).reduce((a, p) => a + num(p.amount) + num(p.lateFeeAmount), 0);
    const lentMonth = pays.data.filter((p) => p.type === 1 && toMillis(p.timestamp) >= startOfMonth()).reduce((a, p) => a + num(p.amount), 0);
    const dueToday = insts.data.filter((i) => i.status !== "PAID" && i.dueDate >= today && i.dueDate < today + DAY);
    const capitalOut = active.reduce((a, x) => a + num(x.l.amount) * (1 - Math.min(1, x.i.progress)), 0);
    const days = Array.from({ length: 14 }, (_, k) => {
      const from = today - (13 - k) * DAY;
      return { label: new Date(from).getDate().toString(), value: incoming.filter((p) => toMillis(p.timestamp) >= from && toMillis(p.timestamp) < from + DAY).reduce((a, p) => a + num(p.amount) + num(p.lateFeeAmount), 0) };
    });
    return {
      infos, active,
      receivable: active.reduce((a, x) => a + x.i.due, 0),
      overdue: active.filter((x) => x.i.overdue.length),
      overdueAmount: active.reduce((a, x) => a + x.i.overdueAmount, 0),
      collectedToday, collectedMonth, lentMonth, dueToday, capitalOut, days,
      profit: loans.data.reduce((a, l) => a + num(l.totalToPay) - num(l.amount), 0),
    };
  }, [loans.data, insts.data, pays.data]);

  const clientOf = (id: string) => clients.data.find((c) => c.id === id);
  const mora = s.receivable ? Math.round((s.overdueAmount / s.receivable) * 100) : 0;

  return (
    <div className="page">
      <PageHead title="Panel de préstamos" sub={`${s.active.length} préstamos activos · ${clients.data.length} clientes`}>
        <button className="btn ghost" onClick={() => go("cobranza")}>📅 Cobranza del día</button>
        <button className="btn primary" onClick={() => setCreate(true)}>+ Nuevo préstamo</button>
      </PageHead>
      <section className="kpis">
        <Kpi tone="purple" icon="💰" label="Por cobrar" value={soles(s.receivable)} sub={`Capital en la calle ≈ ${soles(s.capitalOut)}`} />
        <Kpi tone="green" icon="💵" label="Cobrado hoy" value={soles(s.collectedToday)} sub={`Este mes ${soles(s.collectedMonth)}`} />
        <Kpi icon="📅" label="Cuotas de hoy" value={s.dueToday.length} sub={soles(s.dueToday.reduce((a, i) => a + num(i.amount) - num(i.amountPaid), 0))} onClick={() => go("cobranza")} />
        <Kpi tone={s.overdue.length ? "red" : undefined} icon="⏰" label="En mora" value={s.overdue.length} sub={`${soles(s.overdueAmount)} · ${mora}% de la cartera`} alert={s.overdue.length > 0} onClick={() => go("cobranza")} />
      </section>
      <section className="grid-3">
        <Card title="Cobros · últimos 14 días" className="span-2"><Bars data={s.days} format={soles} /></Card>
        <Card title="Estado de la cartera">
          {loans.data.length ? <Donut parts={[
            { label: "Al día", value: s.active.length - s.overdue.length, color: "#7C3AED" },
            { label: "En mora", value: s.overdue.length, color: "#EF4444" },
            { label: "Pagados", value: s.infos.length - s.active.length, color: "#10B981" },
          ]} center={<><b>{loans.data.length}</b><span className="muted tiny">préstamos</span></>} /> : <Empty icon="💰" title="Sin préstamos" />}
        </Card>
      </section>
      <section className="grid-2">
        <Card title="Clientes con mora" actions={<button className="link" onClick={() => go("cobranza")}>Ir a cobranza</button>}>
          {s.overdue.length === 0 ? <Empty icon="👏" title="Nadie está atrasado" /> : (
            <ul className="list">
              {s.overdue.sort((a, b) => b.i.overdueAmount - a.i.overdueAmount).slice(0, 8).map(({ l, i }) => (
                <li key={l.id} className="clickable" onClick={() => setOpen(l)}><span className="grow"><b>{clientOf(l.clientId)?.name ?? "Cliente"}</b><div className="muted tiny">{i.overdue.length} cuota(s) · {i.lateDays} día(s) de atraso</div></span><b className="danger-t">{soles(i.overdueAmount)}</b></li>
              ))}
            </ul>
          )}
        </Card>
        <Card title="Resumen del mes">
          <ul className="list">
            <li><span className="grow">Prestado este mes</span><b>{soles(s.lentMonth)}</b></li>
            <li><span className="grow">Cobrado este mes</span><b className="ok-t">{soles(s.collectedMonth)}</b></li>
            <li><span className="grow">Ganancia proyectada (todos los préstamos)</span><b>{soles(s.profit)}</b></li>
            <li><span className="grow">Préstamos pagados por completo</span><b>{s.infos.length - s.active.length}</b></li>
          </ul>
        </Card>
      </section>
      {create && <NewLoanModal clients={clients.data} onClose={() => setCreate(false)} />}
      {open && <LoanModal loan={loans.data.find((l) => l.id === open.id) ?? open} client={clientOf(open.clientId)} insts={insts.data} payments={pays.data} onClose={() => setOpen(null)} />}
    </div>
  );
}
