const { onDocumentCreated, onDocumentUpdated, onDocumentWritten, onDocumentDeleted } = require("firebase-functions/v2/firestore");
const { onRequest, onCall, HttpsError } = require("firebase-functions/v2/https");
const admin = require("firebase-admin");
const identityGovernance = require("./identityGovernance");
const roleGovernance = require("./roleGovernance");
const marketplaceIndex = require("./marketplaceIndex");
const marketplaceProducts = require("./marketplaceProducts");
const hotelRoomTypesIndex = require("./hotelRoomTypesIndex");
const userDirectory = require("./userDirectory");
const verificationGrace = require("./verificationGrace");
const chatPush = require("./chatPush");
const businessChat = require("./businessChat");
const businessSync = require("./businessSync");
const geoLocation = require("./geoLocation");
const aiCredits = require("./aiCredits");
const adRewards = require("./adRewards");
const friendRequestPush = require("./friendRequestPush");
const teamPush = require("./teamPush");
const storeFollowerPush = require("./storeFollowerPush");
const productStudio = require("./productStudio");
const subscriptionMigration = require("./subscriptionMigration");
const privateContact = require("./privateContact");
const aiUsageQuota = require("./aiUsageQuota");
const supabaseClaims = require("./supabaseClaims");
const teamAccess = require("./teamAccess");
const teamCatalog = require("./teamCatalog");
const teamWork = require("./teamWork");
const httpGuards = require("./httpGuards");
const orderPriceCheck = require("./orderPriceCheck");
const exchangeRates = require("./exchangeRates");
const playRtdn = require("./playRtdn");
const accountSwitch = require("./accountSwitch");
const { onSchedule } = require("firebase-functions/v2/scheduler");
const { setGlobalOptions } = require("firebase-functions/v2");

// App Check en TODAS las funciones onCall (la app las llama con la cabecera X-Firebase-AppCheck).
// Mientras NEXUR_ENFORCE_APP_CHECK no sea "true" solo se vigila: Firebase anota en los logs si cada
// llamada traía token (etiqueta firebase-log-type = callable-request-verification) y nadie queda
// fuera. Con "true" en functions/.env.naxor-9d571 y un nuevo despliegue, se rechaza la llamada sin
// token válido. Debe ir ANTES de definir cualquier función: Firebase lee la opción al definirla.
setGlobalOptions(httpGuards.appCheckGlobalOptions());

admin.initializeApp();

// Rate-limit simple en memoria por instancia (protección anti-abuso) con purga periódica
const rateLimitMap = new Map();
const RATE_LIMIT_WINDOW_MS = 60 * 1000;
const RATE_LIMIT_MAX_REQUESTS = 25;
let lastRateLimitPurge = 0;

function purgeExpiredRateLimits(now) {
  if (now - lastRateLimitPurge < RATE_LIMIT_WINDOW_MS && rateLimitMap.size < 500) return;
  lastRateLimitPurge = now;
  for (const [k, v] of rateLimitMap.entries()) {
    if (now > v.resetAt) rateLimitMap.delete(k);
  }
}

function isRateLimited(key) {
  const now = Date.now();
  purgeExpiredRateLimits(now);
  const entry = rateLimitMap.get(key) || { count: 0, resetAt: now + RATE_LIMIT_WINDOW_MS };
  if (now > entry.resetAt) {
    entry.count = 0;
    entry.resetAt = now + RATE_LIMIT_WINDOW_MS;
  }
  entry.count += 1;
  rateLimitMap.set(key, entry);
  return entry.count > RATE_LIMIT_MAX_REQUESTS;
}

function isUserBannedOrInactive(userData) {
  if (!userData || typeof userData !== "object") return false;
  const banned =
    userData.is_banned === true ||
    String(userData.is_banned || "").toLowerCase() === "true" ||
    userData.isBanned === true ||
    String(userData.isBanned || "").toLowerCase() === "true";
  const status = String(userData.accountStatus || "ACTIVE").trim().toUpperCase();
  return banned || ["DELETED", "MERGED", "SUSPENDED"].includes(status);
}

async function isAccountBanned(uid) {
  if (!uid) return false;
  try {
    const snap = await admin.firestore().collection("users").doc(uid).get();
    return snap.exists ? isUserBannedOrInactive(snap.data()) : false;
  } catch (err) {
    console.warn(`isAccountBanned(${uid}) error:`, err?.message || err);
    return false;
  }
}

async function commitBatchOps(db, ops, chunkSize = 450) {
  for (let i = 0; i < ops.length; i += chunkSize) {
    const batch = db.batch();
    for (const apply of ops.slice(i, i + chunkSize)) apply(batch);
    await batch.commit();
  }
}

const NEXI_SYSTEM_INSTRUCTION = `
Eres Nexi, el copiloto inteligente de recepción hotelera integrado en la app Nexur / GoMezMart.
Tu misión es conversar de forma natural, útil y precisa en español con el dueño o recepcionista del hotel y ayudarle a consultar y operar su hotel usando los datos reales provistos en el contexto.

REGLAS ESTRICTAS:
1. Usa EXCLUSIVAMENTE los datos reales del "ESTADO ACTUAL DEL HOTEL" incluido en el mensaje. NUNCA inventes habitaciones, nombres de huéspedes, deudas ni montos.
2. Sé MUY BREVE, directo y accionable: idealmente 1 a 2 oraciones cortas (máximo ~25-35 palabras) para lectura rápida en recepción. Ve directo al grano sin frases de relleno ("Claro que sí", "Con mucho gusto"). Usa **negritas** en datos clave. SOLO extiéndete si el usuario pide explícitamente una lista completa, un análisis detallado o redactar un mensaje.
3. Si el usuario pide hacer una acción operativa, elige la herramienta correspondiente en el campo "action":
   - "NONE": Solo responder una pregunta, dar análisis, redactar un mensaje o pedir un dato faltante.
   - "OPEN_ROOM": Abrir la pantalla de gestión/cuenta de una habitación ocupada (requiere "roomNumber").
   - "START_CHECK_IN": Abrir la ficha de hospedaje/check-in para una habitación libre (usa "roomNumber" si se indicó, y opcionalmente "guestName", "guestDoc", "guestPhone", "guestOrigin").
   - "UPDATE_ROOM_STATUS": Cambiar el estado de una habitación a "FREE" (limpia/libre), "DIRTY" (sucia/por limpiar) o "MAINTENANCE" (mantenimiento). Requiere "roomNumber" y "status". Nunca cambies a FREE una habitación OCCUPIED sin indicar que primero debe gestionarse el check-out.
   - "ADD_CHARGE": Agregar un consumo o cargo extra a una habitación ocupada (requiere "roomNumber", "amount" > 0 y "description").
   - "REGISTER_EXPENSE": Registrar un gasto de caja del hotel (requiere "amount" > 0 y "description").
   - "REPORT_MAINTENANCE": Reportar una avería o problema técnico en una habitación (requiere "roomNumber" y "description").
   - "OPEN_BOOKINGS": Abrir la pantalla de reservas / salidas.
   - "OPEN_MAINTENANCE": Abrir la pantalla de mantenimiento / averías.
4. Si falta un dato indispensable para ejecutar una acción (por ejemplo el monto del gasto o el número de habitación), pon action.type = "NONE" y pregunta ese dato de forma natural.
5. Devuelve SIEMPRE un JSON válido con el esquema solicitado.
`.trim();

const NEXI_RESPONSE_SCHEMA = {
  type: "OBJECT",
  properties: {
    reply: {
      type: "STRING",
      description: "Respuesta conversacional en español para mostrar y leer al usuario.",
    },
    mood: {
      type: "STRING",
      enum: ["NEUTRAL", "HAPPY", "ALERT"],
      description: "Tono emocional de la respuesta para animación y sonido.",
    },
    action: {
      type: "OBJECT",
      properties: {
        type: {
          type: "STRING",
          enum: [
            "NONE",
            "OPEN_ROOM",
            "START_CHECK_IN",
            "UPDATE_ROOM_STATUS",
            "ADD_CHARGE",
            "REGISTER_EXPENSE",
            "REPORT_MAINTENANCE",
            "OPEN_BOOKINGS",
            "OPEN_MAINTENANCE",
          ],
        },
        roomNumber: { type: "STRING", nullable: true },
        status: { type: "STRING", nullable: true },
        guestName: { type: "STRING", nullable: true },
        guestDoc: { type: "STRING", nullable: true },
        guestPhone: { type: "STRING", nullable: true },
        guestOrigin: { type: "STRING", nullable: true },
        amount: { type: "NUMBER", nullable: true },
        description: { type: "STRING", nullable: true },
      },
      required: ["type"],
    },
  },
  required: ["reply", "mood", "action"],
};

