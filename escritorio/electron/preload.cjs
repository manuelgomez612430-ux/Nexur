const { contextBridge, ipcRenderer } = require("electron");

contextBridge.exposeInMainWorld("nexurDesktop", {
  notify: (title, body) => ipcRenderer.invoke("notify", { title, body }),
  isDesktop: true,
});
