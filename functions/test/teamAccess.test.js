// Ejecutar: node --test functions/test/teamAccess.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("fs");
const path = require("path");
const catalog = require("../teamCatalog");
const {
  TeamError,
  normalizeCode,
  hashCode,
  generateCode,
  CODE_ALPHABET,
  createTeamAccess,
  syncStoresClaim,
  MAX_FAILED_ATTEMPTS,
  cleanLogoUrl,
} = require("../teamAccess");

/** Firestore mínimo en memoria: docs anidados, where ==/in, transacciones con get(ref|query). */
function fakeDb() {
  const store = new Map();
  let auto = 0;
  const snap = (p) => {
    const data = store.get(p);
    return { id: p.split("/").pop(), exists: data !== undefined, data: () => (data === undefined ? undefined : JSON.parse(JSON.stringify(data))) };
  };
  const write = (p, d, merge) => {
    const prev = store.get(p);
    store.set(p, merge && prev ? { ...prev, ...d } : JSON.parse(JSON.stringify(d)));
  };
  const query = (colPath, filters = []) => ({
    _query: true,
    where: (field, op, value) => query(colPath, [...filters, { field, op, value }]),
    get: async () => {
      const docs = [];
      for (const key of store.keys()) {
        const rest = key.slice(colPath.length + 1);
        if (!key.startsWith(colPath + "/") || rest.includes("/")) continue;
        const d = store.get(key);
        const ok = filters.every(({ field, op, value }) => (op === "==" ? d[field] === value : op === "in" ? value.includes(d[field]) : false));
        if (ok) docs.push(snap(key));
      }
      return { docs, size: docs.length, empty: docs.length === 0 };
    },
  });
  const ref = (p) => ({
    path: p,
    id: p.split("/").pop(),
    get: async () => snap(p),
    set: async (d, o) => write(p, d, o && o.merge),
    update: async (d) => { if (!store.has(p)) throw new Error("NOT_FOUND " + p); write(p, d, true); },
    collection: (c) => collection(`${p}/${c}`),
  });
  const collection = (c) => ({
    ...query(c),
    doc: (id) => ref(`${c}/${id || `auto${++auto}`}`),
  });
  return {
    store,
    collection,
    async runTransaction(fn) {
      const pending = [];
      const tx = {
        get: async (r) => (r._query ? r.get() : snap(r.path)),
        set: (r, d, o) => pending.push(() => write(r.path, d, o && o.merge)),
        update: (r, d) => pending.push(() => {
          if (!store.has(r.path)) throw new Error("NOT_FOUND " + r.path);
          write(r.path, d, true);
        }),
        delete: (r) => pending.push(() => store.delete(r.path)),
      };
      const result = await fn(tx);
      pending.forEach((w) => w());
      return result;
    },
    read: (p) => store.get(p),
  };
}

const OWNER = "ownerUid0001";
const COLLAB = "collabUid002";
const OTHER = "otherUid0003";
const T0 = Date.parse("2026-12-05T12:00:00Z");
const authOf = (uid, extra = {}) => ({ uid, token: { firebase: { sign_in_provider: "password" }, email: `${uid}@x.com`, email_verified: true, ...extra } });

/** Bytes deterministas para códigos distintos en cada llamada. */
function seqBytes() {
  let n = 0;
  return (len) => Buffer.from(Array.from({ length: len }, () => (n++ * 7) % 248));
}

function setup() {
  const db = fakeDb();
  let clock = T0;
  db.store.set(`users/${OWNER}/settings/HOTEL`, { business_name: "Hotel Sol", business_logo_url: "https://x/logo.png" });
  db.store.set(`users/${COLLAB}`, { name: "Ana Recepción" });
  const team = createTeamAccess({ db, now: () => clock, randomBytes: seqBytes() });
  return { db, team, advance: (ms) => { clock += ms; } };
}

async function rejectsCode(promise, code) {
  await assert.rejects(promise, (e) => e instanceof TeamError && e.code === code);
}

// --------------------------------------------------------------- catálogo

