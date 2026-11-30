const { onDocumentCreated, onDocumentUpdated, onDocumentWritten } = require("firebase-functions/v2/firestore");
const { onRequest, onCall, HttpsError } = require("firebase-functions/v2/https");
const admin = require("firebase-admin");
const identityGovernance = require("./identityGovernance");
const roleGovernance = require("./roleGovernance");
const marketplaceIndex = require("./marketplaceIndex");
const marketplaceProducts = require("./marketplaceProducts");
const geoLocation = require("./geoLocation");
const { onSchedule } = require("firebase-functions/v2/scheduler");

admin.initializeApp();

// Rate-limit simple en memoria por instancia (protección anti-abuso)
const rateLimitMap = new Map();
const RATE_LIMIT_WINDOW_MS = 60 * 1000;
const RATE_LIMIT_MAX_REQUESTS = 25;

function isRateLimited(key) {
  const now = Date.now();
  const entry = rateLimitMap.get(key) || { count: 0, resetAt: now + RATE_LIMIT_WINDOW_MS };
  if (now > entry.resetAt) {
    entry.count = 0;
    entry.resetAt = now + RATE_LIMIT_WINDOW_MS;
  }
  entry.count += 1;
  rateLimitMap.set(key, entry);
  return entry.count > RATE_LIMIT_MAX_REQUESTS;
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
 * Agente IA seguro de Nexi para el Sistema Hotelero.
 * Mantiene la API Key en Google Cloud Secret Manager y devuelve JSON estructurado
 * con respuesta natural + acción operativa ejecutable.
 */
exports.nexiHotelAgent = onRequest(
  {
    region: "us-central1",
    cors: true,
    timeoutSeconds: 30,
    memory: "256MiB",
  },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }

    try {
      // 1. Verificar identidad del cliente (Firebase Auth Token si existe, o validación de app + rate limit)
      let callerKey = req.ip || "unknown";
      const authHeader = req.headers.authorization || "";
      if (authHeader.startsWith("Bearer ")) {
        const idToken = authHeader.substring(7).trim();
        try {
          const decoded = await admin.auth().verifyIdToken(idToken);
          callerKey = `uid:${decoded.uid}`;
        } catch (authErr) {
          console.warn("Token inválido en nexiHotelAgent:", authErr.message);
          res.status(401).json({ ok: false, error: "Token de autenticación inválido" });
          return;
        }
      } else {
        const appHeader = req.headers["x-nexur-app"];
        if (appHeader !== "com.naxor.app" && appHeader !== "com.gomezmart.app") {
          res.status(403).json({ ok: false, error: "Cliente no autorizado" });
          return;
        }
      }

      if (isRateLimited(callerKey)) {
        res.status(429).json({ ok: false, error: "Demasiadas consultas seguidas. Espera un momento." });
        return;
      }

      const { message, hotelSnapshot, history } = req.body || {};
      if (!message || typeof message !== "string" || !message.trim()) {
        res.status(400).json({ ok: false, error: "Falta el mensaje del usuario" });
        return;
      }

      const apiKey = process.env.GEMINI_API_KEY;
      if (!apiKey) {
        res.status(500).json({ ok: false, error: "GEMINI_API_KEY no configurado en variables de entorno" });
        return;
      }

      // 2. Armar conversación multi-turno limpia (máximo últimos 10 mensajes)
      const contents = [];
      if (Array.isArray(history)) {
        const recent = history.slice(-10);
        for (const turn of recent) {
          if (turn && (turn.role === "user" || turn.role === "model") && typeof turn.text === "string" && turn.text.trim()) {
            contents.push({
              role: turn.role,
              parts: [{ text: turn.text.trim().slice(0, 600) }],
            });
          }
        }
      }

      const userPromptWithContext = [
        "ESTADO ACTUAL DEL HOTEL (datos reales en tiempo real):",
        typeof hotelSnapshot === "string" ? hotelSnapshot.slice(0, 6000) : "Sin datos",
        "",
        `MENSAJE DEL USUARIO: ${message.trim().slice(0, 1000)}`,
      ].join("\n");

      contents.push({
        role: "user",
        parts: [{ text: userPromptWithContext }],
      });

      // 3. Llamar a Gemini con cascada automática de modelos rápidos
      const models = ["gemini-2.5-flash", "gemini-2.0-flash", "gemini-1.5-flash"];
      let aiResult = null;
      let usedModel = null;
      let lastError = null;

      for (const model of models) {
        try {
          aiResult = await callGeminiModel(apiKey, model, contents);
          usedModel = model;
          break;
        } catch (err) {
          lastError = err;
          console.warn(`Modelo ${model} falló en nexiHotelAgent:`, err.message);
        }
      }

      if (!aiResult) {
        console.error("Todos los modelos Gemini fallaron:", lastError?.message);
        res.status(502).json({ ok: false, error: "Servicio de IA temporalmente no disponible" });
        return;
      }

      res.status(200).json({
        ok: true,
        model: usedModel,
        reply: aiResult.reply || "Listo.",
        mood: aiResult.mood || "NEUTRAL",
        action: aiResult.action || { type: "NONE" },
      });
    } catch (error) {
      console.error("Error inesperado en nexiHotelAgent:", error);
      res.status(500).json({ ok: false, error: "Error interno del agente IA" });
    }
  }
);

