package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;

import org.junit.Rule;
import org.junit.Test;
import org.junit.rules.TemporaryFolder;

import java.io.File;

public class CutoutPluginTest {

    @Rule
    public TemporaryFolder tmp = new TemporaryFolder();

    @Test
    public void nullActivityIsNotUsable() {
        assertFalse(CutoutPlugin.hasUsableActivity(null));
    }

    @Test
    public void sanitizesTraversalControlCharsAndEmptyExportNames() {
        assertEquals("passwd", CutoutPlugin.sanitizeExportName("../../etc/passwd"));
        assertEquals("ride.fit", CutoutPlugin.sanitizeExportName("C:\\temp\\..\\ride.fit"));
        assertEquals("export.bin", CutoutPlugin.sanitizeExportName(null));
        assertEquals("export.bin", CutoutPlugin.sanitizeExportName(""));
        assertEquals("export.bin", CutoutPlugin.sanitizeExportName("."));
        assertEquals("export.bin", CutoutPlugin.sanitizeExportName(".."));
        assertEquals("hidden.fit", CutoutPlugin.sanitizeExportName("...hidden\u0000\n.fit"));
        assertEquals("morning-ride.fit", CutoutPlugin.sanitizeExportName("morning-ride.fit"));
    }

    @Test
    public void prunesExpiredAndExcessExportFilesKeepingNewest() throws Exception {
        File dir = tmp.newFolder("exports");
        File subDir = new File(dir, "keep-subdir");
        assertTrue(subDir.mkdir());

        long now = 1_000_000_000L;
        long maxAge = 60_000L;

        File expired = new File(dir, "expired.fit");
        assertTrue(expired.createNewFile());
        assertTrue(expired.setLastModified(now - maxAge - 1_000L));

        File oldestFresh = new File(dir, "fresh-1.fit");
        assertTrue(oldestFresh.createNewFile());
        assertTrue(oldestFresh.setLastModified(now - 30_000L));

        File midFresh = new File(dir, "fresh-2.fit");
        assertTrue(midFresh.createNewFile());
        assertTrue(midFresh.setLastModified(now - 20_000L));

        File newestFresh = new File(dir, "fresh-3.fit");
        assertTrue(newestFresh.createNewFile());
        assertTrue(newestFresh.setLastModified(now - 10_000L));

        int removed = CutoutPlugin.pruneExportsDir(dir, now, maxAge, 2);

        assertEquals(2, removed);
        assertFalse(expired.exists());
        assertFalse(oldestFresh.exists());
        assertTrue(midFresh.exists());
        assertTrue(newestFresh.exists());
        assertTrue(subDir.exists());
    }
}
