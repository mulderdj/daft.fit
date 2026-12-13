package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class DeepLinkTest {
    @Test public void acceptsKnownHosts() {
        assertEquals("daftfit://circle?x=1", MainActivity.sanitizeDeepLinkUrl("daftfit://circle?x=1"));
        assertEquals("daftfit://pair?a=b", MainActivity.sanitizeDeepLinkUrl("daftfit://pair?a=b"));
    }

    @Test public void rejectsBadInput() {
        assertNull(MainActivity.sanitizeDeepLinkUrl(null));
        assertNull(MainActivity.sanitizeDeepLinkUrl(""));
        assertNull(MainActivity.sanitizeDeepLinkUrl("https://circle?x=1"));
        assertNull(MainActivity.sanitizeDeepLinkUrl("daftfit://evil?x=1"));
        assertNull(MainActivity.sanitizeDeepLinkUrl("daftfit://circle"));
        assertNull(MainActivity.sanitizeDeepLinkUrl("daftfit://circle?a b"));
        assertNull(MainActivity.sanitizeDeepLinkUrl("daftfit://circle?a\nb"));
        StringBuilder big = new StringBuilder("daftfit://circle?");
        for (int i = 0; i < 9000; i++) big.append('a');
        assertNull(MainActivity.sanitizeDeepLinkUrl(big.toString()));
    }
}
