// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.os.SystemClock;
import android.view.Surface;
import android.view.SurfaceControl;

import java.io.File;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * A video behind the strip's content: a child layer under the panel, fed straight by the hardware
 * decoder, cropped to fill the strip. It plays when the screen turns on (once, or looping if the
 * user asked for it) and parks on the first frame when the screen goes off, so it costs nothing
 * while the phone sits in a pocket.
 */
final class VideoBg {
    private final String path;
    private final Object lock = new Object();
    private SurfaceControl sc;
    private Surface surface;
    private int vw, vh; // upright video size
    private Thread thread;
    private volatile boolean released;
    private boolean playing, loop, wantFirstFrame = true;
    /** Opens once a frame is on screen (or the video is gone), so a replaced video can wait for it. */
    private final CountDownLatch firstFrame = new CountDownLatch(1);

    private VideoBg(String path) {
        this.path = path;
    }

    /** Creates the layer under `parent` and shows the first frame. Returns null if the file can't be played. */
    /**
     * `displayRotation` (0-3) turns the picture with the screen, so it stays put on the physical strip
     * like a sticker: a tall clip on a left-edge strip still fills the strip when the phone is sideways.
     */
    static VideoBg attach(SurfaceControl parent, String path, Rect dest, int posPct, boolean loop, int displayRotation) {
        if (path == null || path.isEmpty() || !new File(path).canRead()) return null;
        VideoBg v = new VideoBg(path);
        v.loop = loop;
        v.displayRotation = displayRotation & 3;
        try {
            if (!v.open(parent, dest, posPct)) return null;
        } catch (Exception e) {
            Log.w("video: " + e);
            v.release();
            return null;
        }
        return v;
    }

    private int displayRotation;
    private MediaExtractor extractor;
    private MediaCodec codec;
    private MediaFormat format;

    private boolean open(SurfaceControl parent, Rect dest, int posPct) throws Exception {
        extractor = new MediaExtractor();
        extractor.setDataSource(path);
        int track = -1;
        for (int i = 0; i < extractor.getTrackCount(); i++) {
            String mime = extractor.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("video/")) {
                track = i;
                break;
            }
        }
        if (track < 0) {
            Log.w("video: no video track in " + path);
            extractor.release();
            return false;
        }
        extractor.selectTrack(track);
        format = extractor.getTrackFormat(track);
        int w = format.getInteger(MediaFormat.KEY_WIDTH), h = format.getInteger(MediaFormat.KEY_HEIGHT);
        int fileRot = format.containsKey(MediaFormat.KEY_ROTATION) ? format.getInteger(MediaFormat.KEY_ROTATION) : 0;
        int rot = (fileRot + (360 - displayRotation * 90)) % 360;
        format.setInteger(MediaFormat.KEY_ROTATION, rot);
        // The decoder rotates the picture for us (it tags each buffer), so the layer sees it the right way up.
        boolean sideways = rot == 90 || rot == 270;
        vw = sideways ? h : w;
        vh = sideways ? w : h;

        sc = new SurfaceControl.Builder()
                .setName("KintlineVideo")
                .setBufferSize(vw, vh) // upright size: the layer's bounds follow the rotated buffers
                .setParent(parent)
                .build();
        surface = new Surface(sc);
        SurfaceControl.Transaction t = new SurfaceControl.Transaction();
        t.setLayer(sc, -1); // under the panel's own content
        place(t, dest, posPct);
        t.setVisibility(sc, true);
        t.apply();

