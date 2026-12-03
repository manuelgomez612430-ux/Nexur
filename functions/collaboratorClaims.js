/**
 * Claim `stores` para colaboradores (Supabase Storage).
 *
 * Un colaborador sube fotos a la carpeta del DUEÑO (users/{dueño}/products/..., logos/{dueño}/...).
 * Las políticas de Supabase (supabase/storage-policies.sql, gm_collaborates_in_folder) lo permiten
 * solo si el ID token de Firebase trae `stores: [uidDueño, ...]`. Este módulo mantiene ese claim a
 * partir de users/{dueño}/collaborators/{email}:
 *  - el colaborador se busca por email en Firebase Auth y debe tener el email VERIFICADO
 *    (si no, alguien que registró ese email sin confirmarlo heredaría el acceso);
 *  - estados revocados (REVOKED, REMOVED, BLOCKED, SUSPENDED) o documento borrado → se quita;
 *  - conserva `role: "authenticated"` y el resto de claims (setCustomUserClaims reemplaza todo).
 *
 * Firebase Auth y Firestore se inyectan para probarlo sin emuladores (test/collaboratorClaims.test.js).
 */

const { SUPABASE_ROLE } = require("./supabaseClaims");

const REVOKED_STATUSES = new Set(["REVOKED", "REMOVED", "BLOCKED", "SUSPENDED"]);
/** Los custom claims de Firebase no pueden pasar de 1000 bytes: 20 uid (~30 bytes c/u) caben de sobra. */
const MAX_STORES = 20;

function normalizeEmail(raw) {
  return String(raw || "").trim().toLowerCase();
}

/** ¿El documento de colaborador da acceso? (misma regla que isCollaboratorOf en firestore.rules) */
function isActiveCollaboratorDoc(data) {
  if (!data || typeof data !== "object") return false;
  const status = String(data.status || "ACTIVE").trim().toUpperCase();
  return !REVOKED_STATUSES.has(status);
}

function sameList(a, b) {
  if (a.length !== b.length) return false;
  return a.every((v, i) => v === b[i]);
}

/**
 * Claims con `stores` = `nextStores` (ordenado, sin repetidos, máx. MAX_STORES) y `role`.
 * Sin tiendas se quita la clave `stores`. Pura. Devuelve null si no cambia nada.
 */
function buildClaimsWithStores(existingClaims, nextStores) {
  const current = existingClaims && typeof existingClaims === "object" ? existingClaims : {};
  const clean = Array.from(new Set((nextStores || []).map((s) => String(s || "").trim()).filter(Boolean)))
    .sort()
    .slice(0, MAX_STORES);
  const prev = Array.isArray(current.stores) ? current.stores.map(String) : [];
  const next = { ...current, role: SUPABASE_ROLE };
  if (clean.length > 0) next.stores = clean;
  else delete next.stores;
  if (current.role === SUPABASE_ROLE && sameList(prev, clean)) return null;
  return next;
}

/** Añade o quita `ownerUid` de la lista actual. Pura. */
function toggleStore(existingClaims, ownerUid, include) {
  const prev = Array.isArray(existingClaims?.stores) ? existingClaims.stores.map(String) : [];
  const set = new Set(prev);
  if (include) set.add(ownerUid);
  else set.delete(ownerUid);
  return buildClaimsWithStores(existingClaims, Array.from(set));
}

/** Usuario de Auth para `email`, o null si no existe. */
async function findUserByEmail(auth, email) {
  try {
    return await auth.getUserByEmail(email);
  } catch (err) {
    if (err && (err.code === "auth/user-not-found" || err.errorInfo?.code === "auth/user-not-found")) return null;
    throw err;
  }
}

/**
 * Sincroniza el claim tras un cambio en users/{ownerUid}/collaborators/{email}.
 * @returns {Promise<{changed: boolean, reason?: string, uid?: string}>}
 */
