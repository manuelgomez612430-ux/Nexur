/**
 * Estudio IA de productos: análisis de la foto (datos para el formulario) y prompts de las
 * fotos comerciales con ese contexto. Todo puro y testeable (ver test/productStudio.test.js).
 *
 * Objetivo: que la IA de imagen sepa QUÉ producto es (marca, modelo, presentación, textos
 * impresos) y no invente envases. Si en las fotos solo se ve la caja, se fotografía la caja.
 */

const PACKAGING = Object.freeze({
  PRODUCT_ONLY: "PRODUCT_ONLY",
  BOX_ONLY: "BOX_ONLY",
  PRODUCT_AND_BOX: "PRODUCT_AND_BOX",
});

const MAX_PHOTOS = 3;
const ANALYSIS_DAILY_LIMIT = 30;

/** Esquema JSON que Vertex debe devolver en el análisis. */
const ANALYSIS_RESPONSE_SCHEMA = {
  type: "OBJECT",
  properties: {
    productName: { type: "STRING" },
    brand: { type: "STRING" },
    model: { type: "STRING" },
    category: { type: "STRING" },
    description: { type: "STRING" },
    priceMinPen: { type: "NUMBER" },
    priceMaxPen: { type: "NUMBER" },
    priceSuggestedPen: { type: "NUMBER" },
    packaging: { type: "STRING", enum: Object.values(PACKAGING) },
    visualDetails: { type: "STRING" },
    visibleTexts: { type: "ARRAY", items: { type: "STRING" } },
    confidence: { type: "NUMBER" },
  },
  required: ["productName", "category", "description", "packaging", "confidence"],
};

function buildAnalysisPrompt({ imageCount, hintName, hintCategory }) {
  const hints = [];
  if (hintName) hints.push(`The seller typed this name: "${String(hintName).slice(0, 90)}".`);
  if (hintCategory) hints.push(`The seller typed this category: "${String(hintCategory).slice(0, 60)}".`);
  return (
    `You are a retail catalog expert for a marketplace in Peru. Look at the ${imageCount} photo(s) of ONE product ` +
    `(different angles of the same item) and identify it precisely. ${hints.join(" ")}\n` +
    `Return JSON with:\n` +
    `- productName: short commercial name in Spanish as sold in Peru, including brand, model/line and size if visible ` +
    `(e.g. "Perfume Zentro Yanbal 100 ml"). Max 70 characters. Never invent a brand that is not visible.\n` +
    `- brand and model: exactly as printed; empty string if not visible.\n` +
    `- category: one short Spanish retail category (e.g. "Perfumes", "Cuidado personal", "Abarrotes", "Electrónica", "Ropa").\n` +
    `- description: 2-3 sentences in Spanish for buyers: what it is, main use/benefit, size/presentation. ` +
    `Between 80 and 300 characters. No prices, no emojis, no claims you cannot see.\n` +
    `- priceMinPen, priceMaxPen, priceSuggestedPen: typical retail price range in Peruvian soles (PEN) for this exact product ` +
    `in Peru today; 0 if you cannot estimate.\n` +
    `- packaging: PRODUCT_ONLY if only the product itself is visible, BOX_ONLY if only its box/packaging is visible ` +
    `(the product inside is not visible), PRODUCT_AND_BOX if both are visible.\n` +
    `- visualDetails: one English sentence describing exact shape, colors, materials and finish of what is visible ` +
    `(bottle/box/device), to reproduce it faithfully.\n` +
    `- visibleTexts: up to 6 short texts printed on the product or box, exactly as written.\n` +
    `- confidence: 0 to 1, how sure you are of the identification.`
  );
}

function cleanText(value, max) {
  return String(value == null ? "" : value)
    .replace(/\s+/g, " ")
    .trim()
    .slice(0, max);
}

function cleanPrice(value) {
  const n = Number(value);
  if (!Number.isFinite(n) || n <= 0 || n > 100000) return 0;
  return Math.round(n * 100) / 100;
}

