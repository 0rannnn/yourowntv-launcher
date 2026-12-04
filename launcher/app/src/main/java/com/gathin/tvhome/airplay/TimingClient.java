package com.gathin.tvhome.airplay;

import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.SocketException;

/**
 * AirPlay's NTP-style clock exchange: every 3 seconds a 32-byte request to the phone's timing port, as an Apple TV
 * does. The picture and sound here play as soon as they arrive, so the replies are only read, not used.
 */
final class TimingClient {
    private final DatagramSocket socket;
    private volatile boolean closed;

    TimingClient(InetAddress phone, int port) throws SocketException {
        socket = new DatagramSocket();
        socket.setSoTimeout(1000);
        if (port <= 0) return;
        Thread t = new Thread(() -> loop(phone, port), "airplay-timing");
        t.setDaemon(true);
        t.start();
    }

    int localPort() {
        return socket.getLocalPort();
    }

    private void loop(InetAddress phone, int port) {
        byte[] request = new byte[32];
        request[0] = (byte) 0x80;
        request[1] = (byte) 0xd2;
        request[3] = 0x07;
        byte[] reply = new byte[128];
        while (!closed) {
            try {
                long now = System.currentTimeMillis();
                long seconds = now / 1000 + 2208988800L;
                long fraction = ((now % 1000) << 32) / 1000;
                for (int i = 0; i < 4; i++) {
                    request[24 + i] = (byte) (seconds >> (8 * (3 - i)));
                    request[28 + i] = (byte) (fraction >> (8 * (3 - i)));
                }
                socket.send(new DatagramPacket(request, 32, phone, port));
                try {
                    socket.receive(new DatagramPacket(reply, reply.length));
                } catch (java.net.SocketTimeoutException ignored) {
                }
                Thread.sleep(3000);
            } catch (Exception e) {
                if (closed) break;
                try {
                    Thread.sleep(3000);
                } catch (InterruptedException ie) {
                    break;
                }
            }
        }
    }

    void close() {
        closed = true;
        socket.close();
    }
}
