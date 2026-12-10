"use strict";

/**
 * Periodo de gracia de la Verificación Oficial (✓).
 *
 * La ✓ pública se calcula (identityGovernance.resolvePublicPlanAndVerification) y se guarda en
 * proyecciones (`user_directory/{uid}` y `marketplace_stores/{uid}_{RUBRO}`) cuando cambia
 * `users/{uid}`. El fin de la gracia (último vencimiento del plan + VERIFICATION_GRACE_DAYS) no
 * escribe nada en `users/{uid}`, así que este recálculo diario actualiza esas proyecciones.
 *
 * Solo escribe campos derivados de las proyecciones; nunca toca `users/*` ni la verificación.
 */

const identityGovernance = require("./identityGovernance");
const marketplaceIndex = require("./marketplaceIndex");

const DIRECTORY_DERIVED_FIELDS = ["isVerified", "verificationStatus", "publicPlanTier", "publicPlanExpiresAt"];

/** Campos derivados que cambiarían en `user_directory/{uid}` (null si no hay cambios). */
function buildDirectoryPatch(dirData = {}, userData = {}, now = Date.now()) {
  const state = identityGovernance.resolvePublicPlanAndVerification(userData, now);
  const next = {
    isVerified: state.isVerified,
    verificationStatus: state.verificationStatus,
    publicPlanTier: state.publicPlanTier,
    publicPlanExpiresAt: state.publicPlanExpiresAt,
  };
  const changed = DIRECTORY_DERIVED_FIELDS.some((k) => dirData[k] !== next[k]);
  return changed ? { ...next, updatedAt: now } : null;
}

/** ¿Alguna tienda publicada quedó con una ✓ o gracia distinta de la que corresponde hoy? */
function storeNeedsResync(storeData = {}, settingsData = {}, userData = {}, now = Date.now()) {
  const state = identityGovernance.resolveStorePlanAndVerification(settingsData, userData, now);
  return (
    storeData.isVerified !== state.isVerified ||
    (storeData.verificationGraceUntil || 0) !== (state.verificationGraceUntil || 0) ||
    storeData.ownerPlanTier !== state.ownerPlanTier ||
    storeData.verificationStatus !== state.verificationStatus
  );
}

/**
 * Recalcula las proyecciones de todas las cuentas con verificación aprobada.
 * Devuelve contadores para el log.
 */
async function recomputeApprovedVerifications(db, now = Date.now()) {
  const usersSnap = await db.collection("users").where("verificationStatus", "==", "APPROVED").get();
  let directoryUpdated = 0;
  let storesUpdated = 0;

  for (const userDoc of usersSnap.docs) {
    const uid = userDoc.id;
    const userData = userDoc.data() || {};

    const dirRef = db.collection("user_directory").doc(uid);
    const dirSnap = await dirRef.get().catch(() => null);
    if (dirSnap && dirSnap.exists) {
      const patch = buildDirectoryPatch(dirSnap.data() || {}, userData, now);
      if (patch) {
        await dirRef.set(patch, { merge: true });
        directoryUpdated += 1;
      }
    }

    const storesSnap = await db.collection("marketplace_stores").where("ownerUid", "==", uid).get().catch(() => null);
    if (!storesSnap || storesSnap.empty) continue;
    const settingsSnap = await db.collection("users").doc(uid).collection("settings").get().catch(() => null);
    const settingsByType = new Map();
    (settingsSnap?.docs || []).forEach((d) => settingsByType.set(String(d.id || "").trim().toUpperCase(), d.data() || {}));

    const stale = storesSnap.docs.some((s) => {
      const data = s.data() || {};
      const type = String(data.businessType || "").trim().toUpperCase();
      return storeNeedsResync(data, settingsByType.get(type) || {}, userData, now);
    });
    if (stale) {
      const res = await marketplaceIndex.syncOwnerMarketplaceStoresIdentity(db, uid, userData);
      storesUpdated += res.updated || 0;
    }
  }

  return { scannedUsers: usersSnap.size, directoryUpdated, storesUpdated };
}

module.exports = {
  buildDirectoryPatch,
  storeNeedsResync,
  recomputeApprovedVerifications,
};
