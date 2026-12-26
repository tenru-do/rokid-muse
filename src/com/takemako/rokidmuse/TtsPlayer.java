package com.takemako.rokidmuse;

import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.PlaybackParams;
import android.os.Binder;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.Parcel;
import android.os.RemoteException;
import android.util.Log;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.json.JSONObject;

/**
 * Speaks Muse replies on the glasses speaker.
 * Japanese Muse replies play Muse MP3 audio locally. Rokid local TtsService only
 * has a fixed Japanese phrase map, so free replies fall back to phone TTS if needed.
 */
final class TtsPlayer {
    private static final String TAG = "RokidMuseTTS";
    private static final String ASSIST_PACKAGE = "com.rokid.os.sprite.assistserver";
    private static final String LOCAL_TTS_SERVICE = "com.rokid.os.sprite.tts.TtsService";
    private static final String LOCAL_TTS_ACTION = "com.rokid.os.sprite.tts.TTS_SERVICE";
    private static final String LOCAL_TTS_DESCRIPTOR = "com.rokid.os.sprite.tts.ITtsServer";
    private static final String LOCAL_TTS_LISTENER = "com.rokid.os.sprite.tts.ITtsListener";
    private static final String ASSIST_SERVICE = "com.rokid.os.sprite.assist.MasterAssistService";
    private static final String ASSIST_DESCRIPTOR = "com.rokid.os.sprite.assist.server.IAssistServer";
    private static final int CHUNK_CHARS = 80;
    private static final float MUSE_SPEECH_SPEED = 1.2f;
    private static final int TX_PLAY = IBinder.FIRST_CALL_TRANSACTION;
    private static final int TX_STOP = IBinder.FIRST_CALL_TRANSACTION + 1;
    private static final int CB_START = IBinder.FIRST_CALL_TRANSACTION;
    private static final int CB_STOP = IBinder.FIRST_CALL_TRANSACTION + 1;

    interface Listener {
        void onTtsStateChanged(boolean speaking);
    }

    private final Context context;
    private final CredentialStore store;
    private final Listener listener;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final List<String> queue = new ArrayList<>();

    private IBinder localTts;
    private IBinder phoneAssist;
    private MediaPlayer mediaPlayer;
    private boolean localBound;
    private boolean phoneBound;
    private boolean speaking;
    private boolean usingLocal;
    private boolean usingMp3;
    private int phoneWaitAttempts;
    private int generation;
    private String currentUuid = "";
    private String fallbackText = "";
    private final Runnable speakNext = this::speakQueuedChunk;
    private final Runnable chunkTimeout = this::onChunkTimeout;

    private final Binder localListener =
            new Binder() {
                @Override
                protected boolean onTransact(int code, Parcel data, Parcel reply, int flags)
                        throws RemoteException {
                    if (code == INTERFACE_TRANSACTION) {
                        if (reply != null) reply.writeString(LOCAL_TTS_LISTENER);
                        return true;
                    }
                    if (code == CB_START || code == CB_STOP) {
                        data.enforceInterface(LOCAL_TTS_LISTENER);
                        final String uuid = data.readString();
                        Log.i(TAG, "Rokid local TTS callback stop=" + (code == CB_STOP) + " uuid=" + uuid);
                        ui.post(() -> onLocalCallback(code == CB_STOP, uuid));
                        if (reply != null) reply.writeNoException();
                        return true;
                    }
                    Log.w(TAG, "Rokid local TTS unknown callback code=" + code);
                    return super.onTransact(code, data, reply, flags);
                }
            };

