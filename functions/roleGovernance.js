/**
 * Motor Canónico de Gobernanza de Roles de Usuario (Single Source of Truth - Backend)
 *
 * Reglas aprobadas (v3 - Opción A):
 * 1. Rol Público por Negocio Publicado:
 *    Una cuenta recibe `accountRole = "BUSINESS_OWNER"` y `roleLabel = "Dueño de <Nombre>"`
 *    ÚNICAMENTE cuando posee al menos un negocio propio con nombre real válido,
 *    publicado en el Mercado (`is_online === true`) y no suspendido (`is_banned !== true`).
 * 2. Gestión Privada / Borrador / Tienda Pausada (Opción A):
 *    Mientras un usuario gestiona su negocio en privado, construye su página en borrador
 *    o pausa temporalmente su tienda del Mercado (`is_online = false`), su rol público es
 *    `"BUYER"` (`"Comprador"`, salvo que sea colaborador activo) y se oculta el botón de tienda.
 *    En cuanto vuelve a publicar, recupera automáticamente `"Dueño de <Nombre>"`.
 * 3. Prioridad estricta:
 *    `BUSINESS_OWNER` (publicado) > `COLLABORATOR` (en `access_keys`) > `BUYER` (`"Comprador"`).
 * 4. Protección contra tiendas vacías:
 *    Se proyectan `primaryBusinessType`, `primaryBusinessName`, `primaryBusinessOnline`,
 *    `primaryBusinessOwnerUid` y `publishedStoresCount` para que Directorio y Chats
 *    solo habiliten el enlace a tienda cuando realmente exista una tienda publicada y
 *    abran el documento exacto (`PRODUCTS` / `HOTEL` / `LOANS`).
 */

const VALID_BUSINESS_TYPES = new Set(["PRODUCTS", "HOTEL", "LOANS"]);
const BUSINESS_TYPE_PRIORITY = { HOTEL: 0, PRODUCTS: 1, LOANS: 2 };

const GENERIC_BUSINESS_NAMES = new Set([
  "mi negocio",
  "negocio",
  "sin nombre",
  "nombre del negocio",
  "sistema de tienda",
  "sistema de préstamos",
  "sistema de prestamos",
  "sistema de hospedaje",
  "tienda de productos",
  "hospedaje y hotel",
  "hospedaje y turismo",
  "servicios de préstamos",
  "servicios de prestamos",
  "mi tienda",
  "tienda gomezmart",
]);

function normalizeBusinessType(rawType, fallbackDocId = "") {
  const candidate = String(rawType || fallbackDocId || "").trim().toUpperCase();
  if (VALID_BUSINESS_TYPES.has(candidate)) return candidate;
  const fallback = String(fallbackDocId || "").trim().toUpperCase();
  if (VALID_BUSINESS_TYPES.has(fallback)) return fallback;
  return "";
}

function isMeaningfulBusinessName(rawName) {
  const clean = String(rawName || "").trim();
  if (clean.length < 2) return false;
  const lower = clean.toLowerCase();
  return !GENERIC_BUSINESS_NAMES.has(lower);
}

function parseBoolFlag(val) {
  if (val === true) return true;
  if (typeof val === "string") return val.trim().toLowerCase() === "true";
  return false;
}

