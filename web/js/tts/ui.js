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
  /** 元素是否真的渲染在屏幕上：hidden 属性与 display:none 的祖先视图都要排除 */
  function isRendered(el) {
    if (!el || el.hidden) return false;
    try { return el.getClientRects().length > 0; }
    catch (e) { return el.offsetParent !== null; }
  }

  /** 当前正在显示的正文根节点：只认激活视图里真正可见的那一处 */
  function visibleRoot() {
    const active = document.querySelector('.view.active');
    if (active) {
      const rssBox = active.querySelector('#rssArticle');
      const rss = active.querySelector('#rssArticleBody');
      const rc = active.querySelector('#readerContent');
      if (rss && rssBox && isRendered(rssBox)) return rss;
      if (rc && isRendered(rc)) return rc;
    }
    const rss = $('#rssArticle');
    if (rss && isRendered(rss)) { const b = $('#rssArticleBody'); if (b) return b; }
    const rc = $('#readerContent');
    if (rc && isRendered(rc)) return rc;
    return null;
  }

  /** 正文的滚动容器（书籍 / RSS 文章各一个），与 visibleRoot 一样只认激活视图 */
  function scrollContainer() {
    const scope = document.querySelector('.view.active') || document;
    const rss = scope.querySelector('#rssArticle');
    if (rss && isRendered(rss)) return rss;
    const rs = scope.querySelector('#readerScroll');
    if (rs && isRendered(rs)) return rs;
    return null;
  }

  let lastFollowText = '';
  let lastUserScroll = 0;
  // 本次朗读在规范化正文中的起点；高亮必须从这里开始找，否则重复句会命中前面的章节，
  // 自动跟随就会把书滚回开头（看起来又变成「从第一页开始读」）
  let sessionOffset = 0;

  /**
   * 当前视口顶部可见的第一个字符在规范化正文中的偏移。
   *
   * 这里不能用 caretRangeFromPoint：阅读页顶部覆盖着 92px 的透明悬停热区，
   * 坐标命中会落到热区/顶层容器而不是正文，起点就会静默回退成 0（从全书开头读）。
   * 改用 Range 的行盒几何逐节点定位，不受浮层、z-index、pointer-events 影响。
   */
  function visibleStartOffset(root, built) {
    const box = scrollContainer();
    if (!box || !built.map.length) return 0;
    const vr = box.getBoundingClientRect();
    const cutY = vr.top + Math.min(16, Math.max(6, vr.height * 0.02));
    const rng = document.createRange();

    // map 按文档顺序，按文本节点分组；整节点都在视口上方的直接跳过
    const groups = [];
    let last = null;
    for (let i = 0; i < built.map.length; i++) {
      const n = built.map[i].node;
      if (n === last) continue;
      groups.push({ node: n, first: i });
      last = n;
      if (groups.length > 12000) break;
    }

    for (const g of groups) {
      const n = g.node;
      const len = n.nodeValue ? n.nodeValue.length : 0;
      if (!len) continue;
      try { rng.setStart(n, 0); rng.setEnd(n, len); } catch (e) { continue; }
      const lines = rng.getClientRects();
      if (!lines.length) continue;                       // 隐藏 / 折叠节点
      let maxBottom = -Infinity;
      for (let k = 0; k < lines.length; k++) {
        if (lines[k].bottom > maxBottom) maxBottom = lines[k].bottom;
      }
      if (maxBottom <= cutY) continue;                  // 整个节点都在视口上方
      if (lines[0].top >= vr.bottom) return g.first;    // 异常：首个可见节点已在视口下方

      // 在该节点内逐字符找第一个真正落在可见区的字符（只对一个节点做，开销很小）
      let hitChar = len;
      for (let j = 0; j < len; j++) {
        try { rng.setStart(n, j); rng.setEnd(n, j + 1); } catch (e) { break; }
        const cr = rng.getBoundingClientRect();
        if (!cr || (cr.width === 0 && cr.height === 0)) continue;
        if (cr.bottom > cutY && cr.top < vr.bottom) { hitChar = j; break; }
      }
      for (let i = g.first; i < built.map.length; i++) {
        if (built.map[i].node === n && built.map[i].offset >= hitChar) return i;
      }
      return g.first;
    }
    return 0;
  }

  /**
   * 把起点回退到当前这一句的句首，避免从半句话开始读。
   * 回退上限 48 字：长段落里不一路退到屏幕外，甚至退回章首。
   */
  function sentenceStart(norm, off) {
    if (off <= 0) return 0;
    const min = Math.max(0, off - 48);
    let i = off;
    while (i > min && !/[。！？!?；;]/.test(norm[i - 1])) i--;
    if (i === off || i <= min) return off;
    while (i < off && /\s/.test(norm[i])) i++;
    return i;
  }

  /** 从「当前页面展示的第一句话」抽取朗读文本，与高亮共用同一套文本映射 */
  function currentText() {
    const root = visibleRoot();
    if (!root) return [];
    const built = buildTextMap(root);
    if (!built.norm.trim()) return [];
    const off = sentenceStart(built.norm, visibleStartOffset(root, built));
    sessionOffset = off;                       // 高亮与自动跟随从同一处起点开始找
    let body = built.norm.slice(off).trim();
    if (!body) return [];
    // 只有从文章开头读时才带上标题；从中间开始时标题不该插队
    if (root.id === 'rssArticleBody' && off === 0) {
      const title = $('#rssArticleTitle');
      if (title && title.textContent.trim()) body = title.textContent.trim() + '。' + body;
    }
    return [body];
  }

  /** 内容指纹：标识本段朗读来自哪一处正文 */
  function sourceKeyOf(text) {
    const root = visibleRoot();
    const scope = root ? (root.id || 'body') : 'none';
    return scope + '|' + text.length + '|' + String(text).slice(0, 100);
  }

  /**
   * 朗读跟随：当前句滚出舒适区时，把正文平滑带到它。
   * 只在本句第一次出现时判断，且用户刚手动滚动的 2.5 秒内让位，避免抢滚动条。
   */
  function autoFollow(text) {
    if (!text || text === lastFollowText || !currentRange) return;
    const box = scrollContainer();
    if (!box) return;
    let el = currentRange.startContainer;
    if (el && el.nodeType === 3) el = el.parentElement;
    if (!el || !box.contains(el)) return;
    lastFollowText = text;
    const r = el.getBoundingClientRect(), b = box.getBoundingClientRect();
    const pad = Math.min(110, b.height * 0.18);
    if (r.bottom > b.top + pad && r.top < b.bottom - pad) return;  // 还在屏内，不打扰
    if (Date.now() - lastUserScroll < 2500) return;
    const target = box.scrollTop + (r.top - b.top) - Math.min(150, b.height * 0.24);
    try { box.scrollTo({ top: Math.max(0, target), behavior: 'smooth' }); }
    catch (e) { box.scrollTop = Math.max(0, target); }
  }

  /** 只在用户自己操作滚动时打时间戳，程序触发的 smooth scroll 不算 */
  function watchUserScroll() {
    const mark = () => { lastUserScroll = Date.now(); };
    ['#readerScroll', '#rssArticle'].forEach(sel => {
      const box = $(sel);
      if (!box) return;
      ['wheel', 'touchstart', 'pointerdown'].forEach(t =>
        box.addEventListener(t, mark, { passive: true }));
    });
    document.addEventListener('keydown', (e) => {
      if (['ArrowUp', 'ArrowDown', 'PageUp', 'PageDown', 'Home', 'End', ' '].indexOf(e.key) >= 0) mark();
    }, true);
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
      if (p && (skip.test(p.tagName) || (p.classList && p.classList.contains('rss-badge')))) continue;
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
    // 从本次朗读起点开始找，避免重复句命中前面章节后把书滚回去
    let pos = built.norm.indexOf(needle, Math.min(sessionOffset, built.norm.length));
    if (pos < 0) pos = built.norm.indexOf(needle);
    // 超长硬切 / 对照译文差异时，退而用前 12 字定位
    if (pos < 0 && needle.length > 12) {
      needle = needle.slice(0, 12);
      pos = built.norm.indexOf(needle, Math.min(sessionOffset, built.norm.length));
      if (pos < 0) pos = built.norm.indexOf(needle);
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
    if (!bar) return;
    if (st.status === 'stopped') {
      bar.hidden = true; document.body.classList.remove('has-tts');
      clearHighlight();
      lastFollowText = '';
    } else if (st.status === 'hidden') {
      // 只收起控制条，保留播放进度与高亮，重开时继续朗读
      bar.hidden = true; document.body.classList.remove('has-tts');
    } else {
      bar.hidden = false;
      document.body.classList.add('has-tts'); // 朗读时让 toast 上移避让控制条
    }
    if (playBtn) playBtn.textContent = (st.status === 'paused' || st.status === 'hidden') ? '▶' : '⏸';
    if (prog) prog.textContent = '朗读 ' + Math.min(st.index + 1, st.total) + '/' + st.total;
    if (status) {
      const map = { starting: '准备中…', buffering: '准备中…', playing: '朗读中',
                    paused: '已暂停', hidden: '已收起', error: '出错', finished: '完成' };
      status.textContent = map[st.status] || '';
      status.style.color = st.status === 'error' ? '#e05252' : '';
    }
    if (st.status === 'finished' || st.status === 'stopped') clearHighlight();
    else if (st.text) { highlightSentence(st.text); autoFollow(st.text); }
    if (st.error) toast('朗读失败：' + st.error);
  }

  /**
   * 按下朗读按钮：从「当前页面展示的第一句话」开始。
   * 因为正文会自动跟着朗读走，看到哪里就是读到哪里，无需手动定位、也无需选段。
   */
  async function startReadAloud(text) {
    if (!ready) return;
    // 试听句不受视图限制；正常朗读必须拿到「当前真正可见」的正文
    if (!(text && text.length) && !visibleRoot()) {
      toast('当前页面没有可朗读的内容'); return;
    }
    const parts = text && text.length ? [text] : currentText();
    if (!parts.length || !parts[0] || !parts[0].trim()) { toast('当前页面没有可朗读的内容'); return; }
    const body = parts[0];
    if (reader) reader.stop();                 // 每次按下都是一个新的起点，绝不接上一处内容
    reader.configure(settings());
    lastFollowText = '';
    lastUserScroll = 0;
    if (text && text.length) { clearHighlight(); sessionOffset = 0; } // 试听句没有对应正文
    await reader.speak(body, sourceKeyOf(body));
  }

  function bindUI() {
    // 朗读入口：书籍阅读页 / RSS 文章页，每个页面只保留一个按钮
    const btnRead = $('#btnReadAloud');
    if (btnRead) btnRead.onclick = () => startReadAloud();
    const btnRssRead = $('#btnRssReadAloud');
    if (btnRssRead) btnRssRead.onclick = () => startReadAloud();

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
    watchUserScroll();
    const dlg = $('#dlgSettings');
    if (dlg && window.MutationObserver) {
      new MutationObserver((muts) => {
        muts.forEach(m => { if (!dlg.hidden) { syncFromSettings(); refreshCacheStats(); } });
      }).observe(dlg, { attributes: true, attributeFilter: ['hidden'] });
    }
    ready = true;
    window.__tts = {
      reader, startReadAloud,
      get voices() { return voicesData; },
      selectVoice: (id) => { const v = $('#ttsQuickVoice') || $('#setTtsVoice'); if (v) { v.value = id; v.onchange && v.onchange({ target: { value: id } }); } },
      selectMood: (id) => { const m = $('#ttsQuickMood') || $('#setTtsMood'); if (m) { m.value = id; m.onchange && m.onchange({ target: { value: id } }); } }
    };
  }

  function stopReadAloud() {
    if (reader) { try { reader.stop(); } catch (e) { /* ignore */ } }
    clearHighlight();
  }

  window.TTSUI = { init, startReadAloud, syncFromSettings, stopReadAloud };
})();
