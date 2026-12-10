/**
 * Destacados pagados del Mercado (cualquier negocio puede comprarlos desde la app).
 *
 * Qué se destaca (`kind`):
 *  - PRODUCT: un producto publicado (`marketplace_products/{productKey}`).
 *  - PAGE: la página de un negocio (`marketplace_stores/{uid}_{PRODUCTS|HOTEL|LOANS}`).
 *
 * Cómo se paga:
 *  - Con créditos IA (`ai_wallets`): `purchaseWithCredits`, en una sola transacción con su asiento en
 *    `ai_ledger` (tipo FEATURED). Falla cerrado: si algo no cuadra no se cobra ni se activa nada.
 *  - Con Google Play (INAPP consumibles, ver PLAY_PRODUCTS): `prepareIntent` guarda qué se va a
 *    destacar en `featured_intents/{id}` y la app abre la compra con ese id como
 *    `obfuscatedProfileId` (y sha256(uid) como `obfuscatedAccountId`). `redeemPlayPurchase` verifica la
 *    compra con Play y activa lo que dice el intento (así una compra que se canjea al reabrir la app
 *    sigue sabiendo qué destacar). Cada token se reclama una sola vez (`featured_purchase_tokens`).
 *
 * Campaña `featured_campaigns/{kind}_{targetId}` (una por objetivo: comprar de nuevo EXTIENDE
 * `featuredUntil`, no duplica). Solo el servidor la escribe. Lleva los campos que ya lee la app
 * (isFeatured, featuredUntil Timestamp, featuredCity, featuredScope, featuredPriority, productKey,
 * ownerUid, productId) más: kind, businessType, targetId, zoneCity, zoneCountry, zoneKey,
 * status ACTIVE|REMOVED|EXPIRED, review PENDING|APPROVED|REJECTED, paidWith PLAY|CREDITS|MIXED,
 * startsAt, createdAt, updatedAt, creditsPaid {plan,reward,purchased} (lo aún no devuelto) y
 * playOrders (para reembolsos manuales).
 *
 * Se activa al instante con review=PENDING. Si el panel la rechaza: status REMOVED, aviso al dueño con
 * el motivo y se devuelven los créditos; lo pagado por Play lo reembolsa Manuel a mano
 * (`manualPlayRefundNeeded: true`).
 *
 * Todo se inyecta (`db`, `now`, `playClient`, `notify`, `toTimestamp`) para probarlo sin emuladores.
 */
const crypto = require("crypto");
const {
  PACKAGE_NAME,
  sha256,
  walletView,
  computeSpend,
  isTestPurchase,
  mapPlayError,
  AiCreditsError,
} = require("./aiCredits");

const DAY_MS = 24 * 60 * 60 * 1000;
const KINDS = Object.freeze(["PRODUCT", "PAGE"]);
const BUSINESS_TYPES = Object.freeze(["PRODUCTS", "HOTEL", "LOANS"]);
const DURATIONS = Object.freeze([7, 30]);
const MAX_TARGETS_PER_CALL = 20;

/**
 * Productos INAPP consumibles de Google Play (aún NO existen en Play Console: los crea Manuel).
 * Cada unidad destaca UN objetivo. Si Play permite cantidad múltiple, `quantity` cubre varios.
 */
const PLAY_PRODUCTS = Object.freeze({
  featured_product_week: { kind: "PRODUCT", days: 7, pricePen: 5 },
  featured_product_month: { kind: "PRODUCT", days: 30, pricePen: 15 },
  featured_page_week: { kind: "PAGE", days: 7, pricePen: 5 },
  featured_page_month: { kind: "PAGE", days: 30, pricePen: 15 },
});

/** Valores por defecto; `app_config/featured_pricing` puede cambiar cualquiera. */
const DEFAULT_PRICING = Object.freeze({
  creditsPer7Days: { PRODUCT: 2, PAGE: 2 },
  creditsPer30Days: { PRODUCT: 8, PAGE: 8 },
  maxPerZone: 12,
  creditsEnabled: true,
  playEnabled: true,
});

const LEDGER_FEATURED = "FEATURED";
const LEDGER_FEATURED_REFUND = "FEATURED_REFUND";

class FeaturedError extends AiCreditsError {}

function toInt(value) {
  const n = Number(value);
  return Number.isFinite(n) ? Math.trunc(n) : 0;
}

function truthy(raw) {
  return raw === true || String(raw || "").trim().toLowerCase() === "true";
}

/** ms de un Timestamp de Firestore, Date o número. */
function toMillis(raw) {
  if (!raw) return 0;
  if (typeof raw === "number") return raw;
  if (raw instanceof Date) return raw.getTime();
  if (typeof raw.toMillis === "function") return raw.toMillis();
  if (typeof raw._seconds === "number") return raw._seconds * 1000;
  if (typeof raw.seconds === "number") return raw.seconds * 1000;
  return 0;
}

/** Igual que normalizeGeoToken del índice de tiendas: minúsculas, sin tildes ni símbolos. */
function normalizeGeo(raw) {
  return String(raw || "")
    .normalize("NFD")
    .replace(/[̀-ͯ]/g, "")
    .toLowerCase()
    .replace(/[^a-z0-9]+/g, " ")
    .trim();
}

function campaignIdFor(kind, targetId) {
  return `${kind}_${targetId}`;
}

/** Créditos de un número o de un mapa por kind. */
function pickKindValue(raw, kind, fallback) {
  if (typeof raw === "number" && Number.isFinite(raw) && raw >= 0) return Math.trunc(raw);
  if (raw && typeof raw === "object") {
    const v = raw[kind];
    if (typeof v === "number" && Number.isFinite(v) && v >= 0) return Math.trunc(v);
  }
  return fallback;
}

