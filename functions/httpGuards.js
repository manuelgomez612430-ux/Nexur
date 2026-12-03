/**
 * Guardas comunes de las funciones HTTP (onRequest) que gastan IA o datos.
 *
 * - verifyBearerToken: valida el ID token de Firebase con checkRevoked=true, para que una sesión
 *   cerrada a la fuerza (revokeRefreshTokens, cuenta deshabilitada o borrada) deje de servir al
 *   instante y no hasta que caduque el token (1 hora).
 * - checkAppCheck: App Check preparado pero APAGADO. La app todavía no manda la cabecera
 *   `X-Firebase-AppCheck` a estas funciones; si se encendiera hoy, Nexi y el Estudio IA dejarían de
 *   funcionar. Con la variable apagada solo se registra (sin bloquear) si llega un token inválido.
 *   Para encenderlo: publicar una versión que mande la cabecera, poner
 *   NEXUR_ENFORCE_APP_CHECK=true en functions/.env.naxor-9d571 y volver a desplegar.
 *
 * Firebase Admin se inyecta para probarlo sin emuladores (test/httpGuards.test.js).
 */

const APP_CHECK_HEADER = "x-firebase-appcheck";
const REVOKED_CODES = new Set(["auth/id-token-revoked", "auth/user-disabled", "auth/user-not-found"]);

function isAppCheckEnforced(env = process.env) {
  return String(env?.NEXUR_ENFORCE_APP_CHECK || "").trim().toLowerCase() === "true";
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
    return { ok: !enforced, verified: false, reason: "INVALID" };
  }
}

module.exports = { APP_CHECK_HEADER, isAppCheckEnforced, bearerFrom, verifyBearerToken, checkAppCheck };
