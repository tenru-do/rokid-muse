package com.takemako.rokidmuse;

import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;
import android.util.Log;
import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Records 16kHz 16-bit mono PCM audio from Rokid Glasses microphone and wraps it into WAV. */
final class VoiceRecorder {
    private static final String TAG = "RokidMuseRec";
    static final int SAMPLE_RATE = 16000;
    private static final int MAX_BYTES = SAMPLE_RATE * 2 * 15; // 15 seconds
    private static final int MIN_BYTES = (int) (SAMPLE_RATE * 2 * 0.35); // 0.35 seconds

    interface Listener {
        void onRecordLevel(float level);
        void onRecordDone(byte[] wavBytes, float seconds, boolean ambient);
        void onAmbientQuiet();
        void onConversationIdle();
        void onRecordError(String message);
    }

    private final Listener listener;
    private volatile boolean recording;
    private volatile boolean cancelled;
    private volatile boolean ambientTake;
    private volatile boolean conversationTake;
    private volatile int takeMaxBytes = MAX_BYTES;
    private Thread thread;

    VoiceRecorder(Listener listener) {
        this.listener = listener;
    }

    boolean isRecording() {
        return recording;
    }

    synchronized void start() {
        begin(MAX_BYTES, false, false);
    }

    synchronized void startAmbient() {
        begin(SAMPLE_RATE * 2 * 8, true, false);
    }

    synchronized void startConversation() {
        begin(SAMPLE_RATE * 2 * 12, false, true);
    }

    private synchronized void begin(int maxBytes, boolean ambient, boolean conversation) {
        if (recording) return;
        takeMaxBytes = Math.max(MIN_BYTES, Math.min(SAMPLE_RATE * 2 * 15, maxBytes));
        ambientTake = ambient;
        conversationTake = conversation;
        recording = true;
        cancelled = false;
        thread = new Thread(this::recordLoop, "muse-recorder");
        thread.start();
    }

    synchronized void stopAndSend() {
        recording = false;
    }

    synchronized void cancel() {
        cancelled = true;
        recording = false;
    }

