package com.latiao.reader.data.tts;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.URI;
import java.security.SecureRandom;
import java.util.Base64;
import javax.net.ssl.SSLParameters;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.SSLSocketFactory;

/**
 * 极简 WebSocket 客户端（安卓端，javax.net.ssl 手写 RFC6455，无第三方依赖）。
 * 对照桌面端 wsclient.js 实现。用于 Edge TTS：自定义请求头 + 收二进制音频帧。
 */
public final class EdgeWebSocket {

    public interface Callbacks {
        void onText(String text);
        void onBinary(byte[] data);
        void onClose();
    }

    /** 连接结果，可发送文本帧 / 关闭 */
    public static final class Conn {
        private final SSLSocket socket;
        private final OutputStream out;
        private final Callbacks cb;
        private volatile boolean closed = false;
        private Thread pumpThread;
        private byte[] initialBuf = new byte[0];

        Conn(SSLSocket socket, OutputStream out, Callbacks cb) {
            this.socket = socket;
            this.out = out;
            this.cb = cb;
        }

        void setInitialBuf(byte[] b) { this.initialBuf = b; }

        void startPump(InputStream in) {
            pumpThread = new Thread(() -> pump(in), "edge-tts-ws-pump");
            pumpThread.setDaemon(true);
            pumpThread.start();
        }

        public void sendText(String text) throws IOException {
            sendFrame(text.getBytes("UTF-8"), 0x1);
        }

        public synchronized void close() {
            if (closed) return;
            closed = true;
            try { sendFrame(new byte[0], 0x8); } catch (Exception ignored) {}
            try { socket.close(); } catch (Exception ignored) {}
        }

        private synchronized void sendFrame(byte[] payload, int opcode) throws IOException {
            int len = payload.length;
            int headerLen = len < 126 ? 2 : (len < 65536 ? 4 : 10);
            byte[] header = new byte[headerLen];
            header[0] = (byte) (0x80 | opcode); // FIN + opcode
            if (len < 126) {
                header[1] = (byte) len;
            } else if (len < 65536) {
                header[1] = 126;
                header[2] = (byte) ((len >>> 8) & 0xFF);
                header[3] = (byte) (len & 0xFF);
            } else {
                header[1] = 127;
                long v = len & 0xFFFFFFFFFFFFFFFFL;
                for (int i = 0; i < 8; i++) header[2 + i] = (byte) ((v >>> (56 - 8 * i)) & 0xFF);
            }
            // 客户端帧必须 mask
            byte[] mask = new byte[4];
            new SecureRandom().nextBytes(mask);
            header[1] |= (byte) 0x80;
            byte[] masked = new byte[len];
            for (int i = 0; i < len; i++) masked[i] = (byte) (payload[i] ^ mask[i % 4]);
            out.write(header);
            out.write(mask);
            out.write(masked);
            out.flush();
        }

        private void pump(InputStream in) {
            byte[] buf = initialBuf;
            try {
                // 先处理头之后已收到的字节
                if (buf.length > 0) buf = parseFrames(buf);
                while (!closed) {
                    byte[] chunk = new byte[8192];
                    int n = in.read(chunk);
                    if (n < 0) break;
                    buf = concat(buf, chunk, n);
                    buf = parseFrames(buf);
                }
            } catch (Exception ignored) {
            } finally {
                if (!closed) {
                    closed = true;
                    try { cb.onClose(); } catch (Exception ignored2) {}
                }
            }
        }

        /** 解析缓冲区中所有完整帧，返回剩余未解析字节 */
        private byte[] parseFrames(byte[] buf) {
            int pos = 0;
            while (buf.length - pos >= 2) {
                int b0 = buf[pos] & 0xFF, b1 = buf[pos + 1] & 0xFF;
                int opcode = b0 & 0x0F;
                boolean masked = (b1 & 0x80) != 0;
                long len = b1 & 0x7F;
                int off = 2;
                if (len == 126) {
                    if (buf.length - pos < 4) break;
                    len = ((buf[pos + 2] & 0xFFL) << 8) | (buf[pos + 3] & 0xFFL);
                    off = 4;
                } else if (len == 127) {
                    if (buf.length - pos < 10) break;
                    len = 0;
                    for (int i = 0; i < 8; i++) len = (len << 8) | (buf[pos + 2 + i] & 0xFFL);
                    off = 10;
                }
                byte[] mask = null;
                if (masked) {
                    if (buf.length - pos < off + 4) break;
                    mask = new byte[]{(byte)(buf[pos+off]&0xFF),(byte)(buf[pos+off+1]&0xFF),
                        (byte)(buf[pos+off+2]&0xFF),(byte)(buf[pos+off+3]&0xFF)};
                    off += 4;
                }
                if (len > Integer.MAX_VALUE || buf.length - pos < off + len) break; // 等待完整帧
                byte[] payload = new byte[(int) len];
                System.arraycopy(buf, pos + off, payload, 0, (int) len);
                if (mask != null) for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
                pos += off + (int) len;

                if (opcode == 0x8) {
                    try { cb.onClose(); } catch (Exception ignored) {}
                    close();
                    return new byte[0];
                } else if (opcode == 0x9) {
                    try { sendFrame(payload, 0xA); } catch (Exception ignored) {}
                } else if (opcode == 0xA) {
                    // pong, ignore
                } else if (opcode == 0x1 && cb != null) {
                    cb.onText(new String(payload, java.nio.charset.StandardCharsets.UTF_8));
                } else if (opcode == 0x2 && cb != null) {
                    cb.onBinary(payload);
                }
            }
            byte[] rest = new byte[buf.length - pos];
            System.arraycopy(buf, pos, rest, 0, rest.length);
            return rest;
        }
    }

