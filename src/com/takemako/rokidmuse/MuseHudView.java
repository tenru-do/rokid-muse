package com.takemako.rokidmuse;

import android.content.Context;
import android.content.res.AssetManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Rect;
import android.graphics.RectF;
import android.os.SystemClock;
import android.view.View;
import java.io.InputStream;

/**
 * Shows the PC Muse Loki on the glasses HUD and reacts to conversation state.
 * Synced Muse clips are preferred when the paired identity provides them.
 */
final class MuseHudView extends View {
    enum Mode {
        BOOT,
        IDLE,
        CONNECTING,
        LISTENING,
        THINKING,
        SPEAKING,
        PAIRING,
        ERROR
    }

    private final Paint bmpPaint = new Paint(Paint.FILTER_BITMAP_FLAG | Paint.ANTI_ALIAS_FLAG);
    private final Rect srcRect = new Rect();
    private final RectF dstRect = new RectF();
    private final Bitmap lokiFull;

    private Mode mode = Mode.BOOT;
    private float micLevel = 0f;
    private MuseAvatar.Pack avatar;
    private long modeChangedAt = SystemClock.uptimeMillis();

    MuseHudView(Context context) {
        super(context);
        lokiFull = decode(context.getAssets(), "loki-full.png");
    }

    void setMode(Mode m) {
        if (this.mode != m) {
            this.mode = m;
            this.modeChangedAt = SystemClock.uptimeMillis();
            invalidate();
        }
    }

    Mode getMode() {
        return mode;
    }

    void setAudioLevel(float lv) {
        this.micLevel = Math.max(0f, Math.min(1f, lv));
    }

    void setAvatar(MuseAvatar.Pack pack) {
        this.avatar = pack;
        invalidate();
    }

    boolean hasSyncedAvatar() {
        return avatar != null && (avatar.still != null || (avatar.idle != null && avatar.idle.length > 0));
    }

    void tick() {
        invalidate();
    }

    @Override
    protected void onDraw(Canvas c) {
        super.onDraw(c);
        c.drawColor(0xFF000000);
        Bitmap[] clip = clipForMode();
        Bitmap still = currentStill();
        if ((clip == null || clip.length == 0) && still == null) return;

        int w = getWidth();
        int h = getHeight();
        Bitmap measure = (clip != null && clip.length > 0 && clip[0] != null) ? clip[0] : still;
        float scale = Math.min(w / (float) measure.getWidth(), h / (float) measure.getHeight());
        float dw = measure.getWidth() * scale;
        float dh = measure.getHeight() * scale;
        float left = (w - dw) / 2f + motionShiftX();
        float top = (h - dh) / 2f + motionBob() + reactLift();
        dstRect.set(left, top, left + dw, top + dh);

        int baseAlpha = mode == Mode.ERROR ? 170 : 255;
        if (clip != null && clip.length > 1) {
            float pos = clipPosition(clip.length);
            int i = (int) pos;
            float frac = pos - i;
            Bitmap a = clip[i % clip.length];
            Bitmap b = clip[(i + 1) % clip.length];
            drawFrame(c, a, baseAlpha);
            if (b != null && frac > 0.02f) {
                drawFrame(c, b, Math.round(baseAlpha * frac));
            }
        } else {
            drawFrame(c, still, baseAlpha);
        }
        bmpPaint.setAlpha(255);
    }

    private void drawFrame(Canvas c, Bitmap frame, int alpha) {
        if (frame == null || alpha <= 0) return;
        srcRect.set(0, 0, frame.getWidth(), frame.getHeight());
        bmpPaint.setAlpha(alpha);
        c.drawBitmap(frame, srcRect, dstRect, bmpPaint);
    }

    private Bitmap currentStill() {
        if (avatar != null && avatar.still != null) return avatar.still;
        Bitmap[] clip = clipForMode();
        if (clip != null && clip.length > 0) return clip[0];
        return lokiFull;
    }

    private float clipPosition(int length) {
        long cycleMs =
                mode == Mode.SPEAKING
                        ? 900L
                        : (mode == Mode.THINKING || mode == Mode.LISTENING ? 1200L : 1800L);
        float t = (SystemClock.uptimeMillis() % cycleMs) / (float) cycleMs;
        return t * length;
    }

    private Bitmap[] clipForMode() {
        if (avatar == null) return null;
        if (mode == Mode.CONNECTING || mode == Mode.PAIRING || mode == Mode.BOOT) {
            if (avatar.connect != null && avatar.connect.length > 0) return avatar.connect;
        }
        if (mode == Mode.THINKING || mode == Mode.SPEAKING || mode == Mode.LISTENING) {
            if (avatar.work != null && avatar.work.length > 0) return avatar.work;
        }
        if (avatar.idle != null && avatar.idle.length > 0) return avatar.idle;
        return null;
    }

    private float motionBob() {
        long now = SystemClock.uptimeMillis();
        if (mode == Mode.SPEAKING) {
            return 3.2f * (float) Math.sin(now / 140.0);
        }
        if (mode == Mode.LISTENING) {
            return 1.4f * (float) Math.sin(now / 260.0) - 2.8f * micLevel;
        }
        if (mode == Mode.THINKING) {
            return 1.6f * (float) Math.sin(now / 520.0);
        }
        if (mode == Mode.CONNECTING || mode == Mode.PAIRING) {
            return 2.0f * (float) Math.sin(now / 340.0);
        }
        return 2.4f * (float) Math.sin(now / 860.0);
    }

    private float motionShiftX() {
        long now = SystemClock.uptimeMillis();
        if (mode == Mode.THINKING) {
            return 2.4f * (float) Math.sin(now / 780.0);
        }
        if (mode == Mode.LISTENING) {
            return 1.2f * (float) Math.sin(now / 220.0);
        }
        if (mode == Mode.IDLE) {
            return 1.6f * (float) Math.sin(now / 1200.0);
        }
        return 0.6f * (float) Math.sin(now / 640.0);
    }

    private float reactLift() {
        long age = SystemClock.uptimeMillis() - modeChangedAt;
        if (age > 420L) return 0f;
        float t = 1f - (age / 420f);
        t = t * t * (3f - 2f * t);
        if (mode == Mode.LISTENING || mode == Mode.SPEAKING) return -5f * t;
        if (mode == Mode.THINKING) return 2.5f * t;
        return -1.6f * t;
    }

    private static Bitmap decode(AssetManager assets, String name) {
        try (InputStream in = assets.open(name)) {
            return BitmapFactory.decodeStream(in);
        } catch (Exception e) {
            return null;
        }
    }
}