test("catálogo: los roles solo usan permisos existentes y que aplican a su negocio", () => {
  for (const [type, roles] of Object.entries(catalog.ROLES)) {
    for (const [key, r] of Object.entries(roles)) {
      for (const p of r.permissions) {
        assert.ok(catalog.permissionAppliesTo(p, [type]), `${type}.${key} usa ${p}`);
      }
    }
    assert.ok(roles[catalog.DEFAULT_ROLE[type]], `rol por defecto de ${type}`);
  }
});

test("catálogo: sanitize descarta claves desconocidas, de otro negocio y valores no true", () => {
  const out = catalog.sanitizePermissions(
    { "hotel.frontdesk": true, "loans.collect": true, cash: "yes", metrics: true, can_view_cash: true, "__proto__": true },
    ["HOTEL"]
  );
  assert.deepEqual(out, { "hotel.frontdesk": true, metrics: true });
});

test("catálogo: cada colección protegida aparece en las reglas con su permiso", () => {
  const rules = fs.readFileSync(path.join(__dirname, "..", "..", "firestore.moderation.rules"), "utf8");
  for (const [key, p] of Object.entries(catalog.PERMISSIONS)) {
    for (const col of p.collections) {
      const block = rules.split(`match /${col}/`)[1];
      assert.ok(block, `falta match /${col}/ en las reglas`);
      const firstRuleBlock = block.slice(0, 900);
      assert.ok(firstRuleBlock.includes(`'${key}'`), `las reglas de ${col} no exigen '${key}'`);
    }
  }
});

// --------------------------------------------------------------- códigos

test("código: 8 caracteres del alfabeto sin ambiguos; normaliza guiones y minúsculas", () => {
  const code = generateCode();
  assert.equal(code.length, 8);
  assert.ok([...code].every((c) => CODE_ALPHABET.includes(c)));
  assert.equal(normalizeCode(" hx7k-29ab "), "HX7K29AB");
  assert.equal(hashCode("hx7k-29ab"), hashCode("HX7K29AB"));
});

test("invitar: crea el código con los permisos del rol y no guarda el código en claro", async () => {
  const { db, team } = setup();
  const inv = await team.createInvite(authOf(OWNER), { businessType: "hotel", role: "housekeeping" });
  assert.match(inv.code, /^[A-Z0-9]{4}-[A-Z0-9]{4}$/);
  const stored = db.read(`team_invites/${inv.inviteId}`);
  assert.equal(stored.ownerUid, OWNER);
  assert.deepEqual(stored.permissions, { "hotel.housekeeping": true, "hotel.maintenance": true });
  assert.ok(!JSON.stringify(stored).includes(normalizeCode(inv.code)));
  assert.equal(stored.expiresAt, T0 + 48 * 3600 * 1000);
});

test("invitar: invitado anónimo, negocio o rol inválidos se rechazan", async () => {
  const { team } = setup();
  await rejectsCode(team.createInvite({ uid: OWNER, token: { firebase: { sign_in_provider: "anonymous" } } }, { businessType: "HOTEL" }), "permission-denied");
  await rejectsCode(team.createInvite(authOf(OWNER), { businessType: "GYM" }), "invalid-argument");
  await rejectsCode(team.createInvite(authOf(OWNER), { businessType: "HOTEL", role: "seller" }), "invalid-argument");
});

// --------------------------------------------------------------- aceptar

