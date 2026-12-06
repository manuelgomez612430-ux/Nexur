/**
 * Equipo (colaboradores) por cuenta, no por correo.
 *
 * Datos (solo los escribe este módulo con Admin SDK; las reglas prohíben escribirlos desde la app):
 *  - users/{dueño}/team/{uidMiembro}        → miembro: estado, negocios, rol por negocio y permisos.
 *  - users/{uidMiembro}/memberships/{dueño} → espejo para que el miembro vea sus negocios.
 *  - users/{dueño}/team_log/{id}            → registro de cada acción (lo lee solo el dueño).
 *  - team_invites/{sha256(código)}          → invitación de un solo uso; el código nunca se guarda.
 *  - team_invite_attempts/{uid}             → límite de intentos fallidos al escribir códigos.
 *
 * Flujo: el dueño crea un código (48 h, un solo uso) → el colaborador lo escribe o escanea →
 * queda como miembro ACTIVO con los permisos del rol. El dueño puede ajustar permisos,
 * suspender, reactivar o quitar; el miembro puede salirse.
 *
 * Firestore, reloj y azar se inyectan para probarlo sin emuladores (test/teamAccess.test.js).
 */

const crypto = require("crypto");
const catalog = require("./teamCatalog");

const CODE_ALPHABET = "ABCDEFGHJKMNPQRSTUVWXYZ23456789"; // sin 0/O, 1/I/L
const CODE_LENGTH = 8;
const INVITE_TTL_MS = 48 * 60 * 60 * 1000;
const MAX_OPEN_INVITES = 20;
const MAX_MEMBERS = 50;
const MAX_FAILED_ATTEMPTS = 10;
const ATTEMPT_WINDOW_MS = 60 * 60 * 1000;
const MEMBER_STATUSES = ["ACTIVE", "SUSPENDED"];
/** Permisos que habilitan subir/editar fotos de catálogo o habitaciones del dueño en Supabase Storage. */
const STORAGE_WRITE_PERMISSIONS = ["products.catalog", "hotel.rooms.edit"];

class TeamError extends Error {
  /** code: invalid-argument | permission-denied | not-found | failed-precondition | resource-exhausted */
  constructor(code, message) {
    super(message);
    this.code = code;
  }
}

function normalizeCode(raw) {
  return String(raw || "").toUpperCase().replace(/[^A-Z0-9]/g, "");
}

function formatCode(code) {
  return `${code.slice(0, 4)}-${code.slice(4)}`;
}

function hashCode(code) {
  return crypto.createHash("sha256").update(`team-invite:${normalizeCode(code)}`).digest("hex");
}

function normalizeEmail(raw) {
  return String(raw || "").trim().toLowerCase();
}

function isValidEmail(email) {
  return /^[^\s@]+@[^\s@]+\.[^\s@]+$/.test(email) && email.length <= 254;
}

function cleanText(raw, max) {
  return String(raw || "").replace(/\s+/g, " ").trim().slice(0, max);
}

/**
 * Logo del negocio, completo o nada: una URL http(s), o una imagen guardada como data:image (base64)
 * de hasta MAX_DATA_LOGO caracteres. Antes se recortaba a 500 y el logo en base64 quedaba roto
 * (se veía en blanco); si no cabe, se devuelve "" y la app pone el logo por defecto del sistema.
 */
const MAX_DATA_LOGO = 150000;
function cleanLogoUrl(raw) {
  const url = String(raw || "").trim();
  if (/^https?:\/\/\S+$/i.test(url)) return url.length <= 2000 ? url : "";
  if (/^data:image\/(png|jpe?g|webp|gif);base64,[A-Za-z0-9+/]+={0,2}$/i.test(url)) {
    return url.length <= MAX_DATA_LOGO ? url : "";
  }
  return "";
}

/** Código aleatorio uniforme (rechazo de bytes para no sesgar). */
function generateCode(randomBytes = crypto.randomBytes) {
  const n = CODE_ALPHABET.length;
  const limit = 256 - (256 % n);
  let out = "";
  while (out.length < CODE_LENGTH) {
    for (const b of randomBytes(CODE_LENGTH * 2)) {
      if (b < limit && out.length < CODE_LENGTH) out += CODE_ALPHABET[b % n];
    }
  }
  return out;
}

