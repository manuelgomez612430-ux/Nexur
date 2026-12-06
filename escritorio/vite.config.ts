import { defineConfig, type Plugin } from "vite";
import react from "@vitejs/plugin-react";

function devCspPlugin(): Plugin {
  return {
    name: "dev-csp-ws",
    apply: "serve",
    transformIndexHtml(html) {
      return html.replace("connect-src 'self' ", "connect-src 'self' ws://localhost:5173 ");
    },
  };
}

export default defineConfig({
  plugins: [react(), devCspPlugin()],
  base: "/",
  server: { port: 5173, strictPort: true, host: "localhost" },
  build: { outDir: "dist", emptyOutDir: true },
});