test("aceptar: el colaborador queda ACTIVO con espejo, el código se gasta y queda registro", async () => {
  const { db, team } = setup();
  const inv = await team.createInvite(authOf(OWNER), { businessType: "HOTEL", role: "frontdesk" });
  const res = await team.acceptInvite(authOf(COLLAB), { code: inv.code.toLowerCase() });
  assert.equal(res.ownerUid, OWNER);
  assert.equal(res.businessName, "Hotel Sol");
  const member = db.read(`users/${OWNER}/team/${COLLAB}`);
  assert.equal(member.status, "ACTIVE");
  assert.equal(member.name, "Ana Recepción");
  assert.deepEqual(member.businessTypes, ["HOTEL"]);
  assert.equal(member.permissions["hotel.frontdesk"], true);
  assert.equal(member.permissions.cash, undefined);
  const mirror = db.read(`users/${COLLAB}/memberships/${OWNER}`);
  assert.equal(mirror.status, "ACTIVE");
  assert.equal(mirror.businesses.HOTEL.name, "Hotel Sol");
  assert.equal(db.read(`team_invites/${inv.inviteId}`).status, "USED");
  const logs = [...db.store.keys()].filter((k) => k.startsWith(`users/${OWNER}/team_log/`)).map((k) => db.read(k).action);
  assert.deepEqual(logs.sort(), ["INVITE_CREATED", "MEMBER_JOINED"]);
  // un solo uso
  await rejectsCode(team.acceptInvite(authOf(OTHER), { code: inv.code }), "failed-precondition");
});

test("aceptar: vencido, anulado, propio o con otro correo se rechaza", async () => {
  const { team, advance } = setup();
  const a = await team.createInvite(authOf(OWNER), { businessType: "HOTEL" });
  await rejectsCode(team.acceptInvite(authOf(OWNER), { code: a.code }), "failed-precondition");
  const b = await team.createInvite(authOf(OWNER), { businessType: "HOTEL" });
  await team.revokeInvite(authOf(OWNER), { inviteId: b.inviteId });
  await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: b.code }), "failed-precondition");
  const c = await team.createInvite(authOf(OWNER), { businessType: "HOTEL", email: "ana@x.com" });
  await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: c.code }), "permission-denied");
  await rejectsCode(team.acceptInvite(authOf(COLLAB, { email: "ana@x.com", email_verified: false }), { code: c.code }), "permission-denied");
  await team.acceptInvite(authOf(COLLAB, { email: "Ana@X.com", email_verified: true }), { code: c.code });
  advance(49 * 3600 * 1000);
  await rejectsCode(team.acceptInvite(authOf(OTHER), { code: a.code }), "failed-precondition");
});

test("aceptar: tras 10 códigos incorrectos (incluidos anulados/correo distinto) en una hora se bloquea, luego se libera", async () => {
  const { team, advance } = setup();
  const inv = await team.createInvite(authOf(OWNER), { businessType: "HOTEL" });
  const rev = await team.createInvite(authOf(OWNER), { businessType: "HOTEL" });
  await team.revokeInvite(authOf(OWNER), { inviteId: rev.inviteId });
  const bound = await team.createInvite(authOf(OWNER), { businessType: "HOTEL", email: "alguien@x.com" });

  // 8 códigos inexistentes + 1 anulado + 1 de otro correo = 10 intentos fallidos.
  for (let i = 0; i < MAX_FAILED_ATTEMPTS - 2; i++) {
    await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: "ZZZZ-ZZZZ" }), "not-found");
  }
  await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: rev.code }), "failed-precondition");
  await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: bound.code }), "permission-denied");
  await rejectsCode(team.acceptInvite(authOf(COLLAB), { code: inv.code }), "resource-exhausted");
  advance(61 * 60 * 1000);
  const ok = await team.acceptInvite(authOf(COLLAB), { code: inv.code });
  assert.equal(ok.ownerUid, OWNER);
});

test("aceptar un segundo negocio del mismo dueño suma permisos sin perder los del primero", async () => {
  const { db, team } = setup();
  const h = await team.createInvite(authOf(OWNER), { businessType: "HOTEL", role: "housekeeping" });
  await team.acceptInvite(authOf(COLLAB), { code: h.code });
  const p = await team.createInvite(authOf(OWNER), { businessType: "PRODUCTS", role: "seller" });
  await team.acceptInvite(authOf(COLLAB), { code: p.code });
  const m = db.read(`users/${OWNER}/team/${COLLAB}`);
  assert.deepEqual(m.businessTypes, ["HOTEL", "PRODUCTS"]);
  assert.deepEqual(m.roles, { HOTEL: "housekeeping", PRODUCTS: "seller" });
  assert.equal(m.permissions["hotel.housekeeping"], true);
  assert.equal(m.permissions["products.sell"], true);
});

