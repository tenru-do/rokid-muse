package com.takemako.rokidmuserelay;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.widget.TextView;

public final class MainActivity extends Activity {
    static final int REQ_CAPTURE = 20;
    static final int REQ_PERMS = 21;

    private TextView statusView;
    private boolean captureRequested;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        statusView = new TextView(this);
        statusView.setTextSize(18);
        statusView.setPadding(40, 48, 40, 40);
        statusView.setText("Bluetooth再生音の取得を準備しています");
        setContentView(statusView);
        requestNeededPermissions();
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        requestNeededPermissions();
    }

    @Override
    protected void onResume() {
        super.onResume();
        if (CaptureService.isActive()) {
            statusView.setText("Bluetooth再生音を取得中です");
        }
    }

    private void requestNeededPermissions() {
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED
                || (Build.VERSION.SDK_INT >= 33
                        && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS)
                                != PackageManager.PERMISSION_GRANTED)) {
            if (Build.VERSION.SDK_INT >= 33) {
                requestPermissions(
                        new String[] {
                            Manifest.permission.RECORD_AUDIO, Manifest.permission.POST_NOTIFICATIONS
                        },
                        REQ_PERMS);
            } else {
                requestPermissions(new String[] {Manifest.permission.RECORD_AUDIO}, REQ_PERMS);
            }
            return;
        }
        requestCapture();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        requestCapture();
    }

    private void requestCapture() {
        if (captureRequested) return;
        if (CaptureService.isActive()) {
            statusView.setText("Bluetooth再生音を取得中です");
            return;
        }
        MediaProjectionManager manager =
                (MediaProjectionManager) getSystemService(MEDIA_PROJECTION_SERVICE);
        if (manager == null) {
            statusView.setText("再生音の取得を開始できません");
            return;
        }
        captureRequested = true;
        startActivityForResult(manager.createScreenCaptureIntent(), REQ_CAPTURE);
    }

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        captureRequested = false;
        if (requestCode != REQ_CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            statusView.setText("再生音の共有が許可されませんでした");
            return;
        }
        Intent service = new Intent(this, CaptureService.class);
        service.setAction(CaptureService.ACTION_START);
        service.putExtra(CaptureService.EXTRA_RESULT_CODE, resultCode);
        service.putExtra(CaptureService.EXTRA_RESULT_DATA, data);
        if (Build.VERSION.SDK_INT >= 26) {
            startForegroundService(service);
        } else {
            startService(service);
        }
        statusView.setText("Bluetooth再生音を取得中です");
    }
}
