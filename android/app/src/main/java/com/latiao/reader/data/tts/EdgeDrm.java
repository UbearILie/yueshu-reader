package com.latiao.reader.data.tts;

import java.math.BigInteger;
import java.nio.charset.StandardCharsets;

/**
 * Edge TTS v2 DRM token 生成器（Java 移植版，Kotlin 可直接调用）。
 *
 * 移植自 edge-tts 的 drm.py，经由桌面端已验证的 drm.js 逐行对照。
 * 微软 2026 年启用 v2 鉴权：token = "<CS64:16hex>-<SHA256:64hex>"，
 * 由一套定制 SHA-256 变体 + CS64 摘要生成。全部为 32/64 位无符号整数运算。
 *
 * 正确性由测试向量保证（见 _probe/gec_vectors.json）。
 */
public final class EdgeDrm {
    private EdgeDrm() {}

    private static final long MASK = 0xFFFFFFFFL;
    private static final long WIN_EPOCH = 11644473600L;
    private static final String TRUSTED_CLIENT_TOKEN = "6A5AA1D4EAFF4E9FB37E23D68491D6F4";

    private static final long[] SHA256_INITIAL = {
        0x6A09E667L, 0xBB67AE85L, 0x3C6EF372L, 0xA54FF53AL,
        0x510E527FL, 0x9B05688CL, 0x1F83D9ABL, 0x5BE0CD19L
    };
    private static final long[] SHA256_STATE = {
        0xFD9FBEA2L, 0x91243CE7L, 0xBE499094L, 0xCD2E1E0AL,
        0x6C006F49L, 0x04BD35ABL, 0xFEB0A7E4L, 0x03EFFBD2L
    };
    private static final long[] SHA256_SCHEDULE = {
        0xEB24BF9EL, 0x1558691FL, 0xA0C09EE2L, 0x0CFA32BAL,
        0xA622EE8CL, 0xD1DD9491L, 0xC0DD25A0L, 0xF9E70AB6L,
        0xF0C31573L, 0x7058CE4EL, 0x7188E606L, 0x00E5AB33L,
        0xD258B060L, 0x72766564L
    };
    private static final long[] ROUND_CONSTANTS = {
        0x428A2F98L, 0x71374491L, 0xB5C0FBCFL, 0xE9B5DBA5L, 0x3956C25BL, 0x59F111F1L, 0x923F82A4L, 0xAB1C5ED5L,
        0xD807AA98L, 0x12835B01L, 0x243185BEL, 0x550C7DC3L, 0x72BE5D74L, 0x80DEB1FEL, 0x9BDC06A7L, 0xC19BF174L,
        0xE49B69C1L, 0xEFBE4786L, 0x0FC19DC6L, 0x240CA1CCL, 0x2DE92C6FL, 0x4A7484AAL, 0x5CB0A9DCL, 0x76F988DAL,
        0x983E5152L, 0xA831C66DL, 0xB00327C8L, 0xBF597FC7L, 0xC6E00BF3L, 0xD5A79147L, 0x06CA6351L, 0x14292967L,
        0x27B70A85L, 0x2E1B2138L, 0x4D2C6DFCL, 0x53380D13L, 0x650A7354L, 0x766A0ABBL, 0x81C2C92EL, 0x92722C85L,
        0xA2BFE8A1L, 0xA81A664BL, 0xC24B8B70L, 0xC76C51A3L, 0xD192E819L, 0xD6990624L, 0xF40E3585L, 0x106AA070L,
        0x19A4C116L, 0x1E376C08L, 0x2748774CL, 0x34B0BCB5L, 0x391C0CB3L, 0x4ED8AA4AL, 0x5B9CCA4FL, 0x682E6FF3L,
        0x748F82EEL, 0x78A5636FL, 0x84C87814L, 0x8CC70208L, 0x90BEFFFAL, 0xA4506CEBL, 0xBEF9A3F7L, 0xC67178F2L
    };
    private static final long SHA256_ADJUSTMENT = 0xC9DC06A7L;
    private static final long SIGMA0_ADJ = 0x059C0B80L;
    private static final long SIGMA1_ADJ = 0x000B92C0L;

