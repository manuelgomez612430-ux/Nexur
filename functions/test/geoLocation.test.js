// Ejecutar: node --test functions/test/geoLocation.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const fs = require("fs");
const path = require("path");
const geo = require("../geoLocation");

test("extractClientIp ignora IPs falsificados al inicio de X-Forwarded-For y toma el agregado por el proxy", () => {
  const req = {
    headers: { "x-forwarded-for": "1.2.3.4, 200.48.225.130, 10.0.0.5" },
    ip: "127.0.0.1",
  };
  assert.equal(geo.extractClientIp(req), "200.48.225.130");
});

test("extractClientIp rechaza cadenas inválidas, privadas, loopback y CGNAT", () => {
  assert.equal(geo.extractClientIp({ headers: { "x-forwarded-for": "not-an-ip, 127.0.0.1, 10.1.2.3, 100.64.0.1, 169.254.169.254" }, ip: "::1" }), "");
  assert.equal(geo.extractClientIp({ headers: { "x-forwarded-for": "evil.example/foo" }, ip: "190.12.70.1" }), "190.12.70.1");
  assert.equal(geo.extractClientIp({ headers: {}, ip: "::ffff:190.12.70.2" }), "190.12.70.2");
});

test("geoLocation.js no realiza peticiones HTTP en texto claro", () => {
  const src = fs.readFileSync(path.join(__dirname, "..", "geoLocation.js"), "utf8");
  assert.ok(!src.includes("http://ip-api.com"), "no debe usar http://ip-api.com sin TLS");
});
