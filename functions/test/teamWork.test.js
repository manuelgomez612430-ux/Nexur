// Ejecutar: node --test functions/test/teamWork.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const catalog = require("../teamCatalog");
const { createTeamWork, pickRecipients, advancePayDate, cleanAmount, getMaxCollaborators, isPaidTier, TeamWorkError } = require("../teamWork");

/** Firestore mínimo en memoria: docs anidados, where (==, <=), limit, update, delete. */
function fakeDb() {
  const store = new Map();
  let auto = 0;
  const clone = (d) => JSON.parse(JSON.stringify(d));
  const snap = (p) => {
    const data = store.get(p);
    return { id: p.split("/").pop(), exists: data !== undefined, data: () => (data === undefined ? undefined : clone(data)) };
  };
  const query = (colPath, filters = [], max = Infinity) => ({
    where: (field, op, value) => query(colPath, [...filters, { field, op, value }], max),
    limit: (n) => query(colPath, filters, n),
    get: async () => {
      const docs = [];
      for (const key of store.keys()) {
        const rest = key.slice(colPath.length + 1);
        if (!key.startsWith(colPath + "/") || rest.includes("/")) continue;
        const d = store.get(key);
        const ok = filters.every(({ field, op, value }) =>
          op === "==" ? d[field] === value : op === "<=" ? d[field] <= value : op === "in" ? value.includes(d[field]) : false
        );
        if (ok && docs.length < max) docs.push(snap(key));
      }
      return { docs, size: docs.length, empty: docs.length === 0 };
    },
  });
  const ref = (p) => ({
    path: p,
    id: p.split("/").pop(),
    get: async () => snap(p),
    set: async (d) => store.set(p, clone(d)),
    update: async (d) => {
      if (!store.has(p)) throw new Error("NOT_FOUND " + p);
      store.set(p, { ...store.get(p), ...clone(d) });
    },
    delete: async () => store.delete(p),
    collection: (c) => collection(`${p}/${c}`),
  });
  const collection = (c) => ({ ...query(c), doc: (id) => ref(`${c}/${id || `auto${++auto}`}`) });
  return {
    store,
    collection,
    async runTransaction(fn) {
      const pending = [];
      const tx = {
        get: async (r) => snap(r.path),
        set: (r, d) => pending.push(() => store.set(r.path, clone(d))),
        update: (r, d) => pending.push(() => {
          if (!store.has(r.path)) throw new Error("NOT_FOUND " + r.path);
          store.set(r.path, { ...store.get(r.path), ...clone(d) });
        }),
        delete: (r) => pending.push(() => store.delete(r.path)),
      };
      const result = await fn(tx);
      pending.forEach((w) => w());
      return result;
    },
    read: (p) => store.get(p),
    put: (p, d) => store.set(p, clone(d)),
  };
}

const OWNER = "ownerUid0001";
const ADMIN = "adminUid0002";
const MAID = "maidUid00003";
const DESK = "deskUid00004";
const FIN = "finUid000005";
const T0 = Date.parse("2026-12-05T12:00:00Z");
const auth = (uid) => ({ uid, token: { firebase: { sign_in_provider: "password" } } });

function member(uid, role, name, type = "HOTEL", status = "ACTIVE") {
  return {
    uid,
    name,
    status,
    businessTypes: [type],
    roles: { [type]: role },
    permissions: catalog.permissionsForRole(type, role),
  };
}

function setup({ tier = "PRO_15", team = true } = {}) {
  const db = fakeDb();
  let clock = T0;
  const sent = [];
  db.put(`users/${OWNER}`, { name: "Manuel" });
  db.put(`users/${OWNER}/hotel_rooms/r5`, { number: "5", status: "OCCUPIED" });
  if (team) {
    db.put(`users/${OWNER}/team/${ADMIN}`, member(ADMIN, "admin", "Ana"));
    db.put(`users/${OWNER}/team/${MAID}`, member(MAID, "housekeeping", "Rosa"));
    db.put(`users/${OWNER}/team/${DESK}`, member(DESK, "frontdesk", "Luis"));
    db.put(`users/${OWNER}/team/${FIN}`, member(FIN, "finance", "Fina"));
  }
  const work = createTeamWork({
    db,
    now: () => clock,
    planTierOf: async () => tier,
    send: async (uids, data) => sent.push({ uids: [...uids].sort(), data }),
  });
  return { db, work, sent, tick: (ms) => (clock += ms), now: () => clock };
}

