#!/usr/bin/env node
/*
 * Miniaturas para las fotos de producto que ya existen (ver app/.../util/ProductImageThumbnails.kt).
 *
 * Por cada foto vieja `users/{uid}/products/X.webp|jpg|png` de un producto del inventario:
 *   1. genera la miniatura `X_v2_t.webp` (480 px) y la copia completa `X_v2.webp` (máx. 1080 px),
 *   2. cambia las URLs del producto en Firestore a `X_v2.webp` (con precondición: si el producto cambió
 *      mientras tanto, no se toca y se reintenta en otra corrida),
 *   3. NO borra la foto vieja: un teléfono con cambios sin subir podría volver a apuntar a ella.
 *      Se borran después, con `--delete-old` (pasados 7 días), solo si ningún producto las usa.
 *
 * Requisitos (una vez):
 *   npm --prefix functions install                 (firebase-admin)
 *   npm --prefix tools/thumbnail-backfill install  (sharp, para las imágenes)
 *
 * Claves (NUNCA dentro del repo):
 *   NEXUR_FIREBASE_KEY         ruta al .json de la cuenta de servicio (por defecto ~/.config/nexur/firebase-admin.json)
 *   SUPABASE_SERVICE_ROLE_KEY  clave "service_role" de Supabase (Configuración → API). Solo para --write / --delete-old.
 *
 * Uso:
 *   node tools/thumbnail-backfill/backfill.js                      simulación: cuenta fotos y productos, no cambia nada
 *   node tools/thumbnail-backfill/backfill.js --write [--limit 20] [--uid UID]
 *   node tools/thumbnail-backfill/backfill.js --delete-old [--force]   (7+ días después de --write)
 *
 * Registro: tools/thumbnail-backfill/backfill-log.jsonl (fuera de git; lo usa --delete-old).
 */
const fs = require("fs");
const os = require("os");
const path = require("path");
const lib = require("./lib");

const args = process.argv.slice(2);
const flag = (name) => args.includes(name);
const option = (name) => {
  const i = args.indexOf(name);
  return i >= 0 ? args[i + 1] : undefined;
};
const WRITE = flag("--write");
const DELETE_OLD = flag("--delete-old");
const FORCE = flag("--force");
const LIMIT = Number(option("--limit") || 0) || Infinity;
const ONLY_UID = option("--uid");
const LOG_PATH = path.join(__dirname, "backfill-log.jsonl");
const DELETE_GRACE_MS = 7 * 24 * 60 * 60 * 1000;

let admin;
try {
  admin = require(path.join(__dirname, "..", "..", "functions", "node_modules", "firebase-admin", "lib", "index.js"));
} catch (_) {
  console.error("No se encontró firebase-admin. Ejecuta primero: npm --prefix functions install");
  process.exit(1);
}

const keyPath = process.env.NEXUR_FIREBASE_KEY || path.join(os.homedir(), ".config", "nexur", "firebase-admin.json");
if (!fs.existsSync(keyPath)) {
  console.error(`No existe la clave de cuenta de servicio en: ${keyPath}`);
  process.exit(1);
}
admin.initializeApp({ credential: admin.credential.cert(JSON.parse(fs.readFileSync(keyPath, "utf8"))) });
const db = admin.firestore();

const SERVICE_KEY = process.env.SUPABASE_SERVICE_ROLE_KEY || "";
if ((WRITE || DELETE_OLD) && !SERVICE_KEY) {
  console.error("Falta SUPABASE_SERVICE_ROLE_KEY (clave service_role de Supabase) para escribir en el bucket.");
  process.exit(1);
}

function loadSharp() {
  try {
    return require("sharp");
  } catch (_) {
    console.error("Falta sharp. Ejecuta: npm --prefix tools/thumbnail-backfill install");
    process.exit(1);
  }
}

// ---------------------------------------------------------------- Supabase Storage (REST)

const storageBase = `${lib.SUPABASE_URL}/storage/v1/object`;
const authHeaders = () => ({ Authorization: `Bearer ${SERVICE_KEY}`, apikey: SERVICE_KEY });

async function download(url) {
  const res = await fetch(url);
  if (!res.ok) throw new Error(`descarga HTTP ${res.status}`);
  return Buffer.from(await res.arrayBuffer());
}

async function upload(objectPath, bytes) {
  const res = await fetch(`${storageBase}/${lib.BUCKET}/${objectPath}`, {
    method: "POST",
    headers: { ...authHeaders(), "Content-Type": "image/webp", "x-upsert": "true", "cache-control": "max-age=3600" },
    body: bytes,
  });
  if (!res.ok) throw new Error(`subida HTTP ${res.status}: ${(await res.text()).slice(0, 160)}`);
}

async function removeObjects(paths) {
  if (paths.length === 0) return;
  const res = await fetch(`${storageBase}/${lib.BUCKET}`, {
    method: "DELETE",
    headers: { ...authHeaders(), "Content-Type": "application/json" },
    body: JSON.stringify({ prefixes: paths }),
  });
  if (!res.ok) throw new Error(`borrado HTTP ${res.status}: ${(await res.text()).slice(0, 160)}`);
}

// ---------------------------------------------------------------- Imágenes

