package com.gathin.tvhome.airplay;

import android.media.MediaCodec;
import android.media.MediaFormat;
import android.os.Build;
import android.util.Log;
import android.view.Surface;

import java.io.DataInputStream;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayDeque;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The screen-mirroring picture: an H.264 stream over TCP, AES-CTR encrypted, decoded by the TV's hardware decoder
 * straight onto AirPlayActivity's surface. Every frame is shown the moment it is decoded (no buffering, no clock):
 * the lowest delay the TV can do.
 */
final class MirrorStream {
    private static final String TAG = AirPlay.TAG;
    private static final int MAX_QUEUED = 400;

    private final ServerSocket server;
    private final Cipher cipher;
    private volatile boolean closed;
    private Socket socket;

    private final Object lock = new Object();
    private byte[] sps, pps;
    private int width = 1920, height = 1080;
    private Surface surface;
    private volatile MediaCodec codec;
    private Thread drain;
    /** Frames that arrived before the screen was ready (fed once it is, so the first keyframe is not lost). */
    private final ArrayDeque<byte[]> queued = new ArrayDeque<>();
    private volatile int[] videoSize;
    private long frames;

    MirrorStream(byte[] streamKey, String connectionId) throws Exception {
        byte[] key = hash("AirPlayStreamKey" + connectionId, streamKey);
        byte[] iv = hash("AirPlayStreamIV" + connectionId, streamKey);
        cipher = Cipher.getInstance("AES/CTR/NoPadding");
        cipher.init(Cipher.DECRYPT_MODE, new SecretKeySpec(key, "AES"), new IvParameterSpec(iv));
        server = new ServerSocket(0);
        Thread t = new Thread(this::receive, "airplay-mirror");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
    }

