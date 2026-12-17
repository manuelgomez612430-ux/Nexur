/**
 * Pedidos confiables (anti pedidos falsos), estilo Mercado Libre.
 *
 * - Perfil de comprador en `users/{uid}/private/buyer` (solo lo escribe el servidor; el dueño lo lee):
 *   nombre real, celular verificado por SMS, dirección, insignia de DNI y reputación.
 * - `confirmPhone`: lee el celular de Firebase Auth (enlazado por SMS en la app), impide el mismo
 *   número en dos cuentas (`buyer_phone_index/{sha256}`) y marca `phoneVerified`.
 * - `verifyDni`: consulta RENIEC (apisperu) en el servidor, compara el nombre y marca
 *   `identityVerified`. El DNI completo solo se guarda en `users/{uid}/private/contact`.
 * - `placeOrder`: crea `orders/{id}` con los datos del perfil (no los que mande la app), aplica
 *   límites de pedidos pendientes, bloqueos del negocio y la regla de "no se presentó".
 * - `handleOrderWrite`: marca `buyerUnverified` en pedidos de versiones viejas, cuenta entregas y
 *   "no se presentó" en la reputación y programa el borrado de datos de entrega a los 30 días.
 * - `purgeExpiredOrderPii`: borra celular y dirección exacta de pedidos cerrados hace 30 días.
 *
 * Firestore, Auth y la consulta de DNI se inyectan para probarlo sin emuladores
 * (test/buyerTrust.test.js).
 */
const crypto = require("node:crypto");
const geo = require("./marketplaceIndex");

const BUYER_DOC = "buyer";
const CONTACT_DOC = "contact";
const PHONE_INDEX = "buyer_phone_index";
const DNI_INDEX = "buyer_dni_index";
const TRUST_EVENTS = "buyer_trust_events";

const DAY_MS = 24 * 60 * 60 * 1000;
const PII_RETENTION_MS = 30 * DAY_MS;
const NO_SHOW_WINDOW_MS = 30 * DAY_MS;
const NO_SHOW_COOLDOWN_MS = 7 * DAY_MS;
const NO_SHOW_THRESHOLD = 2;
const NEW_ACCOUNT_PENDING_LIMIT = 2;
const TRUSTED_PENDING_LIMIT = 5;
const TRUSTED_MIN_DELIVERED = 3;
const MAX_DNI_ATTEMPTS_PER_DAY = 3;
const MAX_ITEMS = 100;
const MAX_QUANTITY = 9999;
const MAX_DELIVERY_FEE = 1000;

const TERMINAL_STATUSES = Object.freeze(["DELIVERED", "CANCELLED", "REJECTED", "NO_SHOW"]);
const PAYMENT_METHODS = Object.freeze(["CASH", "YAPE_PLIN", "CARD_ON_DELIVERY"]);
// DELIVERY = reparto local (misma ciudad), SHIPPING = envío nacional (o global si la tienda cubre todo el mundo).
const DELIVERY_TYPES = Object.freeze(["DELIVERY", "PICKUP", "SHIPPING"]);

// Rellenos típicos que la gente escribe en vez de su nombre real.
const PLACEHOLDER_NAMES = new Set([
  "cliente", "comprador", "usuario", "user", "test", "prueba", "asd", "asdf", "qwe", "qwerty", "xd", "xxx",
  "nn", "na", "no", "si", "ninguno", "nadie", "anonimo", "anonymous", "admin", "hola", "jaja", "jajaja",
  "lol", "abc", "aaa", "nombre", "apellido", "sin nombre", "gomezmart", "nexur", "tienda", "fulano", "mengano",
]);

class TrustError extends Error {
  /** `code` es un código de HttpsError (invalid-argument, failed-precondition, ...). */
  constructor(code, message, details = undefined) {
    super(message);
    this.code = code;
    this.details = details;
  }
}

// ----------------------------------------------------------------------------------------------
// Funciones puras
// ----------------------------------------------------------------------------------------------

function cleanText(raw, maxLen) {
  if (raw === undefined || raw === null) return "";
  return String(raw).replace(/[\u0000-\u001f\u007f]/g, " ").replace(/\s+/g, " ").trim().slice(0, maxLen);
}

function toNumberOrNull(raw) {
  if (raw === null || raw === undefined || raw === "") return null;
  const n = typeof raw === "number" ? raw : Number(String(raw).replace(",", "."));
  return Number.isFinite(n) ? n : null;
}

function round2(n) {
  return Math.round(n * 100) / 100;
}

/** "+51 987 654 321" → "+51987654321". Solo acepta E.164 (lo que entrega Firebase Auth). */
function normalizePhone(raw) {
  const s = String(raw || "").replace(/[\s()-]/g, "");
  return /^\+[1-9]\d{6,14}$/.test(s) ? s : "";
}

function sha256(value) {
  return crypto.createHash("sha256").update(String(value)).digest("hex");
}

function maskPhone(e164) {
  const s = normalizePhone(e164);
  if (!s) return "";
  return `${s.slice(0, 3)} ••• ••• ${s.slice(-3)}`;
}

/** Letras sin tildes en mayúsculas, para comparar nombres con RENIEC. */
function normalizeForCompare(raw) {
  return String(raw || "")
    .normalize("NFD")
    .replace(/[̀-ͯ]/g, "")
    .toUpperCase()
    .replace(/[^A-ZÑ ]/g, " ")
    .replace(/\s+/g, " ")
    .trim();
}

