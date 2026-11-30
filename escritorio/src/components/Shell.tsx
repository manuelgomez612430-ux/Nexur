import { useEffect, useMemo, useState } from "react";
import { signOut } from "firebase/auth";
import { auth } from "../lib/firebase";
import { useApp } from "../lib/app";
import { useLive } from "../lib/useLive";
import { storeOrdersQuery } from "../lib/db";
import { MODULE_LABEL, PAGES } from "../pages/registry";
import type { Order } from "../lib/types";
import { useNewOrderAlerts } from "./useNewOrderAlerts";
import CommandPalette from "./CommandPalette";

const THEME_KEY = "nexur_theme";
const SIDEBAR_KEY = "nexur_sidebar_collapsed";
const PAGE_KEY = "nexur_last_page";

const read = (k: string, d: string) => { try { return localStorage.getItem(k) ?? d; } catch { return d; } };
const write = (k: string, v: string) => { try { localStorage.setItem(k, v); } catch { /* sin almacenamiento */ } };

export default function Shell() {
  const app = useApp();
  const visible = useMemo(() => PAGES.filter((p) => p.module === "GENERAL" || app.modules.includes(p.module)), [app.modules]);
  const [page, setPage] = useState(() => read(PAGE_KEY, ""));
  const current = visible.find((p) => p.id === page) ?? visible[0];
  const go = (id: string) => { setPage(id); write(PAGE_KEY, id); };

  const [theme, setTheme] = useState(() => read(THEME_KEY, "light"));
  useEffect(() => { document.documentElement.dataset.theme = theme; write(THEME_KEY, theme); }, [theme]);

  const [collapsed, setCollapsed] = useState(() => read(SIDEBAR_KEY, "0") === "1");
  useEffect(() => write(SIDEBAR_KEY, collapsed ? "1" : "0"), [collapsed]);

  const [online, setOnline] = useState(navigator.onLine);
  useEffect(() => {
    const on = () => setOnline(true), off = () => setOnline(false);
    window.addEventListener("online", on);
    window.addEventListener("offline", off);
    return () => { window.removeEventListener("online", on); window.removeEventListener("offline", off); };
  }, []);

  const [palette, setPalette] = useState(false);
  useEffect(() => {
    const k = (e: KeyboardEvent) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "k") { e.preventDefault(); setPalette((p) => !p); }
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === "b") { e.preventDefault(); setCollapsed((c) => !c); }
      if (e.key === "F2" && visible.some((p) => p.id === "caja")) { e.preventDefault(); go("caja"); }
    };
    window.addEventListener("keydown", k);
    return () => window.removeEventListener("keydown", k);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [visible]);

  const orders = useLive<Order>(app.modules.includes("PRODUCTS") ? `orders/${app.uid}` : null, () => storeOrdersQuery(app.uid));
  const pending = orders.data.filter((o) => o.status === "PENDING").length;
  useNewOrderAlerts(orders.data, orders.loading, () => go("pedidos"));

  const groups = ["PRODUCTS", "HOTEL", "LOANS", "GENERAL"].map((m) => ({ m, items: visible.filter((p) => p.module === m) })).filter((g) => g.items.length);
  const Page = current.component;
  const initials = (app.user.displayName || app.user.email || "?").split(/[\s@]/).filter(Boolean).slice(0, 2).map((s) => s[0].toUpperCase()).join("");

  return (
    <div className={`shell ${collapsed ? "collapsed" : ""}`}>
      <aside className="sidebar">
        <div className="brand">
          <img className="brand-mark" src="/logo.png" alt="GoMezMart" />
          <div className="brand-text">
            <div className="brand-name">GoMezMart</div>
            <div className="brand-tag">Negocios</div>
          </div>
        </div>

        <div className="store-chip" title={app.storeName}>
          {app.logo ? <img src={app.logo} alt="" /> : <div className="store-initial">{app.storeName.charAt(0)}</div>}
          <div className="store-chip-text">
            <div className="store-chip-name">{app.storeName}</div>
            {app.verified && <div className="verified">✔ Tienda oficial verificada</div>}
          </div>
        </div>

        <nav>
          {groups.map((g) => (
            <div key={g.m} className="nav-group">
              {groups.length > 1 && <div className="nav-label">{MODULE_LABEL[g.m]}</div>}
              {g.items.map((it) => (
                <button key={it.id} className={`nav-item ${current.id === it.id ? "active" : ""}`} onClick={() => go(it.id)} title={it.label}>
                  <span className="nav-icon">{it.icon}</span>
                  <span className="nav-text">{it.label}</span>
                  {it.id === "pedidos" && pending > 0 && <span className="badge pulse">{pending}</span>}
                </button>
              ))}
            </div>
          ))}
        </nav>

        <div className="sidebar-foot">
          <div className="slogan">Gestiona · Conecta · Vende · Crece</div>
          <button className="nav-item" onClick={() => setCollapsed((c) => !c)} title="Contraer menú (Ctrl+B)">
            <span className="nav-icon">{collapsed ? "»" : "«"}</span>
            <span className="nav-text">Contraer menú</span>
          </button>
        </div>
      </aside>

      <div className="main">
        <header className="topbar">
          <div className="crumbs">
            <span className="muted">{MODULE_LABEL[current.module]}</span>
            <span className="sep">/</span>
            <b>{current.label}</b>
          </div>
          <button className="search-trigger" onClick={() => setPalette(true)}>
            <span>🔍 Buscar páginas, productos, clientes…</span>
            <kbd>Ctrl K</kbd>
          </button>
          <div className="top-right">
            <span className={`net ${online ? "on" : "off"}`} title={online ? "Conectado: los cambios se sincronizan al instante" : "Sin internet: los cambios se guardan y se subirán al reconectar"}>
              <span className="net-dot" />{online ? "En línea" : "Sin conexión"}
            </span>
            {pending > 0 && <button className="bell" onClick={() => go("pedidos")} title="Pedidos nuevos">🔔<span className="badge">{pending}</span></button>}
            <button className="icon-btn" onClick={() => setTheme(theme === "dark" ? "light" : "dark")} title="Cambiar tema">{theme === "dark" ? "☀" : "🌙"}</button>
            <div className="user-menu">
              <button className="avatar sm">{app.user.photoURL ? <img src={app.user.photoURL} alt="" /> : initials}</button>
              <div className="user-pop">
                <b>{app.user.displayName || "Mi cuenta"}</b>
                <span className="muted tiny">{app.user.email}</span>
                <button className="btn ghost sm" onClick={() => go("ajustes")}>⚙ Ajustes del negocio</button>
                <button className="btn danger ghost sm" onClick={() => signOut(auth)}>⎋ Cerrar sesión</button>
              </div>
            </div>
          </div>
        </header>
        <main className="content" key={current.id}>
          <Page go={go} />
        </main>
      </div>

      {palette && <CommandPalette pages={visible} onGo={(id) => { go(id); setPalette(false); }} onClose={() => setPalette(false)} />}
    </div>
  );
}
