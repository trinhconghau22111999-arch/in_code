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
  if (w) w.hide();
});


// ====== Chạy ngầm: không hiện cửa sổ, chỉ có biểu tượng nhỏ ở khay hệ thống ======
// Cửa sổ vẫn được tạo nhưng ẨN HOÀN TOÀN (chỉ để chạy phần kết nối điện thoại).
// Biểu tượng khay CHỚP liên tục (1 giây 2 lần) khi đang kết nối với điện thoại.
let mainWindow = null;
let tray = null;
let quitting = false;
let connState = 'off'; // 'off' | 'connecting' | 'connected'
let blinkTimer = null;
const ICON_PATH = path.join(__dirname, 'build', 'icon.ico');
let trayImg = null;
const emptyImg = nativeImage.createEmpty();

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
  mainWindow.on('close', (e) => { if (!quitting) { e.preventDefault(); mainWindow.hide(); } });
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

// Khi ĐANG kết nối: biểu tượng khay chớp liên tục, 1 giây chớp 2 lần
// (mỗi lần chớp = tắt rồi sáng lại, đổi trạng thái mỗi 250ms). Mất kết nối thì ngừng chớp.
function startBlink() {
  if (!tray || !trayImg) return;
  stopBlink();
  let off = false;
  blinkTimer = setInterval(() => {
    off = !off;
    try { tray.setImage(off ? emptyImg : trayImg); } catch (e) {}
  }, 250);
}
function stopBlink() {
  if (blinkTimer) { clearInterval(blinkTimer); blinkTimer = null; }
  if (tray && trayImg) { try { tray.setImage(trayImg); } catch (e) {} }
}

ipcMain.on('app:conn-state', (e, state) => {
  if (!['off', 'connecting', 'connected'].includes(state) || state === connState) return;
  connState = state;
  updateTray();
  if (state === 'connected') startBlink(); else stopBlink();
});

function createTray() {
  try {
    const img = nativeImage.createFromPath(ICON_PATH);
    trayImg = img.isEmpty() ? nativeImage.createEmpty() : img;
    tray = new Tray(trayImg);
    updateTray();
  } catch (err) { /* không có khay thì thôi */ }
}

app.on('before-quit', () => { quitting = true; typer.stop(); });

app.whenReady().then(() => {
  if (!gotSingleLock) return; // đã có 1 bản đang chạy - bản này sắp thoát
  loadTypingSettings();
  typer.start(); // khởi động sẵn để lần gõ đầu tiên không bị trễ
  createWindow();
  createTray();
});

// Luôn chạy nền: đóng hết cửa sổ cũng không thoát (chỉ thoát bằng menu khay).
app.on('window-all-closed', () => { if (!tray && process.platform !== 'darwin') app.quit(); });