/** Normaliza la respuesta del modelo (texto JSON u objeto) a un resultado seguro. */
function parseAnalysis(raw) {
  let data = raw;
  if (typeof raw === "string") {
    const trimmed = raw.trim().replace(/^```(?:json)?/i, "").replace(/```$/, "").trim();
    try {
      data = JSON.parse(trimmed);
    } catch (_) {
      return null;
    }
  }
  if (!data || typeof data !== "object") return null;
  const productName = cleanText(data.productName, 80);
  if (productName.length < 3) return null;
  const packaging = Object.values(PACKAGING).includes(data.packaging) ? data.packaging : PACKAGING.PRODUCT_ONLY;
  let min = cleanPrice(data.priceMinPen);
  let max = cleanPrice(data.priceMaxPen);
  let suggested = cleanPrice(data.priceSuggestedPen);
  if (min && max && min > max) [min, max] = [max, min];
  if (!suggested && min && max) suggested = Math.round(((min + max) / 2) * 100) / 100;
  const confidence = Math.max(0, Math.min(1, Number(data.confidence) || 0));
  return {
    productName,
    brand: cleanText(data.brand, 60),
    model: cleanText(data.model, 60),
    category: cleanText(data.category, 40) || "General",
    description: cleanText(data.description, 400),
    priceMinPen: min,
    priceMaxPen: max,
    priceSuggestedPen: suggested,
    packaging,
    visualDetails: cleanText(data.visualDetails, 300),
    visibleTexts: (Array.isArray(data.visibleTexts) ? data.visibleTexts : [])
      .map((t) => cleanText(t, 60))
      .filter(Boolean)
      .slice(0, 6),
    confidence,
  };
}

/** Datos del producto que el cliente reenvía al generar (vienen del análisis o del formulario). */
function normalizeProductInfo(raw) {
  if (!raw || typeof raw !== "object") return null;
  const packaging = Object.values(PACKAGING).includes(raw.packaging) ? raw.packaging : null;
  const info = {
    brand: cleanText(raw.brand, 60),
    model: cleanText(raw.model, 60),
    description: cleanText(raw.description, 400),
    visualDetails: cleanText(raw.visualDetails, 300),
    visibleTexts: (Array.isArray(raw.visibleTexts) ? raw.visibleTexts : [])
      .map((t) => cleanText(t, 60))
      .filter(Boolean)
      .slice(0, 6),
    packaging,
  };
  const hasAny = info.brand || info.model || info.description || info.visualDetails || info.visibleTexts.length || packaging;
  return hasAny ? info : null;
}

function clampPhotoCount(raw) {
  const n = Math.trunc(Number(raw));
  if (!Number.isFinite(n) || n < 1) return MAX_PHOTOS; // clientes antiguos: 3
  return Math.min(MAX_PHOTOS, n);
}

/**
 * Prompts de las fotos (máx. 3). Con `packaging === BOX_ONLY` nunca se dibuja el producto fuera
 * de la caja: se fotografía la caja tal cual (evita envases inventados).
 */
