// Ejecutar: node --test functions/test/adRewards.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const crypto = require("crypto");
const {
  normalizeConfig,
  computeViewsPerCredit,
  parseSsvQuery,
  verifySignature,
  createKeyStore,
  createAdRewards,
} = require("../adRewards");
const { createAiCredits } = require("../aiCredits");

/** Firestore mínimo en memoria (doc get/set y transacciones). */
function fakeDb() {
  const store = new Map();
  const snap = (path) => {
    const data = store.get(path);
    return { exists: data !== undefined, data: () => (data === undefined ? undefined : { ...data }) };
  };
  const write = (path, data, opts) => {
    const prev = store.get(path);
    store.set(path, opts && opts.merge && prev ? { ...prev, ...data } : { ...data });
  };
  const ref = (path) => ({ path, get: async () => snap(path), set: async (d, o) => write(path, d, o) });
  return {
    store,
    collection: (c) => ({ doc: (id) => ref(`${c}/${id}`) }),
    async runTransaction(fn) {
      const pending = [];
      const tx = { get: async (r) => snap(r.path), set: (r, d, o) => pending.push([r.path, d, o]) };
      const result = await fn(tx);
      for (const [p, d, o] of pending) write(p, d, o);
      return result;
    },
    read: (path) => store.get(path),
  };
}

const UID = "AbCdEf0123456789xyz";
const T0 = Date.parse("2026-12-04T15:00:00Z");
const { privateKey, publicKey } = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
const PEM = publicKey.export({ type: "spki", format: "pem" });
const KEY_ID = "3335741209";

/** Arma una query como la de AdMob, firmada con nuestra clave de prueba. */
function signedQuery({ uid = UID, tx = "tx-1", ts = T0, unit = "ca-app-pub-1/222", custom = "ai_credits", sign = privateKey } = {}) {
  const parts = [
    "ad_network=5450213213286189855",
    `ad_unit=${encodeURIComponent(unit)}`,
    ...(custom ? [`custom_data=${custom}`] : []),
    "reward_amount=1",
    "reward_item=punto",
    `timestamp=${ts}`,
    `transaction_id=${tx}`,
    ...(uid ? [`user_id=${uid}`] : []),
  ];
  const message = parts.join("&");
  const sig = crypto.sign("sha256", Buffer.from(message), { key: sign, dsaEncoding: "der" }).toString("base64url");
  return `${message}&signature=${sig}&key_id=${KEY_ID}`;
}

function setup({ config = { adUnitIds: ["222"] }, now = () => T0, keys = { keys: [{ keyId: Number(KEY_ID), pem: PEM }] } } = {}) {
  const db = fakeDb();
  db.store.set(`users/${UID}`, { name: "Ana" });
  if (config) db.store.set("app_config/ai_ad_rewards", config);
  let fetches = 0;
  const keyStore = createKeyStore({
    fetchKeys: async () => {
      fetches += 1;
      return keys;
    },
    now,
  });
  return { db, ads: createAdRewards({ db, keyStore, now }), fetches: () => fetches };
}

test("anuncios por crédito: con eCPM y margen cubren el costo de la foto", () => {
  // 0.0336 × 1.2 / 0.003 = 13.44 → 14 anuncios
  assert.equal(computeViewsPerCredit({ ecpmUsd: 3, marginPercent: 20, costPerPhotoUsd: 0.0336 }), 14);
  assert.equal(computeViewsPerCredit({ ecpmUsd: 10, marginPercent: 0, costPerPhotoUsd: 0.0336 }), 4);
  // Nunca menos de 2 anuncios aunque el eCPM sea altísimo.
  assert.equal(computeViewsPerCredit({ ecpmUsd: 100, marginPercent: 0, costPerPhotoUsd: 0.0336 }), 2);
  const def = normalizeConfig({});
  assert.equal(def.viewsPerCredit, 14);
  // Ingreso de los anuncios ≥ costo de la foto con el valor por defecto.
  assert.ok(def.viewsPerCredit * (def.ecpmUsd / 1000) >= def.costPerPhotoUsd);
  assert.equal(normalizeConfig({ viewsPerCredit: 10 }).viewsPerCredit, 10);
  assert.equal(normalizeConfig({ viewsPerCredit: 1 }).viewsPerCredit, 2);
  assert.equal(normalizeConfig({ ecpmUsd: "basura" }).ecpmUsd, 3);
  assert.equal(normalizeConfig({ enabled: false }).enabled, false);
  assert.deepEqual(normalizeConfig({ adUnitIds: ["ca-app-pub-1/222"] }).adUnitIds, ["222"]);
});

test("parseSsvQuery separa el mensaje firmado de la firma", () => {
  const q = signedQuery();
  const p = parseSsvQuery(q);
  assert.equal(p.keyId, KEY_ID);
  assert.equal(p.userId, UID);
  assert.equal(p.transactionId, "tx-1");
  assert.ok(!p.message.includes("signature"));
  assert.equal(parseSsvQuery("user_id=x"), null);
  assert.equal(parseSsvQuery(""), null);
});

