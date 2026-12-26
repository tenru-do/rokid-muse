package com.takemako.rokidmuse;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.media.MediaMetadataRetriever;
import android.os.Build;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import org.json.JSONArray;
import org.json.JSONObject;

/** Parses Muse identity metadata and turns stills/clips into HUD frames. */
final class MuseAvatar {
    private static final String TAG = "RokidMuseAvatar";
    static final String IDENTITY_PATH = "/api/gadget/identity";
    static final String AVATAR_PREFIX = "/api/gadget/identity/avatar?";
    private static final int MAX_EDGE = 360;
    private static final int MAX_FRAMES = 28;

    static final class Identity {
        String name = "";
        String stillUrl = "";
        String idleUrl = "";
        String workUrl = "";
        String connectUrl = "";
        String wakeUrl = "";
        long updatedMs;
        boolean absent;
    }

    static final class Pack {
        final Bitmap still;
        final Bitmap[] idle;
        final Bitmap[] work;
        final Bitmap[] connect;
        final String name;

        Pack(Bitmap still, Bitmap[] idle, Bitmap[] work, Bitmap[] connect, String name) {
            this.still = still;
            this.idle = idle;
            this.work = work;
            this.connect = connect;
            this.name = name == null ? "" : name;
        }

        boolean hasMotion() {
            return (idle != null && idle.length > 1)
                    || (work != null && work.length > 1)
                    || (connect != null && connect.length > 1);
        }
    }

    static Identity parse(byte[] raw) {
        Identity id = new Identity();
        if (raw == null || raw.length == 0 || raw.length > 32 * 1024) return id;
        try {
            JSONObject root = new JSONObject(new String(raw, java.nio.charset.StandardCharsets.UTF_8));
            if (!root.optBoolean("ok", false)) return id;
            JSONObject result = root.optJSONObject("result");
            if (result == null) return id;
            id.name = result.optString("name", "");
            id.updatedMs = result.optLong("updated_ms", 0L);
            JSONObject avatar = result.optJSONObject("avatar");
            if (avatar == null) {
                id.absent = true;
                return id;
            }
            JSONObject image = avatar.optJSONObject("image");
            if (image == null) {
                id.absent = true;
                return id;
            }
            id.stillUrl = pickStillUrl(image, avatar.optJSONObject("still_renditions"));
            JSONObject variants = avatar.optJSONObject("video_variants");
            JSONObject ratios = avatar.optJSONObject("aspect_ratio_video_variants");
            id.idleUrl = pickClip(variants, ratios, "idle");
            id.workUrl = pickClip(variants, ratios, "working");
            if (id.workUrl.isEmpty()) id.workUrl = pickClip(variants, ratios, "work");
            if (id.workUrl.isEmpty()) id.workUrl = pickClip(variants, ratios, "waiting_for_subagents");
            if (id.workUrl.isEmpty()) id.workUrl = pickClip(variants, ratios, "making_something");
            id.connectUrl = pickClip(variants, ratios, "connecting");
            id.wakeUrl = pickClip(variants, ratios, "waking");
            return id;
        } catch (Exception e) {
            Log.w(TAG, "Identity parse skipped");
            return id;
        }
    }

    static boolean allowedUrl(String url) {
        return url != null
                && url.startsWith(AVATAR_PREFIX)
                && url.indexOf("..") < 0
                && url.indexOf("://") < 0
                && url.length() < 512;
    }

    static Pack decode(
            Context context,
            byte[] stillBytes,
            byte[] idleMp4,
            byte[] workMp4,
            byte[] connectMp4,
            String name) {
        Bitmap still = decodeStill(stillBytes);
        Bitmap[] idle = extractClip(context, idleMp4, "idle");
        Bitmap[] work = extractClip(context, workMp4, "work");
        Bitmap[] connect = extractClip(context, connectMp4, "connect");
        if (still == null && idle != null && idle.length > 0) still = idle[0];
        if (still == null && work != null && work.length > 0) still = work[0];
        if (still == null && connect != null && connect.length > 0) still = connect[0];
        if (still == null
                && (idle == null || idle.length == 0)
                && (work == null || work.length == 0)
                && (connect == null || connect.length == 0)) {
            return null;
        }
        return new Pack(still, idle, work, connect, name);
    }

    static Bitmap decodeStill(byte[] data) {
        if (data == null || data.length < 24) return null;
        Bitmap raw = BitmapFactory.decodeByteArray(data, 0, data.length);
        if (raw == null) return null;
        return toHudBitmap(raw);
    }

    private static String pickStillUrl(JSONObject image, JSONObject renditions) {
        String url = image.optString("dark", "");
        if (!allowedUrl(url)) url = image.optString("light", "");
        if (!allowedUrl(url)) return "";
        if (renditions == null) return url;
        String format = pickFormat(renditions.optJSONArray("formats"));
        int size = pickSize(renditions.optJSONArray("sizes"), MAX_EDGE);
        if (format.isEmpty() || size <= 0) return url;
        String extra = url + "&size=" + size + "&format=" + format;
        return extra.length() < 512 ? extra : url;
    }

    private static String pickFormat(JSONArray formats) {
        if (formats == null) return "";
        boolean jpeg = false;
        boolean webp = false;
        for (int i = 0; i < formats.length(); i++) {
            String f = formats.optString(i, "");
            if ("jpeg".equals(f) || "jpg".equals(f)) jpeg = true;
            if ("webp".equals(f)) webp = true;
        }
        if (jpeg) return "jpeg";
        if (webp) return "webp";
        return "";
    }

