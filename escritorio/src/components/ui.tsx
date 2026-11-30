import { useEffect, useMemo, useState, type ReactNode } from "react";
import { downloadCsv } from "../lib/format";

// ---------- Encabezado de página ----------
export function PageHead({ title, sub, children }: { title: string; sub?: ReactNode; children?: ReactNode }) {
  return (
    <header className="page-head">
      <div>
        <h1>{title}</h1>
        {sub && <p className="muted">{sub}</p>}
      </div>
      {children && <div className="head-actions">{children}</div>}
    </header>
  );
}

// ---------- Indicadores ----------
export function Kpi(p: { label: string; value: ReactNode; sub?: ReactNode; tone?: "purple" | "green" | "red" | "amber"; icon?: string; onClick?: () => void; alert?: boolean }) {
  return (
    <div className={`kpi ${p.tone ?? ""} ${p.onClick ? "clickable" : ""} ${p.alert ? "alert" : ""}`} onClick={p.onClick}>
      <div className="kpi-top">
        <span className="kpi-label">{p.label}</span>
        {p.icon && <span className="kpi-icon">{p.icon}</span>}
      </div>
      <div className="kpi-value">{p.value}</div>
      {p.sub && <div className="kpi-sub">{p.sub}</div>}
    </div>
  );
}

export function Card({ title, actions, children, className = "" }: { title?: ReactNode; actions?: ReactNode; children: ReactNode; className?: string }) {
  return (
    <section className={`card ${className}`}>
      {(title || actions) && (
        <div className="card-head">
          {title && <h3>{title}</h3>}
          {actions}
        </div>
      )}
      {children}
    </section>
  );
}

export function Empty({ icon = "📭", title, text, action }: { icon?: string; title: string; text?: string; action?: ReactNode }) {
  return (
    <div className="empty">
      <div className="empty-ic">{icon}</div>
      <b>{title}</b>
      {text && <p className="muted">{text}</p>}
      {action}
    </div>
  );
}

export const Skeleton = ({ rows = 5 }: { rows?: number }) => (
  <div className="skeleton">{Array.from({ length: rows }, (_, i) => <div key={i} className="sk-row" />)}</div>
);

export const Pill = ({ tone = "gray", children }: { tone?: string; children: ReactNode }) => <span className={`pill t-${tone}`}>{children}</span>;

export function Tabs<T extends string>({ value, onChange, items }: { value: T; onChange: (v: T) => void; items: { id: T; label: ReactNode; count?: number }[] }) {
  return (
    <div className="tabs">
      {items.map((t) => (
        <button key={t.id} className={`tab ${value === t.id ? "active" : ""}`} onClick={() => onChange(t.id)}>
          {t.label}
          {t.count !== undefined && <span className="count">{t.count}</span>}
        </button>
      ))}
    </div>
  );
}

// ---------- Modal ----------
export function Modal({ title, onClose, children, footer, wide }: { title: ReactNode; onClose: () => void; children: ReactNode; footer?: ReactNode; wide?: boolean }) {
  useEffect(() => {
    const k = (e: KeyboardEvent) => e.key === "Escape" && onClose();
    window.addEventListener("keydown", k);
    return () => window.removeEventListener("keydown", k);
  }, [onClose]);
  return (
    <div className="modal-bg" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className={`modal ${wide ? "wide" : ""}`}>
        <div className="modal-title">
          <h2>{title}</h2>
          <button className="icon-btn" onClick={onClose} aria-label="Cerrar">✕</button>
        </div>
        <div className="modal-body">{children}</div>
        {footer && <div className="modal-actions">{footer}</div>}
      </div>
    </div>
  );
}

// ---------- Formularios ----------
export function Field({ label, children, hint }: { label: string; children: ReactNode; hint?: string }) {
  return (
    <label className="field">
      <span>{label}</span>
      {children}
      {hint && <small className="muted">{hint}</small>}
    </label>
  );
}
export const Row = ({ children }: { children: ReactNode }) => <div className="row">{children}</div>;

/** Estado de formulario simple */
export function useForm<T extends object>(initial: T) {
  const [v, setV] = useState<T>(initial);
  const set = <K extends keyof T>(k: K, val: T[K]) => setV((x) => ({ ...x, [k]: val }));
  return { v, set, setV };
}

// ---------- Tabla con búsqueda, orden, paginación y exportación ----------
export interface Column<T> {
  key: string;
  label: string;
  render: (row: T) => ReactNode;
  sort?: (row: T) => string | number;
  csv?: (row: T) => string | number;
  align?: "r" | "c";
  width?: number;
}

