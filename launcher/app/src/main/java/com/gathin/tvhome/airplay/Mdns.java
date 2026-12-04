package com.gathin.tvhome.airplay;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;

import java.io.ByteArrayOutputStream;
import java.net.DatagramPacket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.MulticastSocket;
import java.net.NetworkInterface;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Locale;

/**
 * A small mDNS responder of our own for the AirPlay services, instead of Android's NsdManager. On Android TV,
 * NsdManager hands every registered service to the Wi-Fi chip's mDNS offload; the projector's MediaTek driver
 * choked on AirPlay's large records (2026-12-04: offload errors, Wi-Fi dropping, and the Bluetooth remote on the same
 * chip repeating every press). Answering from the app keeps the Wi-Fi driver out of it.
 *
 * Answers queries for the two services, their instances and the host name; announces on start and when the address
 * changes; says goodbye on stop. While the TV sleeps nothing answers, which only means the phone does not list it.
 */
final class Mdns {
    private static final String TAG = AirPlay.TAG;
    private static final InetAddress GROUP = group();
    private static final int PORT = 5353;
    private static final int PTR = 12, TXT = 16, SRV = 33, A = 1, ANY = 255;

    private final Context context;
    private final String airplayInstance, raopInstance, host;
    private final byte[] airplayTxt, raopTxt;
    private final int port;
    private volatile boolean closed;
    private MulticastSocket socket;
    private WifiManager.MulticastLock lock;
    private volatile byte[] ip;
    private long lastAnswer, lastLog;

    Mdns(Context context, Identity id, int port) {
        this.context = context.getApplicationContext();
        this.port = port;
        airplayInstance = id.name + "._airplay._tcp.local";
        raopInstance = Identity.hex(id.mac, "").toUpperCase(Locale.ROOT) + "@" + id.name + "._raop._tcp.local";
        host = "tvhome-" + Identity.hex(id.mac, "").substring(6) + ".local";
        airplayTxt = Bonjour.txtBytes(Bonjour.airplayTxt(id));
        raopTxt = Bonjour.txtBytes(Bonjour.raopTxt(id));
    }

