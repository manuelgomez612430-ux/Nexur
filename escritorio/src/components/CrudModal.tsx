import { useState, type ReactNode } from "react";
import { useApp } from "../lib/app";
import { put, remove } from "../lib/db";
import { Field, Modal } from "./ui";

export interface FieldDef<T> {
  key: keyof T & string;
  label: string;
  type?: "text" | "number" | "textarea" | "checkbox" | "select" | "tel";
  options?: { value: string; label: string }[];
  required?: boolean;
  placeholder?: string;
  half?: boolean;
}

/** Formulario genérico de alta/edición para colecciones simples (clientes, proveedores, huéspedes…). */
export function CrudModal<T extends { id: string }>({
  collection, item, isNew, fields, title, onClose, extra, beforeSave, entityName,
}: {
  collection: string;
  item: T;
  isNew: boolean;
  fields: FieldDef<T>[];
  title: string;
  entityName: string;
  onClose: () => void;
  extra?: ReactNode;
  beforeSave?: (v: T) => Record<string, unknown>;
}) {
  const app = useApp();
  const [v, setV] = useState<T>(item);
  const [busy, setBusy] = useState(false);
  const set = (k: string, val: unknown) => setV((x) => ({ ...x, [k]: val }));

  const save = async () => {
    const missing = fields.find((f) => f.required && !String((v as Record<string, unknown>)[f.key] ?? "").trim());
    if (missing) return app.toast(`Completa: ${missing.label}`, "error");
    setBusy(true);
    const data: Record<string, unknown> = {};
    fields.forEach((f) => {
      const raw = (v as Record<string, unknown>)[f.key];
      data[f.key] = f.type === "number" ? Number(raw) || 0 : f.type === "checkbox" ? Boolean(raw) : typeof raw === "string" ? raw.trim() : raw ?? "";
    });
    const ok = await app.run(() => put(app.uid, collection, v.id, { ...data, ...(beforeSave?.(v) ?? {}), deleted: false }).then(() => true), isNew ? `${entityName} agregado` : "Cambios guardados");
    setBusy(false);
    if (ok) onClose();
  };

  const del = async () => {
    if (!(await app.confirm(`¿Eliminar este ${entityName.toLowerCase()}?`, "Se quitará también de la app.", { danger: true, okText: "Eliminar" }))) return;
    await app.run(() => remove(app.uid, collection, v.id), `${entityName} eliminado`);
    onClose();
  };

  return (
    <Modal title={title} onClose={onClose}
      footer={<>{!isNew && <button className="btn danger ghost" onClick={del}>Eliminar</button>}<span className="grow" /><button className="btn ghost" onClick={onClose}>Cancelar</button><button className="btn primary" disabled={busy} onClick={save}>{busy ? "Guardando…" : "Guardar"}</button></>}>
      <div className="form-grid">
        {fields.map((f, i) => {
          const val = (v as Record<string, unknown>)[f.key];
          if (f.type === "checkbox")
            return <label key={f.key} className="check full"><input type="checkbox" checked={Boolean(val)} onChange={(e) => set(f.key, e.target.checked)} /> {f.label}</label>;
          return (
            <div key={f.key} className={f.half ? "half" : "full"}>
              <Field label={f.label + (f.required ? " *" : "")}>
                {f.type === "textarea" ? <textarea rows={3} value={String(val ?? "")} onChange={(e) => set(f.key, e.target.value)} placeholder={f.placeholder} />
                  : f.type === "select" ? <select value={String(val ?? "")} onChange={(e) => set(f.key, e.target.value)}>{f.options?.map((o) => <option key={o.value} value={o.value}>{o.label}</option>)}</select>
                  : <input autoFocus={i === 0} type={f.type === "number" ? "number" : f.type === "tel" ? "tel" : "text"} value={String(val ?? "")} onChange={(e) => set(f.key, e.target.value)} placeholder={f.placeholder} />}
              </Field>
            </div>
          );
        })}
      </div>
      {extra}
    </Modal>
  );
}
