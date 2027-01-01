/* global JSZip, pdfjsLib, marked */
/**
 * 平台抽象层。
 * Electron 下走 preload 暴露的 ReaderAPI；浏览器下用 IndexedDB + fetch 兜底，
 * 因此同一套渲染代码既能在 Windows 客户端运行，也能在 Chromium 里做冒烟验证。
 */
(function (global) {
  'use strict';

  const E = global.__electron;
  const isElectron = !!(E && E.isElectron);
  // 网页便携版：双击 index.html 用 file:// 打开时，Worker / 跨域 / 存储策略都要降级
  const isFileProtocol = !!global.location && global.location.protocol === 'file:';

  // ------------------------------------------------------------ 存储降级
  // Electron / http://  -> 文件 / IndexedDB
  // file://             -> IndexedDB（Chrome、Edge 支持）-> localStorage -> 内存
  let idbBroken = false;
  const memStore = new Map();
  function markIdbBroken(e) {
    if (!idbBroken) { idbBroken = true; console.warn('[阅书] IndexedDB 不可用，降级到 localStorage', e); }
  }
  function bufToB64(buf) {
    const bytes = new Uint8Array(buf);
    let s = '';
    const CH = 0x8000;
    for (let i = 0; i < bytes.length; i += CH) {
      s += String.fromCharCode.apply(null, Array.prototype.slice.call(bytes, i, i + CH));
    }
    return btoa(s);
  }
  function lsKey(key) { return 'yueshu:' + key; }
  function lsGet(key) {
    try {
      const raw = localStorage.getItem(lsKey(key));
      if (raw == null) return undefined;
      const wrap = JSON.parse(raw);
      if (wrap && wrap.__ab) return b64ToArrayBuffer(wrap.b);
      return wrap && wrap.__v !== undefined ? wrap.__v : wrap;
    } catch (e) { return undefined; }
  }
  function lsPut(key, val) {
    try {
      const wrap = (val instanceof ArrayBuffer) ? { __ab: true, b: bufToB64(val) } : { __v: val };
      localStorage.setItem(lsKey(key), JSON.stringify(wrap));
      return true;
    } catch (e) { return false; }   // 配额超限
  }
  function lsDelete(key) { try { localStorage.removeItem(lsKey(key)); } catch (e) { /* ignore */ } }

  // ------------------------------------------------------------ 浏览器兜底存储
  let dbPromise = null;
  function openDb() {
    if (dbPromise) return dbPromise;
    dbPromise = new Promise((resolve, reject) => {
      if (idbBroken) return reject(new Error('idb disabled'));
      let req;
      try { req = indexedDB.open('yueshu-reader', 1); }
      catch (e) { markIdbBroken(e); return reject(e); }
      req.onupgradeneeded = () => {
        const db = req.result;
        if (!db.objectStoreNames.contains('kv')) db.createObjectStore('kv');
      };
      req.onsuccess = () => resolve(req.result);
      req.onerror = () => { markIdbBroken(req.error); reject(req.error); };
      req.onblocked = () => { markIdbBroken('blocked'); reject(new Error('idb blocked')); };
    });
    // 失败时不要让坏 Promise 一直挂着，后续调用继续走降级
    dbPromise.catch(() => {});
    return dbPromise;
  }
  async function idbGet(key) {
    if (idbBroken) return undefined;
    try {
      const db = await openDb();
      return await new Promise((resolve, reject) => {
        const tx = db.transaction('kv', 'readonly');
        const r = tx.objectStore('kv').get(key);
        r.onsuccess = () => resolve(r.result);
        r.onerror = () => reject(r.error);
      });
    } catch (e) { return undefined; }
  }
  async function idbPut(key, val) {
    if (idbBroken) throw new Error('idb disabled');
    const db = await openDb();
    return await new Promise((resolve, reject) => {
      const tx = db.transaction('kv', 'readwrite');
      tx.objectStore('kv').put(val, key);
      tx.oncomplete = () => resolve(true);
      tx.onerror = () => reject(tx.error);
      tx.onabort = () => reject(tx.error || new Error('abort'));
    });
  }
  async function idbDelete(key) {
    if (idbBroken) return false;
    try {
      const db = await openDb();
      return await new Promise((resolve) => {
        const tx = db.transaction('kv', 'readwrite');
        tx.objectStore('kv').delete(key);
        tx.oncomplete = () => resolve(true);
        tx.onerror = () => resolve(false);
      });
    } catch (e) { return false; }
  }

  // 统一读写：IndexedDB -> localStorage -> 内存
  async function kvGet(key) {
    if (isElectron) return undefined;
    const v = await idbGet(key);
    if (v !== undefined && v !== null) return v;
    const l = lsGet(key);
    if (l !== undefined) return l;
    return memStore.get(key);
  }
  async function kvPut(key, val) {
    try { await idbPut(key, val); return 'idb'; }
    catch (e) {
      if (lsPut(key, val)) return 'ls';
      memStore.set(key, val);
      return 'mem';
    }
  }
  async function kvDelete(key) {
    await idbDelete(key);
    lsDelete(key);
    memStore.delete(key);
  }

  // ------------------------------------------------------------ 文件选择器（浏览器）
  function browserPickFiles() {
    return new Promise((resolve) => {
      const input = document.createElement('input');
      input.type = 'file';
      input.multiple = true;
      input.accept = '.epub,.pdf,.txt,.md,.markdown,.text';
      input.onchange = async () => {
        const out = [];
        for (const f of Array.from(input.files || [])) {
          out.push({ name: f.name, size: f.size, buffer: await f.arrayBuffer() });
        }
        resolve(out);
      };
      input.click();
    });
  }

  // ------------------------------------------------------------ HTTP
  function b64ToArrayBuffer(b64) {
    const bin = atob(b64 || '');
    const buf = new Uint8Array(bin.length);
    for (let i = 0; i < bin.length; i++) buf[i] = bin.charCodeAt(i);
    return buf.buffer;
  }
  function b64ToText(b64) {
    const bytes = new Uint8Array(b64ToArrayBuffer(b64));
    // 优先 UTF-8，解码失败回落 GBK
    try {
      return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
    } catch (e) {
      try { return new TextDecoder('gbk').decode(bytes); } catch (e2) { return new TextDecoder('utf-8').decode(bytes); }
    }
  }

  async function http(url, opts) {
    opts = opts || {};
    if (isElectron) {
      const r = await E.http(url, opts);
      return { status: r.status, contentType: r.contentType, text: b64ToText(r.body), buffer: b64ToArrayBuffer(r.body) };
    }
    // 浏览器模式：直连（可能受 CORS 限制，仅用于本地验证与可跨域书源）
    const headers = Object.assign({ 'Accept': '*/*' }, opts.headers || {});
    if (opts.auth) headers['Authorization'] = 'Basic ' + btoa(unescape(encodeURIComponent(opts.auth)));
    let res;
    try { res = await fetch(url, { method: opts.method || 'GET', headers, body: opts.body != null ? opts.body : undefined }); }
    catch (e) {
      throw new Error(isFileProtocol
        ? '浏览器安全策略阻止了跨域访问：网页便携版直连书源会被拒绝。请改用 Windows 桌面版，或填写允许跨域（CORS）的 OPDS 书源。'
        : ('网络请求失败：' + ((e && e.message) || e)));
    }
    const buf = await res.arrayBuffer();
    let text;
    try { text = new TextDecoder('utf-8', { fatal: true }).decode(buf); }
    catch (e) { try { text = new TextDecoder('gbk').decode(buf); } catch (e2) { text = new TextDecoder('utf-8').decode(buf); } }
    return { status: res.status, contentType: res.headers.get('content-type') || '', text, buffer: buf };
  }

  // ------------------------------------------------------------ 统一 API
  // 当前实际落盘方式，供界面提示
  let lastStoreMode = 'idb';

  const ReaderAPI = {
    isElectron,
    isWindows: isElectron,
    isFileProtocol,

    async loadState() {
      if (isElectron) return await E.loadState();
      return await kvGet('state');
    },
    async saveState(obj) {
      if (isElectron) return await E.saveState(obj);
      return await kvPut('state', obj);
    },
    async saveRssBodiesBatch(items, flush) {
      if (isElectron) return await E.saveRssBodiesBatch(items, flush);
      // 非 Electron 环境：按订阅源分组后每个源只读写一次 IndexedDB 包
      const groups = new Map();
      for (const it of (items || [])) {
        const fid = it.feedId || '';
        if (!groups.has(fid)) groups.set(fid, []);
        groups.get(fid).push(it);
      }
      for (const [fid, arr] of groups) {
        const key = 'rssbody:' + fid;
        const pack = (await kvGet(key)) || {};
        for (const it of arr) pack[it.id] = Object.assign({}, pack[it.id] || {}, it.body || {});
        await kvPut(key, pack);
      }
      return { ok: true };
    },
    async loadRssBody(id, feedId) {
      if (isElectron) return await E.loadRssBody(id, feedId);
      const pack = (await kvGet('rssbody:' + feedId)) || null;
      return (pack && pack[id]) || null;
    },
    async flushRssBodies() { return { ok: true }; },
    async deleteRssBodies(feedId, ids) {
      if (isElectron) return await E.deleteRssBodies(feedId, ids);
      const key = 'rssbody:' + feedId;
      if (ids === null) { await kvDelete(key); return true; }
      const pack = (await kvGet(key)) || {};
      for (const id of (ids || [])) delete pack[id];
      await kvPut(key, pack);
      return true;
    },

    pickFiles: isElectron ? () => E.pickFiles() : browserPickFiles,
    async readDroppedFile(file) {
      if (isElectron) return await E.readDroppedFile(file);
      return { name: file.name, size: file.size, buffer: await file.arrayBuffer() };
    },

    async saveBook(id, ext, buffer) {
      if (isElectron) return await E.saveBook(id, ext, buffer);
      lastStoreMode = await kvPut('book:' + id, buffer);
      return 'local://book:' + id;
    },
    async readBook(id, ext) {
      if (isElectron) return await E.readBook(id, ext);
      return (await kvGet('book:' + id)) || null;
    },
    async deleteBookFile(id, ext) {
      if (isElectron) return await E.deleteBookFile(id, ext);
      await kvDelete('book:' + id);
      return true;
    },
    async saveCover(id, dataUrl) {
      if (isElectron) return await E.saveCover(id, dataUrl);
      await kvPut('cover:' + id, dataUrl);
      return dataUrl;
    },
    async deleteCover(id) {
      if (isElectron) return await E.deleteCover(id);
      await kvDelete('cover:' + id);
      return true;
    },
    // 远程图片 → 可稳定加载的本地 URL；浏览器模式无本地缓存，退回原地址
    async fetchImage(url) {
      if (isElectron && E.fetchImage) {
        const local = await E.fetchImage(url);
        if (local) return local;
      }
      return url || '';
    },

    // 桌面端常驻：开机自启 / 托盘驻留（浏览器模式降级为空操作）
    async syncTrayOptions() {
      if (isElectron && E.syncTrayOptions) return await E.syncTrayOptions();
      return { autostart: false, minimizeToTray: false };
    },
    async trayStatus() {
      if (isElectron && E.trayStatus) return await E.trayStatus();
      return { autostart: false, minimizeToTray: false };
    },
    onTraySetting(cb) {
      if (isElectron && E.onTraySetting) E.onTraySetting(cb);
    },

    // 'electron' | 'idb' | 'localStorage' | 'memory' —— memory 表示本次会话有效
    storageMode() {
      if (isElectron) return 'electron';
      return lastStoreMode === 'mem' ? 'memory' : (lastStoreMode === 'ls' ? 'localStorage' : 'idb');
    },

    http,
    b64ToText,
    b64ToArrayBuffer,

    async toggleFullscreen() {
      if (isElectron) return await E.toggleFullscreen();
      if (!document.fullscreenElement) await document.documentElement.requestFullscreen();
      else await document.exitFullscreen();
      return !!document.fullscreenElement;
    },
    async setTitle(t) {
      if (isElectron) return await E.setTitle(t);
      document.title = t ? t + ' — 阅书 Reader' : '阅书 Reader';
    },
    async saveAs(name, content) {
      if (isElectron) return await E.saveAs(name, content);
      const blob = new Blob([content], { type: 'text/markdown;charset=utf-8' });
      const a = document.createElement('a');
      a.href = URL.createObjectURL(blob);
      a.download = name;
      a.click();
      setTimeout(() => URL.revokeObjectURL(a.href), 3000);
      return true;
    },
    openExternal(url) {
      if (isElectron) return E.openExternal(url);
      global.open(url, '_blank', 'noopener');
    },
    dataDir: () => {
      if (isElectron) return E.dataDir();
      const map = { idb: '浏览器本地数据库（IndexedDB），保存在浏览器用户数据里', localStorage: '浏览器 localStorage（容量约 5MB，大书可能放不下）', memory: '仅本次会话内存，关闭页面后需重新导入' };
      return Promise.resolve(map[ReaderAPI.storageMode()] || '浏览器本地存储');
    },
    // ---------------- 语音朗读 ----------------
    ttsVoices() {
      if (isElectron) return E.ttsVoices();
      // 浏览器兜底：直接复用 js/tts/voices.js 的唯一数据源，避免重复维护
      const V = (typeof window !== 'undefined' && window.TTSVoices) || null;
      if (V) return Promise.resolve({ male: V.MALE, female: V.FEMALE, moods: V.MOODS });
      return Promise.resolve({ male: [], female: [], moods: {} });
    },
    ttsSynthesize(opts) {
      if (isElectron) return E.ttsSynthesize(opts);
      // 浏览器模式无合成后端：用 Web Speech API 就地朗读，返回标记让 UI 走本地播放
      return Promise.resolve({ base64: null, cached: false, mime: 'web-speech', text: opts && opts.text, voice: opts && opts.voice });
    },
    ttsClearCache() { if (isElectron) return E.ttsClearCache(); return Promise.resolve(0); },
    ttsCacheInfo() { if (isElectron) return E.ttsCacheInfo(); return Promise.resolve({ count: 0, bytes: 0 }); },

    onMenu(cb) { if (isElectron) E.onMenu(cb); },
    onDownloadProgress(cb) { if (isElectron) E.onDownloadProgress(cb); },

    // 劝学 / 勋章通知：Electron 走主进程原生通知；浏览器模式降级为应用内 toast（由 app.js 处理）
    notify(opts) { if (isElectron && E.notify) return E.notify(opts); return Promise.resolve(false); },
    onNotifyClick(cb) { if (isElectron && E.onNotifyClick) E.onNotifyClick(cb); }
  };

  global.ReaderAPI = ReaderAPI;
})(window);
