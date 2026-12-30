package io.github.officecda.lai;

import android.annotation.SuppressLint;
import android.content.Context;
import android.content.SharedPreferences;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.AudioTrack;
import android.media.MediaRecorder;
import android.media.audiofx.AcousticEchoCanceler;
import android.net.Network;
import android.os.SystemClock;

import org.json.JSONException;

import java.net.Proxy;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.WebSocket;
import okhttp3.WebSocketListener;

/** One open-microphone conversation; speaking over the reply interrupts it. */
final class Realtime extends WebSocketListener {
    private static final int RATE = 24000;
    private static final int CHUNK = RATE / 10 * 2;
    private static final long IDLE_MS = 30_000;

    private final LinkedBlockingQueue<byte[]> playback = new LinkedBlockingQueue<>();
    private final CountDownLatch ready = new CountDownLatch(1);
    private volatile boolean stopped;
    private volatile boolean speaking;
    private volatile boolean responding;
    private volatile String error;
    private volatile long activity;
    private volatile long playingUntil;
    private volatile WebSocket socket;
    private volatile AudioTrack track;
    private String responseId = "";
    private String interrupted = "";
    private volatile String heard;
    private volatile Consumer<String> warning;

    void stop() {
        stopped = true;
    }

    /** Sends text as a user turn and asks for a reply. */
    void say(String text) throws JSONException {
        WebSocket current = socket;
        if (current == null) return;
        heard = text;
        current.send(RealtimeProtocol.userMessage(text, null));
        current.send(RealtimeProtocol.createResponse());
        activity = SystemClock.elapsedRealtime();
    }

    /** Blocks until stopped, 30 s of silence, or a connection error. */
    void run(Context context, AudioRoute route, String firstMessage, Runnable connected,
            Consumer<String> warning) throws Exception {
        this.warning = warning;
        SharedPreferences prefs = context.getSharedPreferences(SettingsActivity.PREFS, Context.MODE_PRIVATE);
        String model = prefs.getString("rtModel", "");
        if (model.isEmpty()) throw new IllegalStateException("Set the realtime pipeline model first");
        Network vpn = LocalAi.requireVpn(context);
        OkHttpClient client = new OkHttpClient.Builder()
                .socketFactory(vpn.getSocketFactory())
                .dns(host -> Arrays.asList(vpn.getAllByName(host)))
                .proxy(Proxy.NO_PROXY)
                .followRedirects(false)
                .pingInterval(20, TimeUnit.SECONDS)
                .build();
        HttpUrl url = HttpUrl.get(prefs.getString("url", "") + "/v1/realtime").newBuilder()
                .addQueryParameter("model", model).build();
        Request.Builder request = new Request.Builder().url(url);
        String key = prefs.getString("key", "");
        if (!key.isEmpty()) request.header("Authorization", "Bearer " + key);
        socket = client.newWebSocket(request.build(), this);
        Thread player = null;
        try {
            if (!ready.await(30, TimeUnit.SECONDS)) throw new IllegalStateException("Realtime session timed out");
            if (error != null) throw new IllegalStateException(error);
            if (stopped) return;
            track = track(route);
            player = new Thread(this::play);
            player.start();
            if (firstMessage != null) say(firstMessage);
            connected.run();
            capture(route);
            if (error != null) throw new IllegalStateException(error);
        } finally {
            stopped = true;
            // A cancellation interrupt must not abort the cleanup below.
            Thread.interrupted();
            if (player != null) {
                player.interrupt();
                if (track != null) track.pause();
                player.join(1000);
            }
            if (track != null) track.release();
            socket.close(1000, null);
            client.dispatcher().executorService().shutdown();
        }
    }

