const https = require('https');
const fs = require('fs');
const os = require('os');
const path = require('path');
const { shell } = require('electron');

const DEFAULT_REPO = 'trinhconghau22111999-arch/in_code';

// Phiên bản đang chạy: build-info.json do CI ghi lúc build (tag của Release)
function readBuildInfo() {
  try {
    return JSON.parse(fs.readFileSync(path.join(__dirname, 'build-info.json'), 'utf8'));
  } catch (e) {
    return { tag: 'dev', repo: DEFAULT_REPO };
  }
}

function getJson(url) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { 'User-Agent': 'nhan-nhap-lieu', Accept: 'application/vnd.github+json' } }, (res) => {
      let data = '';
      res.setEncoding('utf8');
      res.on('data', (c) => { data += c; });
      res.on('end', () => {
        if (res.statusCode !== 200) return reject(new Error('HTTP ' + res.statusCode));
        try { resolve(JSON.parse(data)); } catch (e) { reject(e); }
      });
    }).on('error', reject);
  });
}

function downloadFile(url, dest, redirects) {
  return new Promise((resolve, reject) => {
    https.get(url, { headers: { 'User-Agent': 'nhan-nhap-lieu' } }, (res) => {
      if ([301, 302, 303, 307, 308].includes(res.statusCode) && res.headers.location) {
        res.resume();
        if (redirects <= 0) return reject(new Error('qua nhieu chuyen huong'));
        return resolve(downloadFile(res.headers.location, dest, redirects - 1));
      }
      if (res.statusCode !== 200) { res.resume(); return reject(new Error('HTTP ' + res.statusCode)); }
      const out = fs.createWriteStream(dest);
      res.pipe(out);
      out.on('finish', () => out.close(() => resolve(dest)));
      out.on('error', reject);
    }).on('error', reject);
  });
}

async function check() {
  const info = readBuildInfo();
  const repo = info.repo || DEFAULT_REPO;
  const rel = await getJson('https://api.github.com/repos/' + repo + '/releases/latest');
  const asset = (rel.assets || []).find((a) => a.name === 'laptop-setup.exe');
  return {
    current: info.tag,
    latest: rel.tag_name,
    hasUpdate: !!asset && rel.tag_name !== info.tag,
    url: asset ? asset.browser_download_url : null
  };
}

// Tải file cài đặt mới rồi mở trình cài đặt (người dùng làm theo các bước như bình thường)
async function installLatest() {
  const st = await check();
  if (!st.url) throw new Error('Khong tim thay laptop-setup.exe tren Release moi nhat');
  const dir = fs.mkdtempSync(path.join(os.tmpdir(), 'nnl-update-'));
  const dest = path.join(dir, 'laptop-setup.exe');
  await downloadFile(st.url, dest, 5);
  const err = await shell.openPath(dest);
  if (err) throw new Error(err);
  return { opened: true, tag: st.latest };
}

module.exports = { check, installLatest, readBuildInfo };
