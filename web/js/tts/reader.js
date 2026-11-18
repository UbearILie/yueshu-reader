/**
 * 朗读控制器（渲染进程）
 * 管理 Audio 播放、文本分段、音色/氛围切换、缓存调用、播放位置记忆。
 * 通过 ReaderAPI 与主线程通信；浏览器模式下走 Web Speech API 兜底。
 *
 * 流畅性：每句 Edge TTS 都是一次独立的 WebSocket 握手，如果播完一句才请求下一句，
 * 句与句之间必然空出一个网络往返。这里改为「后台预合成窗口」：播放当前句时，
 * 提前把后面几句合成成已经预加载好的 Audio 元素，播放时直接从缓冲取，不再等网络。
 */
(function (global) {
  'use strict';
  const API = () => global.ReaderAPI;

  // 把长文本切成适合合成的段落（按句末标点切分，句间自然停顿——朗读节奏更好）
  function splitText(text, maxLen) {
    maxLen = maxLen || 160;
    const cleaned = String(text || '').replace(/\s+/g, ' ').trim();
    if (!cleaned) return [];
    // 在句末标点后切分（保留标点），兼容中英文标点
    const parts = cleaned.split(/(?<=[。！？!?；;])/).map(s => s.trim()).filter(Boolean);
    // 一句一段（句间自然停顿，朗读节奏更好）；仅丢弃纯标点碎片
    const out = parts.filter(s => /[\u4e00-\u9fa5a-zA-Z0-9]/.test(s));
    // 超长单句按 maxLen 硬切
    const final = [];
    for (const p of out) {
      if (p.length <= maxLen) final.push(p);
      else for (let i = 0; i < p.length; i += maxLen) final.push(p.slice(i, i + maxLen));
    }
    return final;
  }

  class ReadAloud {
    constructor() {
      this.audio = null;
      this.queue = [];
      this.index = 0;
      this.playing = false;
      this.paused = false;
      this.settings = {};
      this.voices = null;
      this.onState = null;
      this._webUtter = null;
      this._gapTimer = null;
      this._token = 0;      // 播放会话代号，防止过期异步回调串音
      this._hidden = false; // 面板收起但会话仍在
      this.sourceKey = '';  // 本会话对应的内容标识（换书/换章后必须重新开始）

      // ---- 预合成缓冲 ----
      this.AHEAD = 4;        // 提前备好当前句之后的 3 句
      this.CONCURRENCY = 2;  // 同时最多 2 条合成连接，避免对服务端造成压力
      this._buffer = new Map();   // index -> { url, audio, cached } 或 { webSpeech, text }
      this._pending = new Map();  // index -> Promise
      this._errors = new Map();   // index -> 错误信息
      this._prefetching = false;
      this._sig = '';
    }

    configure(settings) {
      const sig = this._sigOf(settings || {});
      this.settings = settings || {};
      // 音色 / 氛围 / 自定义语速变了，已合成的音频参数不符，全部作废
      if (this._sig && this._sig !== sig) this._clearBuffer();
      this._sig = sig;
    }
    async loadVoices() {
      if (!this.voices) this.voices = await API().ttsVoices();
      return this.voices;
    }
    _emit(extra) {
      if (this.onState) this.onState(Object.assign({
        playing: this.playing, paused: this.paused, index: this.index,
        total: this.queue.length, text: this.currentText(), hidden: this._hidden
      }, extra || {}));
    }
    currentText() { return this.queue[this.index] || ''; }

    /** 当前氛围配置（含 gapMs / maxLen），滑块覆盖时保留节奏参数 */
    _mood() {
      const key = this.settings.ttsMood || 'intimate';
      const base = (this.voices && this.voices.moods && this.voices.moods[key]) ||
        (global.TTSVoices && global.TTSVoices.MOODS[key]) || {};
      const m = Object.assign({}, base);
      if (this.settings.ttsRate != null || this.settings.ttsPitch != null) {
        m.rate = this.settings.ttsRate || '+0%';
        m.pitch = this.settings.ttsPitch || '+0Hz';
        m.volume = '+0%';
      }
      return m;
    }

    _sigOf(s) {
      const m = this._moodOf(s);
      return [s.ttsVoice || 'xiaoxiao', s.ttsRate, s.ttsPitch,
              m.rate, m.pitch, m.volume, s.ttsMood].join('|');
    }
    _moodOf(s) {
      const key = s.ttsMood || 'intimate';
      return (this.voices && this.voices.moods && this.voices.moods[key]) ||
        (global.TTSVoices && global.TTSVoices.MOODS[key]) || {};
    }

    /** 是否有一段可续播的会话（相同内容标识才算，换书/换章不续播） */
    hasSession(key) {
      if (key != null && this.sourceKey && key !== this.sourceKey) return false;
      return this.queue.length > 0 && this.index < this.queue.length;
    }

    // ------------------------------------------------------------ 预合成缓冲
    _optsFor(i) {
      const mood = this._mood();
      const opts = {
        text: this.queue[i],
        voice: this.settings.ttsVoice || 'xiaoxiao',
        mood: mood,
        cacheLimit: this.settings.ttsCacheLimit || 500
      };
      if (this.settings.ttsRate != null || this.settings.ttsPitch != null) {
        opts.mood = Object.assign({}, mood, {
          rate: this.settings.ttsRate || '+0%',
          pitch: this.settings.ttsPitch || '+0Hz',
          volume: '+0%'
        });
      }
      return opts;
    }

    /** 合成第 i 句并放进缓冲；重复调用安全 */
    _fetch(i) {
      if (i < 0 || i >= this.queue.length) return Promise.resolve();
      if (this._buffer.has(i) || this._pending.has(i)) return this._pending.get(i) || Promise.resolve();
      const token = this._token;
      // 用微任务启动，保证下面的 set 一定先于 async 函数体执行完毕
      const p = Promise.resolve().then(async () => {
        try {
          const res = await API().ttsSynthesize(this._optsFor(i));
          if (token !== this._token) return;             // 会话已作废
          if (res && res.mime === 'web-speech') {
            this._buffer.set(i, { webSpeech: true, text: res.text, cached: false });
            return;
          }
          const b64 = res && res.base64;
          if (!b64) throw new Error('无音频数据');
          const bytes = API().b64ToArrayBuffer(b64);
          const blob = new Blob([bytes], { type: 'audio/mpeg' });
          const url = URL.createObjectURL(blob);
          const audio = new Audio();
          audio.preload = 'auto';
          audio.src = url;
          audio.load();                                  // 提前解码，切句时几乎没有间隙
          this._buffer.set(i, { url: url, audio: audio, cached: !!res.cached });
          this._errors.delete(i);
        } catch (e) {
          if (token === this._token) this._errors.set(i, String(e && e.message || e));
        } finally {
          this._pending.delete(i);
        }
      });
      this._pending.set(i, p);
      return p;
    }

    /** 后台把 AHEAD 窗口内的句子补齐；播放每推进一句都会再调用一次 */
    _kickPrefetch() {
      if (this._prefetching) return;
      this._prefetching = true;
      const token = this._token;
      (async () => {
        try {
          let guard = 0;
          while (token === this._token && guard++ < 1000) {
            const end = Math.min(this.queue.length, this.index + this.AHEAD);
            const todo = [];
            for (let i = this.index; i < end; i++) {
              if (!this._buffer.has(i) && !this._pending.has(i) && !this._errors.has(i)) todo.push(i);
            }
            if (!todo.length) break;
            await Promise.all(todo.slice(0, this.CONCURRENCY).map(i => this._fetch(i)));
          }
        } finally {
          this._prefetching = false;
        }
      })();
    }

    /** 释放缓冲里所有 blob URL；会话结束或音色变化时调用 */
    _clearBuffer() {
      this._buffer.forEach(v => {
        if (v && v.url) { try { URL.revokeObjectURL(v.url); } catch (e) {} }
      });
      this._buffer.clear();
      this._pending.clear();
      this._errors.clear();
    }

    /** 播完一句后释放它，避免长时间听书占用内存 */
    _release(i) {
      const v = this._buffer.get(i);
      if (v && v.url) { try { URL.revokeObjectURL(v.url); } catch (e) {} }
      this._buffer.delete(i);
    }

    // ------------------------------------------------------------ 播放会话
    /** 新建朗读会话：从第一句开始，同时启动后台预合成 */
    async speak(text, key) {
      const mood = this._mood();
      const parts = splitText(text, mood.maxLen || 160);
      if (!parts.length) return;
      this._token++;
      clearTimeout(this._gapTimer);
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.cancel();
      this._clearBuffer();
      this.sourceKey = key || String(text || '').slice(0, 120);
      this.queue = parts;
      this.index = 0;
      this.playing = true;
      this.paused = false;
      this._hidden = false;
      this._emit({ status: 'starting' });
      await this._playCurrent();
    }

    /** 从当前句继续朗读（暂停 / 收起面板后，不重建队列、不回到开头） */
    async resumeFrom() {
      if (!this.hasSession()) return false;
      this._hidden = false;
      if (this.paused && this.audio && this.audio.src) {
        this.playing = true; this.paused = false;
        try { await this.audio.play(); } catch (e) {}
        this._emit({ status: 'playing' });
        return true;
      }
      if (this.paused && global.speechSynthesis && this._webUtter) {
        this.playing = true; this.paused = false;
        global.speechSynthesis.resume();
        this._emit({ status: 'playing' });
        return true;
      }
      this.playing = true; this.paused = false;
      await this._playCurrent();
      return true;
    }

    /** 只收起面板：暂停声音但完整保留队列、位置与已合成音频 */
    hide() {
      this._hidden = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.pause();
      this.paused = true;
      this.playing = false;
      this._token++;            // 作废在途的合成请求；已入缓冲的保留
      clearTimeout(this._gapTimer);
      this._emit({ status: 'hidden' });
    }

    async _playCurrent() {
      if (this.index >= this.queue.length) {
        this.playing = false;
        this._emit({ status: 'finished' });
        return;
      }
      const token = this._token;
      this._kickPrefetch();
      let item = this._buffer.get(this.index);
      if (!item) {
        // 只有缓冲没备好（首句 / 网络异常）才需要等待，正常播放时不会走到这里
        this._emit({ status: 'buffering' });
        await this._fetch(this.index);
        if (token !== this._token || !this.playing) return;
        item = this._buffer.get(this.index);
      }
      if (!item) {
        this.playing = false;
        this._emit({ status: 'error', error: this._errors.get(this.index) || '语音合成失败' });
        return;
      }
      try {
        if (item.webSpeech) {
          this._webSpeak(item.text, this.settings.ttsVoice || 'xiaoxiao');
          return;
        }
        this.audio = item.audio;
        this.audio.onended = () => this._onEnded();
        this.audio.onerror = () => this._emit({ status: 'error', error: '音频播放失败' });
        await this.audio.play();
        if (token !== this._token) return;
        this._emit({ status: 'playing', cached: item.cached });
      } catch (e) {
        if (token !== this._token) return;
        this.playing = false;
        this._emit({ status: 'error', error: String(e && e.message || e) });
      }
    }

    _webSpeak(text, voiceShort) {
      if (!('speechSynthesis' in global)) {
        this.playing = false;
        this._emit({ status: 'error', error: '当前环境不支持语音合成' });
        return;
      }
      global.speechSynthesis.cancel();
      const u = new SpeechSynthesisUtterance(text);
      u.lang = 'zh-CN';
      const vs = global.speechSynthesis.getVoices().filter(v => /zh/i.test(v.lang));
      if (vs.length) u.voice = vs[0];
      const mood = this._mood();
      u.rate = Math.max(0.5, 0.9 + parseInt(mood.rate || '+0%', 10) / 100);
      u.pitch = Math.max(0.5, 1 + parseInt(mood.pitch || '+0Hz', 10) / 100);
      u.volume = Math.max(0.1, 1 + parseInt(mood.volume || '+0%', 10) / 100);
      u.onend = () => this._onEnded();
      u.onerror = () => { this.playing = false; this._emit({ status: 'error', error: '浏览器朗读失败' }); };
      this._webUtter = u;
      global.speechSynthesis.speak(u);
      this._emit({ status: 'playing', cached: false });
    }

    _onEnded() {
      if (!this.playing) return;
      this._release(this.index);
      this.index++;
      this._kickPrefetch();
      if (this.index >= this.queue.length) {
        this.playing = false;
        this._emit({ status: 'finished' });
        return;
      }
      const gap = this._mood().gapMs | 0;
      if (gap > 0) {
        const token = this._token;
        // 氛围刻意留白（贴耳低语），期间后台继续预合成，不是网络等待
        this._gapTimer = setTimeout(() => {
          if (token === this._token && this.playing) this._playCurrent();
        }, gap);
      } else {
        this._playCurrent();
      }
    }

    pause() {
      if (this.audio) this.audio.pause();
      if (global.speechSynthesis) global.speechSynthesis.pause();
      this.playing = false; this.paused = true;
      this._emit({ status: 'paused' });
    }
    resume() {
      if (!this.hasSession()) return;
      this.playing = true; this.paused = false; this._hidden = false;
      if (this.audio && this.audio.src) this.audio.play().catch(() => {});
      else { this._playCurrent(); return; }
      if (global.speechSynthesis) global.speechSynthesis.resume();
      this._emit({ status: 'playing' });
    }
    stop() {
      this._token++;
      clearTimeout(this._gapTimer);
      this.playing = false; this.paused = false; this._hidden = false;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.cancel();
      this._clearBuffer();
      this.audio = null;
      this.queue = [];
      this.index = 0;
      this.sourceKey = '';
      this._emit({ status: 'stopped' });
    }
    next() {
      if (this.index + 1 >= this.queue.length) return;
      this._release(this.index);
      this.index++; this._token++; clearTimeout(this._gapTimer);
      this.paused = false; this.playing = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      this._playCurrent();
    }
    prev() {
      if (this.index <= 0) return;
      this.index--; this._token++; clearTimeout(this._gapTimer);
      this.paused = false; this.playing = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      this._playCurrent();
    }
  }

  const api = { ReadAloud, splitText };
  global.ReadAloudAPI = api;
})(window);