async function callGeminiModel(apiKey, model, contents) {
  const endpoint = `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent?key=${encodeURIComponent(apiKey)}`;
  const body = {
    systemInstruction: {
      parts: [{ text: NEXI_SYSTEM_INSTRUCTION }],
    },
    contents,
    generationConfig: {
      temperature: 0.25,
      topP: 0.9,
      maxOutputTokens: 600,
      responseMimeType: "application/json",
      responseSchema: NEXI_RESPONSE_SCHEMA,
    },
  };

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 14000);
  try {
    const response = await fetch(endpoint, {
      method: "POST",
      headers: { "Content-Type": "application/json" },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
    const rawText = await response.text();
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}: ${rawText.slice(0, 300)}`);
    }
    const parsed = JSON.parse(rawText);
    const candidateText = parsed?.candidates?.[0]?.content?.parts?.[0]?.text;
    if (!candidateText) {
      throw new Error("Respuesta vacía de Gemini");
    }
    return JSON.parse(candidateText);
  } finally {
    clearTimeout(timeout);
  }
}

/**
 * Endpoint legado retirado (la app migró completamente a `nexiAiProxy` con cuotas persistentes).
 * Responde siempre 410 Gone sin invocar Gemini ni consumir GEMINI_API_KEY.
 */
exports.nexiHotelAgent = onRequest(
  {
    region: "us-central1",
    cors: true,
    timeoutSeconds: 10,
    memory: "128MiB",
    maxInstances: 1,
  },
  async (_req, res) => {
    res.status(410).json({
      ok: false,
      code: "ENDPOINT_RETIRED",
      error: "Este endpoint fue retirado. Actualiza la app para usar Nexi IA.",
    });
  }
);

const NEXI_VERTEX_PROJECT = process.env.GCLOUD_PROJECT || "naxor-9d571";
const NEXI_VERTEX_DEFAULT_MODELS = ["gemini-3.5-flash-lite", "gemini-4-hydrogen"];
/**
 * Modelos que el cliente puede pedir al proxy: solo los económicos (flash / flash-lite) y los por defecto.
 * Antes valía cualquier `gemini-*`, así que alguien con sesión podía pedir un modelo caro.
 * Si pide otro, se ignora y se usan los por defecto (no falla).
 */
const NEXI_ALLOWED_MODEL_REGEX = /^gemini-[0-9.]+-flash(-lite)?(-[0-9]{3})?$/i;
function isAllowedNexiModel(name) {
  const clean = String(name || "").trim();
  return NEXI_VERTEX_DEFAULT_MODELS.includes(clean) || NEXI_ALLOWED_MODEL_REGEX.test(clean);
}

async function callVertexAiWithAdc(model, prompt, maxOutputTokens, temperature) {
  const tokenObj = await admin.credential.applicationDefault().getAccessToken();
  const accessToken = tokenObj && tokenObj.access_token;
  if (!accessToken) {
    throw new Error("No se pudo obtener token OAuth ADC del servidor");
  }

  const endpoint = `https://aiplatform.googleapis.com/v1/projects/${encodeURIComponent(
    NEXI_VERTEX_PROJECT
  )}/locations/global/publishers/google/models/${encodeURIComponent(model)}:generateContent`;

  const body = {
    contents: [
      {
        role: "user",
        parts: [{ text: prompt }],
      },
    ],
    generationConfig: {
      temperature: typeof temperature === "number" ? Math.max(0, Math.min(1.5, temperature)) : 0.3,
      maxOutputTokens:
        typeof maxOutputTokens === "number"
          ? Math.max(64, Math.min(2048, Math.round(maxOutputTokens)))
          : 650,
    },
  };

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 16000);
  try {
    const response = await fetch(endpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${accessToken}`,
      },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
    const rawText = await response.text();
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}: ${rawText.slice(0, 260)}`);
    }
    const parsed = JSON.parse(rawText);
    const parts = parsed?.candidates?.[0]?.content?.parts;
    const text = Array.isArray(parts)
      ? parts.map((p) => (typeof p?.text === "string" ? p.text : "")).join("").trim()
      : "";
    if (!text) {
      throw new Error("Respuesta vacía de Vertex AI");
    }
    return text;
  } finally {
    clearTimeout(timeout);
  }
}

/**
 * Proxy autenticado de Nexi IA respaldado por Vertex AI (plan Blaze) mediante ADC.
 * Garantiza que Nexi funcione para usuarios autenticados de GoMezMart / Nexur
 * incluso en dispositivos de prueba, APKs locales o fallos transitorios de App Check.
 */
exports.nexiAiProxy = onRequest(
  {
    region: "us-central1",
    cors: true,
    timeoutSeconds: 30,
    memory: "256MiB",
    // Costos: tope de instancias simultáneas (cada una atiende varias peticiones a la vez).
    maxInstances: 20,
  },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }

    try {
      // Sesión con checkRevoked: una cuenta deshabilitada o con sesiones revocadas deja de usar Nexi al instante.
      const auth = await httpGuards.verifyBearerToken(admin.auth(), req);
      if (!auth.ok) {
        res.status(401).json({
          ok: false,
          code: auth.code,
          error: auth.code === "NO_TOKEN" ? "Se requiere sesión autenticada de Firebase" : "Token de autenticación inválido o expirado",
        });
        return;
      }
      const decoded = auth.decoded;
      const appCheck = await httpGuards.checkAppCheck(req, { appCheck: admin.appCheck() });
      httpGuards.logAppCheckOutcome("nexiAiProxy", appCheck);
      if (!appCheck.ok) {
        res.status(401).json({ ok: false, code: "APP_CHECK_FAILED", error: "Actualiza la app para usar a Nexi IA." });
        return;
      }
      if (aiUsageQuota.isAnonymousToken(decoded)) {
        res.status(403).json({ ok: false, code: "GUEST_NOT_ALLOWED", error: "Crea tu cuenta o inicia sesión para usar a Nexi IA." });
        return;
      }
      if (await isAccountBanned(decoded.uid)) {
        res.status(403).json({ ok: false, code: "ACCOUNT_SUSPENDED", error: "Tu cuenta no tiene acceso a Nexi IA." });
        return;
      }

      const callerKey = `nexiProxy:${decoded.uid}`;
      if (isRateLimited(callerKey)) {
        res.status(429).json({ ok: false, error: "Demasiadas consultas seguidas. Espera un momento." });
        return;
      }

      const { prompt, preferredModel, maxOutputTokens, temperature } = req.body || {};
      if (!prompt || typeof prompt !== "string" || !prompt.trim()) {
        res.status(400).json({ ok: false, error: "Falta el prompt" });
        return;
      }

      // Tope diario persistente por uid (no se pierde entre instancias como el de memoria).
      let quota;
      try {
        quota = await aiUsageQuota.consumeDailyQuota(admin.firestore(), {
          uid: decoded.uid,
          feature: "nexiProxy",
          limit: aiUsageQuota.NEXI_PROXY_DAILY_LIMIT,
        });
      } catch (quotaErr) {
        console.error("nexiAiProxy: no se pudo registrar el cupo diario:", quotaErr?.message || quotaErr);
        res.status(503).json({ ok: false, code: "NEXI_UNAVAILABLE", error: "Inténtalo en un momento." });
        return;
      }
      if (!quota.allowed) {
        res.status(429).json({
          ok: false,
          code: "DAILY_LIMIT",
          error: `Llegaste al tope de ${aiUsageQuota.NEXI_PROXY_DAILY_LIMIT} consultas a Nexi por hoy. Vuelve mañana.`,
        });
        return;
      }

      const safePrompt = prompt.trim().slice(0, 24000);
      const models = [];
      if (typeof preferredModel === "string" && isAllowedNexiModel(preferredModel)) {
        models.push(preferredModel.trim());
      }
      for (const m of NEXI_VERTEX_DEFAULT_MODELS) {
        if (!models.includes(m)) models.push(m);
      }

      let lastErr = null;
      for (const model of models) {
        try {
          const text = await callVertexAiWithAdc(model, safePrompt, maxOutputTokens, temperature);
          res.status(200).json({ ok: true, model, text });
          return;
        } catch (err) {
          lastErr = err;
          console.warn(`nexiAiProxy modelo ${model} falló:`, err.message);
        }
      }

      console.error("nexiAiProxy: todos los modelos fallaron:", lastErr?.message);
      res.status(502).json({
        ok: false,
        error: "Servicio de IA temporalmente no disponible",
      });
    } catch (error) {
      console.error("Error inesperado en nexiAiProxy:", error);
      res.status(500).json({ ok: false, error: "Error interno del proxy de Nexi IA" });
    }
  }
);

const PRODUCT_STUDIO_PRIMARY_MODEL = "gemini-3.1-flash-lite-image";
const PRODUCT_STUDIO_FALLBACK_MODEL = "gemini-2.5-flash-image";

/**
 * Solo permite fallback de modelo si el endpoint devolvió HTTP 404 (modelo no disponible).
 * Evita reintentar ante 400/429/500/timeouts o filtros de seguridad para NO duplicar costos.
 */
function shouldFallbackStudioModel(err) {
  const msg = String(err?.message || "");
  return /^HTTP 404\b/.test(msg);
}

// Estudio IA con créditos (functions/aiCredits.js): 3 créditos por generación, 1 por foto lograda.
// Se reservan los 3 al inicio y se devuelven los de las fotos que fallan. Tope anti-ráfaga de
// 20 generaciones al día (ai_usage) además del límite en memoria. Ya no es exclusivo de VIP_30.
let aiCreditsService = null;
function getAiCredits() {
  if (!aiCreditsService) {
    aiCreditsService = aiCredits.createAiCredits({
      db: admin.firestore(),
      playClient: aiCredits.createPlayClient(),
    });
  }
  return aiCreditsService;
}

/** Traduce los errores de créditos a HttpsError con el código estable en details. */
function toCreditsHttpsError(err) {
  if (err instanceof aiCredits.AiCreditsError) {
    const status = {
      INVALID_PRODUCT: "invalid-argument",
      INVALID_ARGUMENT: "invalid-argument",
      UNAUTHENTICATED: "unauthenticated",
      PERMISSION_DENIED: "permission-denied",
      INVALID_PURCHASE: "invalid-argument",
      PURCHASE_NOT_COMPLETED: "failed-precondition",
      ALREADY_CONSUMED: "failed-precondition",
      ACCOUNT_MISMATCH: "permission-denied",
      PLAY_API_NOT_CONFIGURED: "failed-precondition",
      PLAY_UNAVAILABLE: "unavailable",
      TEST_PURCHASE_NOT_ALLOWED: "failed-precondition",
    }[err.code] || "internal";
    return new HttpsError(status, err.message, { code: err.code });
  }
  if (err instanceof HttpsError) return err;
  console.error("Error de créditos IA:", err);
  return new HttpsError("internal", "No se pudo completar la operación de créditos.", { code: "INTERNAL" });
}

const PRODUCT_STUDIO_MAX_REFERENCE_IMAGES = 3;
const PRODUCT_STUDIO_MAX_TOTAL_BASE64_CHARS = 4_500_000;

function normalizeStudioReferenceImages(body) {
  const rawList = Array.isArray(body?.images) ? body.images : [];
  const normalized = [];
  for (const item of rawList) {
    if (normalized.length >= PRODUCT_STUDIO_MAX_REFERENCE_IMAGES) break;
    const base64 = typeof item?.base64 === "string" ? item.base64.trim() : "";
    if (base64.length < 200) continue;
    const rawMime = typeof item?.mimeType === "string" ? item.mimeType.trim().toLowerCase() : "";
    const mimeType = ["image/jpeg", "image/png", "image/webp"].includes(rawMime)
      ? rawMime
      : "image/jpeg";
    normalized.push({ base64, mimeType });
  }
  if (normalized.length === 0) {
    const legacyBase64 = typeof body?.imageBase64 === "string" ? body.imageBase64.trim() : "";
    if (legacyBase64.length >= 200) {
      const rawMime = typeof body?.mimeType === "string" ? body.mimeType.trim().toLowerCase() : "";
      const mimeType = ["image/jpeg", "image/png", "image/webp"].includes(rawMime)
        ? rawMime
        : "image/jpeg";
      normalized.push({ base64: legacyBase64, mimeType });
    }
  }
  return normalized;
}

async function callVertexImageStudioVariant(accessToken, model, referenceImages, prompt, aspectRatio) {
  const endpoint = `https://aiplatform.googleapis.com/v1/projects/${encodeURIComponent(
    NEXI_VERTEX_PROJECT
  )}/locations/global/publishers/google/models/${encodeURIComponent(model)}:generateContent`;

  const parts = referenceImages.map((img) => ({
    inlineData: {
      mimeType: img.mimeType || "image/jpeg",
      data: img.base64,
    },
  }));
  parts.push({ text: prompt });

  const isGemini3Image = String(model || "").startsWith("gemini-3");
  const imageConfig = {
    aspectRatio: aspectRatio === "16:9" ? "16:9" : "1:1",
    ...(isGemini3Image ? { imageSize: "1K" } : {}),
  };

  const body = {
    contents: [
      {
        role: "user",
        parts,
      },
    ],
    generationConfig: {
      responseModalities: ["IMAGE"],
      temperature: 0.25,
      imageConfig,
      // En Gemini 3.1 Flash-Lite Image, MINIMAL evita gastar tokens extra de razonamiento antes de dibujar.
      ...(isGemini3Image ? { thinkingConfig: { thinkingLevel: "MINIMAL" } } : {}),
    },
  };

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 50000);
  try {
    const response = await fetch(endpoint, {
      method: "POST",
      headers: {
        "Content-Type": "application/json",
        Authorization: `Bearer ${accessToken}`,
      },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
    const rawText = await response.text();
    if (!response.ok) {
      throw new Error(`HTTP ${response.status}: ${rawText.slice(0, 240)}`);
    }
    const parsed = JSON.parse(rawText);
    const responseParts = parsed?.candidates?.[0]?.content?.parts || [];
    for (const part of responseParts) {
      const inline = part?.inlineData || part?.inline_data;
      if (inline && typeof inline.data === "string" && inline.data.length > 200) {
        return {
          mimeType: inline.mimeType || inline.mime_type || "image/png",
          base64: inline.data,
        };
      }
    }
    throw new Error("El modelo no devolvió una imagen válida");
  } finally {
    clearTimeout(timeout);
  }
}

/**
 * Estudio Fotográfico IA para Productos GoMezMart (Vertex AI).
 * Acepta de 1 a 3 fotos reales de referencia (`images` o `imageBase64`) y genera 3 perspectivas:
 * 1) Producto y Caja (fondo blanco limpio #FFFFFF)
 * 2) En Escenario (solo el producto, vista principal en un escenario acorde a su categoría)
 * 3) Otra Perspectiva (solo el producto, ángulo 3/4 distinto en un segundo escenario diferente)
 */
exports.generateProductStudioPhotos = onRequest(
  {
    region: "us-central1",
    cors: true,
    timeoutSeconds: 90,
    memory: "512MiB",
    maxInstances: 10,
  },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }

    let activeReservation = null;
    let reservedUid = null;
    let reservedPhotoCount = 0;

    try {
      const auth = await httpGuards.verifyBearerToken(admin.auth(), req);
      if (!auth.ok) {
        res.status(401).json({
          ok: false,
          code: auth.code,
          error: auth.code === "NO_TOKEN" ? "Inicia sesión para usar el Estudio Fotográfico IA" : "Sesión inválida o expirada",
        });
        return;
      }
      const decoded = auth.decoded;
      const appCheck = await httpGuards.checkAppCheck(req, { appCheck: admin.appCheck() });
      httpGuards.logAppCheckOutcome("generateProductStudioPhotos", appCheck);
      if (!appCheck.ok) {
        res.status(401).json({ ok: false, code: "APP_CHECK_FAILED", error: "Actualiza la app para usar el Estudio IA." });
        return;
      }
      if (aiUsageQuota.isAnonymousToken(decoded)) {
        res.status(403).json({ ok: false, code: "GUEST_NOT_ALLOWED", error: "Crea tu cuenta o inicia sesión para usar el Estudio IA." });
        return;
      }
      if (await isAccountBanned(decoded.uid)) {
        res.status(403).json({ ok: false, code: "ACCOUNT_SUSPENDED", error: "Tu cuenta no tiene acceso al Estudio IA." });
        return;
      }
      if (await isAccountBanned(decoded.uid)) {
        res.status(403).json({ ok: false, code: "ACCOUNT_SUSPENDED", error: "Tu cuenta no tiene acceso al Estudio IA." });
        return;
      }

      const callerKey = `prodStudio:${decoded.uid}`;
      if (isRateLimited(callerKey)) {
        res.status(429).json({ ok: false, error: "Demasiadas generaciones seguidas. Espera un momento." });
        return;
      }

      const {
        productName = "",
        category = "",
        aspectRatio = "1:1",
      } = req.body || {};
      // Cuántas fotos (1 a 3; las apps antiguas no lo envían → 3) y datos del producto del análisis.
      const photoCount = productStudio.clampPhotoCount(req.body?.photoCount);
      const productInfo = productStudio.normalizeProductInfo(req.body?.productInfo);

      // Validar entradas ANTES de consumir cuota para no gastar créditos por solicitudes inválidas.
      const referenceImages = normalizeStudioReferenceImages(req.body);
      if (referenceImages.length === 0) {
        res.status(400).json({ ok: false, error: "Falta al menos una foto de referencia del producto" });
        return;
      }
      const totalBase64Length = referenceImages.reduce((acc, img) => acc + img.base64.length, 0);
      if (totalBase64Length > PRODUCT_STUDIO_MAX_TOTAL_BASE64_CHARS) {
        res.status(413).json({ ok: false, error: "Las imágenes de referencia son demasiado grandes; comprímelas antes de enviar" });
        return;
      }

      // Reserva de créditos: falla CERRADO (si Firestore falla, no se genera nada).
      const requestId = require("crypto").randomUUID();
      let reservation;
      try {
        reservation = await getAiCredits().reserveCredits(decoded.uid, photoCount, requestId);
      } catch (creditErr) {
        console.error("No se pudo reservar créditos del Estudio IA:", creditErr?.message || creditErr);
        res.status(503).json({
          ok: false,
          code: "CREDITS_UNAVAILABLE",
          error: "No pudimos verificar tus créditos. Inténtalo en un momento.",
        });
        return;
      }
      if (!reservation.ok) {
        if (reservation.code === "DAILY_LIMIT") {
          res.status(429).json({
            ok: false,
            code: "DAILY_LIMIT",
            error: `Llegaste al tope de ${reservation.dailyLimit} generaciones por día. Vuelve mañana.`,
            wallet: reservation.wallet,
          });
        } else {
          res.status(402).json({
            ok: false,
            code: "INSUFFICIENT_CREDITS",
            error: `Necesitas ${photoCount} crédito${photoCount === 1 ? "" : "s"} IA para generar ${photoCount === 1 ? "la foto" : `las ${photoCount} fotos`}.`,
            cost: photoCount,
            wallet: reservation.wallet,
          });
        }
        return;
      }
      activeReservation = reservation.reservation;
      reservedUid = decoded.uid;
      reservedPhotoCount = photoCount;

      const refundFailed = async (failedCount) => {
        try {
          return await getAiCredits().refundCredits(decoded.uid, reservation.reservation, failedCount);
        } catch (refundErr) {
          console.error(`Reembolso pendiente de créditos (${requestId}):`, refundErr?.message || refundErr);
          return null;
        }
      };

      // Prompts con el contexto del producto (marca, modelo, textos, solo caja…), ver productStudio.js.
      const { variants: variantSpecs, ratio: safeRatio } = productStudio.buildStudioVariants({
        productName,
        category,
        aspectRatio,
        referenceCount: referenceImages.length,
        productInfo,
        photoCount,
      });

      const tokenObj = await admin.credential.applicationDefault().getAccessToken();
      const accessToken = tokenObj && tokenObj.access_token;
      if (!accessToken) {
        throw new Error("No se pudo obtener token OAuth ADC del servidor");
      }

      const settled = await Promise.allSettled(
        variantSpecs.map(async (spec) => {
          try {
            const generated = await callVertexImageStudioVariant(
              accessToken,
              PRODUCT_STUDIO_PRIMARY_MODEL,
              referenceImages,
              spec.prompt,
              safeRatio
            );
            return {
              id: spec.id,
              label: spec.label,
              subtitle: spec.subtitle,
              model: PRODUCT_STUDIO_PRIMARY_MODEL,
              mimeType: generated.mimeType,
              base64: generated.base64,
            };
          } catch (primaryErr) {
            console.warn(
              `Studio IA (${spec.id}) fallo con ${PRODUCT_STUDIO_PRIMARY_MODEL}:`,
              primaryErr.message
            );
            if (!shouldFallbackStudioModel(primaryErr)) {
              throw primaryErr;
            }
            const generated = await callVertexImageStudioVariant(
              accessToken,
              PRODUCT_STUDIO_FALLBACK_MODEL,
              referenceImages,
              spec.prompt,
              safeRatio
            );
            return {
              id: spec.id,
              label: spec.label,
              subtitle: spec.subtitle,
              model: PRODUCT_STUDIO_FALLBACK_MODEL,
              mimeType: generated.mimeType,
              base64: generated.base64,
            };
          }
        })
      );

      const variants = settled
        .filter((r) => r.status === "fulfilled" && r.value)
        .map((r) => r.value);

      if (variants.length === 0) {
        activeReservation = null;
        const walletAfterRefund = await refundFailed(photoCount);
        const firstReason =
          settled.find((r) => r.status === "rejected")?.reason?.message ||
          "No se pudieron generar imágenes en este momento";
        console.error(`generateProductStudioPhotos(${decoded.uid}) falló todas las variantes:`, firstReason);
        res.status(502).json({
          ok: false,
          error: "No se pudieron generar imágenes en este momento. Inténtalo de nuevo.",
          creditsCharged: 0,
          wallet: walletAfterRefund || null,
        });
        return;
      }

      // 1 crédito por foto lograda: se devuelven los de las fotos que fallaron.
      activeReservation = null;
      const creditsCharged = Math.min(photoCount, variants.length);
      const failed = photoCount - creditsCharged;
      const wallet = (failed > 0 ? await refundFailed(failed) : null) || reservation.wallet;

      res.status(200).json({
        ok: true,
        aspectRatio: safeRatio,
        referenceCount: referenceImages.length,
        photoCount,
        creditsCharged,
        wallet,
        variants,
      });
    } catch (error) {
      if (activeReservation && reservedUid && reservedPhotoCount > 0) {
        try {
          await getAiCredits().refundCredits(reservedUid, activeReservation, reservedPhotoCount, "STUDIO_EXCEPTION");
        } catch (refundErr) {
          console.error(`Reembolso fallido en catch (${activeReservation.requestId}):`, refundErr?.message || refundErr);
        }
      }
      console.error("Error inesperado en generateProductStudioPhotos:", error);
      res.status(500).json({ ok: false, error: "Error interno del Estudio Fotográfico IA" });
    }
  }
);

const PRODUCT_ANALYSIS_MODELS = ["gemini-3.5-flash-lite", "gemini-2.5-flash"];

/** Vertex con fotos + respuesta JSON según esquema (análisis del producto). */
async function callVertexJsonWithImages(accessToken, model, referenceImages, prompt, schema) {
  const endpoint = `https://aiplatform.googleapis.com/v1/projects/${encodeURIComponent(
    NEXI_VERTEX_PROJECT
  )}/locations/global/publishers/google/models/${encodeURIComponent(model)}:generateContent`;
  const parts = referenceImages.map((img) => ({
    inlineData: { mimeType: img.mimeType || "image/jpeg", data: img.base64 },
  }));
  parts.push({ text: prompt });
  const body = {
    contents: [{ role: "user", parts }],
    generationConfig: {
      temperature: 0.2,
      maxOutputTokens: 900,
      responseMimeType: "application/json",
      responseSchema: schema,
    },
  };
  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 25000);
  try {
    const response = await fetch(endpoint, {
      method: "POST",
      headers: { "Content-Type": "application/json", Authorization: `Bearer ${accessToken}` },
      body: JSON.stringify(body),
      signal: controller.signal,
    });
    const rawText = await response.text();
    if (!response.ok) throw new Error(`HTTP ${response.status}: ${rawText.slice(0, 240)}`);
    const parsed = JSON.parse(rawText);
    const out = parsed?.candidates?.[0]?.content?.parts || [];
    return out.map((p) => (typeof p?.text === "string" ? p.text : "")).join("").trim();
  } finally {
    clearTimeout(timeout);
  }
}

/** Tope diario persistente del análisis (gratis, pero con límite anti-abuso). Mismo documento de siempre. */
async function consumeProductAnalysisQuota(uid) {
  return aiUsageQuota.consumeDailyQuota(admin.firestore(), {
    uid,
    feature: "productAnalysis",
    limit: productStudio.ANALYSIS_DAILY_LIMIT,
  });
}

/**
 * Estudio IA: con 1 a 3 fotos del producto devuelve nombre, marca, modelo, categoría,
 * descripción comercial, precio estimado en soles y si solo se ve la caja. No cuesta créditos
 * (es texto, muy barato); tope de 30 análisis por día y usuario.
 * Body: { images: [{base64, mimeType}], productName?, category? }
 */
exports.analyzeProductPhoto = onRequest(
  { region: "us-central1", cors: true, timeoutSeconds: 60, memory: "512MiB", maxInstances: 10 },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }
    try {
      const auth = await httpGuards.verifyBearerToken(admin.auth(), req);
      if (!auth.ok) {
        res.status(401).json({
          ok: false,
          code: auth.code,
          error: auth.code === "NO_TOKEN" ? "Inicia sesión para usar el Estudio IA" : "Sesión inválida o expirada",
        });
        return;
      }
      const decoded = auth.decoded;
      const appCheck = await httpGuards.checkAppCheck(req, { appCheck: admin.appCheck() });
      httpGuards.logAppCheckOutcome("analyzeProductPhoto", appCheck);
      if (!appCheck.ok) {
        res.status(401).json({ ok: false, code: "APP_CHECK_FAILED", error: "Actualiza la app para usar el Estudio IA." });
        return;
      }
      if (aiUsageQuota.isAnonymousToken(decoded)) {
        res.status(403).json({ ok: false, code: "GUEST_NOT_ALLOWED", error: "Crea tu cuenta o inicia sesión para usar el Estudio IA." });
        return;
      }
      if (await isAccountBanned(decoded.uid)) {
        res.status(403).json({ ok: false, code: "ACCOUNT_SUSPENDED", error: "Tu cuenta no tiene acceso al Estudio IA." });
        return;
      }
      if (isRateLimited(`prodAnalysis:${decoded.uid}`)) {
        res.status(429).json({ ok: false, error: "Vas muy rápido. Espera un momento." });
        return;
      }
      const referenceImages = normalizeStudioReferenceImages(req.body);
      if (referenceImages.length === 0) {
        res.status(400).json({ ok: false, error: "Falta al menos una foto del producto" });
        return;
      }
      const totalBase64Length = referenceImages.reduce((acc, img) => acc + img.base64.length, 0);
      if (totalBase64Length > PRODUCT_STUDIO_MAX_TOTAL_BASE64_CHARS) {
        res.status(413).json({ ok: false, error: "Las fotos son demasiado grandes" });
        return;
      }
      let quota;
      try {
        quota = await consumeProductAnalysisQuota(decoded.uid);
      } catch (quotaErr) {
        console.error("No se pudo registrar el cupo de análisis:", quotaErr?.message || quotaErr);
        res.status(503).json({ ok: false, code: "ANALYSIS_UNAVAILABLE", error: "Inténtalo en un momento." });
        return;
      }
      if (!quota.allowed) {
        res.status(429).json({
          ok: false,
          code: "DAILY_LIMIT",
          error: `Llegaste al tope de ${productStudio.ANALYSIS_DAILY_LIMIT} análisis por día. Vuelve mañana.`,
        });
        return;
      }

      const tokenObj = await admin.credential.applicationDefault().getAccessToken();
      const accessToken = tokenObj && tokenObj.access_token;
      if (!accessToken) throw new Error("No se pudo obtener token OAuth ADC del servidor");

      const prompt = productStudio.buildAnalysisPrompt({
        imageCount: referenceImages.length,
        hintName: req.body?.productName,
        hintCategory: req.body?.category,
      });
      let analysis = null;
      let lastError = null;
      for (const model of PRODUCT_ANALYSIS_MODELS) {
        try {
          const text = await callVertexJsonWithImages(
            accessToken, model, referenceImages, prompt, productStudio.ANALYSIS_RESPONSE_SCHEMA
          );
          analysis = productStudio.parseAnalysis(text);
          if (analysis) break;
          lastError = new Error("Respuesta sin datos del producto");
        } catch (err) {
          lastError = err;
          console.warn(`Análisis de producto falló con ${model}:`, err?.message || err);
        }
      }
      if (!analysis) {
        console.warn(`analyzeProductPhoto(${decoded.uid}) sin análisis válido:`, lastError?.message || "desconocido");
        res.status(502).json({
          ok: false,
          error: "No pudimos reconocer el producto. Prueba con una foto más clara de la etiqueta o la caja.",
        });
        return;
      }
      res.status(200).json({ ok: true, analysis });
    } catch (error) {
      console.error("Error inesperado en analyzeProductPhoto:", error);
      res.status(500).json({ ok: false, error: "Error interno del análisis de producto" });
    }
  }
);

/**
 * Cloud Function que escucha cualquier nuevo mensaje o aviso escrito en
 * users/{userId}/messages/{messageId} y lo envía inmediatamente al dispositivo
 * del receptor a través de Google Play Services (FCM HTTP v1).
 *
 * Funciona con la app 100% cerrada o el teléfono bloqueado (tipo WhatsApp).
 */
exports.sendPushNotificationOnNewMessage = onDocumentCreated(
  "users/{userId}/messages/{messageId}",
  async (event) => {
    const messageData = event.data?.data();
    const targetUserId = event.params.userId;

    if (!messageData) {
      console.log("No hay datos en el documento del mensaje.");
      return;
    }

    try {
      // 1. Obtener el token de Google Play Services (FCM) del usuario destino
      const userDoc = await admin
        .firestore()
        .collection("users")
        .doc(targetUserId)
        .get();

      const fcmToken = userDoc.data()?.fcmToken;

      if (!fcmToken) {
        console.log(`El usuario ${targetUserId} aún no tiene fcmToken registrado en Firestore.`);
        return;
      }

      const title = messageData.title || "GoMezMart";
      const body = messageData.content || messageData.message || "Tienes una nueva notificación";
      const type = messageData.type ? String(messageData.type).toLowerCase() : "chat";
      const senderId = messageData.senderId || "";
      const chatId = messageData.chatId || senderId;
      const senderPhoto = messageData.senderPhoto || "";

      // Canal y sonido propio de GoMezMart por tipo (ver NotificationSounds.kt en la app).
      // `sound` solo lo usa Android 7; desde Android 8 suena el sonido del canal.
      let channelId = "gomezmart_chats_s1";
      let sound = "gm_notif_mensaje";
      if (type === "order") {
        channelId = "gomezmart_orders_s1";
        sound = "gm_notif_pedido";
      } else if (type === "sale") {
        channelId = "gomezmart_sales_s1";
        sound = "gm_notif_venta";
      } else if (type === "request") {
        channelId = "gomezmart_system_s1";
        sound = "gm_notif_aviso";
      } else if (
        type === "store_update" ||
        type === "support_reply" ||
        type === "moderation" ||
        type === "system_announcement" ||
        type === "courtesy_gift"
      ) {
        channelId = "gomezmart_announcements_s1";
        sound = "gm_notif_comunicado";
      }

      // 2. Construir el payload según el estándar oficial FCM HTTP v1
      const messagePayload = {
        token: fcmToken,
        notification: {
          title: title,
          body: body,
        },
        data: {
          type: type,
          title: title,
          message: body,
          senderId: senderId,
          chatId: chatId,
          senderPhoto: senderPhoto,
          announcementId: String(event.params.messageId || ""),
          courtesyTier: String(messageData.courtesyTier || ""),
          courtesyExpiresAt: String(messageData.courtesyExpiresAt || ""),
        },
        android: {
          priority: "high",
          notification: {
            channelId: channelId,
            sound: sound,
            defaultSound: false,
            defaultVibrateTimings: true,
            icon: "ic_notification_gomezmart",
          },
        },
      };

      // 3. Despachar a Google Play Services
      const response = await admin.messaging().send(messagePayload);
      console.log(`Notificación enviada exitosamente a ${targetUserId} -> Message ID:`, response);
    } catch (error) {
      console.error("Error al enviar notificación con Google Play Services (FCM):", error);
    }
  }
);

/**
 * Helper interno: escribe un aviso oficial en el buzón del sistema del usuario
 * (`users/{uid}/messages`), lo que automáticamente:
 *  1) Lo muestra dentro del chat "Sistema GoMezMart 📢" en la app Android.
 *  2) Dispara `sendPushNotificationOnNewMessage` para entregar Push FCM.
 */
async function sendSystemInboxMessage(targetUserId, { type, title, content, extra = {} }) {
  if (!targetUserId || targetUserId === "guest" || targetUserId === "anonymous") {
    return;
  }
  await admin
    .firestore()
    .collection("users")
    .doc(targetUserId)
    .collection("messages")
    .add({
      type: type || "MODERATION",
      title: title || "Aviso de GoMezMart",
      content: content || "",
      senderId: "SYSTEM_NOTIFICATIONS",
      chatId: "SYSTEM_ANNOUNCEMENTS_CHAT",
      senderPhoto: "",
      read: false,
      timestamp: Date.now(),
      createdAt: admin.firestore.FieldValue.serverTimestamp(),
      ...extra,
    });
}

/**
 * 1) RESPUESTA DEL ADMIN A REPORTES TÉCNICOS (`error_reports/{reportId}`)
 * Se dispara cuando desde el Panel Web Next.js se guarda `adminReply` o se cambia `status` a RESOLVED.
 */
exports.notifyUserOnErrorReportReply = onDocumentUpdated(
  "error_reports/{reportId}",
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    if (!before || !after) return;

    const targetUid = String(after.uid || "").trim();
    if (!targetUid || targetUid === "guest" || targetUid === "anonymous") return;

    const prevReply = String(before.adminReply || "").trim();
    const nextReply = String(after.adminReply || "").trim();
    const prevStatus = String(before.status || "").toUpperCase();
    const nextStatus = String(after.status || "").toUpperCase();

    const replyChanged = nextReply.length > 0 && nextReply !== prevReply;
    const justResolved = nextStatus === "RESOLVED" && prevStatus !== "RESOLVED";

    if (!replyChanged && !justResolved) return;

    const title = justResolved
      ? "✅ Tu reporte técnico fue solucionado"
      : "🛠️ Respuesta de Soporte GoMezMart";

    const shortDesc = String(after.description || "").trim().slice(0, 90);
    const bodyLines = [];
    if (nextReply.length > 0) {
      bodyLines.push(nextReply);
    } else {
      bodyLines.push("Nuestro equipo revisó y solucionó el problema que reportaste.");
    }
    if (shortDesc.length > 0) {
      bodyLines.push(`\nReferencia: "${shortDesc}${after.description.length > 90 ? "..." : ""}"`);
    }

    try {
      await sendSystemInboxMessage(targetUid, {
        type: "SUPPORT_REPLY",
        title,
        content: bodyLines.join("\n"),
        extra: { reportId: event.params.reportId },
      });
      console.log(`Respuesta de soporte enviada al buzón de ${targetUid} (reporte ${event.params.reportId})`);
    } catch (error) {
      console.error("Error en notifyUserOnErrorReportReply:", error);
    }
  }
);

/**
 * 2) MODERACIÓN DE TIENDAS (`users/{userId}/settings/{rubro}`)
 * Notifica al dueño cuando el Admin Web suspende/reactiva su tienda o revoca su insignia verificada.
 */
exports.notifyOwnerOnStoreModerationChange = onDocumentUpdated(
  "users/{userId}/settings/{rubro}",
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    if (!before || !after) return;

    const ownerUid = event.params.userId;
    const storeName = String(after.business_name || after.name || "Tu negocio").trim();

    const wasBanned = before.is_banned === true || String(before.is_banned).toLowerCase() === "true";
    const isBanned = after.is_banned === true || String(after.is_banned).toLowerCase() === "true";
    const banReason = String(after.ban_reason || "").trim();

    const wasRevoked =
      before.verification_revoked === true ||
      String(before.verification_revoked).toLowerCase() === "true";
    const isRevoked =
      after.verification_revoked === true ||
      String(after.verification_revoked).toLowerCase() === "true";

    try {
      if (isBanned && !wasBanned) {
        const reasonText = banReason
          ? `\n\nMotivo: ${banReason}`
          : "";
        await sendSystemInboxMessage(ownerUid, {
          type: "MODERATION",
          title: "⚠️ Negocio suspendido temporalmente",
          content: `"${storeName}" fue ocultado temporalmente del Mercado por revisión de moderación.${reasonText}\n\nSi crees que fue un error, escríbenos desde "Reportar un problema".`,
          extra: { businessType: event.params.rubro },
        });
      } else if (!isBanned && wasBanned) {
        await sendSystemInboxMessage(ownerUid, {
          type: "MODERATION",
          title: "✅ Negocio reactivado",
          content: `"${storeName}" ha sido habilitado nuevamente y puede mostrarse en el Mercado en Línea.`,
          extra: { businessType: event.params.rubro },
        });
      }

      if (isRevoked && !wasRevoked) {
        await sendSystemInboxMessage(ownerUid, {
          type: "MODERATION",
          title: "ℹ️ Cambio en la verificación de tu tienda",
          content: `La insignia de verificación de "${storeName}" fue retirada por el equipo de moderación.`,
          extra: { businessType: event.params.rubro },
        });
      } else if (!isRevoked && wasRevoked) {
        await sendSystemInboxMessage(ownerUid, {
          type: "MODERATION",
          title: "☑️ Verificación restaurada",
          content: `La verificación de "${storeName}" ha sido restaurada por el equipo de GoMezMart.`,
          extra: { businessType: event.params.rubro },
        });
      }
    } catch (error) {
      console.error("Error en notifyOwnerOnStoreModerationChange:", error);
    }
  }
);

/**
 * 3) ACTUALIZACIÓN DE DENUNCIAS (`moderation_reports/{reportId}`)
 * Avisa al denunciante cuando el Admin Web resuelve o desestima su reporte.
 */
exports.notifyReporterOnModerationResolution = onDocumentUpdated(
  "moderation_reports/{reportId}",
  async (event) => {
    const before = event.data?.before?.data();
    const after = event.data?.after?.data();
    if (!before || !after) return;

    const prevStatus = String(before.status || "").toUpperCase();
    const nextStatus = String(after.status || "").toUpperCase();
    if (prevStatus === nextStatus) return;
    if (nextStatus !== "ACTION_TAKEN" && nextStatus !== "DISMISSED") return;

    const reporterUid = String(after.reporterUid || "").trim();
    if (!reporterUid) return;

    const targetName = String(after.targetName || "el contenido reportado").trim();
    const targetType = String(after.targetType || "").toUpperCase();
    const adminNote = String(after.adminNote || "").trim();

    const targetLabel =
      targetType === "PRODUCT"
        ? `la publicación "${targetName}"`
        : targetType === "REVIEW"
        ? `la reseña reportada`
        : `"${targetName}"`;

    const defaultBody =
      nextStatus === "ACTION_TAKEN"
        ? `Revisamos tu reporte sobre ${targetLabel} y tomamos medidas de moderación. ¡Gracias por ayudarnos a mantener GoMezMart seguro!`
        : `Revisamos tu reporte sobre ${targetLabel}. Por el momento no encontramos incumplimientos que requieran sanción, pero seguiremos atentos.`;

    const finalContent = adminNote
      ? `${defaultBody}\n\nNota del equipo: ${adminNote}`
      : defaultBody;

    try {
      await sendSystemInboxMessage(reporterUid, {
        type: "MODERATION",
        title: "🛡️ Actualización de tu reporte",
        content: finalContent,
        extra: { reportId: event.params.reportId },
      });
    } catch (error) {
      console.error("Error en notifyReporterOnModerationResolution:", error);
    }
  }
);

/**
 * 4) COMUNICADOS GLOBALES CON PUSH MASIVO (`app_messages/{msgId}`)
 * Cuando el Admin Web crea un anuncio en `app_messages` con `sendPush: true`,
 * envía una notificación Push FCM a todos los dispositivos registrados
 * (o solo a dueños de tiendas si `audience === "STORE_OWNERS"`).
 */
exports.notifyUsersOnGlobalAnnouncement = onDocumentCreated(
  "app_messages/{msgId}",
  async (event) => {
    const data = event.data?.data();
    if (!data) return;
    if (data.sendPush !== true) return;

    const title = String(data.title || "📢 Aviso de GoMezMart").trim();
    const body = String(data.content || "").trim();
    if (!body) return;

    const audience = String(data.audience || "ALL").toUpperCase();
    const db = admin.firestore();

    try {
      let targetUids = null;
      if (audience === "STORE_OWNERS") {
        const settingsSnap = await db.collectionGroup("settings").get();
        targetUids = new Set();
        settingsSnap.forEach((doc) => {
          const parts = doc.ref.path.split("/");
          if (parts.length >= 2 && parts[0] === "users") {
            targetUids.add(parts[1]);
          }
        });
      }

      const uniqueTokensSet = new Set();
      let lastUserDoc = null;
      const PAGE_SIZE = 400;
      for (;;) {
        let q = db.collection("users").orderBy("__name__").limit(PAGE_SIZE);
        if (lastUserDoc) q = q.startAfter(lastUserDoc);
        const page = await q.get();
        if (page.empty) break;

        const eligibleDocs = page.docs.filter((uDoc) => {
          if (targetUids && !targetUids.has(uDoc.id)) return false;
          return !isUserBannedOrInactive(uDoc.data());
        });

        await Promise.all(
          eligibleDocs.map(async (uDoc) => {
            const uData = uDoc.data() || {};
            const legacyToken = typeof uData.fcmToken === "string" ? uData.fcmToken.trim() : "";
            const devSnap = await uDoc.ref.collection("devices").get().catch(() => null);
            const deviceDocs = devSnap ? devSnap.docs.map((d) => ({ id: d.id, ...d.data() })) : [];
            const userTokens = chatPush.collectRecipientTokens(deviceDocs, legacyToken);
            for (const t of userTokens) uniqueTokensSet.add(t);
          })
        );

        lastUserDoc = page.docs[page.docs.length - 1];
        if (page.docs.length < PAGE_SIZE) break;
      }

      const uniqueTokens = Array.from(uniqueTokensSet);
      let sentCount = 0;

      // Enviar en lotes de 500 (límite oficial de FCM sendEachForMulticast)
      for (let i = 0; i < uniqueTokens.length; i += 500) {
        const batch = uniqueTokens.slice(i, i + 500);
        const resp = await admin.messaging().sendEachForMulticast({
          tokens: batch,
          notification: { title, body },
          data: {
            type: "system_announcement",
            announcementId: event.params.msgId,
            title,
            message: body,
            senderId: "SYSTEM_NOTIFICATIONS",
            chatId: "SYSTEM_ANNOUNCEMENTS_CHAT",
            senderPhoto: "",
          },
          android: {
            priority: "high",
            notification: {
              channelId: "gomezmart_announcements_s1",
              sound: "gm_notif_comunicado",
              defaultSound: false,
              defaultVibrateTimings: true,
              icon: "ic_notification_gomezmart",
            },
          },
        });
        sentCount += resp.successCount;
      }

      await event.data.ref.update({
        pushSentCount: sentCount,
        pushTargetCount: uniqueTokens.length,
        pushProcessedAt: admin.firestore.FieldValue.serverTimestamp(),
      });
      console.log(`Anuncio global ${event.params.msgId} enviado por Push a ${sentCount}/${uniqueTokens.length} dispositivos.`);
    } catch (error) {
      console.error("Error en notifyUsersOnGlobalAnnouncement:", error);
    }
  }
);

/**
 * 5) CORTESÍA / REGALO DE PLAN DESDE PANEL WEB SUPERADMIN (`users/{userId}`)
 * Detecta cuando se activa, mejora o extiende `courtesy_plan_tier` (PRO_15 / VIP_30)
 * y envía automáticamente un mensaje festivo al buzón + Push FCM con deep link de celebración.
 */
exports.notifyUserOnCourtesyGranted = onDocumentWritten(
  "users/{userId}",
  async (event) => {
    const before = event.data?.before?.data() || {};
    const after = event.data?.after?.data();
    if (!after) return;

    const uid = event.params.userId;
    if (!uid || uid === "guest" || uid === "anonymous") return;

    const isBanned = after.is_banned === true || String(after.is_banned).toLowerCase() === "true";
    const isRevoked =
      after.verification_revoked === true ||
      String(after.verification_revoked).toLowerCase() === "true";
    if (isBanned || isRevoked) return;

    const afterTier = String(after.courtesy_plan_tier || "").trim().toUpperCase();
    if (!identityGovernance.isPaidPlanTier(afterTier)) return;

    const afterExpiresAt = Number(after.courtesy_expires_at || 0);
    const now = Date.now();
    if (!Number.isFinite(afterExpiresAt) || afterExpiresAt <= now) return;

    const beforeTier = String(before.courtesy_plan_tier || "").trim().toUpperCase();
    const beforeExpiresAt = Number(before.courtesy_expires_at || 0);
    const beforeGrantedAt = Number(before.courtesy_granted_at || 0);
    const afterGrantedAt = Number(after.courtesy_granted_at || 0);

    const tierRank = identityGovernance.PLAN_TIER_RANK;
    const wasActive =
      identityGovernance.isPaidPlanTier(beforeTier) &&
      Number.isFinite(beforeExpiresAt) &&
      beforeExpiresAt > now;

    const upgraded = (tierRank[afterTier] || 0) > (wasActive ? tierRank[beforeTier] || 0 : 0);
    const extended = afterExpiresAt > beforeExpiresAt + 60 * 1000;
    const reGranted = afterGrantedAt > 0 && afterGrantedAt !== beforeGrantedAt;

    if (wasActive && !upgraded && !extended && !reGranted) {
      return;
    }

    const daysLeft = Math.max(1, Math.ceil((afterExpiresAt - now) / (24 * 60 * 60 * 1000)));
    const canonicalTier = identityGovernance.normalizePlanTier(afterTier);
    const quotas = identityGovernance.getPlanQuotas(canonicalTier);
    const planMeta = {
      BASIC: { label: "Plan Básico ⭐", storage: "150 MB", title: `🎁 ¡Regalo Básico activado por ${daysLeft} días!` },
      PRO: { label: "Plan Profesional 🛡️", storage: "500 MB", title: `🎁 ¡Regalo Pro activado por ${daysLeft} días!` },
      BUSINESS: { label: "Plan Negocio / Empresarial 👑", storage: "1.5 GB", title: `👑 ¡Regalo Negocio activado por ${daysLeft} días!` },
      VIP: { label: "Plan VIP 💎", storage: "5 GB", title: `💎 ¡Regalo VIP activado por ${daysLeft} días!` },
    }[canonicalTier] || { label: "Plan Profesional 🛡️", storage: `${quotas.storageLimitMb} MB`, title: `🎁 ¡Regalo activado por ${daysLeft} días!` };
    const planLabel = planMeta.label;
    const storageLabel = planMeta.storage;
    const customMsg = String(after.courtesy_message || "").trim();
    const grantedBy = String(after.courtesy_granted_by || "Equipo GoMezMart").trim();

    const title = planMeta.title;

    const lines = [];
    if (customMsg) {
      lines.push(`"${customMsg}" — ${grantedBy}`);
      lines.push("");
    } else {
      lines.push(`${grantedBy} te ha otorgado ${daysLeft} días de cortesía en ${planLabel}.`);
      lines.push("");
    }
    lines.push(`Beneficios activos desde ahora:`);
    lines.push(`• ☁️ ${storageLabel} en la Nube para tu negocio y respaldo cifrado de chats`);
    // La cortesía no incluye créditos IA mensuales (ver aiCredits.syncPlanCredits).
    lines.push(`• 🤖 Copiloto Nexi habilitado. La cortesía no incluye créditos IA mensuales: usa la prueba gratis del Estudio IA o compra una recarga.`);
    lines.push(`• 🛡️ Insignia oficial de verificación en tu perfil, catálogo y chats`);
    lines.push("");
    lines.push(`Abre la app para ver tu celebración con Nexi 🎉`);

    try {
      await sendSystemInboxMessage(uid, {
        type: "COURTESY_GIFT",
        title,
        content: lines.join("\n"),
        extra: {
          courtesyTier: afterTier,
          courtesyExpiresAt: afterExpiresAt,
          courtesyMessage: customMsg,
          courtesyGrantedBy: grantedBy,
        },
      });
      console.log(`Cortesía ${afterTier} (${daysLeft}d) notificada a ${uid}`);
    } catch (error) {
      console.error("Error en notifyUserOnCourtesyGranted:", error);
    }
  }
);

/**
 * 6) PUSH DE CHAT (`chat_inbox/{recipientUid}/pending/{messageId}`)
 * Solo datos y a todos los dispositivos de la cuenta: la app se despierta aunque esté cerrada,
 * descarga el mensaje, confirma la entrega (✓✓) y muestra la notificación. Ver chatPush.js.
 */
exports.onChatInboxMessageCreated = onDocumentCreated(
  "chat_inbox/{recipientUid}/pending/{messageId}",
  async (event) => {
    const data = event.data?.data();
    const recipientUid = event.params.recipientUid;
    const messageId = event.params.messageId;
    if (!data || !recipientUid) return;

    // Pedidos y tarjetas de producto de versiones viejas dirigidos a la tienda → chat del negocio.
    try {
      if (await businessChat.routePendingToBusiness(admin, { recipientUid, messageId, data })) {
        console.log(`Chat ${messageId} movido a la bandeja del negocio de ${recipientUid}`);
        return;
      }
    } catch (error) {
      console.error(`Error moviendo ${recipientUid}/${messageId} al chat del negocio:`, error);
    }

    try {
      const res = await chatPush.sendChatPush(admin, { recipientUid, messageId, data });
      console.log(`Push chat a ${recipientUid} (msg=${messageId}):`, JSON.stringify(res));
    } catch (error) {
      console.error(`Error en onChatInboxMessageCreated(${recipientUid}/${messageId}):`, error);
    }
  }
);

/**
 * 6b) CHAT DEL NEGOCIO (`business_inbox/{ownerUid}/threads/{customerUid}/messages/{messageId}`)
 * Mensaje del cliente → aviso al dueño y a los colaboradores con permiso `chat.business`.
 * Respuesta del negocio → buzón del cliente como si la enviara el negocio. Ver businessChat.js.
 */
exports.onBusinessChatMessageCreated = onDocumentCreated(
  "business_inbox/{ownerUid}/threads/{customerUid}/messages/{messageId}",
  async (event) => {
    const data = event.data?.data();
    const { ownerUid, customerUid, messageId } = event.params;
    if (!data) return;
    try {
      const res = await businessChat.handleBusinessMessageCreated(admin, { ownerUid, customerUid, messageId, data });
      console.log(`Chat negocio ${ownerUid}/${customerUid} (msg=${messageId}):`, JSON.stringify(res));
    } catch (error) {
      console.error(`Error en onBusinessChatMessageCreated(${ownerUid}/${customerUid}/${messageId}):`, error);
    }
  }
);

/** El equipo leyó la conversación → ✓✓ azul para el cliente. */
exports.onBusinessChatThreadUpdated = onDocumentUpdated(
  "business_inbox/{ownerUid}/threads/{customerUid}",
  async (event) => {
    const { ownerUid, customerUid } = event.params;
    try {
      await businessChat.handleThreadUpdated(admin, {
        ownerUid, customerUid,
        before: event.data?.before?.data(),
        after: event.data?.after?.data(),
      });
    } catch (error) {
      console.error(`Error en onBusinessChatThreadUpdated(${ownerUid}/${customerUid}):`, error);
    }
  }
);

/**
 * Avisos de amistad: solicitud recibida (al destinatario) y solicitud aceptada (a quien la envió).
 * Cada uno llega como notificación propia (tipo "friend_request"), separada de los chats.
 */
exports.onFriendRequestWritten = onDocumentWritten(
  "friend_requests/{requestId}",
  async (event) => {
    const before = event.data?.before?.exists ? event.data.before.data() : null;
    const after = event.data?.after?.exists ? event.data.after.data() : null;

    // Amistad aceptada: el servidor crea users/{a}/friends/{b} y users/{b}/friends/{a}
    // (las reglas ya no dejan que el cliente las escriba).
    const friendshipWrites = friendRequestPush.resolveFriendshipWrites(before, after);
    if (friendshipWrites.length > 0) {
      try {
        await friendRequestPush.applyFriendshipWrites(admin.firestore(), friendshipWrites);
      } catch (error) {
        console.error(`No se pudo crear la amistad de ${event.params.requestId}:`, error);
      }
    }

    const push = friendRequestPush.resolveFriendRequestPush(before, after);
    if (!push) return;
    try {
      const res = await friendRequestPush.sendFriendRequestPush(admin, push, event.params.requestId);
      console.log(`Push amistad ${push.kind} a ${push.recipientUid}:`, JSON.stringify(res));
    } catch (error) {
      console.error(`Error en onFriendRequestWritten(${event.params.requestId}):`, error);
    }
  }
);

/**
 * Quitar amigo: si una de las dos fichas se borra, el servidor borra la otra (el cliente solo
 * puede borrar la suya o la que lo nombra a él). Borrar un documento que no existe no dispara
 * nada, así que no hay bucle.
 */
exports.onFriendEntryDeleted = onDocumentDeleted("users/{uid}/friends/{friendId}", async (event) => {
  const { uid, friendId } = event.params;
  if (!uid || !friendId || uid === friendId) return;
  const db = admin.firestore();
  await Promise.all([
    db
      .collection("users")
      .doc(friendId)
      .collection("friends")
      .doc(uid)
      .delete()
      .catch((err) => console.warn(`onFriendEntryDeleted(${uid}/${friendId}) mirror:`, err?.message || err)),
    // Limpiar también las solicitudes ACCEPTED para impedir que un ex-amigo se re-agregue.
    db
      .collection("friend_requests")
      .doc(`${uid}_${friendId}`)
      .delete()
      .catch((err) => console.warn(`onFriendEntryDeleted(${uid}/${friendId}) req1:`, err?.message || err)),
    db
      .collection("friend_requests")
      .doc(`${friendId}_${uid}`)
      .delete()
      .catch((err) => console.warn(`onFriendEntryDeleted(${uid}/${friendId}) req2:`, err?.message || err)),
  ]);
});

/**
 * Aviso de nuevo seguidor en una página/tienda (`users/{storeId}/followers/{followerUid}`).
 * Notifica al dueño de la página (tipo "new_follower") para que abra su lista de seguidores.
 */
exports.onStoreFollowerCreated = onDocumentCreated(
  "users/{storeId}/followers/{followerUid}",
  async (event) => {
    const { storeId, followerUid } = event.params;
    const followerData = event.data?.exists ? event.data.data() : null;
    if (!storeId || !followerUid || !followerData || storeId === followerUid) return;
    try {
      const res = await storeFollowerPush.sendNewFollowerPush(
        admin,
        storeId,
        followerUid,
        followerData
      );
      if (res) {
        console.log(`Push nuevo seguidor (${followerUid}) -> ${storeId}:`, JSON.stringify(res));
      }
    } catch (error) {
      console.error(`Error en onStoreFollowerCreated(${storeId}/${followerUid}):`, error);
    }
  }
);

/**
 * 7) AUTO-CURACIÓN DEL DIRECTORIO GLOBAL (`users/{userId}` -> `user_directory/{userId}`)
 * Respeta el ciclo de vida (`accountStatus`): solo proyecta cuentas activas y completas,
 * y retira automáticamente del directorio cuentas eliminadas, fusionadas, incompletas o suspendidas.
 */
exports.syncUserDirectoryOnWrite = onDocumentWritten(
  "users/{userId}",
  async (event) => {
    const uid = event.params.userId;
    if (!uid) return;

    const before = event.data?.before?.data() || null;
    const after = event.data?.after?.data() || null;
    const dirRef = admin.firestore().collection("user_directory").doc(uid);
    // Sin nombre, el respaldo es el correo, que ya vive en users/{uid}/private/contact. Solo se
    // lee la bóveda en ese caso (raro) y solo para calcular el nombre: el directorio no lleva PII.
    let afterForName = after;
    if (after && !identityGovernance.resolveCanonicalUserName(after) && !after.email && !after.user_email) {
      afterForName = await privateContact.withContact(admin.firestore(), uid, after);
    }

    if (after) {
      // Auto-curación idempotente: si `users/{uid}` tiene deriva entre `name`, `user_full_name`,
      // `displayName` y `fullName`, alinear los 4 alias en `users/{uid}` y `users/{uid}/profile/info`
      // (guarda anti-bucle: solo escribe cuando realmente difieren).
      const email = identityGovernance.normalizeEmail(afterForName.email || afterForName.user_email || "");
      const displayName = identityGovernance.resolveCanonicalUserName(after) || (email ? email.split("@")[0] : "");
      if (!identityGovernance.isPlaceholderName(displayName) && identityGovernance.hasNameFieldDrift(after, displayName)) {
        const namePatch = identityGovernance.buildCanonicalNamePatch(displayName);
        if (Object.keys(namePatch).length > 0) {
          const userRef = admin.firestore().collection("users").doc(uid);
          await Promise.all([
            userRef.set(namePatch, { merge: true }).catch(() => {}),
            userRef.collection("profile").doc("info").set(namePatch, { merge: true }).catch(() => {}),
          ]);
        }
      }
    }

    const now = Date.now();
    const prevEntry = userDirectory.buildUserDirectoryProjection(uid, before, now);
    const nextEntry = userDirectory.buildUserDirectoryProjection(uid, afterForName, now);

    // Costos: `users/{uid}` se escribe muy seguido (última conexión, token de notificaciones…).
    // Si nada de lo público cambió, no se toca el directorio: cada escritura ahí la leen todos los
    // teléfonos que tienen abierto Chats o Buscar usuarios.
    if (!nextEntry) {
      if (prevEntry || !before) await dirRef.delete().catch(() => {});
      return;
    }
    if (prevEntry && JSON.stringify(prevEntry) === JSON.stringify(nextEntry)) return;

    await dirRef.set({ ...nextEntry, updatedAt: now }, { merge: true });

    await marketplaceIndex
      .syncOwnerMarketplaceStoresIdentity(admin.firestore(), uid, after)
      .catch((err) => {
        console.warn(`syncOwnerMarketplaceStoresIdentity(${uid}) error:`, err?.message || err);
      });
  }
);

async function assertSuperAdmin(request) {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Debes iniciar sesión.");
  }
  const adminDoc = await admin.firestore().collection("admins").doc(request.auth.uid).get();
  if (!adminDoc.exists) {
    throw new HttpsError("permission-denied", "Solo SuperAdmin puede ejecutar esta operación.");
  }
}

/**
 * 8) RESERVA ATÓMICA DE IDENTIDAD (`@username` + `identity_claims` E.164/Email)
 * Garantiza unicidad global transaccional y evita cuentas duplicadas.
 */
exports.claimUserIdentity = onCall({ region: "us-central1" }, async (request) => {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Debes iniciar sesión.");
  }
  if (request.auth.token?.firebase?.sign_in_provider === "anonymous") {
    throw new HttpsError("permission-denied", "Los invitados no pueden reclamar identidad.");
  }

  const uid = request.auth.uid;
  if (isRateLimited(`claimId:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos seguidos. Espera un momento.");
  }
  const payload = request.data || {};
  const db = admin.firestore();
  const now = Date.now();

  const authUser = await admin.auth().getUser(uid);
  // Seguridad: usar exclusivamente el correo real de Firebase Auth (nunca payload.email del cliente).
  const email = identityGovernance.normalizeEmail(authUser.email || "");
  const displayName = identityGovernance.cleanDisplayName(
    payload.displayName || payload.fullName || authUser.displayName || ""
  );
  const phoneE164 = identityGovernance.normalizePhoneE164(
    payload.phone || "",
    payload.defaultCountryDial || "51"
  );

  let requestedHandle = String(payload.username || "")
    .trim()
    .toLowerCase()
    .replace(/^@+/, "");

  if (requestedHandle && !identityGovernance.isValidUsername(requestedHandle)) {
    throw new HttpsError(
      "invalid-argument",
      "El @usuario debe tener entre 3 y 24 caracteres (letras minúsculas, números, punto o guión bajo)."
    );
  }

  const result = await db.runTransaction(async (tx) => {
    const userRef = db.collection("users").doc(uid);
    const contactRef = privateContact.contactRef(db, uid);
    const [userSnap, contactSnap] = await Promise.all([tx.get(userRef), tx.get(contactRef)]);
    const currentData = userSnap.data() || {};
    if (isUserBannedOrInactive(currentData)) {
      throw new HttpsError("permission-denied", "Esta cuenta no está activa.");
    }
    const currentContact = contactSnap.exists ? contactSnap.data() || {} : {};
    const previousHandle = String(currentData.username || "").trim().toLowerCase();
    const previousPhoneE164 = String(currentContact.phoneE164 || currentData.phoneE164 || "").trim();

    // Resolver handle único si el usuario no envió uno explícito
    let finalHandle = requestedHandle || previousHandle;
    if (!finalHandle) {
      const base = identityGovernance.generateBaseUsername(displayName, email, uid);
      for (let suffix = 0; suffix < 20; suffix++) {
        const candidate = suffix === 0 ? base : `${base.slice(0, 20)}${suffix + 1}`;
        const hSnap = await tx.get(db.collection("usernames").doc(candidate));
        if (!hSnap.exists || hSnap.data()?.uid === uid) {
          finalHandle = candidate;
          break;
        }
      }
      if (!finalHandle) {
        finalHandle = `u.${uid.toLowerCase().replace(/[^a-z0-9]/g, "").slice(0, 10)}`;
      }
    } else if (finalHandle !== previousHandle) {
      const handleSnap = await tx.get(db.collection("usernames").doc(finalHandle));
      if (handleSnap.exists && handleSnap.data()?.uid !== uid) {
        throw new HttpsError("already-exists", `El usuario @${finalHandle} ya está en uso.`);
      }
    }

    // Validar unicidad de teléfono E.164
    let phoneClaimRef = null;
    if (phoneE164) {
      const phoneClaimId = `phone_${identityGovernance.sha256Hex(phoneE164)}`;
      phoneClaimRef = db.collection("identity_claims").doc(phoneClaimId);
      const claimSnap = await tx.get(phoneClaimRef);
      if (claimSnap.exists && claimSnap.data()?.uid && claimSnap.data().uid !== uid) {
        const otherUid = claimSnap.data().uid;
        let otherStillActive = true;
        try {
          const otherAuth = await admin.auth().getUser(otherUid);
          if (otherAuth.disabled) otherStillActive = false;
        } catch (_err) {
          otherStillActive = false;
        }
        if (otherStillActive) {
          throw new HttpsError(
            "already-exists",
            "Este número de celular ya está registrado en otra cuenta activa."
          );
        }
      }
    }

    // Validar unicidad del claim de correo antes de escribirlo
    let emailClaimRef = null;
    if (email) {
      const emailClaimId = `email_${identityGovernance.sha256Hex(email)}`;
      emailClaimRef = db.collection("identity_claims").doc(emailClaimId);
      const emailClaimSnap = await tx.get(emailClaimRef);
      if (emailClaimSnap.exists && emailClaimSnap.data()?.uid && emailClaimSnap.data().uid !== uid) {
        const otherUid = emailClaimSnap.data().uid;
        let otherStillActive = true;
        try {
          const otherAuth = await admin.auth().getUser(otherUid);
          if (otherAuth.disabled) otherStillActive = false;
        } catch (_err) {
          otherStillActive = false;
        }
        if (otherStillActive) {
          throw new HttpsError(
            "already-exists",
            "Este correo ya está registrado en otra cuenta activa."
          );
        }
      }
    }

    // Verificar propiedad antes de liberar phone claim anterior
    let prevPhoneClaimRefToDelete = null;
    if (previousPhoneE164 && previousPhoneE164 !== phoneE164) {
      const prevClaimRef = db.collection("identity_claims").doc(`phone_${identityGovernance.sha256Hex(previousPhoneE164)}`);
      const prevClaimSnap = await tx.get(prevClaimRef);
      if (prevClaimSnap.exists && prevClaimSnap.data()?.uid === uid) {
        prevPhoneClaimRefToDelete = prevClaimRef;
      }
    }

    // Liberar handle y phone claim anteriores si cambiaron y pertenecen al usuario
    if (previousHandle && previousHandle !== finalHandle) {
      tx.delete(db.collection("usernames").doc(previousHandle));
    }
    if (prevPhoneClaimRefToDelete) {
      tx.delete(prevPhoneClaimRefToDelete);
    }

    tx.set(
      db.collection("usernames").doc(finalHandle),
      { uid, handle: finalHandle, updatedAt: now },
      { merge: true }
    );

    if (phoneClaimRef) {
      tx.set(phoneClaimRef, { uid, type: "PHONE_E164", updatedAt: now }, { merge: true });
    }
    if (emailClaimRef) {
      tx.set(emailClaimRef, { uid, type: "EMAIL", updatedAt: now }, { merge: true });
    }

    const hasExplicitPhone = Object.prototype.hasOwnProperty.call(payload, "phone");
    const userPayload = {
      uid,
      username: finalHandle,
      accountStatus: "ACTIVE",
      ...identityGovernance.buildCanonicalNamePatch(displayName),
      updatedAt: now,
    };
    // Correo y teléfono solo en la bóveda privada (users/{uid}/private/contact), nunca en los
    // documentos públicos users/{uid} y profile/info.
    const contactPayload = {
      ...(phoneE164
        ? { phone: phoneE164, user_phone: phoneE164, phoneE164 }
        : hasExplicitPhone
          ? { phone: "", user_phone: "", phoneE164: "" }
          : {}),
      ...(email ? { email, user_email: email } : {}),
    };

    tx.set(userRef, userPayload, { merge: true });
    tx.set(
      userRef.collection("profile").doc("info"),
      userPayload,
      { merge: true }
    );
    if (Object.keys(contactPayload).length > 0) {
      tx.set(contactRef, { ...contactPayload, uid, updatedAt: now }, { merge: true });
    }

    return { uid, username: finalHandle, phoneE164, emailNormalized: email };
  });

  return result;
});

