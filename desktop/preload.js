const { contextBridge, ipcRenderer } = require('electron');

// contextIsolation:true nên giao diện (index.html) không gọi thẳng được require('electron');
// preload này chỉ lộ ra đúng những hàm cần thiết.

// Gõ vào BẤT KỲ ứng dụng nào đang được chọn trên máy tính (xem typer.js trong main process).
contextBridge.exposeInMainWorld('typerBridge', {
  edit: (ins) => ipcRenderer.send('typing:edit', { ins }),
  getState: () => ipcRenderer.invoke('typing:get-state'),
  setEnabled: (on) => ipcRenderer.send('typing:set-enabled', !!on),
  test: () => ipcRenderer.invoke('typing:test'),
  setAutostart: (on) => ipcRenderer.send('app:set-autostart', !!on),
  hideWindow: () => ipcRenderer.send('app:hide-window'),
  setConnState: (s) => ipcRenderer.send('app:conn-state', String(s))
});

// Ghi lỗi giao diện vào error.log (main.js)
contextBridge.exposeInMainWorld('appBridge', {
  logError: (msg) => ipcRenderer.send('app:log', String(msg))
});

// Kho lưu cục bộ (trạng thái kết nối đã lưu) - ghi file thật qua main.js.
contextBridge.exposeInMainWorld('localStoreBridge', {
  getAll: (keys) => ipcRenderer.invoke('localstore:get-all', keys),
  set: (key, value) => ipcRenderer.send('localstore:set', { key, value })
});
