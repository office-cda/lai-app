package io.github.officecda.lai;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import org.junit.Before;
import org.junit.Test;

public class SessionTest {
    @Before public void reset() {
        Session.clear();
    }

    @Test public void attachmentsAreConsumedAfterSuccessfulRequest() throws Exception {
        Session.setLocation("1, 2");
        Session.setImage("abc");
        Session.Request first = Session.prepare("hello");
        assertEquals(2, first.user.getJSONArray("content").length());
        assertTrue(first.user.toString().contains("Current location: 1, 2"));
        Session.commit(first, "hi");
        assertEquals(1, Session.prepare("again").user.getJSONArray("content").length());
    }

    @Test public void replacementAttachmentIsKept() throws Exception {
        Session.setImage("first");
        Session.Request first = Session.prepare("hello");
        Session.setImage("second");
        Session.commit(first, "hi");
        assertTrue(Session.prepare("again").user.toString().contains("second"));
    }

    @Test public void clearDiscardsRequestInFlight() throws Exception {
        Session.Request stale = Session.prepare("hello");
        Session.clear();
        assertThrows(IllegalStateException.class, () -> Session.withUser(stale));
        Session.commit(stale, "hi");
        assertEquals(1, Session.withUser(Session.prepare("new")).length());
    }

    @Test public void historyIsBounded() throws Exception {
        for (int i = 0; i < 15; i++) Session.commit(Session.prepare("q" + i), "a" + i);
        assertEquals(21, Session.withUser(Session.prepare("next")).length());
    }
}
