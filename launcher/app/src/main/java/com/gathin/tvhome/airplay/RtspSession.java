package com.gathin.tvhome.airplay;

import android.util.Log;

import java.io.BufferedInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import javax.crypto.Cipher;
import javax.crypto.spec.IvParameterSpec;
import javax.crypto.spec.SecretKeySpec;

/**
 * One connection from a phone: AirPlay's RTSP conversation (pairing, FairPlay, SETUP of the mirror and sound streams,
 * volume, TEARDOWN). Legacy pairing as RPiPlay and UxPlay speak it.
 */
final class RtspSession implements Runnable {
    private static final String TAG = AirPlay.TAG;

    private final AirPlay airplay;
    private final Identity id;
    private final Socket socket;
    private volatile boolean closed;

    private byte[] ecdhSecret;
    private byte[] keyMessage;
    private byte[] aesKey, aesIv;
    private String peerName;
    private TimingClient timing;
    private MirrorStream mirror;
    private AudioStream audio;

    RtspSession(AirPlay airplay, Identity id, Socket socket) {
        this.airplay = airplay;
        this.id = id;
        this.socket = socket;
    }

    boolean mirroring() {
        return mirror != null;
    }

    boolean playingAudio() {
        return audio != null && mirror == null;
    }

    @Override
    public void run() {
        try {
            InputStream in = new BufferedInputStream(socket.getInputStream());
            OutputStream out = socket.getOutputStream();
            while (!closed) {
                Request r = Request.read(in);
                if (r == null) break;
                byte[] reply = handle(r);
                out.write(reply);
                out.flush();
            }
        } catch (IOException ignored) {
        } catch (Exception e) {
            Log.w(TAG, "session failed", e);
        } finally {
            close();
        }
    }

    void close() {
        if (closed) return;
        closed = true;
        stopMirror();
        stopAudio();
        if (timing != null) timing.close();
        timing = null;
        try {
            socket.close();
        } catch (IOException ignored) {
        }
        airplay.sessionEnded(this);
    }

    private void stopMirror() {
        MirrorStream m = mirror;
        mirror = null;
        if (m != null) {
            m.close();
            airplay.mirrorEnded(m);
        }
    }

    private void stopAudio() {
        AudioStream a = audio;
        audio = null;
        if (a != null) a.close();
    }

    // ---- requests ----

    private static final class Request {
        String method, url, protocol;
        final Map<String, String> headers = new HashMap<>();
        byte[] body = new byte[0];

        String header(String name) {
            return headers.get(name.toLowerCase(Locale.ROOT));
        }

        static Request read(InputStream in) throws IOException {
            String line = readLine(in);
            while (line != null && line.isEmpty()) line = readLine(in);
            if (line == null) return null;
            String[] parts = line.split(" ");
            if (parts.length < 3) return null;
            Request r = new Request();
            r.method = parts[0];
            r.url = parts[1];
            r.protocol = parts[2];
            for (String h; (h = readLine(in)) != null && !h.isEmpty(); ) {
                int c = h.indexOf(':');
                if (c > 0) r.headers.put(h.substring(0, c).trim().toLowerCase(Locale.ROOT), h.substring(c + 1).trim());
            }
            String len = r.header("Content-Length");
            if (len != null) {
                int n = Integer.parseInt(len);
                if (n < 0 || n > 4 << 20) throw new IOException("body too large");
                r.body = new byte[n];
                for (int got = 0; got < n; ) {
                    int k = in.read(r.body, got, n - got);
                    if (k < 0) throw new IOException("closed");
                    got += k;
                }
            }
            return r;
        }

        private static String readLine(InputStream in) throws IOException {
            ByteArrayOutputStream b = new ByteArrayOutputStream();
            for (int c; ; ) {
                c = in.read();
                if (c < 0) return b.size() > 0 ? b.toString("UTF-8") : null;
                if (c == '\n') break;
                if (c != '\r') b.write(c);
                if (b.size() > 8192) throw new IOException("line too long");
            }
            return b.toString("UTF-8");
        }
    }

    private static final class Response {
        final Map<String, String> headers = new LinkedHashMap<>();
        byte[] body;
        int status = 200;
    }

