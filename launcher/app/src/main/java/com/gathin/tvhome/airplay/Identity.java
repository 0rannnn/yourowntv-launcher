package com.gathin.tvhome.airplay;

import android.content.Context;
import android.content.SharedPreferences;
import android.os.Build;
import android.provider.Settings;

/**
 * Who this TV is to an iPhone: its name in the AirPlay list, a made-up hardware address (the device ID iOS remembers)
 * and the Ed25519 key it pairs with, kept in prefs so the phone sees the same receiver after every restart.
 */
final class Identity {
    final String name;
    final byte[] mac;
    final byte[] seed;
    final byte[] publicKey;

    private Identity(String name, byte[] mac, byte[] seed) {
        this.name = name;
        this.mac = mac;
        this.seed = seed;
        this.publicKey = Nacl.edPublic(seed);
    }

    static Identity load(Context context) {
        SharedPreferences p = context.getSharedPreferences("airplay", Context.MODE_PRIVATE);
        byte[] seed = unhex(p.getString("seed", null));
        byte[] mac = unhex(p.getString("mac", null));
        if (seed == null || seed.length != 32 || mac == null || mac.length != 6) {
            seed = Nacl.random(32);
            mac = Nacl.random(6);
            mac[0] = (byte) ((mac[0] & 0xfc) | 0x02);   // locally administered, unicast
            p.edit().putString("seed", hex(seed, "")).putString("mac", hex(mac, "")).apply();
        }
        return new Identity(tvName(context), mac, seed);
    }

    /** The name the TV already goes by (its Settings device name), else its model. */
    private static String tvName(Context context) {
        String n = null;
        try {
            n = Settings.Global.getString(context.getContentResolver(), Settings.Global.DEVICE_NAME);
        } catch (Exception ignored) {
        }
        if (n == null || n.trim().isEmpty()) n = Build.MODEL;
        n = n.trim().replace('@', ' ');
        return n.length() > 40 ? n.substring(0, 40) : n;
    }

    String deviceId() {
        return hex(mac, ":").toUpperCase(java.util.Locale.ROOT);
    }

    String publicKeyHex() {
        return hex(publicKey, "");
    }

    static String hex(byte[] b, String sep) {
        StringBuilder s = new StringBuilder();
        for (int i = 0; i < b.length; i++) {
            if (i > 0) s.append(sep);
            s.append(String.format("%02x", b[i] & 0xff));
        }
        return s.toString();
    }

    private static byte[] unhex(String s) {
        if (s == null || s.length() % 2 != 0) return null;
        byte[] b = new byte[s.length() / 2];
        for (int i = 0; i < b.length; i++) b[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return b;
    }
}
