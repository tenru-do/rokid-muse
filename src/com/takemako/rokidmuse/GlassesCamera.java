package com.takemako.rokidmuse;

import android.Manifest;
import android.content.Context;
import android.content.pm.PackageManager;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.ImageFormat;
import android.graphics.SurfaceTexture;
import android.hardware.camera2.CameraAccessException;
import android.hardware.camera2.CameraCaptureSession;
import android.hardware.camera2.CameraCharacteristics;
import android.hardware.camera2.CameraDevice;
import android.hardware.camera2.CameraManager;
import android.hardware.camera2.CaptureRequest;
import android.hardware.camera2.params.StreamConfigurationMap;
import android.media.Image;
import android.media.ImageReader;
import android.os.Handler;
import android.os.HandlerThread;
import android.util.Log;
import android.util.Size;
import android.view.Surface;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.nio.ByteBuffer;
import java.util.Arrays;
import java.util.concurrent.atomic.AtomicBoolean;

/** Captures one still JPEG from the Rokid Glasses outward camera. */
final class GlassesCamera {
    private static final String TAG = "RokidMuseCam";
    private static final int MAX_JPEG_BYTES = 1500 * 1024;
    private static final Size PREFERRED = new Size(1280, 720);

    interface Callback {
        void onJpeg(byte[] jpeg);

        void onError(String message);
    }

    private final Context context;
    private final HandlerThread thread;
    private final Handler handler;
    private final AtomicBoolean busy = new AtomicBoolean(false);

    private CameraDevice device;
    private CameraCaptureSession session;
    private ImageReader reader;
    private SurfaceTexture previewTexture;
    private Surface previewSurface;
    private Callback pending;
    private int sensorOrientation = 0;
    private int captureGen = 0;
    private int openGen = 0;

    GlassesCamera(Context context) {
        this.context = context.getApplicationContext();
        discardLeftovers(this.context);
        thread = new HandlerThread("muse-camera");
        thread.start();
        handler = new Handler(thread.getLooper());
    }

    static void discardLeftovers(Context context) {
        if (context == null) return;
        deleteIfCaptureFile(context.getCacheDir());
        deleteIfCaptureFile(context.getFilesDir());
        File external = context.getExternalCacheDir();
        if (external != null) deleteIfCaptureFile(external);
    }

    private static void deleteIfCaptureFile(File dir) {
        if (dir == null || !dir.isDirectory()) return;
        File[] files = dir.listFiles();
        if (files == null) return;
        for (File file : files) {
            String name = file.getName().toLowerCase();
            if (name.startsWith("glasses") && (name.endsWith(".jpg") || name.endsWith(".jpeg"))) {
                //noinspection ResultOfMethodCallIgnored
                file.delete();
            }
        }
    }

    boolean isBusy() {
        return busy.get();
    }

    void capture(Callback callback) {
        if (callback == null) return;
        if (!busy.compareAndSet(false, true)) {
            callback.onError("撮影中です");
            return;
        }
        pending = callback;
        final int gen = ++captureGen;
        handler.post(() -> openAndCapture(gen));
    }

    void release() {
        handler.post(this::closeInternal);
        thread.quitSafely();
    }

    private void openAndCapture(int gen) {
        if (context.checkSelfPermission(Manifest.permission.CAMERA)
                != PackageManager.PERMISSION_GRANTED) {
            fail("カメラ権限がありません");
            return;
        }
        try {
            CameraManager manager = (CameraManager) context.getSystemService(Context.CAMERA_SERVICE);
            if (manager == null) {
                fail("カメラを開けません");
                return;
            }
            String cameraId = findBackCamera(manager);
            if (cameraId == null) {
                fail("グラスのカメラが見つかりません");
                return;
            }
            CameraCharacteristics chars = manager.getCameraCharacteristics(cameraId);
            Integer orientation = chars.get(CameraCharacteristics.SENSOR_ORIENTATION);
            sensorOrientation = orientation == null ? 0 : orientation;
            Size jpegSize = chooseJpegSize(chars);
            closeInternalKeepBusy();
            reader = ImageReader.newInstance(jpegSize.getWidth(), jpegSize.getHeight(), ImageFormat.JPEG, 1);
            reader.setOnImageAvailableListener(this::onImageAvailable, handler);
            previewTexture = new SurfaceTexture(false);
            previewTexture.setDefaultBufferSize(jpegSize.getWidth(), jpegSize.getHeight());
            previewSurface = new Surface(previewTexture);
            this.openGen = gen;
            manager.openCamera(cameraId, stateCallback, handler);
            handler.postDelayed(
                    () -> {
                        if (gen == captureGen && busy.get() && pending != null) {
                            fail("撮影がタイムアウトしました");
                        }
                    },
                    10_000L);
        } catch (Exception e) {
            Log.e(TAG, "open camera failed", e);
            fail("カメラ起動に失敗しました");
        }
    }

    private final CameraDevice.StateCallback stateCallback =
            new CameraDevice.StateCallback() {
                @Override
                public void onOpened(CameraDevice camera) {
                    device = camera;
                    startSession();
                }

                @Override
                public void onDisconnected(CameraDevice camera) {
                    fail("カメラが切断されました");
                }

                @Override
                public void onError(CameraDevice camera, int error) {
                    fail("カメラエラー: " + error);
                }
            };

