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

let win = null;
let userDir = null;
let statePath = null;
let windowStatePath = null;
let imageCacheDir = null;
let rssBodiesDir = null;
let tray = null;          // 系统托盘图标
let isQuitting = false;   // 是否真正退出（区分「关闭窗口→隐藏托盘」与「退出应用」）

// 先确定 userData 再抢单实例锁：保证锁、GPU/网络子进程与渲染层都使用同一个数据目录，
// 不同安装副本各自独立加锁，绝不互相顶号或劫持 second-instance。
ensureDirs();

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
  rssBodiesDir = path.join(userDir, 'rss-bodies');
  fs.mkdirSync(imageCacheDir, { recursive: true });
  ttsCacheDir = path.join(userDir, 'tts-cache');
  fs.mkdirSync(ttsCacheDir, { recursive: true });
  fs.mkdirSync(rssBodiesDir, { recursive: true });
  statePath = path.join(userDir, 'library.json');
  windowStatePath = path.join(userDir, 'window.json');
}

function readJson(p, fallback) {
  try { return JSON.parse(fs.readFileSync(p, 'utf8')); } catch (e) { return fallback; }
}
function writeJson(p, obj) {
  const tmp = p + '.tmp';
  fs.writeFileSync(tmp, JSON.stringify(obj), 'utf8');
  fs.renameSync(tmp, p);
}

// 状态写入合并队列：紧凑 JSON + 异步落盘 + 原子改名；同一时刻最多一个写入任务，
// 写入期间到达的新状态合并为最后一次，绝不出现旧状态覆盖新状态。
let pendingState = undefined;
let stateWriting = false;
let stateWritePromise = null;
function queueStateSave(obj) {
  pendingState = obj;
  if (obj && obj.settings) settingsCache = obj.settings;
  if (stateWriting) return stateWritePromise;
  stateWriting = true;
  stateWritePromise = (async () => {
    try {
      while (pendingState !== undefined) {
        const cur = pendingState;
        pendingState = undefined;
        const tmp = statePath + '.tmp';
        await fs.promises.writeFile(tmp, JSON.stringify(cur), 'utf8');
        await fs.promises.rename(tmp, statePath);
      }
    } finally {
      stateWriting = false;
    }
  })();
  return stateWritePromise;
}

// RSS 正文分片包：按订阅源分文件存于 data/rss-bodies/，避免上万个小文件的 NTFS/杀毒开销。
// 主进程持有有界热分片缓存（脏分片先落盘再淘汰），所有磁盘写入走串行链 + 临时文件原子改名。
const SHARD_CACHE_LIMIT = 8;
const shardCache = new Map();       // feedId -> { feedId, map, dirty, at }
let shardWriteChain = Promise.resolve();
let shardFlushTimer = null;

function rssShardFile(feedId) {
  const h = crypto.createHash('sha256').update(String(feedId || '')).digest('hex').slice(0, 20);
  return path.join(rssBodiesDir, 'shard-' + h + '.json');
}
function touchShardEntry(entry) {
  entry.at = Date.now();
  shardCache.delete(entry.feedId);
  shardCache.set(entry.feedId, entry);
}
async function writeOneShard(entry) {
  if (!entry.dirty) return true;
  entry.dirty = false; // 若写出期间又有新改动会再次置 true
  try {
    const tmp = rssShardFile(entry.feedId) + '.tmp-' + process.pid;
    await fs.promises.writeFile(tmp, JSON.stringify(entry.map), 'utf8');
    await fs.promises.rename(tmp, rssShardFile(entry.feedId));
    return true;
  } catch (e) {
    entry.dirty = true;
    console.warn('[阅书] 正文分片包写入失败', entry.feedId, e && e.message);
    return false;
  }
}
async function flushDirtyShardsInner() {
  let okAll = true;
  const failedFeedIds = [];
  for (const entry of Array.from(shardCache.values())) {
    if (!entry.dirty) continue;
    const okOne = await writeOneShard(entry);
    if (!okOne) { okAll = false; failedFeedIds.push(entry.feedId); }
  }
  return { ok: okAll, failedFeedIds };
}
function enqueueShardFlush() {
  if (shardFlushTimer) { clearTimeout(shardFlushTimer); shardFlushTimer = null; }
  shardWriteChain = shardWriteChain.catch(() => {}).then(() => flushDirtyShardsInner());
  return shardWriteChain;
}
function scheduleShardFlush() {
  if (shardFlushTimer) return;
  shardFlushTimer = setTimeout(() => { shardFlushTimer = null; enqueueShardFlush(); }, 150);
  if (shardFlushTimer.unref) shardFlushTimer.unref();
}
const shardLoading = new Map();     // feedId -> Promise<entry>，防止并发读盘互相覆盖脏缓存
async function loadShard(feedId) {
  if (shardCache.has(feedId)) { const e = shardCache.get(feedId); touchShardEntry(e); return e; }
  if (shardLoading.has(feedId)) return await shardLoading.get(feedId);
  const p = (async () => {
    if (shardCache.size >= SHARD_CACHE_LIMIT) {
      await enqueueShardFlush();
      const keys = Array.from(shardCache.keys());
      // 只淘汰已落盘的干净分片；写盘失败的脏分片宁可超出上限也绝不丢弃
      for (let i = 0; i < keys.length && shardCache.size > 3; i++) {
        const ent = shardCache.get(keys[i]);
        if (ent && !ent.dirty) shardCache.delete(keys[i]);
      }
    }
    if (shardCache.has(feedId)) return shardCache.get(feedId);
    const entry = { feedId, map: {}, dirty: false, at: Date.now() };
    try { entry.map = JSON.parse(await fs.promises.readFile(rssShardFile(feedId), 'utf8')) || {}; } catch (e) { entry.map = {}; }
    if (shardCache.has(feedId)) return shardCache.get(feedId);
    shardCache.set(feedId, entry);
    return entry;
  })();
  shardLoading.set(feedId, p);
  try { return await p; } finally { if (shardLoading.get(feedId) === p) shardLoading.delete(feedId); }
}

