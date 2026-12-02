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