    private final ServiceConnection localConnection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    localTts = service;
                    Log.i(TAG, "Rokid local TTS connected");
                    if (speaking && usingLocal) speakQueuedChunk();
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    localTts = null;
                    Log.w(TAG, "Rokid local TTS disconnected");
                }
            };

    private final ServiceConnection phoneConnection =
            new ServiceConnection() {
                @Override
                public void onServiceConnected(ComponentName name, IBinder service) {
                    phoneAssist = service;
                    Log.i(TAG, "Rokid assist service connected");
                }

                @Override
                public void onServiceDisconnected(ComponentName name) {
                    phoneAssist = null;
                    Log.w(TAG, "Rokid assist service disconnected");
                }
            };

    TtsPlayer(Context context, CredentialStore store, Listener listener) {
        this.context = context.getApplicationContext();
        this.store = store;
        this.listener = listener;
        bindLocal();
        bindPhone();
    }

    void speak(String rawText) {
        if (!store.isSpeakerOn()) return;
        String cleaned = sanitizeForSpeech(rawText);
        if (cleaned.isEmpty()) return;
        cancelInternal(false);
        queue.addAll(splitForSpeech(cleaned));
        if (queue.isEmpty()) return;
        speaking = true;
        usingMp3 = false;
        usingLocal = false;
        phoneWaitAttempts = 0;
        if (phoneAssist == null) bindPhone();
        listener.onTtsStateChanged(true);
        speakQueuedChunk();
    }

    void playMp3(byte[] mp3, String fallbackText) {
        if (!store.isSpeakerOn()) return;
        if (mp3 == null || mp3.length < 64) {
            speak(fallbackText);
            return;
        }
        cancelInternal(false);
        this.fallbackText = fallbackText == null ? "" : fallbackText;
        speaking = true;
        usingMp3 = true;
        usingLocal = false;
        listener.onTtsStateChanged(true);
        int gen = generation;
        try {
            File file = new File(context.getCacheDir(), "muse-reply.mp3");
            FileOutputStream out = new FileOutputStream(file);
            try {
                out.write(mp3);
            } finally {
                out.close();
            }
            MediaPlayer player = new MediaPlayer();
            mediaPlayer = player;
            player.setAudioStreamType(AudioManager.STREAM_MUSIC);
            player.setDataSource(file.getAbsolutePath());
            player.setOnCompletionListener(
                    mp ->
                            ui.post(
                                    () -> {
                                        if (gen == generation) finishMp3(false);
                                    }));
            player.setOnErrorListener(
                    (mp, what, extra) -> {
                        Log.w(TAG, "Muse MP3 playback error what=" + what + " extra=" + extra);
                        ui.post(
                                () -> {
                                    if (gen == generation) finishMp3(true);
                                });
                        return true;
                    });
            player.prepare();
            applyMuseSpeechSpeed(player);
            player.start();
            Log.i(TAG, "Muse MP3 playback started bytes=" + mp3.length);
        } catch (Exception e) {
            Log.w(TAG, "Muse MP3 playback failed", e);
            finishMp3(true);
        }
    }

    void cancel() {
        cancelInternal(true);
    }

    void shutdown() {
        cancelInternal(false);
        unbind(localBound, localConnection);
        unbind(phoneBound, phoneConnection);
        localBound = false;
        phoneBound = false;
        localTts = null;
        phoneAssist = null;
    }

    private boolean bindLocal() {
        if (localBound && localTts != null) return true;
        Intent intent = new Intent(LOCAL_TTS_ACTION);
        intent.setComponent(new ComponentName(ASSIST_PACKAGE, LOCAL_TTS_SERVICE));
        try {
            localBound = context.bindService(intent, localConnection, Context.BIND_AUTO_CREATE);
            if (!localBound) Log.w(TAG, "Rokid local TTS bind returned false");
            return localBound;
        } catch (SecurityException e) {
            Log.w(TAG, "Rokid local TTS bind failed", e);
            return false;
        }
    }

    private void bindPhone() {
        Intent assist = new Intent().setComponent(new ComponentName(ASSIST_PACKAGE, ASSIST_SERVICE));
        try {
            phoneBound = context.bindService(assist, phoneConnection, Context.BIND_AUTO_CREATE);
            if (!phoneBound) Log.w(TAG, "Rokid assist bind returned false");
        } catch (SecurityException e) {
            Log.w(TAG, "Rokid voice connection failed", e);
        }
    }

    private void speakQueuedChunk() {
        if (!speaking) return;
        if (queue.isEmpty()) {
            speaking = false;
            currentUuid = "";
            listener.onTtsStateChanged(false);
            return;
        }
        if (usingMp3) return;
        if (phoneAssist != null || !usingLocal) {
            speakPhoneChunk();
            return;
        }
        if (localTts == null) {
            bindLocal();
            ui.postDelayed(speakNext, 400L);
            return;
        }
        speakLocalChunk();
    }

    private void speakLocalChunk() {
        String chunk = queue.remove(0);
        int gen = generation;
        currentUuid = "muse-" + UUID.randomUUID();
        try {
            playLocal(chunk, currentUuid);
            Log.i(TAG, "Rokid local TTS sent chars=" + chunk.length());
            long waitMs = Math.min(24000L, 4000L + chunk.length() * 280L);
            ui.postDelayed(chunkTimeout, waitMs);
        } catch (Exception e) {
            Log.w(TAG, "Rokid local TTS failed, falling back to phone path", e);
            queue.add(0, chunk);
            usingLocal = false;
            if (gen == generation) speakPhoneChunk();
        }
    }

    private void speakPhoneChunk() {
        if (!speaking) return;
        if (queue.isEmpty()) {
            speaking = false;
            listener.onTtsStateChanged(false);
            return;
        }
        if (phoneAssist == null) {
            bindPhone();
            phoneWaitAttempts++;
            if (phoneWaitAttempts < 6) {
                ui.postDelayed(speakNext, 400L);
                return;
            }
            if (localTts != null || bindLocal()) {
                usingLocal = true;
                speakLocalChunk();
                return;
            }
            Log.w(TAG, "No Rokid TTS path available for fallback speech");
            speaking = false;
            queue.clear();
            listener.onTtsStateChanged(false);
            return;
        }
        String chunk = queue.remove(0);
        int gen = generation;
        try {
            JSONObject speech =
                    new JSONObject().put("content", chunk).put("interruptAssistant", false);
            sendPhone("Tts_SendPlayTts", speech.toString());
            Log.i(TAG, "Rokid phone TTS sent chars=" + chunk.length());
            long waitMs = Math.min(16000L, 1100L + chunk.length() * 145L);
            ui.postDelayed(
                    () -> {
                        if (gen == generation) speakQueuedChunk();
                    },
                    waitMs);
        } catch (Exception e) {
            Log.w(TAG, "Rokid voice request failed", e);
            speaking = false;
            queue.clear();
            listener.onTtsStateChanged(false);
        }
    }

    private void onLocalCallback(boolean stopped, String uuid) {
        if (!speaking || !usingLocal) return;
        if (uuid != null && !uuid.isEmpty() && !uuid.equals(currentUuid)) return;
        if (!stopped) {
            Log.i(TAG, "Rokid local TTS start");
            return;
        }
        Log.i(TAG, "Rokid local TTS stop");
        ui.removeCallbacks(chunkTimeout);
        speakQueuedChunk();
    }

    private void onChunkTimeout() {
        if (!speaking || !usingLocal) return;
        Log.w(TAG, "Rokid local TTS timeout; continuing");
        speakQueuedChunk();
    }

    private void applyMuseSpeechSpeed(MediaPlayer player) {
        try {
            PlaybackParams params = player.getPlaybackParams();
            params.setSpeed(MUSE_SPEECH_SPEED);
            player.setPlaybackParams(params);
            Log.i(TAG, "Muse MP3 playback speed=" + player.getPlaybackParams().getSpeed());
        } catch (Exception e) {
            Log.w(TAG, "Muse MP3 speed change failed", e);
        }
    }

    private void finishMp3(boolean fallback) {
        releasePlayer();
        usingMp3 = false;
        if (fallback && fallbackText.length() > 0) {
            String text = fallbackText;
            fallbackText = "";
            speak(text);
            return;
        }
        fallbackText = "";
        speaking = false;
        Log.i(TAG, "Muse MP3 playback finished fallback=" + fallback);
        listener.onTtsStateChanged(false);
    }

    private void releasePlayer() {
        MediaPlayer player = mediaPlayer;
        mediaPlayer = null;
        if (player == null) return;
        try {
            player.setOnCompletionListener(null);
            player.setOnErrorListener(null);
            if (player.isPlaying()) player.stop();
        } catch (Exception ignored) {
        }
        try {
            player.release();
        } catch (Exception ignored) {
        }
    }

    private void cancelInternal(boolean notify) {
        generation++;
        ui.removeCallbacks(speakNext);
        ui.removeCallbacks(chunkTimeout);
        queue.clear();
        boolean wasSpeaking = speaking;
        speaking = false;
        usingMp3 = false;
        fallbackText = "";
        releasePlayer();
        if (usingLocal && localTts != null && currentUuid.length() > 0) {
            try {
                stopLocal(currentUuid);
            } catch (Exception ignored) {
            }
        }
        currentUuid = "";
        if (phoneAssist != null) {
            try {
                sendPhone("Sys_Msg_Tts_Stop", null);
            } catch (Exception ignored) {
            }
        }
        if (notify && wasSpeaking) listener.onTtsStateChanged(false);
    }

    private void playLocal(String text, String uuid) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(LOCAL_TTS_DESCRIPTOR);
            data.writeString(text);
            data.writeString(uuid);
            data.writeStrongBinder(localListener);
            if (!localTts.transact(TX_PLAY, data, reply, 0)) {
                throw new RemoteException("playTtsMsg rejected");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void stopLocal(String uuid) throws Exception {
        Parcel data = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            data.writeInterfaceToken(LOCAL_TTS_DESCRIPTOR);
            data.writeString(uuid);
            if (!localTts.transact(TX_STOP, data, reply, 0)) {
                throw new RemoteException("stopTtsPlay rejected");
            }
            reply.readException();
        } finally {
            data.recycle();
            reply.recycle();
        }
    }

    private void sendPhone(String key, String payload) throws Exception {
        IBinder binder = phoneAssist;
        if (binder == null) throw new IllegalStateException("Rokid service unavailable");
        Parcel request = Parcel.obtain();
        Parcel reply = Parcel.obtain();
        try {
            request.writeInterfaceToken(ASSIST_DESCRIPTOR);
            request.writeString(context.getPackageName());
            JSONObject command = new JSONObject().put("cmd", "Sys").put("key", key);
            if (payload != null) command.put("data", payload);
            request.writeString(
                    new JSONObject()
                            .put("type", "cmd_phone_gatt_send_data")
                            .put("data", command.toString())
                            .toString());
            if (binder.transact(3, request, reply, 0)) reply.readException();
        } finally {
            request.recycle();
            reply.recycle();
        }
    }

    private void unbind(boolean bound, ServiceConnection connection) {
        if (!bound) return;
        try {
            context.unbindService(connection);
        } catch (Exception ignored) {
        }
    }

    private static List<String> splitForSpeech(String text) {
        List<String> chunks = new ArrayList<>();
        StringBuilder current = new StringBuilder();
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            current.append(c);
            boolean breakHere =
                    c == '。'
                            || c == '！'
                            || c == '？'
                            || c == '!'
                            || c == '?'
                            || c == '\n'
                            || current.length() >= CHUNK_CHARS;
            if (breakHere) {
                String piece = current.toString().trim();
                if (!piece.isEmpty()) chunks.add(piece);
                current.setLength(0);
            }
        }
        String tail = current.toString().trim();
        if (!tail.isEmpty()) chunks.add(tail);
        return chunks;
    }

    private static String sanitizeForSpeech(String text) {
        if (text == null) return "";
        String s = text.replaceAll("\\[\\[hatch_widget:[^\\]\\r\\n]+\\]\\]", "");
        s = s.replaceAll("```[\\s\\S]*?```", " ");
        s = s.replaceAll("[*_`#>]+", " ");
        s = s.replaceAll("\\s+", " ").trim();
        if (s.length() > 600) s = s.substring(0, 600);
        return s;
    }
}
