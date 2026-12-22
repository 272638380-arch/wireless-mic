package com.local.wirelessmic;

import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.graphics.Bitmap;
import android.graphics.Color;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;

/** 无线麦克风：显示二维码，手机扫码后把麦克风声音通过电视播放。 */
public class MainActivity extends Activity {
    private MicService svc;
    private Handler ui;
    private TextView statusText, urlText, udpText, clientText;
    private ImageView qrImage;
    private SeekBar volumeBar, gainBar;
    private TextView gainLabel;
    private Button muteBtn;
    private boolean bound = false;
    private boolean qrShown = false;

    private final ServiceConnection conn = new ServiceConnection() {
        @Override public void onServiceConnected(ComponentName name, IBinder b) {
            svc = ((MicService.LocalBinder) b).getService();
            bound = true;
            clientText.setText("后台服务已常驻，可切到麦动KTV边放伴奏边唱");
            if (!qrShown) { refreshQr(); qrShown = true; }
            ui.removeCallbacks(statusTicker);
            ui.post(statusTicker);
        }
        @Override public void onServiceDisconnected(ComponentName name) {
            bound = false;
            svc = null;
        }
    };

    private final Runnable statusTicker = new Runnable() {
        @Override public void run() {
            if (svc != null) {
                long ms = svc.getPlayer().msSinceLastAudio();
                boolean live = svc.isClientOnline() && ms < 3000;
                statusText.setText(svc.isClientOnline()
                        ? (live ? "● 麦克风已连接 · 正在输入" : "● 手机已连接（待机）")
                        : "○ 等待手机连接…");
                statusText.setTextColor(live ? Color.parseColor("#22c55e")
                        : (svc.isClientOnline() ? Color.parseColor("#fbbf24") : Color.parseColor("#9ca3af")));
                udpText.setText("原生 App 低延迟 UDP：" + svc.getUdpAddress());
                String err = svc.getLastError();
                if (err != null) {
                    clientText.setText("服务错误：" + err);
                    clientText.setTextColor(Color.parseColor("#f87171"));
                }
            }
            ui.postDelayed(this, 1000);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        ui = new Handler(Looper.getMainLooper());
        setContentView(buildUi());

        Intent i = new Intent(this, MicService.class);
        if (Build.VERSION.SDK_INT >= 26) startForegroundService(i);
        else startService(i);
        bindService(i, conn, BIND_AUTO_CREATE);
    }

    private View buildUi() {
        int pad = dp(28);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0e0b1c"));
        root.setGravity(Gravity.CENTER_HORIZONTAL);
        root.setPadding(pad, dp(24), pad, dp(24));

        TextView title = new TextView(this);
        title.setText("🎤 无线麦克风");
        title.setTextSize(28);
        title.setTextColor(Color.WHITE);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("手机扫码连接，把手机当话筒，声音从电视播出");
        sub.setTextSize(14);
        sub.setTextColor(Color.parseColor("#a99fc7"));
        sub.setGravity(Gravity.CENTER);
        sub.setPadding(0, dp(6), 0, dp(18));
        root.addView(sub);

        statusText = new TextView(this);
        statusText.setText("○ 等待手机连接…");
        statusText.setTextSize(16);
        statusText.setTextColor(Color.parseColor("#9ca3af"));
        statusText.setGravity(Gravity.CENTER);
        statusText.setPadding(0, 0, 0, dp(16));
        root.addView(statusText);

        qrImage = new ImageView(this);
        int qrSize = dp(300);
        qrImage.setLayoutParams(new LinearLayout.LayoutParams(qrSize, qrSize));
        qrImage.setBackgroundColor(Color.WHITE);
        qrImage.setPadding(0, 0, 0, 0);
        root.addView(qrImage);

        urlText = new TextView(this);
        urlText.setTextSize(14);
        urlText.setTextColor(Color.parseColor("#d8b4fe"));
        urlText.setGravity(Gravity.CENTER);
        urlText.setPadding(0, dp(10), 0, dp(6));
        root.addView(urlText);

        udpText = new TextView(this);
        udpText.setTextSize(13);
        udpText.setTextColor(Color.parseColor("#93c5fd"));
        udpText.setGravity(Gravity.CENTER);
        udpText.setPadding(0, dp(2), 0, dp(6));
        root.addView(udpText);

        TextView tip = new TextView(this);
        tip.setText("iPhone 首次使用需先安装并信任证书\n（手机页面底部有下载入口和步骤）\n连上后按主页键打开麦动KTV，麦克风不会断开");
        tip.setTextSize(13);
        tip.setTextColor(Color.parseColor("#fbbf24"));
        tip.setGravity(Gravity.CENTER);
        tip.setPadding(0, dp(4), 0, dp(18));
        root.addView(tip);

        TextView volLabel = new TextView(this);
        volLabel.setText("输出音量");
        volLabel.setTextSize(15);
        volLabel.setTextColor(Color.parseColor("#e5e7eb"));
        root.addView(volLabel);

        volumeBar = new SeekBar(this);
        volumeBar.setMax(100);
        volumeBar.setProgress(100);
        volumeBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        volumeBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                if (svc != null) svc.getPlayer().setVolume(p / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(volumeBar);

        gainLabel = new TextView(this);
        gainLabel.setText("话筒增强 1.0×");
        gainLabel.setTextSize(15);
        gainLabel.setTextColor(Color.parseColor("#e5e7eb"));
        root.addView(gainLabel);

        gainBar = new SeekBar(this);
        gainBar.setMax(30); // 1.0x ~ 4.0x，步进 0.1x
        gainBar.setProgress(0);
        gainBar.setLayoutParams(new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        gainBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                float g = 1f + p / 10f;
                gainLabel.setText("话筒增强 " + String.format(java.util.Locale.US, "%.1f", g) + "×");
                if (svc != null) svc.setGain(g);
            }
            @Override public void onStartTrackingTouch(SeekBar s) {}
            @Override public void onStopTrackingTouch(SeekBar s) {}
        });
        root.addView(gainBar);

        muteBtn = new Button(this);
        muteBtn.setText("🔊 静音");
        muteBtn.setAllCaps(false);
        muteBtn.setOnClickListener(v -> {
            if (svc == null) return;
            boolean m = !svc.getPlayer().isMuted();
            svc.getPlayer().setMuted(m);
            muteBtn.setText(m ? "🔇 取消静音" : "🔊 静音");
        });
        root.addView(muteBtn);

        Button stopBtn = new Button(this);
        stopBtn.setText("停止后台麦克风服务");
        stopBtn.setAllCaps(false);
        stopBtn.setOnClickListener(v -> {
            stopService(new Intent(this, MicService.class));
            finish();
        });
        root.addView(stopBtn);

        clientText = new TextView(this);
        clientText.setTextSize(12);
        clientText.setTextColor(Color.parseColor("#6b7280"));
        clientText.setGravity(Gravity.CENTER);
        clientText.setPadding(0, dp(16), 0, 0);
        root.addView(clientText);

        ScrollView sv = new ScrollView(this);
        sv.addView(root);
        return sv;
    }

