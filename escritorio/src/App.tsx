import { useEffect, useState } from "react";
import { onAuthStateChanged, type User } from "firebase/auth";
import { auth, firebaseConfigured } from "./lib/firebase";
import { AppProvider } from "./lib/app";
import Login from "./pages/Login";
import Shell from "./components/Shell";

export default function App() {
  const [user, setUser] = useState<User | null | undefined>(undefined);
  useEffect(() => onAuthStateChanged(auth, (u) => setUser(u && !u.isAnonymous ? u : null)), []);

  useEffect(() => {
    try { document.documentElement.dataset.theme = localStorage.getItem("nexur_theme") || "light"; } catch { /* ignore */ }
  }, []);

  if (!firebaseConfigured) {
    return (
      <div className="login-bg">
        <div className="login-card">
          <img className="brand-mark big" src="/logo.png" alt="GoMezMart" />
          <h1>Falta la configuración de Firebase</h1>
          <p className="muted">Revisa <code>src/lib/firebaseConfig.ts</code>.</p>
        </div>
      </div>
    );
  }
  if (user === undefined) return <div className="splash"><img src="/logo.png" alt="" /><div className="spinner" /></div>;
  if (!user) return <Login />;
  return (
    <AppProvider user={user}>
      <Shell />
    </AppProvider>
  );
}
