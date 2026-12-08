/**
 * 阅书 Reader — Windows 桌面版主进程
 *
 * 设计要点：
 * 1. 绿色便携：所有数据写在 exe 同级的 data/ 目录，不写注册表，拷走整个文件夹即可带走书架。
 * 2. 渲染层只认 window.ReaderAPI 这一层抽象，浏览器里也能跑（便于自动化冒烟测试）。
 * 3. 网络请求走主进程代理，绕开渲染进程的 CORS 限制，OPDS 书源 / 下载都稳。
 */
const { app, BrowserWindow, ipcMain, dialog, Menu, shell, protocol, Tray, nativeImage, Notification } = require('electron');
const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const crypto = require('crypto');
const { URL } = require('url');

// 语音朗读引擎（Edge 神经网络语音，零第三方依赖）
const TTSEngine = require('./js/tts/engine.js');
const TTSVoices = require('./js/tts/voices.js');
let ttsCacheDir = null;

// 单实例：避免多开进程各自持有旧内存数据、互相覆盖 library.json
// （RSS 订阅源从 15 个被覆盖成 2 个的根因就是同时跑了 4 个进程）
const gotTheLock = app.requestSingleInstanceLock();
if (!gotTheLock) {
  app.quit();
} else {
  app.on('second-instance', () => { showWindow(); });
}

// 自定义协议：让页面拥有稳定的 http-like origin，
// 否则 file:// 下 pdf.js 的 Worker、blob 图片、部分存储都会被 Chromium 拦掉。
protocol.registerSchemesAsPrivileged([{
  scheme: 'app',
  privileges: { standard: true, secure: true, supportFetchAPI: true, stream: true, codeCache: true }
}]);

const MIME = {
  '.html': 'text/html; charset=utf-8', '.js': 'text/javascript; charset=utf-8',
  '.css': 'text/css; charset=utf-8', '.json': 'application/json; charset=utf-8',
  '.png': 'image/png', '.jpg': 'image/jpeg', '.ico': 'image/x-icon',
  '.svg': 'image/svg+xml', '.woff2': 'font/woff2', '.woff': 'font/woff',
  '.ttf': 'font/ttf', '.otf': 'font/otf'
};

let win = null;
let splash = null;        // 独立启动窗口：不依赖主页面加载，秒级出现遮住白屏
let userDir = null;
let statePath = null;
let windowStatePath = null;
let imageCacheDir = null;
let tray = null;          // 系统托盘图标
let isQuitting = false;   // 是否真正退出（区分「关闭窗口→隐藏托盘」与「退出应用」）

function ensureDirs() {
  // 便携模式：数据放在可执行文件旁边
  const portable = path.join(path.dirname(app.getPath('exe')), 'data');
  try {
    fs.mkdirSync(portable, { recursive: true });
    fs.accessSync(portable, fs.constants.W_OK);
    app.setPath('userData', portable);
    userDir = portable;
  } catch (e) {
    userDir = app.getPath('userData');
    fs.mkdirSync(userDir, { recursive: true });
  }
  fs.mkdirSync(path.join(userDir, 'books'), { recursive: true });
  fs.mkdirSync(path.join(userDir, 'covers'), { recursive: true });
  imageCacheDir = path.join(userDir, 'image-cache');
  fs.mkdirSync(imageCacheDir, { recursive: true });
  ttsCacheDir = path.join(userDir, 'tts-cache');
  fs.mkdirSync(ttsCacheDir, { recursive: true });
  statePath = path.join(userDir, 'library.json');
  windowStatePath = path.join(userDir, 'window.json');
}

function readJson(p, fallback) {
  try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch (e) { return fallback; }
}
function writeJson(p, obj) {
  const tmp = p + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(obj, null, 2), 'utf8');
  fs.renameSync(tmp, p);
}

