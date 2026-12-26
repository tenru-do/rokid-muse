package com.takemako.rokidmuse;

import android.content.Context;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.util.List;

/**
 * Captures Bluetooth playback for ambient reaction.
 * Rokid exposes A2DP input as near-silence, so the source-device relay is used first.
 */
final class BluetoothAudioCapture {
    private static final String TAG = "RokidMuseBt";
    private static final int IN_RATE = 48000;
    private static final int OUT_RATE = VoiceRecorder.SAMPLE_RATE;
    private static final int MIN_BYTES = (int) (OUT_RATE * 2 * 0.35);
    private static final int MIN_PEAK = 800;
    private static final double MIN_RMS = 60.0;

    interface Listener {
        void onRecordLevel(float level);
        void onBluetoothDone(byte[] wavBytes, float seconds);
        void onBluetoothQuiet();
        void onBluetoothError(String message);
    }

    private final Context context;
    private final Listener listener;
    private final CredentialStore store;
    private volatile boolean recording;
    private volatile boolean cancelled;
    private Thread thread;

    BluetoothAudioCapture(Context context, Listener listener) {
        this.context = context.getApplicationContext();
        this.listener = listener;
        this.store = new CredentialStore(this.context);
    }

    boolean isRecording() {
        return recording;
    }

    void setProjection(android.media.projection.MediaProjection projection) {
        // Glasses ROM has no MediaProjection consent screen; source-device relay is used instead.
    }

    synchronized void startAmbient() {
        if (recording) return;
        recording = true;
        cancelled = false;
        thread = new Thread(this::recordLoop, "muse-bt-audio");
        thread.start();
    }

    synchronized void cancel() {
        cancelled = true;
        recording = false;
    }

    private void recordLoop() {
        try {
            BluetoothRelayClient relay = new BluetoothRelayClient(context, store.loadRelayToken());
            List<String> hosts = relay.discoverHosts(2500L);
            long deadline = System.currentTimeMillis() + 12000L;
            boolean relaySeen = relay.anyRelayAlive(hosts);
            BluetoothRelayClient.Clip bestClip = null;
            while (recording && !cancelled && System.currentTimeMillis() < deadline) {
                if (hosts.isEmpty()) hosts = relay.discoverHosts(800L);
                else {
                    List<String> more = relay.discoverHosts(400L);
                    for (String host : more) {
                        if (!hosts.contains(host)) hosts.add(host);
                    }
                }
                if (!hosts.isEmpty()) {
                    relaySeen = true;
                    BluetoothRelayClient.Clip clip = relay.fetchBestClip(hosts);
                    if (clip != null && clip.wav != null && clip.wav.length > 44) {
                        if (bestClip == null || clip.seconds > bestClip.seconds) bestClip = clip;
                        if (clip.seconds >= 4.0f) {
                            recording = false;
                            if (cancelled) return;
                            listener.onRecordLevel(0.7f);
                            listener.onBluetoothDone(clip.wav, clip.seconds);
                            return;
                        }
                    }
                }
                listener.onRecordLevel(relaySeen ? 0.15f : 0.02f);
                Thread.sleep(350L);
            }
            if (cancelled) {
                recording = false;
                return;
            }

            if (bestClip != null && bestClip.seconds >= 0.8f) {
                recording = false;
                if (cancelled) return;
                listener.onRecordLevel(0.7f);
                listener.onBluetoothDone(bestClip.wav, bestClip.seconds);
                return;
            }
            byte[] a2dp = captureA2dpIfLoud();
            recording = false;
            if (cancelled) return;
            if (a2dp != null) {
                float seconds = (a2dp.length - 44) / (float) (OUT_RATE * 2);
                listener.onBluetoothDone(a2dp, seconds);
                return;
            }
            if (!relaySeen) {
                listener.onBluetoothError("送信元の再生音取得が止まっています");
                return;
            }
            listener.onBluetoothQuiet();
        } catch (Exception e) {
            recording = false;
            Log.e(TAG, "Bluetooth capture failed", e);
            listener.onBluetoothError("Bluetooth再生音の取得に失敗しました");
        }
    }

