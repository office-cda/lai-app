package io.github.officecda.lai;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;

/** Blocking client for the LocalAI OpenAI-compatible API; all traffic is bound to the VPN. */
final class LocalAi {
    private static final int MAX_RESPONSE = 25_000_000;

    private final SharedPreferences prefs;
    private final Network vpn;

    LocalAi(Context context) throws Exception {
        prefs = context.getSharedPreferences(SettingsActivity.PREFS, Context.MODE_PRIVATE);
        if (prefs.getString("url", "").isEmpty()) throw new IllegalStateException("Configure LAI first");
        vpn = requireVpn(context);
    }

    static Network requireVpn(Context context) {
        Network network = findVpn(context);
        if (network == null) throw new IllegalStateException("Connect the WireGuard tunnel first");
        return network;
    }

    @SuppressWarnings("deprecation")
    private static Network findVpn(Context context) {
        ConnectivityManager manager = context.getSystemService(ConnectivityManager.class);
        for (Network network : manager.getAllNetworks()) {
            NetworkCapabilities capabilities = manager.getNetworkCapabilities(network);
            if (capabilities != null && capabilities.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) {
                return network;
            }
        }
        return null;
    }

    String transcribe(byte[] wav) throws Exception {
        String boundary = "lai-" + System.nanoTime();
        ByteArrayOutputStream body = new ByteArrayOutputStream();
        body.write(("--" + boundary + "\r\nContent-Disposition: form-data; name=\"model\"\r\n\r\n"
                + prefs.getString("sttModel", "") + "\r\n--" + boundary
                + "\r\nContent-Disposition: form-data; name=\"file\"; filename=\"speech.wav\"\r\n"
                + "Content-Type: audio/wav\r\n\r\n").getBytes(StandardCharsets.UTF_8));
        body.write(wav);
        body.write(("\r\n--" + boundary + "--\r\n").getBytes(StandardCharsets.UTF_8));
        byte[] response = post("/v1/audio/transcriptions",
                "multipart/form-data; boundary=" + boundary, body.toByteArray());
        return new JSONObject(new String(response, StandardCharsets.UTF_8)).getString("text").trim();
    }

    String chat(Session.Request request) throws Exception {
        JSONObject body = new JSONObject().put("model", prefs.getString("model", ""))
                .put("messages", Session.withUser(request));
        byte[] response = postJson("/v1/chat/completions", body);
        String answer = new JSONObject(new String(response, StandardCharsets.UTF_8))
                .getJSONArray("choices").getJSONObject(0).getJSONObject("message")
                .getString("content").trim();
        if (answer.isEmpty()) throw new IllegalStateException("LocalAI returned an empty answer");
        return answer;
    }

    byte[] speech(String text) throws Exception {
        JSONObject body = new JSONObject().put("model", prefs.getString("ttsModel", ""))
                .put("input", text).put("response_format", "wav");
        String voice = prefs.getString("voice", "");
        if (!voice.isEmpty()) body.put("voice", voice);
        return postJson("/v1/audio/speech", body);
    }

    private byte[] postJson(String path, JSONObject body) throws IOException {
        return post(path, "application/json", body.toString().getBytes(StandardCharsets.UTF_8));
    }

    private byte[] post(String path, String contentType, byte[] body) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) vpn.openConnection(new URL(prefs.getString("url", "") + path));
        try {
            connection.setInstanceFollowRedirects(false);
            connection.setConnectTimeout(15000);
            connection.setReadTimeout(180000);
            connection.setRequestMethod("POST");
            connection.setRequestProperty("Content-Type", contentType);
            String key = prefs.getString("key", "");
            if (!key.isEmpty()) connection.setRequestProperty("Authorization", "Bearer " + key);
            connection.setDoOutput(true);
            connection.setFixedLengthStreamingMode(body.length);
            try (OutputStream out = connection.getOutputStream()) {
                out.write(body);
            }
            int status = connection.getResponseCode();
            if (status < 200 || status >= 300) throw new IOException("LocalAI returned HTTP " + status);
            ByteArrayOutputStream bytes = new ByteArrayOutputStream();
            try (InputStream input = connection.getInputStream()) {
                byte[] buffer = new byte[8192];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (bytes.size() + count > MAX_RESPONSE) throw new IOException("LocalAI response too large");
                    bytes.write(buffer, 0, count);
                }
            }
            return bytes.toByteArray();
        } finally {
            connection.disconnect();
        }
    }
}