    private static byte[] concat(byte[] a, byte[] b, int bLen) {
        byte[] out = new byte[a.length + bLen];
        System.arraycopy(a, 0, out, 0, a.length);
        System.arraycopy(b, 0, out, a.length, bLen);
        return out;
    }

    /**
     * 连接 wss://host/path。阻塞直到握手完成，随后在后台线程 pump 帧。
     * @param cb 帧回调（可为 null，之后由调用方通过其他途径处理；本实现要求非 null）
     */
    public static Conn connect(String url, java.util.Map<String, String> headers,
                               int timeoutMs, Callbacks cb) throws Exception {
        URI u = new URI(url);
        String host = u.getHost();
        int port = u.getPort() > 0 ? u.getPort() : 443;
        String path = (u.getRawPath() == null || u.getRawPath().isEmpty() ? "/" : u.getRawPath())
            + (u.getRawQuery() == null ? "" : "?" + u.getRawQuery());

        byte[] keyBytes = new byte[16];
        new SecureRandom().nextBytes(keyBytes);
        String key = Base64.getEncoder().encodeToString(keyBytes);

        StringBuilder req = new StringBuilder();
        req.append("GET ").append(path).append(" HTTP/1.1\r\n");
        req.append("Host: ").append(host).append("\r\n");
        req.append("Upgrade: websocket\r\n");
        req.append("Connection: Upgrade\r\n");
        req.append("Sec-WebSocket-Key: ").append(key).append("\r\n");
        req.append("Sec-WebSocket-Version: 13\r\n");
        if (headers != null) for (java.util.Map.Entry<String, String> e : headers.entrySet()) {
            req.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        }
        req.append("\r\n");

        SSLSocketFactory factory = (SSLSocketFactory) SSLSocketFactory.getDefault();
        SSLSocket socket = (SSLSocket) factory.createSocket();
        SSLParameters params = socket.getSSLParameters();
        params.setServerNames(java.util.Collections.singletonList(new javax.net.ssl.SNIHostName(host)));
        socket.setSSLParameters(params);
        socket.connect(new InetSocketAddress(host, port), timeoutMs);
        socket.setSoTimeout(timeoutMs);
        socket.startHandshake();

        OutputStream out = socket.getOutputStream();
        out.write(req.toString().getBytes("ISO-8859-1"));
        out.flush();

        InputStream in = socket.getInputStream();
        // 批量读 HTTP 响应头直到 \r\n\r\n，保留头之后的帧字节交给 pump
        ByteArrayOutputStream headBuf = new ByteArrayOutputStream();
        int headerEnd = -1;
        while (headerEnd < 0) {
            byte[] chunk = new byte[4096];
            int n = in.read(chunk);
            if (n < 0) throw new IOException("handshake EOF");
            headBuf.write(chunk, 0, n);
            byte[] all = headBuf.toByteArray();
            for (int i = 3; i < all.length; i++) {
                if (all[i-3]=='\r' && all[i-2]=='\n' && all[i-1]=='\r' && all[i]=='\n') {
                    headerEnd = i + 1;
                    break;
                }
            }
        }
        byte[] all = headBuf.toByteArray();
        String head = new String(all, 0, headerEnd, "ISO-8859-1");
        String firstLine = head.split("\r\n")[0];
        if (!firstLine.contains(" 101 ")) {
            socket.close();
            throw new IOException("WS handshake failed: " + firstLine);
        }
        byte[] leftover = new byte[all.length - headerEnd];
        if (leftover.length > 0) System.arraycopy(all, headerEnd, leftover, 0, leftover.length);
        Conn conn = new Conn(socket, out, cb);
        conn.setInitialBuf(leftover);
        conn.startPump(in);
        return conn;
    }
}
