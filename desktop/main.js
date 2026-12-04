const { app, BrowserWindow, Menu, Tray, ipcMain, shell, nativeImage } = require('electron');
// Chế độ LAN: để WebRTC lộ địa chỉ IP thật của mạng nội bộ (thay vì tên ẩn xxxx.local)
// giúp điện thoại Android tìm đúng đường tới máy tính trong cùng Wi-Fi.
app.commandLine.appendSwitch('disable-features', 'WebRtcHideLocalIpsWithMdns');
const path = require('path');
const fs = require('fs');
const os = require('os');
const { Typer } = require('./typer');

Menu.setApplicationMenu(null);

// ====== Ứng dụng nhận nhập liệu (không còn là trình duyệt) ======
// Cửa sổ nhỏ chỉ để kết nối với điện thoại. Chữ nhận được từ điện thoại được GÕ THẬT
// vào vị trí con trỏ của BẤT KỲ ứng dụng nào đang được chọn trên máy tính (xem typer.js).
// Đóng cửa sổ chỉ ẩn xuống khay hệ thống - app vẫn chạy ngầm để tiếp tục nhận; muốn
// thoát hẳn: chuột phải biểu tượng ở khay -> Thoát.

const gotSingleLock = app.requestSingleInstanceLock();
if (!gotSingleLock) { app.quit(); }

// Dữ liệu riêng của app này (trạng thái kết nối đã lưu, công tắc gõ).
const APP_DATA_DIR = path.join(os.homedir(), '.nhan-nhap-lieu');
function ensureDirSafe(dir) {
  if (!fs.existsSync(dir)) fs.mkdirSync(dir, { recursive: true });
}
function localStoreFile(key) {
  const safeKey = String(key).replace(/[^a-zA-Z0-9_-]/g, ''); // chống path traversal
  return path.join(APP_DATA_DIR, safeKey + '.json');
}
function readLocalStoreValue(key) {
  const file = localStoreFile(key);
  if (!fs.existsSync(file)) return null;
  try { return JSON.parse(fs.readFileSync(file, 'utf8') || 'null'); } catch (err) { return null; }
}
function writeLocalStoreValue(key, value) {
  fs.writeFileSync(localStoreFile(key), JSON.stringify(value, null, 2), 'utf8');
}

const STORE_KEYS = ['cam-room-codes', 'typing-settings'];
ipcMain.handle('localstore:get-all', (e, keys) => {
  const result = {};
  for (const key of keys || []) {
    if (!STORE_KEYS.includes(key)) continue;
    try { ensureDirSafe(APP_DATA_DIR); result[key] = readLocalStoreValue(key); } catch (err) { result[key] = null; }
  }
  return result;
});
ipcMain.on('localstore:set', (e, { key, value }) => {
  if (!STORE_KEYS.includes(key)) return;
  try { ensureDirSafe(APP_DATA_DIR); writeLocalStoreValue(key, value); } catch (err) { /* bỏ qua */ }
});

// ====== Gõ vào máy tính ======
const typer = new Typer();
let typingEnabled = true; // công tắc "Cho phép gõ vào máy tính" (lưu lại giữa các lần mở app)
function loadTypingSettings() {
  try {
    const s = readLocalStoreValue('typing-settings');
    if (s && typeof s.enabled === 'boolean') typingEnabled = s.enabled;
  } catch (e) {}
}
ipcMain.handle('typing:get-state', () => ({
  enabled: typingEnabled,
  supported: typer.supported,
  autostart: app.getLoginItemSettings().openAtLogin,
  lastError: typer.lastError
}));
ipcMain.on('typing:set-enabled', (e, enabled) => {
  typingEnabled = !!enabled;
  try { ensureDirSafe(APP_DATA_DIR); writeLocalStoreValue('typing-settings', { enabled: typingEnabled }); } catch (err) {}
  updateTray();
});
// Chỉ gõ `ins` (không còn xoá lùi).
ipcMain.on('typing:edit', (e, { del, ins }) => {
  if (!typingEnabled) return;
  typer.edit(0, ins);
});
ipcMain.handle('typing:test', () => {
  // Nút thử: gõ 1 dòng thử vào ô đang chọn ở app khác (người dùng bấm xong có 3 giây để chọn ô).
  return new Promise(resolve => setTimeout(() => {
    typer.edit(0, 'Thu go: Xin chao!');
    resolve(true);
  }, 3000));
});
ipcMain.on('app:set-autostart', (e, on) => {
  try { app.setLoginItemSettings({ openAtLogin: !!on }); } catch (err) {}
});
ipcMain.on('app:hide-window', (e) => {
  const w = BrowserWindow.fromWebContents(e.sender);
  if (w) w.minimize();
});


// ====== Chạy ngầm: không hiện cửa sổ, chỉ có biểu tượng nhỏ ở khay hệ thống ======
// Cửa sổ khởi động ở trạng thái THU NHỎ: có nút trên thanh taskbar nhưng không bật lên che màn hình.
// Bấm X cũng chỉ thu nhỏ (nút taskbar vẫn còn). Trạng thái kết nối hiện bằng CHẤM MÀU
// trên biểu tượng khay + biểu tượng phủ trên nút taskbar (xám = chưa, vàng = đang kết nối, xanh = đã kết nối).
let mainWindow = null;
let tray = null;
let quitting = false;
let connState = 'off'; // 'off' | 'connecting' | 'connected'
const ICON_PATH = path.join(__dirname, 'build', 'icon.ico');
let baseImg = null;
const statusIcons = {};
const STATUS_COLORS = { off: [154, 160, 166], connecting: [255, 176, 32], connected: [46, 204, 113] };

