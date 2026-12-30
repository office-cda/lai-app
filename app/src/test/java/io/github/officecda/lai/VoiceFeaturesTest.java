package io.github.officecda.lai;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.json.JSONObject;
import org.junit.Test;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.zip.ZipEntry;
import java.util.zip.ZipOutputStream;

public class VoiceFeaturesTest {
    @Test public void notificationPromptDeduplicatesAndIsBounded() {
        ArrayList<NotificationText.Item> items = new ArrayList<>();
        NotificationText.Item first = new NotificationText.Item("Mail");
        first.add("Alice");
        first.add("Lunch\nat noon?");
        first.add("Alice");
        items.add(first);
        assertTrue(NotificationText.prompt(items).contains("- [Mail] Alice | Lunch at noon?\n"));
        for (int i = 0; i < 100; i++) {
            NotificationText.Item item = new NotificationText.Item("Chat");
            item.add(i + "x".repeat(600));
            items.add(item);
        }
        String prompt = NotificationText.prompt(items);
        assertTrue(prompt.length() < NotificationText.MAX_CHARS + 50);
        assertTrue(prompt.endsWith("(more notifications omitted)\n"));
    }

    @Test public void realtimeEventsAreParsed() throws Exception {
        RealtimeProtocol.Event audio = RealtimeProtocol.parse(
                "{\"type\":\"response.output_audio.delta\",\"response_id\":\"r1\",\"delta\":\"AQI=\"}");
        assertEquals("r1", audio.responseId);
        assertArrayEquals(new byte[]{1, 2}, audio.audio);
        assertEquals("r2", RealtimeProtocol.parse(
                "{\"type\":\"response.created\",\"response\":{\"id\":\"r2\"}}").responseId);
        assertEquals("boom", RealtimeProtocol.parse(
                "{\"type\":\"error\",\"error\":{\"message\":\"boom\"}}").text);
    }

    @Test public void realtimeMessagesCarryOnlyWhatWasRead() throws Exception {
        assertEquals("AQI=", new JSONObject(RealtimeProtocol.appendAudio(new byte[]{1, 2, 3}, 2))
                .getString("audio"));
        JSONObject item = new JSONObject(RealtimeProtocol.userMessage("look", "abc")).getJSONObject("item");
        assertEquals("data:image/jpeg;base64,abc",
                item.getJSONArray("content").getJSONObject(1).getString("image_url"));
    }

    @Test public void wakePhraseMatchesWholeWordsOnly() throws Exception {
        assertTrue(WakeWord.matches("{\"partial\":\"[unk] hey computer\"}", "hey computer"));
        assertTrue(WakeWord.matches("{\"text\":\"computer\"}", WakeWord.normalize(" Computer ")));
        assertFalse(WakeWord.matches("{\"text\":\"computers\"}", "computer"));
        assertFalse(WakeWord.matches("{\"text\":\"\"}", ""));
    }

    @Test public void modelArchiveCannotEscapeItsDirectory() throws Exception {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try (ZipOutputStream zip = new ZipOutputStream(bytes)) {
            zip.putNextEntry(new ZipEntry("../escaped"));
            zip.write(1);
        }
        File target = Files.createTempDirectory("lai").toFile();
        assertThrows(IOException.class,
                () -> WakeWord.unzip(new ByteArrayInputStream(bytes.toByteArray()), target));
        assertFalse(new File(target.getParentFile(), "escaped").exists());
    }
}
