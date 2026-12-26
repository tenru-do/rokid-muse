package com.takemako.rokidmuserelay;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.Service;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioPlaybackCaptureConfiguration;
import android.media.AudioRecord;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.IBinder;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

public final class CaptureService extends Service {
    static final String ACTION_START = "com.takemako.rokidmuserelay.START";
    static final String ACTION_STOP = "com.takemako.rokidmuserelay.STOP";
    static final String EXTRA_RESULT_CODE = "result_code";
    static final String EXTRA_RESULT_DATA = "result_data";
    private static final String TAG = "MuseBtRelay";
    private static final String CHANNEL_ID = "muse_bt_relay";
    private static final int SAMPLE_RATE_IN = 48000;
    private static final int SAMPLE_RATE_OUT = 16000;
    private static final int RING_BYTES = SAMPLE_RATE_OUT * 2 * 8;
    private static final int MIN_PEAK = 800;
    private static final double MIN_RMS = 60.0;
    private static volatile boolean active;

    private final Object ringLock = new Object();
    private final byte[] ring = new byte[RING_BYTES];
    private int ringPos;
    private int ringFilled;
    private volatile boolean running;
    private MediaProjection projection;
    private AudioRecord recorder;
    private Thread captureThread;
    private Thread httpThread;
    private Thread beaconThread;
    private ServerSocket serverSocket;

    static boolean isActive() {
        return active;
    }

