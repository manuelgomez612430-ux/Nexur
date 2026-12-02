// Ejecutar: node --test functions/test/productStudio.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const ps = require("../productStudio");

test("parseAnalysis limpia y completa el precio sugerido", () => {
  const a = ps.parseAnalysis(JSON.stringify({
    productName: "  Perfume Zentro Yanbal 100 ml ",
    brand: "Yanbal",
    model: "Zentro",
    category: "Perfumes",
    description: "Perfume masculino amaderado de 100 ml.",
    priceMinPen: 140,
    priceMaxPen: 100,
    packaging: "BOX_ONLY",
    visibleTexts: ["ZENTRO", "YANBAL", "", "100 ml"],
    confidence: 1.7,
  }));
  assert.equal(a.productName, "Perfume Zentro Yanbal 100 ml");
  assert.equal(a.priceMinPen, 100);
  assert.equal(a.priceMaxPen, 140);
  assert.equal(a.priceSuggestedPen, 120);
  assert.equal(a.packaging, "BOX_ONLY");
  assert.deepEqual(a.visibleTexts, ["ZENTRO", "YANBAL", "100 ml"]);
  assert.equal(a.confidence, 1);
});

test("parseAnalysis rechaza respuestas sin nombre o JSON roto", () => {
  assert.equal(ps.parseAnalysis("no es json"), null);
  assert.equal(ps.parseAnalysis({ productName: "x" }), null);
  assert.equal(ps.parseAnalysis("```json\n{\"productName\":\"Arroz Costeño 5 kg\",\"packaging\":\"???\"}\n```").packaging, "PRODUCT_ONLY");
});

test("cantidad de fotos: 1 a 3, y 3 para apps antiguas", () => {
  assert.equal(ps.clampPhotoCount(undefined), 3);
  assert.equal(ps.clampPhotoCount(1), 1);
  assert.equal(ps.clampPhotoCount(2), 2);
  assert.equal(ps.clampPhotoCount(9), 3);
  assert.equal(ps.clampPhotoCount(0), 3);
});

test("solo caja: nunca pide dibujar el producto fuera de la caja", () => {
  const { variants } = ps.buildStudioVariants({
    productName: "Perfume Zentro",
    category: "Perfumes",
    aspectRatio: "1:1",
    referenceCount: 2,
    productInfo: ps.normalizeProductInfo({ brand: "Yanbal", model: "Zentro", packaging: "BOX_ONLY", visibleTexts: ["ZENTRO"] }),
    photoCount: 3,
  });
  assert.equal(variants.length, 3);
  assert.ok(variants.every((v) => v.id.startsWith("box_")));
  for (const v of variants) {
    assert.match(v.prompt, /NEVER draw, imagine or reveal/);
    assert.match(v.prompt, /"Yanbal Zentro"/);
    assert.match(v.prompt, /"ZENTRO"/);
  }
});

test("se generan solo las fotos pedidas y sin contexto sigue funcionando", () => {
  const { variants, ratio } = ps.buildStudioVariants({
    productName: "Taza", category: "Hogar", aspectRatio: "16:9", referenceCount: 1, productInfo: null, photoCount: 2,
  });
  assert.equal(variants.length, 2);
  assert.equal(ratio, "16:9");
  assert.equal(variants[0].id, "product_and_box");
});

test("solo producto: la primera foto no inventa una caja", () => {
  const { variants } = ps.buildStudioVariants({
    productName: "Taza", category: "Hogar", referenceCount: 1,
    productInfo: { packaging: "PRODUCT_ONLY" }, photoCount: 1,
  });
  assert.equal(variants[0].label, "Estudio");
  assert.match(variants[0].prompt, /Do not add a box/);
});
