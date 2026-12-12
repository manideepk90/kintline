// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.os.Handler;
import android.os.Looper;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;

/** The app's end of the 127.0.0.1 connection to the engine. Reconnects on its own. */
public final class EngineLink {
    public interface Listener {
        default void onEngine(boolean connected) {}
        default void onGeometry(Geometry g) {}
        default void onTouch(int action, float x, float y) {}
        default void onTurnedOff() {}
    }

    /** What the engine told us about the strip. */
    public static final class Geometry {
        public int w, h, uiSide, rotation, offZone, band;
        public boolean screenOn, shiftOn;
        /** The screen shows the Always On Display and the engine wants the dim strip for it. */
        public boolean aod;

        public boolean vertical() {
            return h >= w;
        }
    }

    private final Conf conf;
    private final Listener listener;
    private final Handler main = new Handler(Looper.getMainLooper());
    private volatile boolean running = true;
    /** Protocol of the engine we are talking to (see {@link Proto#PROTOCOL}); 1 until it says. */
    private volatile int engineProtocol = 1;
    private volatile DataOutputStream out;
    private volatile Socket socket;
    private volatile boolean connected;
    // What the engine shows now (the last frame sent on `shownOn`), for sending only what changed.
    private byte[] shown;
    private DataOutputStream shownOn;
    private int shownW, shownH;
    /** The next frame goes out whole: the engine may have redrawn or dropped what it had. */
    private volatile boolean resync;

    public EngineLink(Conf conf, Listener listener) {
        this.conf = conf;
        this.listener = listener;
        Thread t = new Thread(this::loop, "engine-link");
        t.setDaemon(true);
        t.start();
    }

    public boolean connected() {
        return connected;
    }

