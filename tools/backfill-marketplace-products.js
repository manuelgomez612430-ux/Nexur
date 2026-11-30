#!/usr/bin/env node
/*
 * Llena por primera vez el índice `marketplace_products` y calcula las estrellas de tiendas y productos.
 * Ejecutar UNA vez después de desplegar las funciones del índice (lee todo el inventario y las reseñas).
 *
 * Clave de cuenta de servicio (NUNCA dentro del repo): igual que tools/firestore-admin.js
 *   - variable de entorno NEXUR_FIREBASE_KEY con la ruta al .json, o
 *   - por defecto: ~/.config/nexur/firebase-admin.json
 *
 * Uso:
 *   node tools/backfill-marketplace-products.js           (simulación: cuenta, no escribe)
 *   node tools/backfill-marketplace-products.js --write   (escribe el índice)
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
const marketplaceProducts = require(path.join(__dirname, '..', 'functions', 'marketplaceProducts.js'));

const keyPath = process.env.NEXUR_FIREBASE_KEY || path.join(os.homedir(), '.config', 'nexur', 'firebase-admin.json');
if (!fs.existsSync(keyPath)) {
  console.error(`No existe la clave de cuenta de servicio en: ${keyPath}`);
  process.exit(1);
}

admin.initializeApp({ credential: admin.credential.cert(JSON.parse(fs.readFileSync(keyPath, 'utf8'))) });

const dryRun = !process.argv.includes('--write');
marketplaceProducts
  .backfillMarketplaceProducts(admin.firestore(), { dryRun })
  .then((result) => {
    console.log(JSON.stringify(result, null, 2));
    if (dryRun) console.log('\nSimulación: no se escribió nada. Agrega --write para llenar el índice.');
    process.exit(0);
  })
  .catch((err) => {
    console.error('Error en el llenado del índice:', err);
    process.exit(1);
  });
