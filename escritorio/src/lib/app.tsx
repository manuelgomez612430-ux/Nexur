import { createContext, useCallback, useContext, useMemo, useRef, useState, type ReactNode } from "react";
import type { User } from "firebase/auth";
import { col } from "./db";
import { useLive } from "./useLive";
import { alive } from "./format";
import type { BusinessSettings } from "./types";

export type Module = "PRODUCTS" | "HOTEL" | "LOANS";

interface ToastMsg { id: number; text: string; tone: "ok" | "error" | "info" }
interface ConfirmReq { title: string; body?: string; danger?: boolean; okText?: string; resolve: (v: boolean) => void }

interface Ctx {
  user: User;
  uid: string;
  settings: BusinessSettings[];
  storeName: string;
  logo?: string;
  verified: boolean;
  modules: Module[];
  toast: (text: string, tone?: ToastMsg["tone"]) => void;
  confirm: (title: string, body?: string, opts?: { danger?: boolean; okText?: string }) => Promise<boolean>;
  run: <T>(fn: () => Promise<T>, okText?: string) => Promise<T | undefined>;
}

const AppCtx = createContext<Ctx | null>(null);
export const useApp = () => {
  const c = useContext(AppCtx);
  if (!c) throw new Error("useApp fuera de AppProvider");
  return c;
};

/** Colección de negocio en vivo, sin los registros borrados. */
export function useCol<T>(name: string) {
  const { uid } = useApp();
  const r = useLive<T & { deleted?: boolean; isDeleted?: boolean }>(`${uid}/${name}`, () => col(uid, name));
  const data = useMemo(() => alive(r.data) as T[], [r.data]);
  return { data, loading: r.loading, error: r.error };
}

export function AppProvider({ user, children }: { user: User; children: ReactNode }) {
  const uid = user.uid;
  const settingsLive = useLive<BusinessSettings>(`${uid}/settings`, () => col(uid, "settings"));
  const settings = settingsLive.data;

  const main = settings.find((s) => s.id === "PRODUCTS") ?? settings.find((s) => s.id === "business") ?? settings.find((s) => s.business_name) ?? settings[0];

  const modules = useMemo<Module[]>(() => {
    const ids = new Set(settings.map((s) => (s.business_type as string) || s.id));
    const m: Module[] = [];
    (["PRODUCTS", "HOTEL", "LOANS"] as Module[]).forEach((x) => ids.has(x) && m.push(x));
    return m.length ? m : ["PRODUCTS", "HOTEL", "LOANS"];
  }, [settings]);

  const [toasts, setToasts] = useState<ToastMsg[]>([]);
  const nextId = useRef(1);
  const toast = useCallback((text: string, tone: ToastMsg["tone"] = "ok") => {
    const id = nextId.current++;
    setToasts((t) => [...t, { id, text, tone }]);
    setTimeout(() => setToasts((t) => t.filter((x) => x.id !== id)), 3800);
  }, []);

  const [confirmReq, setConfirmReq] = useState<ConfirmReq | null>(null);
  const confirm = useCallback(
    (title: string, body?: string, opts?: { danger?: boolean; okText?: string }) =>
      new Promise<boolean>((resolve) => setConfirmReq({ title, body, ...opts, resolve })),
    []
  );

  const run = useCallback(
    async <T,>(fn: () => Promise<T>, okText?: string) => {
      try {
        const r = await fn();
        if (okText) toast(okText);
        return r;
      } catch (e) {
        const msg = (e as { code?: string; message?: string }).code === "permission-denied"
          ? "No tienes permiso para esta acción."
          : (e as Error).message || "Ocurrió un error";
        toast(msg, "error");
        return undefined;
      }
    },
    [toast]
  );

  const value: Ctx = {
    user,
    uid,
    settings,
    storeName: main?.business_name || user.displayName || "Mi negocio",
    logo: main?.business_logo_url,
    verified: settings.some((s) => s.is_verified === true),
    modules,
    toast,
    confirm,
    run,
  };

  return (
    <AppCtx.Provider value={value}>
      {children}
      <div className="toasts">
        {toasts.map((t) => (
          <div key={t.id} className={`toast ${t.tone}`}>
            <span className="toast-ic">{t.tone === "error" ? "⚠" : t.tone === "info" ? "ℹ" : "✓"}</span>
            {t.text}
          </div>
        ))}
      </div>
      {confirmReq && (
        <div className="modal-bg" onMouseDown={(e) => { if (e.target === e.currentTarget) { confirmReq.resolve(false); setConfirmReq(null); } }}>
          <div className="modal sm" role="alertdialog">
            <h2>{confirmReq.title}</h2>
            {confirmReq.body && <p className="muted">{confirmReq.body}</p>}
            <div className="modal-actions">
              <span className="grow" />
              <button className="btn ghost" onClick={() => { confirmReq.resolve(false); setConfirmReq(null); }}>Cancelar</button>
              <button autoFocus className={`btn ${confirmReq.danger ? "danger" : "primary"}`} onClick={() => { confirmReq.resolve(true); setConfirmReq(null); }}>
                {confirmReq.okText ?? "Confirmar"}
              </button>
            </div>
          </div>
        </div>
      )}
    </AppCtx.Provider>
  );
}
