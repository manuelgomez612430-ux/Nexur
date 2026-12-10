const crypto = require("crypto");
const roleGovernance = require("./roleGovernance");
const privateContact = require("./privateContact");

const PLACEHOLDER_NAMES = new Set([
  "usuario",
  "usuario gomezmart",
  "usuario nexur",
  "amigo",
  "comprador",
  "vendedor",
  "cliente",
  "invitado",
  "user",
  "guest",
]);

const RESERVED_HANDLES = new Set([
  "admin",
  "administrator",
  "soporte",
  "support",
  "sistema",
  "system",
  "gomezmart",
  "nexur",
  "naxor",
  "nexi",
  "oficial",
  "official",
  "help",
  "ayuda",
  "root",
  "moderator",
  "moderador",
  "staff",
]);

function sha256Hex(value) {
  return crypto.createHash("sha256").update(String(value)).digest("hex");
}

function cleanDisplayName(raw) {
  return String(raw || "")
    .replace(/\s*\((admin|dueño|dueno|vendedor|comprador|guest|invitado)\)\s*/gi, "")
    .replace(/\s+/g, " ")
    .trim();
}

function normalizePersonName(raw) {
  return cleanDisplayName(raw)
    .normalize("NFD")
    .replace(/[\u0300-\u036f]/g, "")
    .toLowerCase()
    .replace(/\s+/g, " ")
    .trim();
}

function isPlaceholderName(raw) {
  const norm = normalizePersonName(raw);
  return !norm || norm.length < 2 || PLACEHOLDER_NAMES.has(norm);
}

/**
 * Resuelve el nombre canónico único de un usuario desde `users/{uid}` (y opcionalmente Firebase Auth).
 * Prioridad estricta (espejo 1:1 de CanonicalUserIdentityResolver.kt):
 * `name` -> `user_full_name` -> `fullName` -> `displayName` -> `authUser.displayName`.
 * Jamás permite que un `displayName` legacy obsoleto pise un `name` actualizado.
 */
function resolveCanonicalUserName(userData, authUser = null) {
  const data = userData || {};
  const candidates = [
    data.name,
    data.user_full_name,
    data.fullName,
    data.displayName,
    authUser?.displayName,
  ];
  for (const raw of candidates) {
    const clean = cleanDisplayName(raw);
    if (clean && !isPlaceholderName(clean)) {
      return clean;
    }
  }
  for (const raw of candidates) {
    const clean = cleanDisplayName(raw);
    if (clean) return clean;
  }
  return "";
}

/**
 * Construye el bloque atómico de los 4 alias de nombre sincronizados para `users/{uid}` y `profile/info`.
 */
function buildCanonicalNamePatch(displayName) {
  const clean = cleanDisplayName(displayName);
  if (!clean || isPlaceholderName(clean)) return {};
  return {
    name: clean,
    user_full_name: clean,
    displayName: clean,
    fullName: clean,
  };
}

/**
 * Detecta si `users/{uid}` tiene deriva entre los 4 campos de nombre (`name`, `user_full_name`,
 * `displayName`, `fullName`) respecto al nombre canónico. Permite auto-curación idempotente sin bucles.
 */
function hasNameFieldDrift(userData, canonicalName) {
  const clean = cleanDisplayName(canonicalName);
  if (!clean || isPlaceholderName(clean)) return false;
  const data = userData || {};
  return (
    String(data.name || "").trim() !== clean ||
    String(data.user_full_name || "").trim() !== clean ||
    String(data.displayName || "").trim() !== clean ||
    String(data.fullName || "").trim() !== clean
  );
}

function normalizeEmail(rawEmail) {
  return String(rawEmail || "").trim().toLowerCase();
}

function maskEmail(email) {
  const clean = normalizeEmail(email);
  if (!clean || !clean.includes("@")) return "";
  const [local, domain] = clean.split("@");
  const visible = local.length <= 2 ? local[0] || "*" : local.slice(0, 2);
  return `${visible}***@${domain}`;
}

/**
 * Normaliza un número de teléfono a formato canónico E.164 (por defecto +51 Perú si son 9 dígitos locales).
 */
function normalizePhoneE164(rawPhone, defaultCountryDial = "51") {
  const raw = String(rawPhone || "").trim();
  if (!raw) return "";
  const hasPlus = raw.startsWith("+");
  let digits = raw.replace(/\D+/g, "");
  if (!digits) return "";

  if (digits.startsWith("00")) {
    digits = digits.slice(2);
  }

  if (hasPlus) {
    if (digits.length < 8 || digits.length > 15) return "";
    return `+${digits}`;
  }

  // Número móvil local estándar de Perú (9 dígitos iniciando en 9) o con prefijo de país
  if (digits.length === 9 && defaultCountryDial) {
    return `+${defaultCountryDial}${digits}`;
  }
  if (digits.length >= 10 && digits.length <= 15) {
    return `+${digits}`;
  }
  return "";
}

function maskPhone(e164) {
  if (!e164) return "";
  if (e164.length <= 6) return "***";
  return `${e164.slice(0, 4)}***${e164.slice(-3)}`;
}

function isValidUsername(handle) {
  const h = String(handle || "").trim().toLowerCase();
  if (!/^[a-z0-9._]{3,24}$/.test(h)) return false;
  if (h.startsWith(".") || h.endsWith(".") || h.includes("..")) return false;
  if (RESERVED_HANDLES.has(h)) return false;
  return true;
}

function generateBaseUsername(displayName, email, uid) {
  const normName = normalizePersonName(displayName)
    .replace(/[^a-z0-9 ]+/g, "")
    .trim();
  let candidate = normName.replace(/\s+/g, ".").replace(/\.+/g, ".");
  if (candidate.length < 3) {
    const emailLocal = normalizeEmail(email)
      .split("@")[0]
      .replace(/[^a-z0-9._]+/g, "");
    candidate = emailLocal;
  }
  candidate = candidate.replace(/^\.+|\.+$/g, "").slice(0, 22).replace(/\.+$/g, "");
  if (candidate.length < 3 || RESERVED_HANDLES.has(candidate)) {
    const suffix = String(uid || "usr").toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 6);
    candidate = `nexur.${suffix || "user"}`;
  }
  return candidate;
}

function isSafePublicHandle(handle, email = "") {
  const clean = String(handle || "").trim().toLowerCase().replace(/^@+/, "");
  if (!isValidUsername(clean)) return false;
  if (clean.includes("@")) return false;
  const emailLocal = normalizeEmail(email).split("@")[0]?.trim() || "";
  if (emailLocal && emailLocal.length >= 3) {
    const compactHandle = clean.replace(/[._-]/g, "");
    const compactEmail = emailLocal.replace(/[._-]/g, "");
    if (compactHandle === compactEmail) return false;
  }
  return true;
}

function buildDirectorySearchPrefixes(name, businessName = "", username = "") {
  const clean = normalizePersonName(name);
  const prefixes = new Set();

  const addTokenPrefixes = (text, minLen = 1, maxWordLen = 12, maxFullLen = 15) => {
    const norm = normalizePersonName(text);
    if (!norm) return;
    const words = norm.split(" ").filter((w) => w.length > 0);
    for (const w of words) {
      const maxLen = Math.min(w.length, maxWordLen);
      for (let i = minLen; i <= maxLen; i++) {
        prefixes.add(w.slice(0, i));
      }
    }
    const maxFull = Math.min(norm.length, maxFullLen);
    for (let i = minLen; i <= maxFull; i++) {
      prefixes.add(norm.slice(0, i));
    }
  };

  addTokenPrefixes(clean, 1, 12, 15);

  // Indexar nombre de negocio publicado (si existe) para búsqueda rápida por tienda.
  // NUNCA indexar correo electrónico ni partes del correo (protección estricta de PII).
  const safeBusiness = String(businessName || "").trim();
  if (safeBusiness && !safeBusiness.includes("@")) {
    addTokenPrefixes(safeBusiness, 2, 12, 15);
  }

  const handle = String(username || "").trim().toLowerCase().replace(/^@+/, "");
  if (handle.length >= 3 && isValidUsername(handle) && !handle.includes("@")) {
    const maxH = Math.min(handle.length, 15);
    for (let i = 2; i <= maxH; i++) {
      prefixes.add(handle.slice(0, i));
    }
  }
  return { normalized: clean, prefixes: Array.from(prefixes).slice(0, 60) };
}

async function listAllAuthUsers(auth) {
  const usersMap = new Map();
  let pageToken = undefined;
  do {
    const page = await auth.listUsers(1000, pageToken);
    for (const u of page.users) {
      usersMap.set(u.uid, u);
    }
    pageToken = page.pageToken;
  } while (pageToken);
  return usersMap;
}

function resolveUniqueHandleInSet(base, takenHandles, uid) {
  let candidate = base;
  if (isValidUsername(candidate) && !takenHandles.has(candidate)) {
    takenHandles.add(candidate);
    return candidate;
  }
  for (let i = 2; i <= 999; i++) {
    const next = `${base.slice(0, 20)}${i}`;
    if (isValidUsername(next) && !takenHandles.has(next)) {
      takenHandles.add(next);
      return next;
    }
  }
  const fallback = `u.${String(uid).toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 10)}`;
  takenHandles.add(fallback);
  return fallback;
}

