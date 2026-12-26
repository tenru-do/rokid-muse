package com.takemako.rokidmuse;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.Log;
import android.view.View;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.LinkedHashMap;
import java.util.Map;
import org.json.JSONArray;
import org.json.JSONObject;

/** Draws OpenStreetMap roads, the phone route, and the current position. */
final class MuseMapView extends View {
    private static final String TAG = "RokidMuseMap";
    private static final int TILE_SIZE = 256;
    private static final long TILE_CACHE_MS = 7L * 24L * 60L * 60L * 1000L;
    private static final String USER_AGENT =
            "RokidMuseHUD/0.2.42 (https://github.com/tenru-do/rokid-muse)";

    private final Context context;
    private final Paint tilePaint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
    private final Paint routePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint routeOutlinePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint posPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint textPaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Paint badgePaint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final LinkedHashMap<String, Bitmap> tiles =
            new LinkedHashMap<String, Bitmap>(96, 0.75f, true) {
                @Override
                protected boolean removeEldestEntry(Map.Entry<String, Bitmap> eldest) {
                    return size() > 96;
                }
            };

    private double[][] route = new double[0][0];
    private double latitude = Double.NaN;
    private double longitude = Double.NaN;
    private double cameraLatitude = Double.NaN;
    private double cameraLongitude = Double.NaN;
    private int zoom = 16;
    private boolean overview;
    private String caption = "";
    private volatile boolean tileFailure;
    private volatile int requestGeneration;
    private volatile int requestedTileX = Integer.MIN_VALUE;
    private volatile int requestedTileY = Integer.MIN_VALUE;
    private volatile int requestedZoom = -1;
    private volatile int requestedWidth;
    private volatile int requestedHeight;
    private volatile boolean tileLoadRunning;
    private long lastMissingTileRequestAt;

    MuseMapView(Context context) {
        super(context);
        this.context = context.getApplicationContext();
        tilePaint.setAlpha(230);
        routeOutlinePaint.setColor(0xFF000000);
        routeOutlinePaint.setStyle(Paint.Style.STROKE);
        routeOutlinePaint.setStrokeWidth(8f);
        routeOutlinePaint.setStrokeJoin(Paint.Join.ROUND);
        routeOutlinePaint.setStrokeCap(Paint.Cap.ROUND);
        routePaint.setColor(0xFFBEFFCD);
        routePaint.setStyle(Paint.Style.STROKE);
        routePaint.setStrokeWidth(4.5f);
        routePaint.setStrokeJoin(Paint.Join.ROUND);
        routePaint.setStrokeCap(Paint.Cap.ROUND);
        posPaint.setColor(0xFFFFFFFF);
        posPaint.setStyle(Paint.Style.FILL);
        textPaint.setColor(0xFF9CFFB0);
        textPaint.setTextSize(20f);
        badgePaint.setColor(0xFF000000);
        badgePaint.setStyle(Paint.Style.FILL);
        setBackgroundColor(0xFF000000);
    }

    void setOverview(boolean overview) {
        if (this.overview == overview) return;
        this.overview = overview;
        refreshCamera();
        invalidate();
    }

    void setCaption(String caption) {
        this.caption = caption == null ? "" : caption.trim();
        invalidate();
    }

    void setTransit(JSONObject transit) {
        route = parseRoute(transit == null ? null : transit.optJSONArray("route"));
        latitude = transit == null ? Double.NaN : transit.optDouble("latitude", Double.NaN);
        longitude = transit == null ? Double.NaN : transit.optDouble("longitude", Double.NaN);
        String instruction = transit == null ? "" : transit.optString("instruction", "").trim();
        String distance = transit == null ? "" : transit.optString("nextDistance", "").trim();
        caption = (instruction + (distance.isEmpty() ? "" : "  " + distance)).trim();
        refreshCamera();
        invalidate();
    }

