import { useMemo, useState } from "react";
import { useCol } from "../../lib/app";
import { DAY, dia, num, phoneLink, soles, startOfDay } from "../../lib/format";
import type { Loan, LoanClient, LoanInstallment, LoanPayment } from "../../lib/types";
import { Empty, Kpi, PageHead, Pill, Tabs } from "../../components/ui";
import { LoanModal, loanInfo } from "./loanShared";

type Tab = "today" | "late" | "week";

export default function Cobranza() {
  const loans = useCol<Loan>("loans");
  const insts = useCol<LoanInstallment>("loan_installments");
  const pays = useCol<LoanPayment>("loan_payments");
  const clients = useCol<LoanClient>("loan_clients");
  const [tab, setTab] = useState<Tab>("today");
  const [open, setOpen] = useState<Loan | null>(null);
  const today = startOfDay();

  const rows = useMemo(() => {
    const out: { loan: Loan; client?: LoanClient; amount: number; due: number; count: number; total: number; late: number }[] = [];
    loans.data.forEach((l) => {
      const i = loanInfo(l, insts.data);
      if (i.status === "PAID") return;
      const sel = i.pending.filter((x) => tab === "today" ? x.dueDate >= today && x.dueDate < today + DAY : tab === "late" ? x.dueDate < today : x.dueDate >= today && x.dueDate < today + 7 * DAY);
      if (!sel.length) return;
      out.push({ loan: l, client: clients.data.find((c) => c.id === l.clientId), amount: sel.reduce((a, x) => a + num(x.amount) - num(x.amountPaid), 0) + (tab === "late" ? i.lateFee : 0), due: sel[0].dueDate, count: sel.length, total: i.due, late: i.lateDays });
    });
    return out.sort((a, b) => (tab === "late" ? b.amount - a.amount : a.due - b.due));
  }, [loans.data, insts.data, clients.data, tab, today]);

  const collected = pays.data.filter((p) => p.type !== 1 && p.timestamp >= today).reduce((a, p) => a + num(p.amount) + num(p.lateFeeAmount), 0);
  const goal = rows.reduce((a, r) => a + r.amount, 0);

  return (
    <div className="page narrow">
      <PageHead title="Cobranza" sub={new Date().toLocaleDateString("es-PE", { weekday: "long", day: "numeric", month: "long" })} />
      <section className="kpis three">
        <Kpi tone="purple" icon="🎯" label={tab === "today" ? "Por cobrar hoy" : tab === "late" ? "Atrasado (con mora)" : "Por cobrar en 7 días"} value={soles(goal)} sub={`${rows.length} cliente(s)`} />
        <Kpi tone="green" icon="💵" label="Ya cobrado hoy" value={soles(collected)} />
        <Kpi icon="📈" label="Avance de hoy" value={tab === "today" && goal + collected > 0 ? `${Math.round((collected / (goal + collected)) * 100)}%` : "—"} />
      </section>
      <Tabs<Tab> value={tab} onChange={setTab} items={[{ id: "today", label: "Vencen hoy" }, { id: "late", label: "Atrasados" }, { id: "week", label: "Próximos 7 días" }]} />
      {rows.length === 0 ? <Empty icon="✅" title={tab === "late" ? "Nadie está atrasado" : "No hay cuotas en este rango"} /> : (
        <ul className="collect-list">
          {rows.map((r) => {
            const wa = phoneLink(r.client?.phone);
            return (
              <li key={r.loan.id} className="card" onClick={() => setOpen(r.loan)}>
                <div className="avatar">{(r.client?.name ?? "?").charAt(0)}</div>
                <div className="grow">
                  <b>{r.client?.name ?? "Cliente"}</b>
                  <div className="muted tiny">{r.count} cuota(s) · {tab === "late" ? <Pill tone="red">{r.late} día(s) de atraso</Pill> : dia(r.due)} · saldo total {soles(r.total)}</div>
                </div>
                <b className={tab === "late" ? "danger-t" : ""}>{soles(r.amount)}</b>
                {wa && <button className="btn ghost sm" onClick={(e) => { e.stopPropagation(); window.open(`${wa}?text=${encodeURIComponent(`Hola ${r.client?.name?.split(" ")[0]}, te recordamos tu pago de ${soles(r.amount)}. ¡Gracias!`)}`, "_blank"); }}>💬</button>}
                <button className="btn primary sm">Cobrar</button>
              </li>
            );
          })}
        </ul>
      )}
      {open && <LoanModal loan={loans.data.find((l) => l.id === open.id) ?? open} client={clients.data.find((c) => c.id === open.clientId)} insts={insts.data} payments={pays.data} onClose={() => setOpen(null)} />}
    </div>
  );
}