/**
 * Motor central de Reconciliación Auth <-> Firestore (`users`, `user_directory`, `usernames`, `identity_claims`).
 * En modo `dryRun: true` realiza 0 escrituras y devuelve una auditoría forense completa.
 */
async function runReconcileUserDirectory(adminSdk, options = {}) {
  const dryRun = options.dryRun !== false;
  const assignMissingUsernames = options.assignMissingUsernames !== false;
  const backfillAuthUsersWithoutDoc = options.backfillAuthUsersWithoutDoc === true;
  const db = adminSdk.firestore();
  const auth = adminSdk.auth();
  const now = Date.now();

  const [authUsersMap, usersSnap, directorySnap, usernamesSnap, contactsByUid] = await Promise.all([
    listAllAuthUsers(auth),
    db.collection("users").get(),
    db.collection("user_directory").get(),
    db.collection("usernames").get(),
    privateContact.loadAllPrivateContacts(db),
  ]);

  const usersByUid = new Map();
  for (const doc of usersSnap.docs) {
    // PII desde users/{uid}/private/contact; la raíz solo como respaldo (cuentas sin migrar).
    usersByUid.set(doc.id, privateContact.overlayContact(doc.data() || {}, contactsByUid.get(doc.id)));
  }

  const dirByUid = new Map();
  for (const doc of directorySnap.docs) {
    dirByUid.set(doc.id, doc.data() || {});
  }

  const takenHandles = new Set();
  const handleByUid = new Map();
  for (const doc of usernamesSnap.docs) {
    const data = doc.data() || {};
    takenHandles.add(doc.id);
    if (data.uid) handleByUid.set(data.uid, doc.id);
  }

  const authSummary = {
    totalAuthUsers: authUsersMap.size,
    nonAnonymousAuthUsers: 0,
    anonymousAuthUsers: 0,
    disabledAuthUsers: 0,
  };

  for (const u of authUsersMap.values()) {
    const isAnon = !u.providerData || u.providerData.length === 0;
    if (isAnon) authSummary.anonymousAuthUsers += 1;
    else authSummary.nonAnonymousAuthUsers += 1;
    if (u.disabled) authSummary.disabledAuthUsers += 1;
  }

  const orphanGhostUsers = [];
  const orphanDirectoryOnly = [];
  const anonymousInFirestore = [];
  const incompleteOnboarding = [];
  const bannedOrInactive = [];
  const activeUsers = [];
  const missingInDirectory = [];
  const missingUsername = [];
  const authUsersWithoutFirestoreDoc = [];

  // Mapas para detección de duplicados reales entre cuentas activas
  const byEmailMap = new Map();
  const byPhoneMap = new Map();
  const byNormalizedNameMap = new Map();

  const nameDrifts = [];

  // 1. Revisar documentos de `users/{uid}`
  for (const [uid, data] of usersByUid.entries()) {
    const authUser = authUsersMap.get(uid);
    const rawName = resolveCanonicalUserName(data, authUser);
    const email = normalizeEmail(data.email || data.user_email || authUser?.email || "");
    const phoneE164 = normalizePhoneE164(data.phone || data.user_phone || authUser?.phoneNumber || "");
    const accountStatus = String(data.accountStatus || "").toUpperCase();
    const isBanned = Boolean(data.is_banned || data.isBanned);
    const inDirectory = dirByUid.has(uid);

    if (!authUser) {
      if (accountStatus === "DELETED" && !inDirectory) {
        bannedOrInactive.push({
          uid,
          displayName: rawName || "(sin nombre)",
          emailMasked: maskEmail(email),
          reason: "ORPHAN_ALREADY_DELETED",
          inDirectory: false,
        });
        continue;
      }
      orphanGhostUsers.push({
        uid,
        displayName: rawName || "(sin nombre)",
        emailMasked: maskEmail(email),
        inDirectory,
        accountStatus: accountStatus || "LEGACY",
      });
      continue;
    }

    const providers = (authUser.providerData || []).map((p) => p.providerId);
    const isAnon = providers.length === 0;

    if (isAnon) {
      anonymousInFirestore.push({
        uid,
        displayName: rawName || "(anónimo)",
        inDirectory,
      });
      continue;
    }

    if (authUser.disabled || isBanned || accountStatus === "DELETED" || accountStatus === "MERGED") {
      bannedOrInactive.push({
        uid,
        displayName: rawName || "(sin nombre)",
        emailMasked: maskEmail(email),
        reason: authUser.disabled ? "AUTH_DISABLED" : isBanned ? "BANNED" : accountStatus,
        inDirectory,
      });
      continue;
    }

    if (isPlaceholderName(rawName) || !email) {
      incompleteOnboarding.push({
        uid,
        displayName: rawName || "(vacío)",
        emailMasked: maskEmail(email),
        providers,
        inDirectory,
      });
      continue;
    }

    const existingHandle = String(data.username || handleByUid.get(uid) || "").trim().toLowerCase();
    const photoUrl = String(
      data.photoUrl || data.user_photo_url || data.profilePhoto || authUser.photoURL || ""
    ).trim();
    const businessTitle = String(data.businessTitle || "Comprador").trim() || "Comprador";
    const businessLogoUrl = String(data.businessLogoUrl || data.logoUrl || "").trim();
    const allowDirectorySearch =
      data.allowDirectorySearch !== undefined ? Boolean(data.allowDirectorySearch) : true;
    const shareContactWithFriends = Boolean(data.shareContactWithFriends);
    const messagePrivacy = String(data.messagePrivacy || "EVERYONE_WITH_REQUEST");
    const planAndVerif = resolvePublicPlanAndVerification(data, now);
    const isVerified = planAndVerif.isVerified;
    const nameNorm = normalizePersonName(rawName);

    const record = {
      uid,
      displayName: rawName,
      nameNormalized: nameNorm,
      email,
      emailMasked: maskEmail(email),
      phoneE164,
      phoneMasked: maskPhone(phoneE164),
      username: existingHandle,
      providers,
      hasPhoto: Boolean(photoUrl),
      photoUrl,
      businessTitle,
      businessLogoUrl,
      allowDirectorySearch,
      shareContactWithFriends,
      messagePrivacy,
      publicPlanTier: planAndVerif.publicPlanTier,
      publicPlanExpiresAt: planAndVerif.publicPlanExpiresAt,
      verificationStatus: planAndVerif.verificationStatus,
      isVerified,
      inDirectory,
      creationTime: authUser.metadata?.creationTime || "",
      lastSignInTime: authUser.metadata?.lastSignInTime || "",
    };

    activeUsers.push(record);
    if (hasNameFieldDrift(data, rawName)) {
      nameDrifts.push({
        uid,
        canonicalName: rawName,
        fields: {
          name: String(data.name || ""),
          user_full_name: String(data.user_full_name || ""),
          displayName: String(data.displayName || ""),
          fullName: String(data.fullName || ""),
          directoryDisplayName: String(dirByUid.get(uid)?.displayName || ""),
        },
      });
    }
    if (!inDirectory) missingInDirectory.push(uid);
    if (!existingHandle) missingUsername.push(uid);

    if (email) {
      if (!byEmailMap.has(email)) byEmailMap.set(email, []);
      byEmailMap.get(email).push(record);
    }
    if (phoneE164) {
      if (!byPhoneMap.has(phoneE164)) byPhoneMap.set(phoneE164, []);
      byPhoneMap.get(phoneE164).push(record);
    }
    if (nameNorm) {
      if (!byNormalizedNameMap.has(nameNorm)) byNormalizedNameMap.set(nameNorm, []);
      byNormalizedNameMap.get(nameNorm).push(record);
    }
  }

  // 2. Documentos que existen en `user_directory` pero NO tienen doc en `users/` o Auth
  for (const [uid, dData] of dirByUid.entries()) {
    if (!usersByUid.has(uid)) {
      orphanDirectoryOnly.push({
        uid,
        displayName: String(dData.displayName || "(sin nombre)"),
        existsInAuth: authUsersMap.has(uid),
      });
    }
  }

  // 3. Usuarios vivos en Auth que no tienen documento en `users/`
  for (const [uid, authUser] of authUsersMap.entries()) {
    const isAnon = !authUser.providerData || authUser.providerData.length === 0;
    if (!isAnon && !authUser.disabled && !usersByUid.has(uid)) {
      authUsersWithoutFirestoreDoc.push({
        uid,
        displayName: authUser.displayName || "(sin nombre)",
        emailMasked: maskEmail(authUser.email || ""),
        providers: (authUser.providerData || []).map((p) => p.providerId),
      });
    }
  }

  const formatClusterItem = (r) => ({
    uid: r.uid,
    displayName: r.displayName,
    username: r.username || "(sin @handle)",
    emailMasked: r.emailMasked,
    phoneMasked: r.phoneMasked,
    providers: r.providers,
    hasPhoto: r.hasPhoto,
    businessTitle: r.businessTitle,
    creationTime: r.creationTime,
    lastSignInTime: r.lastSignInTime,
  });

  const duplicateClustersByEmail = [];
  for (const [email, list] of byEmailMap.entries()) {
    if (list.length > 1) {
      duplicateClustersByEmail.push({
        key: maskEmail(email),
        count: list.length,
        accounts: list.map(formatClusterItem),
      });
    }
  }

  const duplicateClustersByPhone = [];
  for (const [phone, list] of byPhoneMap.entries()) {
    if (list.length > 1) {
      duplicateClustersByPhone.push({
        key: maskPhone(phone),
        count: list.length,
        accounts: list.map(formatClusterItem),
      });
    }
  }

  const sameNameGroups = [];
  for (const [nameNorm, list] of byNormalizedNameMap.entries()) {
    if (list.length > 1) {
      sameNameGroups.push({
        nameNormalized: nameNorm,
        count: list.length,
        accounts: list.map(formatClusterItem),
      });
    }
  }

  // También detectar prefijos similares (ej. "manuel gomez" vs "manuel gomez flores") para transparencia diagnóstica
  const similarNamePairs = [];
  const allActiveNames = Array.from(byNormalizedNameMap.keys());
  for (let i = 0; i < allActiveNames.length; i++) {
    for (let j = i + 1; j < allActiveNames.length; j++) {
      const a = allActiveNames[i];
      const b = allActiveNames[j];
      if (a.length >= 5 && b.length >= 5 && (a.startsWith(`${b} `) || b.startsWith(`${a} `))) {
        similarNamePairs.push({
          nameA: a,
          accountsA: byNormalizedNameMap.get(a).map(formatClusterItem),
          nameB: b,
          accountsB: byNormalizedNameMap.get(b).map(formatClusterItem),
        });
      }
    }
  }

  const mutations = {
    orphansCleanedFromDirectory: 0,
    orphansMarkedDeleted: 0,
    incompleteRemovedFromDirectory: 0,
    authUsersBackfilled: 0,
    usernamesAssigned: 0,
    directorySynced: 0,
    identityClaimsWritten: 0,
    nameDriftsRepaired: 0,
  };

  // Auditoría de roles reales (tanto en dryRun como en ejecución real)
  const roleAudit = [];
  const computedRolesByUid = new Map();
  for (const rec of activeUsers) {
    const [settingsSnap, collabByEmailSnap, collabByUidSnap] = await Promise.all([
      db.collection("users").doc(rec.uid).collection("settings").get(),
      rec.email
        ? db.collection("access_keys").where("email", "==", rec.email).get()
        : Promise.resolve(null),
      db.collection("access_keys").where("uid", "==", rec.uid).get(),
    ]);
    const ownedBusinesses = roleGovernance.extractOwnedBusinessesFromSettingsDocs(settingsSnap.docs);
    const collabDocs = [
      ...(collabByEmailSnap ? collabByEmailSnap.docs : []),
      ...(collabByUidSnap ? collabByUidSnap.docs : []),
    ];
    const rawCollaborations = roleGovernance.extractCollaborationsFromAccessKeyDocs(collabDocs, rec.uid);
    const collaborations = await roleGovernance.enrichCollaborationsWithOnlineStatus(db, rawCollaborations);
    const userDocData = usersByUid.get(rec.uid) || {};
    const canonicalRole = roleGovernance.computeCanonicalRole({
      uid: rec.uid,
      ownedBusinesses,
      collaborations,
      preferredBusinessType: userDocData.preferredBusinessType || userDocData.primaryBusinessType || "",
      now,
    });
    computedRolesByUid.set(rec.uid, canonicalRole);
    roleAudit.push({
      uid: rec.uid,
      displayName: rec.displayName,
      previousTitle: rec.businessTitle,
      nextRole: canonicalRole.accountRole,
      nextLabel: canonicalRole.roleLabel,
      primaryBusinessType: canonicalRole.primaryBusinessType,
      primaryBusinessOnline: canonicalRole.primaryBusinessOnline,
      publishedStoresCount: canonicalRole.publishedStoresCount,
      privateBusinessCount: canonicalRole.privateBusinessCount,
      changed:
        rec.businessTitle !== canonicalRole.roleLabel ||
        Boolean(userDocData.primaryBusinessOnline) !== canonicalRole.primaryBusinessOnline,
    });
  }

  if (!dryRun) {
    let batch = db.batch();
    let opCount = 0;
    const commitIfNeeded = async (force = false) => {
      if (opCount >= 400 || (force && opCount > 0)) {
        await batch.commit();
        batch = db.batch();
        opCount = 0;
      }
    };

    // Limpiar huérfanos sin Auth
    for (const ghost of orphanGhostUsers) {
      batch.set(
        db.collection("users").doc(ghost.uid),
        { accountStatus: "DELETED", orphanedAt: now, updatedAt: now },
        { merge: true }
      );
      opCount += 1;
      mutations.orphansMarkedDeleted += 1;

      if (ghost.inDirectory) {
        batch.delete(db.collection("user_directory").doc(ghost.uid));
        opCount += 1;
        mutations.orphansCleanedFromDirectory += 1;
      }
      await commitIfNeeded();
    }

    // Limpiar docs huérfanos solo en user_directory
    for (const dOnly of orphanDirectoryOnly) {
      batch.delete(db.collection("user_directory").doc(dOnly.uid));
      opCount += 1;
      mutations.orphansCleanedFromDirectory += 1;
      await commitIfNeeded();
    }

    // Limpiar anónimos, incompletos y baneados/eliminados del directorio
    for (const anon of anonymousInFirestore) {
      batch.set(db.collection("users").doc(anon.uid), { accountStatus: "ONBOARDING", updatedAt: now }, { merge: true });
      opCount += 1;
      if (anon.inDirectory) {
        batch.delete(db.collection("user_directory").doc(anon.uid));
        opCount += 1;
        mutations.incompleteRemovedFromDirectory += 1;
      }
      await commitIfNeeded();
    }

    for (const inc of incompleteOnboarding) {
      batch.set(db.collection("users").doc(inc.uid), { accountStatus: "ONBOARDING", updatedAt: now }, { merge: true });
      opCount += 1;
      if (inc.inDirectory) {
        batch.delete(db.collection("user_directory").doc(inc.uid));
        opCount += 1;
        mutations.incompleteRemovedFromDirectory += 1;
      }
      await commitIfNeeded();
    }

    for (const inactive of bannedOrInactive) {
      if (inactive.inDirectory) {
        batch.delete(db.collection("user_directory").doc(inactive.uid));
        opCount += 1;
        mutations.incompleteRemovedFromDirectory += 1;
      }
      await commitIfNeeded();
    }

    // Sincronizar cuentas activas + asignar @username faltantes + reconciliar rol canónico + registrar claims
    for (const rec of activeUsers) {
      let handle = rec.username;
      if (!handle && assignMissingUsernames) {
        const base = generateBaseUsername(rec.displayName, rec.email, rec.uid);
        handle = resolveUniqueHandleInSet(base, takenHandles, rec.uid);
        batch.set(
          db.collection("usernames").doc(handle),
          { uid: rec.uid, handle, createdAt: now },
          { merge: true }
        );
        opCount += 1;
        mutations.usernamesAssigned += 1;
      }

      const canonicalRole =
        computedRolesByUid.get(rec.uid) ||
        roleGovernance.computeCanonicalRole({ uid: rec.uid, now });

      const publicBusinessForSearch = canonicalRole.primaryBusinessOnline
        ? canonicalRole.primaryBusinessName
        : "";
      const safeHandleForSearch = isSafePublicHandle(handle, rec.email) ? handle : "";
      const { normalized, prefixes } = buildDirectorySearchPrefixes(
        rec.displayName,
        publicBusinessForSearch,
        safeHandleForSearch
      );

      const userDocDataForDrift = usersByUid.get(rec.uid) || {};
      const hadNameDrift = hasNameFieldDrift(userDocDataForDrift, rec.displayName);
      const userRoleUpdate = {
        accountStatus: "ACTIVE",
        ...buildCanonicalNamePatch(rec.displayName),
        ...(handle ? { username: handle } : {}),
        ...canonicalRole,
        updatedAt: now,
      };
      if (hadNameDrift) {
        mutations.nameDriftsRepaired += 1;
      }
      batch.set(db.collection("users").doc(rec.uid), userRoleUpdate, { merge: true });
      batch.set(
        db.collection("users").doc(rec.uid).collection("profile").doc("info"),
        userRoleUpdate,
        { merge: true }
      );
      opCount += 2;
      if (rec.phoneE164) {
        // El teléfono va a la bóveda privada, nunca al documento público.
        batch.set(
          privateContact.contactRef(db, rec.uid),
          { phoneE164: rec.phoneE164, uid: rec.uid, updatedAt: now },
          { merge: true }
        );
        opCount += 1;
      }

      if (rec.allowDirectorySearch) {
        batch.set(
          db.collection("user_directory").doc(rec.uid),
          {
            uid: rec.uid,
            displayName: rec.displayName,
            username: handle || "",
            nameNormalized: normalized,
            searchPrefixes: prefixes,
            photoUrl: rec.photoUrl,
            accountRole: canonicalRole.accountRole,
            roleLabel: canonicalRole.roleLabel,
            roleShortLabel: canonicalRole.roleShortLabel,
            businessTitle: canonicalRole.businessTitle,
            businessLogoUrl: canonicalRole.businessLogoUrl,
            primaryBusinessType: canonicalRole.primaryBusinessType,
            primaryBusinessName: canonicalRole.primaryBusinessName,
            primaryBusinessOnline: canonicalRole.primaryBusinessOnline,
            primaryBusinessOwnerUid: canonicalRole.primaryBusinessOwnerUid,
            publishedStoresCount: canonicalRole.publishedStoresCount,
            isBusiness: canonicalRole.isBusiness,
            allowDirectorySearch: true,
            shareContactWithFriends: rec.shareContactWithFriends,
            messagePrivacy: rec.messagePrivacy,
            accountStatus: "ACTIVE",
            publicPlanTier: rec.publicPlanTier || "FREE",
            publicPlanExpiresAt: rec.publicPlanExpiresAt || 0,
            verificationStatus: rec.verificationStatus || "NONE",
            isVerified: Boolean(rec.isVerified),
            isBanned: false,
            updatedAt: now,
          },
          { merge: true }
        );
        opCount += 1;
        mutations.directorySynced += 1;
      } else if (rec.inDirectory) {
        batch.delete(db.collection("user_directory").doc(rec.uid));
        opCount += 1;
      }

      if (rec.phoneE164) {
        const phoneClaimId = `phone_${sha256Hex(rec.phoneE164)}`;
        batch.set(
          db.collection("identity_claims").doc(phoneClaimId),
          { uid: rec.uid, type: "PHONE_E164", updatedAt: now },
          { merge: true }
        );
        opCount += 1;
        mutations.identityClaimsWritten += 1;
      }
      if (rec.email) {
        const emailClaimId = `email_${sha256Hex(rec.email)}`;
        batch.set(
          db.collection("identity_claims").doc(emailClaimId),
          { uid: rec.uid, type: "EMAIL", updatedAt: now },
          { merge: true }
        );
        opCount += 1;
        mutations.identityClaimsWritten += 1;
      }

      await commitIfNeeded();
    }

    // Backfill opcional de usuarios reales en Auth con nombre y correo que aún no tenían doc en `users/`
    if (backfillAuthUsersWithoutDoc) {
      for (const missing of authUsersWithoutFirestoreDoc) {
        const authUser = authUsersMap.get(missing.uid);
        if (!authUser) continue;
        const cleanName = cleanDisplayName(authUser.displayName || "");
        const email = normalizeEmail(authUser.email || "");
        if (isPlaceholderName(cleanName) || !email) continue;

        const base = generateBaseUsername(cleanName, email, missing.uid);
        const handle = resolveUniqueHandleInSet(base, takenHandles, missing.uid);
        const photoUrl = String(authUser.photoURL || "").trim();
        const safeHandleForSearch = isSafePublicHandle(handle, email) ? handle : "";
        const { normalized, prefixes } = buildDirectorySearchPrefixes(
          cleanName,
          "",
          safeHandleForSearch
        );

        batch.set(
          db.collection("usernames").doc(handle),
          { uid: missing.uid, handle, createdAt: now },
          { merge: true }
        );
        opCount += 1;
        mutations.usernamesAssigned += 1;

        const userProfile = {
          uid: missing.uid,
          ...buildCanonicalNamePatch(cleanName),
          username: handle,
          ...(photoUrl ? { photoUrl, user_photo_url: photoUrl } : {}),
          businessTitle: "Comprador",
          allowDirectorySearch: true,
          shareContactWithFriends: false,
          messagePrivacy: "EVERYONE_WITH_REQUEST",
          accountStatus: "ACTIVE",
          updatedAt: now,
        };

        batch.set(db.collection("users").doc(missing.uid), userProfile, { merge: true });
        batch.set(
          privateContact.contactRef(db, missing.uid),
          { email, user_email: email, uid: missing.uid, updatedAt: now },
          { merge: true }
        );
        opCount += 1;
        batch.set(
          db.collection("users").doc(missing.uid).collection("profile").doc("info"),
          userProfile,
          { merge: true }
        );
        batch.set(
          db.collection("user_directory").doc(missing.uid),
          {
            uid: missing.uid,
            displayName: cleanName,
            username: handle,
            nameNormalized: normalized,
            searchPrefixes: prefixes,
            photoUrl,
            businessTitle: "Comprador",
            businessLogoUrl: "",
            isBusiness: false,
            allowDirectorySearch: true,
            shareContactWithFriends: false,
            messagePrivacy: "EVERYONE_WITH_REQUEST",
            accountStatus: "ACTIVE",
            isVerified: false,
            isBanned: false,
            updatedAt: now,
          },
          { merge: true }
        );
        batch.set(
          db.collection("identity_claims").doc(`email_${sha256Hex(email)}`),
          { uid: missing.uid, type: "EMAIL", updatedAt: now },
          { merge: true }
        );
        opCount += 4;
        mutations.authUsersBackfilled += 1;
        mutations.directorySynced += 1;
        mutations.identityClaimsWritten += 1;

        await commitIfNeeded();
      }
    }

    await commitIfNeeded(true);
  }

  return {
    dryRun,
    executedAt: new Date(now).toISOString(),
    summary: {
      ...authSummary,
      totalUsersDocsInFirestore: usersByUid.size,
      totalDirectoryDocsInFirestore: dirByUid.size,
      activeValidAccounts: activeUsers.length,
      orphanGhostAccountsCount: orphanGhostUsers.length,
      orphanDirectoryOnlyCount: orphanDirectoryOnly.length,
      anonymousInFirestoreCount: anonymousInFirestore.length,
      incompleteOnboardingCount: incompleteOnboarding.length,
      bannedOrInactiveCount: bannedOrInactive.length,
      authUsersWithoutFirestoreDocCount: authUsersWithoutFirestoreDoc.length,
      missingInDirectoryCount: missingInDirectory.length,
      missingUsernameCount: missingUsername.length,
      duplicateEmailClustersCount: duplicateClustersByEmail.length,
      duplicatePhoneClustersCount: duplicateClustersByPhone.length,
      sameNameGroupsCount: sameNameGroups.length,
      similarNamePairsCount: similarNamePairs.length,
      nameDriftCount: nameDrifts.length,
    },
    details: {
      orphanGhostUsers,
      orphanDirectoryOnly,
      anonymousInFirestore,
      incompleteOnboarding,
      bannedOrInactive,
      authUsersWithoutFirestoreDoc,
      duplicateClustersByEmail,
      duplicateClustersByPhone,
      sameNameGroups,
      similarNamePairs,
      nameDrifts,
      roleAudit,
    },
    mutations,
  };
}