// --------------------------------------------------------------- cambiar, suspender, quitar

async function joined() {
  const ctx = setup();
  const inv = await ctx.team.createInvite(authOf(OWNER), { businessType: "HOTEL", role: "frontdesk" });
  await ctx.team.acceptInvite(authOf(COLLAB), { code: inv.code });
  return ctx;
}

test("dueño ajusta permisos (solo del catálogo) y suspende; el espejo lo refleja", async () => {
  const { db, team } = await joined();
  await team.updateMember(authOf(OWNER), { memberUid: COLLAB, permissions: { "hotel.guests": true, cash: true, "loans.collect": true } });
  assert.deepEqual(db.read(`users/${OWNER}/team/${COLLAB}`).permissions, { "hotel.guests": true, cash: true });
  await team.updateMember(authOf(OWNER), { memberUid: COLLAB, status: "suspended" });
  assert.equal(db.read(`users/${OWNER}/team/${COLLAB}`).status, "SUSPENDED");
  assert.equal(db.read(`users/${COLLAB}/memberships/${OWNER}`).status, "SUSPENDED");
  await team.updateMember(authOf(OWNER), { memberUid: COLLAB, role: "admin" });
  const m = db.read(`users/${OWNER}/team/${COLLAB}`);
  assert.equal(m.roles.HOTEL, "admin");
  assert.equal(m.permissions["hotel.map"], true);
  assert.equal(m.status, "SUSPENDED");
});

test("un colaborador no puede cambiar ni quitar a otros, ni cambiarse a sí mismo", async () => {
  const { db, team } = await joined();
  // COLLAB intenta cambiarse: busca en SU propio equipo → no existe
  await rejectsCode(team.updateMember(authOf(COLLAB), { memberUid: COLLAB, permissions: { cash: true } }), "invalid-argument");
  await rejectsCode(team.updateMember(authOf(OTHER), { memberUid: COLLAB, permissions: { cash: true } }), "not-found");
  await team.removeMember(authOf(OTHER), { memberUid: COLLAB }); // quita de SU equipo (vacío): no toca el del dueño
  assert.ok(db.read(`users/${OWNER}/team/${COLLAB}`));
});

test("quitar: el dueño quita y el miembro puede salirse; se borran equipo y espejo", async () => {
  const { db, team } = await joined();
  await team.removeMember(authOf(OWNER), { memberUid: COLLAB });
  assert.equal(db.read(`users/${OWNER}/team/${COLLAB}`), undefined);
  assert.equal(db.read(`users/${COLLAB}/memberships/${OWNER}`), undefined);

  const again = await joined();
  await again.team.removeMember(authOf(COLLAB), { ownerUid: OWNER });
  assert.equal(again.db.read(`users/${OWNER}/team/${COLLAB}`), undefined);
});

test("quitar un solo negocio conserva el otro y recorta sus permisos", async () => {
  const { db, team } = await joined();
  const p = await team.createInvite(authOf(OWNER), { businessType: "PRODUCTS", role: "seller" });
  await team.acceptInvite(authOf(COLLAB), { code: p.code });
  await team.removeMember(authOf(OWNER), { memberUid: COLLAB, businessType: "HOTEL" });
  const m = db.read(`users/${OWNER}/team/${COLLAB}`);
  assert.deepEqual(m.businessTypes, ["PRODUCTS"]);
  assert.equal(m.permissions["hotel.frontdesk"], undefined);
  assert.equal(m.permissions["products.sell"], true);
  assert.equal(db.read(`users/${COLLAB}/memberships/${OWNER}`).businesses.HOTEL, undefined);
});

// --------------------------------------------------------------- claim de Supabase

