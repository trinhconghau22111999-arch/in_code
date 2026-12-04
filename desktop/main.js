const { app, BrowserWindow, Menu, Tray, ipcMain, dialog, shell, nativeImage } = require('electron');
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

// Dữ liệu riêng của app này (mã kết nối đã lưu, thư mục lưu tệp, lịch sử quét).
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

const STORE_KEYS = ['cam-room-codes', 'cam-record-settings', 'typing-settings'];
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

// ====== Lich su quet: luu moi gia tri dien thoai quet va da go vao o nhap, roi
// xuat ra file Excel (.xlsx) - 1 cot doc, moi dong 1 gia tri - va mo luon.
// Tu viet bo ghi xlsx toi thieu (zip + XML) bang zlib co san, khong can them thu vien. ======
const SCAN_HISTORY_KEY = 'scan-history';
const SCAN_HISTORY_MAX = 50000;
function startOfToday() {
  const d = new Date();
  return new Date(d.getFullYear(), d.getMonth(), d.getDate()).getTime();
}
// Chi giu du lieu CUA HOM NAY: sang ngay moi thi du lieu ngay truoc bi xoa (file Excel
// da tai ve thu muc Tai xuong thi van con). Xoa khi: them du lieu, xuat Excel, mo app.
function pruneScanHistoryToToday() {
  try {
    ensureDirSafe(APP_DATA_DIR);
    const all = loadScanHistory();
    const sod = startOfToday();
    const kept = all.filter(x => x.t >= sod);
    if (kept.length !== all.length) writeLocalStoreValue(SCAN_HISTORY_KEY, kept);
    return kept;
  } catch (err) { return []; }
}
// Moi muc luu dang {t: thoi-diem(ms), v: noi dung}. Ban cu chi luu chuoi tran
// (khong co gio) -> doi sang {t, v} voi t = lan ghi cuoi cua file (gan nhat co the).
function loadScanHistory() {
  let list = readLocalStoreValue(SCAN_HISTORY_KEY);
  if (!Array.isArray(list)) return [];
  let legacyT = Date.now();
  try { legacyT = fs.statSync(localStoreFile(SCAN_HISTORY_KEY)).mtimeMs; } catch (e) {}
  return list.map(x => (x && typeof x === 'object' && 'v' in x) ? x : { t: legacyT, v: String(x) });
}
ipcMain.on('scanhistory:add', (e, text) => {
  try {
    const v = String(text == null ? '' : text).trim();
    if (!v) return;
    ensureDirSafe(APP_DATA_DIR);
    const now = Date.now();
    let list = pruneScanHistoryToToday();
    list.push({ t: now, v });
    if (list.length > SCAN_HISTORY_MAX) list = list.slice(-SCAN_HISTORY_MAX);
    writeLocalStoreValue(SCAN_HISTORY_KEY, list);
  } catch (err) { /* ghi lich su loi thi bo qua, khong anh huong viec nhap */ }
});
ipcMain.handle('scanhistory:count', () => {
  try { return loadScanHistory().length; } catch (err) { return 0; }
});
ipcMain.handle('scanhistory:clear', () => {
  try { ensureDirSafe(APP_DATA_DIR); writeLocalStoreValue(SCAN_HISTORY_KEY, []); return true; } catch (err) { return false; }
});

