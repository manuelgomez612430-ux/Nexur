/**
 * Guardas comunes de las funciones HTTP (onRequest) que gastan IA o datos.
 *
 * - verifyBearerToken: valida el ID token de Firebase con checkRevoked=true, para que una sesión
 *   cerrada a la fuerza (revokeRefreshTokens, cuenta deshabilitada o borrada) deje de servir al
 *   instante y no hasta que caduque el token (1 hora).
 * - checkAppCheck: un token INVÁLIDO (falsificado, vencido, de otro proyecto) se rechaza siempre.
 *   La FALTA de token todavía se acepta mientras NEXUR_ENFORCE_APP_CHECK no sea "true": versiones
 *   antiguas de la app, o un teléfono donde Play Integrity no entrega token, no mandan la cabecera.
 *   Para exigirlo también: poner NEXUR_ENFORCE_APP_CHECK=true en functions/.env.naxor-9d571 y volver
 *   a desplegar (cuando la versión mínima ya mande la cabecera).
 *
 * Firebase Admin se inyecta para probarlo sin emuladores (test/httpGuards.test.js).
 */

const APP_CHECK_HEADER = "x-firebase-appcheck";
const REVOKED_CODES = new Set(["auth/id-token-revoked", "auth/user-disabled", "auth/user-not-found"]);

function isAppCheckEnforced(env = process.env) {
  return String(env?.NEXUR_ENFORCE_APP_CHECK || "").trim().toLowerCase() === "true";
}

/** Opciones globales de Firebase para las funciones onCall (index.js las aplica al cargar). */
function appCheckGlobalOptions(env = process.env) {
  return { enforceAppCheck: isAppCheckEnforced(env) };
}

function bearerFrom(req) {
  const header = String(req?.headers?.authorization || "");
  if (!header.startsWith("Bearer ")) return "";
  return header.substring(7).trim();
}

/**
 * @returns {Promise<{ok: true, decoded: object} | {ok: false, status: number, code: string}>}
 */
async function verifyBearerToken(auth, req) {
  const idToken = bearerFrom(req);
  if (!idToken) return { ok: false, status: 401, code: "NO_TOKEN" };
  try {
    const decoded = await auth.verifyIdToken(idToken, true);
    return { ok: true, decoded };
  } catch (err) {
    const code = String(err?.code || err?.errorInfo?.code || "");
    return { ok: false, status: 401, code: REVOKED_CODES.has(code) ? "SESSION_REVOKED" : "INVALID_TOKEN" };
  }
}

/**
 * @param {object} deps { appCheck: admin.appCheck() o null, enforced?: boolean }
 * @returns {Promise<{ok: boolean, verified: boolean, reason?: string}>}
 */
async function checkAppCheck(req, { appCheck, enforced = isAppCheckEnforced() } = {}) {
  const token = String(req?.headers?.[APP_CHECK_HEADER] || "").trim();
  if (!token) {
    return enforced ? { ok: false, verified: false, reason: "MISSING" } : { ok: true, verified: false, reason: "MISSING" };
  }
  try {
    if (!appCheck) throw new Error("App Check no disponible");
    await appCheck.verifyToken(token);
    return { ok: true, verified: true };
  } catch (err) {
    // Un token que llega y no verifica nunca es de nuestra app legítima: se rechaza aunque no se exija.
    return { ok: false, verified: false, reason: "INVALID" };
  }
}

/**
 * Deja en los logs cada llamada que llegó sin token App Check válido, para ver cuántas faltan antes
 * de exigirlo. Filtro en Logs Explorer: jsonPayload.message="APP_CHECK_NOT_VERIFIED".
 * No anota nada cuando el token verificó (no llena los logs).
 */
function logAppCheckOutcome(functionName, result, { log = defaultWarn, enforced = isAppCheckEnforced() } = {}) {
  if (!result || result.verified) return false;
  try {
    log("APP_CHECK_NOT_VERIFIED", { functionName, reason: result.reason || "UNKNOWN", enforced });
  } catch (_) {
    // Un fallo al anotar nunca corta la petición.
  }
  return true;
}

function defaultWarn(message, data) {
  require("firebase-functions/logger").warn(message, data);
}

module.exports = { APP_CHECK_HEADER, isAppCheckEnforced, appCheckGlobalOptions, bearerFrom, verifyBearerToken, checkAppCheck, logAppCheckOutcome };
