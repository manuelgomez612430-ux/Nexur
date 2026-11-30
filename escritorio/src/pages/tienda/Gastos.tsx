import { useMemo, useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { logMovement, newId, put, remove } from "../../lib/db";
import { dia, fromInputDate, num, soles, startOfMonth, toInputDate, toMillis } from "../../lib/format";
import type { Expense, Sale } from "../../lib/types";
import { Card, DataTable, Donut, Empty, Field, Kpi, Modal, PageHead, PALETTE, Pill, Progress, Row, type Column } from "../../components/ui";

interface Category { id: string; name: string; colorHex?: string; monthlyBudget?: number; personal?: boolean; businessSystem?: string }
const DEFAULT_CATS = ["Mercadería", "Alquiler", "Luz", "Agua", "Internet", "Sueldos", "Transporte", "Impuestos", "Mantenimiento", "Publicidad", "Otros"];

export default function Gastos() {
  const expenses = useCol<Expense>("expenses");
  const cats = useCol<Category>("expense_categories");
  const sales = useCol<Sale>("sales");
  const [month, setMonth] = useState(() => toInputDate(startOfMonth()).slice(0, 7));
  const [edit, setEdit] = useState<Expense | null>(null);
  const [scope, setScope] = useState<"biz" | "personal">("biz");

  const [y, m] = month.split("-").map(Number);
  const from = new Date(y, m - 1, 1).getTime(), to = new Date(y, m, 1).getTime();
  const rows = useMemo(() => expenses.data
    .filter((e) => toMillis(e.fecha) >= from && toMillis(e.fecha) < to)
    .filter((e) => (scope === "personal" ? e.personal : !e.personal))
    .sort((a, b) => toMillis(b.fecha) - toMillis(a.fecha)), [expenses.data, from, to, scope]);

  const paid = rows.filter((e) => e.paid !== false);
  const pending = rows.filter((e) => e.paid === false);
  const total = paid.reduce((a, e) => a + num(e.monto), 0);
  const income = sales.data.filter((s) => toMillis(s.timestamp) >= from && toMillis(s.timestamp) < to).reduce((a, s) => a + num(s.total), 0);
  const catNames = useMemo(() => [...new Set([...cats.data.filter((c) => !c.personal).map((c) => c.name), ...DEFAULT_CATS, ...expenses.data.map((e) => e.categoria || "")].filter(Boolean))], [cats.data, expenses.data]);

  const byCat = useMemo(() => {
    const mp = new Map<string, number>();
    paid.forEach((e) => mp.set(e.categoria || "Otros", (mp.get(e.categoria || "Otros") ?? 0) + num(e.monto)));
    return [...mp.entries()].sort((a, b) => b[1] - a[1]).map(([label, value], i) => ({ label, value, color: cats.data.find((c) => c.name === label)?.colorHex || PALETTE[i % PALETTE.length] }));
  }, [paid, cats.data]);

  const budgets = cats.data.filter((c) => num(c.monthlyBudget) > 0 && !c.personal);

  const cols: Column<Expense>[] = [
    { key: "f", label: "Fecha", sort: (e) => toMillis(e.fecha), csv: (e) => dia(e.fecha), render: (e) => dia(e.fecha) },
    { key: "c", label: "Concepto", sort: (e) => e.concepto, csv: (e) => e.concepto, render: (e) => <><b>{e.concepto}</b>{e.esFijo && <span className="muted tiny"> · fijo mensual</span>}</> },
    { key: "cat", label: "Categoría", csv: (e) => e.categoria || "", render: (e) => <span className="cat-tag"><span className="dot" style={{ background: e.colorHex || cats.data.find((c) => c.name === e.categoria)?.colorHex || "#94A3B8" }} />{e.categoria || "Otros"}</span> },
    { key: "a", label: "Cuenta", render: (e) => e.accountName || <span className="muted">—</span> },
    { key: "s", label: "Estado", render: (e) => (e.paid === false ? <Pill tone="amber">Por pagar</Pill> : <Pill tone="green">Pagado</Pill>) },
    { key: "m", label: "Monto", align: "r", sort: (e) => num(e.monto), csv: (e) => num(e.monto), render: (e) => <b>{soles(e.monto)}</b> },
  ];

  return (
    <div className="page">
      <PageHead title="Gastos" sub="Controla en qué se va el dinero del negocio.">
        <input type="month" value={month} onChange={(e) => setMonth(e.target.value)} />
        <button className="btn primary" onClick={() => setEdit({ id: newId(), concepto: "", monto: 0, categoria: catNames[0], fecha: Date.now(), paid: true, personal: scope === "personal" })}>+ Registrar gasto</button>
      </PageHead>
      <div className="seg w-fit"><button className={scope === "biz" ? "on" : ""} onClick={() => setScope("biz")}>🏪 Del negocio</button><button className={scope === "personal" ? "on" : ""} onClick={() => setScope("personal")}>👤 Personales</button></div>
      <section className="kpis">
        <Kpi tone="red" icon="💸" label="Gastado en el mes" value={soles(total)} sub={`${paid.length} gasto(s)`} />
        <Kpi icon="⏳" tone={pending.length ? "amber" : undefined} label="Por pagar" value={soles(pending.reduce((a, e) => a + num(e.monto), 0))} sub={`${pending.length} pendiente(s)`} />
        {scope === "biz" && <Kpi icon="📈" label="Ventas del mes" value={soles(income)} sub={`Gastos = ${income ? Math.round((total / income) * 100) : 0}% de ventas`} />}
        {scope === "biz" && <Kpi icon="💰" tone={income - total >= 0 ? "green" : "red"} label="Ventas − gastos" value={soles(income - total)} />}
      </section>

      <section className="grid-3">
        <Card title="Por categoría" className={budgets.length ? "" : "span-2"}>
          {byCat.length ? <Donut parts={byCat} center={<><b>{soles(total)}</b><span className="muted tiny">total</span></>} /> : <Empty icon="💸" title="Sin gastos este mes" />}
        </Card>
        {budgets.length > 0 && (
          <Card title="Presupuestos">
            <ul className="budget-list">
              {budgets.map((c) => {
                const spent = byCat.find((x) => x.label === c.name)?.value ?? 0;
                return <li key={c.id}><div className="row-between"><span>{c.name}</span><span className="tiny">{soles(spent)} / {soles(c.monthlyBudget)}</span></div><Progress value={spent} max={num(c.monthlyBudget)} tone={spent > num(c.monthlyBudget) ? "red" : "purple"} /></li>;
              })}
            </ul>
          </Card>
        )}
        <Card title="Mayores gastos">
          <ol className="rank">{[...paid].sort((a, b) => num(b.monto) - num(a.monto)).slice(0, 6).map((e, i) => <li key={e.id}><span className="rank-n">{i + 1}</span><span className="grow ellipsis">{e.concepto}</span><b>{soles(e.monto)}</b></li>)}</ol>
        </Card>
      </section>

      <DataTable rows={rows} columns={cols} loading={expenses.loading} search={(e) => `${e.concepto} ${e.categoria}`} onRow={setEdit} exportName="gastos" empty={<Empty icon="💸" title="No hay gastos en este mes" />} />
      {edit && <ExpenseForm expense={edit} cats={catNames} isNew={!expenses.data.some((e) => e.id === edit.id)} onClose={() => setEdit(null)} />}
    </div>
  );

}

function ExpenseForm({ expense, cats, isNew, onClose }: { expense: Expense; cats: string[]; isNew: boolean; onClose: () => void }) {
  const app = useApp();
  const [e, setE] = useState<Expense>(expense);
  const set = <K extends keyof Expense>(k: K, v: Expense[K]) => setE((x) => ({ ...x, [k]: v }));
  const save = async () => {
    if (!e.concepto.trim() || num(e.monto) <= 0) return app.toast("Escribe el concepto y un monto mayor a 0", "error");
    const ok = await app.run(async () => {
      await put(app.uid, "expenses", e.id, { concepto: e.concepto.trim(), monto: num(e.monto), categoria: e.categoria || "Otros", fecha: toMillis(e.fecha) || Date.now(), esFijo: Boolean(e.esFijo), paid: e.paid !== false, personal: Boolean(e.personal), businessSystem: "PRODUCTS", recurrenceRule: e.esFijo ? "MONTHLY" : "NONE", fechaProgramada: e.paid === false ? toMillis(e.fecha) : 0, deleted: false });
      if (isNew) await logMovement(app.uid, "EXPENSE", "Gasto registrado", e.concepto, `- S/${num(e.monto).toFixed(2)}`, "#EF4444");
      return true;
    }, isNew ? "Gasto registrado" : "Gasto actualizado");
    if (ok) onClose();
  };
  const del = async () => {
    if (!(await app.confirm("¿Eliminar este gasto?", undefined, { danger: true, okText: "Eliminar" }))) return;
    await app.run(() => remove(app.uid, "expenses", e.id), "Gasto eliminado");
    onClose();
  };
  return (
    <Modal title={isNew ? "Registrar gasto" : "Editar gasto"} onClose={onClose}
      footer={<>{!isNew && <button className="btn danger ghost" onClick={del}>Eliminar</button>}<span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" onClick={save}>Guardar</button></>}>
      <Field label="Concepto"><input autoFocus value={e.concepto} onChange={(x) => set("concepto", x.target.value)} placeholder="Ej.: Recibo de luz" /></Field>
      <Row>
        <Field label="Monto (S/)"><input type="number" step="0.01" value={e.monto || ""} onChange={(x) => set("monto", num(x.target.value))} /></Field>
        <Field label="Fecha"><input type="date" value={toInputDate(toMillis(e.fecha))} onChange={(x) => set("fecha", fromInputDate(x.target.value))} /></Field>
      </Row>
      <Field label="Categoría">
        <div className="chips">{cats.map((c) => <button key={c} type="button" className={`chip ${e.categoria === c ? "on" : ""}`} onClick={() => set("categoria", c)}>{c}</button>)}</div>
      </Field>
      <Row>
        <label className="check"><input type="checkbox" checked={e.paid === false} onChange={(x) => set("paid", !x.target.checked)} /> Aún por pagar</label>
        <label className="check"><input type="checkbox" checked={Boolean(e.esFijo)} onChange={(x) => set("esFijo", x.target.checked)} /> Gasto fijo mensual</label>
        <label className="check"><input type="checkbox" checked={Boolean(e.personal)} onChange={(x) => set("personal", x.target.checked)} /> Personal</label>
      </Row>
    </Modal>
  );
}