// ---------------- 独立启动画面 ----------------
// 关键：启动画面是一个独立的小窗口，在 app ready 后立即加载一段纯内联 HTML，
// 完全不依赖主页面（index.html + 大量 JS/CSS/远程 RSS）的加载速度。
// 主页面首帧就绪后再淡出关闭它，用它盖住主窗口初始化期间的空白。
const SPLASH_HTML = `<!DOCTYPE html><html lang="zh-CN"><head><meta charset="utf-8">
<style>
*{margin:0;padding:0;box-sizing:border-box}
html,body{width:100%;height:100%;overflow:hidden;user-select:none}
body{display:flex;align-items:center;justify-content:center;background:linear-gradient(160deg,#f7f8fb 0%,#eceff6 55%,#e7ebf4 100%);font-family:"Segoe UI","Microsoft YaHei UI","Microsoft YaHei",sans-serif}
.inner{text-align:center;padding:24px 28px}
.mark{width:76px;height:76px;border-radius:20px;object-fit:cover;display:block;margin:0 auto;box-shadow:0 12px 32px rgba(60,72,190,.32);animation:pop .5s cubic-bezier(.2,.8,.3,1.3) both}
.name{margin-top:20px;font-size:21px;font-weight:700;letter-spacing:1px;color:#1f2329}
.quote{margin-top:26px;font-size:15px;letter-spacing:2px;color:#4a5170;font-family:"Songti SC","SimSun","Source Han Serif SC",Georgia,serif}
.by{margin-top:8px;font-size:12px;letter-spacing:3px;color:#8a90a8}
.dots{margin-top:32px;display:flex;gap:7px;justify-content:center;height:8px;align-items:center}
.dots i{width:8px;height:8px;border-radius:50%;background:#6a7cf0;animation:dot 1.05s ease-in-out infinite}
.dots i:nth-child(2){animation-delay:.16s}.dots i:nth-child(3){animation-delay:.32s}
.tip{margin-top:16px;font-size:12px;color:#6b7280;letter-spacing:1px}
@keyframes dot{0%,80%,100%{transform:translateY(0);opacity:.45}40%{transform:translateY(-8px);opacity:1}}
@keyframes pop{from{transform:scale(.7);opacity:0}to{transform:scale(1);opacity:1}}
</style></head><body>
<div class="inner">
<img class="mark" src="data:image/png;base64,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" alt="阅书 Reader">
<div class="name">阅书 Reader</div>
<div class="quote">阅读是一座随身携带的避难所</div>
<div class="by">—— 毛姆</div>
<div class="dots"><i></i><i></i><i></i></div>
<div class="tip">正在整理你的书架…</div>
</div></body></html>`;

function createSplash() {
  // 开机自启静默驻留时不弹启动画面
  if (process.argv.includes('--autostart')) return;
  if (splash && !splash.isDestroyed()) return;
  splash = new BrowserWindow({
    width: 440, height: 360,
    frame: false, resizable: false, movable: false,
    center: true, alwaysOnTop: true, skipTaskbar: true,
    show: true, backgroundColor: '#f7f8fb',
    webPreferences: { nodeIntegration: false, contextIsolation: true }
  });
  splash.setIgnoreMouseEvents(true);
  splash.loadURL('data:text/html;charset=utf-8,' + encodeURIComponent(SPLASH_HTML));
  splash.on('closed', () => { splash = null; });
  // 兜底：万一首帧事件因故未触发，最长 40 秒后也要关闭，避免永久遮挡
  setTimeout(() => { if (splash && !splash.isDestroyed()) closeSplash(); }, 40000).unref?.();
}

function closeSplash() {
  if (!splash || splash.isDestroyed()) return;
  const s = splash;
  splash = null;
  let step = 0;
  const timer = setInterval(() => {
    step++;
    if (s.isDestroyed()) { clearInterval(timer); return; }
    if (step >= 8) { clearInterval(timer); try { s.close(); } catch (e) {} return; }
    try { s.setOpacity(Math.max(0, 1 - step * 0.14)); } catch (e) {}
  }, 45);
}