const BUSINESS_DATA_SUBCOLLECTIONS = new Set([
  "settings",
  "inventory",
  "products",
  "sales",
  "expenses",
  "debtors",
  "debt_details",
  "customers",
  "providers",
  "cash_sessions",
  "business_debts",
  "movement_logs",
  "accounts",
  "commitments",
  "loans",
  "loan_clients",
  "loan_installments",
  "loan_payments",
  "loan_budgets",
  "loan_expenses",
  "loan_expenses_sys",
  "hotel_rooms",
  "hotel_bookings",
  "hotel_charges",
  "hotel_payments",
  "hotel_maintenance",
  "hotel_clients",
  "hotel_layouts",
  "hotel_room_layouts",
  "hotel_tools",
  "hotel_extra_products",
  "orders",
  "booking_requests",
]);

async function inspectUserSubcollections(db, uid) {
  try {
    const cols = await db.collection("users").doc(uid).listCollections();
    const names = cols.map((c) => c.id).sort();
    const businessCollections = names.filter((n) => BUSINESS_DATA_SUBCOLLECTIONS.has(n));
    return {
      subcollections: names,
      businessCollections,
      hasBusinessData: businessCollections.length > 0,
    };
  } catch (err) {
    console.warn(`inspectUserSubcollections(${uid}) warning:`, err?.message || err);
    return {
      subcollections: [],
      businessCollections: [],
      hasBusinessData: false,
    };
  }
}

