/**
 * Tasas de cambio para mostrar precios convertidos en el Mercado (modo Global).
 *
 * Fuente: ExchangeRate-API, acceso abierto (https://open.er-api.com/v6/latest/USD).
 * Gratis, sin clave, se actualiza una vez cada 24 h. Exige mostrar el crédito
 * "Rates By Exchange Rate API" donde se usen las tasas (la app lo muestra junto a la conversión).
 *
 * Una función programada la consulta una vez al día y guarda el resultado en
 * `app_config/exchange_rates` (lectura pública, escritura solo admin/servidor).
 * Así la app nunca llama a la API externa y no hay costo por usuario.
 */

const SOURCE_URL = "https://open.er-api.com/v6/latest/USD";
const DOC_PATH = { collection: "app_config", doc: "exchange_rates" };
const MIN_CURRENCIES = 50;
const CODE_RE = /^[A-Z]{3}$/;

/**
 * Valida y limpia la respuesta de la API. Devuelve null si no es confiable.
 */
function sanitizeRatesPayload(payload) {
  if (!payload || typeof payload !== "object") return null;
  if (payload.result !== "success") return null;
  if (String(payload.base_code || "").toUpperCase() !== "USD") return null;
  const raw = payload.rates;
  if (!raw || typeof raw !== "object") return null;

  const rates = {};
  for (const [code, value] of Object.entries(raw)) {
    const c = String(code).toUpperCase();
    if (!CODE_RE.test(c)) continue;
    const n = Number(value);
    if (!Number.isFinite(n) || n <= 0 || n > 1e9) continue;
    rates[c] = n;
  }
  if (rates.USD !== 1) return null;
  if (Object.keys(rates).length < MIN_CURRENCIES) return null;

  const lastUpdateUnix = Number(payload.time_last_update_unix) || 0;
  const nextUpdateUnix = Number(payload.time_next_update_unix) || 0;
  return { base: "USD", rates, lastUpdateUnix, nextUpdateUnix };
}

/**
 * Convierte un monto entre dos monedas usando tasas con base USD.
 * Devuelve null si falta alguna tasa.
 */
function convert(amount, from, to, rates) {
  const a = Number(amount);
  if (!Number.isFinite(a)) return null;
  const f = String(from || "").toUpperCase();
  const t = String(to || "").toUpperCase();
  if (f === t) return a;
  const rf = rates && rates[f];
  const rt = rates && rates[t];
  if (!rf || !rt) return null;
  return (a / rf) * rt;
}

async function fetchRates(fetchImpl = globalThis.fetch) {
  const controller = new AbortController();
  const timer = setTimeout(() => controller.abort(), 15000);
  try {
    const res = await fetchImpl(SOURCE_URL, { signal: controller.signal });
    if (!res.ok) throw new Error(`HTTP ${res.status}`);
    const json = await res.json();
    const clean = sanitizeRatesPayload(json);
    if (!clean) throw new Error("respuesta de tasas inválida");
    return clean;
  } finally {
    clearTimeout(timer);
  }
}

/**
 * Descarga y guarda las tasas. Si la API falla se conservan las tasas anteriores.
 */
async function refreshExchangeRates(db, FieldValue, fetchImpl) {
  const clean = await fetchRates(fetchImpl);
  await db.collection(DOC_PATH.collection).doc(DOC_PATH.doc).set({
    base: clean.base,
    rates: clean.rates,
    sourceLastUpdateUnix: clean.lastUpdateUnix,
    sourceNextUpdateUnix: clean.nextUpdateUnix,
    source: "ExchangeRate-API",
    sourceUrl: "https://www.exchangerate-api.com",
    updatedAt: FieldValue.serverTimestamp(),
  });
  return { count: Object.keys(clean.rates).length };
}

module.exports = {
  SOURCE_URL,
  sanitizeRatesPayload,
  convert,
  fetchRates,
  refreshExchangeRates,
};
