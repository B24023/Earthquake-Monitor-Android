package jp.earthquakemonitor.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.text.Normalizer;
import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class TsunamiBulletins {
    private static final Pattern BULLETIN = Pattern.compile("[0-9]{14}_[0-9]{14}_VTSE41_[0-9]+\\.json");
    private static final Pattern OBSERVATION = Pattern.compile("[0-9]{14}_[0-9]{14}_VTSE5[123]_[0-9]+\\.json");
    private static final Pattern HEIGHT = Pattern.compile("([<>≧≥])?([0-9]+(?:\\.[0-9]+)?)(\\+)?");
    private static final List<String> TYPES = Arrays.asList("発表", "訂正", "取消");
    private static final List<String> NEUTRAL = Arrays.asList("00", "50", "60", "71", "72", "73");
    private static final DateTimeFormatter JAPAN_TIME = DateTimeFormatter.ofPattern("M/d HH:mm 'JST'", Locale.JAPAN)
            .withZone(ZoneId.of("Asia/Tokyo"));

    private TsunamiBulletins() {}

    enum Level {
        ADVISORY("津波注意報", "海から離れて！",
                "海にいる人は今すぐ海から上がり、海岸から離れてください。",
                "注意報が解除されるまで、海に入ったり海岸に近づいたりしないでください。"),
        WARNING("津波警報", "すぐに避難！",
                "海沿いや川沿いにいる人は、今すぐ高台や津波避難ビルへ避難してください。",
                "警報が解除されるまで、安全な場所にとどまってください。"),
        MAJOR("大津波警報", "すぐに避難！",
                "海沿いや川沿いにいる人は、今すぐ高台や津波避難ビルへ避難してください。",
                "警報が解除されるまで、安全な場所にとどまってください。");

        final String label;
        final String headline;
        final String action;
        final String followup;

        Level(String label, String headline, String action, String followup) {
            this.label = label;
            this.headline = headline;
            this.action = action;
            this.followup = followup;
        }
    }

    static final class Alert {
        final Level level;
        final String eventId;
        final Instant issuedAt;
        final String height;
        final String firstWave;

        Alert(Level level, String eventId, Instant issuedAt, String height, String firstWave) {
            this.level = level;
            this.eventId = eventId;
            this.issuedAt = issuedAt;
            this.height = height;
            this.firstWave = firstWave;
        }

        String key(String regionCode) {
            return regionCode + ":" + eventId + ":" + level.name();
        }
    }

    interface Fetch {
        String read(String filename) throws IOException;
    }

    static final class Snapshot {
        final Instant clearedAt;
        final Map<String, Report> reports;
        final Alert alert;

        Snapshot(Instant clearedAt, Map<String, Report> reports) {
            this.clearedAt = clearedAt;
            this.reports = reports;
            alert = reports.values().stream().map(report -> report.alert).filter(value -> value != null)
                    .max(Comparator.comparing((Alert value) -> value.level).thenComparing(value -> value.issuedAt))
                    .orElse(null);
        }
    }

    private static final class Entry {
        final String filename;
        final String eventId;
        final String type;
        final Instant date;

        Entry(JSONObject row) throws JSONException {
            filename = row.getString("json");
            eventId = row.getString("eid");
            type = row.getString("ift");
            date = requiredTime(row.getString("rdt"));
            if (!eventId.matches("[0-9]{14}") || !TYPES.contains(type)) {
                throw new JSONException("Invalid tsunami bulletin metadata");
            }
        }
    }

    private static final class Report {
        final Entry entry;
        final Alert alert;

        Report(Entry entry, Alert alert) {
            this.entry = entry;
            this.alert = alert;
        }
    }

    static Snapshot poll(String region, Snapshot previous, Fetch fetch) throws IOException, JSONException {
        JSONArray list = new JSONArray(fetch.read("list.json"));
        return read(region, previous, list, new JSONObject(fetch.read("clearweb.json")), fetch);
    }

    static Snapshot read(String region, Snapshot previous, JSONArray list, JSONObject clear, Fetch fetch)
            throws IOException, JSONException {
        String boundary = clear.getString("w");
        Instant clearedAt = requiredTime(boundary.length() == 19 ? boundary + "+09:00" : boundary);
        if (previous != null && clearedAt.isBefore(previous.clearedAt)) {
            throw new JSONException("Outdated tsunami clearance");
        }
        List<Entry> entries = new ArrayList<>();
        for (int i = 0; i < list.length(); i++) {
            JSONObject row = list.getJSONObject(i);
            String filename = row.getString("json");
            if (row.getString("ift").contains("_K") || OBSERVATION.matcher(filename).matches()) continue;
            if (!BULLETIN.matcher(filename).matches()) throw new JSONException("Unknown tsunami report");
            Entry entry = new Entry(row);
            if (entry.date.isAfter(clearedAt)) entries.add(entry);
        }
        Comparator<Entry> revision = Comparator.comparing((Entry e) -> e.date).thenComparing(e -> e.filename);
        entries.sort(revision.reversed());
        Map<String, Report> reports = new HashMap<>();
        for (Entry entry : entries) {
            if (reports.containsKey(entry.eventId)) continue;
            Report old = previous == null ? null : previous.reports.get(entry.eventId);
            if (old != null && revision.compare(entry, old.entry) < 0) throw new JSONException("Outdated tsunami bulletin");
            Report report = old != null && old.entry.filename.equals(entry.filename) && old.entry.type.equals(entry.type)
                    && old.entry.date.equals(entry.date) ? old
                    : parse(region, old, entry, new JSONObject(fetch.read(entry.filename)));
            reports.put(entry.eventId, report);
        }
        if (previous != null) {
            for (Report old : previous.reports.values()) {
                if (!old.entry.date.isAfter(clearedAt) || reports.containsKey(old.entry.eventId)) continue;
                if (old.alert != null) throw new JSONException("Issued warning omitted before clearance");
                reports.put(old.entry.eventId, old);
            }
        }
        return new Snapshot(clearedAt, reports);
    }

    private static Report parse(String region, Report old, Entry entry, JSONObject data) throws JSONException {
        JSONObject head = data.getJSONObject("Head");
        if (!"通常".equals(data.getJSONObject("Control").getString("Status"))
                || !entry.eventId.equals(head.getString("EventID"))
                || !entry.type.equals(head.getString("InfoType"))
                || !entry.date.equals(requiredTime(head.getString("ReportDateTime")))) {
            throw new JSONException("Mismatched tsunami bulletin");
        }
        if ("取消".equals(entry.type)) return new Report(entry, null);
        JSONArray areas = data.getJSONObject("Body").getJSONObject("Tsunami").getJSONObject("Forecast").getJSONArray("Item");
        Alert alert = null;
        boolean found = false;
        if (areas.length() == 0) throw new JSONException("Missing tsunami forecast areas");
        for (int i = 0; i < areas.length(); i++) {
            JSONObject area = areas.getJSONObject(i);
            if (!region.equals(area.getJSONObject("Area").getString("Code"))) continue;
            if (found) throw new JSONException("Duplicate tsunami forecast area");
            found = true;
            String code = area.getJSONObject("Category").getJSONObject("Kind").getString("Code");
            switch (code) {
                case "52":
                case "53": alert = alert(entry, area, Level.MAJOR); break;
                case "51": alert = alert(entry, area, Level.WARNING); break;
                case "62": alert = alert(entry, area, Level.ADVISORY); break;
                default:
                    if (!NEUTRAL.contains(code)) throw new JSONException("Unknown tsunami grade");
            }
        }
        if (!found && old != null && old.alert != null) throw new JSONException("Active area omitted from revised bulletin");
        return new Report(entry, alert);
    }

    private static Alert alert(Entry entry, JSONObject area, Level level) {
        JSONObject first = area.optJSONObject("FirstHeight");
        String wave = first == null ? "" : first.optString("Condition").trim();
        if (wave.isEmpty() && first != null) {
            try {
                wave = formatTime(OffsetDateTime.parse(first.optString("ArrivalTime")).toInstant());
            } catch (DateTimeParseException unavailable) {
                // A bulletin may omit the first wave time.
            }
        }
        JSONObject max = area.optJSONObject("MaxHeight");
        String height = max == null ? "" : heightLabel(max.optString("TsunamiHeight"));
        return new Alert(level, entry.eventId, entry.date, height, wave);
    }

    private static String heightLabel(String raw) {
        String text = Normalizer.normalize(raw.trim(), Normalizer.Form.NFKC);
        if ("巨大".equals(text) || "高い".equals(text)) return text;
        Matcher number = HEIGHT.matcher(text);
        if (!number.matches()) return "";
        String bound = number.group(1);
        String suffix = "<".equals(bound) ? "未満" : ">".equals(bound) || number.group(3) != null
                ? "超" : bound == null ? "" : "以上";
        return number.group(2) + " m" + suffix;
    }

    static String formatTime(Instant time) {
        return JAPAN_TIME.format(time);
    }

    private static Instant requiredTime(String time) throws JSONException {
        try {
            return OffsetDateTime.parse(time).toInstant();
        } catch (DateTimeParseException invalid) {
            throw new JSONException("Invalid tsunami bulletin time");
        }
    }
}