    private static int pickSize(JSONArray sizes, int edge) {
        if (sizes == null) return 0;
        int above = 0;
        int largest = 0;
        for (int i = 0; i < sizes.length(); i++) {
            int sz = sizes.optInt(i, 0);
            if (sz < 1 || sz > 4096) continue;
            if (sz > largest) largest = sz;
            if (sz >= edge && (above == 0 || sz < above)) above = sz;
        }
        return above != 0 ? above : largest;
    }

    private static String pickClip(JSONObject variants, JSONObject ratios, String state) {
        String portrait = pickRatioClip(ratios, state);
        if (allowedUrl(portrait)) return portrait;
        if (variants == null) return "";
        return clipUrl(variants.opt(state));
    }

    private static String pickRatioClip(JSONObject ratios, String state) {
        if (ratios == null) return "";
        JSONObject byRatio = ratios.optJSONObject(state);
        if (byRatio == null) return "";
        String[] keys = {"3:4", "9:16", "7:12", "1:1"};
        for (String key : keys) {
            String url = clipUrl(byRatio.opt(key));
            if (allowedUrl(url)) return url;
        }
        JSONArray names = byRatio.names();
        if (names == null) return "";
        for (int i = 0; i < names.length(); i++) {
            String url = clipUrl(byRatio.opt(names.optString(i)));
            if (allowedUrl(url)) return url;
        }
        return "";
    }

    private static String clipUrl(Object value) {
        if (value instanceof String) {
            String url = (String) value;
            return allowedUrl(url) ? url : "";
        }
        if (value instanceof JSONObject) {
            JSONObject obj = (JSONObject) value;
            String url = obj.optString("dark", "");
            if (!allowedUrl(url)) url = obj.optString("light", "");
            return allowedUrl(url) ? url : "";
        }
        return "";
    }

    private static Bitmap[] extractClip(Context context, byte[] mp4, String label) {
        if (context == null || mp4 == null || mp4.length < 32) return null;
        File tmp = null;
        MediaMetadataRetriever retriever = new MediaMetadataRetriever();
        try {
            tmp = File.createTempFile("muse-" + label + "-", ".mp4", context.getCacheDir());
            FileOutputStream out = new FileOutputStream(tmp);
            try {
                out.write(mp4);
            } finally {
                out.close();
            }
            retriever.setDataSource(tmp.getAbsolutePath());
            long durationMs = 0L;
            try {
                durationMs =
                        Long.parseLong(
                                retriever.extractMetadata(
                                        MediaMetadataRetriever.METADATA_KEY_DURATION));
            } catch (Exception ignored) {
            }
            if (durationMs <= 0L) durationMs = 1600L;
            int count = (int) Math.max(10, Math.min(MAX_FRAMES, durationMs / 55L));
            Bitmap[] frames = new Bitmap[count];
            int kept = 0;
            for (int i = 0; i < count; i++) {
                long tUs = (durationMs * i / count) * 1000L;
                Bitmap frame =
                        retriever.getFrameAtTime(tUs, MediaMetadataRetriever.OPTION_CLOSEST);
                if (frame == null) continue;
                frames[kept++] = toHudBitmap(frame);
            }
            if (kept < 2) return kept == 1 ? new Bitmap[] {frames[0]} : null;
            if (kept == frames.length) return frames;
            Bitmap[] trimmed = new Bitmap[kept];
            System.arraycopy(frames, 0, trimmed, 0, kept);
            return trimmed;
        } catch (Exception e) {
            Log.w(TAG, "Clip decode skipped: " + label);
            return null;
        } finally {
            try {
                if (Build.VERSION.SDK_INT >= 29) retriever.release();
            } catch (Exception ignored) {
            }
            if (tmp != null) tmp.delete();
        }
    }

    private static Bitmap toHudBitmap(Bitmap src) {
        Bitmap scaled = src;
        int w = src.getWidth();
        int h = src.getHeight();
        int edge = Math.max(w, h);
        if (edge > MAX_EDGE) {
            float scale = MAX_EDGE / (float) edge;
            scaled =
                    Bitmap.createScaledBitmap(
                            src, Math.max(1, Math.round(w * scale)), Math.max(1, Math.round(h * scale)), true);
            if (scaled != src) src.recycle();
        }
        Bitmap out =
                Bitmap.createBitmap(scaled.getWidth(), scaled.getHeight(), Bitmap.Config.ARGB_8888);
        int[] px = new int[scaled.getWidth() * scaled.getHeight()];
        scaled.getPixels(px, 0, scaled.getWidth(), 0, 0, scaled.getWidth(), scaled.getHeight());
        for (int i = 0; i < px.length; i++) {
            int c = px[i];
            int a = (c >>> 24) & 0xFF;
            int r = (c >>> 16) & 0xFF;
            int g = (c >>> 8) & 0xFF;
            int b = c & 0xFF;
            int lum = (r * 30 + g * 59 + b * 11) / 100;
            px[i] = (a << 24) | (lum << 8) | (lum / 10);
        }
        out.setPixels(px, 0, out.getWidth(), 0, 0, out.getWidth(), out.getHeight());
        if (scaled != out) scaled.recycle();
        return out;
    }
}
