/**
 * 极简 WebSocket 客户端 (Node.js 主进程)
 * 只用 net/tls/crypto 手写 RFC6455 帧，不依赖第三方库（绿色版零依赖）。
 * 用于 Edge TTS：需要设置自定义头 + 收二进制帧 + 分片重组。
 */
(function (root) {
  'use strict';
  const tls = require('tls');
  const crypto = require('crypto');

  const GUID = '258EAFA5-E914-47DA-95CA-C5AB0DC85B11';

  /**
   * 连接 wss://host/path，headers 为附加请求头。
   * 返回 Promise<WsConn>。
   */
  function connect(url, headers, timeoutMs) {
    return new Promise((resolve, reject) => {
      const u = new URL(url);
      const host = u.hostname;
      const port = u.port ? Number(u.port) : 443;
      const path = (u.pathname || '/') + (u.search || '');
      const key = crypto.randomBytes(16).toString('base64');
      let lines = [
        `GET ${path} HTTP/1.1`,
        `Host: ${host}`,
        'Upgrade: websocket',
        'Connection: Upgrade',
        `Sec-WebSocket-Key: ${key}`,
        'Sec-WebSocket-Version: 13'
      ];
      Object.keys(headers || {}).forEach(k => lines.push(`${k}: ${headers[k]}`));
      lines.push('', '');
      const req = lines.join('\r\n');

      const socket = tls.connect({ host, port, servername: host, rejectUnauthorized: false }, () => {
        socket.write(req);
      });
      socket.setNoDelay(true);
      if (timeoutMs) socket.setTimeout(timeoutMs, () => reject(new Error('WS connect timeout')));

      let buf = Buffer.alloc(0);
      let upgraded = false;
      const conn = {
        socket,
        onText: null,
        onBinary: null,
        onClose: null,
        send(text) { sendFrame(socket, text, 0x1); },
        sendBinary(data) { sendFrame(socket, data, 0x2); },
        close() { try { sendFrame(socket, Buffer.alloc(0), 0x8); } catch (e) {} try { socket.end(); } catch (e) {} }
      };

      socket.on('data', (chunk) => {
        buf = Buffer.concat([buf, chunk]);
        if (!upgraded) {
          const idx = buf.indexOf('\r\n\r\n');
          if (idx < 0) return;
          const head = buf.slice(0, idx).toString('latin1');
          const status = head.split('\r\n')[0];
          if (!/101/.test(status)) {
            socket.destroy();
            reject(new Error('WS handshake failed: ' + status + ' | ' + head.slice(0, 200)));
            return;
          }
          buf = buf.slice(idx + 4);
          upgraded = true;
          resolve(conn);
        }
        // 解析帧
        while (buf.length >= 2) {
          const b0 = buf[0], b1 = buf[1];
          const fin = (b0 & 0x80) !== 0;
          const opcode = b0 & 0x0F;
          const masked = (b1 & 0x80) !== 0;
          let len = b1 & 0x7F;
          let off = 2;
          if (len === 126) { if (buf.length < 4) return; len = buf.readUInt16BE(2); off = 4; }
          else if (len === 127) { if (buf.length < 10) return; len = Number(buf.readBigUInt64BE(2)); off = 10; }
          let mask = null;
          if (masked) { if (buf.length < off + 4) return; mask = buf.slice(off, off + 4); off += 4; }
          if (buf.length < off + len) return; // 等待完整帧
          let payload = buf.slice(off, off + len);
          if (mask) { payload = Buffer.from(payload); for (let i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4]; }
          buf = buf.slice(off + len);

          if (opcode === 0x8) { if (conn.onClose) conn.onClose(); socket.end(); return; }
          if (opcode === 0x9) { sendFrame(socket, payload, 0xA); continue; } // ping -> pong
          if (opcode === 0xA) continue;
          if (opcode === 0x1 && conn.onText) conn.onText(payload.toString('utf8'));
          if (opcode === 0x2 && conn.onBinary) conn.onBinary(payload);
          // 注：Edge TTS 的音频帧都是单个完整帧，暂不处理 continuation 分片
        }
      });
      socket.on('error', (e) => { if (!upgraded) reject(e); else if (conn.onClose) conn.onClose('error:' + e.message); });
      socket.on('close', () => { if (conn.onClose) conn.onClose(); });
    });
  }

  function sendFrame(socket, data, opcode) {
    const payload = Buffer.isBuffer(data) ? data : Buffer.from(String(data), 'utf8');
    const len = payload.length;
    let header;
    if (len < 126) { header = Buffer.alloc(2); header[1] = len; }
    else if (len < 65536) { header = Buffer.alloc(4); header[1] = 126; header.writeUInt16BE(len, 2); }
    else { header = Buffer.alloc(10); header[1] = 127; header.writeBigUInt64BE(BigInt(len), 2); }
    header[0] = 0x80 | opcode; // FIN + opcode
    // 客户端帧必须 mask
    const mask = crypto.randomBytes(4);
    header[1] |= 0x80;
    const masked = Buffer.alloc(len);
    for (let i = 0; i < len; i++) masked[i] = payload[i] ^ mask[i % 4];
    socket.write(Buffer.concat([header, mask, masked]));
  }

  const api = { connect };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.EdgeWS = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
