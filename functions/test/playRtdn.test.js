// Ejecutar: node --test functions/test/playRtdn.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const playRtdn = require("../playRtdn");
const { sha256 } = require("../aiCredits");

function encodeB64(obj) {
  return Buffer.from(JSON.stringify(obj), "utf8").toString("base64");
}

function createFakeDb({ users = {}, subTokens = {} } = {}) {
  const userStore = new Map(
    Object.entries(users).map(([uid, data]) => [uid, { ...data }])
  );
  const subTokenStore = new Map(
    Object.entries(subTokens).map(([hash, data]) => [hash, { ...data }])
  );
  const auditEvents = [];

  function makeUserRef(uid) {
    return {
      id: uid,
      async get() {
        const data = userStore.get(uid);
        return {
          id: uid,
          exists: Boolean(data),
          data: () => (data ? { ...data } : undefined),
          ref: makeUserRef(uid),
        };
      },
      async set(patch, opts = {}) {
        const current = userStore.get(uid) || {};
        userStore.set(uid, opts.merge ? { ...current, ...patch } : { ...patch });
      },
    };
  }

  const db = {
    collection(name) {
      if (name === "users") {
        return {
          doc: (uid) => makeUserRef(uid),
          where(field, op, value) {
            assert.equal(op, "==");
            return {
              limit(n) {
                return {
                  async get() {
                    const docs = [];
                    for (const [uid, data] of userStore.entries()) {
                      if (data[field] === value) {
                        docs.push({
                          id: uid,
                          ref: makeUserRef(uid),
                          data: () => ({ ...data }),
                        });
                        if (docs.length >= n) break;
                      }
                    }
                    return { empty: docs.length === 0, docs };
                  },
                };
              },
            };
          },
        };
      }
      if (name === "ai_sub_tokens") {
        return {
          doc(hash) {
            return {
              async get() {
                const data = subTokenStore.get(hash);
                return {
                  id: hash,
                  exists: Boolean(data),
                  data: () => (data ? { ...data } : undefined),
                };
              },
            };
          },
        };
      }
      if (name === "play_rtdn_events") {
        return {
          async add(record) {
            const id = `evt_${auditEvents.length + 1}`;
            auditEvents.push({ id, ...record });
            return { id };
          },
        };
      }
      throw new Error(`Unexpected collection: ${name}`);
    },
  };

  return {
    db,
    getUser: (uid) => userStore.get(uid),
    auditEvents,
  };
}

const silentLogger = { info() {}, warn() {}, error() {} };

test("constantes y exportaciones del módulo playRtdn", () => {
  assert.equal(playRtdn.RTDN_TOPIC, "play-billing-rtdn");
  assert.equal(playRtdn.RTDN_FULL_TOPIC, "projects/naxor-9d571/topics/play-billing-rtdn");
  assert.equal(typeof playRtdn.onPlayBillingRtdn, "function");
  for (let i = 1; i <= 13; i++) {
    assert.ok(playRtdn.SUBSCRIPTION_NOTIFICATION_TYPES[i], `Falta mapear notificationType ${i}`);
  }
});

test("parsePlayRtdnPayload + handlePlayRtdnEvent: testNotification responde OK limpiamente", async () => {
  const raw = encodeB64({
    version: "1.0",
    packageName: "com.naxor.app",
    eventTimeMillis: "1765000000000",
    testNotification: { version: "1.0" },
  });

  const parsed = playRtdn.parsePlayRtdnPayload(raw);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.kind, "testNotification");
  assert.equal(parsed.eventType, "TEST_NOTIFICATION");
  assert.equal(parsed.packageName, "com.naxor.app");

  const { db, auditEvents } = createFakeDb();
  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => 1765000001000,
    logger: silentLogger,
  });

  assert.equal(res.ok, true);
  assert.equal(res.action, "TEST_OK");
  assert.equal(res.kind, "testNotification");
  assert.equal(res.auditId, "evt_1");
  assert.equal(auditEvents.length, 1);
  assert.equal(auditEvents[0].eventType, "TEST_NOTIFICATION");
  assert.equal(auditEvents[0].tokenHash, null);
});

