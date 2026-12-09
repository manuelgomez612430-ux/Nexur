/**
 * Handler de Notificaciones en Tiempo Real de Google Play Billing (RTDN) vía Cloud Pub/Sub.
 *
 * Topic Pub/Sub: `play-billing-rtdn` (`projects/naxor-9d571/topics/play-billing-rtdn`).
 *
 * Responsabilidades:
 *  - Decodificar de forma segura payloads base64 / JSON enviados por Google Play Billing.
 *  - Registrar auditoría limpia en `play_rtdn_events` sin exponer tokens completos (solo hash SHA-256 y prefijo corto).
 *  - Procesar notificaciones de prueba (`testNotification`), suscripciones (`subscriptionNotification`),
 *    compras únicas (`oneTimeProductNotification`) y compras anuladas (`voidedPurchaseNotification`).
 *  - Degradar el plan verificado a `FREE` en revocación/expiración/anulación respetando siempre
 *    cualquier cortesía activa (`courtesy_plan_tier`).
 *  - Marcar `play_rtdn_needs_reverify: true` en renovaciones/recuperaciones para re-verificación segura.
 *
 * Toda dependencia de Firestore/reloj se inyecta en `handlePlayRtdnEvent` para pruebas unitarias determinísticas.
 */
const admin = require("firebase-admin");
const { onMessagePublished } = require("firebase-functions/v2/pubsub");
const { sha256 } = require("./aiCredits");
const {
  buildPlanQuotaFields,
  resolvePublicPlanAndVerification,
  isPaidPlanTier,
} = require("./identityGovernance");

const RTDN_TOPIC = "play-billing-rtdn";
const RTDN_FULL_TOPIC = "projects/naxor-9d571/topics/play-billing-rtdn";
const RTDN_REGION = "us-central1";

/** Mapeo oficial de `subscriptionNotification.notificationType` (1..13) de Google Play RTDN. */
const SUBSCRIPTION_NOTIFICATION_TYPES = Object.freeze({
  1: "SUBSCRIPTION_RECOVERED",
  2: "SUBSCRIPTION_RENEWED",
  3: "SUBSCRIPTION_CANCELED",
  4: "SUBSCRIPTION_PURCHASED",
  5: "SUBSCRIPTION_ON_HOLD",
  6: "SUBSCRIPTION_IN_GRACE_PERIOD",
  7: "SUBSCRIPTION_RESTARTED",
  8: "SUBSCRIPTION_PRICE_CHANGE_CONFIRMED",
  9: "SUBSCRIPTION_DEFERRED",
  10: "SUBSCRIPTION_PAUSED",
  11: "SUBSCRIPTION_PAUSE_SCHEDULE_CHANGED",
  12: "SUBSCRIPTION_REVOKED",
  13: "SUBSCRIPTION_EXPIRED",
});

const ONE_TIME_NOTIFICATION_TYPES = Object.freeze({
  1: "ONE_TIME_PRODUCT_PURCHASED",
  2: "ONE_TIME_PRODUCT_CANCELED",
});

const VOIDED_PRODUCT_TYPES = Object.freeze({
  1: "PRODUCT_TYPE_SUBSCRIPTION",
  2: "PRODUCT_TYPE_ONE_TIME",
});

/** Tipos de suscripción que requieren re-verificación segura contra Google Play API. */
const REVERIFY_NOTIFICATION_TYPES = new Set([1, 2, 4, 7]);

/** Tipos de suscripción que degradan el plan verificado a FREE. */
const DOWNGRADE_NOTIFICATION_TYPES = new Set([12, 13]);

function toFiniteNumberOrNull(value) {
  if (value === null || value === undefined || value === "") return null;
  const n = Number(value);
  return Number.isFinite(n) ? n : null;
}

function cleanStringOrNull(value) {
  if (typeof value !== "string") return null;
  const trimmed = value.trim();
  return trimmed.length > 0 ? trimmed : null;
}

/**
 * Decodifica de forma segura un payload RTDN (base64, JSON string, Buffer o plain object)
 * sin lanzar excepciones no controladas.
 */
