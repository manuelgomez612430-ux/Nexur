import { useEffect, useState } from "react";
import { onSnapshot, type DocumentData, type Query } from "firebase/firestore";

interface CacheEntry {
  data: unknown[];
  loading: boolean;
  error: string | null;
  subs: Set<() => void>;
  unsub?: () => void;
  refs: number;
  timer?: ReturnType<typeof setTimeout>;
}

/** Escucha en tiempo real (como BusinessRealtimeSyncEngine) y comparte resultados entre pantallas. */
const cache = new Map<string, CacheEntry>();

/** Cierra inmediatamente todos los listeners activos y vacía el caché en memoria. */
export function clearLiveCache() {
  for (const entry of cache.values()) {
    if (entry.timer) {
      clearTimeout(entry.timer);
      entry.timer = undefined;
    }
    try {
      entry.unsub?.();
    } catch {
      // ignorar errores al cancelar listener
    }
    entry.subs.clear();
    entry.data = [];
    entry.refs = 0;
  }
  cache.clear();
}

export function useLive<T>(key: string | null, makeQuery: () => Query<DocumentData>) {
  const [, force] = useState(0);

  useEffect(() => {
    if (!key) return;
    let entry = cache.get(key);
    if (!entry) {
      entry = { data: [], loading: true, error: null, subs: new Set(), refs: 0 };
      cache.set(key, entry);
      const e = entry;
      e.unsub = onSnapshot(
        makeQuery(),
        (snap) => {
          e.data = snap.docs.map((d) => ({ ...(d.data() as object), id: d.id }));
          e.loading = false;
          e.error = null;
          e.subs.forEach((f) => f());
        },
        (err) => {
          e.error = err.message;
          e.loading = false;
          e.subs.forEach((f) => f());
        }
      );
    }
    const e = entry;
    if (e.timer) {
      clearTimeout(e.timer);
      e.timer = undefined;
    }
    const rerender = () => force((n) => n + 1);
    e.subs.add(rerender);
    e.refs++;
    rerender();
    return () => {
      e.subs.delete(rerender);
      e.refs--;
      if (e.refs <= 0) {
        if (e.timer) clearTimeout(e.timer);
        // Mantener la suscripción viva 60 s para cambios rápidos de pantalla
        e.timer = setTimeout(() => {
          e.timer = undefined;
          if (e.refs <= 0 && cache.get(key) === e) {
            e.unsub?.();
            cache.delete(key);
          }
        }, 60_000);
      }
    };
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [key]);

  const e = key ? cache.get(key) : undefined;
  return {
    data: (e?.data ?? []) as T[],
    loading: key ? e?.loading ?? true : false,
    error: e?.error ?? null,
  };
}