function extractOwnedBusinessesFromSettingsDocs(settingsDocs) {
  const byType = new Map();
  for (const doc of settingsDocs || []) {
    const docId = String(doc.id || "").trim();
    if (!docId || docId === "business") continue;
    const data = typeof doc.data === "function" ? doc.data() || {} : doc.data || {};
    const businessType = normalizeBusinessType(data.business_type, docId);
    if (!businessType) continue;

    const name = String(
      data.business_name || data[`${businessType}_name`] || data[`${docId}_name`] || ""
    ).trim();
    if (!isMeaningfulBusinessName(name)) continue;

    const logoUrl = String(
      data.business_logo_url || data[`${businessType}_logo_url`] || data.logoUrl || ""
    ).trim();
    const isOnline =
      parseBoolFlag(data.is_online) ||
      parseBoolFlag(data.is_online_store) ||
      parseBoolFlag(data[`${businessType}_is_online`]);
    const isBanned = parseBoolFlag(data.is_banned) || parseBoolFlag(data.isBanned);

    byType.set(businessType, {
      businessType,
      name,
      logoUrl,
      isOnline: isOnline && !isBanned,
      isBanned,
    });
  }

  return Array.from(byType.values()).sort((a, b) => {
    if (a.isOnline !== b.isOnline) return a.isOnline ? -1 : 1;
    const pa = BUSINESS_TYPE_PRIORITY[a.businessType] ?? 99;
    const pb = BUSINESS_TYPE_PRIORITY[b.businessType] ?? 99;
    if (pa !== pb) return pa - pb;
    return a.name.localeCompare(b.name, "es");
  });
}

function extractCollaborationsFromAccessKeyDocs(accessKeyDocs, uid) {
  const list = [];
  const seen = new Set();
  for (const doc of accessKeyDocs || []) {
    const data = typeof doc.data === "function" ? doc.data() || {} : doc.data || {};
    const ownerId = String(data.ownerId || data.ownerUid || "").trim();
    if (ownerId && ownerId === uid) continue;
    const businessName = String(
      data.businessName || data.collab_business_name || ""
    ).trim();
    const businessType = normalizeBusinessType(data.businessType, "HOTEL") || "HOTEL";
    const key = `${ownerId}|${businessType}|${businessName.toLowerCase()}`;
    if (seen.has(key)) continue;
    seen.add(key);

    list.push({
      ownerId,
      businessType,
      businessName: businessName || "Negocio",
      role: String(data.role || "COLABORADOR").trim(),
      logoUrl: String(data.collab_business_logo || data.businessLogoUrl || "").trim(),
      isOnline: Boolean(data.isOnline),
      isBanned: Boolean(data.isBanned),
    });
  }
  return list;
}

/**
 * Enriquecimiento de colaboraciones: verifica en Firestore si la tienda del propietario
 * está realmente publicada (`is_online === true && !is_banned`) para evitar enlazar tiendas vacías.
 */
async function enrichCollaborationsWithOnlineStatus(db, collaborations = []) {
  if (!collaborations.length) return [];
  const enriched = await Promise.all(
    collaborations.map(async (collab) => {
      if (!collab.ownerId) return { ...collab, isOnline: false, isBanned: false };
      try {
        const settingSnap = await db
          .collection("users")
          .doc(collab.ownerId)
          .collection("settings")
          .doc(collab.businessType)
          .get();
        if (!settingSnap.exists) {
          return { ...collab, isOnline: false, isBanned: false };
        }
        const sData = settingSnap.data() || {};
        const sName = String(sData.business_name || collab.businessName || "").trim();
        const isBanned = parseBoolFlag(sData.is_banned) || parseBoolFlag(sData.isBanned);
        const isOnline =
          (parseBoolFlag(sData.is_online) || parseBoolFlag(sData.is_online_store)) &&
          !isBanned &&
          isMeaningfulBusinessName(sName);
        const logoUrl = String(sData.business_logo_url || collab.logoUrl || "").trim();
        return {
          ...collab,
          businessName: isMeaningfulBusinessName(sName) ? sName : collab.businessName,
          logoUrl,
          isOnline,
          isBanned,
        };
      } catch (_err) {
        return { ...collab, isOnline: false, isBanned: false };
      }
    })
  );
  return enriched.sort((a, b) => {
    if (a.isOnline !== b.isOnline) return a.isOnline ? -1 : 1;
    return a.businessName.localeCompare(b.businessName, "es");
  });
}

/**
 * Resuelve de forma 100% determinista el rol canónico público de una cuenta (Opción A).
 */
