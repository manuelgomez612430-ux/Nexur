// Ejecutar: node --test functions/test/publicPlan.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const ig = require("../identityGovernance");

const NOW = Date.parse("2026-12-02T12:00:00Z");
const DAY = 86_400_000;

test("transición: con la bandera en true, subscription ACTIVE sigue dando el plan (como antes)", () => {
  const legacy = { subscription_status: "ACTIVE", subscription_tier: "VIP_30" };
  const r = ig.resolvePublicPlanAndVerification(legacy, NOW, { legacySubscriptionFallback: true });
  assert.equal(r.publicPlanTier, "VIP_30");
  // Por defecto la transición está apagada: subscription_* ya no da plan.
  assert.equal(ig.LEGACY_SUBSCRIPTION_FALLBACK, false);
  assert.equal(ig.resolvePublicPlanAndVerification(legacy, NOW).publicPlanTier, "FREE");
  // Estado distinto de ACTIVE o tier desconocido: FREE.
  assert.equal(
    ig.resolvePublicPlanAndVerification({ subscription_status: "EXPIRED", subscription_tier: "VIP_30" }, NOW, { legacySubscriptionFallback: true }).publicPlanTier,
    "FREE"
  );
  assert.equal(
    ig.resolvePublicPlanAndVerification({ subscription_status: "ACTIVE", subscription_tier: "GOLD" }, NOW, { legacySubscriptionFallback: true }).publicPlanTier,
    "FREE"
  );
});

test("transición: el plan verificado o la cortesía vigentes mandan sobre subscription_*", () => {
  const data = {
    subscription_status: "ACTIVE",
    subscription_tier: "VIP_30",
    verified_plan_tier: "PRO_15",
    verified_plan_expires_at: NOW + 10 * DAY,
  };
  const r = ig.resolvePublicPlanAndVerification(data, NOW, { legacySubscriptionFallback: true });
  assert.equal(r.publicPlanTier, "PRO_15");
  assert.equal(r.publicPlanExpiresAt, NOW + 10 * DAY);
});

test("con la bandera en false, subscription_* se ignora; solo cortesía o plan verificado vigente", () => {
  const opts = { legacySubscriptionFallback: false };
  assert.equal(
    ig.resolvePublicPlanAndVerification({ subscription_status: "ACTIVE", subscription_tier: "VIP_30" }, NOW, opts).publicPlanTier,
    "FREE"
  );
  assert.equal(
    ig.resolvePublicPlanAndVerification({ verified_plan_tier: "VIP_30", verified_plan_expires_at: NOW - 1 }, NOW, opts).publicPlanTier,
    "FREE"
  );
  assert.equal(
    ig.resolvePublicPlanAndVerification({ verified_plan_tier: "VIP_30", verified_plan_expires_at: NOW + DAY }, NOW, opts).publicPlanTier,
    "VIP_30"
  );
  assert.equal(
    ig.resolvePublicPlanAndVerification({ courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW + DAY }, NOW, opts).publicPlanTier,
    "PRO_15"
  );
});

test("verificación revocada: FREE aunque haya subscription ACTIVE", () => {
  const r = ig.resolvePublicPlanAndVerification(
    { verification_revoked: true, subscription_status: "ACTIVE", subscription_tier: "VIP_30" },
    NOW,
    { legacySubscriptionFallback: true }
  );
  assert.equal(r.publicPlanTier, "FREE");
});

test("5 planes canónicos y aliases legacy: normalizePlanTier y getPlanQuotas", () => {
  assert.deepEqual(ig.CANONICAL_PLAN_TIERS, ["FREE", "BASIC", "PRO", "BUSINESS", "VIP"]);
  assert.equal(ig.normalizePlanTier(""), "FREE");
  assert.equal(ig.normalizePlanTier("FREE"), "FREE");
  assert.equal(ig.normalizePlanTier("basic"), "BASIC");
  assert.equal(ig.normalizePlanTier("PRO"), "PRO");
  assert.equal(ig.normalizePlanTier("PRO_15"), "PRO");
  assert.equal(ig.normalizePlanTier("BUSINESS"), "BUSINESS");
  assert.equal(ig.normalizePlanTier("VIP_30"), "BUSINESS");
  assert.equal(ig.normalizePlanTier("PREMIUM"), "BUSINESS");
  assert.equal(ig.normalizePlanTier("VIP"), "VIP");

  assert.deepEqual(ig.getPlanQuotas("FREE"), {
    storageLimitMb: 20,
    maxCollaborators: 0,
    monthlyAiCredits: 0,
    sunatMonthlyQuota: 25,
    canUseCustomTicketLogo: false,
    canUseRealtimeSync: false,
  });
  assert.deepEqual(ig.getPlanQuotas("BASIC"), {
    storageLimitMb: 150,
    maxCollaborators: 0,
    monthlyAiCredits: 15,
    sunatMonthlyQuota: 250,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: false,
  });
  assert.deepEqual(ig.getPlanQuotas("PRO"), {
    storageLimitMb: 500,
    maxCollaborators: 2,
    monthlyAiCredits: 40,
    sunatMonthlyQuota: 500,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  });
  assert.deepEqual(ig.getPlanQuotas("PRO_15"), ig.getPlanQuotas("PRO"));
  assert.deepEqual(ig.getPlanQuotas("BUSINESS"), {
    storageLimitMb: 1536,
    maxCollaborators: 5,
    monthlyAiCredits: 100,
    sunatMonthlyQuota: 1500,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  });
  assert.deepEqual(ig.getPlanQuotas("VIP_30"), ig.getPlanQuotas("BUSINESS"));
  assert.deepEqual(ig.getPlanQuotas("PREMIUM"), ig.getPlanQuotas("BUSINESS"));
  assert.deepEqual(ig.getPlanQuotas("VIP"), {
    storageLimitMb: 5120,
    maxCollaborators: 15,
    monthlyAiCredits: 250,
    sunatMonthlyQuota: 5000,
    canUseCustomTicketLogo: true,
    canUseRealtimeSync: true,
  });
});

test("resolvePublicPlanAndVerification reconoce los 5 planes, jerarquía y verificación", () => {
  for (const tier of ["BASIC", "PRO", "BUSINESS", "VIP"]) {
    const r = ig.resolvePublicPlanAndVerification(
      { verified_plan_tier: tier, verified_plan_expires_at: NOW + DAY, verificationStatus: "APPROVED" },
      NOW
    );
    assert.equal(r.publicPlanTier, tier);
    assert.equal(r.canonicalPlanTier, tier);
    assert.equal(r.isVerified, true);
  }
  // VIP gana sobre BUSINESS / VIP_30; BUSINESS gana sobre PRO / BASIC
  const vipOverBusiness = ig.resolvePublicPlanAndVerification(
    {
      courtesy_plan_tier: "VIP",
      courtesy_expires_at: NOW + DAY,
      verified_plan_tier: "BUSINESS",
      verified_plan_expires_at: NOW + 5 * DAY,
    },
    NOW
  );
  assert.equal(vipOverBusiness.publicPlanTier, "VIP");
  assert.equal(vipOverBusiness.canonicalPlanTier, "VIP");

  const businessOverBasic = ig.resolvePublicPlanAndVerification(
    {
      courtesy_plan_tier: "BASIC",
      courtesy_expires_at: NOW + 10 * DAY,
      verified_plan_tier: "BUSINESS",
      verified_plan_expires_at: NOW + DAY,
    },
    NOW
  );
  assert.equal(businessOverBasic.publicPlanTier, "BUSINESS");
  assert.equal(businessOverBasic.canonicalPlanTier, "BUSINESS");
});