test("verifySignature acepta la firma válida y rechaza mensajes alterados u otra clave", () => {
  const p = parseSsvQuery(signedQuery());
  assert.equal(verifySignature(p.message, p.signature, PEM), true);
  assert.equal(verifySignature(p.message.replace("tx-1", "tx-2"), p.signature, PEM), false);
  const other = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const p2 = parseSsvQuery(signedQuery({ sign: other.privateKey }));
  assert.equal(verifySignature(p2.message, p2.signature, PEM), false);
  assert.equal(verifySignature(p.message, "no-es-firma", PEM), false);
});

test("14 anuncios verificados = 1 crédito; el progreso se guarda en la billetera", async () => {
  const { db, ads } = setup();
  for (let i = 1; i <= 13; i += 1) {
    const r = await ads.handleCallback(signedQuery({ tx: `t${i}` }));
    assert.equal(r.httpStatus, 200);
    assert.equal(r.body.status, "PROGRESS");
  }
  let w = db.read(`ai_wallets/${UID}`);
  assert.equal(w.adProgress, 13);
  assert.equal(w.rewardCredits, 0);
  assert.equal(w.adViewsPerCredit, 14);
  const r14 = await ads.handleCallback(signedQuery({ tx: "t14" }));
  assert.equal(r14.body.status, "CREDITED");
  w = db.read(`ai_wallets/${UID}`);
  assert.equal(w.adProgress, 0);
  assert.equal(w.rewardCredits, 1);
  assert.equal(w.adViewsToday, 14);
  const ledger = [...db.store.entries()].filter(([k]) => k.startsWith("ai_ledger/"));
  assert.equal(ledger.length, 1);
  assert.equal(ledger[0][1].type, "AD_REWARD");
  assert.equal(ledger[0][1].rewardDelta, 1);
});

test("el mismo transaction_id nunca suma dos veces", async () => {
  const { db, ads } = setup({ config: { adUnitIds: ["222"], viewsPerCredit: 2 } });
  await ads.handleCallback(signedQuery({ tx: "dup" }));
  const again = await ads.handleCallback(signedQuery({ tx: "dup" }));
  assert.equal(again.body.status, "DUPLICATE");
  assert.equal(db.read(`ai_wallets/${UID}`).adProgress, 1);
});

test("firma falsa → 403 y no toca la billetera", async () => {
  const { db, ads } = setup();
  const other = crypto.generateKeyPairSync("ec", { namedCurve: "prime256v1" });
  const r = await ads.handleCallback(signedQuery({ sign: other.privateKey }));
  assert.equal(r.httpStatus, 403);
  assert.equal(db.read(`ai_wallets/${UID}`), undefined);
  // Alterar el usuario después de firmar tampoco sirve.
  const forged = signedQuery().replace(`user_id=${UID}`, "user_id=OtroUsuario1234567");
  assert.equal((await ads.handleCallback(forged)).httpStatus, 403);
});

test("clave desconocida: vuelve a pedir las claves y si no está, rechaza", async () => {
  const { ads, fetches } = setup({ keys: { keys: [{ keyId: 1, pem: PEM }] } });
  const r = await ads.handleCallback(signedQuery());
  assert.equal(r.httpStatus, 403);
  assert.equal(fetches(), 1);
});

test("sin claves de AdMob responde 503 para que Google reintente", async () => {
  const db = fakeDb();
  const keyStore = createKeyStore({ fetchKeys: async () => { throw new Error("red"); }, now: () => T0 });
  const ads = createAdRewards({ db, keyStore, now: () => T0 });
  assert.equal((await ads.handleCallback(signedQuery())).httpStatus, 503);
});

test("tope diario: pasado el límite el anuncio no suma", async () => {
  const { db, ads } = setup({ config: { adUnitIds: ["222"], dailyViewCap: 2, viewsPerCredit: 10 } });
  await ads.handleCallback(signedQuery({ tx: "a" }));
  await ads.handleCallback(signedQuery({ tx: "b" }));
  const r = await ads.handleCallback(signedQuery({ tx: "c" }));
  assert.equal(r.body.status, "DAILY_CAP");
  assert.equal(db.read(`ai_wallets/${UID}`).adProgress, 2);
});

