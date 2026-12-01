// Reparación de active_business_type / used_systems contaminados por la caída a "PRODUCTS".
// MODO SIMULACIÓN: no escribe nada salvo que se pase --write (NO usar sin el OK de Manuel).
const path = require("path"); const os = require("os");
const admin = require(path.join(__dirname, "..", "..", "functions", "node_modules", "firebase-admin", "lib", "index.js"));
admin.initializeApp({ credential: admin.credential.cert(require(path.join(os.homedir(), ".config", "nexur", "firebase-admin.json"))) });
const db = admin.firestore();
const WRITE = process.argv.includes("--write");
const COLS = { PRODUCTS: ["inventory", "sales", "debtors"], HOTEL: ["hotel_rooms", "hotel_bookings"], LOANS: ["loans", "loan_clients"] };
(async () => {
  const users = await db.collection("users").get();
  const plan = [];
  for (const d of users.docs) {
    const u = d.data() || {};
    if (!u.active_business_type) continue;
    const mods = u.activeModules || {};
    const evidence = {};
    for (const [t, cols] of Object.entries(COLS)) {
      let n = 0;
      for (const c of cols) n += (await d.ref.collection(c).limit(1).get()).size;
      evidence[t] = mods[t.toLowerCase()] === true || n > 0;
    }
    const active = String(u.active_business_type).toUpperCase();
    if (evidence[active]) continue; // coherente
    const used = (u.used_systems || []).map(String);
    const fixedActive = ["LOANS", "HOTEL", "PRODUCTS"].find((t) => evidence[t]) || null;
    const fixedUsed = used.filter((t) => evidence[t] || t !== active);
    plan.push({ uid: d.id.slice(0, 6) + "…", version: u.app_version_code, from: active, to: fixedActive || "(borrar campo)", used_from: used.join(","), used_to: fixedUsed.join(",") });
    if (WRITE) {
      await d.ref.set({
        active_business_type: fixedActive || admin.firestore.FieldValue.delete(),
        used_systems: fixedUsed,
      }, { merge: true });
    }
  }
  console.table(plan);
  console.log(WRITE ? "ESCRITO" : "SIMULACIÓN: no se escribió nada");
})();
