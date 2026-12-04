package com.gathin.tvhome.airplay;

/**
 * The FairPlay part of the AirPlay handshake, the one piece in native code (src/main/cpp, playfair from RPiPlay,
 * GPL-3): the phone sends a 16-byte request, then a 164-byte key message, and later the stream key wrapped in 72 bytes
 * ("ekey") that only this code unwraps.
 */
final class FairPlay {
    private static final byte[] HEADER = {0x46, 0x50, 0x4c, 0x59, 0x03, 0x01, 0x04, 0x00, 0x00, 0x00, 0x00, 0x14};
    private static boolean loaded;

    private FairPlay() {
    }

    static synchronized boolean load() {
        if (!loaded) {
            try {
                System.loadLibrary("airplayfp");
                loaded = true;
            } catch (Throwable ignored) {
            }
        }
        return loaded;
    }

    /** Phase 1: one of four fixed 142-byte replies; null for an unknown request. */
    static native byte[] setup(byte[] request16);

    /** The 16-byte AES key from the 164-byte key message and the 72-byte ekey; null on bad lengths. */
    static native byte[] decrypt(byte[] keyMessage, byte[] ekey);

    /** Phase 2: the reply to the 164-byte key message (kept by the caller for decrypt). */
    static byte[] handshake(byte[] request164) {
        byte[] out = new byte[32];
        System.arraycopy(HEADER, 0, out, 0, 12);
        System.arraycopy(request164, 144, out, 12, 20);
        return out;
    }
}
