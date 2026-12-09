/**
 * Migración de suscripciones antiguas (`purchase_token` guardado por la app en Firestore).
 *
 * Las versiones anteriores de la app escribían el token de Google Play en `users/{uid}` y en
 * `users/{uid}/settings/{HOTEL,PRODUCTS,LOANS}`, documentos de lectura pública. Esta migración:
 *  1. Junta todos esos tokens por uid.
 *  2. Verifica cada token con la API de Play (getSubscriptionV2).
 *  3. Si es válido, su id ofuscado es sha256(uid) (o no tiene), y el token aparece en UN solo uid
 *     (y no está ya reclamado por otro), escribe verified_plan_tier / verified_plan_expires_at y crea
 *     la reclamación ai_sub_tokens/{sha256(token)} para ese uid.
 *  4. Un token en varios uid NO se vincula: se reporta en `conflicts`.
 *  5. Con dryRun:false borra purchase_token de todos los documentos (salvo los que no se pudieron
 *     consultar por un error temporal de Play, para poder reintentar).
 *
 * Todo lo que toca Firestore o Play se inyecta (ver test/subscriptionMigration.test.js).
 */
const { sha256, parseSubscription, mapPlayError, PACKAGE_NAME } = require("./aiCredits");
const { PLAN_TIER_RANK, buildPlanQuotaFields } = require("./identityGovernance");

const SETTINGS_RUBROS = ["HOTEL", "PRODUCTS", "LOANS"];
const TIER_RANK = PLAN_TIER_RANK;

/** Prefijo corto del hash para los reportes (nunca se devuelve el token). */
function shortHash(token) {
  return sha256(token).slice(0, 12);
}

/**
 * Lee de Firestore todos los documentos con `purchase_token` (raíz del usuario y sus settings).
 * Si se pasa `stats`, cuenta lo recorrido (para distinguir "no hay tokens" de "no se leyó nada")
 * y las cuentas que la app marcó ACTIVE sin token: esas solo conservan el plan público por la
 * transición LEGACY_SUBSCRIPTION_FALLBACK.
 * @returns {Promise<Array<{uid: string, ref: object, path: string, token: string}>>}
 */
async function collectTokenEntries(db, { pageSize = 300, stats = null } = {}) {
  const st = stats || {};
  st.usersScanned = st.usersScanned || 0;
  st.settingsDocsScanned = st.settingsDocsScanned || 0;
  st.activeWithoutToken = st.activeWithoutToken || [];
  const entries = [];
  let last = null;
  for (;;) {
    let q = db.collection("users").orderBy("__name__").limit(pageSize);
    if (last) q = q.startAfter(last);
    const page = await q.get();
    if (page.empty) break;
    const settingsRefs = [];
    const activeNoToken = new Set();
    const withToken = new Set();
    for (const doc of page.docs) {
      st.usersScanned += 1;
      const data = doc.data() || {};
      const token = String(data.purchase_token || "").trim();
      if (token) {
        entries.push({ uid: doc.id, ref: doc.ref, path: doc.ref.path, token });
        withToken.add(doc.id);
      } else if (String(data.subscription_status || "").trim().toUpperCase() === "ACTIVE") {
        activeNoToken.add(doc.id);
      }
      for (const rubro of SETTINGS_RUBROS) {
        settingsRefs.push({ uid: doc.id, ref: doc.ref.collection("settings").doc(rubro) });
      }
    }
    if (settingsRefs.length) {
      const snaps = await db.getAll(...settingsRefs.map((s) => s.ref));
      snaps.forEach((snap, i) => {
        if (!snap.exists) return;
        st.settingsDocsScanned += 1;
        const token = String((snap.data() || {}).purchase_token || "").trim();
        if (token) {
          entries.push({ uid: settingsRefs[i].uid, ref: snap.ref, path: snap.ref.path, token });
          withToken.add(settingsRefs[i].uid);
        }
      });
    }
    for (const uid of activeNoToken) if (!withToken.has(uid)) st.activeWithoutToken.push(uid);
    last = page.docs[page.docs.length - 1];
    if (page.docs.length < pageSize) break;
  }
  return entries;
}

/** ¿Es mejor `a` que `b` como plan a escribir? Vigente > rango > vencimiento. */
function betterPlan(a, b) {
  if (!b) return true;
  if (a.active !== b.active) return a.active;
  const ra = TIER_RANK[a.tier] || 0;
  const rb = TIER_RANK[b.tier] || 0;
  if (ra !== rb) return ra > rb;
  return a.expiresAt > b.expiresAt;
}

/**
 * Núcleo de la migración.
 * @param {object} deps
 * @param {object} deps.db Firestore (o doble con collection().doc().get/set/update)
 * @param {object} deps.playClient { getSubscriptionV2(pkg, token) }
 * @param {() => number} [deps.now]
 * @param {() => any} deps.deleteField Centinela de borrado (FieldValue.delete en producción)
 * @param {Array} [deps.entries] Entradas ya leídas (si no, se leen con collectTokenEntries)
 * @param {boolean} [deps.dryRun=true]
 */