async function syncCollaboratorClaim({ auth, ownerUid, email, afterData }) {
  const cleanEmail = normalizeEmail(afterData?.email || email);
  if (!ownerUid || !cleanEmail) return { changed: false, reason: "MISSING_DATA" };
  const user = await findUserByEmail(auth, cleanEmail);
  if (!user) return { changed: false, reason: "USER_NOT_FOUND" };
  if (user.uid === ownerUid) return { changed: false, reason: "OWNER_SELF" };

  const shouldInclude = isActiveCollaboratorDoc(afterData) && user.emailVerified === true;
  const next = toggleStore(user.customClaims, ownerUid, shouldInclude);
  if (!next) {
    return { changed: false, uid: user.uid, reason: shouldInclude || user.emailVerified ? undefined : "EMAIL_NOT_VERIFIED" };
  }
  await auth.setCustomUserClaims(user.uid, next);
  return { changed: true, uid: user.uid, reason: shouldInclude || user.emailVerified ? undefined : "EMAIL_NOT_VERIFIED" };
}

/**
 * Recalcula `stores` de todas las cuentas desde collectionGroup("collaborators") (fuente de verdad)
 * y quita el claim a quien ya no colabora en ningún negocio. dryRun no escribe.
 */
async function runBackfillCollaboratorStores({ auth, db, dryRun = true }) {
  const out = { dryRun: dryRun !== false, collaboratorDocs: 0, accounts: 0, updated: 0, cleared: 0, unchanged: 0, notFound: 0, notVerified: 0, errors: [] };

  // email → set de dueños activos
  const byEmail = new Map();
  const snap = await db.collectionGroup("collaborators").get();
  for (const doc of snap.docs) {
    const parts = doc.ref.path.split("/");
    if (parts.length !== 4 || parts[0] !== "users" || parts[2] !== "collaborators") continue;
    out.collaboratorDocs += 1;
    const data = doc.data() || {};
    const email = normalizeEmail(data.email || parts[3]);
    if (!email) continue;
    if (!byEmail.has(email)) byEmail.set(email, new Set());
    if (isActiveCollaboratorDoc(data)) byEmail.get(email).add(parts[1]);
  }

  const handled = new Set();
  const apply = async (user, stores) => {
    // Sin tiendas y sin claim previo: nada que quitar (el rol lo pone ensureSupabaseRoleClaim).
    if (stores.length === 0 && !Array.isArray(user.customClaims?.stores)) {
      out.unchanged += 1;
      return;
    }
    const next = buildClaimsWithStores(user.customClaims, stores);
    if (!next) {
      out.unchanged += 1;
      return;
    }
    if (stores.length > 0) out.updated += 1;
    else out.cleared += 1;
    if (out.dryRun) return;
    try {
      await auth.setCustomUserClaims(user.uid, next);
    } catch (err) {
      out.errors.push({ uid: user.uid, message: String(err?.message || err) });
    }
  };

  for (const [email, owners] of byEmail) {
    const user = await findUserByEmail(auth, email);
    if (!user) {
      out.notFound += 1;
      continue;
    }
    out.accounts += 1;
    handled.add(user.uid);
    if (user.emailVerified !== true && owners.size > 0) out.notVerified += 1;
    const stores = user.emailVerified === true ? Array.from(owners).filter((o) => o !== user.uid) : [];
    await apply(user, stores);
  }

  // Cuentas con `stores` que ya no aparecen como colaboradoras: quitar el claim.
  let pageToken;
  do {
    const page = await auth.listUsers(1000, pageToken);
    for (const user of page.users || []) {
      if (handled.has(user.uid)) continue;
      if (!Array.isArray(user.customClaims?.stores)) continue;
      await apply(user, []);
    }
    pageToken = page.pageToken;
  } while (pageToken);

  return out;
}

module.exports = {
  REVOKED_STATUSES,
  MAX_STORES,
  normalizeEmail,
  isActiveCollaboratorDoc,
  buildClaimsWithStores,
  toggleStore,
  syncCollaboratorClaim,
  runBackfillCollaboratorStores,
};
