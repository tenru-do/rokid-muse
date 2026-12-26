package com.takemako.rokidmuse;

import android.content.Context;
import android.util.AtomicFile;
import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import org.json.JSONObject;

/** App-private storage for Muse tokens, SDK token, TTS config, and preferences. */
final class CredentialStore {
    private final Context context;

    CredentialStore(Context context) {
        this.context = context.getApplicationContext();
    }

    synchronized JSONObject loadAuth() {
        return readJson("muse-auth.json");
    }

    synchronized void saveAuth(JSONObject record) throws Exception {
        writeJson("muse-auth.json", record);
    }

    synchronized void clearAuth() {
        new File(context.getFilesDir(), "muse-auth.json").delete();
    }

    synchronized JSONObject loadLokiReadSettings() {
        JSONObject fallback = new JSONObject();
        try {
            fallback.put("quizFirst", true);
            fallback.put("instruction", "");
        } catch (Exception ignored) {
        }
        File f = new File(context.getFilesDir(), "loki-read-settings.json");
        if (!f.exists()) return fallback;
        try {
            return new JSONObject(new String(new AtomicFile(f).readFully(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return fallback;
        }
    }

    synchronized String loadSdkToken() {
        File f = new File(context.getFilesDir(), "sdk-token");
        if (!f.exists()) return "";
        try {
            return new String(new AtomicFile(f).readFully(), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    synchronized JSONObject loadTtsConfig() {
        return readJson("tts-config.json");
    }

    synchronized boolean isSpeakerOn() {
        JSONObject prefs = readJson("prefs.json");
        return prefs == null || prefs.optBoolean("speaker_on", true);
    }

    synchronized void setSpeakerOn(boolean on) {
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("speaker_on", on);
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    synchronized boolean isCompactDisplay() {
        return isCompactHud();
    }

    synchronized boolean isCompactHud() {
        return !"full".equals(getDisplayArea());
    }

    synchronized void setCompactDisplay(boolean compact) {
        setDisplayArea(compact ? "lower" : "full");
    }

    synchronized String getDisplayArea() {
        JSONObject prefs = readJson("prefs.json");
        String area = prefs == null ? "" : prefs.optString("display_area", "");
        if ("full".equals(area) || "lower".equals(area) || "upper".equals(area)) return area;
        if (prefs != null && "fullscreen".equals(prefs.optString("display_mode", ""))) return "full";
        return "lower";
    }

    synchronized void setDisplayArea(String area) {
        if (!"full".equals(area) && !"upper".equals(area)) area = "lower";
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("display_area", area);
            prefs.put("display_mode", "full".equals(area) ? "fullscreen" : "compact");
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    synchronized boolean isFullBody() {
        JSONObject prefs = readJson("prefs.json");
        return prefs != null && prefs.optBoolean("full_body", false);
    }

    synchronized void setFullBody(boolean fullBody) {
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("full_body", fullBody);
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    synchronized int getNavDisplayMode() {
        JSONObject prefs = readJson("prefs.json");
        int mode = prefs == null ? 0 : prefs.optInt("nav_display", 0);
        int version = prefs == null ? 2 : prefs.optInt("nav_display_version", 1);
        if (version < 2) {
            // Old Muse values: 0 text, 1 small, 2 large, 3 overview.
            mode = mode <= 0 ? 0 : Math.min(2, mode - 1);
            try {
                if (prefs == null) prefs = new JSONObject();
                prefs.put("nav_display", mode);
                prefs.put("nav_display_version", 2);
                writeJson("prefs.json", prefs);
            } catch (Exception ignored) {
            }
        }
        return mode < 0 || mode > 2 ? 0 : mode;
    }

    synchronized void setNavDisplayMode(int mode) {
        if (mode < 0 || mode > 2) mode = 0;
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("nav_display", mode);
            prefs.put("nav_display_version", 2);
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    synchronized int getNavDetailLevel() {
        JSONObject prefs = readJson("prefs.json");
        int level = prefs == null ? 1 : prefs.optInt("nav_detail", 1);
        return Math.max(0, Math.min(2, level));
    }

    synchronized void setNavDetailLevel(int level) {
        if (level < 0 || level > 2) level = 1;
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("nav_detail", level);
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    static String navDetailLabel(int level) {
        if (level <= 0) return "簡潔";
        if (level >= 2) return "詳しく";
        return "標準";
    }

    synchronized String getAmbientMode() {
        JSONObject prefs = readJson("prefs.json");
        String mode = prefs == null ? "hearing" : prefs.optString("ambient_mode", "hearing");
        if ("vision".equals(mode)
                || "both".equals(mode)
                || "hearing".equals(mode)
                || "bluetooth".equals(mode)) {
            return mode;
        }
        return "hearing";
    }

    synchronized String loadRelayToken() {
        return readTextFile("bt-relay-token");
    }

    synchronized String loadLokiBridgeToken() {
        return readTextFile("loki-bridge-token");
    }

    synchronized String loadLokiBridgePin() {
        return readTextFile("loki-bridge-pin").replace(":", "").replace(" ", "").toLowerCase();
    }

    synchronized String loadLokiPhoneHost() {
        return readTextFile("loki-phone-host");
    }

    synchronized void saveLokiPhoneHost(String host) {
        if (host == null || !host.trim().matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) return;
        try {
            writeTextFile("loki-phone-host", host.trim());
        } catch (Exception ignored) {
        }
    }

    private String readTextFile(String name) {
        File f = new File(context.getFilesDir(), name);
        if (!f.exists()) return "";
        try {
            return new String(new AtomicFile(f).readFully(), StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private void writeTextFile(String name, String value) throws Exception {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), name));
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(value.getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (Exception e) {
            if (out != null) file.failWrite(out);
            throw e;
        }
    }

    synchronized void setAmbientMode(String mode) {
        if (!"vision".equals(mode) && !"both".equals(mode) && !"bluetooth".equals(mode)) {
            mode = "hearing";
        }
        try {
            JSONObject prefs = readJson("prefs.json");
            if (prefs == null) prefs = new JSONObject();
            prefs.put("ambient_mode", mode);
            writeJson("prefs.json", prefs);
        } catch (Exception ignored) {
        }
    }

    synchronized String cycleAmbientMode() {
        String current = getAmbientMode();
        String next =
                "hearing".equals(current)
                        ? "bluetooth"
                        : ("bluetooth".equals(current)
                                ? "vision"
                                : ("vision".equals(current) ? "both" : "hearing"));
        setAmbientMode(next);
        return next;
    }

    static String ambientModeLabel(String mode) {
        if ("vision".equals(mode)) return "視覚";
        if ("both".equals(mode)) return "両方";
        if ("bluetooth".equals(mode)) return "Bluetooth";
        return "聴覚";
    }

    private JSONObject readJson(String name) {
        File f = new File(context.getFilesDir(), name);
        if (!f.exists()) return null;
        try {
            return new JSONObject(new String(new AtomicFile(f).readFully(), StandardCharsets.UTF_8));
        } catch (Exception e) {
            return null;
        }
    }

    private void writeJson(String name, JSONObject obj) throws Exception {
        AtomicFile file = new AtomicFile(new File(context.getFilesDir(), name));
        FileOutputStream out = null;
        try {
            out = file.startWrite();
            out.write(obj.toString().getBytes(StandardCharsets.UTF_8));
            file.finishWrite(out);
        } catch (Exception e) {
            if (out != null) file.failWrite(out);
            throw e;
        }
    }
}
