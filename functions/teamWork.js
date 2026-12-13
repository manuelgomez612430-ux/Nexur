/**
 * Trabajo en equipo: tareas, pagos al personal, avisos dirigidos y actividad del negocio.
 *
 * Solo para dueños con plan PRO (PRO_15) o Empresarial (VIP_30) y con colaboradores. Quien trabaja
 * solo no ve nada de esto (los disparadores salen en seguida).
 *
 * Datos (solo los escribe este módulo con Admin SDK; las reglas solo dejan leer):
 *  - users/{dueño}/team_tasks/{id}      → tareas (asignadas a una persona o a un rol).
 *  - users/{dueño}/team_activity/{id}   → una línea por evento (lo ven el dueño y `team.activity`).
 *  - users/{dueño}/team_payroll/{uid}   → sueldo programado de cada miembro.
 *  - users/{dueño}/team_payments/{id}   → pagos registrados al personal (nunca se borran; se anulan).
 *  - team_timers/{id}                   → avisos programados (tarea que empieza, vence o día de pago).
 *
 * Quién recibe cada aviso: `pickRecipients` (pura). Nunca se avisa a quien hizo la acción.
 * Firestore, reloj, plan y envío se inyectan para probarlo sin emuladores (test/teamWork.test.js).
 */

const catalog = require("./teamCatalog");
const { getPlanQuotas } = require("./identityGovernance");

const PAID_TIERS = ["PRO_15", "VIP_30", "PRO", "BUSINESS", "PREMIUM", "VIP"];
const COLLABORATOR_LIMITS = Object.freeze({
  FREE: 0,
  BASIC: 0,
  PRO: 2,
  PRO_15: 2,
  BUSINESS: 5,
  VIP_30: 5,
  PREMIUM: 5,
  VIP: 15,
});
const OPEN_STATUSES = ["SUGGESTED", "SCHEDULED", "PENDING", "IN_PROGRESS"];
const TASK_STATUSES = [...OPEN_STATUSES, "DONE", "CANCELLED"];
const REPEATS = ["NONE", "DAILY", "WEEKLY"];
const FREQUENCIES = { WEEKLY: 7, BIWEEKLY: 15, MONTHLY: 30 };
const PAY_METHODS = ["EFECTIVO", "TRANSFERENCIA", "YAPE", "PLIN", "OTRO"];
const DAY_MS = 24 * 60 * 60 * 1000;
const ACTIVITY_TTL_MS = 90 * DAY_MS;
const MAX_AMOUNT = 1000000;

/**
 * Tipos de tarea. `role` = rol que la recibe si no se elige a nadie. `creators` = permisos que
 * pueden crearla además de los que coordinan (`team.tasks`); "*" = cualquier miembro activo.
 */
const TASK_KINDS = {
  GENERAL: { label: "Tarea", types: [], role: null, creators: [] },
  CLEANING: { label: "Limpieza", types: ["HOTEL"], role: "housekeeping", creators: ["hotel.frontdesk", "hotel.housekeeping"] },
  MAINTENANCE: { label: "Mantenimiento", types: ["HOTEL"], role: "maintenance", creators: ["*"] },
  RESTOCK: { label: "Reponer stock", types: ["PRODUCTS"], role: "stock", creators: ["products.sell"] },
  ORDER: { label: "Atender pedido", types: ["PRODUCTS"], role: "seller", creators: [] },
  COLLECTION: { label: "Cobrar", types: ["LOANS"], role: "collector", creators: [] },
  REPORT: { label: "Reporte", types: [], role: null, creators: ["*"] },
};

const BUSINESS_LABEL = { HOTEL: "Hotel", PRODUCTS: "Productos", LOANS: "Préstamos" };

class TeamWorkError extends Error {
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

function cleanText(raw, max) {
  return String(raw == null ? "" : raw).replace(/\s+/g, " ").trim().slice(0, max);
}

function cleanId(raw) {
  const s = String(raw == null ? "" : raw).trim();
  return /^[A-Za-z0-9_\-:.]{1,128}$/.test(s) ? s : "";
}

/** Monto positivo con hasta 2 decimales (en céntimos para no perder precisión). */
function cleanAmount(raw) {
  const n = Number(raw);
  if (!Number.isFinite(n) || n <= 0 || n > MAX_AMOUNT) return null;
  return Math.round(n * 100) / 100;
}

function cleanTime(raw) {
  const n = Number(raw);
  return Number.isFinite(n) && n > 0 ? Math.floor(n) : 0;
}

function formatMoney(amount) {
  return `S/ ${Number(amount || 0).toFixed(2)}`;
}

/** Siguiente fecha de pago según la frecuencia. Mensual = mismo día del mes siguiente. Pura. */
function advancePayDate(ms, frequency) {
  if (frequency === "MONTHLY") {
    const d = new Date(ms);
    const day = d.getUTCDate();
    d.setUTCDate(1);
    d.setUTCMonth(d.getUTCMonth() + 1);
    const last = new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + 1, 0)).getUTCDate();
    d.setUTCDate(Math.min(day, last));
    return d.getTime();
  }
  return ms + (FREQUENCIES[frequency] || 30) * DAY_MS;
}

/**
 * Quiénes reciben un aviso. Pura.
 * members: miembros del equipo (docs de users/{dueño}/team). Solo cuentan los ACTIVOS del negocio.
 * spec: {owner, roles, perms, uids, exclude}
 */
function pickRecipients(ownerUid, members, businessType, spec = {}) {
  const out = new Set();
  if (spec.owner) out.add(ownerUid);
  for (const m of members || []) {
    if (!m || m.status !== "ACTIVE" || !(m.businessTypes || []).includes(businessType)) continue;
    const role = (m.roles || {})[businessType];
    const perms = m.permissions || {};
    if ((spec.roles || []).includes(role) || (spec.perms || []).some((p) => perms[p] === true) || (spec.uids || []).includes(m.uid)) {
      out.add(m.uid);
    }
  }
  for (const uid of spec.uids || []) if (uid === ownerUid) out.add(uid);
  for (const ex of spec.exclude || []) out.delete(ex);
  return [...out].filter(Boolean);
}

/** Quiénes coordinan: dueño + `team.tasks`. */
const MANAGERS = { owner: true, perms: ["team.tasks"] };

/** Miembros que pueden atender una tarea asignada a un rol. Pura. */
function roleHolders(members, businessType, role) {
  return (members || [])
    .filter((m) => m.status === "ACTIVE" && (m.businessTypes || []).includes(businessType) && (m.roles || {})[businessType] === role)
    .map((m) => m.uid);
}