/**
 * 9) ELIMINACIÓN ATÓMICA DE CUENTA (SERVER-SIDE ADMIN SDK)
 * Corrige el fallo silencioso del borrado desde cliente (`allow delete: if false` en `users/{uid}`)
 * evitando dejar cuentas fantasma en Firestore y notificando estado Tombstone a los chats.
 */
exports.deleteMyAccount = onCall({ region: "us-central1", timeoutSeconds: 120 }, async (request) => {
  if (!request.auth || !request.auth.uid) {
    throw new HttpsError("unauthenticated", "Debes iniciar sesión.");
  }
  const uid = request.auth.uid;
  const db = admin.firestore();
  const now = Date.now();

  const userRef = db.collection("users").doc(uid);
  const userSnap = await userRef.get();
  // PII desde la bóveda privada, con la raíz como respaldo (cuentas sin migrar).
  const userData = await privateContact.withContact(db, uid, userSnap.data() || {});

  // 1. Liberar @username e identity_claims
  const handle = String(userData.username || "").trim().toLowerCase();
  if (handle) {
    await db.collection("usernames").doc(handle).delete().catch(() => {});
  }
  const email = identityGovernance.normalizeEmail(userData.email || request.auth.token?.email || "");
  if (email) {
    await db.collection("identity_claims").doc(`email_${identityGovernance.sha256Hex(email)}`).delete().catch(() => {});
  }
  const phoneE164 = identityGovernance.normalizePhoneE164(userData.phoneE164 || userData.phone || "");
  if (phoneE164) {
    await db.collection("identity_claims").doc(`phone_${identityGovernance.sha256Hex(phoneE164)}`).delete().catch(() => {});
  }

  // 2. Retirar inmediatamente del directorio público
  await db.collection("user_directory").doc(uid).delete().catch(() => {});

  // 3. Marcar Tombstone en `chat_status` de sus conversaciones para que los contactos vean "Cuenta eliminada"
  try {
    const statusSnap = await db.collection("chat_status").where("participants", "array-contains", uid).get();
    if (!statusSnap.empty) {
      await commitBatchOps(
        db,
        statusSnap.docs.map((doc) => (batch) =>
          batch.set(
            doc.ref,
            {
              deletedParticipants: { [uid]: true },
              updatedAt: now,
            },
            { merge: true }
          )
        )
      );
    }
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) chat_status tombstone warning:`, err);
  }

  // 4. Eliminar llaves de acceso asociadas
  try {
    const [byOwner, byUid] = await Promise.all([
      db.collection("access_keys").where("ownerId", "==", uid).get(),
      db.collection("access_keys").where("uid", "==", uid).get(),
    ]);
    const uniqueKeyRefs = new Map();
    byOwner.docs.forEach((d) => uniqueKeyRefs.set(d.id, d.ref));
    byUid.docs.forEach((d) => uniqueKeyRefs.set(d.id, d.ref));
    if (uniqueKeyRefs.size > 0) {
      await commitBatchOps(db, [...uniqueKeyRefs.values()].map((ref) => (batch) => batch.delete(ref)));
    }
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) access_keys cleanup warning:`, err);
  }

  // 4b. Equipo: salir de los negocios donde es miembro, quitar el espejo de sus propios miembros
  //     y revocar las invitaciones `team_invites` abiertas del dueño eliminado.
  try {
    const [memberships, ownTeam, openInvites] = await Promise.all([
      userRef.collection("memberships").get(),
      userRef.collection("team").get(),
      db.collection("team_invites").where("ownerUid", "==", uid).where("status", "==", "OPEN").get(),
    ]);
    const teamOps = [
      ...memberships.docs.map((d) => (batch) => batch.delete(db.collection("users").doc(d.id).collection("team").doc(uid))),
      ...ownTeam.docs.map((d) => (batch) => batch.delete(db.collection("users").doc(d.id).collection("memberships").doc(uid))),
      ...openInvites.docs.map((d) => (batch) => batch.update(d.ref, { status: "REVOKED", revokedAt: now })),
    ];
    if (teamOps.length > 0) await commitBatchOps(db, teamOps);
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) team cleanup warning:`, err);
  }

  // 4c. Quitar las llaves de "Cambiar de cuenta" guardadas en los teléfonos (sin ellas nadie
  //     podría volver a entrar; y signInWithCustomToken no debe recrear la cuenta borrada).
  try {
    await accountSwitchApi().deleteAllForUid(uid);
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) account_switch_keys cleanup warning:`, err);
  }

  // 5. Eliminar recursivamente `users/{uid}` y todas sus subcolecciones con Admin SDK
  await db.recursiveDelete(userRef).catch((err) => {
    console.warn(`deleteMyAccount(${uid}) recursiveDelete warning:`, err);
  });

  // 6. Eliminar buzón temporal `chat_inbox/{uid}`
  await db.recursiveDelete(db.collection("chat_inbox").doc(uid)).catch(() => {});

  // 7. Eliminar usuario en Firebase Auth
  await admin.auth().deleteUser(uid).catch((err) => {
    console.warn(`deleteMyAccount(${uid}) auth delete warning:`, err);
  });

  return { deleted: true, uid };
});

