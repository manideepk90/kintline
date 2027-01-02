// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.engine;

import android.view.SurfaceControl;

import java.lang.reflect.InvocationTargetException;
import java.util.List;
import java.util.concurrent.Executor;

/**
 * The on-screen keyboard's own layer, for the keyboard "full" mode: only the keyboard spreads over
 * the strip, every app keeps its size and place.
 *
 * Android keeps all input method windows in one display area (the IME container). The shell user
 * may organize display areas (it holds MANAGE_ACTIVITY_TASKS), and the organizer of an area gets
 * its layer. The engine only scales and moves that layer; the system keeps doing everything else.
 * Touches follow the layer, because the input dispatcher takes window transforms from
 * SurfaceFlinger.
 *
 * Safety: when the engine lets go, or dies, Android drops the organizer and gives the area a fresh
 * layer with no transform, so the keyboard is normal again without any cleanup from the engine.
 */
final class ImeArea {
    private final Object organizer;
    private final SurfaceControl leash;

    private ImeArea(Object organizer, SurfaceControl leash) {
        this.organizer = organizer;
        this.leash = leash;
    }

    /** Takes over the IME area of the built-in display, or returns null (and says why in the log). */
    static ImeArea open() {
        Object org = null;
        try {
            Class<?> c = Class.forName("android.window.DisplayAreaOrganizer");
            int feature = c.getField("FEATURE_IME").getInt(null);
            org = c.getConstructor(Executor.class).newInstance((Executor) Runnable::run);
            List<?> areas = (List<?>) c.getMethod("registerOrganizer", int.class).invoke(org, feature);
            SurfaceControl leash = null;
            for (Object a : areas) {
                SurfaceControl l = (SurfaceControl) a.getClass().getMethod("getLeash").invoke(a);
                if (leash == null || displayId(a) == 0) leash = l;
            }
            if (leash == null) {
                unregister(org);
                Log.w("no keyboard area to organize; full keyboard is off");
                return null;
            }
            Log.i("keyboard area organized: " + leash);
            return new ImeArea(org, leash);
        } catch (ReflectiveOperationException | RuntimeException | LinkageError e) {
            if (org != null) unregister(org);
            Throwable cause = e instanceof InvocationTargetException && e.getCause() != null ? e.getCause() : e;
            Log.w("keyboard area unavailable; full keyboard is off: " + cause);
            return null;
        }
    }

    /** Puts the keyboard's layer at x' = tx + sx * x (logical display coordinates); 1, 0 is normal. */
    void place(SurfaceControl.Transaction t, float sx, float tx) {
        Sf.setScale(t, leash, sx, 1f);
        t.setPosition(leash, tx, 0f);
    }

    /** Lets go of the area. Android then gives it a fresh, untransformed layer. */
    void close() {
        try {
            SurfaceControl.Transaction t = new SurfaceControl.Transaction();
            place(t, 1f, 0f); // for the frame before the fresh layer takes over
            t.apply();
        } catch (RuntimeException ignored) {
        }
        unregister(organizer);
        try {
            leash.release();
        } catch (RuntimeException ignored) {
        }
    }

    private static int displayId(Object appeared) {
        try {
            Object info = appeared.getClass().getMethod("getDisplayAreaInfo").invoke(appeared);
            return info.getClass().getField("displayId").getInt(info);
        } catch (ReflectiveOperationException | RuntimeException e) {
            return -1;
        }
    }

    private static void unregister(Object org) {
        try {
            org.getClass().getMethod("unregisterOrganizer").invoke(org);
        } catch (ReflectiveOperationException | RuntimeException e) {
            Log.w("letting go of the keyboard area: " + e);
        }
    }
}
