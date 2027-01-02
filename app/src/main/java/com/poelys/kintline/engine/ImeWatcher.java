// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

/**
 * Tells the engine when the on-screen keyboard appears, moves or goes away.
 *
 * Uses SurfaceFlinger's {@code android.window.WindowInfosListener} (Android 13+) through
 * {@link WindowInfosImeWatcher}, loaded lazily so the engine still starts on Android 11–12 where
 * that hidden framework class does not exist.
 */
final class ImeWatcher {
    interface Callback {
        /**
         * visible: a keyboard is up. top: its upper edge in oriented display pixels (the top of
         * the part that takes touches), or -1 when no keyboard is up.
         */
        void onIme(boolean visible, int top);
    }

    private final Callback callback;
    // Strong reference for the engine's lifetime (SurfaceFlinger keeps only a weak reference).
    private Object listener;

    ImeWatcher(Callback callback) {
        this.callback = callback;
    }

    boolean start() {
        try {
            Class.forName("android.window.WindowInfosListener");
        } catch (ClassNotFoundException | LinkageError e) {
            Log.w("keyboard watcher unavailable (WindowInfosListener missing): " + e);
            return false;
        }
        try {
            Class<?> cls = Class.forName("com.poelys.kintline.engine.WindowInfosImeWatcher");
            java.lang.reflect.Constructor<?> ctor = cls.getDeclaredConstructor(Callback.class);
            ctor.setAccessible(true);
            Object w = ctor.newInstance(callback);
            Refl.call(w, "register");
            listener = w;
            return true;
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            Log.w("keyboard watcher unavailable: " + e);
            return false;
        }
    }
}