function parseTimestampMs(raw) {
  if (!raw) return 0;
  if (typeof raw === "number" && Number.isFinite(raw)) return raw;
  if (typeof raw === "string") {
    const parsed = Date.parse(raw);
    return Number.isFinite(parsed) ? parsed : 0;
  }
  if (typeof raw === "object") {
    if (typeof raw.toMillis === "function") return raw.toMillis();
    if (typeof raw._seconds === "number") return raw._seconds * 1000;
    if (typeof raw.seconds === "number") return raw.seconds * 1000;
  }
  return 0;
}

/**
 * Motor forense de salud de cuentas para el Panel Web SuperAdmin (`auditUsersHealth`).
 * Cruza Firebase Auth + `users/` + `user_directory/` + `usernames/` + `admins/` + `marketplace_stores/`
 * e inspecciona subcolecciones en cuentas sospechosas para recomendar acciones seguras sin falsos positivos.
 * Solo lectura: 0 escrituras.
 */
async function runAuditUsersHealth(adminSdk, options = {}) {
  const includeSubcollectionsCheck = options.includeSubcollectionsCheck !== false;
  const db = adminSdk.firestore();
  const auth = adminSdk.auth();
  const now = Date.now();

  const [authUsersMap, usersSnap, directorySnap, usernamesSnap, adminsSnap, storesSnap, contactsByUid] =
    await Promise.all([
      listAllAuthUsers(auth),
      db.collection("users").get(),
      db.collection("user_directory").get(),
      db.collection("usernames").get(),
      db.collection("admins").get(),
      db.collection("marketplace_stores").get().catch(() => ({ docs: [] })),
      privateContact.loadAllPrivateContacts(db),
    ]);

  const usersByUid = new Map();
  for (const doc of usersSnap.docs) {
    // PII desde users/{uid}/private/contact; la raíz solo como respaldo (cuentas sin migrar).
    usersByUid.set(doc.id, privateContact.overlayContact(doc.data() || {}, contactsByUid.get(doc.id)));
  }

  const dirByUid = new Map();
  for (const doc of directorySnap.docs) {
    dirByUid.set(doc.id, doc.data() || {});
  }

  const handleByUid = new Map();
  for (const doc of usernamesSnap.docs) {
    const data = doc.data() || {};
    if (data.uid) handleByUid.set(data.uid, doc.id);
  }

  const adminUids = new Set(adminsSnap.docs.map((d) => d.id));

  const publishedStoresByUid = new Map();
  for (const doc of storesSnap.docs || []) {
    const d = doc.data() || {};
    const ownerUid = String(d.ownerUid || d.userId || d.storeOwnerUid || "").trim();
    if (ownerUid) {
      publishedStoresByUid.set(ownerUid, (publishedStoresByUid.get(ownerUid) || 0) + 1);
    }
  }

  // Universo completo de UIDs conocidos para detectar prefijos truncados (ej. 23-24 chars vs 28 chars)
  const allKnownUids = Array.from(new Set([...usersByUid.keys(), ...authUsersMap.keys()]));

  // 1. Construir ficha base para cada documento de `users/`
  const baseRecords = [];
  const emailGroups = new Map();
  const phoneGroups = new Map();

  for (const [uid, data] of usersByUid.entries()) {
    const authUser = authUsersMap.get(uid) || null;
    const existsInAuth = Boolean(authUser);
    const authProviders = authUser
      ? (authUser.providerData || []).map((p) => p.providerId).filter(Boolean)
      : [];
    const isAnonymousAuth = existsInAuth && authProviders.length === 0;
    const authDisabled = Boolean(authUser?.disabled);

    const rawName = cleanDisplayName(
      data.name ||
        data.user_full_name ||
        data.fullName ||
        data.displayName ||
        authUser?.displayName ||
        ""
    );
    const email = normalizeEmail(data.email || data.user_email || authUser?.email || "");
    const phoneRaw = String(data.phoneE164 || data.phone || data.user_phone || authUser?.phoneNumber || "").trim();
    const phoneE164 = normalizePhoneE164(phoneRaw);
    const username = String(data.username || handleByUid.get(uid) || "")
      .trim()
      .toLowerCase()
      .replace(/^@+/, "");
    const accountStatus = String(data.accountStatus || "").trim().toUpperCase() || "LEGACY";
    const isBanned = Boolean(data.is_banned || data.isBanned);
    const isVerified = Boolean(data.is_verified || data.isVerified || data.isVerifiedOfficial);
    const allowDirectorySearch =
      data.allowDirectorySearch !== undefined ? Boolean(data.allowDirectorySearch) : true;
    const inUserDirectory = dirByUid.has(uid);
    const isSuperAdmin = adminUids.has(uid);

    const courtesyTier = String(data.courtesy_plan_tier || "").trim().toUpperCase();
    const courtesyExpiresAt = parseTimestampMs(data.courtesy_expires_at);
    // Plan confiable (cortesía o verified_plan_*), nunca campos que escribe el cliente.
    const trustedPlan = resolvePublicPlanAndVerification(data, now);
    const publicPlanTier = trustedPlan.publicPlanTier;
    const hasActiveCourtesy =
      isPaidPlanTier(courtesyTier) &&
      courtesyExpiresAt > now;
    const hasActivePlan = isPaidPlanTier(publicPlanTier);
    const planLabel = hasActiveCourtesy
      ? `${courtesyTier} (Cortesía)`
      : hasActivePlan
        ? publicPlanTier
        : "FREE";

    const publishedStoresCount =
      publishedStoresByUid.get(uid) || Number(data.publishedStoresCount || 0) || 0;
    const privateBusinessCount = Number(data.privateBusinessCount || 0) || 0;
    const roleLabel = String(data.roleLabel || data.businessTitle || "Comprador").trim() || "Comprador";
    const lastAppActiveAt = parseTimestampMs(data.lastAppActiveAt);
    const appVersion = String(data.appVersion || "").trim();
    const onboardingCompleted = Boolean(data.onboardingCompleted);
    const creationTimeMs = parseTimestampMs(authUser?.metadata?.creationTime || data.createdAt);
    const lastSignInTimeMs = parseTimestampMs(authUser?.metadata?.lastSignInTime);

    // Detectar si este UID es un prefijo truncado de otro UID más largo (ej: 23-24 chars vs 28 chars)
    let truncatedOfUid = null;
    if (uid.length >= 16) {
      const longerMatches = allKnownUids.filter(
        (other) => other.length > uid.length && other.startsWith(uid)
      );
      if (longerMatches.length > 0) {
        longerMatches.sort((a, b) => {
          const aAuth = authUsersMap.has(a) ? 1 : 0;
          const bAuth = authUsersMap.has(b) ? 1 : 0;
          if (aAuth !== bAuth) return bAuth - aAuth;
          const aDir = dirByUid.has(a) ? 1 : 0;
          const bDir = dirByUid.has(b) ? 1 : 0;
          if (aDir !== bDir) return bDir - aDir;
          return b.length - a.length;
        });
        truncatedOfUid = longerMatches[0];
      }
    }

    // Puntaje base de integridad (0..100) antes de comparar duplicados
    let baseScore = 0;
    if (existsInAuth && !isAnonymousAuth && !authDisabled) baseScore += 35;
    if (inUserDirectory) baseScore += 20;
    if (username) baseScore += 15;
    if (phoneE164) baseScore += 10;
    if (!isPlaceholderName(rawName)) baseScore += 5;
    if (lastAppActiveAt > 0 || onboardingCompleted) baseScore += 5;
    if (hasActivePlan || isVerified) baseScore += 10;
    if (publishedStoresCount > 0 || privateBusinessCount > 0) baseScore += 10;
    if (truncatedOfUid) baseScore -= 40;
    if (!existsInAuth) baseScore -= 30;
    if (isAnonymousAuth) baseScore -= 40;
    if (accountStatus === "DELETED" || accountStatus === "MERGED") baseScore -= 50;
    baseScore = Math.max(0, Math.min(100, baseScore));

    const rec = {
      uid,
      displayName: rawName || "(sin nombre)",
      username,
      email,
      emailMasked: maskEmail(email),
      phone: phoneE164 || phoneRaw,
      phoneE164,
      phoneMasked: maskPhone(phoneE164),
      accountStatus,
      isBanned,
      isVerified,
      isSuperAdmin,
      allowDirectorySearch,
      inUserDirectory,
      roleLabel,
      planLabel,
      hasActivePlan,
      publishedStoresCount,
      privateBusinessCount,
      existsInAuth,
      authDisabled,
      isAnonymousAuth,
      authProviders,
      creationTime: authUser?.metadata?.creationTime || "",
      lastSignInTime: authUser?.metadata?.lastSignInTime || "",
      creationTimeMs,
      lastSignInTimeMs,
      lastAppActiveAt,
      appVersion,
      onboardingCompleted,
      mergedIntoUid: String(data.mergedIntoUid || "").trim() || null,
      truncatedOfUid,
      baseScore,
      subcollections: [],
      businessCollections: [],
      hasBusinessData: false,
    };

    baseRecords.push(rec);

    if (email) {
      if (!emailGroups.has(email)) emailGroups.set(email, []);
      emailGroups.get(email).push(rec);
    }
    if (phoneE164) {
      if (!phoneGroups.has(phoneE164)) phoneGroups.set(phoneE164, []);
      phoneGroups.get(phoneE164).push(rec);
    }
  }

  // 2. Identificar registros sospechosos / en clústeres duplicados para inspeccionar sus subcolecciones
  const recordsByUid = new Map(baseRecords.map((r) => [r.uid, r]));
  const uidsToInspect = [];
  for (const r of baseRecords) {
    const inEmailDup = r.email && (emailGroups.get(r.email)?.length || 0) > 1;
    const inPhoneDup = r.phoneE164 && (phoneGroups.get(r.phoneE164)?.length || 0) > 1;
    const suspicious =
      Boolean(r.truncatedOfUid) ||
      !r.existsInAuth ||
      r.isAnonymousAuth ||
      !r.inUserDirectory ||
      !r.username ||
      r.accountStatus === "DELETED" ||
      r.accountStatus === "MERGED" ||
      inEmailDup ||
      inPhoneDup;
    if (suspicious) {
      uidsToInspect.push(r.uid);
    }
  }

  if (includeSubcollectionsCheck && uidsToInspect.length > 0) {
    const CHUNK = 10;
    for (let i = 0; i < uidsToInspect.length; i += CHUNK) {
      const slice = uidsToInspect.slice(i, i + CHUNK);
      const results = await Promise.all(slice.map((u) => inspectUserSubcollections(db, u)));
      slice.forEach((u, idx) => {
        const rec = recordsByUid.get(u);
        if (rec) {
          rec.subcollections = results[idx].subcollections;
          rec.businessCollections = results[idx].businessCollections;
          rec.hasBusinessData = results[idx].hasBusinessData;
        }
      });
    }
  }

  // Función determinista para elegir la cuenta primaria ganadora dentro de un grupo duplicado
  const pickPrimaryInGroup = (group) => {
    const sorted = [...group].sort((a, b) => {
      if (a.isSuperAdmin !== b.isSuperAdmin) return a.isSuperAdmin ? -1 : 1;
      const aAuthOk = a.existsInAuth && !a.isAnonymousAuth && !a.authDisabled ? 1 : 0;
      const bAuthOk = b.existsInAuth && !b.isAnonymousAuth && !b.authDisabled ? 1 : 0;
      if (aAuthOk !== bAuthOk) return bAuthOk - aAuthOk;
      if (a.hasBusinessData !== b.hasBusinessData) return a.hasBusinessData ? -1 : 1;
      if (a.publishedStoresCount !== b.publishedStoresCount) {
        return b.publishedStoresCount - a.publishedStoresCount;
      }
      if (a.hasActivePlan !== b.hasActivePlan) return a.hasActivePlan ? -1 : 1;
      if (a.baseScore !== b.baseScore) return b.baseScore - a.baseScore;
      if (a.inUserDirectory !== b.inUserDirectory) return a.inUserDirectory ? -1 : 1;
      if (Boolean(a.username) !== Boolean(b.username)) return a.username ? -1 : 1;
      if (Boolean(a.phoneE164) !== Boolean(b.phoneE164)) return a.phoneE164 ? -1 : 1;
      if (a.lastSignInTimeMs !== b.lastSignInTimeMs) return b.lastSignInTimeMs - a.lastSignInTimeMs;
      return b.uid.length - a.uid.length;
    });
    return sorted[0];
  };

  // Precomputar ganadores de clústeres de email y teléfono
  const primaryByEmail = new Map();
  for (const [em, list] of emailGroups.entries()) {
    if (list.length > 1) primaryByEmail.set(em, pickPrimaryInGroup(list));
  }
  const primaryByPhone = new Map();
  for (const [ph, list] of phoneGroups.entries()) {
    if (list.length > 1) primaryByPhone.set(ph, pickPrimaryInGroup(list));
  }

  // 3. Clasificar cada usuario con severidad, categoría, razones legibles y recomendación segura
  const auditedUsers = baseRecords.map((r) => {
    const reasons = [];
    let category = "HEALTHY";
    let severity = "OK"; // OK | INFO | WARNING | CRITICAL
    let recommendedAction = "KEEP"; // KEEP | DELETE_GHOST | MERGE_INTO_PRIMARY | SYNC_TO_DIRECTORY | REVIEW
    let primaryCandidate = null;

    const emailWinner = r.email ? primaryByEmail.get(r.email) : null;
    const phoneWinner = r.phoneE164 ? primaryByPhone.get(r.phoneE164) : null;
    const isSecondaryEmailDup = Boolean(emailWinner && emailWinner.uid !== r.uid);
    const isSecondaryPhoneDup = Boolean(phoneWinner && phoneWinner.uid !== r.uid);

    if (r.truncatedOfUid) {
      primaryCandidate = recordsByUid.get(r.truncatedOfUid) || {
        uid: r.truncatedOfUid,
        displayName: authUsersMap.get(r.truncatedOfUid)?.displayName || r.truncatedOfUid,
      };
    } else if (isSecondaryEmailDup) {
      primaryCandidate = emailWinner;
    } else if (isSecondaryPhoneDup) {
      primaryCandidate = phoneWinner;
    } else if (r.mergedIntoUid) {
      primaryCandidate = recordsByUid.get(r.mergedIntoUid) || {
        uid: r.mergedIntoUid,
        displayName: r.mergedIntoUid,
      };
    }

    // Recopilar señales explicativas
    if (r.truncatedOfUid) {
      reasons.push(
        `UID truncado (${r.uid.length} caracteres): es prefijo de la cuenta real ${r.truncatedOfUid}.`
      );
    }
    if (!r.existsInAuth) {
      reasons.push("No existe en Firebase Authentication (documento huérfano en Firestore).");
    } else if (r.isAnonymousAuth) {
      reasons.push("Cuenta anónima de invitado filtrada en la colección users/.");
    } else if (r.authDisabled) {
      reasons.push("La cuenta está deshabilitada en Firebase Authentication.");
    }
    if (r.accountStatus === "DELETED" || r.accountStatus === "MERGED") {
      reasons.push(`Marcada previamente como ${r.accountStatus} (registro residual en users/).`);
    }
    if (isSecondaryEmailDup && emailWinner) {
      reasons.push(
        `Correo duplicado con la cuenta principal "${emailWinner.displayName}" (${emailWinner.uid}).`
      );
    }
    if (isSecondaryPhoneDup && phoneWinner) {
      reasons.push(
        `Teléfono duplicado con la cuenta principal "${phoneWinner.displayName}" (${phoneWinner.uid}).`
      );
    }
    if (!r.inUserDirectory && !r.isBanned && r.allowDirectorySearch) {
      reasons.push("No aparece en user_directory (la App Android no la muestra como usuario activo).");
    }
    if (!r.username) {
      reasons.push("Sin @username asignado.");
    }
    if (!r.phoneE164) {
      reasons.push("Sin número de teléfono registrado.");
    }
    if (r.hasBusinessData) {
      reasons.push(
        `ATENCIÓN: Contiene subcolecciones de negocio (${r.businessCollections.join(", ")}). Revisar antes de eliminar.`
      );
    }
    if (r.hasActivePlan) {
      reasons.push(`ATENCIÓN: Tiene plan activo (${r.planLabel}).`);
    }

    // Reglas de clasificación por prioridad
    if (r.isSuperAdmin) {
      category = "HEALTHY";
      severity = "OK";
      recommendedAction = "KEEP";
    } else if (r.accountStatus === "DELETED" || r.accountStatus === "MERGED") {
      category = "ALREADY_DELETED_OR_MERGED";
      severity = "CRITICAL";
      recommendedAction = r.hasBusinessData ? "REVIEW" : "DELETE_GHOST";
    } else if (r.truncatedOfUid) {
      category = "TRUNCATED_UID_GHOST";
      severity = "CRITICAL";
      recommendedAction = r.hasBusinessData ? "REVIEW" : "DELETE_GHOST";
    } else if (!r.existsInAuth) {
      category = "ORPHAN_NO_AUTH";
      severity = "CRITICAL";
      recommendedAction = r.hasBusinessData ? "REVIEW" : "DELETE_GHOST";
    } else if (r.isAnonymousAuth) {
      category = "ANONYMOUS_GHOST";
      severity = "CRITICAL";
      recommendedAction = r.hasBusinessData ? "REVIEW" : "DELETE_GHOST";
    } else if (isSecondaryEmailDup) {
      category = "DUPLICATE_EMAIL";
      severity = "CRITICAL";
      recommendedAction = r.hasBusinessData || r.hasActivePlan ? "REVIEW" : "MERGE_INTO_PRIMARY";
    } else if (isSecondaryPhoneDup) {
      category = "DUPLICATE_PHONE";
      severity = "WARNING";
      recommendedAction = r.hasBusinessData || r.hasActivePlan ? "REVIEW" : "MERGE_INTO_PRIMARY";
    } else if (
      isPlaceholderName(r.displayName) ||
      !r.email ||
      (!r.inUserDirectory && !r.username && !r.phoneE164 && !r.onboardingCompleted)
    ) {
      category = "INCOMPLETE_ONBOARDING";
      severity = "WARNING";
      recommendedAction = r.hasBusinessData ? "SYNC_TO_DIRECTORY" : "REVIEW";
    } else if (!r.inUserDirectory && !r.isBanned && !r.authDisabled && r.allowDirectorySearch) {
      category = "MISSING_IN_DIRECTORY";
      severity = "INFO";
      recommendedAction = "SYNC_TO_DIRECTORY";
    } else {
      category = "HEALTHY";
      severity = "OK";
      recommendedAction = "KEEP";
    }

    const safeToDelete =
      !r.isSuperAdmin &&
      !r.hasBusinessData &&
      r.publishedStoresCount === 0 &&
      !r.hasActivePlan &&
      !r.isVerified &&
      (category === "TRUNCATED_UID_GHOST" ||
        category === "ORPHAN_NO_AUTH" ||
        category === "ANONYMOUS_GHOST" ||
        category === "ALREADY_DELETED_OR_MERGED" ||
        (category === "DUPLICATE_EMAIL" && !r.existsInAuth) ||
        (category === "INCOMPLETE_ONBOARDING" &&
          !r.inUserDirectory &&
          !r.username &&
          !r.phoneE164 &&
          r.lastAppActiveAt === 0));

    const badgeMap = {
      HEALTHY: "Cuenta Real",
      TRUNCATED_UID_GHOST: "Fantasma (UID Truncado)",
      ORPHAN_NO_AUTH: "Fantasma (Sin Auth)",
      ANONYMOUS_GHOST: "Invitado Filtrado",
      ALREADY_DELETED_OR_MERGED: "Residual Eliminada/Fusionada",
      DUPLICATE_EMAIL: "Duplicado por Correo",
      DUPLICATE_PHONE: "Duplicado por Teléfono",
      INCOMPLETE_ONBOARDING: "Registro Incompleto",
      MISSING_IN_DIRECTORY: "Falta en Directorio App",
    };

    const healthScore =
      category === "HEALTHY"
        ? Math.max(70, r.baseScore)
        : category === "MISSING_IN_DIRECTORY"
          ? Math.max(55, r.baseScore)
          : category === "INCOMPLETE_ONBOARDING"
            ? Math.min(45, r.baseScore)
            : Math.min(25, r.baseScore);

    return {
      uid: r.uid,
      displayName: r.displayName,
      username: r.username,
      email: r.email,
      emailMasked: r.emailMasked,
      phone: r.phone,
      phoneE164: r.phoneE164,
      accountStatus: r.accountStatus,
      isBanned: r.isBanned,
      isVerified: r.isVerified,
      isSuperAdmin: r.isSuperAdmin,
      roleLabel: r.roleLabel,
      planLabel: r.planLabel,
      hasActivePlan: r.hasActivePlan,
      publishedStoresCount: r.publishedStoresCount,
      existsInAuth: r.existsInAuth,
      authDisabled: r.authDisabled,
      isAnonymousAuth: r.isAnonymousAuth,
      authProviders: r.authProviders,
      inUserDirectory: r.inUserDirectory,
      creationTime: r.creationTime,
      lastSignInTime: r.lastSignInTime,
      lastAppActiveAt: r.lastAppActiveAt,
      appVersion: r.appVersion,
      onboardingCompleted: r.onboardingCompleted,
      subcollections: r.subcollections,
      businessCollections: r.businessCollections,
      hasBusinessData: r.hasBusinessData,
      healthScore,
      category,
      badgeLabel: badgeMap[category] || category,
      severity,
      recommendedAction,
      safeToDelete,
      primaryCandidateUid: primaryCandidate?.uid || null,
      primaryCandidateName: primaryCandidate?.displayName || null,
      reasons,
    };
  });

  // Usuarios vivos en Auth sin documento en `users/`
  const authOnlyUsers = [];
  for (const [uid, authUser] of authUsersMap.entries()) {
    const providers = (authUser.providerData || []).map((p) => p.providerId).filter(Boolean);
    if (providers.length > 0 && !authUser.disabled && !usersByUid.has(uid)) {
      authOnlyUsers.push({
        uid,
        displayName: cleanDisplayName(authUser.displayName || "") || "(sin nombre)",
        email: normalizeEmail(authUser.email || ""),
        providers,
        creationTime: authUser.metadata?.creationTime || "",
        lastSignInTime: authUser.metadata?.lastSignInTime || "",
      });
    }
  }

  // Ordenar: CRITICAL -> WARNING -> INFO -> OK
  const severityRank = { CRITICAL: 0, WARNING: 1, INFO: 2, OK: 3 };
  auditedUsers.sort((a, b) => {
    const rDiff = (severityRank[a.severity] ?? 9) - (severityRank[b.severity] ?? 9);
    if (rDiff !== 0) return rDiff;
    return a.healthScore - b.healthScore;
  });

  const byCategory = {};
  const usersByUidResult = {};
  let healthyCount = 0;
  let criticalCount = 0;
  let warningCount = 0;
  let infoCount = 0;
  let safeToPurgeCount = 0;

  for (const u of auditedUsers) {
    byCategory[u.category] = (byCategory[u.category] || 0) + 1;
    usersByUidResult[u.uid] = u;
    if (u.severity === "OK") healthyCount += 1;
    else if (u.severity === "CRITICAL") criticalCount += 1;
    else if (u.severity === "WARNING") warningCount += 1;
    else if (u.severity === "INFO") infoCount += 1;
    if (u.safeToDelete) safeToPurgeCount += 1;
  }

  return {
    executedAt: new Date(now).toISOString(),
    summary: {
      totalUsersInFirestore: usersByUid.size,
      totalActiveInDirectory: dirByUid.size,
      totalAuthUsers: authUsersMap.size,
      healthyCount,
      flaggedCount: auditedUsers.length - healthyCount,
      criticalCount,
      warningCount,
      infoCount,
      safeToPurgeCount,
      authOnlyUsersCount: authOnlyUsers.length,
      byCategory,
    },
    users: auditedUsers,
    usersByUid: usersByUidResult,
    authOnlyUsers,
  };
}

