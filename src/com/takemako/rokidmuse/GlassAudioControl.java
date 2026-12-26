package com.takemako.rokidmuse;

import android.content.ComponentName;
import android.content.Context;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.browse.MediaBrowser;
import android.media.session.MediaController;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.KeyEvent;

/** Controls the current Bluetooth playback source without changing pairing. */
final class GlassAudioControl {
    interface Callback {
        void done(boolean handled, String message);
    }

    interface PlaybackListener {
        void onPlayback(boolean available, boolean playing);
    }

    static final class Monitor {
        private final Context context;
        private final Handler handler = new Handler(Looper.getMainLooper());
        private final PlaybackListener listener;
        private MediaBrowser browser;
        private MediaController controller;
        private boolean started;
        private final MediaController.Callback observer =
                new MediaController.Callback() {
                    @Override
                    public void onPlaybackStateChanged(PlaybackState state) {
                        publish(state);
                    }

                    @Override
                    public void onSessionDestroyed() {
                        disconnect();
                        publish(null);
                        connect();
                    }
                };
        private final Runnable reconnect =
                new Runnable() {
                    @Override
                    public void run() {
                        if (started && browser == null) connect();
                    }
                };

        Monitor(Context context, PlaybackListener listener) {
            this.context = context.getApplicationContext();
            this.listener = listener;
        }

        void start() {
            started = true;
            connect();
        }

        void stop() {
            started = false;
            handler.removeCallbacks(reconnect);
            disconnect();
        }

        void refresh() {
            publish(controller == null ? null : controller.getPlaybackState());
        }

        private void connect() {
            if (!started || browser != null) return;
            browser =
                    new MediaBrowser(
                            context,
                            new ComponentName(
                                    "com.android.bluetooth",
                                    "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"),
                            new MediaBrowser.ConnectionCallback() {
                                @Override
                                public void onConnected() {
                                    try {
                                        controller =
                                                new MediaController(context, browser.getSessionToken());
                                        controller.registerCallback(observer, handler);
                                        publish(controller.getPlaybackState());
                                    } catch (Exception e) {
                                        disconnect();
                                        publish(null);
                                        scheduleReconnect();
                                    }
                                }

                                @Override
                                public void onConnectionFailed() {
                                    disconnect();
                                    publish(null);
                                    scheduleReconnect();
                                }

                                @Override
                                public void onConnectionSuspended() {
                                    disconnect();
                                    publish(null);
                                    scheduleReconnect();
                                }
                            },
                            null);
            try {
                browser.connect();
            } catch (Exception e) {
                disconnect();
                publish(null);
                scheduleReconnect();
            }
        }

        private void scheduleReconnect() {
            if (!started) return;
            handler.removeCallbacks(reconnect);
            handler.postDelayed(reconnect, 2000L);
        }

        private void publish(PlaybackState state) {
            boolean available =
                    state != null
                            && state.getState() != PlaybackState.STATE_NONE
                            && state.getState() != PlaybackState.STATE_ERROR;
            if (listener != null) listener.onPlayback(available, available && isPlaying(state));
        }

        private void disconnectController() {
            if (controller != null) {
                try {
                    controller.unregisterCallback(observer);
                } catch (Exception ignored) {
                }
                controller = null;
            }
        }

        private void disconnect() {
            disconnectController();
            if (browser != null) {
                try {
                    browser.disconnect();
                } catch (Exception ignored) {
                }
                browser = null;
            }
        }
    }

    private GlassAudioControl() {}

    static boolean isPlaying(PlaybackState state) {
        if (state == null) return false;
        int value = state.getState();
        return value == PlaybackState.STATE_PLAYING
                || value == PlaybackState.STATE_BUFFERING
                || value == PlaybackState.STATE_FAST_FORWARDING
                || value == PlaybackState.STATE_REWINDING
                || value == PlaybackState.STATE_CONNECTING;
    }

