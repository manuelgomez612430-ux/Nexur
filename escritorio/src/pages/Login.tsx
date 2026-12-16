import { useState, type FormEvent } from "react";
import { sendPasswordResetEmail, signInWithEmailAndPassword, signInWithPopup } from "firebase/auth";
import { auth, googleProvider } from "../lib/firebase";

const friendly = (code: string) =>
  ({
    "auth/invalid-credential": "Correo o contraseña incorrectos.",
    "auth/invalid-email": "El correo no es válido.",
    "auth/user-not-found": "No existe una cuenta con ese correo.",
    "auth/wrong-password": "Contraseña incorrecta.",
    "auth/too-many-requests": "Demasiados intentos. Espera un momento.",
    "auth/network-request-failed": "Sin conexión a internet.",
    "auth/popup-closed-by-user": "Cerraste la ventana de Google.",
    "auth/unauthorized-domain": "Falta autorizar 'localhost' en Firebase Authentication > Dominios autorizados.",
  })[code] ?? "No se pudo iniciar sesión. Intenta de nuevo.";

export default function Login() {
  const [email, setEmail] = useState("");
  const [pass, setPass] = useState("");
  const [show, setShow] = useState(false);
  const [busy, setBusy] = useState(false);
  const [err, setErr] = useState("");
  const [info, setInfo] = useState("");

  const run = async (fn: () => Promise<unknown>) => {
    setBusy(true); setErr(""); setInfo("");
    try { await fn(); } catch (e) { setErr(friendly((e as { code?: string }).code ?? "")); } finally { setBusy(false); }
  };

  const submit = (e: FormEvent) => { e.preventDefault(); run(() => signInWithEmailAndPassword(auth, email.trim(), pass)); };
  const reset = () => {
    if (!email.trim()) return setErr("Escribe tu correo para enviarte el enlace.");
    run(async () => { await sendPasswordResetEmail(auth, email.trim()); setInfo("Te enviamos un correo para cambiar tu contraseña."); });
  };

  return (
    <div className="login-bg">
      <div className="orb o1" />
      <div className="orb o2" />
      <div className="login-split">
        <div className="login-hero">
          <img src="/logo.png" alt="GoMezMart" className="hero-logo" />
          <h2>Tu negocio, ahora también en la PC</h2>
          <ul>
            <li>🧾 Caja rápida con nota de venta (boleta y factura próximamente)</li>
            <li>🛵 Pedidos del Mercado en tiempo real</li>
            <li>🏨 Hotel: habitaciones, reservas y huéspedes</li>
            <li>💰 Préstamos: cartera, cuotas y cobranza</li>
            <li>🔄 Sincronizado al instante con tu app</li>
          </ul>
          <p className="slogan-big">Gestiona · Conecta · Vende · Crece</p>
        </div>
        <form className="login-card" onSubmit={submit}>
          <h1>Bienvenido 👋</h1>
          <p className="muted">Ingresa con la misma cuenta de tu app GoMezMart.</p>

          <button type="button" className="btn google" disabled={busy} onClick={() => run(() => signInWithPopup(auth, googleProvider))}>
            <span className="g">G</span> Continuar con Google
          </button>
          <div className="divider"><span>o con tu correo</span></div>

          <label className="field"><span>Correo</span>
            <input type="email" value={email} onChange={(e) => setEmail(e.target.value)} required autoFocus placeholder="tucorreo@gmail.com" />
          </label>
          <label className="field"><span>Contraseña</span>
            <div className="input-addon">
              <input type={show ? "text" : "password"} value={pass} onChange={(e) => setPass(e.target.value)} required />
              <button type="button" className="addon" onClick={() => setShow(!show)}>{show ? "Ocultar" : "Ver"}</button>
            </div>
          </label>
          <button type="button" className="link" onClick={reset}>¿Olvidaste tu contraseña?</button>

          {err && <div className="error">{err}</div>}
          {info && <div className="success">{info}</div>}

          <button className="btn primary full" disabled={busy}>{busy ? "Ingresando…" : "Ingresar"}</button>
        </form>
      </div>
    </div>
  );
}
