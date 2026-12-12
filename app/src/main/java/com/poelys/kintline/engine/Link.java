// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import com.poelys.kintline.shared.Proto;

/** The app's connection: 127.0.0.1 only, and the first message must carry the shared token. */
final class Link extends Thread {
    interface Handler {
        String token();
        void onConnected();
        void onDisconnected();
        void onFrame(int w, int h, byte[] rgba);
        /** Rows y[i] .. y[i] + rows[i] of the last frame changed to px[i]. */
        void onFrameRows(int w, int h, int[] y, int[] rows, byte[][] px);
        void onAodFrame(int w, int h, byte[] rgba);
        void onAction(String action);
        void onPause();
        void onReload();
        void onQuit();
        void onRestoreNow();
    }

    private static final int MAX_FRAME = 64 * 1024 * 1024;

    private final ServerSocket server;
    private final Handler handler;
    /** Every authenticated connection: the app's panel service plus short-lived command senders. */
    private final List<DataOutputStream> clients = new CopyOnWriteArrayList<>();

    Link(int port, Handler handler) throws IOException {
        super("link");
        setDaemon(true);
        this.handler = handler;
        server = new ServerSocket(port, 8, InetAddress.getByName("127.0.0.1"));
        server.setReuseAddress(true);
    }

    @Override
    public void run() {
        while (!isInterrupted()) {
            try {
                Socket s = server.accept();
                Thread t = new Thread(() -> client(s), "link-client");
                t.setDaemon(true);
                t.start();
            } catch (IOException e) {
                if (isInterrupted()) return;
            }
        }
    }

    private void client(Socket s) {
        DataOutputStream o = null;
        try (Socket sock = s) {
            sock.setTcpNoDelay(true);
            sock.setSoTimeout(0);
            DataInputStream in = new DataInputStream(new BufferedInputStream(sock.getInputStream(), 1 << 16));
            String token = handler.token();
            if (in.readByte() != Proto.HELLO || token.isEmpty() || !in.readUTF().equals(token)) {
                Log.w("rejected a connection with a bad token");
                return;
            }
            o = new DataOutputStream(new BufferedOutputStream(sock.getOutputStream()));
            o.writeByte(Proto.VERSION); // first, before anything is broadcast to it
            o.writeInt(Proto.PROTOCOL);
            o.flush();
            clients.add(o);
            handler.onConnected();
            serve(in);
        } catch (IOException ignored) {
        } finally {
            if (o != null && clients.remove(o)) handler.onDisconnected();
        }
    }

    private void serve(DataInputStream in) throws IOException {
        while (true) {
            byte type = in.readByte();
            switch (type) {
                case Proto.FRAME:
                case Proto.FRAME_AOD: {
                    int w = in.readInt(), h = in.readInt(), n = in.readInt();
                    if (n < 0 || n > MAX_FRAME || w <= 0 || h <= 0 || n != w * h * 4) throw new IOException("bad frame " + w + "x" + h);
                    byte[] px = new byte[n];
                    in.readFully(px);
                    if (type == Proto.FRAME_AOD) handler.onAodFrame(w, h, px);
                    else handler.onFrame(w, h, px);
                    break;
                }
                case Proto.FRAME_ROWS: {
                    int w = in.readInt(), h = in.readInt(), bands = in.readInt();
                    if (w <= 0 || h <= 0 || (long) w * h * 4 > MAX_FRAME || bands <= 0 || bands > 64) {
                        throw new IOException("bad rows " + w + "x" + h + " in " + bands);
                    }
                    int[] ys = new int[bands], counts = new int[bands];
                    byte[][] px = new byte[bands][];
                    int total = 0;
                    for (int i = 0; i < bands; i++) {
                        int y = in.readInt(), rows = in.readInt();
                        // Bands never add up to more than one frame: an out-of-memory error here would end the engine.
                        if (y < 0 || rows <= 0 || y + rows > h || (total += rows) > h) {
                            throw new IOException("bad band " + y + "+" + rows + " of " + h);
                        }
                        ys[i] = y;
                        counts[i] = rows;
                        px[i] = new byte[rows * w * 4];
                        in.readFully(px[i]);
                    }
                    handler.onFrameRows(w, h, ys, counts, px);
                    break;
                }
                case Proto.ACTION: handler.onAction(in.readUTF()); break;
                case Proto.PAUSE: handler.onPause(); break;
                case Proto.RELOAD: handler.onReload(); break;
                case Proto.QUIT: handler.onQuit(); break;
                case Proto.RESTORE_NOW: handler.onRestoreNow(); break;
                default: throw new IOException("unknown message " + type);
            }
        }
    }

    boolean connected() {
        return !clients.isEmpty();
    }

    private interface Writer {
        void write(DataOutputStream o) throws IOException;
    }

    /** Sends to every client; a client that cannot take it is dropped. */
    private void broadcast(Writer w) {
        for (DataOutputStream o : clients) {
            synchronized (o) {
                try {
                    w.write(o);
                    o.flush();
                } catch (IOException e) {
                    clients.remove(o);
                }
            }
        }
    }

    void sendGeometry(int w, int h, int uiSide, int rotation, boolean screenOn, boolean shiftOn, int offZone, int band, boolean aod) {
        broadcast(o -> {
            o.writeByte(Proto.GEOMETRY);
            o.writeInt(w); o.writeInt(h); o.writeInt(uiSide); o.writeInt(rotation);
            o.writeBoolean(screenOn); o.writeBoolean(shiftOn); o.writeInt(offZone); o.writeInt(band);
            o.writeBoolean(aod);
        });
    }

    void sendTouch(int action, float x, float y) {
        broadcast(o -> {
            o.writeByte(Proto.TOUCH);
            o.writeInt(action); o.writeFloat(x); o.writeFloat(y);
        });
    }

    void sendTurnedOff() {
        broadcast(o -> o.writeByte(Proto.TURNED_OFF));
    }

    void sendStatus(String s) {
        broadcast(o -> {
            o.writeByte(Proto.STATUS);
            o.writeUTF(s);
        });
    }

    void close() {
        interrupt();
        try {
            server.close();
        } catch (IOException ignored) {
        }
    }
}
