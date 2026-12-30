package io.github.officecda.lai;

import android.annotation.SuppressLint;
import android.content.Context;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.vosk.Model;
import org.vosk.Recognizer;

import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.file.Files;
import java.nio.file.StandardCopyOption;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import java.util.zip.ZipEntry;
import java.util.zip.ZipInputStream;

/** On-device keyword spotting with Vosk; audio does not leave the phone while waiting. */
final class WakeWord {
    static final String MODEL_URL = "https://alphacephei.com/vosk/models/vosk-model-small-en-us-0.15.zip";
    private static final int RATE = 16000;
    private static final long MAX_UNPACKED = 200_000_000L;
    private static Model model;

    private static File directory(Context context) {
        return new File(context.getFilesDir(), "vosk-model");
    }

    static boolean installed(Context context) {
        return directory(context).isDirectory();
    }

    static String normalize(String phrase) {
        return phrase.toLowerCase(Locale.ROOT).replaceAll("\\s+", " ").trim();
    }

    /** Whether a Vosk result or partial result contains the phrase as whole words. */
    static boolean matches(String result, String phrase) throws JSONException {
        JSONObject json = new JSONObject(result);
        String text = json.optString("text", json.optString("partial"));
        return !phrase.isEmpty() && (" " + text + " ").contains(" " + phrase + " ");
    }

    /** Blocks until the phrase is heard (true) or cancelled (false). */
    @SuppressLint("MissingPermission")
    static boolean await(Context context, AudioRoute route, String phrase, BooleanSupplier cancelled)
            throws IOException, JSONException {
        synchronized (WakeWord.class) {
            if (model == null) model = new Model(directory(context).getPath());
        }
        String grammar = new JSONArray().put(phrase).put("[unk]").toString();
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        try (Recognizer recognizer = new Recognizer(model, RATE, grammar)) {
            AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, RATE,
                    AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, RATE));
            try {
                if (record.getState() != AudioRecord.STATE_INITIALIZED)
                    throw new IllegalStateException("Microphone unavailable");
                if (route.input != null) record.setPreferredDevice(route.input);
                record.startRecording();
                byte[] buffer = new byte[RATE / 5];
                while (!cancelled.getAsBoolean()) {
                    int count = record.read(buffer, 0, buffer.length);
                    if (count <= 0) throw new IllegalStateException("Microphone read failed");
                    String result = recognizer.acceptWaveForm(buffer, count)
                            ? recognizer.getResult() : recognizer.getPartialResult();
                    if (matches(result, phrase)) return true;
                }
                return false;
            } finally {
                record.release();
            }
        }
    }

    /** Downloads and unpacks the speech model. Blocking. */
    static void install(Context context) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(MODEL_URL).openConnection();
        connection.setConnectTimeout(15000);
        connection.setReadTimeout(60000);
        File staging = new File(context.getFilesDir(), "vosk-download");
        delete(staging);
        try {
            if (connection.getResponseCode() != 200)
                throw new IOException("Download returned HTTP " + connection.getResponseCode());
            try (InputStream input = connection.getInputStream()) {
                unzip(input, staging);
            }
            File[] roots = staging.listFiles(File::isDirectory);
            if (roots == null || roots.length != 1) throw new IOException("Unexpected model archive");
            delete(directory(context));
            Files.move(roots[0].toPath(), directory(context).toPath(), StandardCopyOption.ATOMIC_MOVE);
        } finally {
            delete(staging);
            connection.disconnect();
        }
    }

    static void unzip(InputStream input, File target) throws IOException {
        String root = target.getCanonicalPath() + File.separator;
        long total = 0;
        try (ZipInputStream zip = new ZipInputStream(input)) {
            ZipEntry entry;
            byte[] buffer = new byte[65536];
            while ((entry = zip.getNextEntry()) != null) {
                File file = new File(target, entry.getName());
                if (!file.getCanonicalPath().startsWith(root)) throw new IOException("Unsafe archive entry");
                if (entry.isDirectory()) {
                    Files.createDirectories(file.toPath());
                    continue;
                }
                Files.createDirectories(file.getParentFile().toPath());
                try (java.io.OutputStream out = Files.newOutputStream(file.toPath())) {
                    int count;
                    while ((count = zip.read(buffer)) != -1) {
                        total += count;
                        if (total > MAX_UNPACKED) throw new IOException("Model archive too large");
                        out.write(buffer, 0, count);
                    }
                }
            }
        }
    }

    private static void delete(File file) {
        File[] children = file.listFiles();
        if (children != null) for (File child : children) delete(child);
        file.delete();
    }
}