function createWindow() {
  const saved = readJson(windowStatePath, {});
  win = new BrowserWindow({
    width: saved.width || 1280,
    height: saved.height || 820,
    x: saved.x,
    y: saved.y,
    minWidth: 880,
    minHeight: 560,
    show: false,   // 首帧（含 splash）绘制完成前不显示窗口，杜绝白屏
    backgroundColor: '#eef1f6',
    icon: path.join(__dirname, 'res', 'icon.ico'),
    title: '阅书 Reader',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      spellcheck: false,
      // RSS 定时刷新：窗口隐藏到托盘时仍保持定时器准确（Chromium 默认会节流后台窗口）
      backgroundThrottling: false
    }
  });
  if (saved.maximized) win.maximize();
  win.loadURL('app://local/index.html');
  // 首帧（DOM + 内联 splash 已绘制）就绪后再显示；开机自启时保持静默驻留托盘
  win.once('ready-to-show', () => {
    if (!win || win.isDestroyed()) return;
    if (process.argv.includes('--autostart') && minimizeToTrayEnabled()) {
      win.hide();
    } else {
      win.show();
    }
    // 主窗口首帧已绘制，淡出独立启动画面
    closeSplash();
  });
  win.on('close', (e) => {
    try {
      const b = win.getBounds();
      writeJson(windowStatePath, { ...b, maximized: win.isMaximized() });
    } catch (e) { /* ignore */ }
    // 关闭窗口 → 驻留系统托盘（除非用户明确选择退出）
    if (!isQuitting && tray && minimizeToTrayEnabled()) {
      e.preventDefault();
      win.hide();
    }
  });
}

// ---------------- 系统托盘 / 开机自启 ----------------
function appSettings() {
  try { return (readJson(statePath, {}) || {}).settings || {}; } catch (e) { return {}; }
}
function minimizeToTrayEnabled() {
  // 默认开启：关闭窗口即隐藏到托盘，应用继续常驻
  return appSettings().minimizeToTray !== false;
}
function autostartEnabled() {
  // 默认开启：注册到 Windows 登录项，开机自启
  return appSettings().autostart !== false;
}
function showWindow() {
  if (!win || win.isDestroyed()) { createWindow(); return; }
  if (win.isMinimized()) win.restore();
  win.show();
  win.focus();
}
function hideWindow() {
  if (win && !win.isDestroyed()) win.hide();
}
function toggleWindow() {
  if (win && !win.isDestroyed() && win.isVisible()) hideWindow();
  else showWindow();
}
function syncLoginItem() {
  const on = autostartEnabled();
  try {
    app.setLoginItemSettings({ openAtLogin: !!on, args: on ? ['--autostart'] : [] });
  } catch (e) { /* ignore */ }
  return !!on;
}
function appExit() {
  isQuitting = true;
  app.quit();
}
function writeAppSetting(key, value) {
  const st = readJson(statePath, {}) || {};
  st.settings = st.settings || {};
  st.settings[key] = value;
  writeJson(statePath, st);
}
function refreshTrayMenu() {
  if (!tray) return;
  const template = [
    { label: '显示主窗口', click: showWindow },
    { label: '隐藏窗口', click: hideWindow },
    { type: 'separator' },
    {
      label: '开机自动启动', type: 'checkbox', checked: autostartEnabled(),
      click: (item) => {
        writeAppSetting('autostart', item.checked);
        syncLoginItem();
        refreshTrayMenu();
        if (win && !win.isDestroyed()) win.webContents.send('tray-setting', { key: 'autostart', value: item.checked });
      }
    },
    {
      label: '关闭窗口时驻留托盘', type: 'checkbox', checked: minimizeToTrayEnabled(),
      click: (item) => {
        writeAppSetting('minimizeToTray', item.checked);
        refreshTrayMenu();
        if (win && !win.isDestroyed()) win.webContents.send('tray-setting', { key: 'minimizeToTray', value: item.checked });
      }
    },
    { type: 'separator' },
    { label: '退出阅书', click: appExit }
  ];
  tray.setContextMenu(Menu.buildFromTemplate(template));
}
function createTray() {
  let icon = nativeImage.createFromPath(path.join(__dirname, 'res', 'icon.ico'));
  if (icon.isEmpty()) icon = nativeImage.createFromPath(path.join(__dirname, 'res', 'icon.png'));
  tray = new Tray(icon);
  tray.setToolTip('阅书 Reader');
  tray.on('click', toggleWindow);
  tray.on('double-click', showWindow);
  refreshTrayMenu();
}