// 主窗口自带内联 #splash 覆盖层（与主题联动），不再单独创建第二个 BrowserWindow，
// 省掉一整条渲染进程（冷启动少 ~60MB 内存与一次窗口调度）。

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
    // 主窗口首帧已绘制；页内 #splash 由渲染层在数据就绪后淡出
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
let settingsCache = null;
function appSettings() {
  if (settingsCache) return settingsCache;
  try { settingsCache = (readJson(statePath, {}) || {}).settings || {}; } catch (e) { settingsCache = {}; }
  return settingsCache;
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
  settingsCache = st.settings;
  // 若渲染层已有最新状态对象，交给状态写队列合并，避免整份旧文件覆盖
  if (pendingState) {
    pendingState.settings = pendingState.settings || {};
    pendingState.settings[key] = value;
    queueStateSave(pendingState);
  } else {
    writeJson(statePath, st);
  }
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
  ipcMain.handle('api:state:load', async () => {
    try {
      const obj = JSON.parse(await fs.promises.readFile(statePath, 'utf8'));
      if (obj && obj.settings) settingsCache = obj.settings;
      return obj;
    } catch (e) { return null; }
  });
  ipcMain.handle('api:state:save', (e, obj) => queueStateSave(obj).then(() => true, () => false));

  ipcMain.handle('api:rssbody:batch-save', async (e, items, flush) => {
    const list = Array.isArray(items) ? items : [];
    const groups = new Map();
    for (let i = 0; i < list.length; i++) {
      const it = list[i];
      if (!it || !it.id) continue;
      const fid = it.feedId || '';
      if (!groups.has(fid)) groups.set(fid, []);
      groups.get(fid).push(it);
    }
    for (const [fid, arr] of groups) {
      const entry = await loadShard(fid);
      touchShardEntry(entry);
      for (let i = 0; i < arr.length; i++) {
        const it = arr[i];
        const old = entry.map[it.id] || null;
        const patch = it.body || {};
        let changed = !old;
        const next = Object.assign({}, old || {});
        const keys = Object.keys(patch);
        for (let k = 0; k < keys.length; k++) {
          const key = keys[k];
          const v = patch[key] == null ? '' : patch[key];
          if (next[key] !== v) { next[key] = v; changed = true; }
        }
        if (changed) { entry.map[it.id] = next; entry.dirty = true; }
      }
    }
    if (flush) return await enqueueShardFlush();
    scheduleShardFlush();
    return { ok: true, queued: true };
  });
  ipcMain.handle('api:rssbody:get', async (e, id, feedId) => {
    const entry = await loadShard(feedId || '');
    return Object.prototype.hasOwnProperty.call(entry.map, id) ? entry.map[id] : null;
  });
  ipcMain.handle('api:rssbody:flush', () => enqueueShardFlush());
  ipcMain.handle('api:rssbody:delete-feed', (e, feedId, ids) => {
    shardWriteChain = shardWriteChain.catch(() => {}).then(async () => {
      if (ids === null) {
        if (shardLoading.has(feedId)) { try { await shardLoading.get(feedId); } catch (e0) {} }
        shardCache.delete(feedId);
        try { await fs.promises.unlink(rssShardFile(feedId)); } catch (e2) {}
        return true;
      }
      const list = Array.isArray(ids) ? ids : [];
      if (!list.length) return true;
      const entry = await loadShard(feedId);
      list.forEach(id => { delete entry.map[id]; });
      entry.dirty = true;
      await writeOneShard(entry);
      return !entry.dirty;
    });
    return shardWriteChain.then(() => true, () => false);
  });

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
let quitFlushStarted = false;
app.on('before-quit', (e) => {
  isQuitting = true;
  if (quitFlushStarted) return; // 第二次 app.quit() 直接放行
  quitFlushStarted = true;
  e.preventDefault();
  Promise.race([
    (async () => {
      // 先让渲染层把防抖期内的脏正文与最新状态提交回来（托盘退出未必触发 beforeunload）
      try {
        if (win && !win.isDestroyed() && !win.webContents.isDestroyed()) {
          await Promise.race([
            win.webContents.executeJavaScript('window.Store && window.Store.saveNow ? window.Store.saveNow().then(() => 1, () => 0) : 1'),
            new Promise(r => setTimeout(r, 2500))
          ]);
        }
      } catch (err) {}
      try { await enqueueShardFlush(); } catch (err) {}
      try { if (stateWritePromise) await stateWritePromise; } catch (err) {}
      if (pendingState !== undefined) { try { await queueStateSave(pendingState); } catch (err) {} }
    })(),
    new Promise(r => setTimeout(r, 4000))
  ]).then(() => {
    app.quit();
    setTimeout(() => { try { app.exit(0); } catch (err) {} }, 1500).unref();
  }, () => { app.quit(); });
});
app.on('window-all-closed', () => {
  // 托盘常驻：关窗默认不退出；只有明确退出或关闭了「驻留托盘」时才真正退出
  if (process.platform !== 'darwin' && (isQuitting || !minimizeToTrayEnabled())) app.quit();
});