const NEXI_VERTEX_PROJECT = process.env.GCLOUD_PROJECT || "naxor-9d571";
const NEXI_VERTEX_DEFAULT_MODELS = ["gemini-3.5-flash-lite", "gemini-4-hydrogen"];
const NEXI_MODEL_NAME_REGEX = /^gemini-[a-z0-9.-]{2,48}$/i;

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
  },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }

    try {
      const authHeader = req.headers.authorization || "";
      if (!authHeader.startsWith("Bearer ")) {
        res.status(401).json({ ok: false, error: "Se requiere sesión autenticada de Firebase" });
        return;
      }

      const idToken = authHeader.substring(7).trim();
      let decoded;
      try {
        decoded = await admin.auth().verifyIdToken(idToken);
      } catch (authErr) {
        console.warn("Token inválido en nexiAiProxy:", authErr.message);
        res.status(401).json({ ok: false, error: "Token de autenticación inválido o expirado" });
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

      const safePrompt = prompt.trim().slice(0, 24000);
      const models = [];
      if (typeof preferredModel === "string" && NEXI_MODEL_NAME_REGEX.test(preferredModel.trim())) {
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
        error: lastErr?.message || "Servicio Vertex AI temporalmente no disponible",
      });
    } catch (error) {
      console.error("Error inesperado en nexiAiProxy:", error);
      res.status(500).json({ ok: false, error: "Error interno del proxy de Nexi IA" });
    }
  }
);

const PRODUCT_STUDIO_IMAGE_MODELS = [
  "gemini-2.5-flash-image",
  "gemini-2.5-flash-image-preview",
];

/**
 * Plan Empresarial (VIP_30) verificable en servidor: el Estudio IA es solo para ese plan. NO se usa `planTier`/`planExpiresAt` porque el
 * cliente puede escribirlos en `users/{uid}`. Solo cuentan campos que las reglas
 * de Firestore bloquean al cliente (reservedAuthorityFields):
 *  - `courtesy_plan_tier` + `courtesy_expires_at` (otorgados desde el panel Super Admin).
 *  - `verified_plan_tier` + `verified_plan_expires_at` (reservado para cuando exista la
 *    verificación de compras de Google Play en servidor; hay que añadirlos a
 *    reservedAuthorityFields antes de usarlos).
 */
function hasTrustedEnterprisePlan(userData) {
  const now = Date.now();
  const isActiveEnterprise = (tierRaw, expiresRaw) => {
    const tier = String(tierRaw || "").trim().toUpperCase();
    const expiresAt = Number(expiresRaw || 0);
    return tier === "VIP_30" && Number.isFinite(expiresAt) && expiresAt > now;
  };
  return (
    isActiveEnterprise(userData.courtesy_plan_tier, userData.courtesy_expires_at) ||
    isActiveEnterprise(userData.verified_plan_tier, userData.verified_plan_expires_at)
  );
}

// Cada generación crea 3 imágenes en Vertex AI (~US$0.12): 6 al día ≈ US$0.70 máx. por usuario.
const PRODUCT_STUDIO_DAILY_LIMIT = 6;

/**
 * Cupo diario persistente por usuario (sobrevive a reinicios y a varias instancias,
 * a diferencia de `isRateLimited`, que vive en memoria). Documento solo de servidor:
 * `ai_usage/{uid}_productStudio_{YYYY-MM-DD}`; las reglas no dan acceso al cliente.
 */
async function consumeProductStudioDailyQuota(uid) {
  const day = new Date().toISOString().slice(0, 10);
  const ref = admin.firestore().collection("ai_usage").doc(`${uid}_productStudio_${day}`);
  try {
    return await admin.firestore().runTransaction(async (tx) => {
      const snap = await tx.get(ref);
      const used = snap.exists ? Number(snap.get("count") || 0) : 0;
      if (used >= PRODUCT_STUDIO_DAILY_LIMIT) {
        return { allowed: false, used };
      }
      tx.set(
        ref,
        {
          uid,
          feature: "productStudio",
          day,
          count: used + 1,
          updatedAt: admin.firestore.FieldValue.serverTimestamp(),
        },
        { merge: true }
      );
      return { allowed: true, used: used + 1 };
    });
  } catch (err) {
    // Si Firestore falla, no bloqueamos: queda el límite en memoria como respaldo.
    console.warn("No se pudo registrar el cupo del Estudio IA:", err.message);
    return { allowed: true, used: -1 };
  }
}

