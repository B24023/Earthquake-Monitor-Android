package jp.earthquakemonitor.app;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.IOException;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class QuakeFeed {
    private static final String JMA_FEED = "https://www.jma.go.jp/bosai/quake/data/";
    private static final String TSUNAMI_FEED = "https://www.jma.go.jp/bosai/tsunami/data/";
    private static final Pattern TSUNAMI_REPORT = Pattern.compile("[0-9]{14}_[0-9]{14}_VTSE41_[0-9]+\\.json");
    private static final int EVENT_LIMIT = 24;
    private static final Set<String> INTENSITIES = new HashSet<>(Arrays.asList(
            "1", "2", "3", "4", "5-", "5+", "6-", "6+", "7"));
    private static final Set<String> REPORT_TITLES = new HashSet<>(Arrays.asList(
            "震度速報", "震源・震度情報", "震源・震度に関する情報", "各地の震度に関する情報"));
    private static final Pattern EVENT_ID = Pattern.compile("[0-9]{14}");
    private static final Pattern REPORT_NAME = Pattern.compile("[0-9]{14}_[0-9]{14}_[A-Za-z0-9]+_[0-9]+\\.json");
    private static final Pattern COORDINATE = Pattern.compile("([+-]\\d+(?:\\.\\d+)?)([+-]\\d+(?:\\.\\d+)?)([+-]\\d+)?/");

    private Map<String, JSONObject> events = new LinkedHashMap<>();
    private final Map<String, JSONObject> details = new HashMap<>();
    private JSONArray advisories = new JSONArray();
    private String checkedAt;
    private boolean stale;

    synchronized JSONObject catalog() throws IOException, JSONException {
        refreshCatalog();
        return new JSONObject()
                .put("events", new JSONArray(events.values()))
                .put("advisories", advisories)
                .put("checkedAt", checkedAt)
                .put("stale", stale);
    }

    JSONObject detail(String eventId) throws IOException, JSONException {
        if (!EVENT_ID.matcher(eventId).matches()) {
            return null;
        }

        JSONObject event;
        String revision;
        synchronized (this) {
            event = events.get(eventId);
            if (event == null) {
                return null;
            }
            revision = event.getString("revision");
            JSONObject cached = details.get(revision);
            if (cached != null) {
                return cached;
            }
        }

        JSONObject result = observations(new JSONObject(read(revision)), eventId).put("event", event);
        synchronized (this) {
            JSONObject current = events.get(eventId);
            if (current != null && revision.equals(current.getString("revision"))) {
                details.put(revision, result);
            }
        }
        return result;
    }

    JSONObject advisoryFollowup(String revision) throws IOException, JSONException {
        if (!AdvisoryReports.isFollowupFile(revision)) return null;
        synchronized (this) {
            if (!AdvisoryReports.hasFollowup(advisories, revision)) return null;
            JSONObject cached = details.get(revision);
            if (cached != null) return cached;
        }
        JSONObject result = AdvisoryReports.followupHeadline(new JSONObject(read(revision)));
        synchronized (this) {
            if (AdvisoryReports.hasFollowup(advisories, revision)) details.put(revision, result);
        }
        return result;
    }

    static String tsunami(String filename) throws IOException {
        if (!"list.json".equals(filename) && !"clearweb.json".equals(filename)
                && !TSUNAMI_REPORT.matcher(filename).matches()) return null;
        return read(TSUNAMI_FEED, filename, true);
    }

    private void refreshCatalog() throws IOException, JSONException {
        try {
            JSONArray rows = new JSONArray(read("list.json"));
            Map<String, JSONObject> nextEvents = catalogEntries(rows);
            JSONArray nextAdvisories = AdvisoryReports.entries(rows);
            Set<String> revisions = new HashSet<>();
            for (JSONObject event : nextEvents.values()) {
                revisions.add(event.getString("revision"));
            }
            for (int index = 0; index < nextAdvisories.length(); index++) {
                JSONObject advisory = nextAdvisories.getJSONObject(index);
                if (advisory.has("followupRevision")) revisions.add(advisory.getString("followupRevision"));
            }
            events = nextEvents;
            advisories = nextAdvisories;
            details.keySet().retainAll(revisions);
            checkedAt = Instant.now().toString();
            stale = false;
        } catch (IOException | JSONException error) {
            stale = true;
            Log.w("QuakeMonitor", "Unable to refresh the JMA catalog", error);
        }
        if (checkedAt == null) {
            throw new IOException("No JMA catalog is available");
        }
    }

    private static String read(String filename) throws IOException {
        return read(JMA_FEED, filename, "list.json".equals(filename));
    }

    private static String read(String base, String filename, boolean fresh) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(base + filename).openConnection();
        connection.setConnectTimeout(4_000);
        connection.setReadTimeout(6_000);
        connection.setInstanceFollowRedirects(false);
        connection.setUseCaches(false);
        if (fresh) {
            connection.setRequestProperty("Cache-Control", "no-cache");
        }
        try {
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("JMA returned HTTP " + status);
            }
            try (InputStreamReader reader = new InputStreamReader(connection.getInputStream(), StandardCharsets.UTF_8)) {
                StringBuilder body = new StringBuilder();
                char[] buffer = new char[4096];
                int count;
                while ((count = reader.read(buffer)) != -1) {
                    body.append(buffer, 0, count);
                }
                return body.toString();
            }
        } finally {
            connection.disconnect();
        }
    }

    static Map<String, JSONObject> catalogEntries(JSONArray rows) throws JSONException {
        List<JSONObject> reports = new ArrayList<>(rows.length());
        for (int index = 0; index < rows.length(); index++) {
            reports.add(rows.getJSONObject(index));
        }
        reports.sort(Comparator.comparing((JSONObject report) -> text(report, "rdt")).reversed());

        Map<String, JSONObject> byId = new LinkedHashMap<>();
        for (JSONObject report : reports) {
            String id = text(report, "eid");
            String title = text(report, "ttl");
            if (!EVENT_ID.matcher(id).matches() || !REPORT_TITLES.contains(title) || byId.containsKey(id)) {
                continue;
            }
            if ("取消".equals(text(report, "ift"))) {
                byId.put(id, null);
                continue;
            }
            String revision = text(report, "json");
            String intensity = text(report, "maxi");
            String reportedAt = text(report, "rdt");
            if (!REPORT_NAME.matcher(revision).matches() || !INTENSITIES.contains(intensity) || reportedAt.isEmpty()) {
                continue;
            }

            JSONObject event = new JSONObject()
                    .put("id", id)
                    .put("name", orElse(text(report, "anm"), "震源情報の発表待ち"))
                    .put("occurredAt", nullableText(report, "at"))
                    .put("reportedAt", reportedAt)
                    .put("magnitude", nullableText(report, "mag"))
                    .put("maximum", intensity)
                    .put("kind", title)
                    .put("revision", revision);
            addCoordinates(event, text(report, "cod"));
            byId.put(id, event);
        }

        List<JSONObject> sorted = new ArrayList<>();
        for (JSONObject event : byId.values()) {
            if (event != null) {
                sorted.add(event);
            }
        }
        sorted.sort(Comparator.comparing((JSONObject event) ->
                orElse(text(event, "occurredAt"), text(event, "reportedAt"))).reversed());
        Map<String, JSONObject> result = new LinkedHashMap<>();
        for (int index = 0; index < Math.min(sorted.size(), EVENT_LIMIT); index++) {
            JSONObject event = sorted.get(index);
            result.put(event.getString("id"), event);
        }
        return result;
    }

    private static void addCoordinates(JSONObject event, String coordinate) throws JSONException {
        Matcher match = COORDINATE.matcher(coordinate);
        if (!match.matches()) {
            event.put("epicenter", JSONObject.NULL).put("depth", JSONObject.NULL);
            return;
        }
        JSONObject epicenter = new JSONObject()
                .put("lat", Double.parseDouble(match.group(1)))
                .put("lon", Double.parseDouble(match.group(2)));
        String depth = match.group(3);
        event.put("epicenter", epicenter)
                .put("depth", depth == null ? JSONObject.NULL : -Double.parseDouble(depth) / 1000);
    }

    static JSONObject observations(JSONObject report, String eventId) throws JSONException {
        JSONObject head = report.getJSONObject("Head");
        if (!eventId.equals(head.getString("EventID")) || "取消".equals(text(head, "InfoType"))) {
            throw new JSONException("The JMA report does not match the selected earthquake");
        }

        JSONObject observation = report.getJSONObject("Body").getJSONObject("Intensity").getJSONObject("Observation");
        Map<String, JSONObject> stations = new LinkedHashMap<>();
        JSONArray areas = new JSONArray();
        for (JSONObject prefecture : objects(observation, "Pref")) {
            for (JSONObject area : objects(prefecture, "Area")) {
                areas.put(new JSONObject()
                        .put("name", area.getString("Name"))
                        .put("intensity", nullableText(area, "MaxInt")));
                for (JSONObject city : objects(area, "City")) {
                    for (JSONObject station : objects(city, "IntensityStation")) {
                        String code = station.getString("Code");
                        stations.put(code, stationDetails(station, code));
                    }
                }
            }
        }
        return new JSONObject()
                .put("stations", new JSONArray(stations.values()))
                .put("areas", areas);
    }

    private static JSONObject stationDetails(JSONObject station, String code) throws JSONException {
        JSONObject point = station.optJSONObject("latlon");
        Object lat = point == null ? null : point.opt("lat");
        Object lon = point == null ? null : point.opt("lon");
        boolean hasCoordinates = validCoordinate(lat, 90) && validCoordinate(lon, 180);
        String intensity = text(station, "Int");
        return new JSONObject()
                .put("id", code)
                .put("name", station.getString("Name"))
                .put("intensity", INTENSITIES.contains(intensity) ? intensity : JSONObject.NULL)
                .put("lat", hasCoordinates ? lat : JSONObject.NULL)
                .put("lon", hasCoordinates ? lon : JSONObject.NULL);
    }

    private static boolean validCoordinate(Object value, int max) {
        return value instanceof Number && Math.abs(((Number) value).doubleValue()) <= max;
    }

    private static List<JSONObject> objects(JSONObject parent, String key) throws JSONException {
        List<JSONObject> result = new ArrayList<>();
        if (parent.has(key)) {
            JSONArray rows = parent.getJSONArray(key);
            for (int index = 0; index < rows.length(); index++) {
                result.add(rows.getJSONObject(index));
            }
        }
        return result;
    }

    private static String text(JSONObject object, String key) {
        Object value = object.opt(key);
        return value instanceof String ? (String) value : "";
    }

    private static String orElse(String value, String fallback) {
        return value.isEmpty() ? fallback : value;
    }

    private static Object nullableText(JSONObject object, String key) {
        String value = text(object, key);
        return value.isEmpty() ? JSONObject.NULL : value;
    }
}