const tasksOf = (db) => [...db.store.entries()].filter(([k]) => k.startsWith(`users/${OWNER}/team_tasks/`));

test("pickRecipients: solo activos del negocio, sin el que actúa", () => {
  const team = [member(ADMIN, "admin", "Ana"), member(MAID, "housekeeping", "Rosa"), { ...member(DESK, "frontdesk", "Luis"), status: "SUSPENDED" }, member(FIN, "finance", "F", "LOANS")];
  assert.deepEqual(pickRecipients(OWNER, team, "HOTEL", { owner: true, perms: ["team.tasks"], exclude: [ADMIN] }), [OWNER]);
  assert.deepEqual(pickRecipients(OWNER, team, "HOTEL", { roles: ["housekeeping", "frontdesk"] }), [MAID]);
});

test("catálogo: Administración coordina, Finanzas paga, Limpieza no", () => {
  assert.equal(catalog.permissionsForRole("HOTEL", "admin")["team.tasks"], true);
  assert.equal(catalog.permissionsForRole("PRODUCTS", "admin")["team.activity"], true);
  assert.equal(catalog.permissionsForRole("LOANS", "finance")["team.payroll"], true);
  assert.equal(catalog.permissionsForRole("HOTEL", "admin")["team.payroll"], undefined);
  assert.equal(catalog.permissionsForRole("HOTEL", "housekeeping")["team.tasks"], undefined);
});

test("sin plan de pago no se crean tareas", async () => {
  const { work } = setup({ tier: "FREE" });
  await assert.rejects(
    work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "x" }),
    (e) => e instanceof TeamWorkError && e.code === "failed-precondition"
  );
});

test("dueño delega a una persona: le llega solo a ella", async () => {
  const { db, work, sent } = setup();
  const r = await work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "Revisar toallas", assigneeUid: DESK });
  assert.equal(r.status, "PENDING");
  const task = db.read(`users/${OWNER}/team_tasks/${r.taskId}`);
  assert.equal(task.assigneeName, "Luis");
  assert.deepEqual(task.audience, [DESK]);
  assert.deepEqual(sent.at(-1).uids, [DESK]);
  assert.equal(sent.at(-1).data.type, "team_work");
});

test("Limpieza no puede delegar ni crear tareas generales", async () => {
  const { work } = setup();
  await assert.rejects(
    work.createTask(auth(MAID), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "x" }),
    (e) => e.code === "permission-denied"
  );
});

test("cualquier miembro reporta: va al dueño y a quien coordina", async () => {
  const { work, sent } = setup();
  await work.createTask(auth(MAID), { ownerUid: OWNER, businessType: "HOTEL", kind: "REPORT", title: "Falta jabón", assigneeUid: DESK });
  assert.deepEqual(sent.at(-1).uids, [ADMIN, OWNER].sort());
});

test("tarea de un rol: la toma uno, la completa y avisa a quien la creó y a quien coordina", async () => {
  const { db, work, sent } = setup();
  const r = await work.createTask(auth(ADMIN), { ownerUid: OWNER, businessType: "HOTEL", kind: "CLEANING", title: "Limpiar 5" });
  let t = db.read(`users/${OWNER}/team_tasks/${r.taskId}`);
  assert.equal(t.assigneeRole, "housekeeping");
  assert.deepEqual(t.audience.sort(), [ADMIN, MAID].sort());
  // Limpieza + coordinación (sin quien la creó)
  assert.deepEqual(sent.at(-1).uids, [MAID, OWNER].sort());
  await assert.rejects(work.updateTask(auth(DESK), { ownerUid: OWNER, taskId: r.taskId, action: "DONE" }), (e) => e.code === "permission-denied");
  await work.updateTask(auth(MAID), { ownerUid: OWNER, taskId: r.taskId, action: "TAKE" });
  t = db.read(`users/${OWNER}/team_tasks/${r.taskId}`);
  assert.equal(t.status, "IN_PROGRESS");
  assert.equal(t.assigneeUid, MAID);
  const done = await work.updateTask(auth(MAID), { ownerUid: OWNER, taskId: r.taskId, action: "DONE", note: "Lista" });
  assert.equal(done.completed, true);
  t = db.read(`users/${OWNER}/team_tasks/${r.taskId}`);
  assert.equal(t.status, "DONE");
  assert.equal(t.open, false);
  assert.deepEqual(sent.at(-1).uids, [ADMIN, OWNER].sort());
  const acts = [...db.store.entries()].filter(([k]) => k.includes("/team_activity/")).map(([, v]) => v.type);
  assert.ok(acts.includes("TASK_DONE"));
});

