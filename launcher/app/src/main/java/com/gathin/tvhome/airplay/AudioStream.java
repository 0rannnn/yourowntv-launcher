package com.gathin.tvhome.airplay;

import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.media.MediaCodec;
import android.media.MediaFormat;
import android.util.Log;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.nio.ByteBuffer;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * The sound: RTP over UDP, each packet AES-CBC encrypted, AAC-ELD while mirroring (AAC-LC from some apps), decoded and
 * played the moment it arrives. The phone's volume is applied to this stream only: the TV's own volume, and whatever
 * sound system it plays through, are left alone.
 */
final class AudioStream {
    private static final String TAG = AirPlay.TAG;
    private static volatile float lastDb = 0f;

    private final DatagramSocket data, control;
    private final byte[] key, iv;
    private final int ct, spf;
    private volatile boolean closed;
    private MediaCodec codec;
    private AudioTrack track;
    private volatile float db = lastDb;
    private int lastSeq = -1;
    /**
     * At most this much sound waits in the TV's player (120 ms at 44.1 kHz): above it a decoded piece is left out, so
     * the sound catches up instead of drifting further behind the picture over a long session (the phone's clock and
     * the TV's are never exactly the same).
     */
    private static final int MAX_QUEUED_FRAMES = 44100 * 120 / 1000;
    private long framesWritten;
    private volatile boolean restartCount;

    AudioStream(byte[] streamKey, byte[] eiv, int ct, int spf) throws Exception {
        this.key = streamKey;
        this.iv = eiv;
        this.ct = ct;
        this.spf = spf;
        data = new DatagramSocket();
        data.setReceiveBufferSize(1 << 18);
        control = new DatagramSocket();
        Thread t = new Thread(this::receive, "airplay-audio");
        t.setPriority(Thread.MAX_PRIORITY);
        t.start();
        Thread c = new Thread(this::controlLoop, "airplay-audio-control");
        c.setDaemon(true);
        c.start();
    }

    int dataPort() {
        return data.getLocalPort();
    }

    int controlPort() {
        return control.getLocalPort();
    }

    static void rememberVolume(float db) {
        lastDb = db;
    }

    float volumeDb() {
        return db;
    }

    void setVolumeDb(float value) {
        db = value;
        applyVolume();
    }

    private void applyVolume() {
        AudioTrack t = track;
        if (t == null) return;
        float gain = db < -30f ? 0f : (float) Math.pow(10, Math.min(0f, db) / 20.0);
        try {
            t.setVolume(gain);
        } catch (Exception ignored) {
        }
    }

    void flush() {
        AudioTrack t = track;
        if (t == null) return;
        try {
            t.pause();
            t.flush();
            t.play();
        } catch (Exception ignored) {
        }
        restartCount = true;
        lastSeq = -1;
    }

    // ---- network ----

    private void receive() {
        byte[] buf = new byte[2048];
        DatagramPacket packet = new DatagramPacket(buf, buf.length);
        try {
            if (!open()) return;
            Cipher cbc = Cipher.getInstance("AES/CBC/NoPadding");
            SecretKeySpec k = new SecretKeySpec(key, "AES");
            IvParameterSpec v = new IvParameterSpec(iv);
            while (!closed) {
                packet.setLength(buf.length);
                data.receive(packet);
                int n = packet.getLength();
                if (n <= 12) continue;
                int seq = ((buf[2] & 0xff) << 8) | (buf[3] & 0xff);
                if (lastSeq >= 0) {
                    int diff = (short) (seq - lastSeq);
                    if (diff <= 0) continue;   // late or repeated: already past it
                }
                lastSeq = seq;
                int len = n - 12;
                byte[] frame = new byte[len];
                int enc = len / 16 * 16;
                if (enc > 0) {
                    cbc.init(Cipher.DECRYPT_MODE, k, v);
                    cbc.doFinal(buf, 12, enc, frame, 0);
                }
                System.arraycopy(buf, 12 + enc, frame, enc, len - enc);
                feed(frame);
            }
        } catch (Exception e) {
            if (!closed) Log.w(TAG, "audio stream failed", e);
        } finally {
            close();
        }
    }

