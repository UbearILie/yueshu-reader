/**
 * Edge TTS v2 DRM token 生成器 (JS 移植版)
 *
 * 移植自 edge-tts (v7.x) 的 drm.py。微软 2026 年启用 v2 鉴权，
 * token = "<CS64:16hex>-<SHA256:64hex>"，由一套定制 SHA-256 变体 + CS64 摘要生成。
 * 纯整数运算，全部用 32 位无符号；JS 用 BigInt 保证乘法不丢精度，最后转 uint32。
 *
 * 仅在主进程 (Node.js) 使用。测试向量见文件末尾注释。
 */
(function (root) {
  'use strict';

  const MASK = 0xFFFFFFFFn;
  const WIN_EPOCH = 11644473600;
  const TRUSTED_CLIENT_TOKEN = '6A5AA1D4EAFF4E9FB37E23D68491D6F4';

  const SHA256_INITIAL = [
    0x6A09E667, 0xBB67AE85, 0x3C6EF372, 0xA54FF53A,
    0x510E527F, 0x9B05688C, 0x1F83D9AB, 0x5BE0CD19
  ];
  const SHA256_STATE = [
    0xFD9FBEA2, 0x91243CE7, 0xBE499094, 0xCD2E1E0A,
    0x6C006F49, 0x04BD35AB, 0xFEB0A7E4, 0x03EFFBD2
  ];
  const SHA256_SCHEDULE = [
    0xEB24BF9E, 0x1558691F, 0xA0C09EE2, 0x0CFA32BA,
    0xA622EE8C, 0xD1DD9491, 0xC0DD25A0, 0xF9E70AB6,
    0xF0C31573, 0x7058CE4E, 0x7188E606, 0x00E5AB33,
    0xD258B060, 0x72766564
  ];
  const ROUND_CONSTANTS = [
    0x428A2F98, 0x71374491, 0xB5C0FBCF, 0xE9B5DBA5, 0x3956C25B, 0x59F111F1, 0x923F82A4, 0xAB1C5ED5,
    0xD807AA98, 0x12835B01, 0x243185BE, 0x550C7DC3, 0x72BE5D74, 0x80DEB1FE, 0x9BDC06A7, 0xC19BF174,
    0xE49B69C1, 0xEFBE4786, 0x0FC19DC6, 0x240CA1CC, 0x2DE92C6F, 0x4A7484AA, 0x5CB0A9DC, 0x76F988DA,
    0x983E5152, 0xA831C66D, 0xB00327C8, 0xBF597FC7, 0xC6E00BF3, 0xD5A79147, 0x06CA6351, 0x14292967,
    0x27B70A85, 0x2E1B2138, 0x4D2C6DFC, 0x53380D13, 0x650A7354, 0x766A0ABB, 0x81C2C92E, 0x92722C85,
    0xA2BFE8A1, 0xA81A664B, 0xC24B8B70, 0xC76C51A3, 0xD192E819, 0xD6990624, 0xF40E3585, 0x106AA070,
    0x19A4C116, 0x1E376C08, 0x2748774C, 0x34B0BCB5, 0x391C0CB3, 0x4ED8AA4A, 0x5B9CCA4F, 0x682E6FF3,
    0x748F82EE, 0x78A5636F, 0x84C87814, 0x8CC70208, 0x90BEFFFA, 0xA4506CEB, 0xBEF9A3F7, 0xC67178F2
  ];
  const SHA256_ADJUSTMENT = 0xC9DC06A7;
  const BLOCK_CONSTANTS = ROUND_CONSTANTS.slice();
  BLOCK_CONSTANTS[14] = SHA256_ADJUSTMENT;
  const SIGMA0_ADJ = 0x059C0B80;
  const SIGMA1_ADJ = 0x000B92C0;

  const CS64_COEFFICIENTS = [
    [0xE82E91B1, 0xB32700D0], [0x44DE24C6, 0x88DFF51D],
    [0x3BEB65BC, 0x29514038], [0xC89C5933, 0xB328CBDF],
    [0x8D1EC211, 0xD405B4D5], [0x314EF5D5, 0x26E55F3C],
    [0xE92491B1, 0x607801C6], [0xF0A5B9D5, 0x82B2C1FB],
    [0x06064CF3, 0xFA51A3DA], [0xDA79FA60, 0x207CC464],
    [0xBED20560, 0x3C3C74F3], [0x89F9C9F8, 0xD2D14B61],
    [0x35FA38C6, 0xBB04A2C1], [0xCB49E3C6, 0xC5626167]
  ];
  const CS64_FACTOR = 0x82893933;
  const CS64_ADJ0 = 0xF2F90B1A;
  const CS64_ADJ1 = 0x0B1A0000;

  // 32 位运算辅助（返回 BigInt，始终 mask 到 32 位）
  const u32 = (x) => BigInt(x) & MASK;
  const add = (a, b) => (a + b) & MASK;
  const rol16 = (v) => { v &= MASK; return ((v << 16n) | (v >> 16n)) & MASK; };
  const sigma0 = (v) => ((v >> 7n) ^ (v << 25n) ^ (v >> 18n) ^ (v << 14n) ^ (v >> 3n)) & MASK;
  const sigma1 = (v) => ((v >> 17n) ^ (v << 15n) ^ (v >> 19n) ^ (v << 13n) ^ (v >> 10n)) & MASK;

  function wordsLe4Even(data) {
    const pad = (4 - (data.length % 4)) % 4;
    const buf = Buffer.concat([data, Buffer.alloc(pad)]);
    const words = [];
    for (let i = 0; i < buf.length; i += 4) words.push(BigInt(buf.readUInt32LE(i)));
    if (words.length % 2) words.push(0n);
    return words;
  }

  function sha256Rounds(state, words, firstRound) {
    let [a, b, c, d, e, f, g, h] = state.map(u32);
    const rotr = (v, n) => ((v >> BigInt(n)) | (v << BigInt(32 - n))) & MASK;
    const constants = firstRound === 14 ? BLOCK_CONSTANTS : ROUND_CONSTANTS;
    // 逐轮迭代，与 Python _sha256_rounds 语义完全一致（Python 的 8 路展开只是性能优化）
    for (let i = firstRound; i < 64; i++) {
      const S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
      const ch = g ^ (e & (f ^ g));
      const t1 = (h + S1 + ch + u32(constants[i]) + u32(words[i])) & MASK;
      const S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
      const maj = (a & b) | (c & (a | b));
      const t2 = (S0 + maj) & MASK;
      h = g; g = f; f = e;
      e = add(d, t1);
      d = c; c = b; b = a;
      a = add(t1, t2);
    }
    return [a, b, c, d, e, f, g, h];
  }

  function expandSchedule(words, firstWord) {
    for (let i = firstWord; i < 64; i++) {
      const x = words[i - 2], y = words[i - 15];
      const s1 = (x >> 17n) ^ (x << 15n) ^ (x >> 19n) ^ (x << 13n) ^ (x >> 10n);
      const s0 = (y >> 7n) ^ (y << 25n) ^ (y >> 18n) ^ (y << 14n) ^ (y >> 3n);
      words.push((s1 + words[i - 7] + s0 + words[i - 16]) & MASK);
    }
  }

  function sha256Init(data) {
    const words = new Array(14).fill(0n);
    // int.from_bytes(data[:3],'big') —— 只有 3 字节
    words.push((BigInt(data[0]) << 16n) | (BigInt(data[1]) << 8n) | BigInt(data[2]));
    // int.from_bytes(data[3:7],'big') —— 4 字节
    words.push((BigInt(data[3]) << 24n) | (BigInt(data[4]) << 16n) | (BigInt(data[5]) << 8n) | BigInt(data[6]));
    for (let i = 16; i < 30; i++) {
      let value = BigInt(SHA256_SCHEDULE[i - 16]);
      if (i - 2 >= 14) value = add(value, i === 16 ? (sigma1(words[i-2]) ^ BigInt(SIGMA1_ADJ)) : sigma1(words[i-2]));
      if (i - 7 >= 14) value = add(value, words[i-7]);
      if (i - 15 >= 14) value = add(value, i === 29 ? (sigma0(words[i-15]) ^ BigInt(SIGMA0_ADJ)) : sigma0(words[i-15]));
      words.push(value & MASK);
    }
    words.push((sigma1(words[28]) + words[23] + sigma0(words[15]) + words[14] + BigInt(SHA256_ADJUSTMENT) - BigInt(ROUND_CONSTANTS[14])) & MASK);
    expandSchedule(words, 31);
    const working = sha256Rounds(SHA256_STATE.map(u32), words, 14);
    return working.map((x, i) => add(x, u32(SHA256_INITIAL[i])));
  }

  function sha256Digest(data) {
    if (data.length < 7) throw new Error('token salt too short');
    const length = 57 + data.length;
    const rest = data.slice(7);
    const padLen = ((55 - length) % 64 + 64) % 64;
    const padded = Buffer.concat([rest, Buffer.from([0x80]), Buffer.alloc(padLen)]);
    const lenBuf = Buffer.alloc(8);
    lenBuf.writeBigUInt64BE(BigInt(length * 8));
    const all = Buffer.concat([padded, lenBuf]);
    let state = sha256Init(data.slice(0, 7));
    for (let off = 0; off < all.length; off += 64) {
      const words = [];
      for (let i = 0; i < 64; i += 4) words.push(BigInt(all.readUInt32BE(off + i)));
      expandSchedule(words, 16);
      const working = sha256Rounds(state, words, 0);
      state = working.map((x, i) => add(x, state[i]));
    }
    const out = Buffer.alloc(32);
    state.forEach((w, i) => out.writeUInt32BE(Number(w & MASK), i * 4));
    return out;
  }

  function cs64Digest(data, digest) {
    let keyA = u32(digest.readUInt32LE(0)) | 1n;
    let keyB = u32(digest.readUInt32LE(4)) | 1n;
    const factors = [u32(keyA * BigInt(CS64_FACTOR)), u32(keyB * BigInt(CS64_FACTOR))];
    const terms = [], offsets = [];
    CS64_COEFFICIENTS.forEach(([coef, off], i) => {
      terms.push(u32(BigInt(coef) * factors[i % 2]));
      offsets.push(BigInt(off));
    });
    const withZero = Buffer.concat([Buffer.from([0]), data]);
    const words = wordsLe4Even(withZero);
    words.forEach((word0, i) => {
      const word = u32(word0);
      let term = u32(word * (i % 2 === 0 ? keyA : keyB));
      let offset = u32(rol16(word) * BigInt(i % 2 === 0 ? 0xEF0569FB : 0xC31713DB));
      if (i === 0) {
        term = u32(term + BigInt(CS64_ADJ0) * factors[0]);
        offset = u32(offset + BigInt(CS64_ADJ1));
      }
      terms.push(term);
      offsets.push(offset);
    });
    let swapAcc = 0n, swapLast = 0n, state = 0n, acc = 0n;
    for (let i = 0; i < terms.length; i += 2) {
      const x = terms[i], y = terms[i+1];
      let t = rol16(add(offsets[i], x));
      let q = u32(t * 0x76F50F34n);
      swapAcc = u32(swapAcc + u32(u32(rol16(q) * 0xC3EFEA97n) + q));
      t = rol16(add(offsets[i+1], y));
      q = u32(t * 0x1881CE3Cn);
      swapLast = u32(u32(rol16(q) * 0x35BD1EC9n) + q);
      swapAcc = u32(swapAcc + swapLast);

      state = u32(state * keyA + x);
      state = u32(rol16(state) * 0xCF98B111n);
      state = u32(rol16(state) * 0x87085B9Fn);
      state = u32(rol16(state) * 0x12CEB96Dn);
      state = u32(rol16(state) * 0x257E1D83n);
      acc = (acc + state) & 0xFFFFFFFFFFFFFFFFn;
      t = u32(state * keyB + y);
      t = u32(rol16(t) * 0xA27416F5n);
      t = u32(rol16(t) * 0xD38396FFn);
      state = u32(rol16(u32(rol16(t) * 0x7C932B89n)) * 0xBFA49F69n);
      acc = u32(acc + state);
    }
    return [(swapLast ^ state) & MASK, (swapAcc ^ u32(acc)) & MASK];
  }

  function tokenHash(dataStr) {
    const data = Buffer.from(dataStr, 'ascii');
    const digest = sha256Digest(data);
    const cs = cs64Digest(data, digest);
    const csHex = Buffer.alloc(8);
    csHex.writeUInt32LE(Number(cs[0] & MASK), 0);
    csHex.writeUInt32LE(Number(cs[1] & MASK), 4);
    return csHex.toString('hex').toUpperCase() + '-' + digest.toString('hex').toUpperCase();
  }

  function generateSecMsGec(unixTimestampSec) {
    let ticks = (unixTimestampSec != null ? unixTimestampSec : Date.now() / 1000) + WIN_EPOCH;
    ticks -= ticks % 300;
    const tickStr = BigInt(Math.round(ticks * 10000000));
    return tokenHash(tickStr.toString() + TRUSTED_CLIENT_TOKEN);
  }

  const api = { generateSecMsGec, _tokenHash: tokenHash };
  if (typeof module !== 'undefined' && module.exports) module.exports = api;
  root.EdgeDRM = api;
})(typeof globalThis !== 'undefined' ? globalThis : this);