test("claim stores: solo miembros ACTIVOS con permiso de catálogo/habitaciones y revoca tokens al suspender", async () => {
  const { db, team } = await joined(); // frontdesk (sin hotel.rooms.edit ni products.catalog)
  const claims = {};
  const revokedUids = [];
  const auth = {
    getUser: async (uid) => ({ uid, customClaims: claims[uid] || { role: "authenticated" } }),
    setCustomUserClaims: async (uid, c) => { claims[uid] = c; },
    revokeRefreshTokens: async (uid) => { revokedUids.push(uid); },
  };
  // Recepción/limpieza NO recibe claim stores.
  await syncStoresClaim({ auth, db, memberUid: COLLAB });
  assert.equal(claims[COLLAB]?.stores, undefined);

  // Al subir a admin (tiene hotel.rooms.edit) SÍ recibe claim stores.
  await team.updateMember(authOf(OWNER), { memberUid: COLLAB, role: "admin" });
  await syncStoresClaim({ auth, db, memberUid: COLLAB });
  assert.deepEqual(claims[COLLAB].stores, [OWNER]);
  assert.deepEqual(revokedUids, []);

  // Al suspender pierde el claim stores y se revocan sus refresh tokens.
  await team.updateMember(authOf(OWNER), { memberUid: COLLAB, status: "SUSPENDED" });
  const r = await syncStoresClaim({ auth, db, memberUid: COLLAB });
  assert.equal(claims[COLLAB].stores, undefined);
  assert.equal(claims[COLLAB].role, "authenticated");
  assert.equal(r.revoked, true);
  assert.deepEqual(revokedUids, [COLLAB]);
});

test("cleanLogoUrl deja el logo completo o nada", () => {
  assert.equal(cleanLogoUrl("https://x.supabase.co/a/logo.jpg"), "https://x.supabase.co/a/logo.jpg");
  assert.equal(cleanLogoUrl("data:image/jpeg;base64,/9j/4AAQ"), "data:image/jpeg;base64,/9j/4AAQ");
  assert.equal(cleanLogoUrl("data:image/jpeg;base64," + "A".repeat(200000)), "");
  assert.equal(cleanLogoUrl("data:text/html;base64,PHNjcmlwdD4="), "");
  assert.equal(cleanLogoUrl(""), "");
  assert.equal(cleanLogoUrl(null), "");
  assert.equal(cleanLogoUrl("javascript:alert(1)"), "");
  assert.equal(cleanLogoUrl("https://" + "a".repeat(2100)), "");
});

test("refrescar: el miembro recibe el logo completo actual y no toca espejos ajenos", async () => {
  const { db, team } = setup();
  const inv = await team.createInvite(authOf(OWNER), { businessType: "HOTEL", role: "frontdesk" });
  await team.acceptInvite(authOf(COLLAB), { code: inv.code });
  // Espejo viejo con el logo recortado, y el dueño ahora tiene su logo en base64.
  const logo = "data:image/jpeg;base64," + "QUJD".repeat(2000);
  db.store.set(`users/${OWNER}/settings/HOTEL`, { business_name: "Hotel Sol 2", business_logo_url: logo });
  const ms = db.read(`users/${COLLAB}/memberships/${OWNER}`);
  db.store.set(`users/${COLLAB}/memberships/${OWNER}`, { ...ms, businesses: { HOTEL: { name: "Hotel Sol", logoUrl: logo.slice(0, 500) }, LOANS: { name: "x", logoUrl: "" } } });
  const out = await team.refreshMyBusinesses(authOf(COLLAB));
  assert.equal(out.updated, 1);
  const after = db.read(`users/${COLLAB}/memberships/${OWNER}`);
  assert.equal(after.businesses.HOTEL.logoUrl, logo);
  assert.equal(after.businesses.HOTEL.name, "Hotel Sol 2");
  assert.equal(after.businesses.LOANS, undefined);
  assert.equal(after.status, "ACTIVE");
  assert.equal((await team.refreshMyBusinesses(authOf(COLLAB))).updated, 0);
  assert.equal((await team.refreshMyBusinesses(authOf(OTHER))).updated, 0);
});