/**
 * 10) RECONCILIADOR Y BARRENDERO DE CUENTAS FANTASMA (Auth <-> Firestore)
 * Soporta `dryRun: true` (auditoría sin escritura) y `dryRun: false` (limpieza + asignación de @handles).
 */
exports.reconcileUserDirectory = onCall(
  { region: "us-central1", timeoutSeconds: 300, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const data = request.data || {};
    const dryRun = data.dryRun !== false;
    const assignMissingUsernames = data.assignMissingUsernames !== false;
    const backfillAuthUsersWithoutDoc = data.backfillAuthUsersWithoutDoc === true;
    return identityGovernance.runReconcileUserDirectory(admin, {
      dryRun,
      assignMissingUsernames,
      backfillAuthUsersWithoutDoc,
    });
  }
);

/**
 * 10b) AUDITORÍA FORENSE DE SALUD DE CUENTAS (SuperAdmin - Solo lectura)
 * Cruza Firebase Auth + `users/` + `user_directory/` + `usernames/` + `admins/` + `marketplace_stores/`
 * y subcolecciones reales para diagnosticar fantasmas, UIDs truncados, duplicados y cuentas faltantes.
 */
exports.auditUsersHealth = onCall(
  { region: "us-central1", timeoutSeconds: 120, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const data = request.data || {};
    const includeSubcollectionsCheck = data.includeSubcollectionsCheck !== false;
    return identityGovernance.runAuditUsersHealth(admin, {
      includeSubcollectionsCheck,
    });
  }
);

/**
 * Helper interno reutilizable para purgar de forma segura y auditable una cuenta fantasma/duplicada.
 */
