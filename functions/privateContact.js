/**
 * Datos personales (PII) fuera de los documentos públicos.
 *
 * `users/{uid}` y `users/{uid}/profile/info` se leen sin sesión (modo invitado, perfiles), así
 * que el correo, teléfono, DNI y dirección viven en `users/{uid}/private/contact` (solo el dueño
 * y el servidor). Este módulo:
 *  - lista los campos de PII,
 *  - calcula qué mover de un documento público a la bóveda (`planPiiMove`, puro),
 *  - lo mueve en una transacción (`movePiiToPrivate`) para el trigger y la migración,
 *  - lee la bóveda con respaldo en los documentos antiguos (`readContact`, `withContact`).
 *
 * Firestore se inyecta para probarlo sin emuladores (test/privateContact.test.js).
 */

/** Campos de PII que nunca deben quedar en users/{uid} ni en users/{uid}/profile/info. */
const PII_FIELDS = Object.freeze([
  "email",
  "user_email",
  "phone",
  "phoneE164",
  "user_phone",
  "dni",
  "user_dni",
  "address",
  "user_address",
]);

const CONTACT_DOC = "contact";

function isEmptyValue(v) {
  return v === undefined || v === null || (typeof v === "string" && v.trim() === "");
}

/**
 * Qué mover de `publicData` a la bóveda. Pura.
 * - Toda clave de PII presente en el documento público se borra de ahí.
 * - Se copia a la bóveda salvo que sea vacía y la bóveda ya tenga un valor (una versión antigua
 *   de la app que no ve la bóveda podría reescribir "" y borrar el dato real).
 * @returns {{privatePatch: object, removeKeys: string[], hasWork: boolean}}
 */
function planPiiMove(publicData, privateData) {
  const pub = publicData || {};
  const priv = privateData || {};
  const privatePatch = {};
  const removeKeys = [];
  for (const key of PII_FIELDS) {
    if (!Object.prototype.hasOwnProperty.call(pub, key)) continue;
    removeKeys.push(key);
    const value = pub[key];
    if (isEmptyValue(value) && !isEmptyValue(priv[key])) continue;
    if (value === undefined || value === null) continue;
    if (priv[key] === value) continue;
    privatePatch[key] = value;
  }
  return { privatePatch, removeKeys, hasWork: removeKeys.length > 0 };
}

/**
 * Datos de contacto efectivos: la bóveda primero y, campo a campo, los documentos antiguos como
 * respaldo (cuentas aún no migradas). Pura.
 */
function mergeContact(privateData, ...fallbacks) {
  const out = {};
  for (const key of PII_FIELDS) {
    const sources = [privateData, ...fallbacks];
    for (const src of sources) {
      if (src && !isEmptyValue(src[key])) {
        out[key] = src[key];
        break;
      }
    }
  }
  return out;
}

/** Documento de usuario con su PII resuelta desde la bóveda (sin tocar el resto de campos). */
function overlayContact(userData, privateData, ...fallbacks) {
  return { ...(userData || {}), ...mergeContact(privateData, userData, ...fallbacks) };
}

function contactRef(db, uid) {
  return db.collection("users").doc(uid).collection("private").doc(CONTACT_DOC);
}

async function readPrivate(db, uid) {
  if (!uid) return {};
  try {
    const snap = await contactRef(db, uid).get();
    return snap && snap.exists ? snap.data() || {} : {};
  } catch (_err) {
    return {};
  }
}

/** Contacto del usuario: bóveda → profile/info → raíz. `rootData` evita releer la raíz. */
async function readContact(db, uid, { rootData = null, profileData = null } = {}) {
  const [priv, root, profile] = await Promise.all([
    readPrivate(db, uid),
    rootData
      ? Promise.resolve(rootData)
      : db.collection("users").doc(uid).get().then((s) => (s.exists ? s.data() || {} : {})).catch(() => ({})),
    profileData
      ? Promise.resolve(profileData)
      : db
          .collection("users")
          .doc(uid)
          .collection("profile")
          .doc("info")
          .get()
          .then((s) => (s.exists ? s.data() || {} : {}))
          .catch(() => ({})),
  ]);
  return mergeContact(priv, profile, root);
}

/** `userData` (de users/{uid}) con la PII de la bóveda encima. */
async function withContact(db, uid, userData) {
  const priv = await readPrivate(db, uid);
  return overlayContact(userData, priv);
}

/**
 * uids cuyo correo es `email`: Firebase Auth (fuente de verdad del correo de inicio de sesión)
 * y, como respaldo para cuentas sin migrar, la consulta antigua sobre users.email.
 */
