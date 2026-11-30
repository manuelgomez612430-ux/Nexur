/**
 * Lógica pura del llenado de miniaturas (sin red ni Firebase), para poder probarla.
 * Debe coincidir con app/.../util/ProductImageThumbnails.kt:
 *   foto completa  `..._v2.webp`
 *   miniatura      `..._v2_t.webp`
 */

const SUPABASE_URL = "https://gohjlkcwzduxqntrhlgv.supabase.co";
const BUCKET = "gomezmart-imagenes-usuarios";
const PUBLIC_PREFIX = `${SUPABASE_URL}/storage/v1/object/public/${BUCKET}/`;

const LEGACY_PRODUCT_PATH = /^users\/[^/]+\/products\/[^/]+\.(webp|jpe?g|png)$/i;
const V2_PATH = /_v2(_t)?\.webp$/i;

function publicUrl(path) {
  return PUBLIC_PREFIX + path;
}

/** Ruta en el bucket de una foto de producto VIEJA (sin miniatura), o null si no hay que tocarla. */
function legacyPathFromUrl(url) {
  const clean = typeof url === "string" ? url.trim() : "";
  if (!clean.startsWith(PUBLIC_PREFIX)) return null;
  const path = decodeURIComponent(clean.slice(PUBLIC_PREFIX.length).split("?")[0]);
  if (!LEGACY_PRODUCT_PATH.test(path) || V2_PATH.test(path)) return null;
  return path;
}

/** Rutas nuevas de una foto vieja: copia completa `_v2.webp` y miniatura `_v2_t.webp`. */
function v2PathsFor(legacyPath) {
  const base = legacyPath.replace(/\.(webp|jpe?g|png)$/i, "");
  return { full: `${base}_v2.webp`, thumb: `${base}_v2_t.webp` };
}

/** Todas las URLs de fotos de un documento de inventario (mismo criterio que la app). */
function collectPhotoUrls(data) {
  const urls = [];
  const add = (u) => {
    if (typeof u === "string" && u.trim() && !urls.includes(u.trim())) urls.push(u.trim());
  };
  const addIfHttp = (u) => {
    if (typeof u === "string" && /^https?:\/\//i.test(u.trim())) add(u);
  };
  add(data.photoUrl);
  splitExtra(data.extraPhotoUrls).items.forEach(add);
  if (Array.isArray(data.photoUrls)) data.photoUrls.forEach(add);
  // Las "rutas" a veces guardan la URL (fotos llegadas de otro dispositivo).
  addIfHttp(data.photoPath);
  splitExtra(data.extraPhotoPaths).items.forEach(addIfHttp);
  return urls;
}

/** `extraPhotoUrls` es un JSON (con huecos alineados por posición) o una lista separada por `|`. */
function splitExtra(raw) {
  const trimmed = typeof raw === "string" ? raw.trim() : "";
  if (!trimmed) return { format: "empty", items: [] };
  if (trimmed.startsWith("[")) {
    try {
      const parsed = JSON.parse(trimmed);
      if (Array.isArray(parsed)) return { format: "json", items: parsed.map((v) => (v == null ? "" : String(v))) };
    } catch (_) {
      return { format: "broken", items: [] };
    }
  }
  return { format: "pipe", items: trimmed.split(/\||\n/).map((s) => s.trim()) };
}

/**
 * Cambios para el documento reemplazando URLs según `urlMap` (vieja → nueva). Conserva el formato y
 * las posiciones de cada campo. Devuelve solo los campos que cambian ({} si ninguno).
 */
function remapPhotoFields(data, urlMap) {
  const map = (u) => (typeof u === "string" && urlMap.has(u.trim()) ? urlMap.get(u.trim()) : u);
  const update = {};

  for (const field of ["photoUrl", "photoPath"]) {
    if (typeof data[field] === "string" && map(data[field]) !== data[field]) update[field] = map(data[field]);
  }

  for (const field of ["extraPhotoUrls", "extraPhotoPaths"]) {
    const extra = splitExtra(data[field]);
    if (extra.format === "json" || extra.format === "pipe") {
      const mapped = extra.items.map(map);
      if (mapped.some((u, i) => u !== extra.items[i])) {
        update[field] = extra.format === "json" ? JSON.stringify(mapped) : mapped.join("|");
      }
    }
  }

  if (Array.isArray(data.photoUrls)) {
    const mapped = data.photoUrls.map(map);
    if (mapped.some((u, i) => u !== data.photoUrls[i])) update.photoUrls = mapped;
  }
  return update;
}

module.exports = {
  SUPABASE_URL,
  BUCKET,
  publicUrl,
  legacyPathFromUrl,
  v2PathsFor,
  collectPhotoUrls,
  splitExtra,
  remapPhotoFields,
};
