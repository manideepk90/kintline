// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.graphics.Region;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;

/**
 * Tells the engine when the on-screen keyboard appears, moves or goes away, from SurfaceFlinger's
 * window list (event driven; needs ACCESS_SURFACE_FLINGER, which the shell user holds).
 */
final class ImeWatcher extends WindowInfosListener {
    interface Callback {
        /**
         * visible: a keyboard is up. top: its upper edge in oriented display pixels (the top of
         * the part that takes touches), or -1 when no keyboard is up.
         */
        void onIme(boolean visible, int top);
    }

    private static final int TYPE_INPUT_METHOD = 2011;
    private static final int NOT_VISIBLE = Refl.staticInt("android.os.InputConfig", "NOT_VISIBLE", 1 << 1);

    private final Callback callback;
    private boolean last;
    private int lastTop = -1;

    ImeWatcher(Callback callback) {
        this.callback = callback;
    }

    boolean start() {
        try {
            Refl.call(this, "register");
            return true;
        } catch (RuntimeException | LinkageError e) {
            Log.w("keyboard watcher unavailable: " + e);
            return false;
        }
    }

    @Override
    public void onWindowInfosChanged(InputWindowHandle[] handles, WindowInfosListener.DisplayInfo[] displays) {
        boolean visible = false;
        int top = Integer.MAX_VALUE;
        for (InputWindowHandle h : handles) {
            try {
                if ((Integer) Refl.get(h, "layoutParamsType") != TYPE_INPUT_METHOD) continue;
                if ((Integer) Refl.get(h, "displayId") != 0) continue;
                if (((Integer) Refl.get(h, "inputConfig") & NOT_VISIBLE) != 0) continue;
                Rect f = (Rect) Refl.get(h, "frame");
                if (f.height() <= 0) continue;
                visible = true;
                top = Math.min(top, touchTop(h, f));
            } catch (RuntimeException ignored) {
            }
        }
        if (!visible) top = -1;
        if (visible != last || top != lastTop) {
            last = visible;
            lastTop = top;
            callback.onIme(visible, top);
        }
    }

    /** The keyboard window's frame often reaches above the keys; its touchable region does not. */
    private static int touchTop(InputWindowHandle h, Rect frame) {
        try {
            Region r = (Region) Refl.get(h, "touchableRegion");
            if (r != null && !r.isEmpty()) return Math.max(frame.top, r.getBounds().top);
        } catch (RuntimeException ignored) {
        }
        return frame.top;
    }
}
