// Gõ phím THẬT ở tầng hệ điều hành (Windows) - chữ xuất hiện tại vị trí con trỏ của
// BẤT KỲ ứng dụng nào đang được chọn (Word, Excel, Zalo, trình duyệt, phần mềm kế toán...),
// không còn bị gói trong 1 cửa sổ web riêng như bản trình duyệt trước.
//
// Cách làm: mở 1 tiến trình PowerShell chạy nền (không hiện cửa sổ), nạp sẵn hàm
// SendInput của Windows (user32.dll) rồi đọc lệnh từng dòng qua stdin. Dùng 1 tiến trình
// chạy sẵn nên mỗi lần gõ gần như tức thì (không phải khởi động lại PowerShell mỗi lần),
// và không cần thư viện native nào phải biên dịch kèm app.
//   - Chữ được gửi dạng mã Unicode (KEYEVENTF_UNICODE). Tiếng Việt được BỎ DẤU trước khi gõ.
//   - KHÔNG còn xoá lùi (Backspace). Enter/Tab dùng phím thật.
// Lệnh gửi sang PowerShell toàn ký tự ASCII (số + chữ cái) nên không lo lệch mã hoá.
const { spawn } = require('child_process');

const CSHARP = `
using System;
using System.Runtime.InteropServices;
public static class KB {
  [StructLayout(LayoutKind.Sequential)] struct MOUSEINPUT { public int dx; public int dy; public uint mouseData; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Sequential)] struct KEYBDINPUT { public ushort wVk; public ushort wScan; public uint dwFlags; public uint time; public IntPtr dwExtraInfo; }
  [StructLayout(LayoutKind.Explicit)] struct INPUTUNION { [FieldOffset(0)] public MOUSEINPUT mi; [FieldOffset(0)] public KEYBDINPUT ki; }
  [StructLayout(LayoutKind.Sequential)] struct INPUT { public uint type; public INPUTUNION u; }
  [DllImport("user32.dll", SetLastError = true)] static extern uint SendInput(uint n, INPUT[] inputs, int size);
  const uint KEYUP = 2, UNICODE = 4;
  static INPUT Mk(ushort vk, ushort scan, uint flags) {
    INPUT i = new INPUT(); i.type = 1; i.u.ki.wVk = vk; i.u.ki.wScan = scan; i.u.ki.dwFlags = flags; return i;
  }
  static void Send(INPUT[] a) {
    int size = Marshal.SizeOf(typeof(INPUT));
    for (int off = 0; off < a.Length; off += 200) {
      int n = Math.Min(200, a.Length - off);
      INPUT[] part = new INPUT[n];
      Array.Copy(a, off, part, 0, n);
      SendInput((uint)n, part, size);
    }
  }
  public static void Units(ushort[] u) {
    INPUT[] a = new INPUT[u.Length * 2];
    for (int k = 0; k < u.Length; k++) { a[2*k] = Mk(0, u[k], UNICODE); a[2*k+1] = Mk(0, u[k], UNICODE | KEYUP); }
    Send(a);
  }
  public static void Vk(ushort vk, int count) {
    INPUT[] a = new INPUT[count * 2];
    for (int k = 0; k < count; k++) { a[2*k] = Mk(vk, 0, 0); a[2*k+1] = Mk(vk, 0, KEYUP); }
    Send(a);
  }
}
`;

const PS_SCRIPT = `
$ErrorActionPreference = 'Stop'
Add-Type -TypeDefinition @'
${CSHARP}
'@
[Console]::Out.WriteLine('READY')
while (($line = [Console]::In.ReadLine()) -ne $null) {
  try {
    $p = $line.Split(' ', 2)
    switch ($p[0]) {
      'K' { [KB]::Vk([uint16]$p[1], 1) }
      'U' { [KB]::Units([uint16[]]($p[1].Split(','))) }
    }
  } catch { [Console]::Out.WriteLine('ERR ' + $_.Exception.Message) }
}
`;

