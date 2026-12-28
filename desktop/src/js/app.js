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
  }

  // ================================================================ 设置
  function isDark() {
    const t = Store.settings().theme;
    return t === 'dark' || (t === 'system' && window.matchMedia && matchMedia('(prefers-color-scheme: dark)').matches);
  }
  function applySettings() {
    const s = Store.settings();
    document.body.dataset.ui = isDark() ? 'dark' : 'light';
    document.body.dataset.bg = s.readerBg;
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
  function switchView(v) {
    // 离开阅读类视图时停止朗读，避免声音与界面不一致
    if (view && view !== v && (view === 'reader' || view === 'rss')) {
      try { if (window.TTSUI) window.TTSUI.stopReadAloud(); } catch (e) { /* ignore */ }
    }
    // 劝学：离开阅读页结算本次会话；仅读书计时，切到 RSS/书架不算
    if (view === 'reader' && v !== 'reader') {
      try { if (window.Motivation) window.Motivation.sessionEnd(); } catch (e) {}
    }
    view = v;
    document.body.dataset.view = v;
    $$('.view').forEach(x => x.classList.toggle('active', x.id === 'view-' + v));
    $$('.nav-item').forEach(b => b.classList.toggle('active', b.dataset.view === v));
    $('#readerActions').hidden = (v !== 'reader');
    if (v === 'shelf') renderShelf();
    if (v === 'discover') renderDiscoverSources();
    if (v === 'rss') { renderRss(); if (window.AutoRefresh) window.AutoRefresh.checkNow(); }
    if (v !== 'reader') ReaderAPI.setTitle('');
  }

  // ================================================================ 书架
  function renderShelf() {
    const q = ($('#shelfSearch').value || '').trim().toLowerCase();
    const books = Store.books().filter(b =>
      !q || (b.title || '').toLowerCase().includes(q) || (b.author || '').toLowerCase().includes(q));
    const grid = $('#shelfGrid');
    grid.innerHTML = '';
    renderContinueCard();
    $('#shelfEmpty').hidden = books.length > 0 || Store.data.books.length > 0;
    $('#shelfStats').textContent = '共 ' + Store.data.books.length + ' 本' +
      (q ? ' · 匹配 ' + books.length + ' 本' : '') + ' · 最近阅读优先';
    books.forEach(b => {
      const card = el('div', 'book-card');
      const ratio = Math.max(0, Math.min(1, (b.progress && b.progress.ratio) || 0));
      const cover = el('div', 'book-cover');
      if (b.cover) { const img = el('img'); img.src = b.cover; img.alt = b.title; cover.appendChild(img); }
      else { const img = el('img'); img.src = Parsers.generateCover(b.title, b.author, b.type); cover.appendChild(img); }
      cover.appendChild(el('span', 'badge', b.type.toUpperCase()));
      const tr = el('div', 'progress-track');
      const fl = el('div', 'progress-fill'); fl.style.width = (ratio * 100).toFixed(1) + '%'; tr.appendChild(fl);
      cover.appendChild(tr);
      const meta = el('div', 'book-meta');
      meta.appendChild(el('div', 'book-title', Parsers.escapeHtml(b.title)));
      meta.appendChild(el('div', 'book-author', Parsers.escapeHtml(b.author || '未知作者')));
      meta.appendChild(el('div', 'book-progress', (ratio > 0 ? '已读 ' + Math.round(ratio * 100) + '%' : '未开始') + ' · ' + fmtTime(b.lastRead)));
      card.appendChild(cover); card.appendChild(meta);
      card.onclick = () => openBook(b.id);
      card.oncontextmenu = (e) => {
        e.preventDefault();
        showCardMenu(e, b);
      };
      grid.appendChild(card);
    });
  }

  /** 首屏「继续阅读」：最近读过的那本，点一下直接回到上次的句子 */
  function renderContinueCard() {
    const card = $('#continueCard');
    if (!card) return;
    const id = Store.data.lastBookId;
    const b = id ? Store.book(id) : null;
    const label = $('#shelfSectionLabel');
    if (label) label.textContent = b ? '全部藏书' : '书架';
    if (!b) { card.hidden = true; return; }
    card.hidden = false;
    const ratio = Math.max(0, Math.min(1, (b.progress && b.progress.ratio) || 0));
    card.innerHTML =
      '<img class="continue-cover" alt="" data-cover="1">' +
      '<div class="continue-info">' +
        '<div class="continue-eyebrow">继续阅读</div>' +
        '<div class="continue-title">' + Parsers.escapeHtml(b.title) + '</div>' +
        '<div class="continue-meta">' + Parsers.escapeHtml(b.author || '未知作者') +
          ' · 已读 ' + Math.round(ratio * 100) + '% · ' + fmtTime(b.lastRead) + '</div>' +
        '<div class="continue-track"><i style="width:' + (ratio * 100).toFixed(1) + '%"></i></div>' +
      '</div><div class="continue-go">继续 →</div>';
    const img = card.querySelector('[data-cover]');
    if (img) img.src = b.cover || Parsers.generateCover(b.title, b.author, b.type);
    card.onclick = () => openBook(b.id);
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
    const menu = el('div', 'selection-bar');
    const mk = (label, fn) => {
      const btn = el('button', '', label);
      btn.onclick = () => { menu.remove(); fn(); };
      return btn;
    };
    menu.appendChild(mk('打开', () => openBook(b.id)));
    menu.appendChild(mk('重命名…', () => renameBook(b)));
    menu.appendChild(mk('从书架移除', async () => {
      const ok = await askConfirm('移除书籍', '确定从书架移除《' + b.title + '》？文件与书签、笔记会一并删除。');
      if (!ok) return;
      await ReaderAPI.deleteBookFile(b.id, b.ext);
      await ReaderAPI.deleteCover(b.id);
      Store.removeBook(b.id);
      renderShelf(); toast('已移除');
    }));
    menu.style.left = Math.min(e.clientX, innerWidth - 240) + 'px';
    menu.style.top = Math.min(e.clientY, innerHeight - 60) + 'px';
    document.body.appendChild(menu);
    const off = (ev) => { if (!menu.contains(ev.target)) { menu.remove(); document.removeEventListener('mousedown', off); } };
    setTimeout(() => document.addEventListener('mousedown', off), 0);
  }

  async function renameBook(b) {
    const name = window.prompt('输入新书名', b.title);
    if (name && name.trim()) { Store.updateBook(b.id, { title: name.trim() }); renderShelf(); }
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
        const cover = parsed.cover || Parsers.generateCover(parsed.title, parsed.author, type);
        await ReaderAPI.saveCover(id, cover);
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
      ['Ctrl + ,', '阅读设置'], ['Ctrl + 1', '回到书架'], ['Ctrl + Shift + D', '打开书库'],
      ['Ctrl + K', '命令面板（搜索书籍、文章与全部功能）'],
      ['Ctrl + 3', '前往 RSS 首页'], ['F9', '进入 / 退出专注阅读'],
      ['F11', '全屏'], ['F1', '快捷键一览'], ['Esc', '关闭对话框 / 返回书架'],
      ['选中文字', '浮动工具条：复制 / 书签 / 笔记 / 高亮'],
      ['拖拽文件到窗口', '批量导入 EPUB / PDF / TXT / MD']
    ];
    $('#helpBody').innerHTML = '<div class="kbd-grid">' + rows.map(([k, v]) =>
      '<div class="kbd-row"><span>' + Parsers.escapeHtml(v) + '</span><kbd>' + Parsers.escapeHtml(k) + '</kbd></div>').join('') + '</div>' +
      '<p class="hint-text" style="margin-top:16px;line-height:1.8">提示：正文里点鼠标右键可呼出选中工具条；书架上右键书籍可重命名或移除。窗口大小与位置会在退出时自动记住。</p>';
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
    'settings': () => openDlg('dlgSettings'),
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
    'about': () => toast('阅书 Reader 桌面版 v1.9.3 · EPUB / PDF / TXT / MD', 3500)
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
        '1': () => switchView('shelf'), '2': () => switchView('discover'),
        '3': () => switchView('rss'),
        '=': () => changeFont(1), '+': () => changeFont(1), '-': () => changeFont(-1)
      };
      if (e.shiftKey && k.toLowerCase() === 'd') { switchView('discover'); e.preventDefault(); return; }
      const fn = map[k.toLowerCase()];
      if (fn) { e.preventDefault(); fn(); return; }
      return;
    }
    if (k === 'F11') { e.preventDefault(); ReaderAPI.toggleFullscreen(); return; }
    if (k === 'F1') { e.preventDefault(); MENU_ACTIONS.help(); return; }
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
    $('#navShelf').onclick = () => switchView('shelf');
    $('#navDiscover').onclick = () => switchView('discover');
    $('#btnSettings').onclick = () => { ReaderAPI.dataDir().then(d => { $('#setDataDir').textContent = d; }); openDlg('dlgSettings'); };
    $('#btnHelp').onclick = MENU_ACTIONS.help;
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
    const btnCat = $('#btnRssManageCategory');
    if (btnCat) btnCat.onclick = openRssCategoryDlg;
    const btnCatAdd = $('#btnRssCatAdd');
    if (btnCatAdd) btnCatAdd.onclick = addRssCategory;
    const catNew = $('#rssCatNew');
    if (catNew) catNew.onkeydown = (e) => { if (e.key === 'Enter') addRssCategory(); };
    $('#btnRssBack').onclick = () => { rssCurrentArticleId = null; renderRssList(); renderRssFeeds(); renderRssCategories(); };
    $('#btnRssTranslate').onclick = doRssTranslate;
    $$('#rssModeSwitch button').forEach(b => b.onclick = () => {
      const a = Store.article(rssCurrentArticleId);
      if (!a || !a.translatedHtml) return;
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
  let rssCurrentCategory = null;    // null=全部分类

  function rssStatus(msg) { $('#rssStatus').innerHTML = msg || ''; }
  function rssEsc(s) {
    return String(s == null ? '' : s).replace(/[&<>"]/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch]));
  }
  function rssTime(ts) {
    if (!ts) return '';
    const d = new Date(ts);
    return (d.getMonth() + 1) + '/' + d.getDate() + ' ' + d.toTimeString().slice(0, 5);
  }

  /** 分类列表：全部 + 内置七类 + 用户自定义；计数按分类统计 */
  function renderRssCategories() {
    const box = $('#rssCategoryList');
    if (!box) return;
    box.innerHTML = '';
    const mk = (name, label, count) => {
      const item = el('button', 'rss-cat-item' + (rssCurrentCategory === name ? ' active' : ''));
      item.innerHTML = '<span class="rss-cat-name">' + rssEsc(label) + '</span>' +
        '<span class="rss-feed-count">' + count + '</span>';
      item.onclick = () => {
        rssCurrentCategory = (rssCurrentCategory === name ? null : name);
        rssCurrentFeedId = null;
        rssCurrentArticleId = null;
        renderRss();
      };
      box.appendChild(item);
    };
    mk(null, '全部文章', Store.articles().length);
    Store.categories().forEach(c => mk(c, c, Store.articles(null, c).length));
    const unc = Store.articles(null, '未分类').length;
    if (unc) mk('未分类', '未分类', unc);
  }

  function renderRssFeeds() {
    const box = $('#rssFeedList');
    box.innerHTML = '';
    // 当前分类下的订阅源；切换分类时订阅源列表同步收窄
    let feeds = Store.feeds();
    if (rssCurrentCategory) {
      feeds = feeds.filter(f => Store.categoryOf(f) === rssCurrentCategory);
    }
    const all = el('button', 'rss-feed-item' + (rssCurrentFeedId === null ? ' active' : ''));
    all.innerHTML = '<span class="rss-feed-name">' +
      (rssCurrentCategory ? '全部「' + rssEsc(rssCurrentCategory) + '」' : '全部订阅源') +
      '</span><span class="rss-feed-count">' + Store.articles(null, rssCurrentCategory).length + '</span>';
    all.onclick = () => { rssCurrentFeedId = null; rssCurrentArticleId = null; renderRss(); };
    box.appendChild(all);
    feeds.forEach(f => {
      const item = el('div', 'rss-feed-item' + (rssCurrentFeedId === f.id ? ' active' : ''));
      const main = el('button', 'rss-feed-main');
      main.innerHTML = '<span class="rss-feed-name">' + rssEsc(f.title || f.url) + '</span>' +
        '<span class="rss-feed-count">' + Store.articles(f.id).length + '</span>';
      main.onclick = () => { rssCurrentFeedId = f.id; rssCurrentArticleId = null; renderRss(); };
      const star = el('button', 'rss-feed-star' + (f.recommended ? ' on' : ''), f.recommended ? '★' : '☆');
      star.title = f.recommended ? '取消推荐（不再优先进头条）' : '设为推荐源（优先在头条出现）';
      star.onclick = (ev) => {
        ev.stopPropagation();
        const on = !f.recommended;
        Store.setFeedRecommended(f.id, on);
        renderRssFeeds();
        toast(on ? '已设为推荐源，头条将优先考虑' : '已取消推荐');
      };
      const del = el('button', 'rss-feed-del', '×');
      del.title = '删除订阅源';
      del.onclick = (ev) => {
        ev.stopPropagation();
        confirmDo('删除订阅源', '删除「' + (f.title || f.url) + '」及其所有文章？', () => {
          Store.removeFeed(f.id);
          if (rssCurrentFeedId === f.id) rssCurrentFeedId = null;
          renderRss(); toast('已删除');
        });
      };
      item.appendChild(main); item.appendChild(star); item.appendChild(del);
      if (f.lastError) item.title = '抓取失败：' + f.lastError;
      box.appendChild(item);
    });
  }

  function renderRssList() {
    $('#rssArticle').hidden = true;
    $('#rssArticleTools').hidden = true;
    $('#btnRssBack').hidden = true;
    $('#rssTitle').textContent = rssCurrentFeedId
      ? (Store.feed(rssCurrentFeedId)?.title || 'RSS')
      : (rssCurrentCategory ? '分类：' + rssCurrentCategory : '全部文章');
    const list = $('#rssList');
    list.innerHTML = '';
    const articles = Store.articles(rssCurrentFeedId, rssCurrentCategory);
    const fp = $('#rssFrontPage');
    // 未选分类、未选订阅源、未打开文章时展示新闻首页；其余情况沿用按时间排列的列表
    const showFront = !rssCurrentFeedId && !rssCurrentCategory && !rssCurrentArticleId &&
                      !!window.FrontPage && !!fp && articles.length > 0;
    if (fp) fp.hidden = !showFront;
    list.hidden = showFront;
    if (showFront) {
      $('#rssTitle').textContent = '今日头条';
      try {
        window.FrontPage.render(fp, articles, {
          feedOf: (id) => Store.feed(id),
          categoryOf: (fid) => (Store.feed(fid) || {}).category || '未分类',
          recommendedIds: Store.recommendedIds(),
          localize: localizeImage,
          onOpen: (id) => openRssArticle(id)
        });
      } catch (e) {
        console.warn('[阅书] 新闻首页渲染失败，已回退列表', e);
        fp.hidden = true; list.hidden = false;
      }
      return;
    }
    if (!articles.length) {
      list.appendChild(el('div', 'rss-empty',
        rssCurrentCategory
          ? '「' + rssEsc(rssCurrentCategory) + '」下还没有文章，点左下角「↻ 刷新全部」抓一次。'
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
      if (a.translatedText) body.appendChild(el('span', 'rss-badge', '已翻译'));
      card.appendChild(body);
      card.onclick = () => openRssArticle(a.id);
      list.appendChild(card);
    });
  }

  function renderRss() {
    renderRssCategories();
    renderRssFeeds();
    renderRssList();
  }

  function openRssArticle(id) {
    const a = Store.article(id);
    if (!a) return;
    // 打开新文章时结束上一篇的朗读，避免声音与正文对不上
    try { if (window.TTSUI) window.TTSUI.stopReadAloud(); } catch (e) { /* ignore */ }
    rssCurrentArticleId = id;
    if (!a.read) Store.patchArticle(id, { read: true });
    $('#rssList').hidden = true;
    if ($('#rssFrontPage')) $('#rssFrontPage').hidden = true;
    $('#rssArticle').hidden = false;
    $('#rssArticleTools').hidden = false;
    $('#btnRssBack').hidden = false;
    $('#rssTitle').textContent = a.title;
    $('#rssArticleTitle').textContent = a.title;
    const feed = Store.feed(a.feedId);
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
    if (!Translator.configured()) { toast('请先在设置里填写翻译 API 配置'); openDlg('dlgSettings'); return; }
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

  function fillCategorySelect(sel, selected) {
    if (!sel) return;
    const opts = ['未分类'].concat(Store.categories());
    sel.innerHTML = opts.map(c => '<option value="' + rssEsc(c) + '"' +
      (c === (selected || '未分类') ? ' selected' : '') + '>' + rssEsc(c) + '</option>').join('');
  }

  function openRssFeedDlg() {
    $('#rssFeedUrl').value = ''; $('#rssFeedName').value = '';
    fillCategorySelect($('#rssFeedCategory'), rssCurrentCategory || '未分类');
    openDlg('dlgRssFeed');
  }
  async function saveRssFeed() {
    const url = ($('#rssFeedUrl').value || '').trim();
    if (!/^https?:\/\//i.test(url)) { toast('请输入 http(s) 开头的 feed 地址'); return; }
    const name = ($('#rssFeedName').value || '').trim();
    const category = ($('#rssFeedCategory')?.value || '未分类').trim();
    busy(true, '正在读取订阅源…');
    try {
      const probe = await Rss.fetch({ url, title: name });
      const f = Store.addFeed({ url, title: name || probe.title || url, siteUrl: probe.siteUrl, description: probe.description, category });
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

  // ---------------------------------------------------------------- 分类管理
  function openRssCategoryDlg() {
    $('#rssCatNew').value = '';
    renderRssCatManage();
    renderRssCatFeeds();
    openDlg('dlgRssCategory');
  }

  function renderRssCatManage() {
    const box = $('#rssCatManage');
    if (!box) return;
    box.innerHTML = '';
    Store.categories().forEach(c => {
      const row = el('div', 'rss-cat-row');
      row.innerHTML = '<span class="rss-cat-row-name">' + rssEsc(c) + '</span>' +
        (Store.isBuiltinCategory(c)
          ? '<span class="rss-cat-tag">内置</span>'
          : '<span class="rss-cat-tag custom">自定义</span>');
      const rename = el('button', 'tb sq', '');
      rename.title = '重命名';
      rename.innerHTML = '<svg class="ico sm"><use href="#i-note"/></svg>';
      rename.onclick = () => {
        const next = window.prompt('把分类「' + c + '」改名为：', c);
        if (next == null) return;
        if (Store.renameCategory(c, next.trim())) {
          if (rssCurrentCategory === c) rssCurrentCategory = next.trim();
          renderRssCatManage(); renderRssCatFeeds(); renderRss();
          toast('分类已改名');
        } else toast('改名失败：名称为空或与其他分类重复');
      };
      const del = el('button', 'tb sq', '×');
      del.title = '删除分类';
      del.onclick = () => {
        confirmDo('删除分类', '删除「' + c + '」？归属它的订阅源会移回「未分类」，不会被删除。', () => {
          Store.removeCategory(c);
          if (rssCurrentCategory === c) rssCurrentCategory = null;
          renderRssCatManage(); renderRssCatFeeds(); renderRss();
          toast('已删除分类');
        });
      };
      row.appendChild(rename); row.appendChild(del);
      box.appendChild(row);
    });
  }

  function renderRssCatFeeds() {
    const box = $('#rssCatFeeds');
    if (!box) return;
    box.innerHTML = '';
    const options = ['未分类'].concat(Store.categories());
    Store.feeds().forEach(f => {
      const row = el('div', 'rss-cat-feed-row');
      const name = el('span', 'rss-cat-feed-name', f.title || f.url);
      name.title = f.url;
      const sel = document.createElement('select');
      sel.className = 'rss-cat-feed-sel';
      sel.innerHTML = options.map(c => '<option value="' + rssEsc(c) + '"' +
        (c === Store.categoryOf(f) ? ' selected' : '') + '>' + rssEsc(c) + '</option>').join('');
      sel.onchange = () => {
        Store.setFeedCategory(f.id, sel.value);
        renderRss();
        toast('已归入「' + sel.value + '」');
      };
      row.appendChild(name); row.appendChild(sel);
      box.appendChild(row);
    });
    if (!Store.feeds().length) box.appendChild(el('div', 'hint-text', '还没有订阅源。'));
  }

  function addRssCategory() {
    const v = ($('#rssCatNew').value || '').trim();
    if (!v) { toast('请输入分类名称'); return; }
    if (Store.addCategory(v)) {
      $('#rssCatNew').value = '';
      renderRssCatManage(); renderRssCatFeeds(); renderRss();
      toast('已新建分类「' + v + '」');
    } else toast('新建失败：名称为空或与已有分类重复');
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
        openBadges, get cur() { return cur; }
      };
      if (opened) await opened;
    } catch (e) {
      console.warn('[阅书] 启动异常', e);
    } finally {
      // 首屏数据就绪（或出错）后再淡出，避免露出未渲染的空壳；
      // 同时保证最短展示 ~700ms，让格言可读、避免加载过快时一闪而过
      const wait = Math.max(0, 700 - (Date.now() - splashStart));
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