    static void execute(Context context, String action, long delta, Callback callback) {
        Handler handler = new Handler(Looper.getMainLooper());
        handler.post(
                () -> {
                    final MediaBrowser[] browser = new MediaBrowser[1];
                    final boolean[] finished = {false};
                    browser[0] =
                            new MediaBrowser(
                                    context,
                                    new ComponentName(
                                            "com.android.bluetooth",
                                            "com.android.bluetooth.avrcpcontroller.BluetoothMediaBrowserService"),
                                    new MediaBrowser.ConnectionCallback() {
                                        @Override
                                        public void onConnected() {
                                            try {
                                                MediaController controller =
                                                        new MediaController(
                                                                context, browser[0].getSessionToken());
                                                PlaybackState state = controller.getPlaybackState();
                                                MediaMetadata metadata = controller.getMetadata();
                                                String title =
                                                        metadata == null
                                                                ? ""
                                                                : metadata.getString(
                                                                        MediaMetadata.METADATA_KEY_TITLE);
                                                if (title == null) title = "";
                                                if (state == null
                                                        || state.getState() == PlaybackState.STATE_NONE
                                                        || state.getState() == PlaybackState.STATE_ERROR) {
                                                    fallback(context, action, callback, finished, browser);
                                                    return;
                                                }
                                                MediaController.TransportControls controls =
                                                        controller.getTransportControls();
                                                long actions = state.getActions();
                                                if ("seek".equals(action)) {
                                                    if ((actions & PlaybackState.ACTION_SEEK_TO) == 0) {
                                                        finish(
                                                                callback,
                                                                finished,
                                                                browser,
                                                                false,
                                                                "再生元が秒数指定の移動に対応していません。");
                                                        return;
                                                    }
                                                    long position = state.getPosition();
                                                    if (position < 0) {
                                                        finish(
                                                                callback,
                                                                finished,
                                                                browser,
                                                                false,
                                                                "再生位置を取得できないため移動できません。");
                                                        return;
                                                    }
                                                    if (state.getState() == PlaybackState.STATE_PLAYING
                                                            && state.getLastPositionUpdateTime() > 0) {
                                                        long age =
                                                                SystemClock.elapsedRealtime()
                                                                        - state.getLastPositionUpdateTime();
                                                        if (age >= 0 && age <= 30000) {
                                                            position +=
                                                                    Math.round(
                                                                            age * state.getPlaybackSpeed());
                                                        }
                                                    }
                                                    long duration =
                                                            metadata == null
                                                                    ? 0
                                                                    : metadata.getLong(
                                                                            MediaMetadata
                                                                                    .METADATA_KEY_DURATION);
                                                    long target = position + delta;
                                                    if (duration > 0) {
                                                        target = Math.max(0, Math.min(duration, target));
                                                    } else {
                                                        target = Math.max(0, target);
                                                    }
                                                    controls.seekTo(target);
                                                    int seconds = (int) Math.round(Math.abs(delta) / 1000.0);
                                                    finish(
                                                            callback,
                                                            finished,
                                                            browser,
                                                            true,
                                                            (delta > 0 ? seconds + "秒先へ" : seconds + "秒戻す")
                                                                    + "操作を送りました。"
                                                                    + suffix(title));
                                                    return;
                                                }
                                                if ("pause".equals(action) || "toggle".equals(action)) {
                                                    boolean playing = isPlaying(state);
                                                    if ("toggle".equals(action) && !playing) {
                                                        controls.play();
                                                        finish(
                                                                callback,
                                                                finished,
                                                                browser,
                                                                true,
                                                                "再生を送りました。" + suffix(title));
                                                        return;
                                                    }
                                                    if ((actions & PlaybackState.ACTION_PAUSE) == 0
                                                            && playing) {
                                                        fallback(
                                                                context, "pause", callback, finished, browser);
                                                        return;
                                                    }
                                                    controls.pause();
                                                    finish(
                                                            callback,
                                                            finished,
                                                            browser,
                                                            true,
                                                            "一時停止を送りました。" + suffix(title));
                                                    return;
                                                }
                                                if ("play".equals(action)) {
                                                    controls.play();
                                                    finish(
                                                            callback,
                                                            finished,
                                                            browser,
                                                            true,
                                                            "再生を送りました。" + suffix(title));
                                                    return;
                                                }
                                                if ("next".equals(action)) {
                                                    controls.skipToNext();
                                                    finish(
                                                            callback,
                                                            finished,
                                                            browser,
                                                            true,
                                                            "次の曲へ送りました。" + suffix(title));
                                                    return;
                                                }
                                                if ("previous".equals(action)) {
                                                    controls.skipToPrevious();
                                                    finish(
                                                            callback,
                                                            finished,
                                                            browser,
                                                            true,
                                                            "前の曲へ送りました。" + suffix(title));
                                                    return;
                                                }
                                                finish(callback, finished, browser, false, "未対応の音楽操作です。");
                                            } catch (Exception e) {
                                                fallback(context, action, callback, finished, browser);
                                            }
                                        }

                                        @Override
                                        public void onConnectionFailed() {
                                            fallback(context, action, callback, finished, browser);
                                        }

                                        @Override
                                        public void onConnectionSuspended() {
                                            fallback(context, action, callback, finished, browser);
                                        }
                                    },
                                    null);
                    try {
                        browser[0].connect();
                        handler.postDelayed(
                                () -> fallback(context, action, callback, finished, browser), 2500);
                    } catch (Exception e) {
                        fallback(context, action, callback, finished, browser);
                    }
                });
    }

