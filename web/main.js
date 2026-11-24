/**
 * 阅书 Reader — Windows 桌面版主进程
 *
 * 设计要点：
 * 1. 绿色便携：所有数据写在 exe 同级的 data/ 目录，不写注册表，拷走整个文件夹即可带走书架。
 * 2. 渲染层只认 window.ReaderAPI 这一层抽象，浏览器里也能跑（便于自动化冒烟测试）。
 * 3. 网络请求走主进程代理，绕开渲染进程的 CORS 限制，OPDS 书源 / 下载都稳。
 */
const { app, BrowserWindow, ipcMain, dialog, Menu, shell, protocol } = require('electron');
const fs = require('fs');
const path = require('path');
const http = require('http');
const https = require('https');
const { URL } = require('url');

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
let userDir = null;
let statePath = null;
let windowStatePath = null;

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

function createWindow() {
  const saved = readJson(windowStatePath, {});
  win = new BrowserWindow({
    width: saved.width || 1280,
    height: saved.height || 820,
    x: saved.x,
    y: saved.y,
    minWidth: 880,
    minHeight: 560,
    backgroundColor: '#f7f5f0',
    icon: path.join(__dirname, 'res', 'icon.ico'),
    title: '阅书 Reader',
    webPreferences: {
      preload: path.join(__dirname, 'preload.js'),
      contextIsolation: true,
      nodeIntegration: false,
      spellcheck: false,
      // RSS 定时刷新：窗口隐藏时仍保持定时器准确
      backgroundThrottling: false
    }
  });
  if (saved.maximized) win.maximize();
  win.loadURL('app://local/index.html');
  win.on('close', () => {
    try {
      const b = win.getBounds();
      writeJson(windowStatePath, { ...b, maximized: win.isMaximized() });
    } catch (e) { /* ignore */ }
  });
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
    req.end();
  });
}

// ---------------------------------------------------------------- IPC
function registerIpc() {
  ipcMain.handle('api:state:load', () => readJson(statePath, null));
  ipcMain.handle('api:state:save', (e, obj) => { writeJson(statePath, obj); return true; });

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
    return 'file:///' + p.replace(/\\/g, '/');
  });
  ipcMain.handle('api:cover:delete', (e, id) => {
    try { fs.unlinkSync(path.join(userDir, 'covers', id + '.png')); } catch (e) { /* ignore */ }
    return true;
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
}

app.whenReady().then(() => {
  protocol.handle('app', async (request) => {
    let p;
    try {
      const pathname = decodeURIComponent(new URL(request.url).pathname);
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
  app.on('activate', () => { if (BrowserWindow.getAllWindows().length === 0) createWindow(); });
});
app.on('window-all-closed', () => { if (process.platform !== 'darwin') app.quit(); });
