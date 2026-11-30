import { initializeApp } from "firebase/app";
import { getAuth, GoogleAuthProvider, browserLocalPersistence, setPersistence } from "firebase/auth";
import { defaultFirebaseConfig as d } from "./firebaseConfig";
import { initializeFirestore, persistentLocalCache, persistentMultipleTabManager } from "firebase/firestore";

const env = import.meta.env;

const cfg = {
  apiKey: env.VITE_FIREBASE_API_KEY || d.apiKey,
  authDomain: env.VITE_FIREBASE_AUTH_DOMAIN || d.authDomain,
  projectId: env.VITE_FIREBASE_PROJECT_ID || d.projectId,
  storageBucket: env.VITE_FIREBASE_STORAGE_BUCKET || d.storageBucket,
  messagingSenderId: env.VITE_FIREBASE_MESSAGING_SENDER_ID || d.messagingSenderId,
  appId: env.VITE_FIREBASE_APP_ID || d.appId,
};

export const firebaseConfigured = Boolean(cfg.apiKey && cfg.appId);

const app = initializeApp(cfg);

export const auth = getAuth(app);
setPersistence(auth, browserLocalPersistence).catch(() => {});

// Caché local persistente: el panel sigue mostrando datos si se corta internet,
// igual que la app Android (offline-first) y sincroniza al volver la conexión.
export const db = initializeFirestore(app, {
  localCache: persistentLocalCache({ tabManager: persistentMultipleTabManager() }),
});

export const googleProvider = new GoogleAuthProvider();
googleProvider.setCustomParameters({ prompt: "select_account" });
