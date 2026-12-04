const { contextBridge, ipcRenderer } = require('electron');

// contextIsolation:true nên giao diện (index.html) không gọi thẳng được require('electron');
// preload này chỉ lộ ra đúng những hàm cần thiết.

// Gõ vào BẤT KỲ ứng dụng nào đang được chọn trên máy tính (xem typer.js trong main process).
contextBridge.exposeInMainWorld('typerBridge', {
  edit: (del, ins) => ipcRenderer.send('typing:edit', { del, ins }),
  getState: () => ipcRenderer.invoke('typing:get-state'),
  setEnabled: (on) => ipcRenderer.send('typing:set-enabled', !!on),
  test: () => ipcRenderer.invoke('typing:test'),
  setAutostart: (on) => ipcRenderer.send('app:set-autostart', !!on),
  hideWindow: () => ipcRenderer.send('app:hide-window')
});

// Kho lưu cục bộ (mã kết nối đã lưu, thư mục lưu tệp) - ghi file thật qua main.js.
contextBridge.exposeInMainWorld('localStoreBridge', {
  getAll: (keys) => ipcRenderer.invoke('localstore:get-all', keys),
  set: (key, value) => ipcRenderer.send('localstore:set', { key, value })
});

// Truyền tệp: chọn thư mục lưu + ghi tệp nhận được xuống đĩa TỪNG ĐOẠN.
contextBridge.exposeInMainWorld('recordingBridge', {
  chooseFolder: () => ipcRenderer.invoke('recording:choose-folder'),
  startFile: (folder, filename) => ipcRenderer.invoke('recording:start-file', { folder, filename }),
  appendBinary: (recordingId, data) => ipcRenderer.invoke('recording:append-binary', { recordingId, data }),
  finishFile: (recordingId) => ipcRenderer.invoke('recording:finish-file', recordingId),
  cancelFile: (recordingId) => ipcRenderer.invoke('recording:cancel-file', recordingId)
});

// Lịch sử quét QR (các giá trị điện thoại quét và đã gõ) -> xuất Excel.
contextBridge.exposeInMainWorld('scanHistoryBridge', {
  add: (text) => ipcRenderer.send('scanhistory:add', text),
  exportXlsx: () => ipcRenderer.invoke('scanhistory:export')
});
