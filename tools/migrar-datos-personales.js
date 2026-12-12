#!/usr/bin/env node
/*
 * Mueve correo, teléfono, DNI y dirección que todavía estén en users/{uid} o
 * users/{uid}/profile/info a la bóveda privada users/{uid}/private/contact (y los borra de la ficha
 * pública). Recorre TODAS las cuentas por páginas. Es lo mismo que hace la función
 * adminMigratePiiToPrivate, pero sin tener que llamarla desde el panel.
 *
 * Clave de cuenta de servicio (NUNCA dentro del repo): igual que tools/firestore-admin.js
 *   - variable de entorno NEXUR_FIREBASE_KEY con la ruta al .json, o
 *   - por defecto: ~/.config/nexur/firebase-admin.json
 *
 * Uso:
 *   node tools/migrar-datos-personales.js           (simulación: cuenta cuántas fichas tienen datos, no escribe)
 *   node tools/migrar-datos-personales.js --write   (mueve los datos)
 */
const fs = require('fs');
const os = require('os');
const path = require('path');

let admin;
try {
  admin = require(path.join(__dirname, '..', 'functions', 'node_modules', 'firebase-admin', 'lib', 'index.js'));
} catch (_) {
  console.error('No se encontró firebase-admin. Ejecuta primero: npm --prefix functions install');
  process.exit(1);
}
const privateContact = require(path.join(__dirname, '..', 'functions', 'privateContact.js'));

const keyPath = process.env.NEXUR_FIREBASE_KEY || path.join(os.homedir(), '.config', 'nexur', 'firebase-admin.json');
if (!fs.existsSync(keyPath)) {
  console.error(`No existe la clave de cuenta de servicio en: ${keyPath}`);
  process.exit(1);
}

admin.initializeApp({ credential: admin.credential.cert(JSON.parse(fs.readFileSync(keyPath, 'utf8'))) });

async function main() {
  const dryRun = !process.argv.includes('--write');
  const db = admin.firestore();
  const total = { scanned: 0, usersWithPii: 0, docsMoved: 0, fieldsRemoved: 0, errors: [] };
  let cursor = null;
  for (;;) {
    const page = await privateContact.runMigratePiiToPrivate({
      db,
      deleteField: () => admin.firestore.FieldValue.delete(),
      dryRun,
      pageSize: 200,
      cursor,
    });
    total.scanned += page.scanned;
    total.usersWithPii += page.usersWithPii;
    total.docsMoved += page.docsMoved;
    total.fieldsRemoved += page.fieldsRemoved;
    total.errors.push(...page.errors);
    if (page.done || !page.nextCursor) break;
    cursor = page.nextCursor;
  }
  if (!dryRun) {
    await db.collection('admin_audit_logs').add({
      action: 'MIGRATE_PII_TO_PRIVATE',
      actorAdminUid: 'tools/migrar-datos-personales.js',
      scanned: total.scanned,
      usersWithPii: total.usersWithPii,
      docsMoved: total.docsMoved,
      errors: total.errors.length,
      timestamp: Date.now(),
    }).catch(() => {});
  }
  console.log(JSON.stringify({ dryRun, ...total }, null, 2));
  if (dryRun) console.log('\nSimulación: no se escribió nada. Agrega --write para mover los datos.');
}

main().then(() => process.exit(0)).catch((err) => {
  console.error(err);
  process.exit(1);
});