    private static byte[] hash(String salt, byte[] streamKey) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-512");
        sha.update(salt.getBytes(StandardCharsets.US_ASCII));
        sha.update(streamKey);
        return RtspSession.slice(sha.digest(), 0, 16);
    }

    int port() {
        return server.getLocalPort();
    }

    /** The decoded picture's size, for fitting it on screen; null before the first frame. */
    int[] size() {
        return videoSize;
    }

    // ---- network ----

    private void receive() {
        try {
            socket = server.accept();
            server.close();
            socket.setTcpNoDelay(true);
            socket.setReceiveBufferSize(1 << 20);
            DataInputStream in = new DataInputStream(new java.io.BufferedInputStream(socket.getInputStream(), 1 << 16));
            byte[] header = new byte[128];
            while (!closed) {
                in.readFully(header);
                int size = ByteBuffer.wrap(header, 0, 4).order(java.nio.ByteOrder.LITTLE_ENDIAN).getInt();
                int type = header[4] & 0xff;
                if (size < 0 || size > 8 << 20) break;
                byte[] payload = new byte[size];
                in.readFully(payload);
                if (type == 0) video(payload);
                else if (type == 1) codecConfig(header, payload);
                // other types (heartbeats, reports): nothing to do
            }
        } catch (IOException ignored) {
        } catch (Exception e) {
            Log.w(TAG, "mirror stream failed", e);
        } finally {
            close();
        }
    }

    /** An avcC record: the SPS and PPS the frames that follow need. */
    private void codecConfig(byte[] header, byte[] p) {
        if (p.length < 11) return;
        int spsLen = ((p[6] & 0xff) << 8) | (p[7] & 0xff);
        if (8 + spsLen + 3 > p.length) return;
        int ppsLen = ((p[9 + spsLen] & 0xff) << 8) | (p[10 + spsLen] & 0xff);
        if (11 + spsLen + ppsLen > p.length) return;
        byte[] newSps = withStartCode(p, 8, spsLen);
        byte[] newPps = withStartCode(p, 11 + spsLen, ppsLen);
        ByteBuffer h = ByteBuffer.wrap(header).order(java.nio.ByteOrder.LITTLE_ENDIAN);
        int w = Math.round(h.getFloat(56)), hh = Math.round(h.getFloat(60));
        synchronized (lock) {
            boolean same = java.util.Arrays.equals(newSps, sps) && java.util.Arrays.equals(newPps, pps);
            sps = newSps;
            pps = newPps;
            if (w >= 16 && hh >= 16) {
                width = w;
                height = hh;
            }
            if (!same) {
                // A new stream (start, or the phone turned): restart the decoder with it.
                queued.clear();
                releaseCodec();
                startCodec();
            }
        }
    }

    private static byte[] withStartCode(byte[] p, int from, int n) {
        byte[] out = new byte[n + 4];
        out[3] = 1;
        System.arraycopy(p, from, out, 4, n);
        return out;
    }

    private void video(byte[] payload) {
        byte[] frame = cipher.update(payload);
        if (frame == null) return;
        // AVCC length prefixes to Annex B start codes.
        for (int i = 0; i + 4 <= frame.length; ) {
            int n = ((frame[i] & 0xff) << 24) | ((frame[i + 1] & 0xff) << 16) | ((frame[i + 2] & 0xff) << 8)
                    | (frame[i + 3] & 0xff);
            frame[i] = 0;
            frame[i + 1] = 0;
            frame[i + 2] = 0;
            frame[i + 3] = 1;
            if (n <= 0) break;
            i += 4 + n;
        }
        synchronized (lock) {
            if (sps == null) return;
            if (codec == null) {
                if (queued.size() >= MAX_QUEUED) queued.clear();
                queued.add(frame);
                return;
            }
            feed(frame);
        }
    }

    // ---- decoder ----

    void attach(Surface s) {
        synchronized (lock) {
            if (surface == s && codec != null) return;
            releaseCodec();
            surface = s;
            startCodec();
        }
    }

    void detach() {
        synchronized (lock) {
            releaseCodec();
            surface = null;
        }
    }

    /** Under lock: a decoder for the current SPS/PPS on the current surface, with any frames that waited for it. */
    private void startCodec() {
        if (surface == null || sps == null || closed) return;
        MediaCodec c = null;
        try {
            c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
            try {
                c.configure(format(true), surface, null, 0);
            } catch (Exception vendorKeys) {
                c.release();
                c = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_VIDEO_AVC);
                c.configure(format(false), surface, null, 0);
            }
            c.start();
            codec = c;
            Log.i(TAG, "mirror decoder " + c.getName() + " " + width + "x" + height);
        } catch (Exception e) {
            Log.w(TAG, "no decoder for the mirror stream", e);
            if (c != null) c.release();
            codec = null;
            return;
        }
        MediaCodec running = c;
        drain = new Thread(() -> drain(running), "airplay-render");
        drain.setPriority(Thread.MAX_PRIORITY);
        drain.start();
        while (!queued.isEmpty()) feed(queued.poll());
    }

    private MediaFormat format(boolean lowLatencyKeys) {
        MediaFormat f = MediaFormat.createVideoFormat(MediaFormat.MIMETYPE_VIDEO_AVC, width, height);
        f.setByteBuffer("csd-0", ByteBuffer.wrap(sps));
        f.setByteBuffer("csd-1", ByteBuffer.wrap(pps));
        f.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, 2 << 20);
        f.setInteger(MediaFormat.KEY_PRIORITY, 0);   // real time
        if (lowLatencyKeys) {
            if (Build.VERSION.SDK_INT >= 30) f.setInteger(MediaFormat.KEY_LOW_LATENCY, 1);
            // The same ask in the vendors' own words (MediaTek/MStar, Amlogic, Realtek); ignored where unknown.
            f.setInteger("vdec-lowlatency", 1);
            f.setInteger("vendor.low-latency.enable", 1);
            f.setInteger("vendor.amlogic.lowlatency", 1);
        }
        return f;
    }

    /** Under lock. */
    private void feed(byte[] frame) {
        MediaCodec c = codec;
        if (c == null) return;
        try {
            int i = c.dequeueInputBuffer(100_000);
            if (i < 0) return;   // decoder stuck for 100 ms: drop this frame rather than fall behind
            ByteBuffer b = c.getInputBuffer(i);
            if (b == null || frame.length > b.capacity()) {
                c.queueInputBuffer(i, 0, 0, 0, 0);
                return;
            }
            b.clear();
            b.put(frame);
            c.queueInputBuffer(i, 0, frame.length, (frames++) * 16_666, 0);
        } catch (Exception e) {
            Log.w(TAG, "decoder input failed", e);
        }
    }

    private void drain(MediaCodec c) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        while (true) {
            if (codec != c) return;   // not under lock: feed() holds it while it waits for a free input buffer
            try {
                int i = c.dequeueOutputBuffer(info, 20_000);
                if (i >= 0) {
                    // Behind (the TV was busy for a moment): when newer pictures are already decoded, the older ones
                    // are skipped and only the newest goes on screen, so a delay never stays (Oran, 2026-12-12).
                    int next;
                    while ((next = c.dequeueOutputBuffer(info, 0)) >= 0) {
                        c.releaseOutputBuffer(i, false);
                        i = next;
                    }
                    c.releaseOutputBuffer(i, true);   // on screen now
                    if (next == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) formatChanged(c);
                } else if (i == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    formatChanged(c);
                }
            } catch (IllegalStateException e) {
                return;   // released under us
            } catch (Exception e) {
                return;
            }
        }
    }

    private void formatChanged(MediaCodec c) {
        MediaFormat f = c.getOutputFormat();
        int w = f.getInteger(MediaFormat.KEY_WIDTH), h = f.getInteger(MediaFormat.KEY_HEIGHT);
        if (f.containsKey("crop-right") && f.containsKey("crop-left")) {
            w = f.getInteger("crop-right") - f.getInteger("crop-left") + 1;
            h = f.getInteger("crop-bottom") - f.getInteger("crop-top") + 1;
        }
        videoSize = new int[]{w, h};
        AirPlayActivity.relayout();
    }

    /** Under lock. */
    private void releaseCodec() {
        MediaCodec c = codec;
        codec = null;
        if (c == null) return;
        try {
            c.stop();
        } catch (Exception ignored) {
        }
        try {
            c.release();
        } catch (Exception ignored) {
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        try {
            server.close();
        } catch (IOException ignored) {
        }
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ignored) {
            }
        }
        synchronized (lock) {
            releaseCodec();
            queued.clear();
        }
    }
}
