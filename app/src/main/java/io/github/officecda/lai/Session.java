package io.github.officecda.lai;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.Objects;

final class Session {
    private static JSONArray messages = new JSONArray();
    private static String location;
    private static String image;
    private static long generation;

    static final class Request {
        final JSONObject user;
        final String location;
        final String image;
        final long generation;
        Request(JSONObject user, String location, String image, long generation) {
            this.user = user;
            this.location = location;
            this.image = image;
            this.generation = generation;
        }
    }

    static synchronized void setLocation(String value) { location = value; }
    static synchronized void setImage(String value) { image = value; }

    /** Removes and returns {location, image}, or null when nothing is pending. */
    static synchronized String[] takeAttachments() {
        if (location == null && image == null) return null;
        String[] attached = {location, image};
        location = null;
        image = null;
        return attached;
    }

    /** Adds a finished realtime exchange to the history. */
    static synchronized void record(String user, String answer) throws JSONException {
        append(new JSONObject().put("role", "user")
                .put("content", user == null || user.isEmpty() ? "(spoken message)" : user), answer);
    }

    private static void append(JSONObject user, String answer) throws JSONException {
        messages.put(user);
        messages.put(new JSONObject().put("role", "assistant").put("content", answer));
        while (messages.length() > 20) {
            messages.remove(0);
            messages.remove(0);
        }
    }

    static synchronized void clear() {
        messages = new JSONArray();
        location = null;
        image = null;
        generation++;
    }

    static synchronized Request prepare(String text) throws JSONException {
        JSONArray content = new JSONArray();
        String context = location == null ? text : text + "\n\nCurrent location: " + location;
        content.put(new JSONObject().put("type", "text").put("text", context));
        if (image != null) {
            content.put(new JSONObject().put("type", "image_url").put("image_url",
                    new JSONObject().put("url", "data:image/jpeg;base64," + image)));
        }
        return new Request(new JSONObject().put("role", "user").put("content", content),
                location, image, generation);
    }

    static synchronized JSONArray withUser(Request request) throws JSONException {
        if (request.generation != generation) throw new IllegalStateException("Conversation was cleared");
        JSONArray result = new JSONArray(messages.toString());
        result.put(request.user);
        return result;
    }

    static synchronized void commit(Request request, String answer) throws JSONException {
        if (request.generation != generation) return;
        append(request.user, answer);
        if (Objects.equals(location, request.location)) location = null;
        if (Objects.equals(image, request.image)) image = null;
    }
}