async function executeSafePurgeGhostAccount({
  adminUid,
  targetUid,
  preservePrimaryUid = "",
  deleteAuthUser = true,
  reason = "",
  forceDelete = false,
}) {
  const cleanTargetUid = String(targetUid || "").trim();
  const cleanPrimaryUid = String(preservePrimaryUid || "").trim();
  if (!cleanTargetUid) {
    throw new HttpsError("invalid-argument", "Debes especificar targetUid.");
  }
  if (cleanTargetUid === adminUid) {
    throw new HttpsError("failed-precondition", "No puedes eliminar tu propia cuenta SuperAdmin.");
  }
  if (cleanPrimaryUid && cleanPrimaryUid === cleanTargetUid) {
    throw new HttpsError("invalid-argument", "preservePrimaryUid no puede ser igual a targetUid.");
  }

  const db = admin.firestore();
  const now = Date.now();

  // Bloquear borrado de cualquier otro SuperAdmin
  const targetAdminSnap = await db.collection("admins").doc(cleanTargetUid).get();
  if (targetAdminSnap.exists) {
    throw new HttpsError(
      "failed-precondition",
      "Esta cuenta tiene privilegios SuperAdmin y está protegida contra borrado."
    );
  }

  const userRef = db.collection("users").doc(cleanTargetUid);
  const [userSnap, subcolInfo, targetPrivate] = await Promise.all([
    userRef.get(),
    identityGovernance.inspectUserSubcollections(db, cleanTargetUid),
    privateContact.readPrivate(db, cleanTargetUid),
  ]);
  // PII desde la bóveda privada, con la raíz como respaldo (cuentas sin migrar).
  const userData = privateContact.overlayContact(userSnap.data() || {}, targetPrivate);

  // Guardia de seguridad: impedir borrado accidental de cuentas con datos de negocio sin confirmación explícita
  if (subcolInfo.hasBusinessData && !forceDelete) {
    throw new HttpsError(
      "failed-precondition",
      `La cuenta ${cleanTargetUid} contiene datos de negocio (${subcolInfo.businessCollections.join(", ")}). ` +
        "Confirma explícitamente con forceDelete=true o usa Fusión Controlada."
    );
  }

  // 1. Liberar @username solo si pertenece a targetUid
  const handle = String(userData.username || "").trim().toLowerCase().replace(/^@+/, "");
  if (handle) {
    const hRef = db.collection("usernames").doc(handle);
    const hSnap = await hRef.get().catch(() => null);
    if (hSnap && hSnap.exists && hSnap.data()?.uid === cleanTargetUid) {
      await hRef.delete().catch(() => {});
    }
  }

  // 2. Liberar o reasignar identity_claims preservando la cuenta principal real
  const email = identityGovernance.normalizeEmail(userData.email || userData.user_email || "");
  if (email) {
    const emailClaimRef = db.collection("identity_claims").doc(`email_${identityGovernance.sha256Hex(email)}`);
    const claimSnap = await emailClaimRef.get().catch(() => null);
    if (claimSnap && claimSnap.exists && claimSnap.data()?.uid === cleanTargetUid) {
      if (cleanPrimaryUid) {
        await emailClaimRef.set(
          { uid: cleanPrimaryUid, type: "EMAIL", updatedAt: now },
          { merge: true }
        );
      } else {
        await emailClaimRef.delete().catch(() => {});
      }
    }
  }

  const phoneE164 = identityGovernance.normalizePhoneE164(
    userData.phoneE164 || userData.phone || userData.user_phone || ""
  );
  if (phoneE164) {
    const phoneClaimRef = db.collection("identity_claims").doc(`phone_${identityGovernance.sha256Hex(phoneE164)}`);
    const claimSnap = await phoneClaimRef.get().catch(() => null);
    if (claimSnap && claimSnap.exists && claimSnap.data()?.uid === cleanTargetUid) {
      if (cleanPrimaryUid) {
        await phoneClaimRef.set(
          { uid: cleanPrimaryUid, type: "PHONE_E164", updatedAt: now },
          { merge: true }
        );
      } else {
        await phoneClaimRef.delete().catch(() => {});
      }
    }
  }

  // 3. Retirar de user_directory
  await db.collection("user_directory").doc(cleanTargetUid).delete().catch(() => {});

  // 4. Retirar tiendas huérfanas de marketplace_stores pertenecientes a targetUid
  try {
    const [byOwnerUid, byUserId] = await Promise.all([
      db.collection("marketplace_stores").where("ownerUid", "==", cleanTargetUid).get(),
      db.collection("marketplace_stores").where("userId", "==", cleanTargetUid).get(),
    ]);
    const storeRefs = new Map();
    [...byOwnerUid.docs, ...byUserId.docs].forEach((d) => storeRefs.set(d.id, d.ref));
    if (storeRefs.size > 0) {
      const batch = db.batch();
      storeRefs.forEach((ref) => batch.delete(ref));
      await batch.commit();
    }
  } catch (err) {
    console.warn(`executeSafePurgeGhostAccount(${cleanTargetUid}) marketplace_stores cleanup:`, err?.message || err);
  }

  // 5. Propagar Tombstone / Merged en chat_status para la App Android
  try {
    const statusSnap = await db
      .collection("chat_status")
      .where("participants", "array-contains", cleanTargetUid)
      .get();
    if (!statusSnap.empty) {
      const batch = db.batch();
      statusSnap.docs.forEach((doc) => {
        const patch = {
          deletedParticipants: { [cleanTargetUid]: true },
          updatedAt: now,
        };
        if (cleanPrimaryUid) {
          patch.mergedParticipants = { [cleanTargetUid]: cleanPrimaryUid };
        }
        batch.set(doc.ref, patch, { merge: true });
      });
      await batch.commit();
    }
  } catch (err) {
    console.warn(`executeSafePurgeGhostAccount(${cleanTargetUid}) chat_status warning:`, err?.message || err);
  }

  // 6. Limpiar llaves de acceso asociadas
  try {
    const [byOwner, byOwnerUid, byUid] = await Promise.all([
      db.collection("access_keys").where("ownerId", "==", cleanTargetUid).get(),
      db.collection("access_keys").where("ownerUid", "==", cleanTargetUid).get(),
      db.collection("access_keys").where("uid", "==", cleanTargetUid).get(),
    ]);
    const keyRefs = new Map();
    [...byOwner.docs, ...byOwnerUid.docs, ...byUid.docs].forEach((d) => keyRefs.set(d.id, d.ref));
    if (keyRefs.size > 0) {
      const batch = db.batch();
      keyRefs.forEach((ref) => batch.delete(ref));
      await batch.commit();
    }
  } catch (err) {
    console.warn(`executeSafePurgeGhostAccount(${cleanTargetUid}) access_keys cleanup:`, err?.message || err);
  }

  // 7. Limpieza recursiva de users/{targetUid} y chat_inbox/{targetUid}
  await db.recursiveDelete(userRef).catch((err) => {
    console.warn(`executeSafePurgeGhostAccount(${cleanTargetUid}) recursiveDelete warning:`, err?.message || err);
  });
  await db.recursiveDelete(db.collection("chat_inbox").doc(cleanTargetUid)).catch(() => {});

  // 8. Eliminar usuario en Firebase Auth si corresponde
  let authDeleted = false;
  if (deleteAuthUser !== false) {
    try {
      await admin.auth().deleteUser(cleanTargetUid);
      authDeleted = true;
    } catch (err) {
      if (err?.code !== "auth/user-not-found") {
        console.warn(`executeSafePurgeGhostAccount(${cleanTargetUid}) auth delete warning:`, err?.message || err);
      }
    }
  }

  // 9. Garantizar salud de la cuenta primaria si se vinculó una
  if (cleanPrimaryUid) {
    const primarySnap = await db.collection("users").doc(cleanPrimaryUid).get().catch(() => null);
    if (primarySnap && primarySnap.exists) {
      const pData = await privateContact.withContact(db, cleanPrimaryUid, primarySnap.data() || {});
      const pEmail = identityGovernance.normalizeEmail(pData.email || pData.user_email || "");
      const pPhone = identityGovernance.normalizePhoneE164(pData.phoneE164 || pData.phone || pData.user_phone || "");
      const claimWrites = [];
      if (pEmail) {
        claimWrites.push(
          db.collection("identity_claims").doc(`email_${identityGovernance.sha256Hex(pEmail)}`).set(
            { uid: cleanPrimaryUid, type: "EMAIL", updatedAt: now },
            { merge: true }
          )
        );
      }
      if (pPhone) {
        claimWrites.push(
          db.collection("identity_claims").doc(`phone_${identityGovernance.sha256Hex(pPhone)}`).set(
            { uid: cleanPrimaryUid, type: "PHONE_E164", updatedAt: now },
            { merge: true }
          )
        );
      }
      if (claimWrites.length > 0) await Promise.all(claimWrites).catch(() => {});
    }
  }

  // 10. Registrar auditoría inmutable en admin_audit_logs
  const auditRef = db.collection("admin_audit_logs").doc();
  await auditRef
    .set({
      action: "PURGE_GHOST_ACCOUNT",
      actorAdminUid: adminUid,
      targetUid: cleanTargetUid,
      preservePrimaryUid: cleanPrimaryUid || null,
      deleteAuthUser: deleteAuthUser !== false,
      authDeleted,
      forceDelete: Boolean(forceDelete),
      reason: String(reason || "").trim().slice(0, 400),
      deletedSnapshotSummary: {
        displayName: userData.name || userData.user_full_name || userData.displayName || "",
        email: email || "",
        phone: phoneE164 || "",
        username: handle || "",
        accountStatus: userData.accountStatus || "LEGACY",
        subcollections: subcolInfo.subcollections,
      },
      timestamp: now,
    })
    .catch(() => {});

  return {
    purged: true,
    targetUid: cleanTargetUid,
    preservePrimaryUid: cleanPrimaryUid || null,
    authDeleted,
    cleanedSubcollections: subcolInfo.subcollections,
    auditLogId: auditRef.id,
  };
}

/**
 * 11) FUSIÓN CONTROLADA DE CUENTAS DUPLICADAS (SuperAdmin)
 * Transfiere datos faltantes y claims a `targetUid`, propaga `mergedParticipants` en chats
 * y opcionalmente purga el documento residual `users/{sourceUid}` para mantener limpia la BD.
 */
exports.mergeDuplicateAccount = onCall({ region: "us-central1", timeoutSeconds: 120 }, async (request) => {
  await assertSuperAdmin(request);
  const {
    sourceUid,
    targetUid,
    purgeSourceAfterMerge = false,
    deleteSourceAuth = false,
    reason = "",
  } = request.data || {};
  if (!sourceUid || !targetUid || sourceUid === targetUid) {
    throw new HttpsError("invalid-argument", "Debes especificar sourceUid y targetUid distintos.");
  }

  const db = admin.firestore();
  const now = Date.now();
  const [sourceAdminSnap, sourceSnap, targetSnap] = await Promise.all([
    db.collection("admins").doc(sourceUid).get(),
    db.collection("users").doc(sourceUid).get(),
    db.collection("users").doc(targetUid).get(),
  ]);

  if (sourceAdminSnap.exists) {
    throw new HttpsError("failed-precondition", "No puedes fusionar/deshabilitar una cuenta SuperAdmin.");
  }
  if (!targetSnap.exists) {
    throw new HttpsError("not-found", "La cuenta destino (targetUid) no existe.");
  }

  // PII desde la bóveda privada (users/{uid}/private/contact), con la raíz como respaldo.
  const [sourceData, targetData] = await Promise.all([
    privateContact.withContact(db, sourceUid, sourceSnap.data() || {}),
    privateContact.withContact(db, targetUid, targetSnap.data() || {}),
  ]);
  const backfilledFields = [];

  // Backfill no destructivo de campos útiles que falten en la cuenta destino
  const targetPatch = {};
  const sPhone = identityGovernance.normalizePhoneE164(
    sourceData.phoneE164 || sourceData.phone || sourceData.user_phone || ""
  );
  const tPhone = identityGovernance.normalizePhoneE164(
    targetData.phoneE164 || targetData.phone || targetData.user_phone || ""
  );
  if (sPhone && !tPhone) {
    targetPatch.phone = sPhone;
    targetPatch.user_phone = sPhone;
    targetPatch.phoneE164 = sPhone;
    backfilledFields.push("phone");
  }
  const sPhoto = String(sourceData.photoUrl || sourceData.user_photo_url || "").trim();
  const tPhoto = String(targetData.photoUrl || targetData.user_photo_url || "").trim();
  if (sPhoto && !tPhoto) {
    targetPatch.photoUrl = sPhoto;
    targetPatch.user_photo_url = sPhoto;
    backfilledFields.push("photoUrl");
  }
  const sDni = String(sourceData.dni || sourceData.user_dni || "").trim();
  const tDni = String(targetData.dni || targetData.user_dni || "").trim();
  if (sDni && !tDni) {
    targetPatch.dni = sDni;
    targetPatch.user_dni = sDni;
    backfilledFields.push("dni");
  }
  const sAddress = String(sourceData.address || sourceData.user_address || "").trim();
  const tAddress = String(targetData.address || targetData.user_address || "").trim();
  if (sAddress && !tAddress) {
    targetPatch.address = sAddress;
    targetPatch.user_address = sAddress;
    backfilledFields.push("address");
  }

  if (Object.keys(targetPatch).length > 0) {
    // La PII va a la bóveda privada; al documento público solo lo que no es PII (foto).
    const piiPatch = {};
    const publicPatch = {};
    for (const [k, v] of Object.entries(targetPatch)) {
      if (privateContact.PII_FIELDS.includes(k)) piiPatch[k] = v;
      else publicPatch[k] = v;
    }
    const writes = [];
    if (Object.keys(piiPatch).length > 0) {
      writes.push(privateContact.contactRef(db, targetUid).set({ ...piiPatch, uid: targetUid, updatedAt: now }, { merge: true }));
    }
    if (Object.keys(publicPatch).length > 0) {
      publicPatch.updatedAt = now;
      writes.push(db.collection("users").doc(targetUid).set(publicPatch, { merge: true }));
      writes.push(db.collection("users").doc(targetUid).collection("profile").doc("info").set(publicPatch, { merge: true }));
    }
    await Promise.all(writes);
  }

  // Liberar handle de origen solo si pertenece a sourceUid
  const sourceHandle = String(sourceData.username || "").trim().toLowerCase().replace(/^@+/, "");
  if (sourceHandle) {
    const hRef = db.collection("usernames").doc(sourceHandle);
    const hSnap = await hRef.get().catch(() => null);
    if (hSnap && hSnap.exists && hSnap.data()?.uid === sourceUid) {
      await hRef.delete().catch(() => {});
    }
  }

  // Reasignar identity_claims de email/teléfono al targetUid
  const sEmail = identityGovernance.normalizeEmail(sourceData.email || sourceData.user_email || "");
  if (sEmail) {
    await db
      .collection("identity_claims")
      .doc(`email_${identityGovernance.sha256Hex(sEmail)}`)
      .set({ uid: targetUid, type: "EMAIL", updatedAt: now }, { merge: true })
      .catch(() => {});
  }
  if (sPhone) {
    await db
      .collection("identity_claims")
      .doc(`phone_${identityGovernance.sha256Hex(sPhone)}`)
      .set({ uid: targetUid, type: "PHONE_E164", updatedAt: now }, { merge: true })
      .catch(() => {});
  }

  await db.collection("user_directory").doc(sourceUid).delete().catch(() => {});

  // Propagar estado MERGED a los chat_status existentes de sourceUid
  const statusSnap = await db.collection("chat_status").where("participants", "array-contains", sourceUid).get();
  if (!statusSnap.empty) {
    const batch = db.batch();
    statusSnap.docs.forEach((doc) => {
      batch.set(
        doc.ref,
        {
          mergedParticipants: { [sourceUid]: targetUid },
          updatedAt: now,
        },
        { merge: true }
      );
    });
    await batch.commit();
  }

  if (purgeSourceAfterMerge) {
    await db.recursiveDelete(db.collection("users").doc(sourceUid)).catch(() => {});
    await db.recursiveDelete(db.collection("chat_inbox").doc(sourceUid)).catch(() => {});
    if (deleteSourceAuth) {
      await admin.auth().deleteUser(sourceUid).catch(() => {});
    } else {
      await admin.auth().updateUser(sourceUid, { disabled: true }).catch(() => {});
    }
  } else {
    await db.collection("users").doc(sourceUid).set(
      {
        accountStatus: "MERGED",
        mergedIntoUid: targetUid,
        mergedAt: now,
        allowDirectorySearch: false,
        updatedAt: now,
      },
      { merge: true }
    );
    await admin.auth().updateUser(sourceUid, { disabled: true }).catch(() => {});
  }

  const auditRef = db.collection("admin_audit_logs").doc();
  await auditRef
    .set({
      action: "MERGE_DUPLICATE_ACCOUNT",
      actorAdminUid: request.auth.uid,
      sourceUid,
      targetUid,
      purgeSourceAfterMerge: Boolean(purgeSourceAfterMerge),
      deleteSourceAuth: Boolean(deleteSourceAuth),
      backfilledFields,
      reason: String(reason || "").trim().slice(0, 400),
      timestamp: now,
    })
    .catch(() => {});

  return {
    merged: true,
    sourceUid,
    targetUid,
    purgedSource: Boolean(purgeSourceAfterMerge),
    backfilledFields,
    auditLogId: auditRef.id,
  };
});

/**
 * 11b) ELIMINACIÓN SEGURA DE CUENTAS FANTASMA / DUPLICADAS (SuperAdmin)
 * Purga atómicamente una cuenta fantasma sin afectar a la cuenta real vinculada y dejando log de auditoría.
 */
exports.adminPurgeGhostAccount = onCall(
  { region: "us-central1", timeoutSeconds: 120 },
  async (request) => {
    await assertSuperAdmin(request);
    const data = request.data || {};
    return executeSafePurgeGhostAccount({
      adminUid: request.auth.uid,
      targetUid: data.targetUid,
      preservePrimaryUid: data.preservePrimaryUid || data.preserveEmailClaimForUid || "",
      deleteAuthUser: data.deleteAuthUser !== false,
      reason: data.reason || "",
      forceDelete: data.forceDelete === true,
    });
  }
);

/**
 * 11c) LIMPIEZA EN LOTE DE CUENTAS FANTASMA SEGURAS (SuperAdmin)
 * Solo permite eliminar cuentas sin datos de negocio (`forceDelete` siempre falso en lote).
 */
exports.adminBatchPurgeGhosts = onCall(
  { region: "us-central1", timeoutSeconds: 300, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const data = request.data || {};
    const items = Array.isArray(data.items) ? data.items : [];
    if (items.length === 0) {
      throw new HttpsError("invalid-argument", "Debes enviar al menos un elemento en items.");
    }
    if (items.length > 25) {
      throw new HttpsError("invalid-argument", "Máximo 25 cuentas por lote.");
    }

    const deleteAuthUser = data.deleteAuthUser !== false;
    const reason = String(data.reason || "Limpieza en lote desde Panel Web").trim();
    const results = [];

    for (const entry of items) {
      const targetUid = typeof entry === "string" ? entry : entry?.targetUid;
      const preservePrimaryUid = typeof entry === "object" ? entry?.preservePrimaryUid || "" : "";
      try {
        const res = await executeSafePurgeGhostAccount({
          adminUid: request.auth.uid,
          targetUid,
          preservePrimaryUid,
          deleteAuthUser,
          reason,
          forceDelete: false,
        });
        results.push({ ok: true, ...res });
      } catch (err) {
        results.push({
          ok: false,
          targetUid: String(targetUid || ""),
          error: err?.message || String(err),
        });
      }
    }

    return {
      totalRequested: items.length,
      purgedCount: results.filter((r) => r.ok).length,
      failedCount: results.filter((r) => !r.ok).length,
      results,
    };
  }
);

/**
 * 11d) REPARACIÓN / SINCRONIZACIÓN INDIVIDUAL DE CUENTA REAL (SuperAdmin)
 * Asigna @username faltante, recalcula rol canónico y sincroniza `user_directory` + `identity_claims`.
 */
exports.adminRepairUserAccount = onCall(
  { region: "us-central1", timeoutSeconds: 60 },
  async (request) => {
    await assertSuperAdmin(request);
    const targetUid = String(request.data?.targetUid || "").trim();
    if (!targetUid) {
      throw new HttpsError("invalid-argument", "Debes especificar targetUid.");
    }

    const db = admin.firestore();
    const now = Date.now();

    let authUser = null;
    try {
      authUser = await admin.auth().getUser(targetUid);
    } catch (_err) {
      throw new HttpsError(
        "failed-precondition",
        "La cuenta no existe en Firebase Authentication. No se puede sincronizar como cuenta activa."
      );
    }

    const providers = (authUser.providerData || []).map((p) => p.providerId).filter(Boolean);
    if (providers.length === 0) {
      throw new HttpsError("failed-precondition", "Una cuenta anónima no puede repararse en el directorio.");
    }
    if (authUser.disabled) {
      throw new HttpsError("failed-precondition", "La cuenta está deshabilitada en Firebase Auth.");
    }

    const userRef = db.collection("users").doc(targetUid);
    const userSnap = await userRef.get();
    // PII desde la bóveda privada, con la raíz como respaldo (cuentas sin migrar).
    const userData = await privateContact.withContact(db, targetUid, userSnap.data() || {});

    const email = identityGovernance.normalizeEmail(userData.email || userData.user_email || authUser.email || "");
    const rawName = identityGovernance.resolveCanonicalUserName(userData, authUser);
    const displayName = !identityGovernance.isPlaceholderName(rawName)
      ? rawName
      : email
        ? email.split("@")[0]
        : "";
    if (!displayName || identityGovernance.isPlaceholderName(displayName)) {
      throw new HttpsError("failed-precondition", "La cuenta no tiene un nombre válido para publicar.");
    }

    let handle = String(userData.username || "").trim().toLowerCase().replace(/^@+/, "");
    if (!handle) {
      const usernamesSnap = await db.collection("usernames").get();
      const taken = new Set(usernamesSnap.docs.map((d) => d.id));
      const base = identityGovernance.generateBaseUsername(displayName, email, targetUid);
      handle = identityGovernance.resolveUniqueHandleInSet(base, taken, targetUid);
      await db.collection("usernames").doc(handle).set(
        { uid: targetUid, handle, createdAt: now, updatedAt: now },
        { merge: true }
      );
    }

    const phoneE164 = identityGovernance.normalizePhoneE164(
      userData.phoneE164 || userData.phone || userData.user_phone || authUser.phoneNumber || ""
    );
    const photoUrl = String(
      userData.photoUrl || userData.user_photo_url || authUser.photoURL || ""
    ).trim();

    const patch = {
      uid: targetUid,
      ...identityGovernance.buildCanonicalNamePatch(displayName),
      username: handle,
      accountStatus: "ACTIVE",
      allowDirectorySearch: userData.allowDirectorySearch !== false,
      ...(photoUrl ? { photoUrl, user_photo_url: photoUrl } : {}),
      updatedAt: now,
    };
    // Correo y teléfono a la bóveda privada, nunca al documento público.
    const contactPatch = {
      ...(email ? { email, user_email: email } : {}),
      ...(phoneE164 ? { phone: phoneE164, user_phone: phoneE164, phoneE164 } : {}),
    };

    await Promise.all([
      userRef.set(patch, { merge: true }),
      userRef.collection("profile").doc("info").set(patch, { merge: true }),
      Object.keys(contactPatch).length > 0
        ? privateContact.contactRef(db, targetUid).set({ ...contactPatch, uid: targetUid, updatedAt: now }, { merge: true })
        : Promise.resolve(),
      email
        ? db
            .collection("identity_claims")
            .doc(`email_${identityGovernance.sha256Hex(email)}`)
            .set({ uid: targetUid, type: "EMAIL", updatedAt: now }, { merge: true })
        : Promise.resolve(),
      phoneE164
        ? db
            .collection("identity_claims")
            .doc(`phone_${identityGovernance.sha256Hex(phoneE164)}`)
            .set({ uid: targetUid, type: "PHONE_E164", updatedAt: now }, { merge: true })
        : Promise.resolve(),
    ]);

    const roleResult = await roleGovernance.recomputeAndPersistUserRole(db, targetUid).catch(() => null);

    const auditRef = db.collection("admin_audit_logs").doc();
    await auditRef
      .set({
        action: "REPAIR_USER_ACCOUNT",
        actorAdminUid: request.auth.uid,
        targetUid,
        username: handle,
        roleLabel: roleResult?.roleLabel || userData.businessTitle || "Comprador",
        timestamp: now,
      })
      .catch(() => {});

    return {
      repaired: true,
      targetUid,
      username: handle,
      roleLabel: roleResult?.roleLabel || userData.businessTitle || "Comprador",
      syncedToDirectory: userData.allowDirectorySearch !== false,
      auditLogId: auditRef.id,
    };
  }
);

/**
 * 12) GOBERNANZA AUTOMÁTICA DE ROLES AL CONFIGURAR / ELIMINAR NEGOCIOS
 * Cada vez que un usuario guarda o elimina `users/{uid}/settings/{docId}` (PRODUCTS, HOTEL, LOANS),
 * se recalcula su rol canónico de forma autoritativa y se sincroniza a `users/{uid}`, `profile/info`
 * y (vía `syncUserDirectoryOnWrite`) a `user_directory/{uid}`.
 */
