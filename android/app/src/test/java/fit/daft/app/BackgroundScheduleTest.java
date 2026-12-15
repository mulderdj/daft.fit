package fit.daft.app;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Collections;
import java.util.HashSet;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public class BackgroundScheduleTest {
    private static final ZoneId AMS = ZoneId.of("Europe/Amsterdam");
    private static final long MIN = 60_000L;

    private static long at(int y, int mo, int d, int h, int mi) {
        return ZonedDateTime.of(y, mo, d, h, mi, 0, 0, AMS).toInstant().toEpochMilli();
    }

    @Test public void intervalIsOneOfTheChoices() {
        assertEquals(1, BackgroundSchedule.everyHours(1));
        assertEquals(12, BackgroundSchedule.everyHours(12));
        assertEquals(3, BackgroundSchedule.everyHours(0));
        assertEquals(3, BackgroundSchedule.everyHours(5));
        assertEquals(3, BackgroundSchedule.everyHours(-6));
    }

    @Test public void reminderTimeParsesOrFallsBack() {
        assertEquals(LocalTime.of(6, 5), BackgroundSchedule.reminderTime("6:05"));
        assertEquals(LocalTime.of(23, 59), BackgroundSchedule.reminderTime(" 23:59 "));
        assertEquals(LocalTime.of(7, 30), BackgroundSchedule.reminderTime("24:00"));
        assertEquals(LocalTime.of(7, 30), BackgroundSchedule.reminderTime("7:60"));
        assertEquals(LocalTime.of(7, 30), BackgroundSchedule.reminderTime(null));
        assertEquals(LocalTime.of(7, 30), BackgroundSchedule.reminderTime("soon"));
    }

    @Test public void delayIsLaterTodayWhenAhead() {
        long now = at(2026, 12, 15, 6, 0);
        assertEquals(90 * MIN, BackgroundSchedule.delayUntil(now, AMS, "07:30"));
    }

    @Test public void delayIsTomorrowWhenPassedOrNow() {
        assertEquals(24 * 60 * MIN - 30 * MIN, BackgroundSchedule.delayUntil(at(2026, 12, 15, 8, 0), AMS, "07:30"));
        assertEquals(24 * 60 * MIN, BackgroundSchedule.delayUntil(at(2026, 12, 15, 7, 30), AMS, "07:30"));
    }

    @Test public void delayCountsADaylightSavingNightAsItIs() {
        // 29 March 2026: the clocks go from 02:00 to 03:00 in Amsterdam
        long now = at(2026, 3, 28, 22, 0);
        assertEquals((9 * 60 + 30 - 60) * MIN, BackgroundSchedule.delayUntil(now, AMS, "07:30"));
        // 25 October 2026: from 03:00 back to 02:00
        long autumn = at(2026, 10, 24, 22, 0);
        assertEquals((9 * 60 + 30 + 60) * MIN, BackgroundSchedule.delayUntil(autumn, AMS, "07:30"));
    }

    @Test public void reminderPassedFollowsTheClock() {
        assertFalse(BackgroundSchedule.reminderPassed(at(2026, 12, 15, 7, 29), AMS, "07:30"));
        assertTrue(BackgroundSchedule.reminderPassed(at(2026, 12, 15, 7, 30), AMS, "07:30"));
        assertEquals("2026-12-15", BackgroundSchedule.dayOf(at(2026, 12, 15, 23, 59), AMS));
    }

    @Test public void reminderOfPicksTheDayOnce() throws Exception {
        JSONArray list = new JSONArray()
            .put(new JSONObject().put("day", "2026-12-15").put("id", "2026-12-15:e1").put("title", "Today: Sweet spot").put("body", "1:00 h"))
            .put(new JSONObject().put("day", "2026-12-16").put("id", "2026-12-16:e2").put("title", "Today: Easy"));
        JSONObject r = BackgroundSchedule.reminderOf(list, "2026-12-15", Collections.emptySet());
        assertEquals("Today: Sweet spot", r.getString("title"));
        assertNull(BackgroundSchedule.reminderOf(list, "2026-12-17", Collections.emptySet()));
        assertNull(BackgroundSchedule.reminderOf(list, "2026-12-15", new HashSet<>(Collections.singleton("2026-12-15:e1"))));
        assertNull(BackgroundSchedule.reminderOf(null, "2026-12-15", Collections.emptySet()));
        JSONArray untitled = new JSONArray().put(new JSONObject().put("day", "2026-12-15").put("id", "x"));
        assertNull(BackgroundSchedule.reminderOf(untitled, "2026-12-15", Collections.emptySet()));
    }

    @Test public void headlessServesOnlyBundledFiles() {
        assertTrue(HeadlessRunner.isSafePath("background.html"));
        assertTrue(HeadlessRunner.isSafePath("assets/headless-abc123.js"));
        assertFalse(HeadlessRunner.isSafePath("../shared_prefs/x.xml"));
        assertFalse(HeadlessRunner.isSafePath("/etc/hosts"));
        assertFalse(HeadlessRunner.isSafePath(""));
        assertFalse(HeadlessRunner.isSafePath(null));
    }

    @Test public void headlessModuleScriptsAreJavaScript() {
        assertEquals("text/javascript", HeadlessRunner.mimeOf("assets/run-1a2b.js"));
        assertEquals("text/javascript", HeadlessRunner.mimeOf("assets/x.mjs?v=2"));
        assertEquals("text/html", HeadlessRunner.mimeOf("background.html"));
        assertEquals("application/wasm", HeadlessRunner.mimeOf("assets/a.wasm"));
        assertEquals("application/octet-stream", HeadlessRunner.mimeOf("assets/a.bin"));
    }

    @Test public void headlessHttpOnlyToHttpsElsewhere() {
        assertTrue(HeadlessRunner.isAllowedHttpUrl("https://intervals.icu/api/v1/athlete/0"));
        assertFalse(HeadlessRunner.isAllowedHttpUrl("http://intervals.icu/api"));
        assertFalse(HeadlessRunner.isAllowedHttpUrl("https://localhost/background.html"));
        assertFalse(HeadlessRunner.isAllowedHttpUrl("file:///data/data/fit.daft.app"));
        assertFalse(HeadlessRunner.isAllowedHttpUrl("not a url"));
    }
}
