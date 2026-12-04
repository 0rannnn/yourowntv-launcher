package com.gathin.tvhome.airplay;

import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.wifi.WifiManager;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.view.Surface;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.ArrayList;
import java.util.List;

/**
 * The TV's own AirPlay receiver, built into Home: no app to open and no time limit. An iPhone, iPad or Mac picks the
 * TV under Screen Mirroring (or as a speaker) and the picture shows full screen at once.
 *
 * Switched on and off from the quick panel (pref "airplay"/"on", on by default); started by Home and by
 * HomeKeyService, which keep the process alive, so the TV stays visible to the phone without anything open.
 */
public final class AirPlay {
    static final String TAG = "tvhome-airplay";
    private static final int PORT = 7000;

    private static AirPlay instance;

    /** What the quick panel shows. */
    public interface Listener {
        void onAirPlayState();
    }

    private final Context app;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final List<Listener> listeners = new ArrayList<>();
    private Identity identity;
    private Mdns mdns;
    private ServerSocket server;
    private Thread acceptThread;
    private final List<RtspSession> sessions = new ArrayList<>();
    private WifiManager.WifiLock wifiLock;

    /** The active mirror stream and the surface it draws on (set by AirPlayActivity). */
    private MirrorStream mirror;
    private Surface surface;
    private String peerName;

    private AirPlay(Context context) {
        app = context.getApplicationContext();
    }

    public static synchronized AirPlay get(Context context) {
        if (instance == null) instance = new AirPlay(context);
        return instance;
    }

    public static boolean enabled(Context context) {
        return prefs(context).getBoolean("on", true);
    }

    private static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences("airplay", Context.MODE_PRIVATE);
    }

    /** Starts the receiver when it is switched on; does nothing when it already runs. */
    public static void startIfEnabled(Context context) {
        if (enabled(context)) get(context).start();
    }

    public void setEnabled(boolean on) {
        prefs(app).edit().putBoolean("on", on).apply();
        if (on) start();
        else stop();
        notifyState();
    }

    public synchronized boolean running() {
        return server != null;
    }

    /** The phone that is showing on the TV now, or null. */
    public synchronized String streamingFrom() {
        return mirror != null || hasAudio() ? (peerName != null ? peerName : "iPhone") : null;
    }

    public String name() {
        Identity id = identity;
        return id != null ? id.name : null;
    }

    private boolean hasAudio() {
        for (RtspSession s : sessions) if (s.playingAudio()) return true;
        return false;
    }

    public synchronized void start() {
        if (server != null) return;
        if (!FairPlay.load()) {
            Log.w(TAG, "native FairPlay library missing; AirPlay stays off");
            return;
        }
        new Thread(this::open, "airplay-start").start();
    }

    private void open() {
        Identity id = Identity.load(app);
        ServerSocket s;
        try {
            s = bind();
        } catch (IOException e) {
            Log.w(TAG, "no port for AirPlay", e);
            return;
        }
        synchronized (this) {
            if (server != null || !enabled(app)) {
                try {
                    s.close();
                } catch (IOException ignored) {
                }
                return;
            }
            identity = id;
            server = s;
            mdns = new Mdns(app, id, s.getLocalPort());
            mdns.start();
            acceptThread = new Thread(() -> acceptLoop(s), "airplay-accept");
            acceptThread.start();
        }
        Log.i(TAG, "AirPlay receiver \"" + id.name + "\" on port " + s.getLocalPort());
        notifyState();
    }

    private static ServerSocket bind() throws IOException {
        ServerSocket s = new ServerSocket();
        s.setReuseAddress(true);
        try {
            s.bind(new InetSocketAddress(PORT));
        } catch (IOException busy) {
            s.close();
            s = new ServerSocket();
            s.setReuseAddress(true);
            s.bind(new InetSocketAddress(0));
        }
        return s;
    }

    private void acceptLoop(ServerSocket s) {
        while (!s.isClosed()) {
            try {
                Socket c = s.accept();
                c.setTcpNoDelay(true);
                RtspSession session = new RtspSession(this, identity, c);
                synchronized (this) {
                    sessions.add(session);
                }
                new Thread(session, "airplay-rtsp").start();
            } catch (IOException e) {
                if (s.isClosed()) break;
            }
        }
    }

    public synchronized void stop() {
        if (mdns != null) mdns.stop();
        mdns = null;
        if (server != null) {
            try {
                server.close();
            } catch (IOException ignored) {
            }
        }
        server = null;
        for (RtspSession s : new ArrayList<>(sessions)) s.close();
        sessions.clear();
        notifyState();
    }

    synchronized void sessionEnded(RtspSession s) {
        sessions.remove(s);
        if (sessions.isEmpty()) releaseWifi();
        notifyState();
    }

    // ---- the mirror picture: stream (network side) meets surface (AirPlayActivity) ----

    synchronized void mirrorStarted(MirrorStream m, String from) {
        if (mirror != null && mirror != m) mirror.close();
        mirror = m;
        peerName = from;
        holdWifi();
        if (surface != null) m.attach(surface);
        main.post(() -> {
            Intent i = new Intent(app, AirPlayActivity.class)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            try {
                app.startActivity(i);
            } catch (Exception e) {
                Log.w(TAG, "could not open the AirPlay screen", e);
            }
        });
        notifyState();
    }

    synchronized void mirrorEnded(MirrorStream m) {
        if (mirror != m) return;
        mirror = null;
        AirPlayActivity.finishIfOpen();
        notifyState();
    }

    synchronized void audioStarted(String from) {
        peerName = from;
        holdWifi();
        notifyState();
    }

    synchronized void surfaceReady(Surface s) {
        surface = s;
        if (mirror != null) mirror.attach(s);
    }

    synchronized void surfaceGone() {
        surface = null;
        if (mirror != null) mirror.detach();
    }

    /** The viewer pressed Back: end the mirroring (the phone shows it stopped). */
    synchronized void disconnectMirror() {
        for (RtspSession s : new ArrayList<>(sessions)) if (s.mirroring()) s.close();
        if (mirror != null) mirror.close();
        mirror = null;
        notifyState();
    }

    synchronized int[] videoSize() {
        return mirror != null ? mirror.size() : null;
    }

    // ---- Wi-Fi: no power saving while a stream plays (it adds stutter and delay) ----

    @SuppressWarnings("deprecation")
    private void holdWifi() {
        if (wifiLock != null) return;
        try {
            WifiManager wifi = app.getSystemService(WifiManager.class);
            int mode = Build.VERSION.SDK_INT >= 29 ? WifiManager.WIFI_MODE_FULL_LOW_LATENCY
                    : WifiManager.WIFI_MODE_FULL_HIGH_PERF;
            wifiLock = wifi.createWifiLock(mode, "tvhome:airplay");
            wifiLock.setReferenceCounted(false);
            wifiLock.acquire();
        } catch (Exception e) {
            wifiLock = null;
        }
    }

    private void releaseWifi() {
        if (wifiLock == null) return;
        try {
            wifiLock.release();
        } catch (Exception ignored) {
        }
        wifiLock = null;
    }

    // ---- listeners (the quick panel) ----

    public void addListener(Listener l) {
        synchronized (listeners) {
            listeners.add(l);
        }
    }

    public void removeListener(Listener l) {
        synchronized (listeners) {
            listeners.remove(l);
        }
    }

    void notifyState() {
        main.post(() -> {
            List<Listener> copy;
            synchronized (listeners) {
                copy = new ArrayList<>(listeners);
            }
            for (Listener l : copy) l.onAirPlayState();
        });
    }
}
