/**
 * Proyección pública de `users/{uid}` hacia `user_directory/{uid}` (sin PII: ni correo ni teléfono).
 * La usa `syncUserDirectoryOnWrite` para escribir el directorio solo cuando algo visible cambia.
 */

const identityGovernance = require("./identityGovernance");

/**
 * Entrada pública de `user_directory/{uid}` para los datos de `users/{uid}`, sin `updatedAt`.
 * `null` = el usuario no debe aparecer en el directorio.
 */
function buildUserDirectoryProjection(uid, after, now) {
  if (!after) return null;
  const accountStatus = String(after.accountStatus || "ACTIVE").toUpperCase();
  const isBanned = Boolean(after.is_banned || after.isBanned);
  const allowDirectorySearch =
    after.allowDirectorySearch !== undefined ? Boolean(after.allowDirectorySearch) : true;

  if (
    isBanned ||
    !allowDirectorySearch ||
    accountStatus === "DELETED" ||
    accountStatus === "MERGED" ||
    accountStatus === "ONBOARDING"
  ) {
    return null;
  }

  const email = identityGovernance.normalizeEmail(after.email || after.user_email || "");
  const rawName = identityGovernance.resolveCanonicalUserName(after);
  const displayName = rawName || (email ? email.split("@")[0] : "");
  if (identityGovernance.isPlaceholderName(displayName)) return null;

  const username = String(after.username || "").trim().toLowerCase();
    const photoUrl = String(
      after.photoUrl || after.profilePhoto || after.user_photo_url || after.photo || ""
    ).trim();
    const accountRole = String(after.accountRole || "").trim().toUpperCase();
    const businessTitle = String(after.roleLabel || after.businessTitle || "Comprador").trim() || "Comprador";
    const roleShortLabel = String(
      after.roleShortLabel ||
        (accountRole === "BUSINESS_OWNER"
          ? "DUEÑO DE NEGOCIO"
          : accountRole === "COLLABORATOR"
            ? "COLABORADOR"
            : "COMPRADOR")
    ).trim();
    const businessLogoUrl = String(after.businessLogoUrl || after.logoUrl || "").trim();
    const primaryBusinessType = String(after.primaryBusinessType || "").trim().toUpperCase();
    const primaryBusinessName = String(after.primaryBusinessName || "").trim();
    const primaryBusinessOnline = Boolean(after.primaryBusinessOnline);
    const primaryBusinessOwnerUid = String(
      after.primaryBusinessOwnerUid || (primaryBusinessOnline ? uid : "")
    ).trim();
    const publishedStoresCount = Number(
      after.publishedStoresCount !== undefined
        ? after.publishedStoresCount
        : primaryBusinessOnline
          ? 1
          : 0
    );
    const isBusiness = accountRole
      ? accountRole !== "BUYER"
      : primaryBusinessOnline ||
        /dueño|colaborador|gestionando|gestor|titular|tienda|negocio/i.test(businessTitle);
    const shareContactWithFriends = Boolean(after.shareContactWithFriends);
    const messagePrivacy = String(after.messagePrivacy || "EVERYONE_WITH_REQUEST");
    const planAndVerif = identityGovernance.resolvePublicPlanAndVerification(after, now);
    const isVerified = planAndVerif.isVerified;

    const publicBusinessForSearch = primaryBusinessOnline ? primaryBusinessName : "";
    const safeHandleForSearch = identityGovernance.isSafePublicHandle(username, email)
      ? username
      : "";
    const { normalized, prefixes } = identityGovernance.buildDirectorySearchPrefixes(
      displayName,
      publicBusinessForSearch,
      safeHandleForSearch
    );

    return {
        uid,
        displayName,
        username,
        nameNormalized: normalized,
        searchPrefixes: prefixes,
        photoUrl,
        accountRole: accountRole || (isBusiness ? "BUSINESS_OWNER" : "BUYER"),
        roleLabel: businessTitle,
        roleShortLabel,
        businessTitle,
        businessLogoUrl,
        primaryBusinessType,
        primaryBusinessName,
        primaryBusinessOnline,
        primaryBusinessOwnerUid,
        publishedStoresCount,
        isBusiness,
        allowDirectorySearch: true,
        shareContactWithFriends,
        messagePrivacy,
        accountStatus: "ACTIVE",
        publicPlanTier: planAndVerif.publicPlanTier,
        publicPlanExpiresAt: planAndVerif.publicPlanExpiresAt,
        verificationStatus: planAndVerif.verificationStatus,
        isVerified,
        isBanned: false,
    };
}

module.exports = { buildUserDirectoryProjection };
