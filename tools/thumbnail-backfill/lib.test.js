// Ejecutar: node --test tools/thumbnail-backfill/lib.test.js
const test = require("node:test");
const assert = require("node:assert/strict");
const lib = require("./lib");

const url = (path) => lib.publicUrl(path);
const OLD = "users/u1/products/p1_main_1700.webp";
const OLD_EXTRA = "users/u1/products/p1_extra_1_1701.jpg";

test("solo se tocan fotos viejas de productos de nuestro bucket", () => {
  assert.equal(lib.legacyPathFromUrl(url(OLD)), OLD);
  assert.equal(lib.legacyPathFromUrl(url(OLD) + "?t=1"), OLD);
  assert.equal(lib.legacyPathFromUrl(url(OLD_EXTRA)), OLD_EXTRA);
  // Ya convertidas, miniaturas, logos, otros sitios, data URIs.
  assert.equal(lib.legacyPathFromUrl(url("users/u1/products/p1_main_1700_v2.webp")), null);
  assert.equal(lib.legacyPathFromUrl(url("users/u1/products/p1_main_1700_v2_t.webp")), null);
  assert.equal(lib.legacyPathFromUrl(url("logos/u1.webp")), null);
  assert.equal(lib.legacyPathFromUrl("https://otro.com/users/u1/products/p1.webp"), null);
  assert.equal(lib.legacyPathFromUrl("data:image/webp;base64,AAAA"), null);
  assert.equal(lib.legacyPathFromUrl(null), null);
});

test("nombres nuevos coinciden con la convención de la app", () => {
  assert.deepEqual(lib.v2PathsFor(OLD), {
    full: "users/u1/products/p1_main_1700_v2.webp",
    thumb: "users/u1/products/p1_main_1700_v2_t.webp",
  });
  assert.deepEqual(lib.v2PathsFor(OLD_EXTRA), {
    full: "users/u1/products/p1_extra_1_1701_v2.webp",
    thumb: "users/u1/products/p1_extra_1_1701_v2_t.webp",
  });
});

test("reemplaza URLs conservando formato y posiciones de cada campo", () => {
  const newMain = url(lib.v2PathsFor(OLD).full);
  const newExtra = url(lib.v2PathsFor(OLD_EXTRA).full);
  const map = new Map([[url(OLD), newMain], [url(OLD_EXTRA), newExtra]]);
  const data = {
    photoUrl: url(OLD),
    extraPhotoUrls: JSON.stringify(["", url(OLD_EXTRA)]), // hueco en la posición 0
    photoUrls: [url(OLD), url(OLD_EXTRA)],
    nombre: "Zapatillas",
  };
  assert.deepEqual(lib.remapPhotoFields(data, map), {
    photoUrl: newMain,
    extraPhotoUrls: JSON.stringify(["", newExtra]),
    photoUrls: [newMain, newExtra],
  });
  // Formato separado por "|".
  assert.deepEqual(lib.remapPhotoFields({ extraPhotoUrls: `${url(OLD_EXTRA)}|https://x/y.webp` }, map), {
    extraPhotoUrls: `${newExtra}|https://x/y.webp`,
  });
  // Nada que cambiar.
  assert.deepEqual(lib.remapPhotoFields({ photoUrl: newMain }, map), {});
  // JSON roto: no se toca.
  assert.deepEqual(lib.remapPhotoFields({ extraPhotoUrls: "[roto" }, map), {});
});

test("también convierte las rutas que guardan una URL, no las rutas locales", () => {
  const newMain = url(lib.v2PathsFor(OLD).full);
  const map = new Map([[url(OLD), newMain]]);
  assert.deepEqual(lib.remapPhotoFields({ photoPath: url(OLD), extraPhotoPaths: JSON.stringify(["/data/x.webp"]) }, map), {
    photoPath: newMain,
  });
  assert.deepEqual(lib.collectPhotoUrls({ photoPath: url(OLD), extraPhotoPaths: JSON.stringify(["/data/x.webp"]) }), [url(OLD)]);
});

test("recoge todas las URLs del documento sin repetir", () => {
  const data = { photoUrl: url(OLD), extraPhotoUrls: JSON.stringify([url(OLD_EXTRA)]), photoUrls: [url(OLD), url(OLD_EXTRA)] };
  assert.deepEqual(lib.collectPhotoUrls(data), [url(OLD), url(OLD_EXTRA)]);
});
