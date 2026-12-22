package com.local.wirelessmic;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.os.Binder;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;

/**
 * 前台服务：让 HTTPS/WebSocket 麦克风服务和 AudioTrack 在切到麦动KTV后继续运行。
 * Android TV 会回收后台 Activity，前台服务带常驻通知，不会被系统杀掉。
 */
public class MicService extends Service {
    private static final String TAG = "WMMicService";
    private static final int NOTIF_ID = 20261220;
    private static final String CHANNEL_ID = "wireless_mic_running";

    private final LocalBinder binder = new LocalBinder();
    private AudioPlayer player;
    private MicServer server;
    private UdpReceiver udp;
    private volatile boolean clientOnline = false;
    private volatile long lastUdpMs = 0;
    private volatile String lastError = null;

    public class LocalBinder extends Binder {
        public MicService getService() { return MicService.this; }
    }

    @Override
    public void onCreate() {
        super.onCreate();
        player = new AudioPlayer();
        server = new MicServer(this, player, new MicServer.StateListener() {
            @Override public void onClientConnected(String remote) {
                clientOnline = true;
                player.start();
                updateNotification();
            }
            @Override public void onClientDisconnected(String remote) {
                clientOnline = false;
                updateNotification();
            }
            @Override public void onError(String message) {
                lastError = message;
                Log.e(TAG, "server error: " + message);
                updateNotification();
            }
        });
        udp = new UdpReceiver(new UdpReceiver.PacketListener() {
            @Override public void onPacket(byte[] data, int length) {
                boolean wasOnline = isClientOnline();
                player.start();
                player.write(data, 0, length);
                lastUdpMs = System.currentTimeMillis();
                if (!wasOnline) updateNotification();
            }
            @Override public void onError(String message) {
                lastError = message;
                Log.e(TAG, "udp error: " + message);
                updateNotification();
            }
        });
        createChannel();
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(NOTIF_ID, buildNotification());
        if (!server.isRunning()) server.start();
        if (!udp.isRunning()) udp.start();
        return START_STICKY;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return binder;
    }

    @Override
    public void onDestroy() {
        Log.i(TAG, "service destroyed");
        if (server != null) server.stop();
        if (udp != null) udp.stop();
        if (player != null) player.stop();
        super.onDestroy();
    }

    public AudioPlayer getPlayer() { return player; }
    public void setGain(float g) { if (player != null) player.setGain(g); }
    public float getGain() { return player != null ? player.getGain() : 1f; }
    public boolean isRunning() { return server != null && server.isRunning(); }
    public boolean isClientOnline() {
        return clientOnline || (System.currentTimeMillis() - lastUdpMs < 3000);
    }
    public String getLastError() { return lastError; }
    public String getUrl() { return "https://" + MicServer.localIp() + ":" + MicServer.PORT + "/"; }
    public String getUdpAddress() { return MicServer.localIp() + ":" + UdpReceiver.PORT; }

    private void createChannel() {
        if (Build.VERSION.SDK_INT < 26) return;
        NotificationChannel ch = new NotificationChannel(
                CHANNEL_ID, "无线麦克风后台服务", NotificationManager.IMPORTANCE_LOW);
        ch.setDescription("切到麦动KTV时保持手机麦克风连接");
        NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
        if (nm != null) nm.createNotificationChannel(ch);
    }

    private Notification buildNotification() {
        Intent open = new Intent(this, MainActivity.class);
        open.setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
        int flags = PendingIntent.FLAG_UPDATE_CURRENT;
        if (Build.VERSION.SDK_INT >= 23) flags |= PendingIntent.FLAG_IMMUTABLE;
        PendingIntent pi = PendingIntent.getActivity(this, 0, open, flags);

        String text = clientOnline
                ? "手机已连接 · 可切到麦动KTV唱歌"
                : "等待手机扫码连接（点此返回）";
        Notification.Builder b;
        if (Build.VERSION.SDK_INT >= 26) {
            b = new Notification.Builder(this, CHANNEL_ID);
        } else {
            b = new Notification.Builder(this);
        }
        b.setSmallIcon(android.R.drawable.ic_btn_speak_now)
         .setContentTitle("🎤 无线麦克风运行中")
         .setContentText(text)
         .setOngoing(true)
         .setCategory(Notification.CATEGORY_SERVICE)
         .setContentIntent(pi);
        if (Build.VERSION.SDK_INT >= 31) {
            b.setForegroundServiceBehavior(Notification.FOREGROUND_SERVICE_IMMEDIATE);
        }
        return b.build();
    }

    private void updateNotification() {
        try {
            NotificationManager nm = (NotificationManager) getSystemService(Context.NOTIFICATION_SERVICE);
            if (nm != null) nm.notify(NOTIF_ID, buildNotification());
        } catch (Throwable t) {
            Log.w(TAG, "updateNotification: " + t.getMessage());
        }
    }
}
