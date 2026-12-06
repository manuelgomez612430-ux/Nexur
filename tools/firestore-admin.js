#!/usr/bin/env node
/*
 * Herramienta de consulta de Firestore con Firebase Admin (acceso completo, ignora las reglas).
 *
 * Clave de cuenta de servicio (NUNCA dentro del repo):
 *   - variable de entorno NEXUR_FIREBASE_KEY con la ruta al .json, o
 *   - por defecto: ~/.config/nexur/firebase-admin.json
 *
 * Usa el firebase-admin que ya instala functions/ (npm --prefix functions install).
 *
 * Por seguridad es de SOLO LECTURA salvo que se pase --write.
 *
 * Uso:
 *   node tools/firestore-admin.js get <ruta/del/documento>
 *   node tools/firestore-admin.js list <ruta/de/coleccion> [limite]
 *   node tools/firestore-admin.js find <coleccion|grupo> <campo> <valor> [limite]   (busca en todas las subcolecciones con ese nombre)
 *   node tools/firestore-admin.js product "<nombre del producto>"                    (fotos y estado de publicación)
 *   node tools/firestore-admin.js set <ruta/del/documento> '<json>' --write          (merge)
 *   node tools/firestore-admin.js delete <ruta/del/documento> --write
 *
 * Ejemplos:
 *   node tools/firestore-admin.js product "Blue y Blue Memories"
 *   node tools/firestore-admin.js get users/UID/inventory/PRODUCT_ID
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

const ADMIN_PATH = path.join(__dirname, '..', 'functions', 'node_modules', 'firebase-admin');
let admin;
try {
  admin = require(path.join(ADMIN_PATH, 'lib', 'index.js'));
} catch (_) {
  console.error('No se encontró firebase-admin. Ejecuta primero: npm --prefix functions install');
  process.exit(1);
}

const keyPath = process.env.NEXUR_FIREBASE_KEY || path.join(os.homedir(), '.config', 'nexur', 'firebase-admin.json');
if (!fs.existsSync(keyPath)) {
  console.error(`No existe la clave de cuenta de servicio en: ${keyPath}`);
  console.error('Descárgala en Firebase Console → Configuración del proyecto → Cuentas de servicio → Generar nueva clave privada.');
  process.exit(1);
}

admin.initializeApp({ credential: admin.credential.cert(JSON.parse(fs.readFileSync(keyPath, 'utf8'))) });
const db = admin.firestore();

const args = process.argv.slice(2);
const allowWrite = args.includes('--write');
const [cmd, ...rest] = args.filter((a) => a !== '--write');

function show(doc) {
  if (!doc.exists) return console.log(`(no existe) ${doc.ref.path}`);
  console.log(`\n# ${doc.ref.path}`);
  console.log(JSON.stringify(doc.data(), (_, v) => (v && v.toDate ? v.toDate().toISOString() : v), 2));
}

function requireWrite() {
  if (!allowWrite) {
    console.error('Operación de escritura bloqueada: agrega --write si de verdad quieres modificar datos.');
    process.exit(2);
  }
}

function parseValue(raw) {
  if (raw === 'true') return true;
  if (raw === 'false') return false;
  if (raw !== '' && !isNaN(Number(raw))) return Number(raw);
  return raw;
}

async function writeAuditLog(action, targetPath, extra = {}) {
  try {
    let operator = 'cli';
    try {
      operator = `${os.userInfo().username}@${os.hostname()}`;
    } catch (_) {}
    await db.collection('admin_audit_logs').add({
      action,
      source: 'tools/firestore-admin.js',
      actorAdminUid: `cli:${operator}`,
      targetPath: String(targetPath || ''),
      ...extra,
      timestamp: Date.now(),
    });
  } catch (err) {
    console.warn('Advertencia: no se pudo registrar en admin_audit_logs:', err?.message || err);
  }
}

async function main() {
  switch (cmd) {
    case 'get':
      return show(await db.doc(rest[0]).get());

    case 'list': {
      const snap = await db.collection(rest[0]).limit(Number(rest[1] || 20)).get();
      console.log(`${snap.size} documento(s) en ${rest[0]}:`);
      snap.docs.forEach((d) => console.log(' -', d.id));
      return;
    }

    case 'find': {
      const [group, field, value, limit] = rest;
      const snap = await db.collectionGroup(group).where(field, '==', parseValue(value)).limit(Number(limit || 10)).get();
      console.log(`${snap.size} resultado(s):`);
      snap.docs.forEach(show);
      return;
    }

    case 'product': {
      const snap = await db.collectionGroup('inventory').where('nombre', '==', rest[0]).limit(10).get();
      if (snap.empty) return console.log('No se encontró ningún producto con ese nombre exacto.');
      for (const d of snap.docs) {
        const p = d.data();
        const extras = String(p.extraPhotoUrls || '').trim();
        console.log(`\n# ${d.ref.path}`);
        console.log('  nombre:               ', p.nombre);
        console.log('  photoUrl (portada):   ', p.photoUrl || '(vacío)');
        console.log('  extraPhotoUrls:       ', extras || '(vacío)');
        console.log('  photoUrls (lista):    ', Array.isArray(p.photoUrls) ? `${p.photoUrls.length} → ${p.photoUrls.join(' | ')}` : '(no existe)');
        console.log('  cardAspectRatio:      ', p.cardAspectRatio || '(no definido → 1:1)');
        console.log('  publishToMarketplace: ', p.publishToMarketplace);
        console.log('  marketplaceEligible:  ', p.marketplaceEligible);
      }
      return;
    }

    case 'set': {
      requireWrite();
      const payload = JSON.parse(rest[1]);
      await db.doc(rest[0]).set(payload, { merge: true });
      await writeAuditLog('CLI_ADMIN_SET', rest[0], { keys: Object.keys(payload || {}).slice(0, 50) });
      return console.log('Guardado (merge):', rest[0]);
    }

    case 'delete':
      requireWrite();
      await db.doc(rest[0]).delete();
      await writeAuditLog('CLI_ADMIN_DELETE', rest[0]);
      return console.log('Eliminado:', rest[0]);

    default:
      console.log(fs.readFileSync(__filename, 'utf8').split('\n').slice(1, 26).join('\n'));
  }
}

main().catch((e) => {
  console.error('Error:', e.message);
  process.exit(1);
}).then(() => process.exit(0));
