const { app, BrowserWindow, Menu, Tray, ipcMain, nativeImage, dialog, session } = require('electron');
const { execFile } = require('child_process');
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
// ===== Ngoại lệ Tường lửa Windows (cùng tên 2 quy tắc với trình cài đặt, xem build/installer.nsh) =====
const FW_RULE_IN = 'Nhan Nhap Lieu 2 (in)';
const FW_RULE_OUT = 'Nhan Nhap Lieu 2 (out)';
let fwQueue = Promise.resolve(); // xếp hàng để bật/tắt nhanh liên tiếp không chạy chồng nhau

function run(cmd, args) {
  return new Promise((resolve) => {
    try { execFile(cmd, args, { windowsHide: true }, (err, stdout) => resolve({ ok: !err, out: String(stdout || '') })); }
    catch (e) { resolve({ ok: false, out: '' }); }
  });
}

// Chạy 1 dòng lệnh cmd với quyền Quản trị (hiện hộp UAC). Trả về false nếu người dùng từ chối.
function runElevated(cmdLine) {
  const ps = "Start-Process -FilePath cmd.exe -Verb RunAs -WindowStyle Hidden -Wait -ArgumentList '" +
    ('/c ' + cmdLine).replace(/'/g, "''") + "'";
  return run('powershell.exe', ['-NoProfile', '-NonInteractive', '-Command', ps]);
}

async function firewallIsOn() {
  for (const prof of ['StandardProfile', 'PublicProfile', 'DomainProfile']) {
    const r = await run('reg.exe', ['query', 'HKLM\\SYSTEM\\CurrentControlSet\\Services\\SharedAccess\\Parameters\\FirewallPolicy\\' + prof, '/v', 'EnableFirewall']);
    if (/0x1\b/.test(r.out)) return true;
  }
  return false;
}

async function firewallRuleExists(name) {
  const r = await run('netsh.exe', ['advfirewall', 'firewall', 'show', 'rule', 'name=' + name]);
  return r.ok && !/No rules match/i.test(r.out);
}

// TẮT app: xoá 2 quy tắc ngoại lệ (1 lần hộp UAC)
async function removeFirewallRules() {
  if (process.platform !== 'win32' || !app.isPackaged) return;
  if (!(await firewallRuleExists(FW_RULE_IN)) && !(await firewallRuleExists(FW_RULE_OUT))) return;
  const r = await runElevated('netsh advfirewall firewall delete rule name="' + FW_RULE_OUT + '" & netsh advfirewall firewall delete rule name="' + FW_RULE_IN + '"');
  logError('firewall', 'xoa ngoai le: ' + (r.ok ? 'xong' : 'khong chay duoc (co the da tu choi UAC)'));
}

// BẬT app: nếu Tường lửa đang bật và chưa có ngoại lệ thì hỏi lại, đồng ý thì thêm
async function askAddFirewallRules() {
  if (process.platform !== 'win32' || !app.isPackaged) return;
  if (!(await firewallIsOn())) return;
  if ((await firewallRuleExists(FW_RULE_IN)) && (await firewallRuleExists(FW_RULE_OUT))) return;
  const opts = {
    type: 'question', buttons: ['Có', 'Không'], defaultId: 0, cancelId: 1,
    title: 'Nhận Nhập Liệu 2',
    message: 'Tường lửa Windows đang BẬT và có thể chặn kết nối của ứng dụng.',
    detail: 'Bấm "Có" để thêm ngoại lệ cho ứng dụng này (cần quyền Quản trị, an toàn hơn là tắt hẳn tường lửa).\nBấm "Không" để bỏ qua.'
  };
  const win = (mainWindow && mainWindow.isVisible() && !mainWindow.isMinimized()) ? mainWindow : null;
  const res = win ? await dialog.showMessageBox(win, opts) : await dialog.showMessageBox(opts);
  if (res.response !== 0) return;
  const exe = process.execPath;
  const add = (n, d) => 'netsh advfirewall firewall add rule name="' + n + '" dir=' + d + ' action=allow program="' + exe + '" enable=yes profile=any';
  const r = await runElevated(add(FW_RULE_OUT, 'out') + ' & ' + add(FW_RULE_IN, 'in'));
  logError('firewall', 'them ngoai le: ' + (r.ok ? 'xong' : 'khong chay duoc (co the da tu choi UAC)'));
}

function setTypingEnabled(on) {
  const was = typingEnabled;
  typingEnabled = !!on;
  if (was !== typingEnabled) {
    fwQueue = fwQueue.then(typingEnabled ? askAddFirewallRules : removeFirewallRules).catch((e) => logError('firewall', e));
  }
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
// ===== Reset: xoá toàn bộ dữ liệu + cài đặt, đưa app về như vừa cài =====
// Dừng mọi hoạt động (xoá phòng Firebase, đóng WebRTC) -> dừng bộ gõ -> xoá thư mục dữ liệu và dữ liệu trình duyệt nhúng
// (localStorage, IndexedDB của Firebase, cache...) -> khởi động lại app (mặc định BẬT như mới cài).
// Cũng xoá ngoại lệ Tường lửa (hiện hộp UAC); sau khi mở lại, app hỏi xin ngoại lệ như lúc vừa cài.
let resetting = false;
ipcMain.handle('app:reset', async () => {
  if (resetting) return { ok: false, error: 'busy' };
  const opts = {
    type: 'warning', buttons: ['Reset', 'Huỷ'], defaultId: 1, cancelId: 1,
    title: 'Nhận Nhập Liệu 2',
    message: 'Reset app về như mới cài?',
    detail: 'Toàn bộ dữ liệu, cài đặt và ngoại lệ Tường lửa của app sẽ bị xoá (có thể hiện hộp xin quyền Quản trị), app sẽ tự khởi động lại.'
  };
  const res = (mainWindow && !mainWindow.isDestroyed()) ? await dialog.showMessageBox(mainWindow, opts) : await dialog.showMessageBox(opts);
  if (res.response !== 0) return { ok: false, cancelled: true };
  resetting = true;
  try {
    await cleanupRenderer(2500);
    typer.stop();
    try { await removeFirewallRules(); } catch (e) { logError('reset-firewall', e); }
    try { await session.defaultSession.clearStorageData(); } catch (e) { logError('reset-storage', e); }
    try { await session.defaultSession.clearCache(); } catch (e) { logError('reset-cache', e); }
    try { await session.defaultSession.clearAuthCache(); } catch (e) {}
    try { fs.rmSync(APP_DATA_DIR, { recursive: true, force: true, maxRetries: 10, retryDelay: 200 }); }
    catch (e) { logError('reset-files', e); }
    try { app.setLoginItemSettings({ openAtLogin: false }); } catch (e) {}
    quitting = true;
    app.relaunch({ args: process.argv.slice(1).concat(['--after-reset']) });
    app.exit(0);
    return { ok: true };
  } catch (e) {
    resetting = false;
    logError('reset', e);
    return { ok: false, error: String((e && e.message) || e) };
  }
});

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
    { label: 'Bật hoạt động của app', type: 'checkbox', checked: typingEnabled,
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
    mainWindow.show(); mainWindow.focus();
    applyStatusVisuals();
  });
  // Windows tắt máy / khởi động lại / đăng xuất: cho phép đóng cửa sổ (không chặn tắt máy) và dọn dẹp ngay.
  const onSessionEnd = () => { quitting = true; cleanupRenderer(); };
  mainWindow.on('query-session-end', onSessionEnd);
  mainWindow.on('session-end', onSessionEnd);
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

// Tắt máy / đăng xuất / thoát app: báo trang dừng MỌI hoạt động (xoá phòng trên Firebase, đóng WebRTC) giống công tắc Tắt,
// nhưng KHÔNG đụng tới tường lửa (không thể hiện hộp UAC lúc tắt máy). Mở máy lại app không tự bật, người dùng tự mở.
let cleaned = false;
function cleanupRenderer(timeoutMs) {
  return new Promise((resolve) => {
    if (cleaned || !mainWindow || mainWindow.isDestroyed()) { cleaned = true; return resolve(); }
    cleaned = true;
    let done = false;
    const fin = () => { if (!done) { done = true; resolve(); } };
    ipcMain.once('app:shutdown-done', fin);
    try { mainWindow.webContents.send('app:shutdown'); } catch (e) { return fin(); }
    setTimeout(fin, timeoutMs || 1200);
  });
}
app.on('before-quit', (e) => {
  quitting = true;
  if (!cleaned) {
    e.preventDefault();
    cleanupRenderer().then(() => { typer.stop(); app.quit(); });
    return;
  }
  typer.stop();
});
app.on('window-all-closed', () => {});

app.whenReady().then(() => {
  if (!gotLock) return;
  try { baseImg = nativeImage.createFromPath(ICON_PATH); } catch (e) { baseImg = null; }
  typer.start();
  // Không còn tự chạy cùng Windows: xoá mục khởi động cũ (nếu bản trước đã đăng ký) - người dùng tự mở app.
  try { app.setLoginItemSettings({ openAtLogin: false }); } catch (e) {}
  createWindow();
  createTray();
  // Vừa reset xong: hỏi xin ngoại lệ Tường lửa như lúc vừa cài (nếu Tường lửa đang bật).
  if (process.argv.includes('--after-reset')) fwQueue = fwQueue.then(askAddFirewallRules).catch((e) => logError('firewall', e));
});