function buildMenu() {
  const send = (action) => () => win && win.webContents.send('menu-action', action);
  const template = [
    {
      label: '文件(&F)',
      submenu: [
        { label: '导入书籍…', accelerator: 'Ctrl+O', click: send('import') },
        { label: '打开书库', accelerator: 'Ctrl+Shift+D', click: send('discover') },
        { type: 'separator' },
        { label: '回到书架', accelerator: 'Ctrl+1', click: send('shelf') },
        { type: 'separator' },
        { label: '导出书签与笔记…', click: send('export-notes') },
        { type: 'separator' },
        { label: '退出', accelerator: 'Alt+F4', role: 'quit' }
      ]
    },
    {
      label: '编辑(&E)',
      submenu: [
        { label: '全文搜索', accelerator: 'Ctrl+F', click: send('search') },
        { label: '添加书签', accelerator: 'Ctrl+B', click: send('bookmark') },
        { label: '写笔记', accelerator: 'Ctrl+N', click: send('note') },
        { type: 'separator' },
        { label: '增大字号', accelerator: 'Ctrl+=', click: send('font-up') },
        { label: '减小字号', accelerator: 'Ctrl+-', click: send('font-down') },
        { type: 'separator' },
        { label: '阅读设置', accelerator: 'Ctrl+,', click: send('settings') }
      ]
    },
    {
      label: '视图(&V)',
      submenu: [
        { label: '目录 / 侧栏', accelerator: 'Ctrl+T', click: send('toc') },
        { label: '书签与笔记栏', accelerator: 'Shift+Ctrl+B', click: send('sidepanel') },
        { type: 'separator' },
        { label: '切换深色模式', accelerator: 'Ctrl+D', click: send('dark') },
        { label: '全屏', accelerator: 'F11', click: send('fullscreen') },
        { type: 'separator' },
        { label: '开发者工具', accelerator: 'F12', role: 'toggleDevTools' }
      ]
    },
    {
      label: '跳转(&G)',
      submenu: [
        { label: '上一屏', accelerator: 'PageUp', click: send('page-up') },
        { label: '下一屏', accelerator: 'PageDown', click: send('page-down') },
        { label: '上一章', accelerator: 'Left', click: send('prev-chapter') },
        { label: '下一章', accelerator: 'Right', click: send('next-chapter') },
        { type: 'separator' },
        { label: '跳到指定位置…', accelerator: 'Ctrl+L', click: send('goto') }
      ]
    },
    {
      label: '帮助(&H)',
      submenu: [
        { label: '快捷键一览', accelerator: 'F1', click: send('help') },
        { label: '关于', click: send('about') }
      ]
    }
  ];
  Menu.setApplicationMenu(Menu.buildFromTemplate(template));
}

// ---------------------------------------------------------------- 网络代理
function requestRaw(urlStr, opts, onProgress, sender) {
  return new Promise((resolve, reject) => {
    let parsed;
    try { parsed = new URL(urlStr); } catch (e) { return reject(e); }
    const lib = parsed.protocol === 'https:' ? https : http;
    const headers = Object.assign({
      'User-Agent': 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) YueShuReader/1.0',
      'Accept': '*/*'
    }, opts.headers || {});
    if (opts.auth) headers['Authorization'] = 'Basic ' + Buffer.from(opts.auth).toString('base64');
    const req = lib.request(urlStr, { method: opts.method || 'GET', headers, timeout: opts.timeout || 25000 }, (res) => {
      // 手动跟随重定向（含 http -> https 跨协议）
      const code = res.statusCode || 0;
      if (code >= 300 && code < 400 && res.headers.location && (opts.redirects || 0) < 6) {
        res.resume();
        const next = new URL(res.headers.location, urlStr).toString();
        return requestRaw(next, { ...opts, redirects: (opts.redirects || 0) + 1 }, onProgress, sender)
          .then(resolve, reject);
      }
      const total = parseInt(res.headers['content-length'] || '0', 10) || 0;
      const chunks = [];
      let loaded = 0;
      res.on('data', (c) => {
        chunks.push(c);
        loaded += c.length;
        if (onProgress && sender && opts.key) sender.send('download-progress', { key: opts.key, loaded, total });
      });
      res.on('end', () => {
        resolve({ status: code, headers: res.headers, contentType: res.headers['content-type'] || '', body: Buffer.concat(chunks).toString('base64') });
      });
    });
    req.on('timeout', () => req.destroy(new Error('请求超时')));
    req.on('error', reject);
    // POST / PUT 的请求体（翻译 API 用 JSON body）：支持 string 或 Buffer
    if (opts.body != null) {
      try { req.write(Buffer.isBuffer(opts.body) ? opts.body : String(opts.body)); } catch (e) { reject(e); return; }
    }
    req.end();
  });
}