/** Mezcla `app_config/featured_pricing` con los valores por defecto. Pura. */
function resolvePricing(config = {}) {
  const c = config || {};
  const maxPerZone = toInt(c.maxPerZone);
  return {
    creditsPer7Days: {
      PRODUCT: pickKindValue(c.creditsPer7Days, "PRODUCT", DEFAULT_PRICING.creditsPer7Days.PRODUCT),
      PAGE: pickKindValue(c.creditsPer7Days, "PAGE", DEFAULT_PRICING.creditsPer7Days.PAGE),
    },
    creditsPer30Days: {
      PRODUCT: pickKindValue(c.creditsPer30Days, "PRODUCT", DEFAULT_PRICING.creditsPer30Days.PRODUCT),
      PAGE: pickKindValue(c.creditsPer30Days, "PAGE", DEFAULT_PRICING.creditsPer30Days.PAGE),
    },
    maxPerZone: maxPerZone > 0 ? Math.min(maxPerZone, 200) : DEFAULT_PRICING.maxPerZone,
    creditsEnabled: c.creditsEnabled !== false,
    playEnabled: c.playEnabled !== false,
    playProducts: Object.keys(PLAY_PRODUCTS),
  };
}

function creditCost(pricing, kind, days) {
  const table = days === 30 ? pricing.creditsPer30Days : pricing.creditsPer7Days;
  return Math.max(0, toInt(table[kind]));
}

function playProductFor(kind, days) {
  return Object.keys(PLAY_PRODUCTS).find((id) => PLAY_PRODUCTS[id].kind === kind && PLAY_PRODUCTS[id].days === days) || null;
}

/** Valida y limpia el pedido del cliente. Lanza FeaturedError. Pura. */
function normalizeRequest(data = {}) {
  const kind = String(data.kind || "").trim().toUpperCase();
  if (!KINDS.includes(kind)) throw new FeaturedError("INVALID_ARGUMENT", "Tipo de destacado no válido.");
  const days = toInt(data.days);
  if (!DURATIONS.includes(days)) throw new FeaturedError("INVALID_ARGUMENT", "Elige 7 o 30 días.");
  const businessType = String(data.businessType || "").trim().toUpperCase();
  if (businessType && !BUSINESS_TYPES.includes(businessType)) {
    throw new FeaturedError("INVALID_ARGUMENT", "Tipo de negocio no válido.");
  }
  const raw = Array.isArray(data.targetIds) ? data.targetIds : [];
  const targetIds = [];
  for (const t of raw) {
    const id = String(t || "").trim();
    if (!id || id.length > 300 || id.includes("/")) {
      throw new FeaturedError("INVALID_ARGUMENT", "Hay un elemento no válido en la selección.");
    }
    if (!targetIds.includes(id)) targetIds.push(id);
  }
  if (targetIds.length === 0) throw new FeaturedError("INVALID_ARGUMENT", "Elige al menos un elemento para destacar.");
  if (targetIds.length > MAX_TARGETS_PER_CALL) {
    throw new FeaturedError("INVALID_ARGUMENT", `Puedes destacar hasta ${MAX_TARGETS_PER_CALL} a la vez.`);
  }
  if (kind === "PAGE" && targetIds.length !== 1) {
    throw new FeaturedError("INVALID_ARGUMENT", "Destaca una página a la vez.");
  }
  return { kind, days, businessType, targetIds };
}

function isUserBlocked(userData) {
  if (!userData) return false;
  const status = String(userData.accountStatus || "ACTIVE").trim().toUpperCase();
  return truthy(userData.is_banned) || truthy(userData.isBanned) || ["DELETED", "MERGED", "SUSPENDED"].includes(status);
}

function isHiddenOrBanned(data) {
  return truthy(data?.is_hidden_by_admin) || truthy(data?.is_banned) || truthy(data?.isBanned);
}

/** Tipo de negocio de una entrada de marketplace_products. */
function productBusinessType(p) {
  if (p?.isHotel === true || String(p?.sourceCollection || "") === "hotel_room_types") return "HOTEL";
  return "PRODUCTS";
}

/** Siguiente estado de la campaña tras pagar `days`. Pura. */
function extendCampaign(existing, { nowMs, days }) {
  const prevUntil = toMillis(existing?.featuredUntil);
  const prevStatus = String(existing?.status || "");
  const stillRunning = existing && prevStatus === "ACTIVE" && prevUntil > nowMs;
  const startsAtMs = stillRunning ? toMillis(existing.startsAt) || nowMs : nowMs;
  const base = stillRunning ? prevUntil : nowMs;
  // Una campaña ya aprobada que se renueva sigue aprobada; todo lo demás vuelve a revisión.
  const prevReview = String(existing?.review || "");
  const review = prevReview === "APPROVED" ? "APPROVED" : "PENDING";
  return { startsAtMs, untilMs: base + days * DAY_MS, review, extended: !!stillRunning };
}