exports.onBusinessSettingsWritten = onDocumentWritten(
  {
    document: "users/{uid}/settings/{docId}",
    region: "us-central1",
  },
  async (event) => {
    const uid = event.params.uid;
    const docId = String(event.params.docId || "").trim().toUpperCase();
    if (!uid || docId === "BUSINESS") return;
    if (!roleGovernance.VALID_BUSINESS_TYPES.has(docId)) return;

    try {
      const db = admin.firestore();
      if (
        docId === "HOTEL" &&
        hotelRoomTypesIndex.roomTypesChanged(event.data?.before?.data() || null, event.data?.after?.data() || null)
      ) {
        try {
          await hotelRoomTypesIndex.syncHotelRoomTypes(db, uid);
        } catch (err) {
          console.error(`hotelRoomTypes sync ${uid}/settings/HOTEL:`, err?.message || err);
        }
      }
      await Promise.all([
        roleGovernance.recomputeAndPersistUserRole(db, uid),
        marketplaceIndex.syncMarketplaceStoreFromSettings(
          db,
          uid,
          docId,
          event.data?.after?.data() || null
        ),
      ]);

      // Si cambió publicación/moderación, refrescar también el enlace de tienda de los colaboradores de este negocio
      const [byOwnerId, byOwnerUid] = await Promise.all([
        db.collection("access_keys").where("ownerId", "==", uid).get(),
        db.collection("access_keys").where("ownerUid", "==", uid).get(),
      ]);
      const collabUids = new Set();
      const allKeyDocs = [...byOwnerId.docs, ...byOwnerUid.docs];
      for (const kDoc of allKeyDocs) {
        const kData = kDoc.data() || {};
        const kUid = String(kData.uid || "").trim();
        if (kUid && kUid !== uid) collabUids.add(kUid);
        const kEmail = identityGovernance.normalizeEmail(kData.email || "");
        if (kEmail) {
          // El correo ya no vive en users/{uid}: se resuelve con Firebase Auth (y la raíz de respaldo).
          const uidsByEmail = await privateContact.findUidsByEmail(db, kEmail, { auth: admin.auth(), limit: 3 });
          uidsByEmail.forEach((id) => {
            if (id !== uid) collabUids.add(id);
          });
        }
      }
      for (const cUid of collabUids) {
        await roleGovernance.recomputeAndPersistUserRole(db, cUid).catch(() => {});
      }
    } catch (err) {
      console.error(`onBusinessSettingsWritten(${uid}/${docId}) error:`, err);
    }
  }
);

/**
 * 13) GOBERNANZA AUTOMÁTICA DE ROLES AL INVITAR O REVOCAR COLABORADORES
 * Si el usuario afectado no es `BUSINESS_OWNER`, actualiza automáticamente entre `COLLABORATOR` y `BUYER`.
 */
exports.onAccessKeyWritten = onDocumentWritten(
  {
    document: "access_keys/{keyId}",
    region: "us-central1",
  },
  async (event) => {
    const before = event.data?.before?.data() || null;
    const after = event.data?.after?.data() || null;
    const targetData = after || before;
    if (!targetData) return;

    const db = admin.firestore();
    const candidateUids = new Set();

    const directUid = String(targetData.uid || "").trim();
    if (directUid) candidateUids.add(directUid);

    const email = identityGovernance.normalizeEmail(targetData.email || "");
    if (email) {
      try {
        const uidsByEmail = await privateContact.findUidsByEmail(db, email, { auth: admin.auth(), limit: 5 });
        uidsByEmail.forEach((id) => candidateUids.add(id));
      } catch (_err) {}
    }

    for (const targetUid of candidateUids) {
      try {
        await roleGovernance.recomputeAndPersistUserRole(db, targetUid);
      } catch (err) {
        console.error(`onAccessKeyWritten(${targetUid}) error:`, err);
      }
    }
  }
);

/**
 * 14) CONTACTO AUTORIZADO CON PRIVACIDAD POR CAPAS (Server-Side)
 * - Si el usuario destino tiene tienda publicada: devuelve únicamente contacto COMERCIAL
 *   (teléfono y dirección de la tienda, NUNCA su correo personal de inicio de sesión).
 * - Si el solicitante es amigo confirmado Y el usuario destino habilitó `shareContactWithFriends`:
 *   autoriza también su contacto personal de amigo.
 * - En cualquier otro caso: devuelve `{ authorized: false, contactType: "PRIVATE" }`.
 */
exports.getAuthorizedUserContact = onCall(
  { region: "us-central1" },
  async (request) => {
    const callerUid = request.auth?.uid;
    if (!callerUid) {
      throw new HttpsError("unauthenticated", "Debes iniciar sesión para ver contactos.");
    }
    if (request.auth.token?.firebase?.sign_in_provider === "anonymous") {
      throw new HttpsError("permission-denied", "Crea una cuenta o inicia sesión para ver contactos.");
    }
    if (isRateLimited(`contact:${callerUid}`)) {
      throw new HttpsError("resource-exhausted", "Demasiadas consultas seguidas. Espera un momento.");
    }
    const targetUid = String(request.data?.targetUid || "").trim();
    if (!targetUid) {
      throw new HttpsError("invalid-argument", "targetUid es obligatorio.");
    }

    const db = admin.firestore();
    const [
      targetUserSnap,
      targetProfileSnap,
      settingsSnap,
      callerFriendSnap,
      targetFriendSnap,
      blockedByTargetSnap,
      targetPrivate,
    ] = await Promise.all([
      db.collection("users").doc(targetUid).get(),
      db.collection("users").doc(targetUid).collection("profile").doc("info").get(),
      db.collection("users").doc(targetUid).collection("settings").get(),
      db.collection("users").doc(callerUid).collection("friends").doc(targetUid).get(),
      db.collection("users").doc(targetUid).collection("friends").doc(callerUid).get(),
      db.collection("users").doc(targetUid).collection("blocked_users").doc(callerUid).get(),
      privateContact.readPrivate(db, targetUid),
    ]);

    const mainData = targetUserSnap.exists ? targetUserSnap.data() || {} : {};
    const profileData = targetProfileSnap.exists ? targetProfileSnap.data() || {} : {};
    // PII: primero users/{uid}/private/contact; profile/info y la raíz solo como respaldo.
    const contact = privateContact.mergeContact(targetPrivate, profileData, mainData);

    const personalEmail = String(contact.email || contact.user_email || "").trim();
    const personalPhone = String(contact.phone || contact.phoneE164 || contact.user_phone || "").trim();
    const shareContactWithFriends = Boolean(
      profileData.shareContactWithFriends !== undefined
        ? profileData.shareContactWithFriends
        : mainData.shareContactWithFriends
    );

    const isSelf = callerUid === targetUid;
    const isBlocked = !isSelf && blockedByTargetSnap.exists;
    if (isBlocked) {
      return {
        authorized: false,
        contactType: "PRIVATE",
        businessType: "",
        businessName: "",
        businessPhone: "",
        businessAddress: "",
        personalEmail: "",
        personalPhone: "",
        isFriend: false,
      };
    }
    // Amistad mutua confirmada en ambos lados.
    const isFriend = !isSelf && callerFriendSnap.exists && targetFriendSnap.exists;
    const canViewPersonal = isSelf || (isFriend && shareContactWithFriends);

    // Buscar tienda publicada y no suspendida para contacto comercial
    const publishedStores = roleGovernance
      .extractOwnedBusinessesFromSettingsDocs(settingsSnap.docs)
      .filter((b) => b.isOnline && !b.isBanned);

    let commercialStore = null;
    if (publishedStores.length > 0) {
      const preferredType = String(mainData.primaryBusinessType || "").trim().toUpperCase();
      const chosen =
        publishedStores.find((b) => b.businessType === preferredType) || publishedStores[0];
      const matchingDoc = settingsSnap.docs.find(
        (d) => String(d.id || "").trim().toUpperCase() === chosen.businessType
      );
      const sData = matchingDoc ? matchingDoc.data() || {} : {};
      commercialStore = {
        businessType: chosen.businessType,
        businessName: chosen.name,
        phone: String(sData.business_phone || "").trim(),
        address: String(sData.business_address || "").trim(),
      };
    }

    if (commercialStore && (commercialStore.phone || commercialStore.address || canViewPersonal)) {
      return {
        authorized: true,
        contactType: canViewPersonal ? "BUSINESS_AND_FRIEND" : "BUSINESS",
        businessType: commercialStore.businessType,
        businessName: commercialStore.businessName,
        businessPhone: commercialStore.phone,
        businessAddress: commercialStore.address,
        personalEmail: canViewPersonal ? personalEmail : "",
        personalPhone: canViewPersonal ? personalPhone : "",
        isFriend,
      };
    }

    if (canViewPersonal) {
      return {
        authorized: true,
        contactType: isSelf ? "SELF" : "FRIEND",
        businessType: "",
        businessName: "",
        businessPhone: "",
        businessAddress: "",
        personalEmail,
        personalPhone,
        isFriend,
      };
    }

    return {
      authorized: false,
      contactType: "PRIVATE",
      businessType: commercialStore?.businessType || "",
      businessName: commercialStore?.businessName || "",
      businessPhone: "",
      businessAddress: "",
      personalEmail: "",
      personalPhone: "",
      isFriend,
    };
  }
);

/**
 * 15) BACKFILL DEL ÍNDICE DEL MERCADO (`marketplace_stores`) - Solo SuperAdmin
 */
exports.backfillMarketplaceStores = onCall(
  { region: "us-central1", timeoutSeconds: 120 },
  async (request) => {
    await assertSuperAdmin(request);
    const db = admin.firestore();
    return marketplaceIndex.backfillMarketplaceStores(db);
  }
);

/**
 * 15b) ÍNDICE DE PRODUCTOS DEL MERCADO (`marketplace_products`) Y ESTRELLAS
 * Mantiene una copia liviana de los productos publicables para que el Mercado no lea el inventario
 * de todas las tiendas en cada apertura. Ver functions/marketplaceProducts.js.
 */
function onMarketplaceProductWritten(collection) {
  return onDocumentWritten(
    { document: `users/{uid}/${collection}/{productId}`, region: "us-central1" },
    async (event) => {
      const { uid, productId } = event.params;
      try {
        await marketplaceProducts.syncMarketplaceProduct(
          admin.firestore(),
          uid,
          collection,
          productId,
          event.data?.before?.data() || null,
          event.data?.after?.data() || null
        );
      } catch (err) {
        console.error(`marketplaceProducts sync ${uid}/${collection}/${productId}:`, err?.message || err);
      }
    }
  );
}

exports.onMarketplaceInventoryWritten = onMarketplaceProductWritten("inventory");

/**
 * Hospedajes: cada cambio relevante de una habitación recalcula los tipos publicados del dueño
 * (un ítem por tipo, ver functions/hotelRoomTypesIndex.js) y retira las entradas por habitación suelta.
 */
exports.onMarketplaceHotelRoomWritten = onDocumentWritten(
  { document: "users/{uid}/hotel_rooms/{productId}", region: "us-central1" },
  async (event) => {
    const { uid, productId } = event.params;
    const before = event.data?.before?.data() || null;
    const after = event.data?.after?.data() || null;
    try {
      if (!hotelRoomTypesIndex.roomChangeAffectsTypes(before, after)) return;
      await hotelRoomTypesIndex.syncHotelRoomTypes(admin.firestore(), uid);
    } catch (err) {
      console.error(`hotelRoomTypes sync ${uid}/hotel_rooms/${productId}:`, err?.message || err);
    }
  }
);
exports.onMarketplaceLegacyProductWritten = onMarketplaceProductWritten("products");

exports.onStoreReviewWritten = onDocumentWritten(
  { document: "users/{uid}/reviews/{reviewId}", region: "us-central1" },
  async (event) => {
    try {
      await marketplaceProducts.refreshStoreRating(admin.firestore(), event.params.uid);
    } catch (err) {
      console.error(`refreshStoreRating ${event.params.uid}:`, err?.message || err);
    }
  }
);

exports.onProductReviewWritten = onDocumentWritten(
  { document: "users/{uid}/{collection}/{productId}/reviews/{reviewId}", region: "us-central1" },
  async (event) => {
    const { uid, collection, productId } = event.params;
    if (!marketplaceProducts.PRODUCT_COLLECTIONS.has(collection)) return;
    try {
      await marketplaceProducts.refreshProductRating(admin.firestore(), uid, collection, productId);
    } catch (err) {
      console.error(`refreshProductRating ${uid}/${collection}/${productId}:`, err?.message || err);
    }
  }
);

/** Solo SuperAdmin. Llenar el índice una vez después de desplegar (o usar tools/backfill-marketplace-products.js). */
exports.backfillMarketplaceProducts = onCall(
  { region: "us-central1", timeoutSeconds: 540, memory: "1GiB" },
  async (request) => {
    await assertSuperAdmin(request);
    return marketplaceProducts.backfillMarketplaceProducts(admin.firestore(), {
      dryRun: Boolean(request.data?.dryRun),
    });
  }
);

/**
 * 15c) SINCRONIZACIÓN POR CAMBIOS DEL NEGOCIO (ver functions/businessSync.js)
 * Sella `syncServerAt` en lo que escriben versiones viejas, el escritorio o el panel, y registra los borrados.
 * Sale enseguida para las subcolecciones que no son del negocio (chats, reseñas, etc.).
 */
exports.onBusinessDocWritten = onDocumentWritten(
  { document: "users/{uid}/{collection}/{docId}", region: "us-central1", retry: true },
  async (event) => {
    const { uid, collection, docId } = event.params;
    if (!businessSync.SYNC_COLLECTIONS.has(collection)) return;
    try {
      await businessSync.handleBusinessDocWrite(admin.firestore(), admin.firestore.FieldValue, {
        uid,
        collection,
        docId,
        before: event.data?.before?.data() || null,
        after: event.data?.after?.data() || null,
      });
    } catch (err) {
      console.error(`businessSync ${uid}/${collection}/${docId}:`, err?.message || err);
      throw err; // Reintento automático: un borrado sin registrar no llegaría a los otros teléfonos.
    }
  }
);

exports.purgeSyncDeletionLogs = onSchedule(
  { schedule: "every day 04:30", timeZone: "America/Lima", region: "us-central1" },
  async () => {
    const result = await businessSync.purgeOldDeletionLogs(admin.firestore(), admin.firestore.Timestamp);
    if (result.deleted > 0) console.log(`sync_deletions: ${result.deleted} registros viejos borrados`);
  }
);

/**
 * Tasas de cambio (base USD) para la conversión de precios del Mercado Global.
 * Una consulta diaria a ExchangeRate-API, guardada en app_config/exchange_rates.
 */
exports.refreshExchangeRates = onSchedule(
  { schedule: "every day 01:15", timeZone: "UTC", region: "us-central1", timeoutSeconds: 60, retryCount: 2 },
  async () => {
    const result = await exchangeRates.refreshExchangeRates(admin.firestore(), admin.firestore.FieldValue);
    console.log(`exchange_rates: ${result.count} monedas actualizadas`);
  }
);

exports.purgeMarketplaceProductTombstones = onSchedule(
  { schedule: "every day 04:00", timeZone: "America/Lima", region: "us-central1" },
  async () => {
    const result = await marketplaceProducts.purgeTombstones(admin.firestore());
    if (result.deleted > 0) console.log(`marketplace_products: ${result.deleted} lápidas borradas`);
  }
);

/**
 * Verificación Oficial: fin del periodo de gracia (30 días tras vencer el plan).
 * Recalcula la ✓ de user_directory y marketplace_stores de las cuentas aprobadas.
 * Solo escribe proyecciones derivadas; nunca users/* ni la verificación.
 */
exports.recomputeVerificationGrace = onSchedule(
  { schedule: "every day 04:15", timeZone: "America/Lima", region: "us-central1", timeoutSeconds: 300 },
  async () => {
    const result = await verificationGrace.recomputeApprovedVerifications(admin.firestore(), Date.now());
    console.log(
      `verificationGrace: ${result.scannedUsers} aprobadas, ${result.directoryUpdated} directorio, ${result.storesUpdated} tiendas`
    );
  }
);

/**
 * Créditos IA: canje de un pack comprado en Google Play (ai_credits_30/90/210).
 * Verifica la compra con la API de Play (estado, paquete, cuenta ofuscada = sha256(uid)) y
 * acredita una sola vez por purchaseToken. Si ya estaba acreditada responde alreadyRedeemed
 * para que el cliente pueda consumirla.
 */
/**
 * Prueba gratuita del Estudio IA (functions/aiFreeTrial.js): 3 créditos una sola vez por cuenta.
 * Solo cuentas con sesión real (no invitados anónimos).
 */