    private byte[] captureA2dpIfLoud() {
        AudioRecord record = null;
        try {
            AudioDeviceInfo a2dp = findA2dpInput();
            record = openA2dp(a2dp);
            if (record == null) return null;
            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream(IN_RATE * 4 * 3);
            byte[] chunk = new byte[4096];
            int peakAbs = 0;
            long deadline = System.currentTimeMillis() + 2500L;
            record.startRecording();
            while (recording && !cancelled && System.currentTimeMillis() < deadline) {
                int read = record.read(chunk, 0, chunk.length);
                if (read > 0) {
                    pcmOut.write(chunk, 0, read);
                    int chunkPeak = peak(chunk, read);
                    if (chunkPeak > peakAbs) peakAbs = chunkPeak;
                } else if (read < 0) {
                    break;
                }
            }
            try {
                record.stop();
            } catch (Exception ignored) {
            }
            byte[] stereo = pcmOut.toByteArray();
            byte[] mono48 = downmixStereo(stereo);
            double rms = rms(mono48);
            Log.i(
                    TAG,
                    "Bluetooth captured source=a2dp bytes="
                            + stereo.length
                            + " peak="
                            + peakAbs
                            + " rms="
                            + Math.round(rms));
            if (stereo.length < IN_RATE || peakAbs < MIN_PEAK || rms < MIN_RMS) return null;
            byte[] mono16 = resample48to16(mono48);
            if (mono16.length < MIN_BYTES) return null;
            return VoiceRecorder.wrapWav(mono16);
        } catch (Exception e) {
            Log.w(TAG, "A2DP fallback unavailable", e);
            return null;
        } finally {
            if (record != null) {
                try {
                    record.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private AudioDeviceInfo findA2dpInput() {
        try {
            AudioManager audioManager = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audioManager == null) return null;
            for (AudioDeviceInfo device : audioManager.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                if (device != null
                        && device.isSource()
                        && device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP) {
                    return device;
                }
            }
        } catch (Exception e) {
            Log.w(TAG, "cannot enumerate A2DP input", e);
        }
        return null;
    }

    private AudioRecord openA2dp(AudioDeviceInfo a2dp) {
        try {
            int minBuf =
                    AudioRecord.getMinBufferSize(
                            IN_RATE,
                            AudioFormat.CHANNEL_IN_STEREO,
                            AudioFormat.ENCODING_PCM_16BIT);
            AudioRecord record =
                    new AudioRecord(
                            MediaRecorder.AudioSource.DEFAULT,
                            IN_RATE,
                            AudioFormat.CHANNEL_IN_STEREO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            Math.max(minBuf * 2, IN_RATE * 4));
            if (record.getState() != AudioRecord.STATE_INITIALIZED) {
                record.release();
                return null;
            }
            if (a2dp != null) record.setPreferredDevice(a2dp);
            return record;
        } catch (Exception e) {
            Log.w(TAG, "A2DP capture init failed: " + e.getMessage());
            return null;
        }
    }

    private static byte[] downmixStereo(byte[] stereo) {
        int frames = stereo.length / 4;
        byte[] mono = new byte[frames * 2];
        for (int i = 0; i < frames; i++) {
            int left = sampleAt(stereo, i * 4);
            int right = sampleAt(stereo, i * 4 + 2);
            int mixed = (left + right) / 2;
            mono[i * 2] = (byte) (mixed & 0xff);
            mono[i * 2 + 1] = (byte) ((mixed >> 8) & 0xff);
        }
        return mono;
    }

    private static byte[] resample48to16(byte[] mono48) {
        int inSamples = mono48.length / 2;
        int outSamples = inSamples / 3;
        byte[] out = new byte[outSamples * 2];
        for (int i = 0; i < outSamples; i++) {
            int sample = sampleAt(mono48, i * 6);
            out[i * 2] = (byte) (sample & 0xff);
            out[i * 2 + 1] = (byte) ((sample >> 8) & 0xff);
        }
        return out;
    }

    private static int sampleAt(byte[] pcm, int offset) {
        int lo = pcm[offset] & 0xff;
        int hi = pcm[offset + 1];
        return (short) ((hi << 8) | lo);
    }

    private static int peak(byte[] pcm, int len) {
        int samples = len / 2;
        int peak = 0;
        for (int i = 0; i < samples; i++) {
            int a = Math.abs(sampleAt(pcm, i * 2));
            if (a > peak) peak = a;
        }
        return peak;
    }

    private static double rms(byte[] pcm) {
        int samples = pcm.length / 2;
        if (samples <= 0) return 0;
        double sum = 0;
        for (int i = 0; i < samples; i++) {
            double sample = sampleAt(pcm, i * 2);
            sum += sample * sample;
        }
        return Math.sqrt(sum / samples);
    }
}