test("programada: queda SCHEDULED y el reloj la abre", async () => {
  const { db, work, sent, tick } = setup();
  const r = await work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "Inventario", assigneeUid: ADMIN, scheduledFor: T0 + 3600_000 });
  assert.equal(r.status, "SCHEDULED");
  assert.equal(sent.length, 0);
  tick(3600_000);
  const s = await work.runDue();
  assert.equal(s.started, 1);
  assert.equal(db.read(`users/${OWNER}/team_tasks/${r.taskId}`).status, "PENDING");
  assert.deepEqual(sent.at(-1).uids, [ADMIN]);
});

test("repetida diaria: al completarla se programa la siguiente", async () => {
  const { db, work } = setup();
  const r = await work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "Ronda", assigneeUid: DESK, repeat: "DAILY" });
  await work.updateTask(auth(DESK), { ownerUid: OWNER, taskId: r.taskId, action: "DONE" });
  const scheduled = tasksOf(db).filter(([, v]) => v.status === "SCHEDULED");
  assert.equal(scheduled.length, 1);
  assert.ok(scheduled[0][1].scheduledFor > T0);
});

test("sugerencia de Nexi: sin aviso al personal hasta que se aprueba", async () => {
  const { db, work, sent } = setup();
  const r = await work.createTask(auth(ADMIN), { ownerUid: OWNER, businessType: "HOTEL", kind: "CLEANING", title: "Limpiar 7", source: "NEXI", suggested: true });
  assert.equal(r.status, "SUGGESTED");
  assert.deepEqual(sent.at(-1).uids, [OWNER]);
  await assert.rejects(work.updateTask(auth(MAID), { ownerUid: OWNER, taskId: r.taskId, action: "APPROVE" }), (e) => e.code === "permission-denied");
  await work.updateTask(auth(OWNER), { ownerUid: OWNER, taskId: r.taskId, action: "APPROVE" });
  assert.equal(db.read(`users/${OWNER}/team_tasks/${r.taskId}`).status, "PENDING");
  assert.ok(sent.at(-1).uids.includes(MAID));
});

test("habitación pasa a DIRTY: se pide limpieza una vez; al quedar FREE se cierra", async () => {
  const { db, work, sent } = setup();
  const r1 = await work.onRoomStatusChanged(OWNER, "r5", { status: "OCCUPIED" }, { status: "DIRTY", number: "5", syncActorUid: DESK });
  assert.ok(r1.created);
  const t = db.read(`users/${OWNER}/team_tasks/${r1.created}`);
  assert.equal(t.kind, "CLEANING");
  assert.equal(t.createdBy.uid, DESK);
  assert.deepEqual(sent.at(-1).uids, [ADMIN, MAID, OWNER].sort());
  const r2 = await work.onRoomStatusChanged(OWNER, "r5", { status: "OCCUPIED" }, { status: "DIRTY", number: "5" });
  assert.equal(r2.skipped, "already-open");
  const r3 = await work.onRoomStatusChanged(OWNER, "r5", { status: "DIRTY" }, { status: "FREE", number: "5", syncActorUid: MAID });
  assert.equal(r3.closed, 1);
  assert.equal(db.read(`users/${OWNER}/team_tasks/${r1.created}`).status, "DONE");
});

test("habitación vuelve a ocupada (salida anulada): la limpieza se cancela", async () => {
  const { db, work } = setup();
  const r1 = await work.onRoomStatusChanged(OWNER, "r5", { status: "OCCUPIED" }, { status: "DIRTY", number: "5" });
  await work.onRoomStatusChanged(OWNER, "r5", { status: "DIRTY" }, { status: "OCCUPIED", number: "5" });
  assert.equal(db.read(`users/${OWNER}/team_tasks/${r1.created}`).status, "CANCELLED");
});

test("quien trabaja solo: la habitación sucia no crea nada", async () => {
  const { db, work } = setup({ team: false });
  const r = await work.onRoomStatusChanged(OWNER, "r5", { status: "OCCUPIED" }, { status: "DIRTY", number: "5" });
  assert.equal(r.skipped, "disabled");
  assert.equal(tasksOf(db).length, 0);
});