    private static InetAddress group() {
        try {
            return InetAddress.getByName("224.0.0.251");
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }

    void start() {
        Thread t = new Thread(this::run, "airplay-mdns");
        t.setDaemon(true);
        t.start();
    }

    void stop() {
        closed = true;
        MulticastSocket s = socket;
        if (s != null) {
            try {
                if (ip != null) send(s, response(0));   // goodbye: TTL 0
            } catch (Exception ignored) {
            }
            s.close();
        }
        if (lock != null && lock.isHeld()) lock.release();
    }

    private void run() {
        try {
            WifiManager wifi = context.getSystemService(WifiManager.class);
            if (wifi != null) {
                lock = wifi.createMulticastLock("tvhome:airplay-mdns");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            while (!closed) {
                NetworkInterface nif = localInterface();
                if (nif == null) {
                    pause(5000);
                    continue;
                }
                try {
                    serve(nif);
                } catch (Exception e) {
                    // Wi-Fi went away under us (standby, a reconnect: sendto EPERM); wait and start over.
                    if (!closed) Log.i(TAG, "mDNS paused: " + e);
                    pause(5000);
                }
            }
        } catch (Exception e) {
            if (!closed) Log.w(TAG, "mDNS stopped", e);
        }
    }

    /** Serves on one interface until its address changes or we stop. */
    private void serve(NetworkInterface nif) throws Exception {
        MulticastSocket s = new MulticastSocket(null);
        s.setReuseAddress(true);
        s.bind(new InetSocketAddress(PORT));
        s.setTimeToLive(255);
        s.setNetworkInterface(nif);
        s.joinGroup(new InetSocketAddress(GROUP, PORT), nif);
        s.setSoTimeout(1000);
        socket = s;
        byte[] address = ip;
        Log.i(TAG, "mDNS on " + nif.getName() + " as " + host);
        long nextAnnounce = 0, nextCheck = System.currentTimeMillis() + 30_000;
        int announcements = 0;
        byte[] buf = new byte[9000];
        try {
            while (!closed) {
                long now = System.currentTimeMillis();
                if (announcements < 3 && now >= nextAnnounce) {
                    send(s, response(1));
                    announcements++;
                    nextAnnounce = now + (1000L << (announcements - 1));   // 1 s, then 2 s apart
                }
                if (now >= nextCheck) {
                    nextCheck = now + 30_000;
                    NetworkInterface n = localInterface();
                    if (n == null || !java.util.Arrays.equals(ip, address)) return;   // moved: start over
                }
                DatagramPacket p = new DatagramPacket(buf, buf.length);
                try {
                    s.receive(p);
                } catch (java.net.SocketTimeoutException timeout) {
                    continue;
                }
                if (asksForUs(buf, p.getLength())) {
                    if (now - lastLog > 60_000) {
                        lastLog = now;
                        Log.i(TAG, "mDNS: answering " + p.getAddress().getHostAddress());
                    }
                    if (p.getPort() != PORT) {
                        // A one-shot (legacy) query: answer straight back to the asker.
                        byte[] r = response(1, buf[0], buf[1]);
                        s.send(new DatagramPacket(r, r.length, p.getAddress(), p.getPort()));
                    } else if (now - lastAnswer > 250) {
                        lastAnswer = now;
                        send(s, response(1));
                    }
                }
            }
        } finally {
            s.close();
        }
    }

    private void send(MulticastSocket s, byte[] r) throws Exception {
        s.send(new DatagramPacket(r, r.length, GROUP, PORT));
    }

    private static void pause(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }

    /** The interface with the TV's home-network IPv4 address (Ethernet or Wi-Fi); sets ip. */
    private NetworkInterface localInterface() {
        try {
            for (NetworkInterface nif : Collections.list(NetworkInterface.getNetworkInterfaces())) {
                if (!nif.isUp() || nif.isLoopback() || !nif.supportsMulticast()) continue;
                String name = nif.getName();
                if (name.startsWith("tun") || name.startsWith("rmnet") || name.startsWith("p2p")) continue;
                for (InetAddress a : Collections.list(nif.getInetAddresses())) {
                    if (a instanceof Inet4Address && a.isSiteLocalAddress()) {
                        ip = a.getAddress();
                        return nif;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    // ---- packets ----

    /** A query (not a response) with a question about one of our names or services. */
    private boolean asksForUs(byte[] b, int len) {
        if (len < 12 || (b[2] & 0x80) != 0) return false;
        int questions = ((b[4] & 0xff) << 8) | (b[5] & 0xff);
        int[] pos = {12};
        for (int q = 0; q < questions && pos[0] < len; q++) {
            String name = readName(b, len, pos);
            if (name == null || pos[0] + 4 > len) return false;
            int type = ((b[pos[0]] & 0xff) << 8) | (b[pos[0] + 1] & 0xff);
            pos[0] += 4;
            String n = name.toLowerCase(Locale.ROOT);
            boolean ours = n.equals("_airplay._tcp.local") || n.equals("_raop._tcp.local")
                    || n.equals("_services._dns-sd._udp.local") || n.equals(airplayInstance.toLowerCase(Locale.ROOT))
                    || n.equals(raopInstance.toLowerCase(Locale.ROOT)) || n.equals(host.toLowerCase(Locale.ROOT));
            if (ours && (type == PTR || type == SRV || type == TXT || type == A || type == ANY)) return true;
        }
        return false;
    }

    private static String readName(byte[] b, int len, int[] pos) {
        StringBuilder s = new StringBuilder();
        int p = pos[0], jumps = 0;
        boolean jumped = false;
        while (p < len) {
            int l = b[p] & 0xff;
            if (l == 0) {
                if (!jumped) pos[0] = p + 1;
                return s.toString();
            }
            if ((l & 0xc0) == 0xc0) {
                if (p + 1 >= len || ++jumps > 20) return null;
                if (!jumped) pos[0] = p + 2;
                jumped = true;
                p = ((l & 0x3f) << 8) | (b[p + 1] & 0xff);
                continue;
            }
            if (p + 1 + l > len) return null;
            if (s.length() > 0) s.append('.');
            s.append(new String(b, p + 1, l, StandardCharsets.UTF_8));
            p += 1 + l;
        }
        return null;
    }

    private byte[] response(int ttlScale) {
        return response(ttlScale, (byte) 0, (byte) 0);
    }

    /** Every record we have, as one response; ttlScale 0 is the goodbye. */
    private byte[] response(int ttlScale, byte id0, byte id1) {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        List<byte[]> records = new ArrayList<>();
        int shared = 4500 * ttlScale, unique = 120 * ttlScale;
        records.add(record("_services._dns-sd._udp.local", PTR, false, shared, name("_airplay._tcp.local")));
        records.add(record("_services._dns-sd._udp.local", PTR, false, shared, name("_raop._tcp.local")));
        records.add(record("_airplay._tcp.local", PTR, false, shared, name(airplayInstance)));
        records.add(record("_raop._tcp.local", PTR, false, shared, name(raopInstance)));
        records.add(record(airplayInstance, SRV, true, unique, srv()));
        records.add(record(raopInstance, SRV, true, unique, srv()));
        records.add(record(airplayInstance, TXT, true, shared, airplayTxt));
        records.add(record(raopInstance, TXT, true, shared, raopTxt));
        byte[] address = ip;
        if (address != null) records.add(record(host, A, true, unique, address));
        out.write(id0);
        out.write(id1);
        out.write(0x84);   // response, authoritative
        out.write(0);
        out.write(0);
        out.write(0);   // no questions
        out.write(0);
        out.write(records.size());
        out.write(0);
        out.write(0);
        out.write(0);
        out.write(0);
        for (byte[] r : records) out.write(r, 0, r.length);
        return out.toByteArray();
    }

    private byte[] srv() {
        ByteArrayOutputStream d = new ByteArrayOutputStream();
        d.write(0);
        d.write(0);
        d.write(0);
        d.write(0);
        d.write(port >> 8);
        d.write(port & 0xff);
        byte[] target = name(host);
        d.write(target, 0, target.length);
        return d.toByteArray();
    }

    private static byte[] record(String owner, int type, boolean flush, int ttl, byte[] data) {
        ByteArrayOutputStream r = new ByteArrayOutputStream();
        byte[] n = name(owner);
        r.write(n, 0, n.length);
        r.write(type >> 8);
        r.write(type & 0xff);
        r.write(flush ? 0x80 : 0);   // cache-flush bit for our own unique records
        r.write(1);
        r.write(ttl >>> 24);
        r.write(ttl >> 16 & 0xff);
        r.write(ttl >> 8 & 0xff);
        r.write(ttl & 0xff);
        r.write(data.length >> 8);
        r.write(data.length & 0xff);
        r.write(data, 0, data.length);
        return r.toByteArray();
    }

    /** A name as DNS labels. The instance part may hold dots-free text with spaces; only '.' splits labels. */
    private static byte[] name(String dotted) {
        ByteArrayOutputStream n = new ByteArrayOutputStream();
        // The instance label (before the first "._") may contain any text; split the rest on dots.
        int service = dotted.indexOf("._");
        List<String> labels = new ArrayList<>();
        if (service > 0 && !dotted.startsWith("_")) {
            labels.add(dotted.substring(0, service));
            dotted = dotted.substring(service + 1);
        }
        Collections.addAll(labels, dotted.split("\\."));
        for (String label : labels) {
            byte[] l = label.getBytes(StandardCharsets.UTF_8);
            int len = Math.min(63, l.length);
            n.write(len);
            n.write(l, 0, len);
        }
        n.write(0);
        return n.toByteArray();
    }
}