    private static final long[][] CS64_COEFFICIENTS = {
        {0xE82E91B1L, 0xB32700D0L}, {0x44DE24C6L, 0x88DFF51DL},
        {0x3BEB65BCL, 0x29514038L}, {0xC89C5933L, 0xB328CBDFL},
        {0x8D1EC211L, 0xD405B4D5L}, {0x314EF5D5L, 0x26E55F3CL},
        {0xE92491B1L, 0x607801C6L}, {0xF0A5B9D5L, 0x82B2C1FBL},
        {0x06064CF3L, 0xFA51A3DAL}, {0xDA79FA60L, 0x207CC464L},
        {0xBED20560L, 0x3C3C74F3L}, {0x89F9C9F8L, 0xD2D14B61L},
        {0x35FA38C6L, 0xBB04A2C1L}, {0xCB49E3C6L, 0xC5626167L}
    };
    private static final long CS64_FACTOR = 0x82893933L;
    private static final long CS64_ADJ0 = 0xF2F90B1AL;
    private static final long CS64_ADJ1 = 0x0B1A0000L;

    private static final long[] BLOCK_CONSTANTS;
    static {
        BLOCK_CONSTANTS = ROUND_CONSTANTS.clone();
        BLOCK_CONSTANTS[14] = SHA256_ADJUSTMENT;
    }

    private static long u32(long x) { return x & MASK; }
    private static long add(long a, long b) { return (a + b) & MASK; }
    private static long rol16(long v) { v &= MASK; return ((v << 16) | (v >>> 16)) & MASK; }
    private static long rotr(long v, int n) { return ((v >>> n) | (v << (32 - n))) & MASK; }
    private static long sigma0(long v) {
        return ((v >>> 7) ^ (v << 25) ^ (v >>> 18) ^ (v << 14) ^ (v >>> 3)) & MASK;
    }
    private static long sigma1(long v) {
        return ((v >>> 17) ^ (v << 15) ^ (v >>> 19) ^ (v << 13) ^ (v >>> 10)) & MASK;
    }

    /** 按 4 字节小端组字，奇数个补一个 0（对应 JS wordsLe4Even） */
    private static long[] wordsLe4Even(byte[] data) {
        int pad = (4 - (data.length % 4)) % 4;
        byte[] buf = new byte[data.length + pad];
        System.arraycopy(data, 0, buf, 0, data.length);
        int count = buf.length / 4;
        if (count % 2 == 1) count++;
        long[] words = new long[count];
        for (int i = 0; i < buf.length / 4; i++) {
            int b = i * 4;
            words[i] = u32((buf[b] & 0xFFL) | ((buf[b + 1] & 0xFFL) << 8)
                | ((buf[b + 2] & 0xFFL) << 16) | ((buf[b + 3] & 0xFFL) << 24));
        }
        return words;
    }

    private static long[] sha256Rounds(long[] state, long[] words, int firstRound) {
        long a = u32(state[0]), b = u32(state[1]), c = u32(state[2]), d = u32(state[3]);
        long e = u32(state[4]), f = u32(state[5]), g = u32(state[6]), h = u32(state[7]);
        long[] constants = firstRound == 14 ? BLOCK_CONSTANTS : ROUND_CONSTANTS;
        for (int i = firstRound; i < 64; i++) {
            long S1 = rotr(e, 6) ^ rotr(e, 11) ^ rotr(e, 25);
            long ch = g ^ (e & (f ^ g));
            long t1 = (h + S1 + ch + u32(constants[i]) + u32(words[i])) & MASK;
            long S0 = rotr(a, 2) ^ rotr(a, 13) ^ rotr(a, 22);
            long maj = (a & b) | (c & (a | b));
            long t2 = (S0 + maj) & MASK;
            h = g; g = f; f = e;
            e = add(d, t1);
            d = c; c = b; b = a;
            a = add(t1, t2);
        }
        return new long[]{a, b, c, d, e, f, g, h};
    }

    private static void expandSchedule(java.util.ArrayList<Long> words, int firstWord) {
        for (int i = firstWord; i < 64; i++) {
            long x = words.get(i - 2), y = words.get(i - 15);
            long s1 = (x >>> 17) ^ (x << 15) ^ (x >>> 19) ^ (x << 13) ^ (x >>> 10);
            long s0 = (y >>> 7) ^ (y << 25) ^ (y >>> 18) ^ (y << 14) ^ (y >>> 3);
            words.add((s1 + words.get(i - 7) + s0 + words.get(i - 16)) & MASK);
        }
    }

