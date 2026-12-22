package com.local.wirelessmic;

import android.content.Context;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.NetworkInterface;
import java.net.Socket;
import java.net.SocketException;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.Enumeration;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLServerSocket;
import javax.net.ssl.SSLSocket;

/**
 * 局域网 HTTPS 服务器 + WebSocket 音频接收端。
 * 手机浏览器（需已信任内置证书）打开 https://<电视IP>:8443/ 采集麦克风，
 * 通过 WebSocket 把 16kHz/16bit/mono PCM 推过来，本类写入 AudioPlayer 播放。
 */
public class MicServer {
    private static final String TAG = "WMMicServer";
    public static final int PORT = 8443;
    private static final char[] STORE_PASS = "wmmic2026".toCharArray();

    public interface StateListener {
        void onClientConnected(String remote);
        void onClientDisconnected(String remote);
        void onError(String message);
    }

    private final Context context;
    private final AudioPlayer player;
    private final StateListener listener;
    private final ExecutorService pool = Executors.newCachedThreadPool();
    private final List<Socket> clients = new CopyOnWriteArrayList<>();

    private volatile boolean running = false;
    private SSLServerSocket serverSocket;
    private Thread acceptThread;

    public MicServer(Context context, AudioPlayer player, StateListener listener) {
        this.context = context;
        this.player = player;
        this.listener = listener;
    }

    public boolean isRunning() { return running; }

