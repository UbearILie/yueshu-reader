/**
 * RSS 订阅客户端（抓取 / 解析 RSS2.0 / Atom / RDF / 正文清洗）。
 * 网络走 ReaderAPI.http 主进程代理（桌面版无 CORS），浏览器便携版受 CORS 限制会提示。
 */
(function (global) {
  'use strict';
  const Rss = {};

  function abs(base, href) {
    if (!href) return '';
    try { return new URL(href, base).toString(); } catch (e) { return href || ''; }
  }
  function textOf(el, names) {
    if (!el) return '';
    if (!Array.isArray(names)) names = [names];
    for (const n of names) {
      const arr = el.getElementsByTagNameNS('*', n);
      if (arr.length && (arr[0].textContent || '').trim()) return arr[0].textContent.trim();
    }
    return '';
  }
  function firstChildText(el, names) {
    // 只取直接子元素，避免嵌套 content 串味
    if (!el) return '';
    if (!Array.isArray(names)) names = [names];
    for (const n of names) {
      for (const c of Array.from(el.children)) {
        if (c.localName === n && (c.textContent || '').trim()) return c.textContent.trim();
      }
    }
    return '';
  }
  function authorOf(el) {
    const a = el.getElementsByTagNameNS('*', 'author')[0];
    if (!a) return '';
    const name = textOf(a, ['name']);
    if (name) return name;
    return (a.textContent || '').trim();
  }
  function parseDate(s) {
    if (!s) return 0;
    const t = Date.parse(s);
    return isNaN(t) ? 0 : t;
  }
  function stripHtml(html) {
    const doc = new DOMParser().parseFromString('<div>' + (html || '') + '</div>', 'text/html');
    return (doc.body.textContent || '').replace(/\s+/g, ' ').trim();
  }

  /** 清洗 HTML：去 script/style/iframe/on* 事件/javascript: 链接 */
  function cleanHtml(html) {
    if (!html) return '';
    const doc = new DOMParser().parseFromString('<div>' + html + '</div>', 'text/html');
    const root = doc.body.firstElementChild || doc.body;
    const bad = root.querySelectorAll('script,style,iframe,object,embed,link,meta');
    Array.from(bad).forEach(n => n.remove());
    const all = [root].concat(Array.from(root.querySelectorAll('*')));
    all.forEach(n => {
      Array.from(n.attributes || []).forEach(a => {
        const name = a.name.toLowerCase();
        const val = (a.value || '').trim().toLowerCase();
        if (name.startsWith('on')) n.removeAttribute(a.name);
        if ((name === 'href' || name === 'src') && (val.startsWith('javascript:') || val.startsWith('data:'))) {
          n.removeAttribute(a.name);
        }
      });
    });
    // 相对图片/链接绝对化会由调用方 base 处理（此处留原文，交给 renderRss 修正）
    return root.innerHTML;
  }
  Rss.cleanHtml = cleanHtml;

  /** 把正文 HTML 里的相对 src/href 按 base 绝对化 */
  function absolutizeHtml(html, base) {
    if (!html || !base) return html;
    const doc = new DOMParser().parseFromString('<div>' + html + '</div>', 'text/html');
    const root = doc.body.firstElementChild || doc.body;
    root.querySelectorAll('img[src],a[href]').forEach(n => {
      try {
        if (n.hasAttribute('src')) n.setAttribute('src', abs(base, n.getAttribute('src')));
        if (n.hasAttribute('href')) n.setAttribute('href', abs(base, n.getAttribute('href')));
      } catch (e) { /* ignore */ }
    });
    return root.innerHTML;
  }
  Rss.absolutizeHtml = absolutizeHtml;

  /** 从单条 entry/item 抽取正文 HTML（优先 content:encoded，其次 description/summary/content） */
  function contentOf(el, base) {
    let raw = '';
    // Atom: <content type="html">
    const contentEls = el.getElementsByTagNameNS('*', 'content');
    for (const c of contentEls) {
      const type = (c.getAttribute('type') || '').toLowerCase();
      if (type === 'html' || type === 'text/html' || type === 'xhtml' || !type) {
        raw = c.textContent || (type === 'xhtml' ? c.innerHTML : '');
        if (raw.trim()) break;
      }
    }
    if (!raw.trim()) raw = textOf(el, ['encoded']); // content:encoded (RSS)
    if (!raw.trim()) raw = firstChildText(el, ['description', 'summary']);
    raw = cleanHtml(raw);
    return absolutizeHtml(raw, base);
  }

  /**
   * 抽取文章头图 URL。优先级：
   *   itunes:image / media:thumbnail / media:content(image/*) / enclosure(image/*)
   *   / <link rel="image_src"|preload as=image> / RSS <image> / 正文首张 <img>
   */
  function coverOf(el, base, contentHtml) {
    const pick = (v) => { v = (v || '').trim(); return v ? abs(base, v) : ''; };

    // 1) itunes:image href（播客常见）
    const itunesImg = el.getElementsByTagNameNS('*', 'image')[0];
    const itunesHref = itunesImg && (itunesImg.getAttribute('href') || itunesImg.getAttribute('url'));
    if (itunesHref) return pick(itunesHref);

    // 2) media:thumbnail / media:content（type 为 image/*）
    const thumbs = el.getElementsByTagNameNS('*', 'thumbnail');
    for (const t of thumbs) {
      const u = t.getAttribute('url') || firstChildText(t, ['url']);
      if (u) return pick(u);
    }
    const mediaContents = el.getElementsByTagNameNS('*', 'content');
    for (const c of mediaContents) {
      const type = (c.getAttribute('type') || '').toLowerCase();
      const medium = (c.getAttribute('medium') || '').toLowerCase();
      const u = c.getAttribute('url') || c.getAttribute('src');
      if (u && (type.indexOf('image') === 0 || medium === 'image')) return pick(u);
    }

    // 3) enclosure type=image/*
    const enclosures = el.getElementsByTagNameNS('*', 'enclosure');
    for (const en of enclosures) {
      const type = (en.getAttribute('type') || '').toLowerCase();
      const u = en.getAttribute('url') || en.getAttribute('href');
      if (u && type.indexOf('image') === 0) return pick(u);
    }

    // 4) <link rel="image_src">
    const links = el.getElementsByTagNameNS('*', 'link');
    for (const l of links) {
      const rel = (l.getAttribute('rel') || '').toLowerCase();
      if (rel === 'image_src' || rel === 'previewimage') {
        const u = l.getAttribute('href') || l.getAttribute('imagesrc');
        if (u) return pick(u);
      }
    }

    // 5) RSS 频道级 <image><url>（对整个 feed 生效，交给调用方在此 item 上兜底）
    const imgEls = el.getElementsByTagNameNS('*', 'image');
    for (const im of imgEls) {
      const u = firstChildText(im, ['url']);
      if (u) return pick(u);
    }

    // 6) 正文首张图片
    if (contentHtml) {
      const m = contentHtml.match(/<img[^>]+src=["']([^"']+)["']/i);
      if (m) return pick(m[1]);
    }
    return '';
  }
  Rss.coverOf = coverOf;

  function buildArticle(el, base, feedId, fetchAt, channelImage) {
    let guid = firstChildText(el, ['guid', 'id']);
    let link = '';
    // Atom: <link rel="alternate" href="...">
    const links = el.getElementsByTagNameNS('*', 'link');
    for (const l of links) {
      const rel = l.getAttribute('rel') || 'alternate';
      const href = l.getAttribute('href');
      if ((!link || rel === 'alternate') && href) link = abs(base, href);
    }
    if (!link) link = firstChildText(el, ['link']);
    if (link && link.indexOf('http') === 0) link = abs(base, link);
    if (!guid) guid = link || firstChildText(el, ['title']);
    const contentHtml = contentOf(el, base);
    const summary = stripHtml(firstChildText(el, ['description', 'summary']) || contentHtml).slice(0, 300);
    const cover = coverOf(el, base, contentHtml) || channelImage || '';
    return {
      feedId,
      guid,
      title: firstChildText(el, ['title']) || '(无标题)',
      link: link || '',
      author: authorOf(el),
      publishedAt: parseDate(firstChildText(el, ['pubDate', 'published', 'updated', 'date'])),
      summary,
      cover,
      contentHtml,
      contentText: stripHtml(contentHtml),
      fetchAt: fetchAt || Date.now()
    };
  }

  /**
   * 解析 feed XML → { title, siteUrl, description, articles:[] }
   * 兼容 RSS2.0(<rss><channel><item>)、Atom(<feed><entry>)、RDF。
   */
  function hasParseError(doc) {
    if (doc.querySelector && doc.querySelector('parsererror')) return true;
    if (doc.getElementsByTagName && doc.getElementsByTagName('parsererror').length) return true;
    return false;
  }
  Rss.parse = function (xmlText, baseUrl) {
    let doc;
    try { doc = new DOMParser().parseFromString(xmlText, 'application/xml'); }
    catch (e) { doc = null; }
    if (!doc || hasParseError(doc)) {
      doc = new DOMParser().parseFromString(xmlText, 'text/html'); // 宽容重试
    }
    const feedEl = doc.getElementsByTagNameNS('*', 'channel')[0] || doc.getElementsByTagNameNS('*', 'feed')[0] || doc.documentElement;
    const base = baseUrl || '';
    const title = textOf(feedEl, ['title']);
    // Atom 的 link 常在 feed 级
    let siteUrl = '';
    const feedLinks = feedEl.getElementsByTagNameNS('*', 'link');
    for (const l of feedLinks) { const h = l.getAttribute('href'); if (h) { siteUrl = abs(base, h); break; } }
    if (!siteUrl) siteUrl = firstChildText(feedEl, ['link']);
    const description = textOf(feedEl, ['description', 'subtitle']);
    let items = doc.getElementsByTagNameNS('*', 'item');
    if (!items.length) items = doc.getElementsByTagNameNS('*', 'entry');
    const fetchAt = Date.now();
    // feedId 由调用方回填（解析时不依赖 store）
    // 注意：不使用频道级 <image> 兜底——它通常是站点 logo（如新华网/中新网的 logo.gif），
    // 当成每篇文章头图会很难看。真正头图只认条目自身的 media/enclosure/正文首图。
    const articles = items.length
      ? Array.from(items).map(el => buildArticle(el, base, '', fetchAt))
      : [];
    return { title, siteUrl, description, articles };
  };

  /** 抓取并解析一个订阅源 */
  Rss.fetch = async function (feed) {
    const res = await global.ReaderAPI.http(feed.url, { timeout: 30000 });
    if ((res.status || 0) >= 400) throw new Error('HTTP ' + res.status);
    const base = feed.siteUrl || feed.url;
    const parsed = Rss.parse(res.text, base);
    if (!parsed.title) parsed.title = feed.title || feed.url;
    return parsed;
  };

  /** 抓取封面/site icon（返回 base64 dataURL 或 ''） */
  Rss.fetchIcon = async function (siteUrl) {
    if (!siteUrl) return '';
    try {
      let u;
      try { u = new URL('/favicon.ico', siteUrl).toString(); } catch (e) { return ''; }
      const res = await global.ReaderAPI.http(u, { timeout: 8000 });
      if ((res.status || 0) >= 400 || !res.buffer || res.buffer.byteLength < 100) return '';
      const bytes = new Uint8Array(res.buffer);
      let bin = '';
      for (let i = 0; i < bytes.length; i++) bin += String.fromCharCode(bytes[i]);
      return 'data:image/x-icon;base64,' + btoa(bin);
    } catch (e) { return ''; }
  };

  /** 刷新所有启用源，写回 store；返回 {added, updated, failed:[{feed,error}]} */
  Rss.refreshAll = async function (onProgress) {
    const feeds = Store.feeds().filter(f => f.enabled !== false);
    let added = 0, updated = 0;
    const failed = [];
    for (let i = 0; i < feeds.length; i++) {
      const f = feeds[i];
      if (onProgress) onProgress(i + 1, feeds.length, f.title || f.url);
      try {
        const parsed = await Rss.fetch(f);
        if (parsed.title && !f.title) Store.updateFeed(f.id, { title: parsed.title, siteUrl: parsed.siteUrl, description: parsed.description });
        parsed.articles.forEach(a => {
          a.feedId = f.id;
          const r = Store.upsertArticle(a);
          if (r.added) added++; else updated++;
        });
        Store.updateFeed(f.id, { lastFetchedAt: Date.now(), lastError: '' });
      } catch (e) {
        failed.push({ feed: f.title || f.url, error: (e && e.message) || String(e) });
        Store.updateFeed(f.id, { lastError: (e && e.message) || String(e) });
      }
    }
    Store.saveNow && Store.saveNow();
    return { added, updated, failed };
  };

  global.Rss = Rss;
})(window);