    @Override
    protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        refreshCamera();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int width = getWidth();
        int height = getHeight();
        if (width <= 0 || height <= 0) return;
        canvas.drawColor(0xFF000000);
        if (Double.isNaN(latitude) || Double.isNaN(longitude)) {
            canvas.drawText("現在地を取得中", 10, height / 2f, textPaint);
            return;
        }
        refreshCamera();
        double centerLat = Double.isNaN(cameraLatitude) ? latitude : cameraLatitude;
        double centerLon = Double.isNaN(cameraLongitude) ? longitude : cameraLongitude;
        double centerWorldX = worldPixelX(centerLon);
        double centerWorldY = worldPixelY(centerLat);
        int centerTileX = (int) Math.floor(centerWorldX / TILE_SIZE);
        int centerTileY = (int) Math.floor(centerWorldY / TILE_SIZE);
        int count = 1 << zoom;
        int radiusX = Math.max(1, (int) Math.ceil(width / (float) TILE_SIZE) + 1);
        int radiusY = Math.max(1, (int) Math.ceil(height / (float) TILE_SIZE) + 1);
        boolean drewTile = false;
        boolean missingTile = false;
        for (int offsetY = -radiusY; offsetY <= radiusY; offsetY++) {
            for (int offsetX = -radiusX; offsetX <= radiusX; offsetX++) {
                int rawX = centerTileX + offsetX;
                int rawY = centerTileY + offsetY;
                int x = ((rawX % count) + count) % count;
                int y = Math.max(0, Math.min(count - 1, rawY));
                Bitmap bitmap;
                synchronized (tiles) {
                    bitmap = tiles.get(zoom + "_" + x + "_" + y);
                }
                if (bitmap == null) {
                    missingTile = true;
                    continue;
                }
                float left = (float) (width / 2.0 + rawX * TILE_SIZE - centerWorldX);
                float top = (float) (height / 2.0 + rawY * TILE_SIZE - centerWorldY);
                canvas.drawBitmap(bitmap, left, top, tilePaint);
                drewTile = true;
            }
        }
        if (route.length >= 2) {
            Path path = new Path();
            boolean started = false;
            for (double[] point : route) {
                float x = (float) (width / 2.0 + worldPixelX(point[1]) - centerWorldX);
                float y = (float) (height / 2.0 + worldPixelY(point[0]) - centerWorldY);
                if (!started) {
                    path.moveTo(x, y);
                    started = true;
                } else {
                    path.lineTo(x, y);
                }
            }
            canvas.drawPath(path, routeOutlinePaint);
            canvas.drawPath(path, routePaint);
        }
        float posX = (float) (width / 2.0 + worldPixelX(longitude) - centerWorldX);
        float posY = (float) (height / 2.0 + worldPixelY(latitude) - centerWorldY);
        posPaint.setColor(0xFF000000);
        canvas.drawCircle(posX, posY, 9f, posPaint);
        posPaint.setColor(0xFFFFFFFF);
        canvas.drawCircle(posX, posY, 6f, posPaint);
        posPaint.setColor(0xFF7DFFAF);
        canvas.drawCircle(posX, posY, 3.5f, posPaint);