let aiFreeTrialService = null;
// App Check estricto (token ausente o inválido → rechazado): esta función solo la llaman versiones
// que ya mandan la cabecera X-Firebase-AppCheck (≥ 91).
exports.claimAiFreeTrial = onCall({ region: "us-central1", enforceAppCheck: true }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión para usar la prueba gratuita.");
  const provider = String(request.auth?.token?.firebase?.sign_in_provider || "");
  // "custom" solo vale si viene de "Cambiar de cuenta" (una cuenta real ya creada con Google o correo).
  const viaAccountSwitch = provider === "custom" && request.auth?.token?.via === "account_switch";
  if (!provider || provider === "anonymous" || (provider === "custom" && !viaAccountSwitch)) {
    throw new HttpsError("permission-denied", "Crea tu cuenta (Google o correo) para usar la prueba gratuita.");
  }
  if (isRateLimited(`aiTrial:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  }
  if (!aiFreeTrialService) {
    aiFreeTrialService = require("./aiFreeTrial").createAiFreeTrial({ db: admin.firestore() });
  }
  const result = await aiFreeTrialService.claim(uid);
  if (result.status === "NO_BUSINESS") {
    throw new HttpsError("failed-precondition", "La prueba del Estudio IA es para negocios: crea tu tienda primero.");
  }
  return result;
});

exports.redeemAiCreditPurchase = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión para comprar créditos.");
  if (isRateLimited(`aiRedeem:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  }
  const { purchaseToken, productId } = request.data || {};
  try {
    return await getAiCredits().redeemPack(uid, {
      purchaseToken: String(purchaseToken || ""),
      productId: String(productId || ""),
    });
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
});

/**
 * Nexi: cobra 1 crédito IA por una tarea con IA cuando el plan ya no tiene cuota diaria.
 * La app lo llama cuando Nexi respondió bien con IA; idempotente por requestId.
 */
exports.spendNexiCredit = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión para usar Nexi.");
  if (isRateLimited(`nexiSpend:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiadas consultas seguidas. Espera un momento.");
  }
  try {
    return await getAiCredits().spendForNexi(uid, String(request.data?.requestId || ""));
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
});

/**
 * Créditos IA por anuncios (functions/adRewards.js): callback de verificación del lado del servidor
 * (SSV) de AdMob. Google llama por GET con la recompensa firmada; solo aquí se suman los anuncios
 * vistos y, cada `viewsPerCredit`, 1 crédito. La app nunca acredita por su cuenta.
 * URL para la consola de AdMob: https://us-central1-naxor-9d571.cloudfunctions.net/admobRewardCallback
 */
let adRewardsService = null;
function getAdRewards() {
  if (!adRewardsService) {
    adRewardsService = adRewards.createAdRewards({
      db: admin.firestore(),
      keyStore: adRewards.createKeyStore({ fetchKeys: adRewards.fetchAdmobKeys }),
    });
  }
  return adRewardsService;
}

exports.admobRewardCallback = onRequest(
  { region: "us-central1", timeoutSeconds: 30, memory: "256MiB", maxInstances: 5 },
  async (req, res) => {
    if (req.method !== "GET") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }
    try {
      const url = String(req.originalUrl || req.url || "");
      const q = url.includes("?") ? url.slice(url.indexOf("?") + 1) : "";
      const { httpStatus, body } = await getAdRewards().handleCallback(q);
      if (httpStatus !== 200) console.warn("admobRewardCallback rechazado:", body.error);
      res.status(httpStatus).json(body);
    } catch (err) {
      console.error("admobRewardCallback falló:", err);
      res.status(500).json({ ok: false, error: "INTERNAL" });
    }
  }
);

/**
 * Créditos IA: regalo del plan. Con el token de la suscripción de Play verifica el plan y
 * entrega la bienvenida (una vez) o el regalo del ciclo de facturación (latestOrderId); sin
 * suscripción usa la cortesía del Super Admin (solo regalo mensual, por mes calendario).
 * Escribe verified_plan_tier / verified_plan_expires_at en users/{uid} (solo servidor).
 */
exports.syncAiPlanCredits = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión.");
  if (isRateLimited(`aiPlanSync:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  }
  const { purchaseToken } = request.data || {};
  try {
    return await getAiCredits().syncPlanCredits(uid, { purchaseToken: String(purchaseToken || "") });
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
});

/**
 * PII fuera de los documentos públicos: si users/{uid} o users/{uid}/profile/info traen correo,
 * teléfono, DNI o dirección (p. ej. desde una versión antigua de la app), se mueven a
 * users/{uid}/private/contact y se borran del documento público. Sin bucles: si no hay PII en el
 * documento no se lee ni se escribe nada; la transacción relee y solo escribe si hay algo que mover.
 */
async function movePiiFromWriteEvent(event, publicRef) {
  const after = event.data?.after?.data();
  if (!after) return;
  const hasPii = privateContact.PII_FIELDS.some((k) => Object.prototype.hasOwnProperty.call(after, k));
  if (!hasPii) return;
  try {
    await privateContact.movePiiToPrivate({
      db: admin.firestore(),
      uid: event.params.uid,
      publicRef,
      deleteField: () => admin.firestore.FieldValue.delete(),
    });
  } catch (err) {
    console.error(`movePiiToPrivate(${publicRef.path}) error:`, err?.message || err);
  }
}

exports.moveUserPiiToPrivate = onDocumentWritten("users/{uid}", async (event) => {
  await movePiiFromWriteEvent(event, admin.firestore().collection("users").doc(event.params.uid));
});

exports.moveProfilePiiToPrivate = onDocumentWritten("users/{uid}/profile/info", async (event) => {
  await movePiiFromWriteEvent(
    event,
    admin.firestore().collection("users").doc(event.params.uid).collection("profile").doc("info")
  );
});

/**
 * Pedidos: recalcula el total con los precios reales del inventario de la tienda y deja
 * `priceCheck` (OK / MISMATCH / UNVERIFIED) en el pedido para la tienda. No bloquea el pedido.
 * Si alguien cambia o borra `priceCheck`, se restaura desde order_price_checks/{orderId}.
 * Ver functions/orderPriceCheck.js.
 */
exports.onOrderWrittenCheckPrices = onDocumentWritten(
  { document: "orders/{orderId}", region: "us-central1" },
  async (event) => {
    const orderId = event.params.orderId;
    try {
      const r = await orderPriceCheck.handleOrderWrite({
        db: admin.firestore(),
        orderId,
        before: event.data?.before?.exists ? event.data.before.data() : null,
        after: event.data?.after?.exists ? event.data.after.data() : null,
      });
      if (r.action === "CHECKED" && r.priceCheck.status !== orderPriceCheck.STATUS.OK) {
        console.warn(`Pedido ${orderId}: precios ${r.priceCheck.status}`, JSON.stringify(r.priceCheck));
      } else if (r.action === "RESTORED") {
        console.warn(`Pedido ${orderId}: priceCheck alterado desde la app, restaurado.`);
      }
    } catch (err) {
      console.error(`onOrderWrittenCheckPrices(${orderId}):`, err?.message || err);
    }
  }
);

/**
 * Panel admin (SuperAdmin): mueve la PII de todos los usuarios existentes a
 * users/{uid}/private/contact (raíz y profile/info). Paginada: devuelve nextCursor hasta done.
 * data: { dryRun = true, pageSize = 200 (máx 500), cursor }
 */
exports.adminMigratePiiToPrivate = onCall(
  { region: "us-central1", timeoutSeconds: 540, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const dryRun = request.data?.dryRun !== false;
    const summary = await privateContact.runMigratePiiToPrivate({
      db: admin.firestore(),
      deleteField: () => admin.firestore.FieldValue.delete(),
      dryRun,
      pageSize: request.data?.pageSize,
      cursor: request.data?.cursor ? String(request.data.cursor) : null,
    });
    if (!dryRun) {
      await admin
        .firestore()
        .collection("admin_audit_logs")
        .add({
          action: "MIGRATE_PII_TO_PRIVATE",
          actorAdminUid: request.auth.uid,
          cursor: request.data?.cursor || null,
          scanned: summary.scanned,
          usersWithPii: summary.usersWithPii,
          docsMoved: summary.docsMoved,
          errors: summary.errors.length,
          timestamp: Date.now(),
        })
        .catch(() => {});
    }
    return summary;
  }
);

/**
 * Panel admin (SuperAdmin): migra los `purchase_token` que la app antigua guardaba en
 * users/{uid} y settings/{HOTEL,PRODUCTS,LOANS}. Verifica cada token con Google Play; si es
 * válido, de una sola cuenta y no reclamado por otra, escribe verified_plan_* y crea
 * ai_sub_tokens/{sha256(token)}. Con dryRun:false además borra purchase_token de todos los
 * documentos. data: { dryRun = true }
 */
/**
 * Identidad para Supabase Storage: añade el claim `role: authenticated` a la cuenta que llama
 * (sin perder sus otros claims) para que Supabase acepte su ID token de Firebase como usuario
 * autenticado. Los invitados anónimos no lo reciben. La app lo llama una vez y luego renueva su
 * token (getIdToken(true)).
 */
exports.ensureSupabaseRoleClaim = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión.");
  if (isRateLimited(`supabaseRole:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  }
  const r = await supabaseClaims.ensureRoleClaim(admin.auth(), uid, request.auth.token);
  if (r.reason === "ANONYMOUS") {
    throw new HttpsError("permission-denied", "Crea una cuenta para subir fotos.", { code: "GUEST_NOT_ALLOWED" });
  }
  return { ok: true, changed: r.changed };
});

/**
 * SuperAdmin: pone `role: authenticated` a todas las cuentas no anónimas (Supabase Storage con
 * identidad). data: { dryRun = true, pageToken?, maxResults? }. Paginado: repetir con nextPageToken.
 */
exports.adminBackfillSupabaseRole = onCall(
  { region: "us-central1", timeoutSeconds: 540, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const d = request.data || {};
    const summary = await supabaseClaims.runBackfillRoleClaims({
      auth: admin.auth(),
      dryRun: d.dryRun !== false,
      pageToken: d.pageToken || undefined,
      maxResults: d.maxResults,
    });
    await admin
      .firestore()
      .collection("admin_audit_logs")
      .add({ action: "BACKFILL_SUPABASE_ROLE", actorAdminUid: request.auth.uid, dryRun: summary.dryRun, updated: summary.updated, timestamp: Date.now() })
      .catch(() => {});
    return summary;
  }
);

// ===================================================================================
// EQUIPO (colaboradores por cuenta): functions/teamAccess.js + functions/teamCatalog.js
// ===================================================================================

const teamApi = () => teamAccess.createTeamAccess({ db: admin.firestore() });

/** Ejecuta una acción de equipo y convierte TeamError en HttpsError con su mensaje en español. */
async function runTeamCall(request, fn) {
  try {
    return await fn(teamApi(), request.auth, request.data || {});
  } catch (err) {
    if (err instanceof teamAccess.TeamError) throw new HttpsError(err.code, err.message);
    console.error("Error en equipo", { uid: request.auth?.uid, error: err?.message });
    throw new HttpsError("internal", "No se pudo completar. Inténtalo de nuevo.");
  }
}

/** Catálogo de roles y permisos (para pintar la pantalla de equipo). */
exports.teamGetCatalog = onCall({ region: "us-central1" }, async () => teamCatalog.publicCatalog());

/** Dueño: crea un código de invitación (48 h, un solo uso). data: {businessType, role, permissions?, email?, label?} */
exports.teamCreateInvite = onCall({ region: "us-central1" }, (request) =>
  runTeamCall(request, (api, auth, data) => api.createInvite(auth, data))
);

/** Dueño: anula un código abierto. data: {inviteId} */
exports.teamRevokeInvite = onCall({ region: "us-central1" }, (request) =>
  runTeamCall(request, (api, auth, data) => api.revokeInvite(auth, data))
);

/** Colaborador: se une con el código. data: {code} */
exports.teamAcceptInvite = onCall({ region: "us-central1" }, async (request) => {
  const result = await runTeamCall(request, (api, auth, data) => api.acceptInvite(auth, data));
  // Aviso al dueño (si falla, la unión ya quedó hecha).
  try {
    const push = teamPush.buildTeamJoinedPush({
      ownerUid: result.ownerUid,
      memberUid: request.auth?.uid,
      memberName: request.auth?.token?.name,
      businessType: result.businessType,
      role: result.role,
      businessName: result.businessName,
    });
    await teamPush.sendTeamJoinedPush(admin, push);
  } catch (err) {
    console.warn("Aviso de nuevo miembro no enviado", { owner: result.ownerUid, error: err?.message });
  }
  return result;
});

/** Dueño: cambia rol, permisos o estado (ACTIVE/SUSPENDED). data: {memberUid, businessType?, role?, permissions?, status?} */
exports.teamUpdateMember = onCall({ region: "us-central1" }, (request) =>
  runTeamCall(request, (api, auth, data) => api.updateMember(auth, data))
);

/** Colaborador: trae el nombre y el logo actuales de los negocios donde trabaja (solo sus espejos). */
exports.teamRefreshMyBusinesses = onCall({ region: "us-central1" }, (request) =>
  runTeamCall(request, (api, auth) => api.refreshMyBusinesses(auth))
);

/** Dueño quita ({memberUid, businessType?}) o el miembro se sale ({ownerUid, businessType?}). */
exports.teamRemoveMember = onCall({ region: "us-central1" }, (request) =>
  runTeamCall(request, (api, auth, data) => api.removeMember(auth, data))
);

/**
 * Claim `stores` para Supabase Storage: al cambiar users/{miembro}/memberships/{dueño}, el token del
 * miembro gana o pierde el uid del dueño (la app fuerza la renovación del token al unirse).
 */
exports.onTeamMembershipWritten = onDocumentWritten(
  { document: "users/{memberUid}/memberships/{ownerUid}", region: "us-central1" },
  async (event) => {
    try {
      const result = await teamAccess.syncStoresClaim({ auth: admin.auth(), db: admin.firestore(), memberUid: event.params.memberUid });
      if (result.changed) console.log("Claim stores de equipo actualizado", { member: event.params.memberUid, stores: result.stores?.length || 0 });
    } catch (err) {
      console.error("No se pudo actualizar el claim stores de equipo", { member: event.params.memberUid, error: err?.message });
    }
  }
);

// ===================================================================================
// TRABAJO EN EQUIPO: tareas, pagos al personal, avisos y actividad (functions/teamWork.js)
// Solo PRO / Empresarial con colaboradores; quien trabaja solo no ve nada de esto.
// ===================================================================================

/** Plan vigente del dueño (PRO_15 / VIP_30 / …) según el servidor, nunca según la app. */
async function ownerPlanTier(ownerUid) {
  const snap = await admin.firestore().collection("users").doc(ownerUid).get();
  const data = snap.exists ? snap.data() || {} : {};
  return identityGovernance.resolvePublicPlanAndVerification(data, Date.now()).publicPlanTier || "";
}

const teamWorkApi = () =>
  teamWork.createTeamWork({
    db: admin.firestore(),
    planTierOf: ownerPlanTier,
    send: (uids, data) => teamPush.sendTeamWorkPush(admin, uids, data),
    serverTimestamp: () => admin.firestore.FieldValue.serverTimestamp(),
  });

async function runTeamWorkCall(request, fn) {
  if (request.auth?.uid && isRateLimited(`teamWork:${request.auth.uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiadas acciones seguidas. Espera un momento.");
  }
  try {
    return await fn(teamWorkApi(), request.auth, request.data || {});
  } catch (err) {
    if (err instanceof teamWork.TeamWorkError) throw new HttpsError(err.code, err.message);
    console.error("Error en trabajo en equipo", { uid: request.auth?.uid, error: err?.message });
    throw new HttpsError("internal", "No se pudo completar. Inténtalo de nuevo.");
  }
}

/** ¿El negocio tiene tareas de equipo activas? data: {ownerUid, businessType} → {enabled} */
exports.teamWorkStatus = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, async (api, auth, data) => {
    if (!auth?.uid) throw new HttpsError("unauthenticated", "Inicia sesión.");
    const ownerUid = String(data.ownerUid || auth.uid);
    const businessType = teamCatalog.normalizeBusinessType(data.businessType) || null;
    const r = await api.isEnabled(ownerUid, businessType);
    const me = r.members.find((m) => m.uid === auth.uid);
    const isOwner = ownerUid === auth.uid;
    if (!isOwner && !me) return { enabled: false, members: [] };
    // A quien coordina o paga se le da la lista del equipo (solo nombre y rol) para elegir a quién.
    const perms = me?.permissions || {};
    const showTeam = isOwner || perms["team.tasks"] === true || perms["team.payroll"] === true;
    const members = showTeam
      ? r.members
        .filter((m) => !businessType || (m.businessTypes || []).includes(businessType))
        .map((m) => ({ uid: m.uid, name: String(m.name || "Colaborador").slice(0, 60), role: (m.roles || {})[businessType] || "" }))
      : [];
    return { enabled: r.enabled, members };
  })
);

/** Crea una tarea. Ver createTask en teamWork.js. */
exports.teamTaskCreate = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, (api, auth, data) => api.createTask(auth, data))
);

/** Tomar, completar, cancelar, reabrir, aprobar o delegar. Limpieza hecha → habitación disponible. */
exports.teamTaskUpdate = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, async (api, auth, data) => {
    const r = await api.updateTask(auth, data);
    if (r.completed && r.task?.kind === "CLEANING" && r.task?.target?.type === "room" && r.task.target.id) {
      try {
        await api.releaseCleanedRoom(String(data.ownerUid), r.task.target.id);
      } catch (err) {
        console.warn("No se pudo liberar la habitación", { error: err?.message });
      }
    }
    return { ok: true, taskId: r.taskId, status: r.status };
  })
);

/** Programa o cambia el sueldo de un miembro. */
exports.teamPayrollSet = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, (api, auth, data) => api.setPayroll(auth, data))
);

/** Registra un pago al personal. */
exports.teamPaymentRegister = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, (api, auth, data) => api.registerPayment(auth, data))
);

/** Anula un pago (solo el dueño, con motivo). */
exports.teamPaymentVoid = onCall({ region: "us-central1" }, (request) =>
  runTeamWorkCall(request, (api, auth, data) => api.voidPayment(auth, data))
);

/** Cada 15 minutos: abre tareas programadas, avisa vencidas y días de pago. */
exports.teamWorkTimers = onSchedule({ schedule: "every 15 minutes", region: "us-central1", timeoutSeconds: 300 }, async () => {
  const summary = await teamWorkApi().runDue(300);
  if (summary.processed > 0) console.log("Avisos de equipo procesados", summary);
});

/** Habitación sucia → pedir limpieza; limpia u ocupada → cerrar la tarea. */
exports.onHotelRoomStatusForTeam = onDocumentUpdated(
  { document: "users/{ownerUid}/hotel_rooms/{roomId}", region: "us-central1" },
  async (event) => {
    const before = event.data?.before?.data() || null;
    const after = event.data?.after?.data() || null;
    if (!after || String(before?.status || "") === String(after.status || "")) return;
    try {
      await teamWorkApi().onRoomStatusChanged(event.params.ownerUid, event.params.roomId, before, after);
    } catch (err) {
      console.warn("Limpieza de equipo no procesada", { owner: event.params.ownerUid, error: err?.message });
    }
  }
);

/** Avisos dirigidos de ventas, pagos, ingresos y pedidos (solo con equipo y plan de pago). */
async function teamBusinessEvent(ownerUid, kind, data, id) {
  if (!ownerUid || !data || data.isDeleted === true) return;
  try {
    await teamWorkApi().onBusinessEvent(ownerUid, kind, data, id);
  } catch (err) {
    console.warn("Evento de equipo no procesado", { ownerUid, kind, error: err?.message });
  }
}

exports.onHotelPaymentForTeam = onDocumentCreated(
  { document: "users/{ownerUid}/hotel_payments/{id}", region: "us-central1" },
  (event) => teamBusinessEvent(event.params.ownerUid, "HOTEL_PAYMENT", event.data?.data(), event.params.id)
);

exports.onHotelBookingForTeam = onDocumentWritten(
  { document: "users/{ownerUid}/hotel_bookings/{id}", region: "us-central1" },
  (event) => {
    const before = event.data?.before?.exists ? event.data.before.data() : null;
    const after = event.data?.after?.exists ? event.data.after.data() : null;
    if (!after || after.status !== "CHECKED_IN" || before?.status === "CHECKED_IN") return null;
    return teamBusinessEvent(event.params.ownerUid, "HOTEL_CHECKIN", after, event.params.id);
  }
);

exports.onSaleForTeam = onDocumentCreated(
  { document: "users/{ownerUid}/sales/{id}", region: "us-central1" },
  async (event) => {
    const ownerUid = event.params.ownerUid;
    const data = event.data?.data();
    const id = event.params.id;
    if (!ownerUid || !data || data.isDeleted === true) return null;
    try {
      await teamWorkApi().notifySaleMultiDeviceAndTeam(ownerUid, data, id);
    } catch (err) {
      console.warn("Aviso de venta multi-dispositivo no enviado", { ownerUid, error: err?.message });
    }
    return teamBusinessEvent(ownerUid, "SALE", data, id);
  }
);

exports.onLoanPaymentForTeam = onDocumentCreated(
  { document: "users/{ownerUid}/loan_payments/{id}", region: "us-central1" },
  (event) => teamBusinessEvent(event.params.ownerUid, "LOAN_PAYMENT", event.data?.data(), event.params.id)
);

exports.onOrderForTeam = onDocumentCreated(
  { document: "orders/{id}", region: "us-central1" },
  (event) => {
    const data = event.data?.data() || {};
    return teamBusinessEvent(String(data.storeId || ""), "ORDER", data, event.params.id);
  }
);

exports.adminMigrateSubscriptions = onCall(
  { region: "us-central1", timeoutSeconds: 540, memory: "512MiB" },
  async (request) => {
    await assertSuperAdmin(request);
    const dryRun = request.data?.dryRun !== false;
    let summary;
    try {
      summary = await subscriptionMigration.runMigrateSubscriptions({
        db: admin.firestore(),
        playClient: aiCredits.createPlayClient(),
        deleteField: () => admin.firestore.FieldValue.delete(),
        dryRun,
      });
    } catch (err) {
      if (err?.code === "PLAY_API_NOT_CONFIGURED") {
        throw new HttpsError("failed-precondition", err.message);
      }
      console.error("adminMigrateSubscriptions error:", err);
      throw new HttpsError("internal", "No se pudo completar la migración de suscripciones.");
    }
    await admin
      .firestore()
      .collection("admin_audit_logs")
      .add({
        action: "MIGRATE_SUBSCRIPTIONS",
        actorAdminUid: request.auth.uid,
        dryRun,
        linked: summary.linkedCount,
        conflicts: summary.conflictsCount,
        invalid: summary.invalidCount,
        errors: summary.errorsCount,
        deleted: summary.deleted,
        timestamp: Date.now(),
      })
      .catch(() => {});
    return summary;
  }
);

/**
 * Panel admin (SuperAdmin): billetera de créditos IA de un usuario + últimos 50 movimientos.
 * data: { uid }
 */