    @SuppressLint("MissingPermission")
    private void capture(AudioRoute route) throws JSONException {
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, CHUNK * 2));
        AcousticEchoCanceler canceler = null;
        try {
            if (record.getState() != AudioRecord.STATE_INITIALIZED)
                throw new IllegalStateException("Microphone unavailable");
            if (route.input != null) record.setPreferredDevice(route.input);
            if (AcousticEchoCanceler.isAvailable()) {
                canceler = AcousticEchoCanceler.create(record.getAudioSessionId());
                if (canceler != null) canceler.setEnabled(true);
            }
            record.startRecording();
            byte[] buffer = new byte[CHUNK];
            activity = SystemClock.elapsedRealtime();
            while (!stopped) {
                int count = record.read(buffer, 0, buffer.length);
                if (count <= 0) throw new IllegalStateException("Microphone read failed");
                socket.send(RealtimeProtocol.appendAudio(buffer, count));
                // Location or screenshot added while the conversation is running.
                String[] attached = Session.takeAttachments();
                if (attached != null) {
                    socket.send(RealtimeProtocol.userMessage(attached[0] == null
                            ? "Here is my current screen." : "My current location: " + attached[0], attached[1]));
                }
                long now = SystemClock.elapsedRealtime();
                if (speaking || responding || now < playingUntil) activity = now;
                if (now - activity > IDLE_MS) break;
            }
        } finally {
            if (canceler != null) canceler.release();
            record.release();
        }
    }

    private static AudioTrack track(AudioRoute route) {
        AudioTrack track = new AudioTrack.Builder()
                .setAudioAttributes(new AudioAttributes.Builder()
                        .setUsage(route.communication()
                                ? AudioAttributes.USAGE_VOICE_COMMUNICATION : AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(RATE)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setBufferSizeInBytes(CHUNK * 4)
                .build();
        track.play();
        return track;
    }

    private void play() {
        try {
            while (!stopped) {
                byte[] audio = playback.take();
                // Small writes so that an interruption takes effect quickly.
                for (int offset = 0; offset < audio.length && !stopped && !speaking; offset += CHUNK) {
                    int length = Math.min(CHUNK, audio.length - offset);
                    track.write(audio, offset, length);
                    playingUntil = SystemClock.elapsedRealtime() + 500;
                }
            }
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        }
    }

    @Override public void onMessage(WebSocket webSocket, String message) {
        try {
            RealtimeProtocol.Event event = RealtimeProtocol.parse(message);
            switch (event.type) {
                case "session.created":
                    ready.countDown();
                    break;
                case "input_audio_buffer.speech_started":
                    speaking = true;
                    interrupted = responseId;
                    playback.clear();
                    AudioTrack current = track;
                    if (current != null) {
                        current.pause();
                        current.flush();
                        current.play();
                    }
                    break;
                case "input_audio_buffer.speech_stopped":
                    speaking = false;
                    break;
                case "response.created":
                    responding = true;
                    responseId = event.responseId;
                    break;
                case "response.done":
                    responding = false;
                    break;
                case "response.output_audio.delta":
                    if (event.responseId.isEmpty() || !event.responseId.equals(interrupted))
                        playback.add(event.audio);
                    break;
                case "conversation.item.input_audio_transcription.completed":
                    heard = event.text;
                    break;
                case "response.output_audio_transcript.done":
                    if (!event.text.isEmpty()) Session.record(heard, event.text);
                    heard = null;
                    break;
                case "error":
                    // Errors after startup (e.g. a rejected item) do not end the conversation.
                    if (ready.getCount() > 0) fail("Realtime error: " + event.text);
                    else if (!stopped) warning.accept(event.text);
                    break;
                default:
                    break;
            }
        } catch (JSONException | IllegalArgumentException e) {
            fail("Invalid realtime message");
        }
    }

    @Override public void onClosing(WebSocket webSocket, int code, String reason) {
        fail("LocalAI closed the realtime session");
    }

    @Override public void onFailure(WebSocket webSocket, Throwable failure, Response response) {
        fail(response == null ? "Realtime connection failed: " + failure.getMessage()
                : "LocalAI returned HTTP " + response.code());
    }

    private void fail(String message) {
        if (stopped) return;
        error = message;
        stopped = true;
        ready.countDown();
    }
}
