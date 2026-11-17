/**
 * AI 翻译模块（用户自带 OpenAI 兼容 API + 段落级缓存）。
 * - 整篇按段落切分，逐段：查缓存 → 命中复用 → 未命中才请求模型（省 token）。
 * - 缓存 key = SHA-256(原文|目标语|模型)，写入带上限滚动淘汰。
 * - 翻译结果生成"对照"HTML，供 UI 三态切换（原文/译文/对照）。
 * 网络走 ReaderAPI.http（桌面版无 CORS）。
 */
(function (global) {
  'use strict';
  const Translator = {};

  // -------- SHA-256（浏览器 crypto.subtle；非安全上下文 file:// 时回退纯 JS 简单哈希） --------
  let _sha256 = null;
  if (global.crypto && global.crypto.subtle && global.crypto.subtle.digest) {
    _sha256 = async function (str) {
      const buf = await global.crypto.subtle.digest('SHA-256', new TextEncoder().encode(str));
      return Array.from(new Uint8Array(buf)).map(b => b.toString(16).padStart(2, '0')).join('');
    };
  } else {
    // 兜底：FNV-1a x2（非加密强度，但足以做缓存 key；避免 file:// 下 subtle 不可用）
    _sha256 = async function (str) {
      let h1 = 0x811c9dc5, h2 = 0x01000193;
      for (let i = 0; i < str.length; i++) {
        const c = str.charCodeAt(i);
        h1 = Math.imul(h1 ^ c, 0x01000193) >>> 0;
        h2 = Math.imul(h2 + c, 0x85ebca6b) >>> 0;
      }
      return (h1.toString(16) + h2.toString(16) + str.length.toString(16));
    };
  }

  function settings() { return Store.settings(); }
  function cfg() {
    const s = settings();
    return {
      base: (s.translateApiBase || 'https://api.openai.com/v1').replace(/\/+$/, ''),
      key: s.translateApiKey || '',
      model: s.translateModel || 'gpt-4o-mini',
      target: s.translateTargetLang || '简体中文',
      temp: Number(s.translateTemperature || 0.2)
    };
  }
  Translator.configured = function () { const c = cfg(); return !!(c.key && c.base && c.model); };

  /** 把正文文本切成 <=maxLen 的段落（保留换行结构），返回 [{text}] */
  function splitParagraphs(text, maxLen) {
    maxLen = maxLen || 1200;
    const raw = (text || '').replace(/\r/g, '').split(/\n\s*\n/).filter(x => x.trim());
    const out = [];
    for (const block of raw) {
      let b = block.trim();
      if (b.length <= maxLen) { out.push({ text: b }); continue; }
      // 超长：按句号/问号/叹号/分号切
      const sentences = b.split(/(?<=[。！？；.!?;])\s*/);
      let cur = '';
      for (const s of sentences) {
        if ((cur + s).length > maxLen && cur) { out.push({ text: cur.trim() }); cur = ''; }
        cur += s;
      }
      if (cur.trim()) out.push({ text: cur.trim() });
    }
    return out;
  }
  Translator._splitParagraphs = splitParagraphs;

  function buildPrompt(target) {
    return '你是一个专业翻译引擎。把用户提供的文本翻译成' + target +
      '。要求：只输出译文本身，不要解释、不要加引号或标题，保留原有的分段与换行结构，术语准确、行文自然。';
  }

  /** 调一次 OpenAI 兼容 chat/completions */
  async function callApi(text, c) {
    const body = {
      model: c.model,
      temperature: c.temp,
      messages: [
        { role: 'system', content: buildPrompt(c.target) },
        { role: 'user', content: text }
      ]
    };
    const res = await global.ReaderAPI.http(c.base + '/chat/completions', {
      method: 'POST',
      headers: {
        'Authorization': 'Bearer ' + c.key,
        'Content-Type': 'application/json'
      },
      body: JSON.stringify(body),
      timeout: 60000
    });
    if ((res.status || 0) >= 400) {
      let detail = res.text || '';
      try { const j = JSON.parse(res.text); detail = (j.error && (j.error.message || j.error.type)) || detail; } catch (e) {}
      throw new Error('HTTP ' + res.status + ' ' + String(detail).slice(0, 160));
    }
    let j;
    try { j = JSON.parse(res.text); } catch (e) { throw new Error('返回不是合法 JSON'); }
    const out = j.choices && j.choices[0] && j.choices[0].message && j.choices[0].message.content;
    if (!out) throw new Error('返回缺少 choices[0].message.content');
    return String(out).trim();
  }

  const _running = {}; // articleId -> Promise（防重复点击）

  /**
   * 翻译整篇文章。onProgress(done,total,fromCache) 回调。
   * 返回 { translatedText, fromCache, failed }，并把译文写入 article.translatedHtml。
   */
  Translator.translateArticle = function (article, onProgress) {
    if (_running[article.id]) return _running[article.id];
    const p = (async () => {
      const c = cfg();
      if (!Translator.configured()) throw new Error('请先在设置里填写翻译 API（Base URL / Key / 模型）');
      const paras = splitParagraphs(article.contentText || stripTags(article.contentHtml), 1200);
      if (!paras.length) throw new Error('文章没有可翻译的正文');
      const results = new Array(paras.length).fill('');
      let fromCache = 0, failed = 0;
      const jobs = paras.map((pa, i) => ({ i, text: pa.text }));
      // 先全部查缓存
      const todo = [];
      for (const j of jobs) {
        const key = await _sha256(j.text + '|' + c.target + '|' + c.model);
        const hit = Store.translateCacheGet(key);
        if (hit && hit.translated) { results[j.i] = hit.translated; fromCache++; }
        else todo.push({ ...j, key });
      }
      if (onProgress) onProgress(fromCache, paras.length, true);
      // 未命中的逐段请求（串行，避免触发限流；命中已省掉大部分调用）
      for (const t of todo) {
        try {
          const out = await callApi(t.text, c);
          results[t.i] = out;
          Store.translateCachePut({ key: t.key, source: t.text, targetLang: c.target, model: c.model, translated: out });
        } catch (e) {
          failed++;
          results[t.i] = t.text; // 失败保留原文
          console.warn('翻译段落失败', e);
        }
        if (onProgress) onProgress(fromCache + (todo.indexOf(t) + 1), paras.length, false);
      }
      const translatedText = results.join('\n\n');
      // 生成对照 HTML：每段 原文 + 译文
      const pairs = paras.map((pa, i) =>
        '<div class="tr-pair"><div class="tr-src">' + esc(pa.text) + '</div><div class="tr-dst">' + esc(results[i]) + '</div></div>'
      ).join('');
      Store.patchArticle(article.id, {
        translatedHtml: '<div class="tr-doc">' + pairs + '</div>',
        translatedText, translatedAt: Date.now()
      });
      return { translatedText, fromCache, failed };
    })();
    _running[article.id] = p;
    p.finally(() => { delete _running[article.id]; });
    return p;
  };

  Translator.isRunning = function (articleId) { return !!_running[articleId]; };

  function stripTags(html) {
    const doc = new DOMParser().parseFromString('<div>' + (html || '') + '</div>', 'text/html');
    return (doc.body.textContent || '').replace(/\s+/g, ' ').trim();
  }
  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"]/g, ch => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;' }[ch]));
  }
  Translator._sha256 = _sha256;

  global.Translator = Translator;
})(window);