    private byte[] handle(Request r) throws Exception {
        Response res = new Response();
        String m = r.method, u = r.url;
        if ("GET".equals(m) && u.startsWith("/info")) info(r, res);
        else if ("POST".equals(m) && "/pair-setup".equals(u)) pairSetup(r, res);
        else if ("POST".equals(m) && "/pair-verify".equals(u)) pairVerify(r, res);
        else if ("POST".equals(m) && "/fp-setup".equals(u)) fpSetup(r, res);
        else if ("OPTIONS".equals(m))
            res.headers.put("Public", "SETUP, RECORD, PAUSE, FLUSH, TEARDOWN, OPTIONS, GET_PARAMETER, SET_PARAMETER");
        else if ("SETUP".equals(m)) setup(r, res);
        else if ("GET_PARAMETER".equals(m)) getParameter(r, res);
        else if ("SET_PARAMETER".equals(m)) setParameter(r);
        else if ("RECORD".equals(m)) {
            res.headers.put("Audio-Latency", "11025");
            res.headers.put("Audio-Jack-Status", "connected; type=analog");
        } else if ("FLUSH".equals(m)) {
            if (audio != null) audio.flush();
        } else if ("TEARDOWN".equals(m)) teardown(r);
        // POST /feedback, /audioMode and anything else: a plain 200 keeps the phone happy.

        StringBuilder head = new StringBuilder();
        head.append(r.protocol).append(' ').append(res.status).append(res.status == 200 ? " OK" : " Error").append("\r\n");
        String cseq = r.header("CSeq");
        if (cseq != null) head.append("CSeq: ").append(cseq).append("\r\n");
        head.append("Server: AirTunes/220.68\r\n");
        for (Map.Entry<String, String> e : res.headers.entrySet())
            head.append(e.getKey()).append(": ").append(e.getValue()).append("\r\n");
        int n = res.body == null ? 0 : res.body.length;
        head.append("Content-Length: ").append(n).append("\r\n\r\n");
        byte[] h = head.toString().getBytes(StandardCharsets.UTF_8);
        byte[] all = new byte[h.length + n];
        System.arraycopy(h, 0, all, 0, h.length);
        if (n > 0) System.arraycopy(res.body, 0, all, h.length, n);
        return all;
    }

    // ---- /info ----

    @SuppressWarnings("unchecked")
    private void info(Request r, Response res) {
        Map<String, Object> d = new LinkedHashMap<>();
        Object q = Plist.parse(r.body);
        if (q instanceof Map && ((Map<String, Object>) q).get("qualifier") instanceof List) {
            // The first probe asks only for the TXT record.
            for (Object item : (List<Object>) ((Map<String, Object>) q).get("qualifier")) {
                if ("txtAirPlay".equals(item)) d.put("txtAirPlay", Bonjour.txtBytes(Bonjour.airplayTxt(id)));
                if ("txtRAOP".equals(item)) d.put("txtRAOP", Bonjour.txtBytes(Bonjour.raopTxt(id)));
            }
        } else {
            d.put("txtAirPlay", Bonjour.txtBytes(Bonjour.airplayTxt(id)));
            d.put("features", (0x1EL << 32) | 0x5A7FFFF7L);
            d.put("name", id.name);
            List<Object> formats = new ArrayList<>();
            for (long type : new long[]{100, 101}) {
                Map<String, Object> f = new LinkedHashMap<>();
                f.put("type", type);
                f.put("audioInputFormats", 67108860L);
                f.put("audioOutputFormats", 67108860L);
                formats.add(f);
            }
            d.put("audioFormats", formats);
            d.put("pi", "2e388006-13ba-4041-9a67-25dd4a43d536");
            d.put("vv", 2L);
            d.put("statusFlags", 68L);
            d.put("keepAliveLowPower", true);
            d.put("sourceVersion", "220.68");
            d.put("pk", id.publicKey);
            d.put("keepAliveSendStatsAsBody", true);
            d.put("deviceID", id.deviceId());
            List<Object> latencies = new ArrayList<>();
            for (long type : new long[]{100, 101}) {
                Map<String, Object> l = new LinkedHashMap<>();
                l.put("outputLatencyMicros", 0L);
                l.put("type", type);
                l.put("audioType", "default");
                l.put("inputLatencyMicros", 0L);
                latencies.add(l);
            }
            d.put("audioLatencies", latencies);
            d.put("model", "AppleTV3,2");
            d.put("macAddress", id.deviceId());
            int[] screen = Screen.size();
            Map<String, Object> display = new LinkedHashMap<>();
            display.put("uuid", "e0ff8a27-6738-3d56-8a16-cc53aacee925");
            display.put("widthPhysical", 0L);
            display.put("heightPhysical", 0L);
            display.put("width", (long) screen[0]);
            display.put("height", (long) screen[1]);
            display.put("widthPixels", (long) screen[0]);
            display.put("heightPixels", (long) screen[1]);
            display.put("rotation", false);
            display.put("refreshRate", 1.0 / screen[2]);
            display.put("overscanned", false);
            display.put("features", 14L);
            List<Object> displays = new ArrayList<>();
            displays.add(display);
            d.put("displays", displays);
        }
        res.body = Plist.write(d);
        res.headers.put("Content-Type", "application/x-apple-binary-plist");
    }