/**
 * Estructura canónica de 5 planes de GoMezMart (`FREE`, `BASIC`, `PRO`, `BUSINESS`, `VIP`)
 * con 100 % retrocompatibilidad para códigos legacy (`PRO_15` -> `PRO`, `VIP_30` / `PREMIUM` -> `BUSINESS`).
 */
const CANONICAL_PLAN_TIERS = Object.freeze(["FREE", "BASIC", "PRO", "BUSINESS", "VIP"]);

const PLAN_TIER_RANK = Object.freeze({
  FREE: 0,
  BASIC: 1,
  PRO: 2,
  PRO_15: 2,
  BUSINESS: 3,
  VIP_30: 3,
  PREMIUM: 3,
  VIP: 4,
});

const PLAN_QUOTAS = Object.freeze({
  FREE: Object.freeze({
    storageLimitMb: 20,
    maxCollaborators: 0,
    monthlyAiCredits: 0,
    sunatMonthlyQuota: 25,
    canUseCustomTicketLogo: false,
    canUseRealtimeSync: false,
  }),
  BASIC: Object.freeze({
    storageLimitMb: 150,
    maxCollaborators: 0,
    monthlyAiCredits: 15,
    sunatMonthlyQuota: 250,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: false,
  }),
  PRO: Object.freeze({
    storageLimitMb: 500,
    maxCollaborators: 2,
    monthlyAiCredits: 40,
    sunatMonthlyQuota: 500,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  }),
  BUSINESS: Object.freeze({
    storageLimitMb: 1536,
    maxCollaborators: 5,
    monthlyAiCredits: 100,
    sunatMonthlyQuota: 1500,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  }),
  VIP: Object.freeze({
    storageLimitMb: 5120,
    maxCollaborators: 15,
    monthlyAiCredits: 250,
    sunatMonthlyQuota: 5000,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  }),
});