async function buildVariants(sharp, original) {
  const thumb = await sharp(original)
    .rotate()
    .resize({ width: 480, height: 480, fit: "inside", withoutEnlargement: true })
    .webp({ quality: 75 })
    .toBuffer();
  const meta = await sharp(original).metadata();
  const fullIsReady = meta.format === "webp" && (meta.width || 0) <= 1080 && (meta.height || 0) <= 1080;
  const full = fullIsReady
    ? original
    : await sharp(original)
        .rotate()
        .resize({ width: 1080, height: 1080, fit: "inside", withoutEnlargement: true })
        .webp({ quality: 78 })
        .toBuffer();
  return { thumb, full };
}

// ---------------------------------------------------------------- Recorrido del inventario

async function* inventoryDocs() {
  if (ONLY_UID) {
    const snap = await db.collection("users").doc(ONLY_UID).collection("inventory").get();
    yield* snap.docs;
    return;
  }
  let last = null;
  for (;;) {
    let q = db.collectionGroup("inventory").orderBy(admin.firestore.FieldPath.documentId()).limit(300);
    if (last) q = q.startAfter(last);
    const snap = await q.get();
    if (snap.empty) return;
    yield* snap.docs;
    last = snap.docs[snap.docs.length - 1];
  }
}

async function runBackfill() {
  const sharp = WRITE ? loadSharp() : null;
  const stats = { productsScanned: 0, productsWithOldPhotos: 0, oldPhotos: 0, converted: 0, productsUpdated: 0, skippedChanged: 0, errors: 0 };
  let processedProducts = 0;

  for await (const doc of inventoryDocs()) {
    const parts = doc.ref.path.split("/");
    if (parts.length !== 4 || parts[0] !== "users") continue;
    const data = doc.data() || {};
    stats.productsScanned += 1;
    if (data.isDeleted === true) continue;

    const legacy = lib.collectPhotoUrls(data)
      .map((u) => ({ url: u, path: lib.legacyPathFromUrl(u) }))
      .filter((x) => x.path);
    if (legacy.length === 0) continue;
    stats.productsWithOldPhotos += 1;
    stats.oldPhotos += legacy.length;
    if (!WRITE) continue;
    if (processedProducts >= LIMIT) break;
    processedProducts += 1;

    const urlMap = new Map();
    const created = [];
    try {
      for (const { url, path: oldPath } of legacy) {
        const { full, thumb } = lib.v2PathsFor(oldPath);
        const variants = await buildVariants(sharp, await download(url));
        await upload(thumb, variants.thumb); // miniatura primero, igual que la app
        await upload(full, variants.full);
        created.push(thumb, full);
        urlMap.set(url, lib.publicUrl(full));
        stats.converted += 1;
      }

      const update = lib.remapPhotoFields(data, urlMap);
      if (Object.keys(update).length === 0) continue;
      update.syncServerAt = admin.firestore.FieldValue.serverTimestamp(); // la sincronización por cambios lo ve
      try {
        await doc.ref.update(update, { lastUpdateTime: doc.updateTime });
      } catch (err) {
        // El producto cambió mientras tanto: no se pisa; se borran las copias y se reintenta otra vez.
        stats.skippedChanged += 1;
        await removeObjects(created).catch(() => {});
        console.warn(`  ${doc.ref.path}: cambió durante la conversión, se omite (${err.message})`);
        continue;
      }
      stats.productsUpdated += 1;
      const at = Date.now();
      for (const { url, path: oldPath } of legacy) {
        fs.appendFileSync(LOG_PATH, JSON.stringify({ at, doc: doc.ref.path, oldPath, oldUrl: url, newUrl: urlMap.get(url) }) + "\n");
      }
      console.log(`✓ ${doc.ref.path}: ${legacy.length} foto(s)`);
    } catch (err) {
      stats.errors += 1;
      await removeObjects(created).catch(() => {});
      console.warn(`✗ ${doc.ref.path}: ${err.message}`);
    }
  }

  console.log("\n" + JSON.stringify(stats, null, 2));
  if (!WRITE) console.log("\nSimulación: no se cambió nada. Agrega --write para convertir (prueba antes con --limit 5).");
}

async function runDeleteOld() {
  if (!fs.existsSync(LOG_PATH)) {
    console.log("No hay registro de conversiones: nada que borrar.");
    return;
  }
  const entries = fs.readFileSync(LOG_PATH, "utf8").split("\n").filter(Boolean).map((l) => JSON.parse(l));
  const now = Date.now();
  const byDoc = new Map();
  for (const e of entries) {
    if (!FORCE && now - e.at < DELETE_GRACE_MS) continue;
    if (!byDoc.has(e.doc)) byDoc.set(e.doc, []);
    byDoc.get(e.doc).push(e);
  }

  const toDelete = [];
  let stillUsed = 0;
  for (const [docPath, list] of byDoc) {
    const snap = await db.doc(docPath).get();
    const current = snap.exists ? lib.collectPhotoUrls(snap.data() || {}) : [];
    for (const e of list) {
      if (current.includes(e.oldUrl)) stillUsed += 1; // algún teléfono volvió a subir la URL vieja: se conserva
      else toDelete.push(e.oldPath);
    }
  }
  const unique = [...new Set(toDelete)];
  console.log(`Fotos viejas a borrar: ${unique.length} (aún en uso, se conservan: ${stillUsed})`);
  for (let i = 0; i < unique.length; i += 100) {
    await removeObjects(unique.slice(i, i + 100));
  }
  if (unique.length > 0) console.log("Listo.");
}

(DELETE_OLD ? runDeleteOld() : runBackfill())
  .then(() => process.exit(0))
  .catch((err) => {
    console.error("Error:", err);
    process.exit(1);
  });
