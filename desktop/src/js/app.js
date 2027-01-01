/* global ReaderAPI, Store, Parsers, Opds, pdfjsLib */
/**
 * 阅书 Reader 桌面版 — 交互主控
 *
 * 交互面向鼠标 + 键盘：
 *  - 全书连续流：所有章节拼进同一个滚动容器，跨章不断（对应移动端"跨章连续阅读"）
 *  - 滚轮 / 拖动滚动条 = 上下滑动查看；PgUp/PgDn/空格/方向键 = 翻页
 *  - Ctrl+滚轮 = 字号；←/→ = 上下章；点击目录 = 跳转
 *  - 选中文字 → 浮动工具条（复制 / 书签 / 笔记 / 高亮）
 */
(function () {
  'use strict';

  const $ = (s) => document.querySelector(s);
  const $$ = (s) => Array.from(document.querySelectorAll(s));
  const el = (tag, cls, html) => {
    const n = document.createElement(tag);
    if (cls) n.className = cls;
    if (html != null) n.innerHTML = html;
    return n;
  };

  const BG_INFO = [
    ['paper', '米黄', '#f7f3e8'], ['white', '纯白', '#ffffff'],
    ['green', '护眼绿', '#e4efe2'], ['gray', '浅灰', '#e9ecef'],
    ['dark', '夜间灰', '#22262d'], ['black', '纯黑', '#000000']
  ];

  let cur = null;               // { book, parsed, chapterEls, pdf, observer }
  let view = 'shelf';
  let panelTab = 'bookmarks';
  let lastScrollSave = 0;
  let scrollRaf = 0;
  let searchTerm = '';
  let confirmResolve = null;
  let noteEditing = null;
  let detailEntry = null;
  let discoverFeed = null;
  let discoverBase = '';
  let currentSource = null;
  let downloading = null;
  let shelfCollectionId = null;   // 当前选中的书单（null = 全部藏书 / 未选择）
  let booklistPickBookId = null;  // 「加入书单」弹窗正在操作的书
  let collectionEdit = null;      // {kind, id} 打开中的合集编辑弹窗；id=null 表示新建
  let collectionDraftCover = '';
  let collectionDraftColor = '';
  let pendingLinkFeedId = null;   // 新建分类后顺手归入的订阅源

  const KIND_RSS = 'rss';
  const KIND_BOOKS = 'books';
  const UNCAT = '__uncat__';
  const WP8 = globalThis.WP8_COLORS || [];

  // ================================================================ 工具
  function toast(msg, ms) {
    const t = $('#toast');
    t.textContent = msg;
    t.hidden = false;
    clearTimeout(t._timer);
    t._timer = setTimeout(() => { t.hidden = true; }, ms || 2200);
  }
  function busy(on, text) {
    $('#busy').hidden = !on;
    if (text) $('#busyText').textContent = text;
  }

  // 远程图片本地化：先挂占位，后台经主进程下载缓存后替换 src；失败回调兜底。
  // 全局缓存避免同一 URL 重复下载；DOM 节点用 dataset 记住已处理的 URL。
  const _imgLocalCache = Object.create(null); // url -> Promise<string>，并发复用同一请求
  function localizeImage(img, url, fallback) {
    // 本地生成的封面 / 内嵌 data URL 直接显示，只有网络图片才走缓存本地化
    if (url && /^data:image\//i.test(url)) { img.src = url; return; }
    if (!url || !/^https?:\/\//i.test(url)) {
      if (fallback) fallback(img);
      return;
    }
    img.dataset.imgUrl = url;
    let p = _imgLocalCache[url];
    if (!p) {
      p = _imgLocalCache[url] = Promise.resolve(ReaderAPI.fetchImage(url))
        .then(local => local || '')
        .catch(() => '');
    }
    p.then(local => {
      if (img.dataset.imgUrl !== url) return; // 节点已被复用
      if (local) img.src = local;
      else if (fallback) fallback(img);
    });
  }

  function fmtTime(ts) {
    if (!ts) return '未读';
    const d = new Date(ts), now = new Date();
    const same = d.toDateString() === now.toDateString();
    return same ? '今天 ' + d.toTimeString().slice(0, 5) : (d.getMonth() + 1) + '/' + d.getDate();
  }
  function askConfirm(title, text) {
    $('#confirmTitle').textContent = title;
    $('#confirmText').textContent = text;
    openDlg('dlgConfirm');
    return new Promise(res => { confirmResolve = res; });
  }

  // ================================================================ 对话框
  function openDlg(id) {
    $$('.dialog').forEach(d => { if (d.id !== id) d.hidden = true; });
    $('#modalMask').hidden = false;
    $(id.startsWith('#') ? id : '#' + id).hidden = false;
    const inp = $(id.startsWith('#') ? id : '#' + id).querySelector('input:not([type=range]):not([type=checkbox]), textarea');
    if (inp) setTimeout(() => inp.focus(), 30);
  }
  function closeDlg() {
    $$('.dialog').forEach(d => d.hidden = true);
    $('#modalMask').hidden = true;
    if (confirmResolve) { confirmResolve(false); confirmResolve = null; }
    // 合集编辑取消 / 关闭时清理草稿；保存路径已提前读取所需字段
    if (collectionEdit && $('#dlgCollection').hidden) {
      collectionEdit = null; collectionDraftCover = ''; collectionDraftColor = ''; pendingLinkFeedId = null;
    }
  }

  // ================================================================ 设置
  function isDark() {
    const t = Store.settings().theme;
    return t === 'dark' || (t === 'system' && window.matchMedia && matchMedia('(prefers-color-scheme: dark)').matches);
  }
  // ================================================================ 动态磁贴（WP10 Flip / Cycle 引擎）
  const LiveTiles = (function () {
    const items = [];
    let timer = null;
    function reduced() {
      try { return !!(window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches); } catch (e) { return false; }
    }
    function enabled() {
      return Store.settings().liveTiles !== false && !reduced();
    }
    function parseDelays(el) {
      const raw = (el.dataset.delays || '').split(',').map(x => Number(x.trim())).filter(x => x > 0);
      const interval = Number(el.dataset.interval) || 8000;
      return raw.length ? raw : [interval];
    }
    function setFace(item, idx) {
      const n = item.faces.length;
      if (!n) return;
      item.idx = ((idx % n) + n) % n;
      item.faces.forEach((f, i) => {
        f.classList.toggle('active', i === item.idx);
        f.classList.toggle('prev', i === (item.idx - 1 + n) % n);
        f.setAttribute('aria-hidden', i === item.idx ? 'false' : 'true');
      });
    }
    function next(item) {
      setFace(item, item.idx + 1);
      item.nextAt = Date.now() + (item.delays[item.idx] || item.delays[0] || 8000);
    }
    function tick() {
      if (!enabled()) return;
      if (document.hidden) return;
      const now = Date.now();
      items.forEach(it => {
        if (!it.el.isConnected) return;
        if (it.hover || it.focus) return;
        if (!it.el.offsetParent) return;
        if (now >= it.nextAt) next(it);
      });
    }
    let scheduled = false;
    function scheduleNext() {
      if (timer) { clearTimeout(timer); timer = null; }
      scheduled = true;
      if (!enabled() || document.hidden || !items.length) return;
      const now = Date.now();
      let minAt = Infinity;
      for (let i = 0; i < items.length; i++) {
        const it = items[i];
        if (!it.el.isConnected || it.hover || it.focus || !it.el.offsetParent) continue;
        if (it.nextAt < minAt) minAt = it.nextAt;
      }
      // 只睡「最近一张磁贴该翻面的时刻」，窗口隐藏或设置关闭时彻底休眠，不再每 350ms 空转
      const delay = isFinite(minAt) ? Math.max(150, Math.min(8000, minAt - now)) : 2000;
      timer = setTimeout(() => { timer = null; tick(); scheduleNext(); }, delay);
    }
    function ensureTimer() {
      if (!timer && scheduled) scheduleNext();
    }
    document.addEventListener('visibilitychange', () => scheduleNext());
    function scan(scope) {
      // 重绘后旧磁贴元素或它的面节点会脱离文档：一并清理，避免把翻面状态写到旧节点上
      for (let i = items.length - 1; i >= 0; i--) {
        const it = items[i];
        if (!it.el.isConnected || !it.faces.length || !it.faces[0].isConnected) items.splice(i, 1);
      }
      const root = scope || document;
      root.querySelectorAll('.live-tile').forEach(el => {
        if (items.some(it => it.el === el)) return;
        const faces = Array.from(el.querySelectorAll(':scope > .tile-faces > .tile-face'));
        if (faces.length < 2) return;
        const delays = parseDelays(el);
        const it = {
          el, faces, delays, idx: 0,
          nextAt: Date.now() + (Number(el.dataset.startDelay) || delays[0] || 8000),
          hover: false, focus: false
        };
        faces.forEach((f, i) => f.classList.toggle('active', i === 0));
        el.addEventListener('mouseenter', () => { it.hover = true; });
        el.addEventListener('mouseleave', () => { it.hover = false; it.nextAt = Date.now() + 1200; });
        el.addEventListener('focusin', () => { it.focus = true; });
        el.addEventListener('focusout', () => { it.focus = false; it.nextAt = Date.now() + 1200; });
        items.push(it);
      });
      scheduled = true;
      scheduleNext();
    }
    function advance(el) {
      const it = items.find(x => x.el === el);
      if (it) { next(it); return true; }
      return false;
    }
    function advanceAll() {
      items.forEach(it => { if (it.el.offsetParent) next(it); });
    }
    function refresh() {
      const now = Date.now();
      items.forEach(it => { it.nextAt = now + 1500; });
    }
    function setPaused(p) {
      // 暂停时只冻结计时：恢复时给每个磁贴一个完整周期，避免一恢复就立刻翻
      items.forEach(it => { it.nextAt = Date.now() + (it.delays[it.idx] || 8000); });
      scheduleNext();
    }
    return {
      scan, advance, advanceAll, refresh, setPaused, enabled,
      items: () => items.slice(),
      count: () => items.length
    };
  })();
  window.LiveTiles = LiveTiles;

  function applySettings() {
    const s = Store.settings();
    document.body.dataset.ui = isDark() ? 'dark' : 'light';
    document.body.dataset.bg = s.readerBg;
    const accent = /^#[0-9a-fA-F]{6}$/.test(s.accent || '') ? s.accent : '#0050EF';
    document.documentElement.style.setProperty('--accent', accent);
    $$('#setAccent button').forEach(b => b.classList.toggle('on', (b.dataset.hex || '').toUpperCase() === accent.toUpperCase()));
    const liveOn = s.liveTiles !== false;
    document.body.dataset.liveTiles = liveOn ? 'on' : 'off';
    if ($('#setLiveTiles')) $('#setLiveTiles').checked = liveOn;
    LiveTiles.setPaused(!liveOn);
    const fonts = {
      serif: 'Georgia, "Songti SC", "SimSun", "Source Han Serif SC", serif',
      sans: '"Microsoft YaHei UI", "Microsoft YaHei", "PingFang SC", sans-serif',
      mono: 'Consolas, "Courier New", monospace',
      kai: '"Kaiti SC", "KaiTi", "STKaiti", serif'
    };
    const root = document.documentElement.style;
    root.setProperty('--font-size', s.fontSize + 'px');
    root.setProperty('--line-height', s.lineSpacing);
    root.setProperty('--page-width', s.pageWidth + 'px');
    root.setProperty('--reader-font', fonts[s.fontFamily] || fonts.serif);
    $('#fontSizeLabel').textContent = s.fontSize;
    $('#tocSidebar').hidden = !s.showToc;
    $('#panelSidebar').hidden = !s.showPanel;
    $('#btnToc').classList.toggle('on', s.showToc);
    $('#btnPanel').classList.toggle('on', s.showPanel);
    const themeIcon = $('#themeQuickIcon');
    if (themeIcon) themeIcon.setAttribute('href', isDark() ? '#i-sun' : '#i-moon');
    $('#setSize').value = s.fontSize; $('#setSizeVal').textContent = s.fontSize;
    $('#setLine').value = s.lineSpacing; $('#setLineVal').textContent = Number(s.lineSpacing).toFixed(2);
    $('#setWidth').value = s.pageWidth; $('#setWidthVal').textContent = s.pageWidth;
    $('#setStep').value = Math.round(s.pageStep * 100); $('#setStepVal').textContent = Math.round(s.pageStep * 100);
    $('#setFont').value = s.fontFamily;
    $('#setSmooth').checked = !!s.smoothScroll;
    $('#setAutoOpen').checked = !!s.autoOpenLast;
    if ($('#setAutostart')) $('#setAutostart').checked = s.autostart !== false;
    if ($('#setMinimizeTray')) $('#setMinimizeTray').checked = s.minimizeToTray !== false;
    if ($('#setMotivation')) $('#setMotivation').checked = s.motivationEnabled !== false;
    $$('#setTheme button').forEach(b => b.classList.toggle('on', b.dataset.v === s.theme));
    $$('#setBg button').forEach(b => b.classList.toggle('on', b.dataset.v === s.readerBg));
    $('#view-shelf').classList.toggle('list', s.view === 'list');
    const viewIcon = $('#viewToggleIcon');
    if (viewIcon) viewIcon.setAttribute('href', s.view === 'list' ? '#i-list' : '#i-grid');
    // 翻译设置
    if ($('#setTranslateEnabled')) {
      $('#setTranslateEnabled').checked = !!s.translateEnabled;
      $('#setApiBase').value = s.translateApiBase || '';
      $('#setApiKey').value = s.translateApiKey || '';
      $('#setModel').value = s.translateModel || '';
      $('#setTargetLang').value = s.translateTargetLang || '';
      const lim = s.translateCacheLimit || 500;
      $('#setCacheLimit').value = lim; $('#setCacheLimitVal').textContent = lim;
      try { const st = Store.translateCacheStats(); $('#setCacheStats').textContent = st.count + ' 条 / ' + Math.round(st.bytes / 1024) + ' KB'; } catch (e) {}
    }
    // 语音朗读设置同步
    try { if (window.TTSUI) window.TTSUI.syncFromSettings(); } catch (e) { /* ignore */ }
    // RSS 自动刷新设置回填
    if ($('#setRssRefreshMode')) {
      $$('#setRssRefreshMode button').forEach(b => b.classList.toggle('on', b.dataset.v === (s.rssRefreshMode || 'manual')));
      const hours = Number(s.rssRefreshHours) || 6;
      $('#setRssHours').value = hours; $('#setRssHoursVal').textContent = hours;
      $('#setRssTimes').value = Array.isArray(s.rssRefreshTimes) ? s.rssRefreshTimes.join(',') : (s.rssRefreshTimes || '');
      applyRssRefreshSummary();
    }
  }

  /** 根据当前模式显示/隐藏相关控件，并写模式说明与上次刷新时间 */
  function applyRssRefreshSummary() {
    if (!$('#setRssRefreshMode')) return;
    const s = Store.settings();
    const mode = s.rssRefreshMode || 'manual';
    const hoursRow = $('#rssRefreshHoursRow'), timesRow = $('#rssRefreshTimesRow');
    const timesHint = $('#rssRefreshTimesHint');
    if (hoursRow) hoursRow.hidden = (mode !== 'onopen');
    if (timesRow) timesRow.hidden = (mode !== 'scheduled');
    if (timesHint) timesHint.hidden = (mode !== 'scheduled');
    const hint = $('#rssRefreshHint');
    if (hint) hint.textContent = mode === 'onopen'
      ? '打开应用或进入 RSS 时，距上次刷新足够久就自动更新一次。'
      : (mode === 'scheduled'
        ? '每天到设定时间自动更新；错过的时间会在下次打开时补上。'
        : '只在点「刷新全部」时更新订阅。');
    const last = $('#rssRefreshLast');
    if (last) {
      const ms = Number(s.rssAutoLastAt) || 0;
      if (!ms) last.textContent = '尚未自动刷新过';
      else {
        const diffH = Math.floor((Date.now() - ms) / 3600000);
        last.textContent = diffH < 1 ? '几分钟前自动刷新过'
          : (diffH < 24 ? diffH + ' 小时前自动刷新过' : Math.floor(diffH / 24) + ' 天前自动刷新过');
      }
    }
  }

  /** WP8 标准 20 色强调色板：设置里选中的颜色即时生效并存进 settings.accent */
  function buildAccentPalette() {
    const box = $('#setAccent');
    if (box && !box.childElementCount) {
      WP8.forEach(c => {
        const b = el('button', 'accent-swatch');
        b.type = 'button';
        b.dataset.hex = c.hex;
        b.title = c.name + ' ' + c.hex;
        b.style.background = c.hex;
        b.onclick = () => { Store.setSetting('accent', c.hex); applySettings(); };
        box.appendChild(b);
      });
    }
  }

  /** 通用右键 / ⋯ 菜单 */
  function closeCtxMenu() {
    const m = $('#ctxMenu');
    if (m) { m.hidden = true; m.innerHTML = ''; }
  }
  function openCtxMenuAt(x, y, items) {
    const m = $('#ctxMenu');
    if (!m) return;
    m.innerHTML = '';
    items.forEach(it => {
      if (!it) return;
      if (it.sep) { m.appendChild(el('div', 'ctx-sep')); return; }
      if (it.head) { m.appendChild(el('div', 'ctx-head', it.head)); return; }
      const b = el('button', 'ctx-item' + (it.danger ? ' danger' : '') + (it.checked ? ' checked' : ''));
      b.type = 'button';
      b.dataset.act = it.act || '';
      b.innerHTML = '<span class="ctx-check">' + (it.checked ? '✓' : '') + '</span><span class="ctx-label">' +
        rssEsc(it.label) + '</span>' + (it.hint ? '<span class="ctx-hint">' + rssEsc(it.hint) + '</span>' : '');
      if (it.disabled) { b.disabled = true; b.classList.add('disabled'); }
      b.onclick = (ev) => {
        ev.stopPropagation();
        if (it.disabled) return;
        if (it.keepOpen) { it.run && it.run(ev); return; }
        closeCtxMenu();
        if (it.run) it.run(ev);
      };
      m.appendChild(b);
    });
    m.hidden = false;
    m.style.left = '0px'; m.style.top = '0px';
    const r = m.getBoundingClientRect();
    m.style.left = Math.max(8, Math.min(x, innerWidth - r.width - 8)) + 'px';
    m.style.top = Math.max(8, Math.min(y, innerHeight - r.height - 8)) + 'px';
  }
  function openCtxMenuOn(anchor, items) {
    if (!anchor) return;
    const r = anchor.getBoundingClientRect();
    openCtxMenuAt(r.right - 8, r.bottom + 4, items);
  }

  /** 就地改名：把输入框塞进列表行里，Enter/失焦保存，Esc 取消（不再用系统原生弹窗） */
  function startInlineRename(host, current, onCommit) {
    if (!host || host.querySelector('.inline-rename')) return;
    const inp = el('input', 'inline-rename');
    inp.type = 'text';
    inp.value = current || '';
    inp.maxLength = 40;
    host.classList.add('renaming');
    host.appendChild(inp);
    inp.focus(); inp.select();
    let done = false;
    const finish = (ok) => {
      if (done) return;
      done = true;
      const next = (inp.value || '').trim();
      inp.remove();
      host.classList.remove('renaming');
      if (ok && next && next !== current) onCommit(next);
    };
    inp.onclick = (e) => e.stopPropagation();
    inp.onmousedown = (e) => e.stopPropagation();
    inp.onkeydown = (e) => {
      e.stopPropagation();
      if (e.key === 'Enter') { e.preventDefault(); finish(true); }
      else if (e.key === 'Escape') { e.preventDefault(); finish(false); }
    };
    inp.onblur = () => finish(true);
  }

  function buildBgChips() {
    const box = $('#setBg');
    box.innerHTML = '';
    BG_INFO.forEach(([v, label, color]) => {
      const b = el('button', '', label);
      b.dataset.v = v;
      b.style.borderBottom = '3px solid ' + color;
      b.onclick = () => { Store.setSetting('readerBg', v); applySettings(); };
      box.appendChild(b);
    });
  }

  // ================================================================ 视图
  const PIVOT_VIEWS = ['shelf', 'rss', 'settings'];
  let pivotDragSuppressClick = false;

  function pivotAnimateIn(v, dir) {
    const node = $('#view-' + v);
    if (!node || !node.animate) return;
    try {
      node.animate(
        [{ transform: 'translateX(' + (dir > 0 ? 44 : -44) + 'px)', opacity: 0.35 },
         { transform: 'translateX(0)', opacity: 1 }],
        { duration: 280, easing: 'cubic-bezier(.12,.8,.2,1)' }
      );
    } catch (e) { /* ignore */ }
  }

  function switchView(v, navDir) {
    const prevView = view;
    if (prevView === v) return;
    // 离开阅读类视图时停止朗读，避免声音与界面不一致
    if (prevView && (prevView === 'reader' || prevView === 'rss')) {
      try { if (window.TTSUI) window.TTSUI.stopReadAloud(); } catch (e) { /* ignore */ }
    }
    // 劝学：离开阅读页结算本次会话；仅读书计时，切到 RSS/书架不算
    if (prevView === 'reader' && v !== 'reader') {
      try { if (window.Motivation) window.Motivation.sessionEnd(); } catch (e) {}
    }
    view = v;
    document.body.dataset.view = v;
    $$('.view').forEach(x => x.classList.toggle('active', x.id === 'view-' + v));
    // 书库是书架里的次级视图：顶栏高亮仍停在「书架」
    const navKey = v === 'discover' ? 'shelf' : v;
    $$('.nav-item').forEach(b => b.classList.toggle('active', b.dataset.view === navKey));
    if (v !== 'rss') closeRssManaging();
    if (v === 'settings') ReaderAPI.dataDir().then(d => { const n = $('#setDataDir'); if (n) n.textContent = d; });
    $('#readerActions').hidden = (v !== 'reader');
    if (v === 'shelf') renderShelf();
    if (v === 'discover') renderDiscoverSources();
    if (v === 'rss') { renderRss(); if (window.AutoRefresh) window.AutoRefresh.checkNow(); }
    if (v !== 'reader') ReaderAPI.setTitle('');
    // Pivot 页切换时做横向淡入（拖动切换时由手势自己给方向）
    const pi = PIVOT_VIEWS.indexOf(prevView), ni = PIVOT_VIEWS.indexOf(v);
    if (pi >= 0 && ni >= 0 && pi !== ni) {
      const dir = (typeof navDir === 'number' && navDir) ? navDir : (ni > pi ? 1 : -1);
      pivotAnimateIn(v, dir);
    }
  }

  // 桌面切页手势：鼠标/触控板拖动 + 侧滚轮（wheel deltaX）+ Shift+滚轮兜底 + 方向键在 onKeyDown 里
  let pivotWheelLock = 0;
  function initPivotNavigation() {
    const pivotDrag = { active: false, x: 0, y: 0, view: null, dx: 0 };

    function pivotEnabled() {
      return PIVOT_VIEWS.indexOf(view) >= 0 && $('#modalMask').hidden && !$('#dlgConfirm')?.offsetParent;
    }
    function dragAllowedTarget(t) {
      if (!t || !t.closest) return false;
      if (t.closest('input,textarea,select,option,button,a,label,[contenteditable="true"],.modal-mask,.dialog,[role="menu"],#ctxMenu')) return false;
      return !!t.closest('#topbar, .view.active');
    }

    document.addEventListener('pointerdown', (e) => {
      if (e.pointerType === 'mouse' && e.button !== 0) return;
      if (!pivotEnabled() || !dragAllowedTarget(e.target)) return;
      if (e.target.closest('#topbar') && e.target.closest('.top-right, .brand')) return;
      pivotDrag.active = false; pivotDrag.x = e.clientX; pivotDrag.y = e.clientY; pivotDrag.view = view; pivotDrag.dx = 0;
      pivotDrag.pointerId = e.pointerId; pivotDrag.ready = true;
    }, true);

    window.addEventListener('pointermove', (e) => {
      if (!pivotDrag.ready || e.pointerId !== pivotDrag.pointerId) return;
      const dx = e.clientX - pivotDrag.x, dy = e.clientY - pivotDrag.y;
      if (!pivotDrag.active) {
        if (Math.abs(dx) > 14 && Math.abs(dx) > Math.abs(dy) * 1.3) {
          if (!pivotEnabled() || pivotDrag.view !== view) { pivotDrag.ready = false; return; }
          pivotDrag.active = true;
          document.body.classList.add('pivot-dragging');
        } else if (Math.abs(dy) > 14) { pivotDrag.ready = false; return; }
        else return;
      }
      pivotDrag.dx = dx;
      const elNow = $('#view-' + view);
      if (elNow) { elNow.style.transform = 'translateX(' + (dx * 0.45) + 'px)'; elNow.style.opacity = String(Math.max(0.55, 1 - Math.abs(dx) / 800)); }
    }, { passive: true });

    function endPivotDrag(e) {
      if (!pivotDrag.ready || (e && e.pointerId !== pivotDrag.pointerId)) return;
      const wasActive = pivotDrag.active, dx = pivotDrag.dx, v0 = pivotDrag.view;
      pivotDrag.ready = false; pivotDrag.active = false;
      const elNow = $('#view-' + v0);
      if (elNow) { elNow.style.transform = ''; elNow.style.opacity = ''; }
      document.body.classList.remove('pivot-dragging');
      if (!wasActive) return;
      pivotDragSuppressClick = true;
      setTimeout(() => { pivotDragSuppressClick = false; }, 120);
      const idx = PIVOT_VIEWS.indexOf(v0);
      if (dx <= -70 && idx >= 0 && idx < PIVOT_VIEWS.length - 1) switchView(PIVOT_VIEWS[idx + 1], 1);
      else if (dx >= 70 && idx > 0) switchView(PIVOT_VIEWS[idx - 1], -1);
    }
    window.addEventListener('pointerup', endPivotDrag);
    window.addEventListener('pointercancel', endPivotDrag);

    document.addEventListener('click', (e) => {
      if (!pivotDragSuppressClick) return;
      pivotDragSuppressClick = false;
      e.stopPropagation(); e.preventDefault();
    }, true);

    // 鼠标侧滚轮（WM_MOUSEHWHEEL → wheel deltaX）/ 触控板横滑 / Shift+滚轮兜底
    window.addEventListener('wheel', (e) => {
      if (!pivotEnabled()) return;
      if (typing()) return;
      const t = e.target;
      if (t && t.closest && t.closest('input,textarea,select,[contenteditable="true"]')) return;
      const dx = e.deltaX || 0, dy = e.deltaY || 0;
      const side = Math.abs(dx) > Math.abs(dy) && Math.abs(dx) > 8;
      const shift = e.shiftKey && !side && Math.abs(dy) > 8;
      if (!side && !shift) return;
      e.preventDefault();
      const now = Date.now();
      if (now < pivotWheelLock) return;
      pivotWheelLock = now + 420;
      const dir = (side ? dx : dy) > 0 ? 1 : -1;
      const idx = PIVOT_VIEWS.indexOf(view);
      const ni = idx + dir;
      if (ni >= 0 && ni < PIVOT_VIEWS.length) switchView(PIVOT_VIEWS[ni], dir);
    }, { passive: false });
  }

  // ================================================================ 书架
  const SHELF_EMPTY_TITLE = '书架还是空的';
  const SHELF_EMPTY_TEXT = '把 EPUB / PDF / TXT / MD 文件拖进窗口，或点书架上方的「导入书籍」。<br>也可以去「书库」搜索并下载公共领域书籍。';

  /** 合集色块 / 封面缩略图 */
  function colSwatch(c, cls) {
    const sw = el('span', 'col-swatch' + (cls ? ' ' + cls : ''));
    if (c && c.cover) {
      const img = el('img'); img.src = c.cover; img.alt = ''; sw.appendChild(img);
    } else {
      sw.style.background = (c && c.color) || 'var(--accent)';
    }
    return sw;
  }

  /** 第一本在读书或最近读过的书（用于拼贴/继续阅读） */
  function lastReadBook() {
    const id = Store.data.lastBookId;
    const b = id ? Store.book(id) : null;
    if (b) return b;
    const list = Store.books().slice().sort((x, y) => (y.lastRead || 0) - (x.lastRead || 0));
    return list.find(x => (x.progress && x.progress.ratio) > 0) || list[0] || null;
  }
  function bookNoteOf(b) {
    const notes = (Store.data.notes || []).filter(n => n.bookId === b.id);
    if (!notes.length) return null;
    const last = notes.slice().sort((x, y) => (y.createdAt || 0) - (x.createdAt || 0))[0];
    return (last.quote || last.content || '').trim() || null;
  }
  const FORMAT_COLOR = { epub: '#0050EF', pdf: '#A0522D', txt: '#008A00', md: '#6A00FF' };
  function fmtColor(type) { return FORMAT_COLOR[String(type || '').toLowerCase()] || FORMAT_COLOR.epub; }
  const _genCoverMemo = new Map();
  /** 旧版 import 会把 generateCover 生成的渐变封面存进 cover；它不是真实封面，磁贴不能用它 */
  function isGeneratedCover(b) {
    if (!b || !b.cover) return true;
    const key = [b.id, b.title, b.author, b.type, String(b.cover).length].join('|');
    if (_genCoverMemo.has(key)) return _genCoverMemo.get(key);
    let gen = false;
    try { gen = (Parsers.generateCover(b.title, b.author, b.type || 'epub') === b.cover); } catch (e) { /* ignore */ }
    _genCoverMemo.set(key, gen);
    return gen;
  }
  /** 只有真实封面才返回图片地址；无封面 / 旧版生成封面返回空串，由磁贴层画纯色文字磁贴 */
  function bookCoverSrc(b) {
    return (b && b.cover && !isGeneratedCover(b)) ? b.cover : '';
  }

  /** 书单磁贴：2×2 封面拼贴 + 信息面；没有书的书单用色块 + 大数字 */
  function renderShelfCollections() {
    const box = $('#shelfCollections');
    if (!box) return;
    const cols = Store.collections(KIND_BOOKS);
    if (shelfCollectionId && !cols.some(c => c.id === shelfCollectionId)) shelfCollectionId = null;
    box.innerHTML = '';
    const head = el('div', 'shelf-block-head');
    head.appendChild(el('span', 'shelf-block-title', '我的书单'));
    const all = el('button', 'shelf-all-btn' + (shelfCollectionId ? '' : ' on'), '全部藏书 · ' + Store.data.books.length);
    all.type = 'button';
    all.onclick = () => { shelfCollectionId = null; renderShelf(); };
    head.appendChild(all);
    box.appendChild(head);

    cols.forEach((c, idx) => {
      const books = Store.booksInCollection(c.id);
      const active = shelfCollectionId === c.id;
      const tile = el('div', 'shelf-col live-tile' + (active ? ' active' : ''));
      tile.dataset.colId = c.id;
      tile.dataset.startDelay = String(4200 + idx * 1400);
      tile.dataset.delays = '9000,6000';
      tile.tabIndex = 0;
      tile.setAttribute('role', 'button');
      tile.title = c.note ? (c.name + ' · ' + c.note) : c.name;

      const faces = el('div', 'tile-faces');
      const coverFace = el('div', 'tile-face active booklist-face booklist-cover-face');
      if (books.length) {
        const mosaic = el('div', 'booklist-mosaic');
        for (let i = 0; i < 4; i++) {
          const cell = el('div', 'booklist-cell');
          if (books[i]) {
            const src = bookCoverSrc(books[i]);
            if (src) {
              const img = el('img');
              img.src = src; img.alt = '';
              cell.appendChild(img);
            } else {
              cell.classList.add('mosaic-nc');
              cell.style.background = fmtColor(books[i].type);
            }
          }
          mosaic.appendChild(cell);
        }
        coverFace.appendChild(mosaic);
      } else if (c.cover) {
        const img = el('img', 'booklist-cover');
        img.src = c.cover; img.alt = '';
        coverFace.appendChild(img);
      } else {
        coverFace.style.background = c.color || 'var(--accent)';
      }
      coverFace.appendChild(el('div', 'tile-shade'));
      coverFace.appendChild(el('div', 'tile-grad'));
      coverFace.appendChild(el('div', 'tile-label', '书单'));
      coverFace.appendChild(el('div', 'booklist-name', Parsers.escapeHtml(c.name) + ' · ' + books.length + ' 本'));
      const more = el('button', 'shelf-col-more tile-noflip', '⋯');
      more.type = 'button';
      more.title = '书单操作';
      more.onclick = (ev) => { ev.stopPropagation(); openBooklistMenu(c, more); };
      coverFace.appendChild(more);

      const statFace = el('div', 'tile-face booklist-face booklist-stat-face');
      statFace.style.background = c.color || 'var(--accent)';
      statFace.appendChild(el('div', 'tile-label', '书单'));
      statFace.appendChild(el('div', 'booklist-big', String(books.length)));
      statFace.appendChild(el('div', 'booklist-name', Parsers.escapeHtml(c.name)));
      if (c.note) statFace.appendChild(el('div', 'booklist-note', Parsers.escapeHtml(c.note)));
      const more2 = el('button', 'shelf-col-more tile-noflip', '⋯');
      more2.type = 'button';
      more2.title = '书单操作';
      more2.onclick = (ev) => { ev.stopPropagation(); openBooklistMenu(c, more2); };
      statFace.appendChild(more2);

      faces.appendChild(coverFace);
      faces.appendChild(statFace);
      tile.appendChild(faces);
      tile.onclick = () => {
        shelfCollectionId = active ? null : c.id;
        renderShelf();
      };
      tile.oncontextmenu = (e) => { e.preventDefault(); openBooklistMenu(c, tile); };
      box.appendChild(tile);
    });

    const add = el('button', 'shelf-col-add');
    add.type = 'button';
    add.innerHTML = '<svg class="ico"><use href="#i-plus"/></svg><span class="lbl">新建书单</span>';
    add.onclick = () => openCollectionDialog(KIND_BOOKS, null);
    box.appendChild(add);
  }

  function openBooklistMenu(c, anchor) {
    const list = Store.collections(KIND_BOOKS);
    const idx = list.findIndex(x => x.id === c.id);
    openCtxMenuOn(anchor, [
      { label: '编辑资料（封面 / 简介）', act: 'col-edit', run: () => openCollectionDialog(KIND_BOOKS, c.id) },
      { label: '重命名', act: 'col-rename', run: () => startCollectionRename(c.id, KIND_BOOKS) },
      { sep: true },
      { label: '上移', act: 'col-up', disabled: idx <= 0, run: () => { Store.moveCollection(c.id, -1); renderShelf(); } },
      { label: '下移', act: 'col-down', disabled: idx < 0 || idx >= list.length - 1, run: () => { Store.moveCollection(c.id, 1); renderShelf(); } },
      { sep: true },
      {
        label: '删除书单', act: 'col-del', danger: true, run: () => confirmDo('删除书单',
          '删除「' + c.name + '」？书单里的书不会被删除，只是不再属于这个书单。', () => {
            Store.removeCollection(c.id);
            if (shelfCollectionId === c.id) shelfCollectionId = null;
            renderShelf(); toast('已删除书单');
          })
      }
    ]);
  }

  /** 就地重命名合集：找到侧栏/书单栏里对应的行，把输入框叠上去 */
  function startCollectionRename(cid, kind) {
    const c = Store.collection(cid);
    if (!c) return;
    const sel = kind === KIND_BOOKS
      ? '.shelf-col[data-col-id="' + cid + '"]'
      : '.rss-cat-row[data-col-id="' + cid + '"]';
    const host = document.querySelector(sel);
    if (!host) { openCollectionDialog(kind, cid); return; }
    startInlineRename(host, c.name, (next) => {
      if (!Store.renameCollection(cid, next)) toast('改名失败：名称为空或与已有' + (kind === KIND_BOOKS ? '书单' : '分类') + '重复');
      refreshAll();
    });
  }

  function renderShelf() {
    const q = ($('#shelfSearch').value || '').trim().toLowerCase();
    const cols = Store.collections(KIND_BOOKS);
    if (shelfCollectionId && !cols.some(c => c.id === shelfCollectionId)) shelfCollectionId = null;
    const activeCol = shelfCollectionId ? Store.collection(shelfCollectionId) : null;
    const pool = activeCol ? Store.booksInCollection(activeCol.id) : Store.books();
    const books = pool.filter(b =>
      !q || (b.title || '').toLowerCase().includes(q) || (b.author || '').toLowerCase().includes(q));
    const grid = $('#shelfGrid');
    grid.innerHTML = '';
    renderShelfCollections();
    renderContinueCard();
    const info = $('#shelfCollectionInfo');
    if (info) {
      if (activeCol) {
        info.hidden = false;
        info.innerHTML = '';
        info.appendChild(colSwatch(activeCol, 'lg'));
        const txt = el('div', 'shelf-col-info-text');
        txt.appendChild(el('div', 'shelf-col-info-name', Parsers.escapeHtml(activeCol.name)));
        txt.appendChild(el('div', 'shelf-col-info-note', activeCol.note ? Parsers.escapeHtml(activeCol.note) : '这个书单还没有简介'));
        info.appendChild(txt);
        const edit = el('button', 'btn ghost', '编辑资料');
        edit.onclick = () => openCollectionDialog(KIND_BOOKS, activeCol.id);
        info.appendChild(edit);
      } else info.hidden = true;
    }
    const empty = $('#shelfEmpty');
    const emptyH2 = empty.querySelector('h2'), emptyP = empty.querySelector('p');
    if (activeCol) {
      emptyH2.textContent = '「' + activeCol.name + '」里还没有书';
      emptyP.innerHTML = '在书架里右键任意一本书，选择「加入书单」，就能把书放进这个书单。<br>一本书可以同时出现在多个书单里。';
    } else {
      emptyH2.textContent = SHELF_EMPTY_TITLE;
      emptyP.innerHTML = SHELF_EMPTY_TEXT;
    }
    empty.hidden = books.length > 0 || (activeCol ? pool.length > 0 : Store.data.books.length > 0);
    $('#shelfStats').textContent = activeCol
      ? '书单「' + activeCol.name + '」· ' + pool.length + ' 本' + (q ? ' · 匹配 ' + books.length + ' 本' : '')
      : '共 ' + Store.data.books.length + ' 本' + (q ? ' · 匹配 ' + books.length + ' 本' : '') + ' · 最近阅读优先';
    books.forEach((b, idx) => {
      const ratio = Math.max(0, Math.min(1, (b.progress && b.progress.ratio) || 0));
      const coverSrc = bookCoverSrc(b);
      const card = el('div', 'book-card' + (ratio > 0 ? ' live-tile' : ''));
      card.dataset.startDelay = String(5200 + idx * 1100);
      card.dataset.delays = '12000,7000';
      const faces = el('div', 'tile-faces');
      const coverFace = el('div', 'tile-face active book-face book-face-cover' + (coverSrc ? '' : ' book-face-nocover'));
      if (coverSrc) {
        const img = el('img', 'bf-img');
        img.src = coverSrc; img.alt = b.title || '';
        coverFace.appendChild(img);
        coverFace.appendChild(el('div', 'tile-shade'));
        coverFace.appendChild(el('div', 'tile-grad'));
      } else {
        coverFace.style.background = fmtColor(b.type);
      }
      coverFace.appendChild(el('span', 'badge', String(b.type || '').toUpperCase()));
      coverFace.appendChild(el('div', 'book-title', Parsers.escapeHtml(b.title)));
      coverFace.appendChild(el('div', 'book-progress',
        (b.author ? Parsers.escapeHtml(b.author) + ' · ' : '') + (ratio > 0 ? '已读 ' + Math.round(ratio * 100) + '%' : '未开始')));
      faces.appendChild(coverFace);
      if (ratio > 0) {
        const pFace = el('div', 'tile-face book-face book-face-progress');
        pFace.style.background = 'var(--accent)';
        pFace.appendChild(el('div', 'tile-label', '阅读进度'));
        pFace.appendChild(el('div', 'bf-big', Math.round(ratio * 100) + '%'));
        pFace.appendChild(el('div', 'bf-title', Parsers.escapeHtml(b.title)));
        const notesN = (Store.data.notes || []).filter(n => n.bookId === b.id).length;
        pFace.appendChild(el('div', 'bf-meta', Parsers.escapeHtml(b.author || '未知作者') + ' · ' + notesN + ' 条笔记'));
        faces.appendChild(pFace);
      }
      card.appendChild(faces);
      card.onclick = () => openBook(b.id);
      card.oncontextmenu = (e) => {
        e.preventDefault();
        showCardMenu(e, b);
      };
      grid.appendChild(card);
    });
    // 新渲染的磁贴注册进 Flip 引擎（只对含多面的磁贴生效）
    LiveTiles.scan(grid);
  }

  /** 首屏「继续阅读」：WP10 Flip 磁贴（封面 → 进度 → 摘录/笔记），点击直接回到上次的句子 */
  function renderContinueCard() {
    const card = $('#continueCard');
    if (!card) return;
    const label = $('#shelfSectionLabel');
    if (shelfCollectionId) {
      card.hidden = true;
      if (label) label.textContent = '书单里的书';
      return;
    }
    const b = lastReadBook();
    if (label) label.textContent = b ? '全部藏书' : '书架';
    if (!b) { card.hidden = true; return; }
    card.hidden = false;
    const ratio = Math.max(0, Math.min(1, (b.progress && b.progress.ratio) || 0));
    const notes = (Store.data.notes || []).filter(n => n.bookId === b.id);
    const quote = bookNoteOf(b);
    const coverSrc = bookCoverSrc(b);
    card.className = 'live-tile continue-card';
    card.dataset.startDelay = '2500';
    card.dataset.delays = '10000,5000,5000';
    card.tabIndex = 0;
    card.setAttribute('role', 'button');
    card.setAttribute('aria-label', '继续阅读《' + (b.title || '') + '》');
    card.innerHTML =
      '<div class="tile-faces">' +
        '<div class="tile-face active continue-face continue-cover-face' + (coverSrc ? '' : ' continue-nocover') + '"' +
          (coverSrc ? '' : ' style="background:' + fmtColor(b.type) + '"') + '>' +
          (coverSrc ? '<img class="continue-bg" alt="" data-cover="1">' : '') +
          (coverSrc ? '<div class="tile-shade"></div><div class="tile-grad"></div>' : '') +
          '<div class="tile-label">继续阅读</div>' +
          '<div class="continue-title">' + Parsers.escapeHtml(b.title) + '</div>' +
          '<div class="continue-sub">' + Parsers.escapeHtml(b.author || '未知作者') +
            ' · 已读 ' + Math.round(ratio * 100) + '%</div>' +
        '</div>' +
        '<div class="tile-face continue-face continue-progress-face">' +
          '<div class="tile-label">阅读进度</div>' +
          '<div class="continue-percent">' + Math.round(ratio * 100) + '%</div>' +
          '<div class="continue-sub">' + (b.lastRead ? '上次阅读 ' + fmtTime(b.lastRead) : '还没开始读') + ' · ' + notes.length + ' 条笔记</div>' +
          '<div class="continue-small">' + (Store.data.bookmarks || []).filter(x => x.bookId === b.id).length + ' 个书签 · 连续阅读 12 天</div>' +
        '</div>' +
        '<div class="tile-face continue-face continue-note-face">' +
          '<div class="tile-label">' + (quote ? '摘录' : '开始阅读') + '</div>' +
          '<div class="continue-quote">' + (quote
            ? '「' + Parsers.escapeHtml(quote.slice(0, 70)) + (quote.length > 70 ? '…' : '') + '」'
            : '「' + Parsers.escapeHtml((b.title || '') + '」还没写下笔记。读到哪里，想法就记在哪里。')) + '</div>' +
          '<div class="continue-small">— ' + Parsers.escapeHtml(b.title) + '</div>' +
        '</div>' +
      '</div>';
    const img = card.querySelector('[data-cover]');
    if (img) img.src = coverSrc;
    card.onclick = () => openBook(b.id);
    card.onkeydown = (e) => { if (e.key === 'Enter' || e.key === ' ') { e.preventDefault(); openBook(b.id); } };
    LiveTiles.scan(card.parentNode || document);
  }

  // ================================================================ 勋章
  const TRACK_LABEL = { time: '阅读时长', books: '读完本数', pages: '读完页数' };
  function fmtBadgeThreshold(b) {
    if (b.track === 'time') {
      const h = b.threshold / 3600000;
      return h >= 1000 ? '累计读书 1000 小时' : '累计读书 ' + h + ' 小时';
    }
    return b.desc;
  }
  function openBadges() {
    if (!window.Motivation) return;
    const d = window.Motivation.data || window.Motivation.load();
    const seen = Array.isArray(d.seenBadges) ? d.seenBadges : [];
    const unlocked = window.Motivation.BADGES.filter(b => seen.indexOf(b.id) >= 0).length;
    $('#badgeSummary').textContent = '已解锁 ' + unlocked + ' / ' + window.Motivation.BADGES.length +
      ' · 累计阅读 ' + Math.round((d.totalReadMs || 0) / 3600000) + ' 小时 · 读完 ' +
      (d.finishedBooks || 0) + ' 本 / ' + (d.finishedPages || 0) + ' 页';
    const grid = $('#badgeGrid');
    if (!grid) return;
    grid.innerHTML = '';
    ['time', 'books', 'pages'].forEach(track => {
      const head = el('div', 'badge-track-title', TRACK_LABEL[track]);
      grid.appendChild(head);
      const row = el('div', 'badge-row');
      window.Motivation.BADGES.filter(b => b.track === track).forEach(b => {
        const got = seen.indexOf(b.id) >= 0;
        const cell = el('div', 'badge-cell' + (got ? ' got' : ' locked'));
        cell.appendChild(el('div', 'badge-medal', got ? '★' : '☆'));
        cell.appendChild(el('div', 'badge-name', b.name));
        cell.appendChild(el('div', 'badge-cond', got ? b.desc : fmtBadgeThreshold(b)));
        row.appendChild(cell);
      });
      grid.appendChild(row);
    });
    openDlg('dlgBadges');
  }

  function showCardMenu(e, b) {
    openCtxMenuAt(e.clientX, e.clientY, [
      { label: '打开', act: 'book-open', run: () => openBook(b.id) },
      { label: '加入书单…', act: 'book-add-col', run: () => openBooklistPick(b.id) },
      { label: '重命名…', act: 'book-rename', run: () => renameBook(b) },
      { sep: true },
      {
        label: '从书架移除', act: 'book-remove', danger: true, run: async () => {
          const ok = await askConfirm('移除书籍', '确定从书架移除《' + b.title + '》？文件与书签、笔记会一并删除。');
          if (!ok) return;
          await ReaderAPI.deleteBookFile(b.id, b.ext);
          await ReaderAPI.deleteCover(b.id);
          Store.removeBook(b.id);
          renderShelf(); toast('已移除');
        }
      }
    ]);
  }

  function renameBook(b) {
    const inp = $('#renameBookInput');
    inp.value = b.title || '';
    $('#dlgRenameBook').dataset.bookId = b.id;
    openDlg('dlgRenameBook');
  }

  // ---------------------------------------------------------------- 书单（books 合集）
  function openBooklistPick(bookId) {
    const b = Store.book(bookId);
    if (!b) return;
    booklistPickBookId = bookId;
    $('#booklistPickTitle').textContent = '加入书单 · 《' + (b.title || '') + '》';
    $('#booklistPickNew').value = '';
    renderBooklistPick();
    openDlg('dlgBooklistPick');
  }
  function renderBooklistPick() {
    const box = $('#booklistPickList');
    if (!box) return;
    box.innerHTML = '';
    const cols = Store.collections(KIND_BOOKS);
    const linked = new Set(Store.bookCollectionIds(booklistPickBookId));
    if (!cols.length) box.appendChild(el('div', 'hint-text', '还没有书单，在下面新建一个。'));
    cols.forEach(c => {
      const row = el('label', 'check-row' + (linked.has(c.id) ? ' on' : ''));
      const cb = el('input'); cb.type = 'checkbox'; cb.checked = linked.has(c.id);
      cb.onchange = () => {
        const cur = Store.bookCollectionIds(booklistPickBookId);
        if (cb.checked) { if (cur.indexOf(c.id) < 0) cur.push(c.id); }
        else { const i = cur.indexOf(c.id); if (i >= 0) cur.splice(i, 1); }
        Store.setBookCollections(booklistPickBookId, cur);
        renderBooklistPick(); renderShelf();
        toast(cb.checked ? '已加入「' + c.name + '」' : '已移出「' + c.name + '」');
      };
      row.appendChild(cb);
      row.appendChild(colSwatch(c, 'sm'));
      row.appendChild(el('span', 'check-row-name', Parsers.escapeHtml(c.name)));
      box.appendChild(row);
    });
    renderShelf();
  }
  function addBooklistFromPick() {
    if (!booklistPickBookId) return;
    const name = ($('#booklistPickNew').value || '').trim();
    if (!name) { toast('请输入书单名称'); return; }
    const c = Store.addCollection(KIND_BOOKS, { name });
    if (!c) { toast('新建失败：名称为空或与已有书单重复'); return; }
    const cur = Store.bookCollectionIds(booklistPickBookId);
    if (cur.indexOf(c.id) < 0) cur.push(c.id);
    Store.setBookCollections(booklistPickBookId, cur);
    $('#booklistPickNew').value = '';
    renderBooklistPick();
    toast('已新建书单「' + c.name + '」并加入');
  }

  // ---------------------------------------------------------------- 合集编辑（封面 / 简介 / 色块）
  function readCoverFile(file) {
    return new Promise((resolve, reject) => {
      const fr = new FileReader();
      fr.onerror = () => reject(new Error('读取失败'));
      fr.onload = () => {
        const img = new Image();
        img.onload = () => {
          const max = 480;
          const scale = Math.min(1, max / Math.max(img.width || 1, img.height || 1));
          const w = Math.max(1, Math.round((img.width || 1) * scale));
          const h = Math.max(1, Math.round((img.height || 1) * scale));
          const cv = document.createElement('canvas'); cv.width = w; cv.height = h;
          cv.getContext('2d').drawImage(img, 0, 0, w, h);
          try { resolve(cv.toDataURL('image/jpeg', 0.82)); } catch (e) { resolve(fr.result); }
        };
        img.onerror = () => resolve(fr.result);
        img.src = fr.result;
      };
      fr.readAsDataURL(file);
    });
  }
  function openCollectionDialog(kind, id) {
    collectionEdit = { kind, id: id || null };
    const c = id ? Store.collection(id) : null;
    const isBooks = kind === KIND_BOOKS;
    $('#dlgCollectionTitle').textContent = c
      ? (isBooks ? '编辑书单' : '编辑分类')
      : (isBooks ? '新建书单' : '新建分类');
    $('#colName').value = c ? c.name : '';
    $('#colNote').value = c ? (c.note || '') : '';
    collectionDraftCover = c ? (c.cover || '') : '';
    buildColPalette(c ? c.color : '');
    renderColCoverPreview();
    openDlg('dlgCollection');
  }
  function buildColPalette(selected) {
    collectionDraftColor = selected || '';
    const box = $('#colPalette');
    if (!box) return;
    box.innerHTML = '';
    WP8.forEach(cl => {
      const b = el('button', 'accent-swatch' + ((collectionDraftColor || '').toUpperCase() === cl.hex.toUpperCase() ? ' on' : ''));
      b.type = 'button'; b.title = cl.name + ' ' + cl.hex; b.style.background = cl.hex;
      b.onclick = () => { collectionDraftColor = cl.hex; buildColPalette(cl.hex); renderColCoverPreview(); };
      box.appendChild(b);
    });
  }
  function renderColCoverPreview() {
    const box = $('#colCoverPreview');
    if (!box) return;
    box.innerHTML = '';
    box.style.background = '';
    if (collectionDraftCover) {
      const img = el('img'); img.src = collectionDraftCover; img.alt = '';
      box.appendChild(img);
      box.classList.add('has-img');
    } else {
      box.classList.remove('has-img');
      const c = collectionEdit && collectionEdit.id ? Store.collection(collectionEdit.id) : null;
      box.style.background = collectionDraftColor || (c && c.color) || 'var(--accent)';
    }
  }
  function saveCollectionDialog() {
    if (!collectionEdit) return;
    const kind = collectionEdit.kind, id = collectionEdit.id;
    const name = ($('#colName').value || '').trim();
    if (!name) { toast('请输入名称'); return; }
    if (name === '未分类') { toast('「未分类」是保留名称'); return; }
    const patch = {
      name,
      note: ($('#colNote').value || '').trim(),
      cover: collectionDraftCover,
      color: collectionDraftColor || undefined
    };
    const linkFeed = pendingLinkFeedId;
    pendingLinkFeedId = null;
    if (id) {
      if (!Store.updateCollection(id, patch)) { toast('保存失败：名称为空或与其他名称重复'); return; }
      if (linkFeed) addFeedToCollection(linkFeed, id);
      closeDlg(); refreshAll(); toast('已保存');
    } else {
      const c = Store.addCollection(kind, patch);
      if (!c) { toast('新建失败：名称为空或与已有名称重复'); return; }
      if (linkFeed) addFeedToCollection(linkFeed, c.id);
      closeDlg(); refreshAll();
      toast((kind === KIND_BOOKS ? '已新建书单「' : '已新建分类「') + c.name + '」');
    }
  }
  function addFeedToCollection(feedId, cid) {
    const cur = Store.feedCollectionIds(feedId);
    if (cur.indexOf(cid) < 0) cur.push(cid);
    Store.setFeedCollections(feedId, cur);
  }
  function refreshAll() {
    renderShelf();
    if (view === 'rss') renderRss();
  }

  // ================================================================ 导入
  async function importBooks() {
    let files;
    try { files = await ReaderAPI.pickFiles(); } catch (e) { toast('导入失败：' + e.message); return; }
    if (!files || !files.length) return;
    await importFiles(files);
  }

  async function importFiles(files) {
    let ok = 0, fail = 0;
    for (const f of files) {
      const type = Parsers.typeOf(f.name);
      if (!type) { fail++; continue; }
      busy(true, '正在解析 ' + f.name + ' …');
      try {
        const parsed = await Parsers.parse(f.buffer, f.name);
        const id = 'b' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
        const ext = Parsers.extOf(type);
        await ReaderAPI.saveBook(id, ext, f.buffer);
        // 没有真实内嵌封面就留空：磁贴会画纯色文字磁贴，不再生成带标题的假封面（避免叠字）
        const cover = parsed.cover || '';
        if (cover) await ReaderAPI.saveCover(id, cover);
        Store.addBook({
          id, title: parsed.title, author: parsed.author, type, ext,
          fileName: f.name, size: f.size || f.buffer.byteLength, cover
        });
        Parsers.release(parsed);
        ok++;
      } catch (e) {
        console.error('导入失败', f.name, e);
        fail++;
      }
    }
    busy(false);
    renderShelf();
    toast('导入完成：成功 ' + ok + (fail ? '，失败 ' + fail : '') + ' 本');
  }

  // ================================================================ 打开书 / 连续流
  async function openBook(id, jump) {
    const b = Store.book(id);
    if (!b) { toast('书籍不存在'); return; }
    busy(true, '正在打开《' + b.title + '》…');
    try {
      if (cur) releaseCurrent();
      const buffer = await ReaderAPI.readBook(b.id, b.ext);
      const parsed = await Parsers.parse(buffer, b.fileName || (b.title + '.' + b.ext));
      cur = { book: b, parsed, chapterEls: [], pdf: null, observer: null };
      Store.data.lastBookId = b.id;
      Store.updateBook(b.id, { lastRead: Date.now() });
      ReaderAPI.setTitle(b.title);
      $('#readerBookTitle').textContent = b.title;
      switchView('reader');
      renderToc(parsed.toc);
      if (parsed.type === 'pdf') await renderPdf(parsed);
      else renderText(parsed);
      renderPanel();
      applySettings();
      await new Promise(r => setTimeout(r, 60));
      const p = b.progress || {};
      if (jump && jump.scrollTop != null) scrollToTop(jump.scrollTop, false);
      else if (p.scrollTop) scrollToTop(p.scrollTop, false);
      else if (p.ratio) scrollToRatio(p.ratio, false);
      updateProgressUI();
      busy(false);
      $('#readerScroll').focus();
      // 劝学：本次读书会话开始（RSS 不接入此处）
      try { if (window.Motivation) window.Motivation.sessionStart(); } catch (e) {}
    } catch (e) {
      console.error(e);
      busy(false);
      toast('打开失败：' + e.message);
    }
  }

  function releaseCurrent() {
    // 劝学：离开阅读页先结算会话（满 1 分钟才计入）
    try { if (window.Motivation) window.Motivation.sessionEnd(); } catch (e) {}
    if (!cur) return;
    if (cur.observer) { cur.observer.disconnect(); cur.observer = null; }
    Parsers.release(cur.parsed);
    cur = null;
  }

  function applyHighlights(section, ci) {
    const list = (Store.data.highlights || []).filter(h => h.bookId === cur.book.id && h.chapterIndex === ci);
    if (!list.length) return;
    const walker = document.createTreeWalker(section, NodeFilter.SHOW_TEXT);
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    nodes.forEach(node => {
      let text = node.nodeValue;
      let changed = false;
      list.forEach(h => {
        if (h.text && text.includes(h.text)) {
          const safe = Parsers.escapeHtml(h.text);
          // 用 DOM 方式替换，避免破坏 HTML
          changed = true;
        }
      });
      if (changed) {
        // 简化：整节点按第一个命中切分
        const h = list.find(x => x.text && node.nodeValue.includes(x.text));
        const t = node.nodeValue, idx = t.indexOf(h.text);
        if (idx < 0) return;
        const frag = document.createDocumentFragment();
        frag.appendChild(document.createTextNode(t.slice(0, idx)));
        const m = el('span', 'reader-highlight', Parsers.escapeHtml(h.text));
        frag.appendChild(m);
        frag.appendChild(document.createTextNode(t.slice(idx + h.text.length)));
        node.parentNode.replaceChild(frag, node);
      }
    });
  }

  function renderText(parsed) {
    const box = $('#readerContent');
    box.innerHTML = '';
    box.style.maxWidth = '';
    parsed.chapters.forEach((ch, i) => {
      if (i > 0) {
        const div = el('div', 'chapter-divider', Parsers.escapeHtml(ch.title));
        box.appendChild(div);
      }
      const sec = el('section', 'chapter');
      sec.dataset.ci = String(i);
      sec.innerHTML = ch.html || '';
      box.appendChild(sec);
      cur.chapterEls.push({ ci: i, el: sec });
      applyHighlights(sec, i);
    });
    $('#readerEnd').hidden = false;
    $('#pageLabel').textContent = parsed.chapters.length > 1 ? '共 ' + parsed.chapters.length + ' 节' : '';
    bindContentEvents(box);
  }

  function bindContentEvents(box) {
    box.querySelectorAll('[data-external]').forEach(a => {
      a.onclick = () => ReaderAPI.openExternal(a.getAttribute('data-external'));
    });
    box.querySelectorAll('[data-anchor]').forEach(a => {
      a.onclick = () => {
        const t = box.querySelector('#' + CSS.escape(a.getAttribute('data-anchor')));
        if (t) scrollToTop(t.getBoundingClientRect().top - box.parentElement.getBoundingClientRect().top + $('#readerScroll').scrollTop - 16, true);
      };
    });
    box.querySelectorAll('img[data-missing]').forEach(img => {
      const span = el('span', 'empty', '［图片：' + (img.getAttribute('data-missing') || '未找到') + '］');
      img.replaceWith(span);
    });
  }

  // ================================================================ PDF
  async function renderPdf(parsed) {
    const box = $('#readerContent');
    box.innerHTML = '';
    box.style.maxWidth = 'min(100%, ' + (Store.settings().pageWidth + 60) + 'px)';
    const { doc, pageCount } = parsed.pdf;
    cur.pdf = { doc, pageCount, els: [] };
    $('#readerEnd').hidden = true;
    $('#pageLabel').textContent = '共 ' + pageCount + ' 页';

    // 先按第一页尺寸给所有页一个稳定的占位高度，避免懒渲染时滚动条/页码跳动
    let placeholderW = 700, placeholderH = 990;
    try {
      const first = await doc.getPage(1);
      const avail = Math.min($('#readerScroll').clientWidth - 60, Store.settings().pageWidth);
      const vp0 = first.getViewport({ scale: 1 });
      const scale = Math.max(0.5, Math.min(2.2, avail / vp0.width));
      const vp = first.getViewport({ scale: Math.round(scale * 100) / 100 });
      placeholderW = Math.floor(vp.width);
      placeholderH = Math.floor(vp.height);
    } catch (e) { /* 用默认值 */ }

    for (let i = 0; i < pageCount; i++) {
      const wrap = el('div', 'pdf-page-wrap');
      wrap.dataset.page = String(i);
      const canvas = el('canvas');
      canvas.width = placeholderW;
      canvas.height = placeholderH;
      canvas.style.width = placeholderW + 'px';
      canvas.style.height = placeholderH + 'px';
      wrap.appendChild(canvas);
      const num = el('div', 'pdf-page-num', (i + 1) + ' / ' + pageCount);
      wrap.appendChild(num);
      box.appendChild(wrap);
      cur.pdf.els.push({ page: i, wrap, canvas, rendered: false });
    }
    // 懒渲染
    const io = new IntersectionObserver((entries) => {
      entries.forEach(en => {
        if (!en.isIntersecting) return;
        const i = parseInt(en.target.dataset.page, 10);
        renderPdfPage(i);
      });
    }, { root: $('#readerScroll'), rootMargin: '600px 0px' });
    cur.pdf.els.forEach(x => io.observe(x.wrap));
    cur.observer = io;
    renderPdfPage(0);
  }

  async function renderPdfPage(i) {
    if (!cur || !cur.pdf) return;
    const item = cur.pdf.els[i];
    if (!item || item.rendered || item.rendering) return;
    item.rendering = true;
    try {
      const page = await cur.pdf.doc.getPage(i + 1);
      const avail = Math.min($('#readerScroll').clientWidth - 60, Store.settings().pageWidth);
      const vp0 = page.getViewport({ scale: 1 });
      const scale = Math.max(0.5, Math.min(2.2, avail / vp0.width));
      const vp = page.getViewport({ scale: Math.round(scale * 100) / 100 });
      item.canvas.width = Math.floor(vp.width);
      item.canvas.height = Math.floor(vp.height);
      item.canvas.style.width = vp.width + 'px';
      item.canvas.style.height = vp.height + 'px';
      await page.render({ canvasContext: item.canvas.getContext('2d'), viewport: vp }).promise;
      item.rendered = true;
      item.wrap.dataset.h = String(Math.floor(vp.height));
    } catch (e) {
      console.warn('PDF 渲染失败', i, e);
    } finally {
      item.rendering = false;
    }
  }

  function pdfPageTop(page) {
    const sc = $('#readerScroll');
    // 用已渲染高度估算 + 未渲染页占位
    let top = 0;
    for (let i = 0; i < page && cur && cur.pdf; i++) {
      const it = cur.pdf.els[i];
      top += (it.canvas.height || 990) + 40;
    }
    return top;
  }

  // ================================================================ 目录
  function renderToc(toc) {
    const box = $('#tocList');
    box.innerHTML = '';
    $('#tocCount').textContent = '共 ' + toc.length + ' 项';
    toc.forEach((t, i) => {
      const b = el('button', 'toc-item', Parsers.escapeHtml(t.label));
      b.dataset.level = String(Math.min(4, t.level || 0));
      b.dataset.i = String(i);
      b.title = t.label;
      b.onclick = () => jumpToc(t);
      box.appendChild(b);
    });
  }
  function filterToc(q) {
    q = (q || '').trim().toLowerCase();
    $$('#tocList .toc-item').forEach(b => { b.hidden = !!q && !b.textContent.toLowerCase().includes(q); });
  }
  function jumpToc(t) {
    if (!cur) return;
    if (cur.parsed.type === 'pdf') {
      const page = (t.page || 0);
      scrollToTop(pdfPageTop(page) - 10, true);
      return;
    }
    const sec = cur.chapterEls.find(x => x.ci === t.chapterIndex);
    if (!sec) return;
    let top = offsetInScroll(sec.el);
    if (t.anchor) {
      const a = sec.el.querySelector('#' + CSS.escape(t.anchor)) || document.getElementById(t.anchor);
      if (a) top = offsetInScroll(a);
    }
    scrollToTop(top - 14, true);
  }

  // ================================================================ 滚动 / 进度
  function scroller() { return $('#readerScroll'); }
  function offsetInScroll(node) {
    const sc = scroller();
    return node.getBoundingClientRect().top - sc.getBoundingClientRect().top + sc.scrollTop;
  }
  function scrollToTop(top, smooth) {
    const sc = scroller();
    const max = Math.max(0, sc.scrollHeight - sc.clientHeight);
    sc.scrollTo({ top: Math.max(0, Math.min(top, max)), behavior: smooth && Store.settings().smoothScroll ? 'smooth' : 'auto' });
  }
  function scrollToRatio(ratio, smooth) {
    const sc = scroller();
    scrollToTop(ratio * Math.max(0, sc.scrollHeight - sc.clientHeight), smooth);
  }
  function pageStep(dir) {
    const sc = scroller();
    const h = sc.clientHeight * Store.settings().pageStep;
    scrollToTop(sc.scrollTop + h * dir, true);
  }
  function maxScroll() { const sc = scroller(); return Math.max(0, sc.scrollHeight - sc.clientHeight); }
  function currentRatio() { const m = maxScroll(); return m > 0 ? scroller().scrollTop / m : 0; }

  function currentChapterIndex() {
    if (!cur) return 0;
    if (cur.parsed.type === 'pdf') return 0;
    const sc = scroller(), top = sc.scrollTop + 80;
    let ci = 0;
    for (const x of cur.chapterEls) { if (offsetInScroll(x.el) <= top) ci = x.ci; else break; }
    return ci;
  }
  function currentChapterTitle() {
    if (!cur) return '—';
    if (cur.parsed.type === 'pdf') {
      const p = pdfCurrentPage();
      return '第 ' + (p + 1) + ' 页';
    }
    const ci = currentChapterIndex();
    return (cur.parsed.chapters[ci] || {}).title || '—';
  }
  function pdfCurrentPage() {
    if (!cur || !cur.pdf) return 0;
    const sc = scroller(), top = sc.scrollTop + 60;
    let p = 0;
    for (const x of cur.pdf.els) {
      if (offsetInScroll(x.wrap) <= top) p = x.page; else break;
    }
    return p;
  }

  function updateProgressUI() {
    if (!cur) return;
    const r = currentRatio();
    $('#progressBar').value = String(Math.round(r * 1000));
    $('#progressLabel').textContent = Math.round(r * 100) + '%';
    $('#chapterLabel').textContent = currentChapterTitle();
    if (cur.parsed.type === 'pdf') {
      $('#pageLabel').textContent = (pdfCurrentPage() + 1) + ' / ' + cur.pdf.pageCount;
    }
    // 目录高亮
    const ci = currentChapterIndex();
    $$('#tocList .toc-item').forEach(b => {
      const t = cur.parsed.toc[parseInt(b.dataset.i, 10)];
      b.classList.toggle('active', !!t && t.chapterIndex === ci && !t.anchor);
    });
  }

  function saveProgress() {
    if (!cur) return;
    const before = Math.max(0, Math.min(1, (cur.book.progress && cur.book.progress.ratio) || 0));
    const ratio = currentRatio();
    const p = {
      chapterIndex: currentChapterIndex(),
      blockIndex: 0,
      ratio: ratio,
      scrollTop: scroller().scrollTop,
      page: cur.parsed.type === 'pdf' ? pdfCurrentPage() : 0
    };
    Store.updateBook(cur.book.id, { progress: p, lastRead: Date.now() });
    cur.book.progress = p;
    // 劝学：首次读到 99.9% 记一次「读完」，页数 EPUB 按章节估算、PDF/TXT 用真实页码
    if (before < 0.999 && ratio >= 0.999 && window.Motivation) {
      try {
        const estPages = cur.parsed.type === 'pdf' ? (cur.pdf ? cur.pdf.pageCount : 0)
          : Math.max(1, (cur.parsed.chapters || []).length * 12);
        window.Motivation.noteBookFinished(estPages);
      } catch (e) {}
    }
  }

  function onScroll() {
    if (scrollRaf) return;
    scrollRaf = requestAnimationFrame(() => {
      scrollRaf = 0;
      updateProgressUI();
      const now = Date.now();
      if (now - lastScrollSave > 1200) { lastScrollSave = now; saveProgress(); }
    });
  }

  // ================================================================ 书签 / 笔记 / 侧栏
  function selectedText() {
    const s = window.getSelection();
    return s && !s.isCollapsed ? s.toString().trim().slice(0, 500) : '';
  }
  function currentExcerpt() {
    const t = selectedText();
    if (t) return t;
    if (!cur) return '';
    // 取视口顶部最近的段落
    const sc = scroller();
    const nodes = Array.from($('#readerContent').querySelectorAll('p, h1, h2, h3, li, blockquote'));
    for (const n of nodes) {
      const top = offsetInScroll(n);
      if (top >= sc.scrollTop - 30) return (n.textContent || '').trim().slice(0, 160);
    }
    return cur.parsed.title || '';
  }
  function addBookmark() {
    if (!cur) { toast('先打开一本书'); return; }
    const quote = currentExcerpt();
    const item = Store.addBookmark({
      bookId: cur.book.id, chapterIndex: currentChapterIndex(),
      ratio: currentRatio(), scrollTop: scroller().scrollTop,
      quote, label: currentChapterTitle()
    });
    toast(item ? '已添加书签' : '这个位置已有书签');
    renderPanel();
  }
  function openNoteEditor(edit) {
    if (!cur) { toast('先打开一本书'); return; }
    noteEditing = edit || null;
    $('#noteDlgTitle').textContent = edit ? '编辑笔记' : '写笔记';
    $('#noteQuote').value = edit ? (edit.quote || '') : currentExcerpt();
    $('#noteContent').value = edit ? (edit.content || '') : '';
    openDlg('dlgNote');
  }
  function saveNote() {
    const quote = $('#noteQuote').value.trim();
    const content = $('#noteContent').value.trim();
    if (!content) { toast('写点什么吧'); return; }
    if (noteEditing) {
      Store.updateNote(noteEditing.id, { quote, content });
      toast('笔记已更新');
    } else {
      Store.addNote({
        bookId: cur.book.id, chapterIndex: currentChapterIndex(),
        ratio: currentRatio(), scrollTop: scroller().scrollTop,
        label: currentChapterTitle(), quote, content
      });
      toast('笔记已保存');
    }
    noteEditing = null;
    closeDlg();
    renderPanel();
  }

  function renderPanel() {
    const list = $('#panelList');
    list.innerHTML = '';
    if (!cur) { list.appendChild(el('div', 'panel-empty', '打开一本书后，这里会显示书签与笔记')); return; }
    const items = panelTab === 'bookmarks' ? Store.bookmarks(cur.book.id) : Store.notes(cur.book.id);
    $$('.tab').forEach(t => t.classList.toggle('active', t.dataset.tab === panelTab));
    if (!items.length) {
      list.appendChild(el('div', 'panel-empty', panelTab === 'bookmarks'
        ? '还没有书签。<br>选中文字点「加书签」，或按 Ctrl+B。'
        : '还没有笔记。<br>选中文字点「写笔记」，或按 Ctrl+N。'));
      return;
    }
    items.forEach(it => {
      const d = el('div', 'panel-item');
      const top = el('div', 'pi-top');
      top.appendChild(el('span', '', (it.label || '') + ' · ' + Math.round((it.ratio || 0) * 100) + '%'));
      top.appendChild(el('span', '', fmtTime(it.createdAt)));
      d.appendChild(top);
      if (it.quote) d.appendChild(el('div', 'pi-quote', '「' + Parsers.escapeHtml(it.quote) + '」'));
      if (it.content) d.appendChild(el('div', 'pi-content', Parsers.escapeHtml(it.content)));
      const acts = el('div', 'pi-actions');
      const bGo = el('button', '', '跳转'); bGo.onclick = (e) => { e.stopPropagation(); jumpToMark(it); };
      const bEdit = el('button', '', panelTab === 'notes' ? '编辑' : '重命名');
      bEdit.onclick = (e) => {
        e.stopPropagation();
        if (panelTab === 'notes') openNoteEditor(it);
        else {
          const v = window.prompt('书签备注', it.label || '');
          if (v != null) { Store.updateBookmarkLabel(it.id, v); renderPanel(); }
        }
      };
      const bDel = el('button', '', '删除');
      bDel.onclick = async (e) => {
        e.stopPropagation();
        const ok = await askConfirm('删除', '确定删除这条' + (panelTab === 'notes' ? '笔记' : '书签') + '？');
        if (!ok) return;
        if (panelTab === 'notes') Store.removeNote(it.id); else Store.removeBookmark(it.id);
        renderPanel();
      };
      acts.appendChild(bGo); acts.appendChild(bEdit); acts.appendChild(bDel);
      d.appendChild(acts);
      d.onclick = () => jumpToMark(it);
      list.appendChild(d);
    });
  }

  async function jumpToMark(it) {
    if (!cur || cur.book.id !== it.bookId) { await openBook(it.bookId, it); return; }
    scrollToTop(it.scrollTop != null ? it.scrollTop : (it.ratio || 0) * maxScroll(), true);
    if (it.quote) flashQuote(it.quote);
  }
  function flashQuote(q) {
    const key = q.slice(0, 24);
    const walker = document.createTreeWalker($('#readerContent'), NodeFilter.SHOW_TEXT);
    const nodes = [];
    while (walker.nextNode()) nodes.push(walker.currentNode);
    for (const n of nodes) {
      if (!n.nodeValue || !n.nodeValue.includes(key)) continue;
      const span = el('mark', 'hit');
      try {
        const range = document.createRange();
        const idx = n.nodeValue.indexOf(key);
        range.setStart(n, idx); range.setEnd(n, Math.min(idx + key.length, n.nodeValue.length));
        range.surroundContents(span);
        setTimeout(() => { const p = span.parentNode; if (p) { p.replaceChild(document.createTextNode(span.textContent), span); p.normalize(); } }, 2600);
      } catch (e) { /* 跨节点，跳过 */ }
      break;
    }
  }

  async function exportNotes() {
    const lines = ['# 阅书 Reader — 书签与笔记导出', '', '导出时间：' + new Date().toLocaleString('zh-CN'), ''];
    Store.data.books.forEach(b => {
      const bm = Store.bookmarks(b.id), nt = Store.notes(b.id);
      if (!bm.length && !nt.length) return;
      lines.push('## 《' + b.title + '》', '');
      if (bm.length) {
        lines.push('### 书签', '');
        bm.forEach(x => lines.push('- **' + (x.label || '') + '**（' + Math.round((x.ratio || 0) * 100) + '%）' + (x.quote ? '：' + x.quote : '')));
        lines.push('');
      }
      if (nt.length) {
        lines.push('### 笔记', '');
        nt.forEach(x => {
          lines.push('> ' + (x.quote || ''), '', (x.content || '').replace(/\n/g, '\n'), '');
        });
      }
    });
    await ReaderAPI.saveAs('阅书-书签笔记.md', lines.join('\n'));
    toast('已导出');
  }

  // ================================================================ 全文搜索
  function chapterText(html) {
    const d = el('div', '', html);
    return (d.textContent || '').replace(/\s+/g, ' ');
  }
  function runSearch(q) {
    q = (q || '').trim();
    const box = $('#searchResults');
    box.innerHTML = '';
    if (!cur) { $('#searchStatus').textContent = '先打开一本书'; return; }
    if (!q) { $('#searchStatus').textContent = ''; return; }
    searchTerm = q;
    let total = 0;
    const frag = document.createDocumentFragment();
    cur.parsed.chapters.forEach((ch, ci) => {
      const text = chapterText(ch.html || '');
      const lower = text.toLowerCase(), needle = q.toLowerCase();
      let from = 0, hits = 0;
      while ((from = lower.indexOf(needle, from)) >= 0 && hits < 8) {
        const s = Math.max(0, from - 34), e = Math.min(text.length, from + q.length + 46);
        const hit = el('div', 'search-hit');
        hit.appendChild(el('div', 'sh-ch', ch.title + ' · 第 ' + (ci + 1) + ' 节'));
        hit.appendChild(el('div', 'sh-tx',
          Parsers.escapeHtml((s ? '…' : '') + text.slice(s, from)) + '<mark>' +
          Parsers.escapeHtml(text.slice(from, from + q.length)) + '</mark>' +
          Parsers.escapeHtml(text.slice(from + q.length, e) + (e < text.length ? '…' : ''))));
        hit.onclick = () => { closeDlg(); jumpToc({ chapterIndex: ci, anchor: '', label: ch.title }); flashQuote(q); };
        frag.appendChild(hit);
        total++; hits++;
        from += q.length;
      }
    });
    box.appendChild(frag);
    $('#searchStatus').textContent = total ? '找到 ' + total + ' 处（每节最多显示 8 处）' : '没有找到「' + q + '」';
  }

  // ================================================================ 跳转
  function goto() {
    if (!cur) return;
    const v = $('#gotoInput').value.trim().toLowerCase();
    if (!v) return;
    closeDlg();
    if (v.endsWith('%')) {
      const r = parseFloat(v) / 100;
      if (!isNaN(r)) scrollToRatio(Math.max(0, Math.min(1, r)), true);
    } else if (v.startsWith('p') && cur.parsed.type === 'pdf') {
      const p = parseInt(v.slice(1), 10) - 1;
      if (!isNaN(p)) scrollToTop(pdfPageTop(Math.max(0, Math.min(p, cur.pdf.pageCount - 1))) - 10, true);
    } else {
      const ci = parseInt(v, 10) - 1;
      if (!isNaN(ci)) jumpToc({ chapterIndex: Math.max(0, Math.min(ci, cur.parsed.chapters.length - 1)), anchor: '', label: '' });
    }
  }

  // ================================================================ 选中浮动条
  function showSelectionBar() {
    const bar = $('#selectionBar');
    const txt = selectedText();
    if (!txt || !cur) { bar.hidden = true; return; }
    const sel = window.getSelection();
    if (!sel.rangeCount) { bar.hidden = true; return; }
    const range = sel.getRangeAt(0);
    if (!$('#readerContent').contains(range.commonAncestorContainer)) { bar.hidden = true; return; }
    const r = range.getBoundingClientRect();
    bar.hidden = false;
    bar.dataset.text = txt;
    bar.style.left = Math.max(8, Math.min(r.left + r.width / 2 - 100, innerWidth - 230)) + 'px';
    bar.style.top = Math.max(8, r.top - 42) + 'px';
  }
  function hideSelectionBar() { $('#selectionBar').hidden = true; }
  function onSelectionAction(act) {
    const bar = $('#selectionBar');
    const text = bar.dataset.text || selectedText();
    if (act === 'copy') { navigator.clipboard.writeText(text); toast('已复制'); }
    else if (act === 'bookmark') addBookmark();
    else if (act === 'note') openNoteEditor();
    else if (act === 'highlight') {
      if (!cur || !text) return;
      if (!Store.data.highlights) Store.data.highlights = [];
      const ci = currentChapterIndex();
      Store.data.highlights.push({ id: 'h' + Date.now(), bookId: cur.book.id, chapterIndex: ci, text });
      Store.save();
      const sec = cur.chapterEls.find(x => x.ci === ci);
      if (sec) applyHighlights(sec.el, ci);
      toast('已高亮');
    }
    hideSelectionBar();
    window.getSelection().removeAllRanges();
  }

  // ================================================================ 书库
  function renderDiscoverSources() {
    const sel = $('#sourceSelect');
    const keep = sel.value;
    sel.innerHTML = '';
    Store.sources().forEach(s => {
      const o = el('option', '', s.name);
      o.value = s.id;
      sel.appendChild(o);
    });
    if (keep && Store.sources().some(s => s.id === keep)) sel.value = keep;
    currentSource = Store.sources().find(s => s.id === sel.value) || Store.sources()[0];
    if (currentSource) sel.value = currentSource.id;
  }
  function setDiscoverStatus(msg) { $('#discoverStatus').textContent = msg || ''; }

  async function doDiscover(url, query, append) {
    if (!currentSource) { toast('请先添加书源'); return; }
    busy(true, query ? '搜索「' + query + '」…' : '正在浏览书库…');
    try {
      const feed = await Opds.load(currentSource, url, query);
      discoverFeed = feed;
      discoverBase = url || currentSource.url;
      const list = $('#discoverList');
      if (!append) list.innerHTML = '';
      renderDiscoverEntries(feed.entries, append);
      $('#btnMore').hidden = !feed.next;
      $('#btnMore').dataset.next = feed.next || '';
      setDiscoverStatus((feed.title ? feed.title + ' · ' : '') + '共 ' + feed.entries.length + ' 条' + (feed.searchTemplate ? ' · 已识别搜索模板' : ''));
      if (!feed.entries.length) setDiscoverStatus('没有结果。换个关键词，或点「浏览首页」。');
    } catch (e) {
      const msg = String((e && e.message) || e || '');
      let hint;
      if (/503|maintenance|temporarily/i.test(msg)) {
        hint = '书源服务器正在维护或限流（HTTP 503），通常是临时情况，稍后重试即可。';
      } else if (/timeout|超时/i.test(msg)) {
        hint = '连接超时，可能是网络不通或书源不可达，请检查网络或换个书源。';
      } else if (/404/i.test(msg)) {
        hint = '书源地址已失效（HTTP 404），请在「书源管理」里检查地址是否正确。';
      } else if (/Failed to fetch|ENOTFOUND|ECONNREFUSED|getaddrinfo/i.test(msg)) {
        hint = '无法连接书源服务器，请检查网络或代理设置。';
      } else {
        hint = '加载失败：' + msg;
      }
      setDiscoverStatus(rssEsc(hint) + ' <span class="disc-err-help">（可在顶部书源下拉框切换其他书源）</span>');
    } finally { busy(false); }
  }

  function renderDiscoverEntries(entries) {
    const list = $('#discoverList');
    entries.forEach((e, idx) => {
      const card = el('div', 'disc-card');
      // 封面：先放书名生成封面兜底，若有远程封面则后台本地化后替换
      const fallback = (node) => {
        const gen = Parsers.generateCover(e.title, e.author, 'epub');
        node.tagName === 'IMG' ? (node.src = gen) : (node.textContent = '');
        node.classList.remove('disc-cover-loading');
      };
      const img = el('img', 'disc-cover disc-cover-loading');
      img.alt = e.title;
      img.onerror = () => { img.onerror = null; fallback(img); };
      img.src = Parsers.generateCover(e.title, e.author, 'epub'); // 立即显示生成封面
      card.appendChild(img);
      if (e.cover) localizeImage(img, e.cover, () => fallback(img));
      const info = el('div', 'disc-info');
      info.appendChild(el('div', 'disc-title', Parsers.escapeHtml(e.title)));
      if (e.author) info.appendChild(el('div', 'disc-author', Parsers.escapeHtml(e.author)));
      if (e.summary) info.appendChild(el('div', 'disc-summary', Parsers.escapeHtml(e.summary)));
      const tag = el('span', 'disc-tag', e.downloads.length ? '可直接下载' : (e.detail ? '分类 / 详情' : '条目'));
      info.appendChild(tag);
      const acts = el('div', 'disc-actions');
      const bOpen = el('button', 'primary', e.downloads.length ? '下载' : '查看');
      bOpen.onclick = () => openDetail(e);
      acts.appendChild(bOpen);
      info.appendChild(acts);
      card.appendChild(info);
      card.onclick = () => openDetail(e);
      list.appendChild(card);
    });
  }

  async function openDetail(entry) {
    detailEntry = entry;
    $('#detailTitle').textContent = entry.title;
    const body = $('#detailBody');
    const genCover = Parsers.generateCover(entry.title, entry.author, 'epub');
    body.innerHTML = '<div class="detail-row"><img class="detail-cover disc-cover-loading" id="detailCoverImg" alt="" src="' + genCover + '"><div><p><b>' +
      Parsers.escapeHtml(entry.title) + '</b></p><p class="hint-text">' + Parsers.escapeHtml(entry.author || '') + '</p><p class="hint-text">' +
      Parsers.escapeHtml(entry.summary || '') + '</p><p class="hint-text">正在获取下载链接…</p></div></div>';
    openDlg('dlgDetail');
    let e = entry;
    if (!e.downloads.length && e.detail) {
      try { e = await Opds.detail(currentSource, entry); } catch (err) { /* ignore */ }
    }
    detailEntry = e;
    const pick = Opds.pickDownload(e);
    const html = [];
    html.push('<div class="detail-row">');
    // 封面用生成封面兜底；远程封面若已成功本地化则复用缓存，避免详情页直链失败
    const genCover2 = Parsers.generateCover(e.title, e.author, 'epub');
    html.push('<img class="detail-cover" id="detailCoverImg2" alt="" src="' + genCover2 + '">');
    html.push('<div style="flex:1"><p style="margin:0 0 6px"><b>' + Parsers.escapeHtml(e.title) + '</b></p>');
    html.push('<p class="hint-text">' + Parsers.escapeHtml(e.author || '') + '</p>');
    if (e.summary) html.push('<p class="hint-text" style="line-height:1.6">' + Parsers.escapeHtml(e.summary) + '</p>');
    html.push('</div></div>');
    if (pick) {
      html.push('<div class="detail-dl"><button data-dl="' + encodeURIComponent(pick.href) + '">⬇ 下载 ' + Opds.extFrom(pick).toUpperCase() + ' 并加入书架</button>');
      e.downloads.filter(d => d !== pick).slice(0, 4).forEach(d => {
        html.push('<button data-dl="' + encodeURIComponent(d.href) + '">' + Parsers.escapeHtml((d.type || '').split('/').pop() || Opds.extFrom(d)) + '</button>');
      });
      html.push('</div>');
    } else {
      html.push('<p class="hint-text" style="margin-top:14px">这个书库没有提供可直接下载的文件（可能需要登录、购买，或仅有外链）。</p>');
    }
    body.innerHTML = html.join('');
    // 详情页远程封面本地化（列表已下载过则命中缓存，瞬时替换）
    const detailImg = $('#detailCoverImg2');
    if (detailImg && e.cover) {
      const fb = (node) => { node.src = Parsers.generateCover(e.title, e.author, 'epub'); };
      detailImg.onerror = () => { detailImg.onerror = null; fb(detailImg); };
      localizeImage(detailImg, e.cover, () => fb(detailImg));
    }
    body.querySelectorAll('[data-dl]').forEach(b => {
      b.onclick = () => downloadBook(e, decodeURIComponent(b.dataset.dl));
    });
  }

  async function downloadBook(entry, href) {
    if (downloading) { toast('已有下载任务在进行'); return; }
    downloading = href;
    closeDlg();
    busy(true, '正在下载《' + entry.title + '》… 0%');
    try {
      const buffer = await Opds.download(currentSource, href);
      const ext = Opds.extFrom({ href, type: '' });
      const parsed = await Parsers.parse(buffer, entry.title + '.' + ext);
      const id = 'b' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
      await ReaderAPI.saveBook(id, ext, buffer);
      let cover = parsed.cover || await Opds.fetchCover(currentSource, entry.cover);
      if (!cover) cover = Parsers.generateCover(parsed.title || entry.title, parsed.author || entry.author, ext);
      await ReaderAPI.saveCover(id, cover);
      Store.addBook({
        id, title: parsed.title || entry.title, author: parsed.author || entry.author,
        type: ext, ext, fileName: entry.title + '.' + ext,
        size: buffer.byteLength, cover
      });
      Parsers.release(parsed);
      toast('《' + entry.title + '》已加入书架');
      setDiscoverStatus('已下载并入库：' + entry.title);
    } catch (e) {
      toast('下载失败：' + e.message);
      setDiscoverStatus('下载失败：' + e.message);
    } finally {
      downloading = null;
      busy(false);
    }
  }

  // ================================================================ 帮助
  function buildHelp() {
    const rows = [
      ['滚轮 / 拖动滚动条', '上下滑动查看（连续流，跨章不断）'],
      ['PgDn / 空格 / ↓', '下一屏'], ['PgUp / Shift+空格 / ↑', '上一屏'],
      ['← / →', '上一章 / 下一章'], ['Home / End', '全书开头 / 结尾'],
      ['Ctrl + 滚轮', '调整字号'], ['Ctrl + / Ctrl -', '增大 / 减小字号'],
      ['Ctrl + O', '导入书籍'], ['Ctrl + F', '全文搜索'],
      ['Ctrl + B', '添加书签'], ['Ctrl + N', '写笔记'],
      ['Ctrl + T', '显示 / 隐藏目录'], ['Ctrl + Shift + B', '书签笔记侧栏'],
      ['Ctrl + L', '跳转到指定位置'], ['Ctrl + D', '切换深色模式'],
      ['Ctrl + ,', '阅读设置'], ['Ctrl + 1', '回到书架'], ['Ctrl + Shift + D', '打开书库（书架的次级页面）'],
      ['Ctrl + K', '命令面板（搜索书籍、文章与全部功能）'],
      ['Ctrl + 2', '前往 RSS'], ['F9', '进入 / 退出专注阅读'],
      ['F11', '全屏'], ['F1', '快捷键一览'], ['Esc', '关闭对话框 / 返回书架'],
      ['选中文字', '浮动工具条：复制 / 书签 / 笔记 / 高亮'],
      ['拖拽文件到窗口', '批量导入 EPUB / PDF / TXT / MD']
    ];
    $('#helpBody').innerHTML = '<div class="kbd-grid">' + rows.map(([k, v]) =>
      '<div class="kbd-row"><span>' + Parsers.escapeHtml(v) + '</span><kbd>' + Parsers.escapeHtml(k) + '</kbd></div>').join('') + '</div>' +
      '<p class="hint-text" style="margin-top:16px;line-height:1.8">提示：正文里点鼠标右键可呼出选中工具条；书架上右键书籍可加入书单、重命名或移除；在书架里点「逛书库」进入书库。</p>';
  }

  // ================================================================ 菜单动作（Electron）
  const MENU_ACTIONS = {
    'import': importBooks,
    'discover': () => switchView('discover'),
    'shelf': () => switchView('shelf'),
    'export-notes': exportNotes,
    'search': () => { if (!cur) return toast('先打开一本书'); openDlg('dlgSearch'); setTimeout(() => $('#searchInput').focus(), 40); },
    'bookmark': addBookmark,
    'note': () => openNoteEditor(),
    'font-up': () => changeFont(1),
    'font-down': () => changeFont(-1),
    'settings': () => switchView('settings'),
    'toc': () => { const s = Store.settings(); Store.setSetting('showToc', !s.showToc); applySettings(); },
    'sidepanel': () => { const s = Store.settings(); Store.setSetting('showPanel', !s.showPanel); applySettings(); },
    'dark': toggleDark,
    'fullscreen': () => ReaderAPI.toggleFullscreen(),
    'page-up': () => pageStep(-1),
    'page-down': () => pageStep(1),
    'prev-chapter': () => stepChapter(-1),
    'next-chapter': () => stepChapter(1),
    'goto': () => { if (!cur) return toast('先打开一本书'); openDlg('dlgGoto'); },
    'help': () => { buildHelp(); openDlg('dlgHelp'); },
    'about': () => toast('阅书 Reader 桌面版 v3.3.1 · EPUB / PDF / TXT / MD', 3500)
  };

  function changeFont(d) {
    const s = Store.settings();
    Store.setSetting('fontSize', Math.max(13, Math.min(34, s.fontSize + d)));
    applySettings();
  }
  function toggleDark() {
    const s = Store.settings();
    const dark = !isDark();
    Store.setSetting('theme', dark ? 'dark' : 'light');
    Store.setSetting('readerBg', dark ? 'dark' : 'paper');
    applySettings();
  }
  function stepChapter(dir) {
    if (!cur) return;
    if (cur.parsed.type === 'pdf') {
      const p = Math.max(0, Math.min(cur.pdf.pageCount - 1, pdfCurrentPage() + dir));
      scrollToTop(pdfPageTop(p) - 10, true);
      return;
    }
    const ci = Math.max(0, Math.min(cur.parsed.chapters.length - 1, currentChapterIndex() + dir));
    jumpToc({ chapterIndex: ci, anchor: '', label: '' });
  }

  // ================================================================ 键盘
  function typing() {
    const a = document.activeElement;
    return a && (a.tagName === 'INPUT' || a.tagName === 'TEXTAREA' || a.tagName === 'SELECT');
  }
  function onKeyDown(e) {
    const k = e.key;
    // 对话框内
    const dlgOpen = !$('#modalMask').hidden;
    if (k === 'Escape') {
      const cm = $('#ctxMenu');
      if (cm && !cm.hidden) { closeCtxMenu(); e.preventDefault(); return; }
      if (dlgOpen) { closeDlg(); e.preventDefault(); }
      else if (view === 'reader') { saveProgress(); switchView('shelf'); e.preventDefault(); }
      hideSelectionBar();
      return;
    }
    if (dlgOpen) {
      if (k === 'Enter' && $('#dlgGoto').hidden === false) { goto(); e.preventDefault(); }
      if (k === 'Enter' && $('#dlgNote').hidden === false && (e.ctrlKey || e.metaKey)) { saveNote(); e.preventDefault(); }
      if (k === 'Enter' && $('#dlgSearch').hidden === false) { runSearch($('#searchInput').value); e.preventDefault(); }
      return;
    }
    if (typing()) {
      if (e.ctrlKey && k === 'f' && $('#dlgSearch').hidden) { /* ignore */ }
      return;
    }
    const ctrl = e.ctrlKey || e.metaKey;
    if (ctrl) {
      const map = {
        'o': importBooks, 'f': MENU_ACTIONS.search, 'b': e.shiftKey ? MENU_ACTIONS.sidepanel : addBookmark,
        'n': MENU_ACTIONS.note, 't': MENU_ACTIONS.toc, 'd': toggleDark,
        'l': MENU_ACTIONS.goto, ',': MENU_ACTIONS.settings,
        '1': () => switchView('shelf'), '2': () => switchView('rss'), '3': () => switchView('settings'),
        '=': () => changeFont(1), '+': () => changeFont(1), '-': () => changeFont(-1)
      };
      if (e.shiftKey && k.toLowerCase() === 'd') { switchView('discover'); e.preventDefault(); return; }
      const fn = map[k.toLowerCase()];
      if (fn) { e.preventDefault(); fn(); return; }
      return;
    }
    if (k === 'F11') { e.preventDefault(); ReaderAPI.toggleFullscreen(); return; }
    if (k === 'F1') { e.preventDefault(); MENU_ACTIONS.help(); return; }
    // Pivot 三页：← → 直接切页；阅读器里仍是上下章
    if (view !== 'reader' && (k === 'ArrowLeft' || k === 'ArrowRight') && PIVOT_VIEWS.indexOf(view) >= 0) {
      const idx = PIVOT_VIEWS.indexOf(view), ni = idx + (k === 'ArrowRight' ? 1 : -1);
      if (ni >= 0 && ni < PIVOT_VIEWS.length) { switchView(PIVOT_VIEWS[ni], k === 'ArrowRight' ? 1 : -1); e.preventDefault(); }
      return;
    }
    if (view !== 'reader') return;

    switch (k) {
      case 'PageDown': case ' ': case 'ArrowDown': e.preventDefault(); pageStep(1); break;
      case 'PageUp': case 'ArrowUp': e.preventDefault(); pageStep(-1); break;
      case 'ArrowLeft': e.preventDefault(); stepChapter(-1); break;
      case 'ArrowRight': e.preventDefault(); stepChapter(1); break;
      case 'Home': e.preventDefault(); scrollToTop(0, true); break;
      case 'End': e.preventDefault(); scrollToTop(maxScroll(), true); break;
    }
  }

  // ================================================================ 事件绑定
  function bind() {
    // 顶栏
    $('#btnHome').onclick = () => switchView('shelf');
    $$('.nav-item').forEach(b => b.onclick = () => switchView(b.dataset.view));
    const btnDisBack = $('#btnDiscoverBack');
    if (btnDisBack) btnDisBack.onclick = () => switchView('shelf');
    $('#btnHelp').onclick = MENU_ACTIONS.help;
    // Pivot 页 command bar（取代旧底部 App Bar）
    const pb = (id, fn) => { const n = $(id); if (n) n.onclick = fn; };
    pb('#pbRssRefresh', () => doRssRefresh());
    pb('#pbRssAdd', openRssFeedDlg);
    pb('#pbRssManage', () => setRssManaging(true));
    pb('#pbRssTranslate', () => doRssTranslate());
    // 书架页 bars 上的已有按钮（书库/导入/勋章）在 HTML 里就是原有 id，无需重复绑定
    initPivotNavigation();
    const rssManageBtn = $('#btnRssManage'); if (rssManageBtn) rssManageBtn.onclick = () => setRssManaging(true);
    const rssManageClose = $('#btnRssManageClose'); if (rssManageClose) rssManageClose.onclick = () => setRssManaging(false);
    const rssBackdrop = $('#rssManageBackdrop'); if (rssBackdrop) rssBackdrop.onclick = () => setRssManaging(false);
    $('#btnToc').onclick = MENU_ACTIONS.toc;
    $('#btnPanel').onclick = MENU_ACTIONS.sidepanel;
    $('#btnSearch').onclick = MENU_ACTIONS.search;
    $('#btnAddBookmark').onclick = addBookmark;
    $('#btnAddNote').onclick = MENU_ACTIONS.note;
    $('#btnDiscoverShortcut').onclick = () => switchView('discover');
    $('#btnDiscoverBig').onclick = () => switchView('discover');

    // 书架
    $('#btnImport').onclick = importBooks;
    $('#btnImportBig').onclick = importBooks;
    if ($('#btnBadges')) $('#btnBadges').onclick = openBadges;
    $('#shelfSearch').oninput = renderShelf;
    $('#btnViewToggle').onclick = () => {
      const s = Store.settings();
      Store.setSetting('view', s.view === 'grid' ? 'list' : 'grid');
      applySettings();
    };

    // 阅读工具条
    $('#btnBackShelf').onclick = () => { saveProgress(); switchView('shelf'); };
    $('#btnFontDown').onclick = () => changeFont(-1);
    $('#btnFontUp').onclick = () => changeFont(1);
    $('#btnThemeQuick').onclick = toggleDark;
    $('#btnGoto').onclick = MENU_ACTIONS.goto;
    $('#btnFull').onclick = () => ReaderAPI.toggleFullscreen();
    $('#btnPrevChapter').onclick = () => stepChapter(-1);
    $('#btnNextChapter').onclick = () => stepChapter(1);
    $('#btnExportNotes').onclick = exportNotes;
    $$('.tab').forEach(t => t.onclick = () => { panelTab = t.dataset.tab; renderPanel(); });
    $('#tocFilter').oninput = (e) => filterToc(e.target.value);

    // 进度条
    $('#progressBar').oninput = (e) => { $('#progressLabel').textContent = Math.round(e.target.value / 10) + '%'; };
    $('#progressBar').onchange = (e) => scrollToRatio(e.target.value / 1000, true);

    // 滚动
    $('#readerScroll').addEventListener('scroll', onScroll, { passive: true });
    $('#readerScroll').addEventListener('wheel', (e) => {
      if (!e.ctrlKey) return;
      e.preventDefault();
      changeFont(e.deltaY < 0 ? 1 : -1);
    }, { passive: false });

    // 选中浮动条
    document.addEventListener('mouseup', (e) => {
      if (e.target.closest && e.target.closest('#selectionBar')) return;
      setTimeout(showSelectionBar, 10);
    });
    $('#readerContent').addEventListener('contextmenu', (e) => {
      if (selectedText()) { setTimeout(showSelectionBar, 10); }
    });
    $$('#selectionBar button').forEach(b => b.onclick = () => onSelectionAction(b.dataset.act));
    document.addEventListener('mousedown', (e) => {
      if (!e.target.closest || !e.target.closest('#selectionBar')) hideSelectionBar();
    });

    // 对话框
    $('#modalMask').onclick = closeDlg;
    $$('[data-close]').forEach(b => b.onclick = closeDlg);
    $('#btnNoteSave').onclick = saveNote;
    $('#btnGotoOk').onclick = goto;
    $('#btnConfirmOk').onclick = () => { if (confirmResolve) { confirmResolve(true); confirmResolve = null; } closeDlg(); };

    // 设置
    buildBgChips();
    $('#setFont').onchange = (e) => { Store.setSetting('fontFamily', e.target.value); applySettings(); };
    $('#setSize').oninput = (e) => { Store.setSetting('fontSize', +e.target.value); applySettings(); };
    $('#setLine').oninput = (e) => { Store.setSetting('lineSpacing', +e.target.value); applySettings(); };
    $('#setWidth').oninput = (e) => { Store.setSetting('pageWidth', +e.target.value); applySettings(); };
    $('#setStep').oninput = (e) => { Store.setSetting('pageStep', +e.target.value / 100); applySettings(); };
    $('#setSmooth').onchange = (e) => Store.setSetting('smoothScroll', e.target.checked);
    $('#setAutoOpen').onchange = (e) => Store.setSetting('autoOpenLast', e.target.checked);
    if ($('#setLiveTiles')) $('#setLiveTiles').onchange = (e) => {
      Store.setSetting('liveTiles', e.target.checked);
      applySettings();
      toast(e.target.checked ? '已开启动态磁贴' : '已关闭动态磁贴');
    };
    // ---- 桌面端常驻：开机自启 / 托盘驻留（仅 Electron）----
    if (ReaderAPI.isElectron) {
      const syncTray = () => { try { ReaderAPI.syncTrayOptions(); } catch (e) {} };
      if ($('#setAutostart')) $('#setAutostart').onchange = (e) => {
        Store.setSetting('autostart', e.target.checked); syncTray();
        toast(e.target.checked ? '已开启开机自启' : '已关闭开机自启');
      };
      if ($('#setMinimizeTray')) $('#setMinimizeTray').onchange = (e) => {
        Store.setSetting('minimizeToTray', e.target.checked); syncTray();
        toast(e.target.checked ? '关闭窗口将驻留托盘' : '关闭窗口将退出应用');
      };
      if ($('#setMotivation')) $('#setMotivation').onchange = (e) => {
        Store.setSetting('motivationEnabled', e.target.checked);
        toast(e.target.checked ? '已开启劝学提醒' : '已关闭劝学提醒');
      };
      // 托盘菜单里改的设置反向同步到设置面板
      ReaderAPI.onTraySetting((data) => {
        if (!data || !data.key) return;
        Store.setSetting(data.key, data.value);
        applySettings();
      });
    } else {
      ['sepDesktop', 'rowAutostart', 'rowMinimizeTray', 'hintDesktop',
       'sepMotivation', 'rowMotivation', 'hintMotivation', 'btnBadges'].forEach(id => {
        const n = document.getElementById(id); if (n) n.remove();
      });
    }
    $$('#setTheme button').forEach(b => b.onclick = () => { Store.setSetting('theme', b.dataset.v); applySettings(); });
    // ---- RSS + 翻译事件
    $('#btnRssRefresh').onclick = () => doRssRefresh();
    // RSS 自动刷新设置
    $$('#setRssRefreshMode button').forEach(b => b.onclick = () => {
      Store.setSetting('rssRefreshMode', b.dataset.v);
      applySettings();
      if (window.AutoRefresh) window.AutoRefresh.checkNow();
    });
    if ($('#setRssHours')) {
      $('#setRssHours').oninput = (e) => { $('#setRssHoursVal').textContent = e.target.value; };
      $('#setRssHours').onchange = (e) => Store.setSetting('rssRefreshHours', +e.target.value);
    }
    if ($('#setRssTimes')) {
      $('#setRssTimes').onchange = (e) => {
        const vals = (e.target.value || '').split(/[,，;；\s]+/).filter(Boolean);
        Store.setSetting('rssRefreshTimes', window.AutoRefresh ? window.AutoRefresh.formatTimes(vals) : vals);
        e.target.value = (Store.settings().rssRefreshTimes || []).join(',');
      };
    }
    $('#btnRssAddFeed').onclick = openRssFeedDlg;
    $('#btnRssFeedSave').onclick = saveRssFeed;
    const btnAddCat = $('#btnRssAddCategory');
    if (btnAddCat) btnAddCat.onclick = () => { rssCreatingCategory = true; renderRssCategories(); };
    $('#btnRssBack').onclick = () => { rssCurrentArticleId = null; renderRssList(); renderRssFeeds(); renderRssCategories(); };
    // 书单 / 合集弹窗
    $('#btnColSave').onclick = saveCollectionDialog;
    $('#btnColCover').onclick = () => $('#colCoverFile').click();
    $('#colCoverFile').onchange = async (e) => {
      const file = e.target.files && e.target.files[0];
      e.target.value = '';
      if (!file) return;
      try { collectionDraftCover = await readCoverFile(file); renderColCoverPreview(); }
      catch (err) { toast('封面读取失败'); }
    };
    $('#btnColCoverClear').onclick = () => { collectionDraftCover = ''; renderColCoverPreview(); };
    $('#btnBooklistPickAdd').onclick = addBooklistFromPick;
    $('#booklistPickNew').onkeydown = (e) => { e.stopPropagation(); if (e.key === 'Enter') addBooklistFromPick(); };
    $('#btnRenameBookSave').onclick = () => {
      const id = $('#dlgRenameBook').dataset.bookId;
      const name = ($('#renameBookInput').value || '').trim();
      if (!id || !name) { toast('书名不能为空'); return; }
      Store.updateBook(id, { title: name });
      closeDlg(); renderShelf(); toast('已重命名');
    };
    document.addEventListener('mousedown', (e) => {
      const m = $('#ctxMenu');
      if (m && !m.hidden && !e.target.closest('#ctxMenu')) closeCtxMenu();
    });
    $('#btnRssTranslate').onclick = doRssTranslate;
    $$('#rssModeSwitch button').forEach(b => b.onclick = async () => {
      const a = Store.article(rssCurrentArticleId);
      if (!a) return;
      await Store.ensureArticleBody(a.id);
      if (!a.translatedHtml || rssCurrentArticleId !== a.id) return;
      Store.patchArticle(a.id, { translateMode: b.dataset.mode });
      $$('#rssModeSwitch button').forEach(x => x.classList.toggle('active', x === b));
      renderRssArticleBody(Store.article(a.id), b.dataset.mode);
    });
    $('#setTranslateEnabled').onchange = (e) => { Store.setSetting('translateEnabled', e.target.checked); toast(e.target.checked ? '翻译已启用' : '翻译已关闭'); };
    $('#setApiBase').onchange = (e) => Store.setSetting('translateApiBase', e.target.value.trim());
    $('#setApiKey').onchange = (e) => Store.setSetting('translateApiKey', e.target.value.trim());
    $('#setModel').onchange = (e) => Store.setSetting('translateModel', e.target.value.trim());
    $('#setTargetLang').onchange = (e) => Store.setSetting('translateTargetLang', e.target.value.trim());
    $('#setCacheLimit').oninput = (e) => { $('#setCacheLimitVal').textContent = e.target.value; };
    $('#setCacheLimit').onchange = (e) => { Store.setSetting('translateCacheLimit', +e.target.value); };
    $('#btnClearCache').onclick = () => confirmDo('清空翻译缓存', '将删除全部已缓存译文，下次翻译会重新请求 API（消耗 token）。确定？', () => {
      Store.clearTranslateCache(); applySettings(); toast('缓存已清空');
    });

    // 跳转 / 搜索
    $('#searchInput').oninput = (e) => runSearch(e.target.value);
    $('#gotoInput').onkeydown = (e) => { if (e.key === 'Enter') goto(); };

    // 书库
    $('#sourceSelect').onchange = (e) => {
      currentSource = Store.sources().find(s => s.id === e.target.value);
      $('#discoverList').innerHTML = '';
      setDiscoverStatus('');
      $('#btnMore').hidden = true;
    };
    $('#btnSearchGo').onclick = () => doDiscover(null, $('#discoverSearch').value, false);
    $('#discoverSearch').onkeydown = (e) => { if (e.key === 'Enter') doDiscover(null, e.target.value, false); };
    $('#btnBrowse').onclick = () => doDiscover(currentSource ? currentSource.url : null, '', false);
    $('#btnMore').onclick = () => { const n = $('#btnMore').dataset.next; if (n) doDiscover(n, '', true); };
    $('#btnAddSource').onclick = () => { $('#srcName').value = ''; $('#srcUrl').value = ''; $('#srcTpl').value = ''; $('#srcUser').value = ''; $('#srcPass').value = ''; openDlg('dlgSource'); };
    $('#btnSrcSave').onclick = () => {
      const name = $('#srcName').value.trim(), url = $('#srcUrl').value.trim();
      if (!name || !url) { toast('名称与地址必填'); return; }
      Store.addSource({ name, url, searchTemplate: $('#srcTpl').value.trim(), user: $('#srcUser').value.trim(), pass: $('#srcPass').value });
      closeDlg(); renderDiscoverSources();
      toast('已添加书源');
    };

    document.addEventListener('keydown', onKeyDown);
    ReaderAPI.onMenu(a => { const fn = MENU_ACTIONS[a]; if (fn) fn(); });
    ReaderAPI.onDownloadProgress(p => {
      if (!downloading || p.key !== downloading) return;
      const pct = p.total ? Math.round(p.loaded / p.total * 100) : Math.round(p.loaded / 1024) + ' KB';
      $('#busyText').textContent = '正在下载… ' + (p.total ? pct + '%' : pct);
    });

    // 拖拽导入
    let dragDepth = 0;
    document.addEventListener('dragenter', (e) => { e.preventDefault(); dragDepth++; document.body.classList.add('dragging'); });
    document.addEventListener('dragover', (e) => { e.preventDefault(); e.dataTransfer.dropEffect = 'copy'; });
    document.addEventListener('dragleave', (e) => { e.preventDefault(); if (--dragDepth <= 0) { dragDepth = 0; document.body.classList.remove('dragging'); } });
    document.addEventListener('drop', async (e) => {
      e.preventDefault(); dragDepth = 0; document.body.classList.remove('dragging');
      const files = Array.from(e.dataTransfer.files || []);
      if (!files.length) return;
      const list = [];
      for (const f of files) {
        if (!Parsers.typeOf(f.name)) continue;
        list.push(await ReaderAPI.readDroppedFile(f));
      }
      if (list.length) await importFiles(list);
      else toast('没有可导入的 EPUB / PDF / TXT / MD 文件');
    });

    window.addEventListener('beforeunload', () => { if (cur) saveProgress(); Store.saveNow(); });
    if (window.matchMedia) matchMedia('(prefers-color-scheme: dark)').addEventListener('change', () => {
      if (Store.settings().theme === 'system') applySettings();
    });
    window.addEventListener('resize', () => { if (cur && cur.parsed.type === 'pdf') updateProgressUI(); });
  }

  // ================================================================ RSS 订阅
  let rssCurrentFeedId = null;      // null=该分类下全部订阅源
  let rssCurrentArticleId = null;
  let rssCurrentCategory = null;    // null=全部分类；合集 id；或 UNCAT（未分类）
  let rssCreatingCategory = false;  // 是否正在左侧栏就地新建分类

  function rssStatus(msg) { $('#rssStatus').innerHTML = msg || ''; }
  function rssEsc(s) {
    return String(s == null ? '' : s).replace(/[&<>"]/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch]));
  }
  function rssTime(ts) {
    if (!ts) return '';
    const d = new Date(ts);
    return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + d.toTimeString().slice(0, 5);
  }

  /** 分类列表（rss 合集）：全部 + 分类（可多选归属）+ 未分类；支持拖拽排序 / 源拖入分类 */
  function renderRssCategories() {
    const box = $('#rssCategoryList');
    if (!box) return;
    box.innerHTML = '';
    if (rssCurrentCategory && rssCurrentCategory !== UNCAT && !Store.collection(rssCurrentCategory)) {
      rssCurrentCategory = null;
    }
    const mkRow = (id, label, count, col) => {
      const row = el('div', 'rss-cat-row' + (rssCurrentCategory === id ? ' active' : ''));
      if (col) { row.dataset.colId = col.id; row.draggable = true; }
      const item = el('button', 'rss-cat-item');
      item.type = 'button';
      if (col) item.appendChild(colSwatch(col, 'sm'));
      item.appendChild(el('span', 'rss-cat-name', rssEsc(label)));
      item.appendChild(el('span', 'rss-feed-count', String(count)));
      item.onclick = () => {
        rssCurrentCategory = (rssCurrentCategory === id ? null : id);
        rssCurrentFeedId = null;
        rssCurrentArticleId = null;
        renderRss();
      };
      row.appendChild(item);
      if (col) {
        const more = el('button', 'rss-row-more', '⋯');
        more.type = 'button';
        more.title = '分类操作（编辑资料 / 改名 / 排序 / 删除）';
        more.onclick = (ev) => {
          ev.stopPropagation();
          const r = more.getBoundingClientRect();
          showCategoryMenu(col, r.right - 8, r.bottom + 4);
        };
        item.oncontextmenu = (e) => { e.preventDefault(); showCategoryMenu(col, e.clientX, e.clientY); };
        row.appendChild(more);
        row.addEventListener('dragstart', (e) => {
          e.dataTransfer.setData('text/x-col-id', col.id);
          e.dataTransfer.effectAllowed = 'move';
          row.classList.add('dragging');
        });
        row.addEventListener('dragend', () => row.classList.remove('dragging'));
        row.addEventListener('dragover', (e) => { e.preventDefault(); row.classList.add('drop-target'); });
        row.addEventListener('dragleave', () => row.classList.remove('drop-target'));
        row.addEventListener('drop', (e) => {
          e.preventDefault();
          row.classList.remove('drop-target');
          const feedId = e.dataTransfer.getData('text/x-feed-id');
          const colId = e.dataTransfer.getData('text/x-col-id');
          if (feedId) {
            addFeedToCollection(feedId, col.id);
            renderRss();
            toast('已加入「' + col.name + '」');
            return;
          }
          if (colId && colId !== col.id) {
            const ids = Store.collections(KIND_RSS).map(x => x.id);
            const from = ids.indexOf(colId);
            if (from >= 0) {
              ids.splice(from, 1);
              const to = ids.indexOf(col.id);
              ids.splice(to < 0 ? ids.length : to, 0, colId);
              Store.reorderCollections(KIND_RSS, ids);
              renderRss();
            }
          }
        });
      }
      if (id === UNCAT) {
        row.addEventListener('dragover', (e) => { e.preventDefault(); row.classList.add('drop-target'); });
        row.addEventListener('dragleave', () => row.classList.remove('drop-target'));
        row.addEventListener('drop', (e) => {
          e.preventDefault();
          row.classList.remove('drop-target');
          const feedId = e.dataTransfer.getData('text/x-feed-id');
          if (feedId) { Store.setFeedCollections(feedId, []); renderRss(); toast('已移回未分类'); }
        });
      }
      box.appendChild(row);
    };
    mkRow(null, '全部文章', Store.articles().length, null);
    Store.collections(KIND_RSS).forEach(c => mkRow(c.id, c.name, Store.articles(null, c.id).length, c));
    const unc = Store.articles(null, UNCAT).length;
    if (unc) mkRow(UNCAT, '未分类', unc, null);
    if (rssCreatingCategory) {
      const row = el('div', 'rss-cat-new');
      const inp = el('input', 'inline-rename');
      inp.type = 'text'; inp.placeholder = '输入新分类名称，回车创建'; inp.maxLength = 30;
      inp.onkeydown = (e) => {
        e.stopPropagation();
        if (e.key === 'Enter') {
          const name = inp.value.trim();
          rssCreatingCategory = false;
          if (name) {
            const c = Store.addCollection(KIND_RSS, { name });
            if (!c) toast('新建失败：名称为空或与已有分类重复');
            else toast('已新建分类「' + c.name + '」');
          }
          renderRssCategories();
        } else if (e.key === 'Escape') { rssCreatingCategory = false; renderRssCategories(); }
      };
      inp.onblur = () => { if (rssCreatingCategory) { rssCreatingCategory = false; renderRssCategories(); } };
      row.appendChild(inp);
      box.appendChild(row);
      setTimeout(() => inp.focus(), 0);
    }
  }

  function showCategoryMenu(c, x, y) {
    const list = Store.collections(KIND_RSS);
    const idx = list.findIndex(v => v.id === c.id);
    openCtxMenuAt(x, y, [
      { label: '编辑资料（封面 / 简介）', act: 'cat-edit', run: () => openCollectionDialog(KIND_RSS, c.id) },
      { label: '重命名', act: 'cat-rename', run: () => startCollectionRename(c.id, KIND_RSS) },
      { sep: true },
      { label: '上移', act: 'cat-up', disabled: idx <= 0, run: () => { Store.moveCollection(c.id, -1); renderRss(); } },
      { label: '下移', act: 'cat-down', disabled: idx < 0 || idx >= list.length - 1, run: () => { Store.moveCollection(c.id, 1); renderRss(); } },
      { sep: true },
      {
        label: '删除分类', act: 'cat-del', danger: true, run: () => confirmDo('删除分类',
          '删除「' + c.name + '」？订阅源不会被删除；如果它还属于其他分类，会继续保留在那里，否则退回「未分类」。', () => {
            Store.removeCollection(c.id);
            if (rssCurrentCategory === c.id) rssCurrentCategory = null;
            renderRss(); toast('已删除分类');
          })
      }
    ]);
  }

  function showFeedMenu(f, x, y) {
    const items = [];
    items.push({ label: '重命名', act: 'feed-rename', run: () => renameFeedInline(f) });
    items.push({ sep: true });
    items.push({ head: '所属分类（可多选）' });
    const linked = new Set(Store.feedCollectionIds(f.id));
    const cols = Store.collections(KIND_RSS);
    cols.forEach(c => {
      items.push({
        label: c.name, act: 'feed-cat-' + c.id, checked: linked.has(c.id), keepOpen: true,
        run: () => { Store.toggleObjectCollection(KIND_RSS, f.id, c.id); renderRss(); showFeedMenu(f, x, y); }
      });
    });
    if (!cols.length) items.push({ label: '还没有分类', act: 'feed-nocat', disabled: true });
    if (linked.size) {
      items.push({
        label: '移回未分类（清空归属）', act: 'feed-uncat',
        run: () => { Store.setFeedCollections(f.id, []); renderRss(); toast('已移回未分类'); }
      });
    }
    items.push({ label: '＋ 新建分类并加入…', act: 'feed-newcat', run: () => { pendingLinkFeedId = f.id; openCollectionDialog(KIND_RSS, null); } });
    items.push({ sep: true });
    items.push({
      label: '删除订阅源', act: 'feed-del', danger: true, run: () => confirmDo('删除订阅源',
        '删除「' + (f.title || f.url) + '」及其所有文章？此操作不可撤销。', () => {
          Store.removeFeed(f.id);
          if (rssCurrentFeedId === f.id) rssCurrentFeedId = null;
          renderRss(); toast('已删除订阅源');
        })
    });
    openCtxMenuAt(x, y, items);
  }

  function renameFeedInline(f) {
    const host = document.querySelector('.rss-feed-item[data-feed-id="' + f.id + '"]');
    if (!host) { openRssFeedDlg(); return; }
    startInlineRename(host, f.title || f.url, (next) => {
      if (!Store.renameFeed(f.id, next)) toast('改名失败：名称为空');
      renderRss();
    });
  }

  function renderRssFeeds() {
    const box = $('#rssFeedList');
    box.innerHTML = '';
    // 当前分类下的订阅源（合集支持一个源属于多个分类）
    let feeds = Store.feeds();
    const catCol = rssCurrentCategory && rssCurrentCategory !== UNCAT ? Store.collection(rssCurrentCategory) : null;
    if (rssCurrentCategory === UNCAT) {
      feeds = feeds.filter(f => Store.feedCollectionIds(f.id).length === 0);
    } else if (catCol) {
      feeds = feeds.filter(f => Store.feedCollectionIds(f.id).includes(catCol.id));
    }
    const catLabel = rssCurrentCategory === UNCAT ? '未分类' : (catCol ? catCol.name : null);
    const all = el('button', 'rss-feed-item rss-feed-all' + (rssCurrentFeedId === null ? ' active' : ''));
    all.type = 'button';
    all.innerHTML = '<span class="rss-feed-name">' +
      (catLabel ? '全部「' + rssEsc(catLabel) + '」' : '全部订阅源') +
      '</span><span class="rss-feed-count">' + Store.articles(null, rssCurrentCategory).length + '</span>';
    all.onclick = () => { rssCurrentFeedId = null; rssCurrentArticleId = null; renderRss(); };
    box.appendChild(all);
    feeds.forEach(f => {
      const item = el('div', 'rss-feed-item' + (rssCurrentFeedId === f.id ? ' active' : ''));
      item.dataset.feedId = f.id;
      item.draggable = true;
      const main = el('button', 'rss-feed-main');
      main.type = 'button';
      main.innerHTML = '<span class="rss-feed-name">' + rssEsc(f.title || f.url) + '</span>' +
        '<span class="rss-feed-count">' + Store.articles(f.id).length + '</span>';
      main.onclick = () => { rssCurrentFeedId = f.id; rssCurrentArticleId = null; renderRss(); };
      main.oncontextmenu = (e) => { e.preventDefault(); showFeedMenu(f, e.clientX, e.clientY); };
      const star = el('button', 'rss-feed-star' + (f.recommended ? ' on' : ''), f.recommended ? '★' : '☆');
      star.type = 'button';
      star.title = f.recommended ? '取消推荐（不再优先进头条）' : '设为推荐源（优先在头条出现）';
      star.onclick = (ev) => {
        ev.stopPropagation();
        const on = !f.recommended;
        Store.setFeedRecommended(f.id, on);
        renderRssFeeds();
        toast(on ? '已设为推荐源，头条将优先考虑' : '已取消推荐');
      };
      const more = el('button', 'rss-row-more', '⋯');
      more.type = 'button';
      more.title = '更多操作（重命名 / 所属分类 / 删除）';
      more.onclick = (ev) => {
        ev.stopPropagation();
        const r = more.getBoundingClientRect();
        showFeedMenu(f, r.right - 8, r.bottom + 4);
      };
      item.addEventListener('dragstart', (e) => {
        e.dataTransfer.setData('text/x-feed-id', f.id);
        e.dataTransfer.effectAllowed = 'copy';
        item.classList.add('dragging');
      });
      item.addEventListener('dragend', () => item.classList.remove('dragging'));
      item.appendChild(main); item.appendChild(star); item.appendChild(more);
      if (f.lastError) item.title = '抓取失败：' + f.lastError;
      box.appendChild(item);
    });
  }

  function renderRssList() {
    document.body.classList.remove('rss-article-open');
    $('#rssArticle').hidden = true;
    $('#rssArticleTools').hidden = true;
    $('#btnRssBack').hidden = true;
    const catCol = rssCurrentCategory && rssCurrentCategory !== UNCAT ? Store.collection(rssCurrentCategory) : null;
    const catName = rssCurrentCategory === UNCAT ? '未分类' : (catCol ? catCol.name : '');
    const feat = rssCurrentFeedId ? Store.feed(rssCurrentFeedId) : null;
    $('#rssTitle').textContent = feat
      ? (feat.title || 'RSS')
      : (catName ? catName : '全部文章');
    $('#rssTitle').style.display = '';
    const rssManageBtn2 = $('#btnRssManage'); if (rssManageBtn2) rssManageBtn2.style.display = '';
    const sub = $('#rssSubtitle');
    if (sub) {
      if (feat) {
        sub.textContent = Store.feedCollections(feat.id).map(c => c.name).join(' · ') || '未分类';
      } else if (catCol && catCol.note) {
        sub.textContent = catCol.note;
      } else if (catCol) {
        sub.textContent = '';
      } else sub.textContent = '';
      sub.hidden = !sub.textContent;
    }
    const list = $('#rssList');
    list.innerHTML = '';
    const articles = Store.articles(rssCurrentFeedId, rssCurrentCategory);
    const fp = $('#rssFrontPage');
    // 未选分类、未选订阅源、未打开文章时展示新闻首页；其余情况沿用按时间排列的列表
    const showFront = !rssCurrentFeedId && !rssCurrentCategory && !rssCurrentArticleId &&
                      !!window.FrontPage && !!fp && articles.length > 0;
    if (fp) fp.hidden = !showFront;
    list.hidden = showFront;
    const pageMeta = $('#rssPageMeta');
    if (showFront) {
      $('#rssTitle').textContent = '今日头条';
      $('#rssTitle').style.display = 'none';
      const rssManageBtn = $('#btnRssManage'); if (rssManageBtn) rssManageBtn.style.display = 'none';
      if (sub) { sub.hidden = true; sub.textContent = ''; }
      if (pageMeta) pageMeta.textContent = '今日头条 · 共 ' + articles.length + ' 篇 · 更新于刚刚';
      try {
        window.FrontPage.render(fp, articles, {
          feedOf: (id) => Store.feed(id),
          categoryOf: (fid) => Store.categoryOf(Store.feed(fid)),
          recommendedIds: Store.recommendedIds(),
          localize: localizeImage,
          liveTiles: Store.settings().liveTiles !== false,
          autoRotate: Store.settings().liveTiles !== false,
          onOpen: (id) => openRssArticle(id)
        });
      } catch (e) {
        console.warn('[阅书] 新闻首页渲染失败，已回退列表', e);
        fp.hidden = true; list.hidden = false;
      }
      return;
    }
    if (pageMeta) pageMeta.textContent = (feat ? (feat.title || 'RSS') : (catName || '全部文章')) + ' · 共 ' + articles.length + ' 篇';
    if (!articles.length) {
      list.appendChild(el('div', 'rss-empty',
        catName
          ? '「' + rssEsc(catName) + '」下还没有文章，点左下角「刷新全部」抓一次。'
          : '还没有文章。先添加一个订阅源，再点「刷新全部」。'));
      return;
    }
    articles.forEach(a => {
      const feed = Store.feed(a.feedId);
      const card = el('div', 'rss-card' + (a.read ? ' read' : ''));
      // 头图缩略：有封面时在左侧占位，后台本地化；失败则移除，纯文字布局
      if (a.cover) {
        const thumb = el('div', 'rss-card-thumb');
        const img = el('img');
        img.alt = '';
        img.loading = 'lazy';
        img.onerror = () => { thumb.remove(); };
        thumb.appendChild(img);
        card.appendChild(thumb);
        localizeImage(img, a.cover, () => thumb.remove());
      }
      const body = el('div', 'rss-card-body');
      const title = el('div', 'rss-card-title', rssEsc(a.title));
      const meta = el('div', 'rss-card-meta',
        rssEsc(feed ? feed.title : '') + (a.publishedAt ? ' · ' + rssTime(a.publishedAt) : '') +
        (a.starred ? ' · 已收藏' : ''));
      const summary = el('div', 'rss-card-summary', rssEsc(a.summary).slice(0, 160));
      body.appendChild(title); body.appendChild(meta); body.appendChild(summary);
      if (a.translatedText || a.hasTranslation) body.appendChild(el('span', 'rss-badge', '已翻译'));
      card.appendChild(body);
      card.onclick = () => openRssArticle(a.id);
      list.appendChild(card);
    });
  }

  /** 订阅与分类管理：WP10 版改为从左侧滑出的管理抽屉，日常浏览保持全宽磁贴流 */
  function setRssManaging(on) {
    document.body.classList.toggle('rss-managing', !!on);
    const bd = $('#rssManageBackdrop');
    if (bd) bd.hidden = !on;
    if (on) { renderRssCategories(); renderRssFeeds(); }
  }
  function closeRssManaging() {
    if (document.body.classList.contains('rss-managing')) {
      document.body.classList.remove('rss-managing');
      const bd = $('#rssManageBackdrop');
      if (bd) bd.hidden = true;
    }
  }

  function renderRss() {
    renderRssCategories();
    renderRssFeeds();
    renderRssList();
  }

  async function openRssArticle(id) {
    const a = Store.article(id);
    if (!a) return;
    // 打开新文章时结束上一篇的朗读，避免声音与正文对不上
    try { if (window.TTSUI) window.TTSUI.stopReadAloud(); } catch (e) { /* ignore */ }
    rssCurrentArticleId = id;
    if (!a.read) Store.patchArticle(id, { read: true });
    $('#rssList').hidden = true;
    if ($('#rssFrontPage')) $('#rssFrontPage').hidden = true;
    document.body.classList.add('rss-article-open');
    $('#rssArticle').hidden = false;
    $('#rssArticleTools').hidden = false;
    $('#btnRssBack').hidden = false;
    $('#rssTitle').textContent = a.title;
    const rsub = $('#rssSubtitle');
    if (rsub) { rsub.hidden = true; rsub.textContent = ''; }
    $('#rssArticleTitle').textContent = a.title;
    const feed = Store.feed(a.feedId);
    const pageMeta2 = $('#rssPageMeta');
    if (pageMeta2) pageMeta2.textContent = '文章 · ' + (feed ? feed.title : 'RSS');
    $('#rssArticleMeta').innerHTML =
      rssEsc(feed ? feed.title : '') + (a.author ? ' · ' + rssEsc(a.author) : '') +
      (a.publishedAt ? ' · ' + rssTime(a.publishedAt) : '') +
      (a.link ? ' · <a href="' + rssEsc(a.link) + '" target="_blank" rel="noopener">原文链接 ↗</a>' : '');
    const hero = $('#rssArticleHero');
    if (hero) {
      hero.innerHTML = '';
      if (a.cover) {
        const img = el('img');
        img.alt = '';
        img.onerror = () => { hero.hidden = true; };
        hero.appendChild(img);
        hero.hidden = false;
        localizeImage(img, a.cover, () => { hero.hidden = true; });
      } else {
        hero.hidden = true;
      }
    }
    await Store.ensureArticleBody(id);
    if (rssCurrentArticleId !== id) return; // 等待正文读取期间用户已切到别的文章
    const mode = a.translateMode || 'original';
    renderRssArticleBody(a, mode);
    $$('#rssModeSwitch button').forEach(b => b.classList.toggle('active', b.dataset.mode === mode));
    $('#rssModeSwitch').hidden = !(a.translatedHtml);
    renderRssFeeds();
  }

  function renderRssArticleBody(a, mode) {
    const box = $('#rssArticleBody');
    mode = mode || a.translateMode || 'original';
    if (mode === 'translated' && a.translatedHtml) {
      // 译文模式：只显示译文列
      const doc = new DOMParser().parseFromString(a.translatedHtml, 'text/html');
      const dst = Array.from(doc.querySelectorAll('.tr-dst')).map(n => '<p>' + n.innerHTML + '</p>').join('');
      box.innerHTML = '<div class="rss-translated">' + (dst || rssEsc(a.translatedText || '')) + '</div>';
    } else if (mode === 'dual' && a.translatedHtml) {
      box.innerHTML = a.translatedHtml;
    } else {
      box.innerHTML = '<div class="rss-original">' + (a.contentHtml || rssEsc(a.contentText || '')) + '</div>';
    }
    bindRssBodyLinks(box);
  }
  function bindRssBodyLinks(box) {
    box.querySelectorAll('a[href]').forEach(a => {
      a.setAttribute('target', '_blank');
      a.setAttribute('rel', 'noopener');
      a.onclick = (e) => { e.preventDefault(); ReaderAPI.openExternal(a.getAttribute('href')); };
    });
  }

  async function doRssTranslate() {
    const a = Store.article(rssCurrentArticleId);
    if (!a) return;
    await Store.ensureArticleBody(a.id);
    if (!Translator.configured()) { toast('请先在设置里填写翻译 API 配置'); switchView('settings'); return; }
    busy(true, '正在翻译全文…');
    rssStatus('翻译中：0 / ? 段（命中缓存不消耗 token）');
    try {
      const res = await Translator.translateArticle(a, (done, total, cachePhase) => {
        rssStatus('翻译中：' + done + ' / ' + total + ' 段' + (cachePhase ? '（查缓存）' : ''));
      });
      const mode = res.fromCache > 0 || true ? 'dual' : 'dual';
      Store.patchArticle(a.id, { translateMode: mode });
      renderRssArticleBody(Store.article(a.id), mode);
      $$('#rssModeSwitch button').forEach(b => b.classList.toggle('active', b.dataset.mode === mode));
      $('#rssModeSwitch').hidden = false;
      rssStatus('翻译完成：' + res.fromCache + ' 段命中缓存，失败 ' + res.failed + ' 段');
      toast('翻译完成');
    } catch (e) {
      rssStatus('翻译失败：' + rssEsc((e && e.message) || e));
      toast('翻译失败：' + ((e && e.message) || e));
    } finally { busy(false); }
  }

  /** 刷新是否进行中（手动与自动共用，避免两路叠加） */
  let rssRefreshing = false;

  async function doRssRefresh(opts) {
    opts = opts || {};
    const silent = !!opts.silent;
    if (rssRefreshing) return false;
    const feeds = Store.feeds().filter(f => f.enabled !== false);
    if (!feeds.length) { if (!silent) toast('请先添加订阅源'); return false; }
    rssRefreshing = true;
    if (!silent) busy(true, '正在抓取 RSS…');
    try {
      const r = await Rss.refreshAll((i, n, name) => {
        if (!silent) rssStatus('抓取 ' + i + ' / ' + n + '：' + rssEsc(name));
      });
      // 只在 RSS 视图当前可见时重绘，避免把用户从文章详情/其他视图弹走
      if (view === 'rss') renderRss();
      if (!silent) {
        rssStatus('抓取完成：新增 ' + r.added + ' 篇，更新 ' + r.updated + ' 篇' +
          (r.failed.length ? '，失败 ' + r.failed.length + ' 个源' : ''));
        toast('刷新完成');
      }
      return true;
    } catch (e) {
      if (!silent) rssStatus('抓取失败：' + rssEsc((e && e.message) || e));
      return false;
    } finally {
      rssRefreshing = false;
      if (!silent) busy(false);
    }
  }

  /** 启动 RSS 自动刷新调度器（幂等，设置变更后无需重启） */
  function startAutoRefresh() {
    if (!window.AutoRefresh) return;
    window.AutoRefresh.start({
      getSettings: () => Store.settings(),
      getLastAt: () => Number(Store.settings().rssAutoLastAt) || 0,
      setLastAt: (ts) => { Store.setSetting('rssAutoLastAt', ts); Store.saveNow && Store.saveNow(); applyRssRefreshSummary(); },
      isBusy: () => rssRefreshing,
      doSilentRefresh: () => doRssRefresh({ silent: true }),
      onLog: (msg) => { try { console.log('[阅书] RSS ' + msg); } catch (e) {} }
    });
  }

  function startMotivation() {
    if (!window.Motivation || !ReaderAPI.isElectron) return;
    window.Motivation.init();
    window.Motivation.start({
      getEnabled: () => Store.settings().motivationEnabled !== false,
      notify: (opts) => { try { ReaderAPI.notify(opts); } catch (e) {} },
      onLog: (msg) => { try { console.log('[阅书] 劝学 ' + msg); } catch (e) {} }
    });
    // 点击系统通知 → 切到书架（勋章通知则打开勋章页）
    try {
      ReaderAPI.onNotifyClick((type) => {
        if (type === 'badge') openBadges();
        else switchView('shelf');
      });
    } catch (e) {}
  }

  function renderFeedCategoryChecks(selectedIds) {
    const box = $('#rssFeedCats');
    if (!box) return;
    box.innerHTML = '';
    const sel = new Set(selectedIds || []);
    const cols = Store.collections(KIND_RSS);
    if (!cols.length) {
      box.appendChild(el('div', 'hint-text', '还没有分类；添加后会先放在「未分类」，可随时在左栏新建分类。'));
      return;
    }
    cols.forEach(c => {
      const row = el('label', 'check-row' + (sel.has(c.id) ? ' on' : ''));
      const cb = el('input'); cb.type = 'checkbox'; cb.checked = sel.has(c.id); cb.value = c.id;
      row.appendChild(cb);
      row.appendChild(colSwatch(c, 'sm'));
      row.appendChild(el('span', 'check-row-name', rssEsc(c.name)));
      box.appendChild(row);
    });
  }

  function openRssFeedDlg() {
    $('#rssFeedUrl').value = ''; $('#rssFeedName').value = '';
    const pre = (rssCurrentCategory && rssCurrentCategory !== UNCAT && Store.collection(rssCurrentCategory))
      ? [rssCurrentCategory] : [];
    renderFeedCategoryChecks(pre);
    openDlg('dlgRssFeed');
  }
  async function saveRssFeed() {
    const url = ($('#rssFeedUrl').value || '').trim();
    if (!/^https?:\/\//i.test(url)) { toast('请输入 http(s) 开头的 feed 地址'); return; }
    const name = ($('#rssFeedName').value || '').trim();
    const collectionIds = $$('#rssFeedCats input[type=checkbox]').filter(cb => cb.checked).map(cb => cb.value);
    busy(true, '正在读取订阅源…');
    try {
      const probe = await Rss.fetch({ url, title: name });
      const f = Store.addFeed({
        url, title: name || probe.title || url, siteUrl: probe.siteUrl,
        description: probe.description, collectionIds
      });
      rssCurrentCategory = null;
      // 立即抓一次该源
      const parsed = probe;
      parsed.articles.forEach(a => { a.feedId = f.id; Store.upsertArticle(a); });
      Store.updateFeed(f.id, { lastFetchedAt: Date.now(), lastError: '' });
      Store.saveNow && Store.saveNow();
      closeDlg();
      rssCurrentFeedId = f.id; rssCurrentArticleId = null;
      renderRss();
      toast('已添加，抓取 ' + parsed.articles.length + ' 篇');
    } catch (e) {
      toast('读取失败：' + ((e && e.message) || e));
    } finally { busy(false); }
  }

  // ---------------------------------------------------------------- 默认使用说明
  /**
   * Windows 版使用说明：
   * - 首次启动按常规导入路径放入书架；
   * - 之后每次启动对比文案版本，**只原地覆盖同名 md 文件内容**，
   *   不重新 register，书 id / 书签 / 笔记 / 阅读进度全部保留；
   * - 用户把说明移出书架后不会自动加回来。
   */
  async function ensureBuiltinGuide() {
    const G = globalThis.BUILTIN_GUIDE_DESKTOP;
    if (!G) return;
    const VER_KEY = 'ys_guide_version';
    const existing = Store.data.books.find(b => b.title === G.title);
    const buf = new TextEncoder().encode(G.text).buffer;
    if (existing) {
      Store.data.builtinGuideSeeded = true;
      let seen = null;
      try { seen = localStorage.getItem(VER_KEY); } catch (e) { /* ignore */ }
      if (String(seen) === String(G.version)) return;
      try {
        await ReaderAPI.saveBook(existing.id, 'md', buf);
        existing.size = buf.byteLength;
        Store.save();
        localStorage.setItem(VER_KEY, String(G.version));
      } catch (e) {
        console.warn('[阅书] 使用说明内容更新失败', e);
      }
      return;
    }
    try {
      const id = 'b_builtin_guide_win';
      await ReaderAPI.saveBook(id, 'md', buf);
      const cover = Parsers.generateCover(G.title, G.author, 'md');
      await ReaderAPI.saveCover(id, cover);
      Store.addBook({
        id, title: G.title, author: G.author, type: 'md', ext: 'md',
        fileName: G.fileName, size: buf.byteLength, cover
      });
      Store.data.builtinGuideSeeded = true;
      Store.save();
      try { localStorage.setItem(VER_KEY, String(G.version)); } catch (e) { /* ignore */ }
      renderShelf();
    } catch (e) {
      console.warn('[阅书] 默认使用说明注入失败', e);
    }
  }

  async function confirmDo(title, text, onOk) {
    if (await askConfirm(title, text)) onOk();
  }

  // ================================================================ 启动
  // 启动加载画面：幂等淡出并移除，任何情况下都不让用户卡在 loading
  function dismissSplash() {
    const sp = document.getElementById('splash');
    if (!sp || sp.dataset.dismissed) return;
    sp.dataset.dismissed = '1';
    sp.classList.add('fade-out');
    setTimeout(() => { if (sp.parentNode) sp.parentNode.removeChild(sp); }, 460);
  }

  async function start() {
    const splashStart = Date.now(); // 用于保证加载画面最短展示时长，避免一闪而过
    let opened = null;
    try {
      await Store.init();
      buildAccentPalette();
      buildBgChips();
      applySettings();
      bind();
      // 语音朗读 UI 接线（失败不影响主流程）
      try { if (window.TTSUI) window.TTSUI.init(); } catch (e) { console.warn('[阅书] 朗读初始化失败', e); }
      renderShelf();
      // 首次启动注入书架默认使用说明（异步，不阻塞首帧）
      ensureBuiltinGuide().catch(e => console.warn('[阅书] 默认说明初始化失败', e));
      renderDiscoverSources();
      ReaderAPI.dataDir().then(d => { $('#setDataDir').textContent = d; });
      // 网页便携版（双击 index.html，file:// 打开）首次提示
      if (!ReaderAPI.isElectron && ReaderAPI.isFileProtocol) {
        setTimeout(() => {
          const mode = ReaderAPI.storageMode();
          const msg = mode === 'memory'
            ? '网页便携版：当前浏览器不允许本地存储，书籍只在本次打开期间有效。建议改用 Chrome / Edge 打开。'
            : '网页便携版：书架与进度存在浏览器本地，清理浏览数据会丢失；书库下载受浏览器跨域限制。';
          toast(msg, 7000);
        }, 1400);
      }
      // 自动恢复上次阅读
      const s = Store.settings();
      const id = s.autoOpenLast ? (Store.data.lastBookId || (Store.books()[0] || {}).id) : null;
      if (id && Store.book(id)) {
        // 直接以阅读舞台为首帧，不再「先切书架 → 延迟 180ms → 再开书」的中转帧
        opened = Promise.resolve(openBook(id)).catch(() => {});
      }
      // 自动刷新上次阅读无需阻塞首屏，放在首帧之后异步进行
      startAutoRefresh();
      startMotivation();
      // 暴露给自动化冒烟测试
      window.__reader = {
        openBook, importFiles, switchView, openRssArticle, localizeImage, toast,
        Store, Parsers, Opds, AutoRefresh: window.AutoRefresh, Motivation: window.Motivation,
        openBadges, openCollectionDialog, openRssFeedDlg, openBooklistPick, renderShelf, renderRss, applySettings,
        LiveTiles, setRssManaging, closeRssManaging,
        get cur() { return cur; }
      };
      if (opened) await opened;
    } catch (e) {
      console.warn('[阅书] 启动异常', e);
    } finally {
      // 首屏数据就绪（或出错）后再淡出，避免露出未渲染的空壳；
      // 最短展示 ~300ms，既让格言可辨、又避免数据已就绪时白等
      const wait = Math.max(0, 300 - (Date.now() - splashStart));
      setTimeout(() => requestAnimationFrame(() => requestAnimationFrame(dismissSplash)), wait);
    }
  }
  // 兜底超时：极端情况下 8 秒后强制撤掉加载画面
  setTimeout(dismissSplash, 8000);

  // Store 补一个书签备注方法
  Store.updateBookmarkLabel = function (id, label) {
    const b = Store.data.bookmarks.find(x => x.id === id);
    if (b) { b.label = label; Store.save(); Store.emit(); }
  };

  document.addEventListener('DOMContentLoaded', start);
})();