    private void refreshQr() {
        String url = svc != null ? svc.getUrl()
                : "https://" + MicServer.localIp() + ":" + MicServer.PORT + "/";
        urlText.setText(url);
        try {
            boolean[] qr = QrEncoder.encode(url, 0); // 纠错 L
            int n = (int) Math.sqrt(qr.length);
            int scale = 6;
            int quiet = 4; // QR 标准要求四周至少 4 个模块的静区
            int side = (n + quiet * 2) * scale;
            Bitmap bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888);
            bmp.eraseColor(Color.WHITE);
            for (int y = 0; y < n; y++) {
                for (int x = 0; x < n; x++) {
                    int c = qr[y * n + x] ? Color.BLACK : Color.WHITE;
                    for (int dy = 0; dy < scale; dy++) {
                        for (int dx = 0; dx < scale; dx++) {
                            bmp.setPixel((x + quiet) * scale + dx, (y + quiet) * scale + dy, c);
                        }
                    }
                }
            }
            qrImage.setScaleType(ImageView.ScaleType.FIT_CENTER);
            qrImage.setImageBitmap(bmp);
        } catch (Throwable t) {
            urlText.setText("二维码生成失败：" + t.getMessage());
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacks(statusTicker);
        if (bound) unbindService(conn);
        // 故意不停止 MicService：切到麦动KTV后继续保持手机麦克风连接
        super.onDestroy();
    }
}