function createFeatured({
  db,
  now = () => Date.now(),
  playClient = null,
  notify = async () => {},
  toTimestamp = (ms) => new Date(ms),
}) {
  const walletRef = (uid) => db.collection("ai_wallets").doc(uid);
  const ledgerRef = (id) => db.collection("ai_ledger").doc(id);
  const campaignRef = (id) => db.collection("featured_campaigns").doc(id);

  async function loadPricing() {
    const snap = await db.collection("app_config").doc("featured_pricing").get();
    return resolvePricing(snap.exists ? snap.data() : {});
  }

  /**
   * Comprueba que `uid` es dueño de cada objetivo, que está publicado y que no está bloqueado.
   * Devuelve una ficha por objetivo con la zona (ciudad/país del negocio) y datos para el panel.
   */
  async function resolveTargets(uid, req) {
    const userSnap = await db.collection("users").doc(uid).get();
    if (isUserBlocked(userSnap.exists ? userSnap.data() : null)) {
      throw new FeaturedError("PERMISSION_DENIED", "Tu cuenta no puede comprar destacados.");
    }
    const storeCache = new Map();
    const getStore = async (key) => {
      if (!storeCache.has(key)) {
        const s = await db.collection("marketplace_stores").doc(key).get();
        storeCache.set(key, s.exists ? s.data() || {} : null);
      }
      return storeCache.get(key);
    };
    const out = [];
    for (const targetId of req.targetIds) {
      let businessType;
      let name = "";
      let photoUrl = "";
      let productId = "";
      if (req.kind === "PRODUCT") {
        const snap = await db.collection("marketplace_products").doc(targetId).get();
        const p = snap.exists ? snap.data() || {} : null;
        if (!p || String(p.ownerUid || "") !== uid) {
          throw new FeaturedError("PERMISSION_DENIED", "Solo puedes destacar tus propios productos.");
        }
        if (p.active !== true || isHiddenOrBanned(p)) {
          throw new FeaturedError("TARGET_NOT_PUBLISHED", `"${String(p.nombre || p.name || "Un producto").slice(0, 40)}" no está publicado en el Mercado.`);
        }
        businessType = productBusinessType(p);
        name = String(p.nombre || p.name || p.title || "").slice(0, 80);
        photoUrl = String(p.photoUrl || "").slice(0, 500);
        productId = String(p.productId || "");
      } else {
        const type = targetId.slice(uid.length + 1);
        if (!targetId.startsWith(`${uid}_`) || !BUSINESS_TYPES.includes(type)) {
          throw new FeaturedError("PERMISSION_DENIED", "Solo puedes destacar tu propio negocio.");
        }
        businessType = type;
      }
      if (req.businessType && req.businessType !== businessType) {
        throw new FeaturedError("INVALID_ARGUMENT", "La selección no corresponde a este negocio.");
      }
      const store = await getStore(`${uid}_${businessType}`);
      if (!store || String(store.ownerUid || "") !== uid) {
        throw new FeaturedError("TARGET_NOT_PUBLISHED", "Tu negocio aún no está publicado en el Mercado.");
      }
      if (isHiddenOrBanned(store) || truthy(store.verification_revoked)) {
        throw new FeaturedError("TARGET_BLOCKED", "Tu negocio no está visible en el Mercado.");
      }
      if (req.kind === "PAGE") {
        name = String(store.name || "").slice(0, 80);
        photoUrl = String(store.logoUrl || "").slice(0, 500);
      }
      const zoneCity = normalizeGeo(store.cityNormalized || store.city);
      const zoneCountry = String(store.countryCode || "").trim().toUpperCase();
      out.push({
        targetId,
        businessType,
        productId,
        name,
        photoUrl,
        storeName: String(store.name || "").slice(0, 80),
        city: String(store.city || "").slice(0, 80),
        zoneCity,
        zoneCountry,
        zoneKey: `${zoneCountry}|${zoneCity}`,
      });
    }
    return out;
  }

  /** Destacados vigentes de una zona y tipo (sin contar los objetivos que solo se extienden). */
  async function zoneActiveCount(zoneKey, kind, nowMs) {
    const snap = await db
      .collection("featured_campaigns")
      .where("zoneKey", "==", zoneKey)
      .where("kind", "==", kind)
      .where("status", "==", "ACTIVE")
      .get();
    return snap.docs
      .map((d) => ({ id: d.id, ...(d.data() || {}) }))
      .filter((c) => toMillis(c.featuredUntil) > nowMs);
  }

  /** Lanza ZONE_FULL si los objetivos nuevos no caben en su zona. */
  async function assertZoneCapacity(targets, kind, pricing, nowMs) {
    const byZone = new Map();
    for (const t of targets) {
      if (!byZone.has(t.zoneKey)) byZone.set(t.zoneKey, []);
      byZone.get(t.zoneKey).push(t);
    }
    for (const [zoneKey, list] of byZone) {
      const active = await zoneActiveCount(zoneKey, kind, nowMs);
      const activeIds = new Set(active.map((c) => c.id));
      const newOnes = list.filter((t) => !activeIds.has(campaignIdFor(kind, t.targetId))).length;
      if (newOnes > 0 && active.length + newOnes > pricing.maxPerZone) {
        const free = Math.max(0, pricing.maxPerZone - active.length);
        throw new FeaturedError(
          "ZONE_FULL",
          free > 0
            ? `En tu ciudad solo quedan ${free} espacios de destacado. Elige menos.`
            : "Los destacados de tu ciudad están llenos. Vuelve a intentarlo en unos días.",
          { free }
        );
      }
    }
  }

  async function assertNotRejected(targets, kind) {
    for (const t of targets) {
      const snap = await campaignRef(campaignIdFor(kind, t.targetId)).get();
      const c = snap.exists ? snap.data() || {} : null;
      if (c && c.review === "REJECTED" && c.status === "REMOVED") {
        throw new FeaturedError(
          "TARGET_REJECTED",
          `"${t.name || "Este elemento"}" fue rechazado como destacado. Revisa el motivo en tus avisos o escríbenos a soporte.`
        );
      }
    }
  }

  /** Datos de la campaña para `tx.set(..., {merge:true})`. */
  function campaignWrite(uid, kind, t, existing, { nowMs, days, paidWith, creditsSplit, playOrder }) {
    const next = extendCampaign(existing, { nowMs, days });
    const prevPaid = existing?.creditsPaid || {};
    const prevPaidWith = String(existing?.paidWith || "");
    const paidWithAll = prevPaidWith && prevPaidWith !== paidWith && existing?.status === "ACTIVE" ? "MIXED" : paidWith;
    const data = {
      ownerUid: uid,
      kind,
      businessType: t.businessType,
      targetId: t.targetId,
      productKey: kind === "PRODUCT" ? t.targetId : null,
      productId: kind === "PRODUCT" ? t.productId : null,
      targetName: t.name,
      targetPhotoUrl: t.photoUrl,
      storeName: t.storeName,
      featuredCity: t.city,
      featuredScope: "CITY",
      featuredPriority: toInt(existing?.featuredPriority),
      zoneCity: t.zoneCity,
      zoneCountry: t.zoneCountry,
      zoneKey: t.zoneKey,
      isFeatured: true,
      status: "ACTIVE",
      review: next.review,
      paidWith: paidWithAll,
      startsAt: toTimestamp(next.startsAtMs),
      featuredUntil: toTimestamp(next.untilMs),
      createdAt: existing?.createdAt || toTimestamp(nowMs),
      updatedAt: toTimestamp(nowMs),
      purchasesCount: toInt(existing?.purchasesCount) + 1,
      paidDays: toInt(existing?.paidDays) + days,
      removedReason: null,
    };
    if (creditsSplit) {
      data.creditsPaid = {
        plan: toInt(prevPaid.plan) + creditsSplit.fromPlan,
        reward: toInt(prevPaid.reward) + creditsSplit.fromReward,
        purchased: toInt(prevPaid.purchased) + creditsSplit.fromPurchased,
      };
    }
    if (playOrder) {
      const orders = Array.isArray(existing?.playOrders) ? existing.playOrders.slice(-19) : [];
      orders.push(playOrder);
      data.playOrders = orders;
    }
    if (next.review === "PENDING") data.reviewReason = null;
    return { data, untilMs: next.untilMs, extended: next.extended };
  }

  /** Cotización para la app: costo en créditos, saldo y productos de Play. */
  async function quote(uid, data) {
    const req = normalizeRequest(data);
    const pricing = await loadPricing();
    const unit = creditCost(pricing, req.kind, req.days);
    const w = await walletRef(uid).get();
    const wallet = walletView(w.exists ? w.data() : {});
    return {
      kind: req.kind,
      days: req.days,
      count: req.targetIds.length,
      creditsPerTarget: unit,
      totalCredits: unit * req.targetIds.length,
      wallet,
      creditsEnabled: pricing.creditsEnabled,
      playEnabled: pricing.playEnabled,
      playProductId: playProductFor(req.kind, req.days),
      maxPerZone: pricing.maxPerZone,
    };
  }

  /** Compra con créditos IA. Idempotente por requestId. */
  async function purchaseWithCredits(uid, data) {
    const req = normalizeRequest(data);
    const requestId = String(data?.requestId || "").trim().slice(0, 100) || crypto.randomUUID();
    if (!/^[A-Za-z0-9_-]{6,100}$/.test(requestId)) throw new FeaturedError("INVALID_ARGUMENT", "Solicitud no válida.");
    const pricing = await loadPricing();
    if (!pricing.creditsEnabled) throw new FeaturedError("DISABLED", "El pago con créditos no está disponible por ahora.");
    const unit = creditCost(pricing, req.kind, req.days);
    const total = unit * req.targetIds.length;
    const nowMs = now();
    const ledgerId = `featured_${uid}_${requestId}`;

    const prior = await ledgerRef(ledgerId).get();
    if (prior.exists) {
      const w = await walletRef(uid).get();
      return { ok: true, alreadyApplied: true, campaignIds: prior.data().campaignIds || [], wallet: walletView(w.exists ? w.data() : {}) };
    }

    const targets = await resolveTargets(uid, req);
    await assertNotRejected(targets, req.kind);
    await assertZoneCapacity(targets, req.kind, pricing, nowMs);

    return db.runTransaction(async (tx) => {
      const refs = targets.map((t) => campaignRef(campaignIdFor(req.kind, t.targetId)));
      const [wSnap, lSnap, ...cSnaps] = await Promise.all([tx.get(walletRef(uid)), tx.get(ledgerRef(ledgerId)), ...refs.map((r) => tx.get(r))]);
      const wallet = wSnap.exists ? wSnap.data() || {} : {};
      if (lSnap.exists) {
        return { ok: true, alreadyApplied: true, campaignIds: lSnap.data().campaignIds || [], wallet: walletView(wallet) };
      }
      if (!computeSpend(wallet, total).ok) {
        throw new FeaturedError("INSUFFICIENT_CREDITS", `Necesitas ${total} créditos. Tienes ${walletView(wallet).total}.`, {
          needed: total,
          balance: walletView(wallet).total,
        });
      }
      // Cobro objetivo por objetivo para saber de qué bolsa salió cada uno (reembolso exacto).
      let running = walletView(wallet);
      const results = [];
      targets.forEach((t, i) => {
        const split = computeSpend(running, unit);
        running = walletView({
          planCredits: running.planCredits - split.fromPlan,
          rewardCredits: running.rewardCredits - split.fromReward,
          purchasedCredits: running.purchasedCredits - split.fromPurchased,
        });
        const existing = cSnaps[i].exists ? cSnaps[i].data() || {} : null;
        const w = campaignWrite(uid, req.kind, t, existing, {
          nowMs,
          days: req.days,
          paidWith: "CREDITS",
          creditsSplit: split,
        });
        tx.set(refs[i], w.data, { merge: true });
        results.push({ campaignId: refs[i].id, targetId: t.targetId, featuredUntil: w.untilMs, extended: w.extended, review: w.data.review, split });
      });
      const before = walletView(wallet);
      const after = running;
      tx.set(walletRef(uid), { uid, planCredits: after.planCredits, rewardCredits: after.rewardCredits, purchasedCredits: after.purchasedCredits, updatedAt: nowMs }, { merge: true });
      tx.set(ledgerRef(ledgerId), {
        uid,
        type: LEDGER_FEATURED,
        reason: "FEATURED",
        amount: total,
        planDelta: after.planCredits - before.planCredits,
        rewardDelta: after.rewardCredits - before.rewardCredits,
        purchasedDelta: after.purchasedCredits - before.purchasedCredits,
        balanceAfter: after.total,
        kind: req.kind,
        days: req.days,
        campaignIds: results.map((r) => r.campaignId),
        requestId,
        createdAt: nowMs,
      });
      return {
        ok: true,
        alreadyApplied: false,
        credits: total,
        campaigns: results.map(({ split, ...r }) => r),
        campaignIds: results.map((r) => r.campaignId),
        wallet: after,
      };
    });
  }

  /** Guarda qué se va a pagar con Play y devuelve el id que viaja en la compra. */
  async function prepareIntent(uid, data) {
    const req = normalizeRequest(data);
    const pricing = await loadPricing();
    if (!pricing.playEnabled) throw new FeaturedError("DISABLED", "El pago con Google Play no está disponible por ahora.");
    const targets = await resolveTargets(uid, req);
    await assertNotRejected(targets, req.kind);
    await assertZoneCapacity(targets, req.kind, pricing, now());
    const productId = playProductFor(req.kind, req.days);
    // 32 hex: cabe en obfuscatedProfileId (máx. 64) y no revela nada.
    const intentId = crypto.randomBytes(16).toString("hex");
    await db.collection("featured_intents").doc(intentId).set({
      uid,
      kind: req.kind,
      businessType: req.businessType || targets[0].businessType,
      targetIds: req.targetIds,
      days: req.days,
      productId,
      status: "OPEN",
      createdAt: now(),
    });
    return { intentId, productId, quantity: req.targetIds.length };
  }

  /** Verifica una compra de Play, la reclama y activa sus destacados. Idempotente por token. */
  async function redeemPlayPurchase(uid, data = {}) {
    const token = String(data.purchaseToken || "").trim();
    const productId = String(data.productId || "").trim();
    const product = PLAY_PRODUCTS[productId];
    if (!product) throw new FeaturedError("INVALID_PRODUCT", "Ese destacado no existe.");
    if (token.length < 10) throw new FeaturedError("INVALID_PURCHASE", "Falta el comprobante de la compra.");
    if (!playClient) throw new FeaturedError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");

    const tokenHash = sha256(token);
    const tokenRef = db.collection("featured_purchase_tokens").doc(tokenHash);
    const existing = await tokenRef.get();
    if (existing.exists) {
      const d = existing.data() || {};
      if (d.uid !== uid) throw new FeaturedError("ACCOUNT_MISMATCH", "Esta compra pertenece a otra cuenta.");
      return { ok: true, alreadyRedeemed: true, campaignIds: d.campaignIds || [] };
    }

    let purchase;
    try {
      purchase = await playClient.getProductPurchase(PACKAGE_NAME, productId, token);
    } catch (err) {
      throw mapPlayError(err);
    }
    if (toInt(purchase?.purchaseState) !== 0) {
      throw new FeaturedError("PURCHASE_NOT_COMPLETED", "El pago aún no se completa. Tu destacado se activará cuando Google Play lo confirme.");
    }
    if (String(purchase?.obfuscatedExternalAccountId || "") !== sha256(uid)) {
      throw new FeaturedError("ACCOUNT_MISMATCH", "Esta compra se hizo con otra cuenta de GoMezMart.");
    }
    const testPurchase = isTestPurchase(purchase);
    if (testPurchase) {
      const adminSnap = await db.collection("admins").doc(uid).get();
      if (!adminSnap.exists) {
        throw new FeaturedError("TEST_PURCHASE_NOT_ALLOWED", "Esta es una compra de prueba de Google Play y no activa destacados.");
      }
    }

    // Qué destacar: el intento que viaja en la compra (seguro ante reinicios) o, si no hay, lo que envía la app.
    const intentId = String(purchase?.obfuscatedExternalProfileId || data.intentId || "").trim();
    let req;
    let intentRef = null;
    if (intentId) {
      intentRef = db.collection("featured_intents").doc(intentId);
      const iSnap = await intentRef.get();
      const intent = iSnap.exists ? iSnap.data() || {} : null;
      if (!intent || intent.uid !== uid) throw new FeaturedError("INVALID_PURCHASE", "No encontramos qué querías destacar con esta compra.");
      req = normalizeRequest(intent);
    } else {
      req = normalizeRequest({ ...data, days: product.days, kind: product.kind });
    }
    if (req.kind !== product.kind || req.days !== product.days) {
      throw new FeaturedError("INVALID_PURCHASE", "La compra no corresponde a este destacado.");
    }
    const quantity = Math.max(1, toInt(purchase?.quantity) || 1);
    const paidTargets = req.targetIds.slice(0, quantity);
    const unpaidTargetIds = req.targetIds.slice(quantity);
    // Tras el pago no se rechaza por cupo de zona ni por un rechazo anterior: ya pagó.
    // Si el objetivo dejó de ser válido (despublicado o bloqueado) la compra queda sin
    // consumir y la app muestra el motivo (Manuel puede reembolsar desde Play).
    const targets = await resolveTargets(uid, { ...req, targetIds: paidTargets });
    const nowMs = now();
    const orderId = String(purchase?.orderId || "");

    const result = await db.runTransaction(async (tx) => {
      const refs = targets.map((t) => campaignRef(campaignIdFor(req.kind, t.targetId)));
      const [tSnap, ...cSnaps] = await Promise.all([tx.get(tokenRef), ...refs.map((r) => tx.get(r))]);
      if (tSnap.exists) {
        const d = tSnap.data() || {};
        if (d.uid !== uid) throw new FeaturedError("ACCOUNT_MISMATCH", "Esta compra pertenece a otra cuenta.");
        return { ok: true, alreadyRedeemed: true, campaignIds: d.campaignIds || [] };
      }
      if (toInt(purchase?.consumptionState) === 1) {
        throw new FeaturedError("ALREADY_CONSUMED", "Esta compra ya fue usada.");
      }
      const campaigns = [];
      targets.forEach((t, i) => {
        const existingC = cSnaps[i].exists ? cSnaps[i].data() || {} : null;
        const w = campaignWrite(uid, req.kind, t, existingC, {
          nowMs,
          days: req.days,
          paidWith: "PLAY",
          playOrder: { orderId, tokenHash, productId, days: req.days, at: nowMs },
        });
        tx.set(refs[i], w.data, { merge: true });
        campaigns.push({ campaignId: refs[i].id, targetId: t.targetId, featuredUntil: w.untilMs, extended: w.extended, review: w.data.review });
      });
      tx.set(tokenRef, {
        uid,
        productId,
        orderId,
        intentId: intentId || null,
        kind: req.kind,
        days: req.days,
        quantity,
        campaignIds: campaigns.map((c) => c.campaignId),
        pricePen: product.pricePen * campaigns.length,
        testPurchase,
        voided: false,
        createdAt: nowMs,
      });
      if (intentRef) tx.set(intentRef, { status: "REDEEMED", redeemedAt: nowMs, tokenHash }, { merge: true });
      return { ok: true, alreadyRedeemed: false, campaigns, campaignIds: campaigns.map((c) => c.campaignId), unpaidTargetIds };
    });

    if (!result.alreadyRedeemed && toInt(purchase?.acknowledgementState) !== 1 && playClient.acknowledgeProductPurchase) {
      try {
        await playClient.acknowledgeProductPurchase(PACKAGE_NAME, productId, token);
      } catch (err) {
        console.warn("No se pudo reconocer la compra de destacado en Play:", err?.message || err);
      }
    }
    return result;
  }

  /** Reembolso de Google (voided): quita los días pagados con ese token y apaga la campaña. Idempotente. */
  async function applyVoidedPurchase(voided) {
    const token = String(voided?.purchaseToken || "").trim();
    if (!token) return { applied: false };
    const tokenHash = sha256(token);
    const tokenRef = db.collection("featured_purchase_tokens").doc(tokenHash);
    const nowMs = now();
    return db.runTransaction(async (tx) => {
      const tSnap = await tx.get(tokenRef);
      if (!tSnap.exists) return { applied: false };
      const d = tSnap.data() || {};
      if (d.voided === true) return { applied: false };
      const ids = Array.isArray(d.campaignIds) ? d.campaignIds : [];
      const snaps = await Promise.all(ids.map((id) => tx.get(campaignRef(id))));
      snaps.forEach((s, i) => {
        if (!s.exists) return;
        tx.set(
          campaignRef(ids[i]),
          {
            isFeatured: false,
            status: "REMOVED",
            removedReason: "PLAY_REFUNDED",
            removedAt: toTimestamp(nowMs),
            updatedAt: toTimestamp(nowMs),
          },
          { merge: true }
        );
      });
      tx.set(tokenRef, { voided: true, voidedAt: nowMs }, { merge: true });
      return { applied: true, uid: d.uid, campaignIds: ids };
    });
  }

  async function reconcileVoidedPurchases({ lookbackDays = 30 } = {}) {
    if (!playClient?.listVoidedPurchases) throw new FeaturedError("PLAY_API_NOT_CONFIGURED", "Google Play no está configurado.");
    const startTime = now() - lookbackDays * DAY_MS;
    let pageToken;
    let applied = 0;
    let seen = 0;
    do {
      let page;
      try {
        page = await playClient.listVoidedPurchases(PACKAGE_NAME, { startTime, pageToken, type: 0 });
      } catch (err) {
        throw mapPlayError(err);
      }
      for (const v of page?.voidedPurchases || []) {
        seen += 1;
        const r = await applyVoidedPurchase(v);
        if (r.applied) applied += 1;
      }
      pageToken = page?.tokenPagination?.nextPageToken;
    } while (pageToken);
    return { seen, applied };
  }

  /** Marca EXPIRED las campañas vencidas (la app ya las oculta por fecha; esto ordena el panel). */
  async function expireCampaigns({ limit = 400 } = {}) {
    const nowMs = now();
    const snap = await db
      .collection("featured_campaigns")
      .where("isFeatured", "==", true)
      .where("featuredUntil", "<=", toTimestamp(nowMs))
      .limit(limit)
      .get();
    let expired = 0;
    for (const doc of snap.docs) {
      const c = doc.data() || {};
      if (toMillis(c.featuredUntil) > nowMs) continue;
      await doc.ref.set({ isFeatured: false, status: c.status === "ACTIVE" ? "EXPIRED" : c.status || "EXPIRED", updatedAt: toTimestamp(nowMs) }, { merge: true });
      expired += 1;
    }
    return { expired, more: snap.docs.length >= limit };
  }

  function campaignView(id, c, metrics) {
    return {
      id,
      ownerUid: c.ownerUid || "",
      kind: c.kind || "PRODUCT",
      businessType: c.businessType || "",
      targetId: c.targetId || c.productKey || "",
      targetName: c.targetName || "",
      targetPhotoUrl: c.targetPhotoUrl || "",
      storeName: c.storeName || "",
      city: c.featuredCity || "",
      zoneKey: c.zoneKey || "",
      status: c.status || (c.isFeatured ? "ACTIVE" : "EXPIRED"),
      review: c.review || "APPROVED",
      reviewReason: c.reviewReason || null,
      removedReason: c.removedReason || null,
      paidWith: c.paidWith || "ADMIN",
      paidDays: toInt(c.paidDays),
      purchasesCount: toInt(c.purchasesCount),
      creditsPaid: c.creditsPaid || null,
      playOrders: Array.isArray(c.playOrders) ? c.playOrders : [],
      manualPlayRefundNeeded: c.manualPlayRefundNeeded === true,
      startsAt: toMillis(c.startsAt) || null,
      featuredUntil: toMillis(c.featuredUntil) || null,
      createdAt: toMillis(c.createdAt) || null,
      impressions: toInt(metrics?.impressionsCount),
      clicks: toInt(metrics?.clicksCount),
    };
  }

  async function metricsFor(ids) {
    const out = new Map();
    await Promise.all(
      ids.map(async (id) => {
        const s = await db.collection("featured_metrics").doc(id).get();
        if (s.exists) out.set(id, s.data() || {});
      })
    );
    return out;
  }

  /** Panel: campañas con filtros opcionales review / status (orden: más nuevas primero). */
  async function adminList({ review, status, limit = 100 } = {}) {
    const max = Math.min(Math.max(1, toInt(limit) || 100), 300);
    let q = db.collection("featured_campaigns");
    const r = String(review || "").trim().toUpperCase();
    const s = String(status || "").trim().toUpperCase();
    if (r && !["PENDING", "APPROVED", "REJECTED"].includes(r)) throw new FeaturedError("INVALID_ARGUMENT", "Filtro de revisión no válido.");
    if (s && !["ACTIVE", "REMOVED", "EXPIRED"].includes(s)) throw new FeaturedError("INVALID_ARGUMENT", "Filtro de estado no válido.");
    if (r) q = q.where("review", "==", r);
    if (s) q = q.where("status", "==", s);
    // Solo igualdades (sin índice compuesto); se ordena aquí.
    const snap = await (r || s ? q.limit(1000) : q.orderBy("createdAt", "desc").limit(max)).get();
    const docs = snap.docs
      .map((d) => ({ id: d.id, data: d.data() || {} }))
      .sort((a, b) => toMillis(b.data.createdAt) - toMillis(a.data.createdAt))
      .slice(0, max);
    const metrics = await metricsFor(docs.map((d) => d.id));
    return { campaigns: docs.map((d) => campaignView(d.id, d.data, metrics.get(d.id))) };
  }

  /** Panel: aprobar o quitar (con motivo). Quitar devuelve los créditos y avisa al dueño. */
  async function adminReview(adminUid, { id, decision, reason } = {}) {
    const campaignId = String(id || "").trim();
    const dec = String(decision || "").trim().toUpperCase();
    const why = String(reason || "").trim().slice(0, 300);
    if (!campaignId || campaignId.includes("/")) throw new FeaturedError("INVALID_ARGUMENT", "Falta la campaña.");
    if (!["APPROVE", "REJECT"].includes(dec)) throw new FeaturedError("INVALID_ARGUMENT", 'La decisión debe ser "APPROVE" o "REJECT".');
    if (dec === "REJECT" && why.length < 5) throw new FeaturedError("INVALID_ARGUMENT", "Escribe un motivo de al menos 5 caracteres.");
    const nowMs = now();
    const ref = campaignRef(campaignId);
    const result = await db.runTransaction(async (tx) => {
      const cSnap = await tx.get(ref);
      if (!cSnap.exists) throw new FeaturedError("NOT_FOUND", "La campaña no existe.");
      const c = cSnap.data() || {};
      const uid = String(c.ownerUid || "");
      if (dec === "APPROVE") {
        const patch = { review: "APPROVED", reviewReason: why || null, reviewedBy: adminUid, reviewedAt: toTimestamp(nowMs), updatedAt: toTimestamp(nowMs) };
        // Aprobar algo quitado por rechazo lo vuelve a mostrar si aún le queda tiempo.
        if (c.status === "REMOVED" && c.removedReason === "REJECTED" && toMillis(c.featuredUntil) > nowMs) {
          Object.assign(patch, { status: "ACTIVE", isFeatured: true, removedReason: null });
        }
        tx.set(ref, patch, { merge: true });
        return { uid, decision: dec, refunded: 0, c };
      }
      const paid = c.creditsPaid || {};
      const refund = { plan: Math.max(0, toInt(paid.plan)), reward: Math.max(0, toInt(paid.reward)), purchased: Math.max(0, toInt(paid.purchased)) };
      const refundTotal = refund.plan + refund.reward + refund.purchased;
      const reviewSeq = toInt(c.reviewSeq) + 1;
      const hadPlay = Array.isArray(c.playOrders) && c.playOrders.length > 0;
      let walletAfter = null;
      if (refundTotal > 0 && uid) {
        const wSnap = await tx.get(walletRef(uid));
        const before = walletView(wSnap.exists ? wSnap.data() : {});
        walletAfter = walletView({
          planCredits: before.planCredits + refund.plan,
          rewardCredits: before.rewardCredits + refund.reward,
          purchasedCredits: before.purchasedCredits + refund.purchased,
        });
        tx.set(walletRef(uid), { uid, planCredits: walletAfter.planCredits, rewardCredits: walletAfter.rewardCredits, purchasedCredits: walletAfter.purchasedCredits, updatedAt: nowMs }, { merge: true });
        tx.set(ledgerRef(`featured_refund_${campaignId}_${reviewSeq}`), {
          uid,
          type: LEDGER_FEATURED_REFUND,
          reason: "FEATURED_REJECTED",
          amount: refundTotal,
          planDelta: refund.plan,
          rewardDelta: refund.reward,
          purchasedDelta: refund.purchased,
          balanceAfter: walletAfter.total,
          campaignId,
          adminUid,
          createdAt: nowMs,
        });
      }
      tx.set(
        ref,
        {
          review: "REJECTED",
          reviewReason: why,
          status: "REMOVED",
          isFeatured: false,
          removedReason: "REJECTED",
          removedAt: toTimestamp(nowMs),
          reviewedBy: adminUid,
          reviewedAt: toTimestamp(nowMs),
          reviewSeq,
          creditsPaid: { plan: 0, reward: 0, purchased: 0 },
          creditsRefunded: toInt(c.creditsRefunded) + refundTotal,
          manualPlayRefundNeeded: hadPlay ? true : c.manualPlayRefundNeeded === true,
          updatedAt: toTimestamp(nowMs),
        },
        { merge: true }
      );
      return { uid, decision: dec, refunded: refundTotal, manualPlayRefundNeeded: hadPlay, wallet: walletAfter, c };
    });

    if (result.decision === "REJECT" && result.uid) {
      const name = result.c.targetName || (result.c.kind === "PAGE" ? "tu página" : "tu producto");
      const refundText = result.refunded > 0 ? ` Te devolvimos ${result.refunded} créditos.` : "";
      const playText = result.manualPlayRefundNeeded ? " Lo pagado con Google Play se te reembolsará." : "";
      try {
        await notify(result.uid, {
          type: "featured_rejected",
          title: "Tu destacado fue retirado",
          message: `Retiramos "${name}" de Destacados. Motivo: ${why}.${refundText}${playText}`,
          campaignId,
        });
      } catch (err) {
        console.warn(`No se pudo avisar del rechazo del destacado ${campaignId}:`, err?.message || err);
      }
    }
    const { c, ...rest } = result;
    return { ok: true, id: campaignId, ...rest };
  }

  /** Para el vendedor: sus destacados (activos y vencidos) con vistas y clics. */
  async function myStats(uid, { businessType } = {}) {
    const type = String(businessType || "").trim().toUpperCase();
    const snap = await db.collection("featured_campaigns").where("ownerUid", "==", uid).limit(300).get();
    let docs = snap.docs.map((d) => ({ id: d.id, data: d.data() || {} }));
    if (type) docs = docs.filter((d) => !d.data.businessType || d.data.businessType === type);
    docs.sort((a, b) => toMillis(b.data.featuredUntil) - toMillis(a.data.featuredUntil));
    const metrics = await metricsFor(docs.map((d) => d.id));
    const nowMs = now();
    const campaigns = docs.map((d) => {
      const v = campaignView(d.id, d.data, metrics.get(d.id));
      // El vendedor no ve datos internos del panel.
      delete v.playOrders;
      delete v.creditsPaid;
      delete v.manualPlayRefundNeeded;
      v.running = v.status === "ACTIVE" && (v.featuredUntil || 0) > nowMs;
      return v;
    });
    return { campaigns };
  }

  /**
   * Para el vendedor: vistas y clics de sus productos y visitas de su página (últimos `days` días).
   * Contadores que suman los compradores: `store_metrics/{storeKey}/days/{yyyymmdd}` y
   * `product_metrics/{productKey}` (totales).
   */
  async function businessStats(uid, { businessType, days = 30 } = {}) {
    const type = String(businessType || "").trim().toUpperCase();
    if (!BUSINESS_TYPES.includes(type)) throw new FeaturedError("INVALID_ARGUMENT", "Tipo de negocio no válido.");
    const span = [7, 30, 90].includes(toInt(days)) ? toInt(days) : 30;
    const storeKey = `${uid}_${type}`;
    const nowMs = now();
    const dayIds = [];
    for (let i = span - 1; i >= 0; i -= 1) dayIds.push(new Date(nowMs - i * DAY_MS).toISOString().slice(0, 10).replace(/-/g, ""));
    const daySnaps = await Promise.all(dayIds.map((d) => db.collection("store_metrics").doc(storeKey).collection("days").doc(d).get()));
    const series = daySnaps.map((s, i) => {
      const d = s.exists ? s.data() || {} : {};
      return { day: dayIds[i], pageVisits: toInt(d.pageVisits), productViews: toInt(d.productViews), productClicks: toInt(d.productClicks) };
    });
    const totals = series.reduce(
      (acc, r) => ({ pageVisits: acc.pageVisits + r.pageVisits, productViews: acc.productViews + r.productViews, productClicks: acc.productClicks + r.productClicks }),
      { pageVisits: 0, productViews: 0, productClicks: 0 }
    );
    let products = [];
    if (type !== "LOANS") {
      const pSnap = await db.collection("marketplace_products").where("ownerUid", "==", uid).limit(300).get();
      const own = pSnap.docs
        .map((d) => ({ id: d.id, data: d.data() || {} }))
        .filter((d) => d.data.active === true && productBusinessType(d.data) === type);
      const mSnaps = await Promise.all(own.map((p) => db.collection("product_metrics").doc(p.id).get()));
      products = own
        .map((p, i) => {
          const m = mSnaps[i].exists ? mSnaps[i].data() || {} : {};
          return {
            productKey: p.id,
            name: String(p.data.nombre || p.data.name || p.data.title || ""),
            photoUrl: String(p.data.photoUrl || ""),
            views: toInt(m.viewsCount),
            clicks: toInt(m.clicksCount),
          };
        })
        .sort((a, b) => b.views + b.clicks - (a.views + a.clicks))
        .slice(0, 50);
    }
    return { businessType: type, days: span, totals, series, products };
  }

  return {
    loadPricing,
    quote,
    purchaseWithCredits,
    prepareIntent,
    redeemPlayPurchase,
    applyVoidedPurchase,
    reconcileVoidedPurchases,
    expireCampaigns,
    adminList,
    adminReview,
    myStats,
    businessStats,
  };
}

module.exports = {
  DAY_MS,
  PLAY_PRODUCTS,
  DEFAULT_PRICING,
  MAX_TARGETS_PER_CALL,
  LEDGER_FEATURED,
  LEDGER_FEATURED_REFUND,
  FeaturedError,
  resolvePricing,
  creditCost,
  playProductFor,
  normalizeRequest,
  extendCampaign,
  campaignIdFor,
  normalizeGeo,
  createFeatured,
};