    /** The control port: sync and resent packets; a resend is never asked for, so nothing here needs an answer. */
    private void controlLoop() {
        byte[] buf = new byte[2048];
        DatagramPacket p = new DatagramPacket(buf, buf.length);
        while (!closed) {
            try {
                p.setLength(buf.length);
                control.receive(p);
            } catch (Exception e) {
                if (closed) return;
            }
        }
    }

    // ---- decoding and playback ----

    private boolean open() {
        MediaFormat f = MediaFormat.createAudioFormat(MediaFormat.MIMETYPE_AUDIO_AAC, 44100, 2);
        if (ct == 8) {
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, 39);   // AAC-ELD
            f.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{(byte) 0xF8, (byte) 0xE8, 0x50, 0x00}));
        } else if (ct == 4) {
            f.setInteger(MediaFormat.KEY_AAC_PROFILE, 2);    // AAC-LC
            f.setByteBuffer("csd-0", ByteBuffer.wrap(new byte[]{0x12, 0x10}));
        } else {
            Log.w(TAG, "audio format ct=" + ct + " is not supported yet");
            return false;
        }
        try {
            codec = MediaCodec.createDecoderByType(MediaFormat.MIMETYPE_AUDIO_AAC);
            codec.configure(f, null, null, 0);
            codec.start();
        } catch (Exception e) {
            Log.w(TAG, "no AAC decoder", e);
            return false;
        }
        int min = AudioTrack.getMinBufferSize(44100, AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                        .build())
                .setAudioFormat(new AudioFormat.Builder()
                        .setSampleRate(44100)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .build())
                .setBufferSizeInBytes(Math.max(min * 2, spf * 4 * 8))
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
                .build();
        applyVolume();
        track.play();
        MediaCodec c = codec;
        Thread out = new Thread(() -> play(c), "airplay-audio-out");
        out.setPriority(Thread.MAX_PRIORITY);
        out.start();
        Log.i(TAG, "audio ct=" + ct + " spf=" + spf + " via " + c.getName());
        return true;
    }

    private void feed(byte[] frame) {
        MediaCodec c = codec;
        if (c == null) return;
        try {
            int i = c.dequeueInputBuffer(20_000);
            if (i < 0) return;
            ByteBuffer b = c.getInputBuffer(i);
            if (b == null || frame.length > b.capacity()) {
                c.queueInputBuffer(i, 0, 0, 0, 0);
                return;
            }
            b.clear();
            b.put(frame);
            c.queueInputBuffer(i, 0, frame.length, 0, 0);
        } catch (Exception e) {
            if (!closed) Log.w(TAG, "audio decoder input failed", e);
        }
    }

    private void play(MediaCodec c) {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        byte[] pcm = new byte[16384];
        while (!closed) {
            try {
                int i = c.dequeueOutputBuffer(info, 20_000);
                if (i < 0) continue;
                ByteBuffer b = c.getOutputBuffer(i);
                int n = info.size;
                if (b != null && n > 0) {
                    if (pcm.length < n) pcm = new byte[n];
                    b.position(info.offset);
                    b.get(pcm, 0, n);
                }
                c.releaseOutputBuffer(i, false);
                AudioTrack t = track;
                if (t != null && n > 0) {
                    if (restartCount) {
                        restartCount = false;
                        framesWritten = 0;
                    }
                    long queued = framesWritten - (t.getPlaybackHeadPosition() & 0xFFFFFFFFL);
                    if (queued > MAX_QUEUED_FRAMES) continue;   // behind: skip this piece and catch up
                    int w = t.write(pcm, 0, n, AudioTrack.WRITE_NON_BLOCKING);
                    if (w > 0) framesWritten += w / 4;
                }
            } catch (Exception e) {
                return;
            }
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        data.close();
        control.close();
        MediaCodec c = codec;
        codec = null;
        if (c != null) {
            try {
                c.stop();
            } catch (Exception ignored) {
            }
            try {
                c.release();
            } catch (Exception ignored) {
            }
        }
        AudioTrack t = track;
        track = null;
        if (t != null) {
            try {
                t.pause();
                t.flush();
                t.release();
            } catch (Exception ignored) {
            }
        }
    }
}