/** Identidad del que llama, desde request.auth de una función callable. */
function callerFrom(auth) {
  if (!auth || !auth.uid) throw new TeamError("permission-denied", "Inicia sesión para continuar.");
  const token = auth.token || {};
  const provider = token.firebase?.sign_in_provider || "";
  if (provider === "anonymous") {
    throw new TeamError("permission-denied", "Crea tu cuenta para usar el equipo.");
  }
  return {
    uid: auth.uid,
    email: normalizeEmail(token.email),
    emailVerified: token.email_verified === true,
    name: cleanText(token.name, 80),
  };
}

/** Permisos combinados de un miembro con varios negocios: une los de cada rol/ajuste. */
function mergePermissions(...maps) {
  const out = {};
  for (const m of maps) for (const [k, v] of Object.entries(m || {})) if (v === true) out[k] = true;
  return out;
}

/** Quita los permisos que ya no aplican a ningún negocio del miembro. */
function prunePermissions(perms, businessTypes) {
  return catalog.sanitizePermissions(perms, businessTypes);
}

function createTeamAccess({ db, now = () => Date.now(), randomBytes = crypto.randomBytes, serverTimestamp = () => now() }) {
  const users = () => db.collection("users");
  const teamRef = (ownerUid, memberUid) => users().doc(ownerUid).collection("team").doc(memberUid);
  const membershipRef = (memberUid, ownerUid) => users().doc(memberUid).collection("memberships").doc(ownerUid);
  const inviteRef = (hash) => db.collection("team_invites").doc(hash);
  const attemptsRef = (uid) => db.collection("team_invite_attempts").doc(uid);
  const logRef = (ownerUid) => users().doc(ownerUid).collection("team_log").doc();

  function log(tx, ownerUid, entry) {
    tx.set(logRef(ownerUid), { ...entry, at: now() });
  }

  /** Nombre y logo del negocio (para mostrarlos al miembro). Nunca falla. */
  async function businessInfo(ownerUid, businessType) {
    try {
      const snap = await users().doc(ownerUid).collection("settings").doc(businessType).get();
      const d = snap.exists ? snap.data() || {} : {};
      return {
        name: cleanText(d.business_name || d[`${businessType}_name`] || "", 80) || "Negocio",
        logoUrl: cleanLogoUrl(d.business_logo_url || d[`${businessType}_logo_url`]),
      };
    } catch (_) {
      return { name: "Negocio", logoUrl: "" };
    }
  }

  async function displayName(uid, fallback) {
    try {
      const snap = await users().doc(uid).get();
      const d = snap.exists ? snap.data() || {} : {};
      return cleanText(d.name || d.fullName || d.user_name || d.displayName || fallback || "", 80) || "Colaborador";
    } catch (_) {
      return fallback || "Colaborador";
    }
  }

  /** Espejo del miembro a partir del documento de equipo. */
  function membershipFrom(ownerUid, member, businesses) {
    return {
      ownerUid,
      status: member.status,
      businessTypes: member.businessTypes,
      roles: member.roles,
      permissions: member.permissions,
      businesses, // {HOTEL: {name, logoUrl}}
      updatedAt: now(),
    };
  }

  // ---------------------------------------------------------------- invitaciones

  async function createInvite(auth, data = {}) {
    const caller = callerFrom(auth);
    const businessType = catalog.normalizeBusinessType(data.businessType);
    if (!businessType) throw new TeamError("invalid-argument", "Elige el negocio (Hotel, Productos o Préstamos).");
    const role = cleanText(data.role || catalog.DEFAULT_ROLE[businessType], 40);
    const rolePerms = catalog.permissionsForRole(businessType, role);
    if (!rolePerms) throw new TeamError("invalid-argument", "Ese rol no existe para este negocio.");
    const permissions = data.permissions && typeof data.permissions === "object"
      ? catalog.sanitizePermissions(data.permissions, [businessType])
      : rolePerms;
    const boundEmail = normalizeEmail(data.email);
    if (boundEmail && !isValidEmail(boundEmail)) throw new TeamError("invalid-argument", "El correo no es válido.");
    if (boundEmail && boundEmail === caller.email) throw new TeamError("invalid-argument", "No puedes invitarte a ti mismo.");
    const label = cleanText(data.label, 60);

    const open = await db.collection("team_invites")
      .where("ownerUid", "==", caller.uid)
      .where("status", "==", "OPEN")
      .get();
    const stillOpen = open.docs.filter((d) => Number(d.data()?.expiresAt || 0) > now());
    if (stillOpen.length >= MAX_OPEN_INVITES) {
      throw new TeamError("resource-exhausted", "Tienes demasiados códigos abiertos. Anula alguno antes de crear otro.");
    }

    const code = generateCode(randomBytes);
    const hash = hashCode(code);
    const createdAt = now();
    const invite = {
      ownerUid: caller.uid,
      businessType,
      role,
      permissions,
      boundEmail,
      label,
      status: "OPEN",
      codeHint: code.slice(-2),
      createdAt,
      expiresAt: createdAt + INVITE_TTL_MS,
    };
    await db.runTransaction(async (tx) => {
      const existing = await tx.get(inviteRef(hash));
      if (existing.exists) throw new TeamError("failed-precondition", "Inténtalo de nuevo.");
      tx.set(inviteRef(hash), invite);
      log(tx, caller.uid, { action: "INVITE_CREATED", actorUid: caller.uid, inviteId: hash, businessType, role, boundEmail });
    });
    return { inviteId: hash, code: formatCode(code), businessType, role, expiresAt: invite.expiresAt, boundEmail };
  }

  async function revokeInvite(auth, data = {}) {
    const caller = callerFrom(auth);
    const inviteId = cleanText(data.inviteId, 100);
    if (!/^[a-f0-9]{64}$/.test(inviteId)) throw new TeamError("invalid-argument", "Código no válido.");
    await db.runTransaction(async (tx) => {
      const snap = await tx.get(inviteRef(inviteId));
      if (!snap.exists || snap.data().ownerUid !== caller.uid) throw new TeamError("not-found", "Ese código ya no existe.");
      if (snap.data().status !== "OPEN") return;
      tx.update(inviteRef(inviteId), { status: "REVOKED", revokedAt: now() });
      log(tx, caller.uid, { action: "INVITE_REVOKED", actorUid: caller.uid, inviteId });
    });
    return { ok: true };
  }

  function isLockedOutData(d) {
    if (!d) return false;
    return now() - Number(d.windowStart || 0) <= ATTEMPT_WINDOW_MS && Number(d.failed || 0) >= MAX_FAILED_ATTEMPTS;
  }

  function nextFailedAttemptDoc(d) {
    const fresh = !d || now() - Number(d.windowStart || 0) > ATTEMPT_WINDOW_MS;
    return {
      windowStart: fresh ? now() : Number(d.windowStart),
      failed: fresh ? 1 : Number(d.failed || 0) + 1,
    };
  }

  /** Registra atómicamente un intento fallido con chequeo de bloqueo en transacción. */
  async function failInviteAttemptTx(uid, errorToThrow) {
    const outcome = await db.runTransaction(async (tx) => {
      const aSnap = await tx.get(attemptsRef(uid));
      const d = aSnap.exists ? aSnap.data() || {} : null;
      if (isLockedOutData(d)) {
        return { error: new TeamError("resource-exhausted", "Demasiados códigos incorrectos. Espera una hora e inténtalo de nuevo.") };
      }
      tx.set(attemptsRef(uid), nextFailedAttemptDoc(d));
      return { error: errorToThrow };
    });
    throw outcome.error;
  }

  async function acceptInvite(auth, data = {}) {
    const caller = callerFrom(auth);
    const code = normalizeCode(data.code);
    if (code.length !== CODE_LENGTH || [...code].some((c) => !CODE_ALPHABET.includes(c))) {
      await failInviteAttemptTx(caller.uid, new TeamError("not-found", "El código no es válido. Revísalo y vuelve a escribirlo."));
    }
    const hash = hashCode(code);
    // Lectura previa solo para pre-cargar nombre/logo fuera de la transacción (sin exponer estado del código).
    const preview = await inviteRef(hash).get();
    const previewOwner = preview.exists ? preview.data()?.ownerUid : null;
    const previewBizType = preview.exists ? preview.data()?.businessType : null;
    const [biz, name] = previewOwner && previewBizType
      ? await Promise.all([businessInfo(previewOwner, previewBizType), displayName(caller.uid, caller.name)])
      : [{ name: "Negocio", logoUrl: "" }, caller.name || "Colaborador"];

    const outcome = await db.runTransaction(async (tx) => {
      const aSnap = await tx.get(attemptsRef(caller.uid));
      const aData = aSnap.exists ? aSnap.data() || {} : null;
      if (isLockedOutData(aData)) {
        return { error: new TeamError("resource-exhausted", "Demasiados códigos incorrectos. Espera una hora e inténtalo de nuevo.") };
      }

      const snap = await tx.get(inviteRef(hash));
      const inv = snap.exists ? snap.data() : null;
      const rejectAndCount = (errCode, msg) => {
        tx.set(attemptsRef(caller.uid), nextFailedAttemptDoc(aData));
        return { error: new TeamError(errCode, msg) };
      };
      if (!inv) return rejectAndCount("not-found", "El código no es válido. Revísalo y vuelve a escribirlo.");
      if (inv.status === "USED") return rejectAndCount("failed-precondition", "Este código ya se usó. Pide uno nuevo al dueño.");
      if (inv.status !== "OPEN") return rejectAndCount("failed-precondition", "Este código fue anulado. Pide uno nuevo al dueño.");
      if (Number(inv.expiresAt || 0) <= now()) return rejectAndCount("failed-precondition", "Este código venció. Pide uno nuevo al dueño.");
      if (inv.ownerUid === caller.uid) return { error: new TeamError("failed-precondition", "No puedes unirte a tu propio negocio.") };
      if (inv.boundEmail) {
        if (!caller.emailVerified || caller.email !== inv.boundEmail) {
          return rejectAndCount("permission-denied", "Este código es para otra cuenta. Entra con el correo invitado (verificado).");
        }
      }

      const mRef = teamRef(inv.ownerUid, caller.uid);
      const mSnap = await tx.get(mRef);
      const prev = mSnap.exists ? mSnap.data() || {} : null;
      if (!prev) {
        const count = await tx.get(users().doc(inv.ownerUid).collection("team").where("status", "in", MEMBER_STATUSES));
        if (count.size >= MAX_MEMBERS) return { error: new TeamError("resource-exhausted", "Este equipo está lleno.") };
      }
      const msSnap = await tx.get(membershipRef(caller.uid, inv.ownerUid));
      const prevBusinesses = msSnap.exists ? msSnap.data()?.businesses || {} : {};

      const businessTypes = Array.from(new Set([...(prev?.businessTypes || []), inv.businessType])).filter(Boolean).sort();
      const roles = { ...(prev?.roles || {}), [inv.businessType]: inv.role };
      // Si ya era miembro, los permisos del otro negocio se conservan y se suman los de esta invitación.
      const keptOther = prev ? catalog.sanitizePermissions(prev.permissions, businessTypes.filter((t) => t !== inv.businessType)) : {};
      const permissions = prunePermissions(mergePermissions(keptOther, inv.permissions), businessTypes);
      const member = {
        uid: caller.uid,
        ownerUid: inv.ownerUid,
        name,
        email: caller.emailVerified ? caller.email : "",
        status: "ACTIVE",
        businessTypes,
        roles,
        permissions,
        joinedAt: prev?.joinedAt || now(),
        updatedAt: now(),
        updatedBy: caller.uid,
      };
      tx.set(mRef, member);
      tx.set(membershipRef(caller.uid, inv.ownerUid), membershipFrom(inv.ownerUid, member, { ...prevBusinesses, [inv.businessType]: biz }));
      tx.update(inviteRef(hash), { status: "USED", usedBy: caller.uid, usedAt: now() });
      log(tx, inv.ownerUid, { action: "MEMBER_JOINED", actorUid: caller.uid, memberUid: caller.uid, memberName: name, businessType: inv.businessType, role: inv.role });
      return {
        result: { ownerUid: inv.ownerUid, businessType: inv.businessType, role: inv.role, businessName: biz.name, businessLogoUrl: biz.logoUrl, permissions },
      };
    });
    if (outcome.error) throw outcome.error;
    return outcome.result;
  }

  // ---------------------------------------------------------------- miembros

  async function updateMember(auth, data = {}) {
    const caller = callerFrom(auth);
    const memberUid = cleanText(data.memberUid, 128);
    if (!memberUid || memberUid === caller.uid) throw new TeamError("invalid-argument", "Miembro no válido.");
    const status = data.status == null ? null : String(data.status).toUpperCase();
    if (status != null && !MEMBER_STATUSES.includes(status)) throw new TeamError("invalid-argument", "Estado no válido.");

    return db.runTransaction(async (tx) => {
      const ref = teamRef(caller.uid, memberUid);
      const snap = await tx.get(ref);
      if (!snap.exists) throw new TeamError("not-found", "Esa persona ya no está en tu equipo.");
      const prev = snap.data() || {};
      const businessTypes = prev.businessTypes || [];
      const roles = { ...(prev.roles || {}) };
      let permissions = { ...(prev.permissions || {}) };

      if (data.role != null) {
        const type = catalog.normalizeBusinessType(data.businessType) || (businessTypes.length === 1 ? businessTypes[0] : "");
        if (!type || !businessTypes.includes(type)) throw new TeamError("invalid-argument", "Elige el negocio del rol.");
        const rp = catalog.permissionsForRole(type, data.role);
        if (!rp) throw new TeamError("invalid-argument", "Ese rol no existe para este negocio.");
        roles[type] = String(data.role);
        // Cambiar de rol reemplaza los permisos de ese negocio por los del rol (los comunes se recalculan).
        const other = catalog.sanitizePermissions(permissions, businessTypes.filter((t) => t !== type));
        const onlyOther = Object.fromEntries(Object.entries(other).filter(([k]) => catalog.PERMISSIONS[k].types.length > 0));
        permissions = mergePermissions(onlyOther, rp);
      }
      if (data.permissions != null) {
        if (typeof data.permissions !== "object" || Array.isArray(data.permissions)) {
          throw new TeamError("invalid-argument", "Permisos no válidos.");
        }
        permissions = catalog.sanitizePermissions(data.permissions, businessTypes);
      }
      const member = {
        ...prev,
        roles,
        permissions: prunePermissions(permissions, businessTypes),
        status: status || prev.status || "ACTIVE",
        updatedAt: now(),
        updatedBy: caller.uid,
      };
      const msSnap = await tx.get(membershipRef(memberUid, caller.uid));
      tx.set(ref, member);
      tx.set(membershipRef(memberUid, caller.uid), membershipFrom(caller.uid, member, msSnap.exists ? msSnap.data()?.businesses || {} : {}));
      const action = status && status !== prev.status ? (status === "SUSPENDED" ? "MEMBER_SUSPENDED" : "MEMBER_REACTIVATED") : "MEMBER_UPDATED";
      log(tx, caller.uid, { action, actorUid: caller.uid, memberUid, roles: member.roles, permissions: member.permissions });
      return { ok: true, member };
    });
  }

  /**
   * Quita a un miembro (todo el equipo o un solo negocio). Lo puede hacer el dueño, o el propio
   * miembro para salirse (data.ownerUid = negocio del que sale).
   */
  async function removeMember(auth, data = {}) {
    const caller = callerFrom(auth);
    const leaving = data.ownerUid != null && cleanText(data.ownerUid, 128) !== caller.uid;
    const ownerUid = leaving ? cleanText(data.ownerUid, 128) : caller.uid;
    const memberUid = leaving ? caller.uid : cleanText(data.memberUid, 128);
    if (!ownerUid || !memberUid || ownerUid === memberUid) throw new TeamError("invalid-argument", "Miembro no válido.");
    const onlyType = data.businessType ? catalog.normalizeBusinessType(data.businessType) : "";
    if (data.businessType && !onlyType) throw new TeamError("invalid-argument", "Negocio no válido.");

    return db.runTransaction(async (tx) => {
      const ref = teamRef(ownerUid, memberUid);
      const snap = await tx.get(ref);
      const msSnap = await tx.get(membershipRef(memberUid, ownerUid));
      if (!snap.exists) {
        if (msSnap.exists) tx.delete(membershipRef(memberUid, ownerUid));
        return { ok: true, removed: true };
      }
      const prev = snap.data() || {};
      const remaining = onlyType ? (prev.businessTypes || []).filter((t) => t !== onlyType) : [];
      const action = leaving ? "MEMBER_LEFT" : "MEMBER_REMOVED";
      if (remaining.length === 0) {
        tx.delete(ref);
        tx.delete(membershipRef(memberUid, ownerUid));
        log(tx, ownerUid, { action, actorUid: caller.uid, memberUid, memberName: prev.name || "" });
        return { ok: true, removed: true };
      }
      const roles = { ...(prev.roles || {}) };
      delete roles[onlyType];
      const member = {
        ...prev,
        businessTypes: remaining,
        roles,
        permissions: prunePermissions(prev.permissions, remaining),
        updatedAt: now(),
        updatedBy: caller.uid,
      };
      const businesses = { ...(msSnap.exists ? msSnap.data()?.businesses || {} : {}) };
      delete businesses[onlyType];
      tx.set(ref, member);
      tx.set(membershipRef(memberUid, ownerUid), membershipFrom(ownerUid, member, businesses));
      log(tx, ownerUid, { action, actorUid: caller.uid, memberUid, businessType: onlyType });
      return { ok: true, removed: false, member };
    });
  }

  /**
   * El miembro pide al servidor el nombre y el logo actuales de los negocios donde trabaja (el dueño
   * pudo cambiarlos, o quedaron mal guardados). Solo toca `businesses` de SUS propios espejos.
   */
  async function refreshMyBusinesses(auth) {
    const caller = callerFrom(auth);
    const snap = await users().doc(caller.uid).collection("memberships").get();
    let updated = 0;
    for (const doc of snap.docs.slice(0, 20)) {
      const ms = doc.data() || {};
      const ownerUid = doc.id;
      if (ownerUid === caller.uid || ms.status !== "ACTIVE") continue;
      const types = (Array.isArray(ms.businessTypes) ? ms.businessTypes : []).filter((t) => catalog.normalizeBusinessType(t));
      const prev = ms.businesses || {};
      const next = {};
      for (const t of types) next[t] = await businessInfo(ownerUid, t);
      const changed = types.some((t) => prev[t]?.name !== next[t].name || prev[t]?.logoUrl !== next[t].logoUrl) ||
        Object.keys(prev).some((t) => !types.includes(t));
      if (!changed) continue;
      // update (no set+merge): reemplaza el mapa entero y quita negocios que ya no tiene.
      await membershipRef(caller.uid, ownerUid).update({ businesses: next, updatedAt: now() });
      updated++;
    }
    return { ok: true, updated };
  }

  return { createInvite, revokeInvite, acceptInvite, updateMember, removeMember, refreshMyBusinesses };
}

