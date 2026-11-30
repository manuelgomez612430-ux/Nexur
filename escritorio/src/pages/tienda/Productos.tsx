import { useMemo, useState } from "react";
import { useApp, useCol } from "../../lib/app";
import { logMovement, newId, put, remove } from "../../lib/db";
import { dia, fromInputDate, num, soles, toInputDate } from "../../lib/format";
import type { Product } from "../../lib/types";
import { DataTable, Empty, Field, Kpi, Modal, PageHead, Pill, Row, Tabs, type Column } from "../../components/ui";

const EMPTY: Product = { id: "", nombre: "", categoria: "General", codigo: "", stock: 0, precioCosto: 0, precioVenta: 0, descripcion: "", location: "", publishToMarketplace: true, expirationDate: 0 };
type Filter = "all" | "low" | "out" | "market";

export default function Productos() {
  const { data, loading } = useCol<Product>("inventory");
  const [edit, setEdit] = useState<Product | null>(null);
  const [adjust, setAdjust] = useState<Product | null>(null);
  const [filter, setFilter] = useState<Filter>("all");
  const [cat, setCat] = useState("");
  const [view, setView] = useState<"table" | "grid">("table");

  const cats = useMemo(() => [...new Set(data.map((p) => p.categoria).filter(Boolean))].sort() as string[], [data]);
  const rows = useMemo(() => data
    .filter((p) => !cat || p.categoria === cat)
    .filter((p) => filter === "all" || (filter === "low" && p.stock > 0 && p.stock <= 5) || (filter === "out" && p.stock <= 0) || (filter === "market" && p.publishToMarketplace))
    .sort((a, b) => a.nombre.localeCompare(b.nombre)), [data, filter, cat]);

  const value = data.reduce((a, p) => a + num(p.precioCosto) * Math.max(0, num(p.stock)), 0);
  const saleValue = data.reduce((a, p) => a + num(p.precioVenta) * Math.max(0, num(p.stock)), 0);

  const cols: Column<Product>[] = [
    { key: "img", label: "", width: 52, render: (p) => (p.photoUrl ? <img className="thumb" src={p.photoUrl} alt="" /> : <div className="thumb ph">{p.nombre.charAt(0).toUpperCase()}</div>) },
    { key: "nombre", label: "Producto", sort: (p) => p.nombre.toLowerCase(), csv: (p) => p.nombre, render: (p) => <><b>{p.nombre}</b><div className="muted tiny">{[p.codigo, p.location && `📍 ${p.location}`].filter(Boolean).join(" · ")}</div></> },
    { key: "cat", label: "Categoría", sort: (p) => p.categoria || "", csv: (p) => p.categoria || "", render: (p) => p.categoria || <span className="muted">—</span> },
    { key: "costo", label: "Costo", align: "r", sort: (p) => p.precioCosto, csv: (p) => p.precioCosto, render: (p) => soles(p.precioCosto) },
    { key: "precio", label: "Precio", align: "r", sort: (p) => p.precioVenta, csv: (p) => p.precioVenta, render: (p) => <b>{soles(p.precioVenta)}</b> },
    { key: "margen", label: "Margen", align: "r", sort: (p) => margin(p), render: (p) => <span className={margin(p) < 10 ? "warn-t" : ""}>{margin(p).toFixed(0)}%</span> },
    { key: "stock", label: "Stock", align: "r", sort: (p) => p.stock, csv: (p) => p.stock, render: (p) => <Pill tone={p.stock <= 0 ? "red" : p.stock <= 5 ? "amber" : "green"}>{p.stock}</Pill> },
    { key: "mk", label: "Mercado", align: "c", render: (p) => (p.publishToMarketplace ? "🟢" : "⚪") },
    { key: "act", label: "", align: "r", render: (p) => <span className="row-actions" onClick={(e) => e.stopPropagation()}><button className="btn ghost sm" onClick={() => setAdjust(p)}>± Stock</button><button className="btn ghost sm" onClick={() => setEdit(p)}>Editar</button></span> },
  ];

  return (
    <div className="page">
      <PageHead title="Productos" sub={`${data.length} productos en tu inventario`}>
        <button className="btn primary" onClick={() => setEdit({ ...EMPTY, id: newId() })}>+ Nuevo producto</button>
      </PageHead>

      <section className="kpis">
        <Kpi icon="📦" label="Productos" value={data.length} sub={`${cats.length} categorías`} />
        <Kpi icon="🏷" label="Valor al costo" value={soles(value)} />
        <Kpi icon="💰" tone="purple" label="Valor a precio de venta" value={soles(saleValue)} sub={`Ganancia potencial ${soles(saleValue - value)}`} />
        <Kpi icon="⚠" tone={data.some((p) => p.stock <= 0) ? "red" : undefined} label="Agotados" value={data.filter((p) => p.stock <= 0).length} sub={`${data.filter((p) => p.stock > 0 && p.stock <= 5).length} con stock bajo`} onClick={() => setFilter("out")} />
      </section>

      <DataTable
        rows={rows}
        columns={cols}
        loading={loading}
        search={(p) => `${p.nombre} ${p.codigo} ${p.categoria}`}
        onRow={setEdit}
        exportName="productos"
        empty={<Empty icon="📦" title="No hay productos" text="Crea tu primer producto o cambia los filtros." action={<button className="btn primary" onClick={() => setEdit({ ...EMPTY, id: newId() })}>+ Nuevo producto</button>} />}
        toolbar={<>
          <Tabs<Filter> value={filter} onChange={setFilter} items={[{ id: "all", label: "Todos" }, { id: "low", label: "Stock bajo" }, { id: "out", label: "Agotados" }, { id: "market", label: "En Mercado" }]} />
          <select value={cat} onChange={(e) => setCat(e.target.value)}><option value="">Todas las categorías</option>{cats.map((c) => <option key={c}>{c}</option>)}</select>
          <div className="seg mini"><button className={view === "table" ? "on" : ""} onClick={() => setView("table")}>☰</button><button className={view === "grid" ? "on" : ""} onClick={() => setView("grid")}>▦</button></div>
        </>}
      />

      {view === "grid" && rows.length > 0 && (
        <div className="product-grid">
          {rows.map((p) => (
            <div key={p.id} className="product-card" onClick={() => setEdit(p)}>
              {p.photoUrl ? <img src={p.photoUrl} alt="" /> : <div className="pc-ph">{p.nombre.charAt(0)}</div>}
              <div className="pc-body"><b className="ellipsis">{p.nombre}</b><span className="muted tiny">{p.categoria}</span><div className="pc-foot"><b>{soles(p.precioVenta)}</b><Pill tone={p.stock <= 0 ? "red" : p.stock <= 5 ? "amber" : "green"}>{p.stock} u.</Pill></div></div>
            </div>
          ))}
        </div>
      )}

      {edit && <ProductModal product={edit} isNew={!data.some((d) => d.id === edit.id)} cats={cats} data={data} onClose={() => setEdit(null)} />}
      {adjust && <StockModal product={adjust} onClose={() => setAdjust(null)} />}
    </div>
  );
}