    /** 取本机局域网 IPv4（优先 192.168.x 的有线/无线地址）。 */
    public static String localIp() {
        List<String> candidates = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> ifaces = NetworkInterface.getNetworkInterfaces();
            while (ifaces != null && ifaces.hasMoreElements()) {
                NetworkInterface ni = ifaces.nextElement();
                if (!ni.isUp() || ni.isLoopback() || ni.isVirtual()) continue;
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    String ip = a.getHostAddress();
                    if (a instanceof java.net.Inet4Address && !ip.startsWith("127.") && !ip.startsWith("169.254")) {
                        candidates.add(ip);
                    }
                }
            }
        } catch (SocketException e) {
            Log.w(TAG, "enum ifaces: " + e.getMessage());
        }
        // 优先 192.168.0.x（当前电视网段）
        for (String ip : candidates) if (ip.startsWith("192.168.0.")) return ip;
        for (String ip : candidates) if (ip.startsWith("192.168.")) return ip;
        for (String ip : candidates) if (ip.startsWith("10.")) return ip;
        return candidates.isEmpty() ? "0.0.0.0" : candidates.get(0);
    }

    public void start() {
        if (running) return;
        try {
            SSLContext ssl = createSslContext();
            serverSocket = (SSLServerSocket) ssl.getServerSocketFactory().createServerSocket(PORT);
            // 只用 TLS 1.2（兼容老 WebView/浏览器，也满足 iOS ATS）
            serverSocket.setEnabledProtocols(new String[]{"TLSv1.2"});
            String[] suites = serverSocket.getEnabledCipherSuites();
            List<String> ok = new ArrayList<>();
            for (String s : suites) {
                if (s.contains("_AES_") && (s.contains("GCM") || s.contains("CBC")) && !s.contains("NULL")) {
                    ok.add(s);
                }
            }
            if (!ok.isEmpty()) serverSocket.setEnabledCipherSuites(ok.toArray(new String[0]));
            running = true;
            acceptThread = new Thread(this::acceptLoop, "wm-accept");
            acceptThread.start();
            Log.i(TAG, "HTTPS server listening on " + PORT + " ip=" + localIp());
        } catch (Throwable t) {
            running = false;
            Log.e(TAG, "start failed: " + t.getMessage(), t);
            if (listener != null) listener.onError("服务启动失败: " + t.getMessage());
        }
    }

    private SSLContext createSslContext() throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        InputStream in = context.getResources().openRawResource(R.raw.mic_keystore);
        try {
            ks.load(in, STORE_PASS);
        } finally {
            in.close();
        }
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, STORE_PASS);
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(kmf.getKeyManagers(), null, null);
        return ssl;
    }

    private void acceptLoop() {
        while (running) {
            try {
                Socket client = serverSocket.accept();
                try { client.setTcpNoDelay(true); } catch (Throwable ignored) {}
                clients.add(client);
                pool.execute(() -> handleClient(client));
            } catch (IOException e) {
                if (running) Log.w(TAG, "accept: " + e.getMessage());
            }
        }
    }

    private void handleClient(Socket socket) {
        String remote = socket.getRemoteSocketAddress() != null
                ? socket.getRemoteSocketAddress().toString() : "unknown";
        boolean ws = false;
        try {
            socket.setSoTimeout(15000);
            InputStream in = socket.getInputStream();
            OutputStream out = socket.getOutputStream();

            // 读请求行 + 头
            String requestLine = readLine(in);
            if (requestLine == null) return;
            String[] parts = requestLine.split(" ");
            if (parts.length < 2) return;
            String method = parts[0].toUpperCase(Locale.US);
            String path = parts[1];
            String upgrade = null, wsKey = null, contentLengthStr = null;
            String line;
            while ((line = readLine(in)) != null && !line.isEmpty()) {
                int c = line.indexOf(':');
                if (c < 0) continue;
                String k = line.substring(0, c).trim().toLowerCase(Locale.US);
                String v = line.substring(c + 1).trim();
                if (k.equals("upgrade")) upgrade = v;
                else if (k.equals("sec-websocket-key")) wsKey = v;
                else if (k.equals("content-length")) contentLengthStr = v;
            }

            if ("websocket".equalsIgnoreCase(upgrade) && wsKey != null) {
                ws = true;
                socket.setSoTimeout(0); // 唱歌间歇不要因为 15 秒无数据而断开
                doWebSocketHandshake(out, wsKey);
                if (listener != null) listener.onClientConnected(remote);
                websocketLoop(socket, in, out, remote);
                return;
            }

            int len = 0;
            try { len = contentLengthStr != null ? Integer.parseInt(contentLengthStr) : 0; } catch (Exception ignored) {}
            if (len > 0) skipFully(in, len);

            if (path.equals("/") || path.startsWith("/index")) {
                serveAsset(out, "mobile/index.html", "text/html; charset=utf-8");
            } else if (path.equals("/app.js")) {
                serveAsset(out, "mobile/app.js", "application/javascript; charset=utf-8");
            } else if (path.equals("/worklet.js")) {
                serveAsset(out, "mobile/worklet.js", "application/javascript; charset=utf-8");
            } else if (path.equals("/app.css")) {
                serveAsset(out, "mobile/app.css", "text/css; charset=utf-8");
            } else if (path.equals("/rootCA.pem") || path.equals("/cert")) {
                serveAsset(out, "mobile/rootCA.pem", "application/x-pem-file");
            } else if (path.startsWith("/api/state")) {
                String json = "{\"ok\":true,\"ip\":\"" + localIp() + "\",\"port\":" + PORT
                        + ",\"sampleRate\":" + AudioPlayer.SAMPLE_RATE + "}";
                writeHttp(out, 200, "application/json; charset=utf-8", json.getBytes("UTF-8"));
            } else {
                writeHttp(out, 404, "text/plain; charset=utf-8", "Not found".getBytes("UTF-8"));
            }
        } catch (Throwable t) {
            Log.w(TAG, "client " + remote + ": " + t.getMessage());
        } finally {
            clients.remove(socket);
            try { socket.close(); } catch (Throwable ignored) {}
            if (ws && listener != null) listener.onClientDisconnected(remote);
        }
    }

    private void websocketLoop(Socket socket, InputStream in, OutputStream out, String remote) throws IOException {
        byte[] header = new byte[2];
        ByteArrayOutputStream frameBuf = new ByteArrayOutputStream();
        while (running && !socket.isClosed()) {
            int b0 = in.read();
            if (b0 < 0) break;
            int b1 = in.read();
            if (b1 < 0) break;
            boolean fin = (b0 & 0x80) != 0;
            int opcode = b0 & 0x0f;
            boolean masked = (b1 & 0x80) != 0;
            long payloadLen = b1 & 0x7f;
            if (payloadLen == 126) {
                payloadLen = ((in.read() & 0xff) << 8) | (in.read() & 0xff);
            } else if (payloadLen == 127) {
                payloadLen = 0;
                for (int i = 0; i < 8; i++) payloadLen = (payloadLen << 8) | (in.read() & 0xff);
            }
            byte[] mask = new byte[4];
            if (masked) {
                for (int i = 0; i < 4; i++) mask[i] = (byte) in.read();
            }
            if (payloadLen < 0 || payloadLen > 1_000_000) {
                Log.w(TAG, "bad ws payload len " + payloadLen + " from " + remote);
                break;
            }
            byte[] payload = new byte[(int) payloadLen];
            readFully(in, payload);
            if (masked) {
                for (int i = 0; i < payload.length; i++) payload[i] ^= mask[i % 4];
            }
            if (opcode == 0x8) { // close
                break;
            } else if (opcode == 0x9) { // ping -> pong
                sendWsFrame(out, 0xA, payload);
            } else if (opcode == 0x2 || opcode == 0x0) { // binary / continuation
                frameBuf.write(payload);
                if (fin) {
                    byte[] pcm = frameBuf.toByteArray();
                    frameBuf.reset();
                    if (pcm.length > 0) player.write(pcm, 0, pcm.length);
                }
            } else if (opcode == 0x1) { // text (control)
                String msg = new String(payload, "UTF-8");
                Log.d(TAG, "ws text: " + msg);
            }
        }
        Log.i(TAG, "ws closed " + remote);
    }

    private void sendWsFrame(OutputStream out, int opcode, byte[] payload) throws IOException {
        out.write(0x80 | opcode);
        int len = payload.length;
        if (len < 126) out.write(len);
        else if (len < 65536) { out.write(126); out.write((len >>> 8) & 0xff); out.write(len & 0xff); }
        else { out.write(127); for (int i = 7; i >= 0; i--) out.write((len >>> (i * 8)) & 0xff); }
        out.write(payload);
        out.flush();
    }

    private void doWebSocketHandshake(OutputStream out, String key) throws IOException {
        String accept = wsAccept(key);
        String resp = "HTTP/1.1 101 Switching Protocols\r\n"
                + "Upgrade: websocket\r\n"
                + "Connection: Upgrade\r\n"
                + "Sec-WebSocket-Accept: " + accept + "\r\n\r\n";
        out.write(resp.getBytes("UTF-8"));
        out.flush();
    }

    private static String wsAccept(String key) {
        try {
            String concat = key.trim() + "258EAFA5-E914-47DA-95CA-C5AB0DC85B11";
            java.security.MessageDigest md = java.security.MessageDigest.getInstance("SHA-1");
            byte[] hash = md.digest(concat.getBytes("UTF-8"));
            return android.util.Base64.encodeToString(hash, android.util.Base64.NO_WRAP);
        } catch (Exception e) {
            return "";
        }
    }

    private void serveAsset(OutputStream out, String name, String type) {
        InputStream in = null;
        try {
            in = context.getAssets().open(name);
            ByteArrayOutputStream bos = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) bos.write(buf, 0, n);
            writeHttp(out, 200, type, bos.toByteArray());
        } catch (Exception e) {
            try { writeHttp(out, 404, "text/plain", "missing".getBytes()); } catch (Throwable ignored) {}
        } finally {
            if (in != null) try { in.close(); } catch (Throwable ignored) {}
        }
    }

    private void writeHttp(OutputStream out, int status, String type, byte[] body) throws IOException {
        String reason = status == 200 ? "OK" : "Not Found";
        String head = "HTTP/1.1 " + status + " " + reason + "\r\n"
                + "Content-Type: " + type + "\r\n"
                + "Content-Length: " + body.length + "\r\n"
                + "Cache-Control: no-store\r\n"
                + "Access-Control-Allow-Origin: *\r\n"
                + "Connection: close\r\n\r\n";
        out.write(head.getBytes("UTF-8"));
        out.write(body);
        out.flush();
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bos = new ByteArrayOutputStream();
        while (bos.size() < 8192) {
            int b = in.read();
            if (b < 0) return bos.size() == 0 ? null : bos.toString("UTF-8");
            if (b == '\n') break;
            if (b != '\r') bos.write(b);
        }
        return bos.toString("UTF-8");
    }

    private static void readFully(InputStream in, byte[] buf) throws IOException {
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new IOException("eof");
            off += n;
        }
    }

    private static void skipFully(InputStream in, long n) throws IOException {
        byte[] buf = new byte[8192];
        while (n > 0) {
            int r = (int) Math.min(buf.length, n);
            int got = in.read(buf, 0, r);
            if (got < 0) break;
            n -= got;
        }
    }

    public void stop() {
        running = false;
        try { if (serverSocket != null) serverSocket.close(); } catch (Throwable ignored) {}
        for (Socket s : clients) { try { s.close(); } catch (Throwable ignored) {} }
        clients.clear();
        pool.shutdownNow();
        Log.i(TAG, "server stopped");
    }
}
