/**
 * 朗读控制器（渲染进程）
 * 管理 Audio 播放、文本分段、音色/氛围切换、缓存调用、播放位置记忆。
 * 通过 ReaderAPI 与主线程通信；浏览器模式下走 Web Speech API 兜底。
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
    }

    configure(settings) { this.settings = settings || {}; }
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

    /** 是否有一段可续播的会话（相同内容标识才算，换书/换章不续播） */
    hasSession(key) {
      if (key != null && this.sourceKey && key !== this.sourceKey) return false;
      return this.queue.length > 0 && this.index < this.queue.length;
    }

    /** 新建朗读会话：从当前句开始。 */
    async speak(text, key) {
      const mood = this._mood();
      const parts = splitText(text, mood.maxLen || 160);
      if (!parts.length) return;
      this._token++;
      clearTimeout(this._gapTimer);
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.cancel();
      this.sourceKey = key || String(text || '').slice(0, 120);
      this.queue = parts;
      this.index = 0;
      this.playing = true;
      this.paused = false;
      this._hidden = false;
      this._emit({ status: 'starting' });
      await this._playCurrent();
    }

    /** 从当前句继续朗读（不重建队列、不回到开头） */
    async resumeFrom() {
      if (!this.hasSession()) return false;
      this._hidden = false;
      if (this.paused && this.audio) {
        // 音频只是暂停，直接续播即可，避免重新合成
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
      this._emit({ status: 'starting' });
      await this._playCurrent();
      return true;
    }

    /** 只收起面板：暂停声音但完整保留队列与位置，下次重开可续播 */
    hide() {
      this._hidden = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.pause();
      this.paused = true;
      this.playing = false;
      this._token++;            // 作废在途的合成请求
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
      const text = this.queue[this.index];
      const mood = this._mood();
      const opts = {
        text,
        voice: this.settings.ttsVoice || 'xiaoxiao',
        mood: mood,
        cacheLimit: this.settings.ttsCacheLimit || 500
      };
      // 自定义语速/音调覆盖（_mood 已处理）
      if (this.settings.ttsRate != null || this.settings.ttsPitch != null) {
        opts.mood = Object.assign({}, mood, {
          rate: this.settings.ttsRate || '+0%',
          pitch: this.settings.ttsPitch || '+0Hz',
          volume: '+0%'
        });
      }
      try {
        const res = await API().ttsSynthesize(opts);
        if (token !== this._token || !this.playing) return;   // 会话已被收起/替换
        if (res && res.mime === 'web-speech') {
          this._webSpeak(res.text, opts.voice);
          return;
        }
        const b64 = res && res.base64;
        if (!b64) throw new Error('无音频数据');
        const bytes = API().b64ToArrayBuffer(b64);
        const blob = new Blob([bytes], { type: 'audio/mpeg' });
        const url = URL.createObjectURL(blob);
        if (!this.audio) {
          this.audio = new Audio();
          this.audio.addEventListener('ended', () => this._onEnded());
          this.audio.addEventListener('error', () => this._emit({ status: 'error', error: '音频播放失败' }));
        }
        this.audio.src = url;
        this.audio.onended = () => { URL.revokeObjectURL(url); };
        await this.audio.play();
        if (token !== this._token) return;
        this._emit({ status: 'playing', cached: res.cached });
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
      this.index++;
      const gap = this._mood().gapMs | 0;
      this._emit({ status: 'playing' });
      if (this.index >= this.queue.length) {
        this.playing = false;
        this._emit({ status: 'finished' });
        return;
      }
      if (gap > 0) {
        const token = this._token;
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
      if (this.audio) { try { this.audio.pause(); this.audio.src = ''; } catch (e) {} }
      if (global.speechSynthesis) global.speechSynthesis.cancel();
      this.queue = [];
      this.index = 0;
      this.sourceKey = '';
      this._emit({ status: 'stopped' });
    }
    next() {
      if (this.index + 1 >= this.queue.length) return;
      this.index++; this._token++; clearTimeout(this._gapTimer);
      this.paused = false; this.playing = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      this._emit({ status: 'starting' });
      this._playCurrent();
    }
    prev() {
      if (this.index <= 0) return;
      this.index--; this._token++; clearTimeout(this._gapTimer);
      this.paused = false; this.playing = true;
      if (this.audio) { try { this.audio.pause(); } catch (e) {} }
      this._emit({ status: 'starting' });
      this._playCurrent();
    }
  }

  const api = { ReadAloud, splitText };
  global.ReadAloudAPI = api;
})(window);
