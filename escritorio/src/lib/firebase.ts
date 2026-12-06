import { initializeApp } from "firebase/app";
import { getAuth, GoogleAuthProvider, browserLocalPersistence, setPersistence, signOut } from "firebase/auth";
import { defaultFirebaseConfig as d } from "./firebaseConfig";
import {
  clearIndexedDbPersistence,
  initializeFirestore,
  persistentLocalCache,
  persistentMultipleTabManager,
  terminate,
} from "firebase/firestore";
import { clearLiveCache } from "./useLive";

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

let signingOut = false;

/**
 * Cierra la sesión limpiando caché en memoria, listeners en vivo y persistencia IndexedDB
 * de Firestore, y recarga la vista para evitar fugas de datos entre usuarios en PCs compartidos.
 */
export async function signOutClean(): Promise<void> {
  if (signingOut) return;
  signingOut = true;
  try {
    clearLiveCache();
    try {
      localStorage.removeItem("nexur_last_page");
    } catch {
      // sin almacenamiento
    }
    try {
      await signOut(auth);
    } catch {
      // continuar limpieza local incluso si no hay red
    }
    try {
      await terminate(db);
    } catch {
      // ignorar si Firestore ya estaba terminado
    }
    try {
      await clearIndexedDbPersistence(db);
    } catch {
      // ignorar si otra instancia bloquea IndexedDB
    }
  } finally {
    window.location.reload();
  }
}
