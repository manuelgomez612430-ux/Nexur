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

function startStaticServer() {
  const root = path.join(__dirname, "..", "dist");
  return new Promise((resolve, reject) => {
    const server = http.createServer((req, res) => {
      const urlPath = decodeURIComponent((req.url || "/").split("?")[0]);
      let filePath = path.normalize(path.join(root, urlPath));
      if (!filePath.startsWith(root)) {
        res.writeHead(403);
        return res.end();
      }
      if (!fs.existsSync(filePath) || fs.statSync(filePath).isDirectory()) {
        filePath = path.join(root, "index.html");
      }
      res.writeHead(200, { "Content-Type": MIME[path.extname(filePath)] || "application/octet-stream" });
      fs.createReadStream(filePath).pipe(res);
    });
    server.on("error", reject);
    server.listen(PROD_PORT, "localhost", () => resolve(`http://localhost:${PROD_PORT}`));
  });
}

const AUTH_HOSTS = ["accounts.google.com", "firebaseapp.com", "googleapis.com"];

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
    },
  });

  // Ventanas emergentes: las de inicio de sesión de Google se abren dentro de la app,
  // cualquier otro enlace (Google Maps, WhatsApp...) se abre en el navegador.
  win.webContents.setWindowOpenHandler(({ url }) => {
    try {
      const host = new URL(url).hostname;
      if (AUTH_HOSTS.some((h) => host === h || host.endsWith("." + h))) {
        return { action: "allow", overrideBrowserWindowOptions: { width: 520, height: 680, autoHideMenuBar: true } };
      }
    } catch (_) {}
    shell.openExternal(url);
    return { action: "deny" };
  });

  const url = IS_DEV ? DEV_URL : await startStaticServer();
  await win.loadURL(url);
}

ipcMain.handle("notify", (_e, { title, body }) => {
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