function tokens(raw) {
  return normalizeForCompare(raw).split(" ").filter((t) => t.length >= 2);
}

/**
 * ¿El nombre declarado coincide con RENIEC? Pide que el primer nombre declarado esté entre los
 * nombres de RENIEC y que el primer apellido declarado sea el apellido paterno o materno.
 */
function namesMatch(declared, reniec) {
  const firstTokens = tokens(declared?.firstName);
  const lastTokens = tokens(declared?.lastName);
  const reniecFirst = tokens(reniec?.nombres);
  const reniecLast = [...tokens(reniec?.apellidoPaterno), ...tokens(reniec?.apellidoMaterno)];
  if (!firstTokens.length || !lastTokens.length || !reniecFirst.length || !reniecLast.length) return false;
  return reniecFirst.includes(firstTokens[0]) && reniecLast.includes(lastTokens[0]);
}

/** Valida nombre y dirección que manda el asistente de la app. */
function validateProfileInput(input) {
  const data = input || {};
  const out = {};
  if (data.firstName !== undefined || data.lastName !== undefined) {
    const firstName = cleanText(data.firstName, 60);
    const lastName = cleanText(data.lastName, 60);
    if (firstName.length < 2 || lastName.length < 2) {
      throw new TrustError("invalid-argument", "Escribe tu nombre y apellido reales.");
    }
    if (!/^[\p{L} .'-]+$/u.test(`${firstName} ${lastName}`)) {
      throw new TrustError("invalid-argument", "El nombre solo puede tener letras (sin números ni emojis).");
    }
    if (!looksLikeRealName(firstName) || !looksLikeRealName(lastName)) {
      throw new TrustError(
        "invalid-argument",
        "Escribe tu nombre y apellido reales (como en tu documento). Tu apodo se sigue mostrando en el Mercado."
      );
    }
    out.firstName = firstName;
    out.lastName = lastName;
  }
  if (data.address !== undefined) {
    if (data.address === null) {
      out.address = null;
    } else {
      const a = data.address || {};
      const street = cleanText(a.street, 200);
      const district = cleanText(a.district, 80);
      const city = cleanText(a.city, 80);
      const countryCode = String(a.countryCode || "").trim().toUpperCase();
      const reference = cleanText(a.reference, 200);
      const lat = toNumberOrNull(a.lat);
      const lng = toNumberOrNull(a.lng);
      if (street.length < 4) throw new TrustError("invalid-argument", "Escribe la calle y el número.");
      if (district.length < 2) throw new TrustError("invalid-argument", "Escribe tu distrito.");
      if (city.length < 2) throw new TrustError("invalid-argument", "Escribe tu ciudad.");
      if (!/^[A-Z]{2}$/.test(countryCode)) throw new TrustError("invalid-argument", "Elige tu país.");
      const hasPoint = lat !== null && lng !== null && Math.abs(lat) <= 90 && Math.abs(lng) <= 180 && (lat !== 0 || lng !== 0);
      out.address = {
        street,
        district,
        city,
        countryCode,
        reference,
        lat: hasPoint ? lat : 0,
        lng: hasPoint ? lng : 0,
      };
    }
  }
  return out;
}

/** ¿Parece un nombre real y no un apodo o relleno? (cada parte por separado). Pura. */
function looksLikeRealName(part) {
  const clean = normalizeForCompare(part).toLowerCase();
  if (clean.replace(/[^a-zñ]/g, "").length < 2) return false;
  if (PLACEHOLDER_NAMES.has(clean)) return false;
  const words = clean.split(" ").filter(Boolean);
  if (words.some((w) => PLACEHOLDER_NAMES.has(w))) return false;
  // "aaaa", "jjjj": tres letras iguales seguidas.
  if (/(.)\1\1/.test(clean.replace(/ /g, ""))) return false;
  // Sin vocales no es un nombre ("xrtz").
  if (!/[aeiouy]/.test(clean)) return false;
  return true;
}

/**
 * Qué formas de entrega ofrece la tienda (desde users/{tienda}/settings/PRODUCTS). Pura.
 * Mismos campos que el índice del Mercado (functions/marketplaceIndex.js).
 */
/** Tienda en pausa (modo vacaciones o "Pausado" en el editor): se ve en el Mercado pero no recibe pedidos. */
function isStorePaused(settings) {
  const cfg = settings && typeof settings.product_store_config === "object" ? settings.product_store_config : null;
  return !!cfg && String(cfg.availability_mode || "").toUpperCase() === "PAUSED";
}

function storeDeliveryProfile(settings) {
  const st = settings || {};
  const cfg = st.product_store_config && typeof st.product_store_config === "object" ? st.product_store_config : null;
  const currency = String(st.currency_code || st.currencyCode || "PEN").trim().toUpperCase();
  const countryCode = geo.resolveCountryCode(String(st.business_country || ""), st.business_country_code, currency);
  const address = String(st.business_address || st.address || "");
  const parts = address.split(",").map((x) => geo.cleanCityLabel(x)).filter((x) => x.length > 1);
  const city = geo.cleanCityLabel(st.business_city || "") || (parts.length >= 2 ? parts[parts.length - 2] : "");
  const scope = String(st.coverage_scope || "NATIONAL").trim().toUpperCase();
  return {
    configured: !!cfg,
    offersPickup: cfg ? cfg.offers_pickup !== false : true,
    offersDelivery: cfg ? Boolean(cfg.offers_delivery) : Boolean(st.offers_delivery),
    offersShipping: Boolean(cfg?.offers_national_shipping || st.offers_national_shipping),
    shipsGlobal: scope === "GLOBAL" || cfg?.offers_global_shipping === true,
    countryCode,
    city,
    cityNormalized: geo.normalizeGeoToken(city),
    deliveryFee: Math.max(0, Math.min(MAX_DELIVERY_FEE, Number(cfg?.delivery_fee) || 0)),
    freeDeliveryMin: Math.max(0, Number(cfg?.free_delivery_min_amount) || 0),
    shippingNote: String(cfg?.national_shipping_note || "").slice(0, 200),
  };
}

/** Costo de envío del pedido según la tienda. Pura. */
function deliveryFeeFor(store, deliveryType, subtotal) {
  if (deliveryType !== "DELIVERY") return 0;
  if (store.freeDeliveryMin > 0 && subtotal >= store.freeDeliveryMin) return 0;
  return round2(store.deliveryFee);
}

/**
 * Formas de entrega posibles para ESTE comprador en ESTA tienda. Pura.
 * - Retiro: si la tienda lo ofrece.
 * - Delivery: solo si el comprador está en la misma ciudad (si la tienda no tiene ciudad, mismo país).
 * - Envío: mismo país, o cualquier país si la tienda marcó cobertura global.
 * @returns {{PICKUP: boolean, DELIVERY: boolean, SHIPPING: boolean}}
 */
function allowedDeliveryTypes(store, buyerAddress) {
  const a = buyerAddress || {};
  const buyerCountry = String(a.countryCode || "").toUpperCase();
  const buyerCity = geo.normalizeGeoToken(a.city || "");
  const sameCountry = !!buyerCountry && (!store.countryCode || store.countryCode === buyerCountry);
  const sameCity = sameCountry && (!store.cityNormalized || (!!buyerCity && buyerCity === store.cityNormalized));
  return {
    PICKUP: store.offersPickup,
    DELIVERY: store.offersDelivery && sameCity,
    SHIPPING: store.offersShipping && (store.shipsGlobal ? !!buyerCountry : sameCountry),
  };
}

function recentNoShows(stats, now) {
  const dates = Array.isArray(stats?.noShowDates) ? stats.noShowDates : [];
  return dates.map(toNumberOrNull).filter((t) => t !== null && now - t <= NO_SHOW_WINDOW_MS);
}

/** Cuántos pedidos PENDING puede tener a la vez. */
function pendingLimit(stats, now) {
  const delivered = Number(stats?.delivered || 0);
  return delivered >= TRUSTED_MIN_DELIVERED && recentNoShows(stats, now).length === 0
    ? TRUSTED_PENDING_LIMIT
    : NEW_ACCOUNT_PENDING_LIMIT;
}

/**
 * Con 2 "no se presentó" en 30 días: solo retiro en tienda hasta 7 días después del último.
 * @returns {{pickupOnly: boolean, until: number}}
 */
function deliveryRestriction(stats, now) {
  const recent = recentNoShows(stats, now);
  if (recent.length < NO_SHOW_THRESHOLD) return { pickupOnly: false, until: 0 };
  const last = Math.max(...recent);
  const until = last + NO_SHOW_COOLDOWN_MS;
  return now < until ? { pickupOnly: true, until } : { pickupOnly: false, until: 0 };
}

/** Lo que ve el negocio en el pedido. */
function publicBuyerStats(buyer) {
  const b = buyer || {};
  return {
    delivered: Math.max(0, Number(b.delivered || 0)),
    noShow: Math.max(0, Number(b.noShow || 0)),
    phoneVerified: b.phoneVerified === true,
    identityVerified: b.identityVerified === true,
  };
}

/** Contacto verificado: celular por SMS (opcional) o el correo de la cuenta verificado. */
function hasVerifiedContact(buyer, authUser) {
  const b = buyer || {};
  return (b.phoneVerified === true && !!normalizePhone(b.phoneE164)) || (authUser?.emailVerified === true && !!authUser?.email);
}

function isProfileReady(buyer, authUser = null) {
  const b = buyer || {};
  return hasVerifiedContact(b, authUser) && !!b.firstName && !!b.lastName;
}

function maskEmail(email) {
  const e = String(email || "");
  const at = e.indexOf("@");
  if (at < 1) return "";
  return `${e.slice(0, Math.min(2, at))}•••${e.slice(at)}`;
}

/** Productos del pedido, limpios y con total calculado aquí (no el que mande la app). */
function sanitizeItems(rawItems) {
  if (!Array.isArray(rawItems) || rawItems.length === 0) {
    throw new TrustError("invalid-argument", "El carrito está vacío.");
  }
  if (rawItems.length > MAX_ITEMS) throw new TrustError("invalid-argument", "Demasiados productos en un pedido.");
  const items = rawItems.map((raw) => {
    const productId = cleanText(raw?.productId, 128);
    const price = toNumberOrNull(raw?.price);
    const quantity = Math.floor(Number(raw?.quantity));
    if (!productId || price === null || price < 0 || !Number.isFinite(quantity) || quantity < 1 || quantity > MAX_QUANTITY) {
      throw new TrustError("invalid-argument", "Hay un producto inválido en el carrito.");
    }
    const item = {
      productId,
      productName: cleanText(raw?.productName, 200),
      price: round2(price),
      quantity,
      category: cleanText(raw?.category, 80),
    };
    const photo = cleanText(raw?.photoUrl, 1000);
    if (/^https:\/\//.test(photo)) item.photoUrl = photo;
    return item;
  });
  const subtotal = round2(items.reduce((s, it) => s + it.price * it.quantity, 0));
  return { items, subtotal };
}

/** Campos que se borran del pedido 30 días después de cerrarse (queda solo el distrito). */
function orderPiiRedaction(order) {
  const district = cleanText(order?.deliveryDistrict, 80);
  const pickup = String(order?.deliveryType || "") === "PICKUP";
  return {
    buyerPhone: "",
    deliveryAddress: pickup ? cleanText(order?.deliveryAddress, 400) : district,
    deliveryReference: "",
    deliveryLat: 0,
    deliveryLng: 0,
    piiPurged: true,
  };
}

/**
 * Cómo cambia la reputación cuando un pedido pasa de `prevCounted` (lo que ya se contó) a
 * `status`. Solo cuentan DELIVERED y NO_SHOW; un pedido se cuenta una sola vez.
 * @returns {null | {delivered: number, noShow: number, noShowAt: number|null}}
 */
function statsDelta(prevCounted, status, now) {
  const counts = (s) => s === "DELIVERED" || s === "NO_SHOW";
  if (!counts(status) || prevCounted === status) return null;
  const delta = { delivered: 0, noShow: 0, noShowAt: null };
  if (prevCounted === "DELIVERED") delta.delivered -= 1;
  if (prevCounted === "NO_SHOW") delta.noShow -= 1;
  if (status === "DELIVERED") delta.delivered += 1;
  if (status === "NO_SHOW") {
    delta.noShow += 1;
    delta.noShowAt = now;
  }
  return delta;
}

function applyStatsDelta(buyer, delta) {
  const b = buyer || {};
  const dates = (Array.isArray(b.noShowDates) ? b.noShowDates : []).map(toNumberOrNull).filter((t) => t !== null);
  if (delta.noShowAt !== null) dates.push(delta.noShowAt);
  if (delta.noShow < 0 && delta.noShowAt === null && dates.length) dates.pop();
  return {
    delivered: Math.max(0, Number(b.delivered || 0) + delta.delivered),
    noShow: Math.max(0, Number(b.noShow || 0) + delta.noShow),
    noShowDates: dates.sort((x, y) => x - y).slice(-10),
  };
}

function utcDay(now) {
  return new Date(now).toISOString().slice(0, 10);
}

// ----------------------------------------------------------------------------------------------
// Servicio
// ----------------------------------------------------------------------------------------------

/**
 * @param {object} deps
 * @param {object} deps.db Firestore (Admin SDK)
 * @param {object} deps.auth Firebase Auth (Admin SDK)
 * @param {() => number} [deps.now]
 * @param {(dni: string) => Promise<null|{nombres, apellidoPaterno, apellidoMaterno}>} [deps.fetchDni]
 * @param {() => any} [deps.serverTimestamp]
 * @param {() => any} [deps.deleteField]
 * @param {(user: object) => string} [deps.nicknameOf] apodo público (no el nombre real)
 */
function createBuyerTrust({ db, auth, now = () => Date.now(), fetchDni = null, serverTimestamp = () => now(), deleteField = () => null, nicknameOf = null }) {
  const users = () => db.collection("users");
  const buyerRef = (uid) => users().doc(uid).collection("private").doc(BUYER_DOC);
  const contactRef = (uid) => users().doc(uid).collection("private").doc(CONTACT_DOC);
  const dataOf = (snap) => (snap && snap.exists ? snap.data() || {} : {});

  const nickname = (userData) => {
    if (nicknameOf) return cleanText(nicknameOf(userData || {}), 80);
    const u = userData || {};
    const handle = cleanText(u.username, 40).replace(/^@/, "");
    return handle ? `@${handle}` : cleanText(u.name || u.displayName || "", 80);
  };

  /** Lo que la app necesita para pintar el perfil (sin el DNI completo). */
  function profileView(buyer, uid, authUser = null) {
    const b = buyer || {};
    return {
      emailVerified: authUser?.emailVerified === true && !!authUser?.email,
      emailMasked: maskEmail(authUser?.email),
      uid,
      firstName: b.firstName || "",
      lastName: b.lastName || "",
      phoneVerified: b.phoneVerified === true,
      phoneMasked: maskPhone(b.phoneE164),
      identityVerified: b.identityVerified === true,
      address: b.address || null,
      ready: isProfileReady(b, authUser),
      stats: publicBuyerStats(b),
    };
  }

  async function authUserOf(uid) {
    try {
      return await auth.getUser(uid);
    } catch (_err) {
      return null;
    }
  }

  async function getProfile(uid) {
    const [snap, authUser] = await Promise.all([buyerRef(uid).get(), authUserOf(uid)]);
    return profileView(dataOf(snap), uid, authUser);
  }

  async function saveProfile(uid, input) {
    const patch = validateProfileInput(input);
    if (!Object.keys(patch).length) throw new TrustError("invalid-argument", "No hay datos para guardar.");
    const ref = buyerRef(uid);
    const authUser = await authUserOf(uid);
    return db.runTransaction(async (tx) => {
      const current = dataOf(await tx.get(ref));
      const next = { ...patch, uid, updatedAt: now() };
      // Cambiar el nombre después de verificar el DNI quita la insignia (hay que volver a verificar).
      if (
        current.identityVerified === true &&
        patch.firstName !== undefined &&
        (normalizeForCompare(patch.firstName) !== normalizeForCompare(current.firstName) ||
          normalizeForCompare(patch.lastName) !== normalizeForCompare(current.lastName))
      ) {
        next.identityVerified = false;
      }
      tx.set(ref, next, { merge: true });
      return profileView({ ...current, ...next }, uid, authUser);
    });
  }

  async function confirmPhone(uid) {
    let authUser;
    try {
      authUser = await auth.getUser(uid);
    } catch (_err) {
      throw new TrustError("unauthenticated", "No encontramos tu cuenta.");
    }
    const phone = normalizePhone(authUser?.phoneNumber);
    if (!phone) {
      throw new TrustError("failed-precondition", "Primero verifica tu celular con el código SMS.");
    }
    const indexRef = db.collection(PHONE_INDEX).doc(sha256(phone));
    const ref = buyerRef(uid);

    // ¿El número ya es de otra cuenta que sigue existiendo con ese mismo celular?
    const existing = dataOf(await indexRef.get());
    if (existing.uid && existing.uid !== uid) {
      let otherStillOwns = true;
      try {
        const other = await auth.getUser(existing.uid);
        otherStillOwns = normalizePhone(other?.phoneNumber) === phone || existing.retained === true;
      } catch (_err) {
        otherStillOwns = false; // la otra cuenta ya no existe
      }
      if (otherStillOwns) {
        throw new TrustError("already-exists", "Ese celular ya está verificado en otra cuenta de GoMezMart.");
      }
    }

    return db.runTransaction(async (tx) => {
      const [indexSnap, buyerSnap] = await Promise.all([tx.get(indexRef), tx.get(ref)]);
      const idx = dataOf(indexSnap);
      if (idx.uid && idx.uid !== uid && idx.uid !== existing.uid) {
        throw new TrustError("already-exists", "Ese celular ya está verificado en otra cuenta de GoMezMart.");
      }
      const buyer = dataOf(buyerSnap);
      if (buyer.phoneE164 && buyer.phoneE164 !== phone) {
        const oldRef = db.collection(PHONE_INDEX).doc(sha256(buyer.phoneE164));
        const oldIdx = dataOf(await tx.get(oldRef));
        if (oldIdx.uid === uid) tx.delete(oldRef);
      }
      tx.set(indexRef, { uid, verifiedAt: now() });
      const next = { uid, phoneE164: phone, phoneVerified: true, phoneVerifiedAt: now(), updatedAt: now() };
      tx.set(ref, next, { merge: true });
      return profileView({ ...buyer, ...next }, uid, authUser);
    });
  }

  async function verifyDni(uid, rawDni) {
    const dni = String(rawDni || "").trim();
    if (!/^\d{8}$/.test(dni)) throw new TrustError("invalid-argument", "El DNI debe tener 8 dígitos.");
    if (!fetchDni) throw new TrustError("unavailable", "La verificación de DNI no está disponible por ahora.");
    const ref = buyerRef(uid);
    const buyer = dataOf(await ref.get());
    if (!buyer.firstName || !buyer.lastName) {
      throw new TrustError("failed-precondition", "Primero guarda tu nombre y apellido.");
    }
    const day = utcDay(now());
    const attempts = buyer.dniAttempts && buyer.dniAttempts.day === day ? Number(buyer.dniAttempts.count || 0) : 0;
    if (attempts >= MAX_DNI_ATTEMPTS_PER_DAY) {
      throw new TrustError("resource-exhausted", "Ya intentaste verificar tu DNI 3 veces hoy. Prueba mañana.");
    }
    await ref.set({ dniAttempts: { day, count: attempts + 1 } }, { merge: true });

    const dniIndexRef = db.collection(DNI_INDEX).doc(sha256(dni));
    const owner = dataOf(await dniIndexRef.get());
    if (owner.uid && owner.uid !== uid) {
      throw new TrustError("already-exists", "Ese DNI ya verificó otra cuenta de GoMezMart.");
    }

    let reniec;
    try {
      reniec = await fetchDni(dni);
    } catch (err) {
      throw new TrustError("unavailable", "RENIEC no respondió. Intenta en unos minutos.");
    }
    if (!reniec) return { verified: false, reason: "NOT_FOUND", profile: profileView(buyer, uid) };
    if (!namesMatch(buyer, reniec)) {
      return { verified: false, reason: "NAME_MISMATCH", profile: profileView(buyer, uid) };
    }

    return db.runTransaction(async (tx) => {
      const idx = dataOf(await tx.get(dniIndexRef));
      if (idx.uid && idx.uid !== uid) {
        throw new TrustError("already-exists", "Ese DNI ya verificó otra cuenta de GoMezMart.");
      }
      tx.set(dniIndexRef, { uid, verifiedAt: now() });
      tx.set(contactRef(uid), { dni, uid, updatedAt: now() }, { merge: true });
      const next = { identityVerified: true, identityVerifiedAt: now(), dniLast4: dni.slice(-4), updatedAt: now() };
      tx.set(ref, next, { merge: true });
      return { verified: true, reason: "OK", profile: profileView({ ...buyer, ...next }, uid) };
    });
  }

  /**
   * Borra el perfil de comprador (Ajustes). Se conserva la reputación (entregas y "no se
   * presentó") y el índice cifrado del celular para que no se pueda limpiar el historial creando
   * otra cuenta con el mismo número.
   */
  async function deleteProfile(uid) {
    const ref = buyerRef(uid);
    const buyer = dataOf(await ref.get());
    const keep = publicBuyerStats(buyer);
    await ref.set({
      uid,
      delivered: keep.delivered,
      noShow: keep.noShow,
      noShowDates: Array.isArray(buyer.noShowDates) ? buyer.noShowDates : [],
      phoneVerified: false,
      identityVerified: false,
      profileDeletedAt: now(),
      updatedAt: now(),
    });
    if (buyer.phoneE164) {
      await db.collection(PHONE_INDEX).doc(sha256(buyer.phoneE164)).set({ uid, retained: true, releasedAt: now() }, { merge: true });
    }
    await contactRef(uid).set({ dni: deleteField() }, { merge: true });
    try {
      await auth.updateUser(uid, { phoneNumber: null });
    } catch (err) {
      console.warn(`deleteBuyerProfile(${uid}): no se pudo quitar el celular de Auth:`, err?.message || err);
    }
    return profileView({ delivered: keep.delivered, noShow: keep.noShow }, uid);
  }

  async function placeOrder(uid, input) {
    const data = input || {};
    if (data.committed !== true) {
      throw new TrustError("failed-precondition", "Marca la casilla \"Me comprometo a recibir y pagar este pedido\".");
    }
    const storeId = cleanText(data.storeId, 128);
    if (!storeId || storeId.includes("/")) throw new TrustError("invalid-argument", "Falta el negocio del pedido.");
    if (storeId === uid) throw new TrustError("failed-precondition", "No puedes pedir en tu propio negocio.");

    const deliveryType = String(data.deliveryType || "").toUpperCase();
    if (!DELIVERY_TYPES.includes(deliveryType)) throw new TrustError("invalid-argument", "Elige delivery o retiro en tienda.");
    const paymentMethod = String(data.paymentMethod || "").toUpperCase();
    if (!PAYMENT_METHODS.includes(paymentMethod)) throw new TrustError("invalid-argument", "Elige cómo vas a pagar.");
    const { items, subtotal } = sanitizeItems(data.items);
    const note = cleanText(data.note, 300);
    const rawCheckout = String(data.checkoutId || "");
    const checkoutId = /^[A-Za-z0-9_-]{8,64}$/.test(rawCheckout) ? rawCheckout : "";

    const rawId = String(data.orderId || "");
    const orderId = /^[A-Za-z0-9_-]{8,64}$/.test(rawId) ? rawId : crypto.randomUUID();
    const orderRef = db.collection("orders").doc(orderId);

    const [buyerSnap, buyerUserSnap, storeSnap, blockedSnap, storeSettingsSnap, authUser] = await Promise.all([
      buyerRef(uid).get(),
      users().doc(uid).get(),
      users().doc(storeId).get(),
      users().doc(storeId).collection("blocked_users").doc(uid).get(),
      users().doc(storeId).collection("settings").doc("PRODUCTS").get(),
      authUserOf(uid),
    ]);
    const buyer = dataOf(buyerSnap);
    const buyerUser = dataOf(buyerUserSnap);
    const store = dataOf(storeSnap);

    if (!isProfileReady(buyer, authUser)) {
      throw new TrustError(
        "failed-precondition",
        "Completa tu perfil de comprador (nombre real y correo o celular verificado).",
        { reason: "PROFILE_INCOMPLETE" }
      );
    }
    if (buyerUser.is_banned === true || buyerUser.isBanned === true) {
      throw new TrustError("permission-denied", "Tu cuenta está suspendida.");
    }
    if (!storeSnap.exists || store.is_banned === true || store.isBanned === true) {
      throw new TrustError("failed-precondition", "Este negocio no está recibiendo pedidos.");
    }
    if (blockedSnap.exists) {
      throw new TrustError("permission-denied", "Este negocio no recibe pedidos de tu cuenta.", { reason: "BLOCKED_BY_STORE" });
    }
    if (isStorePaused(dataOf(storeSettingsSnap))) {
      throw new TrustError(
        "failed-precondition",
        "Esta tienda está en pausa y por ahora no recibe pedidos. Puedes seguirla para saber cuándo vuelve.",
        { reason: "STORE_PAUSED" }
      );
    }
    const address = buyer.address || null;
    if (deliveryType !== "PICKUP" && (!address || !address.street || !address.district)) {
      throw new TrustError("failed-precondition", "Agrega tu dirección para pedir con envío.", { reason: "ADDRESS_MISSING" });
    }
    const storeProfile = storeDeliveryProfile(dataOf(storeSettingsSnap));
    const allowed = allowedDeliveryTypes(storeProfile, address);
    if (!allowed[deliveryType]) {
      const msg = {
        PICKUP: "Esta tienda no ofrece retiro en tienda.",
        DELIVERY: storeProfile.offersDelivery
          ? "El delivery de esta tienda es solo para su ciudad. Elige retiro o envío si lo ofrece."
          : "Esta tienda no hace delivery.",
        SHIPPING: storeProfile.offersShipping
          ? "Esta tienda solo envía dentro de su país."
          : "Esta tienda no hace envíos.",
      }[deliveryType];
      throw new TrustError("failed-precondition", msg, { reason: "DELIVERY_NOT_AVAILABLE", allowed });
    }
    // El costo lo pone el servidor con la configuración de la tienda (la app no lo decide).
    // Envío nacional/global: se coordina con la tienda (queda en 0 en el pedido).
    const deliveryFee = deliveryFeeFor(storeProfile, deliveryType, subtotal);
    const t = now();
    const restriction = deliveryRestriction(buyer, t);
    if (deliveryType !== "PICKUP" && restriction.pickupOnly) {
      throw new TrustError(
        "failed-precondition",
        "Por 2 pedidos en los que no te presentaste, por ahora solo puedes elegir retiro en tienda.",
        { reason: "PICKUP_ONLY", until: restriction.until }
      );
    }
    const limit = pendingLimit(buyer, t);
    // Los pedidos de un mismo carrito (varias tiendas, mismo checkoutId) cuentan como uno.
    const pendingQuery = db.collection("orders").where("buyerId", "==", uid).where("status", "==", "PENDING").limit(50);
    const fullName = `${buyer.firstName} ${buyer.lastName}`.trim();
    const order = {
      id: orderId,
      buyerId: uid,
      buyerName: fullName,
      buyerNickname: nickname(buyerUser) || buyer.firstName,
      buyerPhone: buyer.phoneVerified === true ? buyer.phoneE164 || "" : "",
      buyerPhoneVerified: buyer.phoneVerified === true,
      storeId,
      storeName: cleanText(data.storeName, 200) || cleanText(store.businessName || store.name, 200),
      items,
      totalAmount: subtotal,
      deliveryFee,
      status: "PENDING",
      timestamp: serverTimestamp(),
      deliveryType,
      deliveryAddress: deliveryType === "PICKUP" ? "Retiro en Local" : cleanText(address.street, 400),
      deliveryDistrict: deliveryType === "PICKUP" ? "" : cleanText(address.district, 80),
      deliveryCity: deliveryType === "PICKUP" ? "" : cleanText(address.city, 80),
      deliveryCountry: deliveryType === "PICKUP" ? "" : String(address.countryCode || ""),
      deliveryReference: deliveryType === "PICKUP" ? "" : cleanText(address.reference, 300),
      deliveryLat: deliveryType === "PICKUP" ? 0 : Number(address.lat || 0),
      deliveryLng: deliveryType === "PICKUP" ? 0 : Number(address.lng || 0),
      paymentMethod,
      buyerNote: note,
      buyerCommitted: true,
      buyerVerified: true,
      buyerStats: { ...publicBuyerStats(buyer), emailVerified: authUser?.emailVerified === true },
      checkoutId,
      placedVia: "server",
      placedAt: t,
    };

    return db.runTransaction(async (tx) => {
      const existing = await tx.get(orderRef);
      if (existing.exists) {
        const prev = existing.data() || {};
        if (prev.buyerId === uid) return { orderId, duplicate: true, order: prev };
        throw new TrustError("already-exists", "Ese pedido ya existe.");
      }
      const pending = await tx.get(pendingQuery);
      const groups = new Set();
      for (const d of pending.docs || []) {
        const o = d.data() || {};
        groups.add(o.checkoutId ? `c:${o.checkoutId}` : `o:${d.id}`);
      }
      const sameCheckout = checkoutId && groups.has(`c:${checkoutId}`);
      const pendingCount = groups.size;
      if (!sameCheckout && pendingCount >= limit) {
        throw new TrustError(
          "resource-exhausted",
          limit === NEW_ACCOUNT_PENDING_LIMIT
            ? `Ya tienes ${pendingCount} pedidos esperando respuesta. Espera a que los acepten para pedir otro.`
            : `Ya tienes ${pendingCount} pedidos esperando respuesta.`,
          { reason: "PENDING_LIMIT", limit }
        );
      }
      tx.set(orderRef, order);
      return { orderId, duplicate: false, order };
    });
  }

  /**
   * Trigger de orders/{orderId}. Devuelve qué hizo (para pruebas y registros).
   */
  async function handleOrderWrite({ orderId, before, after }) {
    const result = { flaggedLegacy: false, statsUpdated: false, purgeScheduled: false };
    if (!after) return result;
    const orderRef = db.collection("orders").doc(orderId);
    const buyerId = String(after.buyerId || "");
    const patch = {};

    // 1) Pedido creado por una versión vieja de la app (directo desde el teléfono).
    if (!before && after.placedVia !== "server" && after.buyerUnverified !== true) {
      patch.buyerUnverified = true;
      if (buyerId) patch.buyerStats = publicBuyerStats(dataOf(await buyerRef(buyerId).get()));
      result.flaggedLegacy = true;
    }

    // 2) Reputación: DELIVERED y NO_SHOW cuentan una sola vez por pedido.
    const status = String(after.status || "");
    const prevStatus = before ? String(before.status || "") : "";
    if (buyerId && status !== prevStatus && (status === "DELIVERED" || status === "NO_SHOW")) {
      const eventRef = db.collection(TRUST_EVENTS).doc(orderId);
      const bRef = buyerRef(buyerId);
      const changed = await db.runTransaction(async (tx) => {
        const [eventSnap, bSnap] = await Promise.all([tx.get(eventRef), tx.get(bRef)]);
        const counted = dataOf(eventSnap).countedStatus || "";
        const delta = statsDelta(counted, status, now());
        if (!delta) return false;
        tx.set(bRef, { ...applyStatsDelta(dataOf(bSnap), delta), uid: buyerId, statsUpdatedAt: now() }, { merge: true });
        tx.set(eventRef, { buyerId, countedStatus: status, at: now() });
        return true;
      });
      result.statsUpdated = changed;
    }

    // 3) Borrado de datos de entrega 30 días después de cerrarse.
    if (TERMINAL_STATUSES.includes(status) && !after.piiPurgeAt && after.piiPurged !== true) {
      patch.closedAt = now();
      patch.piiPurgeAt = now() + PII_RETENTION_MS;
      result.purgeScheduled = true;
    }

    if (Object.keys(patch).length) await orderRef.set(patch, { merge: true });
    return result;
  }

  /** Programada: borra celular y dirección exacta de pedidos cerrados hace 30 días. */
  async function purgeExpiredOrderPii({ limit = 300 } = {}) {
    const snap = await db.collection("orders").where("piiPurgeAt", "<=", now()).limit(limit).get();
    let purged = 0;
    for (const doc of snap.docs) {
      const data = doc.data() || {};
      await doc.ref.set({ ...orderPiiRedaction(data), piiPurgeAt: deleteField(), piiPurgedAt: now() }, { merge: true });
      purged += 1;
    }
    return { purged, more: snap.docs.length === limit };
  }

  /**
   * Para la pantalla "Confirmar pedido": qué formas de entrega puede usar ESTE comprador en cada tienda
   * del carrito, con su costo. Así la app solo muestra opciones que el servidor va a aceptar.
   */
  async function orderOptions(uid, input) {
    const raw = Array.isArray(input?.storeIds) ? input.storeIds : [];
    const storeIds = [...new Set(raw.map((x) => cleanText(x, 128)).filter((x) => x && !x.includes("/")))].slice(0, 10);
    const buyer = dataOf(await buyerRef(uid).get());
    const address = buyer.address || null;
    const stores = await Promise.all(
      storeIds.map(async (storeId) => {
        const snap = await users().doc(storeId).collection("settings").doc("PRODUCTS").get();
        const store = storeDeliveryProfile(dataOf(snap));
        const paused = isStorePaused(dataOf(snap));
        const allowed = allowedDeliveryTypes(store, address);
        return {
          storeId,
          paused,
          allowed,
          offers: { PICKUP: store.offersPickup, DELIVERY: store.offersDelivery, SHIPPING: store.offersShipping },
          shipsGlobal: store.shipsGlobal,
          storeCity: store.city,
          storeCountry: store.countryCode,
          deliveryFee: round2(store.deliveryFee),
          freeDeliveryMin: round2(store.freeDeliveryMin),
          shippingNote: store.shippingNote,
        };
      })
    );
    return { stores, hasAddress: !!(address && address.street), restriction: deliveryRestriction(buyer, now()) };
  }

  return {
    getProfile,
    saveProfile,
    confirmPhone,
    orderOptions,
    verifyDni,
    deleteProfile,
    placeOrder,
    handleOrderWrite,
    purgeExpiredOrderPii,
  };
}

/** Respuesta de apisperu (con o sin envoltorio `data`) → nombres de RENIEC, o null. */
function parseApisPeruDni(body) {
  const d = body && typeof body === "object" ? body.data || body : null;
  if (!d || body.success === false) return null;
  const nombres = cleanText(d.nombres || d.nombre, 120);
  const apellidoPaterno = cleanText(d.apellidoPaterno, 80);
  const apellidoMaterno = cleanText(d.apellidoMaterno, 80);
  if (!nombres || !apellidoPaterno) return null;
  return { nombres, apellidoPaterno, apellidoMaterno };
}

module.exports = {
  BUYER_DOC,
  PHONE_INDEX,
  DNI_INDEX,
  TRUST_EVENTS,
  TERMINAL_STATUSES,
  PAYMENT_METHODS,
  PII_RETENTION_MS,
  TrustError,
  normalizePhone,
  maskPhone,
  sha256,
  normalizeForCompare,
  namesMatch,
  validateProfileInput,
  pendingLimit,
  deliveryRestriction,
  publicBuyerStats,
  isProfileReady,
  hasVerifiedContact,
  looksLikeRealName,
  storeDeliveryProfile,
  isStorePaused,
  allowedDeliveryTypes,
  deliveryFeeFor,
  maskEmail,
  sanitizeItems,
  orderPiiRedaction,
  statsDelta,
  applyStatsDelta,
  parseApisPeruDni,
  createBuyerTrust,
};