test("limpieza completada libera la habitación si seguía sucia", async () => {
  const { db, work } = setup();
  db.put(`users/${OWNER}/hotel_rooms/r5`, { number: "5", status: "DIRTY" });
  assert.equal((await work.releaseCleanedRoom(OWNER, "r5")).changed, true);
  assert.equal(db.read(`users/${OWNER}/hotel_rooms/r5`).status, "FREE");
  assert.equal((await work.releaseCleanedRoom(OWNER, "r5")).changed, false);
});

test("pagos al personal: solo dueño o Finanzas; nadie se paga a sí mismo", async () => {
  const { work } = setup();
  await assert.rejects(
    work.setPayroll(auth(ADMIN), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: 1200, frequency: "MONTHLY", nextPayDate: T0 }),
    (e) => e.code === "permission-denied"
  );
  await assert.rejects(
    work.registerPayment(auth(FIN), { ownerUid: OWNER, businessType: "HOTEL", memberUid: FIN, amount: 50 }),
    (e) => e.code === "permission-denied"
  );
  await assert.rejects(
    work.registerPayment(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: -5 }),
    (e) => e.code === "invalid-argument"
  );
});

test("pago programado: recordatorio el día, registro avanza la fecha y avisa al miembro", async () => {
  const { db, work, sent, tick } = setup();
  const payDay = T0 + 2 * 24 * 3600_000;
  await work.setPayroll(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: 1200, frequency: "MONTHLY", nextPayDate: payDay, concept: "Sueldo" });
  tick(2 * 24 * 3600_000);
  const s = await work.runDue();
  assert.equal(s.payrollReminders, 1);
  assert.deepEqual(sent.at(-1).uids, [FIN, OWNER].sort());
  const r = await work.registerPayment(auth(FIN), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: 1200, method: "yape", clientId: "abc123" });
  assert.equal(r.nextPayDate, advancePayDate(payDay, "MONTHLY"));
  const p = db.read(`users/${OWNER}/team_payments/${r.paymentId}`);
  assert.equal(p.method, "YAPE");
  assert.equal(p.registeredBy.uid, FIN);
  assert.equal(db.read(`users/${OWNER}/team_payroll/${MAID}`).nextPayDate, r.nextPayDate);
  // Al dueño (no a Finanzas, que lo hizo) y a Rosa por separado
  assert.ok(sent.some((x) => x.uids.length === 1 && x.uids[0] === MAID && x.data.event === "PAYROLL_RECEIVED"));
  assert.ok(sent.some((x) => x.data.event === "PAYROLL_PAID" && x.uids.join() === OWNER));
  // Reintento con el mismo clientId: no duplica
  const again = await work.registerPayment(auth(FIN), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: 1200, clientId: "abc123" });
  assert.equal(again.duplicate, true);
});