function StockModal({ product, onClose }: { product: Product; onClose: () => void }) {
  const app = useApp();
  const [mode, setMode] = useState<"in" | "out" | "set">("in");
  const [qty, setQty] = useState("");
  const [note, setNote] = useState("");
  const n = Math.trunc(num(qty));
  const result = mode === "in" ? product.stock + n : mode === "out" ? Math.max(0, product.stock - n) : n;
  const save = async () => {
    const ok = await app.run(async () => {
      await put(app.uid, "inventory", product.id, { stock: result, timestamp: Date.now() });
      await logMovement(app.uid, "PRODUCT_UPDATED", mode === "in" ? "Ingreso de mercadería" : mode === "out" ? "Salida de stock" : "Ajuste de inventario", `${product.nombre}: ${product.stock} → ${result}${note ? ` · ${note}` : ""}`, `${result - product.stock >= 0 ? "+" : ""}${result - product.stock} u.`, "#0EA5E9");
      return true;
    }, "Stock actualizado");
    if (ok) onClose();
  };
  return (
    <Modal title={`Ajustar stock · ${product.nombre}`} onClose={onClose} footer={<><span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" disabled={qty === ""} onClick={save}>Guardar</button></>}>
      <div className="seg">{[["in", "➕ Ingreso"], ["out", "➖ Salida / merma"], ["set", "✎ Conteo exacto"]].map(([k, l]) => <button key={k} className={mode === k ? "on" : ""} onClick={() => setMode(k as "in")}>{l}</button>)}</div>
      <Row>
        <Field label={mode === "set" ? "Stock contado" : "Cantidad"}><input autoFocus type="number" value={qty} onChange={(e) => setQty(e.target.value)} /></Field>
        <Field label="Nota (opcional)"><input value={note} onChange={(e) => setNote(e.target.value)} placeholder="Ej.: compra a proveedor" /></Field>
      </Row>
      <div className="stock-preview"><span>Actual <b>{product.stock}</b></span><span>→</span><span>Nuevo <b>{qty === "" ? "—" : result}</b></span></div>
    </Modal>
  );
}

function ProductModal({ product, isNew, cats, data, onClose }: { product: Product; isNew: boolean; cats: string[]; data: Product[]; onClose: () => void }) {
  const app = useApp();
  const [p, setP] = useState<Product>({ ...EMPTY, ...product });
  const [err, setErr] = useState("");
  const [busy, setBusy] = useState(false);
  const set = <K extends keyof Product>(k: K, v: Product[K]) => setP((x) => ({ ...x, [k]: v }));
  const m = margin(p);

  const save = async () => {
    if (!p.nombre.trim()) return setErr("El nombre es obligatorio.");
    if (p.precioVenta < 0 || p.precioCosto < 0) return setErr("Los precios no pueden ser negativos.");
    if (p.codigo && data.some((d) => d.id !== p.id && d.codigo && d.codigo === p.codigo)) return setErr("Ya existe otro producto con ese código.");
    setBusy(true);
    const ok = await app.run(async () => {
      await put(app.uid, "inventory", p.id, {
        codigo: p.codigo ?? "", nombre: p.nombre.trim(), categoria: p.categoria || "General", stock: Math.trunc(num(p.stock)),
        precioCosto: num(p.precioCosto), precioVenta: num(p.precioVenta), descripcion: p.descripcion ?? "", location: p.location ?? "",
        expirationDate: p.expirationDate || 0, publishToMarketplace: Boolean(p.publishToMarketplace), timestamp: Date.now(), deleted: false,
      });
      await logMovement(app.uid, isNew ? "PRODUCT_CREATED" : "PRODUCT_UPDATED", isNew ? "Producto creado" : "Producto actualizado", p.nombre, soles(p.precioVenta), "#7C3AED");
      return true;
    }, isNew ? "Producto creado" : "Cambios guardados");
    setBusy(false);
    if (ok) onClose();
  };

  const del = async () => {
    if (!(await app.confirm(`¿Eliminar "${p.nombre}"?`, "También desaparecerá de la app y del Mercado.", { danger: true, okText: "Eliminar" }))) return;
    await app.run(async () => {
      await remove(app.uid, "inventory", p.id);
      await logMovement(app.uid, "PRODUCT_DELETED", "Producto eliminado", p.nombre, "", "#EF4444");
    }, "Producto eliminado");
    onClose();
  };

  return (
    <Modal title={isNew ? "Nuevo producto" : "Editar producto"} onClose={onClose} wide
      footer={<>{!isNew && <button className="btn danger ghost" onClick={del}>Eliminar</button>}<span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" disabled={busy} onClick={save}>{busy ? "Guardando…" : "Guardar"}</button></>}>
      <div className="form-split">
        <div className="form-main">
          <Field label="Nombre"><input autoFocus value={p.nombre} onChange={(e) => set("nombre", e.target.value)} /></Field>
          <Row>
            <Field label="Categoría"><input list="cats" value={p.categoria ?? ""} onChange={(e) => set("categoria", e.target.value)} /></Field>
            <datalist id="cats">{cats.map((c) => <option key={c} value={c} />)}</datalist>
            <Field label="Código de barras"><input value={p.codigo ?? ""} onChange={(e) => set("codigo", e.target.value)} placeholder="Escanéalo aquí" /></Field>
          </Row>
          <Row>
            <Field label="Costo (S/)"><input type="number" step="0.01" min="0" value={p.precioCosto} onChange={(e) => set("precioCosto", num(e.target.value))} /></Field>
            <Field label="Precio de venta (S/)"><input type="number" step="0.01" min="0" value={p.precioVenta} onChange={(e) => set("precioVenta", num(e.target.value))} /></Field>
            <Field label="Stock"><input type="number" step="1" value={p.stock} onChange={(e) => set("stock", Math.trunc(num(e.target.value)))} /></Field>
          </Row>
          <div className="margin-bar">Margen <b className={m < 10 ? "warn-t" : "ok-t"}>{m.toFixed(1)}%</b> · ganas <b>{soles(p.precioVenta - p.precioCosto)}</b> por unidad
            {p.precioCosto > 0 && <span className="quick-price"> · Precio sugerido: {[20, 30, 50].map((x) => <button key={x} className="chip" onClick={() => set("precioVenta", Math.round(p.precioCosto * (1 + x / 100) * 10) / 10)}>+{x}%</button>)}</span>}
          </div>
          <Row>
            <Field label="Ubicación (pasillo / estante)"><input value={p.location ?? ""} onChange={(e) => set("location", e.target.value)} /></Field>
            <Field label="Vencimiento"><input type="date" value={toInputDate(p.expirationDate || 0)} onChange={(e) => set("expirationDate", fromInputDate(e.target.value))} /></Field>
          </Row>
          <Field label="Descripción"><textarea rows={3} value={p.descripcion ?? ""} onChange={(e) => set("descripcion", e.target.value)} /></Field>
          <label className="check"><input type="checkbox" checked={Boolean(p.publishToMarketplace)} onChange={(e) => set("publishToMarketplace", e.target.checked)} /> Publicar en el Mercado GoMezMart</label>
          {err && <div className="error">{err}</div>}
        </div>
        <div className="form-side">
          {p.photoUrl ? <img className="side-photo" src={p.photoUrl} alt="" /> : <div className="side-photo ph">📷</div>}
          <p className="muted tiny">Las fotos se toman y suben desde la app (estudio de fotos con IA).</p>
          {!isNew && p.expirationDate ? <p className="tiny">Vence: <b>{dia(p.expirationDate)}</b></p> : null}
        </div>
      </div>
    </Modal>
  );
}

function margin(p: Product) {
  return p.precioVenta ? ((p.precioVenta - p.precioCosto) / p.precioVenta) * 100 : 0;
}
