package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import org.junit.Test;

public class OpenedFileTest {
    @Test
    public void keepsActivityFileNames() {
        assertEquals("Morning ride.fit", MainActivity.openedFileName("Morning ride.fit", "application/octet-stream"));
        assertEquals("route.GPX", MainActivity.openedFileName("route.GPX", null));
        assertEquals("a.tcx", MainActivity.openedFileName("a.tcx", "text/xml"));
    }

    @Test
    public void namesFromTheType() {
        assertEquals("12345.fit", MainActivity.openedFileName("12345", "application/vnd.ant.fit"));
        assertEquals("activity.fit", MainActivity.openedFileName(null, "application/octet-stream"));
        assertEquals("track.gpx", MainActivity.openedFileName("track", "application/gpx+xml"));
    }

    @Test
    public void refusesOtherFiles() {
        assertNull(MainActivity.openedFileName("photo.jpg", "image/jpeg"));
        assertNull(MainActivity.openedFileName("notes", "text/plain"));
    }

    @Test
    public void noPathsInNames() {
        assertEquals(".._x.fit", MainActivity.openedFileName("../x.fit", null));
    }
}
