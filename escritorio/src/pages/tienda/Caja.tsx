import { useEffect, useMemo, useRef, useState, type KeyboardEvent } from "react";
import { useApp, useCol } from "../../lib/app";
import { newId, put, putMany, logMovement } from "../../lib/db";
import { fecha, num, soles, startOfDay, toMillis } from "../../lib/format";
import type { CashSession, Customer, Product, Sale } from "../../lib/types";
import { Empty, Field, Kpi, Modal, PageHead, Pill, Row } from "../../components/ui";
import { beep } from "../../components/useNewOrderAlerts";

interface Line { key: string; productId: string; name: string; categoria: string; price: number; cost: number; qty: number; stock: number | null }
const PAY = [
  { id: "EFECTIVO", label: "💵 Efectivo" },
  { id: "DIGITAL", label: "📱 Yape / Plin" },
  { id: "TARJETA", label: "💳 Tarjeta" },
];
const DOCS = [
  { id: "NOTA_VENTA", label: "Nota de venta", series: "NV01" },
  { id: "BOLETA", label: "Boleta", series: "B001" },
  { id: "FACTURA", label: "Factura", series: "F001" },
];

export default function Caja({ go }: { go: (id: string) => void }) {
  const app = useApp();
  const products = useCol<Product>("inventory");
  const sales = useCol<Sale>("sales");
  const customers = useCol<Customer>("customers");
  const sessions = useCol<CashSession>("cash_sessions");

  const [q, setQ] = useState("");
  const [cat, setCat] = useState("");
  const [cart, setCart] = useState<Line[]>([]);
  const [pay, setPay] = useState("EFECTIVO");
  const [docType, setDocType] = useState("NOTA_VENTA");
  const [cust, setCust] = useState({ name: "", doc: "", address: "" });
  const [received, setReceived] = useState("");
  const [busy, setBusy] = useState(false);
  const [receipt, setReceipt] = useState<{ lines: Line[]; total: number; doc: string; number: string; pay: string; customer: string; change: number } | null>(null);
  const [custom, setCustom] = useState(false);
  const [showClosures, setShowClosures] = useState(false);
  const searchRef = useRef<HTMLInputElement>(null);

  useEffect(() => searchRef.current?.focus(), []);

  const cats = useMemo(() => [...new Set(products.data.map((p) => p.categoria).filter(Boolean))] as string[], [products.data]);
  const list = useMemo(() => {
    const t = q.toLowerCase().trim();
    return products.data
      .filter((p) => (!cat || p.categoria === cat) && (!t || p.nombre.toLowerCase().includes(t) || (p.codigo || "").toLowerCase().includes(t)))
      .sort((a, b) => a.nombre.localeCompare(b.nombre))
      .slice(0, 60);
  }, [products.data, q, cat]);

  const total = cart.reduce((a, l) => a + l.price * l.qty, 0);
  const items = cart.reduce((a, l) => a + l.qty, 0);
  const change = Math.max(0, num(received) - total);

  const todaySales = sales.data.filter((s) => toMillis(s.timestamp) >= startOfDay());
  const todayTotal = todaySales.reduce((a, s) => a + num(s.total), 0);
  const openSession = sessions.data.find((s) => s.open);

  const add = (p: Product) => {
    setCart((c) => {
      const i = c.findIndex((l) => l.productId === p.id);
      if (i >= 0) {
        const n = [...c];
        n[i] = { ...n[i], qty: n[i].qty + 1 };
        if (n[i].stock !== null && n[i].qty > n[i].stock!) app.toast(`Solo hay ${n[i].stock} de ${p.nombre} en stock`, "info");
        return n;
      }
      if (num(p.stock) <= 0) app.toast(`${p.nombre} figura sin stock`, "info");
      return [...c, { key: newId(), productId: p.id, name: p.nombre, categoria: p.categoria || "General", price: num(p.precioVenta), cost: num(p.precioCosto), qty: 1, stock: num(p.stock) }];
    });
  };
  const setQty = (key: string, qty: number) => setCart((c) => (qty <= 0 ? c.filter((l) => l.key !== key) : c.map((l) => (l.key === key ? { ...l, qty } : l))));
  const setPrice = (key: string, price: number) => setCart((c) => c.map((l) => (l.key === key ? { ...l, price } : l)));

  // Lector de código de barras: Enter en el buscador agrega el producto exacto
  const onSearchKey = (e: KeyboardEvent<HTMLInputElement>) => {
    if (e.key !== "Enter") return;
    const t = q.trim().toLowerCase();
    const exact = products.data.find((p) => (p.codigo || "").toLowerCase() === t) ?? (list.length === 1 ? list[0] : undefined);
    if (exact) { add(exact); setQ(""); }
  };

  const nextCorrelative = (type: string) =>
    sales.data.filter((s) => s.documentType === type).reduce((m, s) => Math.max(m, num(s.correlative)), 0) + 1;

  const checkout = async () => {
    if (!cart.length) return;
    if (docType === "FACTURA" && (cust.doc.replace(/\D/g, "").length !== 11 || !cust.name.trim()))
      return app.toast("Para factura ingresa el RUC (11 dígitos) y la razón social", "error");
    if (docType === "BOLETA" && total >= 700 && !cust.doc.trim())
      return app.toast("Boletas de S/ 700 o más requieren DNI del cliente", "error");
    setBusy(true);
    const doc = DOCS.find((d) => d.id === docType)!;
    const correlative = nextCorrelative(docType);
    const tx = newId();
    const now = Date.now();
    const ops: { name: string; id: string; data: Record<string, unknown> }[] = [];
    cart.forEach((l) => {
      const id = newId();
      ops.push({
        name: "sales", id, data: {
          transactionId: tx, productId: l.productId, nombreProducto: l.name, categoria: l.categoria, cantidad: l.qty,
          precioVenta: l.price, costoUnitario: l.cost, total: Math.round(l.price * l.qty * 100) / 100, paymentMethod: pay, timestamp: now,
          documentType: docType, series: doc.series, correlative, customerDoc: cust.doc.trim(), customerName: cust.name.trim(),
          customerAddress: cust.address.trim(), deleted: false,
        },
      });
      if (l.productId && l.stock !== null) {
        const p = products.data.find((x) => x.id === l.productId);
        if (p) ops.push({ name: "inventory", id: p.id, data: { stock: Math.max(0, num(p.stock) - l.qty), timestamp: now } });
      }
    });
    const ok = await app.run(async () => {
      await putMany(app.uid, ops);
      await logMovement(app.uid, "SALE", "Venta Realizada", cart.length === 1 ? cart[0].name : `${cart.length} productos`, `+ S/${total.toFixed(2)}`, "#059669");
      if (cust.name.trim() && !customers.data.some((c) => c.nombre.toLowerCase() === cust.name.trim().toLowerCase())) {
        await put(app.uid, "customers", newId(), { nombre: cust.name.trim(), telefono: "", direccion: cust.address.trim() || null, notas: cust.doc ? `Doc: ${cust.doc}` : null, esVip: false, fechaRegistro: now, deleted: false });
      }
      return true;
    });
    setBusy(false);
    if (ok) {
      beep("ok");
      setReceipt({ lines: cart, total, doc: doc.label, number: `${doc.series}-${String(correlative).padStart(6, "0")}`, pay: PAY.find((x) => x.id === pay)!.label, customer: cust.name, change });
      setCart([]); setReceived(""); setCust({ name: "", doc: "", address: "" }); setDocType("NOTA_VENTA");
    }
  };

  useEffect(() => {
    const k = (e: globalThis.KeyboardEvent) => {
      if (e.key === "F9") { e.preventDefault(); checkout(); }
      if (e.key === "Escape" && !receipt && cart.length && document.activeElement === searchRef.current) setQ("");
    };
    window.addEventListener("keydown", k);
    return () => window.removeEventListener("keydown", k);
  });

  return (
    <div className="page wide">
      <PageHead title="Caja" sub={<>Hoy: <b>{soles(todayTotal)}</b> en {new Set(todaySales.map((s) => s.transactionId || s.id)).size} ticket(s) {openSession ? <Pill tone="green">Caja abierta desde {fecha(openSession.startTime)}</Pill> : null}</>}>
        <button className="btn ghost" onClick={() => setShowClosures(true)}>🗂 Cierres de caja</button>
        <button className="btn ghost" onClick={() => setCustom(true)}>+ Ítem libre</button>
        <button className="btn ghost" onClick={() => go("ventas")}>Historial</button>
      </PageHead>

      <div className="pos">
        <div className="pos-left">
          <div className="toolbar">
            <input ref={searchRef} className="search big" placeholder="🔍 Buscar o escanear código de barras y presionar Enter" value={q} onChange={(e) => setQ(e.target.value)} onKeyDown={onSearchKey} />
          </div>
          <div className="chips">
            <button className={`chip ${!cat ? "on" : ""}`} onClick={() => setCat("")}>Todas</button>
            {cats.map((c) => <button key={c} className={`chip ${cat === c ? "on" : ""}`} onClick={() => setCat(c)}>{c}</button>)}
          </div>
          {products.loading ? <div className="skeleton grid" /> : list.length === 0 ? (
            <Empty icon="📦" title="No hay productos" text="Agrega productos desde la sección Productos." action={<button className="btn primary" onClick={() => go("productos")}>Ir a Productos</button>} />
          ) : (
            <div className="pos-grid">
              {list.map((p) => (
                <button key={p.id} className={`pos-item ${num(p.stock) <= 0 ? "out" : ""}`} onClick={() => add(p)}>
                  {p.photoUrl ? <img src={p.photoUrl} alt="" /> : <div className="pos-ph">{p.nombre.charAt(0).toUpperCase()}</div>}
                  <span className="pos-name">{p.nombre}</span>
                  <span className="pos-meta"><b>{soles(p.precioVenta)}</b><span className={num(p.stock) <= 5 ? "warn-t" : "muted"}>{p.stock} u.</span></span>
                </button>
              ))}
            </div>
          )}
        </div>

        <aside className="pos-cart">
          <div className="cart-head"><h3>Venta actual</h3>{cart.length > 0 && <button className="link danger-t" onClick={() => setCart([])}>Vaciar</button>}</div>
          {cart.length === 0 ? <Empty icon="🛒" title="Carrito vacío" text="Toca un producto o escanea su código." /> : (
            <ul className="cart-lines">
              {cart.map((l) => (
                <li key={l.key}>
                  <div className="grow">
                    <b className="ellipsis">{l.name}</b>
                    <div className="price-edit">S/ <input type="number" step="0.10" value={l.price} onChange={(e) => setPrice(l.key, num(e.target.value))} /></div>
                  </div>
                  <div className="qty-ctl">
                    <button onClick={() => setQty(l.key, l.qty - 1)}>−</button>
                    <input value={l.qty} onChange={(e) => setQty(l.key, Math.max(0, Math.trunc(num(e.target.value))))} />
                    <button onClick={() => setQty(l.key, l.qty + 1)}>+</button>
                  </div>
                  <b className="line-total">{soles(l.price * l.qty)}</b>
                </li>
              ))}
            </ul>
          )}

          <div className="cart-section">
            <div className="seg">{DOCS.map((d) => <button key={d.id} className={docType === d.id ? "on" : ""} onClick={() => setDocType(d.id)}>{d.label}</button>)}</div>
            {docType !== "NOTA_VENTA" && (
              <div className="cust-fields">
                <input placeholder={docType === "FACTURA" ? "RUC" : "DNI (opcional)"} value={cust.doc} onChange={(e) => setCust({ ...cust, doc: e.target.value })} />
                <input placeholder={docType === "FACTURA" ? "Razón social" : "Nombre del cliente"} value={cust.name} list="cust-list" onChange={(e) => setCust({ ...cust, name: e.target.value })} />
                {docType === "FACTURA" && <input placeholder="Dirección fiscal" value={cust.address} onChange={(e) => setCust({ ...cust, address: e.target.value })} />}
                <datalist id="cust-list">{customers.data.map((c) => <option key={c.id} value={c.nombre} />)}</datalist>
              </div>
            )}
            <div className="seg">{PAY.map((p) => <button key={p.id} className={pay === p.id ? "on" : ""} onClick={() => setPay(p.id)}>{p.label}</button>)}</div>
            {pay === "EFECTIVO" && cart.length > 0 && (
              <div className="cash-row">
                <label>Recibido <input type="number" placeholder="0.00" value={received} onChange={(e) => setReceived(e.target.value)} /></label>
                <div className="quick-cash">{[10, 20, 50, 100, 200].filter((v) => v >= total).slice(0, 3).map((v) => <button key={v} onClick={() => setReceived(String(v))}>S/{v}</button>)}</div>
                <div className="change">Vuelto <b>{soles(change)}</b></div>
              </div>
            )}
          </div>

          <div className="cart-total">
            <div><span className="muted">{items} artículo(s)</span><span className="muted tiny">Op. gravada {soles(total / 1.18)} · IGV {soles(total - total / 1.18)}</span></div>
            <b>{soles(total)}</b>
          </div>
          <button className="btn primary full xl" disabled={!cart.length || busy} onClick={checkout}>{busy ? "Registrando…" : <>Cobrar {soles(total)} <kbd>F9</kbd></>}</button>
        </aside>
      </div>

      {receipt && (
        <Modal title="✅ Venta registrada" onClose={() => { setReceipt(null); searchRef.current?.focus(); }}
          footer={<><button className="btn ghost" onClick={() => window.print()}>🖨 Imprimir</button><span className="grow" /><button className="btn primary" onClick={() => { setReceipt(null); searchRef.current?.focus(); }}>Nueva venta</button></>}>
          <div className="ticket print-area">
            <div className="t-center"><b>{app.storeName}</b><div className="tiny">{receipt.doc} {receipt.number}</div><div className="tiny">{new Date().toLocaleString("es-PE")}</div></div>
            {receipt.customer && <div className="tiny">Cliente: {receipt.customer}</div>}
            <hr />
            {receipt.lines.map((l) => <div key={l.key} className="t-line"><span>{l.qty} × {l.name}</span><span>{soles(l.qty * l.price)}</span></div>)}
            <hr />
            <div className="t-line big"><span>TOTAL</span><b>{soles(receipt.total)}</b></div>
            <div className="t-line tiny"><span>Pago</span><span>{receipt.pay}</span></div>
            {receipt.change > 0 && <div className="t-line tiny"><span>Vuelto</span><span>{soles(receipt.change)}</span></div>}
            <div className="t-center tiny muted">¡Gracias por su compra! · GoMezMart</div>
          </div>
        </Modal>
      )}

      {custom && <CustomItem onClose={() => setCustom(false)} onAdd={(name, price) => { setCart((c) => [...c, { key: newId(), productId: "", name, categoria: "Varios", price, cost: 0, qty: 1, stock: null }]); setCustom(false); }} />}
      {showClosures && <Closures sessions={sessions.data} onClose={() => setShowClosures(false)} />}
    </div>
  );
}

