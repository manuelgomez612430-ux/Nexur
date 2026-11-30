import { useMemo, useState, type FormEvent } from "react";
import { deleteProduct, inventoryCol, saveProduct } from "../lib/data";
import { useLive } from "../lib/useLive";
import { isRemoved, newId, soles } from "../lib/format";
import type { Product } from "../lib/types";

const EMPTY: Product = { id: "", nombre: "", categoria: "", codigo: "", stock: 0, precioCosto: 0, precioVenta: 0, descripcion: "", publishToMarketplace: true };

export default function Productos({ uid }: { uid: string }) {
  const { data, loading, error } = useLive<Product>(inventoryCol(uid), [uid]);
  const [search, setSearch] = useState("");
  const [cat, setCat] = useState("");
  const [editing, setEditing] = useState<Product | null>(null);

  const products = useMemo(() => data.filter((p) => !isRemoved(p)).sort((a, b) => a.nombre.localeCompare(b.nombre)), [data]);
  const categories = useMemo(() => [...new Set(products.map((p) => p.categoria).filter(Boolean))] as string[], [products]);
  const q = search.toLowerCase().trim();
  const list = products.filter(
    (p) => (!cat || p.categoria === cat) && (!q || p.nombre.toLowerCase().includes(q) || (p.codigo || "").toLowerCase().includes(q))
  );
  const inventoryValue = products.reduce((a, p) => a + (Number(p.precioCosto) || 0) * Math.max(0, Number(p.stock) || 0), 0);

  return (
    <div className="page">
      <header className="page-head">
        <div>
          <h1>Productos</h1>
          <p className="muted">{products.length} productos · Valor de inventario (costo) {soles(inventoryValue)}</p>
        </div>
        <button className="btn primary" onClick={() => setEditing({ ...EMPTY, id: newId() })}>+ Nuevo producto</button>
      </header>

      <div className="toolbar">
        <input className="search" placeholder="Buscar por nombre o código…" value={search} onChange={(e) => setSearch(e.target.value)} />
        <select value={cat} onChange={(e) => setCat(e.target.value)}>
          <option value="">Todas las categorías</option>
          {categories.map((c) => <option key={c}>{c}</option>)}
        </select>
      </div>

      {error && <div className="error">{error}</div>}
      {!loading && list.length === 0 && <div className="empty">No hay productos que coincidan.</div>}

      <div className="table-wrap">
        <table className="table">
          <thead><tr><th></th><th>Producto</th><th>Categoría</th><th className="r">Costo</th><th className="r">Precio</th><th className="r">Margen</th><th className="r">Stock</th><th></th></tr></thead>
          <tbody>
            {list.map((p) => {
              const margin = p.precioVenta ? ((p.precioVenta - p.precioCosto) / p.precioVenta) * 100 : 0;
              return (
                <tr key={p.id} onDoubleClick={() => setEditing(p)}>
                  <td>{p.photoUrl ? <img className="thumb" src={p.photoUrl} alt="" /> : <div className="thumb ph">📦</div>}</td>
                  <td><b>{p.nombre}</b>{p.codigo && <div className="muted tiny">{p.codigo}</div>}</td>
                  <td>{p.categoria || <span className="muted">—</span>}</td>
                  <td className="r">{soles(p.precioCosto)}</td>
                  <td className="r"><b>{soles(p.precioVenta)}</b></td>
                  <td className="r">{margin.toFixed(0)}%</td>
                  <td className="r"><span className={`pill ${p.stock <= 0 ? "s-CANCELLED" : p.stock <= 5 ? "s-PENDING" : "s-DELIVERED"}`}>{p.stock}</span></td>
                  <td className="r"><button className="btn ghost sm" onClick={() => setEditing(p)}>Editar</button></td>
                </tr>
              );
            })}
          </tbody>
        </table>
      </div>

      {editing && <ProductModal uid={uid} product={editing} categories={categories} isNew={!data.some((d) => d.id === editing.id)} onClose={() => setEditing(null)} />}
    </div>
  );
}

function ProductModal({ uid, product, categories, isNew, onClose }: { uid: string; product: Product; categories: string[]; isNew: boolean; onClose: () => void }) {
  const [p, setP] = useState<Product>(product);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const set = <K extends keyof Product>(k: K, v: Product[K]) => setP((x) => ({ ...x, [k]: v }));

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (!p.nombre.trim()) return setErr("El nombre es obligatorio.");
    if (p.precioVenta < 0 || p.precioCosto < 0) return setErr("Los precios no pueden ser negativos.");
    setBusy(true);
    try {
      await saveProduct(uid, p);
      onClose();
    } catch (e2) {
      setErr((e2 as Error).message);
      setBusy(false);
    }
  };

  const remove = async () => {
    if (!confirm(`¿Eliminar "${p.nombre}"? También desaparecerá de la app.`)) return;
    setBusy(true);
    await deleteProduct(uid, p.id).catch((e2) => setErr((e2 as Error).message));
    onClose();
  };

  return (
    <div className="modal-bg" onMouseDown={(e) => e.target === e.currentTarget && onClose()}>
      <form className="modal" onSubmit={submit}>
        <h2>{isNew ? "Nuevo producto" : "Editar producto"}</h2>
        {p.photoUrl && <img className="modal-photo" src={p.photoUrl} alt="" />}
        <label>Nombre<input value={p.nombre} onChange={(e) => set("nombre", e.target.value)} autoFocus /></label>
        <div className="row">
          <label>Categoría<input list="cats" value={p.categoria ?? ""} onChange={(e) => set("categoria", e.target.value)} /></label>
          <datalist id="cats">{categories.map((c) => <option key={c} value={c} />)}</datalist>
          <label>Código<input value={p.codigo ?? ""} onChange={(e) => set("codigo", e.target.value)} /></label>
        </div>
        <div className="row">
          <label>Costo (S/)<input type="number" step="0.01" min="0" value={p.precioCosto} onChange={(e) => set("precioCosto", Number(e.target.value))} /></label>
          <label>Precio venta (S/)<input type="number" step="0.01" min="0" value={p.precioVenta} onChange={(e) => set("precioVenta", Number(e.target.value))} /></label>
          <label>Stock<input type="number" step="1" value={p.stock} onChange={(e) => set("stock", Number(e.target.value))} /></label>
        </div>
        <label>Descripción<textarea rows={3} value={p.descripcion ?? ""} onChange={(e) => set("descripcion", e.target.value)} /></label>
        <label className="check"><input type="checkbox" checked={Boolean(p.publishToMarketplace)} onChange={(e) => set("publishToMarketplace", e.target.checked)} /> Publicar en el Mercado GoMezMart</label>
        <p className="tiny muted">Las fotos se gestionan desde la app (se suben a Supabase).</p>
        {err && <div className="error">{err}</div>}
        <div className="modal-actions">
          {!isNew && <button type="button" className="btn danger ghost" disabled={busy} onClick={remove}>Eliminar</button>}
          <span className="grow" />
          <button type="button" className="btn ghost" onClick={onClose}>Cancelar</button>
          <button className="btn primary" disabled={busy}>{busy ? "Guardando…" : "Guardar"}</button>
        </div>
      </form>
    </div>
  );
}
