import { useState } from "react";
import { doc, setDoc } from "firebase/firestore";
import { signOut } from "firebase/auth";
import { auth, db } from "../lib/firebase";
import { useApp } from "../lib/app";
import { syncMeta } from "../lib/db";
import { Card, Field, PageHead, Pill, Row } from "../components/ui";
const MODULE_LABEL: Record<string, string> = { PRODUCTS: "Tienda", HOTEL: "Hotel", LOANS: "Préstamos", business: "General" };

export default function Ajustes() {
  const app = useApp();
  const editable = app.settings.filter((s) => ["PRODUCTS", "HOTEL", "LOANS", "business"].includes(s.id));
  const [sel, setSel] = useState(editable[0]?.id ?? "PRODUCTS");
  const current = app.settings.find((s) => s.id === sel);
  const [form, setForm] = useState({
    business_name: String(current?.business_name ?? ""),
    business_phone: String(current?.business_phone ?? ""),
    business_address: String(current?.business_address ?? ""),
    business_description: String(current?.business_description ?? ""),
  });
  const pick = (id: string) => {
    setSel(id);
    const s = app.settings.find((x) => x.id === id);
    setForm({ business_name: String(s?.business_name ?? ""), business_phone: String(s?.business_phone ?? ""), business_address: String(s?.business_address ?? ""), business_description: String(s?.business_description ?? "") });
  };
  const save = () => app.run(() => setDoc(doc(db, "users", app.uid, "settings", sel), { ...form, business_name: form.business_name.trim(), syncUpdatedAt: syncMeta().syncUpdatedAt }, { merge: true }), "Datos del negocio guardados");

  return (
    <div className="page narrow">
      <PageHead title="Ajustes" sub="Datos de tu negocio y de esta computadora." />

      <Card title="Datos del negocio">
        {editable.length > 1 && <div className="seg w-fit">{editable.map((s) => <button key={s.id} className={sel === s.id ? "on" : ""} onClick={() => pick(s.id)}>{MODULE_LABEL[s.id] ?? "General"}</button>)}</div>}
        <div className="settings-head">
          {current?.business_logo_url ? <img src={String(current.business_logo_url)} alt="" className="settings-logo" /> : <div className="settings-logo ph">{form.business_name.charAt(0) || "?"}</div>}
          <div><b>{form.business_name || "Sin nombre"}</b><div>{current?.is_verified ? <Pill tone="green">✔ Tienda oficial verificada</Pill> : <Pill tone="gray">Sin verificar</Pill>}</div><p className="muted tiny">El logo y la verificación se gestionan desde la app.</p></div>
        </div>
        <Field label="Nombre comercial"><input value={form.business_name} onChange={(e) => setForm({ ...form, business_name: e.target.value })} /></Field>
        <Row>
          <Field label="Teléfono / WhatsApp"><input value={form.business_phone} onChange={(e) => setForm({ ...form, business_phone: e.target.value })} /></Field>
          <Field label="Dirección"><input value={form.business_address} onChange={(e) => setForm({ ...form, business_address: e.target.value })} /></Field>
        </Row>
        <Field label="Descripción"><textarea rows={3} value={form.business_description} onChange={(e) => setForm({ ...form, business_description: e.target.value })} /></Field>
        <div className="row-actions"><span className="grow" /><button className="btn primary" onClick={save}>Guardar cambios</button></div>
      </Card>

      <Card title="Módulos activos">
        <div className="chips">{(["PRODUCTS", "HOTEL", "LOANS"] as const).map((m) => <Pill key={m} tone={app.modules.includes(m) ? "purple" : "gray"}>{app.modules.includes(m) ? "✔" : "—"} {MODULE_LABEL[m]}</Pill>)}</div>
        <p className="muted tiny">Se activan solos según los negocios que configuraste en la app.</p>
      </Card>

      <Card title="Atajos de teclado">
        <ul className="shortcuts">
          <li><kbd>Ctrl</kbd>+<kbd>K</kbd><span>Buscar cualquier cosa</span></li>
          <li><kbd>F2</kbd><span>Abrir la Caja</span></li>
          <li><kbd>F9</kbd><span>Cobrar la venta actual</span></li>
          <li><kbd>Enter</kbd><span>En la Caja, agrega el producto escaneado</span></li>
          <li><kbd>Ctrl</kbd>+<kbd>B</kbd><span>Contraer / expandir el menú</span></li>
          <li><kbd>Esc</kbd><span>Cerrar ventanas</span></li>
        </ul>
      </Card>

      <Card title="Cuenta">
        <div className="row-between">
          <div><b>{app.user.displayName || "Mi cuenta"}</b><div className="muted tiny">{app.user.email}</div></div>
          <button className="btn danger ghost" onClick={() => signOut(auth)}>Cerrar sesión</button>
        </div>
        <p className="muted tiny">GoMezMart Negocios para Windows · versión 2.0.0 · datos sincronizados con tu app en tiempo real.</p>
      </Card>
    </div>
  );
}
