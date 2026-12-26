package com.takemako.rokidmuse;

import android.content.Context;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.util.Base64;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.security.cert.X509Certificate;
import java.util.LinkedHashSet;
import javax.crypto.Mac;
import javax.crypto.spec.SecretKeySpec;
import javax.net.ssl.HttpsURLConnection;
import javax.net.ssl.SSLContext;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;
import org.json.JSONObject;

/** Reads the same phone secretary snapshots that 電脳秘書ロキ shows on the glasses. */
final class LokiHealthClient {
    private static final String TAG = "RokidMuseHud";

    static final class Snapshot {
        final String compact;
        final JSONObject energy;
        final String host;
        final long time;
        final String source;

        Snapshot(String compact, JSONObject energy, String host, long time, String source) {
            this.compact = compact == null ? "" : compact;
            this.energy = energy;
            this.host = host == null ? "" : host;
            this.time = time;
            this.source = source == null ? "" : source;
        }
    }

    private final Context context;
    private final CredentialStore store;
    private String cachedHost = "";
    private String cachedPin = "";

    LokiHealthClient(Context context, CredentialStore store) {
        this.context = context.getApplicationContext();
        this.store = store;
    }

    Snapshot fetch() {
        JSONObject json = fetchJson("health");
        if (json == null || (!json.has("compact") && !json.has("energy"))) return null;
        return new Snapshot(
                json.optString("compact", ""),
                json.optJSONObject("energy"),
                cachedHost,
                json.optLong("time", 0L),
                json.optString("source", ""));
    }

    JSONObject fetchJson(String path) {
        if (!allowedPath(path)) return null;
        String token = store.loadLokiBridgeToken();
        if (token.length() < 16) return null;
        LinkedHashSet<String> preferred = new LinkedHashSet<>();
        addHost(preferred, cachedHost);
        addHost(preferred, store.loadLokiPhoneHost());
        addHost(preferred, wifiGateway());
        for (String host : preferred) {
            JSONObject json = fetchJsonFromHost(host, token, path);
            if (json != null) {
                cachedHost = host;
                store.saveLokiPhoneHost(host);
                return json;
            }
        }
        for (String host : hostCandidates()) {
            if (preferred.contains(host)) continue;
            if (!probeHost(host)) continue;
            JSONObject json = fetchJsonFromHost(host, token, path);
            if (json != null) {
                cachedHost = host;
                store.saveLokiPhoneHost(host);
                return json;
            }
        }
        return null;
    }

    JSONObject postJson(String path, String json) {
        if (!"recorder_photo".equals(path) || json == null) return null;
        return postToHosts(path, json, "application/json; charset=UTF-8", 15000);
    }

    JSONObject postForm(String path, String form) {
        if (!"media_seek".equals(path) || form == null) return null;
        return postToHosts(path, form, "application/x-www-form-urlencoded; charset=UTF-8", 5000);
    }

    private JSONObject postToHosts(String path, String body, String contentType, int readTimeoutMs) {
        String token = store.loadLokiBridgeToken();
        if (token.length() < 16) return null;
        LinkedHashSet<String> preferred = new LinkedHashSet<>();
        addHost(preferred, cachedHost);
        addHost(preferred, store.loadLokiPhoneHost());
        addHost(preferred, wifiGateway());
        for (String host : preferred) {
            JSONObject json = postToHost(host, token, path, body, contentType, readTimeoutMs);
            if (json != null) {
                cachedHost = host;
                store.saveLokiPhoneHost(host);
                return json;
            }
        }
        for (String host : hostCandidates()) {
            if (preferred.contains(host)) continue;
            if (!probeHost(host)) continue;
            JSONObject json = postToHost(host, token, path, body, contentType, readTimeoutMs);
            if (json != null) {
                cachedHost = host;
                store.saveLokiPhoneHost(host);
                return json;
            }
        }
        return null;
    }