/**
 * Precios oficiales de los planes en PEN (referencia; el cobro real lo fija Google Play).
 * Deben coincidir con BillingManager.PLAN_FALLBACK_PRICES de la app.
 */
const PLAN_PRICES_PEN = Object.freeze({
  FREE: 0,
  BASIC: 19.9,
  PRO: 29.9,
  BUSINESS: 89.9,
  VIP: 179.9,
});

/** Normaliza cualquier código de plan (nuevo o legacy) a uno de los 5 tiers canónicos. */
function normalizePlanTier(rawTier) {
  const clean = String(rawTier || "").trim().toUpperCase();
  switch (clean) {
    case "BASIC":
      return "BASIC";
    case "PRO":
    case "PRO_15":
      return "PRO";
    case "BUSINESS":
    case "VIP_30":
    case "PREMIUM":
      return "BUSINESS";
    case "VIP":
      return "VIP";
    default:
      return "FREE";
  }
}

/** Devuelve true si el código corresponde a un plan de pago/cortesía válido (nuevo o legacy). */
function isPaidPlanTier(rawTier) {
  const clean = String(rawTier || "").trim().toUpperCase();
  return (PLAN_TIER_RANK[clean] || 0) > 0;
}

/** Devuelve las cuotas oficiales del plan (acepta los 5 tiers canónicos y los alias legacy). */
function getPlanQuotas(tier) {
  const canonical = normalizePlanTier(tier);
  return { ...PLAN_QUOTAS[canonical] };
}

