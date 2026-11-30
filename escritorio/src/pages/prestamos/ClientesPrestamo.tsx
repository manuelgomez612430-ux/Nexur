import { useState } from "react";
import { useCol } from "../../lib/app";
import { newId } from "../../lib/db";
import { num, phoneLink, soles } from "../../lib/format";
import type { Loan, LoanClient, LoanInstallment } from "../../lib/types";
import { DataTable, Empty, Kpi, PageHead, Pill, type Column } from "../../components/ui";
import { CrudModal } from "../../components/CrudModal";
import { NewLoanModal, loanInfo } from "./loanShared";

export default function ClientesPrestamo() {
  const clients = useCol<LoanClient>("loan_clients");
  const loans = useCol<Loan>("loans");
  const insts = useCol<LoanInstallment>("loan_installments");
  const [edit, setEdit] = useState<LoanClient | null>(null);
  const [lend, setLend] = useState<string | null>(null);

  const summary = (c: LoanClient) => {
    const mine = loans.data.filter((l) => l.clientId === c.id).map((l) => loanInfo(l, insts.data));
    return { count: mine.length, active: mine.filter((i) => i.status !== "PAID").length, due: mine.reduce((a, i) => a + i.due, 0), late: mine.some((i) => i.status === "OVERDUE") };
  };
  const scoreTone = (s: number) => (s >= 80 ? "green" : s >= 50 ? "amber" : "red");

  const cols: Column<LoanClient>[] = [
    { key: "n", label: "Cliente", sort: (c) => c.name.toLowerCase(), csv: (c) => c.name, render: (c) => <div className="who"><div className="avatar sm">{c.name.charAt(0).toUpperCase()}</div><div><b>{c.name}</b><div className="muted tiny">{c.doc || "Sin DNI"}{c.address ? ` · ${c.address}` : ""}</div></div></div> },
    { key: "t", label: "Teléfono", csv: (c) => c.phone || "", render: (c) => c.phone || <span className="muted">—</span> },
    { key: "s", label: "Puntualidad", sort: (c) => num(c.score ?? 100), csv: (c) => num(c.score ?? 100), render: (c) => <Pill tone={scoreTone(num(c.score ?? 100))}>{num(c.score ?? 100)}/100</Pill> },
    { key: "p", label: "Préstamos", align: "r", sort: (c) => summary(c).count, render: (c) => <>{summary(c).active} activo(s)<div className="muted tiny">{summary(c).count} en total</div></> },
    { key: "d", label: "Saldo", align: "r", sort: (c) => summary(c).due, csv: (c) => summary(c).due, render: (c) => <b className={summary(c).late ? "danger-t" : ""}>{soles(summary(c).due)}</b> },
    { key: "a", label: "", align: "r", render: (c) => <span className="row-actions" onClick={(e) => e.stopPropagation()}>{phoneLink(c.phone) && <button className="btn ghost sm" onClick={() => window.open(phoneLink(c.phone), "_blank")}>💬</button>}<button className="btn ghost sm" onClick={() => setLend(c.id)}>+ Prestar</button></span> },
  ];

  return (
    <div className="page">
      <PageHead title="Clientes de préstamos">
        <button className="btn primary" onClick={() => setEdit({ id: newId(), name: "", doc: "", phone: "", address: "", score: 100 })}>+ Nuevo cliente</button>
      </PageHead>
      <section className="kpis three">
        <Kpi icon="🪪" label="Clientes" value={clients.data.length} />
        <Kpi icon="💰" tone="purple" label="Con préstamo activo" value={clients.data.filter((c) => summary(c).active > 0).length} />
        <Kpi icon="⏰" tone="red" label="Con mora" value={clients.data.filter((c) => summary(c).late).length} />
      </section>
      <DataTable rows={clients.data} columns={cols} loading={clients.loading} search={(c) => `${c.name} ${c.doc} ${c.phone}`} onRow={setEdit} exportName="clientes-prestamos" initialSort={{ key: "d", dir: -1 }}
        empty={<Empty icon="🪪" title="Sin clientes" />} />
      {edit && (
        <CrudModal<LoanClient> collection="loan_clients" entityName="Cliente" item={edit} isNew={!clients.data.some((c) => c.id === edit.id)} title={edit.name || "Nuevo cliente"} onClose={() => setEdit(null)}
          fields={[
            { key: "name", label: "Nombre completo", required: true },
            { key: "doc", label: "DNI", half: true },
            { key: "phone", label: "Teléfono", type: "tel", half: true },
            { key: "address", label: "Dirección" },
            { key: "score", label: "Puntualidad (0-100)", type: "number", half: true },
          ]} />
      )}
      {lend && <NewLoanModal clients={clients.data} clientId={lend} onClose={() => setLend(null)} />}
    </div>
  );
}
