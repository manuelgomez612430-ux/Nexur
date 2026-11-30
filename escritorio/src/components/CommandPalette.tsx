import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { useApp, useCol } from "../lib/app";
import { soles } from "../lib/format";
import type { Customer, Debtor, HotelClient, LoanClient, Product } from "../lib/types";
import type { PageDef } from "../pages/registry";

interface Hit { key: string; icon: string; title: string; sub: string; page: string }

export default function CommandPalette({ pages, onGo, onClose }: { pages: PageDef[]; onGo: (id: string) => void; onClose: () => void }) {
  const { modules } = useApp();
  const [q, setQ] = useState("");
  const [sel, setSel] = useState(0);
  const input = useRef<HTMLInputElement>(null);
  useEffect(() => input.current?.focus(), []);

  const products = useCol<Product>("inventory");
  const customers = useCol<Customer>("customers");
  const debtors = useCol<Debtor>("debtors");
  const guests = useCol<HotelClient>("hotel_clients");
  const loanClients = useCol<LoanClient>("loan_clients");

  const hits = useMemo<Hit[]>(() => {
    const t = q.toLowerCase().trim();
    const m = (s?: string | null) => (s || "").toLowerCase().includes(t);
    const out: Hit[] = pages.filter((p) => !t || m(p.label) || m(p.hint)).map((p) => ({ key: "p" + p.id, icon: p.icon, title: p.label, sub: p.hint || "Ir a la página", page: p.id }));
    if (!t) return out;
    if (modules.includes("PRODUCTS")) {
      products.data.filter((p) => m(p.nombre) || m(p.codigo)).slice(0, 6).forEach((p) => out.push({ key: "pr" + p.id, icon: "📦", title: p.nombre, sub: `${soles(p.precioVenta)} · stock ${p.stock}`, page: "productos" }));
      customers.data.filter((c) => m(c.nombre) || m(c.telefono)).slice(0, 4).forEach((c) => out.push({ key: "c" + c.id, icon: "👥", title: c.nombre, sub: c.telefono || "Cliente", page: "clientes" }));
      debtors.data.filter((c) => m(c.nombre)).slice(0, 4).forEach((c) => out.push({ key: "d" + c.id, icon: "📒", title: c.nombre, sub: `Debe ${soles(c.deudaTotal)}`, page: "deudores" }));
    }
    if (modules.includes("HOTEL")) guests.data.filter((c) => m(c.name) || m(c.doc)).slice(0, 4).forEach((c) => out.push({ key: "g" + c.id, icon: "🧳", title: c.name, sub: c.doc || "Huésped", page: "huespedes" }));
    if (modules.includes("LOANS")) loanClients.data.filter((c) => m(c.name) || m(c.doc)).slice(0, 4).forEach((c) => out.push({ key: "l" + c.id, icon: "🪪", title: c.name, sub: c.doc || "Cliente de préstamo", page: "clientes-prestamo" }));
    return out;
  }, [q, pages, modules, products.data, customers.data, debtors.data, guests.data, loanClients.data]);

  useEffect(() => setSel(0), [q]);

  const key = (e: KeyboardEvent) => {
    if (e.key === "Escape") onClose();
    if (e.key === "ArrowDown") { e.preventDefault(); setSel((s) => Math.min(hits.length - 1, s + 1)); }
    if (e.key === "ArrowUp") { e.preventDefault(); setSel((s) => Math.max(0, s - 1)); }
    if (e.key === "Enter" && hits[sel]) onGo(hits[sel].page);
  };

  return (
    <div className="modal-bg top" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <div className="palette">
        <input ref={input} placeholder="¿Qué buscas? Páginas, productos, clientes, huéspedes…" value={q} onChange={(e) => setQ(e.target.value)} onKeyDown={key} />
        <ul>
          {hits.length === 0 && <li className="muted none">Sin resultados para “{q}”</li>}
          {hits.slice(0, 14).map((h, i) => (
            <li key={h.key} className={i === sel ? "sel" : ""} onMouseEnter={() => setSel(i)} onClick={() => onGo(h.page)}>
              <span className="p-ic">{h.icon}</span>
              <span className="grow"><b>{h.title}</b><span className="muted tiny">{h.sub}</span></span>
              <kbd>↵</kbd>
            </li>
          ))}
        </ul>
        <div className="palette-foot muted tiny">↑↓ para moverte · Enter para abrir · Esc para cerrar · F2 abre la Caja · Ctrl+B contrae el menú</div>
      </div>
    </div>
  );
}
