/**
 * Identidad para Supabase Storage (integración de terceros "Firebase Auth").
 *
 * Supabase acepta el ID token de Firebase, pero para tratar la petición como usuario
 * `authenticated` el token debe llevar el claim personalizado `role: "authenticated"`.
 * Firebase no lo pone solo: lo asigna esta función cuando la app lo pide (callable
 * ensureSupabaseRoleClaim). Las cuentas anónimas (invitados) NO lo reciben: siguen como `anon`
 * y no pueden subir archivos.
 *
 * Firebase Auth se inyecta para probarlo sin emuladores (test/supabaseClaims.test.js).
 */

const SUPABASE_ROLE = "authenticated";

/** ¿El token decodificado es de una cuenta anónima (invitado)? */
function isAnonymousToken(token) {
  return String(token?.firebase?.sign_in_provider || "") === "anonymous";
}

/**
 * Claims con `role` añadido, sin perder los que ya tenga la cuenta (setCustomUserClaims
 * reemplaza todo el objeto). Pura. Devuelve null si no hace falta cambiar nada.
 */
function mergeRoleClaim(existingClaims) {
  const current = existingClaims && typeof existingClaims === "object" ? existingClaims : {};
  if (current.role === SUPABASE_ROLE) return null;
  return { ...current, role: SUPABASE_ROLE };
}

/**
 * Asigna `role: authenticated` a la cuenta `uid` si aún no lo tiene.
 * @returns {Promise<{changed: boolean, reason?: string}>}
 */
async function ensureRoleClaim(auth, uid, token) {
  if (!uid) return { changed: false, reason: "UNAUTHENTICATED" };
  if (isAnonymousToken(token)) return { changed: false, reason: "ANONYMOUS" };
  const user = await auth.getUser(uid);
  const hasRealProvider = (user.providerData || []).length > 0 || !!user.email || !!user.phoneNumber;
  if (!hasRealProvider) return { changed: false, reason: "ANONYMOUS" };
  const next = mergeRoleClaim(user.customClaims);
  if (!next) return { changed: false };
  await auth.setCustomUserClaims(uid, next);
  return { changed: true };
}

module.exports = {
  SUPABASE_ROLE,
  isAnonymousToken,
  mergeRoleClaim,
  ensureRoleClaim,
};
