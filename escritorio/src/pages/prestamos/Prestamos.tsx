import { useState } from "react";
import { useCol } from "../../lib/app";
import { dia, num, soles } from "../../lib/format";
import type { Loan, LoanClient, LoanInstallment, LoanPayment } from "../../lib/types";
import { DataTable, Empty, PageHead, Pill, Progress, Tabs, type Column } from "../../components/ui";
import { FREQ, LOAN_STATUS, LoanModal, NewLoanModal, loanInfo } from "./loanShared";

type Tab = "active" | "overdue" | "paid" | "all";

export default function Prestamos() {
  const loans = useCol<Loan>("loans");
  const insts = useCol<LoanInstallment>("loan_installments");
  const pays = useCol<LoanPayment>("loan_payments");
  const clients = useCol<LoanClient>("loan_clients");
  const [tab, setTab] = useState<Tab>("active");
  const [open, setOpen] = useState<Loan | null>(null);
  const [create, setCreate] = useState(false);
  const info = (l: Loan) => loanInfo(l, insts.data);
  const client = (id: string) => clients.data.find((c) => c.id === id);
  const match: Record<Tab, (l: Loan) => boolean> = {
    active: (l) => info(l).status !== "PAID",
    overdue: (l) => info(l).status === "OVERDUE",
    paid: (l) => info(l).status === "PAID",
    all: () => true,
  };

  const cols: Column<Loan>[] = [
    { key: "c", label: "Cliente", sort: (l) => client(l.clientId)?.name ?? "", csv: (l) => client(l.clientId)?.name ?? "", render: (l) => <div className="who"><div className="avatar sm">{(client(l.clientId)?.name ?? "?").charAt(0)}</div><div><b>{client(l.clientId)?.name ?? "Cliente eliminado"}</b><div className="muted tiny">{dia(l.startDate)} · {l.installmentsCount} cuota(s) {FREQ[l.frequency]?.toLowerCase()}</div></div></div> },
    { key: "m", label: "Prestado", align: "r", sort: (l) => num(l.amount), csv: (l) => num(l.amount), render: (l) => soles(l.amount) },
    { key: "t", label: "Total", align: "r", sort: (l) => num(l.totalToPay), csv: (l) => num(l.totalToPay), render: (l) => soles(l.totalToPay) },
    { key: "p", label: "Avance", width: 160, sort: (l) => info(l).progress, render: (l) => <div><Progress value={info(l).paid} max={num(l.totalToPay)} tone={info(l).status === "OVERDUE" ? "red" : info(l).status === "PAID" ? "green" : "purple"} /><span className="muted tiny">{Math.round(info(l).progress * 100)}%</span></div> },
    { key: "n", label: "Próxima cuota", sort: (l) => info(l).next?.dueDate ?? 0, render: (l) => (info(l).next ? <>{dia(info(l).next!.dueDate)}<div className="muted tiny">{soles(num(info(l).next!.amount) - num(info(l).next!.amountPaid))}</div></> : <span className="muted">—</span>) },
    { key: "s", label: "Saldo", align: "r", sort: (l) => info(l).due, csv: (l) => info(l).due, render: (l) => <b className={info(l).status === "OVERDUE" ? "danger-t" : ""}>{soles(info(l).due)}</b> },
    { key: "e", label: "Estado", render: (l) => <Pill tone={LOAN_STATUS[info(l).status]?.tone}>{LOAN_STATUS[info(l).status]?.label}</Pill> },
  ];

  return (
    <div className="page">
      <PageHead title="Préstamos" sub="Todos los préstamos con su avance de pago.">
        <button className="btn primary" onClick={() => setCreate(true)}>+ Nuevo préstamo</button>
      </PageHead>
      <Tabs<Tab> value={tab} onChange={setTab} items={[
        { id: "active", label: "Activos", count: loans.data.filter(match.active).length },
        { id: "overdue", label: "En mora", count: loans.data.filter(match.overdue).length },
        { id: "paid", label: "Pagados", count: loans.data.filter(match.paid).length },
        { id: "all", label: "Todos", count: loans.data.length },
      ]} />
      <DataTable rows={loans.data.filter(match[tab])} columns={cols} loading={loans.loading} search={(l) => `${client(l.clientId)?.name} ${client(l.clientId)?.doc}`} onRow={setOpen} exportName="prestamos" initialSort={{ key: "n", dir: 1 }}
        empty={<Empty icon="💰" title="No hay préstamos aquí" action={<button className="btn primary" onClick={() => setCreate(true)}>+ Nuevo préstamo</button>} />} />
      {create && <NewLoanModal clients={clients.data} onClose={() => setCreate(false)} />}
      {open && <LoanModal loan={loans.data.find((l) => l.id === open.id) ?? open} client={client(open.clientId)} insts={insts.data} payments={pays.data} onClose={() => setOpen(null)} />}
    </div>
  );
}
