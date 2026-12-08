/**
 * 劝学激励模块（桌面端 / v2.0.0）
 *
 * 职责：
 * - 独立轻量数据（localStorage 'ys_motivation_v1'），不写 library.json 顶层；
 * - 阅读会话计时（前台阅读页累计满 60s 才算一次有效阅读，RSS 不接入）；
 * - 推送判定（距上次有效阅读 >=12h、仅 8:00–22:00、每天最多一条、无记录不推）；
 * - 诗句洗牌轮转（80 条，一轮不重复）；勋章 15 枚（3 赛道 × 5 级）。
 *
 * 判定函数 decideNudge / thresholds 为纯函数，便于 Node VM 冒烟。
 */
(function (global) {
  'use strict';

  var KEY = 'ys_motivation_v1';
  var VERSION = 1;
  var NUDGE_GAP_MS = 12 * 3600000;
  var SESSION_MIN_MS = 60000;
  var DAY_START = 8, DAY_END = 22;

  // 勋章：3 赛道 × 5 级。track: time/books/pages
  var BADGES = [
    { id: 't1', track: 'time', level: 1, name: '初窥门径', threshold: 1 * 3600000, desc: '累计读书 1 小时' },
    { id: 't2', track: 'time', level: 2, name: '手不释卷', threshold: 10 * 3600000, desc: '累计读书 10 小时' },
    { id: 't3', track: 'time', level: 3, name: '韦编三绝', threshold: 50 * 3600000, desc: '累计读书 50 小时' },
    { id: 't4', track: 'time', level: 4, name: '焚膏继晷', threshold: 200 * 3600000, desc: '累计读书 200 小时' },
    { id: 't5', track: 'time', level: 5, name: '学富五车', threshold: 1000 * 3600000, desc: '累计读书 1000 小时' },
    { id: 'b1', track: 'books', level: 1, name: '开卷有益', threshold: 1, desc: '读完 1 本书' },
    { id: 'b2', track: 'books', level: 2, name: '略读群书', threshold: 5, desc: '读完 5 本书' },
    { id: 'b3', track: 'books', level: 3, name: '含英咀华', threshold: 20, desc: '读完 20 本书' },
    { id: 'b4', track: 'books', level: 4, name: '博览群书', threshold: 100, desc: '读完 100 本书' },
    { id: 'b5', track: 'books', level: 5, name: '坐拥书城', threshold: 500, desc: '读完 500 本书' },
    { id: 'p1', track: 'pages', level: 1, name: '积页成裘', threshold: 100, desc: '读完 100 页' },
    { id: 'p2', track: 'pages', level: 2, name: '千页一瞬', threshold: 1000, desc: '读完 1000 页' },
    { id: 'p3', track: 'pages', level: 3, name: '万卷可读', threshold: 10000, desc: '读完 1 万页' },
    { id: 'p4', track: 'pages', level: 4, name: '纸背磨穿', threshold: 50000, desc: '读完 5 万页' },
    { id: 'p5', track: 'pages', level: 5, name: '汗牛充栋', threshold: 200000, desc: '读完 20 万页' }
  ];

  function blank() {
    return {
      version: VERSION,
      totalReadMs: 0,
      finishedBooks: 0,
      finishedPages: 0,
      lastEffectiveReadAt: 0,
      lastNudgeAt: 0,
      nudgeDate: '',
      poemQueue: [],
      poemCursor: 0,
      seenBadges: [],
      nudgesSent: 0
    };
  }

  function dateKey(ts) {
    var d = new Date(ts || Date.now());
    return d.getFullYear() + '-' + String(d.getMonth() + 1).padStart(2, '0') + '-' + String(d.getDate()).padStart(2, '0');
  }

  function load() {
    var d = blank();
    try {
      var raw = global.localStorage && global.localStorage.getItem(KEY);
      if (raw) {
        var parsed = JSON.parse(raw);
        if (parsed && typeof parsed === 'object') {
          Object.keys(d).forEach(function (k) {
            if (parsed[k] !== undefined && parsed[k] !== null) d[k] = parsed[k];
          });
        }
      }
    } catch (e) { /* 数据损坏则用空数据，不阻塞启动 */ }
    return d;
  }

  function save(d) {
    try {
      if (global.localStorage) global.localStorage.setItem(KEY, JSON.stringify(d || self.data));
      return true;
    } catch (e) { return false; }
  }

  /**
   * 纯判定：是否该推送。
   * @param d 数据对象
   * @param now 毫秒时间戳
   * @param enabled 开关（默认 true）
   * @returns {due:boolean, reason:string}
   */
  function decideNudge(d, now, enabled) {
    if (enabled === false) return { due: false, reason: 'disabled' };
    if (!d || !d.lastEffectiveReadAt) return { due: false, reason: 'no-record' };
    if (now - d.lastEffectiveReadAt < NUDGE_GAP_MS) return { due: false, reason: 'too-soon' };
    var h = new Date(now).getHours();
    if (h < DAY_START || h >= DAY_END) return { due: false, reason: 'night' };
    if (d.nudgeDate === dateKey(now)) return { due: false, reason: 'today-sent' };
    return { due: true, reason: 'ok' };
  }

  function shuffle(arr, rnd) {
    var a = arr.slice();
    var r = rnd || Math.random;
    for (var i = a.length - 1; i > 0; i--) {
      var j = Math.floor(r() * (i + 1));
      var t = a[i]; a[i] = a[j]; a[j] = t;
    }
    return a;
  }

  /** 取下一句诗：洗牌轮转，一轮 80 条不重复；rnd 可注入便于测试 */
  function nextPoem(d, rnd) {
    var pool = global.POEMS || [];
    if (!pool.length) return null;
    var q = Array.isArray(d.poemQueue) ? d.poemQueue.slice() : [];
    var cursor = Number(d.poemCursor) || 0;
    if (!q.length || cursor >= q.length) {
      q = shuffle(pool.map(function (_, i) { return i; }), rnd);
      cursor = 0;
    }
    var idx = q[cursor++];
    if (idx < 0 || idx >= pool.length) { idx = 0; }
    d.poemQueue = q; d.poemCursor = cursor;
    return pool[idx];
  }

  /** 新解锁的勋章（会把 id 写入 seenBadges） */
  function checkBadges(d) {
    var out = [];
    var seen = Array.isArray(d.seenBadges) ? d.seenBadges : (d.seenBadges = []);
    BADGES.forEach(function (b) {
      var value = b.track === 'time' ? (d.totalReadMs || 0)
        : b.track === 'books' ? (d.finishedBooks || 0) : (d.finishedPages || 0);
      if (value >= b.threshold && seen.indexOf(b.id) < 0) {
        seen.push(b.id);
        out.push(b);
      }
    });
    return out;
  }

  var self = {
    KEY: KEY,
    BADGES: BADGES,
    SESSION_MIN_MS: SESSION_MIN_MS,
    NUDGE_GAP_MS: NUDGE_GAP_MS,
    DAY_START: DAY_START,
    DAY_END: DAY_END,
    blank: blank,
    load: load,
    save: save,
    decideNudge: decideNudge,
    nextPoem: nextPoem,
    checkBadges: checkBadges,
    dateKey: dateKey,

    data: null,
    _ctx: null,
    _running: false,
    _pollTimer: null,
    _sessionTimer: null,
    _session: null,

    init: function () { self.data = load(); return self.data; },

    /** 阅读会话开始（仅读书调用，RSS 不得接入） */
    sessionStart: function () {
      self.data = self.data || load();
      if (self._session) self.sessionEnd();
      self._session = { startedAt: Date.now(), accumulated: 0 };
    },

    /** 每秒累加：仅前台 + 阅读页时计时。activeFn 由宿主提供 */
    sessionTick: function (activeFn) {
      var s = self._session;
      if (!s) return;
      var now = Date.now();
      var active = true;
      try { active = activeFn ? !!activeFn() : true; } catch (e) { active = true; }
      if (active) s.accumulated += Math.min(2000, now - (s._last || now));
      s._last = now;
    },

    /** 会话结算：满 60s 计入总时长并更新“最后有效阅读”，返回是否生效 */
    sessionEnd: function () {
      var s = self._session;
      self._session = null;
      if (!s) return false;
      var ms = s.accumulated || 0;
      if (ms < SESSION_MIN_MS) return false;
      self.data = self.data || load();
      self.data.totalReadMs = (self.data.totalReadMs || 0) + ms;
      self.data.lastEffectiveReadAt = Date.now();
      save(self.data);
      return true;
    },

    /** 读完一本书时调用；返回新解锁勋章数组 */
    noteBookFinished: function (pages) {
      self.data = self.data || load();
      self.data.finishedBooks = (self.data.finishedBooks || 0) + 1;
      self.data.finishedPages = (self.data.finishedPages || 0) + Math.max(0, Math.round(pages || 0));
      var unlocked = checkBadges(self.data);
      save(self.data);
      return unlocked;
    },

    /** 会话结束/进度变化时也检查勋章 */
    syncBadges: function () {
      self.data = self.data || load();
      var unlocked = checkBadges(self.data);
      if (unlocked.length) save(self.data);
      return unlocked;
    },

    /**
     * 启动调度器（幂等）。
     * ctx: { getEnabled():boolean, notify(opts):void, onLog?(msg), onBadge?(badge) }
     */
    start: function (ctx) {
      self._ctx = ctx || {};
      if (self._running) return;
      self._running = true;
      self.data = load();
      // 会话计时：前台且位于阅读页时每秒累加
      self._sessionTimer = setInterval(function () {
        try {
          self.sessionTick(function () {
            return document.visibilityState === 'visible' && document.body.dataset.view === 'reader';
          });
        } catch (e) { /* ignore */ }
      }, 1000);
      var tick = function () {
        var c = self._ctx;
        if (!c) return;
        try {
          self.data = self.data || load();
          var d = self.decideNudge(self.data, Date.now(), c.getEnabled ? c.getEnabled() : true);
          if (d.due) {
            var poem = nextPoem(self.data);
            if (poem && typeof c.notify === 'function') {
              c.notify({
                title: '阅书 · 该读书啦',
                body: poem.poem + '\n—— ' + poem.author + '\n' + poem.nudge,
                type: 'nudge'
              });
              self.data.lastNudgeAt = Date.now();
              self.data.nudgeDate = dateKey(Date.now());
              self.data.nudgesSent = (self.data.nudgesSent || 0) + 1;
              save(self.data);
              if (c.onLog) { try { c.onLog('劝学推送已发送'); } catch (e) {} }
            }
          }
          // 勋章检查（会话累计可能已越过阈值）
          var unlocked = checkBadges(self.data);
          if (unlocked.length) {
            save(self.data);
            unlocked.forEach(function (b) {
              if (c.onBadge) { try { c.onBadge(b); } catch (e) {} }
              if (c.notify) c.notify({
                title: '阅书 · 解锁新勋章',
                body: b.name + '（' + b.desc + '）',
                type: 'badge'
              });
            });
          }
        } catch (e) {
          if (c.onLog) { try { c.onLog('劝学判定异常：' + (e && e.message || e)); } catch (x) {} }
        }
      };
      self._tick = tick;
      self._pollTimer = setInterval(tick, 30000);
      self._first = setTimeout(tick, 6000);
    },

    checkNow: function () { if (this._ctx && this._tick) this._tick(); },

    stop: function () {
      if (self._pollTimer) { clearInterval(self._pollTimer); self._pollTimer = null; }
      if (self._sessionTimer) { clearInterval(self._sessionTimer); self._sessionTimer = null; }
      if (self._first) { clearTimeout(self._first); self._first = null; }
      self._running = false;
    },

    /** 重置数据（设置页“清除统计”用；不删书籍） */
    reset: function () { self.data = blank(); save(self.data); return self.data; }
  };

  global.Motivation = self;
})(typeof window !== 'undefined' ? window : globalThis);
