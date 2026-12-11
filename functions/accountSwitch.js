/**
 * Cambio de cuenta en el mismo teléfono (sin cerrar sesión y sin guardar contraseñas).
 *
 * Firebase Auth en Android solo mantiene una sesión a la vez. Para pasar de una cuenta a otra sin
 * volver a escribir la contraseña, cada cuenta que el usuario agrega en un teléfono recibe una
 * "llave de cambio":
 *   - keyId: identificador público aleatorio.
 *   - secret: 32 bytes aleatorios que solo conoce ese teléfono (cifrado con Android Keystore).
 * En el servidor solo se guarda sha256(secret) en `account_switch_keys/{keyId}` (las reglas de
 * Firestore no dejan leer ni escribir esa colección desde la app).
 *
 * Al cambiar, el teléfono manda {keyId, secret} y recibe un token personalizado de Firebase para
 * esa cuenta (válido 1 hora, un solo inicio de sesión). La llave deja de servir si:
 *   - el usuario la quita del teléfono (revoke),
 *   - la cuenta se borra o se deshabilita,
 *   - se cierran sus sesiones a la fuerza o cambia la contraseña (tokensValidAfterTime),
 *   - no se usa en 180 días.
 *
 * Firebase Admin y Firestore se inyectan para probarlo sin emuladores (test/accountSwitch.test.js).
 */

const crypto = require("crypto");

const COLLECTION = "account_switch_keys";
const MAX_KEYS_PER_USER = 10;
const UNUSED_KEY_TTL_MS = 180 * 24 * 60 * 60 * 1000;
const KEY_ID_PATTERN = /^[A-Za-z0-9_-]{22,64}$/;
const SECRET_PATTERN = /^[A-Za-z0-9_-]{40,128}$/;

class AccountSwitchError extends Error {
  /**
   * @param {string} httpsCode código de HttpsError (not-found, permission-denied, ...)
   * @param {string} code código estable que lee la app (KEY_INVALID, ACCOUNT_GONE, ...)
   * @param {string} message mensaje para el usuario
   */
  constructor(httpsCode, code, message) {
    super(message);
    this.httpsCode = httpsCode;
    this.code = code;
  }
}

function randomToken(bytes) {
  return crypto.randomBytes(bytes).toString("base64url");
}

function hashSecret(secret) {
  return crypto.createHash("sha256").update(String(secret), "utf8").digest("hex");
}

/** Compara dos hashes hex sin filtrar por tiempo cuánto coinciden. */
function sameHash(a, b) {
  const left = Buffer.from(String(a || ""), "hex");
  const right = Buffer.from(String(b || ""), "hex");
  if (left.length === 0 || left.length !== right.length) return false;
  return crypto.timingSafeEqual(left, right);
}

function cleanLabel(raw) {
  return String(raw || "")
    .replace(/[\u0000-\u001f\u007f]/g, "")
    .trim()
    .slice(0, 60);
}

function readCredentials(data) {
  const keyId = String(data?.keyId || "").trim();
  const secret = String(data?.secret || "").trim();
  if (!KEY_ID_PATTERN.test(keyId) || !SECRET_PATTERN.test(secret)) {
    throw new AccountSwitchError("invalid-argument", "KEY_INVALID", "Esta cuenta guardada ya no es válida.");
  }
  return { keyId, secret };
}

function toMillis(value) {
  if (!value) return 0;
  if (typeof value === "number") return value;
  if (typeof value.toMillis === "function") return value.toMillis();
  const parsed = Date.parse(String(value));
  return Number.isFinite(parsed) ? parsed : 0;
}

/**
 * ¿La llave sigue sirviendo? Pura: decide con los datos de la llave y del usuario de Auth.
 * @returns {null | {code: string, httpsCode: string, message: string, deleteKey: boolean}}
 */
function evaluateKey(keyData, authUser, now) {
  if (!authUser) {
    return {
      httpsCode: "not-found",
      code: "ACCOUNT_GONE",
      message: "Esta cuenta ya no existe.",
      deleteKey: true,
    };
  }
  if (authUser.disabled) {
    return {
      httpsCode: "permission-denied",
      code: "ACCOUNT_DISABLED",
      message: "Esta cuenta está deshabilitada.",
      deleteKey: false,
    };
  }
  const createdAt = toMillis(keyData.createdAt);
  const validAfter = toMillis(authUser.tokensValidAfterTime);
  if (validAfter && createdAt && validAfter > createdAt) {
    return {
      httpsCode: "permission-denied",
      code: "KEY_REVOKED",
      message: "Por seguridad, vuelve a iniciar sesión en esta cuenta.",
      deleteKey: true,
    };
  }
  const lastUsed = Math.max(toMillis(keyData.lastUsedAt), createdAt);
  if (lastUsed && now - lastUsed > UNUSED_KEY_TTL_MS) {
    return {
      httpsCode: "permission-denied",
      code: "KEY_EXPIRED",
      message: "Hace mucho que no usas esta cuenta aquí. Vuelve a iniciar sesión.",
      deleteKey: true,
    };
  }
  return null;
}

