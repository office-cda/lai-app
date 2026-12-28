package io.github.officecda.lai;

import android.annotation.SuppressLint;
import android.media.AudioDeviceInfo;
import android.media.AudioFormat;
import android.media.AudioRecord;
import android.media.MediaRecorder;

import java.io.ByteArrayOutputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.charset.StandardCharsets;

/** Records one utterance as a 16 kHz mono WAV. */
final class Recorder {
    private static final int RATE = 16000;
    private static final int CHUNK = RATE / 10 * 2;
    private static final int SPEECH_LEVEL = 700;

    private volatile boolean stopped;

    void stop() {
        stopped = true;
    }

    /**
     * Blocks until {@link #stop()}, 1.8 s of silence after speech, 10 s without speech, or 60 s.
     */
    @SuppressLint("MissingPermission")
    byte[] record(AudioDeviceInfo input) {
        int minimum = AudioRecord.getMinBufferSize(RATE, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT);
        AudioRecord record = new AudioRecord(MediaRecorder.AudioSource.VOICE_COMMUNICATION, RATE,
                AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, Math.max(minimum, CHUNK * 2));
        ByteArrayOutputStream pcm = new ByteArrayOutputStream();
        boolean spoke = false;
        try {
            if (record.getState() != AudioRecord.STATE_INITIALIZED)
                throw new IllegalStateException("Microphone unavailable");
            if (input != null) record.setPreferredDevice(input);
            record.startRecording();
            byte[] buffer = new byte[CHUNK];
            int quiet = 0;
            for (int chunks = 0; !stopped && chunks < 600; chunks++) {
                int count = record.read(buffer, 0, buffer.length);
                if (count <= 0) throw new IllegalStateException("Microphone read failed");
                pcm.write(buffer, 0, count);
                if (level(buffer, count) >= SPEECH_LEVEL) {
                    spoke = true;
                    quiet = 0;
                } else {
                    quiet++;
                }
                if (spoke ? quiet >= 18 : chunks >= 100) break;
            }
        } finally {
            record.release();
        }
        if (!spoke) throw new IllegalStateException("No speech detected");
        return wav(pcm.toByteArray(), RATE);
    }

    static int level(byte[] pcm, int length) {
        ByteBuffer samples = ByteBuffer.wrap(pcm, 0, length).order(ByteOrder.LITTLE_ENDIAN);
        long sum = 0;
        int count = length / 2;
        for (int i = 0; i < count; i++) {
            int sample = samples.getShort();
            sum += (long) sample * sample;
        }
        return count == 0 ? 0 : (int) Math.sqrt((double) sum / count);
    }

    static byte[] wav(byte[] pcm, int rate) {
        ByteBuffer out = ByteBuffer.allocate(44 + pcm.length).order(ByteOrder.LITTLE_ENDIAN);
        out.put("RIFF".getBytes(StandardCharsets.US_ASCII)).putInt(36 + pcm.length)
                .put("WAVEfmt ".getBytes(StandardCharsets.US_ASCII))
                .putInt(16).putShort((short) 1).putShort((short) 1)
                .putInt(rate).putInt(rate * 2).putShort((short) 2).putShort((short) 16)
                .put("data".getBytes(StandardCharsets.US_ASCII)).putInt(pcm.length).put(pcm);
        return out.array();
    }
}