async function callVertexImageStudioVariant(accessToken, model, base64Image, mimeType, prompt, aspectRatio) {
  const endpoint = `https://aiplatform.googleapis.com/v1/projects/${encodeURIComponent(
    NEXI_VERTEX_PROJECT
  )}/locations/global/publishers/google/models/${encodeURIComponent(model)}:generateContent`;

  const body = {
    contents: [
      {
        role: "user",
        parts: [
          {
            inlineData: {
              mimeType: mimeType || "image/jpeg",
              data: base64Image,
            },
          },
          { text: prompt },
        ],
      },
    ],
    generationConfig: {
      responseModalities: ["IMAGE"],
      temperature: 0.35,
      imageConfig: {
        aspectRatio: aspectRatio === "16:9" ? "16:9" : "1:1",
      },
    },
  };

  const controller = new AbortController();
  const timeout = setTimeout(() => controller.abort(), 38000);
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
    const parts = parsed?.candidates?.[0]?.content?.parts || [];
    for (const part of parts) {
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
 * Estudio Fotográfico IA para Productos GoMezMart.
 * Transforma la foto real del producto en hasta 3 variantes comerciales ultra-fieles
 * (Estudio limpio, Presentación comercial y Escena realista) respetando el formato 1:1 (cuadrado) o 16:9 (horizontal).
 *
 * Control de plan:
 * - Por defecto abierto gratis para pruebas (`product_ai_studio_pro_only = false`).
 * - Al activar `product_ai_studio_pro_only = true` en `app_config/system_settings`,
 *   se restringe automáticamente a planes PRO_15 y VIP_30 sin actualizar la APK.
 */
exports.generateProductStudioPhotos = onRequest(
  {
    region: "us-central1",
    cors: true,
    timeoutSeconds: 60,
    memory: "512MiB",
  },
  async (req, res) => {
    if (req.method !== "POST") {
      res.status(405).json({ ok: false, error: "Método no permitido" });
      return;
    }

    try {
      const authHeader = req.headers.authorization || "";
      if (!authHeader.startsWith("Bearer ")) {
        res.status(401).json({ ok: false, error: "Inicia sesión para usar el Estudio Fotográfico IA" });
        return;
      }

      const idToken = authHeader.substring(7).trim();
      let decoded;
      try {
        decoded = await admin.auth().verifyIdToken(idToken);
      } catch (authErr) {
        console.warn("Token inválido en generateProductStudioPhotos:", authErr.message);
        res.status(401).json({ ok: false, error: "Sesión inválida o expirada" });
        return;
      }

      const callerKey = `prodStudio:${decoded.uid}`;
      if (isRateLimited(callerKey)) {
        res.status(429).json({ ok: false, error: "Demasiadas generaciones seguidas. Espera un momento." });
        return;
      }

      // Solo plan Empresarial: cada generación tiene costo real en Vertex AI. Ya no depende del
      // flag product_ai_studio_pro_only de app_config (podía quedar en false desde las pruebas).
      {
        const userSnap = await admin.firestore().collection("users").doc(decoded.uid).get();
        const userData = userSnap.exists ? userSnap.data() || {} : {};
        if (!hasTrustedEnterprisePlan(userData)) {
          res.status(403).json({
            ok: false,
            code: "PRO_REQUIRED",
            error: "El Estudio Fotográfico IA está disponible solo en el Plan Empresarial.",
          });
          return;
        }
      }

      const quota = await consumeProductStudioDailyQuota(decoded.uid);
      if (!quota.allowed) {
        res.status(429).json({
          ok: false,
          code: "DAILY_LIMIT",
          error: "Llegaste al límite diario del Estudio Fotográfico IA. Vuelve a intentarlo mañana.",
        });
        return;
      }

      const {
        imageBase64,
        mimeType = "image/jpeg",
        productName = "",
        category = "",
        aspectRatio = "1:1",
      } = req.body || {};

      if (!imageBase64 || typeof imageBase64 !== "string" || imageBase64.length < 200) {
        res.status(400).json({ ok: false, error: "Falta la imagen base del producto" });
        return;
      }
      if (imageBase64.length > 4_200_000) {
        res.status(413).json({ ok: false, error: "Imagen demasiado grande; comprímela antes de enviar" });
        return;
      }

      const safeName = String(productName || "producto comercial").trim().slice(0, 90);
      const safeCat = String(category || "tienda general").trim().slice(0, 60);
      const safeRatio = aspectRatio === "16:9" ? "16:9" : "1:1";

      const sharedFidelityDirectives =
        `PRODUCT RECOGNITION & AUTHENTICITY DIRECTIVE: Carefully inspect the uploaded reference photo. ` +
        `Read and analyze all visible brand logos, brand names, product typography, graphic elements, and color palettes on the packaging or item. ` +
        `Cross-reference with the given product context: "${safeName}" (category: "${safeCat}") to recognize the exact real-world commercial product. ` +
        `Faithfully preserve the exact authentic design, bottle/flacon shape, cap geometry, liquid color, physical materials, and real brand identity of this specific commercial item. ` +
        `STRICT NO-FAKE-TEXT RULE: Absolutely DO NOT invent or generate fake text, blurry gibberish lettering, simulated paragraphs, faux slogans, or watermarks. Only render the legitimate original logos and product markings that belong to the authentic brand. Background and surroundings must remain 100% clean and free of random typography or floating badges. ` +
        `FRAMING: Keep comfortable, generous breathing margins so the product and packaging are completely visible and never cropped by the edges. Aspect ratio: ${safeRatio}.`;

      const variantSpecs = [
        {
          id: "product_and_box",
          label: "Producto y Caja",
          subtitle: "Producto desempacado junto a su caja en fondo blanco",
          prompt:
            `High-end commercial e-commerce studio catalog photograph displaying BOTH the unboxed physical product AND its authentic retail packaging box side by side on a seamless pure white studio background (#FFFFFF). ` +
            `COMPOSITION: Unbox the product from the packaging. Place the actual physical product (e.g. the authentic perfume bottle/flacon with its genuine glass shape, sprayer, liquid tone, and cap) standing proudly in the front-midground, and place its original packaging box standing neatly right next to or slightly behind it. ` +
            `If the reference photo shows only the outer box, accurately recognize the product brand and model from the text/design on the box and render the genuine, authentic bottle/item that belongs inside that exact packaging. Both the item and its box must look pristine, crisp, and high-end. ` +
            `LIGHTING: Soft commercial studio softbox lighting with gentle, realistic contact shadows on the floor. Perfectly clean white background (#FFFFFF). ${sharedFidelityDirectives}`,
        },
        {
          id: "solo_product_front",
          label: "Solo Producto",
          subtitle: "Toma frontal pura del producto sin caja en fondo blanco",
          prompt:
            `Flawless commercial catalog studio photograph featuring ONLY the unboxed physical product itself, completely WITHOUT any packaging box, carton, or external accessories, on a seamless pure white studio background (#FFFFFF). ` +
            `COMPOSITION & ANGLE: Pure direct eye-level frontal view (0-degree straight-on view, centered and symmetrical). ` +
            `Showcase the authentic physical product extracted from its box (e.g. the authentic perfume bottle with its genuine glass silhouette, liquid hue, metallic accents, and cap). ` +
            `Rich material realism: crisp glass transparency, realistic reflections, tactile textures, and subtle natural contact shadow beneath the product. Zero packaging box in this shot. ${sharedFidelityDirectives}`,
        },
        {
          id: "lifestyle_angled_scene",
          label: "Ángulo y Escenario",
          subtitle: "Toma en ángulo 3/4 en ambiente realista de tu rubro",
          prompt:
            `Premium editorial lifestyle commercial photograph capturing the authentic product at an elegant dynamic 3/4 perspective angle (three-quarter view) placed in an authentic, high-end real-world setting tailored to "${safeCat}" and "${safeName}". ` +
            `ANGLE: Dynamic 3/4 perspective angle showing depth, dimensional contours, and sculptural form of the product (not a flat front view). ` +
            `ENVIRONMENT: Set the product naturally on a stylish, realistic surface suited for "${safeCat}" (such as a luxury light marble vanity, minimalist travertine tray, or warm clean oak countertop with gentle natural morning daylight). ` +
            `Aesthetic shallow depth-of-field with creamy, subtle background blur (bokeh). The unboxed physical product is the unmistakable sharp focal hero. Clean, clutter-free luxury editorial aesthetic. ${sharedFidelityDirectives}`,
        },
      ];

      const tokenObj = await admin.credential.applicationDefault().getAccessToken();
      const accessToken = tokenObj && tokenObj.access_token;
      if (!accessToken) {
        throw new Error("No se pudo obtener token OAuth ADC del servidor");
      }

      const settled = await Promise.allSettled(
        variantSpecs.map(async (spec) => {
          let lastError = null;
          for (const model of PRODUCT_STUDIO_IMAGE_MODELS) {
            try {
              const generated = await callVertexImageStudioVariant(
                accessToken,
                model,
                imageBase64,
                mimeType,
                spec.prompt,
                safeRatio
              );
              return {
                id: spec.id,
                label: spec.label,
                subtitle: spec.subtitle,
                model,
                mimeType: generated.mimeType,
                base64: generated.base64,
              };
            } catch (err) {
              lastError = err;
              console.warn(`Studio IA (${spec.id}) fallo con ${model}:`, err.message);
            }
          }
          throw lastError || new Error("No se pudo generar esta variante");
        })
      );

      const variants = settled
        .filter((r) => r.status === "fulfilled" && r.value)
        .map((r) => r.value);

      if (variants.length === 0) {
        const firstReason =
          settled.find((r) => r.status === "rejected")?.reason?.message ||
          "No se pudieron generar imágenes en este momento";
        res.status(502).json({ ok: false, error: firstReason });
        return;
      }

      res.status(200).json({
        ok: true,
        aspectRatio: safeRatio,
        proOnlyEnforced: true,
        variants,
      });
    } catch (error) {
      console.error("Error inesperado en generateProductStudioPhotos:", error);
      res.status(500).json({ ok: false, error: "Error interno del Estudio Fotográfico IA" });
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

      let channelId = "gomezmart_chats";
      if (type === "order") channelId = "gomezmart_orders";
      else if (type === "sale") channelId = "gomezmart_sales";
      else if (type === "request") channelId = "gomezmart_system";
      else if (
        type === "store_update" ||
        type === "support_reply" ||
        type === "moderation" ||
        type === "system_announcement" ||
        type === "courtesy_gift"
      ) {
        channelId = "gomezmart_announcements_v2";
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
            sound: "default",
            defaultSound: true,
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

      const usersSnap = await db.collection("users").get();
      const tokens = [];
      usersSnap.forEach((uDoc) => {
        if (targetUids && !targetUids.has(uDoc.id)) return;
        const uData = uDoc.data();
        if (uData?.is_banned === true) return;
        const token = typeof uData?.fcmToken === "string" ? uData.fcmToken.trim() : "";
        if (token) tokens.push(token);
      });

      const uniqueTokens = Array.from(new Set(tokens));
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
              channelId: "gomezmart_announcements_v2",
              sound: "default",
              defaultSound: true,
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
    if (afterTier !== "PRO_15" && afterTier !== "VIP_30") return;

    const afterExpiresAt = Number(after.courtesy_expires_at || 0);
    const now = Date.now();
    if (!Number.isFinite(afterExpiresAt) || afterExpiresAt <= now) return;

    const beforeTier = String(before.courtesy_plan_tier || "").trim().toUpperCase();
    const beforeExpiresAt = Number(before.courtesy_expires_at || 0);
    const beforeGrantedAt = Number(before.courtesy_granted_at || 0);
    const afterGrantedAt = Number(after.courtesy_granted_at || 0);

    const tierRank = { FREE: 0, PRO_15: 1, VIP_30: 2 };
    const wasActive =
      (beforeTier === "PRO_15" || beforeTier === "VIP_30") &&
      Number.isFinite(beforeExpiresAt) &&
      beforeExpiresAt > now;

    const upgraded = (tierRank[afterTier] || 0) > (wasActive ? tierRank[beforeTier] || 0 : 0);
    const extended = afterExpiresAt > beforeExpiresAt + 60 * 1000;
    const reGranted = afterGrantedAt > 0 && afterGrantedAt !== beforeGrantedAt;

    if (wasActive && !upgraded && !extended && !reGranted) {
      return;
    }

    const daysLeft = Math.max(1, Math.ceil((afterExpiresAt - now) / (24 * 60 * 60 * 1000)));
    const isVip = afterTier === "VIP_30";
    const planLabel = isVip ? "Plan Empresarial VIP 👑" : "Plan Profesional 🛡️";
    const storageLabel = isVip ? "1.5 GB" : "250 MB";
    const nexiQuota = isVip ? "50 consultas/día" : "10 consultas/día";
    const customMsg = String(after.courtesy_message || "").trim();
    const grantedBy = String(after.courtesy_granted_by || "Equipo GoMezMart").trim();

    const title = isVip
      ? `👑 ¡Regalo VIP activado por ${daysLeft} días!`
      : `🎁 ¡Regalo Pro activado por ${daysLeft} días!`;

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
    lines.push(`• 🤖 Copiloto Nexi IA habilitado (${nexiQuota})`);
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
 * 6) PUSH INSTANTÁNEO FCM HTTP v1 PARA BUZÓN DE CHAT (`chat_inbox/{recipientUid}/pending/{messageId}`)
 * Despierta el dispositivo del receptor en < 300ms (incluso app cerrada o bloqueada) para
 * descargar el mensaje a Room y emitir el ACK `DELIVERED` (✓✓) al emisor.
 */
exports.onChatInboxMessageCreated = onDocumentCreated(
  "chat_inbox/{recipientUid}/pending/{messageId}",
  async (event) => {
    const data = event.data?.data();
    const recipientUid = event.params.recipientUid;
    const messageId = event.params.messageId;

    if (!data || !recipientUid) return;

    try {
      const userSnap = await admin.firestore().collection("users").doc(recipientUid).get();
      const userData = userSnap.data() || {};
      const fcmToken = userData.fcmToken || "";

      const senderName = String(data.senderName || "Alguien").trim();
      const senderId = String(data.senderId || "").trim();
      const senderPhoto = String(data.senderPhoto || "").trim();
      const chatId = String(data.chatId || "").trim();
      const messageType = String(data.messageType || "TEXT").toUpperCase();
      const requestStatus = String(data.requestStatus || "ACCEPTED").toUpperCase();
      const rawText = String(data.message || "").trim();

      let previewBody = rawText;
      if (messageType === "IMAGE") previewBody = "📷 Foto";
      else if (messageType === "PRODUCT_CARD") previewBody = rawText ? `🛍️ ${rawText}` : "🛍️ Producto";
      else if (messageType === "ORDER_ALERT") previewBody = rawText ? `📦 ${rawText}` : "📦 Pedido";
      if (!previewBody) previewBody = "Tienes un nuevo mensaje";

      const title =
        requestStatus === "PENDING"
          ? `📩 Solicitud de mensaje de ${senderName}`
          : `Nuevo mensaje de ${senderName} 💬`;

      const payloadBase = {
        notification: {
          title,
          body: previewBody,
        },
        data: {
          type: "chat",
          title,
          message: previewBody,
          chatId,
          senderId,
          senderName,
          senderPhoto,
          messageId: String(messageId || ""),
        },
        android: {
          priority: "high",
          ttl: 24 * 60 * 60 * 1000,
          notification: {
            channelId: "gomezmart_chats",
            sound: "default",
            defaultSound: true,
            defaultVibrateTimings: true,
            icon: "ic_notification_gomezmart",
          },
        },
      };

      const messagePayload = fcmToken
        ? { ...payloadBase, token: fcmToken }
        : { ...payloadBase, topic: `user_${recipientUid}` };

      const resp = await admin.messaging().send(messagePayload);
      console.log(`Push chat FCM v1 enviado a ${recipientUid} (msg=${messageId}):`, resp);
    } catch (error) {
      console.error(`Error en onChatInboxMessageCreated(${recipientUid}/${messageId}):`, error);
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

    const after = event.data?.after?.data();
    const dirRef = admin.firestore().collection("user_directory").doc(uid);

    if (!after) {
      await dirRef.delete().catch(() => {});
      return;
    }

    const accountStatus = String(after.accountStatus || "ACTIVE").toUpperCase();
    const isBanned = Boolean(after.is_banned || after.isBanned);
    const allowDirectorySearch =
      after.allowDirectorySearch !== undefined ? Boolean(after.allowDirectorySearch) : true;

    if (
      isBanned ||
      !allowDirectorySearch ||
      accountStatus === "DELETED" ||
      accountStatus === "MERGED" ||
      accountStatus === "ONBOARDING"
    ) {
      await dirRef.delete().catch(() => {});
      return;
    }

    const email = identityGovernance.normalizeEmail(after.email || after.user_email || "");
    const rawName = identityGovernance.resolveCanonicalUserName(after);
    const displayName = rawName || (email ? email.split("@")[0] : "");
    if (identityGovernance.isPlaceholderName(displayName)) {
      await dirRef.delete().catch(() => {});
      return;
    }

    // Auto-curación idempotente: si `users/{uid}` tiene deriva entre `name`, `user_full_name`,
    // `displayName` y `fullName`, alinear los 4 alias en `users/{uid}` y `users/{uid}/profile/info`
    // (guarda anti-bucle: solo escribe cuando realmente difieren).
    if (identityGovernance.hasNameFieldDrift(after, displayName)) {
      const namePatch = identityGovernance.buildCanonicalNamePatch(displayName);
      if (Object.keys(namePatch).length > 0) {
        const userRef = admin.firestore().collection("users").doc(uid);
        await Promise.all([
          userRef.set(namePatch, { merge: true }).catch(() => {}),
          userRef.collection("profile").doc("info").set(namePatch, { merge: true }).catch(() => {}),
        ]);
      }
    }

    const username = String(after.username || "").trim().toLowerCase();
    const photoUrl = String(
      after.photoUrl || after.profilePhoto || after.user_photo_url || after.photo || ""
    ).trim();
    const accountRole = String(after.accountRole || "").trim().toUpperCase();
    const businessTitle = String(after.roleLabel || after.businessTitle || "Comprador").trim() || "Comprador";
    const roleShortLabel = String(
      after.roleShortLabel ||
        (accountRole === "BUSINESS_OWNER"
          ? "DUEÑO DE NEGOCIO"
          : accountRole === "COLLABORATOR"
            ? "COLABORADOR"
            : "COMPRADOR")
    ).trim();
    const businessLogoUrl = String(after.businessLogoUrl || after.logoUrl || "").trim();
    const primaryBusinessType = String(after.primaryBusinessType || "").trim().toUpperCase();
    const primaryBusinessName = String(after.primaryBusinessName || "").trim();
    const primaryBusinessOnline = Boolean(after.primaryBusinessOnline);
    const primaryBusinessOwnerUid = String(
      after.primaryBusinessOwnerUid || (primaryBusinessOnline ? uid : "")
    ).trim();
    const publishedStoresCount = Number(
      after.publishedStoresCount !== undefined
        ? after.publishedStoresCount
        : primaryBusinessOnline
          ? 1
          : 0
    );
    const isBusiness = accountRole
      ? accountRole !== "BUYER"
      : primaryBusinessOnline ||
        /dueño|colaborador|gestionando|gestor|titular|tienda|negocio/i.test(businessTitle);
    const shareContactWithFriends = Boolean(after.shareContactWithFriends);
    const messagePrivacy = String(after.messagePrivacy || "EVERYONE_WITH_REQUEST");
    const planAndVerif = identityGovernance.resolvePublicPlanAndVerification(after, Date.now());
    const isVerified = planAndVerif.isVerified;

    const publicBusinessForSearch = primaryBusinessOnline ? primaryBusinessName : "";
    const safeHandleForSearch = identityGovernance.isSafePublicHandle(username, email)
      ? username
      : "";
    const { normalized, prefixes } = identityGovernance.buildDirectorySearchPrefixes(
      displayName,
      publicBusinessForSearch,
      safeHandleForSearch
    );

    await dirRef.set(
      {
        uid,
        displayName,
        username,
        nameNormalized: normalized,
        searchPrefixes: prefixes,
        photoUrl,
        accountRole: accountRole || (isBusiness ? "BUSINESS_OWNER" : "BUYER"),
        roleLabel: businessTitle,
        roleShortLabel,
        businessTitle,
        businessLogoUrl,
        primaryBusinessType,
        primaryBusinessName,
        primaryBusinessOnline,
        primaryBusinessOwnerUid,
        publishedStoresCount,
        isBusiness,
        allowDirectorySearch: true,
        shareContactWithFriends,
        messagePrivacy,
        accountStatus: "ACTIVE",
        publicPlanTier: planAndVerif.publicPlanTier,
        publicPlanExpiresAt: planAndVerif.publicPlanExpiresAt,
        verificationStatus: planAndVerif.verificationStatus,
        isVerified,
        isBanned: false,
        updatedAt: Date.now(),
      },
      { merge: true }
    );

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
  const payload = request.data || {};
  const db = admin.firestore();
  const now = Date.now();

  const authUser = await admin.auth().getUser(uid);
  const email = identityGovernance.normalizeEmail(payload.email || authUser.email || "");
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
    const userSnap = await tx.get(userRef);
    const currentData = userSnap.data() || {};
    const previousHandle = String(currentData.username || "").trim().toLowerCase();
    const previousPhoneE164 = String(currentData.phoneE164 || "").trim();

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

    // Liberar handle y phone claim anteriores si cambiaron
    if (previousHandle && previousHandle !== finalHandle) {
      tx.delete(db.collection("usernames").doc(previousHandle));
    }
    if (previousPhoneE164 && previousPhoneE164 !== phoneE164) {
      const prevClaimId = `phone_${identityGovernance.sha256Hex(previousPhoneE164)}`;
      tx.delete(db.collection("identity_claims").doc(prevClaimId));
    }

    tx.set(
      db.collection("usernames").doc(finalHandle),
      { uid, handle: finalHandle, updatedAt: now },
      { merge: true }
    );

    if (phoneClaimRef) {
      tx.set(phoneClaimRef, { uid, type: "PHONE_E164", updatedAt: now }, { merge: true });
    }
    if (email) {
      const emailClaimId = `email_${identityGovernance.sha256Hex(email)}`;
      tx.set(
        db.collection("identity_claims").doc(emailClaimId),
        { uid, type: "EMAIL", updatedAt: now },
        { merge: true }
      );
    }

    const hasExplicitPhone = Object.prototype.hasOwnProperty.call(payload, "phone");
    const userPayload = {
      uid,
      username: finalHandle,
      accountStatus: "ACTIVE",
      ...(phoneE164
        ? { phone: phoneE164, user_phone: phoneE164, phoneE164 }
        : hasExplicitPhone
          ? { phone: "", user_phone: "", phoneE164: "" }
          : {}),
      ...(email ? { email, user_email: email } : {}),
      ...identityGovernance.buildCanonicalNamePatch(displayName),
      updatedAt: now,
    };

    tx.set(userRef, userPayload, { merge: true });
    tx.set(
      userRef.collection("profile").doc("info"),
      userPayload,
      { merge: true }
    );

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
  const userData = userSnap.data() || {};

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
    const batch = db.batch();
    statusSnap.docs.forEach((doc) => {
      batch.set(
        doc.ref,
        {
          deletedParticipants: { [uid]: true },
          updatedAt: now,
        },
        { merge: true }
      );
    });
    if (!statusSnap.empty) await batch.commit();
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) chat_status tombstone warning:`, err);
  }

  // 4. Eliminar llaves de acceso asociadas
  try {
    const [byOwner, byUid] = await Promise.all([
      db.collection("access_keys").where("ownerId", "==", uid).get(),
      db.collection("access_keys").where("uid", "==", uid).get(),
    ]);
    const batch = db.batch();
    byOwner.docs.forEach((d) => batch.delete(d.ref));
    byUid.docs.forEach((d) => batch.delete(d.ref));
    if (!byOwner.empty || !byUid.empty) await batch.commit();
  } catch (err) {
    console.warn(`deleteMyAccount(${uid}) access_keys cleanup warning:`, err);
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
  const [userSnap, subcolInfo] = await Promise.all([
    userRef.get(),
    identityGovernance.inspectUserSubcollections(db, cleanTargetUid),
  ]);
  const userData = userSnap.data() || {};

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
      const pData = primarySnap.data() || {};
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

  const sourceData = sourceSnap.data() || {};
  const targetData = targetSnap.data() || {};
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
    targetPatch.updatedAt = now;
    await Promise.all([
      db.collection("users").doc(targetUid).set(targetPatch, { merge: true }),
      db.collection("users").doc(targetUid).collection("profile").doc("info").set(targetPatch, { merge: true }),
    ]);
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
    const userData = userSnap.data() || {};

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
      ...(email ? { email, user_email: email } : {}),
      ...(phoneE164 ? { phone: phoneE164, user_phone: phoneE164, phoneE164 } : {}),
      ...(photoUrl ? { photoUrl, user_photo_url: photoUrl } : {}),
      updatedAt: now,
    };

    await Promise.all([
      userRef.set(patch, { merge: true }),
      userRef.collection("profile").doc("info").set(patch, { merge: true }),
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
          const usersByEmail = await db.collection("users").where("email", "==", kEmail).limit(3).get();
          usersByEmail.docs.forEach((d) => {
            if (d.id !== uid) collabUids.add(d.id);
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
        const usersByEmail = await db.collection("users").where("email", "==", email).limit(5).get();
        usersByEmail.docs.forEach((d) => candidateUids.add(d.id));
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
    ] = await Promise.all([
      db.collection("users").doc(targetUid).get(),
      db.collection("users").doc(targetUid).collection("profile").doc("info").get(),
      db.collection("users").doc(targetUid).collection("settings").get(),
      db.collection("users").doc(callerUid).collection("friends").doc(targetUid).get(),
      db.collection("users").doc(targetUid).collection("friends").doc(callerUid).get(),
    ]);

    const mainData = targetUserSnap.exists ? targetUserSnap.data() || {} : {};
    const profileData = targetProfileSnap.exists ? targetProfileSnap.data() || {} : {};

    const personalEmail = String(
      profileData.email || mainData.email || mainData.user_email || ""
    ).trim();
    const personalPhone = String(
      profileData.phone ||
        profileData.phoneE164 ||
        mainData.phone ||
        mainData.phoneE164 ||
        mainData.user_phone ||
        ""
    ).trim();
    const shareContactWithFriends = Boolean(
      profileData.shareContactWithFriends !== undefined
        ? profileData.shareContactWithFriends
        : mainData.shareContactWithFriends
    );

    const isSelf = callerUid === targetUid;
    const isFriend = !isSelf && (callerFriendSnap.exists || targetFriendSnap.exists);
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
exports.onMarketplaceHotelRoomWritten = onMarketplaceProductWritten("hotel_rooms");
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

exports.purgeMarketplaceProductTombstones = onSchedule(
  { schedule: "every day 04:00", timeZone: "America/Lima", region: "us-central1" },
  async () => {
    const result = await marketplaceProducts.purgeTombstones(admin.firestore());
    if (result.deleted > 0) console.log(`marketplace_products: ${result.deleted} lápidas borradas`);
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
  },
  async (req, res) => {
    try {
      const clientKey = `geo_${geoLocation.extractClientIp(req) || "unknown"}`;
      if (isRateLimited(clientKey)) {
        res.status(429).json({ ok: false, error: "rate_limited" });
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
    const hasActivePlan =
      planState.publicPlanTier === "PRO_15" || planState.publicPlanTier === "VIP_30";

    const isApproved = nextStatus === "APPROVED";
    const isRevoked = nextStatus === "REVOKED";
    const effectiveVerifiedNow = isApproved && hasActivePlan;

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
        ? `Felicidades, la insignia azul oficial (✓) ya está activa en ${targetDesc}. Se mantendrá visible mientras tu Plan Pro o Premium siga vigente.`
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