function CustomItem({ onClose, onAdd }: { onClose: () => void; onAdd: (name: string, price: number) => void }) {
  const [name, setName] = useState("");
  const [price, setPrice] = useState("");
  return (
    <Modal title="Ítem libre" onClose={onClose} footer={<><span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" disabled={!name.trim() || num(price) <= 0} onClick={() => onAdd(name.trim(), num(price))}>Agregar</button></>}>
      <p className="muted tiny">Para vender algo que no está en tu inventario (no descuenta stock).</p>
      <Row>
        <Field label="Descripción"><input autoFocus value={name} onChange={(e) => setName(e.target.value)} /></Field>
        <Field label="Precio (S/)"><input type="number" step="0.10" value={price} onChange={(e) => setPrice(e.target.value)} /></Field>
      </Row>
    </Modal>
  );
}

function Closures({ sessions, onClose }: { sessions: CashSession[]; onClose: () => void }) {
  const list = [...sessions].sort((a, b) => b.startTime - a.startTime);
  return (
    <Modal title="Cierres de caja" onClose={onClose} wide>
      <p className="muted tiny">La apertura y el cierre de caja se hacen desde la app; aquí ves el historial sincronizado.</p>
      {list.length === 0 ? <Empty icon="🗂" title="Sin cierres registrados" /> : (
        <div className="table-wrap">
          <table className="table">
            <thead><tr><th>Apertura</th><th>Cierre</th><th className="r">Base</th><th className="r">Ventas</th><th className="r">Gastos</th><th className="r">Esperado</th><th className="r">Contado</th><th className="r">Diferencia</th></tr></thead>
            <tbody>
              {list.map((s) => {
                const exp = num(s.initialAmount) + num(s.totalSales) - num(s.totalExpenses);
                const diff = s.actualAmount == null ? null : num(s.actualAmount) - exp;
                return (
                  <tr key={s.id}>
                    <td>{fecha(s.startTime)}</td><td>{s.open ? <Pill tone="green">Abierta</Pill> : fecha(s.endTime)}</td>
                    <td className="r">{soles(s.initialAmount)}</td><td className="r">{soles(s.totalSales)}</td><td className="r">{soles(s.totalExpenses)}</td>
                    <td className="r">{soles(exp)}</td><td className="r">{s.actualAmount == null ? "—" : soles(s.actualAmount)}</td>
                    <td className="r">{diff === null ? "—" : <Pill tone={Math.abs(diff) < 0.5 ? "green" : diff > 0 ? "blue" : "red"}>{soles(diff)}</Pill>}</td>
                  </tr>
                );
              })}
            </tbody>
          </table>
        </div>
      )}
      <Row><Kpi label="Cierres" value={list.length} /><Kpi label="Ventas registradas en cierres" value={soles(list.reduce((a, s) => a + num(s.totalSales), 0))} /></Row>
    </Modal>
  );
}