export function DataTable<T extends { id: string }>({
  rows, columns, search, onRow, empty, pageSize = 25, exportName, loading, toolbar, initialSort,
}: {
  rows: T[];
  columns: Column<T>[];
  search?: (row: T) => string;
  onRow?: (row: T) => void;
  empty?: ReactNode;
  pageSize?: number;
  exportName?: string;
  loading?: boolean;
  toolbar?: ReactNode;
  initialSort?: { key: string; dir: 1 | -1 };
}) {
  const [q, setQ] = useState("");
  const [sort, setSort] = useState<{ key: string; dir: 1 | -1 } | null>(initialSort ?? null);
  const [page, setPage] = useState(0);

  const filtered = useMemo(() => {
    const term = q.toLowerCase().trim();
    let r = term && search ? rows.filter((x) => search(x).toLowerCase().includes(term)) : rows;
    if (sort) {
      const c = columns.find((c) => c.key === sort.key);
      if (c?.sort) r = [...r].sort((a, b) => { const x = c.sort!(a), y = c.sort!(b); return (x > y ? 1 : x < y ? -1 : 0) * sort.dir; });
    }
    return r;
  }, [rows, q, sort, columns, search]);

  useEffect(() => setPage(0), [q, rows.length]);
  const pages = Math.max(1, Math.ceil(filtered.length / pageSize));
  const view = filtered.slice(page * pageSize, (page + 1) * pageSize);

  const exportCsv = () =>
    downloadCsv(`${exportName}-${new Date().toISOString().slice(0, 10)}.csv`, [
      columns.filter((c) => c.csv).map((c) => c.label),
      ...filtered.map((r) => columns.filter((c) => c.csv).map((c) => c.csv!(r))),
    ]);

  return (
    <div className="table-block">
      {(search || exportName || toolbar) && (
        <div className="toolbar">
          {search && <input className="search" placeholder="Buscar…" value={q} onChange={(e) => setQ(e.target.value)} />}
          {toolbar}
          {exportName && <button className="btn ghost sm" onClick={exportCsv} disabled={!filtered.length}>⬇ Excel</button>}
        </div>
      )}
      {loading ? (
        <Skeleton />
      ) : filtered.length === 0 ? (
        empty ?? <Empty title="Sin resultados" />
      ) : (
        <div className="table-wrap">
          <table className="table">
            <thead>
              <tr>
                {columns.map((c) => (
                  <th
                    key={c.key}
                    className={`${c.align ?? ""} ${c.sort ? "sortable" : ""}`}
                    style={c.width ? { width: c.width } : undefined}
                    onClick={() => c.sort && setSort((s) => (s?.key === c.key ? { key: c.key, dir: (s.dir * -1) as 1 | -1 } : { key: c.key, dir: 1 }))}
                  >
                    {c.label}
                    {sort?.key === c.key && <span className="sort-ic">{sort.dir === 1 ? "▲" : "▼"}</span>}
                  </th>
                ))}
              </tr>
            </thead>
            <tbody>
              {view.map((r) => (
                <tr key={r.id} onClick={() => onRow?.(r)} className={onRow ? "clickable" : ""}>
                  {columns.map((c) => <td key={c.key} className={c.align ?? ""}>{c.render(r)}</td>)}
                </tr>
              ))}
            </tbody>
          </table>
        </div>
      )}
      {pages > 1 && (
        <div className="pager">
          <span className="muted tiny">{filtered.length} registros</span>
          <button className="btn ghost sm" disabled={page === 0} onClick={() => setPage(page - 1)}>‹</button>
          <span className="tiny">{page + 1} / {pages}</span>
          <button className="btn ghost sm" disabled={page >= pages - 1} onClick={() => setPage(page + 1)}>›</button>
        </div>
      )}
    </div>
  );
}

// ---------- Mini gráficos sin librerías ----------
export function Bars({ data, format }: { data: { label: string; value: number }[]; format?: (n: number) => string }) {
  const max = Math.max(1, ...data.map((d) => d.value));
  return (
    <div className="bars">
      {data.map((d, i) => (
        <div className="bar-col" key={i} title={`${d.label}: ${format ? format(d.value) : d.value}`}>
          <div className="bar-val">{d.value > 0 && format ? format(d.value).replace("S/", "").trim().split(",")[0] : ""}</div>
          <div className="bar" style={{ height: `${Math.max(2, (d.value / max) * 100)}%` }} />
          <span>{d.label}</span>
        </div>
      ))}
    </div>
  );
}

export function Donut({ parts, center }: { parts: { label: string; value: number; color: string }[]; center?: ReactNode }) {
  const total = parts.reduce((a, p) => a + p.value, 0) || 1;
  let acc = 0;
  const stops = parts.map((p) => { const from = (acc / total) * 360; acc += p.value; return `${p.color} ${from}deg ${(acc / total) * 360}deg`; }).join(",");
  return (
    <div className="donut-wrap">
      <div className="donut" style={{ background: parts.length ? `conic-gradient(${stops})` : "var(--line)" }}>
        <div className="donut-hole">{center}</div>
      </div>
      <ul className="legend">
        {parts.map((p) => (
          <li key={p.label}><span className="dot" style={{ background: p.color }} />{p.label}<b>{Math.round((p.value / total) * 100)}%</b></li>
        ))}
      </ul>
    </div>
  );
}

export function Progress({ value, max, tone = "purple" }: { value: number; max: number; tone?: string }) {
  const p = max > 0 ? Math.min(100, (value / max) * 100) : 0;
  return <div className={`progress t-${tone}`}><div style={{ width: `${p}%` }} /></div>;
}

export const PALETTE = ["#7C3AED", "#0EA5E9", "#F59E0B", "#10B981", "#EF4444", "#EC4899", "#6366F1", "#14B8A6", "#F97316", "#64748B"];
