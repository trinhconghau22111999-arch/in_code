const { app, BrowserWindow, Menu, Tray, ipcMain, nativeImage } = require('electron');
const path = require('path');
const fs = require('fs');
const os = require('os');
const typer = require('./typer');
const updater = require('./updater');

app.commandLine.appendSwitch('disable-features', 'WebRtcHideLocalIpsWithMdns');

const APP_DATA_DIR = path.join(os.homedir(), '.nhan-nhap-lieu-2');
const ICON_PATH = path.join(__dirname, 'build', 'icon.ico');
const STORE_KEYS = ['typing-settings', 'cam-room-codes'];
const STATUS_COLORS = { off: [120, 120, 120], connecting: [255, 190, 0], connected: [0, 200, 90] };

let mainWindow = null;
let tray = null;
let quitting = false;
let typingEnabled = true;
let connState = 'off';
let baseImg = null;
const statusIcons = {};

const gotLock = app.requestSingleInstanceLock();
if (!gotLock) app.quit();
app.on('second-instance', () => showMainWindow());

function ensureDir() { fs.mkdirSync(APP_DATA_DIR, { recursive: true }); }

function logError(where, err) {
  try {
    ensureDir();
    fs.appendFileSync(path.join(APP_DATA_DIR, 'error.log'),
      new Date().toISOString() + ' [' + where + '] ' + ((err && err.stack) || err) + '\n');
  } catch (e) {}
}
process.on('uncaughtException', (err) => logError('main', err));

function storePath(key) { return path.join(APP_DATA_DIR, key + '.json'); }
function readStore(key) {
  try { return JSON.parse(fs.readFileSync(storePath(key), 'utf8')); } catch (e) { return null; }
}
function writeStore(key, value) {
  ensureDir();
  fs.writeFileSync(storePath(key), JSON.stringify(value));
}

// Công tắc On/Off: mặc định luôn BẬT mỗi lần mở app (không nhớ trạng thái tắt).
function setTypingEnabled(on) {
  typingEnabled = !!on;
  updateTray();
  try { if (mainWindow) mainWindow.webContents.send('typing:state', { enabled: typingEnabled }); } catch (e) {}
}

ipcMain.handle('localstore:get-all', (e, keys) => {
  const out = {};
  for (const k of (keys || [])) if (STORE_KEYS.includes(k)) out[k] = readStore(k);
  return out;
});
ipcMain.on('localstore:set', (e, payload) => {
  if (!payload || !STORE_KEYS.includes(payload.key)) return;
  try { writeStore(payload.key, payload.value); } catch (err) { logError('store', err); }
});
ipcMain.on('typing:edit', (e, payload) => {
  if (!typingEnabled || !payload) return;
  const del = Math.max(0, Math.min(payload.del | 0, 1000000));
  const ins = typeof payload.ins === 'string' ? payload.ins : '';
  typer.edit(del, ins);
});
ipcMain.on('mouse:move', (e, p) => {
  if (!typingEnabled || !p) return;
  const lim = (v) => Math.max(-2000, Math.min(v | 0, 2000));
  typer.move(lim(p.dx), lim(p.dy));
});
ipcMain.on('mouse:click', (e, b) => {
  if (!typingEnabled) return;
  typer.click(b === 'right' ? 'right' : 'left');
});
ipcMain.on('mouse:scroll', (e, dy) => {
  if (!typingEnabled) return;
  typer.scroll(dy);
});
ipcMain.handle('typing:get-state', () => ({ enabled: typingEnabled }));
ipcMain.on('typing:set-enabled', (e, on) => setTypingEnabled(on));
ipcMain.on('app:conn-state', (e, s) => {
  if (!['off', 'connecting', 'connected'].includes(s) || s === connState) return;
  connState = s;
  updateTray();
  applyStatusVisuals();
});
ipcMain.on('app:log', (e, msg) => logError('renderer', msg));
ipcMain.handle('update:check', async () => {
  try { return Object.assign({ ok: true }, await updater.check()); }
  catch (e) { logError('update-check', e); return { ok: false, error: String(e.message || e) }; }
});
ipcMain.handle('update:install', async () => {
  try {
    const r = Object.assign({ ok: true }, await updater.installLatest());
    // Trình cài đặt không cài đè được khi app còn chạy (và nút X chỉ thu nhỏ xuống khay),
    // nên app tự thoát hẳn ngay sau khi mở trình cài đặt. Cài xong thì mở lại app.
    setTimeout(() => { quitting = true; app.quit(); }, 1500);
    return r;
  }
  catch (e) { logError('update-install', e); return { ok: false, error: String(e.message || e) }; }
});

