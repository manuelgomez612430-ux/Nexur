// Ejecutar: node --test functions/test/verificationGrace.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const ig = require("../identityGovernance");
const vg = require("../verificationGrace");

const NOW = Date.parse("2026-12-10T12:00:00Z");
const DAY = 86_400_000;
const APPROVED = { verificationStatus: "APPROVED", isVerifiedOfficial: true };

test("la gracia es de 30 días", () => {
  assert.equal(ig.VERIFICATION_GRACE_DAYS, 30);
  assert.equal(ig.VERIFICATION_GRACE_MS, 30 * DAY);
});

test("plan vigente: ✓ activa y sin gracia", () => {
  const r = ig.resolvePublicPlanAndVerification(
    { ...APPROVED, verified_plan_tier: "PRO", verified_plan_expires_at: NOW + 5 * DAY },
    NOW
  );
  assert.equal(r.isVerified, true);
  assert.equal(r.verificationGraceUntil, 0);
});

test("plan vencido hace 10 días: ✓ sigue activa por la gracia", () => {
  const expired = NOW - 10 * DAY;
  const r = ig.resolvePublicPlanAndVerification(
    { ...APPROVED, courtesy_plan_tier: "PRO_15", courtesy_expires_at: expired },
    NOW
  );
  assert.equal(r.publicPlanTier, "FREE");
  assert.equal(r.isVerified, true);
  assert.equal(r.verificationGraceUntil, expired + 30 * DAY);
});

test("plan vencido hace 31 días: ✓ pausada, la aprobación no se pierde", () => {
  const r = ig.resolvePublicPlanAndVerification(
    { ...APPROVED, verified_plan_tier: "FREE", verified_plan_expires_at: NOW - 31 * DAY },
    NOW
  );
  assert.equal(r.isVerified, false);
  assert.equal(r.verificationStatus, "APPROVED");
  assert.equal(r.verificationGraceUntil, 0);
});

test("se usa el vencimiento más reciente entre Play y cortesía", () => {
  const r = ig.resolvePublicPlanAndVerification(
    {
      ...APPROVED,
      verified_plan_tier: "PRO",
      verified_plan_expires_at: NOW - 40 * DAY,
      courtesy_plan_tier: "PRO_15",
      courtesy_expires_at: NOW - 5 * DAY,
    },
    NOW
  );
  assert.equal(r.isVerified, true);
});

test("revocada: nunca hay gracia", () => {
  const r = ig.resolvePublicPlanAndVerification(
    { ...APPROVED, verification_revoked: true, courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW - DAY },
    NOW
  );
  assert.equal(r.isVerified, false);
  assert.equal(r.verificationStatus, "REVOKED");
  const s = ig.resolveStorePlanAndVerification(
    { verificationStatus: "APPROVED", verification_revoked: true },
    { ...APPROVED, courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW - DAY },
    NOW
  );
  assert.equal(s.isVerified, false);
});

test("nunca tuvo plan con fecha: sin gracia", () => {
  const r = ig.resolvePublicPlanAndVerification({ ...APPROVED }, NOW);
  assert.equal(r.isVerified, false);
  assert.equal(r.verificationGraceUntil, 0);
});

test("pendiente no se vuelve ✓ aunque esté en gracia", () => {
  const r = ig.resolvePublicPlanAndVerification(
    { verificationStatus: "PENDING", courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW - DAY },
    NOW
  );
  assert.equal(r.isVerified, false);
});

test("negocio: ✓ en gracia y luego pausada", () => {
  const settings = { verificationStatus: "APPROVED", isVerifiedOfficial: true, is_verified: true };
  const owner = { ...APPROVED, courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW - 4 * DAY };
  const inGrace = ig.resolveStorePlanAndVerification(settings, owner, NOW);
  assert.equal(inGrace.ownerPlanTier, "FREE");
  assert.equal(inGrace.isVerified, true);
  assert.equal(inGrace.verificationGraceUntil, NOW - 4 * DAY + 30 * DAY);

  const after = ig.resolveStorePlanAndVerification(settings, owner, NOW + 27 * DAY);
  assert.equal(after.isVerified, false);
  assert.equal(after.verificationStatus, "APPROVED");
});

test("recálculo: detecta proyecciones desactualizadas y deja en paz las correctas", () => {
  const owner = { ...APPROVED, courtesy_plan_tier: "PRO_15", courtesy_expires_at: NOW - 4 * DAY };
  const settings = { verificationStatus: "APPROVED" };
  assert.equal(
    vg.storeNeedsResync({ isVerified: false, ownerPlanTier: "FREE", verificationStatus: "APPROVED" }, settings, owner, NOW),
    true
  );
  assert.equal(
    vg.storeNeedsResync(
      {
        isVerified: true,
        ownerPlanTier: "FREE",
        verificationStatus: "APPROVED",
        verificationGraceUntil: NOW - 4 * DAY + 30 * DAY,
      },
      settings,
      owner,
      NOW
    ),
    false
  );

  const patch = vg.buildDirectoryPatch({ isVerified: false, verificationStatus: "APPROVED", publicPlanTier: "FREE", publicPlanExpiresAt: 0 }, owner, NOW);
  assert.equal(patch.isVerified, true);
  assert.equal(
    vg.buildDirectoryPatch({ isVerified: true, verificationStatus: "APPROVED", publicPlanTier: "FREE", publicPlanExpiresAt: 0 }, owner, NOW),
    null
  );
});