const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xEDB88320 ^ (c >>> 1)) : (c >>> 1);
    t[n] = c >>> 0;
  }
  return t;
})();
function crc32(buf) {
  let c = 0xFFFFFFFF;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xFF] ^ (c >>> 8);
  return (c ^ 0xFFFFFFFF) >>> 0;
}
function zipFiles(files) { // files: [{name, data(Buffer)}]
  const zlib = require('zlib');
  const locals = [], centrals = [];
  let offset = 0;
  for (const f of files) {
    const name = Buffer.from(f.name, 'utf8');
    const comp = zlib.deflateRawSync(f.data);
    const crc = crc32(f.data);
    const lh = Buffer.alloc(30);
    lh.writeUInt32LE(0x04034b50, 0); lh.writeUInt16LE(20, 4); lh.writeUInt16LE(0x0800, 6);
    lh.writeUInt16LE(8, 8); lh.writeUInt16LE(0, 10); lh.writeUInt16LE(0x21, 12);
    lh.writeUInt32LE(crc, 14); lh.writeUInt32LE(comp.length, 18); lh.writeUInt32LE(f.data.length, 22);
    lh.writeUInt16LE(name.length, 26); lh.writeUInt16LE(0, 28);
    locals.push(lh, name, comp);
    const ch = Buffer.alloc(46);
    ch.writeUInt32LE(0x02014b50, 0); ch.writeUInt16LE(20, 4); ch.writeUInt16LE(20, 6); ch.writeUInt16LE(0x0800, 8);
    ch.writeUInt16LE(8, 10); ch.writeUInt16LE(0, 12); ch.writeUInt16LE(0x21, 14);
    ch.writeUInt32LE(crc, 16); ch.writeUInt32LE(comp.length, 20); ch.writeUInt32LE(f.data.length, 24);
    ch.writeUInt16LE(name.length, 28); ch.writeUInt32LE(offset, 42);
    centrals.push(ch, name);
    offset += lh.length + name.length + comp.length;
  }
  const cd = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(files.length, 8); end.writeUInt16LE(files.length, 10);
  end.writeUInt32LE(cd.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, cd, end]);
}
function xmlEsc(v) {
  return String(v).replace(/[\u0000-\u0008\u000B\u000C\u000E-\u001F]/g, '')
    .replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;');
}
function buildXlsx(rows) { // rows: [{v, t}] -> A: noi dung (chu), B: gio (kieu gio that), C: ngay (kieu ngay that)
  // Gio va ngay ghi dang SO that cua Excel kem dinh dang hh:mm:ss / dd/mm/yyyy
  // de loc/sap xep theo ngay gio duoc. Dong 1 la tieu de + bo loc (AutoFilter).
  const cellStr = (ref, text, style) => `<c r="${ref}"${style ? ` s="${style}"` : ''} t="inlineStr"><is><t xml:space="preserve">${xmlEsc(text)}</t></is></c>`;
  const body = rows.map((x, i) => {
    const d = new Date(x.t);
    const r = i + 2;
    const dateSerial = Math.round(Date.UTC(d.getFullYear(), d.getMonth(), d.getDate()) / 86400000) + 25569;
    const timeFrac = (d.getHours() * 3600 + d.getMinutes() * 60 + d.getSeconds() + 0.001) / 86400; // +1ms de khong bi lam tron xuong giay truoc
    return `<row r="${r}">${cellStr('A' + r, x.v)}<c r="B${r}" s="1"><v>${timeFrac.toFixed(12)}</v></c><c r="C${r}" s="2"><v>${dateSerial}</v></c></row>`;
  }).join('');
  const header = `<row r="1">${cellStr('A1', 'Dữ liệu quét', 3)}${cellStr('B1', 'Giờ', 3)}${cellStr('C1', 'Ngày', 3)}</row>`;
  const last = rows.length + 1;
  const styles = '<?xml version="1.0" encoding="UTF-8" standalone="yes"?><styleSheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main">'
    + '<numFmts count="2"><numFmt numFmtId="164" formatCode="hh:mm:ss"/><numFmt numFmtId="165" formatCode="dd/mm/yyyy"/></numFmts>'
    + '<fonts count="2"><font><sz val="11"/><name val="Calibri"/></font><font><b/><sz val="11"/><name val="Calibri"/></font></fonts>'
    + '<fills count="2"><fill><patternFill patternType="none"/></fill><fill><patternFill patternType="gray125"/></fill></fills>'
    + '<borders count="1"><border><left/><right/><top/><bottom/><diagonal/></border></borders>'
    + '<cellStyleXfs count="1"><xf numFmtId="0" fontId="0" fillId="0" borderId="0"/></cellStyleXfs>'
    + '<cellXfs count="4"><xf numFmtId="0" fontId="0" fillId="0" borderId="0" xfId="0"/>'
    + '<xf numFmtId="164" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>'
    + '<xf numFmtId="165" fontId="0" fillId="0" borderId="0" xfId="0" applyNumberFormat="1"/>'
    + '<xf numFmtId="0" fontId="1" fillId="0" borderId="0" xfId="0" applyFont="1"/></cellXfs>'
    + '<cellStyles count="1"><cellStyle name="Normal" xfId="0" builtinId="0"/></cellStyles></styleSheet>';
  const files = [
    { name: '[Content_Types].xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types"><Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/><Default Extension="xml" ContentType="application/xml"/><Override PartName="/xl/workbook.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.sheet.main+xml"/><Override PartName="/xl/worksheets/sheet1.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.worksheet+xml"/><Override PartName="/xl/styles.xml" ContentType="application/vnd.openxmlformats-officedocument.spreadsheetml.styles+xml"/></Types>') },
    { name: '_rels/.rels', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="xl/workbook.xml"/></Relationships>') },
    { name: 'xl/workbook.xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><workbook xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main" xmlns:r="http://schemas.openxmlformats.org/officeDocument/2006/relationships"><sheets><sheet name="Lich su quet" sheetId="1" r:id="rId1"/></sheets></workbook>') },
    { name: 'xl/_rels/workbook.xml.rels', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships"><Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/worksheet" Target="worksheets/sheet1.xml"/><Relationship Id="rId2" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/styles" Target="styles.xml"/></Relationships>') },
    { name: 'xl/styles.xml', data: Buffer.from(styles, 'utf8') },
    { name: 'xl/worksheets/sheet1.xml', data: Buffer.from('<?xml version="1.0" encoding="UTF-8" standalone="yes"?><worksheet xmlns="http://schemas.openxmlformats.org/spreadsheetml/2006/main"><cols><col min="1" max="1" width="32" customWidth="1"/><col min="2" max="3" width="14" customWidth="1"/></cols><sheetData>' + header + body + `</sheetData><autoFilter ref="A1:C${last}"/></worksheet>`, 'utf8') }
  ];
  return zipFiles(files);
}
ipcMain.handle('scanhistory:export', async () => {
  try {
    ensureDirSafe(APP_DATA_DIR);
    const d = new Date();
    const pad = (n) => String(n).padStart(2, '0');
    const dayKey = `${d.getFullYear()}${pad(d.getMonth() + 1)}${pad(d.getDate())}`;
    const today = pruneScanHistoryToToday();
    if (!today.length) return { ok: false, empty: true };
    const dir = app.getPath('downloads');
    ensureDirSafe(dir);
    // Moi ngay 1 file: Lich-su-quet-YYYYMMDD.xlsx (bam lai trong ngay thi ghi de cung file).
    // Neu file dang mo trong Excel (khong ghi de duoc) thi tao file them gio-phut-giay.
    let file = path.join(dir, `Lich-su-quet-${dayKey}.xlsx`);
    const data = buildXlsx(today);
    try {
      fs.writeFileSync(file, data);
    } catch (err) {
      file = path.join(dir, `Lich-su-quet-${dayKey}-${pad(d.getHours())}${pad(d.getMinutes())}${pad(d.getSeconds())}.xlsx`);
      fs.writeFileSync(file, data);
    }
    const err = await shell.openPath(file);
    return { ok: !err, filePath: file, count: today.length, error: err || undefined };
  } catch (err) {
    return { ok: false, error: String(err) };
  }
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
});
// {del, ins}: xoá `del` ký tự trước con trỏ rồi gõ `ins` - đúng giao thức text-edit của điện thoại.
ipcMain.on('typing:edit', (e, { del, ins }) => {
  if (!typingEnabled) return;
  typer.edit(del, ins);
});
ipcMain.handle('typing:test', () => {
  // Nút thử: gõ 1 dòng thử vào ô đang chọn ở app khác (người dùng bấm xong có 3 giây để chọn ô).
  return new Promise(resolve => setTimeout(() => {
    typer.edit(0, 'Thử gõ tiếng Việt: Xin chào!');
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


// ====== Truyền tệp: chọn thư mục lưu + ghi tệp nhận được xuống đĩa TỪNG ĐOẠN ======
const activeRecordingFiles = new Map(); // recordingId -> { fd, filePath }
let recordingIdCounter = 0;

ipcMain.handle('recording:choose-folder', async (e) => {
  const win = BrowserWindow.fromWebContents(e.sender);
  if (!win) return null;
  const result = await dialog.showOpenDialog(win, {
    title: 'Chọn nơi lưu tệp nhận được',
    properties: ['openDirectory', 'createDirectory']
  });
  if (result.canceled || !result.filePaths.length) return null;
  return result.filePaths[0];
});

// Nếu tên tệp đã tồn tại thì thêm " (1)", " (2)"... để KHÔNG ghi đè tệp cũ.
function uniqueFilePath(folder, filename) {
  const parsed = path.parse(filename);
  let candidate = path.join(folder, filename);
  let n = 1;
  while (fs.existsSync(candidate)) {
    candidate = path.join(folder, parsed.name + ' (' + n + ')' + parsed.ext);
    n++;
  }
  return candidate;
}

ipcMain.handle('recording:start-file', (e, { folder, filename }) => {
  if (!BrowserWindow.fromWebContents(e.sender)) return { ok: false, error: 'invalid sender' };
  try {
    if (!folder || !filename) return { ok: false, error: 'missing folder/filename' };
    fs.mkdirSync(folder, { recursive: true });
    const filePath = uniqueFilePath(folder, path.basename(String(filename)));
    const fd = fs.openSync(filePath, 'wx');
    const recordingId = 'rec_' + (++recordingIdCounter) + '_' + Date.now();
    activeRecordingFiles.set(recordingId, { fd, filePath });
    return { ok: true, recordingId, path: filePath };
  } catch (err) {
    return { ok: false, error: String(err) };
  }
});

ipcMain.handle('recording:append-binary', async (e, { recordingId, data }) => {
  if (!BrowserWindow.fromWebContents(e.sender)) return { ok: false, error: 'invalid sender' };
  const entry = activeRecordingFiles.get(recordingId);
  if (!entry) return { ok: false, error: 'recording not found (da finish hoac chua start)' };
  try {
    const buf = Buffer.isBuffer(data) ? data : Buffer.from(data.buffer || data, data.byteOffset || 0, data.byteLength ?? data.length);
    let written = 0;
    while (written < buf.length) {
      const { bytesWritten } = await new Promise((resolve, reject) => {
        fs.write(entry.fd, buf, written, buf.length - written, null, (err, n) => err ? reject(err) : resolve({ bytesWritten: n }));
      });
      written += bytesWritten;
    }
    return { ok: true };
  } catch (err) {
    return { ok: false, error: String(err) };
  }
});

ipcMain.handle('recording:finish-file', (e, recordingId) => {
  if (!BrowserWindow.fromWebContents(e.sender)) return { ok: false, error: 'invalid sender' };
  const entry = activeRecordingFiles.get(recordingId);
  if (!entry) return { ok: false, error: 'recording not found' };
  try { fs.closeSync(entry.fd); } catch (err) {}
  activeRecordingFiles.delete(recordingId);
  return { ok: true, path: entry.filePath };
});

// Hủy 1 phiên nhận tệp đang dở: đóng tệp VÀ XÓA phần đã nhận.
ipcMain.handle('recording:cancel-file', (e, recordingId) => {
  if (!BrowserWindow.fromWebContents(e.sender)) return { ok: false, error: 'invalid sender' };
  const entry = activeRecordingFiles.get(recordingId);
  if (!entry) return { ok: false, error: 'recording not found' };
  try { fs.closeSync(entry.fd); } catch (err) {}
  activeRecordingFiles.delete(recordingId);
  try { fs.unlinkSync(entry.filePath); } catch (err) {}
  return { ok: true };
});

// ====== Cửa sổ + khay hệ thống ======
let mainWindow = null;
let tray = null;
let quitting = false;
const ICON_PATH = path.join(__dirname, 'build', 'icon.ico');

function showWindow() {
  if (!mainWindow) return;
  if (mainWindow.isMinimized()) mainWindow.restore();
  mainWindow.show();
  mainWindow.focus();
}

function createWindow() {
  mainWindow = new BrowserWindow({
    width: 440,
    height: 700,
    minWidth: 380,
    minHeight: 520,
    resizable: true,
    icon: ICON_PATH,
    autoHideMenuBar: true,
    title: 'Nhận Nhập Liệu',
    backgroundColor: '#12091c',
    webPreferences: {
      contextIsolation: true,
      nodeIntegration: false,
      sandbox: false,
      // Cửa sổ ẩn/thu nhỏ vẫn phải nhận dữ liệu đều đặn, không bị Chromium làm chậm.
      backgroundThrottling: false,
      preload: path.join(__dirname, 'preload.js')
    }
  });
  mainWindow.loadFile('index.html');
  // Đóng cửa sổ = ẩn xuống khay, app vẫn chạy nền để nhận chữ từ điện thoại.
  mainWindow.on('close', (e) => {
    if (!quitting) { e.preventDefault(); mainWindow.hide(); }
  });
  // Không mở trang web nào trong app này: link (nếu có) mở bằng trình duyệt của máy.
  mainWindow.webContents.setWindowOpenHandler(({ url }) => {
    if (/^https?:\/\//i.test(url)) shell.openExternal(url);
    return { action: 'deny' };
  });
  mainWindow.webContents.on('will-navigate', (e, url) => {
    if (!url.startsWith('file:')) { e.preventDefault(); if (/^https?:\/\//i.test(url)) shell.openExternal(url); }
  });
}

function createTray() {
  try {
    const img = nativeImage.createFromPath(ICON_PATH);
    tray = new Tray(img.isEmpty() ? nativeImage.createEmpty() : img);
    tray.setToolTip('Nhận Nhập Liệu - đang chạy nền');
    tray.setContextMenu(Menu.buildFromTemplate([
      { label: 'Mở cửa sổ', click: showWindow },
      { type: 'separator' },
      { label: 'Thoát', click: () => { quitting = true; app.quit(); } }
    ]));
    tray.on('click', showWindow);
  } catch (err) { /* không có khay thì thôi, vẫn dùng cửa sổ bình thường */ }
}

app.on('second-instance', () => showWindow());
app.on('before-quit', () => { quitting = true; typer.stop(); });

app.whenReady().then(() => {
  if (!gotSingleLock) return; // đã có 1 bản đang chạy - bản này sắp thoát
  pruneScanHistoryToToday();
  loadTypingSettings();
  typer.start(); // khởi động sẵn để lần gõ đầu tiên không bị trễ
  createWindow();
  createTray();
});

// Có tray thì không thoát khi đóng cửa sổ; không có tray thì thoát như app thường.
app.on('window-all-closed', () => { if (!tray && process.platform !== 'darwin') app.quit(); });
