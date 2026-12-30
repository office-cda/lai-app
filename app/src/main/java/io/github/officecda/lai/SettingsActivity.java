package io.github.officecda.lai;

import android.Manifest;
import android.app.Activity;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.text.InputType;
import android.view.WindowManager;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Spinner;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;

public class SettingsActivity extends Activity {
    static final String PREFS = "settings";
    private SharedPreferences prefs;
    private LinearLayout layout;
    private EditText url;
    private EditText model;
    private EditText sttModel;
    private EditText ttsModel;
    private EditText voice;
    private EditText apiKey;
    private EditText rtModel;
    private EditText wakePhrase;
    private Spinner mic;
    private Spinner voiceMode;
    private static final String[] MICS = {AudioRoute.AUTO, AudioRoute.PHONE, AudioRoute.BLUETOOTH};
    private static final String[] MODES = {"single", VoiceService.REALTIME};
    private static volatile boolean downloading;

    @Override public void onCreate(Bundle state) {
        super.onCreate(state);
        // Keeps the API key out of screenshots.
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_SECURE);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);
        layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        int padding = (int) (20 * getResources().getDisplayMetrics().density);
        layout.setPadding(padding, padding, padding, padding);
        TextView info = new TextView(this);
        info.setText("Use the notification to talk, switch hands-free on, or (under More) send your "
                + "notifications, location or a screenshot.");
        layout.addView(info);
        url = field("LocalAI base URL (e.g. http://10.0.0.2:8080)", "url", "");
        model = field("Chat model (vision-capable for screenshots)", "model", "");
        sttModel = field("Transcription model", "sttModel", "whisper-1");
        ttsModel = field("Speech (TTS) model", "ttsModel", "tts-1");
        voice = field("Voice (optional)", "voice", "");
        apiKey = field("API key (optional)", "key", "");
        apiKey.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
        mic = spinner("Microphone", "mic", MICS,
                new String[]{"Auto (headset if connected)", "Phone", "Bluetooth headset"});
        voiceMode = spinner("Conversation", "voiceMode", MODES,
                new String[]{"Single question", "Realtime (open mic, can interrupt)"});
        rtModel = field("Realtime pipeline model (for realtime)", "rtModel", "");
        wakePhrase = field("Wake phrase (blank: headset button only)", "wakePhrase", "computer");
        button("Save and enable notification", this::save);
        button("Download wake word model (about 40 MB, English)", this::downloadModel);
        button("Allow notification access", () ->
                startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)));
        button("Clear conversation and attachments", () -> {
            Session.clear();
            Toast.makeText(this, "Conversation cleared", Toast.LENGTH_SHORT).show();
        });
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.addView(layout);
        setContentView(scroll);
    }

    private EditText field(String label, String key, String fallback) {
        TextView title = new TextView(this);
        title.setText(label);
        layout.addView(title);
        EditText field = new EditText(this);
        field.setSingleLine(true);
        field.setText(prefs.getString(key, fallback));
        layout.addView(field);
        return field;
    }

    private Spinner spinner(String label, String key, String[] values, String[] names) {
        TextView title = new TextView(this);
        title.setText(label);
        layout.addView(title);
        Spinner spinner = new Spinner(this);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this, android.R.layout.simple_spinner_item, names);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(Math.max(0, Arrays.asList(values).indexOf(prefs.getString(key, values[0]))));
        layout.addView(spinner);
        return spinner;
    }

    private void downloadModel() {
        if (downloading) {
            Toast.makeText(this, "Download already running", Toast.LENGTH_SHORT).show();
            return;
        }
        downloading = true;
        Toast.makeText(this, "Downloading wake word model…", Toast.LENGTH_SHORT).show();
        Context context = getApplicationContext();
        new Thread(() -> {
            String result;
            try {
                WakeWord.install(context);
                result = "Wake word model installed";
            } catch (IOException e) {
                result = "Download failed: " + e.getMessage();
            } finally {
                downloading = false;
            }
            String message = result;
            runOnUiThread(() -> Toast.makeText(context, message, Toast.LENGTH_LONG).show());
        }).start();
    }

    private void button(String label, Runnable action) {
        Button button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> action.run());
        layout.addView(button);
    }

    private static String value(EditText field) {
        return field.getText().toString().trim();
    }

    private void save() {
        String base = value(url).replaceAll("/+$", "");
        if (!validUrl(base) || value(model).isEmpty() || value(sttModel).isEmpty()
                || value(ttsModel).isEmpty()) {
            Toast.makeText(this, "Enter a valid HTTP(S) URL and all model names", Toast.LENGTH_LONG).show();
            return;
        }
        if (MODES[voiceMode.getSelectedItemPosition()].equals(VoiceService.REALTIME)
                && value(rtModel).isEmpty()) {
            Toast.makeText(this, "Enter the realtime pipeline model", Toast.LENGTH_LONG).show();
            return;
        }
        if (!base.equals(prefs.getString("url", "")) || !value(model).equals(prefs.getString("model", ""))
                || !value(apiKey).equals(prefs.getString("key", ""))) Session.clear();
        prefs.edit().putString("url", base)
                .putString("model", value(model))
                .putString("sttModel", value(sttModel))
                .putString("ttsModel", value(ttsModel))
                .putString("voice", value(voice))
                .putString("mic", MICS[mic.getSelectedItemPosition()])
                .putString("voiceMode", MODES[voiceMode.getSelectedItemPosition()])
                .putString("rtModel", value(rtModel))
                .putString("wakePhrase", value(wakePhrase))
                .putString("key", value(apiKey)).apply();
        ArrayList<String> missing = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 33) addIfMissing(missing, Manifest.permission.POST_NOTIFICATIONS);
        if (missing.isEmpty()) enable();
        else requestPermissions(missing.toArray(new String[0]), 1);
    }

    static boolean validUrl(String base) {
        try {
            URI uri = URI.create(base);
            return ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))
                    && uri.getHost() != null && uri.getUserInfo() == null
                    && uri.getQuery() == null && uri.getFragment() == null;
        } catch (IllegalArgumentException e) {
            return false;
        }
    }

    private void addIfMissing(ArrayList<String> missing, String permission) {
        if (checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) missing.add(permission);
    }

    private void enable() {
        Notifications.show(this, "Ready");
        Toast.makeText(this, "Saved", Toast.LENGTH_SHORT).show();
    }

    @Override public void onRequestPermissionsResult(int code, String[] permissions, int[] results) {
        super.onRequestPermissionsResult(code, permissions, results);
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            Toast.makeText(this, "Notifications are required for the assistant actions", Toast.LENGTH_LONG).show();
        } else {
            enable();
        }
    }
}