test("anular pago: solo el dueño y con motivo", async () => {
  const { db, work } = setup();
  const r = await work.registerPayment(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", memberUid: MAID, amount: 100 });
  await assert.rejects(work.voidPayment(auth(FIN), { ownerUid: OWNER, paymentId: r.paymentId, reason: "error" }), (e) => e.code === "permission-denied");
  await work.voidPayment(auth(OWNER), { ownerUid: OWNER, paymentId: r.paymentId, reason: "Monto equivocado" });
  assert.equal(db.read(`users/${OWNER}/team_payments/${r.paymentId}`).status, "VOID");
});

test("eventos: pago del hotel avisa a dueño y coordinación sin el que cobró; sin repetir", async () => {
  const { work, sent } = setup();
  await work.onBusinessEvent(OWNER, "HOTEL_PAYMENT", { amount: 150, syncActorUid: DESK }, "pay1");
  assert.deepEqual(sent.at(-1).uids, [ADMIN, FIN, OWNER].sort());
  // Sin saber quién lo hizo: no se avisa al dueño
  await work.onBusinessEvent(OWNER, "HOTEL_PAYMENT", { amount: 80 }, "pay2");
  assert.deepEqual(sent.at(-1).uids, [ADMIN, FIN].sort());
  // El mismo pago dos veces (reintento del disparador): un solo aviso
  const before = sent.length;
  await work.onBusinessEvent(OWNER, "HOTEL_PAYMENT", { amount: 80 }, "pay2");
  assert.equal(sent.length, before);
});

test("eventos: venta multi-dispositivo avisa al dueño y colaboradores con caja o historial sin repetir por transacción", async () => {
  const { work, db, sent } = setup();
  // Colaborador con solo permiso de historial en PRODUCTS
  await db.collection("users").doc(OWNER).collection("team").doc("hist_col").set({
    status: "ACTIVE",
    name: "Lucía",
    businessTypes: ["PRODUCTS"],
    permissions: { history: true },
  });
  // Colaborador de almacén sin caja ni historial: no recibe aviso de venta
  await db.collection("users").doc(OWNER).collection("team").doc("stock_col").set({
    status: "ACTIVE",
    name: "Pedro",
    businessTypes: ["PRODUCTS"],
    permissions: { "products.catalog": true },
  });

  const res1 = await work.notifySaleMultiDeviceAndTeam(
    OWNER,
    {
      transactionId: "tx_sale_1",
      nombreProducto: "Colonia Kalos",
      total: 70,
      transactionTotal: 85,
      transactionItemCount: 2,
      saleBusinessName: "Mi Tienda",
      currencySymbol: "S/",
      syncActorUid: OWNER,
      syncDeviceId: "dev-origin-1",
    },
    "sale_line_1"
  );
  assert.equal(res1.sent >= 2, true);
  const last = sent.at(-1);
  assert.equal(last.data.type, "sale");
  assert.equal(last.data.originSyncDeviceId, "dev-origin-1");
  assert.equal(last.data.title, "Mi Tienda");
  assert.ok(last.data.message.includes("S/ 85.00"));
  assert.ok(last.uids.includes(OWNER));
  assert.ok(last.uids.includes("hist_col"));
  assert.ok(!last.uids.includes("stock_col"));

  // Segunda línea de la misma transacción: deduplicada
  const beforeCount = sent.length;
  const res2 = await work.notifySaleMultiDeviceAndTeam(
    OWNER,
    { transactionId: "tx_sale_1", nombreProducto: "Correa", total: 15, syncDeviceId: "dev-origin-1" },
    "sale_line_2"
  );
  assert.equal(res2.duplicate, true);
  assert.equal(sent.length, beforeCount);
});

test("advancePayDate y cleanAmount", () => {
  assert.equal(new Date(advancePayDate(Date.UTC(2026, 0, 31), "MONTHLY")).toISOString().slice(0, 10), "2026-02-28");
  assert.equal(advancePayDate(0, "WEEKLY"), 7 * 86400000);
  assert.equal(cleanAmount("12.345"), 12.35);
  assert.equal(cleanAmount(0), null);
});

test("5 planes: límites de colaboradores (0/0/2/5/15) y acceso a teamWork con retrocompatibilidad legacy", async () => {
  assert.equal(getMaxCollaborators("FREE"), 0);
  assert.equal(getMaxCollaborators("BASIC"), 0);
  assert.equal(getMaxCollaborators("PRO"), 2);
  assert.equal(getMaxCollaborators("PRO_15"), 2);
  assert.equal(getMaxCollaborators("BUSINESS"), 5);
  assert.equal(getMaxCollaborators("VIP_30"), 5);
  assert.equal(getMaxCollaborators("PREMIUM"), 5);
  assert.equal(getMaxCollaborators("VIP"), 15);

  assert.equal(isPaidTier("FREE"), false);
  assert.equal(isPaidTier("BASIC"), false);
  assert.equal(isPaidTier("PRO"), true);
  assert.equal(isPaidTier("PRO_15"), true);
  assert.equal(isPaidTier("BUSINESS"), true);
  assert.equal(isPaidTier("VIP_30"), true);
  assert.equal(isPaidTier("VIP"), true);

  // BASIC (0 colaboradores) no habilita tareas de equipo
  const basic = setup({ tier: "BASIC" });
  await assert.rejects(
    basic.work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: "x" }),
    (e) => e instanceof TeamWorkError && e.code === "failed-precondition"
  );

  // PRO, BUSINESS y VIP sí habilitan tareas de equipo
  for (const tier of ["PRO", "BUSINESS", "VIP"]) {
    const env = setup({ tier });
    const r = await env.work.createTask(auth(OWNER), { ownerUid: OWNER, businessType: "HOTEL", kind: "GENERAL", title: `Tarea ${tier}`, assigneeUid: DESK });
    assert.equal(r.ok, true);
  }
});
