"use strict";

/**
 * Métricas de uso de Nexi. La app manda una vez cada tanto los contadores del día
 * (respuestas con IA, respuestas locales gratis, acciones hechas, créditos cobrados).
 * Se guardan como valores absolutos por usuario y día (nexi_usage/{uid}_{día}), así un
 * reintento no duplica nada: se queda el mayor de cada contador.
 */

const COUNTERS = Object.freeze(["aiQueries", "localAnswers", "actionsDone", "actionsUndone", "paidTasks"]);
const MAX_PER_DAY = 5000;

function sanitizeDay(raw) {
  const s = String(raw || "").trim();
  return /^\d{4}-\d{2}-\d{2}$/.test(s) ? s : null;
}

function sanitizeCounters(raw) {
  const src = raw && typeof raw === "object" ? raw : {};
  const out = {};
  for (const k of COUNTERS) {
    const n = Math.floor(Number(src[k]));
    out[k] = Number.isFinite(n) ? Math.min(Math.max(n, 0), MAX_PER_DAY) : 0;
  }
  return out;
}

function sanitizeActionTypes(raw) {
  const src = raw && typeof raw === "object" ? raw : {};
  const out = {};
  let count = 0;
  for (const [k, v] of Object.entries(src)) {
    if (count >= 40) break;
    if (!/^[A-Z_]{3,40}$/.test(k)) continue;
    const n = Math.floor(Number(v));
    if (!Number.isFinite(n) || n <= 0) continue;
    out[k] = Math.min(n, MAX_PER_DAY);
    count++;
  }
  return out;
}

/** Une lo guardado con lo nuevo quedándose con el mayor (idempotente ante reintentos). */
function mergeMax(saved, incoming) {
  const out = { ...(saved || {}) };
  for (const [k, v] of Object.entries(incoming || {})) {
    out[k] = Math.max(Number(out[k]) || 0, v);
  }
  return out;
}

/** Suma de varios días/usuarios para el panel. Pura. */
function summarize(docs) {
  const totals = Object.fromEntries(COUNTERS.map((k) => [k, 0]));
  const byType = {};
  const byDay = {};
  const users = new Set();
  for (const d of docs) {
    if (!d) continue;
    if (d.uid) users.add(d.uid);
    const day = d.day || "?";
    byDay[day] = byDay[day] || Object.fromEntries(COUNTERS.map((k) => [k, 0]));
    for (const k of COUNTERS) {
      const n = Number(d[k]) || 0;
      totals[k] += n;
      byDay[day][k] += n;
    }
    for (const [t, n] of Object.entries(d.actionTypes || {})) byType[t] = (byType[t] || 0) + (Number(n) || 0);
  }
  const topActions = Object.entries(byType).sort((a, b) => b[1] - a[1]).slice(0, 15).map(([type, count]) => ({ type, count }));
  return { activeUsers: users.size, totals, byDay, topActions };
}

function createNexiUsage({ db, now = () => Date.now() }) {
  async function report(uid, data) {
    const day = sanitizeDay(data?.day);
    if (!day) return { ok: false, code: "INVALID_DAY" };
    const counters = sanitizeCounters(data?.counters);
    const actionTypes = sanitizeActionTypes(data?.actionTypes);
    const ref = db.collection("nexi_usage").doc(`${uid}_${day}`);
    await db.runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      const saved = snap.exists ? snap.data() || {} : {};
      const merged = mergeMax(Object.fromEntries(COUNTERS.map((k) => [k, saved[k] || 0])), counters);
      tx.set(ref, {
        uid,
        day,
        ...merged,
        actionTypes: mergeMax(saved.actionTypes, actionTypes),
        plan: String(data?.plan || saved.plan || "").slice(0, 20),
        businessType: String(data?.businessType || saved.businessType || "").slice(0, 20),
        updatedAt: now(),
      }, { merge: true });
    });
    return { ok: true };
  }

  async function adminSummary(days) {
    const n = Math.min(Math.max(Math.floor(Number(days)) || 7, 1), 60);
    const since = new Date(now() - (n - 1) * 86400000).toISOString().slice(0, 10);
    const snap = await db.collection("nexi_usage").where("day", ">=", since).limit(5000).get();
    return { days: n, since, ...summarize(snap.docs.map((d) => d.data())) };
  }

  return { report, adminSummary };
}

module.exports = { createNexiUsage, sanitizeCounters, sanitizeActionTypes, sanitizeDay, mergeMax, summarize, COUNTERS };