// ---------------------------------------------------------------- IPC
function registerIpc() {
  ipcMain.handle('api:state:load', () => readJson(statePath, null));
  ipcMain.handle('api:state:save', (e, obj) => { writeJson(statePath, obj); return true; });

  // 劝学 / 勋章系统通知：主进程用 Electron 原生 Notification，托盘静默时也能弹。
  // 点击通知 → 显示并聚焦窗口，再让渲染层切到书架。
  ipcMain.handle('api:notify', (e, opts) => {
    try {
      if (!Notification.isSupported()) return false;
      const n = new Notification({
        title: (opts && opts.title) || '阅书 Reader',
        body: (opts && opts.body) || '',
        silent: false
      });
      n.on('click', () => {
        showWindow();
        if (win && !win.isDestroyed()) win.webContents.send('notify-click', (opts && opts.type) || 'nudge');
      });
      n.show();
      return true;
    } catch (err) { return false; }
  });

  ipcMain.handle('api:pick-files', async () => {
    const r = await dialog.showOpenDialog(win, {
      title: '导入书籍',
      properties: ['openFile', 'multiSelections'],
      filters: [
        { name: '电子书', extensions: ['epub', 'pdf', 'txt', 'md', 'markdown', 'text'] },
        { name: '所有文件', extensions: ['*'] }
      ]
    });
    if (r.canceled) return [];
    const out = [];
    for (const p of r.filePaths) {
      try {
        const buf = fs.readFileSync(p);
        out.push({ name: path.basename(p), size: buf.length, buffer: buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength) });
      } catch (e) { /* 跳过读不了的 */ }
    }
    return out;
  });

  ipcMain.handle('api:read-path', (e, p) => {
    const buf = fs.readFileSync(p);
    return buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength);
  });

  ipcMain.handle('api:book:save', (e, id, ext, arrayBuffer) => {
    const p = path.join(userDir, 'books', id + '.' + ext);
    fs.writeFileSync(p, Buffer.from(arrayBuffer));
    return p;
  });
  ipcMain.handle('api:book:read', (e, id, ext) => {
    const p = path.join(userDir, 'books', id + '.' + ext);
    const buf = fs.readFileSync(p);
    return buf.buffer.slice(buf.byteOffset, buf.byteOffset + buf.byteLength);
  });
  ipcMain.handle('api:book:delete', (e, id, ext) => {
    try { fs.unlinkSync(path.join(userDir, 'books', id + '.' + ext)); } catch (e) { /* ignore */ }
    return true;
  });
  ipcMain.handle('api:cover:save', (e, id, dataUrl) => {
    const base64 = String(dataUrl).split(',').pop();
    const p = path.join(userDir, 'covers', id + '.png');
    fs.writeFileSync(p, Buffer.from(base64, 'base64'));
    // 走 app:// 同源，避免 app:// 页面被禁止加载 file:// 子资源
    return 'app://local/__covers__/' + encodeURIComponent(id + '.png');
  });
  ipcMain.handle('api:cover:delete', (e, id) => {
    try { fs.unlinkSync(path.join(userDir, 'covers', id + '.png')); } catch (e) { /* ignore */ }
    return true;
  });

  // 远程图片（RSS 头图 / 书库封面）→ 本地缓存 → file:// URL
  // 解决远程图片直链因防盗链/证书/限流在渲染进程加载失败的问题。
  ipcMain.handle('api:image:fetch', async (e, url) => {
    try {
      if (!url || !/^https?:\/\//i.test(url)) return '';
      const crypto = require('crypto');
      const key = crypto.createHash('sha256').update(url).digest('hex').slice(0, 24);
      const extMatch = (new URL(url).pathname || '').match(/\.(jpe?g|png|gif|webp|avif|bmp)(\?|$)/i);
      const ext = extMatch ? extMatch[1].toLowerCase() : 'img';
      const cached = path.join(imageCacheDir, key + '.' + ext);
      // 本地 app:// URL 用独立变量名，避免遮蔽参数 url（远程地址）
      const localUrl = 'app://local/__imgcache__/' + encodeURIComponent(key + '.' + ext);
      if (fs.existsSync(cached) && fs.statSync(cached).size > 0) {
        return localUrl;
      }
      let referer = '';
      try { const u = new URL(url); referer = u.origin + '/'; } catch (_) {}
      const res = await requestRaw(url, {
        timeout: 20000,
        headers: Object.assign(
          { 'Accept': 'image/avif,image/webp,image/apng,image/*,*/*;q=0.8' },
          referer ? { 'Referer': referer } : {}
        )
      }, false, null);
      const ct = (res.headers['content-type'] || '').toLowerCase();
      const buf = Buffer.from(res.body, 'base64');
      const head = buf.slice(0, 16).toString('latin1');
      const looksImage = ct.indexOf('image/') === 0 || buf[0] === 0x89 || buf[0] === 0xff ||
        head.indexOf('GIF8') === 0 || head.indexOf('RIFF') >= 0;
      if (res.status >= 400 || buf.length < 200 || buf.length > 12 * 1024 * 1024 || !looksImage) {
        return '';
      }
      fs.writeFileSync(cached, buf);
      return localUrl;
    } catch (err) { return ''; }
  });

  ipcMain.handle('api:http', (e, url, opts) => requestRaw(url, opts || {}, true, e.sender));
  ipcMain.handle('api:fullscreen', () => {
    if (!win) return false;
    win.setFullScreen(!win.isFullScreen());
    return win.isFullScreen();
  });
  ipcMain.handle('api:title', (e, t) => { if (win) win.setTitle(t ? t + ' — 阅书 Reader' : '阅书 Reader'); return true; });
  ipcMain.handle('api:save-as', async (e, defaultName, content) => {
    const r = await dialog.showSaveDialog(win, { title: '导出', defaultPath: defaultName, filters: [{ name: 'Markdown', extensions: ['md'] }] });
    if (r.canceled || !r.filePath) return false;
    fs.writeFileSync(r.filePath, content, 'utf8');
    return true;
  });
  ipcMain.handle('api:open-external', (e, url) => { shell.openExternal(url); return true; });
  ipcMain.handle('api:data-dir', () => userDir);
  // 开机自启 / 托盘：渲染层改设置后调用，主进程同步登录项与托盘菜单
  ipcMain.handle('api:tray:sync', () => {
    const autostart = syncLoginItem();
    refreshTrayMenu();
    return { autostart, minimizeToTray: minimizeToTrayEnabled() };
  });
  ipcMain.handle('api:tray:status', () => ({
    autostart: autostartEnabled(),
    minimizeToTray: minimizeToTrayEnabled()
  }));

  // ---------------- 语音朗读 ----------------
  // 音色库（供设置面板展示）
  ipcMain.handle('api:tts:voices', () => ({
    male: TTSVoices.MALE, female: TTSVoices.FEMALE, moods: TTSVoices.MOODS
  }));

  // 缓存滚动淘汰：按修改时间从旧到新删除，直到数量 <= limit
  function trimTtsCache(limit) {
    try {
      let files = fs.readdirSync(ttsCacheDir)
        .filter(f => f.endsWith('.mp3'))
        .map(f => { const p = path.join(ttsCacheDir, f); return { p, m: fs.statSync(p).mtimeMs }; })
        .sort((a, b) => a.m - b.m);
      while (files.length > limit) {
        const victim = files.shift();
        try { fs.unlinkSync(victim.p); } catch (e) { /* ignore */ }
      }
      return files.length;
    } catch (e) { return 0; }
  }

  // 合成/读取缓存。opts={voice, mood, text, cacheLimit, noCache}
  // 返回 { base64, cached, mime }
  ipcMain.handle('api:tts:synthesize', async (e, opts) => {
    opts = opts || {};
    const text = String(opts.text || '').trim();
    if (!text) throw new Error('空文本');
    const voice = opts.voice || 'zh-CN-XiaoxiaoNeural';
    const mood = opts.mood || 'natural';
    const cacheLimit = Math.max(10, Math.min(5000, Number(opts.cacheLimit) || 500));
    // key: 文本 + 音色 + 氛围参数（同一段文本不同音色/氛围分开缓存）
    const moodObj = (typeof mood === 'string' ? TTSVoices.MOODS[mood] : mood) || TTSVoices.MOODS.natural;
    const keyRaw = text + '|' + voice + '|' + moodObj.rate + '|' + moodObj.pitch + '|' + moodObj.volume;
    const key = crypto.createHash('sha256').update(keyRaw, 'utf8').digest('hex');
    const cacheFile = path.join(ttsCacheDir, key + '.mp3');

    // 命中缓存：直接读
    if (!opts.noCache) {
      try {
        const buf = fs.readFileSync(cacheFile);
        if (buf.length > 500) {
          // 触碰 mtime，滚动淘汰时视为"最近使用"
          try { fs.utimesSync(cacheFile, new Date(), new Date()); } catch (e2) {}
          return { base64: buf.toString('base64'), cached: true, mime: 'audio/mpeg' };
        }
      } catch (e) { /* 未命中 */ }
    }

    // 未命中：合成
    const mp3 = await TTSEngine.synthesize(text, { voice, mood: moodObj });
    try {
      fs.writeFileSync(cacheFile, mp3);
      trimTtsCache(cacheLimit);
    } catch (e) { /* 缓存写失败不影响播放 */ }
    return { base64: mp3.toString('base64'), cached: false, mime: 'audio/mpeg' };
  });

  // 清空朗读缓存
  ipcMain.handle('api:tts:clear-cache', () => {
    let n = 0;
    try {
      fs.readdirSync(ttsCacheDir).filter(f => f.endsWith('.mp3')).forEach(f => {
        try { fs.unlinkSync(path.join(ttsCacheDir, f)); n++; } catch (e) {}
      });
    } catch (e) {}
    return n;
  });

  ipcMain.handle('api:tts:cache-info', () => {
    try {
      const files = fs.readdirSync(ttsCacheDir).filter(f => f.endsWith('.mp3'));
      let bytes = 0;
      files.forEach(f => { try { bytes += fs.statSync(path.join(ttsCacheDir, f)).size; } catch (e) {} });
      return { count: files.length, bytes };
    } catch (e) { return { count: 0, bytes: 0 }; }
  });
}