    private static long[] sha256Init(byte[] data) {
        java.util.ArrayList<Long> words = new java.util.ArrayList<>();
        for (int i = 0; i < 14; i++) words.add(0L);
        // int.from_bytes(data[:3],'big') —— 只有 3 字节
        words.add(((data[0] & 0xFFL) << 16) | ((data[1] & 0xFFL) << 8) | (data[2] & 0xFFL));
        // int.from_bytes(data[3:7],'big') —— 4 字节
        words.add(((data[3] & 0xFFL) << 24) | ((data[4] & 0xFFL) << 16)
            | ((data[5] & 0xFFL) << 8) | (data[6] & 0xFFL));
        for (int i = 16; i < 30; i++) {
            long value = SHA256_SCHEDULE[i - 16];
            if (i - 2 >= 14) value = add(value, i == 16 ? (sigma1(words.get(i - 2)) ^ SIGMA1_ADJ) : sigma1(words.get(i - 2)));
            if (i - 7 >= 14) value = add(value, words.get(i - 7));
            if (i - 15 >= 14) value = add(value, i == 29 ? (sigma0(words.get(i - 15)) ^ SIGMA0_ADJ) : sigma0(words.get(i - 15)));
            words.add(value & MASK);
        }
        words.add((sigma1(words.get(28)) + words.get(23) + sigma0(words.get(15))
            + words.get(14) + SHA256_ADJUSTMENT - ROUND_CONSTANTS[14]) & MASK);
        expandSchedule(words, 31);
        long[] w = new long[words.size()];
        for (int i = 0; i < w.length; i++) w[i] = words.get(i);
        long[] working = sha256Rounds(SHA256_STATE.clone(), w, 14);
        long[] out = new long[8];
        for (int i = 0; i < 8; i++) out[i] = add(working[i], u32(SHA256_INITIAL[i]));
        return out;
    }

    private static byte[] sha256Digest(byte[] data) {
        if (data.length < 7) throw new IllegalArgumentException("token salt too short");
        long length = 57L + data.length;
        byte[] rest = new byte[data.length - 7];
        System.arraycopy(data, 7, rest, 0, rest.length);
        long padLen = ((55 - length) % 64 + 64) % 64;
        byte[] padded = new byte[(int) (rest.length + 1 + padLen)];
        System.arraycopy(rest, 0, padded, 0, rest.length);
        padded[rest.length] = (byte) 0x80;
        byte[] all = new byte[padded.length + 8];
        System.arraycopy(padded, 0, all, 0, padded.length);
        BigInteger bitLen = BigInteger.valueOf(length).multiply(BigInteger.valueOf(8));
        byte[] lenBytes = bitLen.toByteArray();
        // 写入 8 字节大端（bitLen 一定 < 2^64）
        for (int i = 0; i < 8; i++) {
            int idx = lenBytes.length - 1 - i;
            all[padded.length + 7 - i] = idx >= 0 ? lenBytes[idx] : 0;
        }
        long[] state = sha256Init(java.util.Arrays.copyOf(data, 7));
        for (int off = 0; off < all.length; off += 64) {
            java.util.ArrayList<Long> wordList = new java.util.ArrayList<>(64);
            for (int i = 0; i < 64; i += 4) {
                int b = off + i;
                wordList.add(u32(((all[b] & 0xFFL) << 24) | ((all[b + 1] & 0xFFL) << 16)
                    | ((all[b + 2] & 0xFFL) << 8) | (all[b + 3] & 0xFFL)));
            }
            expandSchedule(wordList, 16);
            long[] words = new long[64];
            for (int i = 0; i < 64; i++) words[i] = wordList.get(i);
            long[] working = sha256Rounds(state, words, 0);
            for (int i = 0; i < 8; i++) state[i] = add(working[i], state[i]);
        }
        byte[] out = new byte[32];
        for (int i = 0; i < 8; i++) writeUInt32BE(out, i * 4, state[i]);
        return out;
    }