    @Override
    public IBinder onBind(Intent intent) {
        return null;
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        if (intent != null && ACTION_STOP.equals(intent.getAction())) {
            stopSelf();
            return START_NOT_STICKY;
        }
        startInForeground();
        if (running) return START_STICKY;
        int resultCode = intent == null ? 0 : intent.getIntExtra(EXTRA_RESULT_CODE, 0);
        Intent data =
                intent == null ? null : (Intent) intent.getParcelableExtra(EXTRA_RESULT_DATA);
        if (resultCode == 0 || data == null) {
            stopSelf();
            return START_NOT_STICKY;
        }
        try {
            MediaProjectionManager manager =
                    (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
            projection = manager.getMediaProjection(resultCode, data);
            if (projection == null) throw new IllegalStateException("projection missing");
            recorder = createRecorder();
            running = true;
            active = true;
            captureThread = new Thread(this::captureLoop, "muse-bt-capture");
            httpThread = new Thread(this::httpLoop, "muse-bt-http");
            beaconThread = new Thread(this::beaconLoop, "muse-bt-beacon");
            captureThread.start();
            httpThread.start();
            beaconThread.start();
        } catch (Exception e) {
            Log.e(TAG, "capture start failed", e);
            stopSelf();
        }
        return START_STICKY;
    }

    @Override
    public void onDestroy() {
        running = false;
        active = false;
        if (serverSocket != null) {
            try {
                serverSocket.close();
            } catch (Exception ignored) {
            }
        }
        if (recorder != null) {
            try {
                recorder.stop();
            } catch (Exception ignored) {
            }
            recorder.release();
            recorder = null;
        }
        if (projection != null) {
            projection.stop();
            projection = null;
        }
        super.onDestroy();
    }

    private void startInForeground() {
        NotificationManager manager = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            NotificationChannel channel =
                    new NotificationChannel(CHANNEL_ID, "Muse Bluetooth", NotificationManager.IMPORTANCE_LOW);
            manager.createNotificationChannel(channel);
        }
        Notification.Builder builder =
                Build.VERSION.SDK_INT >= 26
                        ? new Notification.Builder(this, CHANNEL_ID)
                        : new Notification.Builder(this);
        Notification notification =
                builder.setContentTitle("Muse Bluetooth")
                        .setContentText("再生音をグラスへ渡しています")
                        .setSmallIcon(android.R.drawable.ic_btn_speak_now)
                        .build();
        if (Build.VERSION.SDK_INT >= 29) {
            startForeground(18765, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            startForeground(18765, notification);
        }
    }

    private AudioRecord createRecorder() {
        int minBuf =
                AudioRecord.getMinBufferSize(
                        SAMPLE_RATE_IN, AudioFormat.CHANNEL_IN_STEREO, AudioFormat.ENCODING_PCM_16BIT);
        AudioPlaybackCaptureConfiguration configuration =
                new AudioPlaybackCaptureConfiguration.Builder(projection)
                        .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                        .addMatchingUsage(AudioAttributes.USAGE_GAME)
                        .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                        .build();
        AudioFormat format =
                new AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(SAMPLE_RATE_IN)
                        .setChannelMask(AudioFormat.CHANNEL_IN_STEREO)
                        .build();
        AudioRecord record =
                new AudioRecord.Builder()
                        .setAudioFormat(format)
                        .setBufferSizeInBytes(Math.max(minBuf * 2, 65536))
                        .setAudioPlaybackCaptureConfig(configuration)
                        .build();
        if (record.getState() != AudioRecord.STATE_INITIALIZED) {
            record.release();
            throw new IllegalStateException("AudioRecord init failed");
        }
        return record;
    }

    private void captureLoop() {
        short[] input = new short[4800];
        recorder.startRecording();
        while (running) {
            int read = recorder.read(input, 0, input.length);
            if (read <= 0) continue;
            ByteArrayOutputStream mono16 = new ByteArrayOutputStream(read);
            for (int i = 0; i + 5 < read; i += 6) {
                int mixed = (input[i] + input[i + 1]) / 2;
                mono16.write(mixed & 0xff);
                mono16.write((mixed >> 8) & 0xff);
            }
            appendRing(mono16.toByteArray());
        }
    }

    private void appendRing(byte[] pcm) {
        synchronized (ringLock) {
            for (int i = 0; i < pcm.length; i++) {
                ring[ringPos] = pcm[i];
                ringPos = (ringPos + 1) % RING_BYTES;
                if (ringFilled < RING_BYTES) ringFilled++;
            }
        }
    }

    private byte[] snapshotRing() {
        synchronized (ringLock) {
            byte[] out = new byte[ringFilled];
            int start = (ringPos - ringFilled + RING_BYTES) % RING_BYTES;
            for (int i = 0; i < ringFilled; i++) {
                out[i] = ring[(start + i) % RING_BYTES];
            }
            return out;
        }
    }

    private void beaconLoop() {
        DatagramSocket socket = null;
        try {
            socket = new DatagramSocket();
            socket.setBroadcast(true);
            byte[] payload = "MUSERELAY1 18765".getBytes(StandardCharsets.US_ASCII);
            InetAddress[] targets =
                    new InetAddress[] {
                        InetAddress.getByName("255.255.255.255")
                    };
            while (running) {
                for (InetAddress target : targets) {
                    try {
                        socket.send(new DatagramPacket(payload, payload.length, target, 18766));
                    } catch (Exception ignored) {
                    }
                }
                Thread.sleep(700L);
            }
        } catch (Exception e) {
            Log.w(TAG, "beacon failed", e);
        } finally {
            if (socket != null) socket.close();
        }
    }

    private void httpLoop() {
        try {
            serverSocket = new ServerSocket(18765);
            while (running) {
                Socket client = serverSocket.accept();
                handleClient(client);
            }
        } catch (Exception e) {
            if (running) Log.w(TAG, "http loop ended", e);
        }
    }

    private void handleClient(Socket client) {
        try {
            client.setSoTimeout(3000);
            InputStream in = client.getInputStream();
            OutputStream out = client.getOutputStream();
            String request = readHeaders(in);
            String token = loadToken();
            if (!tokenAuthorized(request, token)) {
                writeResponse(out, 403, "text/plain", "forbidden".getBytes(StandardCharsets.US_ASCII));
                return;
            }
            if (request.startsWith("GET /status")) {
                byte[] pcm = snapshotRing();
                String body =
                        "{\"active\":true,\"bytes\":"
                                + pcm.length
                                + ",\"peak\":"
                                + peak(pcm)
                                + ",\"rms\":"
                                + Math.round(rms(pcm))
                                + "}";
                writeResponse(out, 200, "application/json", body.getBytes(StandardCharsets.UTF_8));
                return;
            }
            if (request.startsWith("GET /clip")) {
                byte[] pcm = snapshotRing();
                if (pcm.length < SAMPLE_RATE_OUT || peak(pcm) < MIN_PEAK || rms(pcm) < MIN_RMS) {
                    writeResponse(out, 204, "text/plain", new byte[0]);
                    return;
                }
                writeResponse(out, 200, "audio/wav", wrapWav(pcm));
                Log.i(TAG, "clip served bytes=" + pcm.length + " peak=" + peak(pcm));
                return;
            }
            writeResponse(out, 404, "text/plain", "missing".getBytes(StandardCharsets.US_ASCII));
        } catch (Exception e) {
            Log.w(TAG, "client failed", e);
        } finally {
            try {
                client.close();
            } catch (Exception ignored) {
            }
        }
    }

    private static boolean tokenAuthorized(String request, String token) {
        if (token == null || token.length() < 16 || request == null) return false;
        String[] lines = request.split("\r\n");
        for (int i = 1; i < lines.length; i++) {
            int split = lines[i].indexOf(':');
            if (split <= 0) continue;
            String name = lines[i].substring(0, split).trim();
            String value = lines[i].substring(split + 1).trim();
            if ("X-Muse-Token".equalsIgnoreCase(name) && token.equals(value)) return true;
        }
        return false;
    }

    private String loadToken() {
        try {
            File file = new File(getFilesDir(), "bt-relay-token");
            if (!file.exists()) return "";
            byte[] raw = new byte[(int) file.length()];
            java.io.FileInputStream in = new java.io.FileInputStream(file);
            int read = in.read(raw);
            in.close();
            if (read <= 0) return "";
            return new String(raw, 0, read, StandardCharsets.UTF_8).trim();
        } catch (Exception e) {
            return "";
        }
    }

    private static String readHeaders(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        int prev = 0;
        int matched = 0;
        while (matched < 4) {
            int value = in.read();
            if (value < 0) break;
            out.write(value);
            if ((matched == 0 || matched == 2) && value == '\r') matched++;
            else if ((matched == 1 || matched == 3) && value == '\n') matched++;
            else matched = 0;
            prev = value;
            if (out.size() > 8192) break;
        }
        return out.toString("UTF-8");
    }

    private static void writeResponse(OutputStream out, int code, String type, byte[] body)
            throws Exception {
        String reason = code == 200 ? "OK" : (code == 204 ? "No Content" : "Error");
        String headers =
                "HTTP/1.1 "
                        + code
                        + " "
                        + reason
                        + "\r\nContent-Type: "
                        + type
                        + "\r\nContent-Length: "
                        + body.length
                        + "\r\nConnection: close\r\n\r\n";
        out.write(headers.getBytes(StandardCharsets.US_ASCII));
        if (body.length > 0) out.write(body);
        out.flush();
    }

    private static byte[] wrapWav(byte[] pcm) {
        ByteBuffer buf = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(36 + pcm.length);
        buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(16);
        buf.putShort((short) 1);
        buf.putShort((short) 1);
        buf.putInt(SAMPLE_RATE_OUT);
        buf.putInt(SAMPLE_RATE_OUT * 2);
        buf.putShort((short) 2);
        buf.putShort((short) 16);
        buf.put("data".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(pcm.length);
        buf.put(pcm);
        return buf.array();
    }

    private static int peak(byte[] pcm) {
        int peak = 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            int abs = Math.abs(sample);
            if (abs > peak) peak = abs;
        }
        return peak;
    }

    private static double rms(byte[] pcm) {
        int samples = pcm.length / 2;
        if (samples <= 0) return 0;
        double sum = 0;
        for (int i = 0; i + 1 < pcm.length; i += 2) {
            int sample = (short) ((pcm[i] & 0xff) | (pcm[i + 1] << 8));
            sum += (double) sample * sample;
        }
        return Math.sqrt(sum / samples);
    }
}
