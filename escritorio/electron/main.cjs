// Proceso principal de Electron para GoMezMart Negocios.
// En producción sirve la carpeta dist/ desde http://localhost:<puerto> para que
// Firebase Auth funcione ("localhost" es un dominio autorizado por defecto).
const { app, BrowserWindow, shell, Notification, ipcMain } = require("electron");
const http = require("http");
const fs = require("fs");
const path = require("path");

const IS_DEV = process.env.NEXUR_DEV === "1";
const DEV_URL = "http://localhost:5173";
const PROD_PORT = 51780;
const APP_ORIGIN = new URL(IS_DEV ? DEV_URL : `http://localhost:${PROD_PORT}`).origin;

const PROD_CSP = [
  "default-src 'self'",
  "script-src 'self' https://apis.google.com https://*.firebaseapp.com",
  "connect-src 'self' https://*.googleapis.com https://*.firebaseio.com https://*.firebaseapp.com wss://*.firebaseio.com",
  "img-src 'self' data: blob: https:",
  "style-src 'self' 'unsafe-inline' https://fonts.googleapis.com",
  "font-src https://fonts.gstatic.com",
  "frame-src https://*.firebaseapp.com https://accounts.google.com",
  "object-src 'none'",
  "base-uri 'self'",
  "frame-ancestors 'none'",
].join("; ");

const SECURITY_HEADERS = {
  "Content-Security-Policy": PROD_CSP,
  "X-Content-Type-Options": "nosniff",
  "X-Frame-Options": "DENY",
};

const MIME = {
  ".html": "text/html; charset=utf-8",
  ".js": "text/javascript; charset=utf-8",
  ".css": "text/css; charset=utf-8",
  ".svg": "image/svg+xml",
  ".png": "image/png",
  ".jpg": "image/jpeg",
  ".ico": "image/x-icon",
  ".json": "application/json",
  ".woff2": "font/woff2",
};

function isAppOrigin(rawUrl) {
  try {
    return new URL(rawUrl).origin === APP_ORIGIN;
  } catch (_) {
    return false;
  }
}

function matchesHost(hostname, allowedHosts) {
  const host = hostname.toLowerCase();
  return allowedHosts.some((h) => host === h || host.endsWith("." + h));
}

function sanitizeNotificationText(value, maxLen) {
  if (typeof value !== "string") return "";
  return value
    .replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F\u007F]/g, "")
    .trim()
    .slice(0, maxLen);
}

function startStaticServer() {
  const root = path.resolve(__dirname, "..", "dist");
  return new Promise((resolve, reject) => {
    const server = http.createServer((req, res) => {
      let urlPath;
      try {
        urlPath = decodeURIComponent((req.url || "/").split("?")[0]);
      } catch (_) {
        res.writeHead(400, { "Content-Type": "text/plain; charset=utf-8", "X-Content-Type-Options": "nosniff" });
        return res.end("Bad Request");
      }
      if (urlPath.includes("\0")) {
        res.writeHead(400, { "Content-Type": "text/plain; charset=utf-8", "X-Content-Type-Options": "nosniff" });
        return res.end("Bad Request");
      }
      let filePath = path.resolve(root, urlPath.replace(/^[/\\]+/, ""));
      const rel = path.relative(root, filePath);
      if (rel.startsWith("..") || path.isAbsolute(rel)) {
        res.writeHead(403, { "Content-Type": "text/plain; charset=utf-8", "X-Content-Type-Options": "nosniff" });
        return res.end("Forbidden");
      }
      if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
        filePath = path.join(root, "index.html");
      }
      res.writeHead(200, {
        "Content-Type": MIME[path.extname(filePath)] || "application/octet-stream",
        ...SECURITY_HEADERS,
      });
      const stream = fs.createReadStream(filePath);
      stream.on("error", () => {
        if (!res.headersSent) res.writeHead(500, { "Content-Type": "text/plain; charset=utf-8" });
        res.end();
      });
      stream.pipe(res);
    });
    server.on("error", reject);
    server.listen(PROD_PORT, "localhost", () => resolve(`http://localhost:${PROD_PORT}`));
  });
}

const AUTH_HOSTS = ["accounts.google.com", "firebaseapp.com", "googleapis.com"];
const EXTERNAL_HOSTS = [
  "wa.me",
  "api.whatsapp.com",
  "web.whatsapp.com",
  "www.google.com",
  "maps.google.com",
  "maps.app.goo.gl",
];

async function createWindow() {
  const win = new BrowserWindow({
    width: 1360,
    height: 860,
    minWidth: 1024,
    minHeight: 680,
    backgroundColor: "#0F0A1F",
    title: "GoMezMart Negocios",
    autoHideMenuBar: true,
    icon: path.join(__dirname, "..", "build", "icon.png"),
    webPreferences: {
      preload: path.join(__dirname, "preload.cjs"),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: true,
      webSecurity: true,
    },
  });

  // Bloquea cualquier navegación de la ventana principal fuera del origen local de la app.
  win.webContents.on("will-navigate", (event, targetUrl) => {
    if (!isAppOrigin(targetUrl)) {
      event.preventDefault();
    }
  });
  win.webContents.on("will-redirect", (event, targetUrl) => {
    if (!isAppOrigin(targetUrl)) {
      event.preventDefault();
    }
  });

  // Ventanas emergentes: las de inicio de sesión de Google (solo HTTPS) se abren dentro de la app
  // en un contexto aislado; solo enlaces HTTPS de dominios permitidos (Maps, WhatsApp) se abren externamente.
  win.webContents.setWindowOpenHandler(({ url }) => {
    try {
      const parsed = new URL(url);
      if (parsed.protocol === "https:" && matchesHost(parsed.hostname, AUTH_HOSTS)) {
        return {
          action: "allow",
          overrideBrowserWindowOptions: {
            width: 520,
            height: 680,
            autoHideMenuBar: true,
            webPreferences: {
              contextIsolation: true,
              nodeIntegration: false,
              sandbox: true,
              webSecurity: true,
            },
          },
        };
      }
      if (parsed.protocol === "https:" && matchesHost(parsed.hostname, EXTERNAL_HOSTS)) {
        shell.openExternal(parsed.toString());
      }
    } catch (_) {
      // URL inválida o esquema no permitido: ignorar de forma segura
    }
    return { action: "deny" };
  });

  const url = IS_DEV ? DEV_URL : await startStaticServer();
  await win.loadURL(url);
}

ipcMain.handle("notify", (event, payload) => {
  const senderUrl = event.senderFrame?.url;
  if (!senderUrl || !isAppOrigin(senderUrl)) return;
  if (!payload || typeof payload !== "object") return;
  const title = sanitizeNotificationText(payload.title, 120);
  const body = sanitizeNotificationText(payload.body, 400);
  if (!title && !body) return;
  if (Notification.isSupported()) new Notification({ title, body }).show();
});

app.setAppUserModelId("com.gomezmart.negocios");
app.whenReady().then(createWindow);
app.on("window-all-closed", () => {
  if (process.platform !== "darwin") app.quit();
});
app.on("activate", () => {
  if (BrowserWindow.getAllWindows().length === 0) createWindow();
});
