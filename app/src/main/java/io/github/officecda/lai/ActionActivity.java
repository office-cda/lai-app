package io.github.officecda.lai;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Short-lived dialog that runs one notification action, then hands voice work to VoiceService. */
public class ActionActivity extends Activity {
    private static final int PERMISSIONS = 1;
    private static final int CAPTURE = 2;
    private static final AtomicBoolean ACTIVE = new AtomicBoolean();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String action;
    private TextView status;
    private volatile boolean closed;
    private CancellationSignal locationCancel;
    private boolean ownsAction;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        if (!ACTIVE.compareAndSet(false, true)) {
            Toast.makeText(this, "Another LAI action is in progress", Toast.LENGTH_SHORT).show();
            finish();
            return;
        }
        ownsAction = true;
        setFinishOnTouchOutside(false);
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (24 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        status = new TextView(this);
        layout.addView(status);
        Button cancel = new Button(this);
        cancel.setText("Cancel");
        cancel.setOnClickListener(v -> finish());
        layout.addView(cancel);
        setContentView(layout);

        if (state != null) finish();
        else run(getIntent().getAction());
    }

    private void run(String requested) {
        action = requested;
        if (Notifications.SCREENSHOT.equals(action)) {
            requestScreenshot();
        } else if (Notifications.LOCATION.equals(action)) {
            if (hasLocationPermission()) locate();
            else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, PERMISSIONS);
        } else if (VoiceService.TALK.equals(action) || VoiceService.HANDS_FREE.equals(action)) {
            voice();
        } else if (VoiceService.NOTIFICATIONS.equals(action)) {
            notifications();
        } else if (Notifications.MORE.equals(action)) {
            menu();
        } else {
            finish();
        }
    }

    private void menu() {
        String[] labels = {"Send my notifications", "Attach location", "Attach screenshot",
                "Clear conversation"};
        String[] actions = {VoiceService.NOTIFICATIONS, Notifications.LOCATION, Notifications.SCREENSHOT};
        new AlertDialog.Builder(this).setTitle("LAI")
                .setItems(labels, (dialog, which) -> {
                    if (which < actions.length) run(actions[which]);
                    else {
                        Session.clear();
                        done("Conversation cleared");
                    }
                })
                .setOnCancelListener(dialog -> finish())
                .show();
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return granted(Manifest.permission.ACCESS_FINE_LOCATION)
                || granted(Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    private void voice() {
        ArrayList<String> missing = new ArrayList<>();
        if (!granted(Manifest.permission.RECORD_AUDIO)) missing.add(Manifest.permission.RECORD_AUDIO);
        if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        if (missing.isEmpty()) startVoice();
        else requestPermissions(missing.toArray(new String[0]), PERMISSIONS);
    }

    private void notifications() {
        if (!NotificationReader.allowed(this)) {
            Toast.makeText(this, "Allow notification access for LAI, then try again", Toast.LENGTH_LONG).show();
            startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS));
            finish();
        } else if (VoiceService.REALTIME.equals(getSharedPreferences(SettingsActivity.PREFS, MODE_PRIVATE)
                .getString("voiceMode", ""))) {
            voice();
        } else {
            startVoice();
        }
    }

    private void startVoice() {
        startForegroundService(new Intent(this, VoiceService.class).setAction(action));
        finish();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != PERMISSIONS) return;
        if (Notifications.LOCATION.equals(action)) {
            if (hasLocationPermission()) locate();
            else fail("Location permission denied");
        } else if (granted(Manifest.permission.RECORD_AUDIO)) {
            startVoice();
        } else {
            fail("Microphone permission denied");
        }
    }

    private void requestScreenshot() {
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        Intent intent = Build.VERSION.SDK_INT >= 34
                ? manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay())
                : manager.createScreenCaptureIntent();
        status.setText("Waiting for screen capture permission…");
        startActivityForResult(intent, CAPTURE);
    }

    @Override protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode != CAPTURE) return;
        if (resultCode != RESULT_OK || data == null) {
            fail("Screenshot cancelled");
            return;
        }
        startForegroundService(new Intent(this, CaptureService.class)
                .putExtra("result", resultCode).putExtra("data", data));
        finish();
    }

    private void locate() {
        status.setText("Getting current location…");
        LocationManager manager = getSystemService(LocationManager.class);
        String provider = null;
        for (String candidate : new String[]{LocationManager.FUSED_PROVIDER,
                LocationManager.NETWORK_PROVIDER, LocationManager.GPS_PROVIDER}) {
            if (manager.hasProvider(candidate) && manager.isProviderEnabled(candidate)) {
                provider = candidate;
                break;
            }
        }
        if (provider == null) {
            fail("Enable location services and try again");
            return;
        }
        locationCancel = new CancellationSignal();
        handler.postDelayed(() -> fail("Location timed out"), 30000);
        try {
            manager.getCurrentLocation(provider, locationCancel, getMainExecutor(), location -> {
                if (closed || isFinishing()) return;
                if (location == null) {
                    fail("Current location unavailable");
                    return;
                }
                Session.setLocation(String.format(Locale.US, "%.6f, %.6f (accuracy %.0f m)",
                        location.getLatitude(), location.getLongitude(), location.getAccuracy()));
                done("Location attached to next message");
            });
        } catch (IllegalArgumentException | SecurityException e) {
            fail("Could not obtain location: " + e.getMessage());
        }
    }

    private void done(String message) {
        Notifications.show(this, message);
        finish();
    }

    private void fail(String message) {
        if (closed || isFinishing()) return;
        Toast.makeText(this, message, Toast.LENGTH_LONG).show();
        done(message);
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (locationCancel != null) locationCancel.cancel();
        if (ownsAction) ACTIVE.set(false);
    }
}
