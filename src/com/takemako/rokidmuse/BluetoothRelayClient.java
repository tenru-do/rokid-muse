package com.takemako.rokidmuse;

import android.content.Context;
import android.net.wifi.WifiManager;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.HttpURLConnection;
import java.net.InetAddress;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;

/** Finds the source-device playback relay on the LAN and fetches the latest Bluetooth clip. */
final class BluetoothRelayClient {
    private static final String TAG = "RokidMuseBt";
    static final int DISCOVERY_PORT = 18766;
    static final int HTTP_PORT = 18765;
    private static final String BEACON_PREFIX = "MUSERELAY1 ";

    private final Context context;
    private final String token;

    BluetoothRelayClient(Context context, String token) {
        this.context = context.getApplicationContext();
        this.token = token == null ? "" : token.trim();
    }

    static final class Clip {
        final byte[] wav;
        final float seconds;

        Clip(byte[] wav, float seconds) {
            this.wav = wav;
            this.seconds = seconds;
        }
    }

    String discoverHost(long timeoutMs) {
        List<String> hosts = discoverHosts(timeoutMs);
        return hosts.isEmpty() ? null : hosts.get(0);
    }

    List<String> discoverHosts(long timeoutMs) {
        WifiManager.MulticastLock lock = null;
        DatagramSocket socket = null;
        Set<String> hosts = new LinkedHashSet<>();
        try {
            WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifi != null) {
                lock = wifi.createMulticastLock("muse-bt-relay");
                lock.setReferenceCounted(false);
                lock.acquire();
            }
            socket = new DatagramSocket(DISCOVERY_PORT);
            socket.setBroadcast(true);
            socket.setSoTimeout(400);
            long deadline = System.currentTimeMillis() + timeoutMs;
            byte[] buf = new byte[128];
            while (System.currentTimeMillis() < deadline) {
                try {
                    DatagramPacket packet = new DatagramPacket(buf, buf.length);
                    socket.receive(packet);
                    String text = new String(packet.getData(), 0, packet.getLength(), StandardCharsets.US_ASCII).trim();
                    if (!text.startsWith(BEACON_PREFIX)) continue;
                    String host = packet.getAddress().getHostAddress();
                    if (host != null && hosts.add(host)) {
                        Log.i(TAG, "Bluetooth relay found host=" + host);
                    }
                } catch (Exception ignored) {
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "Bluetooth relay discovery failed", e);
        } finally {
            if (socket != null) socket.close();
            if (lock != null && lock.isHeld()) lock.release();
        }
        return new ArrayList<>(hosts);
    }

    Clip fetchBestClip(List<String> hosts) {
        if (hosts == null || hosts.isEmpty()) return null;
        Clip best = null;
        for (String host : hosts) {
            Clip clip = fetchClip(host);
            if (clip == null) continue;
            if (best == null || clip.seconds > best.seconds) best = clip;
        }
        return best;
    }

    boolean anyRelayAlive(List<String> hosts) {
        if (hosts == null) return false;
        for (String host : hosts) {
            if (relayAlive(host)) return true;
        }
        return false;
    }

    Clip fetchClip(String host) {
        if (host == null || host.isEmpty() || token.isEmpty()) return null;
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + HTTP_PORT + "/clip");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1500);
            conn.setReadTimeout(4000);
            conn.setRequestProperty("X-Muse-Token", token);
            int code = conn.getResponseCode();
            if (code == 204) return null;
            if (code != 200) {
                Log.w(TAG, "Bluetooth relay clip status=" + code);
                return null;
            }
            InputStream in = conn.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            int read;
            while ((read = in.read(buf)) > 0) out.write(buf, 0, read);
            byte[] wav = trimSilence(out.toByteArray());
            if (wav == null || wav.length < 44 + VoiceRecorder.SAMPLE_RATE) return null;
            float seconds = (wav.length - 44) / (float) (VoiceRecorder.SAMPLE_RATE * 2);
            Log.i(TAG, "Bluetooth relay clip bytes=" + wav.length + " seconds=" + seconds);
            return new Clip(wav, seconds);
        } catch (Exception e) {
            Log.w(TAG, "Bluetooth relay clip fetch failed: " + e.getMessage());
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static byte[] trimSilence(byte[] wav) {
        if (wav == null || wav.length <= 44) return null;
        int start = 44;
        int end = wav.length;
        int threshold = 280;
        while (start + 1 < end) {
            int sample = (short) ((wav[start] & 0xff) | (wav[start + 1] << 8));
            if (Math.abs(sample) >= threshold) break;
            start += 2;
        }
        while (end - 2 >= start) {
            int sample = (short) ((wav[end - 2] & 0xff) | (wav[end - 1] << 8));
            if (Math.abs(sample) >= threshold) break;
            end -= 2;
        }
        int pad = VoiceRecorder.SAMPLE_RATE * 2 / 2;
        start = Math.max(44, start - pad);
        end = Math.min(wav.length, end + pad);
        if (end - start < VoiceRecorder.SAMPLE_RATE) return null;
        byte[] pcm = new byte[end - start];
        System.arraycopy(wav, start, pcm, 0, pcm.length);
        return VoiceRecorder.wrapWav(pcm);
    }

    boolean relayAlive(String host) {
        if (host == null || host.isEmpty() || token.isEmpty()) return false;
        HttpURLConnection conn = null;
        try {
            URL url = new URL("http://" + host + ":" + HTTP_PORT + "/status");
            conn = (HttpURLConnection) url.openConnection();
            conn.setConnectTimeout(1200);
            conn.setReadTimeout(1200);
            conn.setRequestProperty("X-Muse-Token", token);
            return conn.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }
}