function createAccountSwitchApi({ db, adminAuth, now = () => Date.now() }) {
  const keys = () => db.collection(COLLECTION);

  async function pruneOldKeys(uid) {
    const snap = await keys().where("uid", "==", uid).get();
    if (snap.size <= MAX_KEYS_PER_USER) return;
    const ordered = snap.docs
      .map((d) => ({ ref: d.ref, at: Math.max(toMillis(d.get("lastUsedAt")), toMillis(d.get("createdAt"))) }))
      .sort((a, b) => b.at - a.at);
    await Promise.all(ordered.slice(MAX_KEYS_PER_USER).map((k) => k.ref.delete().catch(() => {})));
  }

  /** Cuenta con sesión iniciada: crea una llave nueva para este teléfono. */
  async function register(callerUid, data) {
    if (!callerUid) {
      throw new AccountSwitchError("unauthenticated", "UNAUTHENTICATED", "Inicia sesión primero.");
    }
    // Si el teléfono ya tenía una llave para esta cuenta, se reemplaza (no se acumulan).
    const previous = String(data?.replaceKeyId || "").trim();
    if (KEY_ID_PATTERN.test(previous)) {
      const prevSnap = await keys().doc(previous).get();
      if (prevSnap.exists && prevSnap.get("uid") === callerUid) {
        await prevSnap.ref.delete().catch(() => {});
      }
    }
    const keyId = randomToken(24);
    const secret = randomToken(32);
    const at = now();
    await keys().doc(keyId).set({
      uid: callerUid,
      secretHash: hashSecret(secret),
      deviceLabel: cleanLabel(data?.deviceLabel),
      createdAt: at,
      lastUsedAt: at,
    });
    await pruneOldKeys(callerUid).catch(() => {});
    return { keyId, secret };
  }

  async function loadMatchingKey(keyId, secret) {
    const snap = await keys().doc(keyId).get();
    if (!snap.exists || !sameHash(snap.get("secretHash"), hashSecret(secret))) {
      throw new AccountSwitchError("not-found", "KEY_INVALID", "Esta cuenta guardada ya no es válida.");
    }
    return snap;
  }

  /** Cualquier teléfono con la llave correcta: recibe un token para entrar a esa cuenta. */
  async function issueToken(data) {
    const { keyId, secret } = readCredentials(data);
    const snap = await loadMatchingKey(keyId, secret);
    const keyData = snap.data() || {};
    const uid = String(keyData.uid || "");

    let authUser = null;
    try {
      authUser = await adminAuth.getUser(uid);
    } catch (err) {
      if (err?.code !== "auth/user-not-found") throw err;
    }
    const problem = evaluateKey(keyData, authUser, now());
    if (problem) {
      if (problem.deleteKey) await snap.ref.delete().catch(() => {});
      throw new AccountSwitchError(problem.httpsCode, problem.code, problem.message);
    }

    const token = await adminAuth.createCustomToken(uid, { via: "account_switch" });
    await snap.ref.update({ lastUsedAt: now() }).catch(() => {});
    return { token, uid };
  }

  /**
   * Quita una llave. Vale con la llave misma (desde cualquier sesión) o, si se llama con sesión,
   * con solo el keyId de una llave propia. Idempotente.
   */
  async function revoke(callerUid, data) {
    const keyId = String(data?.keyId || "").trim();
    if (!KEY_ID_PATTERN.test(keyId)) return { revoked: false };
    const snap = await keys().doc(keyId).get();
    if (!snap.exists) return { revoked: true };
    const secret = String(data?.secret || "").trim();
    const ownsBySecret = secret && sameHash(snap.get("secretHash"), hashSecret(secret));
    const ownsBySession = callerUid && snap.get("uid") === callerUid;
    if (!ownsBySecret && !ownsBySession) {
      throw new AccountSwitchError("permission-denied", "NOT_OWNER", "No puedes quitar esta cuenta.");
    }
    await snap.ref.delete();
    return { revoked: true };
  }

  /** Al borrar una cuenta: quitar todas sus llaves. */
  async function deleteAllForUid(uid) {
    if (!uid) return 0;
    const snap = await keys().where("uid", "==", uid).get();
    await Promise.all(snap.docs.map((d) => d.ref.delete().catch(() => {})));
    return snap.size;
  }

  return { register, issueToken, revoke, deleteAllForUid };
}

module.exports = {
  COLLECTION,
  MAX_KEYS_PER_USER,
  UNUSED_KEY_TTL_MS,
  AccountSwitchError,
  createAccountSwitchApi,
  evaluateKey,
  hashSecret,
  sameHash,
  readCredentials,
};
