/**
 * 朗读 UI 接线（渲染进程）
 * 独立模块：绑定朗读按钮、悬浮控制条、设置区；当前句高亮与定位；断点续播。
 * 依赖：window.ReaderAPI, window.Store, window.ReadAloudAPI。
 */
(function () {
  'use strict';
  const $ = (s) => document.querySelector(s);
  const RA = () => window.ReadAloudAPI;
  let reader = null;
  let voicesData = null;
  let ready = false;

  // 当前朗读句在正文里的 Range（供高亮与定位共用）
  let currentRange = null;
  let fallbackEl = null;
  const HL_NAME = 'tts-current';

  function settings() { return window.Store.settings(); }
  function toast(msg) {
    const t = $('#toast');
    if (!t) return;
    t.textContent = msg; t.hidden = false;
    clearTimeout(t._ttsTimer);
    t._ttsTimer = setTimeout(() => { t.hidden = true; }, 2600);
  }

  // ---------------------------------------------------------------- 正文 / 文本映射
  /** 当前正在显示的正文根节点（RSS 视图优先） */
  function visibleRoot() {
    const rss = $('#rssArticle');
    if (rss && !rss.hidden) {
      const b = $('#rssArticleBody');
      if (b) return b;
    }
    const rc = $('#readerContent');
    if (rc && rc.offsetParent !== null) return rc;
    return null;
  }

  // 从当前视图抽取朗读文本
  function currentText() {
    const rssArticle = $('#rssArticle');
    if (rssArticle && !rssArticle.hidden) {
      const body = $('#rssArticleBody');
      const title = $('#rssArticleTitle');
      if (body) {
        const clone = body.cloneNode(true);
        clone.querySelectorAll('a, .rss-badge, button, script, style').forEach(n => n.remove());
        let text = (clone.innerText || clone.textContent || '').replace(/\s+/g, ' ').trim();
        if (!text) text = (body.innerText || body.textContent || '').trim();
        return [(title ? title.textContent + '。' : '') + text];
      }
    }
    const rc = $('#readerContent');
    if (rc && rc.offsetParent !== null) {
      const text = rc.innerText || rc.textContent || '';
      return [text];
    }
    return [];
  }

  /** 内容指纹：同一本书/同一篇文章才允许续播 */
  function sourceKeyOf(text) {
    const root = visibleRoot();
    const scope = root ? (root.id || 'body') : 'none';
    return scope + '|' + text.length + '|' + String(text).slice(0, 100);
  }

  /**
   * 建立「规范化正文文本 -> DOM 文本节点位置」的映射。
   * 不改动 DOM，因此不会破坏用户划线、搜索命中、翻译对照等已有结构。
   */
  function buildTextMap(root) {
    const walker = document.createTreeWalker(root, NodeFilter.SHOW_TEXT, null);
    const map = [];      // map[i] = {node, offset}，对应 norm 的第 i 个字符
    let norm = '';
    let node;
    const skip = /^(SCRIPT|STYLE|NOSCRIPT|SELECT|BUTTON|TEXTAREA)$/;
    while ((node = walker.nextNode())) {
      const p = node.parentElement;
      if (p && skip.test(p.tagName)) continue;
      const raw = node.nodeValue || '';
      for (let i = 0; i < raw.length; i++) {
        const ch = raw[i];
        if (/\s/.test(ch)) {
          if (norm.length && norm[norm.length - 1] !== ' ') {
            norm += ' '; map.push({ node, offset: i });
          }
        } else {
          norm += ch; map.push({ node, offset: i });
        }
      }
    }
    return { norm, map };
  }

  function normalize(s) { return String(s || '').replace(/\s+/g, ' ').trim(); }

  /**
   * 用户选区的起点在正文规范化文本中的字符偏移。
   * 与 buildTextMap() 共用同一套「文本 -> DOM 节点」映射，
   * 因此从该偏移截出的朗读文本，高亮与定位都能对回原文位置。
   */
  function selectionStartOffset() {
    const root = visibleRoot();
    const sel = (window.getSelection && window.getSelection()) || null;
    if (!root || !sel || !sel.rangeCount || sel.isCollapsed) return -1;
    const r = sel.getRangeAt(0);
    if (!root.contains(r.startContainer)) return -1;
    const built = buildTextMap(root);
    let node = r.startContainer, offset = r.startOffset;
    if (node && node.nodeType !== 3) {
      const child = node.childNodes[offset];
      node = child || node;
      offset = child ? 0 : offset;
    }
    for (let i = 0; i < built.map.length; i++) {
      const m = built.map[i];
      if (m.node === node && m.offset >= offset) return i;
    }
    for (let i = built.map.length - 1; i >= 0; i--) {
      if (built.map[i].node === node) return i + 1;
    }
    return -1;
  }

  // 点按钮时浏览器可能折叠选区，先记住最后一次有效起点
  let lastSelectionOffset = -1;
  function rememberSelection() {
    const off = selectionStartOffset();
    if (off >= 0) lastSelectionOffset = off;
  }

  function clearHighlight() {
    if (window.CSS && CSS.highlights) {
      try { CSS.highlights.delete(HL_NAME); } catch (e) { /* ignore */ }
    }
    if (fallbackEl) {
      try { fallbackEl.classList.remove('tts-current-para'); } catch (e) { /* ignore */ }
      fallbackEl = null;
    }
    currentRange = null;
  }

  /** 依据当前朗读句文本，在正文里定位并加底色 */
  function highlightSentence(sentence) {
    clearHighlight();
    const root = visibleRoot();
    if (!root || !sentence) return;
    let needle = normalize(sentence);
    if (!needle) return;
    const built = buildTextMap(root);
    let pos = built.norm.indexOf(needle);
    // 超长硬切 / 对照译文差异时，退而用前 12 字定位
    if (pos < 0 && needle.length > 12) {
      needle = needle.slice(0, 12);
      pos = built.norm.indexOf(needle);
    }
    if (pos < 0 || !built.map.length) return;
    const a = built.map[pos];
    const b = built.map[Math.min(pos + needle.length - 1, built.map.length - 1)];
    if (!a || !b) return;
    try {
      const range = document.createRange();
      range.setStart(a.node, a.offset);
      range.setEnd(b.node, Math.min(b.offset + 1, b.node.nodeValue.length));
      currentRange = range;
      if (window.CSS && CSS.highlights && window.Highlight) {
        CSS.highlights.set(HL_NAME, new Highlight(range));
        return;
      }
      // 兜底：不支持 Custom Highlight 时给所在段落加底色
      let el = a.node.nodeType === 3 ? a.node.parentElement : a.node;
      while (el && el !== root && !/^(P|DIV|H[1-6]|LI|BLOCKQUOTE|SECTION)$/i.test(el.tagName)) {
        el = el.parentElement;
      }
      if (el && el !== root) { el.classList.add('tts-current-para'); fallbackEl = el; }
    } catch (e) { /* 映射越界时不影响朗读 */ }
  }

  /** 定位按钮：把当前朗读句滚到视口中间 */
  function locateCurrent() {
    if (!reader || !reader.hasSession()) { toast('当前没有正在朗读的内容'); return; }
    if (!currentRange) highlightSentence(reader.currentText());
    if (!currentRange) { toast('未能定位到朗读位置'); return; }
    let el = currentRange.startContainer;
    if (el && el.nodeType === 3) el = el.parentElement;
    if (!el) { toast('未能定位到朗读位置'); return; }
    try {
      el.scrollIntoView({ behavior: 'smooth', block: 'center', inline: 'nearest' });
    } catch (e) {
      const sc = $('#readerScroll');
      if (sc) sc.scrollTop = Math.max(0, el.getBoundingClientRect().top - sc.clientHeight / 2);
    }
  }

  // ---------------------------------------------------------------- 音色 / 设置
  function allVoiceOptions() {
    if (!voicesData) return [];
    return voicesData.male.concat(voicesData.female);
  }
  function findVoice(id) { return allVoiceOptions().find(v => v.id === id); }

  function fillSelects() {
    const voiceSel = $('#setTtsVoice'), quickVoice = $('#ttsQuickVoice');
    const moodSel = $('#setTtsMood'), quickMood = $('#ttsQuickMood');
    if (!voicesData) return;
    const mkOpt = (v) => '<option value="' + v.id + '">' + v.name + ' · ' + v.persona + '</option>';
    if (voiceSel) {
      voiceSel.innerHTML =
        '<optgroup label="男声">' + voicesData.male.map(mkOpt).join('') + '</optgroup>' +
        '<optgroup label="女声">' + voicesData.female.map(mkOpt).join('') + '</optgroup>';
    }
    if (quickVoice) quickVoice.innerHTML = allVoiceOptions().map(mkOpt).join('');
    const moodOpt = (k, m) => '<option value="' + k + '">' + m.label + '</option>';
    const moodHtml = Object.keys(voicesData.moods).map(k => moodOpt(k, voicesData.moods[k])).join('');
    if (moodSel) moodSel.innerHTML = moodHtml;
    if (quickMood) quickMood.innerHTML = moodHtml;
  }

  function updateVoicePreview(id) {
    const v = findVoice(id);
    if (!v) return;
    const p = $('#vpPersona'), h = $('#vpHook');
    if (p) p.textContent = v.name + ' · ' + v.persona;
    if (h) h.textContent = v.hook + '（官方音色标签：' + v.official + '）';
  }

  function syncFromSettings() {
    const s = settings();
    const voiceSel = $('#setTtsVoice'), quickVoice = $('#ttsQuickVoice');
    const moodSel = $('#setTtsMood'), quickMood = $('#ttsQuickMood');
    if (voiceSel) voiceSel.value = s.ttsVoice || 'xiaoxiao';
    if (quickVoice) quickVoice.value = s.ttsVoice || 'xiaoxiao';
    if (moodSel) moodSel.value = s.ttsMood || 'intimate';
    if (quickMood) quickMood.value = s.ttsMood || 'intimate';
    updateVoicePreview(s.ttsVoice || 'xiaoxiao');
    const rate = s.ttsRate || 0, pitch = s.ttsPitch || 0;
    const rateSlider = $('#setTtsRate'), pitchSlider = $('#setTtsPitch');
    if (rateSlider) { rateSlider.value = rate; $('#setTtsRateVal').textContent = rate === 0 ? '跟随氛围' : (rate > 0 ? '+' : '') + rate + '%'; }
    if (pitchSlider) { pitchSlider.value = pitch; $('#setTtsPitchVal').textContent = pitch === 0 ? '跟随氛围' : (pitch > 0 ? '+' : '') + pitch + 'Hz'; }
    const cacheLim = s.ttsCacheLimit || 500;
    const cl = $('#setTtsCacheLimit'); if (cl) { cl.value = cacheLim; $('#setTtsCacheVal').textContent = cacheLim; }
    if (reader) reader.configure(s);
  }

  function onReaderState(st) {
    const bar = $('#ttsBar');
    const playBtn = $('#ttsPlayPause');
    const prog = $('#ttsProgress');
    const status = $('#ttsStatus');
    const locateBtn = $('#btnLocateReading');
    if (!bar) return;
    if (st.status === 'stopped') {
      bar.hidden = true; document.body.classList.remove('has-tts');
      clearHighlight();
      if (locateBtn) locateBtn.hidden = true;
    } else if (st.status === 'hidden') {
      // 只收起控制条，保留播放进度与高亮，重开面板时继续朗读
      bar.hidden = true; document.body.classList.remove('has-tts');
    } else {
      bar.hidden = false;
      document.body.classList.add('has-tts'); // 朗读时让 toast 上移避让控制条
      if (locateBtn) locateBtn.hidden = false;
    }
    if (playBtn) playBtn.textContent = (st.status === 'paused' || st.status === 'hidden') ? '▶' : '⏸';
    if (prog) prog.textContent = '朗读 ' + Math.min(st.index + 1, st.total) + '/' + st.total;
    if (status) {
      const map = { starting: '准备中…', playing: st.cached ? '缓存' : '朗读中', paused: '已暂停',
                    hidden: '已收起', error: '出错', finished: '完成' };
      status.textContent = map[st.status] || '';
      status.style.color = st.status === 'error' ? '#e05252' : '';
    }
    // 当前句高亮：finished 时清掉，其余状态按当前句刷新
    if (st.status === 'finished' || st.status === 'stopped') clearHighlight();
    else if (st.text) highlightSentence(st.text);
    if (st.error) toast('朗读失败：' + st.error);
  }

  /** 打开/重开朗读：同一内容且已有会话时从当前句继续，绝不从头开始 */
  async function startReadAloud(text) {
    if (!ready) return;
    const parts = text && text.length ? [text] : currentText();
    if (!parts.length || !parts[0] || !parts[0].trim()) { toast('当前页面没有可朗读的内容'); return; }
    const body = parts[0];
    const key = sourceKeyOf(body);
    reader.configure(settings());
    if (reader.hasSession(key)) {
      await reader.resumeFrom();     // 续播：队列/位置/音色全部沿用
      return;
    }
    if (text && text.length) clearHighlight();   // 试听句没有对应正文
    await reader.speak(body, key);
  }

  /** 从用户选中的文字开始朗读：强制新建会话，不沿用旧的播放进度 */
  async function startReadAloudFromSelection() {
    if (!ready) return;
    const root = visibleRoot();
    if (!root) { toast('请先打开一本书或一篇文章'); return; }
    rememberSelection();
    const live = selectionStartOffset();
    const off = live >= 0 ? live : lastSelectionOffset;
    if (off < 0) { toast('请先在正文里选中要开始朗读的文字'); return; }
    const body = buildTextMap(root).norm.slice(off).trim();
    if (!body) { toast('选中位置之后没有可朗读的内容'); return; }
    clearHighlight();
    reader.configure(settings());
    reader.stop();                 // 选段朗读是一次新的起点
    await reader.speak(body, 'fromsel|' + sourceKeyOf(body));
    toast('已从选中位置开始朗读');
    lastSelectionOffset = -1;
    try { window.getSelection().removeAllRanges(); } catch (e) { /* ignore */ }
  }

  function bindUI() {
    // 朗读入口（书籍阅读页 / RSS 文章页）
    const btnRead = $('#btnReadAloud');
    if (btnRead) btnRead.onclick = () => startReadAloud();
    const btnRssRead = $('#btnRssReadAloud');
    if (btnRssRead) btnRssRead.onclick = () => startReadAloud();

    // 由用户选中朗读起点：先在正文里选文字，再点按钮
    ['#btnReadFromSelection', '#btnRssReadFromSelection'].forEach(sel => {
      const b = $(sel);
      if (!b) return;
      // 阻止 mousedown 默认行为，避免点击瞬间浏览器把正文选区折叠掉
      b.addEventListener('mousedown', (e) => { e.preventDefault(); rememberSelection(); });
      b.onclick = () => startReadAloudFromSelection();
    });

    // 朗读按钮旁的定位按钮（跳回当前朗读句）
    const locateTop = $('#btnLocateReading');
    if (locateTop) locateTop.onclick = () => locateCurrent();
    const locateBar = $('#ttsLocate');
    if (locateBar) locateBar.onclick = () => locateCurrent();

    // 悬浮控制条
    const playPause = $('#ttsPlayPause');
    if (playPause) playPause.onclick = () => {
      if (!reader) return;
      if (reader.playing) { reader.pause(); }
      else if (reader.hasSession()) { reader.resumeFrom(); }
      else startReadAloud();
    };
    const stop = $('#ttsStop'); if (stop) stop.onclick = () => reader && reader.stop();
    const prev = $('#ttsPrev'); if (prev) prev.onclick = () => reader && reader.prev();
    const next = $('#ttsNext'); if (next) next.onclick = () => reader && reader.next();
    // 关闭只收起面板：保留播放进度，重新打开时继续朗读
    const close = $('#ttsClose'); if (close) close.onclick = () => { if (reader) reader.hide(); };

    // 快速切换音色/氛围（即时生效到配置，下次分段用新值）
    const qv = $('#ttsQuickVoice');
    if (qv) qv.onchange = (e) => {
      window.Store.setSetting('ttsVoice', e.target.value);
      const sv = $('#setTtsVoice'); if (sv) sv.value = e.target.value;
      updateVoicePreview(e.target.value);
      if (reader) reader.configure(settings());
      toast('音色已切换：' + (findVoice(e.target.value) || {}).name);
    };
    const qm = $('#ttsQuickMood');
    if (qm) qm.onchange = (e) => {
      window.Store.setSetting('ttsMood', e.target.value);
      const sm = $('#setTtsMood'); if (sm) sm.value = e.target.value;
      if (reader) reader.configure(settings());
      toast('氛围已切换：' + ((voicesData && voicesData.moods[e.target.value]) || {}).label);
    };

    // 设置区
    const sv = $('#setTtsVoice');
    if (sv) sv.onchange = (e) => {
      window.Store.setSetting('ttsVoice', e.target.value);
      const qv2 = $('#ttsQuickVoice'); if (qv2) qv2.value = e.target.value;
      updateVoicePreview(e.target.value);
      if (reader) reader.configure(settings());
    };
    const sm = $('#setTtsMood');
    if (sm) sm.onchange = (e) => {
      window.Store.setSetting('ttsMood', e.target.value);
      const qm2 = $('#ttsQuickMood'); if (qm2) qm2.value = e.target.value;
      if (reader) reader.configure(settings());
    };
    const rate = $('#setTtsRate');
    if (rate) {
      rate.oninput = (e) => { $('#setTtsRateVal').textContent = +e.target.value === 0 ? '跟随氛围' : ((+e.target.value > 0 ? '+' : '') + e.target.value + '%'); };
      rate.onchange = (e) => { window.Store.setSetting('ttsRate', +e.target.value === 0 ? null : (+e.target.value + '%')); };
    }
    const pitch = $('#setTtsPitch');
    if (pitch) {
      pitch.oninput = (e) => { $('#setTtsPitchVal').textContent = +e.target.value === 0 ? '跟随氛围' : ((+e.target.value > 0 ? '+' : '') + e.target.value + 'Hz'); };
      pitch.onchange = (e) => { window.Store.setSetting('ttsPitch', +e.target.value === 0 ? null : (+e.target.value + 'Hz')); };
    }
    const cl = $('#setTtsCacheLimit');
    if (cl) {
      cl.oninput = (e) => { $('#setTtsCacheVal').textContent = e.target.value; };
      cl.onchange = (e) => { window.Store.setSetting('ttsCacheLimit', +e.target.value); };
    }
    const clear = $('#btnTtsClearCache');
    if (clear) clear.onclick = () => {
      window.ReaderAPI.ttsClearCache().then(() => { refreshCacheStats(); toast('朗读缓存已清空'); });
    };
    const tryBtn = $('#btnVoiceTry');
    if (tryBtn) tryBtn.onclick = () => {
      const demo = '窗外的雨声渐渐轻了，灯下翻过这一页，正好读到喜欢的那一段。';
      startReadAloud(demo);
    };

    // 快捷键 Ctrl+R 朗读（避免与浏览器刷新冲突，仅 Electron 生效）
    document.addEventListener('keydown', (e) => {
      if ((e.ctrlKey || e.metaKey) && e.key.toLowerCase() === 'r' && window.ReaderAPI.isElectron) {
        e.preventDefault(); startReadAloud();
      }
    });
  }

  function refreshCacheStats() {
    const el = $('#setTtsCacheStats');
    if (!el) return;
    window.ReaderAPI.ttsCacheInfo().then(st => {
      if (st) el.textContent = st.count + ' 条 / ' + Math.round((st.bytes || 0) / 1024) + ' KB';
    }).catch(() => { el.textContent = '—'; });
  }

  async function init() {
    if (ready) return;
    const RAc = RA();
    if (!RAc) return;
    reader = new RAc.ReadAloud();
    reader.onState = onReaderState;
    try { voicesData = await window.ReaderAPI.ttsVoices(); } catch (e) { voicesData = null; }
    fillSelects();
    syncFromSettings();
    bindUI();
    refreshCacheStats();
    if (document.addEventListener) document.addEventListener('selectionchange', rememberSelection);
    const dlg = $('#dlgSettings');
    if (dlg && window.MutationObserver) {
      new MutationObserver((muts) => {
        muts.forEach(m => { if (!dlg.hidden) { syncFromSettings(); refreshCacheStats(); } });
      }).observe(dlg, { attributes: true, attributeFilter: ['hidden'] });
    }
    ready = true;
    window.__tts = {
      reader, startReadAloud, locateCurrent,
      get voices() { return voicesData; },
      selectVoice: (id) => { const v = $('#ttsQuickVoice') || $('#setTtsVoice'); if (v) { v.value = id; v.onchange && v.onchange({ target: { value: id } }); } },
      selectMood: (id) => { const m = $('#ttsQuickMood') || $('#setTtsMood'); if (m) { m.value = id; m.onchange && m.onchange({ target: { value: id } }); } }
    };
  }

  function stopReadAloud() {
    if (reader) { try { reader.stop(); } catch (e) { /* ignore */ } }
    clearHighlight();
  }

  window.TTSUI = { init, startReadAloud, startReadAloudFromSelection, syncFromSettings, stopReadAloud, locateCurrent };
})();
