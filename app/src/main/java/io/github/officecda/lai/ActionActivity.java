package io.github.officecda.lai;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.location.LocationManager;
import android.media.AudioAttributes;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Bundle;
import android.os.CancellationSignal;
import android.os.Handler;
import android.os.Looper;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.ArrayList;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicBoolean;

/** Short-lived dialog that runs one notification action. */
public class ActionActivity extends Activity {
    private static final int PERMISSIONS = 1;
    private static final int CAPTURE = 2;
    private static final AtomicBoolean ACTIVE = new AtomicBoolean();

    private final Handler handler = new Handler(Looper.getMainLooper());
    private String action;
    private TextView status;
    private Button stop;
    private AudioManager audio;
    private boolean headsetRouted;
    private volatile boolean closed;
    private Recorder recorder;
    private Thread worker;
    private MediaPlayer player;
    private File speechFile;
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
        stop = new Button(this);
        stop.setText("Cancel");
        stop.setOnClickListener(v -> finish());
        layout.addView(stop);
        setContentView(layout);

        action = getIntent().getAction();
        if (state != null) {
            finish();
        } else if (Notifications.SCREENSHOT.equals(action)) {
            requestScreenshot();
        } else if (Notifications.LOCATION.equals(action)) {
            if (hasLocationPermission()) locate();
            else requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION,
                    Manifest.permission.ACCESS_COARSE_LOCATION}, PERMISSIONS);
        } else if (Notifications.VOICE.equals(action)) {
            ArrayList<String> missing = new ArrayList<>();
            if (!granted(Manifest.permission.RECORD_AUDIO)) missing.add(Manifest.permission.RECORD_AUDIO);
            if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) missing.add(Manifest.permission.BLUETOOTH_CONNECT);
            if (missing.isEmpty()) listen();
            else requestPermissions(missing.toArray(new String[0]), PERMISSIONS);
        } else {
            finish();
        }
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private boolean hasLocationPermission() {
        return granted(Manifest.permission.ACCESS_FINE_LOCATION)
                || granted(Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (code != PERMISSIONS) return;
        if (Notifications.LOCATION.equals(action)) {
            if (hasLocationPermission()) locate();
            else fail("Location permission denied");
        } else if (granted(Manifest.permission.RECORD_AUDIO)) {
            listen();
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

    private AudioDeviceInfo routeToHeadset() {
        if (!granted(Manifest.permission.BLUETOOTH_CONNECT)) return null;
        for (AudioDeviceInfo device : audio.getAvailableCommunicationDevices()) {
            if (device.getType() == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
                    || device.getType() == AudioDeviceInfo.TYPE_BLE_HEADSET) {
                audio.setMode(AudioManager.MODE_IN_COMMUNICATION);
                headsetRouted = true;
                if (!audio.setCommunicationDevice(device)) break;
                for (AudioDeviceInfo input : audio.getDevices(AudioManager.GET_DEVICES_INPUTS)) {
                    if (input.getType() == device.getType()) return input;
                }
                break;
            }
        }
        return null;
    }

    private void releaseHeadset() {
        if (!headsetRouted) return;
        audio.clearCommunicationDevice();
        audio.setMode(AudioManager.MODE_NORMAL);
        headsetRouted = false;
    }

    private void listen() {
        status.setText("Connecting…");
        audio = getSystemService(AudioManager.class);
        Context context = getApplicationContext();
        AudioDeviceInfo microphone = routeToHeadset();
        recorder = new Recorder();
        worker = new Thread(() -> {
            try {
                LocalAi client = new LocalAi(context);
                // Bluetooth voice links need a moment before they carry audio.
                if (microphone != null) Thread.sleep(1200);
                if (closed) return;
                ui(() -> {
                    status.setText(microphone == null
                            ? "Listening (phone microphone)…" : "Listening (headset)…");
                    stop.setText("Send");
                    stop.setOnClickListener(v -> recorder.stop());
                });
                beep();
                byte[] wav = recorder.record(microphone);
                if (closed) return;
                ui(() -> {
                    releaseHeadset();
                    status.setText("Waiting for LocalAI…");
                    stop.setText("Cancel");
                    stop.setOnClickListener(v -> finish());
                });
                String text = client.transcribe(wav);
                if (text.isEmpty()) throw new IllegalStateException("No speech recognized");
                if (closed) return;
                Session.Request request = Session.prepare(text);
                String answer = client.chat(request);
                if (closed) return;
                Session.commit(request, answer);
                byte[] speech = client.speech(answer);
                ui(() -> play(answer, speech));
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            } catch (Exception e) {
                ui(() -> fail(e.getMessage() == null ? "Voice request failed" : e.getMessage()));
            }
        });
        worker.start();
    }

    private void beep() throws InterruptedException {
        ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70);
        try {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            Thread.sleep(200);
        } finally {
            tone.release();
        }
    }

    private void ui(Runnable update) {
        handler.post(() -> {
            if (!closed && !isFinishing()) update.run();
        });
    }

    private void play(String answer, byte[] speech) {
        status.setText(answer);
        stop.setText("Stop");
        try {
            speechFile = File.createTempFile("answer", ".wav", getCacheDir());
            try (OutputStream out = new FileOutputStream(speechFile)) {
                out.write(speech);
            }
            player = new MediaPlayer();
            // Media usage sends playback to the headset's high-quality (A2DP) output.
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(speechFile.getPath());
            player.setOnCompletionListener(p -> done("Ready"));
            player.setOnErrorListener((p, what, extra) -> {
                fail("Could not play the response");
                return true;
            });
            player.prepare();
            player.start();
        } catch (Exception e) {
            fail("Could not play the response: " + e.getMessage());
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

    @Override protected void onStop() {
        super.onStop();
        // Android only allows microphone use while this dialog is in the foreground.
        if (recorder != null && player == null && !isChangingConfigurations()) {
            closed = true;
            recorder.stop();
            finish();
        }
    }

    @Override protected void onDestroy() {
        super.onDestroy();
        closed = true;
        handler.removeCallbacksAndMessages(null);
        if (locationCancel != null) locationCancel.cancel();
        if (recorder != null) recorder.stop();
        if (worker != null) worker.interrupt();
        if (player != null) player.release();
        if (speechFile != null) speechFile.delete();
        releaseHeadset();
        if (ownsAction) ACTIVE.set(false);
    }
}
