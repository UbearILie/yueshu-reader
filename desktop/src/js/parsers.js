/* global JSZip, pdfjsLib, marked */
/**
 * 四种格式解析器。
 * 统一输出：
 *   { type, title, author, cover, chapters:[{id,title,html}], toc:[{label,level,chapterIndex,anchor}],
 *     images:[blobUrl], pdf:{doc,pageCount,outline} }
 * EPUB / TXT / MD 都输出「章节 HTML 连续流」，阅读层把所有章节拼进同一个滚动容器，跨章不断。
 */
(function (global) {
  'use strict';

  // 按需加载解析大库：PDF/EPUB/MD 解析器只在真正导入对应格式时才拉取执行，
  // 启动首屏不再解析 pdf.js(695KB) + jszip(95KB) + marked(35KB)，省下冷启动主线程与内存占用。
  const _vendorPromises = {};
  function loadVendor(globalName, src) {
    if (global[globalName]) return Promise.resolve(global[globalName]);
    if (_vendorPromises[globalName]) return _vendorPromises[globalName];
    _vendorPromises[globalName] = new Promise((resolve, reject) => {
      const sc = document.createElement('script');
      sc.src = src;
      sc.onload = () => {
        if (global[globalName]) resolve(global[globalName]);
        else { delete _vendorPromises[globalName]; reject(new Error('解析组件初始化失败：' + globalName)); }
      };
      sc.onerror = () => { delete _vendorPromises[globalName]; reject(new Error('解析组件加载失败：' + src)); };
      document.head.appendChild(sc);
    });
    return _vendorPromises[globalName];
  }

  const Parsers = {};

  function typeOf(name) {
    const n = String(name || '').toLowerCase();
    if (n.endsWith('.epub')) return 'epub';
    if (n.endsWith('.pdf')) return 'pdf';
    if (n.endsWith('.md') || n.endsWith('.markdown')) return 'md';
    if (n.endsWith('.txt') || n.endsWith('.text')) return 'txt';
    return null;
  }
  function extOf(type) { return type === 'markdown' ? 'md' : type; }

  function escapeHtml(s) {
    return String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
  }

  // ---------------------------------------------------------------- 编码识别
  function decodeText(buffer) {
    const bytes = new Uint8Array(buffer);
    if (bytes.length >= 3 && bytes[0] === 0xEF && bytes[1] === 0xBB && bytes[2] === 0xBF) {
      return new TextDecoder('utf-8').decode(bytes.subarray(3));
    }
    if (bytes.length >= 2 && bytes[0] === 0xFF && bytes[1] === 0xFE) {
      return new TextDecoder('utf-16le').decode(bytes.subarray(2));
    }
    if (bytes.length >= 2 && bytes[0] === 0xFE && bytes[1] === 0xFF) {
      return new TextDecoder('utf-16be').decode(bytes.subarray(2));
    }
    // 无 BOM：UTF-8 严格校验，失败按 GBK/GB18030
    try {
      return new TextDecoder('utf-8', { fatal: true }).decode(bytes);
    } catch (e) {
      for (const enc of ['gb18030', 'gbk', 'big5']) {
        try { return new TextDecoder(enc, { fatal: false }).decode(bytes); } catch (e2) { /* next */ }
      }
      return new TextDecoder('utf-8').decode(bytes);
    }
  }

  // ---------------------------------------------------------------- 路径工具
  function dirname(p) {
    const i = p.lastIndexOf('/');
    return i >= 0 ? p.slice(0, i + 1) : '';
  }
  function resolveHref(base, href) {
    if (!href) return '';
    const h = href.split('#')[0];
    if (/^(https?:|data:|mailto:)/i.test(h)) return href;
    const raw = base + decodeURIComponent(h);
    const parts = [];
    for (const seg of raw.split('/')) {
      if (seg === '.' || seg === '') { if (seg === '' && parts.length === 0) continue; continue; }
      if (seg === '..') parts.pop();
      else parts.push(seg);
    }
    return parts.join('/');
  }
  function zipName(zip, wanted) {
    if (!wanted) return null;
    const w = wanted.replace(/^\/+/, '').replace(/%20/g, ' ');
    if (zip.file(w)) return w;
    const base = w.split('/').pop();
    const hit = Object.keys(zip.files).find(k => !k.endsWith('/') && k.endsWith('/' + base));
    return hit || null;
  }

  // ---------------------------------------------------------------- EPUB
  function xmlDoc(text) {
    return new DOMParser().parseFromString(text, 'application/xml');
  }
  function nsGet(root, local) {
    return Array.from(root.getElementsByTagNameNS('*', local));
  }
  function firstText(root, local) {
    const a = nsGet(root, local);
    return a.length && a[0].textContent ? a[0].textContent.trim() : '';
  }

  async function parseEpub(buffer) {
    const JSZip = await loadVendor('JSZip', 'vendor/jszip.min.js');
    const zip = await JSZip.loadAsync(buffer);
    const images = [];

    // 1) container.xml -> OPF
    let opfPath = null;
    const container = zip.file('META-INF/container.xml');
    if (container) {
      const c = xmlDoc(await container.async('string'));
      const rf = nsGet(c, 'rootfile')[0];
      if (rf) opfPath = (rf.getAttribute('full-path') || '').replace(/^\/+/, '');
    }
    if (!opfPath || !zip.file(opfPath)) {
      opfPath = Object.keys(zip.files).find(k => /\.opf$/i.test(k)) || null;
    }
    if (!opfPath) throw new Error('不是有效的 EPUB（找不到 OPF）');

    const opfBase = dirname(opfPath);
    const opf = xmlDoc(await zip.file(opfPath).async('string'));

    // 2) metadata
    let title = firstText(opf, 'title') || '';
    let author = firstText(opf, 'creator') || '';
    const metaEls = nsGet(opf, 'meta');
    let coverId = '';
    for (const m of metaEls) {
      if ((m.getAttribute('name') || '').toLowerCase() === 'cover') coverId = m.getAttribute('content') || '';
      const prop = (m.getAttribute('property') || '').toLowerCase();
      if (prop === 'dcterms:modified') { /* ignore */ }
      if (prop === 'belongs-to-collection' && !title) title = m.textContent.trim();
    }

    // 3) manifest / spine
    const manifest = new Map();
    const idToPath = new Map();
    for (const it of nsGet(opf, 'item')) {
      const id = it.getAttribute('id') || '';
      const href = it.getAttribute('href') || '';
      const media = it.getAttribute('media-type') || '';
      const props = it.getAttribute('properties') || '';
      const abs = resolveHref(opfBase, href);
      manifest.set(id, { id, abs, media, props });
      idToPath.set(abs, id);
    }
    const spineEl = nsGet(opf, 'spine')[0];
    const spine = [];
    if (spineEl) {
      for (const ir of nsGet(spineEl, 'itemref')) {
        const id = ir.getAttribute('idref');
        const item = manifest.get(id);
        if (item && /\bx?html/i.test(item.media)) spine.push(item);
      }
    }
    if (!spine.length) {
      // 兜底：按文件名顺序取所有 xhtml
      for (const [id, it] of manifest) if (/x?html/i.test(it.media)) spine.push(it);
    }
    const spineIndex = new Map(spine.map((it, i) => [it.abs, i]));

    // 4) 封面
    //    注意：不少 EPUB 的 <meta name="cover" content="cover"> 指向的是
    //    cover.xhtml（一张「文字封面页」）而不是图片。必须校验 media-type 与文件头，
    //    否则会把 XHTML 当成图片塞进 dataURL，书架上显示一张坏图。
    let cover = null;
    const imageItem = (m) => !!m && /^image\//i.test(m.media || '');
    let coverItem = imageItem(manifest.get(coverId)) ? manifest.get(coverId) : null;
    if (!coverItem) coverItem = Array.from(manifest.values()).find(m => imageItem(m) && /cover-image/i.test(m.props));
    if (!coverItem) coverItem = Array.from(manifest.values()).find(m => imageItem(m) && /cover/i.test(m.abs));
    if (coverItem) {
      const z = zip.file(zipName(zip, coverItem.abs));
      if (z) {
        try {
          const b64 = await z.async('base64');
          const isImage = /^iVBORw0KGgo/.test(b64) || /^\/9j\//.test(b64) ||
            /^R0lGOD/.test(b64) || /^UklGR/.test(b64) || /^PHN2Zw/.test(b64);
          if (isImage) {
            const mime = /\.svg$/i.test(coverItem.abs) ? 'image/svg+xml' : (coverItem.media || 'image/jpeg');
            cover = 'data:' + mime + ';base64,' + b64;
          }
        } catch (e) { /* ignore */ }
      }
    }

    // 5) 目录
    let toc = [];
    // 5a EPUB3 nav
    let navItem = Array.from(manifest.values()).find(m => /\bnav\b/.test(m.props));
    if (!navItem) navItem = Array.from(manifest.values()).find(m => /nav\.xhtml/i.test(m.abs));
    if (navItem) {
      const zf = zip.file(zipName(zip, navItem.abs));
      if (zf) {
        const navDoc = new DOMParser().parseFromString(await zf.async('string'), 'text/html');
        const nav = navDoc.querySelector('nav[*|type="toc"]') || navDoc.querySelector('nav') || navDoc.body;
        const navBase = dirname(navItem.abs);
        const items = [];
        const walk = (ol, level) => {
          for (const li of Array.from(ol.children).filter(c => c.tagName === 'LI')) {
            const a = li.querySelector(':scope > a, :scope > span > a');
            const label = (a ? a.textContent : (li.textContent || '')).trim().replace(/\s+/g, ' ');
            if (label) {
              const href = a ? a.getAttribute('href') : '';
              const abs = resolveHref(navBase, href);
              const anchor = href && href.includes('#') ? href.split('#')[1] : '';
              const ci = spineIndex.get(abs);
              items.push({ label, level, chapterIndex: ci == null ? 0 : ci, anchor, rawHref: href });
            }
            const sub = li.querySelector(':scope > ol');
            if (sub) walk(sub, level + 1);
          }
        };
        const ol = nav.querySelector('ol');
        if (ol) walk(ol, 0);
        if (items.length) toc = items;
      }
    }
    // 5b EPUB2 NCX
    if (!toc.length) {
      let ncxItem = null;
      if (spineEl && spineEl.getAttribute('toc')) ncxItem = manifest.get(spineEl.getAttribute('toc'));
      if (!ncxItem) ncxItem = Array.from(manifest.values()).find(m => /ncx/i.test(m.media) || /\.ncx$/i.test(m.abs));
      if (ncxItem) {
        const zf = zip.file(zipName(zip, ncxItem.abs));
        if (zf) {
          const ncx = xmlDoc(await zf.async('string'));
          const ncxBase = dirname(ncxItem.abs);
          const items = [];
          const walk = (parent, level) => {
            for (const np of Array.from(parent.children).filter(c => c.localName === 'navPoint')) {
              let label = '';
              const nl = Array.from(np.children).find(c => c.localName === 'navLabel');
              if (nl) label = (nl.textContent || '').trim().replace(/\s+/g, ' ');
              const ct = Array.from(np.children).find(c => c.localName === 'content');
              const src = ct ? ct.getAttribute('src') || '' : '';
              const abs = resolveHref(ncxBase, src);
              const ci = spineIndex.get(abs);
              if (label) items.push({ label, level, chapterIndex: ci == null ? 0 : ci, anchor: src.includes('#') ? src.split('#')[1] : '', rawHref: src });
              walk(np, level + 1);
            }
          };
          const navMap = nsGet(ncx, 'navMap')[0];
          if (navMap) walk(navMap, 0);
          if (items.length) toc = items;
        }
      }
    }

    // 6) 正文
    const chapters = [];
    for (let i = 0; i < spine.length; i++) {
      const item = spine[i];
      const zf = zip.file(zipName(zip, item.abs));
      let html = '';
      let chapterTitle = '';
      if (zf) {
        const raw = await zf.async('string');
        const doc = new DOMParser().parseFromString(raw, 'text/html');
        // 标题
        const h = doc.querySelector('h1, h2, h3, title');
        if (h) chapterTitle = (h.textContent || '').trim().replace(/\s+/g, ' ').slice(0, 80);
        const body = doc.body;
        if (body) {
          body.querySelectorAll('script,style,nav,header,footer,iframe,object,embed,link,meta').forEach(n => n.remove());
          // 图片 -> blob URL
          const base = dirname(item.abs);
          const imgs = Array.from(body.querySelectorAll('img'));
          for (const img of imgs) {
            const src = img.getAttribute('src') || img.getAttribute('data-src') || '';
            const abs = resolveHref(base, src);
            const iz = zip.file(zipName(zip, abs));
            if (iz) {
              try {
                const ab = await iz.async('arraybuffer');
                const mime = /\.png$/i.test(abs) ? 'image/png' : /\.gif$/i.test(abs) ? 'image/gif' : /\.svg$/i.test(abs) ? 'image/svg+xml' : 'image/jpeg';
                const url = URL.createObjectURL(new Blob([ab], { type: mime }));
                images.push(url);
                img.setAttribute('src', url);
              } catch (e) { img.remove(); }
            } else {
              img.removeAttribute('src');
              img.setAttribute('data-missing', img.getAttribute('alt') || '图片');
            }
            img.removeAttribute('srcset');
            img.setAttribute('loading', 'lazy');
          }
          // 链接：外链交给主进程打开，内部链接保留给阅读层拦截
          body.querySelectorAll('a').forEach(a => {
            const href = a.getAttribute('href') || '';
            if (/^(https?:|mailto:)/i.test(href)) { a.setAttribute('data-external', href); a.removeAttribute('href'); }
            else if (href.startsWith('#')) { a.setAttribute('data-anchor', href.slice(1)); a.removeAttribute('href'); }
            else { a.setAttribute('data-internal', href); a.removeAttribute('href'); }
          });
          html = body.innerHTML;
        }
      }
      if (!chapterTitle) {
        const t = toc.find(t => t.chapterIndex === i);
        chapterTitle = t ? t.label : '第 ' + (i + 1) + ' 节';
      }
      chapters.push({ id: 'c' + i, title: chapterTitle, html: html || '<p class="empty">（本章无内容）</p>' });
    }

    // 6.5 剔除开头的「纯封面 / 版权页」：不在目录里、且几乎没有文字。
    //     很多 EPUB 把 cover.xhtml 放进 spine 第一项，导致打开书先看到一页封皮。
    if (toc.length && chapters.length > 1) {
      const referenced = new Set(toc.map(t => t.chapterIndex));
      let drop = 0;
      while (drop < chapters.length - 1) {
        const c = chapters[drop];
        const plain = (c.html || '').replace(/<[^>]*>/g, '').replace(/\s/g, '');
        // 真正的正文一章通常远超 100 字；封面 / 扉页 / 版权页 / 目录页都很短，
        // 且不会被 nav / ncx 引用。只剔除开头连续的前置页，安全且明显改善"打开即正文"。
        if (!referenced.has(drop) && plain.length < 100) drop++;
        else break;
      }
      if (drop > 0) {
        chapters.splice(0, drop);
        toc.forEach(t => { t.chapterIndex = Math.max(0, t.chapterIndex - drop); });
      }
    }

    // 7) 目录兜底
    if (!toc.length) {
      toc = chapters.map((c, i) => ({ label: c.title, level: 0, chapterIndex: i, anchor: '' }));
    }
    toc.forEach(t => { t.chapterIndex = Math.max(0, Math.min(t.chapterIndex | 0, chapters.length - 1)); });

    return {
      type: 'epub',
      title: title || '',
      author: author || '',
      cover,
      chapters, toc, images,
      pdf: null
    };
  }

  // ---------------------------------------------------------------- TXT
  const CHAPTER_RE = /^\s{0,4}(?:第\s*[0-9零一二三四五六七八九十百千万两〇]+\s*[章节回篇部卷集](?:[^\n]{0,40})|Chapter\s*[0-9IVXLCDMivxlcdm]+[^\n]{0,40}|CHAPTER\s*[0-9IVXLCDM]+[^\n]{0,40}|序章|序言|自序|前言|引子|楔子|尾声|后记|附录|番外|内容简介)\s*$/i;

  function parseTxt(buffer, fileName) {
    const text = decodeText(buffer).replace(/\r\n?/g, '\n').replace(/\u0000/g, '');
    const lines = text.split('\n');
    const marks = [];
    for (let i = 0; i < lines.length; i++) {
      const t = lines[i].trim();
      if (t && t.length <= 60 && CHAPTER_RE.test(t)) marks.push({ i, title: t });
    }
    // 没有明确章节：按字数分段，避免单章几十万字导致 DOM 过大
    let ranges;
    if (marks.length >= 2) {
      ranges = marks.map((m, k) => ({ start: m.i, end: k + 1 < marks.length ? marks[k + 1].i : lines.length, title: m.title }));
      if (marks[0].i > 0) ranges.unshift({ start: 0, end: marks[0].i, title: '开篇' });
    } else {
      ranges = [];
      const step = 220;
      for (let i = 0; i < lines.length; i += step) {
        ranges.push({ start: i, end: Math.min(i + step, lines.length), title: '第 ' + (ranges.length + 1) + ' 段' });
      }
      if (!ranges.length) ranges = [{ start: 0, end: lines.length, title: '正文' }];
    }

    const chapters = ranges.map((r, i) => {
      const parts = [];
      for (let k = r.start; k < r.end; k++) {
        const t = lines[k].trim();
        if (!t) continue;
        if (k === r.start && r.title && t === r.title) parts.push('<h2 class="chapter-title">' + escapeHtml(t) + '</h2>');
        else parts.push('<p>' + escapeHtml(t) + '</p>');
      }
      return { id: 'c' + i, title: r.title, html: parts.join('\n') || '<p class="empty">（空）</p>' };
    });
    const toc = chapters.map((c, i) => ({ label: c.title, level: 0, chapterIndex: i, anchor: '' }));
    return { type: 'txt', title: '', author: '', cover: null, chapters, toc, images: [], pdf: null };
  }

  // ---------------------------------------------------------------- Markdown
  async function parseMd(buffer, fileName) {
    const marked = await loadVendor('marked', 'vendor/marked.min.js');
    const text = decodeText(buffer).replace(/\r\n?/g, '\n');
    let body = text;
    // YAML front matter
    let metaTitle = '';
    const fmA = text.match(/^---\s*\n([\s\S]*?)\n---\s*\n/);
    if (fmA) {
      body = text.slice(fmA[0].length);
      const tm = fmA[1].match(/^\s*title\s*:\s*(.+)$/m);
      if (tm) metaTitle = tm[1].trim().replace(/^['"]|['"]$/g, '');
    }
    const rawHtml = marked.parse(body, { gfm: true, breaks: false, mangle: false, headerIds: true });
    const doc = new DOMParser().parseFromString(rawHtml, 'text/html');
    doc.querySelectorAll('script,style,iframe,object,embed').forEach(n => n.remove());
    const toc = [];
    let n = 0;
    doc.querySelectorAll('h1,h2,h3,h4,h5,h6').forEach(h => {
      const id = 'md-h-' + (n++);
      h.setAttribute('id', id);
      toc.push({
        label: (h.textContent || '').trim() || '（无标题）',
        level: Math.max(0, parseInt(h.tagName[1], 10) - 1),
        chapterIndex: 0,
        anchor: id
      });
    });
    // 图片：相对路径无法随单文件导入，加载失败时显示占位
    doc.querySelectorAll('img').forEach(img => {
      const src = img.getAttribute('src') || '';
      if (!/^(https?:|data:|blob:)/i.test(src)) {
        img.setAttribute('data-missing', img.getAttribute('alt') || src);
        img.removeAttribute('src');
      }
      img.setAttribute('loading', 'lazy');
    });
    doc.querySelectorAll('a').forEach(a => {
      const href = a.getAttribute('href') || '';
      if (/^(https?:|mailto:)/i.test(href)) { a.setAttribute('data-external', href); a.removeAttribute('href'); }
      else if (href.startsWith('#')) { a.setAttribute('data-anchor', href.slice(1)); a.removeAttribute('href'); }
    });
    doc.querySelectorAll('pre').forEach(p => { p.classList.add('code-block'); });
    doc.querySelectorAll('table').forEach(t => {
      const w = document.createElement('div');
      w.className = 'table-wrap';
      t.parentNode.insertBefore(w, t);
      w.appendChild(t);
    });

    const chapters = [{
      id: 'c0',
      title: metaTitle || (toc.length ? toc[0].label : '正文'),
      html: doc.body.innerHTML
    }];
    if (!toc.length) toc.push({ label: chapters[0].title, level: 0, chapterIndex: 0, anchor: '' });
    return { type: 'md', title: metaTitle || '', author: '', cover: null, chapters, toc, images: [], pdf: null };
  }

  // ---------------------------------------------------------------- PDF
  async function parsePdf(buffer) {
    const pdfjsLib = await loadVendor('pdfjsLib', 'vendor/pdf.js');
    pdfjsLib.GlobalWorkerOptions.workerSrc = 'vendor/pdf.worker.js';
    const task = pdfjsLib.getDocument({ data: new Uint8Array(buffer), useSystemFonts: true });
    const doc = await task.promise;
    const pageCount = doc.numPages;

    // outline -> 页码（这是移动端做不到的：pdf.js 能拿到书签大纲）
    const outline = [];
    const raw = await doc.getOutline().catch(() => null);
    async function flatten(items, level) {
      if (!items || level > 3) return;
      for (const it of items) {
        let page = 0;
        try {
          let dest = it.dest;
          if (typeof dest === 'string') dest = await doc.getDestination(dest);
          if (Array.isArray(dest) && dest[0]) page = await doc.getPageIndex(dest[0]);
        } catch (e) { /* ignore */ }
        outline.push({ label: String(it.title || '').trim() || '（无标题）', level, page, chapterIndex: 0, anchor: '' });
        if (it.items && it.items.length) await flatten(it.items, level + 1);
      }
    }
    await flatten(raw, 0);

    // 首页缩略图当封面
    let cover = null;
    try {
      const page = await doc.getPage(1);
      const vp0 = page.getViewport({ scale: 1 });
      const scale = Math.min(1.4, 320 / vp0.width);
      const vp = page.getViewport({ scale });
      const canvas = document.createElement('canvas');
      canvas.width = Math.floor(vp.width);
      canvas.height = Math.floor(vp.height);
      await page.render({ canvasContext: canvas.getContext('2d'), viewport: vp }).promise;
      cover = canvas.toDataURL('image/png');
    } catch (e) { /* ignore */ }

    return {
      type: 'pdf', title: '', author: '', cover,
      chapters: [], toc: outline, images: [],
      pdf: { doc, pageCount, outline }
    };
  }

  // ---------------------------------------------------------------- 生成封面
  function generateCover(title, author, type) {
    const W = 300, H = 420;
    const c = document.createElement('canvas');
    c.width = W; c.height = H;
    const g = c.getContext('2d');
    const palettes = {
      epub: ['#5B6EE1', '#353F9E'], pdf: ['#E05C5C', '#A32E2E'],
      txt: ['#26A69A', '#00695C'], md: ['#7E57C2', '#4527A0']
    };
    const [a, b] = palettes[type] || palettes.epub;
    const grad = g.createLinearGradient(0, 0, W, H);
    grad.addColorStop(0, a); grad.addColorStop(1, b);
    g.fillStyle = grad; g.fillRect(0, 0, W, H);
    g.fillStyle = 'rgba(255,255,255,0.10)';
    for (let i = 0; i < 7; i++) {
      g.beginPath();
      g.arc(W - 30 - i * 22, H - 20 - i * 26, 60 + i * 16, 0, Math.PI * 2);
      g.fill();
    }
    g.fillStyle = 'rgba(255,255,255,0.92)';
    g.fillRect(34, 42, 46, 5);

    g.fillStyle = '#fff';
    g.textBaseline = 'top';
    const t = String(title || '未命名').trim();
    g.font = 'bold 31px "Microsoft YaHei", "PingFang SC", sans-serif';
    const maxW = W - 68;
    let y = 78, line = '';
    const outLines = [];
    for (const ch of t) {
      if (g.measureText(line + ch).width > maxW && line) { outLines.push(line); line = ch; }
      else line += ch;
      if (outLines.length >= 5) break;
    }
    if (line && outLines.length < 5) outLines.push(line);
    if (outLines.length === 5 && t.length > outLines.join('').length) outLines[4] = outLines[4].slice(0, -1) + '…';
    outLines.forEach(l => { g.fillText(l, 34, y); y += 42; });

    if (author) {
      g.font = '17px "Microsoft YaHei", sans-serif';
      g.fillStyle = 'rgba(255,255,255,0.82)';
      g.fillText(String(author).slice(0, 18), 34, Math.min(y + 12, H - 96));
    }
    g.font = 'bold 15px sans-serif';
    g.fillStyle = 'rgba(255,255,255,0.95)';
    g.fillText(String(type || '').toUpperCase(), 34, H - 52);
    return c.toDataURL('image/png');
  }

  // ---------------------------------------------------------------- 入口
  Parsers.typeOf = typeOf;
  Parsers.extOf = extOf;
  Parsers.decodeText = decodeText;
  Parsers.escapeHtml = escapeHtml;
  Parsers.generateCover = generateCover;
  Parsers.resolveHref = resolveHref;
  Parsers.parse = async function (buffer, fileName) {
    const type = typeOf(fileName);
    if (!type) throw new Error('不支持的格式（仅 EPUB / PDF / TXT / MD）');
    // pdf.js 会把 data.buffer transfer 给 Worker（detach 原 ArrayBuffer），
    // 必须先复制一份，否则调用方随后保存文件时会拿到已释放的 buffer。
    const work = (type === 'pdf' && buffer instanceof ArrayBuffer) ? buffer.slice(0) : buffer;
    let r;
    if (type === 'epub') r = await parseEpub(buffer);
    else if (type === 'pdf') r = await parsePdf(work);
    else if (type === 'txt') r = parseTxt(buffer, fileName);
    else r = await parseMd(buffer, fileName);
    // 标题兜底
    if (!r.title) r.title = String(fileName).replace(/\.[^.]+$/, '');
    return r;
  };
  Parsers.release = function (parsed) {
    if (parsed && parsed.images) parsed.images.forEach(u => { try { URL.revokeObjectURL(u); } catch (e) { /* ignore */ } });
  };

  global.Parsers = Parsers;
})(window);