function computeCanonicalRole({
  uid = "",
  ownedBusinesses = [],
  collaborations = [],
  preferredBusinessType = "",
  now = Date.now(),
}) {
  const preferred = normalizeBusinessType(preferredBusinessType);

  const validOwned = (ownedBusinesses || []).filter(
    (b) => normalizeBusinessType(b.businessType) && isMeaningfulBusinessName(b.name)
  );
  const publishedOwned = validOwned.filter((b) => Boolean(b.isOnline) && !b.isBanned);
  const privateOwnedCount = validOwned.filter((b) => !b.isOnline && !b.isBanned).length;

  if (publishedOwned.length > 0) {
    const primary =
      (preferred && publishedOwned.find((b) => normalizeBusinessType(b.businessType) === preferred)) ||
      publishedOwned[0];

    const roleLabel = `Dueño de ${primary.name}`;
    return {
      accountRole: "BUSINESS_OWNER",
      roleLabel,
      roleShortLabel: "DUEÑO DE NEGOCIO",
      primaryBusinessType: normalizeBusinessType(primary.businessType),
      primaryBusinessName: primary.name,
      primaryBusinessOnline: true,
      primaryBusinessOwnerUid: String(uid || "").trim(),
      publishedStoresCount: publishedOwned.length,
      ownedBusinessCount: validOwned.length,
      privateBusinessCount: privateOwnedCount,
      activeCollabCount: collaborations.length,
      businessTitle: roleLabel,
      businessLogoUrl: primary.logoUrl || "",
      isBusiness: true,
      roleVersion: 3,
      roleUpdatedAt: now,
    };
  }

  if (collaborations.length > 0) {
    const primaryCollab = collaborations.find((c) => c.isOnline && !c.isBanned) || collaborations[0];
    const hasPublishedCollabStore = Boolean(
      primaryCollab.isOnline && !primaryCollab.isBanned && primaryCollab.ownerId
    );
    const publishedCollabCount = collaborations.filter(
      (c) => c.isOnline && !c.isBanned && c.ownerId
    ).length;
    const roleLabel = `Colaborador en ${primaryCollab.businessName}`;
    return {
      accountRole: "COLLABORATOR",
      roleLabel,
      roleShortLabel: "COLABORADOR",
      primaryBusinessType: hasPublishedCollabStore ? primaryCollab.businessType : "",
      primaryBusinessName: primaryCollab.businessName,
      primaryBusinessOnline: hasPublishedCollabStore,
      primaryBusinessOwnerUid: hasPublishedCollabStore ? primaryCollab.ownerId : "",
      publishedStoresCount: publishedCollabCount,
      ownedBusinessCount: validOwned.length,
      privateBusinessCount: privateOwnedCount,
      activeCollabCount: collaborations.length,
      businessTitle: roleLabel,
      businessLogoUrl: hasPublishedCollabStore ? primaryCollab.logoUrl || "" : "",
      isBusiness: true,
      roleVersion: 3,
      roleUpdatedAt: now,
    };
  }

  return {
    accountRole: "BUYER",
    roleLabel: "Comprador",
    roleShortLabel: "COMPRADOR",
    primaryBusinessType: "",
    primaryBusinessName: "",
    primaryBusinessOnline: false,
    primaryBusinessOwnerUid: "",
    publishedStoresCount: 0,
    ownedBusinessCount: validOwned.length,
    privateBusinessCount: privateOwnedCount,
    activeCollabCount: 0,
    businessTitle: "Comprador",
    businessLogoUrl: "",
    isBusiness: false,
    roleVersion: 3,
    roleUpdatedAt: now,
  };
}

/**
 * Recalcula desde Firestore (`users/{uid}/settings/*` + `access_keys`) y persiste
 * atómicamente el rol canónico en `users/{uid}` y `users/{uid}/profile/info`.
 * El trigger `syncUserDirectoryOnWrite` espejará automáticamente a `user_directory/{uid}`.
 */
