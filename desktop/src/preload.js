/**
 * 预加载：用 contextBridge 暴露一层稳定 API。
 * 渲染层不直接碰 Node，只依赖这些 Promise；浏览器模式下由 platform.js 提供同构实现。
 */
const { contextBridge, ipcRenderer, webUtils } = require('electron');

contextBridge.exposeInMainWorld('__electron', {
  isElectron: true,
  getPathForFile: (file) => {
    try { return webUtils.getPathForFile(file); } catch (e) { return null; }
  },
  loadState: () => ipcRenderer.invoke('api:state:load'),
  saveState: (obj) => ipcRenderer.invoke('api:state:save', obj),
  saveRssBodiesBatch: (items, flush) => ipcRenderer.invoke('api:rssbody:batch-save', items, flush),
  loadRssBody: (id, feedId) => ipcRenderer.invoke('api:rssbody:get', id, feedId),
  flushRssBodies: () => ipcRenderer.invoke('api:rssbody:flush'),
  deleteRssBodies: (feedId, ids) => ipcRenderer.invoke('api:rssbody:delete-feed', feedId, ids),
  pickFiles: () => ipcRenderer.invoke('api:pick-files'),
  readDroppedFile: async (file) => {
    const p = (() => { try { return webUtils.getPathForFile(file); } catch (e) { return null; } })();
    if (p) {
      const res = await ipcRenderer.invoke('api:read-path', p);
      return { name: file.name, size: file.size, buffer: res };
    }
    return { name: file.name, size: file.size, buffer: await file.arrayBuffer() };
  },
  saveBook: (id, ext, buf) => ipcRenderer.invoke('api:book:save', id, ext, buf),
  readBook: (id, ext) => ipcRenderer.invoke('api:book:read', id, ext),
  deleteBookFile: (id, ext) => ipcRenderer.invoke('api:book:delete', id, ext),
  saveCover: (id, dataUrl) => ipcRenderer.invoke('api:cover:save', id, dataUrl),
  deleteCover: (id) => ipcRenderer.invoke('api:cover:delete', id),
  fetchImage: (url) => ipcRenderer.invoke('api:image:fetch', url),
  http: (url, opts) => ipcRenderer.invoke('api:http', url, opts || {}),
  toggleFullscreen: () => ipcRenderer.invoke('api:fullscreen'),
  setTitle: (t) => ipcRenderer.invoke('api:title', t),
  saveAs: (name, content) => ipcRenderer.invoke('api:save-as', name, content),
  openExternal: (url) => ipcRenderer.invoke('api:open-external', url),
  dataDir: () => ipcRenderer.invoke('api:data-dir'),
  syncTrayOptions: () => ipcRenderer.invoke('api:tray:sync'),
  trayStatus: () => ipcRenderer.invoke('api:tray:status'),
  onTraySetting: (cb) => ipcRenderer.on('tray-setting', (e, data) => cb(data)),
  onMenu: (cb) => ipcRenderer.on('menu-action', (e, action) => cb(action)),
  // 劝学 / 勋章通知
  notify: (opts) => ipcRenderer.invoke('api:notify', opts),
  onNotifyClick: (cb) => ipcRenderer.on('notify-click', (e, type) => cb(type)),
  onDownloadProgress: (cb) => ipcRenderer.on('download-progress', (e, p) => cb(p)),
  // 语音朗读
  ttsVoices: () => ipcRenderer.invoke('api:tts:voices'),
  ttsSynthesize: (opts) => ipcRenderer.invoke('api:tts:synthesize', opts),
  ttsClearCache: () => ipcRenderer.invoke('api:tts:clear-cache'),
  ttsCacheInfo: () => ipcRenderer.invoke('api:tts:cache-info')
});