    private static long[] cs64Digest(byte[] data, byte[] digest) {
        long keyA = u32(readUInt32LE(digest, 0)) | 1L;
        long keyB = u32(readUInt32LE(digest, 4)) | 1L;
        long[] factors = { u32(keyA * CS64_FACTOR), u32(keyB * CS64_FACTOR) };
        java.util.ArrayList<Long> terms = new java.util.ArrayList<>();
        java.util.ArrayList<Long> offsets = new java.util.ArrayList<>();
        for (int i = 0; i < CS64_COEFFICIENTS.length; i++) {
            long coef = CS64_COEFFICIENTS[i][0], off = CS64_COEFFICIENTS[i][1];
            terms.add(u32(coef * factors[i % 2]));
            offsets.add(off);
        }
        byte[] withZero = new byte[data.length + 1];
        System.arraycopy(data, 0, withZero, 1, data.length);
        long[] words = wordsLe4Even(withZero);
        for (int i = 0; i < words.length; i++) {
            long word = u32(words[i]);
            long term = u32(word * (i % 2 == 0 ? keyA : keyB));
            long offset = u32(rol16(word) * (i % 2 == 0 ? 0xEF0569FBL : 0xC31713DBL));
            if (i == 0) {
                term = u32(term + u32(CS64_ADJ0 * factors[0]));
                offset = u32(offset + CS64_ADJ1);
            }
            terms.add(term);
            offsets.add(offset);
        }
        long swapAcc = 0L, swapLast = 0L, state = 0L, acc = 0L;
        for (int i = 0; i < terms.size(); i += 2) {
            long x = terms.get(i), y = terms.get(i + 1);
            long t = rol16(add(offsets.get(i), x));
            long q = u32(t * 0x76F50F34L);
            swapAcc = u32(swapAcc + u32(u32(rol16(q) * 0xC3EFEA97L) + q));
            t = rol16(add(offsets.get(i + 1), y));
            q = u32(t * 0x1881CE3CL);
            swapLast = u32(u32(rol16(q) * 0x35BD1EC9L) + q);
            swapAcc = u32(swapAcc + swapLast);

            state = u32(state * keyA + x);
            state = u32(rol16(state) * 0xCF98B111L);
            state = u32(rol16(state) * 0x87085B9FL);
            state = u32(rol16(state) * 0x12CEB96DL);
            state = u32(rol16(state) * 0x257E1D83L);
            acc = (acc + state) & 0xFFFFFFFFFFFFFFFFL;
            t = u32(state * keyB + y);
            t = u32(rol16(t) * 0xA27416F5L);
            t = u32(rol16(t) * 0xD38396FFL);
            state = u32(rol16(u32(rol16(t) * 0x7C932B89L)) * 0xBFA49F69L);
            acc = u32(acc + state);
        }
        return new long[]{ (swapLast ^ state) & MASK, (swapAcc ^ u32(acc)) & MASK };
    }

    private static void writeUInt32BE(byte[] out, int off, long v) {
        out[off] = (byte) ((v >>> 24) & 0xFF);
        out[off + 1] = (byte) ((v >>> 16) & 0xFF);
        out[off + 2] = (byte) ((v >>> 8) & 0xFF);
        out[off + 3] = (byte) (v & 0xFF);
    }

    private static long readUInt32LE(byte[] b, int off) {
        return (b[off] & 0xFFL) | ((b[off + 1] & 0xFFL) << 8)
            | ((b[off + 2] & 0xFFL) << 16) | ((b[off + 3] & 0xFFL) << 24);
    }

    private static final char[] HEX = "0123456789ABCDEF".toCharArray();
    private static String hex(byte[] b) {
        StringBuilder sb = new StringBuilder(b.length * 2);
        for (byte x : b) { sb.append(HEX[(x >>> 4) & 0xF]); sb.append(HEX[x & 0xF]); }
        return sb.toString();
    }

    /** dataStr -> token */
    public static String tokenHash(String dataStr) {
        byte[] data = dataStr.getBytes(StandardCharsets.US_ASCII);
        byte[] digest = sha256Digest(data);
        long[] cs = cs64Digest(data, digest);
        byte[] csHex = new byte[8];
        writeUInt32LE(csHex, 0, cs[0]);
        writeUInt32LE(csHex, 4, cs[1]);
        return hex(csHex) + "-" + hex(digest);
    }

    private static void writeUInt32LE(byte[] out, int off, long v) {
        out[off] = (byte) (v & 0xFF);
        out[off + 1] = (byte) ((v >>> 8) & 0xFF);
        out[off + 2] = (byte) ((v >>> 16) & 0xFF);
        out[off + 3] = (byte) ((v >>> 24) & 0xFF);
    }

    /** 生成 Sec-MS-GEC token。unixTimestampSec 为 null 时用当前时间。 */
    public static String generateSecMsGec(Long unixTimestampSec) {
        double sec = unixTimestampSec != null ? unixTimestampSec.doubleValue() : System.currentTimeMillis() / 1000.0;
        double ticks = sec + WIN_EPOCH;
        ticks -= ticks % 300.0;
        long tickLong = Math.round(ticks * 10000000.0);
        return tokenHash(Long.toString(tickLong) + TRUSTED_CLIENT_TOKEN);
    }
}
