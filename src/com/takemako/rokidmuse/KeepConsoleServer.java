package com.takemako.rokidmuse;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Locale;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import org.json.JSONArray;
import org.json.JSONObject;

/** LAN/USB console for KEEP photos. Token stays in app-private storage. */
final class KeepConsoleServer {
    static final int PORT = 18767;
    private static final String TAG = "RokidMuseKeep";

    interface Host {
        boolean keepRunning();

        int keepPhotoCount();

        void setKeepFromConsole(boolean enable);
    }

    private final Context context;
    private final Host host;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private volatile boolean running;
    private ServerSocket server;
    private Thread thread;

    KeepConsoleServer(Context context, Host host) {
        this.context = context.getApplicationContext();
        this.host = host;
    }

    synchronized void start() {
        if (running) return;
        ensureToken();
        running = true;
        thread =
                new Thread(
                        () -> {
                            try {
                                server = new ServerSocket();
                                server.setReuseAddress(true);
                                server.bind(new InetSocketAddress(InetAddress.getByName("127.0.0.1"), PORT));
                                while (running) {
                                    Socket socket = server.accept();
                                    new Thread(() -> handle(socket), "muse-keep-client").start();
                                }
                            } catch (Exception error) {
                                if (running) Log.w(TAG, "keep console stopped", error);
                            }
                        },
                        "muse-keep-console");
        thread.start();
    }

    synchronized void stop() {
        running = false;
        try {
            if (server != null) server.close();
        } catch (Exception ignored) {
        }
    }