/** Campos aditivos de cuota proyectados en `users/{uid}` al verificar un plan. */
function buildPlanQuotaFields(tier) {
  const q = getPlanQuotas(tier);
  return {
    storage_limit_mb: q.storageLimitMb,
    max_collaborators: q.maxCollaborators,
    sunat_quota_monthly: q.sunatMonthlyQuota,
  };
}

/**
 * Días que la Verificación Oficial (`✓`) sigue visible después de que vence el plan.
 * Pasado ese plazo se pausa (nunca se borra) y vuelve sola al renovar.
 * Mismo valor en la app: `UserPlanVisualHelper.VERIFICATION_GRACE_DAYS`.
 */
const VERIFICATION_GRACE_DAYS = 30;
const VERIFICATION_GRACE_MS = VERIFICATION_GRACE_DAYS * 24 * 60 * 60 * 1000;

/**
 * Último vencimiento conocido de un plan del titular (Play verificado o cortesía), en ms.
 * 0 si nunca tuvo un plan con fecha (entonces no hay periodo de gracia).
 */
function resolveLastPlanExpiryMs(data = {}) {
  return Math.max(
    0,
    parseTimestampMs(data.verified_plan_expires_at) || 0,
    parseTimestampMs(data.courtesy_expires_at) || 0
  );
}

/**
 * Periodo de gracia de la verificación: con plan vigente no aplica; sin plan, dura hasta
 * `último vencimiento + VERIFICATION_GRACE_DAYS`. Sin vencimiento conocido no hay gracia.
 */
function resolveVerificationGrace(data = {}, hasPaidOrCourtesyPlan = false, now = Date.now()) {
  if (hasPaidOrCourtesyPlan) return { inGrace: false, graceUntil: 0 };
  const lastExpiry = resolveLastPlanExpiryMs(data);
  if (!lastExpiry) return { inGrace: false, graceUntil: 0 };
  const graceUntil = lastExpiry + VERIFICATION_GRACE_MS;
  return { inGrace: graceUntil > now, graceUntil };
}

