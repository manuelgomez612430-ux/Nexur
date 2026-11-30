export type Page = "dashboard" | "pedidos" | "productos" | "ventas" | "clientes";

const ITEMS: { id: Page; label: string; icon: string }[] = [
  { id: "dashboard", label: "Resumen", icon: "◈" },
  { id: "pedidos", label: "Pedidos", icon: "🛵" },
  { id: "productos", label: "Productos", icon: "📦" },
  { id: "ventas", label: "Ventas", icon: "🧾" },
  { id: "clientes", label: "Clientes", icon: "👥" },
];

interface Props {
  page: Page;
  onChange: (p: Page) => void;
  storeName: string;
  logo?: string;
  verified: boolean;
  pendingOrders: number;
  onLogout: () => void;
}

export default function Sidebar({ page, onChange, storeName, logo, verified, pendingOrders, onLogout }: Props) {
  return (
    <aside className="sidebar">
      <div className="brand">
        <img className="brand-mark" src="/logo.png" alt="GoMezMart" />
        <div>
          <div className="brand-name">GoMezMart</div>
          <div className="brand-tag">Negocios</div>
        </div>
      </div>

      <div className="store-chip">
        {logo ? <img src={logo} alt="" /> : <div className="store-initial">{storeName.charAt(0)}</div>}
        <div className="store-chip-text">
          <div className="store-chip-name" title={storeName}>{storeName}</div>
          {verified && <div className="verified">✔ Tienda oficial verificada</div>}
        </div>
      </div>

      <nav>
        {ITEMS.map((it) => (
          <button key={it.id} className={`nav-item ${page === it.id ? "active" : ""}`} onClick={() => onChange(it.id)}>
            <span className="nav-icon">{it.icon}</span>
            <span>{it.label}</span>
            {it.id === "pedidos" && pendingOrders > 0 && <span className="badge pulse">{pendingOrders}</span>}
          </button>
        ))}
      </nav>

      <div className="sidebar-foot">
        <div className="slogan">Gestiona · Conecta · Vende · Crece</div>
        <button className="nav-item logout" onClick={onLogout}>
          <span className="nav-icon">⎋</span>
          <span>Cerrar sesión</span>
        </button>
      </div>
    </aside>
  );
}