    static void adjustVolume(Context context, int direction, Callback callback) {
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) {
                callback.done(false, "音量を操作できません。");
                return;
            }
            audio.adjustStreamVolume(
                    AudioManager.STREAM_MUSIC,
                    direction > 0 ? AudioManager.ADJUST_RAISE : AudioManager.ADJUST_LOWER,
                    AudioManager.FLAG_SHOW_UI);
            int now = audio.getStreamVolume(AudioManager.STREAM_MUSIC);
            callback.done(true, "音量 " + now);
        } catch (Exception e) {
            callback.done(false, "音量を操作できません。");
        }
    }

    private static void fallback(
            Context context,
            String action,
            Callback callback,
            boolean[] finished,
            MediaBrowser[] browser) {
        if (finished[0]) return;
        int key =
                "pause".equals(action)
                        ? KeyEvent.KEYCODE_MEDIA_PAUSE
                        : "play".equals(action)
                                ? KeyEvent.KEYCODE_MEDIA_PLAY
                                : "next".equals(action)
                                        ? KeyEvent.KEYCODE_MEDIA_NEXT
                                        : "previous".equals(action)
                                                ? KeyEvent.KEYCODE_MEDIA_PREVIOUS
                                                : "toggle".equals(action)
                                                        ? KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                                                        : 0;
        if (key == 0) {
            finish(callback, finished, browser, false, "Bluetoothの音楽操作に接続できませんでした。");
            return;
        }
        try {
            AudioManager audio = (AudioManager) context.getSystemService(Context.AUDIO_SERVICE);
            if (audio == null) {
                finish(callback, finished, browser, false, "Bluetoothの音楽操作に接続できませんでした。");
                return;
            }
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_DOWN, key));
            audio.dispatchMediaKeyEvent(new KeyEvent(KeyEvent.ACTION_UP, key));
            finish(callback, finished, browser, true, "Bluetoothの再生元へ操作を送りました。");
        } catch (Exception e) {
            finish(callback, finished, browser, false, "Bluetoothの音楽操作に接続できませんでした。");
        }
    }

    private static void finish(
            Callback callback, boolean[] finished, MediaBrowser[] browser, boolean ok, String message) {
        if (finished[0]) return;
        finished[0] = true;
        if (browser[0] != null) {
            try {
                browser[0].disconnect();
            } catch (Exception ignored) {
            }
        }
        callback.done(ok, message);
    }

    private static String suffix(String title) {
        return title == null || title.trim().isEmpty() ? "" : "  " + title.trim();
    }
}
