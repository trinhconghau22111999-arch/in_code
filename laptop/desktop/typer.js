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

function edit(del, ins) {
  const line = String(del) + ' ' + Buffer.from(ins || '', 'utf16le').toString('base64') + '\n';
  if (proc && ready) {
    try { proc.stdin.write(line); } catch (e) {}
  } else {
    pending.push(line);
    if (!proc) start(logger);
  }
}

function stop() {
  if (proc) { try { proc.kill(); } catch (e) {} }
  proc = null;
  ready = false;
  pending = [];
}

module.exports = { start, edit, stop };
