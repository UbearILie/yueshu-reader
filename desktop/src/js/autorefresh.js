/**
 * RSS 订阅自动刷新调度器（桌面端 / Web 便携版共用）。
 *
 * 三档模式（与安卓端语义一致）：
 * - manual   ：仅手动，永不自动触发
 * - onopen   ：进入 RSS / 启动时，距上次成功刷新 >= hours 小时则补刷
 * - scheduled：每天到设定时间点自动刷；错过的时间点在下次触发时补上
 *
 * 设计要点：
 * - 单例；start() 幂等；setInterval 每 30s 检查一次，关闭后台节流后托盘静默时仍准确。
 * - in-flight 锁由宿主传入的 isBusy 判定，手动与自动共用，避免两路叠加。
 * - 静默刷新：宿主负责不弹遮罩/toast，只更新状态栏与列表。
 */
(function (global) {
  'use strict';

  var AutoRefresh = {
    _timer: null,
    _running: false,
    _ctx: null,

    MODE_MANUAL: 'manual',
    MODE_ONOPEN: 'onopen',
    MODE_SCHEDULED: 'scheduled',

    /** 解析时间点数组为分钟数（0..1439），去重排序，最多 8 个 */
    parseTimes: function (times) {
      if (!Array.isArray(times)) {
        if (typeof times === 'string' && times.trim()) times = times.split(/[,，;；\s]+/);
        else return [];
      }
      var out = [];
      times.forEach(function (raw) {
        var parts = String(raw).trim().split(':');
        if (parts.length !== 2) return;
        var h = parseInt(parts[0], 10), m = parseInt(parts[1], 10);
        if (isNaN(h) || isNaN(m) || h < 0 || h > 23 || m < 0 || m > 59) return;
        out.push(h * 60 + m);
      });
      return out.filter(function (v, i, a) { return a.indexOf(v) === i; })
        .sort(function (a, b) { return a - b; }).slice(0, 8);
    },

    formatTimes: function (times) {
      var self = this;
      return self.parseTimes(times).map(function (min) {
        return String(Math.floor(min / 60)).padStart(2, '0') + ':' + String(min % 60).padStart(2, '0');
      });
    },

    /** 判定是否该刷新。now/lastAt 为毫秒时间戳。返回 {due, markAt} */
    decide: function (settings, lastAt, now) {
      var mode = settings.rssRefreshMode || this.MODE_MANUAL;
      if (mode === this.MODE_ONOPEN) {
        var hours = Math.max(1, Math.min(72, Number(settings.rssRefreshHours) || 6));
        return { due: (now - (lastAt || 0)) >= hours * 3600000, markAt: now };
      }
      if (mode === this.MODE_SCHEDULED) {
        var minutes = this.parseTimes(settings.rssRefreshTimes);
        if (!minutes.length) return { due: false, markAt: 0 };
        var d = new Date(now); d.setHours(0, 0, 0, 0);
        var today = d.getTime();
        var candidates = [];
        [0, 1].forEach(function (dayOff) {
          var base = today - dayOff * 86400000;
          minutes.forEach(function (min) { candidates.push(base + min * 60000); });
        });
        var valid = candidates.filter(function (t) { return t <= now && t > (lastAt || 0); });
        if (!valid.length) return { due: false, markAt: 0 };
        return { due: true, markAt: Math.max.apply(null, valid) };
      }
      return { due: false, markAt: 0 };
    },

    /**
     * 启动调度器（幂等）。
     * ctx: {
     *   getSettings(): object,  getLastAt(): number,  setLastAt(ts): void,
     *   isBusy(): boolean,     doSilentRefresh(): Promise, onLog?(msg): void
     * }
     */
    start: function (ctx) {
      var self = this;
      self._ctx = ctx;
      if (self._running) return;
      self._running = true;
      var tick = function () {
        var c = self._ctx;
        if (!c) return;
        try {
          var s = c.getSettings() || {};
          if ((s.rssRefreshMode || 'manual') === self.MODE_MANUAL) return;
          if (typeof c.isBusy === 'function' && c.isBusy()) return;
          var now = Date.now();
          var d = self.decide(s, c.getLastAt() || 0, now);
          if (!d.due) return;
          if (c.onLog) { try { c.onLog('自动刷新触发'); } catch (e) {} }
          Promise.resolve(c.doSilentRefresh()).then(function (ok) {
            // 只有确实抓到源才算成功，避免离线空转把时间点推进去
            if (ok !== false) c.setLastAt(d.markAt);
          }).catch(function (e) {
            if (c.onLog) { try { c.onLog('自动刷新失败：' + (e && e.message || e)); } catch (x) {} }
          });
        } catch (e) {
          if (c.onLog) { try { c.onLog('自动刷新判定异常：' + (e && e.message || e)); } catch (x) {} }
        }
      };
      self._tick = tick;
      self._timer = setInterval(tick, 30000);
      // 启动后延迟 5s 做一次首检，覆盖「打开就看到新内容」
      self._first = setTimeout(tick, 5000);
    },

    /** 立即判定一次（进入 RSS 页 / 设置变更后调用），与定时器共用去重逻辑 */
    checkNow: function () { if (this._ctx && this._tick) this._tick(); },

    stop: function () {
      if (this._timer) { clearInterval(this._timer); this._timer = null; }
      if (this._first) { clearTimeout(this._first); this._first = null; }
      this._running = false;
    }
  };

  global.AutoRefresh = AutoRefresh;
})(typeof window !== 'undefined' ? window : globalThis);
