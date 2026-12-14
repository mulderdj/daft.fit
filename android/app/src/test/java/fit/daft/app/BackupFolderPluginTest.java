package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.Test;

import java.io.IOException;
import java.io.OutputStream;
import java.util.concurrent.atomic.AtomicInteger;

public class BackupFolderPluginTest {

    @Test
    public void validatesBackupFilenamesStrictly() {
        assertTrue(BackupFolderPlugin.isValidBackupName("daft-rider-0123abcd-2026-12-14-010203.daftbackup"));
        assertTrue(BackupFolderPlugin.isValidBackupName("daft-jane-doe-deadbeef-2026-01-02-235959-before-restore.daftbackup"));

        assertFalse(BackupFolderPlugin.isValidBackupName(null));
        assertFalse(BackupFolderPlugin.isValidBackupName(""));
        assertFalse(BackupFolderPlugin.isValidBackupName("../daft-rider-0123abcd-2026-12-14-010203.daftbackup"));
        assertFalse(BackupFolderPlugin.isValidBackupName("daft-rider-0123abcd-2026-12-14-010203.daftbackup.part"));
        assertFalse(BackupFolderPlugin.isValidBackupName("daft-rider-INVALID!-2026-12-14-010203.daftbackup"));
        assertFalse(BackupFolderPlugin.isValidBackupName("daft-rider-0123abc-2026-12-14-010203.daftbackup"));
    }

    @Test
    public void validatesChunkSizesWithinOneMebibyte() {
        assertTrue(BackupFolderPlugin.isValidChunkSize(0));
        assertTrue(BackupFolderPlugin.isValidChunkSize(BackupFolderPlugin.MAX_CHUNK));
        assertFalse(BackupFolderPlugin.isValidChunkSize(-1));
        assertFalse(BackupFolderPlugin.isValidChunkSize(BackupFolderPlugin.MAX_CHUNK + 1));
    }

    @Test
    public void extractsHumanReadableTreeLabels() {
        assertNull(BackupFolderPlugin.extractLabel(null));
        assertEquals("Backups/DAFT", BackupFolderPlugin.extractLabel("primary:Backups/DAFT"));
        assertEquals("primary:", BackupFolderPlugin.extractLabel("primary:"));
        assertEquals("folder-id", BackupFolderPlugin.extractLabel("folder-id"));
    }

    @Test
    public void handleOnDestroyClosesEveryOpenStreamAndDeletesParts() {
        BackupFolderPlugin plugin = new BackupFolderPlugin();
        AtomicInteger closed = new AtomicInteger();
        AtomicInteger deleted = new AtomicInteger();

        OutputStream failingClose = new OutputStream() {
            @Override public void write(int b) {}
            @Override public void close() throws IOException {
                closed.incrementAndGet();
                throw new IOException("simulated close failure");
            }
        };
        OutputStream healthyClose = new OutputStream() {
            @Override public void write(int b) {}
            @Override public void close() {
                closed.incrementAndGet();
            }
        };

        plugin.trackOpenForTest("id-1", "a.daftbackup", failingClose, () -> {
            deleted.incrementAndGet();
            throw new RuntimeException("simulated delete failure");
        });
        plugin.trackOpenForTest("id-2", "b.daftbackup", healthyClose, deleted::incrementAndGet);
        assertEquals(2, plugin.openCountForTest());

        plugin.handleOnDestroy();

        assertEquals(0, plugin.openCountForTest());
        assertEquals(2, closed.get());
        assertEquals(2, deleted.get());
    }
}
