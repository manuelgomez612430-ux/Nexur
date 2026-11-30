import { useEffect, useRef } from "react";
import type { Order } from "../lib/types";

declare global {
  interface Window {
    nexurDesktop?: { notify: (title: string, body: string) => Promise<void>; isDesktop: boolean };
  }
}

/** Notificación de Windows + sonido cuando entra un pedido nuevo. */
export function useNewOrderAlerts(orders: Order[], loading: boolean, onNew?: () => void) {
  const known = useRef<Set<string> | null>(null);

  useEffect(() => {
    if (loading) return;
    const pendingIds = orders.filter((o) => o.status === "PENDING").map((o) => o.id);
    if (known.current === null) {
      known.current = new Set(pendingIds);
      return;
    }
    let fresh = false;
    for (const o of orders) {
      if (o.status === "PENDING" && !known.current.has(o.id)) {
        fresh = true;
        const body = `${o.buyerName || "Un cliente"} pidió ${o.items?.length ?? 0} producto(s)`;
        if (window.nexurDesktop) window.nexurDesktop.notify("¡Nuevo Pedido! 🛵", body);
        else if ("Notification" in window && Notification.permission === "granted") new Notification("¡Nuevo Pedido! 🛵", { body });
      }
    }
    if (fresh) { beep(); onNew?.(); }
    known.current = new Set(pendingIds);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [orders, loading]);
}

export function beep(kind: "order" | "ok" = "order") {
  try {
    const ctx = new AudioContext();
    const notes = kind === "ok" ? [880] : [784, 1046];
    notes.forEach((f, i) => {
      const t = i * 0.18;
      const o = ctx.createOscillator();
      const g = ctx.createGain();
      o.frequency.value = f;
      g.gain.setValueAtTime(0.18, ctx.currentTime + t);
      g.gain.exponentialRampToValueAtTime(0.001, ctx.currentTime + t + 0.25);
      o.connect(g).connect(ctx.destination);
      o.start(ctx.currentTime + t);
      o.stop(ctx.currentTime + t + 0.3);
    });
  } catch { /* sin audio */ }
}
