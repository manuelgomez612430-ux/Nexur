/**
 * Aviso push al dueño de una tienda/página cuando alguien nuevo la sigue
 * (`users/{storeId}/followers/{followerUid}`).
 * Envía un mensaje data-only (tipo "new_follower") para que Android verifique la cuenta
 * activa y abra la página directamente en su lista de seguidores.
 */
const { collectRecipientTokens, findInvalidTokens } = require("./chatPush");

function cleanText(raw, fallback = "") {
  const value = String(raw || "").trim();
  return value || fallback;
}

/**
 * Construye los datos del aviso de nuevo seguidor. Pura (testeable).
 * @returns {null | {recipientUid, followerUid, storeId, storeName, storeType, followerName, title, message}}
 */
function resolveNewFollowerPush(storeId, followerUid, followerData, fallbackStoreInfo = null) {
  const ownerUid = cleanText(storeId);
  const fUid = cleanText(followerUid);
  if (!ownerUid || !fUid || ownerUid === fUid || !followerData) return null;

  const followerName = cleanText(followerData.name, "Alguien");
  const storeName = cleanText(
    followerData.storeName || (fallbackStoreInfo && fallbackStoreInfo.storeName),
    ""
  );
  const storeType = cleanText(
    followerData.businessType || (fallbackStoreInfo && fallbackStoreInfo.businessType),
    ""
  );

  const title = "⭐ Nuevo seguidor en tu página";
  const message = storeName
    ? `${followerName} empezó a seguir a ${storeName}. Toca para ver tu lista de seguidores.`
    : `${followerName} empezó a seguir tu página en GoMezMart. Toca para ver tu lista de seguidores.`;

  return {
    recipientUid: ownerUid,
    followerUid: fUid,
    storeId: ownerUid,
    storeName,
    storeType,
    followerName,
    title,
    message,
  };
}

function buildNewFollowerPushMessage(push) {
  return {
    data: {
      type: "new_follower",
      recipientUid: String(push.recipientUid || ""),
      followerUid: String(push.followerUid || ""),
      storeId: String(push.storeId || ""),
      storeName: String(push.storeName || ""),
      storeType: String(push.storeType || ""),
      followerName: String(push.followerName || ""),
      title: String(push.title || ""),
      message: String(push.message || ""),
    },
    android: { priority: "high", ttl: 3 * 24 * 60 * 60 * 1000 },
  };
}

async function resolveFallbackStoreInfo(db, storeId, followerUid, userSnap) {
  try {
    const followedSnap = await db
      .collection("users")
      .doc(followerUid)
      .collection("followed_stores")
      .doc(storeId)
      .get();
    if (followedSnap.exists) {
      const sName = cleanText(followedSnap.get("storeName"));
      const sType = cleanText(followedSnap.get("businessType"));
      if (sName || sType) {
        return { storeName: sName, businessType: sType };
      }
    }
  } catch (_) {}

  if (userSnap && userSnap.exists) {
    const data = userSnap.data() || {};
    const sName = cleanText(data.businessName || data.storeName || data.business_name);
    const sType = cleanText(data.businessType || data.business_type);
    if (sName || sType) {
      return { storeName: sName, businessType: sType };
    }
  }
  return null;
}

async function sendNewFollowerPush(admin, storeId, followerUid, followerData) {
  const db = admin.firestore();
  const ownerUid = cleanText(storeId);
  const fUid = cleanText(followerUid);
  if (!ownerUid || !fUid || ownerUid === fUid || !followerData) return null;

  const userRef = db.collection("users").doc(ownerUid);
  const [userSnap, devicesSnap] = await Promise.all([
    userRef.get(),
    userRef.collection("devices").get().catch(() => null),
  ]);

  let fallbackStoreInfo = null;
  if (!cleanText(followerData.storeName)) {
    fallbackStoreInfo = await resolveFallbackStoreInfo(db, ownerUid, fUid, userSnap);
  }

  const push = resolveNewFollowerPush(ownerUid, fUid, followerData, fallbackStoreInfo);
  if (!push) return null;

  const legacyToken = (userSnap.exists && userSnap.get("fcmToken")) || "";
  const deviceDocs = devicesSnap ? devicesSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
  const tokens = collectRecipientTokens(deviceDocs, legacyToken);
  const message = buildNewFollowerPushMessage(push);

  if (tokens.length === 0) {
    // Seguridad: nunca emitir avisos personales a tópicos FCM públicos (`user_{uid}`).
    return { mode: "skipped", reason: "no_tokens", sent: 0 };
  }

  const batch = await admin.messaging().sendEachForMulticast({ ...message, tokens });
  const invalid = new Set(findInvalidTokens(tokens, batch.responses));
  if (invalid.size > 0) {
    await Promise.all(
      deviceDocs
        .filter((d) => invalid.has(String(d.token || "").trim()))
        .map((d) => userRef.collection("devices").doc(d.id).delete().catch(() => {}))
    );
  }
  return { mode: "tokens", sent: batch.successCount, failed: batch.failureCount, removed: invalid.size };
}

module.exports = {
  resolveNewFollowerPush,
  buildNewFollowerPushMessage,
  sendNewFollowerPush,
};
