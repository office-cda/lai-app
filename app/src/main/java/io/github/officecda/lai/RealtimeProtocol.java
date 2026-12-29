package io.github.officecda.lai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Base64;

/** Client events and server event parsing for LocalAI's /v1/realtime. */
final class RealtimeProtocol {
    static final class Event {
        final String type;
        final String responseId;
        final String text;
        final byte[] audio;

        private Event(String type, String responseId, String text, byte[] audio) {
            this.type = type;
            this.responseId = responseId;
            this.text = text;
            this.audio = audio;
        }
    }

    static String appendAudio(byte[] pcm, int length) throws JSONException {
        byte[] data = length == pcm.length ? pcm : java.util.Arrays.copyOf(pcm, length);
        return new JSONObject().put("type", "input_audio_buffer.append")
                .put("audio", Base64.getEncoder().encodeToString(data)).toString();
    }

    /** A user message with optional text and optional base64 JPEG. */
    static String userMessage(String text, String jpeg) throws JSONException {
        JSONArray content = new JSONArray();
        if (text != null) content.put(new JSONObject().put("type", "input_text").put("text", text));
        if (jpeg != null) {
            content.put(new JSONObject().put("type", "input_image")
                    .put("image_url", "data:image/jpeg;base64," + jpeg));
        }
        return new JSONObject().put("type", "conversation.item.create")
                .put("item", new JSONObject().put("type", "message").put("role", "user")
                        .put("content", content)).toString();
    }

    static String createResponse() {
        return "{\"type\":\"response.create\"}";
    }

    static Event parse(String message) throws JSONException {
        JSONObject json = new JSONObject(message);
        String type = json.getString("type");
        String responseId = json.optString("response_id");
        String text = "";
        byte[] audio = null;
        switch (type) {
            case "response.output_audio.delta":
                audio = Base64.getDecoder().decode(json.getString("delta"));
                break;
            case "response.output_audio_transcript.done":
            case "conversation.item.input_audio_transcription.completed":
                text = json.optString("transcript").trim();
                break;
            case "response.created":
            case "response.done":
                JSONObject response = json.optJSONObject("response");
                if (response != null) responseId = response.optString("id");
                break;
            case "error":
                JSONObject error = json.optJSONObject("error");
                text = error == null ? "" : error.optString("message");
                break;
            default:
                break;
        }
        return new Event(type, responseId, text, audio);
    }
}