    static String encode(String value) {
        try {
            return URLEncoder.encode(value == null ? "" : value, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    private static boolean allowedPath(String path) {
        if (path == null || path.length() > 520) return false;
        int split = path.indexOf('?');
        String name = split < 0 ? path : path.substring(0, split);
        String query = split < 0 ? "" : path.substring(split + 1);
        if (!name.matches(
                "health|weather|today|schedule|news|mail|morning|transit|radio_state|media_sessions|navigation_places|navigation_start|navigation_action|navigation_routes|navigation_hud|navigation_calendar|photo_import|photo_deletions")) {
            return false;
        }
        return query.isEmpty() || query.matches("[A-Za-z0-9_=&%+.,:*-]{0,500}");
    }

    private boolean probeHost(String host) {
        HttpURLConnection probe = null;
        try {
            URL url = new URL("http://" + host + ":8765/tls-auth");
            probe = (HttpURLConnection) url.openConnection();
            probe.setConnectTimeout(350);
            probe.setReadTimeout(350);
            probe.setInstanceFollowRedirects(false);
            return probe.getResponseCode() == 200;
        } catch (Exception e) {
            return false;
        } finally {
            if (probe != null) probe.disconnect();
        }
    }

    private JSONObject fetchJsonFromHost(String host, String token, String path) {
        HttpsURLConnection conn = null;
        try {
            String pin = resolvePin(host, token);
            if (pin.isEmpty()) return null;
            URL url = new URL("https://" + host + ":8766/" + path);
            conn = (HttpsURLConnection) url.openConnection();
            pinHttps(conn, pin);
            conn.setConnectTimeout(1800);
            conn.setReadTimeout(readTimeoutMs(path));
            conn.setRequestProperty("X-Roki-Token", token);
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return null;
            return new JSONObject(readAll(in));
        } catch (Exception e) {
            Log.w(TAG, "loki fetch failed host=" + host + " path=" + path);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private JSONObject postToHost(
            String host, String token, String path, String body, String contentType, int readTimeoutMs) {
        HttpsURLConnection conn = null;
        try {
            String pin = resolvePin(host, token);
            if (pin.isEmpty()) return null;
            URL url = new URL("https://" + host + ":8766/" + path);
            conn = (HttpsURLConnection) url.openConnection();
            pinHttps(conn, pin);
            conn.setConnectTimeout(1800);
            conn.setReadTimeout(readTimeoutMs);
            conn.setRequestMethod("POST");
            conn.setDoOutput(true);
            conn.setRequestProperty("X-Roki-Token", token);
            conn.setRequestProperty("Content-Type", contentType);
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            OutputStream out = conn.getOutputStream();
            out.write(bytes);
            out.close();
            int code = conn.getResponseCode();
            InputStream in = code >= 400 ? conn.getErrorStream() : conn.getInputStream();
            if (in == null) return null;
            return new JSONObject(readAll(in));
        } catch (Exception e) {
            Log.w(TAG, "loki post failed host=" + host + " path=" + path);
            return null;
        } finally {
            if (conn != null) conn.disconnect();
        }
    }

    private static int readTimeoutMs(String path) {
        if (path.startsWith("navigation_start") || path.startsWith("navigation_routes")) return 70000;
        if (path.startsWith("news")
                || path.startsWith("morning")
                || path.startsWith("transit")
                || path.startsWith("navigation_")) {
            return 8000;
        }
        return 3500;
    }

    private String resolvePin(String host, String token) throws Exception {
        String stored = store.loadLokiBridgePin();
        if (stored.length() == 64) {
            cachedPin = stored;
            return stored;
        }
        if (cachedPin.length() == 64 && host.equals(cachedHost)) return cachedPin;
        HttpURLConnection probe = null;
        try {
            URL url = new URL("http://" + host + ":8765/tls-auth");
            probe = (HttpURLConnection) url.openConnection();
            probe.setConnectTimeout(1500);
            probe.setReadTimeout(1500);
            probe.setInstanceFollowRedirects(false);
            if (probe.getResponseCode() != 200) return "";
            JSONObject proof = new JSONObject(readAll(probe.getInputStream()));
            String fingerprint = normalizePin(proof.optString("fingerprint", ""));
            if (!verifies(token, fingerprint, proof.optString("proof", ""))) return "";
            cachedPin = fingerprint;
            return fingerprint;
        } finally {
            if (probe != null) probe.disconnect();
        }
    }

    private LinkedHashSet<String> hostCandidates() {
        LinkedHashSet<String> hosts = new LinkedHashSet<>();
        addHost(hosts, cachedHost);
        addHost(hosts, store.loadLokiPhoneHost());
        addHost(hosts, wifiGateway());
        String local = wifiLocalIp();
        addNearby(hosts, local);
        addHost(hosts, "192.168.43.1");
        return hosts;
    }

    private void addNearby(LinkedHashSet<String> hosts, String ip) {
        if (ip == null) return;
        int dot = ip.lastIndexOf('.');
        if (dot <= 0) return;
        int last;
        try {
            last = Integer.parseInt(ip.substring(dot + 1));
        } catch (Exception e) {
            return;
        }
        String prefix = ip.substring(0, dot + 1);
        for (int distance = 1; distance <= 12; distance++) {
            if (last - distance >= 1) addHost(hosts, prefix + (last - distance));
            if (last + distance <= 254) addHost(hosts, prefix + (last + distance));
        }
    }

    private static void addHost(LinkedHashSet<String> hosts, String host) {
        if (host == null) return;
        String trim = host.trim();
        if (trim.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) hosts.add(trim);
    }

    private String wifiLocalIp() {
        try {
            WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null) return "";
            WifiInfo info = wifi.getConnectionInfo();
            int ip = info != null ? info.getIpAddress() : 0;
            if (ip == 0) return "";
            return String.format(
                    "%d.%d.%d.%d", ip & 0xff, ip >> 8 & 0xff, ip >> 16 & 0xff, ip >> 24 & 0xff);
        } catch (Exception e) {
            return "";
        }
    }

    private String wifiGateway() {
        try {
            WifiManager wifi = (WifiManager) context.getSystemService(Context.WIFI_SERVICE);
            if (wifi == null || wifi.getDhcpInfo() == null) return "";
            int ip = wifi.getDhcpInfo().gateway;
            if (ip == 0) return "";
            return String.format(
                    "%d.%d.%d.%d", ip & 0xff, ip >> 8 & 0xff, ip >> 16 & 0xff, ip >> 24 & 0xff);
        } catch (Exception e) {
            return "";
        }
    }

    private static void pinHttps(HttpsURLConnection conn, final String pin) throws Exception {
        X509TrustManager trust =
                new X509TrustManager() {
                    @Override
                    public void checkClientTrusted(X509Certificate[] chain, String authType) {}

                    @Override
                    public void checkServerTrusted(X509Certificate[] chain, String authType)
                            throws java.security.cert.CertificateException {
                        try {
                            if (chain == null
                                    || chain.length == 0
                                    || !fingerprint(chain[0].getEncoded()).equals(pin)) {
                                throw new java.security.cert.CertificateException("pin mismatch");
                            }
                            chain[0].checkValidity();
                        } catch (java.security.cert.CertificateException e) {
                            throw e;
                        } catch (Exception e) {
                            throw new java.security.cert.CertificateException(e);
                        }
                    }

                    @Override
                    public X509Certificate[] getAcceptedIssuers() {
                        return new X509Certificate[0];
                    }
                };
        SSLContext ssl = SSLContext.getInstance("TLS");
        ssl.init(null, new TrustManager[] {trust}, new SecureRandom());
        conn.setSSLSocketFactory(ssl.getSocketFactory());
        conn.setHostnameVerifier(
                (hostname, session) -> {
                    try {
                        X509Certificate peer = (X509Certificate) session.getPeerCertificates()[0];
                        peer.checkValidity();
                        return fingerprint(peer.getEncoded()).equals(pin);
                    } catch (Exception e) {
                        return false;
                    }
                });
    }

    private static boolean verifies(String token, String fingerprint, String signature)
            throws Exception {
        Mac mac = Mac.getInstance("HmacSHA256");
        mac.init(new SecretKeySpec(token.getBytes(StandardCharsets.UTF_8), "HmacSHA256"));
        String proof =
                Base64.encodeToString(
                        mac.doFinal(("LOKI-TLS-v1:" + fingerprint).getBytes(StandardCharsets.US_ASCII)),
                        Base64.NO_WRAP);
        return MessageDigest.isEqual(
                proof.getBytes(StandardCharsets.US_ASCII),
                signature.getBytes(StandardCharsets.US_ASCII));
    }

    private static String fingerprint(byte[] certificate) throws Exception {
        byte[] digest = MessageDigest.getInstance("SHA-256").digest(certificate);
        StringBuilder out = new StringBuilder();
        for (byte value : digest) out.append(String.format("%02x", value & 255));
        return out.toString();
    }

    private static String normalizePin(String value) {
        String pin = value == null ? "" : value.replace(":", "").replace(" ", "").trim().toLowerCase();
        return pin.matches("[a-f0-9]{64}") ? pin : "";
    }

    private static String readAll(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[1024];
        int n;
        while ((n = in.read(buf)) != -1) {
            if (out.size() + n > 512 * 1024) throw new IllegalStateException("loki payload too large");
            out.write(buf, 0, n);
        }
        return out.toString("UTF-8");
    }
}