    // ---- pairing (legacy: Ed25519 identity, X25519 key agreement) ----

    private void pairSetup(Request r, Response res) {
        if (r.body.length != 32) {
            res.status = 400;
            return;
        }
        res.body = id.publicKey.clone();
        res.headers.put("Content-Type", "application/octet-stream");
    }

    private void pairVerify(Request r, Response res) throws Exception {
        byte[] b = r.body;
        if (b.length < 4) {
            res.status = 400;
            return;
        }
        res.headers.put("Content-Type", "application/octet-stream");
        if (b[0] == 1 && b.length == 68) {
            byte[] theirs = slice(b, 4, 32);
            byte[] ours = Nacl.random(32);
            byte[] ourPublic = Nacl.scalarMultBase(ours);
            ecdhSecret = Nacl.scalarMult(ours, theirs);
            byte[] msg = new byte[64];
            System.arraycopy(ourPublic, 0, msg, 0, 32);
            System.arraycopy(theirs, 0, msg, 32, 32);
            byte[] sig = Nacl.sign(msg, id.seed, id.publicKey);
            Cipher ctr = Cipher.getInstance("AES/CTR/NoPadding");
            ctr.init(Cipher.ENCRYPT_MODE, new SecretKeySpec(sha512Prefix("Pair-Verify-AES-Key", ecdhSecret), "AES"),
                    new IvParameterSpec(sha512Prefix("Pair-Verify-AES-IV", ecdhSecret)));
            byte[] enc = ctr.doFinal(sig);
            byte[] out = new byte[96];
            System.arraycopy(ourPublic, 0, out, 0, 32);
            System.arraycopy(enc, 0, out, 32, 64);
            res.body = out;
        }
        // b[0] == 0: the phone's own signature; nothing to send back.
    }