function parsePlayRtdnPayload(rawBase64OrJson) {
  const invalid = (error) => ({
    ok: false,
    kind: "invalid",
    eventType: "INVALID_PAYLOAD",
    notificationType: null,
    packageName: null,
    version: null,
    eventTimeMillis: null,
    purchaseToken: null,
    subscriptionId: null,
    sku: null,
    orderId: null,
    productType: null,
    productTypeName: null,
    error,
  });

  if (rawBase64OrJson === null || rawBase64OrJson === undefined) {
    return invalid("EMPTY_PAYLOAD");
  }

  let payload = null;

  if (Buffer.isBuffer(rawBase64OrJson)) {
    const asText = rawBase64OrJson.toString("utf8").trim();
    if (!asText) return invalid("EMPTY_PAYLOAD");
    try {
      payload = JSON.parse(asText);
    } catch (_e1) {
      try {
        const decoded = Buffer.from(asText, "base64").toString("utf8").trim();
        payload = JSON.parse(decoded);
      } catch (_e2) {
        return invalid("INVALID_JSON_OR_BASE64");
      }
    }
  } else if (typeof rawBase64OrJson === "string") {
    const trimmed = rawBase64OrJson.trim();
    if (!trimmed) return invalid("EMPTY_PAYLOAD");

    if (trimmed.startsWith("{")) {
      try {
        payload = JSON.parse(trimmed);
      } catch (_err) {
        return invalid("INVALID_JSON");
      }
    } else {
      // Validar caracteres base64 básicos antes de decodificar
      const normalizedB64 = trimmed.replace(/\s+/g, "");
      if (!/^[A-Za-z0-9+/=_-]+$/.test(normalizedB64)) {
        return invalid("INVALID_BASE64");
      }
      try {
        const decoded = Buffer.from(normalizedB64, "base64").toString("utf8").trim();
        if (!decoded || !decoded.startsWith("{")) {
          return invalid("INVALID_BASE64_JSON");
        }
        payload = JSON.parse(decoded);
      } catch (_err) {
        return invalid("INVALID_BASE64_JSON");
      }
    }
  } else if (typeof rawBase64OrJson === "object" && !Array.isArray(rawBase64OrJson)) {
    payload = rawBase64OrJson;
  } else {
    return invalid("UNSUPPORTED_PAYLOAD_TYPE");
  }

  if (!payload || typeof payload !== "object" || Array.isArray(payload)) {
    return invalid("PAYLOAD_NOT_OBJECT");
  }

  const base = {
    ok: true,
    version: cleanStringOrNull(payload.version),
    packageName: cleanStringOrNull(payload.packageName),
    eventTimeMillis: toFiniteNumberOrNull(payload.eventTimeMillis),
    notificationType: null,
    purchaseToken: null,
    subscriptionId: null,
    sku: null,
    orderId: null,
    productType: null,
    productTypeName: null,
    error: null,
  };

  if (payload.testNotification && typeof payload.testNotification === "object") {
    return {
      ...base,
      kind: "testNotification",
      eventType: "TEST_NOTIFICATION",
      testVersion: cleanStringOrNull(payload.testNotification.version),
    };
  }

  if (payload.subscriptionNotification && typeof payload.subscriptionNotification === "object") {
    const sub = payload.subscriptionNotification;
    const notificationType = toFiniteNumberOrNull(sub.notificationType);
    const eventType =
      notificationType !== null && SUBSCRIPTION_NOTIFICATION_TYPES[notificationType]
        ? SUBSCRIPTION_NOTIFICATION_TYPES[notificationType]
        : "SUBSCRIPTION_UNKNOWN";
    return {
      ...base,
      kind: "subscriptionNotification",
      eventType,
      notificationType,
      purchaseToken: cleanStringOrNull(sub.purchaseToken),
      subscriptionId: cleanStringOrNull(sub.subscriptionId),
    };
  }

  if (payload.oneTimeProductNotification && typeof payload.oneTimeProductNotification === "object") {
    const otp = payload.oneTimeProductNotification;
    const notificationType = toFiniteNumberOrNull(otp.notificationType);
    const eventType =
      notificationType !== null && ONE_TIME_NOTIFICATION_TYPES[notificationType]
        ? ONE_TIME_NOTIFICATION_TYPES[notificationType]
        : "ONE_TIME_PRODUCT_UNKNOWN";
    return {
      ...base,
      kind: "oneTimeProductNotification",
      eventType,
      notificationType,
      purchaseToken: cleanStringOrNull(otp.purchaseToken),
      sku: cleanStringOrNull(otp.sku),
    };
  }

  if (payload.voidedPurchaseNotification && typeof payload.voidedPurchaseNotification === "object") {
    const vp = payload.voidedPurchaseNotification;
    const productType = toFiniteNumberOrNull(vp.productType);
    const productTypeName =
      productType !== null && VOIDED_PRODUCT_TYPES[productType]
        ? VOIDED_PRODUCT_TYPES[productType]
        : "UNKNOWN";
    return {
      ...base,
      kind: "voidedPurchaseNotification",
      eventType: "VOIDED_PURCHASE",
      purchaseToken: cleanStringOrNull(vp.purchaseToken),
      orderId: cleanStringOrNull(vp.orderId),
      productType,
      productTypeName,
    };
  }

  return {
    ...base,
    kind: "unknown",
    eventType: "UNKNOWN",
  };
}

