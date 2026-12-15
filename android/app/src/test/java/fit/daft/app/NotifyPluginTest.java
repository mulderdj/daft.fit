package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

public class NotifyPluginTest {
    @Test public void acceptsInAppTargets() {
        assertEquals("circles", NotifyPlugin.sanitizeOpen("circles"));
        assertEquals("settings/notifications", NotifyPlugin.sanitizeOpen(" settings/notifications "));
    }

    @Test public void rejectsOtherTargets() {
        assertNull(NotifyPlugin.sanitizeOpen(null));
        assertNull(NotifyPlugin.sanitizeOpen(""));
        assertNull(NotifyPlugin.sanitizeOpen("https://evil.example"));
        assertNull(NotifyPlugin.sanitizeOpen("a/b/c"));
        assertNull(NotifyPlugin.sanitizeOpen("Circles"));
        assertNull(NotifyPlugin.sanitizeOpen("javascript:alert(1)"));
        StringBuilder big = new StringBuilder();
        for (int i = 0; i < 70; i++) big.append('a');
        assertNull(NotifyPlugin.sanitizeOpen(big.toString()));
    }

    @Test public void oneChannelPerKnownKind() {
        assertEquals("daft.circle", NotifyPlugin.channelId("circle"));
        assertEquals("daft.workout", NotifyPlugin.channelId("workout"));
        assertEquals("daft.challenge", NotifyPlugin.channelId("challenge"));
        assertEquals("daft.sync", NotifyPlugin.channelId("sync"));
        assertNull(NotifyPlugin.channelId("ads"));
        assertNull(NotifyPlugin.channelId(null));
    }

    @Test public void sameTagSameId() {
        int a = NotifyPlugin.notificationId("sync", "sync");
        assertEquals(a, NotifyPlugin.notificationId("sync", "sync"));
        assertNotEquals(a, NotifyPlugin.notificationId("circle", "sync"));
        assertTrue(NotifyPlugin.notificationId("circle", "x") >= 0);
    }

    @Test public void clipsText() {
        assertEquals("a b", NotifyPlugin.clip("a\nb", 10));
        assertEquals("", NotifyPlugin.clip(null, 10));
        assertEquals(5, NotifyPlugin.clip("abcdefghij", 5).length());
    }

    @Test public void tapIntentCarriesTarget() {
        assertEquals("plan", MainActivity.notifyOpenOf(NotifyPlugin.ACTION_OPEN, "plan"));
        assertNull(MainActivity.notifyOpenOf("android.intent.action.VIEW", "plan"));
        assertNull(MainActivity.notifyOpenOf(NotifyPlugin.ACTION_OPEN, "../x"));
    }
}
