package io.github.officecda.lai;

import android.Manifest;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.media.MediaPlayer;
import android.media.ToneGenerator;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.view.KeyEvent;
import android.widget.Toast;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.util.concurrent.CountDownLatch;

/** Owns the microphone: push-to-talk, realtime conversation, wake word and headset button. */
public class VoiceService extends Service {
    static final String TALK = "talk";
    static final String HANDS_FREE = "handsFree";
    static final String NOTIFICATIONS = "notifications";
    static final String REALTIME = "realtime";

    private enum Kind { WAKE, TALK, NOTIFY }

    private static final class Job {
        final Kind kind;
        volatile boolean cancelled;
        /** False while a wake job is only waiting for the phrase. */
        volatile boolean conversing;
        volatile Recorder recorder;
        volatile Realtime realtime;
        Thread thread;

        Job(Kind kind) {
            this.kind = kind;
        }

        void cancel() {
            cancelled = true;
            Recorder currentRecorder = recorder;
            if (currentRecorder != null) currentRecorder.stop();
            Realtime currentRealtime = realtime;
            if (currentRealtime != null) currentRealtime.stop();
            if (thread != null) thread.interrupt();
        }
    }

    /** Label of the notification's talk button. */
    static volatile String talkLabel = "Talk";
    static volatile boolean handsFree;

    private final Handler handler = new Handler(Looper.getMainLooper());
    private Job job;
    private volatile String lastStatus = "Working…";
    private Thread lastThread;
    private MediaSession session;

    @Override public int onStartCommand(Intent intent, int flags, int startId) {
        int type = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED)
            type |= ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE;
        try {
            startForeground(Notifications.ID, Notifications.build(this, lastStatus), type);
        } catch (RuntimeException e) {
            message("Android blocked background microphone use. Tap Talk again.");
            // Android kills the app if a started foreground service never enters the foreground.
            startForeground(Notifications.ID, Notifications.build(this, "Ready"),
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            stopForeground(STOP_FOREGROUND_DETACH);
            stopSelf();
            return START_NOT_STICKY;
        }
        String action = intent == null ? null : intent.getAction();
        if (TALK.equals(action)) {
            talk();
        } else if (HANDS_FREE.equals(action)) {
            setHandsFree(!handsFree);
        } else if (NOTIFICATIONS.equals(action)) {
            sendNotifications();
        } else {
            idle("Ready");
        }
        return START_NOT_STICKY;
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(SettingsActivity.PREFS, Context.MODE_PRIVATE);
    }

    /** Talk button and headset button: start, send the recording, or stop. */
    private void talk() {
        if (job == null || job.kind == Kind.WAKE && !job.conversing) {
            start(Kind.TALK, this::converse);
        } else if (job.recorder != null) {
            job.recorder.stop();
        } else {
            // Do not wait for a pending request before showing that the job stopped.
            job.cancel();
            job = null;
            idle("Stopped");
        }
    }

    private interface Work {
        void run(Job job) throws Exception;
    }

    private void start(Kind kind, Work work) {
        if (job != null) job.cancel();
        Thread previous = lastThread;
        Job next = new Job(kind);
        next.thread = new Thread(() -> {
            String result = "Ready";
            boolean failed = false;
            try {
                // Lets the previous job free the microphone; a pending HTTP request is not waited for.
                if (previous != null) previous.join(3000);
                if (!next.cancelled) work.run(next);
            } catch (InterruptedException e) {
                // Cancelled.
            } catch (Exception | LinkageError e) {
                if (!next.cancelled) {
                    result = e.getMessage() == null ? "Voice request failed" : e.getMessage();
                    failed = true;
                }
            }
            String status = result;
            boolean error = failed;
            handler.post(() -> {
                if (job != next) return;
                job = null;
                if (error) {
                    message(status);
                    // Do not restart a failing wake word listener in a loop.
                    if (next.kind == Kind.WAKE) handsFree = false;
                }
                idle(status);
            });
        });
        job = next;
        lastThread = next.thread;
        next.thread.start();
    }

