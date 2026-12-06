const test = require("node:test");
const assert = require("node:assert/strict");
const { buildTeamJoinedPush, sendDataPushToUser } = require("../teamPush");

test("aviso al dueño con nombre, negocio y rol", () => {
  const p = buildTeamJoinedPush({ ownerUid: "o1", memberUid: "m1", memberName: "Ana", businessType: "HOTEL", role: "housekeeping", businessName: "Hospedaje Sol" });
  assert.equal(p.recipientUid, "o1");
  assert.equal(p.data.type, "team_joined");
  assert.equal(p.data.message, "Ana se unió a Hospedaje Sol como Limpieza.");
  assert.equal(p.data.businessType, "HOTEL");
});

test("sin nombre ni negocio usa textos de respaldo", () => {
  const p = buildTeamJoinedPush({ ownerUid: "o1", memberUid: "m1", businessType: "LOANS", role: "collector" });
  assert.equal(p.data.message, "Un colaborador se unió a Préstamos como Cobranza.");
});

test("no avisa si falta el dueño o es la misma cuenta", () => {
  assert.equal(buildTeamJoinedPush({ ownerUid: "", memberUid: "m1" }), null);
  assert.equal(buildTeamJoinedPush({ ownerUid: "a", memberUid: "a" }), null);
});

test("sin tokens NO envía avisos de equipo a tópico público user_{uid}", async () => {
  const sent = [];
  const userRef = {
    get: async () => ({ exists: true, get: () => "" }),
    collection: () => ({ get: async () => ({ docs: [] }) }),
  };
  const fakeAdmin = {
    firestore: () => ({ collection: () => ({ doc: () => userRef }) }),
    messaging: () => ({
      send: async (m) => { sent.push(m); return "id"; },
      sendEachForMulticast: async (m) => { sent.push(m); return { successCount: 0, failureCount: 0, responses: [] }; },
    }),
  };
  const res = await sendDataPushToUser(fakeAdmin, "o1", { type: "team_work", message: "S/ 1200" });
  assert.equal(res.mode, "skipped");
  assert.equal(res.sent, 0);
  assert.equal(sent.length, 0);
});