test("filtros: usuario inexistente, otra recompensa, otra unidad, callback viejo, prueba de consola y desactivado", async () => {
  const { db, ads } = setup({ config: { adUnitIds: ["222"] } });
  assert.equal((await ads.handleCallback(signedQuery({ uid: "NoExiste0123456789" }))).body.status, "UNKNOWN_USER");
  assert.equal((await ads.handleCallback(signedQuery({ custom: "otra_cosa", tx: "x1" }))).body.status, "OTHER_REWARD");
  assert.equal((await ads.handleCallback(signedQuery({ custom: "", tx: "x1b" }))).body.status, "OTHER_REWARD");
  assert.equal((await ads.handleCallback(signedQuery({ unit: "ca-app-pub-1/999", tx: "x2" }))).body.status, "OTHER_AD_UNIT");
  assert.equal((await ads.handleCallback(signedQuery({ ts: T0 - 5 * 24 * 3600 * 1000, tx: "x3" }))).body.status, "TOO_OLD");
  assert.equal((await ads.handleCallback(signedQuery({ ts: 0, tx: "x3b" }))).body.status, "INVALID_TIMESTAMP");
  assert.equal((await ads.handleCallback(signedQuery({ uid: "", tx: "x4" }))).body.status, "VERIFIED_NO_USER");
  assert.equal(db.read(`ai_wallets/${UID}`), undefined);
  const off = setup({ config: { enabled: false, adUnitIds: ["222"] } });
  assert.equal((await off.ads.handleCallback(signedQuery())).body.status, "DISABLED");
});

test("fail-closed: adUnitIds vacío rechaza 403, error de config responde 503 sin cachear y usuarios baneados/inactivos no cobran", async () => {
  const noUnits = setup({ config: null });
  const rEmpty = await noUnits.ads.handleCallback(signedQuery({ tx: "u1" }));
  assert.equal(rEmpty.httpStatus, 403);
  assert.equal(rEmpty.body.error, "AD_UNITS_NOT_CONFIGURED");
  assert.equal(noUnits.db.read(`ai_wallets/${UID}`), undefined);

  // Error temporal leyendo app_config/ai_ad_rewards → 503 y no se cachea respaldo permisivo.
  let failReads = true;
  const baseDb = fakeDb();
  baseDb.store.set(`users/${UID}`, { name: "Ana" });
  baseDb.store.set("app_config/ai_ad_rewards", { adUnitIds: ["222"] });
  const flakyDb = {
    ...baseDb,
    collection: (c) => ({
      doc: (id) => {
        const d = baseDb.collection(c).doc(id);
        if (c === "app_config" && id === "ai_ad_rewards") {
          return {
            ...d,
            get: async () => {
              if (failReads) throw new Error("firestore down");
              return d.get();
            },
          };
        }
        return d;
      },
    }),
  };
  const keyStore = createKeyStore({ fetchKeys: async () => ({ keys: [{ keyId: Number(KEY_ID), pem: PEM }] }), now: () => T0 });
  const flakyAds = createAdRewards({ db: flakyDb, keyStore, now: () => T0 });
  const r503 = await flakyAds.handleCallback(signedQuery({ tx: "f1" }));
  assert.equal(r503.httpStatus, 503);
  assert.equal(r503.body.error, "CONFIG_UNAVAILABLE");
  failReads = false;
  const rOk = await flakyAds.handleCallback(signedQuery({ tx: "f2" }));
  assert.equal(rOk.httpStatus, 200);
  assert.equal(rOk.body.status, "PROGRESS");

  // Usuarios baneados o con accountStatus inactivo no acreditan.
  const banned = setup({ config: { adUnitIds: ["222"], viewsPerCredit: 2 } });
  banned.db.store.set(`users/${UID}`, { name: "Ana", is_banned: true });
  assert.equal((await banned.ads.handleCallback(signedQuery({ tx: "b1" }))).body.status, "USER_INACTIVE");
  banned.db.store.set(`users/${UID}`, { name: "Ana", accountStatus: "SUSPENDED" });
  assert.equal((await banned.ads.handleCallback(signedQuery({ tx: "b2" }))).body.status, "USER_INACTIVE");
  banned.db.store.set(`users/${UID}`, { name: "Ana", accountStatus: "DELETED" });
  assert.equal((await banned.ads.handleCallback(signedQuery({ tx: "b3" }))).body.status, "USER_INACTIVE");
  assert.equal(banned.db.read(`ai_wallets/${UID}`), undefined);
});

test("los créditos de anuncios se gastan antes que los comprados y se devuelven si la foto falla", async () => {
  const { db, ads } = setup({ config: { adUnitIds: ["222"], viewsPerCredit: 2 } });
  for (const t of ["a", "b", "c", "d"]) await ads.handleCallback(signedQuery({ tx: t }));
  db.store.set(`ai_wallets/${UID}`, { ...db.read(`ai_wallets/${UID}`), planCredits: 1, purchasedCredits: 5 });
  const credits = createAiCredits({ db, now: () => T0 });
  const r = await credits.reserveCredits(UID, 3, "req1");
  assert.equal(r.ok, true);
  assert.deepEqual(r.reservation, { requestId: "req1", amount: 3, fromPlan: 1, fromReward: 2, fromPurchased: 0 });
  let w = db.read(`ai_wallets/${UID}`);
  assert.equal(w.rewardCredits, 0);
  assert.equal(w.purchasedCredits, 5);
  await credits.refundCredits(UID, r.reservation, 2);
  w = db.read(`ai_wallets/${UID}`);
  assert.equal(w.rewardCredits, 2);
  assert.equal(w.planCredits, 0);
});
