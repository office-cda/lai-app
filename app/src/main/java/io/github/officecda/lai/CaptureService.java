package io.github.officecda.lai;

import android.app.Service;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.PixelFormat;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.media.Image;
import android.media.ImageReader;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.Display;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;

public class CaptureService extends Service {
    private final Handler handler = new Handler(Looper.getMainLooper());
    private MediaProjection projection;
    private VirtualDisplay display;
    private ImageReader reader;
    private boolean complete;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        startForeground(Notifications.CAPTURE_ID, Notifications.capture(this));
        if (projection != null && !complete) {
            Notifications.show(this, "Screenshot capture already in progress");
            return START_NOT_STICKY;
        }
        if (intent == null) {
            end("Screenshot failed: missing permission");
            return START_NOT_STICKY;
        }
        Intent data = intent.getParcelableExtra("data");
        if (data == null) {
            end("Screenshot failed: missing permission");
            return START_NOT_STICKY;
        }
        try {
            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(intent.getIntExtra("result", 0), data);
            if (projection == null) {
                end("Screenshot permission unavailable");
                return START_NOT_STICKY;
            }
            projection.registerCallback(new MediaProjection.Callback() {
                @Override public void onStop() { end("Screenshot cancelled"); }
            }, handler);
            handler.postDelayed(this::capture, 800);
            handler.postDelayed(() -> end("Screenshot timed out"), 15000);
        } catch (RuntimeException e) {
            end("Screenshot failed: " + e.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void capture() {
        if (complete) return;
        try {
            DisplayMetrics metrics = new DisplayMetrics();
            // Full physical display size, including system bars.
            getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY).getRealMetrics(metrics);
            int width = metrics.widthPixels;
            int height = metrics.heightPixels;
            reader = ImageReader.newInstance(width, height, PixelFormat.RGBA_8888, 2);
            reader.setOnImageAvailableListener(source -> {
                if (complete) return;
                try (Image image = source.acquireLatestImage()) {
                    if (image == null) return;
                    Image.Plane plane = image.getPlanes()[0];
                    int pixelStride = plane.getPixelStride();
                    int rowStride = plane.getRowStride();
                    ByteBuffer buffer = plane.getBuffer();
                    Bitmap padded = Bitmap.createBitmap(width + (rowStride - pixelStride * width) / pixelStride,
                            height, Bitmap.Config.ARGB_8888);
                    padded.copyPixelsFromBuffer(buffer);
                    Bitmap cropped = Bitmap.createBitmap(padded, 0, 0, width, height);
                    float scale = Math.min(1f, 1280f / Math.max(width, height));
                    Bitmap resized = Bitmap.createScaledBitmap(cropped, Math.max(1, Math.round(width * scale)),
                            Math.max(1, Math.round(height * scale)), true);
                    ByteArrayOutputStream output = new ByteArrayOutputStream();
                    if (!resized.compress(Bitmap.CompressFormat.JPEG, 80, output))
                        throw new IllegalStateException("Image compression failed");
                    Session.setImage(Base64.encodeToString(output.toByteArray(), Base64.NO_WRAP));
                    if (resized != cropped) resized.recycle();
                    if (cropped != padded) cropped.recycle();
                    padded.recycle();
                    end("Screenshot ready for next message");
                } catch (RuntimeException e) {
                    end("Screenshot failed: " + e.getMessage());
                }
            }, handler);
            display = projection.createVirtualDisplay("LAI screenshot", width, height, metrics.densityDpi,
                    DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, reader.getSurface(), null, handler);
        } catch (RuntimeException e) {
            end("Screenshot failed: " + e.getMessage());
        }
    }

    private void end(String message) {
        if (complete) return;
        complete = true;
        Notifications.show(this, message);
        stopSelf();
    }

    @Override public void onDestroy() {
        handler.removeCallbacksAndMessages(null);
        if (display != null) display.release();
        if (reader != null) reader.close();
        if (projection != null) projection.stop();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