    private void startSession() {
        if (device == null || reader == null || previewSurface == null) {
            fail("カメラ準備に失敗しました");
            return;
        }
        try {
            device.createCaptureSession(
                    Arrays.asList(previewSurface, reader.getSurface()),
                    new CameraCaptureSession.StateCallback() {
                        @Override
                        public void onConfigured(CameraCaptureSession captureSession) {
                            session = captureSession;
                            startPreviewThenShoot();
                        }

                        @Override
                        public void onConfigureFailed(CameraCaptureSession captureSession) {
                            fail("カメラ設定に失敗しました");
                        }
                    },
                    handler);
        } catch (CameraAccessException e) {
            Log.e(TAG, "session failed", e);
            fail("カメラセッションを開始できません");
        }
    }

    private void startPreviewThenShoot() {
        if (device == null || session == null) {
            fail("カメラ準備に失敗しました");
            return;
        }
        try {
            CaptureRequest.Builder preview =
                    device.createCaptureRequest(CameraDevice.TEMPLATE_PREVIEW);
            preview.addTarget(previewSurface);
            preview.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            preview.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            session.setRepeatingRequest(preview.build(), null, handler);
            final int gen = openGen;
            handler.postDelayed(() -> takeStill(gen), 900L);
        } catch (CameraAccessException e) {
            Log.e(TAG, "preview failed", e);
            fail("プレビュー開始に失敗しました");
        }
    }

    private void takeStill(int gen) {
        if (gen != captureGen || !busy.get() || device == null || session == null || reader == null) {
            return;
        }
        try {
            CaptureRequest.Builder still =
                    device.createCaptureRequest(CameraDevice.TEMPLATE_STILL_CAPTURE);
            still.addTarget(reader.getSurface());
            still.set(CaptureRequest.CONTROL_AF_MODE, CaptureRequest.CONTROL_AF_MODE_CONTINUOUS_PICTURE);
            still.set(CaptureRequest.CONTROL_AE_MODE, CaptureRequest.CONTROL_AE_MODE_ON);
            still.set(CaptureRequest.JPEG_ORIENTATION, sensorOrientation);
            still.set(CaptureRequest.JPEG_QUALITY, (byte) 85);
            session.capture(still.build(), null, handler);
        } catch (CameraAccessException e) {
            Log.e(TAG, "still capture failed", e);
            fail("撮影に失敗しました");
        }
    }

    private void onImageAvailable(ImageReader imageReader) {
        Image image = null;
        try {
            image = imageReader.acquireLatestImage();
            if (image == null) return;
            ByteBuffer buffer = image.getPlanes()[0].getBuffer();
            byte[] jpeg = new byte[buffer.remaining()];
            buffer.get(jpeg);
            byte[] compact = shrinkJpeg(jpeg);
            Log.i(TAG, "captured jpeg bytes=" + jpeg.length + " send=" + compact.length);
            succeed(compact);
        } catch (Exception e) {
            Log.e(TAG, "jpeg read failed", e);
            fail("画像の読み取りに失敗しました");
        } finally {
            if (image != null) image.close();
        }
    }

    private void succeed(byte[] jpeg) {
        Callback cb = pending;
        pending = null;
        closeInternalKeepBusy();
        busy.set(false);
        if (cb != null) cb.onJpeg(jpeg);
    }

    private void fail(String message) {
        Callback cb = pending;
        pending = null;
        closeInternalKeepBusy();
        busy.set(false);
        if (cb != null) cb.onError(message);
    }

    private void closeInternal() {
        pending = null;
        closeInternalKeepBusy();
        busy.set(false);
    }

    private void closeInternalKeepBusy() {
        try {
            if (session != null) session.close();
        } catch (Exception ignored) {
        }
        session = null;
        try {
            if (device != null) device.close();
        } catch (Exception ignored) {
        }
        device = null;
        if (reader != null) {
            reader.close();
            reader = null;
        }
        if (previewSurface != null) {
            previewSurface.release();
            previewSurface = null;
        }
        if (previewTexture != null) {
            previewTexture.release();
            previewTexture = null;
        }
    }

    private static String findBackCamera(CameraManager manager) throws CameraAccessException {
        String fallback = null;
        for (String id : manager.getCameraIdList()) {
            CameraCharacteristics chars = manager.getCameraCharacteristics(id);
            Integer facing = chars.get(CameraCharacteristics.LENS_FACING);
            if (facing != null && facing == CameraCharacteristics.LENS_FACING_BACK) {
                return id;
            }
            if (fallback == null) fallback = id;
        }
        return fallback;
    }

    private static Size chooseJpegSize(CameraCharacteristics chars) {
        StreamConfigurationMap map =
                chars.get(CameraCharacteristics.SCALER_STREAM_CONFIGURATION_MAP);
        Size[] sizes = map == null ? null : map.getOutputSizes(ImageFormat.JPEG);
        if (sizes == null || sizes.length == 0) return PREFERRED;
        Size best = sizes[0];
        int bestScore = Integer.MAX_VALUE;
        for (Size size : sizes) {
            int score =
                    Math.abs(size.getWidth() - PREFERRED.getWidth())
                            + Math.abs(size.getHeight() - PREFERRED.getHeight());
            if (score < bestScore) {
                best = size;
                bestScore = score;
            }
        }
        return best;
    }

    private static byte[] shrinkJpeg(byte[] jpeg) {
        if (jpeg == null) return new byte[0];
        if (jpeg.length <= MAX_JPEG_BYTES) return jpeg;
        Bitmap bitmap = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (bitmap == null) return jpeg;
        try {
            int quality = 80;
            byte[] out = jpeg;
            while (quality >= 45) {
                ByteArrayOutputStream bos = new ByteArrayOutputStream();
                bitmap.compress(Bitmap.CompressFormat.JPEG, quality, bos);
                out = bos.toByteArray();
                if (out.length <= MAX_JPEG_BYTES) return out;
                quality -= 10;
            }
            return out;
        } finally {
            bitmap.recycle();
        }
    }
}