/**
 * Construye el registro limpio de auditoría para `play_rtdn_events`.
 * Nunca incluye el `purchaseToken` en texto plano: solo `tokenHash` (SHA-256) y `tokenPrefix` (12 chars).
 */
function buildRtdnAuditRecord(parsed, nowMs = Date.now()) {
  const safe = parsed && typeof parsed === "object" ? parsed : {};
  const rawToken = cleanStringOrNull(safe.purchaseToken);
  const tokenHash = rawToken ? sha256(rawToken) : null;
  const tokenPrefix = tokenHash ? tokenHash.slice(0, 12) : null;

  return {
    ok: Boolean(safe.ok),
    kind: cleanStringOrNull(safe.kind) || "invalid",
    eventType: cleanStringOrNull(safe.eventType) || "INVALID_PAYLOAD",
    notificationType: toFiniteNumberOrNull(safe.notificationType),
    packageName: cleanStringOrNull(safe.packageName),
    version: cleanStringOrNull(safe.version),
    eventTimeMillis: toFiniteNumberOrNull(safe.eventTimeMillis),
    subscriptionId: cleanStringOrNull(safe.subscriptionId),
    sku: cleanStringOrNull(safe.sku),
    orderId: cleanStringOrNull(safe.orderId),
    productType: toFiniteNumberOrNull(safe.productType),
    tokenHash,
    tokenPrefix,
    error: cleanStringOrNull(safe.error),
    receivedAt: Number.isFinite(nowMs) ? nowMs : Date.now(),
  };
}

/**
 * Busca el documento de usuario propietario de un `purchaseToken`:
 * 1. `users` donde `verified_purchase_token == purchaseToken`
 * 2. `users` donde `last_purchase_token == purchaseToken`
 * 3. Fallback: `ai_sub_tokens/{sha256(purchaseToken)}` -> `users/{uid}`
 */
async function findUserByPurchaseToken(db, purchaseToken) {
  const token = cleanStringOrNull(purchaseToken);
  if (!token || !db || typeof db.collection !== "function") return null;

  const usersCol = db.collection("users");
  if (usersCol && typeof usersCol.where === "function") {
    for (const field of ["verified_purchase_token", "last_purchase_token"]) {
      const snap = await usersCol.where(field, "==", token).limit(1).get();
      if (snap && !snap.empty && Array.isArray(snap.docs) && snap.docs.length > 0) {
        const doc = snap.docs[0];
        return {
          uid: doc.id,
          ref: doc.ref || usersCol.doc(doc.id),
          data: typeof doc.data === "function" ? doc.data() || {} : {},
          matchedBy: field,
        };
      }
    }
  }

  // Fallback por índice de reclamo de tokens de suscripción
  const claimCol = db.collection("ai_sub_tokens");
  if (claimCol && typeof claimCol.doc === "function") {
    const claimSnap = await claimCol.doc(sha256(token)).get();
    if (claimSnap && claimSnap.exists) {
      const uid = cleanStringOrNull((claimSnap.data() || {}).uid);
      if (uid && usersCol && typeof usersCol.doc === "function") {
        const userRef = usersCol.doc(uid);
        const userSnap = await userRef.get();
        if (userSnap && userSnap.exists) {
          return {
            uid,
            ref: userRef,
            data: typeof userSnap.data === "function" ? userSnap.data() || {} : {},
            matchedBy: "ai_sub_tokens",
          };
        }
      }
    }
  }

  return null;
}

/**
 * Procesa un evento RTDN ya parseado:
 *  - Escribe auditoría en `play_rtdn_events`
 *  - Aplica efectos idempotentes sobre `users/{uid}` según el tipo de evento
 */
