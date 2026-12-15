package fit.daft.app;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.ZonedDateTime;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.json.JSONArray;
import org.json.JSONObject;

/**
 * The arithmetic of background work (BackgroundWorker, BackgroundPlugin), kept
 * apart so it can be tested on the computer: how often, when the reminder is
 * due next, and which reminder a day has.
 */
final class BackgroundSchedule {

    static final List<Integer> EVERY_H = Arrays.asList(1, 3, 6, 12);
    static final int DEFAULT_EVERY_H = 3;
    static final String DEFAULT_REMINDER_AT = "07:30";
    private static final Pattern TIME = Pattern.compile("^(\\d{1,2}):(\\d{2})$");

    private BackgroundSchedule() {}

    /** The interval in hours: one of 1, 3, 6, 12, else the default. */
    static int everyHours(int h) {
        return EVERY_H.contains(h) ? h : DEFAULT_EVERY_H;
    }

    /** 'HH:MM' (24 h), or the default for anything else. */
    static LocalTime reminderTime(String hhmm) {
        Matcher m = TIME.matcher(hhmm == null ? "" : hhmm.trim());
        if (m.matches()) {
            int h = Integer.parseInt(m.group(1));
            int min = Integer.parseInt(m.group(2));
            if (h <= 23 && min <= 59) return LocalTime.of(h, min);
        }
        return LocalTime.of(7, 30);
    }

    /**
     * Milliseconds from now to the next time the clock shows that time: today
     * when it is still ahead, else tomorrow (a daylight-saving day counted as it is).
     */
    static long delayUntil(long nowMs, ZoneId zone, String hhmm) {
        ZonedDateTime now = Instant.ofEpochMilli(nowMs).atZone(zone);
        ZonedDateTime at = now.toLocalDate().atTime(reminderTime(hhmm)).atZone(zone);
        if (!at.isAfter(now)) at = now.toLocalDate().plusDays(1).atTime(reminderTime(hhmm)).atZone(zone);
        return Math.max(0, at.toInstant().toEpochMilli() - nowMs);
    }

    /** The local day of a time, 'YYYY-MM-DD'. */
    static String dayOf(long nowMs, ZoneId zone) {
        return Instant.ofEpochMilli(nowMs).atZone(zone).toLocalDate().toString();
    }

    /** Whether the reminder time has passed on that day's clock. */
    static boolean reminderPassed(long nowMs, ZoneId zone, String hhmm) {
        ZonedDateTime now = Instant.ofEpochMilli(nowMs).atZone(zone);
        return !now.toLocalTime().isBefore(reminderTime(hhmm));
    }

    /**
     * The reminder of a day from the list the page left ([{day, id, title, body}]),
     * or null: none planned, or told already (that id in {@code told}).
     */
    static JSONObject reminderOf(JSONArray reminders, String day, java.util.Set<String> told) {
        if (reminders == null || day == null) return null;
        for (int i = 0; i < reminders.length(); i++) {
            JSONObject r = reminders.optJSONObject(i);
            if (r == null || !day.equals(r.optString("day"))) continue;
            String id = r.optString("id", "");
            String title = r.optString("title", "");
            if (id.isEmpty() || title.isEmpty() || told.contains(id)) return null;
            return r;
        }
        return null;
    }
}
