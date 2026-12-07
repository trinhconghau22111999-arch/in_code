const { spawn } = require('child_process');
const fs = require('fs');
const path = require('path');
const os = require('os');

const APP_DATA_DIR = path.join(os.homedir(), '.nhan-nhap-lieu-2');

// Script PowerShell: đọc từng dòng "<số xoá> <văn bản base64 UTF-16LE>" rồi gõ vào cửa sổ đang chọn.
const PS_SCRIPT = `$ErrorActionPreference = 'Stop'
$src = @"
using System;
using System.Runtime.InteropServices;
public static class KeySender {
  [StructLayout(LayoutKind.Sequential)]
  public struct INPUT {
    public uint type;
    public uint pad0;
    public ushort wVk;
    public ushort wScan;
    public uint dwFlags;
    public uint time;
    public IntPtr dwExtraInfo;
    public long pad1;
  }
  [DllImport("user32.dll", SetLastError = true)]
  static extern uint SendInput(uint n, INPUT[] inputs, int size);
  static INPUT Key(ushort vk, ushort scan, uint flags) {
    INPUT i = new INPUT();
    i.type = 1;
    i.wVk = vk;
    i.wScan = scan;
    i.dwFlags = flags;
    return i;
  }
  static void Send(INPUT[] arr) {
    SendInput((uint)arr.Length, arr, Marshal.SizeOf(typeof(INPUT)));
  }
  [StructLayout(LayoutKind.Sequential)]
  public struct MINPUT {
    public uint type;
    public uint pad0;
    public int dx;
    public int dy;
    public uint mouseData;
    public uint dwFlags;
    public uint time;
    public uint pad1;
    public IntPtr dwExtraInfo;
  }
  [DllImport("user32.dll", SetLastError = true, EntryPoint = "SendInput")]
  static extern uint SendInputMouse(uint n, MINPUT[] inputs, int size);
  static void SendMouse(uint flags, int dx, int dy) {
    MINPUT m = new MINPUT();
    m.type = 0; m.dx = dx; m.dy = dy; m.dwFlags = flags;
    SendInputMouse(1, new MINPUT[] { m }, Marshal.SizeOf(typeof(MINPUT)));
  }
  public static void Move(int dx, int dy) { SendMouse(0x0001, dx, dy); }
  public static void Scroll(int amount) {
    MINPUT m = new MINPUT();
    m.type = 0; m.dwFlags = 0x0800; m.mouseData = unchecked((uint)amount);
    SendInputMouse(1, new MINPUT[] { m }, Marshal.SizeOf(typeof(MINPUT)));
  }
  public static void Click(string b) {
    if (b == "right") { SendMouse(0x0008, 0, 0); SendMouse(0x0010, 0, 0); }
    else { SendMouse(0x0002, 0, 0); SendMouse(0x0004, 0, 0); }
  }
  public static void Type(int del, string text) {
    for (int k = 0; k < del; k++) Send(new INPUT[] { Key(0x08, 0, 0), Key(0x08, 0, 2) });
    foreach (char c in text) {
      if (c == '\\r') continue;
      if (c == '\\n') { Send(new INPUT[] { Key(0x0D, 0, 0), Key(0x0D, 0, 2) }); continue; }
      if (c < 32) continue;
      Send(new INPUT[] { Key(0, c, 4), Key(0, c, 6) });
    }
  }
}
"@
Add-Type -TypeDefinition $src
[Console]::Out.WriteLine('READY')
[Console]::Out.Flush()
while ($true) {
  $line = [Console]::In.ReadLine()
  if ($line -eq $null) { break }
  $parts = $line.Split(' ')
  if ($parts[0] -eq 'M') { [KeySender]::Move([int]$parts[1], [int]$parts[2]); continue }
  if ($parts[0] -eq 'C') { [KeySender]::Click($parts[1]); continue }
  if ($parts[0] -eq 'S') { [KeySender]::Scroll([int]$parts[1]); continue }
  $del = [int]$parts[0]
  $txt = ''
  if ($parts.Length -gt 1 -and $parts[1].Length -gt 0) {
    $txt = [Text.Encoding]::Unicode.GetString([Convert]::FromBase64String($parts[1]))
  }
  [KeySender]::Type($del, $txt)
}
`;

let proc = null;
let ready = false;
let pending = [];
let logger = null;

function log(where, err) { if (logger) logger(where, err); }

function start(logFn) {
  logger = logFn || null;
  if (proc) return;
  try {
    fs.mkdirSync(APP_DATA_DIR, { recursive: true });
    const scriptPath = path.join(APP_DATA_DIR, 'typer.ps1');
    fs.writeFileSync(scriptPath, PS_SCRIPT, 'utf8');
    proc = spawn('powershell.exe',
      ['-NoProfile', '-NonInteractive', '-ExecutionPolicy', 'Bypass', '-File', scriptPath],
      { windowsHide: true });
    proc.stdout.on('data', (d) => {
      if (String(d).indexOf('READY') >= 0) { ready = true; flush(); }
    });
    proc.stderr.on('data', (d) => log('typer', String(d)));
    proc.stdin.on('error', () => {});
    proc.on('exit', () => { proc = null; ready = false; });
  } catch (err) {
    proc = null;
    log('typer-start', err);
  }
}

function flush() {
  while (pending.length && proc && ready) {
    try { proc.stdin.write(pending.shift()); } catch (e) { break; }
  }
}

function writeLine(line) {
  if (proc && ready) {
    try { proc.stdin.write(line); } catch (e) {}
  } else {
    if (pending.length > 500) pending.shift();   // chưa sẵn sàng: bỏ bớt dòng cũ (chủ yếu là chuyển chuột)
    pending.push(line);
    if (!proc) start(logger);
  }
}

function edit(del, ins) {
  writeLine(String(del) + ' ' + Buffer.from(ins || '', 'utf16le').toString('base64') + '\n');
}

// Di chuyển chuột tương đối (pixel) và bấm chuột ('left' | 'right') tại vị trí con trỏ hiện tại
function move(dx, dy) {
  writeLine('M ' + (dx | 0) + ' ' + (dy | 0) + '\n');
}

// Cuộn dọc: dy là số px từ điện thoại (dương = cuộn lên). Mỗi px = 4 đơn vị, 120 đơn vị = 1 nấc cuộn.
function scroll(dy) {
  const amt = Math.max(-500, Math.min(dy | 0, 500));
  writeLine('S ' + (amt * 4) + '\n');
}

function click(button) {
  writeLine('C ' + (button === 'right' ? 'right' : 'left') + '\n');
}

function stop() {
  if (proc) { try { proc.kill(); } catch (e) {} }
  proc = null;
  ready = false;
  pending = [];
}

module.exports = { start, edit, move, click, scroll, stop };
