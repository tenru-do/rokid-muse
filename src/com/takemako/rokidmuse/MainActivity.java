package com.takemako.rokidmuse;

import android.Manifest;
import android.app.Activity;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.GradientDrawable;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.graphics.Typeface;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.content.BroadcastReceiver;
import android.content.IntentFilter;
import android.os.BatteryManager;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.util.Log;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.text.SpannableString;
import android.text.Spanned;
import android.text.style.RelativeSizeSpan;
import java.io.File;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * Standalone native Android app for Rokid Glasses (480x640 green monochrome Micro-LED).
 * Uses ONLY YodaOS-Sprite conflict-free gestures:
 *   - Swipe (DPAD UP/DOWN/LEFT/RIGHT): switch action bar / scroll / navigate menu
 *   - Single Tap (ENTER / DPAD_CENTER): activate highlighted button (default: Talk)
 *   - Double Tap (BACK): exit scroll/menu, cancel recording, or exit app
 * Long-press is intentionally NOT intercepted so Rokid's native controls never conflict.
 */
public class MainActivity extends Activity
        implements MuseCloudClient.Listener,
                BlePairManager.Listener,
                VoiceRecorder.Listener,
                BluetoothAudioCapture.Listener,
                TtsPlayer.Listener,
                KeepConsoleServer.Host {

    private static final String TAG = "RokidMuseUI";

    private static final int ACTION_CAM = 0;
    private static final int ACTION_READ = 1;
    private static final int ACTION_PLAY = 2;
    private static final int ACTION_BT90 = 3;
    private static final int ACTION_NAV = 4;
    private static final int ACTION_TOPIC = 5;
    private static final int ACTION_KEEP = 6;
    private static final int ACTION_VOICE = 7;
    private static final int ACTION_SET = 8;
    private static final int ACTION_COUNT = 9;
    private static final int REQ_CAMERA = 101;
    private static final int REQ_PLAYBACK = 102;

    private CredentialStore store;
    private MuseCloudClient cloud;
    private BlePairManager pairManager;
    private VoiceRecorder recorder;
    private BluetoothAudioCapture bluetoothAudio;
    private TtsPlayer tts;
    private GlassesCamera camera;
    private LokiHealthClient healthClient;
    private MediaProjectionManager projectionManager;
    private MediaProjection mediaProjection;
    private String healthCompact = "";
    private long healthUpdatedAt = 0L;
    private org.json.JSONObject healthEnergy;
    private org.json.JSONObject weatherJson;
    private org.json.JSONObject scheduleJson;
    private org.json.JSONObject transitJson;
    private boolean healthPollInFlight;

    private final Handler ui = new Handler(Looper.getMainLooper());
    private FrameLayout screenRoot;
    private LinearLayout rootLayout;
    private LinearLayout topRow;
    private LinearLayout infoCol;
    private LinearLayout mapRow;
    private TextView headerView;
    private MuseHudView hudView;
    private TextView statusView;
    private View dividerView;
    private ScrollView chatScroll;
    private TextView chatView;
    private MuseMapView mapView;
    private TextView navCaptionView;
    private TextView navInfoView;
    private TextView menuView;
    private KeepConsoleServer keepConsole;
    private KeepPhoneSync keepPhoneSync;
    private LinearLayout actionBar;
    private final TextView[] actionButtons = new TextView[ACTION_COUNT];
    private TextView hintView;
    private List<MuseCloudClient.ChatMessage> lastMessages = new ArrayList<>();

    private String connectionState = "connecting";
    private boolean ttsSpeaking = false;
    private boolean menuOpen = false;
    private boolean menuFromHud = false;
    private boolean scrollMode = false;
    private boolean capturing = false;
    private boolean pendingLook = false;
    private boolean ambientOn = false;
    private boolean ambientCapture = false;
    private boolean ambientAwaitingReply = false;
    private boolean pendingAmbient = false;
    private boolean translatingSpeech = false;
    private boolean chatHidden = false;
    private boolean keepOn = false;
    private boolean voiceLoop = false;
    private int navDisplayMode = NAV_DISPLAY_SMALL;
    private boolean lastNavigationActive;
    private boolean mediaPlaying = false;
    private GlassAudioControl.Monitor mediaMonitor;
    private boolean keepCapturing = false;
    private int keepCount = 0;
    private final Runnable keepTick = this::captureKeepFrame;
    private byte[] pendingAmbientWav;
    private float pendingAmbientSeconds;
    private int actionIndex = ACTION_VOICE;
    private int menuIndex = 0;
    private int menuKind = MENU_MAIN;
    private JSONArray navPlaces;
    private JSONArray navRoutes;
    private String navDestQuery = "";
    private String navDestName = "";
    private String navMode = "walking";
    private long lastTapMs = 0L;

    private static final int MENU_MAIN = 0;
    private static final int MENU_AUDIO = 1;
    private static final int MENU_NAV = 2;
    private static final int MENU_PLACES = 3;
    private static final int MENU_MODES = 4;
    private static final int MENU_ROUTES = 5;
    private static final int MENU_TOPIC = 6;
    private static final int MENU_KEEP = 7;
    private static final int MENU_NAV_DISPLAY = 8;
    private static final int MENU_NAV_DETAIL = 9;
    private static final int NAV_DISPLAY_SMALL = 0;
    private static final int NAV_DISPLAY_LARGE = 1;
    private static final int NAV_DISPLAY_OVERVIEW = 2;
    private static final long MEDIA_SKIP_MS = 90000L;

    private static final long CHAT_IDLE_HIDE_MS = 8000L;
    private final Runnable ambientTick = this::startAmbientCapture;
    private final Runnable hideIdleChat = this::hideIdleChatNow;
    private final Runnable statusTick =
            new Runnable() {
                @Override
                public void run() {
                    updateHeader();
                    ui.postDelayed(this, 15000L);
                }
            };
    private final Runnable healthTick =
            new Runnable() {
                @Override
                public void run() {
                    pollLokiContextAsync();
                    boolean navigating =
                            transitJson != null && transitJson.optBoolean("navigationActive", false);
                    ui.postDelayed(this, navigating ? 4000L : 8000L);
                }
            };
    private final BroadcastReceiver batteryReceiver =
            new BroadcastReceiver() {
                @Override
                public void onReceive(Context context, Intent intent) {
                    updateHeader();
                }
            };

    private final Runnable animTick =
            new Runnable() {
                @Override
                public void run() {
                    if (hudView != null) hudView.tick();
                    ui.postDelayed(this, 16L);
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);

        store = new CredentialStore(this);
        buildUi();
        applyDisplayMode();
        requestMissingPermissions();

        try {
            DeviceIdentity.init(this);
        } catch (Exception e) {
            Log.w(TAG, "DeviceIdentity init warning: " + e.getMessage());
        }

        tts = new TtsPlayer(this, store, this);
        recorder = new VoiceRecorder(this);
        bluetoothAudio = new BluetoothAudioCapture(this, this);
        projectionManager = (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        camera = new GlassesCamera(this);
        healthClient = new LokiHealthClient(this, store);
        navDisplayMode = store.getNavDisplayMode();
        pairManager = new BlePairManager(this, store, this);
        cloud = new MuseCloudClient(this, store, this);
        mediaMonitor =
                new GlassAudioControl.Monitor(
                        this,
                        (available, playing) ->
                                ui.post(
                                        () -> {
                                            mediaPlaying = playing;
                                            refreshActionBar();
                                        }));
        mediaMonitor.start();
        keepConsole = new KeepConsoleServer(this, this);
        keepConsole.start();
        keepPhoneSync = new KeepPhoneSync(this, healthClient);
        keepPhoneSync.start();

        updateHeader();
        refreshActionBar();
        ui.post(animTick);
        ui.post(statusTick);
        ui.post(healthTick);
        registerReceiver(batteryReceiver, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        handleStartIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleStartIntent(intent);
    }

    private void handleStartIntent(Intent intent) {
        JSONObject auth = store.loadAuth();
        if (auth == null || auth.optString("access_token").isEmpty()) {
            startPairingMode();
        } else {
            pairManager.stop();
            cloud.start();
        }
    }

    private void buildUi() {
        screenRoot = new FrameLayout(this);
        screenRoot.setBackgroundColor(0xFF000000);
        LinearLayout root = new LinearLayout(this);
        rootLayout = root;
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF000000);
        root.setPadding(dp(6), dp(2), dp(6), dp(2));

        // Conversation fills the upper display, matching 電脳秘書ロキ.
        chatScroll = new ScrollView(this);
        chatScroll.setVerticalScrollBarEnabled(false);
        chatScroll.setBackgroundColor(0xFF000000);
        chatView = new TextView(this);
        chatView.setTextColor(0xFF00FF44);
        chatView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        chatView.setTypeface(Typeface.DEFAULT);
        chatView.setLineSpacing(dp(1), 1.0f);
        chatView.setPadding(dp(2), dp(2), dp(2), dp(2));
        chatView.setText("");
        chatScroll.addView(
                chatView,
                new ScrollView.LayoutParams(
                        ScrollView.LayoutParams.MATCH_PARENT,
                        ScrollView.LayoutParams.WRAP_CONTENT));
        root.addView(
                chatScroll,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        mapRow = new LinearLayout(this);
        mapRow.setOrientation(LinearLayout.HORIZONTAL);
        mapRow.setVisibility(View.GONE);
        navCaptionView = new TextView(this);
        navCaptionView.setTextColor(0xFF00FF44);
        navCaptionView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        navCaptionView.setPadding(dp(2), dp(2), dp(4), dp(2));
        navCaptionView.setVisibility(View.GONE);
        mapRow.addView(
                navCaptionView,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        mapView = new MuseMapView(this);
        mapRow.addView(
                mapView,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.MATCH_PARENT, 1f));
        root.addView(
                mapRow,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0f));

        navInfoView = new TextView(this);
        navInfoView.setTextColor(0xFF00FF44);
        navInfoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        navInfoView.setPadding(dp(2), dp(1), dp(2), dp(1));
        navInfoView.setMaxLines(8);
        navInfoView.setVisibility(View.GONE);
        root.addView(
                navInfoView,
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        menuView = new TextView(this);
        menuView.setTextColor(0xFF00FF44);
        menuView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        menuView.setLineSpacing(dp(1), 1.0f);
        menuView.setPadding(0, dp(2), 0, dp(2));
        menuView.setIncludeFontPadding(false);
        menuView.setVisibility(View.GONE);
        root.addView(
                menuView,
                new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, 0f));

        actionBar = new LinearLayout(this);
        actionBar.setOrientation(LinearLayout.HORIZONTAL);
        actionBar.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams barLp =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        barLp.topMargin = dp(1);
        barLp.bottomMargin = dp(2);
        for (int i = 0; i < ACTION_COUNT; i++) {
            TextView btn = new TextView(this);
            btn.setGravity(Gravity.CENTER);
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, 9);
            btn.setTypeface(Typeface.DEFAULT);
            btn.setPadding(dp(1), dp(1), dp(1), dp(1));
            btn.setBackgroundColor(0x00000000);
            btn.setSingleLine(true);
            LinearLayout.LayoutParams blp =
                    new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
            actionButtons[i] = btn;
            actionBar.addView(btn, blp);
        }
        root.addView(actionBar, barLp);

        topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        root.addView(
                topRow,
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        hudView = new MuseHudView(this);
        LinearLayout.LayoutParams hudLp =
                new LinearLayout.LayoutParams(dp(96), dp(96));
        hudLp.rightMargin = dp(4);
        topRow.addView(hudView, hudLp);

        infoCol = new LinearLayout(this);
        infoCol.setOrientation(LinearLayout.VERTICAL);
        infoCol.setGravity(Gravity.CENTER_VERTICAL);
        topRow.addView(
                infoCol,
                new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        headerView = new TextView(this);
        headerView.setTextColor(0xFFCCCCCC);
        headerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10.5f);
        headerView.setTypeface(Typeface.DEFAULT);
        headerView.setSingleLine(false);
        headerView.setMaxLines(6);
        headerView.setIncludeFontPadding(false);
        headerView.setLineSpacing(0, 0.80f);
        headerView.setGravity(Gravity.START);
        infoCol.addView(
                headerView,
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        statusView = new TextView(this);
        statusView.setTextColor(0xFF00FF44);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        statusView.setTypeface(Typeface.DEFAULT);
        statusView.setGravity(Gravity.START);
        statusView.setIncludeFontPadding(false);
        statusView.setSingleLine(false);
        statusView.setMaxLines(2);
        statusView.setText("Muse 起動中...");
        LinearLayout.LayoutParams stLp =
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(1);
        infoCol.addView(statusView, stLp);

        dividerView = new View(this);
        dividerView.setBackgroundColor(0xFF006622);
        dividerView.setVisibility(View.GONE);
        root.addView(dividerView, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 2));

        hintView = new TextView(this);
        hintView.setTextColor(0xFF00AA33);
        hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 10);
        hintView.setGravity(Gravity.CENTER_HORIZONTAL);
        hintView.setText("タップ:決定 / スワイプ:切替 / ダブルタップ:戻る");
        root.addView(
                hintView,
                new LinearLayout.LayoutParams(
                        LinearLayout.LayoutParams.MATCH_PARENT,
                        LinearLayout.LayoutParams.WRAP_CONTENT));

        screenRoot.addView(
                root,
                new FrameLayout.LayoutParams(
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        FrameLayout.LayoutParams.MATCH_PARENT,
                        Gravity.BOTTOM));
        screenRoot.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (b - t != ob - ot) applyDisplayArea();
                });
        root.addOnLayoutChangeListener(
                (v, l, t, r, b, ol, ot, or, ob) -> {
                    if (b - t != ob - ot) applyNavigationLayout();
                });
        setContentView(screenRoot);
    }

    private void applyDisplayMode() {
        boolean compact = store.isCompactHud();
        boolean fullBody = store.isFullBody();
        boolean half = wantsHalfDisplayArea();
        headerView.setVisibility(View.VISIBLE);
        boolean narrowHeader = half || fullBody;
        headerView.setMaxLines(narrowHeader ? 8 : 6);
        headerView.setTextSize(TypedValue.COMPLEX_UNIT_SP, narrowHeader || compact ? 10.5f : 12f);
        headerView.setGravity(Gravity.START);
        headerView.setTextColor(compact ? 0xFFCCCCCC : 0xFF00FF44);
        dividerView.setVisibility(View.GONE);
        rootLayout.setGravity(Gravity.TOP);
        rootLayout.setPadding(dp(compact ? 4 : 6), dp(2), dp(compact ? 4 : 6), dp(2));

        topRow.setOrientation(LinearLayout.HORIZONTAL);
        LinearLayout.LayoutParams hudLp = (LinearLayout.LayoutParams) hudView.getLayoutParams();
        int hudHeight = half ? (fullBody ? 148 : 108) : (fullBody ? 220 : 112);
        int hudWidth = half ? (fullBody ? 120 : 96) : (fullBody ? 156 : 112);
        hudLp.width = dp(hudWidth);
        hudLp.height = dp(hudHeight);
        hudLp.gravity = Gravity.START | Gravity.CENTER_VERTICAL;
        hudLp.rightMargin = dp(4);
        hudLp.leftMargin = 0;
        hudLp.topMargin = 0;
        hudView.setLayoutParams(hudLp);
        hudView.setFullBody(fullBody);
        hudView.setVisibility(menuOpen ? View.GONE : View.VISIBLE);
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact || fullBody ? 11 : 13);
        statusView.setGravity(Gravity.START);
        statusView.setSingleLine(false);
        statusView.setMaxLines(narrowHeader ? 2 : 1);
        statusView.setEllipsize(null);

        LinearLayout.LayoutParams chatLp = (LinearLayout.LayoutParams) chatScroll.getLayoutParams();
        chatLp.height = 0;
        chatLp.weight = 1f;
        chatScroll.setMinimumHeight(0);
        chatScroll.setLayoutParams(chatLp);

        LinearLayout.LayoutParams menuLp = (LinearLayout.LayoutParams) menuView.getLayoutParams();
        menuLp.height = 0;
        menuLp.weight = menuOpen ? 1f : 0f;
        menuView.setLayoutParams(menuLp);
        chatView.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 12 : 14);
        chatView.setTypeface(Typeface.DEFAULT);
        chatView.setLineSpacing(dp(1), 1.0f);
        chatView.setPadding(0, 0, 0, 0);
        menuView.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 12 : 14);
        for (TextView btn : actionButtons) {
            btn.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 9 : 10);
            btn.setPadding(dp(0), dp(1), dp(0), dp(1));
        }
        hintView.setVisibility(compact ? View.GONE : View.VISIBLE);
        hintView.setTextSize(TypedValue.COMPLEX_UNIT_SP, compact ? 9 : 10);
        if (!compact) chatHidden = false;
        else if (!ttsSpeaking && !audioCapturing() && !capturing && !scrollMode) chatHidden = true;
        applyDisplayArea();
        updateViewVisibility();
        renderChat();
        rootLayout.requestLayout();
        if (compact) scheduleChatHide();
        updateHeader();
    }

    private boolean navigationActive() {
        return transitJson != null && transitJson.optBoolean("navigationActive", false);
    }

    private boolean wantsHalfDisplayArea() {
        return store != null && !"full".equals(store.getDisplayArea());
    }

    private void applyDisplayArea() {
        if (screenRoot == null || rootLayout == null || store == null) return;
        int height = screenRoot.getHeight();
        boolean half = height > 0 && wantsHalfDisplayArea();
        FrameLayout.LayoutParams area = (FrameLayout.LayoutParams) rootLayout.getLayoutParams();
        int target = half ? height / 2 : FrameLayout.LayoutParams.MATCH_PARENT;
        int gravity =
                half && "upper".equals(store.getDisplayArea()) ? Gravity.TOP : Gravity.BOTTOM;
        if (area.height != target || area.gravity != gravity) {
            area.height = target;
            area.gravity = gravity;
            rootLayout.setLayoutParams(area);
        }
    }

    private void renderChat() {
        if (chatView == null) return;
        if (chatHidden && store.isCompactHud() && !scrollMode) {
            chatView.setText("");
            return;
        }
        if (lastMessages == null || lastMessages.isEmpty()) {
            chatView.setText("");
            return;
        }
        boolean compact = store.isCompactHud();
        StringBuilder sb = new StringBuilder();
        if (compact) {
            MuseCloudClient.ChatMessage latestAssistant = null;
            for (int i = 0; i < lastMessages.size(); i++) {
                MuseCloudClient.ChatMessage m = lastMessages.get(i);
                if (!"user".equals(m.role)) latestAssistant = m;
            }
            MuseCloudClient.ChatMessage latest = lastMessages.get(lastMessages.size() - 1);
            if (latestAssistant != null) {
                sb.append(latestAssistant.text);
            } else {
                sb.append(latest.text);
            }
        } else {
            int start = Math.max(0, lastMessages.size() - 6);
            for (int i = start; i < lastMessages.size(); i++) {
                MuseCloudClient.ChatMessage m = lastMessages.get(i);
                if (sb.length() > 0) sb.append("\n\n");
                sb.append("user".equals(m.role) ? "あなた\n" : "ロキ\n");
                sb.append(m.text);
            }
        }
        chatView.setText(sb.toString());
        if (!scrollMode && chatScroll != null && chatScroll.getVisibility() == View.VISIBLE) {
            chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
        }
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }

    private void requestMissingPermissions() {
        List<String> needed = new ArrayList<>();
        String[] perms =
                Build.VERSION.SDK_INT >= 31
                        ? new String[] {
                            Manifest.permission.RECORD_AUDIO,
                            Manifest.permission.CAMERA,
                            Manifest.permission.BLUETOOTH_ADVERTISE,
                            Manifest.permission.BLUETOOTH_CONNECT,
                            Manifest.permission.BLUETOOTH_SCAN
                        }
                        : new String[] {
                            Manifest.permission.RECORD_AUDIO, Manifest.permission.CAMERA
                        };
        for (String p : perms) {
            if (checkSelfPermission(p) != PackageManager.PERMISSION_GRANTED) {
                needed.add(p);
            }
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), 100);
        }
    }

    private void updateHeader() {
        ui.post(
                () -> {
                    String spk = store.isSpeakerOn() ? "♪ON" : "♪OFF";
                    String net = isNetworkOnline() ? "NET:OK" : "NET:OFF";
                    String st =
                            pairManager.isActive()
                                    ? "PAIR"
                                    : ("connected".equals(connectionState) ? "ONLINE" : "WAIT");
                    String dateTime = HudStatus.dateTimeLine();
                    String health = HudStatus.healthLine(healthCompact, healthUpdatedAt, healthEnergy);
                    if (healthUpdatedAt > 0L) {
                        health +=
                                "  "
                                        + new java.text.SimpleDateFormat("HH:mm", java.util.Locale.JAPAN)
                                                .format(new java.util.Date(healthUpdatedAt));
                    }
                    String weather = LokiSecretary.weatherLine(weatherJson);
                    String place = LokiSecretary.placeLine(weatherJson, transitJson);
                    boolean narrowHeader =
                            store.isFullBody() || wantsHalfDisplayArea();
                    String status;
                    if (narrowHeader) {
                        int split = dateTime.lastIndexOf(' ');
                        String date = split > 0 ? dateTime.substring(0, split) : dateTime;
                        String time = split > 0 ? dateTime.substring(split + 1) : "";
                        String compactHealth = health;
                        int stamp = compactHealth.lastIndexOf("  ");
                        if (stamp > 0 && compactHealth.substring(stamp).trim().matches("\\d{2}:\\d{2}")) {
                            compactHealth = compactHealth.substring(0, stamp);
                        }
                        status =
                                date
                                        + "\n"
                                        + time
                                        + "\n"
                                        + HudStatus.batteryLine(MainActivity.this)
                                        + "\n"
                                        + wifiShortState()
                                        + "  "
                                        + net.replace("NET:", "")
                                        + "  "
                                        + st
                                        + "  "
                                        + spk
                                        + "\n"
                                        + compactHealth
                                        + "\n"
                                        + weather
                                        + "\n"
                                        + place;
                        headerView.setText(status);
                    } else {
                        status =
                                dateTime
                                        + "\n"
                                        + HudStatus.batteryLine(MainActivity.this)
                                        + "  "
                                        + wifiShortState()
                                        + "/"
                                        + net.replace("NET:", "NET ")
                                        + "  "
                                        + st
                                        + "  "
                                        + spk
                                        + "\n"
                                        + health
                                        + "\n"
                                        + weather
                                        + "\n"
                                        + place;
                        SpannableString styled = new SpannableString(status);
                        styled.setSpan(
                                new RelativeSizeSpan(1.55f),
                                0,
                                dateTime.length(),
                                Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                        headerView.setText(styled);
                    }
                });
    }

    private void refreshActionBar() {
        ui.post(
                () -> {
                    boolean rec = micRecording();
                    String[] labels =
                            new String[] {
                                "CAM",
                                capturing && actionIndex == ACTION_READ ? "READ" : "READ",
                                mediaPlaying ? "STOP" : "PLAY",
                                "BT90",
                                "NAV",
                                ambientOn ? "STOP" : "TOPIC",
                                keepOn ? "STOP" : "KEEP",
                                voiceLoop || (rec && !ambientCapture) ? "STOP" : "VOICE",
                                "SET"
                            };
                    for (int i = 0; i < ACTION_COUNT; i++) {
                        TextView btn = actionButtons[i];
                        boolean focused = !menuOpen && (i == actionIndex);
                        GradientDrawable bg = new GradientDrawable();
                        bg.setColor(0x00000000);
                        if (focused) bg.setStroke(Math.max(1, dp(1)), 0xFFFFFFFF);
                        btn.setBackground(bg);
                        btn.setText(labels[i]);
                        btn.setTextColor(focused ? 0xFFFFFFFF : 0xFF5AFF82);
                    }
                    actionBar.setVisibility(menuOpen ? View.GONE : View.VISIBLE);
                    if (menuOpen) {
                        hintView.setText("スワイプ:選択 / タップ:決定 / ダブルタップ:閉じる");
                    } else if (scrollMode) {
                        hintView.setText("スワイプ:上下スクロール / タップ:戻る");
                    } else if (rec) {
                        hintView.setText("タップ:送信 / ダブルタップ:録音キャンセル");
                    } else if (capturing) {
                        hintView.setText("撮影してMuseへ送っています");
                    } else if (ambientOn) {
                        hintView.setText(ambientListeningStatus() + " / 周囲で停止");
                    } else {
                        hintView.setText("タップ:実行 / スワイプ:ボタン切替 / ダブルタップ:終了");
                    }
                });
    }

    private String wifiShortState() {
        try {
            WifiManager wifi = (WifiManager) getApplicationContext().getSystemService(WIFI_SERVICE);
            if (wifi == null) return "WiFi --";
            WifiInfo info = wifi.getConnectionInfo();
            if (info != null && info.getNetworkId() != -1) return "WiFi OK";
            return "WiFi NC";
        } catch (Exception e) {
            return "WiFi --";
        }
    }

    private boolean isNetworkOnline() {
        try {
            ConnectivityManager cm =
                    (ConnectivityManager) getSystemService(Context.CONNECTIVITY_SERVICE);
            if (cm == null) return false;
            Network nw = cm.getActiveNetwork();
            if (nw == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(nw);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    private void pollLokiContextAsync() {
        if (healthPollInFlight || healthClient == null) return;
        healthPollInFlight = true;
        new Thread(
                        () -> {
                            try {
                                LokiHealthClient.Snapshot snapshot = healthClient.fetch();
                                JSONObject weather = healthClient.fetchJson("weather");
                                JSONObject schedule = healthClient.fetchJson("today");
                                JSONObject transit = healthClient.fetchJson("transit");
                                if (snapshot != null) {
                                    healthCompact = snapshot.compact;
                                    healthUpdatedAt = snapshot.time;
                                    healthEnergy = snapshot.energy;
                                }
                                if (weather != null) weatherJson = weather;
                                if (schedule != null) scheduleJson = schedule;
                                if (transit != null) transitJson = transit;
                                updateNavigationMap();
                                if (cloud != null) {
                                    cloud.setSecretaryContext(
                                            LokiSecretary.contextBlock(
                                                    weatherJson,
                                                    healthCompact,
                                                    healthUpdatedAt,
                                                    healthEnergy,
                                                    scheduleJson,
                                                    transitJson));
                                }
                                updateHeader();
                            } finally {
                                healthPollInFlight = false;
                            }
                        },
                        "muse-loki")
                .start();
    }

    private void showHealthDetail() {
        revealChat();
        chatHidden = false;
        chatView.setText(LokiSecretary.healthDetail(healthCompact, healthUpdatedAt, healthEnergy));
        statusView.setText("歩数とカロリー");
        scheduleChatHide();
        pollLokiContextAsync();
    }

    private void showSecretary(String title, String path) {
        revealChat();
        chatHidden = false;
        statusView.setText(title + "を取得中...");
        new Thread(
                        () -> {
                            JSONObject json = healthClient == null ? null : healthClient.fetchJson(path);
                            String text;
                            if ("weather".equals(path)) text = LokiSecretary.weatherDetail(json);
                            else if ("today".equals(path)) text = LokiSecretary.scheduleDetail(json);
                            else if ("transit".equals(path)) {
                                if (json != null) transitJson = json;
                                text = LokiSecretary.navDetail(json, weatherJson);
                            } else if ("news".equals(path)) text = LokiSecretary.newsDetail(json);
                            else if ("mail".equals(path)) text = LokiSecretary.mailDetail(json);
                            else text = LokiSecretary.morningDetail(json);
                            final String shown = text;
                            ui.post(
                                    () -> {
                                        chatView.setText(shown);
                                        statusView.setText(title);
                                        updateHeader();
                                        scheduleChatHide();
                                        if (store.isSpeakerOn()
                                                && cloud != null
                                                && cloud.isConnected()
                                                && shown != null
                                                && shown.indexOf("まだ取得できていません") < 0) {
                                            cloud.sendTextMessage(
                                                    "次の内容を、前置きなしで短く日本語で伝えて。\n" + shown);
                                        }
                                    });
                        },
                        "muse-secretary")
                .start();
    }

    private String wifiSummary() {
        try {
            WifiManager wm =
                    (WifiManager) getApplicationContext().getSystemService(Context.WIFI_SERVICE);
            if (wm == null) return "Wi-Fi情報取得不可";
            if (!wm.isWifiEnabled()) return "Wi-Fi: OFF";
            WifiInfo info = wm.getConnectionInfo();
            String ssid = info != null ? info.getSSID() : "";
            int ip = info != null ? info.getIpAddress() : 0;
            String ipStr =
                    ip == 0
                            ? "未取得"
                            : String.format(
                                    "%d.%d.%d.%d",
                                    (ip & 0xff),
                                    (ip >> 8 & 0xff),
                                    (ip >> 16 & 0xff),
                                    (ip >> 24 & 0xff));
            return "Wi-Fi: ON\nSSID: "
                    + ssid
                    + "\nIP: "
                    + ipStr
                    + "\nInternet: "
                    + (isNetworkOnline() ? "接続OK" : "未接続");
        } catch (Exception e) {
            return "Wi-Fi確認エラー: " + e.getMessage();
        }
    }

    private void startPairingMode() {
        menuOpen = false;
        scrollMode = false;
        actionIndex = ACTION_SET;
        updateViewVisibility();
        tts.cancel();
        recorder.cancel();
        if (bluetoothAudio != null) bluetoothAudio.cancel();
        cloud.stop();
        hudView.setMode(MuseHudView.Mode.PAIRING);
        statusView.setText("🔗 ペアリング待機中");
        pairManager.start();
        updateHeader();
        refreshActionBar();
    }

    private void openMenu() {
        if (audioCapturing()) {
            recorder.cancel();
            if (bluetoothAudio != null) bluetoothAudio.cancel();
            ambientCapture = false;
            clearPendingAmbientWav();
            hudView.setMode(MuseHudView.Mode.IDLE);
        }
        scrollMode = false;
        menuOpen = true;
        menuFromHud = false;
        menuKind = MENU_MAIN;
        menuIndex = 0;
        updateViewVisibility();
        renderMenu();
        refreshActionBar();
    }

    private void closeMenu() {
        menuOpen = false;
        menuKind = MENU_MAIN;
        updateViewVisibility();
        refreshActionBar();
        if (ambientOn) scheduleAmbient(800L);
        scheduleChatHide();
    }

    private void updateViewVisibility() {
        boolean compact = store != null && store.isCompactHud();
        boolean hideChat =
                menuOpen || (chatHidden && compact && !scrollMode);
        LinearLayout.LayoutParams chatLp = (LinearLayout.LayoutParams) chatScroll.getLayoutParams();
        LinearLayout.LayoutParams menuLp = (LinearLayout.LayoutParams) menuView.getLayoutParams();
        if (menuOpen) {
            chatScroll.setVisibility(View.GONE);
            chatLp.height = 0;
            chatLp.weight = 0f;
            menuView.setVisibility(View.VISIBLE);
            menuLp.height = 0;
            menuLp.weight = 1f;
        } else {
            menuView.setVisibility(View.GONE);
            menuLp.height = 0;
            menuLp.weight = 0f;
            // Keep the comment band reserved so the Loki-style HUD stays at the bottom.
            chatScroll.setVisibility(hideChat ? View.INVISIBLE : View.VISIBLE);
            chatLp.height = 0;
            chatLp.weight = 1f;
        }
        chatScroll.setLayoutParams(chatLp);
        menuView.setLayoutParams(menuLp);
        if (hudView != null) hudView.setVisibility(menuOpen ? View.GONE : View.VISIBLE);
        if (actionBar != null) actionBar.setVisibility(menuOpen ? View.GONE : View.VISIBLE);
        applyNavigationLayout();
    }

    private void revealChat() {
        chatHidden = false;
        ui.removeCallbacks(hideIdleChat);
        updateViewVisibility();
        renderChat();
    }

    private void scheduleChatHide() {
        ui.removeCallbacks(hideIdleChat);
        if (store == null || !store.isCompactHud()) return;
        if (scrollMode || menuOpen || ttsSpeaking || translatingSpeech) return;
        if (audioCapturing() || capturing) return;
        ui.postDelayed(hideIdleChat, CHAT_IDLE_HIDE_MS);
    }

    private void hideIdleChatNow() {
        if (store == null || !store.isCompactHud()) return;
        if (scrollMode || menuOpen || ttsSpeaking || translatingSpeech
                || audioCapturing() || capturing) {
            ui.postDelayed(hideIdleChat, CHAT_IDLE_HIDE_MS);
            return;
        }
        chatHidden = true;
        updateViewVisibility();
        renderChat();
    }

    private String[] menuItems() {
        if (menuKind == MENU_AUDIO) {
            return new String[] {
                "再生 / 一時停止",
                "次の曲",
                "前の曲",
                "Bluetooth 90秒送り",
                "Bluetooth 90秒戻し",
                "再生アプリ 90秒送り",
                "再生アプリ 90秒戻し",
                "音量を上げる",
                "音量を下げる",
                "戻る"
            };
        }
        if (menuKind == MENU_TOPIC) {
            return new String[] {
                "朝のまとめ",
                "今日の天気",
                "今日の予定",
                "ニュース",
                "メール",
                "歩数とカロリー",
                "ナビと交通",
                "AMB：Bluetooth再生音",
                "AMB：聴覚",
                "AMB：視覚",
                "AMB：視覚と聴覚",
                ambientOn ? "TOPIC・AMBを停止" : "いまの周囲入力でAMB開始",
                "戻る"
            };
        }
        if (menuKind == MENU_KEEP) {
            return new String[] {
                keepOn ? "連続撮影を停止" : "開始：5秒間隔",
                "保存枚数を表示",
                "PC確認の方法",
                "戻る"
            };
        }
        if (menuKind == MENU_NAV_DISPLAY) {
            return new String[] {
                "操作モード（小さい地図）",
                "大きい地図・現在地追従",
                "全体マップ",
                "目的地・案内のメニュー",
                "ナビをリセット",
                "閉じる"
            };
        }
        if (menuKind == MENU_NAV_DETAIL) {
            return new String[] {"簡潔：次の操作を短く", "標準：操作と目印", "詳しく：次の案内も表示", "戻る"};
        }
        if (menuKind == MENU_NAV) {
            boolean navigating =
                    transitJson != null && transitJson.optBoolean("navigationActive", false);
            if (navigating) {
                return new String[] {
                    "小さい地図・操作モード",
                    "大きい地図・現在地追従",
                    "全体マップ",
                    "案内の状態",
                    "登録地点から開始",
                    "今日の予定の場所へ",
                    "一時停止",
                    "現在地から再開",
                    "案内を終了",
                    "ナビ表示を再開",
                    "ナビ案内の詳しさ",
                    "戻る"
                };
            }
            return new String[] {
                "案内の状態",
                "登録地点から開始",
                "今日の予定の場所へ",
                "一時停止",
                "現在地から再開",
                "案内を終了",
                "ナビ表示を再開",
                "操作モード（小さい地図）",
                "大きい地図・現在地追従",
                "全体マップ",
                "ナビ案内の詳しさ",
                "戻る"
            };
        }
        if (menuKind == MENU_PLACES) {
            ArrayList<String> labels = new ArrayList<>();
            if (navPlaces != null) {
                for (int i = 0; i < navPlaces.length(); i++) {
                    JSONObject place = navPlaces.optJSONObject(i);
                    if (place == null) continue;
                    String name = place.optString("name", "").trim();
                    if (name.isEmpty()) continue;
                    String kind = place.optString("kind", "");
                    labels.add(("home".equals(kind) ? "自宅 " : "work".equals(kind) ? "職場 " : "") + name);
                }
            }
            labels.add("戻る");
            return labels.toArray(new String[0]);
        }
        if (menuKind == MENU_MODES) {
            return new String[] {"徒歩", "自転車", "車", "公共交通", "戻る"};
        }
        if (menuKind == MENU_ROUTES) {
            ArrayList<String> labels = new ArrayList<>();
            if (navRoutes != null) {
                for (int i = 0; i < navRoutes.length(); i++) {
                    JSONObject route = navRoutes.optJSONObject(i);
                    labels.add(route == null ? "経路" : route.optString("label", "経路 " + (i + 1)));
                }
            }
            labels.add("戻る");
            return labels.toArray(new String[0]);
        }
        boolean spk = store.isSpeakerOn();
        return new String[] {
            "スピーカー読み上げ: " + (spk ? "ON → OFF" : "OFF → ON"),
            store.isFullBody() ? "表示：全身 → 顔に切替" : "表示：顔 → 全身に切替",
            "表示範囲：全画面" + ("full".equals(store.getDisplayArea()) ? " ●" : ""),
            "表示範囲：下半分" + ("lower".equals(store.getDisplayArea()) ? " ●" : ""),
            "表示範囲：上半分" + ("upper".equals(store.getDisplayArea()) ? " ●" : ""),
            "ナビ案内の詳しさ: " + CredentialStore.navDetailLabel(store.getNavDetailLevel()),
            "周囲の入力: " + CredentialStore.ambientModeLabel(store.getAmbientMode()),
            "音楽操作",
            "ナビ操作",
            "KEEP連続撮影",
            "Museクラウドへ再接続",
            "Wi-Fi / ネットワーク状態確認",
            "Muse BLEペアリング開始",
            "メニューを閉じる",
            "アプリを終了"
        };
    }

    private void renderMenu() {
        String[] items = menuItems();
        int visible = 8;
        int start = Math.max(0, Math.min(menuIndex - 3, items.length - visible));
        int end = Math.min(items.length, start + visible);
        String title =
                menuKind == MENU_AUDIO
                        ? "【音楽操作】"
                        : menuKind == MENU_NAV
                                ? "【ナビ操作】"
                                : menuKind == MENU_NAV_DISPLAY
                                        ? "【ナビ：画面モード】"
                                        : menuKind == MENU_NAV_DETAIL
                                                ? "【ナビ案内の詳しさ】"
                                                : menuKind == MENU_PLACES
                                        ? "【目的地】"
                                        : menuKind == MENU_MODES
                                                ? "【移動手段】"
                                                : menuKind == MENU_ROUTES
                                                        ? "【経路】"
                                                        : menuKind == MENU_TOPIC
                                                                ? "【TOPIC】"
                                                                : menuKind == MENU_KEEP
                                                                        ? "【KEEP】"
                                                                        : "【設定メニュー】";
        StringBuilder sb = new StringBuilder(title + "\n\n");
        if (start > 0) sb.append("  …\n");
        for (int i = start; i < end; i++) {
            sb.append(i == menuIndex ? "▶ " : "　 ");
            sb.append(items[i]).append("\n");
        }
        if (end < items.length) sb.append("  …\n");
        menuView.setText(sb.toString());
    }

    private void activateMenuItem() {
        int idx = menuIndex;
        if (menuKind != MENU_MAIN) {
            activateSubMenu(idx);
            return;
        }
        closeMenu();
        switch (idx) {
            case 0:
                toggleSpeaker();
                break;
            case 1:
                boolean fullBody = !store.isFullBody();
                store.setFullBody(fullBody);
                applyDisplayMode();
                statusView.setText(fullBody ? "全身表示" : "顔表示");
                refreshActionBar();
                break;
            case 2:
                store.setDisplayArea("full");
                applyDisplayMode();
                statusView.setText("表示範囲：全画面");
                refreshActionBar();
                break;
            case 3:
                store.setDisplayArea("lower");
                applyDisplayMode();
                statusView.setText("表示範囲：下半分");
                refreshActionBar();
                break;
            case 4:
                store.setDisplayArea("upper");
                applyDisplayMode();
                statusView.setText("表示範囲：上半分");
                refreshActionBar();
                break;
            case 5:
                openMenuKind(MENU_NAV_DETAIL);
                break;
            case 6:
                String nextMode = store.cycleAmbientMode();
                statusView.setText("周囲の入力: " + CredentialStore.ambientModeLabel(nextMode));
                refreshActionBar();
                break;
            case 7:
                openMenuKind(MENU_AUDIO);
                break;
            case 8:
                openMenuKind(MENU_NAV);
                break;
            case 9:
                openMenuKind(MENU_KEEP);
                break;
            case 10:
                pairManager.stop();
                actionIndex = ACTION_SET;
                cloud.reconnect();
                updateHeader();
                refreshActionBar();
                break;
            case 11:
                revealChat();
                chatView.setText("【ネットワーク状態】\n\n" + wifiSummary());
                statusView.setText("ネットワーク確認");
                updateHeader();
                break;
            case 12:
                startPairingMode();
                break;
            case 13:
                actionIndex = ACTION_SET;
                refreshActionBar();
                break;
            case 14:
                finish();
                break;
            default:
                break;
        }
    }

    private void openMenuKind(int kind) {
        menuOpen = true;
        menuKind = kind;
        menuIndex = 0;
        updateViewVisibility();
        renderMenu();
        refreshActionBar();
    }

    private int parentMenuKind() {
        if (menuKind == MENU_PLACES) return MENU_NAV;
        if (menuKind == MENU_MODES) return MENU_PLACES;
        if (menuKind == MENU_ROUTES) return MENU_MODES;
        if (menuKind == MENU_NAV_DETAIL) return MENU_MAIN;
        if (menuKind == MENU_TOPIC
                || menuKind == MENU_KEEP
                || menuKind == MENU_AUDIO
                || menuKind == MENU_NAV
                || menuKind == MENU_NAV_DISPLAY) {
            return MENU_MAIN;
        }
        return MENU_MAIN;
    }

    private void activateSubMenu(int idx) {
        String[] items = menuItems();
        if (idx < 0 || idx >= items.length) return;
        if ("戻る".equals(items[idx]) || "閉じる".equals(items[idx])) {
            if ("閉じる".equals(items[idx])) closeMenu();
            else openMenuKind(parentMenuKind());
            return;
        }
        if (menuKind == MENU_NAV_DISPLAY) {
            activateNavDisplayItem(idx);
            return;
        }
        if (menuKind == MENU_NAV_DETAIL) {
            store.setNavDetailLevel(idx);
            closeMenu();
            updateNavigationMap();
            statusView.setText("ナビ案内：" + CredentialStore.navDetailLabel(idx));
            return;
        }
        if (menuKind == MENU_AUDIO) {
            activateAudioItem(idx);
            return;
        }
        if (menuKind == MENU_NAV) {
            activateNavItem(idx);
            return;
        }
        if (menuKind == MENU_PLACES) {
            chooseNavPlace(idx);
            return;
        }
        if (menuKind == MENU_MODES) {
            chooseNavMode(idx);
            return;
        }
        if (menuKind == MENU_ROUTES) {
            chooseNavRoute(idx);
            return;
        }
        if (menuKind == MENU_TOPIC) {
            activateTopicItem(idx);
            return;
        }
        if (menuKind == MENU_KEEP) {
            activateKeepItem(idx);
        }
    }

    private void activateTopicItem(int idx) {
        if (idx == 0) {
            closeMenu();
            showSecretary("朝のまとめ", "morning");
        } else if (idx == 1) {
            closeMenu();
            showSecretary("今日の天気", "weather");
        } else if (idx == 2) {
            closeMenu();
            showSecretary("今日の予定", "today");
        } else if (idx == 3) {
            closeMenu();
            showSecretary("ニュース", "news");
        } else if (idx == 4) {
            closeMenu();
            showSecretary("メール", "mail");
        } else if (idx == 5) {
            closeMenu();
            showHealthDetail();
        } else if (idx == 6) {
            closeMenu();
            showSecretary("ナビと交通", "transit");
        } else if (idx == 7) {
            startAmbientMode("bluetooth");
        } else if (idx == 8) {
            startAmbientMode("hearing");
        } else if (idx == 9) {
            startAmbientMode("vision");
        } else if (idx == 10) {
            startAmbientMode("both");
        } else if (idx == 11) {
            closeMenu();
            if (ambientOn) setAmbient(false);
            else setAmbient(true);
        }
    }

    private void activateKeepItem(int idx) {
        if (idx == 0) {
            closeMenu();
            setKeep(!keepOn);
        } else if (idx == 1) {
            closeMenu();
            revealChat();
            chatView.setText("【KEEP】\n保存枚数 " + keepPhotoCount() + "\n間隔 5秒");
            statusView.setText(keepOn ? "KEEP連続撮影中" : "KEEP停止中");
        } else if (idx == 2) {
            closeMenu();
            revealChat();
            chatView.setText(
                    "【KEEPのPC確認】\n写真はスマホの電脳秘書ロキへ送ります。\nPCでは、ロキと同じ「写真・会話」画面から一覧、保存、削除ができます。\n削除するとグラスの原本も消えます。Museへの自動送信はありません。");
            statusView.setText("KEEP保存 " + keepPhotoCount() + "枚");
        }
    }

    private void startAmbientMode(String mode) {
        store.setAmbientMode(mode);
        closeMenu();
        setAmbient(true);
        statusView.setText("周囲の入力: " + CredentialStore.ambientModeLabel(mode));
    }

    private void activateAudioItem(int idx) {
        if (idx == 0) runGlassAudio("toggle", 0);
        else if (idx == 1) runGlassAudio("next", 0);
        else if (idx == 2) runGlassAudio("previous", 0);
        else if (idx == 3) runGlassAudio("seek", MEDIA_SKIP_MS);
        else if (idx == 4) runGlassAudio("seek", -MEDIA_SKIP_MS);
        else if (idx == 5) seekPhoneMedia(MEDIA_SKIP_MS);
        else if (idx == 6) seekPhoneMedia(-MEDIA_SKIP_MS);
        else if (idx == 7) {
            GlassAudioControl.adjustVolume(this, 1, (ok, message) -> statusView.setText(message));
        } else if (idx == 8) {
            GlassAudioControl.adjustVolume(this, -1, (ok, message) -> statusView.setText(message));
        }
    }

    private void activateNavDisplayItem(int idx) {
        if (idx >= 0 && idx <= 2) {
            setNavDisplayMode(idx);
        } else if (idx == 3) {
            openMenuKind(MENU_NAV);
        } else if (idx == 4) {
            closeMenu();
            runNavAction("stop");
        }
    }

    private void activateNavItem(int idx) {
        boolean navigating =
                transitJson != null && transitJson.optBoolean("navigationActive", false);
        if (navigating) {
            if (idx <= 2) {
                setNavDisplayMode(idx);
                return;
            }
            idx -= 3;
        }
        if (idx == 0) {
            closeMenu();
            showSecretary("ナビと交通", "transit");
        } else if (idx == 1) {
            loadNavPlaces(false);
        } else if (idx == 2) {
            loadNavPlaces(true);
        } else if (idx == 3) {
            runNavAction("pause_guidance");
        } else if (idx == 4) {
            runNavAction("resume_guidance");
        } else if (idx == 5) {
            runNavAction("stop");
        } else if (idx == 6) {
            runNavPath("ナビ表示", "navigation_hud?action=show");
        } else if (!navigating && idx >= 7 && idx <= 9) {
            setNavDisplayMode(idx - 7);
        } else if ((navigating && idx == 7) || (!navigating && idx == 10)) {
            openMenuKind(MENU_NAV_DETAIL);
        }
    }

    private void runGlassAudio(String action, long delta) {
        statusView.setText("音楽を操作中...");
        GlassAudioControl.execute(
                this,
                action,
                delta,
                (ok, message) ->
                        ui.post(
                                () -> {
                                    statusView.setText(
                                            message == null || message.isEmpty()
                                                    ? (ok ? "音楽操作を送りました" : "音楽操作できません")
                                                    : message);
                                    if (mediaMonitor != null) mediaMonitor.refresh();
                                    refreshActionBar();
                                }));
    }

    private void seekPhoneMedia(long delta) {
        statusView.setText("再生アプリを確認中...");
        new Thread(
                        () -> {
                            JSONObject sessions =
                                    healthClient == null ? null : healthClient.fetchJson("media_sessions");
                            String session = "";
                            String app = "";
                            JSONArray rows = sessions == null ? null : sessions.optJSONArray("sessions");
                            if (rows != null) {
                                for (int i = 0; i < rows.length(); i++) {
                                    JSONObject row = rows.optJSONObject(i);
                                    if (row != null
                                            && row.optBoolean("seek")
                                            && !row.optString("id").isEmpty()) {
                                        session = row.optString("id");
                                        app = row.optString("app");
                                        break;
                                    }
                                }
                            }
                            JSONObject result = null;
                            if (!session.isEmpty() && healthClient != null) {
                                try {
                                    JSONObject request =
                                            new JSONObject()
                                                    .put("requestId", UUID.randomUUID().toString())
                                                    .put("session", session)
                                                    .put("delta", delta)
                                                    .put("createdAt", System.currentTimeMillis());
                                    result =
                                            healthClient.postForm(
                                                    "media_seek",
                                                    "request=" + LokiHealthClient.encode(request.toString()));
                                } catch (Exception ignored) {
                                }
                            }
                            final String message =
                                    result != null
                                            ? result.optString("message", "再生位置を確認してください")
                                            : sessions == null
                                                    ? "スマホのロキに接続できません。"
                                                    : sessions.optString(
                                                            "message", "90秒送りできる再生アプリがありません。");
                            final String prefix = app.isEmpty() ? "" : app + "：";
                            ui.post(() -> statusView.setText(prefix + message));
                        },
                        "muse-media")
                .start();
    }

    private void loadNavPlaces(boolean calendar) {
        statusView.setText(calendar ? "予定の場所を取得中..." : "登録地点を取得中...");
        new Thread(
                        () -> {
                            JSONObject json =
                                    healthClient == null
                                            ? null
                                            : healthClient.fetchJson(
                                                    calendar
                                                            ? "navigation_calendar?day=0"
                                                            : "navigation_places");
                            JSONArray items =
                                    json == null
                                            ? null
                                            : json.optJSONArray(calendar ? "items" : "places");
                            ui.post(
                                    () -> {
                                        navPlaces = items;
                                        if (items == null || items.length() == 0) {
                                            statusView.setText(
                                                    json == null
                                                            ? "スマホのロキに接続できません。"
                                                            : json.optString(
                                                                    "message", "選べる目的地がありません。"));
                                            return;
                                        }
                                        if (calendar) {
                                            JSONArray places = new JSONArray();
                                            for (int i = 0; i < items.length(); i++) {
                                                JSONObject item = items.optJSONObject(i);
                                                if (item == null || !item.optBoolean("available", true)) {
                                                    continue;
                                                }
                                                try {
                                                    places.put(
                                                            new JSONObject()
                                                                    .put(
                                                                            "name",
                                                                            item.optString(
                                                                                    "title",
                                                                                    item.optString(
                                                                                            "label", "予定")))
                                                                    .put(
                                                                            "query",
                                                                            item.optString("location", "")));
                                                } catch (Exception ignored) {
                                                }
                                            }
                                            navPlaces = places;
                                        }
                                        openMenuKind(MENU_PLACES);
                                    });
                        },
                        "muse-nav-places")
                .start();
    }

    private void chooseNavPlace(int idx) {
        if (navPlaces == null) return;
        int seen = -1;
        for (int i = 0; i < navPlaces.length(); i++) {
            JSONObject place = navPlaces.optJSONObject(i);
            if (place == null || place.optString("name", "").trim().isEmpty()) continue;
            seen++;
            if (seen == idx) {
                navDestName = place.optString("name", "").trim();
                navDestQuery = place.optString("query", navDestName).trim();
                if (navDestQuery.isEmpty()) navDestQuery = navDestName;
                openMenuKind(MENU_MODES);
                return;
            }
        }
    }

    private void chooseNavMode(int idx) {
        if (idx == 0) navMode = "walking";
        else if (idx == 1) navMode = "bicycling";
        else if (idx == 2) navMode = "driving";
        else if (idx == 3) navMode = "transit";
        else return;
        if ("transit".equals(navMode)) {
            loadNavRoutes();
            return;
        }
        startNav(null);
    }

    private void loadNavRoutes() {
        statusView.setText("経路候補を取得中...");
        new Thread(
                        () -> {
                            String path =
                                    "navigation_routes?destination="
                                            + LokiHealthClient.encode(navDestQuery)
                                            + "&name="
                                            + LokiHealthClient.encode(navDestName)
                                            + "&mode=transit";
                            JSONObject json = healthClient == null ? null : healthClient.fetchJson(path);
                            JSONArray choices = json == null ? null : json.optJSONArray("choices");
                            ui.post(
                                    () -> {
                                        navRoutes = choices;
                                        if (choices == null || choices.length() == 0) {
                                            statusView.setText(
                                                    json == null
                                                            ? "経路候補を取得できません。"
                                                            : json.optString("error", "経路候補がありません。"));
                                            return;
                                        }
                                        openMenuKind(MENU_ROUTES);
                                    });
                        },
                        "muse-nav-routes")
                .start();
    }

    private void chooseNavRoute(int idx) {
        if (navRoutes == null || idx < 0 || idx >= navRoutes.length()) return;
        JSONObject route = navRoutes.optJSONObject(idx);
        if (route == null) return;
        startNav(route.optString("id", ""));
    }

    private void startNav(String routeChoice) {
        closeMenu();
        statusView.setText("ナビを開始しています...");
        new Thread(
                        () -> {
                            String path =
                                    "navigation_start?destination="
                                            + LokiHealthClient.encode(navDestQuery)
                                            + "&name="
                                            + LokiHealthClient.encode(navDestName)
                                            + "&mode="
                                            + navMode
                                            + "&id="
                                            + UUID.randomUUID();
                            if (routeChoice != null && !routeChoice.isEmpty()) {
                                path += "&routeChoice=" + LokiHealthClient.encode(routeChoice);
                            }
                            JSONObject json = healthClient == null ? null : healthClient.fetchJson(path);
                            ui.post(
                                    () -> {
                                        boolean ok = json != null && json.optBoolean("ok", false);
                                        statusView.setText(
                                                json == null
                                                        ? "ナビを開始できません。スマホのロキを確認してください。"
                                                        : json.optString(
                                                                "message",
                                                                ok ? "案内を開始しました" : "ナビを開始できませんでした"));
                                        pollLokiContextAsync();
                                    });
                        },
                        "muse-nav-start")
                .start();
    }

    private void runNavAction(String action) {
        runNavPath("ナビ操作", "navigation_action?action=" + action);
    }

    private void runNavPath(String title, String path) {
        statusView.setText(title + "中...");
        new Thread(
                        () -> {
                            JSONObject json = healthClient == null ? null : healthClient.fetchJson(path);
                            ui.post(
                                    () -> {
                                        statusView.setText(
                                                json == null
                                                        ? title + "できませんでした"
                                                        : json.optString("message", title + "を送りました"));
                                        pollLokiContextAsync();
                                    });
                        },
                        "muse-nav-action")
                .start();
    }

    private void handleSpokenControl(String transcript) {
        String text = transcript == null ? "" : transcript.replaceAll("[\\s　]", "");
        if (text.contains("音楽") || text.contains("曲") || text.contains("Bluetooth") || text.contains("ブルートゥース")) {
            if ((text.contains("90秒") || text.contains("30秒"))
                    && (text.contains("戻") || text.contains("もど"))) {
                runGlassAudio("seek", -MEDIA_SKIP_MS);
            } else if ((text.contains("90秒") || text.contains("30秒"))
                    && (text.contains("送") || text.contains("先") || text.contains("飛ば"))) {
                runGlassAudio("seek", MEDIA_SKIP_MS);
            } else if (text.contains("次")) {
                runGlassAudio("next", 0);
            } else if (text.contains("前")) {
                runGlassAudio("previous", 0);
            } else if (text.contains("止め") || text.contains("停止") || text.contains("一時停止")) {
                runGlassAudio("pause", 0);
            } else if (text.contains("再生") || text.contains("再開") || text.contains("かけて")) {
                runGlassAudio("play", 0);
            }
        }
        if (text.contains("ナビ")
                && (text.contains("止め") || text.contains("終了") || text.contains("停止"))) {
            runNavAction("stop");
        } else if (text.contains("ナビ") && (text.contains("再開") || text.contains("続け"))) {
            runNavAction("resume_guidance");
        }
        if (text.contains("キープ") || text.contains("KEEP") || text.contains("キープ撮影")) {
            if (text.contains("止め") || text.contains("停止") || text.contains("終了")) {
                setKeep(false);
            } else if (text.contains("開始") || text.contains("撮") || text.contains("スタート")) {
                setKeep(true);
            }
        }
    }

    private void toggleSpeaker() {
        boolean next = !store.isSpeakerOn();
        store.setSpeakerOn(next);
        if (!next) tts.cancel();
        statusView.setText(next ? "♪ スピーカー ON" : "スピーカー OFF（字幕のみ）");
        updateHeader();
        refreshActionBar();
    }

    private void handleTalkAction() {
        revealChat();
        if (pairManager.isActive()) {
            statusView.setText("ペアリング待機中（☰設定で操作可）");
            return;
        }
        if (ttsSpeaking) {
            tts.cancel();
        }
        if (voiceLoop && !micRecording() && !cloud.isSending() && !ttsSpeaking) {
            stopVoiceLoop();
            return;
        }
        if (micRecording()) {
            statusView.setText("🎤 録音終了・Museへ送信中...");
            hudView.setMode(MuseHudView.Mode.THINKING);
            recorder.stopAndSend();
            refreshActionBar();
            return;
        }
        if (!cloud.isConnected()) {
            statusView.setText("再接続を試みています...");
            cloud.reconnect();
            updateHeader();
            return;
        }
        if (cloud.isSending() || capturing || ambientCapture) {
            statusView.setText("送信中です。しばらくお待ちください...");
            return;
        }
        voiceLoop = true;
        if (ambientOn) {
            ui.removeCallbacks(ambientTick);
            if (ambientCapture) {
                recorder.cancel();
                if (bluetoothAudio != null) bluetoothAudio.cancel();
                ambientCapture = false;
            }
        }
        startConversationListen();
    }

    private void startConversationListen() {
        if (!voiceLoop) return;
        statusView.setText("🎤 会話中... 話し終えると送ります");
        hudView.setMode(MuseHudView.Mode.LISTENING);
        recorder.startConversation();
        refreshActionBar();
    }

    private void stopVoiceLoop() {
        voiceLoop = false;
        ui.removeCallbacks(resumeVoiceLoop);
        if (micRecording()) recorder.cancel();
        statusView.setText("会話を終了しました");
        hudView.setMode(MuseHudView.Mode.IDLE);
        refreshActionBar();
        if (ambientOn) scheduleAmbient(800L);
        scheduleChatHide();
    }

    private final Runnable resumeVoiceLoop =
            new Runnable() {
                @Override
                public void run() {
                    if (!voiceLoop || menuOpen || capturing || cloud == null) return;
                    if (ttsSpeaking || translatingSpeech || cloud.isSending() || micRecording()) {
                        ui.postDelayed(this, 400L);
                        return;
                    }
                    if (!cloud.isConnected()) {
                        ui.postDelayed(this, 1200L);
                        return;
                    }
                    startConversationListen();
                }
            };

    private void scheduleVoiceLoopResume() {
        if (!voiceLoop) return;
        ui.removeCallbacks(resumeVoiceLoop);
        ui.postDelayed(resumeVoiceLoop, 500L);
    }

    private void onShortTap() {
        long now = System.currentTimeMillis();
        if (now - lastTapMs < 180L) return;
        lastTapMs = now;

        if (menuOpen) {
            activateMenuItem();
            return;
        }
        if (audioCapturing()) {
            if (ambientCapture) {
                if (actionIndex == ACTION_TOPIC) setAmbient(false);
                else statusView.setText("周囲の音を聞いています");
                return;
            }
            handleTalkAction();
            return;
        }
        if (capturing) {
            return;
        }
        if (scrollMode) {
            scrollMode = false;
            actionIndex = ACTION_VOICE;
            statusView.setText("オンライン（タップして話す）");
            updateViewVisibility();
            renderChat();
            refreshActionBar();
            scheduleChatHide();
            return;
        }

        switch (actionIndex) {
            case ACTION_CAM:
                handleCamAction();
                break;
            case ACTION_READ:
                handleLookAction();
                break;
            case ACTION_PLAY:
                runGlassAudio("toggle", 0);
                break;
            case ACTION_BT90:
                skipMediaForward();
                break;
            case ACTION_NAV:
                openHudMenu(MENU_NAV_DISPLAY);
                break;
            case ACTION_TOPIC:
                if (ambientOn) setAmbient(false);
                else openHudMenu(MENU_TOPIC);
                break;
            case ACTION_KEEP:
                setKeep(!keepOn);
                break;
            case ACTION_VOICE:
                handleTalkAction();
                break;
            case ACTION_SET:
                openMenu();
                break;
            default:
                break;
        }
    }

    private void handleCamAction() {
        try {
            Intent launch = getPackageManager().getLaunchIntentForPackage("com.example.rokidzoomcamera");
            if (launch == null) {
                launch = new Intent();
                launch.setComponent(
                        new ComponentName(
                                "com.example.rokidzoomcamera",
                                "com.example.rokidzoomcamera.MainActivity"));
            }
            launch.addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP | Intent.FLAG_ACTIVITY_CLEAR_TOP);
            startActivity(launch);
            statusView.setText("カメラを開きました");
        } catch (Exception e) {
            statusView.setText("カメラアプリがないので撮影します");
            handleLookAction();
        }
    }

    private void skipMediaForward() {
        statusView.setText("90秒先へ送っています...");
        GlassAudioControl.execute(
                this,
                "seek",
                MEDIA_SKIP_MS,
                (ok, message) ->
                        ui.post(
                                () -> {
                                    if (ok) {
                                        statusView.setText(
                                                message == null || message.isEmpty()
                                                        ? "90秒先へ送りました"
                                                        : message);
                                    } else {
                                        seekPhoneMedia(MEDIA_SKIP_MS);
                                    }
                                }));
    }

    private void setNavDisplayMode(int mode) {
        navDisplayMode = mode < 0 || mode > 2 ? 0 : mode;
        store.setNavDisplayMode(navDisplayMode);
        closeMenu();
        applyDisplayMode();
        updateNavigationMap();
        applyNavigationLayout();
        String[] labels = {"小さい地図", "大きい地図", "全体地図"};
        boolean navigating =
                transitJson != null && transitJson.optBoolean("navigationActive", false);
        statusView.setText(
                navigating
                        ? "ナビ表示：" + labels[navDisplayMode]
                        : "ナビ表示：" + labels[navDisplayMode] + "（案内開始後）");
    }

    private void updateNavigationMap() {
        ui.post(
                () -> {
                    if (mapView == null) return;
                    mapView.setOverview(navDisplayMode == NAV_DISPLAY_OVERVIEW);
                    mapView.setTransit(transitJson);
                    String hud = LokiSecretary.navHud(transitJson, store == null ? 1 : store.getNavDetailLevel());
                    mapView.setCaption(navCaption(store == null ? 1 : store.getNavDetailLevel()));
                    if (navCaptionView != null) navCaptionView.setText(hud);
                    if (navInfoView != null) navInfoView.setText(hud);
                    boolean active = navigationActive();
                    if (active != lastNavigationActive) {
                        lastNavigationActive = active;
                        applyDisplayMode();
                    } else {
                        applyDisplayArea();
                        applyNavigationLayout();
                    }
                });
    }

    private String navCaption(int detail) {
        if (transitJson == null) return "";
        String instruction = transitJson.optString("instruction", "").trim();
        String distance = transitJson.optString("nextDistance", "").trim();
        String destination = transitJson.optString("destination", "").trim();
        if (destination.isEmpty()) destination = transitJson.optString("name", "").trim();
        if (detail <= 0) return instruction;
        String line = (instruction + (distance.isEmpty() ? "" : "  " + distance)).trim();
        if (detail >= 2 && !destination.isEmpty()) {
            line = line.isEmpty() ? destination : line + "\n" + destination;
        }
        return line;
    }

    private void applyNavigationLayout() {
        if (mapView == null || chatScroll == null || mapRow == null) return;
        boolean navigating =
                transitJson != null && transitJson.optBoolean("navigationActive", false);
        boolean showMap = !menuOpen && navigating;
        mapRow.setVisibility(showMap ? View.VISIBLE : View.GONE);
        mapView.setVisibility(showMap ? View.VISIBLE : View.GONE);
        navCaptionView.setVisibility(View.GONE);
        if (navInfoView != null) {
            navInfoView.setVisibility(showMap ? View.VISIBLE : View.GONE);
        }
        LinearLayout.LayoutParams rowLp = (LinearLayout.LayoutParams) mapRow.getLayoutParams();
        LinearLayout.LayoutParams mapLp = (LinearLayout.LayoutParams) mapView.getLayoutParams();
        LinearLayout.LayoutParams chatLp = (LinearLayout.LayoutParams) chatScroll.getLayoutParams();
        int available = rootLayout == null ? 0 : rootLayout.getHeight();
        boolean half = wantsHalfDisplayArea();
        if (navInfoView != null) {
            navInfoView.setMaxLines(half ? (navDisplayMode == NAV_DISPLAY_SMALL ? 3 : 4) : 8);
            navInfoView.setTextSize(TypedValue.COMPLEX_UNIT_SP, half ? 11 : 12);
        }
        if (showMap && navDisplayMode == NAV_DISPLAY_SMALL) {
            int reserved =
                    visibleHeight(navInfoView, dp(half ? 60 : 96))
                            + visibleHeight(actionBar, dp(28))
                            + visibleHeight(topRow, dp(half ? (store != null && store.isFullBody() ? 156 : 104) : 120))
                            + dp(10);
            rowLp.height = clampMapHeight(dp(half ? 72 : 108), available, reserved);
            rowLp.weight = 0f;
            mapLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            mapLp.weight = 1f;
            chatLp.height = 0;
            chatLp.weight = half ? 0f : 1f;
            chatScroll.setVisibility(half ? View.GONE : View.VISIBLE);
            if (hudView != null) hudView.setVisibility(View.VISIBLE);
            if (topRow != null) topRow.setVisibility(View.VISIBLE);
        } else if (showMap) {
            rowLp.height = 0;
            rowLp.weight = 1f;
            mapLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            mapLp.weight = 1f;
            chatLp.height = 0;
            chatLp.weight = 0f;
            chatScroll.setVisibility(View.GONE);
            if (hudView != null) hudView.setVisibility(View.GONE);
            if (topRow != null) topRow.setVisibility(View.GONE);
        } else {
            rowLp.height = 0;
            rowLp.weight = 0f;
            mapLp.width = LinearLayout.LayoutParams.MATCH_PARENT;
            mapLp.weight = 1f;
            chatLp.weight = menuOpen ? 0f : 1f;
            if (topRow != null) topRow.setVisibility(View.VISIBLE);
        }
        mapRow.setLayoutParams(rowLp);
        mapView.setLayoutParams(mapLp);
        chatScroll.setLayoutParams(chatLp);
    }

    private int visibleHeight(View view, int fallback) {
        if (view == null || view.getVisibility() == View.GONE) return 0;
        return view.getHeight() > 0 ? view.getHeight() : fallback;
    }

    private int clampMapHeight(int requested, int available, int reserved) {
        if (available <= 0) return requested;
        return Math.max(dp(48), Math.min(requested, Math.max(dp(48), available - reserved)));
    }

    private void openHudMenu(int kind) {
        menuFromHud = true;
        openMenuKind(kind);
    }

    private void setKeep(boolean enable) {
        ui.removeCallbacks(keepTick);
        keepOn = enable;
        if (!enable) {
            keepCapturing = false;
            statusView.setText("KEEPを停止しました  保存 " + keepPhotoCount() + "枚");
            refreshActionBar();
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            keepOn = false;
            requestPermissions(new String[] {Manifest.permission.CAMERA}, REQ_CAMERA);
            statusView.setText("カメラ権限を許可してください");
            refreshActionBar();
            return;
        }
        statusView.setText("KEEP連続撮影開始：5秒間隔");
        refreshActionBar();
        ui.post(keepTick);
    }

    private void captureKeepFrame() {
        if (!keepOn) return;
        if (capturing || keepCapturing || (camera != null && camera.isBusy())) {
            ui.postDelayed(keepTick, 800L);
            return;
        }
        keepCapturing = true;
        camera.capture(
                new GlassesCamera.Callback() {
                    @Override
                    public void onJpeg(byte[] jpeg) {
                        ui.post(
                                () -> {
                                    keepCapturing = false;
                                    if (keepOn) {
                                        saveKeepJpeg(jpeg);
                                        keepCount = keepPhotoCount();
                                        statusView.setText("KEEP撮影中  保存 " + keepCount + "枚");
                                        ui.postDelayed(keepTick, 5000L);
                                    }
                                });
                    }

                    @Override
                    public void onError(String message) {
                        ui.post(
                                () -> {
                                    keepCapturing = false;
                                    if (keepOn) {
                                        statusView.setText(message);
                                        ui.postDelayed(keepTick, 5000L);
                                    }
                                });
                    }
                });
    }

    private void saveKeepJpeg(byte[] jpeg) {
        if (jpeg == null || jpeg.length == 0) return;
        File dir = new File(getFilesDir(), "keep");
        if (!dir.exists() && !dir.mkdirs()) return;
        File[] old = dir.listFiles();
        if (old != null && old.length >= 400) {
            Arrays.sort(old);
            for (int i = 0; i < old.length - 399; i++) {
                //noinspection ResultOfMethodCallIgnored
                old[i].delete();
            }
        }
        File outFile = new File(dir, "keep-" + System.currentTimeMillis() + ".jpg");
        FileOutputStream out = null;
        try {
            out = new FileOutputStream(outFile);
            out.write(jpeg);
        } catch (Exception ignored) {
        } finally {
            if (out != null) {
                try {
                    out.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (keepPhoneSync != null) keepPhoneSync.request();
    }

    @Override
    public int keepPhotoCount() {
        File dir = new File(getFilesDir(), "keep");
        File[] files = dir.listFiles();
        return files == null ? 0 : files.length;
    }

    @Override
    public boolean keepRunning() {
        return keepOn;
    }

    @Override
    public void setKeepFromConsole(boolean enable) {
        setKeep(enable);
    }

    private long lastSwipeMs = 0L;

    private void onSwipeStep(int dir) {
        long now = System.currentTimeMillis();
        if (now - lastSwipeMs < 180L) return;
        lastSwipeMs = now;
        if (menuOpen) {
            int len = menuItems().length;
            menuIndex = (menuIndex + dir + len) % len;
            renderMenu();
            return;
        }
        if (scrollMode) {
            chatScroll.smoothScrollBy(0, dir * dp(110));
            return;
        }
        if (audioCapturing() || capturing) {
            return;
        }
        actionIndex = (actionIndex + dir + ACTION_COUNT) % ACTION_COUNT;
        refreshActionBar();
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent event) {
        int code = event.getKeyCode();
        int action = event.getAction();
        Log.d(TAG, "KeyEvent action=" + action + " code=" + code + " repeat=" + event.getRepeatCount());

        boolean isConfirm =
                code == KeyEvent.KEYCODE_ENTER
                        || code == KeyEvent.KEYCODE_DPAD_CENTER
                        || code == KeyEvent.KEYCODE_NUMPAD_ENTER;

        if (isConfirm) {
            if (action == KeyEvent.ACTION_DOWN) {
                return true;
            }
            if (action == KeyEvent.ACTION_UP) {
                onShortTap();
                return true;
            }
        }

        if (action == KeyEvent.ACTION_DOWN) {
            if (code == KeyEvent.KEYCODE_MENU) {
                if (menuOpen) closeMenu();
                else openMenu();
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_LEFT) {
                onSwipeStep(-1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_RIGHT) {
                onSwipeStep(1);
                return true;
            }
            if (code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN) {
                // Rokid touchpad (ROKID,PSOC-TP-R) emits DPAD_LEFT+UP or DPAD_RIGHT+DOWN
                // for a single physical swipe; consume UP/DOWN so 1 swipe = exactly 1 step.
                return true;
            }
            if (code == KeyEvent.KEYCODE_BACK || code == KeyEvent.KEYCODE_ESCAPE) {
                if (menuOpen) {
                    if (menuKind != MENU_MAIN) {
                        if (menuFromHud
                                && (menuKind == MENU_TOPIC
                                        || menuKind == MENU_NAV
                                        || menuKind == MENU_NAV_DISPLAY
                                        || menuKind == MENU_NAV_DETAIL
                                        || menuKind == MENU_KEEP
                                        || menuKind == MENU_AUDIO)) {
                            closeMenu();
                        } else {
                            openMenuKind(parentMenuKind());
                        }
                        return true;
                    }
                    closeMenu();
                    return true;
                }
                if (scrollMode) {
                    scrollMode = false;
                    actionIndex = ACTION_VOICE;
                    refreshActionBar();
                    return true;
                }
                if (audioCapturing() || voiceLoop) {
                    boolean wasAmbient = ambientCapture;
                    voiceLoop = false;
                    ui.removeCallbacks(resumeVoiceLoop);
                    recorder.cancel();
                    if (bluetoothAudio != null) bluetoothAudio.cancel();
                    ambientCapture = false;
                    clearPendingAmbientWav();
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    statusView.setText(wasAmbient ? "周囲の取得をキャンセルしました" : "会話を終了しました");
                    refreshActionBar();
                    if (wasAmbient && ambientOn) scheduleAmbient(1500L);
                    else if (ambientOn) scheduleAmbient(800L);
                    return true;
                }
                if (ttsSpeaking) {
                    tts.cancel();
                    return true;
                }
                finish();
                return true;
            }
        }
        return super.dispatchKeyEvent(event);
    }

    // ---- MuseCloudClient.Listener ----

    @Override
    public void onConnectionState(String state, String detail) {
        ui.post(
                () -> {
                    connectionState = state;
                    statusView.setText(detail);
                    if ("connected".equals(state)) {
                        if (!audioCapturing() && !ttsSpeaking) {
                            hudView.setMode(MuseHudView.Mode.IDLE);
                        }
                    } else if ("connecting".equals(state) || "reconnecting".equals(state)) {
                        hudView.setMode(MuseHudView.Mode.CONNECTING);
                    } else if ("unpaired".equals(state)) {
                        hudView.setMode(MuseHudView.Mode.PAIRING);
                    } else {
                        hudView.setMode(MuseHudView.Mode.ERROR);
                        if (ambientOn) {
                            ambientAwaitingReply = false;
                            ambientCapture = false;
                            scheduleAmbient(8000L);
                        }
                    }
                    updateHeader();
                    refreshActionBar();
                });
    }

    @Override
    public void onMessagesUpdated(List<MuseCloudClient.ChatMessage> messages) {
        ui.post(
                () -> {
                    if (messages.isEmpty()) return;
                    lastMessages = new ArrayList<>(messages);
                    boolean streaming = false;
                    for (int i = 0; i < messages.size(); i++) {
                        MuseCloudClient.ChatMessage m = messages.get(i);
                        if (!"user".equals(m.role) && !m.done) streaming = true;
                    }
                    revealChat();
                    if (!streaming) scheduleChatHide();
                    if (!scrollMode) {
                        chatScroll.post(() -> chatScroll.fullScroll(View.FOCUS_DOWN));
                    }
                    if (streaming) {
                        statusView.setText("Muse が返答中...");
                        hudView.setMode(MuseHudView.Mode.SPEAKING);
                    } else if (!ttsSpeaking
                            && !audioCapturing()
                            && "connected".equals(connectionState)) {
                        statusView.setText("オンライン（タップして話す）");
                        hudView.setMode(MuseHudView.Mode.IDLE);
                    }
                });
    }

    @Override
    public void onUserTranscript(String transcript) {
        ui.post(
                () -> {
                    statusView.setText("Muse が考え中...");
                    hudView.setMode(MuseHudView.Mode.THINKING);
                    handleSpokenControl(transcript);
                });
    }

    @Override
    public void onAssistantReplyDone(String finalText, String messageId) {
        ui.post(
                () -> {
                    if (ambientAwaitingReply) {
                        ambientAwaitingReply = false;
                        Log.i(
                                TAG,
                                "ambient reply chars="
                                        + (finalText == null ? 0 : finalText.length())
                                        + " nothing="
                                        + isAmbientNothing(finalText));
                        if (isAmbientNothing(finalText)) {
                            statusView.setText(ambientOn ? "コメントはありません" : "オンライン（タップして話す）");
                            hudView.setMode(MuseHudView.Mode.IDLE);
                            if (ambientOn) scheduleAmbient(8000L);
                            scheduleChatHide();
                            return;
                        }
                    }
                    if (!store.isSpeakerOn()) {
                        translatingSpeech = false;
                        statusView.setText(
                                voiceLoop
                                        ? "続けて話せます"
                                        : (ambientOn ? ambientListeningStatus() : "オンライン（タップして話す）"));
                        hudView.setMode(MuseHudView.Mode.IDLE);
                        if (voiceLoop) scheduleVoiceLoopResume();
                        else if (ambientOn) scheduleAmbient(8000L);
                        scheduleChatHide();
                        return;
                    }
                    speakReplyText(finalText, messageId);
                });
    }

    private void speakReplyText(String finalText, String messageId) {
        statusView.setText("読み上げを準備中...");
        hudView.setMode(MuseHudView.Mode.SPEAKING);
        if (messageId == null || messageId.isEmpty()) {
            speakFallbackText(finalText);
            return;
        }
        cloud.fetchReplyAudio(
                messageId,
                new MuseCloudClient.SpeechCallback() {
                    @Override
                    public void onSpeechAudio(byte[] mp3) {
                        ui.post(
                                () -> {
                                    translatingSpeech = false;
                                    tts.playMp3(mp3, finalText);
                                });
                    }

                    @Override
                    public void onSpeechUnavailable(String reason) {
                        Log.w(TAG, "Reply audio unavailable: " + reason);
                        ui.post(() -> speakFallbackText(finalText));
                    }
                });
    }

    private void speakFallbackText(String finalText) {
        if (MuseCloudClient.needsJapaneseSpeech(finalText)) {
            if (translatingSpeech) {
                translatingSpeech = false;
                statusView.setText("英語の読み上げを日本語にできませんでした");
                hudView.setMode(MuseHudView.Mode.IDLE);
                if (ambientOn) scheduleAmbient(8000L);
                scheduleChatHide();
                return;
            }
            if (cloud != null && cloud.isConnected() && !cloud.isSending()) {
                translatingSpeech = true;
                statusView.setText("英語を日本語にしています...");
                hudView.setMode(MuseHudView.Mode.THINKING);
                cloud.translateForSpeech(finalText);
                return;
            }
            statusView.setText("英語は日本語に訳してから読み上げます");
            hudView.setMode(MuseHudView.Mode.IDLE);
            scheduleChatHide();
            return;
        }
        translatingSpeech = false;
        tts.speak(finalText);
    }

    @Override
    public void onAuthExpired() {
        ui.post(this::startPairingMode);
    }

    @Override
    public void onAvatarUpdated(MuseAvatar.Pack pack) {
        ui.post(
                () -> {
                    if (hudView != null) hudView.setAvatar(pack);
                    updateHeader();
                });
    }

    // ---- BlePairManager.Listener ----

    @Override
    public void onPairStatus(String message) {
        ui.post(
                () -> {
                    chatView.setText("【Muse BLEペアリング】\n\n" + message);
                    updateHeader();
                });
    }

    @Override
    public void onPaired(JSONObject authRecord) {
        ui.post(
                () -> {
                    actionIndex = ACTION_VOICE;
                    statusView.setText("✅ ペアリング完了！Museへ接続します...");
                    chatView.setText("ペアリングが完了しました。\nMuseクラウドへ接続しています...");
                    hudView.setMode(MuseHudView.Mode.CONNECTING);
                    cloud.reconnect();
                    updateHeader();
                    refreshActionBar();
                });
    }

    @Override
    public void onPairError(String message) {
        ui.post(
                () -> {
                    statusView.setText("ペアリングエラー");
                    chatView.setText("【ペアリングエラー】\n\n" + message);
                    hudView.setMode(MuseHudView.Mode.ERROR);
                    updateHeader();
                });
    }

    // ---- VoiceRecorder.Listener ----

    @Override
    public void onRecordLevel(float level) {
        ui.post(() -> hudView.setAudioLevel(level));
    }

    @Override
    public void onRecordDone(byte[] wavBytes, float seconds, boolean ambient) {
        ui.post(
                () -> {
                    if (ambient) {
                        ambientCapture = false;
                        if (!ambientOn) {
                            wipeBytes(wavBytes);
                            return;
                        }
                        if (ambientUsesVision()) {
                            pendingAmbientWav = wavBytes;
                            pendingAmbientSeconds = seconds;
                            startAmbientVisionCapture();
                            return;
                        }
                        ambientAwaitingReply = true;
                        statusView.setText("周囲の音をMuseへ送信中...");
                        hudView.setMode(MuseHudView.Mode.THINKING);
                        refreshActionBar();
                        cloud.sendAmbientObservation(wavBytes, seconds, null);
                        return;
                    }
                    statusView.setText(String.format("Museへ送信中 (%.1f秒)...", seconds));
                    hudView.setMode(MuseHudView.Mode.THINKING);
                    refreshActionBar();
                    cloud.sendVoiceNote(wavBytes, seconds);
                });
    }

    @Override
    public void onConversationIdle() {
        ui.post(
                () -> {
                    if (!voiceLoop) return;
                    statusView.setText("聞き取れませんでした。続けて話せます");
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    scheduleVoiceLoopResume();
                    refreshActionBar();
                });
    }

    @Override
    public void onAmbientQuiet() {
        ui.post(
                () -> {
                    ambientCapture = false;
                    if (!ambientOn) return;
                    if (ambientUsesVision()) {
                        startAmbientVisionCapture();
                        return;
                    }
                    statusView.setText("周囲は静かです");
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    refreshActionBar();
                    scheduleAmbient(6000L);
                });
    }

    @Override
    public void onBluetoothDone(byte[] wavBytes, float seconds) {
        ui.post(
                () -> {
                    ambientCapture = false;
                    if (!ambientOn) {
                        wipeBytes(wavBytes);
                        return;
                    }
                    ambientAwaitingReply = true;
                    statusView.setText("Bluetooth音声をMuseへ送信中...");
                    hudView.setMode(MuseHudView.Mode.THINKING);
                    refreshActionBar();
                    cloud.sendAmbientObservation(wavBytes, seconds, null, true);
                });
    }

    @Override
    public void onBluetoothQuiet() {
        ui.post(
                () -> {
                    ambientCapture = false;
                    if (!ambientOn) return;
                    statusView.setText("Bluetoothの音はありません");
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    refreshActionBar();
                    scheduleAmbient(6000L);
                });
    }

    @Override
    public void onBluetoothError(String message) {
        ui.post(
                () -> {
                    ambientCapture = false;
                    statusView.setText(message);
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    refreshActionBar();
                    if (ambientOn) scheduleAmbient(8000L);
                });
    }

    @Override
    public void onRecordError(String message) {
        ui.post(
                () -> {
                    boolean wasAmbient = ambientCapture;
                    ambientCapture = false;
                    statusView.setText(message);
                    hudView.setMode(MuseHudView.Mode.IDLE);
                    refreshActionBar();
                    if (voiceLoop) scheduleVoiceLoopResume();
                    else if (wasAmbient && ambientOn) scheduleAmbient(8000L);
                });
    }

    // ---- TtsPlayer.Listener ----

    @Override
    public void onTtsStateChanged(boolean speaking) {
        ui.post(
                () -> {
                    ttsSpeaking = speaking;
                    if (speaking) {
                        revealChat();
                        statusView.setText("♪ Muse が話しています...");
                        hudView.setMode(MuseHudView.Mode.SPEAKING);
                    } else if (!audioCapturing() && "connected".equals(connectionState)) {
                        if (voiceLoop) {
                            statusView.setText("続けて話せます");
                            hudView.setMode(MuseHudView.Mode.IDLE);
                            scheduleVoiceLoopResume();
                        } else if (ambientOn) {
                            statusView.setText(ambientListeningStatus());
                            hudView.setMode(MuseHudView.Mode.IDLE);
                            scheduleAmbient(5000L);
                        } else {
                            statusView.setText("オンライン（タップして話す）");
                            hudView.setMode(MuseHudView.Mode.IDLE);
                        }
                        scheduleChatHide();
                    }
                });
    }

    @Override
    protected void onDestroy() {
        ui.removeCallbacksAndMessages(null);
        try {
            unregisterReceiver(batteryReceiver);
        } catch (Exception ignored) {
        }
        keepOn = false;
        ui.removeCallbacks(keepTick);
        if (keepConsole != null) keepConsole.stop();
        if (keepPhoneSync != null) keepPhoneSync.stop();
        if (mediaMonitor != null) mediaMonitor.stop();
        recorder.cancel();
        if (bluetoothAudio != null) bluetoothAudio.cancel();
        clearPendingAmbientWav();
        pairManager.stop();
        tts.shutdown();
        cloud.shutdown();
        if (camera != null) camera.release();
        releaseMediaProjection();
        super.onDestroy();
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != REQ_PLAYBACK) return;
        if (resultCode != RESULT_OK || data == null || projectionManager == null) {
            pendingAmbient = false;
            statusView.setText("再生音の取得が許可されませんでした");
            return;
        }
        releaseMediaProjection();
        try {
            mediaProjection = projectionManager.getMediaProjection(resultCode, data);
            bluetoothAudio.setProjection(mediaProjection);
            if (pendingAmbient) {
                pendingAmbient = false;
                setAmbient(true);
            }
        } catch (Exception e) {
            Log.w(TAG, "media projection failed", e);
            releaseMediaProjection();
            pendingAmbient = false;
            statusView.setText("再生音の取得を開始できません");
        }
    }

    private void releaseMediaProjection() {
        bluetoothAudio.setProjection(null);
        if (mediaProjection != null) {
            try {
                mediaProjection.stop();
            } catch (Exception ignored) {
            }
            mediaProjection = null;
        }
    }

    private void setAmbient(boolean enable) {
        ui.removeCallbacks(ambientTick);
        if (!enable) {
            ambientOn = false;
            ambientAwaitingReply = false;
            if (ambientCapture) {
                recorder.cancel();
                if (bluetoothAudio != null) bluetoothAudio.cancel();
            }
            ambientCapture = false;
            capturing = false;
            clearPendingAmbientWav();
            statusView.setText("周囲の取得を停止しました");
            if (!ttsSpeaking && !audioCapturing()) hudView.setMode(MuseHudView.Mode.IDLE);
            refreshActionBar();
            return;
        }
        if (ambientUsesVision()
                && checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingAmbient = true;
            requestPermissions(new String[] {Manifest.permission.CAMERA}, REQ_CAMERA);
            statusView.setText("カメラ権限を許可してください");
            return;
        }
        if (ambientUsesBluetooth() && mediaProjection != null) {
            bluetoothAudio.setProjection(mediaProjection);
        }
        ambientOn = true;
        statusView.setText(ambientListeningStatus());
        scheduleAmbient(600L);
        refreshActionBar();
    }

    private void scheduleAmbient(long delayMs) {
        ui.removeCallbacks(ambientTick);
        if (ambientOn && !voiceLoop) ui.postDelayed(ambientTick, delayMs);
    }

    private void startAmbientCapture() {
        if (!ambientOn || voiceLoop) return;
        if (pairManager.isActive()
                || menuOpen
                || capturing
                || ttsSpeaking
                || ambientCapture
                || ambientAwaitingReply
                || audioCapturing()
                || cloud.isSending()
                || !cloud.isConnected()) {
            scheduleAmbient(2500L);
            return;
        }
        ambientCapture = true;
        statusView.setText(ambientListeningStatus());
        if (ambientUsesBluetooth()) {
            hudView.setMode(MuseHudView.Mode.LISTENING);
            refreshActionBar();
            bluetoothAudio.startAmbient();
            return;
        }
        if (ambientUsesHearing()) {
            hudView.setMode(MuseHudView.Mode.LISTENING);
            refreshActionBar();
            recorder.startAmbient();
            return;
        }
        startAmbientVisionCapture();
    }

    private void startAmbientVisionCapture() {
        if (!ambientOn) {
            ambientCapture = false;
            clearPendingAmbientWav();
            return;
        }
        if (camera.isBusy() || capturing) {
            if (pendingAmbientWav != null) {
                ambientCapture = true;
                ui.postDelayed(this::startAmbientVisionCapture, 800L);
            } else {
                ambientCapture = false;
                scheduleAmbient(2500L);
            }
            return;
        }
        capturing = true;
        ambientCapture = true;
        statusView.setText(ambientUsesHearing() ? "周囲の様子を撮影しています" : "周囲を見ています");
        hudView.setMode(MuseHudView.Mode.THINKING);
        refreshActionBar();
        camera.capture(
                new GlassesCamera.Callback() {
                    @Override
                    public void onJpeg(byte[] jpeg) {
                        ui.post(
                                () -> {
                                    capturing = false;
                                    ambientCapture = false;
                                    byte[] wav = pendingAmbientWav;
                                    float seconds = pendingAmbientSeconds;
                                    pendingAmbientWav = null;
                                    pendingAmbientSeconds = 0f;
                                    if (!ambientOn) {
                                        wipeBytes(jpeg);
                                        wipeBytes(wav);
                                        return;
                                    }
                                    ambientAwaitingReply = true;
                                    statusView.setText("周囲の入力をMuseへ送信中...");
                                    hudView.setMode(MuseHudView.Mode.THINKING);
                                    refreshActionBar();
                                    cloud.sendAmbientObservation(wav, seconds, jpeg);
                                });
                    }

                    @Override
                    public void onError(String message) {
                        ui.post(
                                () -> {
                                    capturing = false;
                                    ambientCapture = false;
                                    byte[] wav = pendingAmbientWav;
                                    float seconds = pendingAmbientSeconds;
                                    pendingAmbientWav = null;
                                    pendingAmbientSeconds = 0f;
                                    if (ambientOn && wav != null && wav.length > 0) {
                                        ambientAwaitingReply = true;
                                        statusView.setText("写真は撮れなかったので音だけ送ります");
                                        cloud.sendAmbientObservation(wav, seconds, null);
                                        return;
                                    }
                                    wipeBytes(wav);
                                    statusView.setText(message);
                                    hudView.setMode(MuseHudView.Mode.IDLE);
                                    refreshActionBar();
                                    if (ambientOn) scheduleAmbient(8000L);
                                });
                    }
                });
    }

    private boolean ambientUsesHearing() {
        String mode = store.getAmbientMode();
        return "hearing".equals(mode) || "both".equals(mode);
    }

    private boolean ambientUsesBluetooth() {
        return "bluetooth".equals(store.getAmbientMode());
    }

    private boolean ambientUsesVision() {
        String mode = store.getAmbientMode();
        return "vision".equals(mode) || "both".equals(mode);
    }

    private String ambientListeningStatus() {
        if (ambientUsesBluetooth()) return "Bluetoothの再生音を聞いています";
        if (ambientUsesVision() && ambientUsesHearing()) return "周囲を見聞きしています";
        if (ambientUsesVision()) return "周囲を見ています";
        return "周囲の音を聞いています";
    }

    private boolean micRecording() {
        return recorder != null && recorder.isRecording();
    }

    private boolean audioCapturing() {
        return micRecording() || (bluetoothAudio != null && bluetoothAudio.isRecording());
    }

    private void clearPendingAmbientWav() {
        wipeBytes(pendingAmbientWav);
        pendingAmbientWav = null;
        pendingAmbientSeconds = 0f;
    }

    private static void wipeBytes(byte[] data) {
        if (data != null) java.util.Arrays.fill(data, (byte) 0);
    }

    private static boolean isAmbientNothing(String text) {
        if (text == null) return true;
        String compact = text.replaceAll("[\\s　。、！!？?]", "");
        return compact.isEmpty()
                || compact.equals("なし")
                || compact.equals("特になし")
                || compact.equals("ありません");
    }

    private void handleLookAction() {
        revealChat();
        if (pairManager.isActive()) {
            statusView.setText("ペアリング待機中（☰設定で操作可）");
            return;
        }
        if (ttsSpeaking) {
            tts.cancel();
        }
        if (audioCapturing()) {
            statusView.setText("録音中は撮影できません");
            return;
        }
        if (!cloud.isConnected()) {
            statusView.setText("再接続を試みています...");
            cloud.reconnect();
            updateHeader();
            return;
        }
        if (cloud.isSending() || capturing || ambientCapture) {
            statusView.setText("送信中です。しばらくお待ちください...");
            return;
        }
        if (checkSelfPermission(Manifest.permission.CAMERA) != PackageManager.PERMISSION_GRANTED) {
            pendingLook = true;
            requestPermissions(new String[] {Manifest.permission.CAMERA}, REQ_CAMERA);
            statusView.setText("カメラ権限を許可してください");
            return;
        }
        capturing = true;
        statusView.setText("📷 撮影中...");
        hudView.setMode(MuseHudView.Mode.THINKING);
        refreshActionBar();
        camera.capture(
                new GlassesCamera.Callback() {
                    @Override
                    public void onJpeg(byte[] jpeg) {
                        ui.post(
                                () -> {
                                    capturing = false;
                                    statusView.setText("画像をMuseへ送信中...");
                                    hudView.setMode(MuseHudView.Mode.THINKING);
                                    refreshActionBar();
                                    cloud.sendImageDescribe(jpeg);
                                });
                    }

                    @Override
                    public void onError(String message) {
                        ui.post(
                                () -> {
                                    capturing = false;
                                    statusView.setText(message);
                                    hudView.setMode(MuseHudView.Mode.IDLE);
                                    refreshActionBar();
                                    if (ambientOn) scheduleAmbient(8000L);
                                });
                    }
                });
    }

    @Override
    public void onRequestPermissionsResult(
            int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode != REQ_CAMERA) return;
        boolean granted =
                grantResults.length > 0 && grantResults[0] == PackageManager.PERMISSION_GRANTED;
        if (granted && pendingLook) {
            pendingLook = false;
            pendingAmbient = false;
            handleLookAction();
        } else if (granted && pendingAmbient) {
            pendingAmbient = false;
            setAmbient(true);
        } else {
            pendingLook = false;
            pendingAmbient = false;
            statusView.setText("カメラ権限がないため撮影できません");
        }
    }
}