function getMaxCollaborators(tier) {
  return getPlanQuotas(tier).maxCollaborators;
}

function isPaidTier(tier) {
  return getMaxCollaborators(tier) > 0;
}

function createTeamWork({ db, now = () => Date.now(), planTierOf, send = async () => {}, serverTimestamp = () => now() }) {
  const users = () => db.collection("users");
  const ownerDoc = (ownerUid) => users().doc(ownerUid);
  const tasksCol = (ownerUid) => ownerDoc(ownerUid).collection("team_tasks");
  const activityCol = (ownerUid) => ownerDoc(ownerUid).collection("team_activity");
  const payrollCol = (ownerUid) => ownerDoc(ownerUid).collection("team_payroll");
  const paymentsCol = (ownerUid) => ownerDoc(ownerUid).collection("team_payments");
  const timersCol = () => db.collection("team_timers");

  function callerUid(auth) {
    if (!auth || !auth.uid) throw new TeamWorkError("permission-denied", "Inicia sesión para continuar.");
    if (auth.token?.firebase?.sign_in_provider === "anonymous") {
      throw new TeamWorkError("permission-denied", "Crea tu cuenta para usar el equipo.");
    }
    return auth.uid;
  }

  async function members(ownerUid) {
    const snap = await ownerDoc(ownerUid).collection("team").where("status", "==", "ACTIVE").get();
    return snap.docs.map((d) => ({ uid: d.id, ...(d.data() || {}) }));
  }

  async function ownerName(ownerUid) {
    try {
      const snap = await ownerDoc(ownerUid).get();
      const d = snap.exists ? snap.data() || {} : {};
      return cleanText(d.name || d.fullName || d.user_name || d.displayName || "", 60) || "Dueño";
    } catch (_) {
      return "Dueño";
    }
  }

  /** ¿Este dueño tiene el trabajo en equipo activo? (plan de pago + al menos un miembro activo). */
  async function isEnabled(ownerUid, businessType) {
    const team = await members(ownerUid);
    const inBusiness = team.filter((m) => !businessType || (m.businessTypes || []).includes(businessType));
    if (inBusiness.length === 0) return { enabled: false, members: team };
    const tier = await planTierOf(ownerUid);
    return { enabled: isPaidTier(tier), members: team, tier };
  }

  /**
   * Quién es el que llama dentro del negocio. Dueño: todo. Miembro: activo y del negocio.
   * Exige plan de pago del dueño.
   */
  async function contextFor(uid, ownerUid, businessType) {
    if (!cleanId(ownerUid)) throw new TeamWorkError("invalid-argument", "Negocio no válido.");
    if (!catalog.normalizeBusinessType(businessType)) throw new TeamWorkError("invalid-argument", "Elige el negocio (Hotel, Productos o Préstamos).");
    const team = await members(ownerUid);
    const tier = await planTierOf(ownerUid);
    if (!isPaidTier(tier)) {
      throw new TeamWorkError("failed-precondition", "Las tareas y pagos del equipo son del plan PRO o Empresarial.");
    }
    if (uid === ownerUid) {
      return { uid, isOwner: true, name: await ownerName(ownerUid), role: "owner", perms: null, members: team };
    }
    const me = team.find((m) => m.uid === uid);
    if (!me || !(me.businessTypes || []).includes(businessType)) {
      throw new TeamWorkError("permission-denied", "No trabajas en este negocio.");
    }
    return {
      uid,
      isOwner: false,
      name: cleanText(me.name, 60) || "Colaborador",
      role: (me.roles || {})[businessType] || "",
      perms: me.permissions || {},
      members: team,
    };
  }

  const can = (ctx, perm) => ctx.isOwner || ctx.perms?.[perm] === true;

  // ------------------------------------------------------------------ actividad y avisos

  function activityEntry(ownerUid, businessType, entry) {
    const at = now();
    return {
      ownerUid,
      businessType,
      type: entry.type,
      text: cleanText(entry.text, 200),
      actorUid: entry.actorUid || "",
      actorName: cleanText(entry.actorName, 60),
      refType: entry.refType || "",
      refId: entry.refId || "",
      amount: entry.amount == null ? null : entry.amount,
      at,
      expireAt: new Date(at + ACTIVITY_TTL_MS),
    };
  }

  /** Guarda la línea de actividad (id opcional para no repetir) y avisa a los destinatarios. */
  async function record(ownerUid, businessType, entry, recipients, push) {
    const ref = entry.id ? activityCol(ownerUid).doc(entry.id) : activityCol(ownerUid).doc();
    if (entry.id) {
      const prev = await ref.get();
      if (prev.exists) return { duplicate: true };
    }
    await ref.set(activityEntry(ownerUid, businessType, entry));
    if (push && recipients.length > 0) {
      try {
        await send(recipients, {
          type: "team_work",
          event: entry.type,
          title: cleanText(push.title, 80),
          message: cleanText(push.message, 200),
          ownerUid,
          businessType,
          refType: entry.refType || "",
          refId: entry.refId || "",
        });
      } catch (err) {
        console.warn("Aviso de equipo no enviado", { ownerUid, type: entry.type, error: err?.message });
      }
    }
    return { duplicate: false, recipients };
  }

  // ------------------------------------------------------------------ tareas

  function taskAudience(ownerUid, task, team) {
    const set = new Set([task.createdBy?.uid].filter(Boolean));
    if (task.assigneeUid) set.add(task.assigneeUid);
    else if (task.assigneeRole) roleHolders(team, task.businessType, task.assigneeRole).forEach((u) => set.add(u));
    set.delete(ownerUid);
    return [...set];
  }

  /** Destinatarios cuando la tarea se abre (asignada / empieza). */
  function assignedRecipients(ownerUid, task, team, actorUid) {
    if (task.assigneeUid) return pickRecipients(ownerUid, team, task.businessType, { uids: [task.assigneeUid], exclude: [actorUid] });
    if (task.assigneeRole) {
      const holders = roleHolders(team, task.businessType, task.assigneeRole);
      if (holders.length > 0) {
        // Limpieza: también se entera quien coordina (pedido de Manuel).
        const extra = task.kind === "CLEANING" ? MANAGERS : {};
        return pickRecipients(ownerUid, team, task.businessType, { ...extra, uids: holders, exclude: [actorUid] });
      }
    }
    // Nadie con ese rol: la tarea queda para quien coordina.
    return pickRecipients(ownerUid, team, task.businessType, { ...MANAGERS, exclude: [actorUid] });
  }

  function targetText(task) {
    return task.target?.label ? ` · ${task.target.label}` : "";
  }

  async function announceOpen(ownerUid, task, taskId, team, actor) {
    const who = task.assigneeName ? ` para ${task.assigneeName}` : "";
    await record(
      ownerUid,
      task.businessType,
      { type: "TASK_ASSIGNED", text: `${actor.name} asignó "${task.title}"${who}`, actorUid: actor.uid, actorName: actor.name, refType: "task", refId: taskId },
      assignedRecipients(ownerUid, task, team, actor.uid),
      { title: task.priority === "URGENT" ? "🔴 Tarea urgente" : "📋 Nueva tarea", message: `${task.title}${targetText(task)}` }
    );
  }

  async function addTimer(id, data) {
    await timersCol().doc(id).set({ ...data, createdAt: now() });
  }

  /**
   * Crea una tarea. data: {ownerUid, businessType, kind, title, notes?, assigneeUid?, assigneeRole?,
   * scheduledFor?, dueAt?, repeat?, priority?, target? {type, id, label}, source? ("NEXI"), suggested?}
   */
  async function createTask(auth, data = {}, opts = {}) {
    const uid = opts.system ? data.ownerUid : callerUid(auth);
    const ownerUid = cleanId(data.ownerUid);
    const businessType = catalog.normalizeBusinessType(data.businessType);
    const ctx = await contextFor(uid, ownerUid, businessType);
    const kind = TASK_KINDS[String(data.kind || "GENERAL").toUpperCase()] ? String(data.kind || "GENERAL").toUpperCase() : null;
    if (!kind) throw new TeamWorkError("invalid-argument", "Tipo de tarea no válido.");
    const kindDef = TASK_KINDS[kind];
    if (kindDef.types.length > 0 && !kindDef.types.includes(businessType)) {
      throw new TeamWorkError("invalid-argument", "Ese tipo de tarea no es de este negocio.");
    }
    const manager = can(ctx, "team.tasks");
    const allowedCreator = manager || kindDef.creators.includes("*") || kindDef.creators.some((p) => ctx.perms?.[p] === true);
    if (!allowedCreator) throw new TeamWorkError("permission-denied", "No tienes permiso para crear esta tarea.");

    const title = cleanText(data.title, 120) || kindDef.label;
    const notes = cleanText(data.notes, 500);
    let assigneeUid = cleanId(data.assigneeUid);
    let assigneeRole = cleanText(data.assigneeRole, 40);
    // Solo quien coordina elige a una persona; el resto deja la tarea al rol que corresponde.
    if (!manager) {
      assigneeUid = "";
      assigneeRole = kind === "REPORT" ? "" : kindDef.role || "";
    }
    if (assigneeUid) {
      const member = ctx.members.find((m) => m.uid === assigneeUid && (m.businessTypes || []).includes(businessType));
      if (!member) throw new TeamWorkError("invalid-argument", "Esa persona no trabaja en este negocio.");
      assigneeRole = "";
    } else if (assigneeRole) {
      if (!catalog.roleTemplate(businessType, assigneeRole)) throw new TeamWorkError("invalid-argument", "Ese rol no existe en este negocio.");
    } else if (kindDef.role && kind !== "REPORT") {
      assigneeRole = kindDef.role;
    }
    const assigneeName = assigneeUid ? cleanText(ctx.members.find((m) => m.uid === assigneeUid)?.name, 60) : "";

    const t = now();
    const scheduledFor = cleanTime(data.scheduledFor);
    const dueAt = cleanTime(data.dueAt);
    if (dueAt && dueAt < t - 60_000) throw new TeamWorkError("invalid-argument", "La fecha límite ya pasó.");
    const repeat = REPEATS.includes(String(data.repeat || "NONE").toUpperCase()) ? String(data.repeat || "NONE").toUpperCase() : "NONE";
    if (repeat !== "NONE" && !manager) throw new TeamWorkError("permission-denied", "Solo quien coordina puede programar tareas que se repiten.");
    const priority = String(data.priority || "").toUpperCase() === "URGENT" ? "URGENT" : "NORMAL";
    const target = data.target && typeof data.target === "object"
      ? { type: cleanText(data.target.type, 20), id: cleanId(data.target.id), label: cleanText(data.target.label, 80) }
      : null;
    const fromNexi = String(data.source || "").toUpperCase() === "NEXI";
    const suggested = data.suggested === true && fromNexi;
    let status = "PENDING";
    if (suggested) status = "SUGGESTED";
    else if (scheduledFor > t + 60_000) status = "SCHEDULED";

    const task = {
      ownerUid,
      businessType,
      kind,
      title,
      notes,
      assigneeUid,
      assigneeName,
      assigneeRole,
      status,
      open: true,
      priority,
      repeat,
      scheduledFor: scheduledFor || 0,
      dueAt: dueAt || 0,
      target: target && target.id ? target : null,
      targetKey: target && target.id ? `${target.type}:${target.id}` : "",
      source: fromNexi ? "NEXI" : opts.system ? "SYSTEM" : "MANUAL",
      createdBy: { uid: ctx.uid, name: ctx.name, kind: ctx.isOwner ? "OWNER" : manager ? "ADMIN" : "MEMBER" },
      createdAt: t,
      updatedAt: t,
      completedBy: null,
      completedAt: 0,
      note: "",
    };
    task.audience = taskAudience(ownerUid, task, ctx.members);
    const ref = opts.id ? tasksCol(ownerUid).doc(opts.id) : tasksCol(ownerUid).doc();
    await ref.set(task);
    if (status === "SCHEDULED") await addTimer(`task_start_${ownerUid}_${ref.id}`, { kind: "TASK_START", ownerUid, taskId: ref.id, at: scheduledFor });
    if (dueAt) await addTimer(`task_due_${ownerUid}_${ref.id}`, { kind: "TASK_DUE", ownerUid, taskId: ref.id, at: dueAt });
    // Quien hizo la acción no recibe aviso. Tarea automática sin saber quién: se excluye al dueño.
    const actor = opts.system ? { uid: opts.actorUid || ownerUid, name: opts.actorName || "Nexi" } : ctx;
    if (status === "PENDING") {
      await announceOpen(ownerUid, task, ref.id, ctx.members, actor);
    } else if (status === "SUGGESTED") {
      await record(
        ownerUid,
        businessType,
        { type: "TASK_SUGGESTED", text: `Nexi sugirió "${title}"`, actorUid: ctx.uid, actorName: "Nexi", refType: "task", refId: ref.id },
        pickRecipients(ownerUid, ctx.members, businessType, { ...MANAGERS, exclude: [ctx.uid] }),
        { title: "✨ Nexi sugiere una tarea", message: `${title}${targetText(task)}` }
      );
    }
    return { ok: true, taskId: ref.id, status };
  }

  /** Crea la siguiente vez de una tarea que se repite. */
  async function scheduleRepeat(ownerUid, task, team) {
    const step = task.repeat === "DAILY" ? DAY_MS : task.repeat === "WEEKLY" ? 7 * DAY_MS : 0;
    if (!step) return null;
    const base = Math.max(task.scheduledFor || task.createdAt || now(), now() - step);
    let next = base + step;
    while (next <= now()) next += step;
    const ref = tasksCol(ownerUid).doc();
    const copy = {
      ...task,
      status: "SCHEDULED",
      open: true,
      scheduledFor: next,
      dueAt: task.dueAt ? next + Math.max(0, task.dueAt - (task.scheduledFor || task.createdAt)) : 0,
      completedBy: null,
      completedAt: 0,
      note: "",
      createdAt: now(),
      updatedAt: now(),
      previousTaskId: task.id || "",
    };
    delete copy.id;
    copy.audience = taskAudience(ownerUid, copy, team);
    await ref.set(copy);
    await addTimer(`task_start_${ownerUid}_${ref.id}`, { kind: "TASK_START", ownerUid, taskId: ref.id, at: next });
    return ref.id;
  }

  async function runTx(fn) {
    if (typeof db.runTransaction === "function") return db.runTransaction(fn);
    // Respaldo solo para mocks sin transacciones.
    const tx = {
      get: (r) => r.get(),
      set: (r, d, o) => r.set(d, o),
      update: (r, d) => r.update(d),
      delete: (r) => r.delete(),
    };
    return fn(tx);
  }

  /**
   * Cambia una tarea. data: {ownerUid, taskId, action, assigneeUid?, assigneeRole?, note?}
   * action: TAKE | DONE | CANCEL | REOPEN | APPROVE | REASSIGN
   */
  async function updateTask(auth, data = {}, opts = {}) {
    const uid = opts.system ? data.ownerUid : callerUid(auth);
    const ownerUid = cleanId(data.ownerUid);
    const taskId = cleanId(data.taskId);
    if (!ownerUid || !taskId) throw new TeamWorkError("invalid-argument", "Tarea no válida.");
    const ref = tasksCol(ownerUid).doc(taskId);
    const initialSnap = await ref.get();
    if (!initialSnap.exists) throw new TeamWorkError("not-found", "Esa tarea ya no existe.");
    const initialTask = initialSnap.data() || {};
    const ctx = opts.system
      ? { uid: ownerUid, isOwner: true, name: cleanText(data.actorName, 60) || "Sistema", members: await members(ownerUid), perms: null }
      : await contextFor(uid, ownerUid, initialTask.businessType);
    const manager = can(ctx, "team.tasks");
    const action = String(data.action || "").toUpperCase();
    const note = cleanText(data.note, 300);

    const { task, next, patch } = await runTx(async (tx) => {
      const snap = await tx.get(ref);
      if (!snap.exists) throw new TeamWorkError("not-found", "Esa tarea ya no existe.");
      const curTask = { id: taskId, ...(snap.data() || {}) };
      const mine = curTask.assigneeUid === ctx.uid;
      const myRole = !curTask.assigneeUid && curTask.assigneeRole && curTask.assigneeRole === ctx.role;
      const t = now();
      const p = { updatedAt: t };

      switch (action) {
        case "TAKE": {
          if (!["PENDING", "IN_PROGRESS"].includes(curTask.status)) throw new TeamWorkError("failed-precondition", "Esta tarea ya no está pendiente.");
          if (!(mine || myRole || manager)) throw new TeamWorkError("permission-denied", "Esta tarea es de otra persona.");
          if (curTask.assigneeUid && !mine && !manager) throw new TeamWorkError("failed-precondition", "Otra persona ya tomó esta tarea.");
          Object.assign(p, { status: "IN_PROGRESS", assigneeUid: ctx.uid, assigneeName: ctx.name, assigneeRole: "" });
          break;
        }
        case "DONE": {
          if (!["PENDING", "IN_PROGRESS"].includes(curTask.status)) throw new TeamWorkError("failed-precondition", "Esta tarea ya no está abierta.");
          if (!(mine || myRole || manager)) throw new TeamWorkError("permission-denied", "Esta tarea es de otra persona.");
          Object.assign(p, { status: "DONE", open: false, completedBy: { uid: ctx.uid, name: ctx.name }, completedAt: t, note });
          if (!curTask.assigneeUid) Object.assign(p, { assigneeUid: ctx.uid, assigneeName: ctx.name });
          break;
        }
        case "CANCEL": {
          if (!curTask.open) throw new TeamWorkError("failed-precondition", "Esta tarea ya está cerrada.");
          if (!(manager || curTask.createdBy?.uid === ctx.uid)) throw new TeamWorkError("permission-denied", "Solo quien coordina o quien la creó puede cancelarla.");
          Object.assign(p, { status: "CANCELLED", open: false, note });
          break;
        }
        case "REOPEN": {
          if (curTask.status !== "DONE") throw new TeamWorkError("failed-precondition", "Solo se reabre una tarea hecha.");
          if (!manager) throw new TeamWorkError("permission-denied", "Solo quien coordina puede reabrir tareas.");
          Object.assign(p, { status: "PENDING", open: true, completedBy: null, completedAt: 0, note });
          break;
        }
        case "APPROVE": {
          if (curTask.status !== "SUGGESTED") throw new TeamWorkError("failed-precondition", "Esta sugerencia ya se atendió.");
          if (!manager) throw new TeamWorkError("permission-denied", "Solo quien coordina puede aprobar sugerencias.");
          p.status = curTask.scheduledFor > t + 60_000 ? "SCHEDULED" : "PENDING";
          break;
        }
        case "REASSIGN": {
          if (!curTask.open) throw new TeamWorkError("failed-precondition", "Esta tarea ya está cerrada.");
          if (!manager) throw new TeamWorkError("permission-denied", "Solo quien coordina puede delegar tareas.");
          const assigneeUid = cleanId(data.assigneeUid);
          const assigneeRole = cleanText(data.assigneeRole, 40);
          if (assigneeUid) {
            const m = ctx.members.find((x) => x.uid === assigneeUid && (x.businessTypes || []).includes(curTask.businessType));
            if (!m) throw new TeamWorkError("invalid-argument", "Esa persona no trabaja en este negocio.");
            Object.assign(p, { assigneeUid, assigneeName: cleanText(m.name, 60), assigneeRole: "" });
          } else if (assigneeRole && catalog.roleTemplate(curTask.businessType, assigneeRole)) {
            Object.assign(p, { assigneeUid: "", assigneeName: "", assigneeRole });
          } else {
            throw new TeamWorkError("invalid-argument", "Elige a una persona o un rol.");
          }
          if (curTask.status === "IN_PROGRESS") p.status = "PENDING";
          break;
        }
        default:
          throw new TeamWorkError("invalid-argument", "Acción no válida.");
      }

      const nextTask = { ...curTask, ...p };
      nextTask.audience = taskAudience(ownerUid, nextTask, ctx.members);
      p.audience = nextTask.audience;
      await tx.update(ref, p);
      return { task: curTask, next: nextTask, patch: p };
    });

    const bt = task.businessType;
    const actor = { uid: ctx.uid, name: ctx.name };
    if (action === "DONE") {
      await record(
        ownerUid,
        bt,
        { type: "TASK_DONE", text: `${ctx.name} completó "${task.title}"`, actorUid: ctx.uid, actorName: ctx.name, refType: "task", refId: taskId },
        pickRecipients(ownerUid, ctx.members, bt, { ...MANAGERS, uids: [task.createdBy?.uid].filter(Boolean), exclude: [ctx.uid] }),
        { title: "✅ Tarea completada", message: `${ctx.name}: ${task.title}${targetText(task)}${note ? ` · ${note}` : ""}` }
      );
      if (task.repeat && task.repeat !== "NONE") await scheduleRepeat(ownerUid, next, ctx.members);
      await timersCol().doc(`task_due_${ownerUid}_${taskId}`).delete().catch(() => {});
    } else if (action === "APPROVE" && patch.status === "PENDING") {
      await announceOpen(ownerUid, next, taskId, ctx.members, actor);
    } else if (action === "APPROVE" && patch.status === "SCHEDULED") {
      await addTimer(`task_start_${ownerUid}_${taskId}`, { kind: "TASK_START", ownerUid, taskId, at: task.scheduledFor });
    } else if (action === "REASSIGN" || action === "REOPEN") {
      if (next.status === "PENDING") await announceOpen(ownerUid, next, taskId, ctx.members, actor);
    } else if (action === "CANCEL") {
      const who = next.assigneeUid ? [next.assigneeUid] : roleHolders(ctx.members, bt, next.assigneeRole);
      await record(
        ownerUid,
        bt,
        { type: "TASK_CANCELLED", text: `${ctx.name} canceló "${task.title}"`, actorUid: ctx.uid, actorName: ctx.name, refType: "task", refId: taskId },
        task.status === "SCHEDULED" || task.status === "SUGGESTED" ? [] : pickRecipients(ownerUid, ctx.members, bt, { uids: who, exclude: [ctx.uid] }),
        { title: "Tarea cancelada", message: task.title }
      );
    }
    return { ok: true, taskId, status: next.status, completed: action === "DONE", task: { kind: task.kind, target: task.target || null } };
  }

  // ------------------------------------------------------------------ pagos al personal

  /**
   * Programa (o cambia) el sueldo de un miembro. data: {ownerUid, businessType, memberUid, amount,
   * frequency (WEEKLY|BIWEEKLY|MONTHLY), nextPayDate, concept?, active?}
   */
  async function setPayroll(auth, data = {}) {
    const uid = callerUid(auth);
    const ownerUid = cleanId(data.ownerUid);
    const businessType = catalog.normalizeBusinessType(data.businessType);
    const ctx = await contextFor(uid, ownerUid, businessType);
    if (!can(ctx, "team.payroll")) throw new TeamWorkError("permission-denied", "No tienes permiso para los pagos al personal.");
    const memberUid = cleanId(data.memberUid);
    const member = ctx.members.find((m) => m.uid === memberUid);
    if (!member) throw new TeamWorkError("invalid-argument", "Esa persona no está activa en tu equipo.");
    if (!ctx.isOwner && memberUid === ctx.uid) throw new TeamWorkError("permission-denied", "Tu propio sueldo lo programa el dueño.");
    const active = data.active !== false;
    const amount = cleanAmount(data.amount);
    if (active && amount == null) throw new TeamWorkError("invalid-argument", "Escribe un monto válido.");
    const frequency = String(data.frequency || "MONTHLY").toUpperCase();
    if (!FREQUENCIES[frequency]) throw new TeamWorkError("invalid-argument", "Frecuencia no válida.");
    const nextPayDate = cleanTime(data.nextPayDate);
    if (active && !nextPayDate) throw new TeamWorkError("invalid-argument", "Elige la fecha del próximo pago.");
    const profile = {
      ownerUid,
      memberUid,
      memberName: cleanText(member.name, 60) || "Colaborador",
      businessType,
      amount: amount || 0,
      frequency,
      nextPayDate: nextPayDate || 0,
      concept: cleanText(data.concept, 80) || "Sueldo",
      active,
      updatedAt: now(),
      updatedBy: ctx.uid,
    };
    await payrollCol(ownerUid).doc(memberUid).set(profile);
    const timerId = `payroll_${ownerUid}_${memberUid}`;
    if (active) await addTimer(timerId, { kind: "PAYROLL_DUE", ownerUid, memberUid, at: nextPayDate });
    else await timersCol().doc(timerId).delete().catch(() => {});
    await record(
      ownerUid,
      businessType,
      {
        type: "PAYROLL_SET",
        text: active ? `${ctx.name} programó ${profile.concept.toLowerCase()} de ${profile.memberName}` : `${ctx.name} pausó los pagos de ${profile.memberName}`,
        actorUid: ctx.uid,
        actorName: ctx.name,
        refType: "payroll",
        refId: memberUid,
      },
      [],
      null
    );
    return { ok: true, profile };
  }

  /**
   * Registra un pago al personal. data: {ownerUid, businessType, memberUid, amount, method, concept?,
   * periodLabel?, note?, paidAt?, clientId} (clientId evita duplicados si la app reintenta).
   */
  async function registerPayment(auth, data = {}) {
    const uid = callerUid(auth);
    const ownerUid = cleanId(data.ownerUid);
    const businessType = catalog.normalizeBusinessType(data.businessType);
    const ctx = await contextFor(uid, ownerUid, businessType);
    if (!can(ctx, "team.payroll")) throw new TeamWorkError("permission-denied", "No tienes permiso para los pagos al personal.");
    const memberUid = cleanId(data.memberUid);
    if (!ctx.isOwner && memberUid === ctx.uid) throw new TeamWorkError("permission-denied", "Un pago para ti lo registra el dueño.");
    const memberDoc = await ownerDoc(ownerUid).collection("team").doc(memberUid).get();
    if (!memberDoc.exists) throw new TeamWorkError("invalid-argument", "Esa persona no está en tu equipo.");
    const member = memberDoc.data() || {};
    const amount = cleanAmount(data.amount);
    if (amount == null) throw new TeamWorkError("invalid-argument", "Escribe un monto válido.");
    const method = PAY_METHODS.includes(String(data.method || "").toUpperCase()) ? String(data.method).toUpperCase() : "EFECTIVO";
    const t = now();
    const paidAt = cleanTime(data.paidAt) || t;
    if (paidAt > t + DAY_MS) throw new TeamWorkError("invalid-argument", "No se registran pagos con fecha futura.");
    const clientId = cleanId(data.clientId);
    const ref = clientId ? paymentsCol(ownerUid).doc(`p_${clientId}`) : paymentsCol(ownerUid).doc();
    const profileRef = payrollCol(ownerUid).doc(memberUid);
    const memberName = cleanText(member.name, 60) || "Colaborador";

    const txResult = await runTx(async (tx) => {
      if (clientId) {
        const prev = await tx.get(ref);
        if (prev.exists) return { duplicate: true };
      }
      const profileSnap = await tx.get(profileRef);
      const profile = profileSnap.exists ? profileSnap.data() || {} : null;
      let nextPayDate = 0;
      if (profile && profile.active && profile.nextPayDate && data.advanceSchedule !== false) {
        const windowMs = Math.floor((FREQUENCIES[profile.frequency] || 30) * DAY_MS / 2);
        if (paidAt >= profile.nextPayDate - windowMs) {
          nextPayDate = advancePayDate(profile.nextPayDate, profile.frequency);
          while (nextPayDate <= paidAt) nextPayDate = advancePayDate(nextPayDate, profile.frequency);
        }
      }
      const payment = {
        ownerUid,
        memberUid,
        memberName,
        businessType,
        amount,
        method,
        concept: cleanText(data.concept, 80) || profile?.concept || "Sueldo",
        periodLabel: cleanText(data.periodLabel, 60),
        note: cleanText(data.note, 300),
        paidAt,
        status: "PAID",
        registeredBy: { uid: ctx.uid, name: ctx.name },
        createdAt: t,
        scheduledFor: profile?.nextPayDate || 0,
      };
      await tx.set(ref, payment);
      if (nextPayDate) {
        await tx.update(profileRef, { nextPayDate, lastPaidAt: paidAt, updatedAt: t });
      }
      return { duplicate: false, payment, nextPayDate };
    });

    if (txResult.duplicate) {
      return { ok: true, paymentId: ref.id, duplicate: true };
    }
    const { payment, nextPayDate } = txResult;
    if (nextPayDate) {
      await addTimer(`payroll_${ownerUid}_${memberUid}`, { kind: "PAYROLL_DUE", ownerUid, memberUid, at: nextPayDate });
    }
    // Al miembro le llega su pago; al dueño y a quien maneja pagos, que se registró.
    await record(
      ownerUid,
      businessType,
      { type: "PAYROLL_PAID", text: `${ctx.name} registró ${formatMoney(amount)} a ${memberName} (${payment.concept})`, actorUid: ctx.uid, actorName: ctx.name, refType: "payment", refId: ref.id, amount },
      pickRecipients(ownerUid, ctx.members, businessType, { owner: true, perms: ["team.payroll"], exclude: [ctx.uid, memberUid] }),
      { title: "💵 Pago al personal registrado", message: `${memberName}: ${formatMoney(amount)} · ${payment.concept}` }
    );
    if (memberUid !== ctx.uid) {
      try {
        await send([memberUid], {
          type: "team_work",
          event: "PAYROLL_RECEIVED",
          title: "💵 Te registraron un pago",
          message: `${formatMoney(amount)} · ${payment.concept}${payment.periodLabel ? ` (${payment.periodLabel})` : ""}`,
          ownerUid,
          businessType,
          refType: "payment",
          refId: ref.id,
        });
      } catch (_) {}
    }
    return { ok: true, paymentId: ref.id, nextPayDate };
  }

  /** Anula un pago mal registrado (no se borra). Solo el dueño. data: {ownerUid, paymentId, reason} */
  async function voidPayment(auth, data = {}) {
    const uid = callerUid(auth);
    const ownerUid = cleanId(data.ownerUid);
    if (uid !== ownerUid) throw new TeamWorkError("permission-denied", "Solo el dueño puede anular pagos.");
    const ref = paymentsCol(ownerUid).doc(cleanId(data.paymentId) || "x");
    const snap = await ref.get();
    if (!snap.exists) throw new TeamWorkError("not-found", "Ese pago no existe.");
    const p = snap.data() || {};
    if (p.status === "VOID") return { ok: true, already: true };
    const reason = cleanText(data.reason, 200);
    if (reason.length < 3) throw new TeamWorkError("invalid-argument", "Escribe el motivo de la anulación.");
    await ref.update({ status: "VOID", voidReason: reason, voidedAt: now(), voidedBy: uid });
    const name = await ownerName(ownerUid);
    await record(
      ownerUid,
      p.businessType,
      { type: "PAYROLL_VOID", text: `${name} anuló el pago de ${formatMoney(p.amount)} a ${p.memberName}: ${reason}`, actorUid: uid, actorName: name, refType: "payment", refId: ref.id, amount: p.amount },
      [p.memberUid].filter((u) => u && u !== uid),
      { title: "Pago anulado", message: `${formatMoney(p.amount)} · ${reason}` }
    );
    return { ok: true };
  }

  // ------------------------------------------------------------------ programados

  /** Procesa los avisos que ya tocan. Llamada por la función programada. */
  async function runDue(limit = 200) {
    const t = now();
    const snap = await timersCol().where("at", "<=", t).limit(limit).get();
    const summary = { processed: 0, started: 0, dueReminders: 0, payrollReminders: 0 };
    for (const doc of snap.docs) {
      const timer = doc.data() || {};
      try {
        if (timer.kind === "TASK_START") {
          const ref = tasksCol(timer.ownerUid).doc(timer.taskId);
          const ts = await ref.get();
          const task = ts.exists ? { id: timer.taskId, ...(ts.data() || {}) } : null;
          if (task && task.status === "SCHEDULED") {
            const { enabled, members: team } = await isEnabled(timer.ownerUid, task.businessType);
            if (enabled) {
              await ref.update({ status: "PENDING", updatedAt: t, audience: taskAudience(timer.ownerUid, task, team) });
              await announceOpen(timer.ownerUid, { ...task, status: "PENDING" }, task.id, team, { uid: "", name: "Programada" });
              summary.started++;
            }
          }
        } else if (timer.kind === "TASK_DUE") {
          const ts = await tasksCol(timer.ownerUid).doc(timer.taskId).get();
          const task = ts.exists ? ts.data() || {} : null;
          if (task && task.open && task.status !== "SUGGESTED") {
            const team = await members(timer.ownerUid);
            const who = task.assigneeUid ? [task.assigneeUid] : roleHolders(team, task.businessType, task.assigneeRole);
            await record(
              timer.ownerUid,
              task.businessType,
              { type: "TASK_OVERDUE", text: `Venció "${task.title}" sin completarse`, actorUid: "", actorName: "Nexi", refType: "task", refId: timer.taskId },
              pickRecipients(timer.ownerUid, team, task.businessType, { ...MANAGERS, uids: who }),
              { title: "⏰ Tarea vencida", message: `${task.title}${targetText(task)}` }
            );
            summary.dueReminders++;
          }
        } else if (timer.kind === "PAYROLL_DUE") {
          const ps = await payrollCol(timer.ownerUid).doc(timer.memberUid).get();
          const p = ps.exists ? ps.data() || {} : null;
          if (p && p.active && p.nextPayDate === timer.at) {
            const team = await members(timer.ownerUid);
            await record(
              timer.ownerUid,
              p.businessType,
              { id: `payroll_due_${timer.memberUid}_${timer.at}`, type: "PAYROLL_DUE", text: `Hoy toca pagar a ${p.memberName}: ${formatMoney(p.amount)}`, actorName: "Nexi", refType: "payroll", refId: timer.memberUid, amount: p.amount },
              pickRecipients(timer.ownerUid, team, p.businessType, { owner: true, perms: ["team.payroll"], exclude: [timer.memberUid] }),
              { title: "💵 Día de pago", message: `${p.memberName}: ${formatMoney(p.amount)} · ${p.concept || "Sueldo"}` }
            );
            summary.payrollReminders++;
          }
        }
      } catch (err) {
        console.warn("Aviso programado con error", { id: doc.id, error: err?.message });
      }
      await timersCol().doc(doc.id).delete().catch(() => {});
      summary.processed++;
    }
    return summary;
  }

  // ------------------------------------------------------------------ eventos del negocio

  /**
   * Habitación cambió de estado (lo sincroniza la app). Si pasa a DIRTY se pide limpieza; si sale
   * de DIRTY se cierra la tarea abierta (limpia → hecha; vuelve a ocupada → cancelada).
   */
  async function onRoomStatusChanged(ownerUid, roomId, before, after) {
    const prev = String(before?.status || "");
    const next = String(after?.status || "");
    if (!after || prev === next) return { skipped: "same" };
    if (next !== "DIRTY" && prev !== "DIRTY") return { skipped: "not-cleaning" };
    const { enabled, members: team } = await isEnabled(ownerUid, "HOTEL");
    if (!enabled) return { skipped: "disabled" };
    const label = `Hab. ${cleanText(after.number, 20) || roomId}`;
    const openSnap = await tasksCol(ownerUid).where("targetKey", "==", `room:${roomId}`).where("open", "==", true).get();
    const openCleaning = openSnap.docs.filter((d) => (d.data() || {}).kind === "CLEANING");

    if (next === "DIRTY") {
      if (openCleaning.length > 0) return { skipped: "already-open" };
      const actorUid = cleanId(after.syncActorUid);
      const actor = actorUid && actorUid !== ownerUid ? team.find((m) => m.uid === actorUid) : null;
      const r = await createTask(
        null,
        {
          ownerUid,
          businessType: "HOTEL",
          kind: "CLEANING",
          title: `Limpiar ${label}`,
          assigneeRole: "housekeeping",
          priority: "NORMAL",
          target: { type: "room", id: roomId, label },
          source: "NEXI",
        },
        { system: true, actorUid: actor ? actor.uid : actorUid === ownerUid ? ownerUid : "", actorName: actor ? cleanText(actor.name, 60) : "Nexi" }
      );
      if (actor) await tasksCol(ownerUid).doc(r.taskId).update({ createdBy: { uid: actor.uid, name: cleanText(actor.name, 60), kind: "MEMBER" } });
      return { created: r.taskId };
    }
    // Sale de DIRTY.
    let closed = 0;
    for (const d of openCleaning) {
      const action = next === "FREE" ? "DONE" : "CANCEL";
      const actorUid = cleanId(after.syncActorUid);
      const actor = actorUid ? team.find((m) => m.uid === actorUid) : null;
      await updateTask(
        null,
        { ownerUid, taskId: d.id, action, actorName: actor ? actor.name : "Habitación actualizada", note: action === "DONE" ? "Marcada limpia en la habitación" : "La habitación volvió a ocuparse" },
        { system: true }
      );
      closed++;
    }
    return { closed };
  }

  /**
   * La tarea de limpieza se completó desde la lista: la habitación queda disponible si seguía sucia.
   */
  async function releaseCleanedRoom(ownerUid, roomId) {
    const ref = ownerDoc(ownerUid).collection("hotel_rooms").doc(roomId);
    const snap = await ref.get();
    if (!snap.exists || (snap.data() || {}).status !== "DIRTY") return { changed: false };
    const t = now();
    // syncServerAt: la sincronización por cambios de los teléfonos lo usa para bajar este cambio.
    await ref.update({ status: "FREE", lastCleaned: t, syncUpdatedAt: t, syncServerAt: serverTimestamp(), syncActorUid: "" });
    return { changed: true };
  }

  /**
   * Eventos de venta, pago, alquiler y pedido. kind: HOTEL_CHECKIN | HOTEL_PAYMENT | SALE |
   * LOAN_PAYMENT | ORDER. Avisa a los roles que corresponden (sin repetir por transacción).
   */
  async function onBusinessEvent(ownerUid, kind, doc, docId) {
    const map = {
      HOTEL_CHECKIN: { bt: "HOTEL", spec: { owner: true, perms: ["team.tasks"], roles: ["frontdesk"] }, title: "🛎️ Nuevo ingreso" },
      HOTEL_PAYMENT: { bt: "HOTEL", spec: { owner: true, perms: ["team.tasks", "cash"] }, title: "💰 Pago recibido" },
      SALE: { bt: "PRODUCTS", spec: { owner: true, perms: ["team.tasks", "cash", "history"] }, title: "🛒 Venta registrada" },
      LOAN_PAYMENT: { bt: "LOANS", spec: { owner: true, perms: ["team.tasks", "cash"] }, title: "💰 Cuota cobrada" },
      ORDER: { bt: "PRODUCTS", spec: { owner: true, perms: ["team.tasks"], roles: ["seller"] }, title: "📦 Pedido nuevo" },
    };
    const def = map[kind];
    if (!def || !doc) return { skipped: "unknown" };
    const { enabled, members: team } = await isEnabled(ownerUid, def.bt);
    if (!enabled) return { skipped: "disabled" };
    const actorUid = cleanId(doc.syncActorUid);
    const actor = actorUid ? team.find((m) => m.uid === actorUid) : null;
    const actorName = actorUid === ownerUid ? await ownerName(ownerUid) : actor ? cleanText(actor.name, 60) : "";
    const by = actorName ? ` · ${actorName}` : "";
    let text;
    let amount = null;
    let id = `${kind.toLowerCase()}_${docId}`;
    switch (kind) {
      case "HOTEL_CHECKIN":
        text = `Ingreso de ${cleanText(doc.guestName, 60) || "huésped"}${doc.roomNumber ? ` en Hab. ${doc.roomNumber}` : ""}`;
        break;
      case "HOTEL_PAYMENT":
        amount = Number(doc.amount) || 0;
        text = `Pago de ${formatMoney(amount)} en el hotel`;
        break;
      case "SALE":
        amount = Number(doc.total) || 0;
        // Varias líneas de una misma venta: un solo aviso.
        if (doc.transactionId) id = `sale_${cleanId(doc.transactionId) || docId}`;
        text = `Venta: ${cleanText(doc.nombreProducto, 60) || "productos"}${doc.transactionId ? "" : ` · ${formatMoney(amount)}`}`;
        break;
      case "LOAN_PAYMENT":
        amount = Number(doc.amount) || 0;
        text = `Cuota cobrada: ${formatMoney(amount)}`;
        break;
      case "ORDER":
        amount = Number(doc.total || doc.totalAmount) || 0;
        text = `Pedido nuevo de ${cleanText(doc.buyerName || doc.customerName, 60) || "un cliente"}${amount ? ` · ${formatMoney(amount)}` : ""}`;
        break;
      default:
        return { skipped: "unknown" };
    }
    // Sin saber quién lo hizo (versiones antiguas de la app), no se avisa al dueño: puede ser él.
    const spec = { ...def.spec, owner: def.spec.owner && (kind === "ORDER" || (actorUid && actorUid !== ownerUid)), exclude: [actorUid].filter(Boolean) };
    // Para SALE, el push en tiempo real (multi-dispositivo + colaboradores con caja/historial)
    // lo envía `notifySaleMultiDeviceAndTeam` con tipo "sale" y sonido `gm_notif_venta`.
    const sendPush = kind === "SALE" ? null : { title: def.title, message: `${text}${by}` };
    return record(
      ownerUid,
      def.bt,
      { id, type: kind, text: `${text}${by}`, actorUid, actorName, refType: kind.toLowerCase(), refId: docId, amount },
      pickRecipients(ownerUid, team, def.bt, spec),
      sendPush
    );
  }

  /**
   * Notificación de venta en tiempo real (canal `gomezmart_sales_s1` + sonido `gm_notif_venta`):
   * - Llega a todos los dispositivos con sesión iniciada en la cuenta del dueño (el dispositivo
   *   de origen ignora el eco mediante `originSyncDeviceId`).
   * - Llega a todos los colaboradores activos de PRODUCTS con permiso de caja (`cash`),
   *   historial (`history`) o coordinación (`team.tasks`).
   * - Deduplicada por `transactionId` para que una venta con varios ítems envíe un solo aviso.
   */
  async function notifySaleMultiDeviceAndTeam(ownerUid, doc, docId) {
    if (!ownerUid || !doc || doc.isDeleted === true) return { skipped: "invalid" };
    const txId = cleanId(doc.transactionId) || cleanId(docId);
    if (txId) {
      const dedupRef = ownerDoc(ownerUid).collection("sale_push_dedup").doc(txId);
      const prev = await dedupRef.get();
      if (prev.exists) return { duplicate: true };
      await dedupRef.set({ at: now(), expireAt: new Date(now() + 24 * 60 * 60 * 1000) });
    }

    const team = await members(ownerUid);
    const recipients = new Set([ownerUid]);
    for (const m of team) {
      const types = Array.isArray(m.businessTypes) ? m.businessTypes : [];
      if (types.length > 0 && !types.includes("PRODUCTS")) continue;
      const perms = m.permissions || {};
      if (perms.cash === true || perms.history === true || perms["team.tasks"] === true) {
        recipients.add(m.uid);
      }
    }

    const actorUid = cleanId(doc.syncActorUid);
    const actor = actorUid ? team.find((m) => m.uid === actorUid) : null;
    const actorName = actorUid === ownerUid ? await ownerName(ownerUid) : actor ? cleanText(actor.name, 60) : "";
    const by = actorName ? ` · ${actorName}` : "";

    const rawTotal = Number(doc.transactionTotal ?? doc.total) || 0;
    const currency = cleanText(doc.currencySymbol, 6) || "S/";
    const amountLabel = `${currency} ${rawTotal.toFixed(2)}`;
    const itemCount = Number(doc.transactionItemCount) || 0;
    const itemLabel = itemCount > 1
      ? `${itemCount} productos`
      : cleanText(doc.nombreProducto, 60) || "Venta";

    let businessName = cleanText(doc.saleBusinessName, 60);
    if (!businessName) {
      try {
        const snap = await ownerDoc(ownerUid).get();
        const d = snap.exists ? snap.data() || {} : {};
        businessName = cleanText(d.businessName || d.business_name || d.storeName || "", 60) || "GoMezMart";
      } catch (_) {
        businessName = "GoMezMart";
      }
    }

    const uids = [...recipients];
    await send(uids, {
      type: "sale",
      title: businessName,
      message: `${amountLabel} (${itemLabel}${by})`,
      total: amountLabel,
      transactionId: txId,
      originSyncDeviceId: cleanText(doc.syncDeviceId, 80),
      actorUid,
      ownerUid,
    });
    return { sent: uids.length, recipients: uids };
  }

  return {
    isEnabled,
    createTask,
    updateTask,
    setPayroll,
    registerPayment,
    voidPayment,
    runDue,
    onRoomStatusChanged,
    releaseCleanedRoom,
    onBusinessEvent,
    notifySaleMultiDeviceAndTeam,
  };
}

module.exports = {
  TeamWorkError,
  TASK_KINDS,
  TASK_STATUSES,
  OPEN_STATUSES,
  FREQUENCIES,
  PAY_METHODS,
  PAID_TIERS,
  COLLABORATOR_LIMITS,
  BUSINESS_LABEL,
  pickRecipients,
  roleHolders,
  advancePayDate,
  cleanAmount,
  getMaxCollaborators,
  isPaidTier,
  createTeamWork,
};