function buildStudioVariants({ productName, category, aspectRatio, referenceCount, productInfo, photoCount }) {
  const safeName = cleanText(productName || "producto comercial", 90);
  const safeCat = cleanText(category || "tienda general", 60);
  const ratio = aspectRatio === "16:9" ? "16:9" : "1:1";
  const info = productInfo || null;
  const boxOnly = info?.packaging === PACKAGING.BOX_ONLY;

  const refNote =
    referenceCount > 1
      ? `Cross-reference all ${referenceCount} photos of the same product to keep exact 3D geometry, materials, colors, and authentic brand markings.`
      : `Inspect the reference photo carefully to preserve the exact product shape, materials, colors, and authentic brand markings.`;

  const identity = [];
  if (info?.brand || info?.model) identity.push(`This is exactly "${[info.brand, info.model].filter(Boolean).join(" ")}".`);
  if (info?.visualDetails) identity.push(`Exact look: ${info.visualDetails}`);
  if (info?.visibleTexts?.length) {
    identity.push(`Printed texts that must stay identical and legible: ${info.visibleTexts.map((t) => `"${t}"`).join(", ")}.`);
  }
  if (boxOnly) {
    identity.push(
      `The references show ONLY the retail box. Photograph THAT box as the product. NEVER draw, imagine or reveal ` +
        `the item inside, never invent a bottle, container or device that is not in the photos.`
    );
  }

  const coreRules =
    `Product: "${safeName}" (category: "${safeCat}"). ${refNote} ${identity.join(" ")} ` +
    `Remove any store price stickers (pink/green/red/orange tags), hands, fingers, phone reflections, and clutter. ` +
    `NEVER invent fake text, gibberish letters, badges, or watermarks—render only authentic original logos/labels. ` +
    `Keep comfortable margins so nothing is cropped. Ratio ${ratio}.`;

  const variants = boxOnly
    ? [
        {
          id: "box_studio",
          label: "Caja en estudio",
          subtitle: "La caja original en fondo blanco",
          prompt:
            `Commercial e-commerce studio photo of the authentic retail box exactly as in the references, front face toward camera ` +
            `at a subtle 15° angle, on a seamless pure white background (#FFFFFF), soft softbox lighting and a subtle contact shadow. ${coreRules}`,
        },
        {
          id: "box_scene_1",
          label: "Caja en escenario",
          subtitle: "La caja en un escenario acorde",
          prompt:
            `High-end commercial photo of the same closed retail box placed naturally in a clean, realistic scene suited for "${safeCat}" ` +
            `(light stone or neutral surface, gentle daylight, shallow depth of field). Do not open the box. ${coreRules}`,
        },
        {
          id: "box_scene_2",
          label: "Otra perspectiva",
          subtitle: "La caja desde otro ángulo",
          prompt:
            `Editorial commercial photo of the same closed retail box from a distinct 3/4 perspective showing front and side faces, ` +
            `on warm wood or textured ceramic with soft window light and a blurred background. Do not open the box. ${coreRules}`,
        },
      ]
    : [
        {
          id: "product_and_box",
          label: info?.packaging === PACKAGING.PRODUCT_ONLY ? "Estudio" : "Producto y Caja",
          subtitle:
            info?.packaging === PACKAGING.PRODUCT_ONLY
              ? "El producto en fondo blanco"
              : "Producto junto a su caja en fondo blanco",
          prompt:
            info?.packaging === PACKAGING.PRODUCT_ONLY
              ? `Commercial e-commerce studio photo of ONLY the product exactly as in the references on a seamless pure white background (#FFFFFF), ` +
                `front hero view at a subtle 15° angle, soft softbox lighting and a subtle floor contact shadow. Do not add a box. ${coreRules}`
              : `Commercial e-commerce studio photo showing BOTH the product AND its authentic retail box side by side on a seamless pure white background (#FFFFFF). ` +
                `Product in the foreground and its packaging slightly behind/beside it at a subtle 15° angle. Both must match the references exactly. ` +
                `Soft softbox studio lighting with subtle floor contact shadow. ${coreRules}`,
        },
        {
          id: "solo_product_scene_1",
          label: "En Escenario",
          subtitle: "Solo el producto en un escenario acorde",
          prompt:
            `High-end commercial photo of ONLY the product (NO packaging box) from a clean eye-level frontal hero view. ` +
            `Place it naturally in a realistic, clutter-free scene suited for "${safeCat}" (clean light travertine or soft neutral stone surface, ` +
            `gentle natural daylight, creamy shallow depth-of-field bokeh). Crisp reflections, natural contact shadow. ${coreRules}`,
        },
        {
          id: "solo_product_scene_2",
          label: "Otra Perspectiva",
          subtitle: "Otro ángulo del producto en escenario distinto",
          prompt:
            `Editorial lifestyle commercial photo of ONLY the product (NO packaging box) from a DISTINCT 3/4 oblique perspective ` +
            `(~35-45° side rotation, slightly elevated camera showing side profile and depth). Set it in a SECOND, different realistic scene ` +
            `suited for "${safeCat}" (warm wood, brushed stone or textured ceramic, soft golden-hour window light, blurred background). ${coreRules}`,
        },
      ];

  return { variants: variants.slice(0, clampPhotoCount(photoCount)), ratio, safeName, safeCat };
}

module.exports = {
  PACKAGING,
  MAX_PHOTOS,
  ANALYSIS_DAILY_LIMIT,
  ANALYSIS_RESPONSE_SCHEMA,
  buildAnalysisPrompt,
  parseAnalysis,
  normalizeProductInfo,
  clampPhotoCount,
  buildStudioVariants,
};
