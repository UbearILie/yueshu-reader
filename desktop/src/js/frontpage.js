/* ==========================================================================
   阅书 Reader · 桌面端 RSS 新闻首页（纯规则冷启动版）
   --------------------------------------------------------------------------
   事实前提：RSS / Atom 只是发布协议，不提供阅读量、点赞、停留时长或 CTR。
   因此本文件**不猜测热度**，只用两类可观测信号：
     ① 跨源重复度：不同订阅源对同一话题的标题关键词重合程度
     ② 时间衰减：发布时间距现在的小时数，按分类取不同时间常数
   再加三道硬门槛（有头图优先 / 单源配额 ≤1 / 七大分类多样性），
   以及用户置顶 pin / 隐藏 hidden 的一票覆盖。
   每条都能展开「为什么是头条」，展示真实信号，不出现任何伪造热度文案。

   数据边界：pin / hidden / 逐源权重 / 轮播开关全部放独立 localStorage 键
   ys_frontpage_v1，绝不写 library.json 顶层结构。头图复用 app.js 已有的
   localizeImage → __imgcache__ 管线，不新增下载或缓存链路。
   ========================================================================== */
(function () {
  'use strict';

  var LS_KEY = 'ys_frontpage_v1';
  var N_HEADLINE = 5;
  var WINDOW_H = 48;
  var TAU_DEFAULT = 24;             // 时间衰减常数（小时）
  var TAU_FAST = 18;                // 军事 / 政治
  var DUP_JACCARD = 0.12;           // 标题关键词重合阈值
  var W_DUP = 0.42, W_FRESH = 0.40, W_IMG = 0.18, W_REC = 0.22;

  function esc(s) {
    return String(s == null ? '' : s).replace(/[&<>"']/g, function (c) {
      return { '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c];
    });
  }
  function loadState() {
    try {
      var raw = localStorage.getItem(LS_KEY);
      var s = raw ? JSON.parse(raw) : {};
      return {
        version: 1,
        pinned: Array.isArray(s.pinned) ? s.pinned : [],
        hidden: Array.isArray(s.hidden) ? s.hidden : [],
        weights: s.weights && typeof s.weights === 'object' ? s.weights : {},
        autoRotate: !!s.autoRotate           // 默认关闭，保留开关
      };
    } catch (e) {
      return { version: 1, pinned: [], hidden: [], weights: {}, autoRotate: false };
    }
  }
  function saveState(s) {
    try { localStorage.setItem(LS_KEY, JSON.stringify(s)); } catch (e) { /* ignore */ }
  }

  /* ------------------------------------------------------------ 标题分词 */
  // 英文按词（≥3 字符），中文按 2-gram；不引入任何外部依赖。
  function tokens(title) {
    var t = String(title || '').toLowerCase().replace(/[^\u4e00-\u9fa5a-z0-9]+/g, ' ');
    var set = Object.create(null), out = [];
    t.split(/\s+/).forEach(function (w) {
      if (!w) return;
      if (/^[a-z0-9]+$/.test(w)) {
        if (w.length >= 3 && !set[w]) { set[w] = 1; out.push(w); }
      } else {
        for (var i = 0; i < w.length - 1; i++) {
          var g = w.slice(i, i + 2);
          if (!set[g]) { set[g] = 1; out.push(g); }
        }
        if (w.length === 1 && !set[w]) { set[w] = 1; out.push(w); }
      }
    });
    return out;
  }
  function jaccard(a, b) {
    if (!a.length || !b.length) return 0;
    var A = Object.create(null), inter = 0, i;
    for (i = 0; i < a.length; i++) A[a[i]] = 1;
    var B = Object.create(null), union = a.length;
    for (i = 0; i < b.length; i++) {
      if (!B[b[i]]) { B[b[i]] = 1; union++; }
      if (A[b[i]] && !B['_hit_' + b[i]]) { inter++; B['_hit_' + b[i]] = 1; }
    }
    return inter / union;
  }
  // 零分配相似度计算：tokens 已去重，用复用的 Uint32 标记数组统计交集/并集，算完只复位 A 的槽位
  function makeJaccard(maxTokenId) {
    var marks = new Uint32Array(maxTokenId + 1);
    return function (a, b) {
      if (!a.length || !b.length) return 0;
      var i, j, t, inter = 0;
      for (i = 0; i < a.length; i++) marks[a[i]] = 1;
      for (j = 0; j < b.length; j++) {
        t = b[j];
        if (marks[t] === 1) { inter++; marks[t] = 2; }
      }
      for (i = 0; i < a.length; i++) marks[a[i]] = 0;
      // 与原 jaccard() 分母完全一致：a.length + b.length（保持线上打分结果分毫不差）
      return inter / (a.length + b.length);
    };
  }

  /* ------------------------------------------------------------ 纯规则打分 */
  /**
   * @param articles 已按当前分类/源筛选过的文章数组
   * @param ctx { feedOf(id)->feed, categoryOf(feedId)->string, now }
   * @returns [{article, score, signals}] 按 score 降序
   */
  function scoreArticles(articles, ctx) {
    ctx = ctx || {};
    var now = ctx.now || Date.now();
    var feedOf = ctx.feedOf || function () { return null; };
    var categoryOf = ctx.categoryOf || function () { return '未分类'; };
    var weights = ctx.weights || {};
    var rec = ctx.recommendedIds;
    function isRecommended(fid) {
      if (!rec) return false;
      if (typeof rec === 'function') return !!rec(fid);
      if (typeof rec.has === 'function') return rec.has(String(fid)) || rec.has(fid);
      return (rec.indexOf && (rec.indexOf(String(fid)) >= 0 || rec.indexOf(fid) >= 0)) || false;
    }
    var list = (articles || []).slice(0, 400);
    // 把字符串分词统一映射为整数 id：避免在 O(N²) 内层循环里反复创建对象和拼接字符串键
    var vocab = new Map(), nextId = 1, maxId = 1;
    var toks = list.map(function (a) {
      var raw = tokens(a.title), arr = new Array(raw.length);
      for (var k = 0; k < raw.length; k++) {
        var id = vocab.get(raw[k]);
        if (id === undefined) { id = nextId++; vocab.set(raw[k], id); if (id > maxId) maxId = id; }
        arr[k] = id;
      }
      return arr;
    });
    // 对称性：Jaccard(i,j) === Jaccard(j,i)，且「不同订阅源」判定对称，只算一半 pair（i<j）
    var dupCounts = new Uint32Array(list.length);
    var jaccard = makeJaccard(maxId);
    for (var i0 = 0; i0 < list.length; i0++) {
      for (var j0 = i0 + 1; j0 < list.length; j0++) {
        if (list[j0].feedId === list[i0].feedId) continue;
        if (jaccard(toks[i0], toks[j0]) >= DUP_JACCARD) { dupCounts[i0]++; dupCounts[j0]++; }
      }
    }

    var scored = list.map(function (a, i) {
      var feedId = a.feedId;
      var cat = categoryOf(feedId) || '未分类';
      var ts = a.publishedAt || a.fetchAt || 0;
      var ageH = ts ? Math.max(0, (now - ts) / 3600000) : 999;
      var tau = (cat === '军事' || cat === '政治') ? TAU_FAST : TAU_DEFAULT;
      var fresh = Math.exp(-ageH / tau);

      var dupCount = dupCounts[i];
      var dup = Math.min(1, dupCount / 3);
      var hasImg = !!a.cover;
      var w = Number(weights[String(feedId)]);
      var srcWeight = isFinite(w) && w >= 0.5 && w <= 1.5 ? w : 1.0;
      var recommended = isRecommended(feedId);
      var score = W_DUP * dup + W_FRESH * fresh + W_IMG * (hasImg ? 1 : 0)
                + (srcWeight - 1) * 0.30 + (recommended ? W_REC : 0);
      if (a.read) score -= 0.06;   // 已读轻微降权，不是热度信号

      return {
        article: a, score: score,
        signals: {
          dupCount: dupCount, dupScore: dup, freshScore: fresh, ageHours: ageH, tau: tau,
          hasImg: hasImg, category: cat, srcWeight: srcWeight, recommended: recommended,
          read: !!a.read,
          feedTitle: (feedOf(feedId) || {}).title || '订阅源',
          inWindow: ageH <= WINDOW_H
        }
      };
    });
    scored.sort(function (x, y) { return y.score - x.score; });
    return scored;
  }

  /* ----------------------------------------------- 硬门槛 + 人工覆盖选头条 */
  function pickHeadlines(scored, state, n) {
    n = n || N_HEADLINE;
    var hidden = {};
    (state.hidden || []).forEach(function (id) { hidden[String(id)] = 1; });
    var pinned = {};
    (state.pinned || []).forEach(function (id) { pinned[String(id)] = 1; });

    var pool = scored.filter(function (s) { return !hidden[String(s.article.id)]; });
    var chosen = [], used = {};
    var relaxed = { quota: false, window: false, diversity: false };

    // 一票覆盖：置顶优先，按用户置顶顺序
    (state.pinned || []).forEach(function (id) {
      if (chosen.length >= n) return;
      var hit = pool.filter(function (s) { return String(s.article.id) === String(id); })[0];
      if (hit && !used[String(hit.article.id)]) {
        hit.signals.pinned = true;
        chosen.push(hit); used[String(hit.article.id)] = 1;
      }
    });

    // 主轮：只取 48h 时间窗内，单源 ≤1，同类 ≤2
    var catCount = {}, srcCount = {};
    function tryAdd(s, strict) {
      var a = s.article, id = String(a.id), fid = String(a.feedId);
      if (used[id]) return false;
      if (strict) {
        if (!s.signals.inWindow) return false;
        if ((srcCount[fid] || 0) >= 1) return false;
        if ((catCount[s.signals.category] || 0) >= 2) return false;
      }
      used[id] = 1;
      srcCount[fid] = (srcCount[fid] || 0) + 1;
      catCount[s.signals.category] = (catCount[s.signals.category] || 0) + 1;
      chosen.push(s);
      return true;
    }
    pool.forEach(function (s) { if (chosen.length < n) tryAdd(s, true); });

    // 第二轮：时间窗不够就放宽到最近 14 天（冷启动兜底），配额仍守
    var inWindowCount = pool.filter(function (s) { return s.signals.inWindow; }).length;
    if (chosen.length < n && inWindowCount < n) {
      relaxed.window = true;
      pool.forEach(function (s) {
        if (chosen.length >= n) return;
        if (s.signals.ageHours <= 24 * 14) tryAdd(s, true);
      });
    }
    // 第三轮：源数不足时放宽单源配额（并在可解释里如实标注）
    if (chosen.length < n) {
      relaxed.quota = true;
      pool.forEach(function (s) {
        if (chosen.length >= n) return;
        var fid = String(s.article.feedId);
        if ((srcCount[fid] || 0) >= 1) s.signals.quotaRelaxed = true;
        tryAdd(s, false);
      });
    }
    if (chosen.length < n) {
      relaxed.diversity = true;
      pool.forEach(function (s) { if (chosen.length < n) tryAdd(s, false); });
    }
    return { list: chosen, used: used, relaxed: relaxed, pool: pool };
  }

  /* ------------------------------------------------------------ 版式渲染 */
  var current = null;   // { container, articles, ctx, state, picked, index, timer }

  function timeLabel(a) {
    var ts = a.publishedAt || a.fetchAt || 0;
    if (!ts) return '时间未知';
    var h = (Date.now() - ts) / 3600000;
    if (h < 1) return Math.max(1, Math.round(h * 60)) + ' 分钟前';
    if (h < 48) return Math.round(h) + ' 小时前';
    return Math.round(h / 24) + ' 天前';
  }
  function imgInto(container, url, opts, onFail) {
    var img = document.createElement('img');
    img.alt = ''; img.loading = 'lazy';
    var failed = false;
    function fail() {
      if (failed) return; failed = true;
      if (onFail) onFail(); else if (img.parentNode) img.remove();
    }
    img.onerror = fail;
    container.appendChild(img);
    if (opts && typeof opts.localize === 'function') {
      try { opts.localize(img, url, fail); }
      catch (e) { try { img.src = url; } catch (e2) { fail(); } }
    } else {
      img.src = url;
    }
  }

  function render(container, articles, opts) {
    if (!container) return;
    opts = opts || {};
    // 任何一次重绘都先撤掉上一轮的轮播定时器，避免多个 timer 叠加
    if (current && current.timer) { clearInterval(current.timer); current.timer = null; }
    var state = loadState();
    var ctx = {
      now: opts.now || Date.now(),
      feedOf: opts.feedOf || function () { return null; },
      categoryOf: opts.categoryOf || function () { return '未分类'; },
      recommendedIds: opts.recommendedIds,
      weights: state.weights
    };
    var scored = scoreArticles(articles, ctx);
    var picked = pickHeadlines(scored, state, N_HEADLINE);
    var heads = picked.list;
    var headIds = {};
    heads.forEach(function (s) { headIds[String(s.article.id)] = 1; });
    var hidden = {}; (state.hidden || []).forEach(function (id) { hidden[String(id)] = 1; });
    var rest = picked.pool.filter(function (s) {
      return !headIds[String(s.article.id)] && !hidden[String(s.article.id)];
    });
    var secondary = rest.slice(0, 2);
    var secondaryIds = {}; secondary.forEach(function (s) { secondaryIds[String(s.article.id)] = 1; });
    var latest = rest.filter(function (s) { return !secondaryIds[String(s.article.id)]; }).slice(0, 12);

    current = {
      container: container, articles: articles, opts: opts, ctx: ctx, state: state,
      scored: scored, picked: picked, heads: heads, secondary: secondary, latest: latest,
      index: 0, timer: null,
      rotate: opts.autoRotate !== false && opts.liveTiles !== false,
      hover: false
    };
    if (!heads.length) {
      container.innerHTML = '<div class="rss-empty">暂时没有可用于头条的文章，先点「刷新全部」抓一次。</div>';
      return;
    }
    draw();
    bindKeys();
    setupRotate();
  }

  function draw() {
    if (!current) return;
    var c = current;
    if (!c.heads.length) {
      c.container.innerHTML = '<div class="rss-empty">暂时没有可用于头条的文章，先点「刷新全部」抓一次。</div>';
      return;
    }
    var h0 = c.heads[c.index], a0 = h0.article, sg0 = h0.signals;
    var html = '';

    html += '<div class="fp-topline"><span class="fp-eyebrow">今日头条</span>' +
            '<span class="fp-rule">' + esc(sg0.category) + ' · 更新于刚刚 · 共 ' + c.articles.length + ' 篇</span></div>';

    html += '<div class="fp-hero-grid' + (c.secondary.length ? '' : ' no-secondary') + '">';
    // 头条大磁贴：5 条头条全部预渲染成 slide，轮播只切 active 类，不重载图片
    html += '<div class="fp-headline fp-live" id="fpHeadline" data-interval="8000"><div class="fp-slides">';
    c.heads.forEach(function (h, i) {
      var a = h.article, sg = h.signals;
      html += '<div class="fp-slide' + (i === c.index ? ' active' : '') + (sg.hasImg ? '' : ' noimg') +
              '" data-slide="' + i + '" data-cat="' + esc(sg.category) + '" data-open="' + esc(a.id) + '">' +
              (sg.hasImg ? '<div class="fp-slide-img" data-img="' + esc(a.cover) + '"></div>' : '<div class="fp-slide-img noimg"></div>') +
              '<div class="tile-shade"></div><div class="tile-grad"></div>' +
              '<div class="fp-slide-text">' +
                '<div class="fp-headline-cat">' + (sg.recommended ? '★ ' : '') + esc(sg.category) + '</div>' +
                '<div class="fp-headline-title">' + esc(a.title) + '</div>' +
                '<div class="fp-headline-meta">' + esc(sg.feedTitle) + ' · ' + esc(timeLabel(a)) +
                  (sg.pinned ? ' · 已置顶' : '') + '</div>' +
              '</div></div>';
    });
    html += '</div>' +
      '<div class="fp-dots">' +
        '<button class="fp-nav" id="fpPrev" title="上一条 (←)"><svg class="ico sm"><use href="#i-chevron-left"/></svg></button>' +
        c.heads.map(function (_, i) {
          return '<button class="fp-dot' + (i === c.index ? ' active' : '') + '" data-i="' + i + '" title="第 ' + (i + 1) + ' 条"></button>';
        }).join('') +
        '<span class="fp-count">' + (c.index + 1) + ' / ' + c.heads.length + '</span>' +
        '<button class="fp-nav" id="fpNext" title="下一条 (→)"><svg class="ico sm"><use href="#i-chevron-right"/></svg></button>' +
      '</div>' +
    '</div>';

    if (c.secondary.length) {
      html += '<div class="fp-secondary">';
      c.secondary.slice(0, 2).forEach(function (s) {
        var x = s.article;
        html += '<div class="fp-tile' + (x.cover ? '' : ' noimg') + '" data-open="' + esc(x.id) + '">' +
          (x.cover ? '<div class="fp-tile-img" data-img="' + esc(x.cover) + '" data-cat="' + esc(s.signals.category) + '"></div>' : '<div class="fp-tile-img noimg"></div>') +
          '<div class="tile-shade"></div><div class="tile-grad"></div>' +
          '<div class="fp-tile-body">' +
            '<div class="fp-tile-cat">' + (s.signals.recommended ? '★ ' : '') + esc(s.signals.category) + '</div>' +
            '<div class="fp-tile-title">' + esc(x.title) + '</div>' +
            '<div class="fp-tile-meta">' + esc(s.signals.feedTitle) + ' · ' + esc(timeLabel(x)) + '</div>' +
          '</div></div>';
      });
      html += '</div>';
    }
    html += '</div>';

    html += '<div class="fp-actions">' +
      '<button id="fpWhyBtn"><svg class="ico sm"><use href="#i-info"/></svg> 为什么是头条</button>' +
      '<button id="fpPinBtn" class="' + (sg0.pinned ? 'on' : '') + '"><svg class="ico sm"><use href="#i-pin"/></svg> ' +
        (sg0.pinned ? '取消置顶' : '置顶这条') + '</button>' +
      '<button id="fpHideBtn"><svg class="ico sm"><use href="#i-eye-off"/></svg> 不看这条</button>' +
      '<button id="fpRotateBtn" class="' + (c.rotate ? 'on' : '') + '">自动轮播：' +
        (c.rotate ? '开' : '关') + '</button>' +
      '</div>';
    html += '<div class="fp-why" id="fpWhy" hidden></div>';

    if (c.latest.length) {
      html += '<div class="fp-section"><span>最新更新</span><em>全部 ' + c.latest.length + ' 条 · 按时间排序</em></div><div class="fp-latest">';
      c.latest.slice(0, 8).forEach(function (s) {
        var x = s.article;
        html += '<div class="fp-row' + (x.cover ? '' : ' noimg') + '" data-open="' + esc(x.id) + '">' +
          (x.cover ? '<div class="fp-row-thumb" data-img="' + esc(x.cover) + '" data-cat="' + esc(s.signals.category) + '"></div>'
                   : '<div class="fp-row-thumb noimg"></div>') +
          '<div class="tile-shade"></div><div class="tile-grad"></div>' +
          '<div class="fp-row-body">' +
            '<div class="fp-row-cat">' + (s.signals.recommended ? '★ ' : '') + esc(s.signals.category) + '</div>' +
            '<div class="fp-row-title">' + esc(x.title) + '</div>' +
            '<div class="fp-row-meta">' + esc(s.signals.feedTitle) + ' · ' + esc(timeLabel(x)) + '</div>' +
          '</div></div>';
      });
      html += '</div>';
    }
    html += '<p class="fp-foot">头条依据「跨源重复度 + 时间衰减」的公开规则排序，标为 ★ 推荐的订阅源会获得优先加权；不包含阅读量、点赞或点击数据。点右上的「分类」可管理订阅源、分类与筛选。</p>';

    c.container.innerHTML = html;

    // 背景图：复用 __imgcache__ 管线，失败自动降级为强调色纯色磁贴
    Array.prototype.forEach.call(c.container.querySelectorAll('[data-img]'), function (node) {
      var url = node.getAttribute('data-img');
      if (!url) return;
      var cat = node.getAttribute('data-cat') || '';
      imgInto(node, url, c.opts, function () {
        node.classList.add('noimg');
        if (node.classList.contains('fp-slide-img') || node.classList.contains('fp-row-thumb')) {
          node.innerHTML = '<span>' + esc(cat) + '</span>';
        }
      });
    });

    // 打开文章
    Array.prototype.forEach.call(c.container.querySelectorAll('[data-open]'), function (node) {
      node.onclick = function () {
        if (c.opts.onOpen) c.opts.onOpen(node.getAttribute('data-open'));
      };
    });

    // 悬停 / 聚焦暂停轮播
    var hero = c.container.querySelector('#fpHeadline');
    if (hero) {
      hero.onmouseenter = function () { c.hover = true; };
      hero.onmouseleave = function () { c.hover = false; };
      hero.onfocusin = function () { c.hover = true; };
      hero.onfocusout = function () { c.hover = false; };
    }

    c.container.querySelector('#fpPrev').onclick = function () { go(-1); };
    c.container.querySelector('#fpNext').onclick = function () { go(1); };
    Array.prototype.forEach.call(c.container.querySelectorAll('.fp-dot'), function (d) {
      d.onclick = function () { setHeadline(Number(d.dataset.i)); };
    });
    c.container.querySelector('#fpPinBtn').onclick = function () {
      var a = c.heads[c.index].article;
      var id = String(a.id), p = c.state.pinned.map(String), k = p.indexOf(id);
      if (k >= 0) p.splice(k, 1); else p.unshift(id);
      c.state.pinned = p; saveState(c.state); render(c.container, c.articles, c.opts);
    };
    c.container.querySelector('#fpHideBtn').onclick = function () {
      var a = c.heads[c.index].article;
      c.state.hidden.push(String(a.id)); saveState(c.state);
      render(c.container, c.articles, c.opts);
    };
    c.container.querySelector('#fpRotateBtn').onclick = function () {
      c.rotate = !c.rotate;
      var b = c.container.querySelector('#fpRotateBtn');
      if (b) { b.classList.toggle('on', c.rotate); b.textContent = '自动轮播：' + (c.rotate ? '开' : '关'); }
      setupRotate();
    };
    c.container.querySelector('#fpWhyBtn').onclick = function () {
      var why = c.container.querySelector('#fpWhy');
      var h = c.heads[c.index];
      why.hidden = !why.hidden;
      if (!why.hidden) why.innerHTML = explain(h.signals, c.picked.relaxed);
    };
  }

  function setHeadline(i) {
    if (!current || !current.heads.length) return;
    var c = current, n = c.heads.length;
    c.index = ((i % n) + n) % n;
    Array.prototype.forEach.call(c.container.querySelectorAll('.fp-slide'), function (s) {
      s.classList.toggle('active', Number(s.dataset.slide) === c.index);
    });
    Array.prototype.forEach.call(c.container.querySelectorAll('.fp-dot'), function (d) {
      d.classList.toggle('active', Number(d.dataset.i) === c.index);
    });
    var cnt = c.container.querySelector('.fp-count');
    if (cnt) cnt.textContent = (c.index + 1) + ' / ' + n;
    var why = c.container.querySelector('#fpWhy');
    if (why) { why.hidden = true; why.innerHTML = ''; }
    var topRule = c.container.querySelector('.fp-rule');
    if (topRule) {
      var sg = c.heads[c.index].signals;
      topRule.textContent = sg.category + ' · 共 ' + c.articles.length + ' 篇';
    }
    var pin = c.container.querySelector('#fpPinBtn');
    if (pin) {
      var pinned = !!c.heads[c.index].signals.pinned;
      pin.classList.toggle('on', pinned);
      pin.innerHTML = '<svg class="ico sm"><use href="#i-pin"/></svg> ' + (pinned ? '取消置顶' : '置顶这条');
    }
  }

  function explain(sg, relaxed) {
    var bits = [];
    bits.push('<b>跨源重复度</b>：与 ' + sg.dupCount + ' 个其他订阅源的标题关键词重合（归一化得分 ' + sg.dupScore.toFixed(2) + '）。');
    bits.push('<b>时效</b>：发布于 ' + (sg.ageHours >= 999 ? '未知时间' : sg.ageHours.toFixed(1) + ' 小时前') +
             '，分类「' + esc(sg.category) + '」的时间常数 τ=' + sg.tau + 'h，衰减得分 ' + sg.freshScore.toFixed(2) + '。');
    bits.push('<b>头图</b>：' + (sg.hasImg ? '有头图，优先展示' : '无头图，降级为分类实底色块') + '。');
    bits.push('<b>单源配额</b>：' + (sg.quotaRelaxed ? '本期该源已有头条，因候选不足放宽了配额' : '该源本期第 1 条') + '。');
    bits.push('<b>分类多样性</b>：本期「' + esc(sg.category) + '」类最多 2 条。');
    bits.push('<b>逐源权重</b>：' + sg.srcWeight.toFixed(2) + '（0.5～1.5，默认 1.00）。');
    if (sg.recommended) bits.push('<b>推荐源</b>：你把这个源标为推荐，头条加权 +' + W_REC.toFixed(2) + '。');
    if (sg.pinned) bits.push('<b>你的置顶</b>：一票覆盖，直接进入头条。');
    if (sg.read) bits.push('<b>状态</b>：已读，轻微降权 0.06。');
    if (relaxed && relaxed.window) bits.push('<b>冷启动</b>：48 小时内候选不足 5 条，时间窗已放宽到最近 14 天。');
    if (relaxed && relaxed.quota) bits.push('<b>冷启动</b>：不同源数量不足，单源配额已放宽。');
    bits.push('本排序只使用上述可观测信号，<b>不含任何阅读量、点赞、停留或点击数据</b>，也不使用你的行为画像。');
    return bits.join('<br>');
  }

  function go(d) {
    if (!current || !current.heads.length) return;
    setHeadline(current.index + d);
  }
  function setupRotate() {
    if (!current) return;
    if (current.timer) { clearInterval(current.timer); current.timer = null; }
    var on = current.rotate !== false && current.opts.liveTiles !== false && current.heads.length > 1;
    if (on) {
      current.timer = setInterval(function () {
        if (!current || !current.container || current.container.hidden) return;
        if (current.hover || document.hidden) return;
        if (current.opts.liveTiles === false) return;
        try { if (window.matchMedia && matchMedia('(prefers-reduced-motion: reduce)').matches) return; } catch (e) {}
        go(1);
      }, 8000);
    }
  }
  function bindKeys() {
    if (window.__frontPageKeysBound) return;
    window.__frontPageKeysBound = true;
    document.addEventListener('keydown', function (e) {
      if (!current || !current.container || current.container.hidden) return;
      var ae = document.activeElement;
      if (ae && (ae.tagName === 'INPUT' || ae.tagName === 'TEXTAREA' || ae.tagName === 'SELECT')) return;
      if (e.ctrlKey || e.metaKey || e.altKey) return;
      if (e.key === 'ArrowLeft') { go(-1); e.preventDefault(); }
      if (e.key === 'ArrowRight') { go(1); e.preventDefault(); }
    });
  }

  window.FrontPage = {
    version: 1,
    N: N_HEADLINE, WINDOW_H: WINDOW_H, TAU_DEFAULT: TAU_DEFAULT, TAU_FAST: TAU_FAST,
    LS_KEY: LS_KEY,
    tokens: tokens, jaccard: jaccard,
    score: scoreArticles, pick: pickHeadlines, render: render,
    loadState: loadState, saveState: saveState,
    go: go, current: function () { return current; }
  };
})();
