/**
 * 全局状态：书架 / 书签 / 笔记 / 设置 / 书源。
 * 内存里一份，写入防抖，统一落到一个 library.json（Windows）或 IndexedDB（浏览器）。
 */
(function (global) {
  'use strict';

  const DEFAULT_SETTINGS = {
    fontSize: 19,
    lineSpacing: 1.75,
    fontFamily: 'serif',
    pageWidth: 780,
    theme: 'system',          // system | light | dark
    readerBg: 'paper',        // paper | white | green | gray | dark | black
    autoOpenLast: true,
    showToc: true,
    showPanel: false,
    smoothScroll: true,
    restoreScroll: true,
    pageStep: 0.92,           // 一次翻页滚动视口高度的比例
    view: 'grid',             // grid | list
    // ---- 桌面端常驻（仅 Electron 生效）----
    autostart: true,          // 开机自启（注册 Windows 登录项；仅桌面端）
    minimizeToTray: true,     // 关闭窗口时驻留系统托盘（仅桌面端）
    // ---- RSS + AI 翻译设置 ----
    translateEnabled: false,
    translateApiBase: 'https://api.openai.com/v1',
    translateApiKey: '',
    translateModel: 'gpt-4o-mini',
    translateTargetLang: '简体中文',
    translateTemperature: 0.2,
    translateCacheLimit: 500,
    // ---- 语音朗读设置 ----
    ttsVoice: 'xiaoxiao',      // 音色 id（男声 yunjian/yunxi/yunyang/yunxia；女声 xiaoxiao/xiaoyi/xiaobei/xiaoni）
    ttsMood: 'intimate',       // 氛围配方 key（natural/intimate/magnetic/tender/playful/storytelling）
    ttsRate: null,             // 自定义语速覆盖（null=用氛围预设）
    ttsPitch: null,            // 自定义音调覆盖
    ttsCacheLimit: 500,        // 朗读缓存条数上限（滚动淘汰）
    ttsAutoPlayNext: false,    // 朗读完一段自动下一段
    // ---- RSS 订阅自动刷新 ----
    rssRefreshMode: 'manual',       // manual | onopen | scheduled
    rssRefreshHours: 6,             // onopen：距上次刷新多少小时才补刷（1..72）
    rssRefreshTimes: ['08:00', '20:00'], // scheduled：时间点（HH:mm，最多 8 个）
    rssAutoLastAt: 0,               // 上次成功自动刷新时间戳（毫秒）
    rssRemovedCategories: [],       // 用户删过的内置分类（防默认分类重新出现）
    motivationEnabled: true         // 劝学提醒（距上次读书12h后白天推送一句诗）
  };

  const DEFAULT_SOURCES = [{
    id: 'gutenberg',
    name: '古登堡计划（公共领域）',
    url: 'https://www.gutenberg.org/ebooks/search.opds/',
    searchTemplate: 'https://www.gutenberg.org/ebooks/search.opds/?query={searchTerms}',
    detailBase: 'https://www.gutenberg.org',
    user: '',
    pass: '',
    builtin: true
  }];

  // ------------------------------------------------------------------------
  // RSS 分类与内置优质订阅源
  // JSON 结构加字段天然兼容：老 library.json 缺字段时由 blank() 兜底，
  // seed 只「按 URL 补缺失」，绝不删除或覆盖用户已有的源与归类。
  // ------------------------------------------------------------------------
  const RSS_UNCATEGORIZED = '未分类';
  const DEFAULT_RSS_CATEGORIES = ['时尚', '科技', '文艺', '体育', '经济', '政治', '军事'];
  const RSS_DEFAULTS_VERSION = 1;

  // 实测可访问（2026-11）的优质订阅源；中文源优先，境外源为辅。与安卓端清单一致。
  const DEFAULT_RSS_FEEDS = [
    // 时尚
    { title: 'Hypebeast 中文', url: 'https://hypebeast.cn/feed', siteUrl: 'https://hypebeast.cn/', category: '时尚' },
    { title: 'NOWRE 潮流生活', url: 'https://www.nowre.com/feed', siteUrl: 'https://www.nowre.com/', category: '时尚' },
    { title: 'Vogue', url: 'https://www.vogue.com/feed/rss', siteUrl: 'https://www.vogue.com/', category: '时尚' },
    { title: 'Hypebeast', url: 'https://hypebeast.com/feed', siteUrl: 'https://hypebeast.com/', category: '时尚' },
    // 科技
    { title: 'IT之家', url: 'https://www.ithome.com/rss/', siteUrl: 'https://www.ithome.com/', category: '科技' },
    { title: '少数派', url: 'https://sspai.com/feed', siteUrl: 'https://sspai.com/', category: '科技' },
    { title: 'Solidot 奇客资讯', url: 'https://www.solidot.org/index.rss', siteUrl: 'https://www.solidot.org/', category: '科技' },
    { title: '爱范儿', url: 'https://www.ifanr.com/feed', siteUrl: 'https://www.ifanr.com/', category: '科技' },
    { title: 'The Verge', url: 'https://www.theverge.com/rss/index.xml', siteUrl: 'https://www.theverge.com/', category: '科技' },
    // 文艺
    { title: '豆瓣书评', url: 'https://www.douban.com/feed/review/book', siteUrl: 'https://book.douban.com/', category: '文艺' },
    { title: '豆瓣影评', url: 'https://www.douban.com/feed/review/movie', siteUrl: 'https://movie.douban.com/', category: '文艺' },
    { title: 'Literary Hub', url: 'https://lithub.com/feed/', siteUrl: 'https://lithub.com/', category: '文艺' },
    { title: 'Aeon 随笔', url: 'https://aeon.co/feed.rss', siteUrl: 'https://aeon.co/', category: '文艺' },
    { title: '机核', url: 'https://www.gcores.com/rss', siteUrl: 'https://www.gcores.com/', category: '文艺' },
    // 体育
    { title: '中新网·体育', url: 'https://www.chinanews.com.cn/rss/sports.xml', siteUrl: 'https://www.chinanews.com.cn/', category: '体育' },
    { title: 'ESPN', url: 'https://www.espn.com/espn/rss/news', siteUrl: 'https://www.espn.com/', category: '体育' },
    { title: 'ESPN · NBA', url: 'https://www.espn.com/espn/rss/nba/news', siteUrl: 'https://www.espn.com/nba/', category: '体育' },
    { title: 'Sky Sports', url: 'https://www.skysports.com/rss/12040', siteUrl: 'https://www.skysports.com/', category: '体育' },
    // 经济
    { title: '中新网·财经', url: 'https://www.chinanews.com.cn/rss/finance.xml', siteUrl: 'https://www.chinanews.com.cn/', category: '经济' },
    { title: 'CNBC', url: 'https://www.cnbc.com/id/20910258/device/rss/rss.html', siteUrl: 'https://www.cnbc.com/', category: '经济' },
    { title: 'NPR · 商业', url: 'https://feeds.npr.org/1006/rss.xml', siteUrl: 'https://www.npr.org/', category: '经济' },
    { title: 'WSJ · 市场', url: 'https://feeds.a.dj.com/rss/RSSMarketsMain.xml', siteUrl: 'https://www.wsj.com/', category: '经济' },
    // 政治
    { title: '中新网·要闻', url: 'https://www.chinanews.com.cn/rss/importnews.xml', siteUrl: 'https://www.chinanews.com.cn/', category: '政治' },
    { title: '中新网·滚动', url: 'https://www.chinanews.com.cn/rss/scroll-news.xml', siteUrl: 'https://www.chinanews.com.cn/', category: '政治' },
    { title: 'NPR News', url: 'https://feeds.npr.org/1001/rss.xml', siteUrl: 'https://www.npr.org/', category: '政治' },
    { title: 'Politico Playbook', url: 'https://rss.politico.com/playbook.xml', siteUrl: 'https://www.politico.com/', category: '政治' },
    // 军事
    { title: 'The War Zone', url: 'https://www.twz.com/feed', siteUrl: 'https://www.twz.com/', category: '军事' },
    { title: 'Defense News', url: 'https://www.defensenews.com/arc/outboundfeeds/rss/', siteUrl: 'https://www.defensenews.com/', category: '军事' },
    { title: 'Defense News·空战', url: 'https://www.defensenews.com/arc/outboundfeeds/rss/category/air/?outputType=xml', siteUrl: 'https://www.defensenews.com/', category: '军事' },
    { title: 'Defense News·陆战', url: 'https://www.defensenews.com/arc/outboundfeeds/rss/category/land/?outputType=xml', siteUrl: 'https://www.defensenews.com/', category: '军事' },
    { title: 'Military Times', url: 'https://www.militarytimes.com/rss/', siteUrl: 'https://www.militarytimes.com/', category: '军事' },
    { title: 'Naval News', url: 'https://www.navalnews.com/feed', siteUrl: 'https://www.navalnews.com/', category: '军事' },
    { title: 'Defense One', url: 'https://www.defenseone.com/rss/all/', siteUrl: 'https://www.defenseone.com/', category: '军事' }
  ];

  function blank() {
    return {
      version: 1,
      books: [],
      bookmarks: [],
      notes: [],
      sources: JSON.parse(JSON.stringify(DEFAULT_SOURCES)),
      settings: Object.assign({}, DEFAULT_SETTINGS),
      lastBookId: null,
      rssFeeds: [],       // RSS 订阅源（每条含 category）
      rssArticles: [],    // RSS 文章（含译文）
      translations: [],   // 翻译段落缓存
      rssCustomCategories: [],  // 用户自定义分类
      rssRemovedUrls: [],       // 用户主动删过的订阅源地址（seed 永久跳过，避免「删了又被加回来」）
      rssDefaultsVersion: 0,    // 默认源已补齐到的版本
      builtinGuideSeeded: false // 默认使用说明是否已注入书架
    };
  }

  class Store {
    constructor() {
      this.data = blank();
      this._timer = null;
      this._listeners = [];
      this.ready = false;
    }
    async init() {
      let loaded = null;
      try { loaded = await global.ReaderAPI.loadState(); } catch (e) { loaded = null; }
      if (loaded && typeof loaded === 'object') {
        const d = blank();
        this.data = Object.assign(d, loaded);
        this.data.settings = Object.assign({}, DEFAULT_SETTINGS, loaded.settings || {});
        if (!Array.isArray(this.data.settings.rssRemovedCategories)) {
          this.data.settings.rssRemovedCategories = [];
        }
        if (!Array.isArray(this.data.sources) || !this.data.sources.length) {
          this.data.sources = JSON.parse(JSON.stringify(DEFAULT_SOURCES));
        } else {
          // 保证内置源存在
          if (!this.data.sources.some(s => s.id === 'gutenberg')) {
            this.data.sources.unshift(JSON.parse(JSON.stringify(DEFAULT_SOURCES[0])));
          }
        }
        // RSS + 翻译：老数据缺字段时用空数组兜底（blank() 已给默认，这里防类型异常）
        for (const k of ['rssFeeds', 'rssArticles', 'translations', 'rssCustomCategories', 'rssRemovedUrls']) {
          if (!Array.isArray(this.data[k])) this.data[k] = [];
        }
      }
      // 幂等补齐默认源与分类；只增不删，不覆盖用户手动改过的归类
      const dirty = this.seedRssDefaults();
      this.ready = true;
      if (dirty) this.save();
      this.emit();
      return this.data;
    }

    /** 返回是否发生了数据变更（供调用方决定是否写盘） */
    seedRssDefaults() {
      let dirty = false;
      const d = this.data;
      if (!Array.isArray(d.rssFeeds)) { d.rssFeeds = []; dirty = true; }
      if (!Array.isArray(d.rssCustomCategories)) { d.rssCustomCategories = []; dirty = true; }

      if (!Array.isArray(d.rssRemovedUrls)) { d.rssRemovedUrls = []; dirty = true; }
      if (!Array.isArray(d.settings.rssRemovedCategories)) { d.settings.rssRemovedCategories = []; dirty = true; }
      const byUrl = new Map(DEFAULT_RSS_FEEDS.map(f => [f.url, f]));
      const existing = new Set(d.rssFeeds.map(f => (f.url || '').trim()));
      const removed = new Set(d.rssRemovedUrls.map(u => String(u || '').trim()));
      const goneCats = new Set(d.settings.rssRemovedCategories);

      // 已有源：只补缺失的 category，绝不覆盖用户改过的分类，也不补回已删分类
      d.rssFeeds.forEach(f => {
        if (!f.category) {
          const def = byUrl.get((f.url || '').trim());
          f.category = (def && !goneCats.has(def.category)) ? def.category : RSS_UNCATEGORIZED;
          dirty = true;
        }
      });

      // 首次（或新增版本）按 URL 补齐默认源，已删掉的源不会被加回来
      const seeded = Number(d.rssDefaultsVersion) || 0;
      if (seeded < RSS_DEFAULTS_VERSION) {
        DEFAULT_RSS_FEEDS.forEach(f => {
          if (existing.has(f.url) || removed.has(f.url)) return;
          d.rssFeeds.push({
            id: 'f' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5),
            title: f.title, url: f.url, siteUrl: f.siteUrl, description: '',
            category: goneCats.has(f.category) ? RSS_UNCATEGORIZED : f.category,
            recommended: false, enabled: true, addedAt: Date.now(),
            lastFetchedAt: 0, lastError: ''
          });
          existing.add(f.url);
          dirty = true;
        });
        d.rssDefaultsVersion = RSS_DEFAULTS_VERSION;
        dirty = true;
      }
      return dirty;
    }
    onChange(cb) { this._listeners.push(cb); }
    emit() { this._listeners.forEach(cb => { try { cb(this.data); } catch (e) { console.warn(e); } }); }
    save() {
      clearTimeout(this._timer);
      this._timer = setTimeout(() => {
        global.ReaderAPI.saveState(this.data).catch(e => console.warn('保存失败', e));
      }, 350);
    }
    saveNow() {
      clearTimeout(this._timer);
      return global.ReaderAPI.saveState(this.data);
    }

    // ---- 书
    books() { return this.data.books.slice().sort((a, b) => (b.lastRead || b.addedAt || 0) - (a.lastRead || a.addedAt || 0)); }
    book(id) { return this.data.books.find(b => b.id === id) || null; }
    addBook(meta) {
      const b = Object.assign({
        id: 'b' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
        addedAt: Date.now(), lastRead: 0, author: '', cover: '',
        progress: { chapterIndex: 0, blockIndex: 0, ratio: 0, scrollTop: 0, page: 0 }
      }, meta);
      this.data.books.push(b);
      this.save(); this.emit();
      return b;
    }
    updateBook(id, patch) {
      const b = this.book(id);
      if (!b) return null;
      Object.assign(b, patch);
      this.save(); this.emit();
      return b;
    }
    removeBook(id) {
      this.data.books = this.data.books.filter(b => b.id !== id);
      this.data.bookmarks = this.data.bookmarks.filter(x => x.bookId !== id);
      this.data.notes = this.data.notes.filter(x => x.bookId !== id);
      if (this.data.lastBookId === id) this.data.lastBookId = null;
      this.save(); this.emit();
    }

    // ---- 书签 / 笔记
    bookmarks(bookId) {
      return this.data.bookmarks.filter(x => x.bookId === bookId)
        .sort((a, b) => b.createdAt - a.createdAt);
    }
    addBookmark(bm) {
      const dup = this.data.bookmarks.find(x =>
        x.bookId === bm.bookId && x.chapterIndex === bm.chapterIndex && Math.abs((x.ratio || 0) - (bm.ratio || 0)) < 0.001);
      if (dup) return null;
      const item = Object.assign({ id: 'k' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5), createdAt: Date.now() }, bm);
      this.data.bookmarks.push(item);
      this.save(); this.emit();
      return item;
    }
    removeBookmark(id) {
      this.data.bookmarks = this.data.bookmarks.filter(x => x.id !== id);
      this.save(); this.emit();
    }
    notes(bookId) {
      return this.data.notes.filter(x => x.bookId === bookId)
        .sort((a, b) => b.createdAt - a.createdAt);
    }
    addNote(n) {
      const item = Object.assign({ id: 'n' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5), createdAt: Date.now(), updatedAt: Date.now() }, n);
      this.data.notes.push(item);
      this.save(); this.emit();
      return item;
    }
    updateNote(id, patch) {
      const n = this.data.notes.find(x => x.id === id);
      if (!n) return;
      Object.assign(n, patch, { updatedAt: Date.now() });
      this.save(); this.emit();
    }
    removeNote(id) {
      this.data.notes = this.data.notes.filter(x => x.id !== id);
      this.save(); this.emit();
    }

    // ---- 设置 / 书源
    settings() { return this.data.settings; }
    setSetting(k, v) { this.data.settings[k] = v; this.save(); this.emit(); }
    sources() { return this.data.sources; }
    addSource(s) {
      const item = Object.assign({ id: 's' + Date.now().toString(36), builtin: false }, s);
      this.data.sources.push(item);
      this.save(); this.emit();
      return item;
    }
    removeSource(id) {
      this.data.sources = this.data.sources.filter(s => s.id !== id || s.builtin);
      this.save(); this.emit();
    }

    // ---- RSS 分类（内置与自定义一律可改名、可删除）
    removedCategories() { return (this.data.settings.rssRemovedCategories || []).slice(); }
    categories() {
      const gone = new Set(this.data.settings.rssRemovedCategories || []);
      return DEFAULT_RSS_CATEGORIES.concat(
        (this.data.rssCustomCategories || []).filter(c => !DEFAULT_RSS_CATEGORIES.includes(c))
      ).filter(c => !gone.has(c));
    }
    customCategories() { return (this.data.rssCustomCategories || []).slice(); }
    isBuiltinCategory(name) { return DEFAULT_RSS_CATEGORIES.includes(name); }
    categoryOf(f) { return (f && f.category) || RSS_UNCATEGORIZED; }
    feedIdsInCategory(cat) {
      if (!cat) return null;
      return new Set(this.data.rssFeeds.filter(f => this.categoryOf(f) === cat).map(f => f.id));
    }
    addCategory(name) {
      const n = String(name || '').trim();
      if (!n || n === RSS_UNCATEGORIZED || this.categories().includes(n)) return false;
      if (!Array.isArray(this.data.rssCustomCategories)) this.data.rssCustomCategories = [];
      this.data.rssCustomCategories.push(n);
      // 重新启用曾被删掉的内置名时，解除墓碑，避免刚建好又被过滤
      this.data.settings.rssRemovedCategories =
        (this.data.settings.rssRemovedCategories || []).filter(c => c !== n);
      this.save(); this.emit();
      return true;
    }
    renameCategory(old, next) {
      const o = String(old || '').trim(); const n = String(next || '').trim();
      const all = DEFAULT_RSS_CATEGORIES.concat(this.data.rssCustomCategories || []);
      if (!o || !n || o === n || n === RSS_UNCATEGORIZED || !all.includes(o)) return false;
      if (this.categories().includes(n)) return false;
      const custom = this.data.rssCustomCategories || [];
      const gone = (this.data.settings.rssRemovedCategories || []).slice();
      // 内置分类改名：原名入墓碑防止重启复活，新名落自定义列表
      if (DEFAULT_RSS_CATEGORIES.includes(o) && !gone.includes(o)) gone.push(o);
      if (!DEFAULT_RSS_CATEGORIES.includes(n) && !custom.includes(n)) {
        this.data.rssCustomCategories = custom.concat([n]);
      }
      this.data.settings.rssRemovedCategories = gone.filter(c => c !== n);
      this.data.rssFeeds.forEach(f => { if (f.category === o) f.category = n; });
      this.save(); this.emit();
      return true;
    }
    removeCategory(name) {
      const n = String(name || '').trim();
      const all = DEFAULT_RSS_CATEGORIES.concat(this.data.rssCustomCategories || []);
      if (!all.includes(n)) return false;
      const gone = this.data.settings.rssRemovedCategories || [];
      if (!gone.includes(n)) gone.push(n);
      this.data.settings.rssRemovedCategories = gone;
      this.data.rssCustomCategories = (this.data.rssCustomCategories || []).filter(c => c !== n);
      this.data.rssFeeds.forEach(f => { if (f.category === n) f.category = RSS_UNCATEGORIZED; });
      this.save(); this.emit();
      return true;
    }
    setFeedCategory(id, cat) {
      const f = this.feed(id);
      if (!f) return false;
      const c = (cat === RSS_UNCATEGORIZED ? '' : String(cat || '').trim()) || RSS_UNCATEGORIZED;
      if (c !== RSS_UNCATEGORIZED &&
          (this.data.settings.rssRemovedCategories || []).includes(c)) return false;
      f.category = c;
      this.save(); this.emit();
      return true;
    }

    // ---- RSS 订阅源
    feeds() { return this.data.rssFeeds.slice().sort((a, b) => (a.title || '').localeCompare(b.title || '')); }
    feed(id) { return this.data.rssFeeds.find(f => f.id === id) || null; }
    addFeed(f) {
      const item = Object.assign({
        id: 'f' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5),
        title: '', url: '', siteUrl: '', description: '', category: RSS_UNCATEGORIZED,
        recommended: false, enabled: true, addedAt: Date.now(), lastFetchedAt: 0, lastError: ''
      }, f);
      if (!item.category) item.category = RSS_UNCATEGORIZED;
      this.data.rssFeeds.push(item);
      this.save(); this.emit();
      return item;
    }
    updateFeed(id, patch) {
      const f = this.feed(id);
      if (!f) return null;
      Object.assign(f, patch);
      this.save(); this.emit();
      return f;
    }
    /** 标记 / 取消标记推荐源（推荐源在今日头条中获得优先加权） */
    setFeedRecommended(id, on) {
      return !!this.updateFeed(id, { recommended: !!on });
    }
    recommendedIds() {
      return new Set(this.data.rssFeeds.filter(f => !!f.recommended).map(f => f.id));
    }
    removeFeed(id) {
      const gone = this.data.rssFeeds.find(f => f.id === id);
      if (gone && (gone.url || '').trim()) {
        if (!Array.isArray(this.data.rssRemovedUrls)) this.data.rssRemovedUrls = [];
        const u = gone.url.trim();
        if (!this.data.rssRemovedUrls.includes(u)) this.data.rssRemovedUrls.push(u);
      }
      this.data.rssFeeds = this.data.rssFeeds.filter(f => f.id !== id);
      this.data.rssArticles = this.data.rssArticles.filter(a => a.feedId !== id);
      this.save(); this.emit();
    }

    // ---- RSS 文章（feedId 为 0/null 时全部；category 为空时不过滤）
    articles(feedId, category) {
      let list = this.data.rssArticles;
      if (feedId) list = list.filter(a => a.feedId === feedId);
      const ids = category ? this.feedIdsInCategory(category) : null;
      if (ids) list = list.filter(a => ids.has(a.feedId));
      return list.slice().sort((a, b) => (b.publishedAt || b.fetchAt || 0) - (a.publishedAt || a.fetchAt || 0));
    }
    article(id) { return this.data.rssArticles.find(a => a.id === id) || null; }
    /** 按 feedId+guid 去重插入；返回 {added, article} */
    upsertArticle(a) {
      const dup = this.data.rssArticles.find(x => x.feedId === a.feedId && x.guid === a.guid);
      if (dup) {
        // 刷新内容但保留已读/收藏/译文
        dup.title = a.title; dup.link = a.link; dup.author = a.author;
        dup.publishedAt = a.publishedAt; dup.summary = a.summary;
        if (a.cover) dup.cover = a.cover; // 头图：有新值才覆盖，避免偶发解析失败抹掉旧图
        dup.contentHtml = a.contentHtml; dup.contentText = a.contentText;
        dup.fetchAt = a.fetchAt || Date.now();
        return { added: false, article: dup };
      }
      const item = Object.assign({
        id: 'a' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
        feedId: '', guid: '', title: '', link: '', author: '', publishedAt: 0,
        summary: '', cover: '', contentHtml: '', contentText: '', translatedHtml: '',
        fetchAt: Date.now(), read: false, starred: false, translateMode: 'original'
      }, a);
      this.data.rssArticles.push(item);
      return { added: true, article: item };
    }
    patchArticle(id, patch) {
      const a = this.article(id);
      if (!a) return null;
      Object.assign(a, patch);
      this.save(); this.emit();
      return a;
    }
    removeArticlesOfFeed(feedId) {
      this.data.rssArticles = this.data.rssArticles.filter(a => a.feedId !== feedId);
      this.save(); this.emit();
    }

    // ---- 翻译缓存（key 命中 + 上限滚动淘汰）
    translateCacheGet(key) {
      const c = this.data.translations.find(x => x.key === key);
      if (c) { c.hits = (c.hits || 0) + 1; }
      return c || null;
    }
    translateCachePut(entry) {
      const item = Object.assign({ hits: 0, createdAt: Date.now() }, entry);
      const exist = this.data.translations.findIndex(x => x.key === item.key);
      if (exist >= 0) this.data.translations.splice(exist, 1);
      this.data.translations.push(item);
      // 滚动淘汰：超过上限按 createdAt 升序删最旧
      const limit = Math.max(50, Math.min(5000, Number(this.data.settings.translateCacheLimit) || 500));
      if (this.data.translations.length > limit) {
        this.data.translations.sort((a, b) => (a.createdAt || 0) - (b.createdAt || 0));
        this.data.translations = this.data.translations.slice(this.data.translations.length - limit);
      }
      this.save();
      return item;
    }
    translateCacheStats() {
      const bytes = this.data.translations.reduce((n, x) => n + ((x.text || '').length + (x.translated || '').length) * 2, 0);
      return { count: this.data.translations.length, bytes };
    }
    clearTranslateCache() { this.data.translations = []; this.save(); this.emit(); }
  }

  global.Store = new Store();
  global.DEFAULT_SETTINGS = DEFAULT_SETTINGS;
})(window);
