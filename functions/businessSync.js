/**
 * Soporte de servidor para la sincronización POR CAMBIOS de los datos del negocio
 * (ver app/.../sync/BusinessRealtimeSyncEngine.kt y DeltaSyncPlanner.kt).
 *
 * Antes cada teléfono escuchaba las colecciones completas (ventas, movimientos, préstamos…) y, si pasaban
 * más de 30 minutos sin conexión del listener, Firestore cobraba otra vez TODOS los documentos.
 * Con esto el teléfono pide solo `syncServerAt > cursor`:
 *
 * 1. `syncServerAt` (hora del servidor) en cada documento. La app nueva lo escribe; para lo que escriben
 *    versiones viejas, el escritorio o el panel, esta función lo agrega. Se usa la hora del servidor porque
 *    el reloj de un teléfono atrasado haría que otro teléfono se perdiera el cambio.
 * 2. Los borrados son reales (`delete()`), así que una consulta por fecha no los ve: cada borrado deja un
 *    registro en `users/{uid}/sync_deletions/{coleccion}__{id}`. Se borran a los 30 días; los teléfonos
 *    hacen una carga completa al menos cada 25 días.
 */

const SYNC_FIELD = "syncServerAt";
const DELETIONS_COLLECTION = "sync_deletions";
const DELETION_LOG_TTL_MS = 30 * 24 * 60 * 60 * 1000;

/** Colecciones que sincroniza BusinessRealtimeSyncEngine (mantener igual que en la app). */
const SYNC_COLLECTIONS = new Set([
  "accounts",
  "commitments",
  "inventory",
  "sales",
  "expenses",
  "debtors",
  "debt_details",
  "customers",
  "providers",
  "movement_logs",
  "cash_sessions",
  "business_debts",
  "hotel_rooms",
  "hotel_bookings",
  "hotel_clients",
  "hotel_charges",
  "hotel_payments",
  "hotel_maintenance",
  "hotel_layouts",
  "hotel_room_layouts",
  "hotel_tools",
  "hotel_extra_products",
  "loan_clients",
  "loans",
  "loan_installments",
  "loan_payments",
  "loan_expenses",
  "loan_expenses_system",
  "loan_budgets",
]);

/** Colecciones cuyos ids pueden reutilizarse (ids numéricos locales): al recrear se quita el registro de borrado. */
const REUSABLE_ID_COLLECTIONS = new Set(["cash_sessions"]);

function timestampKey(value) {
  if (value === undefined || value === null) return null;
  if (typeof value.toMillis === "function") {
    return `${value.seconds ?? value._seconds}:${value.nanoseconds ?? value._nanoseconds}`;
  }
  return JSON.stringify(value);
}

/**
 * Qué hacer con una escritura:
 * - "LOG_DELETE": el documento se borró → registrar el borrado.
 * - "STAMP": la escritura no actualizó `syncServerAt` (app vieja, escritorio, panel) → ponerle la hora del servidor.
 * - "SKIP": la propia escritura ya trae una hora nueva (app nueva o el sello de esta misma función).
 */
function decideSyncAction(before, after) {
  if (!after) return before ? "LOG_DELETE" : "SKIP";
  const afterKey = timestampKey(after[SYNC_FIELD]);
  if (afterKey === null) return "STAMP";
  const beforeKey = before ? timestampKey(before[SYNC_FIELD]) : null;
  return afterKey === beforeKey ? "STAMP" : "SKIP";
}

function deletionLogId(collection, docId) {
  return `${collection}__${docId}`;
}

async function handleBusinessDocWrite(db, FieldValue, { uid, collection, docId, before, after }) {
  if (!uid || !docId || !SYNC_COLLECTIONS.has(collection)) return { action: "IGNORED" };
  const action = decideSyncAction(before, after);
  const userRef = db.collection("users").doc(uid);

  if (action === "LOG_DELETE") {
    await userRef
      .collection(DELETIONS_COLLECTION)
      .doc(deletionLogId(collection, docId))
      .set({ collection, docId: String(docId), [SYNC_FIELD]: FieldValue.serverTimestamp() });
    return { action };
  }

  if (!before && after && REUSABLE_ID_COLLECTIONS.has(collection)) {
    await userRef.collection(DELETIONS_COLLECTION).doc(deletionLogId(collection, docId)).delete().catch(() => {});
  }

  if (action === "STAMP") {
    try {
      await userRef.collection(collection).doc(docId).update({ [SYNC_FIELD]: FieldValue.serverTimestamp() });
    } catch (err) {
      // NOT_FOUND: se borró entre la escritura y el sello; el borrado se registra en su propio evento.
      if (!(err && (err.code === 5 || err.code === "not-found"))) throw err;
    }
  }
  return { action };
}

/** Borra registros de borrado de más de 30 días (todas las cuentas). */
async function purgeOldDeletionLogs(db, Timestamp, now = Date.now()) {
  const cutoff = Timestamp.fromMillis(now - DELETION_LOG_TTL_MS);
  let deleted = 0;
  for (let round = 0; round < 20; round += 1) {
    const snap = await db.collectionGroup(DELETIONS_COLLECTION).where(SYNC_FIELD, "<", cutoff).limit(400).get();
    if (snap.empty) break;
    const batch = db.batch();
    snap.docs.forEach((d) => batch.delete(d.ref));
    await batch.commit();
    deleted += snap.size;
    if (snap.size < 400) break;
  }
  return { deleted };
}

module.exports = {
  SYNC_FIELD,
  DELETIONS_COLLECTION,
  SYNC_COLLECTIONS,
  decideSyncAction,
  deletionLogId,
  handleBusinessDocWrite,
  purgeOldDeletionLogs,
};