test("subscriptionNotification RENOVADO (tipo 2) marca play_rtdn_needs_reverify y audita sin exponer token", async () => {
  const secretToken = "gp_tok_super_secret_renewed_1234567890";
  const nowMs = 1765000100000;
  const { db, getUser, auditEvents } = createFakeDb({
    users: {
      uid_renew: {
        verified_plan_tier: "PRO",
        verified_plan_expires_at: nowMs + 86400000,
        verified_purchase_token: secretToken,
      },
    },
  });

  const raw = encodeB64({
    version: "1.0",
    packageName: "com.naxor.app",
    eventTimeMillis: String(nowMs),
    subscriptionNotification: {
      version: "1.0",
      notificationType: 2,
      purchaseToken: secretToken,
      subscriptionId: "plan_pro_monthly",
    },
  });

  const parsed = playRtdn.parsePlayRtdnPayload(raw);
  assert.equal(parsed.ok, true);
  assert.equal(parsed.kind, "subscriptionNotification");
  assert.equal(parsed.eventType, "SUBSCRIPTION_RENEWED");
  assert.equal(parsed.subscriptionId, "plan_pro_monthly");

  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => nowMs,
    logger: silentLogger,
  });

  assert.equal(res.action, "SUBSCRIPTION_MARKED_FOR_REVERIFY");
  assert.equal(res.matchedUid, "uid_renew");

  const user = getUser("uid_renew");
  assert.equal(user.verified_plan_tier, "PRO");
  assert.equal(user.play_rtdn_needs_reverify, true);
  assert.equal(user.play_rtdn_last_event_type, "SUBSCRIPTION_RENEWED");
  assert.equal(user.play_rtdn_last_event_at, nowMs);
  assert.equal(user.play_rtdn_reverify_requested_at, nowMs);

  // Auditoría sin token en texto plano
  assert.equal(auditEvents.length, 1);
  assert.equal(auditEvents[0].tokenHash, sha256(secretToken));
  assert.equal(auditEvents[0].tokenPrefix, sha256(secretToken).slice(0, 12));
  assert.equal(JSON.stringify(auditEvents[0]).includes(secretToken), false);
});

test("subscriptionNotification REVOKED (12) y EXPIRED (13) degradan a FREE y proyectan cuotas FREE", async () => {
  const token = "gp_tok_revoked_user_999";
  const nowMs = 1765000200000;
  const { db, getUser } = createFakeDb({
    users: {
      uid_revoked: {
        verified_plan_tier: "BUSINESS",
        verified_plan_expires_at: nowMs + 1000000,
        last_purchase_token: token,
        storage_limit_mb: 1536,
        max_collaborators: 5,
        sunat_quota_monthly: 1500,
      },
    },
  });

  const parsed = playRtdn.parsePlayRtdnPayload(
    encodeB64({
      version: "1.0",
      packageName: "com.naxor.app",
      eventTimeMillis: String(nowMs),
      subscriptionNotification: {
        version: "1.0",
        notificationType: 12,
        purchaseToken: token,
        subscriptionId: "plan_business_monthly",
      },
    })
  );

  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => nowMs,
    logger: silentLogger,
  });

  assert.equal(res.action, "SUBSCRIPTION_DOWNGRADED_TO_FREE");
  assert.equal(res.matchedUid, "uid_revoked");
  assert.equal(res.effectivePlanTier, "FREE");
  assert.equal(res.courtesyPreserved, false);

  const user = getUser("uid_revoked");
  assert.equal(user.verified_plan_tier, "FREE");
  assert.equal(user.verified_plan_expires_at, nowMs);
  assert.equal(user.play_rtdn_needs_reverify, false);
  assert.equal(user.play_rtdn_last_event_type, "SUBSCRIPTION_REVOKED");
  assert.equal(user.storage_limit_mb, 20);
  assert.equal(user.max_collaborators, 0);
  assert.equal(user.sunat_quota_monthly, 25);
});

test("subscriptionNotification EXPIRED (13) respeta cortesía activa courtesy_plan_tier y sus cuotas", async () => {
  const token = "gp_tok_expired_with_courtesy_777";
  const nowMs = 1765000300000;
  const courtesyExp = nowMs + 30 * 24 * 60 * 60 * 1000;
  const { db, getUser } = createFakeDb({
    users: {
      uid_courtesy: {
        verified_plan_tier: "PRO",
        verified_plan_expires_at: nowMs + 5000,
        verified_purchase_token: token,
        courtesy_plan_tier: "VIP",
        courtesy_expires_at: courtesyExp,
        storage_limit_mb: 5120,
        max_collaborators: 15,
        sunat_quota_monthly: 5000,
      },
    },
  });

  const parsed = playRtdn.parsePlayRtdnPayload(
    encodeB64({
      version: "1.0",
      packageName: "com.naxor.app",
      eventTimeMillis: String(nowMs),
      subscriptionNotification: {
        version: "1.0",
        notificationType: 13,
        purchaseToken: token,
        subscriptionId: "plan_pro_monthly",
      },
    })
  );

  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => nowMs,
    logger: silentLogger,
  });

  assert.equal(res.action, "SUBSCRIPTION_DOWNGRADED_TO_FREE");
  assert.equal(res.courtesyPreserved, true);
  assert.equal(res.effectivePlanTier, "VIP");

  const user = getUser("uid_courtesy");
  // El plan verificado de Play sí se degrada a FREE
  assert.equal(user.verified_plan_tier, "FREE");
  assert.equal(user.verified_plan_expires_at, nowMs);
  // La cortesía activa permanece intacta junto con sus cuotas VIP
  assert.equal(user.courtesy_plan_tier, "VIP");
  assert.equal(user.courtesy_expires_at, courtesyExp);
  assert.equal(user.storage_limit_mb, 5120);
  assert.equal(user.max_collaborators, 15);
  assert.equal(user.sunat_quota_monthly, 5000);
});