/**
 * Uid de dueños donde `memberUid` es miembro ACTIVO con permiso de catálogo/habitaciones
 * (para el claim `stores` de Supabase Storage), leyendo el espejo users/{uid}/memberships.
 */
async function activeOwnersOf(db, memberUid) {
  const snap = await db.collection("users").doc(memberUid).collection("memberships").get();
  return snap.docs
    .filter((d) => {
      const data = d.data() || {};
      if (data.status !== "ACTIVE" || d.id === memberUid) return false;
      const perms = data.permissions || {};
      return STORAGE_WRITE_PERMISSIONS.some((p) => perms[p] === true);
    })
    .map((d) => d.id);
}

module.exports = {
  TeamError,
  CODE_ALPHABET,
  CODE_LENGTH,
  INVITE_TTL_MS,
  MAX_FAILED_ATTEMPTS,
  STORAGE_WRITE_PERMISSIONS,
  normalizeCode,
  cleanLogoUrl,
  formatCode,
  hashCode,
  generateCode,
  callerFrom,
  createTeamAccess,
  activeOwnersOf,
};

/**
 * Pone en el token del miembro el claim `stores` (uid de los dueños donde es miembro ACTIVO
 * con permiso de catálogo/habitaciones), que usan las políticas de Supabase Storage.
 * Si perdió acceso a algún dueño (suspendido, quitado o sin permiso), revoca sus refresh tokens.
 */