    private String wakePhrase() {
        return WakeWord.normalize(prefs().getString("wakePhrase", ""));
    }

    private void idle(String status) {
        talkLabel = "Talk";
        if (job != null) return;
        if (handsFree) {
            if (!wakePhrase().isEmpty() && WakeWord.installed(this)) {
                start(Kind.WAKE, this::wake);
            } else {
                status("Hands-free: headset button");
            }
            return;
        }
        stopForeground(STOP_FOREGROUND_DETACH);
        Notifications.show(this, status);
        stopSelf();
    }

    private void setHandsFree(boolean enabled) {
        handsFree = enabled;
        if (enabled) {
            openMediaSession();
            if (!wakePhrase().isEmpty() && !WakeWord.installed(this))
                message("Download the wake word model in LAI settings");
        } else {
            closeMediaSession();
            if (job != null && job.kind == Kind.WAKE) {
                job.cancel();
                job = null;
            }
        }
        if (job == null) idle("Ready");
        else status("Hands-free " + (enabled ? "on" : "off"));
    }

    private void wake(Job current) throws Exception {
        String phrase = wakePhrase();
        String choice = prefs().getString("mic", AudioRoute.AUTO);
        while (!current.cancelled) {
            label("Talk", "Say \"" + phrase + "\"");
            try (AudioRoute route = AudioRoute.open(this, choice, false)) {
                if (!WakeWord.await(this, route, phrase, () -> current.cancelled)) return;
            }
            current.conversing = true;
            try {
                converse(current);
            } catch (InterruptedException e) {
                throw e;
            } catch (Exception e) {
                // Silence or a server error must not turn hands-free off.
                if (!current.cancelled) {
                    String problem = e.getMessage() == null ? "Voice request failed" : e.getMessage();
                    handler.post(() -> message(problem));
                }
            } finally {
                current.conversing = false;
            }
        }
    }

    private void converse(Job current) throws Exception {
        if (realtimeMode()) realtime(current, null);
        else single(current);
    }

    private boolean realtimeMode() {
        return REALTIME.equals(prefs().getString("voiceMode", ""));
    }

    private void realtime(Job current, String firstMessage) throws Exception {
        label("Stop", "Connecting…");
        String choice = prefs().getString("mic", AudioRoute.AUTO);
        try (AudioRoute route = AudioRoute.open(this, choice, true)) {
            Realtime conversation = new Realtime();
            current.realtime = conversation;
            if (current.cancelled) return;
            conversation.run(this, route, firstMessage, () -> {
                beep();
                status(route.headset ? "Conversation (headset)…" : "Conversation (phone microphone)…");
            }, problem -> status("LocalAI: " + problem));
        } finally {
            current.realtime = null;
            talkLabel = "Talk";
        }
    }

    private void single(Job current) throws Exception {
        label("Stop", "Connecting…");
        LocalAi client = new LocalAi(this);
        byte[] wav;
        try (AudioRoute route = AudioRoute.open(this, prefs().getString("mic", AudioRoute.AUTO), false)) {
            Recorder recorder = new Recorder();
            current.recorder = recorder;
            if (current.cancelled) return;
            label("Send", route.headset ? "Listening (headset)…" : "Listening (phone microphone)…");
            beep();
            wav = recorder.record(route.input);
        } finally {
            current.recorder = null;
        }
        if (current.cancelled) return;
        label("Stop", "Waiting for LocalAI…");
        String text = client.transcribe(wav);
        if (text.isEmpty()) throw new IllegalStateException("No speech recognized");
        answer(current, client, text);
    }

    private void answer(Job current, LocalAi client, String text) throws Exception {
        if (current.cancelled) return;
        Session.Request request = Session.prepare(text);
        String answer = client.chat(request);
        if (current.cancelled) return;
        Session.commit(request, answer);
        byte[] speech = client.speech(answer);
        if (current.cancelled) return;
        label("Stop", answer);
        play(speech);
    }