app.whenReady().then(() => {
  // 启动画面最先出现：纯内联 HTML + data URL，不等任何磁盘/网络/协议初始化
  createSplash();
  protocol.handle('app', async (request) => {
    let p;
    try {
      const pathname = decodeURIComponent(new URL(request.url).pathname);
      // 远程图片本地缓存（RSS 头图 / 书库封面）：从 app:// 同源提供，规避 file:// 子资源限制
      if (pathname.startsWith('/__imgcache__/')) {
        const name = path.basename(pathname);
        const fp = path.join(imageCacheDir, name);
        const buf = await fs.promises.readFile(fp);
        const ext = path.extname(fp).toLowerCase();
        return new Response(buf, { headers: { 'content-type': MIME[ext] || 'image/png' } });
      }
      // 书籍封面：同样从 app:// 同源提供
      if (pathname.startsWith('/__covers__/')) {
        const name = path.basename(pathname);
        const fp = path.join(userDir, 'covers', name);
        const buf = await fs.promises.readFile(fp);
        return new Response(buf, { headers: { 'content-type': MIME['.png'] } });
      }
      p = path.normalize(path.join(__dirname, pathname));
      if (!p.startsWith(__dirname)) return new Response('Forbidden', { status: 403 });
      const buf = await fs.promises.readFile(p);
      return new Response(buf, { headers: { 'content-type': MIME[path.extname(p).toLowerCase()] || 'application/octet-stream' } });
    } catch (e) {
      return new Response('Not Found', { status: 404 });
    }
  });
  ensureDirs();
  registerIpc();
  buildMenu();
  createWindow();
  createTray();
  syncLoginItem();
  // 开机自启（带 --autostart 参数）时静默驻留托盘，不弹窗打扰
  // 已在 createWindow 的 ready-to-show 中处理，无需重复监听
  app.on('activate', () => {
    if (BrowserWindow.getAllWindows().length === 0) createWindow();
    else showWindow();
  });
});
app.on('before-quit', () => { isQuitting = true; });
app.on('window-all-closed', () => {
  // 托盘常驻：关窗默认不退出；只有明确退出或关闭了「驻留托盘」时才真正退出
  if (process.platform !== 'darwin' && (isQuitting || !minimizeToTrayEnabled())) app.quit();
});