const MAX_INS_UNITS = 20000;

// Bỏ dấu tiếng Việt: ế -> e, ợ -> o, đ -> d ...
function stripVietnamese(str) {
  return String(str).normalize('NFD').replace(/[\u0300-\u036f]/g, '')
    .replace(/đ/g, 'd').replace(/Đ/g, 'D');
}

// Biến chuỗi thành danh sách lệnh: chữ thường -> U <mã UTF-16>, xuống dòng -> phím Enter,
// tab -> phím Tab. Không xoá lùi, không dấu.
function buildCommands(del, ins) {
  const cmds = [];
  ins = typeof ins === 'string' ? stripVietnamese(ins).slice(0, MAX_INS_UNITS) : '';
  const parts = ins.split(/(\r\n|\n|\r|\t)/);
  for (const part of parts) {
    if (!part) continue;
    if (part === '\n' || part === '\r' || part === '\r\n') { cmds.push('K 13'); continue; }
    if (part === '\t') { cmds.push('K 9'); continue; }
    const units = [];
    for (let i = 0; i < part.length; i++) {
      const c = part.charCodeAt(i);
      if (c < 32) continue; // bỏ ký tự điều khiển lạ
      units.push(c);
    }
    // Chia nhỏ để mỗi dòng lệnh không quá dài
    for (let i = 0; i < units.length; i += 500) cmds.push('U ' + units.slice(i, i + 500).join(','));
  }
  return cmds;
}

class Typer {
  constructor() {
    this.proc = null;
    this.ready = false;
    this.pending = [];
    this.lastError = null;
  }

  get supported() { return process.platform === 'win32'; }

  start() {
    if (!this.supported || this.proc) return;
    const encoded = Buffer.from(PS_SCRIPT, 'utf16le').toString('base64');
    let proc;
    try {
      proc = spawn('powershell.exe',
        ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-EncodedCommand', encoded],
        { windowsHide: true, stdio: ['pipe', 'pipe', 'pipe'] });
    } catch (err) {
      this.lastError = String(err && err.message || err);
      return;
    }
    this.proc = proc;
    this.ready = false;
    let out = '';
    proc.stdout.on('data', (d) => {
      out += d.toString('utf8');
      let nl;
      while ((nl = out.indexOf('\n')) >= 0) {
        const line = out.slice(0, nl).trim();
        out = out.slice(nl + 1);
        if (line === 'READY') {
          this.ready = true;
          this.lastError = null;
          const queued = this.pending; this.pending = [];
          for (const c of queued) this._write(c);
        } else if (line.startsWith('ERR')) {
          this.lastError = line;
        }
      }
    });
    proc.stderr.on('data', (d) => { this.lastError = d.toString('utf8').slice(0, 300); });
    proc.stdin.on('error', () => {});
    proc.on('exit', () => {
      if (this.proc === proc) { this.proc = null; this.ready = false; }
    });
    proc.on('error', (err) => {
      this.lastError = String(err && err.message || err);
      if (this.proc === proc) { this.proc = null; this.ready = false; }
    });
  }

  _write(cmd) {
    try { this.proc.stdin.write(cmd + '\n', 'ascii'); } catch (e) {}
  }

  // Gõ `ins` (tham số `del` bị bỏ qua - không còn xoá lùi). Gọi liên tiếp -> chạy đúng thứ tự.
  edit(del, ins) {
    if (!this.supported) return false;
    const cmds = buildCommands(del, ins);
    if (!cmds.length) return true;
    if (!this.proc) this.start();
    for (const c of cmds) {
      if (this.ready) this._write(c);
      else this.pending.push(c);
    }
    return true;
  }

  stop() {
    if (this.proc) { try { this.proc.stdin.end(); } catch (e) {} try { this.proc.kill(); } catch (e) {} }
    this.proc = null; this.ready = false; this.pending = [];
  }
}

module.exports = { Typer, buildCommands, PS_SCRIPT, CSHARP };