    private void handle(Socket socket) {
        try {
            socket.setSoTimeout(8000);
            InputStream in = socket.getInputStream();
            String header = readHeaders(in);
            if (header.isEmpty()) return;
            String[] lines = header.split("\r\n");
            String[] request = lines[0].split(" ");
            if (request.length < 2) return;
            String method = request[0];
            String path = request[1];
            int contentLength = 0;
            String token = "";
            for (int i = 1; i < lines.length; i++) {
                String line = lines[i];
                int split = line.indexOf(':');
                if (split <= 0) continue;
                String name = line.substring(0, split).trim().toLowerCase(Locale.US);
                String value = line.substring(split + 1).trim();
                if ("content-length".equals(name)) {
                    try {
                        contentLength = Integer.parseInt(value);
                    } catch (NumberFormatException ignored) {
                        return;
                    }
                }
                if ("x-muse-keep-token".equals(name)) token = value;
            }
            byte[] body = readBody(in, contentLength);
            if (!tokenOk(token)) {
                write(socket, 401, "application/json", "{\"error\":\"unauthorized\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            route(socket, method, path, body);
        } catch (Exception error) {
            Log.w(TAG, "keep console request failed", error);
        } finally {
            try {
                socket.close();
            } catch (Exception ignored) {
            }
        }
    }

    private void route(Socket socket, String method, String path, byte[] body) throws Exception {
        if ("GET".equals(method) && "/status".equals(path)) {
            JSONObject json =
                    new JSONObject()
                            .put("keepOn", host.keepRunning())
                            .put("count", host.keepPhotoCount())
                            .put("intervalSec", 5);
            writeJson(socket, json);
            return;
        }
        if ("POST".equals(method) && "/keep/start".equals(path)) {
            runOnUi(() -> host.setKeepFromConsole(true));
            writeJson(socket, new JSONObject().put("ok", true).put("keepOn", true));
            return;
        }
        if ("POST".equals(method) && "/keep/stop".equals(path)) {
            runOnUi(() -> host.setKeepFromConsole(false));
            writeJson(socket, new JSONObject().put("ok", true).put("keepOn", false));
            return;
        }
        if ("GET".equals(method) && "/photos".equals(path)) {
            writeJson(socket, new JSONObject().put("photos", photoList()));
            return;
        }
        if ("GET".equals(method) && path.startsWith("/photos/")) {
            String name = path.substring("/photos/".length());
            File file = photoFile(name);
            if (file == null || !file.isFile()) {
                write(socket, 404, "application/json", "{\"error\":\"missing\"}".getBytes(StandardCharsets.UTF_8));
                return;
            }
            write(socket, 200, "image/jpeg", readFile(file));
            return;
        }
        if ("POST".equals(method) && "/photos/delete".equals(path)) {
            JSONObject request = new JSONObject(new String(body, StandardCharsets.UTF_8));
            JSONArray names = request.optJSONArray("names");
            int deleted = 0;
            if (names != null) {
                for (int i = 0; i < names.length(); i++) {
                    File file = photoFile(names.optString(i, ""));
                    if (file != null && file.isFile() && file.delete()) deleted++;
                }
            }
            writeJson(socket, new JSONObject().put("ok", true).put("deleted", deleted));
            return;
        }
        write(socket, 404, "application/json", "{\"error\":\"not found\"}".getBytes(StandardCharsets.UTF_8));
    }

    private JSONArray photoList() {
        JSONArray photos = new JSONArray();
        File dir = new File(context.getFilesDir(), "keep");
        File[] files = dir.listFiles();
        if (files == null) return photos;
        Arrays.sort(files, (a, b) -> b.getName().compareTo(a.getName()));
        for (File file : files) {
            if (!file.getName().matches("keep-[0-9]+\\.jpg")) continue;
            try {
                photos.put(
                        new JSONObject()
                                .put("name", file.getName())
                                .put("bytes", file.length())
                                .put("time", file.lastModified()));
            } catch (Exception ignored) {
            }
        }
        return photos;
    }

    private File photoFile(String name) {
        if (name == null || !name.matches("keep-[0-9]+\\.jpg")) return null;
        File file = new File(new File(context.getFilesDir(), "keep"), name);
        try {
            String root = new File(context.getFilesDir(), "keep").getCanonicalPath();
            if (!file.getCanonicalPath().startsWith(root)) return null;
        } catch (Exception error) {
            return null;
        }
        return file;
    }

    private void runOnUi(Runnable action) throws Exception {
        CountDownLatch done = new CountDownLatch(1);
        ui.post(
                () -> {
                    try {
                        action.run();
                    } finally {
                        done.countDown();
                    }
                });
        done.await(4, TimeUnit.SECONDS);
    }

    private void ensureToken() {
        File file = new File(context.getFilesDir(), "keep-console-token");
        if (file.isFile() && file.length() >= 16) return;
        byte[] bytes = new byte[16];
        new SecureRandom().nextBytes(bytes);
        StringBuilder hex = new StringBuilder();
        for (byte value : bytes) hex.append(String.format(Locale.US, "%02x", value));
        try {
            java.io.FileOutputStream out = new java.io.FileOutputStream(file);
            out.write(hex.toString().getBytes(StandardCharsets.UTF_8));
            out.close();
        } catch (Exception error) {
            Log.w(TAG, "keep token write failed", error);
        }
    }

    private boolean tokenOk(String token) {
        String expected = readToken();
        return expected.length() >= 16 && expected.equals(token);
    }

    private String readToken() {
        File file = new File(context.getFilesDir(), "keep-console-token");
        if (!file.isFile()) return "";
        try {
            return new String(readFile(file), StandardCharsets.UTF_8).trim();
        } catch (Exception error) {
            return "";
        }
    }

    private static String readHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int state = 0;
        while (out.size() < 8192) {
            int value = in.read();
            if (value < 0) break;
            out.write(value);
            if (value == '\r' && (state == 0 || state == 2)) state++;
            else if (value == '\n' && (state == 1 || state == 3)) state++;
            else state = 0;
            if (state == 4) break;
        }
        return out.toString("UTF-8");
    }

    private static byte[] readBody(InputStream in, int length) throws Exception {
        if (length <= 0) return new byte[0];
        if (length > 65536) throw new IllegalStateException("body too large");
        byte[] body = new byte[length];
        int offset = 0;
        while (offset < length) {
            int read = in.read(body, offset, length - offset);
            if (read < 0) break;
            offset += read;
        }
        return body;
    }

    private static byte[] readFile(File file) throws Exception {
        FileInputStream in = new FileInputStream(file);
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[8192];
        int read;
        while ((read = in.read(buffer)) >= 0) out.write(buffer, 0, read);
        in.close();
        return out.toByteArray();
    }

    private static void writeJson(Socket socket, JSONObject json) throws Exception {
        write(socket, 200, "application/json; charset=utf-8", json.toString().getBytes(StandardCharsets.UTF_8));
    }

    private static void write(Socket socket, int code, String type, byte[] body) throws Exception {
        OutputStream out = socket.getOutputStream();
        String reason = code == 200 ? "OK" : code == 401 ? "Unauthorized" : "Not Found";
        String header =
                "HTTP/1.1 "
                        + code
                        + " "
                        + reason
                        + "\r\nContent-Type: "
                        + type
                        + "\r\nContent-Length: "
                        + body.length
                        + "\r\nConnection: close\r\n\r\n";
        out.write(header.getBytes(StandardCharsets.US_ASCII));
        out.write(body);
        out.flush();
    }
}