    private void recordLoop() {
        AudioRecord audioRecord = null;
        try {
            int minBuf =
                    AudioRecord.getMinBufferSize(
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT);
            int bufSize = Math.max(minBuf * 2, SAMPLE_RATE / 2);

            // Rokid Glasses (RV101) outputs silence on VOICE_RECOGNITION; always use MIC first.
            audioRecord = createAudioRecord(MediaRecorder.AudioSource.MIC, bufSize);
            if (audioRecord == null) {
                audioRecord = createAudioRecord(MediaRecorder.AudioSource.DEFAULT, bufSize);
            }
            if (audioRecord == null) {
                recording = false;
                listener.onRecordError("マイク初期化に失敗しました");
                return;
            }

            ByteArrayOutputStream pcmOut = new ByteArrayOutputStream(SAMPLE_RATE * 2 * 4);
            byte[] chunk = new byte[3200]; // 100ms
            int peakAbs = 0;
            boolean conversation = conversationTake;
            boolean heardSpeech = false;
            long startedAt = System.currentTimeMillis();
            long lastVoiceAt = startedAt;
            audioRecord.startRecording();

            while (recording && pcmOut.size() < takeMaxBytes) {
                int read = audioRecord.read(chunk, 0, Math.min(chunk.length, takeMaxBytes - pcmOut.size()));
                if (read > 0) {
                    pcmOut.write(chunk, 0, read);
                    int chunkPeak = computePeak(chunk, read);
                    if (chunkPeak > peakAbs) peakAbs = chunkPeak;
                    listener.onRecordLevel(computeRms(chunk, read));
                    if (conversation) {
                        long now = System.currentTimeMillis();
                        if (chunkPeak >= 700) {
                            heardSpeech = true;
                            lastVoiceAt = now;
                        }
                        long spokenMs = pcmOut.size() * 1000L / (SAMPLE_RATE * 2);
                        if (heardSpeech && spokenMs >= 900L && now - lastVoiceAt >= 1100L) {
                            recording = false;
                            break;
                        }
                        if (!heardSpeech && now - startedAt >= 8000L) {
                            recording = false;
                            break;
                        }
                    }
                } else if (read < 0) {
                    Log.w(TAG, "AudioRecord read error: " + read);
                    break;
                }
            }

            try {
                audioRecord.stop();
            } catch (Exception ignored) {
            }
            recording = false;

            if (cancelled) return;
            boolean ambient = ambientTake;
            byte[] pcm = pcmOut.toByteArray();
            if (conversationTake && (!heardSpeech || pcm.length < MIN_BYTES || peakAbs < 10)) {
                listener.onConversationIdle();
                return;
            }
            if (pcm.length < MIN_BYTES || peakAbs < 10) {
                if (ambient) {
                    listener.onAmbientQuiet();
                    return;
                }
                listener.onRecordError(
                        pcm.length < MIN_BYTES
                                ? "録音が短すぎます（もう少し話してください）"
                                : "音声が検出できませんでした（マイク入力ゼロ）");
                return;
            }
            if ((pcm.length & 1) != 0) {
                byte[] trimmed = new byte[pcm.length - 1];
                System.arraycopy(pcm, 0, trimmed, 0, trimmed.length);
                pcm = trimmed;
            }
            float seconds = pcm.length / (float) (SAMPLE_RATE * 2);
            Log.i(TAG, String.format("Recorded %.2fs (%d bytes, peak=%d)", seconds, pcm.length, peakAbs));
            listener.onRecordDone(wrapWav(pcm), seconds, ambient);
        } catch (SecurityException se) {
            recording = false;
            listener.onRecordError("マイク権限がありません");
        } catch (Exception e) {
            recording = false;
            Log.e(TAG, "Recording failed", e);
            listener.onRecordError("録音エラー: " + e.getMessage());
        } finally {
            if (audioRecord != null) {
                try {
                    audioRecord.release();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private AudioRecord createAudioRecord(int source, int bufSize) {
        try {
            AudioRecord ar =
                    new AudioRecord(
                            source,
                            SAMPLE_RATE,
                            AudioFormat.CHANNEL_IN_MONO,
                            AudioFormat.ENCODING_PCM_16BIT,
                            bufSize);
            if (ar.getState() == AudioRecord.STATE_INITIALIZED) {
                return ar;
            }
            ar.release();
        } catch (Exception e) {
            Log.w(TAG, "AudioRecord source " + source + " failed: " + e.getMessage());
        }
        return null;
    }

    private static int computePeak(byte[] pcm, int len) {
        int samples = len / 2;
        int peak = 0;
        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xFF;
            int hi = pcm[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            int a = Math.abs((int) s);
            if (a > peak) peak = a;
        }
        return peak;
    }

    private static float computeRms(byte[] pcm, int len) {
        int samples = len / 2;
        if (samples <= 0) return 0f;
        double sum = 0;
        for (int i = 0; i < samples; i++) {
            int lo = pcm[i * 2] & 0xFF;
            int hi = pcm[i * 2 + 1];
            short s = (short) ((hi << 8) | lo);
            double norm = s / 32768.0;
            sum += norm * norm;
        }
        float rms = (float) Math.sqrt(sum / samples);
        return Math.min(1.0f, rms * 4.5f);
    }

    static byte[] wrapWav(byte[] pcm) {
        ByteBuffer buf = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        buf.put("RIFF".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(36 + pcm.length);
        buf.put("WAVE".getBytes(StandardCharsets.US_ASCII));
        buf.put("fmt ".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(16);
        buf.putShort((short) 1); // PCM
        buf.putShort((short) 1); // Mono
        buf.putInt(SAMPLE_RATE);
        buf.putInt(SAMPLE_RATE * 2); // Byte rate
        buf.putShort((short) 2); // Block align
        buf.putShort((short) 16); // Bits per sample
        buf.put("data".getBytes(StandardCharsets.US_ASCII));
        buf.putInt(pcm.length);
        buf.put(pcm);
        return buf.array();
    }
}
