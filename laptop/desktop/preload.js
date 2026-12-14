const { contextBridge, ipcRenderer } = require('electron');

contextBridge.exposeInMainWorld('typerBridge', {
  edit: (del, ins) => ipcRenderer.send('typing:edit', { del, ins }),
  move: (dx, dy) => ipcRenderer.send('mouse:move', { dx, dy }),
  click: (button) => ipcRenderer.send('mouse:click', button),
  scroll: (dy) => ipcRenderer.send('mouse:scroll', dy),
  getState: () => ipcRenderer.invoke('typing:get-state'),
  setEnabled: (on) => ipcRenderer.send('typing:set-enabled', !!on),
  onState: (cb) => ipcRenderer.on('typing:state', (e, s) => cb(s)),
  setConnState: (s) => ipcRenderer.send('app:conn-state', String(s)),
  onShutdown: (cb) => ipcRenderer.on('app:shutdown', () => cb()),
  shutdownDone: () => ipcRenderer.send('app:shutdown-done')
});

contextBridge.exposeInMainWorld('localStoreBridge', {
  getAll: (keys) => ipcRenderer.invoke('localstore:get-all', keys),
  set: (key, value) => ipcRenderer.send('localstore:set', { key, value })
});

contextBridge.exposeInMainWorld('appBridge', {
  logError: (msg) => ipcRenderer.send('app:log', String(msg)),
  reset: () => ipcRenderer.invoke('app:reset')
});

contextBridge.exposeInMainWorld('updateBridge', {
  check: () => ipcRenderer.invoke('update:check'),
  install: () => ipcRenderer.invoke('update:install')
});
