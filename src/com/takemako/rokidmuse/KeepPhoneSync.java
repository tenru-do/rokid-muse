package com.takemako.rokidmuse;

import android.content.Context;
import android.util.Base64;
import android.util.Log;
import java.io.File;
import java.io.FileInputStream;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.util.UUID;
import org.json.JSONObject;

/** Copies Muse KEEP photos into the phone 電脳秘書ロキ store so the same PC screen can manage them. */
final class KeepPhoneSync {
    private static final String TAG = "RokidMuseKeep";
    private static final int CHUNK = 131072;

    private final Context context;
    private final LokiHealthClient client;
    private final Object lock = new Object();
    private volatile boolean running;
    private Thread thread;

    KeepPhoneSync(Context context, LokiHealthClient client) {
        this.context = context.getApplicationContext();
        this.client = client;
    }

    synchronized void start() {
        if (running) return;
        running = true;
        thread =
                new Thread(
                        () -> {
                            while (running) {
                                try {
                                    syncOnce();
                                } catch (Exception error) {
                                    Log.w(TAG, "keep phone sync failed", error);
                                }
                                try {
                                    Thread.sleep(8000L);
                                } catch (InterruptedException ignored) {
                                    Thread.currentThread().interrupt();
                                    return;
                                }
                            }
                        },
                        "muse-keep-phone");
        thread.start();
    }

    synchronized void stop() {
        running = false;
        if (thread != null) thread.interrupt();
    }

    void request() {
        new Thread(
                        () -> {
                            try {
                                syncOnce();
                            } catch (Exception error) {
                                Log.w(TAG, "keep phone sync failed", error);
                            }
                        },
                        "muse-keep-phone-now")
                .start();
    }

    private void syncOnce() throws Exception {
        synchronized (lock) {
            JSONObject index = readIndex();
            applyPhoneDeletions(index);
            uploadPending(index);
            writeIndex(index);
        }
    }

    private void applyPhoneDeletions(JSONObject index) throws Exception {
        JSONObject photos = index.optJSONObject("photos");
        if (photos == null) return;
        JSONObject deletions = client.fetchJson("photo_deletions");
        org.json.JSONArray pending = deletions == null ? null : deletions.optJSONArray("ids");
        java.util.HashSet<String> pendingIds = new java.util.HashSet<>();
        if (pending != null) {
            for (int i = 0; i < pending.length(); i++) pendingIds.add(pending.optString(i, ""));
        }
        java.util.ArrayList<String> names = new java.util.ArrayList<>();
        java.util.Iterator<String> keys = photos.keys();
        while (keys.hasNext()) names.add(keys.next());
        for (String name : names) {
            JSONObject item = photos.optJSONObject(name);
            if (item == null || !item.optBoolean("uploaded", false)) continue;
            String id = item.optString("id", "");
            boolean deleted = pendingIds.contains(id);
            if (!deleted) {
                JSONObject check =
                        client.postJson(
                                "recorder_photo",
                                new JSONObject()
                                        .put("check", true)
                                        .put("id", id)
                                        .put("sha", item.optString("sha", ""))
                                        .put("total", item.optInt("total", 0))
                                        .toString());
                deleted = check != null && check.optBoolean("deleted", false);
            }
            if (!deleted) continue;
            File file = keepFile(name);
            if (file != null && file.isFile()) file.delete();
            photos.remove(name);
        }
    }

    private void uploadPending(JSONObject index) throws Exception {
        JSONObject photos = index.optJSONObject("photos");
        if (photos == null) {
            photos = new JSONObject();
            index.put("photos", photos);
        }
        File dir = new File(context.getFilesDir(), "keep");
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            if (!file.getName().matches("keep-[0-9]+\\.jpg")) continue;
            JSONObject item = photos.optJSONObject(file.getName());
            if (item == null) {
                String millis = file.getName().substring(5, file.getName().length() - 4);
                item =
                        new JSONObject()
                                .put("id", millis + "-" + UUID.randomUUID())
                                .put("uploaded", false);
                photos.put(file.getName(), item);
            }
            if (item.optBoolean("uploaded", false)) continue;
            byte[] jpeg = readFile(file);
            if (jpeg.length < 4 || jpeg.length > 8000000 || jpeg[0] != (byte) 0xff || jpeg[1] != (byte) 0xd8) {
                continue;
            }
            String sha = sha256(jpeg);
            item.put("sha", sha).put("total", jpeg.length);
            if (upload(item.optString("id"), sha, jpeg)) item.put("uploaded", true);
        }
    }

    private boolean upload(String id, String sha, byte[] jpeg) throws Exception {
        for (int offset = 0; offset < jpeg.length; offset += CHUNK) {
            int length = Math.min(CHUNK, jpeg.length - offset);
            byte[] chunk = new byte[length];
            System.arraycopy(jpeg, offset, chunk, 0, length);
            JSONObject payload =
                    new JSONObject()
                            .put("id", id)
                            .put("sha", sha)
                            .put("offset", offset)
                            .put("total", jpeg.length)
                            .put("data", Base64.encodeToString(chunk, Base64.NO_WRAP));
            JSONObject ack = client.postJson("recorder_photo", payload.toString());
            if (ack == null || !ack.optBoolean("ok", false)) return false;
            if (ack.optBoolean("deleted", false)) return false;
            if (offset + length >= jpeg.length) return ack.optBoolean("complete", false);
        }
        return false;
    }

    private File keepFile(String name) {
        if (name == null || !name.matches("keep-[0-9]+\\.jpg")) return null;
        return new File(new File(context.getFilesDir(), "keep"), name);
    }

    private JSONObject readIndex() {
        File file = new File(context.getFilesDir(), "keep-phone.json");
        if (!file.isFile()) return new JSONObject();
        try {
            return new JSONObject(new String(readFile(file), StandardCharsets.UTF_8));
        } catch (Exception error) {
            return new JSONObject();
        }
    }

    private void writeIndex(JSONObject index) throws Exception {
        File file = new File(context.getFilesDir(), "keep-phone.json");
        java.io.FileOutputStream out = new java.io.FileOutputStream(file);
        out.write(index.toString().getBytes(StandardCharsets.UTF_8));
        out.close();
    }

    private static byte[] readFile(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) >= 0) out.write(buffer, 0, read);
        in.close();
        return out.toByteArray();
    }

    private static String sha256(byte[] data) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(data);
        StringBuilder out = new StringBuilder();
        for (byte value : digest) out.append(String.format(java.util.Locale.US, "%02x", value & 255));
        return out.toString();
    }
}
