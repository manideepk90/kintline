// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.graphics.Rect;
import android.graphics.Region;
import android.view.InputWindowHandle;
import android.window.WindowInfosListener;

/**
 * {@link WindowInfosListener} backend for {@link ImeWatcher} (event driven; needs
 * ACCESS_SURFACE_FLINGER, which the shell user holds). Kept in its own class so {@link Engine}
 * never triggers resolution of {@code android.window.WindowInfosListener} on Android 11–12.
 */
final class WindowInfosImeWatcher extends WindowInfosListener {
    private static final int TYPE_INPUT_METHOD = 2011;
    private static final int NOT_VISIBLE = Refl.staticInt("android.os.InputConfig", "NOT_VISIBLE", 1 << 1);

    private final ImeWatcher.Callback callback;
    private boolean last;
    private int lastTop = -1;

    WindowInfosImeWatcher(ImeWatcher.Callback callback) {
        this.callback = callback;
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