    private static byte[] sha512Prefix(String salt, byte[] secret) throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-512");
        sha.update(salt.getBytes(StandardCharsets.US_ASCII));
        sha.update(secret);
        return slice(sha.digest(), 0, 16);
    }

    private void fpSetup(Request r, Response res) {
        res.headers.put("Content-Type", "application/octet-stream");
        if (r.body.length == 16) {
            res.body = FairPlay.setup(r.body);
            if (res.body == null) res.status = 400;
        } else if (r.body.length == 164) {
            keyMessage = r.body.clone();
            res.body = FairPlay.handshake(r.body);
        } else {
            res.status = 400;
        }
    }

    // ---- SETUP ----

    @SuppressWarnings("unchecked")
    private void setup(Request r, Response res) throws Exception {
        Object parsed = Plist.parse(r.body);
        Map<String, Object> req = parsed instanceof Map ? (Map<String, Object>) parsed : new HashMap<>();
        Map<String, Object> reply = new LinkedHashMap<>();

        if (req.get("ekey") instanceof byte[] && req.get("eiv") instanceof byte[]) {
            byte[] ekey = (byte[]) req.get("ekey");
            aesIv = slice((byte[]) req.get("eiv"), 0, 16);
            if (keyMessage == null || ecdhSecret == null) {
                res.status = 400;
                return;
            }
            aesKey = FairPlay.decrypt(keyMessage, ekey);
            if (req.get("name") instanceof String) peerName = (String) req.get("name");
            long timingPort = Plist.getLong(req, "timingPort", 0);
            if (timing != null) timing.close();
            timing = new TimingClient(socket.getInetAddress(), (int) timingPort);
            reply.put("timingPort", (long) timing.localPort());
            reply.put("eventPort", (long) socket.getLocalPort());
        }

        if (req.get("streams") instanceof List) {
            List<Object> out = new ArrayList<>();
            for (Object o : (List<Object>) req.get("streams")) {
                if (!(o instanceof Map)) continue;
                Map<String, Object> s = (Map<String, Object>) o;
                long type = Plist.getLong(s, "type", -1);
                if (type == 110 && aesKey != null) {
                    long connectionId = Plist.getLong(s, "streamConnectionID", 0);
                    stopMirror();
                    mirror = new MirrorStream(streamKey(), Long.toUnsignedString(connectionId));
                    Map<String, Object> st = new LinkedHashMap<>();
                    st.put("dataPort", (long) mirror.port());
                    st.put("type", 110L);
                    out.add(st);
                    airplay.mirrorStarted(mirror, peerName);
                } else if (type == 96 && aesKey != null) {
                    int ct = (int) Plist.getLong(s, "ct", 8);
                    int spf = (int) Plist.getLong(s, "spf", 480);
                    stopAudio();
                    audio = new AudioStream(streamKey(), aesIv, ct, spf);
                    Map<String, Object> st = new LinkedHashMap<>();
                    st.put("dataPort", (long) audio.dataPort());
                    st.put("controlPort", (long) audio.controlPort());
                    st.put("type", 96L);
                    out.add(st);
                    airplay.audioStarted(peerName);
                }
            }
            reply.put("streams", out);
        }
        res.body = Plist.write(reply);
        res.headers.put("Content-Type", "application/x-apple-binary-plist");
    }

    /** SHA-512(aeskey ‖ ecdh secret)[0:16]: the key both streams start from. */
    private byte[] streamKey() throws Exception {
        MessageDigest sha = MessageDigest.getInstance("SHA-512");
        sha.update(aesKey);
        sha.update(ecdhSecret);
        return slice(sha.digest(), 0, 16);
    }

    @SuppressWarnings("unchecked")
    private void teardown(Request r) {
        Object parsed = Plist.parse(r.body);
        boolean video = true, sound = true;
        if (parsed instanceof Map && ((Map<String, Object>) parsed).get("streams") instanceof List) {
            video = sound = false;
            for (Object o : (List<Object>) ((Map<String, Object>) parsed).get("streams")) {
                long type = o instanceof Map ? Plist.getLong((Map<String, Object>) o, "type", -1) : -1;
                if (type == 110) video = true;
                if (type == 96) sound = true;
            }
        }
        if (sound) stopAudio();
        if (video) stopMirror();
    }

    // ---- parameters ----

    private void getParameter(Request r, Response res) {
        String body = new String(r.body, StandardCharsets.UTF_8);
        if (body.contains("volume")) {
            float db = audio != null ? audio.volumeDb() : 0f;
            res.body = ("volume: " + db + "\r\n").getBytes(StandardCharsets.US_ASCII);
            res.headers.put("Content-Type", "text/parameters");
        }
    }

    private void setParameter(Request r) {
        String type = r.header("Content-Type");
        if (type == null || !type.startsWith("text/parameters")) return;   // artwork and track info: not shown yet
        String body = new String(r.body, StandardCharsets.UTF_8).trim();
        if (body.startsWith("volume:")) {
            try {
                float db = Float.parseFloat(body.substring(7).trim());
                if (audio != null) audio.setVolumeDb(db);
                AudioStream.rememberVolume(db);
            } catch (NumberFormatException ignored) {
            }
        }
    }

    static byte[] slice(byte[] b, int from, int n) {
        byte[] out = new byte[n];
        System.arraycopy(b, from, out, 0, Math.min(n, Math.max(0, b.length - from)));
        return out;
    }
}