async function recomputeAndPersistUserRole(db, uid, options = {}) {
  if (!uid) return null;
  const userRef = db.collection("users").doc(uid);
  const userSnap = await userRef.get();
  if (!userSnap.exists) return null;

  const userData = userSnap.data() || {};
  const status = String(userData.accountStatus || "ACTIVE").toUpperCase();
  if (status === "DELETED" || status === "MERGED") return null;

  // El correo vive en users/{uid}/private/contact; la raíz solo como respaldo (cuentas sin migrar).
  const contact = await require("./privateContact").readPrivate(db, uid);
  const email = String(
    contact.email || contact.user_email || userData.email || userData.user_email || ""
  ).trim().toLowerCase();
  const preferredBusinessType =
    options.preferredBusinessType !== undefined
      ? options.preferredBusinessType
      : String(userData.preferredBusinessType || userData.primaryBusinessType || "");

  const [settingsSnap, collabByEmailSnap, collabByUidSnap] = await Promise.all([
    userRef.collection("settings").get(),
    email ? db.collection("access_keys").where("email", "==", email).get() : Promise.resolve(null),
    db.collection("access_keys").where("uid", "==", uid).get(),
  ]);

  const ownedBusinesses = extractOwnedBusinessesFromSettingsDocs(settingsSnap.docs);
  const collabDocs = [
    ...(collabByEmailSnap ? collabByEmailSnap.docs : []),
    ...(collabByUidSnap ? collabByUidSnap.docs : []),
  ];
  const rawCollaborations = extractCollaborationsFromAccessKeyDocs(collabDocs, uid);
  const collaborations = await enrichCollaborationsWithOnlineStatus(db, rawCollaborations);

  const now = Date.now();
  const rolePayload = computeCanonicalRole({
    uid,
    ownedBusinesses,
    collaborations,
    preferredBusinessType,
    now,
  });

  // Evitar escrituras redundantes si nada relevante cambió (previene loops infinitos de triggers)
  const unchanged =
    userData.accountRole === rolePayload.accountRole &&
    userData.roleLabel === rolePayload.roleLabel &&
    userData.businessTitle === rolePayload.businessTitle &&
    String(userData.primaryBusinessType || "") === rolePayload.primaryBusinessType &&
    String(userData.primaryBusinessName || "") === rolePayload.primaryBusinessName &&
    Boolean(userData.primaryBusinessOnline) === rolePayload.primaryBusinessOnline &&
    String(userData.primaryBusinessOwnerUid || "") === rolePayload.primaryBusinessOwnerUid &&
    Number(userData.publishedStoresCount || 0) === rolePayload.publishedStoresCount &&
    Number(userData.ownedBusinessCount || 0) === rolePayload.ownedBusinessCount &&
    Number(userData.privateBusinessCount || 0) === rolePayload.privateBusinessCount &&
    Number(userData.activeCollabCount || 0) === rolePayload.activeCollabCount &&
    String(userData.businessLogoUrl || "") === rolePayload.businessLogoUrl &&
    Number(userData.roleVersion || 0) >= 3;

  if (unchanged && !options.force) {
    return rolePayload;
  }

  const writePayload = {
    ...rolePayload,
    updatedAt: now,
  };

  const batch = db.batch();
  batch.set(userRef, writePayload, { merge: true });
  batch.set(userRef.collection("profile").doc("info"), writePayload, { merge: true });
  await batch.commit();

  return rolePayload;
}

module.exports = {
  VALID_BUSINESS_TYPES,
  GENERIC_BUSINESS_NAMES,
  normalizeBusinessType,
  isMeaningfulBusinessName,
  parseBoolFlag,
  extractOwnedBusinessesFromSettingsDocs,
  extractCollaborationsFromAccessKeyDocs,
  enrichCollaborationsWithOnlineStatus,
  computeCanonicalRole,
  recomputeAndPersistUserRole,
};