        if (!caption.isEmpty()) {
            float captionWidth = textPaint.measureText(caption);
            canvas.drawRect(4, height - 28, Math.min(width - 4, captionWidth + 12), height - 6, badgePaint);
            canvas.drawText(caption, 8, height - 12, textPaint);
        }
        String attribution = "© OpenStreetMap";
        float oldSize = textPaint.getTextSize();
        textPaint.setTextSize(14f);
        float attrWidth = textPaint.measureText(attribution);
        canvas.drawRect(width - attrWidth - 8, 2, width, 18, badgePaint);
        canvas.drawText(attribution, width - attrWidth - 4, 14, textPaint);
        textPaint.setTextSize(oldSize);
        if (!drewTile) {
            canvas.drawText(tileFailure ? "地図を取得できません" : "地図を取得中", 10, 22, textPaint);
            postInvalidateDelayed(1500L);
        } else if (missingTile) {
            long now = System.currentTimeMillis();
            if (now - lastMissingTileRequestAt > 800L) {
                lastMissingTileRequestAt = now;
                requestTiles(centerTileX, centerTileY);
            }
            postInvalidateDelayed(400L);
        }
    }

    private void refreshCamera() {
        if (getWidth() <= 0 || getHeight() <= 0) return;
        if (Double.isNaN(latitude) || Double.isNaN(longitude)) return;
        RouteOverview camera =
                overview && route.length >= 2
                        ? RouteOverview.fit(route, latitude, longitude, getWidth(), getHeight(), 28)
                        : new RouteOverview(latitude, longitude, overview ? 14 : 16);
        if (zoom != camera.zoom) {
            zoom = camera.zoom;
            requestGeneration++;
            requestedTileX = Integer.MIN_VALUE;
        }
        cameraLatitude = camera.latitude;
        cameraLongitude = camera.longitude;
        int tileX = (int) Math.floor(worldPixelX(cameraLongitude) / TILE_SIZE);
        int tileY = (int) Math.floor(worldPixelY(cameraLatitude) / TILE_SIZE);
        if (tileX != requestedTileX
                || tileY != requestedTileY
                || zoom != requestedZoom
                || getWidth() != requestedWidth
                || getHeight() != requestedHeight) {
            requestTiles(tileX, tileY);
        }
    }

    private void requestTiles(final int centerX, final int centerY) {
        int widthNow = Math.max(getWidth(), TILE_SIZE);
        int heightNow = Math.max(getHeight(), TILE_SIZE);
        if (tileLoadRunning
                && centerX == requestedTileX
                && centerY == requestedTileY
                && zoom == requestedZoom
                && widthNow == requestedWidth
                && heightNow == requestedHeight) {
            return;
        }
        requestedTileX = centerX;
        requestedTileY = centerY;
        requestedZoom = zoom;
        requestedWidth = widthNow;
        requestedHeight = heightNow;
        tileLoadRunning = true;
        final int generation = ++requestGeneration;
        final int requested = zoom;
        final int width = widthNow;
        final int height = heightNow;
        new Thread(
                        () -> {
                            try {
                                int radiusX = Math.max(1, (int) Math.ceil(width / (float) TILE_SIZE) + 1);
                                int radiusY = Math.max(1, (int) Math.ceil(height / (float) TILE_SIZE) + 1);
                                int maxDistance = radiusX + radiusY;
                                for (int distance = 0; distance <= maxDistance; distance++) {
                                    for (int offsetY = -radiusY; offsetY <= radiusY; offsetY++) {
                                        for (int offsetX = -radiusX; offsetX <= radiusX; offsetX++) {
                                            if (Math.abs(offsetX) + Math.abs(offsetY) != distance) continue;
                                            if (generation != requestGeneration) return;
                                            loadTile(centerX + offsetX, centerY + offsetY, requested);
                                        }
                                    }
                                }
                            } finally {
                                if (generation == requestGeneration) tileLoadRunning = false;
                                postInvalidate();
                            }
                        },
                        "MuseOsmTiles")
                .start();
    }

    private void loadTile(int rawX, int rawY, int tileZoom) {
        int count = 1 << tileZoom;
        int x = ((rawX % count) + count) % count;
        int y = Math.max(0, Math.min(count - 1, rawY));
        String key = tileZoom + "_" + x + "_" + y;
        synchronized (tiles) {
            if (tiles.containsKey(key)) return;
        }
        File cacheDirectory = new File(context.getCacheDir(), "osm_hud_tiles");
        File cached = new File(cacheDirectory, key + ".png");
        Bitmap bitmap = null;
        if (cached.isFile() && System.currentTimeMillis() - cached.lastModified() < TILE_CACHE_MS) {
            bitmap = BitmapFactory.decodeFile(cached.getAbsolutePath());
        }
        if (bitmap == null) {
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://tile.openstreetmap.org/" + tileZoom + "/" + x + "/" + y + ".png");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(2500);
                connection.setReadTimeout(4500);
                connection.setUseCaches(true);
                connection.setRequestProperty("User-Agent", USER_AGENT);
                if (connection.getResponseCode() != 200) {
                    throw new IllegalStateException("tile HTTP " + connection.getResponseCode());
                }
                ByteArrayOutputStream bytes = new ByteArrayOutputStream();
                InputStream input = connection.getInputStream();
                byte[] buffer = new byte[8192];
                int read;
                while ((read = input.read(buffer)) >= 0 && bytes.size() < 1048576) {
                    bytes.write(buffer, 0, read);
                }
                input.close();
                byte[] encoded = bytes.toByteArray();
                Bitmap source = BitmapFactory.decodeByteArray(encoded, 0, encoded.length);
                if (source != null) {
                    bitmap = makeHudTile(source);
                    if (bitmap != source) source.recycle();
                    if (!cacheDirectory.exists()) cacheDirectory.mkdirs();
                    FileOutputStream output = new FileOutputStream(cached);
                    bitmap.compress(Bitmap.CompressFormat.PNG, 100, output);
                    output.close();
                }
            } catch (Exception error) {
                Log.w(TAG, "map tile failed " + key, error);
                tileFailure = true;
                postInvalidate();
            } finally {
                if (connection != null) connection.disconnect();
            }
        }
        if (bitmap != null) {
            synchronized (tiles) {
                tiles.put(key, bitmap);
                tileFailure = false;
            }
            postInvalidate();
        }
    }

    private static Bitmap makeHudTile(Bitmap source) {
        int width = source.getWidth();
        int height = source.getHeight();
        int[] pixels = new int[width * height];
        int[] result = new int[pixels.length];
        source.getPixels(pixels, 0, width, 0, 0, width, height);
        for (int y = 1; y < height - 1; y++) {
            for (int x = 1; x < width - 1; x++) {
                int index = y * width + x;
                int value =
                        HudMapPresentation.tileIntensity(
                                pixels[index],
                                pixels[index - 1],
                                pixels[index + 1],
                                pixels[index - width],
                                pixels[index + width]);
                result[index] = 0xFF000000 | (value << 8) | Math.min(80, value / 2);
            }
        }
        Bitmap converted = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        converted.setPixels(result, 0, width, 0, 0, width, height);
        return converted;
    }

    private double worldPixelX(double longitude) {
        return ((longitude + 180.0) / 360.0) * TILE_SIZE * (1 << zoom);
    }

    private double worldPixelY(double latitude) {
        double radians = Math.toRadians(Math.max(-85.0, Math.min(85.0, latitude)));
        double mercator = Math.log(Math.tan(radians) + (1.0 / Math.cos(radians)));
        return (1.0 - mercator / Math.PI) / 2.0 * TILE_SIZE * (1 << zoom);
    }

    private static double[][] parseRoute(JSONArray array) {
        if (array == null || array.length() < 2) return new double[0][0];
        double[][] points = new double[Math.min(array.length(), 4096)][2];
        int count = 0;
        for (int i = 0; i < array.length() && count < points.length; i++) {
            JSONArray point = array.optJSONArray(i);
            if (point == null || point.length() < 2) continue;
            double lat = point.optDouble(0, Double.NaN);
            double lon = point.optDouble(1, Double.NaN);
            if (Double.isNaN(lat) || Double.isNaN(lon)) continue;
            points[count][0] = lat;
            points[count][1] = lon;
            count++;
        }
        if (count < 2) return new double[0][0];
        if (count == points.length) return points;
        double[][] trimmed = new double[count][2];
        System.arraycopy(points, 0, trimmed, 0, count);
        return trimmed;
    }
}
