// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.content.Context;

import java.io.File;
import java.io.FileWriter;
import java.io.IOException;

/**
 * Starting the engine. Android only lets the adb shell user (or root) move the display, so the
 * app cannot start it by itself: it writes a launcher script that the user runs once per boot,
 * from a computer (adb), from an on-phone adb client, or automatically with root.
 */
public final class Starter {
    private Starter() {}

    public static final String SCRIPT = "start.sh";

    /** The command a user types on a computer with the phone connected. */
    public static String adbCommand(Context c) {
        return "adb shell sh " + scriptPathForShell(c);
    }

    /** /storage/emulated/0/... as seen by the shell user is the same as /sdcard/... */
    public static String scriptPathForShell(Context c) {
        String p = new File(Settings.dir(c), SCRIPT).getAbsolutePath();
        return p.replaceFirst("^/storage/emulated/0/", "/sdcard/");
    }

    public static void writeScript(Context c) {
        String pkg = c.getPackageName();
        String dir = Settings.dir(c).getAbsolutePath().replaceFirst("^/storage/emulated/0/", "/sdcard/");
        String s = "#!/system/bin/sh\n"
                + "# Kintline engine launcher. Run it as the adb shell user:\n"
                + "#   adb shell sh " + dir + "/" + SCRIPT + "\n"
                + "# or as root. It starts the engine in the background and exits.\n"
                + "PKG=" + pkg + "\n"
                + "DIR=" + dir + "\n"
                + "LOG=/data/local/tmp/kintline-engine.log\n"
                + "UNDO=/data/local/tmp/kintline-undo.sh\n"
                + "RUN=/data/local/tmp/kintline-run.sh\n"
                + "APK=$(pm path $PKG | head -n1 | cut -d: -f2)\n"
                + "if [ -z \"$APK\" ]; then echo \"Kintline is not installed\"; exit 1; fi\n"
                + "if pidof kintline_engine >/dev/null; then echo \"Kintline engine is already running\"; exit 0; fi\n"
                + "# Run from a private copy, so updating the app never pulls the code from under a running engine.\n"
                + "cp \"$APK\" /data/local/tmp/kintline-engine.apk && APK=/data/local/tmp/kintline-engine.apk\n"
                + "# A leftover undo file means the last engine died without cleaning up: clean up now.\n"
                + "if [ -f $UNDO ]; then sh $UNDO; rm -f $UNDO; fi\n"
                + "cat > $RUN <<EOF\n"
                + "CLASSPATH=$APK app_process /system/bin --nice-name=kintline_engine "
                + "com.poelys.kintline.engine.Main $DIR > $LOG 2>&1\n"
                + "# Guardian: however the engine ended, undo what it changed so the screen is normal.\n"
                + "if [ -f $UNDO ]; then sh $UNDO; rm -f $UNDO; echo 'guardian restored the screen' >> $LOG; fi\n"
                + "EOF\n"
                + "setsid sh $RUN < /dev/null > /dev/null 2>&1 &\n"
                + "sleep 1\n"
                + "if pidof kintline_engine >/dev/null; then echo \"Kintline engine started\"; "
                + "else echo \"Kintline engine failed to start:\"; cat $LOG; exit 1; fi\n";
        File f = new File(Settings.dir(c), SCRIPT);
        try (FileWriter w = new FileWriter(f)) {
            w.write(s);
        } catch (IOException e) {
            android.util.Log.w("Kintline", "writing start.sh failed", e);
        }
    }

    public static boolean hasRoot() {
        for (String p : new String[] {"/system/bin/su", "/system/xbin/su", "/sbin/su", "/debug_ramdisk/su"}) {
            if (new File(p).exists()) return true;
        }
        return false;
    }

    /**
     * Stops a root-started engine. Give its shutdown hook time to restore the display first;
     * if it is wedged (for example after a userspace reboot), run the durable undo journal
     * before force-killing it.
     */
    public static String stopWithRoot() {
        String command = "PIDS=$(pidof kintline_engine); "
                + "if [ -z \\"$PIDS\\" ]; then "
                + "if [ -f /data/local/tmp/kintline-undo.sh ]; then "
                + "sh /data/local/tmp/kintline-undo.sh && rm -f /data/local/tmp/kintline-undo.sh; "
                + "fi; echo 'Engine is not running'; exit 0; fi; "
                + "kill -TERM $PIDS 2>/dev/null; sleep 2; "
                + "PIDS=$(pidof kintline_engine); "
                + "if [ -n \\"$PIDS\\" ]; then "
                + "if [ -f /data/local/tmp/kintline-undo.sh ]; then "
                + "sh /data/local/tmp/kintline-undo.sh; rm -f /data/local/tmp/kintline-undo.sh; fi; "
                + "kill -KILL $PIDS 2>/dev/null; "
                + "fi; echo 'Engine stopped; display restoration checked'";
        try {
            Process p = new ProcessBuilder("su", "-c", command).redirectErrorStream(true).start();
            byte[] b = p.getInputStream().readAllBytes();
            int exit = p.waitFor();
            String out = new String(b).trim();
            return exit == 0 ? out : "Root stop failed: " + out;
        } catch (Exception e) {
            return "Root stop failed: " + e.getMessage();
        }
    }

    /** Starts the engine through su. Blocking; returns the script's output. */
    public static String startWithRoot(Context c) {
        writeScript(c);
        try {
            Process p = new ProcessBuilder("su", "-c", "sh " + scriptPathForShell(c)).redirectErrorStream(true).start();
            byte[] b = p.getInputStream().readAllBytes();
            p.waitFor();
            return new String(b).trim();
        } catch (Exception e) {
            return "Root start failed: " + e.getMessage();
        }
    }
}
