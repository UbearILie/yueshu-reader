/**
 * 全局状态：书架 / 书签 / 笔记 / 设置 / 书源。
 * 内存里一份，写入防抖，统一落到一个 library.json（Windows）或 IndexedDB（浏览器）。
 */
(function (global) {
  'use strict';

  // RSS 正文/译文不进入 library.json 正文对象：按 id 分片存到 data/rss-bodies/，按需读入并以不可枚举属性挂载
  const ARTICLE_BODY_KEYS = ['contentHtml', 'contentText', 'translatedHtml', 'translatedText'];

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
    rssRemovedCategories: [],       // 旧版：已删 RSS 分类（仅用于 v2→v3 迁移）
    motivationEnabled: true,        // 劝学提醒（距上次读书12h后白天推送一句诗）
    // ---- v3 合集模型：RSS 分类与书单共用（仅存在 settings 内部，library.json 顶层不变）----
    accent: '#0050EF',              // WP8 强调色
    liveTiles: true,                // WP10 动态磁贴：封面 / 头条自动翻面与轮播（悬停暂停）
    collections: [],                // [{id, kind:'rss'|'books', name, note, cover, color, order, builtin}]
    collectionLinks: { rss: {}, books: {} }, // { rss: {feedId:[cid]}, books: {bookId:[cid]} }
    collectionSeedVersion: 0        // 0/缺省 = 尚未从旧数据迁移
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
  const UNCAT = '__uncat__'; // 虚拟分类：未归入任何 RSS 分类的源
  const DEFAULT_RSS_CATEGORIES = ['时尚', '科技', '文艺', '体育', '经济', '政治', '军事'];
  const RSS_DEFAULTS_VERSION = 1;

  // Windows Phone 8 / Windows 8 标准 20 色强调色板
  const WP8_COLORS = [
    { name: '青柠', hex: '#A4C400' }, { name: '草绿', hex: '#60A917' },
    { name: '翡翠', hex: '#008A00' }, { name: '青', hex: '#1BA1E2' },
    { name: '钴蓝', hex: '#0050EF' }, { name: '靛', hex: '#6A00FF' },
    { name: '紫罗兰', hex: '#AA00FF' }, { name: '粉', hex: '#F472D0' },
    { name: '洋红', hex: '#D80073' }, { name: '深红', hex: '#A20025' },
    { name: '红', hex: '#E51400' }, { name: '橙', hex: '#FA6800' },
    { name: '琥珀', hex: '#F0A30A' }, { name: '黄', hex: '#E3C800' },
    { name: '棕', hex: '#825A2C' }, { name: '橄榄', hex: '#6D8764' },
    { name: '钢蓝灰', hex: '#647687' }, { name: '藕紫', hex: '#76608A' },
    { name: '赭', hex: '#A0522D' }, { name: '灰褐', hex: '#87794E' }
  ];
  const KIND_RSS = 'rss';
  const KIND_BOOKS = 'books';
  function newCollectionId() {
    return 'c' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6);
  }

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
      settings: Object.assign({}, DEFAULT_SETTINGS, { collections: [], collectionLinks: { rss: {}, books: {} } }),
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
      this._saveChain = Promise.resolve();
      this._legacyBodyPromise = null;
      this._pendingLegacyBodies = new Map();
      this._dirtyBodies = new Map();
      this._bodyDrainPromise = null;
      this._bodyLoadedIds = new Set();
      this._touchedBodyIds = new Set();
      this._byId = null;
      this._byFeedGuid = null;
      this._indexRef = null;
    }
    async init() {
      let loaded = null;
      try { loaded = await global.ReaderAPI.loadState(); } catch (e) { loaded = null; }
      if (loaded && typeof loaded === 'object') {
        const d = blank();
        this.data = Object.assign(d, loaded);
        this.data.settings = Object.assign({}, DEFAULT_SETTINGS, { collections: [], collectionLinks: { rss: {}, books: {} } }, loaded.settings || {});
        if (!Array.isArray(this.data.settings.rssRemovedCategories)) {
          this.data.settings.rssRemovedCategories = [];
        }
        if (!Array.isArray(this.data.settings.collections)) {
          this.data.settings.collections = [];
        }
        if (!this.data.settings.collectionLinks || typeof this.data.settings.collectionLinks !== 'object') {
          this.data.settings.collectionLinks = { rss: {}, books: {} };
        }
        if (!this.data.settings.collectionLinks.rss) this.data.settings.collectionLinks.rss = {};
        if (!this.data.settings.collectionLinks.books) this.data.settings.collectionLinks.books = {};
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
      // 幂等：先把 v2 分类迁入合集模型，再补齐默认源；只增不删，不覆盖用户手改的归类
      const migrated = this.ensureCollections();
      const seeded = this.seedRssDefaults();
      const dirty = migrated || seeded;
      this.ready = true;
      if (this._hasBodyApi()) this._startBodyOffloadMigration();
      if (dirty) this.save();
      this.emit();
      return this.data;
    }

    /** v2 → v3：把旧 rssCustomCategories / rssRemovedCategories / feed.category 迁成合集与多对多链接 */
    ensureCollections() {
      const d = this.data, s = d.settings;
      if (Number(s.collectionSeedVersion) >= 1) {
        // 老字段类型兜底
        if (!Array.isArray(s.collections)) s.collections = [];
        if (!s.collectionLinks || typeof s.collectionLinks !== 'object') s.collectionLinks = { rss: {}, books: {} };
        if (!s.collectionLinks.rss) s.collectionLinks.rss = {};
        if (!s.collectionLinks.books) s.collectionLinks.books = {};
        return false;
      }
      const removed = new Set((s.rssRemovedCategories || []).map(x => String(x || '').trim()));
      const cols = [];
      const pushCol = (name, builtin) => {
        const order = cols.length;
        cols.push({
          id: newCollectionId(), kind: KIND_RSS, name, note: '', cover: '',
          color: WP8_COLORS[order % WP8_COLORS.length].hex, order, builtin: !!builtin
        });
      };
      DEFAULT_RSS_CATEGORIES.forEach(n => { if (!removed.has(n)) pushCol(n, true); });
      (d.rssCustomCategories || []).forEach(n => {
        const name = String(n || '').trim();
        if (!name || removed.has(name) || cols.some(c => c.name === name)) return;
        pushCol(name, false);
      });
      // 源上残存的分类名（含改名后的自定义名）若不在合集里则补建
      (d.rssFeeds || []).forEach(f => {
        const cat = String(f.category || '').trim();
        if (!cat || cat === RSS_UNCATEGORIZED || removed.has(cat) || cols.some(c => c.name === cat)) return;
        pushCol(cat, false);
      });
      const byName = new Map(cols.map(c => [c.name, c]));
      const rssLinks = {};
      (d.rssFeeds || []).forEach(f => {
        const cat = String(f.category || '').trim();
        const col = byName.get(cat);
        if (col) rssLinks[f.id] = [col.id];
      });
      s.collections = cols;
      s.collectionLinks = { rss: rssLinks, books: {} };
      s.collectionSeedVersion = 1;
      // 同步 feed.category 为第一个分类名，便于降级时旧版仍能识别
      (d.rssFeeds || []).forEach(f => {
        const col = (rssLinks[f.id] || []).map(id => cols.find(c => c.id === id)).filter(Boolean)[0];
        f.category = col ? col.name : RSS_UNCATEGORIZED;
      });
      return true;
    }

    /** 返回是否发生了数据变更（供调用方决定是否写盘） */
    seedRssDefaults() {
      let dirty = false;
      const d = this.data;
      if (!Array.isArray(d.rssFeeds)) { d.rssFeeds = []; dirty = true; }
      if (!Array.isArray(d.rssCustomCategories)) { d.rssCustomCategories = []; dirty = true; }

      if (!Array.isArray(d.rssRemovedUrls)) { d.rssRemovedUrls = []; dirty = true; }
      if (!Array.isArray(d.settings.rssRemovedCategories)) { d.settings.rssRemovedCategories = []; dirty = true; }
      const existing = new Set(d.rssFeeds.map(f => (f.url || '').trim()));
      const removed = new Set(d.rssRemovedUrls.map(u => String(u || '').trim()));

      // 已有源：仅补缺失的 category 字符串（真正归类以 collectionLinks 为准）
      d.rssFeeds.forEach(f => {
        if (!f.category) { f.category = RSS_UNCATEGORIZED; dirty = true; }
      });

      // 首次（或新增版本）按 URL 补齐默认源，已删掉的源不会被加回来；
      // 默认分类若已被用户删除，则不自动归入该分类（留在未分类）
      const seeded = Number(d.rssDefaultsVersion) || 0;
      if (seeded < RSS_DEFAULTS_VERSION) {
        DEFAULT_RSS_FEEDS.forEach(f => {
          if (existing.has(f.url) || removed.has(f.url)) return;
          const col = this.collections(KIND_RSS).find(c => c.name === f.category);
          const item = {
            id: 'f' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5),
            title: f.title, url: f.url, siteUrl: f.siteUrl, description: '',
            category: col ? f.category : RSS_UNCATEGORIZED,
            recommended: false, enabled: true, addedAt: Date.now(),
            lastFetchedAt: 0, lastError: ''
          };
          d.rssFeeds.push(item);
          if (col) this._setObjectCollections(KIND_RSS, item.id, [col.id]);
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
    _hasBodyApi() {
      return !!(global.ReaderAPI && typeof global.ReaderAPI.saveRssBodiesBatch === 'function' &&
                typeof global.ReaderAPI.loadRssBody === 'function');
    }
    save() {
      clearTimeout(this._timer);
      this._timer = setTimeout(() => { this._persistNow(); }, 350);
    }
    saveNow() {
      clearTimeout(this._timer);
      return this._persistNow();
    }
    _persistNow() {
      // 串行保存链：前一次落盘完成后再保存最新状态；正文分片（及首次迁移）永远先于 library.json 落盘
      const legacyP = this._legacyBodyPromise;
      this._saveChain = this._saveChain.catch(() => {}).then(async () => {
        if (legacyP) await legacyP.catch(() => {});
        await this._flushBodyWrites();
        try { await global.ReaderAPI.saveState(this.data); return true; }
        catch (e) { console.warn('保存失败', e); return false; }
      });
      return this._saveChain;
    }

    // ---------------- RSS 正文分片包（按订阅源一个 JSON 包）与按需加载 ----------------
    // 正文挂在文章对象的不可枚举属性上：JSON.stringify / IPC structured clone 自动跳过，
    // 只有 ensureArticleBody() 按需读入后，正文阅读、翻译、双语切换才拿到完整字段。
    _setBodyProps(a, obj) {
      ARTICLE_BODY_KEYS.forEach(k => {
        if (Object.prototype.hasOwnProperty.call(obj, k)) {
          const v = obj[k];
          Object.defineProperty(a, k, {
            value: (typeof v === 'string' ? v : (v == null ? '' : String(v))),
            writable: true, enumerable: false, configurable: true
          });
        }
      });
    }
    _restoreBodyInline(a, body) {
      // 分片落盘失败兜底：必须显式把 enumerable 置回 true（仅赋值不会改变不可枚举描述符）
      ARTICLE_BODY_KEYS.forEach(k => {
        if (Object.prototype.hasOwnProperty.call(body, k)) {
          const v = body[k];
          Object.defineProperty(a, k, {
            value: (typeof v === 'string' ? v : (v == null ? '' : String(v))),
            writable: true, enumerable: true, configurable: true
          });
        }
      });
      this._bodyLoadedIds.delete(a.id);
      this._pendingLegacyBodies.delete(a.id);
    }
    _bodyPayloadOf(a) {
      return {
        contentHtml: a.contentHtml || '', contentText: a.contentText || '',
        translatedHtml: a.translatedHtml || '', translatedText: a.translatedText || ''
      };
    }
    _queueBodyWrite(id, feedId, patch) {
      this._touchedBodyIds.add(id);
      const prev = this._dirtyBodies.get(id);
      const body = prev ? Object.assign({}, prev.body, patch) : Object.assign({}, patch);
      this._dirtyBodies.set(id, { feedId: feedId != null ? feedId : (prev ? prev.feedId : ''), body });
    }
    _bodyBatchOk(res) {
      return res === true || !!(res && res.ok !== false);
    }
    async _flushBodyWrites() {
      if (!this._hasBodyApi()) return;
      const prevP = this._bodyDrainPromise;
      const run = (async () => {
        if (prevP) await prevP.catch(() => {});
        while (this._dirtyBodies.size) {
          const items = [];
          for (const [id, rec] of this._dirtyBodies) {
            this._dirtyBodies.delete(id);
            items.push({ id, feedId: rec.feedId || '', body: rec.body });
            if (items.length >= 200) break;
          }
          let res = null;
          try { res = await global.ReaderAPI.saveRssBodiesBatch(items, true); } catch (e) { res = null; }
          const failedFeeds = new Set((res && Array.isArray(res.failedFeedIds)) ? res.failedFeedIds : []);
          const allOk = this._bodyBatchOk(res) && failedFeeds.size === 0;
          for (let i = 0; i < items.length; i++) {
            const it = items[i];
            const okOne = allOk || (this._bodyBatchOk(res) && failedFeeds.size > 0 && !failedFeeds.has(it.feedId));
            if (okOne) {
              this._pendingLegacyBodies.delete(it.id);
            } else if (!this._dirtyBodies.has(it.id)) {
              // 没有更新的排队写入时恢复为内联可枚举字段；有更新写入则交给下一轮写
              const art = this.article(it.id);
              if (art) this._restoreBodyInline(art, it.body);
            }
          }
        }
      })();
      this._bodyDrainPromise = run;
      try { await run; } finally { if (this._bodyDrainPromise === run) this._bodyDrainPromise = null; }
    }
    _startBodyOffloadMigration() {
      const jobs = [];
      const nextList = [];
      const arr = this.data.rssArticles;
      let hadInline = false;
      for (let i = 0; i < arr.length; i++) {
        const a = arr[i];
        const hasBodyProp = ARTICLE_BODY_KEYS.some(k => Object.prototype.hasOwnProperty.call(a, k));
        if (!hasBodyProp) { nextList.push(a); continue; }
        hadInline = true;
        const body = this._bodyPayloadOf(a);
        const meta = Object.assign({}, a);
        ARTICLE_BODY_KEYS.forEach(k => { delete meta[k]; });
        if (body.translatedHtml || body.translatedText) meta.hasTranslation = true;
        if (body.contentHtml || body.contentText || body.translatedHtml || body.translatedText) {
          jobs.push({ id: a.id, feedId: a.feedId || '', body });
          this._pendingLegacyBodies.set(a.id, body);
        } else {
          this._setBodyProps(meta, body);
          this._bodyLoadedIds.add(a.id);
        }
        nextList.push(meta);
      }
      if (!hadInline) return;
      this.data.rssArticles = nextList;   // 触发索引惰性重建；瘦身字段即刻生效，落盘等分片确认
      // 按 300 篇一批合并进各源分片包并立即刷盘，避免上万小文件；确认落盘后才从 _pendingLegacyBodies 释放
      const task = (async () => {
        for (let i = 0; i < jobs.length; i += 300) {
          const rawBatch = jobs.slice(i, i + 300).filter(job => {
            if (this._touchedBodyIds.has(job.id)) {
              // 迁移期间该文章已被新抓取/编辑更新：以新数据写入为准，跳过旧正文迁移
              this._pendingLegacyBodies.delete(job.id);
              return false;
            }
            return true;
          });
          if (!rawBatch.length) continue;
          let res = null;
          try { res = await global.ReaderAPI.saveRssBodiesBatch(rawBatch, true); } catch (e) { res = null; }
          const failedFeeds = new Set((res && Array.isArray(res.failedFeedIds)) ? res.failedFeedIds : []);
          const allOk = this._bodyBatchOk(res) && failedFeeds.size === 0;
          for (let j = 0; j < rawBatch.length; j++) {
            const job = rawBatch[j];
            const okOne = allOk || (this._bodyBatchOk(res) && failedFeeds.size > 0 && !failedFeeds.has(job.feedId));
            if (okOne) {
              this._pendingLegacyBodies.delete(job.id);
            } else if (!this._touchedBodyIds.has(job.id)) {
              const art = this.article(job.id);
              if (art) this._restoreBodyInline(art, job.body);
            }
          }
        }
        await this._flushBodyWrites();
      })();
      this._legacyBodyPromise = task;
      task.then(() => {
        if (this._legacyBodyPromise === task) this._legacyBodyPromise = null;
        this.save();
      }).catch(() => {
        if (this._legacyBodyPromise === task) this._legacyBodyPromise = null;
        this.save();
      });
    }
    async ensureArticleBody(id) {
      const a = this.article(id);
      if (!a || !this._hasBodyApi()) return a || null;
      if (this._bodyLoadedIds.has(id)) return a;
      let body = null;
      if (this._pendingLegacyBodies.has(id)) {
        body = this._pendingLegacyBodies.get(id);
      } else {
        try { body = await global.ReaderAPI.loadRssBody(id, a.feedId || ''); } catch (e) { body = null; }
        if (!body && this._pendingLegacyBodies.has(id)) body = this._pendingLegacyBodies.get(id);
      }
      // 本地已有的自有属性（如刚刷新的正文/刚写入的译文）优先，缺失字段才用分片包里的值补齐
      const merged = {};
      ARTICLE_BODY_KEYS.forEach(k => {
        merged[k] = Object.prototype.hasOwnProperty.call(a, k) ? a[k] : ((body && body[k] != null) ? body[k] : '');
      });
      this._setBodyProps(a, merged);
      this._bodyLoadedIds.add(id);
      return a;
    }
    _dropFeedBodies(feedId, removedIds) {
      (removedIds || []).forEach(id => {
        this._dirtyBodies.delete(id);
        this._bodyLoadedIds.delete(id);
        this._pendingLegacyBodies.delete(id);
        this._touchedBodyIds.delete(id);
      });
      if (this._hasBodyApi() && typeof global.ReaderAPI.deleteRssBodies === 'function') {
        // 两个调用方都是删除该源的全部文章，直接整删该源分片包文件
        try { Promise.resolve(global.ReaderAPI.deleteRssBodies(feedId, null)).catch(() => {}); } catch (e) {}
      }
    }

    _ensureArticleIndex() {
      if (this._byId && this._indexRef === this.data.rssArticles) return;
      this._byId = new Map();
      this._byFeedGuid = new Map();
      const list = this.data.rssArticles;
      for (let i = 0; i < list.length; i++) {
        const a = list[i];
        if (!a) continue;
        this._byId.set(a.id, a);
        let m = this._byFeedGuid.get(a.feedId);
        if (!m) { m = new Map(); this._byFeedGuid.set(a.feedId, m); }
        m.set(a.guid, a);
      }
      this._indexRef = list;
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
      delete this._links()[KIND_BOOKS][id];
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

    // ---- 合集模型：RSS 分类与书单共用（封面 / 简介 / 手动排序 / 多归属）
    collections(kind) {
      const all = Array.isArray(this.data.settings.collections) ? this.data.settings.collections : [];
      return all.filter(c => !kind || c.kind === kind)
        .slice().sort((a, b) => (Number(a.order) || 0) - (Number(b.order) || 0));
    }
    collection(id) {
      const all = Array.isArray(this.data.settings.collections) ? this.data.settings.collections : [];
      return all.find(c => c.id === id) || null;
    }
    collectionByName(kind, name) {
      const n = String(name || '').trim();
      if (!n) return null;
      return this.collections(kind).find(c => c.name === n) || null;
    }
    _links() {
      const s = this.data.settings;
      if (!s.collectionLinks || typeof s.collectionLinks !== 'object') s.collectionLinks = { rss: {}, books: {} };
      if (!s.collectionLinks.rss) s.collectionLinks.rss = {};
      if (!s.collectionLinks.books) s.collectionLinks.books = {};
      return s.collectionLinks;
    }
    addCollection(kind, data) {
      if (kind !== KIND_RSS && kind !== KIND_BOOKS) return null;
      const d = (typeof data === 'string') ? { name: data } : (data || {});
      const name = String(d.name || '').trim();
      if (!name || name === RSS_UNCATEGORIZED) return null;
      if (this.collectionByName(kind, name)) return null;
      const list = this.collections(kind);
      const order = list.length ? Math.max.apply(null, list.map(c => Number(c.order) || 0)) + 1 : 0;
      const item = {
        id: newCollectionId(), kind, name,
        note: String(d.note || '').trim(),
        cover: String(d.cover || ''),
        color: /^#[0-9a-fA-F]{6}$/.test(d.color || '') ? d.color : WP8_COLORS[order % WP8_COLORS.length].hex,
        order, builtin: !!d.builtin
      };
      this.data.settings.collections.push(item);
      this.save(); this.emit();
      return item;
    }
    updateCollection(id, patch) {
      const c = this.collection(id);
      if (!c || !patch) return null;
      if (Object.prototype.hasOwnProperty.call(patch, 'name')) {
        const n = String(patch.name || '').trim();
        if (!n || n === RSS_UNCATEGORIZED) return null;
        if (this.collections(c.kind).some(x => x.id !== id && x.name === n)) return null;
        c.name = n;
      }
      if (Object.prototype.hasOwnProperty.call(patch, 'note')) c.note = String(patch.note || '').trim();
      if (Object.prototype.hasOwnProperty.call(patch, 'cover')) c.cover = String(patch.cover || '');
      if (Object.prototype.hasOwnProperty.call(patch, 'color') && /^#[0-9a-fA-F]{6}$/.test(patch.color || '')) {
        c.color = patch.color;
      }
      if (c.kind === KIND_RSS) this._syncFeedCategoryNames();
      this.save(); this.emit();
      return c;
    }
    renameCollection(id, name) { return !!this.updateCollection(id, { name }); }
    removeCollection(id) {
      const c = this.collection(id);
      if (!c) return false;
      this.data.settings.collections = this.data.settings.collections.filter(x => x.id !== id);
      const links = this._links()[c.kind];
      Object.keys(links).forEach(k => {
        const next = (links[k] || []).filter(x => x !== id);
        if (next.length) links[k] = next; else delete links[k];
      });
      if (c.kind === KIND_RSS) this._syncFeedCategoryNames();
      this.save(); this.emit();
      return true;
    }
    reorderCollections(kind, ids) {
      const list = this.collections(kind);
      const pos = new Map((ids || []).map((id, i) => [id, i]));
      list.sort((a, b) => {
        const pa = pos.has(a.id) ? pos.get(a.id) : 1e6 + (Number(a.order) || 0);
        const pb = pos.has(b.id) ? pos.get(b.id) : 1e6 + (Number(b.order) || 0);
        return pa - pb;
      });
      list.forEach((c, i) => { c.order = i; });
      this.save(); this.emit();
      return true;
    }
    moveCollection(id, dir) {
      const c = this.collection(id);
      if (!c) return false;
      const list = this.collections(c.kind);
      const i = list.findIndex(x => x.id === id);
      const j = i + dir;
      if (i < 0 || j < 0 || j >= list.length) return false;
      const moved = list.splice(i, 1)[0];
      list.splice(j, 0, moved);
      list.forEach((x, k) => { x.order = k; });
      this.save(); this.emit();
      return true;
    }
    _objectKindValid(kind, objId) {
      if (!objId) return false;
      if (kind === KIND_RSS) return !!this.feed(objId);
      if (kind === KIND_BOOKS) return !!this.book(objId);
      return false;
    }
    objectCollectionIds(kind, objId) {
      const arr = (this._links()[kind] || {})[objId];
      if (!Array.isArray(arr)) return [];
      const valid = new Set(this.collections(kind).map(c => c.id));
      return arr.filter(id => valid.has(id));
    }
    objectCollections(kind, objId) {
      const map = new Map(this.collections(kind).map(c => [c.id, c]));
      return this.objectCollectionIds(kind, objId).map(id => map.get(id)).filter(Boolean);
    }
    _setObjectCollections(kind, objId, ids) {
      const valid = new Set(this.collections(kind).map(c => c.id));
      const clean = [];
      (ids || []).forEach(id => { if (valid.has(id) && clean.indexOf(id) < 0) clean.push(id); });
      const links = this._links()[kind];
      if (clean.length) links[objId] = clean; else delete links[objId];
      if (kind === KIND_RSS) {
        const f = this.feed(objId);
        if (f) {
          const c = clean.length ? this.collection(clean[0]) : null;
          f.category = c ? c.name : RSS_UNCATEGORIZED;
        }
      }
    }
    setObjectCollections(kind, objId, ids) {
      if (!this._objectKindValid(kind, objId)) return false;
      this._setObjectCollections(kind, objId, ids);
      this.save(); this.emit();
      return true;
    }
    toggleObjectCollection(kind, objId, cid) {
      const cur = this.objectCollectionIds(kind, objId);
      const i = cur.indexOf(cid);
      if (i >= 0) cur.splice(i, 1); else cur.push(cid);
      return this.setObjectCollections(kind, objId, cur);
    }
    _syncFeedCategoryNames() {
      (this.data.rssFeeds || []).forEach(f => {
        const cols = this.objectCollections(KIND_RSS, f.id);
        f.category = cols.length ? cols[0].name : RSS_UNCATEGORIZED;
      });
    }

    // ---- 旧分类 API（兼容包装，全部走合集模型）
    removedCategories() { return (this.data.settings.rssRemovedCategories || []).slice(); }
    categories() { return this.collections(KIND_RSS).map(c => c.name); }
    customCategories() { return this.collections(KIND_RSS).filter(c => !c.builtin).map(c => c.name); }
    isBuiltinCategory(name) { const c = this.collectionByName(KIND_RSS, name); return !!(c && c.builtin); }
    categoryOf(f) {
      const cols = this.objectCollections(KIND_RSS, f && f.id);
      return cols.length ? cols[0].name : RSS_UNCATEGORIZED;
    }
    feedCollections(feedId) { return this.objectCollections(KIND_RSS, feedId); }
    feedCollectionIds(feedId) { return this.objectCollectionIds(KIND_RSS, feedId); }
    setFeedCollections(feedId, ids) { return this.setObjectCollections(KIND_RSS, feedId, ids); }
    feedIdsInCategory(cat) {
      if (!cat) return null;
      if (cat === UNCAT || cat === RSS_UNCATEGORIZED) {
        const out = new Set();
        this.data.rssFeeds.forEach(f => { if (!this.objectCollectionIds(KIND_RSS, f.id).length) out.add(f.id); });
        return out;
      }
      let col = this.collection(cat);
      if (!col || col.kind !== KIND_RSS) col = this.collectionByName(KIND_RSS, cat);
      if (!col) return new Set();
      const out = new Set();
      this.data.rssFeeds.forEach(f => { if (this.objectCollectionIds(KIND_RSS, f.id).includes(col.id)) out.add(f.id); });
      return out;
    }
    addCategory(name) {
      const col = this.addCollection(KIND_RSS, { name });
      if (!col) return false;
      this.data.settings.rssRemovedCategories =
        (this.data.settings.rssRemovedCategories || []).filter(c => c !== col.name);
      this.save(); this.emit();
      return true;
    }
    renameCategory(oldName, next) {
      const c = this.collectionByName(KIND_RSS, oldName);
      if (!c) return false;
      return !!this.updateCollection(c.id, { name: next });
    }
    removeCategory(name) {
      const c = this.collectionByName(KIND_RSS, name);
      if (!c) return false;
      return this.removeCollection(c.id);
    }
    setFeedCategory(id, cat) {
      const f = this.feed(id);
      if (!f) return false;
      if (!cat || cat === RSS_UNCATEGORIZED) return this.setFeedCollections(id, []);
      const c = this.collection(cat) || this.collectionByName(KIND_RSS, cat);
      return this.setFeedCollections(id, c ? [c.id] : []);
    }

    // ---- 书单（books 合集）便捷方法
    bookCollections(bookId) { return this.objectCollections(KIND_BOOKS, bookId); }
    bookCollectionIds(bookId) { return this.objectCollectionIds(KIND_BOOKS, bookId); }
    setBookCollections(bookId, ids) { return this.setObjectCollections(KIND_BOOKS, bookId, ids); }
    booksInCollection(cid) {
      const c = this.collection(cid);
      if (!c || c.kind !== KIND_BOOKS) return [];
      return this.books().filter(b => this.bookCollectionIds(b.id).includes(cid));
    }

    // ---- RSS 订阅源
    feeds() { return this.data.rssFeeds.slice().sort((a, b) => (a.title || '').localeCompare(b.title || '')); }
    feed(id) { return this.data.rssFeeds.find(f => f.id === id) || null; }
    addFeed(f) {
      const src = Object.assign({}, f);
      const cids = Array.isArray(src.collectionIds) ? src.collectionIds : null;
      delete src.collectionIds;
      const item = Object.assign({
        id: 'f' + Date.now().toString(36) + Math.random().toString(36).slice(2, 5),
        title: '', url: '', siteUrl: '', description: '', category: RSS_UNCATEGORIZED,
        recommended: false, enabled: true, addedAt: Date.now(), lastFetchedAt: 0, lastError: ''
      }, src);
      if (!item.category) item.category = RSS_UNCATEGORIZED;
      this.data.rssFeeds.push(item);
      if (cids && cids.length) this._setObjectCollections(KIND_RSS, item.id, cids);
      else if (item.category && item.category !== RSS_UNCATEGORIZED) {
        const c = this.collectionByName(KIND_RSS, item.category);
        if (c) this._setObjectCollections(KIND_RSS, item.id, [c.id]);
      }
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
    renameFeed(id, title) {
      const n = String(title || '').trim();
      if (!n) return false;
      return !!this.updateFeed(id, { title: n });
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
      const removedIds = this.data.rssArticles.filter(a => a.feedId === id).map(a => a.id);
      this.data.rssFeeds = this.data.rssFeeds.filter(f => f.id !== id);
      this.data.rssArticles = this.data.rssArticles.filter(a => a.feedId !== id);
      this._dropFeedBodies(id, removedIds);
      delete this._links()[KIND_RSS][id];
      this.save(); this.emit();
      return true;
    }

    // ---- RSS 文章（feedId 为 0/null 时全部；category 为空时不过滤）
    articles(feedId, category) {
      let list = this.data.rssArticles;
      if (feedId) list = list.filter(a => a.feedId === feedId);
      const ids = category ? this.feedIdsInCategory(category) : null;
      if (ids) list = list.filter(a => ids.has(a.feedId));
      return list.slice().sort((a, b) => (b.publishedAt || b.fetchAt || 0) - (a.publishedAt || a.fetchAt || 0));
    }
    article(id) {
      this._ensureArticleIndex();
      return this._byId.get(id) || null;
    }
    /** 按 feedId+guid 去重插入；返回 {added, article}（正文走分片存储，元信息留在 library.json） */
    upsertArticle(a) {
      this._ensureArticleIndex();
      let fm = this._byFeedGuid.get(a.feedId);
      const dup = fm ? (fm.get(a.guid) || null) : null;
      if (dup) {
        // 刷新内容但保留已读/收藏/译文
        dup.title = a.title; dup.link = a.link; dup.author = a.author;
        dup.publishedAt = a.publishedAt; dup.summary = a.summary;
        if (a.cover) dup.cover = a.cover; // 头图：有新值才覆盖，避免偶发解析失败抹掉旧图
        dup.fetchAt = a.fetchAt || Date.now();
        if (this._hasBodyApi()) {
          this._setBodyProps(dup, { contentHtml: a.contentHtml || '', contentText: a.contentText || '' });
          this._queueBodyWrite(dup.id, dup.feedId, { contentHtml: a.contentHtml || '', contentText: a.contentText || '' });
        } else {
          dup.contentHtml = a.contentHtml; dup.contentText = a.contentText;
        }
        return { added: false, article: dup };
      }
      const item = Object.assign({
        id: 'a' + Date.now().toString(36) + Math.random().toString(36).slice(2, 6),
        feedId: '', guid: '', title: '', link: '', author: '', publishedAt: 0,
        summary: '', cover: '', contentHtml: '', contentText: '', translatedHtml: '',
        fetchAt: Date.now(), read: false, starred: false, translateMode: 'original'
      }, a);
      if (this._hasBodyApi()) {
        const body = this._bodyPayloadOf(item);
        ARTICLE_BODY_KEYS.forEach(k => { delete item[k]; });
        delete item.hasTranslation;
        if (body.translatedHtml || body.translatedText) item.hasTranslation = true;
        this._setBodyProps(item, body);
        this._bodyLoadedIds.add(item.id);
        this._queueBodyWrite(item.id, item.feedId, body);
      }
      this.data.rssArticles.push(item);
      this._byId.set(item.id, item);
      if (!fm) { fm = new Map(); this._byFeedGuid.set(a.feedId, fm); }
      fm.set(item.guid, item);
      return { added: true, article: item };
    }
    patchArticle(id, patch) {
      const a = this.article(id);
      if (!a) return null;
      if (this._hasBodyApi()) {
        const metaPatch = {}, bodyPatch = {};
        Object.keys(patch || {}).forEach(k => {
          if (ARTICLE_BODY_KEYS.indexOf(k) >= 0) bodyPatch[k] = patch[k];
          else metaPatch[k] = patch[k];
        });
        Object.assign(a, metaPatch);
        if (Object.keys(bodyPatch).length) {
          this._setBodyProps(a, bodyPatch);
          if ('translatedHtml' in bodyPatch || 'translatedText' in bodyPatch) {
            a.hasTranslation = !!(a.translatedHtml || a.translatedText);
          }
          // 只有四个正文字段都已在内存时才标记已加载，否则留待 ensureArticleBody 从分片补齐其余字段
          if (ARTICLE_BODY_KEYS.every(k => Object.prototype.hasOwnProperty.call(a, k))) this._bodyLoadedIds.add(id);
          this._queueBodyWrite(id, a.feedId, bodyPatch);
        }
      } else {
        Object.assign(a, patch);
      }
      this.save(); this.emit();
      return a;
    }
    removeArticlesOfFeed(feedId) {
      const removedIds = this.data.rssArticles.filter(a => a.feedId === feedId).map(a => a.id);
      this.data.rssArticles = this.data.rssArticles.filter(a => a.feedId !== feedId);
      this._dropFeedBodies(feedId, removedIds);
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
  global.WP8_COLORS = WP8_COLORS;
  global.CollectionConst = { KIND_RSS, KIND_BOOKS, UNCAT, UNCATEGORIZED: RSS_UNCATEGORIZED };
})(window);
