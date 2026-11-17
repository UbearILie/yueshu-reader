/* ==========================================================================
   阅书 Reader · 桌面端外壳行为层
   --------------------------------------------------------------------------
   职责：Ctrl+K 命令面板 / 阅读态专注 / 设置四分区 / 毛玻璃降级。
   设计约束：
   - 不重复实现业务动作：命令一律「点击现有 DOM 按钮」，复用 app.js 的绑定。
   - 不写 library.json：透明度偏好放独立 localStorage 键 ys_ui_transparency。
   - 不改阅读正文任何排版变量。
   ========================================================================== */
(function () {
  'use strict';

  var $ = function (s, r) { return (r || document).querySelector(s); };
  var $$ = function (s, r) { return Array.prototype.slice.call((r || document).querySelectorAll(s)); };
  var esc = function (s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  };
  var LS_GLASS = 'ys_ui_transparency';   // 'off' | 'on' | 未设置 = 跟随系统
  var LS_PANE = 'ys_settings_pane';

  function Store() { return window.Store || (window.__reader && window.__reader.Store) || null; }
  function reader() { return window.__reader || null; }

  /* ---------------------------------------------------------------- 降级 */
  function systemWantsOpaque() {
    try {
      if (window.matchMedia && window.matchMedia('(prefers-reduced-transparency: reduce)').matches) return true;
    } catch (e) { /* ignore */ }
    // Web 便携版 file:// 下磨砂不可靠，一律实色，避免半透明破面
    if (location.protocol === 'file:') return true;
    return false;
  }
  function applyGlass() {
    var pref = null;
    try { pref = localStorage.getItem(LS_GLASS); } catch (e) { /* ignore */ }
    var off = pref === 'off' || (pref !== 'on' && systemWantsOpaque());
    document.body.dataset.glass = off ? 'off' : 'on';
    var box = $('#setReduceTransparency');
    if (box) box.checked = off;
    return off;
  }
  function setGlassPref(off) {
    try { localStorage.setItem(LS_GLASS, off ? 'off' : 'on'); } catch (e) { /* ignore */ }
    applyGlass();
  }

  /* ------------------------------------------------------------ 专注阅读态 */
  function toggleFocus(force) {
    var on = typeof force === 'boolean' ? force : !document.body.classList.contains('focus-mode');
    document.body.classList.toggle('focus-mode', on);
    return on;
  }

  /* ------------------------------------------------------------ 设置四分区 */
  var PANES = ['reading', 'window', 'translate', 'voice'];
  function showPane(name) {
    if (PANES.indexOf(name) < 0) name = 'reading';
    $$('#settingsTabs button').forEach(function (b) { b.classList.toggle('active', b.dataset.pane === name); });
    $$('.settings-pane').forEach(function (p) { p.classList.toggle('active', p.dataset.pane === name); });
    try { localStorage.setItem(LS_PANE, name); } catch (e) { /* ignore */ }
  }
  function initSettingsTabs() {
    $$('#settingsTabs button').forEach(function (b) {
      b.onclick = function () { showPane(b.dataset.pane); };
    });
    var last = 'reading';
    try { last = localStorage.getItem(LS_PANE) || 'reading'; } catch (e) { /* ignore */ }
    showPane(last);
    var box = $('#setReduceTransparency');
    if (box) box.onchange = function () { setGlassPref(box.checked); };
  }

  /* -------------------------------------------------------------- 命令面板 */
  // 所有被移出常驻顶栏的动作，一条不少；执行方式统一为点击现有按钮。
  var COMMANDS = [
    { g: '阅读动作', id: 'btnToc', label: '显示 / 隐藏目录', keys: 'Ctrl+T', ico: 'i-toc' },
    { g: '阅读动作', id: 'btnSearch', label: '全文搜索', keys: 'Ctrl+F', ico: 'i-search' },
    { g: '阅读动作', id: 'btnAddBookmark', label: '添加书签', keys: 'Ctrl+B', ico: 'i-bookmark' },
    { g: '阅读动作', id: 'btnAddNote', label: '写笔记', keys: 'Ctrl+N', ico: 'i-note' },
    { g: '阅读动作', id: 'btnReadAloud', label: '语音朗读', keys: 'Ctrl+R', ico: 'i-volume' },
    { g: '阅读动作', id: 'btnReadFromSelection', label: '从选中文字开始朗读', keys: '', ico: 'i-select' },
    { g: '阅读动作', id: 'btnLocateReading', label: '定位到当前朗读的句子', keys: '', ico: 'i-locate' },
    { g: '阅读动作', id: 'btnPanel', label: '书签与笔记侧栏', keys: 'Ctrl+Shift+B', ico: 'i-panel' },
    { g: '阅读动作', id: 'btnThemeQuick', label: '切换深色 / 浅色', keys: 'Ctrl+D', ico: 'i-moon' },
    { g: '阅读动作', id: 'btnGoto', label: '跳转到指定位置', keys: 'Ctrl+L', ico: 'i-jump' },
    { g: '阅读动作', id: 'btnFontUp', label: '增大字号', keys: 'Ctrl+=', ico: 'i-plus' },
    { g: '阅读动作', id: 'btnFontDown', label: '减小字号', keys: 'Ctrl+-', ico: 'i-list' },
    { g: '阅读动作', id: 'btnPrevChapter', label: '上一章', keys: '←', ico: 'i-back' },
    { g: '阅读动作', id: 'btnNextChapter', label: '下一章', keys: '→', ico: 'i-forward' },
    { g: '阅读动作', id: 'btnExportNotes', label: '导出笔记为 Markdown', keys: '', ico: 'i-export' },
    { g: '阅读动作', id: 'btnFull', label: '全屏', keys: 'F11', ico: 'i-full' },
    { g: '阅读动作', id: 'btnBackShelf', label: '返回书架', keys: 'Esc', ico: 'i-shelf' },
    { g: '视图', view: 'shelf', label: '前往书架', keys: 'Ctrl+1', ico: 'i-shelf' },
    { g: '视图', view: 'discover', label: '前往书库', keys: 'Ctrl+2', ico: 'i-discover' },
    { g: '视图', view: 'rss', label: '前往 RSS 首页', keys: 'Ctrl+3', ico: 'i-rss' },
    { g: '常用', id: 'btnImport', label: '导入本地书籍', keys: 'Ctrl+O', ico: 'i-import' },
    { g: '常用', id: 'btnViewToggle', label: '书架网格 / 列表切换', keys: '', ico: 'i-grid' },
    { g: '常用', id: 'btnSettings', label: '打开设置', keys: 'Ctrl+,', ico: 'i-settings' },
    { g: '常用', id: 'btnHelp', label: '快捷键一览', keys: 'F1', ico: 'i-help' },
    { g: '常用', id: 'btnRssRefresh', label: '刷新全部 RSS 订阅', keys: '', ico: 'i-refresh' },
    { g: '常用', id: 'btnRssManageCategory', label: '管理 RSS 分类与归类', keys: '', ico: 'i-settings' },
    { g: '常用', id: 'btnRssAddFeed', label: '添加 RSS 订阅源', keys: '', ico: 'i-plus' },
    { g: '常用', id: 'btnRssTranslate', label: '翻译当前文章', keys: '', ico: 'i-translate' },
    { g: '常用', id: 'btnRssReadAloud', label: '朗读当前文章', keys: '', ico: 'i-volume' },
    { g: '常用', act: 'focus', label: '进入 / 退出专注阅读', keys: 'F9', ico: 'i-full' },
    { g: '常用', act: 'glass', label: '切换磨砂 / 实色外观', keys: '', ico: 'i-info' }
  ];

  var cmdOpen = false, cmdItems = [], cmdCursor = 0, cmdQuery = '';

  function buildDynamic(q) {
    var out = [], st = Store();
    if (!st || !q || q.length < 1) return out;
    var low = q.toLowerCase();
    try {
      (st.data.books || []).forEach(function (b) {
        if ((String(b.title || '') + ' ' + String(b.author || '')).toLowerCase().indexOf(low) >= 0) {
          out.push({ g: '书架', label: b.title, keys: String(b.author || ''), ico: 'i-book',
                     run: function () { var r = reader(); if (r) r.openBook(b.id); } });
        }
      });
    } catch (e) { /* ignore */ }
    try {
      (st.data.rssArticles || []).slice(0, 400).forEach(function (a) {
        if (String(a.title || '').toLowerCase().indexOf(low) >= 0) {
          out.push({ g: 'RSS 文章', label: a.title, keys: '文章', ico: 'i-rss',
                     run: function () { var r = reader(); if (r && r.openRssArticle) { r.switchView('rss'); r.openRssArticle(a.id); } } });
        }
      });
    } catch (e) { /* ignore */ }
    return out.slice(0, 12);
  }

  function renderCmd() {
    var box = $('#cmdResults');
    if (!box) return;
    var q = cmdQuery.trim().toLowerCase();
    var base = q
      ? COMMANDS.filter(function (c) {
          return (c.label + ' ' + (c.keys || '') + ' ' + c.g).toLowerCase().indexOf(q) >= 0;
        })
      : COMMANDS;
    var dyn = buildDynamic(q);
    cmdItems = base.concat(dyn);
    cmdCursor = 0;
    if (!cmdItems.length) {
      box.innerHTML = '<div class="cmd-empty">没有匹配的命令或内容</div>';
      return;
    }
    var html = '', lastG = '';
    cmdItems.forEach(function (c, i) {
      if (c.g !== lastG) { html += '<div class="cmd-group">' + esc(c.g) + '</div>'; lastG = c.g; }
      html += '<button class="cmd-item' + (i === 0 ? ' cursor' : '') + '" data-idx="' + i + '">' +
        '<svg class="ico sm"><use href="#' + esc(c.ico || 'i-command') + '"/></svg>' +
        '<span class="cmd-label">' + esc(c.label) + '</span>' +
        (c.keys ? '<span class="cmd-keys">' + esc(c.keys) + '</span>' : '') + '</button>';
    });
    box.innerHTML = html;
    $$('.cmd-item', box).forEach(function (el) {
      el.onmouseenter = function () { setCursor(Number(el.dataset.idx)); };
      el.onclick = function () { setCursor(Number(el.dataset.idx)); execCmd(); };
    });
  }

  function setCursor(i) {
    if (!cmdItems.length) return;
    cmdCursor = (i + cmdItems.length) % cmdItems.length;
    $$('.cmd-item').forEach(function (el, k) { el.classList.toggle('cursor', k === cmdCursor); });
    var cur = $$('.cmd-item')[cmdCursor];
    if (cur && cur.scrollIntoView) cur.scrollIntoView({ block: 'nearest' });
  }

  function openCmd() {
    var p = $('#cmdPalette');
    if (!p) return;
    cmdOpen = true; cmdQuery = '';
    var inp = $('#cmdInput'); if (inp) inp.value = '';
    p.classList.add('open'); p.setAttribute('aria-hidden', 'false');
    renderCmd();
    setTimeout(function () { if (inp) inp.focus(); }, 20);
  }
  function closeCmd() {
    var p = $('#cmdPalette');
    if (!p) return;
    cmdOpen = false;
    p.classList.remove('open'); p.setAttribute('aria-hidden', 'true');
    var inp = $('#cmdInput'); if (inp) inp.blur();
  }
  function execCmd() {
    var c = cmdItems[cmdCursor];
    if (!c) return;
    closeCmd();
    if (c.run) { c.run(); return; }
    if (c.act === 'focus') { toggleFocus(); return; }
    if (c.act === 'glass') {
      var off = document.body.dataset.glass !== 'off';
      setGlassPref(off);
      if (window.__reader && window.__reader.toast) window.__reader.toast(off ? '已切换为实色外观' : '已切换为磨砂外观');
      return;
    }
    if (c.view) {
      var r = reader();
      if (r && r.switchView) r.switchView(c.view);
      else { var nav = document.getElementById('nav' + c.view.charAt(0).toUpperCase() + c.view.slice(1)); if (nav) nav.click(); }
      return;
    }
    if (c.id) {
      var el = document.getElementById(c.id);
      if (el) el.click();
    }
  }

  /* ---------------------------------------------------------------- 键盘 */
  function onKeyCapture(e) {
    var k = e.key;
    var ctrl = e.ctrlKey || e.metaKey;
    // 命令面板自身键盘
    if (cmdOpen) {
      if (k === 'Escape') { e.preventDefault(); e.stopPropagation(); closeCmd(); return; }
      if (k === 'ArrowDown') { e.preventDefault(); e.stopPropagation(); setCursor(cmdCursor + 1); return; }
      if (k === 'ArrowUp') { e.preventDefault(); e.stopPropagation(); setCursor(cmdCursor - 1); return; }
      if (k === 'Enter') { e.preventDefault(); e.stopPropagation(); execCmd(); return; }
      return;
    }
    if (ctrl && (k === 'k' || k === 'K')) {
      e.preventDefault(); e.stopPropagation(); openCmd(); return;
    }
    if (k === 'F9') { e.preventDefault(); e.stopPropagation(); toggleFocus(); return; }
    // 专注态下 Esc 先退出专注，不要直接被 app.js 处理成「返回书架」
    if (k === 'Escape' && document.body.classList.contains('focus-mode')) {
      e.preventDefault(); e.stopPropagation(); toggleFocus(false); return;
    }
  }

  /* ---------------------------------------------------------------- 初始化 */
  function init() {
    applyGlass();
    initSettingsTabs();
    var cmd = $('#btnCommand');
    if (cmd) cmd.onclick = function () { cmdOpen ? closeCmd() : openCmd(); };
    var inp = $('#cmdInput');
    if (inp) inp.oninput = function () { cmdQuery = inp.value || ''; renderCmd(); };
    document.addEventListener('keydown', onKeyCapture, true);
    try {
      if (window.matchMedia) {
        var mq = window.matchMedia('(prefers-reduced-transparency: reduce)');
        if (mq.addEventListener) mq.addEventListener('change', applyGlass);
      }
    } catch (e) { /* ignore */ }
    // 供冒烟测试与验收脚本调用
    window.YueShuShell = {
      commands: COMMANDS,
      open: openCmd, close: closeCmd, isOpen: function () { return cmdOpen; },
      setCursor: setCursor, exec: execCmd, items: function () { return cmdItems; },
      toggleFocus: toggleFocus, applyGlass: applyGlass, showPane: showPane
    };
  }

  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', init);
  else init();
})();