async function syncStoresClaim({ auth, db, memberUid }) {
  const { buildClaimsWithStores } = require("./collaboratorClaims");
  let user;
  try {
    user = await auth.getUser(memberUid);
  } catch (err) {
    if (err && (err.code === "auth/user-not-found" || err.errorInfo?.code === "auth/user-not-found")) {
      return { changed: false, reason: "USER_NOT_FOUND" };
    }
    throw err;
  }
  const prevStores = Array.isArray(user.customClaims?.stores) ? user.customClaims.stores.map(String) : [];
  const owners = await activeOwnersOf(db, memberUid);
  if (owners.length === 0 && !Array.isArray(user.customClaims?.stores)) return { changed: false };
  const next = buildClaimsWithStores(user.customClaims, owners);
  if (!next) return { changed: false };
  await auth.setCustomUserClaims(memberUid, next);
  const nextSet = new Set(next.stores || []);
  const lostAccess = prevStores.some((s) => !nextSet.has(s));
  let revoked = false;
  if (lostAccess && typeof auth.revokeRefreshTokens === "function") {
    try {
      await auth.revokeRefreshTokens(memberUid);
      revoked = true;
    } catch (err) {
      console.warn("No se pudieron revocar refresh tokens del miembro", { memberUid, error: err?.message });
    }
  }
  return { changed: true, stores: next.stores || [], revoked };
}

module.exports.syncStoresClaim = syncStoresClaim;