// Vẽ chấm tròn màu ở góc dưới-phải của biểu tượng gốc (có viền tối cho dễ nhìn).
function makeStatusIcon(state, size) {
  const key = state + ':' + size;
  if (statusIcons[key]) return statusIcons[key];
  if (!baseImg || baseImg.isEmpty()) return nativeImage.createEmpty();
  const img = baseImg.resize({ width: size, height: size, quality: 'best' });
  const buf = Buffer.from(img.toBitmap()); // BGRA
  const r = Math.max(3, Math.round(size * 0.22));
  const cx = size - r - 1, cy = size - r - 1;
  const [cr, cg, cb] = STATUS_COLORS[state] || STATUS_COLORS.off;
  for (let y = 0; y < size; y++) {
    for (let x = 0; x < size; x++) {
      const d = Math.hypot(x - cx, y - cy);
      if (d > r + 1.2) continue;
      const i = (y * size + x) * 4;
      if (d > r - 0.3) { buf[i] = 17; buf[i + 1] = 17; buf[i + 2] = 17; buf[i + 3] = 255; }
      else { buf[i] = cb; buf[i + 1] = cg; buf[i + 2] = cr; buf[i + 3] = 255; }
    }
  }
  return (statusIcons[key] = nativeImage.createFromBitmap(buf, { width: size, height: size }));
}

function applyStatusVisuals() {
  try { if (tray) tray.setImage(makeStatusIcon(connState, 32)); } catch (e) {}
  try { if (mainWindow) mainWindow.setOverlayIcon(makeStatusIcon(connState, 16), connLabel()); } catch (e) {}
}

function showMainWindow() {
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function createWindow() {
  mainWindow = new BrowserWindow({
    show: false,
    width: 440,
    height: 700,
    icon: ICON_PATH,
    autoHideMenuBar: true,
    title: 'Nhận Nhập Liệu',
    backgroundColor: '#12091c',
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      // Cửa sổ ẩn vẫn phải nhận dữ liệu đều đặn, không bị Chromium làm chậm.
      backgroundThrottling: false,
      preload: path.join(__dirname, 'preload.js')
    }
  });
  mainWindow.loadFile('index.html');
  // Mở app: hiện nút trên taskbar nhưng để cửa sổ thu nhỏ (không bật lên che màn hình).
  mainWindow.once('ready-to-show', () => { mainWindow.showInactive(); mainWindow.minimize(); applyStatusVisuals(); });
  // Bấm X: chỉ thu nhỏ xuống taskbar (app vẫn chạy). Thoát hẳn: chuột phải biểu tượng khay -> Thoát.
  mainWindow.on('close', (e) => { if (!quitting) { e.preventDefault(); mainWindow.minimize(); } });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  mainWindow.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('file:')) { e.preventDefault(); if (/^https?:\/\//i.test(url)) shell.openExternal(url); }
  });
}

function connLabel() {
  return connState === 'connected' ? 'Đã kết nối điện thoại'
       : connState === 'connecting' ? 'Đang kết nối...'
       : 'Chưa kết nối';
}

function updateTray() {
  if (!tray) return;
  tray.setToolTip('Nhận Nhập Liệu - ' + connLabel());
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: connLabel(), enabled: false },
    { type: 'separator' },
    { label: 'Cho phép gõ vào ô đang chọn', type: 'checkbox', checked: typingEnabled,
      click: (item) => {
        typingEnabled = item.checked;
        try { ensureDirSafe(APP_DATA_DIR); writeLocalStoreValue('typing-settings', { enabled: typingEnabled }); } catch (err) {}
      } },
    { label: 'Tự chạy khi mở Windows', type: 'checkbox', checked: app.getLoginItemSettings().openAtLogin,
      click: (item) => { try { app.setLoginItemSettings({ openAtLogin: item.checked }); } catch (err) {} } },
    { type: 'separator' },
    { label: 'Thoát', click: () => { quitting = true; app.quit(); } }
  ]));
}

ipcMain.on('app:conn-state', (e, state) => {
  if (!['off', 'connecting', 'connected'].includes(state) || state === connState) return;
  connState = state;
  updateTray();
  applyStatusVisuals();
});

function createTray() {
  try {
    tray = new Tray(makeStatusIcon(connState, 32));
    tray.on('click', showMainWindow);
    tray.on('double-click', showMainWindow);
    updateTray();
  } catch (err) { /* không có khay thì thôi */ }
}

app.on('second-instance', showMainWindow); // bấm lối tắt lần nữa -> hiện cửa sổ
app.on('before-quit', () => { quitting = true; typer.stop(); });

app.whenReady().then(() => {
  if (!gotSingleLock) return; // đã có 1 bản đang chạy - bản này sắp thoát
  baseImg = nativeImage.createFromPath(ICON_PATH);
  loadTypingSettings();
  typer.start(); // khởi động sẵn để lần gõ đầu tiên không bị trễ
  createWindow();
  createTray();
});

// Luôn chạy nền: đóng hết cửa sổ cũng không thoát (chỉ thoát bằng menu khay).
app.on('window-all-closed', () => { if (!tray && process.platform !== 'darwin') app.quit(); });