async function runMigrateSubscriptions({
  db,
  playClient,
  now = () => Date.now(),
  deleteField,
  entries = null,
  dryRun = true,
}) {
  if (!playClient || typeof playClient.getSubscriptionV2 !== "function") {
    const e = new Error("Google Play no está configurado.");
    e.code = "PLAY_API_NOT_CONFIGURED";
    throw e;
  }
  const ts = now();
  const scan = { usersScanned: null, settingsDocsScanned: null, activeWithoutToken: [] };
  const list = entries || (await collectTokenEntries(db, { stats: scan }));

  // token → { uids:Set, entries:[] }
  const byToken = new Map();
  for (const e of list) {
    if (!e || !e.token || !e.uid) continue;
    if (!byToken.has(e.token)) byToken.set(e.token, { uids: new Set(), entries: [] });
    const g = byToken.get(e.token);
    g.uids.add(e.uid);
    g.entries.push(e);
  }

  const summary = {
    dryRun: dryRun !== false,
    reviewed: { documents: list.length, tokens: byToken.size, users: new Set(list.map((e) => e.uid)).size },
    // Lo recorrido (null si las entradas vinieron ya leídas) y las cuentas ACTIVE sin token.
    scanned: { users: scan.usersScanned, settingsDocs: scan.settingsDocsScanned },
    activeWithoutToken: scan.activeWithoutToken.slice(0, 200),
    activeWithoutTokenCount: scan.activeWithoutToken.length,
    linked: [],
    conflicts: [],
    invalid: [],
    errors: [],
    deleted: 0,
    toDelete: 0,
  };

  const keepPaths = new Set(); // no borrar: error temporal de Play
  const bestByUid = new Map(); // uid → plan
  const claims = []; // { tokenHash, uid }

  for (const [token, group] of byToken) {
    const hash = sha256(token);
    const uids = [...group.uids].sort();
    if (uids.length > 1) {
      summary.conflicts.push({ tokenHash: shortHash(token), uids, reason: "MISMO_TOKEN_EN_VARIAS_CUENTAS" });
      continue;
    }
    const uid = uids[0];

    let sub;
    try {
      sub = await playClient.getSubscriptionV2(PACKAGE_NAME, token);
    } catch (err) {
      const mapped = mapPlayError(err);
      if (mapped.code === "PLAY_API_NOT_CONFIGURED") {
        // Sin permisos en Play: no tiene sentido seguir (todo saldría inválido).
        throw mapped;
      }
      if (mapped.code === "INVALID_PURCHASE") {
        summary.invalid.push({ uid, tokenHash: shortHash(token), reason: "PLAY_NO_RECONOCE_EL_TOKEN" });
      } else {
        summary.errors.push({ uid, tokenHash: shortHash(token), reason: mapped.code });
        group.entries.forEach((e) => keepPaths.add(e.path));
      }
      continue;
    }

    const play = parseSubscription(sub, ts);
    if (play.obfuscatedAccountId && play.obfuscatedAccountId !== sha256(uid)) {
      summary.invalid.push({ uid, tokenHash: shortHash(token), reason: "ID_OFUSCADO_DE_OTRA_CUENTA" });
      continue;
    }
    if (!play.tier) {
      summary.invalid.push({ uid, tokenHash: shortHash(token), reason: "PRODUCTO_NO_ES_UN_PLAN" });
      continue;
    }

    const claimSnap = await db.collection("ai_sub_tokens").doc(hash).get();
    if (claimSnap.exists && (claimSnap.data() || {}).uid !== uid) {
      summary.conflicts.push({
        tokenHash: shortHash(token),
        uids: [uid, (claimSnap.data() || {}).uid].sort(),
        reason: "YA_RECLAMADO_POR_OTRA_CUENTA",
      });
      continue;
    }

    const plan = {
      tier: play.tier,
      active: play.active,
      // Si Play no la da por vigente, el vencimiento no puede quedar en el futuro.
      expiresAt: play.active ? play.expiresAt : Math.min(play.expiresAt, ts),
    };
    if (betterPlan(plan, bestByUid.get(uid))) bestByUid.set(uid, plan);
    if (!claimSnap.exists) claims.push({ tokenHash: hash, uid });
    summary.linked.push({ uid, tokenHash: shortHash(token), tier: plan.tier, active: plan.active, expiresAt: plan.expiresAt });
  }

  const deletable = list.filter((e) => !keepPaths.has(e.path));
  // Un mismo documento puede tener una sola entrada; deduplicar por si acaso.
  const deletePaths = new Map();
  for (const e of deletable) deletePaths.set(e.path, e.ref);
  summary.toDelete = deletePaths.size;

  if (!summary.dryRun) {
    for (const [uid, plan] of bestByUid) {
      await db
        .collection("users")
        .doc(uid)
        .set(
          {
            verified_plan_tier: plan.tier,
            verified_plan_expires_at: plan.expiresAt,
            verified_plan_migrated_at: ts,
            ...buildPlanQuotaFields(plan.active ? plan.tier : "FREE"),
          },
          { merge: true }
        );
    }
    for (const c of claims) {
      await db
        .collection("ai_sub_tokens")
        .doc(c.tokenHash)
        .set({ uid: c.uid, createdAt: ts, source: "MIGRATION" }, { merge: true });
    }
    for (const ref of deletePaths.values()) {
      await ref.update({ purchase_token: deleteField() });
      summary.deleted += 1;
    }
  }

  summary.linkedCount = summary.linked.length;
  summary.conflictsCount = summary.conflicts.length;
  summary.invalidCount = summary.invalid.length;
  summary.errorsCount = summary.errors.length;
  return summary;
}

module.exports = {
  SETTINGS_RUBROS,
  collectTokenEntries,
  runMigrateSubscriptions,
};