    private void sendNotifications() {
        if (job != null && job.realtime != null) {
            Job current = job;
            new Thread(() -> {
                try {
                    Realtime conversation = current.realtime;
                    if (conversation != null) conversation.say(NotificationReader.read(this));
                } catch (Exception e) {
                    handler.post(() -> message(e.getMessage()));
                }
            }).start();
            return;
        }
        start(Kind.NOTIFY, current -> {
            label("Stop", "Reading notifications…");
            String text = NotificationReader.read(this);
            if (realtimeMode()) {
                // Stays open for follow-up questions.
                realtime(current, text);
            } else {
                LocalAi client = new LocalAi(this);
                label("Stop", "Waiting for LocalAI…");
                answer(current, client, text);
            }
        });
    }

    private void play(byte[] speech) throws Exception {
        File file = File.createTempFile("answer", ".wav", getCacheDir());
        MediaPlayer player = new MediaPlayer();
        try {
            try (OutputStream out = new FileOutputStream(file)) {
                out.write(speech);
            }
            // Media usage sends playback to the headset's high-quality (A2DP) output.
            player.setAudioAttributes(new AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build());
            player.setDataSource(file.getPath());
            CountDownLatch finished = new CountDownLatch(1);
            boolean[] failed = new boolean[1];
            player.setOnCompletionListener(p -> finished.countDown());
            player.setOnErrorListener((p, what, extra) -> {
                failed[0] = true;
                finished.countDown();
                return true;
            });
            player.prepare();
            player.start();
            finished.await();
            if (failed[0]) throw new IllegalStateException("Could not play the response");
        } finally {
            player.release();
            file.delete();
        }
    }

    private void beep() {
        ToneGenerator tone = new ToneGenerator(AudioManager.STREAM_VOICE_CALL, 70);
        try {
            tone.startTone(ToneGenerator.TONE_PROP_BEEP, 150);
            Thread.sleep(200);
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
        } finally {
            tone.release();
        }
    }

    private void openMediaSession() {
        if (session != null) return;
        session = new MediaSession(this, "LAI");
        session.setCallback(new MediaSession.Callback() {
            @Override public boolean onMediaButtonEvent(Intent intent) {
                KeyEvent event = intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT);
                if (event == null) return false;
                int code = event.getKeyCode();
                if (code != KeyEvent.KEYCODE_HEADSETHOOK && code != KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE
                        && code != KeyEvent.KEYCODE_MEDIA_PLAY && code != KeyEvent.KEYCODE_MEDIA_PAUSE) {
                    return false;
                }
                if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) talk();
                return true;
            }
        }, handler);
        session.setPlaybackState(new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE)
                .setState(PlaybackState.STATE_PLAYING, 0, 1f).build());
        session.setActive(true);
        claimMediaButtons();
    }

    /** Android sends media buttons to the app that played audio last, so play a little silence. */
    private void claimMediaButtons() {
        byte[] silence = new byte[3200];
        AudioTrack track = new AudioTrack.Builder()
                .setAudioFormat(new AudioFormat.Builder().setSampleRate(16000)
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STATIC)
                .setBufferSizeInBytes(silence.length)
                .build();
        track.write(silence, 0, silence.length);
        track.play();
        handler.postDelayed(track::release, 500);
    }

    private void closeMediaSession() {
        if (session == null) return;
        session.release();
        session = null;
    }

    private void label(String button, String status) {
        talkLabel = button;
        status(status);
    }

    private void status(String status) {
        lastStatus = status;
        Notifications.show(this, status);
    }

    private void message(String text) {
        Toast.makeText(this, text, Toast.LENGTH_LONG).show();
    }

    @Override public void onDestroy() {
        if (job != null) job.cancel();
        job = null;
        handsFree = false;
        talkLabel = "Talk";
        closeMediaSession();
        super.onDestroy();
    }

    @Override public IBinder onBind(Intent intent) { return null; }
}