/**
 * Resuelve de forma determinística el plan público (`FREE` | `BASIC` | `PRO` | `BUSINESS` | `VIP`
 * y códigos legacy `PRO_15` | `VIP_30` | `PREMIUM`) y la Verificación Oficial (`isVerified`),
 * completamente desacoplados:
 * - Tener un plan de pago JAMÁS otorga `isVerified = true` por sí solo.
 * - Si un usuario aprobado deja vencer su plan, `isVerified` sigue activo
 *   `VERIFICATION_GRACE_DAYS` días (`verificationGraceUntil`); luego se pausa (`false`, sin
 *   borrar la aprobación) y se reactiva sola al renovar.
 */
/**
 * Transición: mientras no se ejecute la migración real (adminMigrateSubscriptions con
 * dryRun:false), una cuenta sin plan verificado ni cortesía conserva el plan de
 * subscription_status ACTIVE + subscription_tier, como hasta ahora. Así nadie que paga pierde
 * su plan público antes de vincularlo. No abre nada nuevo (es el comportamiento anterior).
 * Apagada el 2 dic 2026: la simulación no encontró tokens y las 4 cuentas ACTIVE sin token eran de prueba.
 */
const LEGACY_SUBSCRIPTION_FALLBACK = false;

function resolvePublicPlanAndVerification(
  data = {},
  now = Date.now(),
  { legacySubscriptionFallback = LEGACY_SUBSCRIPTION_FALLBACK } = {}
) {
  const revoked =
    data.verification_revoked === true ||
    String(data.verification_revoked || "").toLowerCase() === "true";

  let publicPlanTier = "FREE";
  let publicPlanExpiresAt = 0;

  if (!revoked) {
    // Solo cuentan la cortesía del SuperAdmin y el plan que el servidor verificó con Google
    // Play (verified_plan_*). `subscription_status` / `subscription_tier` los escribe el
    // cliente y se ignoran: con ellos cualquiera se daba un plan gratis.
    const rank = PLAN_TIER_RANK;
    const courtesyTier = String(data.courtesy_plan_tier || "").trim().toUpperCase();
    const courtesyExp = parseTimestampMs(data.courtesy_expires_at);
    const verifiedTier = String(data.verified_plan_tier || "").trim().toUpperCase();
    const verifiedExp = parseTimestampMs(data.verified_plan_expires_at);

    if (rank[courtesyTier] && courtesyExp > now) {
      publicPlanTier = courtesyTier;
      publicPlanExpiresAt = courtesyExp;
    }
    if (rank[verifiedTier] && verifiedExp > now) {
      const current = rank[publicPlanTier] || 0;
      if (rank[verifiedTier] > current || (rank[verifiedTier] === current && verifiedExp > publicPlanExpiresAt)) {
        publicPlanTier = verifiedTier;
        publicPlanExpiresAt = verifiedExp;
      }
    }
    if (legacySubscriptionFallback && publicPlanTier === "FREE") {
      const subStatus = String(data.subscription_status || "").trim().toUpperCase();
      const subTier = String(data.subscription_tier || "").trim().toUpperCase();
      if (subStatus === "ACTIVE" && rank[subTier]) {
        publicPlanTier = subTier;
        publicPlanExpiresAt = 0;
      }
    }
  }

  const rawStatus = String(data.verificationStatus || data.verification_status || "")
    .trim()
    .toUpperCase();
  const explicitOfficial =
    data.isVerifiedOfficial === true ||
    String(data.isVerifiedOfficial || "").toLowerCase() === "true" ||
    data.is_verified_official === true ||
    String(data.is_verified_official || "").toLowerCase() === "true";
  const legacyVerified =
    data.isVerified === true ||
    String(data.isVerified || "").toLowerCase() === "true" ||
    data.is_verified === true ||
    String(data.is_verified || "").toLowerCase() === "true";

  let verificationStatus = "NONE";
  if (revoked) {
    verificationStatus = "REVOKED";
  } else if (rawStatus) {
    verificationStatus = rawStatus;
  } else if (explicitOfficial || legacyVerified) {
    verificationStatus = "APPROVED";
  }

  const hasPaidOrCourtesyPlan = isPaidPlanTier(publicPlanTier);
  const grace = revoked
    ? { inGrace: false, graceUntil: 0 }
    : resolveVerificationGrace(data, hasPaidOrCourtesyPlan, now);
  const isVerified =
    !revoked && verificationStatus === "APPROVED" && (hasPaidOrCourtesyPlan || grace.inGrace);

  return {
    publicPlanTier,
    canonicalPlanTier: normalizePlanTier(publicPlanTier),
    publicPlanExpiresAt,
    verificationStatus,
    isVerified,
    verificationGraceUntil: isVerified && grace.inGrace ? grace.graceUntil : 0,
  };
}

/**
 * Resuelve el plan del titular y la Verificación Oficial (`✓`) de un negocio (`settings/{RUBRO}` + `users/{uid}`).
 * - El plan (`ownerPlanTier`, `ownerPlanExpiresAt`) siempre deriva del titular del negocio.
 * - La verificación oficial (`isVerified`) es independiente del plan: si el titular deja vencer
 *   su plan, sigue activa `VERIFICATION_GRACE_DAYS` días y luego se pausa (`false`, sin borrarse).
 */
function resolveStorePlanAndVerification(settingsData = {}, userData = {}, now = Date.now()) {
  const ownerState = resolvePublicPlanAndVerification(userData, now);
  const storeRevoked =
    settingsData?.verification_revoked === true ||
    String(settingsData?.verification_revoked || "").toLowerCase() === "true";

  if (ownerState.verificationStatus === "REVOKED" || storeRevoked) {
    return {
      ownerPlanTier: ownerState.publicPlanTier,
      ownerPlanExpiresAt: ownerState.publicPlanExpiresAt,
      verificationStatus: "REVOKED",
      isVerified: false,
      verificationGraceUntil: 0,
    };
  }

  const rawStoreStatus = String(
    settingsData?.verificationStatus || settingsData?.verification_status || ""
  )
    .trim()
    .toUpperCase();
  const storeExplicitOfficial =
    settingsData?.isVerifiedOfficial === true ||
    String(settingsData?.isVerifiedOfficial || "").toLowerCase() === "true" ||
    settingsData?.is_verified_official === true ||
    String(settingsData?.is_verified_official || "").toLowerCase() === "true";
  const ownerHasExplicitStatus = Boolean(
    String(userData?.verificationStatus || userData?.verification_status || "").trim()
  );
  const storeLegacyVerified =
    settingsData?.is_verified === true ||
    String(settingsData?.is_verified || "").toLowerCase() === "true" ||
    settingsData?.isVerified === true ||
    String(settingsData?.isVerified || "").toLowerCase() === "true";

  let verificationStatus = "NONE";
  if (rawStoreStatus) {
    verificationStatus = rawStoreStatus;
  } else if (ownerHasExplicitStatus) {
    verificationStatus = ownerState.verificationStatus;
  } else if (storeExplicitOfficial) {
    verificationStatus = "APPROVED";
  } else if (ownerState.verificationStatus === "APPROVED" || storeLegacyVerified) {
    verificationStatus = "APPROVED";
  }

  const hasPaidOrCourtesyPlan = isPaidPlanTier(ownerState.publicPlanTier);
  const grace = resolveVerificationGrace(userData, hasPaidOrCourtesyPlan, now);
  const isVerified = verificationStatus === "APPROVED" && (hasPaidOrCourtesyPlan || grace.inGrace);

  return {
    ownerPlanTier: ownerState.publicPlanTier,
    ownerCanonicalPlanTier: ownerState.canonicalPlanTier,
    ownerPlanExpiresAt: ownerState.publicPlanExpiresAt,
    verificationStatus,
    isVerified,
    verificationGraceUntil: isVerified && grace.inGrace ? grace.graceUntil : 0,
  };
}

module.exports = {
  sha256Hex,
  cleanDisplayName,
  normalizePersonName,
  isPlaceholderName,
  resolveCanonicalUserName,
  buildCanonicalNamePatch,
  hasNameFieldDrift,
  normalizeEmail,
  normalizePhoneE164,
  isValidUsername,
  generateBaseUsername,
  isSafePublicHandle,
  buildDirectorySearchPrefixes,
  resolveUniqueHandleInSet,
  CANONICAL_PLAN_TIERS,
  PLAN_TIER_RANK,
  PLAN_QUOTAS,
  PLAN_PRICES_PEN,
  normalizePlanTier,
  isPaidPlanTier,
  getPlanQuotas,
  buildPlanQuotaFields,
  resolvePublicPlanAndVerification,
  LEGACY_SUBSCRIPTION_FALLBACK,
  resolveStorePlanAndVerification,
  resolveVerificationGrace,
  resolveLastPlanExpiryMs,
  VERIFICATION_GRACE_DAYS,
  VERIFICATION_GRACE_MS,
  BUSINESS_DATA_SUBCOLLECTIONS,
  inspectUserSubcollections,
  runReconcileUserDirectory,
  runAuditUsersHealth,
};