    private void loop() {
        while (running) {
            try (Socket s = new Socket()) {
                s.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), conf.port), 800);
                s.setTcpNoDelay(true);
                socket = s;
                DataOutputStream o = new DataOutputStream(new BufferedOutputStream(s.getOutputStream(), 1 << 16));
                o.writeByte(Proto.HELLO);
                o.writeUTF(conf.token);
                o.flush();
                engineProtocol = 1;
                out = o;
                DataInputStream in = new DataInputStream(new BufferedInputStream(s.getInputStream()));
                setConnected(true);
                read(in);
            } catch (IOException ignored) {
            } finally {
                out = null;
                socket = null;
                setConnected(false);
            }
            if (running) sleep(1500);
        }
    }

    private void read(DataInputStream in) throws IOException {
        while (running) {
            byte type = in.readByte();
            switch (type) {
                case Proto.VERSION:
                    engineProtocol = in.readInt();
                    break;
                case Proto.GEOMETRY: {
                    Geometry g = new Geometry();
                    g.w = in.readInt(); g.h = in.readInt(); g.uiSide = in.readInt(); g.rotation = in.readInt();
                    g.screenOn = in.readBoolean(); g.shiftOn = in.readBoolean();
                    g.offZone = in.readInt(); g.band = in.readInt();
                    if (engineProtocol >= 2) g.aod = in.readBoolean();
                    resync = true; // rare (screen on/off, rotation, shift on/off): cheap insurance
                    main.post(() -> listener.onGeometry(g));
                    break;
                }
                case Proto.TOUCH: {
                    int a = in.readInt();
                    float x = in.readFloat(), y = in.readFloat();
                    main.post(() -> listener.onTouch(a, x, y));
                    break;
                }
                case Proto.TURNED_OFF:
                    main.post(listener::onTurnedOff);
                    break;
                case Proto.STATUS:
                    in.readUTF();
                    break;
                default:
                    throw new IOException("unknown message " + type);
            }
        }
    }

    private void setConnected(boolean c) {
        if (connected == c) return;
        connected = c;
        main.post(() -> listener.onEngine(c));
    }

    /**
     * Sends a panel frame. A frame the engine already shows is not sent again, and an engine that
     * speaks protocol 3 gets only the rows that changed. Call from one thread at a time.
     */
    public boolean sendFrame(int w, int h, byte[] rgba, boolean aod) {
        DataOutputStream o = out;
        if (o == null || (aod && engineProtocol < 2)) return false;
        synchronized (this) {
            try {
                if (aod) {
                    writeFrame(o, Proto.FRAME_AOD, w, h, rgba);
                    return true;
                }
                byte[] b = shown;
                if (b == null || o != shownOn || resync || shownW != w || shownH != h || b.length != rgba.length) {
                    writeFrame(o, Proto.FRAME, w, h, rgba);
                    if (b == null || b.length != rgba.length) b = new byte[rgba.length];
                    System.arraycopy(rgba, 0, b, 0, rgba.length);
                    shown = b;
                    shownOn = o;
                    shownW = w;
                    shownH = h;
                    resync = false;
                    return true;
                }
                int[] bands = changedBands(b, rgba, w * 4, h);
                if (bands.length == 0) return true; // the engine already shows exactly this
                if (engineProtocol < 3) {
                    writeFrame(o, Proto.FRAME, w, h, rgba);
                } else {
                    int row = w * 4;
                    o.writeByte(Proto.FRAME_ROWS);
                    o.writeInt(w);
                    o.writeInt(h);
                    o.writeInt(bands.length / 2);
                    for (int i = 0; i < bands.length; i += 2) {
                        o.writeInt(bands[i]);
                        o.writeInt(bands[i + 1]);
                        o.write(rgba, bands[i] * row, bands[i + 1] * row);
                    }
                    o.flush();
                }
                for (int i = 0; i < bands.length; i += 2) {
                    int off = bands[i] * w * 4;
                    System.arraycopy(rgba, off, b, off, bands[i + 1] * w * 4);
                }
                return true;
            } catch (IOException e) {
                shown = null;
                return false;
            }
        }
    }

    private static void writeFrame(DataOutputStream o, byte type, int w, int h, byte[] rgba) throws IOException {
        o.writeByte(type);
        o.writeInt(w);
        o.writeInt(h);
        o.writeInt(rgba.length);
        o.write(rgba);
        o.flush();
    }

    /** Rows that differ, as {y, rows} pairs; runs a few rows apart are sent as one. */
    static int[] changedBands(byte[] a, byte[] b, int rowBytes, int h) {
        final int join = 16, maxBands = 8;
        int[] out = new int[maxBands * 2];
        int n = 0, start = -1, end = -1;
        for (int y = 0; y < h; y++) {
            int off = y * rowBytes, stop = off + rowBytes;
            boolean diff = false;
            for (int i = off; i < stop; i++) {
                if (a[i] != b[i]) {
                    diff = true;
                    break;
                }
            }
            if (!diff) continue;
            if (start >= 0 && y - end > join) {
                if (n == out.length) { // too scattered: one band from the first change to here
                    out[1] = end - out[0];
                    n = 2;
                } else {
                    out[n++] = start;
                    out[n++] = end - start;
                }
                start = y;
            } else if (start < 0) {
                start = y;
            }
            end = y + 1;
        }
        if (start >= 0) {
            if (n == out.length) {
                out[1] = end - out[0];
                n = 2;
            } else {
                out[n++] = start;
                out[n++] = end - start;
            }
        }
        return java.util.Arrays.copyOf(out, n);
    }

    public void action(String a) {
        send(Proto.ACTION, a);
    }

    public void command(byte type) {
        send(type, null);
    }

    private void send(byte type, String arg) {
        DataOutputStream o = out;
        if (o == null) return;
        new Thread(() -> {
            synchronized (this) {
                try {
                    o.writeByte(type);
                    if (arg != null) o.writeUTF(arg);
                    o.flush();
                } catch (IOException ignored) {
                }
            }
        }, "engine-send").start();
    }

    public void close() {
        running = false;
        Socket s = socket;
        if (s != null) {
            try {
                s.close();
            } catch (IOException ignored) {
            }
        }
    }

    /** Connect, send one command, disconnect. Blocking; returns whether an engine answered. */
    public static boolean oneShot(Conf conf, byte type) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), conf.port), 500);
            DataOutputStream o = new DataOutputStream(s.getOutputStream());
            o.writeByte(Proto.HELLO);
            o.writeUTF(conf.token);
            o.writeByte(type);
            o.flush();
            sleep(type == Proto.RESTORE_NOW ? 900 : 150); // give the engine time to act before we hang up
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    /** Is an engine listening right now? */
    public static boolean alive(Conf conf) {
        try (Socket s = new Socket()) {
            s.connect(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), conf.port), 300);
            return true;
        } catch (IOException e) {
            return false;
        }
    }

    private static void sleep(long ms) {
        try {
            Thread.sleep(ms);
        } catch (InterruptedException ignored) {
        }
    }
}
