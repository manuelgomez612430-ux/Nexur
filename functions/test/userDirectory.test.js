// Ejecutar: node --test functions/test/userDirectory.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const { buildUserDirectoryProjection } = require("../userDirectory");

const NOW = 1_800_000_000_000;
const user = (extra = {}) => ({
  name: "Ana Pérez",
  user_full_name: "Ana Pérez",
  displayName: "Ana Pérez",
  fullName: "Ana Pérez",
  email: "ana@example.com",
  phone: "+51999999999",
  photoUrl: "https://cdn.example.com/ana.webp",
  accountStatus: "ACTIVE",
  ...extra,
});

const same = (a, b) => JSON.stringify(a) === JSON.stringify(b);

test("cambios internos (última conexión, token) no cambian la entrada pública", () => {
  const before = buildUserDirectoryProjection("u1", user({ lastAppActiveAt: 1, fcmToken: "a" }), NOW);
  const after = buildUserDirectoryProjection("u1", user({ lastAppActiveAt: 2, fcmToken: "b" }), NOW);
  assert.ok(before);
  assert.ok(same(before, after));
});

test("cambiar nombre o foto sí cambia la entrada", () => {
  const base = buildUserDirectoryProjection("u1", user(), NOW);
  const renamed = buildUserDirectoryProjection(
    "u1",
    user({ name: "Ana Gómez", user_full_name: "Ana Gómez", displayName: "Ana Gómez", fullName: "Ana Gómez" }),
    NOW
  );
  const newPhoto = buildUserDirectoryProjection("u1", user({ photoUrl: "https://cdn.example.com/otra.webp" }), NOW);
  assert.ok(!same(base, renamed));
  assert.ok(!same(base, newPhoto));
});

test("usuarios que no deben aparecer devuelven null", () => {
  assert.equal(buildUserDirectoryProjection("u1", null, NOW), null);
  assert.equal(buildUserDirectoryProjection("u1", user({ is_banned: true }), NOW), null);
  assert.equal(buildUserDirectoryProjection("u1", user({ allowDirectorySearch: false }), NOW), null);
  assert.equal(buildUserDirectoryProjection("u1", user({ accountStatus: "DELETED" }), NOW), null);
});

test("no publica correo ni teléfono, ni updatedAt", () => {
  const entry = buildUserDirectoryProjection("u1", user(), NOW);
  const text = JSON.stringify(entry);
  assert.ok(!text.includes("ana@example.com"));
  assert.ok(!text.includes("999999999"));
  assert.equal("updatedAt" in entry, false);
});
