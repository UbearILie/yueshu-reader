/**
 * OPDS 书库客户端（搜索 / 浏览 / 目录导航 / 详情两跳 / 下载入库）。
 * 网络走 ReaderAPI.http 主进程代理，没有 CORS 和跨域限制。
 */
(function (global) {
  'use strict';
  const Opds = {};
  const A_NS = 'http://www.w3.org/2005/Atom';

  function parseFeed(xmlText, baseUrl) {
    const doc = new DOMParser().parseFromString(xmlText, 'application/xml');
    if (doc.querySelector('parsererror')) {
      // 有些源返回 text/html，宽容重试
      const h = new DOMParser().parseFromString(xmlText, 'text/html');
      return parseFromHtml(h, baseUrl);
    }
    return parseFromXml(doc, baseUrl);
  }

  function abs(base, href) {
    if (!href) return '';
    try { return new URL(href, base).toString(); } catch (e) { return href; }
  }
  function textOf(el, local) {
    const arr = el.getElementsByTagNameNS('*', local);
    return arr.length ? (arr[0].textContent || '').trim() : '';
  }
  function linksOf(el, base) {
    return Array.from(el.getElementsByTagNameNS('*', 'link')).map(l => ({
      rel: l.getAttribute('rel') || '',
      type: l.getAttribute('type') || '',
      href: abs(base, l.getAttribute('href') || ''),
      title: l.getAttribute('title') || ''
    }));
  }

  function buildEntry(el, base) {
    const links = linksOf(el, base);
    const authorEl = el.getElementsByTagNameNS('*', 'author')[0];
    let author = authorEl ? (authorEl.getElementsByTagNameNS('*', 'name')[0]?.textContent || '').trim() : '';
    const content = textOf(el, 'content') || textOf(el, 'summary') || '';
    if (!author && content && !content.includes('\n') && content.length <= 80) author = content;
    const title = textOf(el, 'title') || '（无标题）';
    const id = textOf(el, 'id') || links.find(l => l.rel === 'alternate')?.href || title;
    const downloads = links.filter(l =>
      l.rel.indexOf('http://opds-spec.org/acquisition') === 0 ||
      l.rel === 'http://opds-spec.org/acquisition' ||
      l.rel === 'enclosure'
    ).filter(l => /\b(epub|pdf|txt|md|mobi|azw|kepub)\b/i.test(l.type + ' ' + l.href));
    const cover = (links.find(l => l.rel === 'http://opds-spec.org/image/thumbnail' || l.rel === 'http://opds-spec.org/image') || {}).href || '';
    const sub = links.find(l => l.rel === 'subsection' || /opds-catalog|atom\+xml.*profile=opds/i.test(l.type));
    const detail = sub ? sub.href : '';
    const next = links.find(l => l.rel === 'next');
    return {
      id, title, author,
      summary: content.replace(/<[^>]+>/g, '').trim().slice(0, 300),
      cover, downloads, detail,
      next: next ? next.href : '',
      hasDownloads: downloads.length > 0
    };
  }

  function parseFromXml(doc, base) {
    const feed = doc.documentElement;
    const links = linksOf(feed, base);
    const entries = Array.from(doc.getElementsByTagNameNS('*', 'entry')).map(e => buildEntry(e, base));
    return {
      title: textOf(feed, 'title') || '书库',
      entries,
      next: (links.find(l => l.rel === 'next') || {}).href || '',
      searchTemplate: (links.find(l => l.rel === 'search') || {}).href || ''
    };
  }
  function parseFromHtml(doc, base) {
    const entries = Array.from(doc.querySelectorAll('entry')).map(e => {
      const l = Array.from(e.querySelectorAll('link')).map(x => ({
        rel: x.getAttribute('rel') || '', type: x.getAttribute('type') || '',
        href: abs(base, x.getAttribute('href') || '')
      }));
      const t = (e.querySelector('title')?.textContent || '（无标题）').trim();
      const au = (e.querySelector('author > name')?.textContent || '').trim();
      const acq = l.filter(x => x.rel.indexOf('acquisition') >= 0);
      const sub = l.find(x => x.rel === 'subsection');
      return {
        id: t, title: t, author: au, summary: '',
        cover: (l.find(x => x.rel.indexOf('image/thumbnail') >= 0) || {}).href || '',
        downloads: acq, detail: sub ? sub.href : '', next: '', hasDownloads: acq.length > 0
      };
    });
    return {
      title: (doc.querySelector('feed > title, title')?.textContent || '书库').trim(),
      entries, next: '', searchTemplate: ''
    };
  }

  function authOf(source) {
    return source.user ? (source.user + ':' + (source.pass || '')) : null;
  }
  function searchUrl(source, query) {
    const tpl = source.searchTemplate;
    if (tpl && tpl.includes('{searchTerms}')) {
      return tpl.replace('{searchTerms}', encodeURIComponent(query));
    }
    if (tpl) return tpl;
    const base = source.url || '';
    return base + (base.includes('?') ? '&' : '?') + 'query=' + encodeURIComponent(query);
  }

  Opds.load = async function (source, url, query) {
    const target = query && query.trim() ? searchUrl(source, query.trim()) : (url || source.url);
    const res = await global.ReaderAPI.http(target, { auth: authOf(source), timeout: 30000 });
    if (res.status >= 400) throw new Error('书库返回 HTTP ' + res.status);
    const feed = parseFeed(res.text, target);
    // 自动发现 OpenSearch 模板
    if (feed.searchTemplate && !source.searchTemplate) {
      try {
        const r2 = await global.ReaderAPI.http(feed.searchTemplate, { auth: authOf(source) });
        const d = new DOMParser().parseFromString(r2.text, 'application/xml');
        const u = Array.from(d.getElementsByTagNameNS('*', 'Url'))
          .find(x => (x.getAttribute('type') || '').includes('atom') || (x.getAttribute('type') || '').includes('xml'));
        if (u) source.searchTemplate = u.getAttribute('template') || '';
      } catch (e) { /* ignore */ }
    }
    return feed;
  };

  /** 导航型 feed 的第二跳：拿详情 feed 里的下载直链 */
  Opds.detail = async function (source, entry) {
    if (!entry.detail) return entry;
    const res = await global.ReaderAPI.http(entry.detail, { auth: authOf(source), timeout: 30000 });
    const feed = parseFeed(res.text, entry.detail);
    const downloads = [];
    feed.entries.forEach(e => e.downloads.forEach(d => downloads.push(d)));
    return Object.assign({}, entry, { downloads, hasDownloads: downloads.length > 0 });
  };

  Opds.pickDownload = function (entry) {
    const list = entry.downloads || [];
    const score = (d) => {
      const t = (d.type || '') + ' ' + (d.href || '');
      if (/epub\+zip|\.epub/i.test(t)) return 100;
      if (/application\/pdf|\.pdf/i.test(t)) return 80;
      if (/text\/plain|\.txt/i.test(t)) return 60;
      if (/markdown|\.md/i.test(t)) return 55;
      if (/mobi|azw|kepub|kindle/i.test(t)) return -1; // 打不开
      return 10;
    };
    return list.filter(d => score(d) >= 0).sort((a, b) => score(b) - score(a))[0] || null;
  };

  Opds.extFrom = function (d) {
    const t = (d.type || '') + ' ' + (d.href || '');
    if (/epub/i.test(t)) return 'epub';
    if (/pdf/i.test(t)) return 'pdf';
    if (/markdown|\.md/i.test(t)) return 'md';
    if (/text\/plain|\.txt/i.test(t)) return 'txt';
    const m = (d.href || '').match(/\.([a-z0-9]{2,5})(?:\?|$)/i);
    return m ? m[1].toLowerCase() : 'epub';
  };

  Opds.download = async function (source, href, onProgress) {
    const res = await global.ReaderAPI.http(href, { auth: authOf(source), timeout: 120000, key: href });
    if (res.status >= 400) throw new Error('下载失败 HTTP ' + res.status);
    if (onProgress) onProgress(1, 1);
    return res.buffer;
  };

  Opds.fetchCover = async function (source, url) {
    if (!url) return null;
    try {
      const r = await global.ReaderAPI.http(url, { auth: authOf(source), timeout: 20000 });
      const type = /\.png|image\/png/i.test(r.contentType + url) ? 'image/png' : 'image/jpeg';
      const bytes = new Uint8Array(r.buffer);
      let bin = '';
      for (let i = 0; i < bytes.length; i += 8192) bin += String.fromCharCode.apply(null, bytes.subarray(i, i + 8192));
      return 'data:' + type + ';base64,' + btoa(bin);
    } catch (e) { return null; }
  };

  global.Opds = Opds;
})(window);
