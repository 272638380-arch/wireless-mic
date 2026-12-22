package com.local.wirelessmic;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.util.Log;

/**
 * 把手机推过来的 PCM 音频流用 AudioTrack 实时播放出来。
 * 48kHz / 单声道 / 16bit PCM，低延迟模式，可选软件增益（软限幅防破音）。
 */
public class AudioPlayer {
    private static final String TAG = "WMAudioPlayer";
    public static final int SAMPLE_RATE = 48000;

    private AudioTrack track;
    private final Object lock = new Object();
    private volatile boolean started = false;
    private volatile float volume = 1.0f;
    private volatile float gain = 1.0f;
    private volatile boolean muted = false;
    private long lastWriteMs = 0;

    /** 初始化并启动 AudioTrack（在收到首个音频包时调用）。 */
    public synchronized void start() {
        if (started) return;
        int sampleRate = SAMPLE_RATE;
        int bufFrames = Math.max(960, sampleRate / 50); // ~20ms 起步，低延迟模式
        int minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        int bufSize = Math.max(minBuf > 0 ? minBuf : 0, bufFrames * 2);
        try {
            AudioFormat fmt = new AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(sampleRate)
                    .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                    .build();
            AudioAttributes attrs = new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                    .build();
            AudioTrack.Builder builder = new AudioTrack.Builder()
                    .setAudioAttributes(attrs)
                    .setAudioFormat(fmt)
                    .setBufferSizeInBytes(bufSize)
                    .setTransferMode(AudioTrack.MODE_STREAM);
            if (Build.VERSION.SDK_INT >= 26) {
                builder.setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY);
            }
            track = builder.build();
            track.setVolume(muted ? 0f : volume);
            track.play();
            started = true;
            Log.i(TAG, "AudioTrack started rate=" + sampleRate + " buf=" + bufSize + " min=" + minBuf);
        } catch (Throwable t) {
            Log.e(TAG, "AudioTrack start failed: " + t.getMessage());
            started = false;
        }
    }

    /** 写入一段 PCM 数据（16bit little-endian mono）。 */
    public void write(byte[] pcm, int offset, int length) {
        if (!started) start();
        synchronized (lock) {
            if (track == null || length <= 0) return;
            byte[] out = pcm;
            if (gain > 1.001f) {
                out = boost(pcm, offset, length);
                offset = 0;
            }
            try {
                int written = track.write(out, offset, length);
                if (written > 0) lastWriteMs = System.currentTimeMillis();
            } catch (Throwable t) {
                Log.w(TAG, "write error: " + t.getMessage());
            }
        }
    }

    /** 软件增益 + tanh 软限幅，避免简单乘大后硬削波。 */
    private byte[] boost(byte[] pcm, int off, int len) {
        byte[] out = new byte[len];
        float g = gain;
        for (int i = 0; i + 1 < len; i += 2) {
            int v = ((pcm[off + i + 1] & 0xff) << 8) | (pcm[off + i] & 0xff);
            if (v > 32767) v -= 65536;
            float s = (float) Math.tanh((v / 32768f) * g);
            int iv = (int) (s < 0 ? s * 0x8000 : s * 0x7fff);
            out[i] = (byte) (iv & 0xff);
            out[i + 1] = (byte) ((iv >> 8) & 0xff);
        }
        return out;
    }

    public void setVolume(float v) {
        volume = Math.max(0f, Math.min(1f, v));
        if (started && track != null) {
            try { track.setVolume(muted ? 0f : volume); } catch (Throwable ignored) {}
        }
    }

    public void setGain(float g) {
        gain = Math.max(1f, Math.min(4f, g));
    }

    public float getGain() { return gain; }

    public void setMuted(boolean m) {
        muted = m;
        if (started && track != null) {
            try { track.setVolume(muted ? 0f : volume); } catch (Throwable ignored) {}
        }
    }

    public boolean isMuted() { return muted; }
    public float getVolume() { return volume; }

    /** 距上次成功写入音频的毫秒数（用于判断手机是否还在推流）。 */
    public long msSinceLastAudio() {
        if (lastWriteMs == 0) return Long.MAX_VALUE;
        return System.currentTimeMillis() - lastWriteMs;
    }

    public synchronized void stop() {
        started = false;
        synchronized (lock) {
            if (track != null) {
                try { track.stop(); } catch (Throwable ignored) {}
                try { track.release(); } catch (Throwable ignored) {}
                track = null;
            }
        }
        lastWriteMs = 0;
        Log.i(TAG, "AudioTrack stopped");
    }
}