async function findUidsByEmail(db, email, { auth = null, limit = 5 } = {}) {
  const clean = String(email || "").trim().toLowerCase();
  const out = new Set();
  if (!clean) return [];
  if (auth) {
    try {
      const u = await auth.getUserByEmail(clean);
      if (u && u.uid) out.add(u.uid);
    } catch (_err) {
      // auth/user-not-found u otro error: se usa el respaldo.
    }
  }
  try {
    const snap = await db.collection("users").where("email", "==", clean).limit(limit).get();
    snap.docs.forEach((d) => out.add(d.id));
  } catch (_err) {}
  return [...out];
}

/**
 * Todas las bóvedas de contacto en una sola consulta (para auditorías que ya leen todos los
 * usuarios). Devuelve Map uid → datos. Si la consulta falla, Map vacío (se usa el respaldo).
 */
async function loadAllPrivateContacts(db) {
  const out = new Map();
  try {
    const snap = await db.collectionGroup("private").get();
    for (const doc of snap.docs) {
      if (doc.id !== CONTACT_DOC) continue;
      const parent = doc.ref.parent && doc.ref.parent.parent;
      if (!parent || !parent.parent || parent.parent.id !== "users") continue;
      out.set(parent.id, doc.data() || {});
    }
  } catch (err) {
    console.warn("loadAllPrivateContacts:", err?.message || err);
  }
  return out;
}

/**
 * Mueve la PII de `publicRef` (users/{uid} o users/{uid}/profile/info) a la bóveda, en una
 * transacción que relee ambos documentos (así un evento viejo nunca pisa un dato nuevo).
 * Solo escribe si hay algo que mover (evita bucles con el trigger).
 * @returns {Promise<{moved: boolean, removedKeys: string[], copiedKeys: string[]}>}
 */
async function movePiiToPrivate({ db, uid, publicRef, deleteField, now = Date.now(), dryRun = false }) {
  const privRef = contactRef(db, uid);
  const run = async (tx) => {
    const [pubSnap, privSnap] = await Promise.all([tx.get(publicRef), tx.get(privRef)]);
    if (!pubSnap.exists) return { moved: false, removedKeys: [], copiedKeys: [] };
    const plan = planPiiMove(pubSnap.data() || {}, privSnap.exists ? privSnap.data() || {} : {});
    if (!plan.hasWork) return { moved: false, removedKeys: [], copiedKeys: [] };
    if (!dryRun) {
      const copiedKeys = Object.keys(plan.privatePatch);
      if (copiedKeys.length > 0 || !privSnap.exists) {
        tx.set(privRef, { ...plan.privatePatch, uid, updatedAt: now }, { merge: true });
      }
      const removal = {};
      for (const k of plan.removeKeys) removal[k] = deleteField();
      tx.update(publicRef, removal);
    }
    return { moved: true, removedKeys: plan.removeKeys, copiedKeys: Object.keys(plan.privatePatch) };
  };
  return db.runTransaction(run);
}

/**
 * Migración paginada de todos los usuarios: mueve la PII de users/{uid} y de
 * users/{uid}/profile/info a users/{uid}/private/contact.
 * @returns {Promise<{dryRun, scanned, usersWithPii, docsMoved, fieldsRemoved, errors, nextCursor, done}>}
 */
async function runMigratePiiToPrivate({ db, deleteField, dryRun = true, pageSize = 200, cursor = null, now = () => Date.now() }) {
  const size = Math.max(1, Math.min(500, Number(pageSize) || 200));
  let q = db.collection("users").orderBy("__name__").limit(size);
  if (cursor) q = q.startAfter(String(cursor));
  const page = await q.get();
  const summary = {
    dryRun: dryRun !== false,
    scanned: 0,
    usersWithPii: 0,
    docsMoved: 0,
    fieldsRemoved: 0,
    errors: [],
    nextCursor: null,
    done: false,
  };
  for (const doc of page.docs) {
    summary.scanned += 1;
    const uid = doc.id;
    const refs = [doc.ref, doc.ref.collection("profile").doc("info")];
    let touched = false;
    for (const ref of refs) {
      try {
        const r = await movePiiToPrivate({ db, uid, publicRef: ref, deleteField, now: now(), dryRun: summary.dryRun });
        if (r.moved) {
          touched = true;
          summary.docsMoved += 1;
          summary.fieldsRemoved += r.removedKeys.length;
        }
      } catch (err) {
        summary.errors.push({ uid, path: ref.path, message: String(err?.message || err) });
      }
    }
    if (touched) summary.usersWithPii += 1;
  }
  if (page.docs.length === size) {
    summary.nextCursor = page.docs[page.docs.length - 1].id;
  } else {
    summary.done = true;
  }
  return summary;
}

module.exports = {
  PII_FIELDS,
  CONTACT_DOC,
  planPiiMove,
  mergeContact,
  overlayContact,
  contactRef,
  readPrivate,
  readContact,
  withContact,
  loadAllPrivateContacts,
  findUidsByEmail,
  movePiiToPrivate,
  runMigratePiiToPrivate,
};
