// Ejecutar: node --test functions/test/exchangeRates.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const fx = require("../exchangeRates");

function payload(extra = {}) {
  const rates = { USD: 1, PEN: 3.75, MXN: 18.2, EUR: 0.92 };
  for (let i = 0; i < 60; i++) rates[`Q${String.fromCharCode(65 + (i % 26))}${String.fromCharCode(65 + Math.floor(i / 26))}`] = 1 + i;
  return { result: "success", base_code: "USD", rates, time_last_update_unix: 1, time_next_update_unix: 2, ...extra };
}

test("acepta una respuesta válida y conserva las monedas", () => {
  const clean = fx.sanitizeRatesPayload(payload());
  assert.equal(clean.base, "USD");
  assert.equal(clean.rates.PEN, 3.75);
  assert.equal(clean.rates.USD, 1);
});

test("rechaza respuestas con error, otra base o muy pocas monedas", () => {
  assert.equal(fx.sanitizeRatesPayload(payload({ result: "error" })), null);
  assert.equal(fx.sanitizeRatesPayload(payload({ base_code: "EUR" })), null);
  assert.equal(fx.sanitizeRatesPayload({ result: "success", base_code: "USD", rates: { USD: 1, PEN: 3.7 } }), null);
  assert.equal(fx.sanitizeRatesPayload(null), null);
});

test("descarta valores no numéricos, negativos y códigos raros", () => {
  const p = payload();
  p.rates.BAD = -1;
  p.rates.NAN = "x";
  p.rates["bad-code"] = 2;
  p.rates.__proto__x = 3;
  const clean = fx.sanitizeRatesPayload(p);
  assert.equal(clean.rates.BAD, undefined);
  assert.equal(clean.rates.NAN, undefined);
  assert.equal(clean.rates["BAD-CODE"], undefined);
});

test("convert usa la base USD", () => {
  const rates = { USD: 1, PEN: 4, MXN: 20 };
  assert.equal(fx.convert(100, "PEN", "USD", rates), 25);
  assert.equal(fx.convert(100, "PEN", "MXN", rates), 500);
  assert.equal(fx.convert(10, "MXN", "MXN", rates), 10);
  assert.equal(fx.convert(10, "XXX", "USD", rates), null);
});

test("refreshExchangeRates guarda en app_config/exchange_rates", async () => {
  let saved = null;
  const db = { collection: (c) => ({ doc: (d) => ({ set: async (v) => { saved = { c, d, v }; } }) }) };
  const FieldValue = { serverTimestamp: () => "TS" };
  const fakeFetch = async () => ({ ok: true, json: async () => payload() });
  const r = await fx.refreshExchangeRates(db, FieldValue, fakeFetch);
  assert.ok(r.count >= 50);
  assert.equal(saved.c, "app_config");
  assert.equal(saved.d, "exchange_rates");
  assert.equal(saved.v.rates.MXN, 18.2);
});

test("si la API falla no escribe nada", async () => {
  let wrote = false;
  const db = { collection: () => ({ doc: () => ({ set: async () => { wrote = true; } }) }) };
  const fakeFetch = async () => ({ ok: false, status: 500 });
  await assert.rejects(fx.refreshExchangeRates(db, { serverTimestamp: () => 0 }, fakeFetch));
  assert.equal(wrote, false);
});