        codec = MediaCodec.createDecoderByType(format.getString(MediaFormat.KEY_MIME));
        codec.configure(format, surface, null, 0);
        codec.start();
        thread = new Thread(this::loop, "video");
        thread.setDaemon(true);
        thread.start();
        Log.i("video " + vw + "x" + vh + " (file rotation " + fileRot + ", shown at " + rot + ") from " + path);
        return true;
    }

    /** Centre-crops the upright video into `dest` (panel-local px); posPct slides the crop along the long axis. */
    void place(SurfaceControl.Transaction t, Rect dest, int posPct) {
        if (sc == null || dest.width() <= 0 || dest.height() <= 0) return;
        float k = Math.max(dest.width() / (float) vw, dest.height() / (float) vh);
        float cw = dest.width() / k, ch = dest.height() / k;
        float p = Math.max(0, Math.min(100, posPct)) / 100f;
        float sx = (vw - cw) * p, sy = (vh - ch) * p;
        Rect crop = new Rect(Math.round(sx), Math.round(sy), Math.round(sx + cw), Math.round(sy + ch));
        Sf.setCrop(t, sc, crop);
        Sf.setScale(t, sc, k, k);
        t.setPosition(sc, dest.left - crop.left * k, dest.top - crop.top * k);
    }

    /** Screen turned on: play from the start. */
    void play() {
        synchronized (lock) {
            playing = true;
            lock.notifyAll();
        }
    }

    /** Screen turned off: stop and park on the first frame for next time. */
    void park() {
        synchronized (lock) {
            playing = false;
            wantFirstFrame = true;
            lock.notifyAll();
        }
    }

    private void loop() {
        MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
        try {
            while (!released) {
                boolean firstOnly;
                synchronized (lock) {
                    while (!released && !playing && !wantFirstFrame) lock.wait();
                    if (released) return;
                    firstOnly = !playing;
                    wantFirstFrame = false;
                }
                rewind();
                playThrough(info, firstOnly);
                synchronized (lock) {
                    if (playing && !loop && !firstOnly) playing = false; // played once: hold the last frame
                }
            }
        } catch (InterruptedException ignored) {
        } catch (RuntimeException e) {
            if (!released) Log.w("video stopped: " + e);
        }
    }

    private void rewind() {
        extractor.seekTo(0, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
        codec.flush();
    }

    /** Decodes from the current position; renders frames on time. Returns at the end, or early when asked to. */
    private void playThrough(MediaCodec.BufferInfo info, boolean firstOnly) {
        boolean inputDone = false;
        long startMs = -1;
        while (!released) {
            synchronized (lock) {
                if (!firstOnly && !playing) return; // screen went off mid-play
                if (firstOnly && playing) return; // screen came back on: play() will restart from frame 0
            }
            if (!inputDone) {
                int in = codec.dequeueInputBuffer(10_000);
                if (in >= 0) {
                    ByteBuffer buf = codec.getInputBuffer(in);
                    int n = buf == null ? -1 : extractor.readSampleData(buf, 0);
                    if (n < 0) {
                        codec.queueInputBuffer(in, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                        inputDone = true;
                    } else {
                        codec.queueInputBuffer(in, 0, n, extractor.getSampleTime(), 0);
                        extractor.advance();
                    }
                }
            }
            int out = codec.dequeueOutputBuffer(info, 10_000);
            if (out < 0) continue;
            boolean eos = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
            if (info.size > 0 || !eos) {
                if (startMs < 0) startMs = SystemClock.uptimeMillis() - info.presentationTimeUs / 1000;
                long wait = startMs + info.presentationTimeUs / 1000 - SystemClock.uptimeMillis();
                if (wait > 0 && !firstOnly) SystemClock.sleep(Math.min(wait, 500));
                codec.releaseOutputBuffer(out, true);
                firstFrame.countDown();
                if (firstOnly) return;
            } else {
                codec.releaseOutputBuffer(out, false);
            }
            if (eos) return;
        }
    }

    /** Waits, at most `ms`, until this video has a frame on screen. */
    void awaitFirstFrame(long ms) {
        try {
            firstFrame.await(ms, TimeUnit.MILLISECONDS);
        } catch (InterruptedException ignored) {
        }
    }

    /** Puts this video under a newer one, which covers it once it has drawn. */
    void sendBack() {
        synchronized (lock) {
            if (released || sc == null) return;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.setLayer(sc, -2);
            t.apply();
        }
    }

    /** Loop or play once, without restarting the video. */
    void setLoop(boolean on) {
        synchronized (lock) {
            loop = on;
        }
    }

    /** Hides the video while the dim Always On Display strip is up, and shows it again. */
    void setVisible(boolean v) {
        synchronized (lock) {
            if (released || sc == null) return;
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            t.setVisibility(sc, v);
            t.apply();
        }
    }

    void release() {
        released = true;
        firstFrame.countDown();
        synchronized (lock) {
            lock.notifyAll();
        }
        if (thread != null) {
            try {
                thread.join(500);
            } catch (InterruptedException ignored) {
            }
        }
        try {
            if (codec != null) {
                codec.stop();
                codec.release();
            }
        } catch (RuntimeException ignored) {
        }
        try {
            if (extractor != null) extractor.release();
        } catch (RuntimeException ignored) {
        }
        try {
            if (sc != null) {
                SurfaceControl.Transaction t = new SurfaceControl.Transaction();
                t.reparent(sc, null);
                t.apply();
                sc.release();
            }
            if (surface != null) surface.release();
        } catch (RuntimeException ignored) {
        }
    }
}