function fallbackBase(size) {
  const b = Buffer.alloc(size * size * 4);
  for (let i = 0; i < b.length; i += 4) { b[i] = 0xC0; b[i + 1] = 0x70; b[i + 2] = 0x20; b[i + 3] = 255; }
  return nativeImage.createFromBitmap(b, { width: size, height: size });
}

function makeStatusIcon(state, size) {
  const key = state + ':' + size;
  if (statusIcons[key]) return statusIcons[key];
  const img = (baseImg && !baseImg.isEmpty())
    ? baseImg.resize({ width: size, height: size, quality: 'best' })
    : fallbackBase(size);
  const buf = Buffer.from(img.toBitmap());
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

function connLabel() {
  return connState === 'connected' ? 'Đã kết nối điện thoại'
    : connState === 'connecting' ? 'Đang kết nối...'
    : 'Chưa kết nối';
}

function applyStatusVisuals() {
  try { if (tray) tray.setImage(makeStatusIcon(connState, 32)); } catch (e) {}
  try { if (mainWindow) mainWindow.setOverlayIcon(makeStatusIcon(connState, 16), connLabel()); } catch (e) {}
}

function updateTray() {
  if (!tray) return;
  tray.setToolTip('Nhận Nhập Liệu 2 - ' + connLabel());
  tray.setContextMenu(Menu.buildFromTemplate([
    { label: connLabel(), enabled: false },
    { type: 'separator' },
    { label: 'Mở cửa sổ', click: () => showMainWindow() },
    { type: 'separator' },
    { label: 'Cho phép gõ vào ô đang chọn', type: 'checkbox', checked: typingEnabled,
      click: (item) => setTypingEnabled(item.checked) },
    { type: 'separator' },
    { label: 'Thoát hẳn app', click: () => { quitting = true; app.quit(); } }
  ]));
}

function showMainWindow() {
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function createWindow() {
  const startedAtLogin = (() => {
    try { return app.getLoginItemSettings().wasOpenedAtLogin; } catch (e) { return false; }
  })();
  const opts = {
    width: 540, height: 640, show: false, autoHideMenuBar: true,
    title: 'Nhận Nhập Liệu 2',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false
    }
  };
  if (fs.existsSync(ICON_PATH)) opts.icon = ICON_PATH;
  mainWindow = new BrowserWindow(opts);
  mainWindow.loadFile('index.html');
  mainWindow.once('ready-to-show', () => {
    if (startedAtLogin) { mainWindow.showInactive(); mainWindow.minimize(); }
    else { mainWindow.show(); mainWindow.focus(); }
    applyStatusVisuals();
  });
  mainWindow.on('close', (e) => {
    if (!quitting) { e.preventDefault(); mainWindow.minimize(); }
  });
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) require('electron').shell.openExternal(url);
    return { action: 'deny' };
  });
}

function createTray() {
  try {
    tray = new Tray(makeStatusIcon(connState, 32));
    tray.on('click', showMainWindow);
    tray.on('double-click', showMainWindow);
    updateTray();
  } catch (err) {
    logError('tray', err);
  }
  if (!tray) showMainWindow();
}

app.on('before-quit', () => { quitting = true; typer.stop(); });
app.on('window-all-closed', () => {});

app.whenReady().then(() => {
  if (!gotLock) return;
  try { baseImg = nativeImage.createFromPath(ICON_PATH); } catch (e) { baseImg = null; }
  typer.start();
  try { app.setLoginItemSettings({ openAtLogin: true }); } catch (e) {}
  createWindow();
  createTray();
});
