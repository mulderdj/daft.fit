package fit.daft.app;

import static org.junit.Assert.assertEquals;

import android.content.pm.ServiceInfo;
import org.junit.Test;

public class RideServiceTest {

    @Test
    public void elapsedIsMinutesThenHours() {
        assertEquals("0:00", RideService.formatElapsed(0));
        assertEquals("0:00", RideService.formatElapsed(-5));
        assertEquals("1:05", RideService.formatElapsed(65));
        assertEquals("59:59", RideService.formatElapsed(3599));
        assertEquals("1:00:00", RideService.formatElapsed(3600));
        assertEquals("2:03:04", RideService.formatElapsed(2 * 3600 + 3 * 60 + 4));
    }

    @Test
    public void textHasTimePowerAndHeartRate() {
        assertEquals("12:34 · 250 W · 142 bpm", RideService.notificationText(754, 250, 142, false, "Paused"));
        assertEquals("12:34 · 0 W · 142 bpm", RideService.notificationText(754, 0, 142, false, "Paused"));
    }

    @Test
    public void missingValuesAreLeftOut() {
        assertEquals("12:34", RideService.notificationText(754, -1, -1, false, "Paused"));
        assertEquals("12:34 · 142 bpm", RideService.notificationText(754, -1, 142, false, "Paused"));
        assertEquals("12:34 · 180 W", RideService.notificationText(754, 180, 0, false, "Paused"));
    }

    @Test
    public void pausedSaysSoFirst() {
        assertEquals("Paused · 12:34 · 250 W", RideService.notificationText(754, 250, -1, true, "Paused"));
        assertEquals("12:34", RideService.notificationText(754, -1, -1, true, null));
    }

    @Test
    public void typesFollowTheGrantedPermissions() {
        int device = ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE;
        int location = ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION;
        assertEquals(0, RideService.foregroundTypes(28, true, true));
        assertEquals(device, RideService.foregroundTypes(33, false, false));
        assertEquals(device | location, RideService.foregroundTypes(33, false, true));
        assertEquals(0, RideService.foregroundTypes(34, false, false));
        assertEquals(device, RideService.foregroundTypes(34, true, false));
        assertEquals(location, RideService.foregroundTypes(34, false, true));
        assertEquals(device | location, RideService.foregroundTypes(36, true, true));
    }
}