test("subscriptionNotification con token no encontrado registra auditoría TOKEN_NOT_FOUND sin fallar", async () => {
  const unknownToken = "gp_tok_orphan_000";
  const nowMs = 1765000400000;
  const { db, auditEvents } = createFakeDb();

  const parsed = playRtdn.parsePlayRtdnPayload(
    encodeB64({
      version: "1.0",
      packageName: "com.naxor.app",
      eventTimeMillis: String(nowMs),
      subscriptionNotification: {
        version: "1.0",
        notificationType: 12,
        purchaseToken: unknownToken,
        subscriptionId: "plan_basic_monthly",
      },
    })
  );

  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => nowMs,
    logger: silentLogger,
  });

  assert.equal(res.ok, true);
  assert.equal(res.action, "TOKEN_NOT_FOUND");
  assert.equal(res.matchedUid, null);
  assert.equal(auditEvents.length, 1);
  assert.equal(auditEvents[0].action, "TOKEN_NOT_FOUND");
  assert.equal(JSON.stringify(auditEvents[0]).includes(unknownToken), false);
});

test("voidedPurchaseNotification degrada plan verificado a FREE y registra orderId/productType", async () => {
  const token = "gp_tok_voided_order_555";
  const nowMs = 1765000500000;
  const { db, getUser, auditEvents } = createFakeDb({
    users: {
      uid_voided: {
        verified_plan_tier: "PRO",
        verified_plan_expires_at: nowMs + 1000000,
        verified_purchase_token: token,
        storage_limit_mb: 500,
        max_collaborators: 2,
        sunat_quota_monthly: 500,
      },
    },
  });

  const parsed = playRtdn.parsePlayRtdnPayload(
    encodeB64({
      version: "1.0",
      packageName: "com.naxor.app",
      eventTimeMillis: String(nowMs),
      voidedPurchaseNotification: {
        purchaseToken: token,
        orderId: "GPA.3311-2222-3333-44444",
        productType: 1,
        refundType: 1,
      },
    })
  );

  assert.equal(parsed.ok, true);
  assert.equal(parsed.kind, "voidedPurchaseNotification");
  assert.equal(parsed.orderId, "GPA.3311-2222-3333-44444");
  assert.equal(parsed.productType, 1);
  assert.equal(parsed.productTypeName, "PRODUCT_TYPE_SUBSCRIPTION");

  const res = await playRtdn.handlePlayRtdnEvent(parsed, {
    db,
    now: () => nowMs,
    logger: silentLogger,
  });

  assert.equal(res.action, "VOIDED_DOWNGRADED_TO_FREE");
  assert.equal(res.matchedUid, "uid_voided");

  const user = getUser("uid_voided");
  assert.equal(user.verified_plan_tier, "FREE");
  assert.equal(user.verified_plan_expires_at, nowMs);
  assert.equal(user.storage_limit_mb, 20);
  assert.equal(user.max_collaborators, 0);
  assert.equal(user.sunat_quota_monthly, 25);
  assert.equal(user.play_rtdn_last_event_type, "VOIDED_PURCHASE");

  assert.equal(auditEvents.length, 1);
  assert.equal(auditEvents[0].orderId, "GPA.3311-2222-3333-44444");
  assert.equal(auditEvents[0].productType, 1);
});

test("oneTimeProductNotification se clasifica correctamente", () => {
  const parsed = playRtdn.parsePlayRtdnPayload(
    encodeB64({
      version: "1.0",
      packageName: "com.naxor.app",
      eventTimeMillis: "1765000600000",
      oneTimeProductNotification: {
        version: "1.0",
        notificationType: 1,
        purchaseToken: "gp_tok_inapp_30",
        sku: "ai_credits_30",
      },
    })
  );

  assert.equal(parsed.ok, true);
  assert.equal(parsed.kind, "oneTimeProductNotification");
  assert.equal(parsed.eventType, "ONE_TIME_PRODUCT_PURCHASED");
  assert.equal(parsed.sku, "ai_credits_30");
  assert.equal(parsed.purchaseToken, "gp_tok_inapp_30");
});

test("payload base64 inválido o corrupto no lanza excepción y se audita como IGNORED_INVALID", async () => {
  const cases = [
    "!!!not-valid-base64!!!",
    Buffer.from("plain text not json", "utf8").toString("base64"),
    "",
    null,
    undefined,
    12345,
    ["not", "an", "object"],
  ];

  for (const input of cases) {
    const parsed = playRtdn.parsePlayRtdnPayload(input);
    assert.equal(parsed.ok, false);
    assert.equal(parsed.kind, "invalid");
    assert.ok(parsed.error);
  }

  const { db, auditEvents } = createFakeDb();
  const parsedBad = playRtdn.parsePlayRtdnPayload("!!!corrupted!!!");
  const res = await playRtdn.handlePlayRtdnEvent(parsedBad, {
    db,
    now: () => 1765000700000,
    logger: silentLogger,
  });

  assert.equal(res.ok, false);
  assert.equal(res.action, "IGNORED_INVALID");
  assert.equal(auditEvents.length, 1);
  assert.equal(auditEvents[0].kind, "invalid");
  assert.equal(auditEvents[0].action, "IGNORED_INVALID");
});