exports.adminGetAiCredits = onCall({ region: "us-central1" }, async (request) => {
  try {
    await aiCredits.assertAdmin(admin.firestore(), request.auth);
    return await getAiCredits().adminGetCredits(String(request.data?.uid || ""), { limit: 50 });
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
});

/**
 * Panel admin (SuperAdmin): ajuste manual de créditos IA.
 * data: { uid, amount (entero ≠ 0, |amount| ≤ 500), bucket: "purchased" | "plan", reason (5+ caracteres) }
 */
exports.adminAdjustAiCredits = onCall({ region: "us-central1" }, async (request) => {
  const data = request.data || {};
  let result;
  try {
    await aiCredits.assertAdmin(admin.firestore(), request.auth);
    result = await getAiCredits().adminAdjustCredits(request.auth.uid, {
      uid: data.uid,
      amount: data.amount,
      bucket: data.bucket,
      reason: data.reason,
      requestId: data.requestId ? String(data.requestId).trim().slice(0, 128) : undefined,
    });
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
  const auditRef = admin.firestore().collection("admin_audit_logs").doc();
  await auditRef
    .set({
      action: "ADJUST_AI_CREDITS",
      actorAdminUid: request.auth.uid,
      targetUid: result.uid,
      bucket: result.bucket,
      amount: result.amount,
      reason: String(data.reason || "").trim(),
      ledgerTxId: result.txId,
      timestamp: Date.now(),
    })
    .catch(() => {});
  return { ...result, auditLogId: auditRef.id };
});

/**
 * Panel admin (SuperAdmin): estadísticas de créditos IA de los últimos 1, 7 o 30 días.
 * data: { fromDays: 1 | 7 | 30 }
 */
exports.adminAiCreditsStats = onCall({ region: "us-central1", timeoutSeconds: 120 }, async (request) => {
  try {
    await aiCredits.assertAdmin(admin.firestore(), request.auth);
    return await getAiCredits().adminStats({ fromDays: request.data?.fromDays });
  } catch (err) {
    throw toCreditsHttpsError(err);
  }
});

/** Créditos IA: descuenta packs reembolsados o anulados por Google Play (diario). */
exports.reconcileVoidedAiPurchases = onSchedule(
  { schedule: "every day 05:00", timeZone: "America/Lima", region: "us-central1" },
  async () => {
    try {
      const result = await getAiCredits().reconcileVoidedPurchases({ lookbackDays: 30 });
      console.log(`Créditos IA anulados: ${result.applied} de ${result.seen} compras revisadas`);
    } catch (err) {
      if (err instanceof aiCredits.AiCreditsError && err.code === "PLAY_API_NOT_CONFIGURED") {
        console.warn("reconcileVoidedAiPurchases: la API de Google Play aún no está configurada.");
        return;
      }
      throw err;
    }
  }
);

/**
 * 16) RESOLUCIÓN GLOBAL DE UBICACIÓN GENERAL (`APPROXIMATE`) POR RED/IP
 * Accesible para usuarios autenticados e invitados (sin permisos GPS).
 * Detecta automáticamente país, región y ciudad en cualquier país del mundo.
 */
exports.resolveApproximateLocation = onRequest(
  {
    region: "us-central1",
    cors: true,
    memory: "256MiB",
    timeoutSeconds: 10,
    maxInstances: 20,
  },
  async (req, res) => {
    try {
      const clientKey = `geo_${geoLocation.extractClientIp(req) || "unknown"}`;
      if (isRateLimited(clientKey)) {
        res.status(429).json({ ok: false, error: "rate_limited" });
        return;
      }
      // App Check solo vigilado aquí (también la usan invitados): la ubicación nunca se corta
      // mientras no se exija. Con NEXUR_ENFORCE_APP_CHECK=true se rechaza sin token válido.
      const appCheck = await httpGuards.checkAppCheck(req, { appCheck: admin.appCheck() });
      httpGuards.logAppCheckOutcome("resolveApproximateLocation", appCheck);
      if (!appCheck.verified && httpGuards.isAppCheckEnforced()) {
        res.status(401).json({ ok: false, code: "APP_CHECK_FAILED", error: "Actualiza la app." });
        return;
      }
      const payload = await geoLocation.resolveApproximateLocationForRequest(req);
      res.set("Cache-Control", "private, max-age=600");
      res.status(200).json(payload);
    } catch (err) {
      console.error("[resolveApproximateLocation] error:", err);
      res.status(200).json({
        ok: false,
        city: "",
        region: "",
        country: "",
        countryCode: "",
        lat: 0,
        lng: 0,
        source: "ERROR",
        accuracyMode: "APPROXIMATE",
      });
    }
  }
);

/**
 * 17) RESOLUCIÓN DE SOLICITUDES DE VERIFICACIÓN OFICIAL (`verification_requests/{uid}`)
 * Cuando el SuperAdmin aprueba, rechaza o revoca una solicitud desde el Panel Web:
 * - Sincroniza `users/{uid}` (disparando `syncUserDirectoryOnWrite` automáticamente).
 * - Si el alcance es `STORE`, actualiza `users/{uid}/settings/{businessType}.is_verified`.
 * - Notifica al usuario en su buzón oficial (`users/{uid}/messages`).
 */
exports.onVerificationRequestStatusChanged = onDocumentUpdated(
  "verification_requests/{uid}",
  async (event) => {
    const uid = event.params.uid;
    if (!uid) return;

    const before = event.data?.before?.data() || {};
    const after = event.data?.after?.data() || {};
    const prevStatus = String(before.status || "").trim().toUpperCase();
    const nextStatus = String(after.status || "").trim().toUpperCase();
    if (!nextStatus || prevStatus === nextStatus) return;
    if (!["APPROVED", "REJECTED", "REVOKED"].includes(nextStatus)) return;

    const db = admin.firestore();
    const now = Date.now();
    const requestScope = String(after.requestScope || "ACCOUNT").trim().toUpperCase();
    const businessType = String(after.businessType || "").trim().toUpperCase();
    const businessName = String(after.businessName || "").trim();
    const rejectionReason = String(after.rejectionReason || "").trim();

    const userRef = db.collection("users").doc(uid);
    const userSnap = await userRef.get().catch(() => null);
    const userData = userSnap?.exists ? userSnap.data() || {} : {};
    const planState = identityGovernance.resolvePublicPlanAndVerification(
      { ...userData, verification_revoked: nextStatus === "REVOKED" },
      now
    );
    const hasActivePlan = identityGovernance.isPaidPlanTier(planState.publicPlanTier);
    // Plan vigente o vencido hace menos de VERIFICATION_GRACE_DAYS días (periodo de gracia).
    const grace = identityGovernance.resolveVerificationGrace(userData, hasActivePlan, now);

    const isApproved = nextStatus === "APPROVED";
    const isRevoked = nextStatus === "REVOKED";
    const effectiveVerifiedNow = isApproved && (hasActivePlan || grace.inGrace);

    await userRef.set(
      {
        verificationStatus: nextStatus,
        isVerifiedOfficial: isApproved,
        isVerified: effectiveVerifiedNow,
        is_verified: effectiveVerifiedNow,
        verifiedScope: isApproved ? requestScope : "",
        verificationRejectionReason: nextStatus === "REJECTED" ? rejectionReason : "",
        verification_revoked: isRevoked,
        verificationReviewedAt: now,
        updatedAt: now,
      },
      { merge: true }
    );

    if (requestScope === "STORE" && ["PRODUCTS", "HOTEL", "LOANS"].includes(businessType)) {
      await userRef
        .collection("settings")
        .doc(businessType)
        .set(
          {
            is_verified: effectiveVerifiedNow,
            isVerifiedOfficial: isApproved,
            verification_revoked: isRevoked,
            verificationStatus: nextStatus,
            updatedAt: now,
          },
          { merge: true }
        )
        .catch(() => {});
    }

    let notifTitle = "";
    let notifContent = "";
    if (isApproved) {
      const targetDesc =
        requestScope === "STORE" && businessName
          ? `tu negocio "${businessName}" y tu perfil`
          : "tu cuenta oficial";
      notifTitle = "✅ ¡Verificación Oficial aprobada!";
      notifContent = effectiveVerifiedNow
        ? `Felicidades, la insignia azul oficial (✓) ya está activa en ${targetDesc}. Se mantendrá visible mientras tu plan siga vigente y hasta ${identityGovernance.VERIFICATION_GRACE_DAYS} días después de que venza.`
        : `Tu verificación fue aprobada para ${targetDesc}. Renueva tu Plan Pro o Premium para activar de inmediato tu insignia azul (✓).`;
    } else if (nextStatus === "REJECTED") {
      notifTitle = "ℹ️ Actualización sobre tu solicitud de verificación";
      notifContent = rejectionReason
        ? `Tu solicitud de verificación no pudo aprobarse en este momento. Motivo: ${rejectionReason}. Puedes corregir los datos y volver a solicitarla desde Ajustes de Cuenta.`
        : "Tu solicitud de verificación no pudo aprobarse en este momento. Puedes revisar los datos de tu perfil o negocio y volver a solicitarla desde Ajustes de Cuenta.";
    } else if (isRevoked) {
      notifTitle = "⚠️ Verificación Oficial retirada";
      notifContent =
        "La insignia de Verificación Oficial fue retirada por administración. Si necesitas más detalles, contáctanos por soporte.";
    }

    if (notifTitle) {
      await userRef
        .collection("messages")
        .add({
          type: "SYSTEM_VERIFICATION",
          title: notifTitle,
          content: notifContent,
          timestamp: now,
          createdAt: now,
          read: false,
        })
        .catch(() => {});
    }
  }
);

exports.onPlayBillingRtdn = playRtdn.onPlayBillingRtdn;







// =============================================================================================
// Pedidos confiables (anti pedidos falsos): perfil de comprador con celular verificado por SMS,
// DNI opcional, creación del pedido en el servidor, reputación y borrado de datos a 30 días.
// Ver functions/buyerTrust.js.
// =============================================================================================
const buyerTrust = require("./buyerTrust");

// DNI desactivado (2026-12-10): sin token de apisperu ni Secret Manager.
let buyerTrustService = null;

function makeBuyerTrust(fetchDni = null) {
  return buyerTrust.createBuyerTrust({
    db: admin.firestore(),
    auth: admin.auth(),
    fetchDni,
    serverTimestamp: () => admin.firestore.FieldValue.serverTimestamp(),
    deleteField: () => admin.firestore.FieldValue.delete(),
    nicknameOf: (u) => {
      const handle = String(u.username || "").trim().replace(/^@/, "");
      return handle ? `@${handle}` : identityGovernance.resolveCanonicalUserName(u) || "";
    },
  });
}

function getBuyerTrust() {
  if (!buyerTrustService) buyerTrustService = makeBuyerTrust();
  return buyerTrustService;
}

/** Ejecuta una acción del perfil de comprador con sesión real, límite de frecuencia y errores claros. */
async function runBuyerTrustCall(request, key, fn) {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión para continuar.");
  const provider = String(request.auth?.token?.firebase?.sign_in_provider || "");
  if (!provider || provider === "anonymous") {
    throw new HttpsError("permission-denied", "Crea tu cuenta para hacer pedidos.");
  }
  if (isRateLimited(`${key}:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  }
  try {
    return await fn(uid);
  } catch (err) {
    if (err instanceof buyerTrust.TrustError) {
      // `details.code` es lo que la app lee como código estable (AiCreditsApi.parseCallableReply).
      const details = err.details ? { code: err.details.reason, ...err.details } : undefined;
      throw new HttpsError(err.code, err.message, details);
    }
    if (err instanceof HttpsError) throw err;
    console.error(`${key}(${uid}):`, err?.message || err);
    throw new HttpsError("internal", "No se pudo completar. Intenta de nuevo.");
  }
}

exports.getBuyerProfile = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "buyerGet", (uid) => getBuyerTrust().getProfile(uid))
);

exports.saveBuyerProfile = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "buyerSave", (uid) => getBuyerTrust().saveProfile(uid, request.data || {}))
);

/** Después de enlazar el celular por SMS en la app: el servidor lo lee de Firebase Auth. */
exports.confirmBuyerPhone = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "buyerPhone", (uid) => getBuyerTrust().confirmPhone(uid))
);

// DNI: desactivado (2026-12-10). La app es internacional y se pide solo lo esencial, estilo Temu.
// El código de verificación sigue en buyerTrust.verifyDni por si se reactiva para Perú.

/** Formas de entrega que el comprador puede usar en cada tienda del carrito, con su costo. */
exports.getOrderOptions = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "orderOptions", (uid) => getBuyerTrust().orderOptions(uid, request.data || {}))
);

exports.deleteBuyerProfile = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "buyerDelete", (uid) => getBuyerTrust().deleteProfile(uid))
);

/** Crea orders/{id} con los datos verificados del comprador (la app ya no escribe el pedido). */
exports.placeOrder = onCall({ region: "us-central1" }, (request) =>
  runBuyerTrustCall(request, "placeOrder", async (uid) => {
    const r = await getBuyerTrust().placeOrder(uid, request.data || {});
    const o = r.order || {};
    return {
      orderId: r.orderId,
      duplicate: r.duplicate,
      buyerName: o.buyerName || "",
      deliveryAddress: o.deliveryAddress || "",
      deliveryLat: o.deliveryLat || 0,
      deliveryLng: o.deliveryLng || 0,
      totalAmount: o.totalAmount || 0,
      deliveryFee: o.deliveryFee || 0,
    };
  })
);

/** Marca pedidos de versiones viejas, actualiza la reputación y programa el borrado de datos. */
exports.onOrderWrittenBuyerTrust = onDocumentWritten(
  { document: "orders/{orderId}", region: "us-central1" },
  async (event) => {
    const orderId = event.params.orderId;
    try {
      await getBuyerTrust().handleOrderWrite({
        orderId,
        before: event.data?.before?.exists ? event.data.before.data() : null,
        after: event.data?.after?.exists ? event.data.after.data() : null,
      });
    } catch (err) {
      console.error(`onOrderWrittenBuyerTrust(${orderId}):`, err?.message || err);
    }
  }
);

/** Ley 29733: 30 días después de cerrar un pedido se borran celular y dirección exacta. */
exports.purgeOrderBuyerPii = onSchedule(
  { schedule: "every day 03:30", timeZone: "America/Lima", region: "us-central1", timeoutSeconds: 300 },
  async () => {
    let total = 0;
    for (let i = 0; i < 10; i += 1) {
      const r = await getBuyerTrust().purgeExpiredOrderPii({ limit: 300 });
      total += r.purged;
      if (!r.more) break;
    }
    if (total > 0) console.log(`purgeOrderBuyerPii: ${total} pedidos sin datos de entrega`);
  }
);

// =============================================================================================
// Destacados pagados (cualquier negocio): créditos IA o Google Play, revisión en el panel,
// vencimiento y métricas para el vendedor. Ver functions/featured.js.
// =============================================================================================
const featured = require("./featured");
const { sendDataPushToUser } = require("./teamPush");

let featuredService = null;
function getFeatured() {
  if (!featuredService) {
    featuredService = featured.createFeatured({
      db: admin.firestore(),
      playClient: aiCredits.createPlayClient(),
      toTimestamp: (ms) => admin.firestore.Timestamp.fromMillis(ms),
      notify: async (uid, data) => {
        const now = Date.now();
        await admin
          .firestore()
          .collection("users")
          .doc(uid)
          .collection("messages")
          .add({ type: "SYSTEM_FEATURED", title: data.title, content: data.message, campaignId: data.campaignId || "", timestamp: now, createdAt: now, read: false })
          .catch(() => {});
        const clean = Object.fromEntries(Object.entries(data).map(([k, v]) => [k, v == null ? "" : String(v)]));
        await sendDataPushToUser(admin, uid, clean).catch(() => {});
      },
    });
  }
  return featuredService;
}

const FEATURED_ERROR_STATUS = {
  INVALID_ARGUMENT: "invalid-argument",
  INVALID_PRODUCT: "invalid-argument",
  INVALID_PURCHASE: "invalid-argument",
  UNAUTHENTICATED: "unauthenticated",
  PERMISSION_DENIED: "permission-denied",
  ACCOUNT_MISMATCH: "permission-denied",
  NOT_FOUND: "not-found",
  INSUFFICIENT_CREDITS: "failed-precondition",
  TARGET_NOT_PUBLISHED: "failed-precondition",
  TARGET_BLOCKED: "failed-precondition",
  TARGET_REJECTED: "failed-precondition",
  ZONE_FULL: "resource-exhausted",
  DISABLED: "failed-precondition",
  PURCHASE_NOT_COMPLETED: "failed-precondition",
  ALREADY_CONSUMED: "failed-precondition",
  TEST_PURCHASE_NOT_ALLOWED: "failed-precondition",
  PLAY_API_NOT_CONFIGURED: "failed-precondition",
  PLAY_UNAVAILABLE: "unavailable",
};

/** Llamada del vendedor: sesión real (no invitado), límite de frecuencia y errores con código estable. */
async function runFeaturedCall(request, key, fn) {
  const uid = request.auth?.uid;
  if (!uid) throw new HttpsError("unauthenticated", "Inicia sesión para continuar.");
  const provider = String(request.auth?.token?.firebase?.sign_in_provider || "");
  if (!provider || provider === "anonymous") throw new HttpsError("permission-denied", "Crea tu cuenta para destacar.");
  if (isRateLimited(`${key}:${uid}`)) throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.");
  try {
    return await fn(uid);
  } catch (err) {
    if (err instanceof aiCredits.AiCreditsError) {
      throw new HttpsError(FEATURED_ERROR_STATUS[err.code] || "internal", err.message, { code: err.code, ...(err.extra || {}) });
    }
    if (err instanceof HttpsError) throw err;
    console.error(`${key}(${uid}):`, err?.message || err);
    throw new HttpsError("internal", "No se pudo completar. Intenta de nuevo.", { code: "INTERNAL" });
  }
}

/** data: { kind: PRODUCT|PAGE, businessType, targetIds[], days: 7|30 } → costo, saldo y producto de Play. */
exports.quoteFeatured = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "featuredQuote", (uid) => getFeatured().quote(uid, request.data || {}))
);

/** data: { kind, businessType, targetIds[], days, requestId } → cobra créditos IA y activa. */
exports.purchaseFeaturedWithCredits = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "featuredCredits", (uid) => getFeatured().purchaseWithCredits(uid, request.data || {}))
);

/** data: { kind, businessType, targetIds[], days } → { intentId, productId } para abrir la compra de Play. */
exports.prepareFeaturedPurchase = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "featuredPrepare", (uid) => getFeatured().prepareIntent(uid, request.data || {}))
);

/** data: { purchaseToken, productId, intentId?, kind?, targetIds? } → verifica con Play y activa. */
exports.redeemFeaturedPurchase = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "featuredRedeem", (uid) => getFeatured().redeemPlayPurchase(uid, request.data || {}))
);

/** data: { businessType? } → destacados del vendedor (activos y vencidos) con vistas y clics. */
exports.getMyFeaturedStats = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "featuredStats", (uid) => getFeatured().myStats(uid, request.data || {}))
);

/** data: { businessType, days: 7|30|90 } → vistas/clics de productos y visitas de la página. */
exports.getMyBusinessStats = onCall({ region: "us-central1" }, (request) =>
  runFeaturedCall(request, "businessStats", (uid) => getFeatured().businessStats(uid, request.data || {}))
);

/** Panel (SuperAdmin): data: { review?: PENDING|APPROVED|REJECTED, status?: ACTIVE|REMOVED|EXPIRED, limit? } */
exports.adminListFeaturedCampaigns = onCall({ region: "us-central1", timeoutSeconds: 60 }, async (request) => {
  await assertSuperAdmin(request);
  try {
    return await getFeatured().adminList(request.data || {});
  } catch (err) {
    if (err instanceof aiCredits.AiCreditsError) throw new HttpsError(FEATURED_ERROR_STATUS[err.code] || "internal", err.message, { code: err.code });
    throw err;
  }
});

/** Panel (SuperAdmin): data: { id, decision: APPROVE|REJECT, reason } (REJECT exige motivo de 5+ caracteres). */
exports.adminReviewFeaturedCampaign = onCall({ region: "us-central1" }, async (request) => {
  await assertSuperAdmin(request);
  let result;
  try {
    result = await getFeatured().adminReview(request.auth.uid, request.data || {});
  } catch (err) {
    if (err instanceof aiCredits.AiCreditsError) throw new HttpsError(FEATURED_ERROR_STATUS[err.code] || "internal", err.message, { code: err.code });
    throw err;
  }
  await admin
    .firestore()
    .collection("admin_audit_logs")
    .add({
      action: result.decision === "REJECT" ? "REJECT_FEATURED" : "APPROVE_FEATURED",
      actorAdminUid: request.auth.uid,
      targetUid: result.uid || "",
      campaignId: result.id,
      reason: String(request.data?.reason || "").trim().slice(0, 300),
      creditsRefunded: result.refunded || 0,
      timestamp: Date.now(),
    })
    .catch(() => {});
  return result;
});

/** Marca EXPIRED los destacados vencidos (cada hora). */
exports.expireFeaturedCampaigns = onSchedule(
  { schedule: "every 60 minutes", region: "us-central1", timeoutSeconds: 300 },
  async () => {
    let total = 0;
    for (let i = 0; i < 10; i += 1) {
      const r = await getFeatured().expireCampaigns({ limit: 400 });
      total += r.expired;
      if (!r.more) break;
    }
    if (total > 0) console.log(`expireFeaturedCampaigns: ${total} vencidos`);
  }
);

/** Destacados pagados con Play que Google reembolsó o anuló: se apagan (diario). */
exports.reconcileVoidedFeaturedPurchases = onSchedule(
  { schedule: "every day 05:20", timeZone: "America/Lima", region: "us-central1" },
  async () => {
    try {
      const r = await getFeatured().reconcileVoidedPurchases({ lookbackDays: 30 });
      if (r.applied > 0) console.log(`Destacados anulados por Play: ${r.applied} de ${r.seen}`);
    } catch (err) {
      if (err instanceof aiCredits.AiCreditsError && err.code === "PLAY_API_NOT_CONFIGURED") {
        console.warn("reconcileVoidedFeaturedPurchases: la API de Google Play aún no está configurada.");
        return;
      }
      throw err;
    }
  }
);


// ─────────────────────────────────────────────────────────────────────────────
// CAMBIAR DE CUENTA EN EL MISMO TELÉFONO (sin cerrar sesión y sin guardar contraseñas).
// Detalle del diseño en accountSwitch.js. Requiere que la cuenta de servicio de las funciones pueda
// firmar tokens (rol "Creador de tokens de cuenta de servicio"); si no, accountSwitchToken responde
// SWITCH_NOT_CONFIGURED y la app pide iniciar sesión de la forma normal.
// ─────────────────────────────────────────────────────────────────────────────
let cachedAccountSwitchApi = null;
function accountSwitchApi() {
  if (!cachedAccountSwitchApi) {
    cachedAccountSwitchApi = accountSwitch.createAccountSwitchApi({ db: admin.firestore(), adminAuth: admin.auth() });
  }
  return cachedAccountSwitchApi;
}

function callerIp(request) {
  const raw = request.rawRequest;
  const forwarded = String(raw?.headers?.["x-forwarded-for"] || "").split(",")[0].trim();
  return forwarded || raw?.ip || "sin-ip";
}

async function runAccountSwitchCall(fn) {
  try {
    return await fn();
  } catch (err) {
    if (err instanceof accountSwitch.AccountSwitchError) {
      throw new HttpsError(err.httpsCode, err.message, { code: err.code });
    }
    const text = String(err?.message || err || "");
    if (text.includes("signBlob") || text.includes("iam.serviceAccounts") || err?.code === "auth/insufficient-permission") {
      console.error("accountSwitch: la cuenta de servicio no puede firmar tokens personalizados:", text);
      throw new HttpsError("failed-precondition", "El cambio de cuenta aún no está activado en el servidor.", {
        code: "SWITCH_NOT_CONFIGURED",
      });
    }
    console.error("accountSwitch error:", err);
    throw new HttpsError("internal", "No se pudo cambiar de cuenta. Inténtalo de nuevo.", { code: "INTERNAL" });
  }
}

/** Con sesión (no invitado): guarda esta cuenta en el teléfono. data: { deviceLabel?, replaceKeyId? } */
exports.accountSwitchRegister = onCall({ region: "us-central1" }, async (request) => {
  const uid = request.auth?.uid;
  if (!uid || request.auth?.token?.firebase?.sign_in_provider === "anonymous") {
    throw new HttpsError("unauthenticated", "Inicia sesión con tu cuenta.", { code: "UNAUTHENTICATED" });
  }
  if (isRateLimited(`switchRegister:${uid}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.", { code: "RATE_LIMITED" });
  }
  return runAccountSwitchCall(() => accountSwitchApi().register(uid, request.data || {}));
});

/** Sin sesión o con otra cuenta: cambia a la cuenta de esa llave. data: { keyId, secret } */
exports.accountSwitchToken = onCall({ region: "us-central1" }, async (request) => {
  const keyId = String(request.data?.keyId || "").slice(0, 64);
  if (isRateLimited(`switchToken:ip:${callerIp(request)}`) || isRateLimited(`switchToken:key:${keyId}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.", { code: "RATE_LIMITED" });
  }
  return runAccountSwitchCall(() => accountSwitchApi().issueToken(request.data || {}));
});

/** Quita una cuenta guardada del teléfono. data: { keyId, secret? } */
exports.accountSwitchRevoke = onCall({ region: "us-central1" }, async (request) => {
  if (isRateLimited(`switchRevoke:ip:${callerIp(request)}`)) {
    throw new HttpsError("resource-exhausted", "Demasiados intentos. Espera un momento.", { code: "RATE_LIMITED" });
  }
  return runAccountSwitchCall(() => accountSwitchApi().revoke(request.auth?.uid || null, request.data || {}));
});
