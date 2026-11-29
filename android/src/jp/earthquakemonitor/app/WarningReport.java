package jp.earthquakemonitor.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeFormatterBuilder;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.time.temporal.ChronoField;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;

final class WarningReport {
    private static final ZoneOffset JST = ZoneOffset.ofHours(9);
    private static final DateTimeFormatter ISSUE_FORMAT = new DateTimeFormatterBuilder()
            .appendPattern("uuuu/MM/dd HH:mm:ss")
            .optionalStart().appendFraction(ChronoField.NANO_OF_SECOND, 3, 3, true).optionalEnd()
            .toFormatter(Locale.ROOT).withResolverStyle(ResolverStyle.STRICT);
    private static final DateTimeFormatter DISPLAY_FORMAT = DateTimeFormatter.ofPattern("M/d HH:mm:ss", Locale.JAPAN)
            .withZone(JST);

    final String eventId;
    final int serial;
    final Instant issuedAt;
    final String areas;
    final boolean cancelled;

    private WarningReport(String eventId, int serial, Instant issuedAt, String areas, boolean cancelled) {
        this.eventId = eventId;
        this.serial = serial;
        this.issuedAt = issuedAt;
        this.areas = areas;
        this.cancelled = cancelled;
    }

    static WarningReport parse(String frame, Instant now) {
        try {
            JSONObject message = new JSONObject(frame);
            if (message.optInt("code") != 556 || message.optBoolean("training") || message.optBoolean("test")
                    || !(message.opt("cancelled") instanceof Boolean)) {
                return null;
            }
            JSONObject issue = message.getJSONObject("issue");
            String eventId = issue.getString("eventId");
            int serial = Integer.parseInt(issue.getString("serial"));
            Instant issuedAt = LocalDateTime.parse(issue.getString("time"), ISSUE_FORMAT).toInstant(JST);
            // Limit notifications to current broadcasts, including a small allowance for clock skew.
            if (!eventId.matches("[0-9]{14}") || serial < 1
                    || issuedAt.isBefore(now.minusSeconds(30)) || issuedAt.isAfter(now.plusSeconds(5))) {
                return null;
            }

            Set<String> areas = new LinkedHashSet<>();
            JSONArray targets = message.optJSONArray("areas");
            if (targets != null) {
                for (int index = 0; index < targets.length(); index++) {
                    JSONObject target = targets.optJSONObject(index);
                    if (target != null && target.opt("name") instanceof String) {
                        String name = target.getString("name").trim();
                        if (!name.isEmpty()) areas.add(name);
                    }
                }
            }
            return new WarningReport(eventId, serial, issuedAt, String.join("・", areas),
                    message.getBoolean("cancelled"));
        } catch (JSONException | NumberFormatException | DateTimeParseException invalid) {
            return null;
        }
    }

    String issueTime() {
        return DISPLAY_FORMAT.format(issuedAt) + " JST";
    }
}
