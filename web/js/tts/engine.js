/**
 * Edge TTS 合成引擎 (桌面端主进程)
 * 组合 DRM v2 token + 手写 WebSocket + 音色/氛围配方，输出 MP3 Buffer。
 */
(function (root) {
  'use strict';
  const crypto = require('crypto');
  const DRM = require('./drm.js');
  const WS = require('./wsclient.js');
  const VOICES = require('./voices.js');

  const WSS_BASE = 'wss://speech.platform.bing.com/consumer/speech/synthesize/readaloud/edge/v1';
  const TRUSTED_CLIENT_TOKEN = '6A5AA1D4EAFF4E9FB37E23D68491D6F4';
  const SEC_MS_GEC_VERSION = '2-143.0.3650.75';
  const UA = 'Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/143.0.0.0 Safari/537.36 Edg/143.0.0.0';

  function escapeXml(s) {
    return String(s).replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;')
      .replace(/"/g, '&quot;').replace(/'/g, '&apos;');
  }

  function buildSsml(voiceShort, text, mood) {
    const m = mood || { rate: '+0%', pitch: '+0Hz', volume: '+0%' };
    // 注意：命名空间必须是小写 synthesis（微软服务大小写敏感）
    return "<speak version='1.0' xmlns='http://www.w3.org/2001/10/synthesis' xml:lang='en-US'>" +
      "<voice name='" + voiceShort + "'>" +
      "<prosody pitch='" + m.pitch + "' rate='" + m.rate + "' volume='" + m.volume + "'>" +
      escapeXml(text) +
      "</prosody></voice></speak>";
  }

  // Python date_to_string(): "Sun Nov 16 2026 16:05:33 GMT+0000 (Coordinated Universal Time)"
  function jsDateString() {
    const d = new Date();
    const days = ['Sun','Mon','Tue','Wed','Thu','Fri','Sat'];
    const mons = ['Jan','Feb','Mar','Apr','May','Jun','Jul','Aug','Sep','Oct','Nov','Dec'];
    const p = (n) => String(n).padStart(2, '0');
    return days[d.getUTCDay()] + ' ' + mons[d.getUTCMonth()] + ' ' + p(d.getUTCDate()) + ' ' +
      d.getUTCFullYear() + ' ' + p(d.getUTCHours()) + ':' + p(d.getUTCMinutes()) + ':' + p(d.getUTCSeconds()) +
      ' GMT+0000 (Coordinated Universal Time)';
  }

  /**
   * 合成单段文本 -> Promise<Buffer (mp3)>
   * @param {string} text
   * @param {object} opts { voice: 'zh-CN-XiaoxiaoNeural'|voiceId, mood: MOODS key|object, timeoutMs }
   */
  function synthesize(text, opts) {
    opts = opts || {};
    let voice = opts.voice || 'zh-CN-XiaoxiaoNatural';
    if (!/^[a-z]{2}-/.test(voice)) {
      const v = VOICES.byId(voice);
      voice = v ? v.short : 'zh-CN-XiaoxiaoNeural';
    }
    let mood = opts.mood;
    if (typeof mood === 'string') mood = VOICES.MOODS[mood] || VOICES.MOODS.natural;
    if (!mood) mood = VOICES.MOODS.natural;

    const timeoutMs = opts.timeoutMs || 30000;
    const gec = DRM.generateSecMsGec();
    const connectId = crypto.randomUUID().replace(/-/g, '');
    const muid = crypto.randomBytes(16).toString('hex').toUpperCase();
    const url = WSS_BASE + '?TrustedClientToken=' + TRUSTED_CLIENT_TOKEN +
      '&ConnectionId=' + connectId + '&Sec-MS-GEC=' + gec + '&Sec-MS-GEC-Version=' + SEC_MS_GEC_VERSION;
    const headers = {
      'Origin': 'chrome-extension://jdiccldimpdaibmpdkjnbmckianbfold',
      'User-Agent': UA,
      'Pragma': 'no-cache',
      'Cache-Control': 'no-cache',
      'Cookie': 'muid=' + muid + ';'
    };

    return new Promise((resolve, reject) => {
      let settled = false;
      const timer = setTimeout(() => {
        if (!settled) { settled = true; reject(new Error('TTS 合成超时')); }
      }, timeoutMs);

      WS.connect(url, headers, timeoutMs).then(conn => {
        const audioChunks = [];
        let firstErr = null;
        conn.onBinary = (buf) => {
          if (buf.length < 2) return;
          const headerLen = buf.readUInt16BE(0);
          if (headerLen > buf.length) return;
          const head = buf.slice(2, 2 + headerLen).toString('latin1');
          const pathM = /Path:\s*([^\r\n]+)/.exec(head);
          const ctM = /Content-Type:\s*([^\r\n]+)/.exec(head);
          const payload = buf.slice(2 + headerLen);
          if (pathM && pathM[1].trim() === 'audio' && payload.length > 0) {
            // 服务端二进制帧头长度通常指向 \r\n\r\n 之后，payload 即 mp3 数据
            audioChunks.push(payload);
          }
        };
        conn.onText = (txt) => {
          if (/turn\.end/.test(txt)) {
            if (settled) return;
            settled = true; clearTimeout(timer);
            const mp3 = Buffer.concat(audioChunks);
            if (mp3.length < 500) { reject(new Error(firstErr || 'TTS 未返回音频')); }
            else resolve(mp3);
            conn.close();
          } else if (/StatusCode"\s*:\s*\d{3}/.test(txt)) {
            firstErr = txt.slice(0, 200);
          }
        };
        conn.onClose = () => {
          if (!settled) {
            settled = true; clearTimeout(timer);
            const mp3 = Buffer.concat(audioChunks);
            if (mp3.length > 500) resolve(mp3);
            else reject(new Error(firstErr || 'TTS 连接提前关闭'));
          }
        };

        const ts = jsDateString();
        const cfg = "X-Timestamp:" + ts + "\r\nContent-Type:application/json; charset=utf-8\r\nPath:speech.config\r\n\r\n" +
          '{"context":{"synthesis":{"audio":{"metadataoptions":{"sentenceBoundaryEnabled":"false","wordBoundaryEnabled":"false"},"outputFormat":"audio-24khz-48kbitrate-mono-mp3"}}}}\r\n';
        const ssml = buildSsml(voice, text, mood);
        const req = "X-RequestId:" + crypto.randomUUID().replace(/-/g, '') +
          "\r\nContent-Type:application/ssml+xml\r\nX-Timestamp:" + ts + "Z\r\nPath:ssml\r\n\r\n" + ssml;
        conn.send(cfg);
        conn.send(req);
      }).catch(e => {
        if (!settled) { settled = true; clearTimeout(timer); reject(e); }
      });
    });
  }

  const api = { synthesize, buildSsml };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.TTSEngine = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
