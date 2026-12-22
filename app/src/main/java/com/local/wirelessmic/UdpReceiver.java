package com.local.wirelessmic;

import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.SocketException;

/**
 * 低延迟 UDP 音频接收：直接接收 iPhone 原生 App 发来的 48kHz/16bit/mono PCM 裸包。
 * 无 TLS、无 TCP 握手、无 WebSocket 封帧，收到即写入 AudioTrack，延迟最低。
 * 与 HTTPS/WebSocket 网页模式并存，互不干扰。
 */
public class UdpReceiver {
    private static final String TAG = "WMUdp";
    public static final int PORT = 8444;
    private static final int BUF_SIZE = 4096;

    public interface PacketListener {
        void onPacket(byte[] data, int length);
        void onError(String message);
    }

    private final PacketListener listener;
    private volatile boolean running = false;
    private Thread thread;
    private DatagramSocket socket;

    public UdpReceiver(PacketListener listener) {
        this.listener = listener;
    }

    public synchronized void start() {
        if (running) return;
        running = true;
        thread = new Thread(this::loop, "wm-udp-recv");
        thread.setDaemon(true);
        thread.start();
    }

    public synchronized void stop() {
        running = false;
        if (socket != null) {
            try { socket.close(); } catch (Throwable ignored) {}
            socket = null;
        }
    }

    public boolean isRunning() { return running; }

    private void loop() {
        try {
            socket = new DatagramSocket(PORT);
            socket.setBroadcast(false);
            try { socket.setReceiveBufferSize(256 * 1024); } catch (Throwable ignored) {}
        } catch (SocketException e) {
            running = false;
            listener.onError("UDP 端口绑定失败: " + e.getMessage());
            return;
        }
        Log.i(TAG, "UDP listening on :" + PORT);
        byte[] buf = new byte[BUF_SIZE];
        DatagramPacket pkt = new DatagramPacket(buf, buf.length);
        while (running) {
            try {
                socket.setSoTimeout(1000);
                socket.receive(pkt);
                if (pkt.getLength() > 0) {
                    listener.onPacket(buf, pkt.getLength());
                }
                pkt.setLength(buf.length);
            } catch (java.net.SocketTimeoutException e) {
                // 超时用于检查 running 标志，正常
            } catch (Throwable e) {
                if (running) Log.w(TAG, "udp receive: " + e.getMessage());
            }
        }
        Log.i(TAG, "UDP stopped");
    }
}