async function handlePlayRtdnEvent(parsed, deps = {}) {
  const db = deps.db;
  const nowFn = typeof deps.now === "function" ? deps.now : () => Date.now();
  const logger = deps.logger || console;
  const ts = nowFn();

  const auditRecord = buildRtdnAuditRecord(parsed, ts);
  let action = "IGNORED";
  let matchedUid = null;
  let effectivePlanTier = null;
  let courtesyPreserved = false;

  if (!parsed || !parsed.ok) {
    action = "IGNORED_INVALID";
  } else if (parsed.kind === "testNotification") {
    action = "TEST_OK";
  } else if (parsed.kind === "subscriptionNotification" || parsed.kind === "voidedPurchaseNotification") {
    const owner = await findUserByPurchaseToken(db, parsed.purchaseToken);
    if (!owner) {
      action = "TOKEN_NOT_FOUND";
    } else {
      matchedUid = owner.uid;
      const isDowngrade =
        parsed.kind === "voidedPurchaseNotification" ||
        (parsed.kind === "subscriptionNotification" &&
          DOWNGRADE_NOTIFICATION_TYPES.has(parsed.notificationType));
      const isReverify =
        parsed.kind === "subscriptionNotification" &&
        REVERIFY_NOTIFICATION_TYPES.has(parsed.notificationType);

      const userPatch = {
        play_rtdn_last_event_type: parsed.eventType,
        play_rtdn_last_event_at: ts,
        updatedAt: ts,
      };

      if (isDowngrade) {
        // Degradar el plan verificado de Play a FREE sin tocar nunca courtesy_plan_tier ni courtesy_expires_at.
        const simulatedAfter = {
          ...owner.data,
          verified_plan_tier: "FREE",
          verified_plan_expires_at: ts,
        };
        const resolved = resolvePublicPlanAndVerification(simulatedAfter, ts);
        courtesyPreserved = isPaidPlanTier(resolved.publicPlanTier);
        effectivePlanTier = courtesyPreserved ? resolved.canonicalPlanTier : "FREE";

        userPatch.verified_plan_tier = "FREE";
        userPatch.verified_plan_expires_at = ts;
        userPatch.play_rtdn_needs_reverify = false;
        Object.assign(userPatch, buildPlanQuotaFields(effectivePlanTier));

        action = parsed.kind === "voidedPurchaseNotification"
          ? "VOIDED_DOWNGRADED_TO_FREE"
          : "SUBSCRIPTION_DOWNGRADED_TO_FREE";
      } else if (isReverify) {
        userPatch.play_rtdn_needs_reverify = true;
        userPatch.play_rtdn_reverify_requested_at = ts;
        action = "SUBSCRIPTION_MARKED_FOR_REVERIFY";
      } else {
        action = "SUBSCRIPTION_EVENT_RECORDED";
      }

      await owner.ref.set(userPatch, { merge: true });
    }
  } else if (parsed.kind === "oneTimeProductNotification") {
    const owner = await findUserByPurchaseToken(db, parsed.purchaseToken);
    if (owner) {
      matchedUid = owner.uid;
      await owner.ref.set(
        {
          play_rtdn_last_event_type: parsed.eventType,
          play_rtdn_last_event_at: ts,
          updatedAt: ts,
        },
        { merge: true }
      );
      action = "ONE_TIME_EVENT_RECORDED";
    } else {
      action = "ONE_TIME_TOKEN_NOT_FOUND";
    }
  } else {
    action = "IGNORED_UNKNOWN";
  }

  let auditId = null;
  if (db && typeof db.collection === "function") {
    const auditPayload = {
      ...auditRecord,
      action,
      matchedUid,
      effectivePlanTier,
      courtesyPreserved,
    };
    const eventsCol = db.collection("play_rtdn_events");
    if (eventsCol && typeof eventsCol.add === "function") {
      const ref = await eventsCol.add(auditPayload);
      auditId = ref && ref.id ? ref.id : null;
    } else if (eventsCol && typeof eventsCol.doc === "function") {
      const ref = eventsCol.doc();
      await ref.set(auditPayload);
      auditId = ref && ref.id ? ref.id : null;
    }
  }

  if (logger && typeof logger.info === "function") {
    logger.info("playRtdn processed", {
      kind: auditRecord.kind,
      eventType: auditRecord.eventType,
      action,
      matchedUid,
      tokenPrefix: auditRecord.tokenPrefix,
      courtesyPreserved,
    });
  }

  return {
    ok: Boolean(parsed && parsed.ok),
    kind: auditRecord.kind,
    eventType: auditRecord.eventType,
    action,
    matchedUid,
    effectivePlanTier,
    courtesyPreserved,
    tokenPrefix: auditRecord.tokenPrefix,
    auditId,
  };
}

/**
 * Trigger Cloud Function v2 de Pub/Sub para Google Play Billing RTDN.
 */
const onPlayBillingRtdn = onMessagePublished(
  {
    topic: RTDN_TOPIC,
    region: RTDN_REGION,
    memory: "256MiB",
    timeoutSeconds: 30,
  },
  async (event) => {
    const rawData = event?.data?.message?.data ?? event?.data?.message?.json ?? null;
    const parsed = parsePlayRtdnPayload(rawData);
    return handlePlayRtdnEvent(parsed, {
      db: admin.firestore(),
      now: () => Date.now(),
      logger: console,
    });
  }
);

module.exports = {
  RTDN_TOPIC,
  RTDN_FULL_TOPIC,
  RTDN_REGION,
  SUBSCRIPTION_NOTIFICATION_TYPES,
  ONE_TIME_NOTIFICATION_TYPES,
  VOIDED_PRODUCT_TYPES,
  REVERIFY_NOTIFICATION_TYPES,
  DOWNGRADE_NOTIFICATION_TYPES,
  parsePlayRtdnPayload,
  buildRtdnAuditRecord,
  findUserByPurchaseToken,
  handlePlayRtdnEvent,
  onPlayBillingRtdn,
};
