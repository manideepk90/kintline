// SPDX-License-Identifier: Apache-2.0
// Copyright 2026 Poelys

package com.poelys.kintline.app;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SweepGradient;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.MediaStore;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.CheckBox;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import com.poelys.kintline.shared.Conf;
import com.poelys.kintline.shared.Proto;

import java.io.File;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/** Settings and status. Every change is saved to the shared config and the engine reloads it. */
public final class MainActivity extends Activity {
    private static final int REQ_IMAGES = 10;

    private final Handler main = new Handler(Looper.getMainLooper());
    private final ExecutorService io = Executors.newSingleThreadExecutor();

    private Conf conf;
    private boolean engineAlive;
    private boolean busy;

    private LinearLayout content;
    private TextView status;
    private Switch enabledSwitch;
    private LinearLayout bgThumbs;
    private SeekBar bgPos;
    private TextView notifAccess;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        conf = Settings.conf(this);
        Starter.writeScript(this);
        build();
    }

    @Override
    protected void onResume() {
        super.onResume();
        conf = Settings.conf(this);
        build();
        poll.run();
    }

    @Override
    protected void onPause() {
        super.onPause();
        main.removeCallbacks(poll);
    }

    @Override
    protected void onDestroy() {
        io.shutdown();
        super.onDestroy();
    }

    private final Runnable poll = new Runnable() {
        @Override
        public void run() {
            io.execute(() -> {
                boolean alive = PanelService.engineConnected || EngineLink.alive(conf);
                main.post(() -> {
                    if (alive != engineAlive) {
                        engineAlive = alive;
                        if (alive) PanelService.start(MainActivity.this);
                    }
                    updateStatus();
                });
            });
            main.postDelayed(this, 1500);
        }
    };

    // ---------------------------------------------------------------- layout

    private LinearLayout root;

    private void build() {
        Ui.apply(this);
        conf = Settings.conf(this);
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Ui.BG);
        scroll.setFillViewport(true);
        root = Ui.column(this);
        scroll.addView(root);
        content = Ui.column(this);
        int side = Ui.dp(this, 22);
        content.setPadding(side, Ui.dp(this, 36), side, Ui.dp(this, 48));
        scroll.setOnApplyWindowInsetsListener((v, insets) -> {
            v.setPadding(0, insets.getSystemWindowInsetTop(), 0, insets.getSystemWindowInsetBottom());
            return insets;
        });
        setContentView(scroll);

        sectionNo = 0;
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(Ui.maxWidth(this), ViewGroup.LayoutParams.WRAP_CONTENT);
        clp.gravity = Gravity.CENTER_HORIZONTAL;
        root.addView(content, clp);
        header();
        statusCard();
        stripCard();
        sizesCard();
        backgroundCard();
        colourCard();
        messagesCard();
        keyboardCard();
        advanced();
        TextView foot = Ui.mono(this, "KINTLINE " + version() + " · OPEN SOURCE · BY POELYS", 10, Ui.FAINT);
        foot.setLetterSpacing(0.16f);
        foot.setPadding(0, Ui.dp(this, 8), 0, 0);
        content.addView(foot);
        updateStatus();
    }

    private int sectionNo;

    private LinearLayout section(String label) {
        return section(label, content);
    }

    private LinearLayout section(String label, LinearLayout into) {
        sectionNo++;
        LinearLayout sec = Ui.section(this, String.format("%02d", sectionNo), label, conf.accent);
        into.addView(sec);
        return Ui.body(sec);
    }

    /** The wordmark. */
    private void header() {
        LinearLayout words = Ui.column(this);
        LinearLayout r = Ui.row(this);
        r.setGravity(Gravity.BOTTOM);
        TextView word = Ui.text(this, "kintline", 40, Ui.TEXT, Ui.SANS_LIGHT);
        word.setLetterSpacing(-0.02f);
        r.addView(word);
        View line = new View(this);
        line.setBackgroundColor(Ui.ink(conf.accent));
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Math.max(2, Ui.dp(this, 1.5f)), Ui.dp(this, 34));
        lp.leftMargin = Ui.dp(this, 10);
        lp.bottomMargin = Ui.dp(this, 4);
        r.addView(line, lp);
        words.addView(r);
        TextView tag = Ui.mono(this, "A STRIP FOR THE BROKEN EDGE", 11, Ui.FAINT);
        tag.setLetterSpacing(0.18f);
        tag.setPadding(0, Ui.dp(this, 10), 0, 0);
        words.addView(tag);
        words.setPadding(0, 0, 0, Ui.dp(this, 30));
        content.addView(words);
    }

    private TextView statusText;
    private View statusLamp;
    private LinearLayout startBox;

    private void statusCard() {
        LinearLayout c = section("Status");
        LinearLayout lampRow = Ui.row(this);
        statusLamp = Ui.lamp(this, Ui.FAINT);
        lampRow.addView(statusLamp);
        statusText = Ui.mono(this, "", 12, Ui.TEXT);
        statusText.setLetterSpacing(0.1f);
        lampRow.addView(statusText);
        lampRow.setPadding(0, 0, 0, Ui.dp(this, 10));
        c.addView(lampRow);
        status = Ui.body(this, "");
        enabledSwitch = Ui.toggle(this, "Strip on", conf.enabled, conf.accent);
        enabledSwitch.setOnCheckedChangeListener((v, on) -> {
            if (busy) return;
            if (on && !conf.isConfigured()) {
                v.setChecked(false);
                startActivity(new Intent(this, CalibrateActivity.class));
                return;
            }
            apply(k -> k.enabled = on);
        });
        c.addView(enabledSwitch);
        c.addView(status);
        if (!conf.isConfigured()) {
            c.addView(Ui.button(this, "Calibrate the line", conf.accent, true, v -> startActivity(new Intent(this, CalibrateActivity.class))));
        }
        // Engine off: one line and a way in; the details are folded away.
        startBox = Ui.column(this);
        startBox.setPadding(0, Ui.dp(this, 6), 0, 0);
        LinearLayout details = Ui.column(this);
        details.setVisibility(View.GONE);
        startBox.addView(Ui.button(this, "How to start it", conf.accent, true, v -> {
            details.setVisibility(details.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
        }));
        details.setPadding(0, Ui.dp(this, 18), 0, 0);
        startSteps(details);
        startBox.addView(details);
        c.addView(startBox);
    }

    /** How to start the engine: USB debugging and one command (or root). */
    private void startSteps(LinearLayout c) {
        c.addView(Ui.body(this, "Moving the whole screen needs a permission Android gives only to a computer "
                + "(USB debugging) or root. Start the engine once after each restart:"));
        String[] steps = {"Developer options → USB debugging on", "Connect to a computer with adb", "Run:"};
        for (int i = 0; i < steps.length; i++) {
            TextView t = Ui.text(this, (i + 1) + "   " + steps[i], 14, Ui.TEXT, Ui.SANS);
            t.setPadding(0, 0, 0, Ui.dp(this, 8));
            c.addView(t);
        }
        c.addView(Ui.command(this, Starter.adbCommand(this), conf.accent));
        c.addView(Ui.gap(this, 12));
        LinearLayout r = Ui.row(this);
        r.addView(Ui.button(this, "Copy", conf.accent, false, v -> {
            getSystemService(ClipboardManager.class).setPrimaryClip(ClipData.newPlainText("Kintline", Starter.adbCommand(this)));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }));
        if (Starter.hasRoot()) {
            r.addView(Ui.gap(this, 10));
            r.addView(Ui.button(this, "Start with root", conf.accent, true, v -> {
                Toast.makeText(this, "Starting…", Toast.LENGTH_SHORT).show();
                io.execute(() -> {
                    String out = Starter.startWithRoot(this);
                    main.post(() -> Toast.makeText(this, out, Toast.LENGTH_LONG).show());
                });
            }));
        }
        c.addView(r);
        c.addView(Ui.gap(this, 14));
        c.addView(Ui.body(this, "No computer? Any adb shell on the phone works too (wireless debugging with "
                + "Shizuku's rish or LADB): sh " + Starter.scriptPathForShell(this)));
        c.addView(Ui.body(this, "Keep USB debugging on while you use Kintline: switching it off makes Android stop the engine."));
    }

    /** What is on the strip, and the way to arrange it. */
    private void stripCard() {
        LinearLayout c = section("Strip");
        List<String> blocks = Settings.blocks(this);
        List<String> names = new ArrayList<>();
        for (String b : blocks) names.add(Settings.blockLabel(b));
        String layout = Settings.layout(this);
        String theme = Settings.LAYOUT_CUSTOM.equals(layout) ? "Your own" : Character.toUpperCase(layout.charAt(0)) + layout.substring(1);
        c.addView(Ui.label(this, theme));
        TextView list = Ui.text(this, names.isEmpty() ? "Nothing yet" : String.join("  ·  ", names), 15, Ui.TEXT, Ui.SANS);
        list.setPadding(0, 0, 0, Ui.dp(this, 16));
        c.addView(list);
        c.addView(Ui.button(this, "Customize on the edge", conf.accent, true, v -> startActivity(new Intent(this, CustomizeActivity.class))));
        c.addView(Ui.gap(this, 14));
        Switch aod = Ui.toggle(this, "Dim strip on Always On Display", conf.aod, conf.accent);
        aod.setOnCheckedChangeListener((v, on) -> apply(k -> k.aod = on));
        c.addView(aod);
        TextView note = Ui.body(this, "When your phone's Always On Display is on: the date, battery and message icons, dimmed on black. "
                + "No pictures, video or buttons, and no message text. It changes only when something on it does.");
        note.setTextSize(12);
        c.addView(note);
    }

    /** The accent colour: the clock, the lit dots and what is on. */
    private void colourCard() {
        LinearLayout c = section("Colour");
        LinearLayout sw = Ui.row(this);
        sw.setPadding(0, Ui.dp(this, 2), 0, Ui.dp(this, 4));
        for (int col : Settings.ACCENTS) {
            View d = new View(this);
            d.setBackground(Ui.rect(col, col == conf.accent ? Ui.TEXT : Ui.EDGE, col == conf.accent ? 2 : 1, 2, this));
            d.setOnClickListener(v -> {
                apply(k -> k.accent = col);
                build();
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 32), Ui.dp(this, 32));
            lp.rightMargin = Ui.dp(this, 10);
            sw.addView(d, lp);
        }
        c.addView(sw);
        c.addView(Ui.label(this, "Custom"));
        HueWheel wheel = new HueWheel(this, conf.accent, col -> {
            apply(k -> k.accent = col);
            build();
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 168), Ui.dp(this, 168));
        lp.topMargin = Ui.dp(this, 8);
        lp.bottomMargin = Ui.dp(this, 4);
        c.addView(wheel, lp);
    }

    /**
     * Any hue for the accent, next to the presets above. Dragging only previews the colour in the
     * middle; it is saved (and the strip redrawn) when the finger lifts, not on every move.
     */
    private static final class HueWheel extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final SweepGradient hues = new SweepGradient(0, 0, new int[] {
                0xFFFF0000, 0xFFFFFF00, 0xFF00FF00, 0xFF00FFFF, 0xFF0000FF, 0xFFFF00FF, 0xFFFF0000}, null);
        private final IntConsumer chosen;
        private int colour;

        HueWheel(android.content.Context c, int initial, IntConsumer chosen) {
            super(c);
            this.colour = initial;
            this.chosen = chosen;
        }

        @Override
        protected void onDraw(Canvas c) {
            float cx = getWidth() / 2f, cy = getHeight() / 2f, radius = Math.min(cx, cy) * 0.94f;
            c.save();
            c.translate(cx, cy);
            paint.setShader(hues);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(radius * 0.22f);
            c.drawCircle(0, 0, radius * 0.87f, paint);
            paint.setShader(null);
            paint.setStyle(Paint.Style.FILL);
            paint.setColor(colour);
            c.drawCircle(0, 0, radius * 0.48f, paint);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(Ui.dp(getContext(), 1));
            paint.setColor(Ui.EDGE);
            c.drawCircle(0, 0, radius * 0.48f, paint);
            c.restore();
        }

        @Override
        public boolean onTouchEvent(android.view.MotionEvent e) {
            int a = e.getActionMasked();
            if (a == android.view.MotionEvent.ACTION_CANCEL) return true;
            getParent().requestDisallowInterceptTouchEvent(true); // keep the page from scrolling
            float dx = e.getX() - getWidth() / 2f, dy = e.getY() - getHeight() / 2f;
            float hue = ((float) Math.toDegrees(Math.atan2(dy, dx)) + 360f) % 360f;
            colour = Color.HSVToColor(new float[] {hue, 0.82f, 1f});
            invalidate();
            if (a == android.view.MotionEvent.ACTION_UP) chosen.accept(colour);
            return true;
        }
    }

    /** How big each element is drawn on the strip; 100% is the default look. */
    private void sizesCard() {
        LinearLayout c = section("Sizes");
        c.addView(Ui.body(this, "How big each part is drawn on the strip. 100% is the default."));
        sizeSlider(c, "Icons and buttons", Settings.iconScale(this), Settings::setIconScale);
        sizeSlider(c, "Clock", Settings.clockTextScale(this), Settings::setClockTextScale);
        sizeSlider(c, "Battery", Settings.batteryTextScale(this), Settings::setBatteryTextScale);
        sizeSlider(c, "Message text", Settings.notificationTextScale(this), Settings::setNotificationTextScale);
        sizeSlider(c, "Music title", Settings.musicTitleScale(this), Settings::setMusicTitleScale);
        sizeSlider(c, "Music artist", Settings.musicArtistScale(this), Settings::setMusicArtistScale);
    }

    private interface ScaleSetter {
        void set(android.content.Context c, float scale);
    }

    private void sizeSlider(LinearLayout parent, String name, float initial, ScaleSetter setter) {
        TextView label = Ui.label(this, name + " · " + Math.round(initial * 100) + "%");
        label.setPadding(0, Ui.dp(this, 12), 0, 0);
        parent.addView(label);
        // 0..100 is 60..160%. Saved when the finger lifts, so dragging doesn't write on every move.
        parent.addView(slider(Math.round((initial - 0.60f) * 100), 100,
                v -> label.setText(name + " · " + (60 + v) + "%"),
                v -> {
                    setter.set(this, 0.60f + v / 100f);
                    PanelService.refresh(this);
                }));
    }

    private View stat(String label, String value) {
        LinearLayout col = Ui.column(this);
        col.addView(Ui.label(this, label));
        col.addView(Ui.mono(this, value, 18, Ui.TEXT));
        return col;
    }

    private void keyboardCard() {
        LinearLayout c = section("Keyboard");
        c.addView(Ui.body(this, "Compact keeps the keyboard beside the strip. Full spreads the keyboard over the strip while you type; your apps stay where they are."));
        c.addView(Ui.choices(this, new String[] {"Compact", "Full"}, Conf.KEYBOARD_FULL.equals(conf.keyboard) ? 1 : 0, conf.accent, i -> {
            apply(k -> k.keyboard = i == 1 ? Conf.KEYBOARD_FULL : Conf.KEYBOARD_COMPACT);
        }));
    }

    private void backgroundCard() {
        LinearLayout c = section("Background");
        c.addView(Ui.body(this, "Black, a picture or a vertical video, cropped to fit the strip. "
                + "A video plays once each time the screen turns on. Long-press to remove one."));
        HorizontalScrollView hs = new HorizontalScrollView(this);
        hs.setHorizontalScrollBarEnabled(false);
        bgThumbs = Ui.row(this);
        hs.addView(bgThumbs);
        c.addView(hs);
        fillThumbs();
        c.addView(Ui.gap(this, 10));
        LinearLayout adds = Ui.row(this);
        adds.addView(Ui.button(this, "+ Picture", conf.accent, false, v -> pick(false)));
        adds.addView(Ui.gap(this, 10));
        adds.addView(Ui.button(this, "+ Video", conf.accent, false, v -> pick(true)));
        c.addView(adds);

        File cur = Settings.background(this);
        c.addView(Ui.gap(this, 18));
        c.addView(Ui.label(this, "Darken"));
        c.addView(slider(Settings.backgroundDim(this), 90, v -> {
            Settings.setBackgroundDim(this, v);
            PanelService.refresh(this);
        }, null));
        c.addView(Ui.label(this, "Part shown"));
        bgPos = slider(Settings.backgroundPosition(this, cur), 100, v -> {
            Settings.setBackgroundPosition(this, Settings.background(this), v);
            if (!Settings.isVideo(Settings.background(this))) PanelService.refresh(this);
        }, v -> {
            if (Settings.isVideo(Settings.background(this))) backgroundChanged();
        });
        c.addView(bgPos);
        Switch loop = Ui.toggle(this, "Loop videos while the screen is on", Settings.videoLoop(this), conf.accent);
        loop.setOnCheckedChangeListener((v, on) -> {
            Settings.setVideoLoop(this, on);
            backgroundChanged();
        });
        c.addView(loop);
        TextView note = Ui.body(this, "Looping uses more battery. Kintline stops videos by itself if the phone gets warm.");
        note.setTextSize(12);
        c.addView(note);
    }

    /** The selected background changed: tell the panel and, for videos, the engine. */
    private void backgroundChanged() {
        conf = Settings.conf(this);
        boolean reload = Settings.applyBackground(this, conf);
        PanelService.refresh(this);
        if (reload) io.execute(() -> {
            if (!PanelService.command(Proto.RELOAD)) EngineLink.oneShot(conf, Proto.RELOAD);
        });
    }

    private void fillThumbs() {
        bgThumbs.removeAllViews();
        File cur = Settings.background(this);
        bgThumbs.addView(thumb(null, cur == null));
        for (File f : Settings.backgrounds(this)) bgThumbs.addView(thumb(f, f.equals(cur)));
    }

    private LinearLayout.LayoutParams thumbParams() {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(this, 48), Ui.dp(this, 112));
        lp.rightMargin = Ui.dp(this, 10);
        return lp;
    }

    private View thumb(File f, boolean selected) {
        FrameLayout fr = new FrameLayout(this);
        fr.setBackground(Ui.rect(Ui.BG, selected ? Ui.ink(conf.accent) : Ui.EDGE, selected ? 2 : 1, 2, this));
        int p = Ui.dp(this, selected ? 4 : 3);
        fr.setPadding(p, p, p, p);
        if (f == null) {
            TextView t = Ui.mono(this, "NONE", 10, Ui.FAINT);
            t.setGravity(Gravity.CENTER);
            fr.addView(t, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            fr.setContentDescription("Plain black");
        } else {
            ImageView iv = new ImageView(this);
            iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
            fr.addView(iv, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
            boolean video = Settings.isVideo(f);
            io.execute(() -> {
                Bitmap bm = null;
                try {
                    if (video) {
                        bm = android.media.ThumbnailUtils.createVideoThumbnail(f, new android.util.Size(240, 480), null);
                    } else {
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inSampleSize = 8;
                        bm = BitmapFactory.decodeFile(f.getAbsolutePath(), o);
                    }
                } catch (Exception ignored) {
                }
                Bitmap shown = bm;
                main.post(() -> iv.setImageBitmap(shown));
            });
            if (video) {
                TextView tag = Ui.mono(this, "▶", 10, Ui.TEXT);
                tag.setTextColor(Color.WHITE);
                tag.setBackgroundColor(0xB3000000);
                tag.setPadding(Ui.dp(this, 4), Ui.dp(this, 1), Ui.dp(this, 4), Ui.dp(this, 1));
                fr.addView(tag, new FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM | Gravity.START));
            }
            fr.setContentDescription(video ? "Video" : "Picture");
            fr.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setMessage("Remove this from Kintline? (The original in your gallery stays.)")
                        .setPositiveButton("Remove", (d, w) -> {
                            Settings.deleteBackground(this, f);
                            backgroundChanged();
                            fillThumbs();
                        })
                        .setNegativeButton("Keep", null)
                        .show();
                return true;
            });
        }
        fr.setOnClickListener(v -> {
            Settings.setBackground(this, f);
            if (bgPos != null) bgPos.setProgress(Settings.backgroundPosition(this, f));
            backgroundChanged();
            fillThumbs();
        });
        fr.setLayoutParams(thumbParams());
        return fr;
    }

    private static final int REQ_VIDEO = 11;

    private void pick(boolean video) {
        Intent i;
        if (Build.VERSION.SDK_INT >= 33) {
            i = new Intent(MediaStore.ACTION_PICK_IMAGES);
            i.setType(video ? "video/*" : "image/*");
            if (!video) i.putExtra(MediaStore.EXTRA_PICK_IMAGES_MAX, 10);
        } else {
            i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
            i.addCategory(Intent.CATEGORY_OPENABLE);
            i.setType(video ? "video/*" : "image/*");
            i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, !video);
        }
        try {
            startActivityForResult(i, video ? REQ_VIDEO : REQ_IMAGES);
        } catch (RuntimeException e) {
            Toast.makeText(this, "No picker found", Toast.LENGTH_SHORT).show();
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if ((req != REQ_IMAGES && req != REQ_VIDEO) || res != RESULT_OK || data == null) return;
        boolean video = req == REQ_VIDEO;
        List<Uri> uris = new ArrayList<>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) uris.add(data.getClipData().getItemAt(i).getUri());
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        Toast.makeText(this, video ? "Adding the video…" : "Adding " + uris.size() + (uris.size() == 1 ? " picture" : " pictures"),
                Toast.LENGTH_SHORT).show();
        io.execute(() -> {
            File last = null;
            for (Uri u : uris) {
                File f = video ? Settings.importVideo(this, u) : Settings.importBackground(this, u);
                if (f != null) last = f;
            }
            File chosen = last;
            main.post(() -> {
                if (chosen != null) {
                    Settings.setBackground(this, chosen);
                    if (bgPos != null) bgPos.setProgress(50);
                    backgroundChanged();
                } else {
                    Toast.makeText(this, video ? "Couldn't add that video (200 MB at most)" : "Couldn't add that picture",
                            Toast.LENGTH_LONG).show();
                }
                fillThumbs();
            });
        });
    }

    private void messagesCard() {
        LinearLayout c = section("Messages");
        Switch flash = Ui.toggle(this, "Flash the strip for new messages", Settings.flashMessages(this), conf.accent);
        Switch wake = Ui.toggle(this, "Also when the screen is off", Settings.wakeForMessages(this), conf.accent);
        flash.setOnCheckedChangeListener((v, on) -> {
            Settings.setFlashMessages(this, on);
            wake.setEnabled(on);
        });
        wake.setOnCheckedChangeListener((v, on) -> Settings.setWakeForMessages(this, on));
        wake.setEnabled(Settings.flashMessages(this));
        c.addView(flash);
        c.addView(wake);
        TextView note = Ui.body(this, "Silent chats and Do not disturb are respected. With the screen off, the screen comes on "
                + "for the flash and goes off again as usual, at most twice a minute.");
        note.setTextSize(12);
        note.setPadding(0, Ui.dp(this, 6), 0, Ui.dp(this, 6));
        c.addView(note);
        notifAccess = Ui.mono(this, "", 11, Ui.ink(conf.accent));
        notifAccess.setLetterSpacing(0.1f);
        notifAccess.setPadding(0, Ui.dp(this, 4), 0, Ui.dp(this, 4));
        c.addView(notifAccess);
    }

    /** Calibration, the engine and the safety net: folded away until asked for. */
    private void advanced() {
        View rule = new View(this);
        rule.setBackgroundColor(Ui.RULE);
        content.addView(rule, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, Math.max(1, Ui.dp(this, 1))));
        LinearLayout body = Ui.column(this);
        body.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
        TextView head = Ui.mono(this, (advancedOpen ? "−" : "+") + "   ADVANCED", 11, Ui.SUB);
        head.setLetterSpacing(0.18f);
        head.setPadding(0, Ui.dp(this, 20), 0, Ui.dp(this, 26));
        head.setOnClickListener(v -> {
            advancedOpen = !advancedOpen;
            body.setVisibility(advancedOpen ? View.VISIBLE : View.GONE);
            head.setText((advancedOpen ? "−" : "+") + "   ADVANCED");
        });
        content.addView(head);
        content.addView(body);

        LinearLayout line = section("Line", body);
        if (conf.isConfigured()) {
            LinearLayout grid = Ui.row(this);
            grid.addView(stat("Edge", conf.edge.toUpperCase()), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Strip", conf.strip + " px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.addView(stat("Lines", Math.max(1, conf.band) + " px"), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
            grid.setPadding(0, 0, 0, Ui.dp(this, 16));
            line.addView(grid);
        }
        line.addView(Ui.button(this, conf.isConfigured() ? "Calibrate again" : "Calibrate", conf.accent, false,
                v -> startActivity(new Intent(this, CalibrateActivity.class))));

        startSteps(section("Engine", body));

        LinearLayout safe = section("If something looks wrong", body);
        safe.addView(Ui.body(this, "Hold the power dots at the end of the strip for a second and the screen goes back to normal. "
                + "Kintline also restores the screen by itself if it stops, crashes, or the phone shuts down. "
                + "From a computer, this always works:"));
        safe.addView(Ui.command(this, "adb shell wm size reset", conf.accent));
        safe.addView(Ui.gap(this, 12));
        safe.addView(Ui.button(this, "Stop the engine", conf.accent, false, v -> io.execute(() -> {
            boolean ok = PanelService.command(Proto.QUIT) || EngineLink.oneShot(conf, Proto.QUIT);
            main.post(() -> Toast.makeText(this, ok ? "Engine stopped, screen restored" : "The engine is not running",
                    Toast.LENGTH_SHORT).show());
        })));

        LinearLayout priv = section("Privacy", body);
        priv.addView(Ui.body(this, "Kintline collects nothing. No accounts, analytics, ads or tracking, and no backups to "
                + "the cloud. Notifications are shown on the strip and kept only in memory. Your pictures and videos "
                + "stay in Kintline's own folder on this phone. The only connection it makes is to its own engine, "
                + "inside the phone (127.0.0.1)."));
    }

    private static boolean advancedOpen;

    // ---------------------------------------------------------------- state

    private void updateStatus() {
        if (status == null) return;
        EngineLink.Geometry g = PanelService.lastGeometry;
        String head, s;
        int lamp;
        if (!engineAlive && BootReceiver.screenLeftNarrowed(this)) {
            head = "ENGINE OFF · SCREEN STILL NARROWED";
            s = "The engine stopped while the strip was on (a restart, or USB debugging switched off). Start it again, "
                    + "or restore the normal screen from a computer: adb shell wm size reset";
            lamp = 0xFFFF3B30;
        } else if (!engineAlive) {
            head = "ENGINE OFF";
            s = "Start it once after each restart.";
            lamp = 0xFFFF3B30;
        } else if (!conf.isConfigured()) {
            head = "ENGINE ON · NOT CALIBRATED";
            s = "Show Kintline where the line is.";
            lamp = 0xFFFFC23D;
        } else if (!conf.enabled) {
            head = "ENGINE ON · STRIP OFF";
            s = "The screen is its normal size.";
            lamp = 0xFFFFC23D;
        } else if (g != null && !g.shiftOn) {
            head = "ENGINE ON · PAUSED";
            s = "The strip is paused.";
            lamp = conf.accent;
        } else {
            head = "ENGINE ON · STRIP ON";
            s = "Everything is running.";
            lamp = conf.accent;
        }
        statusText.setText(head);
        statusLamp.setBackgroundColor(lamp);
        status.setText(s);
        if (enabledSwitch != null && enabledSwitch.isChecked() != conf.enabled) {
            busy = true;
            enabledSwitch.setChecked(conf.enabled);
            busy = false;
        }
        if (startBox != null) startBox.setVisibility(engineAlive ? View.GONE : View.VISIBLE);
        if (notifAccess != null) {
            boolean has = NotifListener.hasAccess(this);
            notifAccess.setText(has ? "" : "→ ALLOW NOTIFICATION ACCESS");
            notifAccess.setVisibility(has ? View.GONE : View.VISIBLE);
            notifAccess.setOnClickListener(v -> startActivity(new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS")));
        }
    }

    /**
     * Changes one thing in the config and asks the engine to apply it. Always starts from the file,
     * since the strip's OFF button and the notification can change it while this screen is open.
     */
    private void apply(java.util.function.Consumer<Conf> change) {
        if (busy) return;
        conf = Settings.conf(this);
        change.accept(conf);
        Settings.applyBackground(this, conf);
        Settings.save(this, conf);
        PanelService.refresh(this);
        io.execute(() -> {
            if (!PanelService.command(Proto.RELOAD)) EngineLink.oneShot(conf, Proto.RELOAD);
        });
        updateStatus();
    }

    private interface IntSink {
        void set(int v);
    }

    private SeekBar slider(int value, int max, IntSink sink, IntSink onRelease) {
        SeekBar s = new SeekBar(this);
        s.setMax(max);
        s.setProgress(value);
        s.setProgressTintList(android.content.res.ColorStateList.valueOf(conf.accent));
        s.setThumbTintList(android.content.res.ColorStateList.valueOf(conf.accent));
        s.setProgressBackgroundTintList(android.content.res.ColorStateList.valueOf(Ui.EDGE));
        s.setPadding(0, Ui.dp(this, 10), 0, Ui.dp(this, 16));
        s.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int v, boolean fromUser) {
                if (fromUser) sink.set(v);
            }

            @Override
            public void onStartTrackingTouch(SeekBar sb) {}

            @Override
            public void onStopTrackingTouch(SeekBar sb) {
                if (onRelease != null) onRelease.set(sb.getProgress());
            }
        });
        return s;
    }

    private String version() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (PackageManager.NameNotFoundException e) {
            return "";
        }
    }
}
