package jp.earthquakemonitor.app;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.time.Instant;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.regex.Pattern;

final class AdvisoryReports {
    private static final String HOKKAIDO = "北海道・三陸沖後発地震注意情報";
    private static final String NANKAI = "南海トラフ地震臨時情報";
    private static final String FOLLOWUP = "南海トラフ地震関連解説情報";
    private static final List<String> STATUSES = Arrays.asList("調査中", "巨大地震注意", "巨大地震警戒", "調査終了");
    private static final List<String> PUBLIC_TYPES = Arrays.asList("発表", "訂正", "取消");
    private static final Pattern FOLLOWUP_FILE = Pattern.compile("[0-9]{14}_[0-9]{14}_VYSE51_[0-9]+\\.json");
    private static final Pattern HOKKAIDO_FILE = Pattern.compile("[0-9]{14}_[0-9]{14}_VYSE60_[0-9]+\\.json");

    private AdvisoryReports() {}

    static JSONArray entries(JSONArray rows) throws JSONException {
        List<JSONObject> reports = new ArrayList<>();
        for (int index = 0; index < rows.length(); index++) {
            JSONObject row = rows.getJSONObject(index);
            String title = row.optString("ttl");
            if ((HOKKAIDO.equals(title) || title.startsWith(NANKAI) || title.startsWith(FOLLOWUP))
                    && PUBLIC_TYPES.contains(row.optString("ift")) && reportTime(row) != null) {
                reports.add(row);
            }
        }
        reports.sort((first, second) -> {
            int time = reportTime(second).compareTo(reportTime(first));
            return time != 0 ? time : second.optString("ctt").compareTo(first.optString("ctt"));
        });

        JSONArray advisories = new JSONArray();
        boolean foundHokkaido = false;
        boolean foundNankai = false;
        for (JSONObject report : reports) {
            String title = report.optString("ttl");
            if (!foundHokkaido && HOKKAIDO.equals(title)) {
                JSONObject advisory = entry("hokkaido", HOKKAIDO, report, "発表あり");
                JSONObject issued = report;
                for (JSONObject row : reports) {
                    if (HOKKAIDO.equals(row.optString("ttl")) && "発表".equals(row.optString("ift"))
                            && row.optString("eid").equals(report.optString("eid"))) {
                        issued = row;
                        break;
                    }
                }
                advisory.put("issuedAt", issued.getString("rdt"));
                String revision = report.optString("json");
                if (!"取消".equals(advisory.getString("status")) && HOKKAIDO_FILE.matcher(revision).matches()) {
                    advisory.put("followupRevision", revision);
                }
                advisories.put(advisory);
                foundHokkaido = true;
            } else if (!foundNankai && title.startsWith(NANKAI)) {
                JSONObject nankai = entry("nankai", NANKAI, report, nankaiStatus(title));
                String status = nankai.getString("status");
                if ("巨大地震注意".equals(status) || "巨大地震警戒".equals(status)) addFollowup(nankai, report, reports);
                advisories.put(nankai);
                foundNankai = true;
            }
        }
        return advisories;
    }

    static boolean isFollowupFile(String revision) {
        return FOLLOWUP_FILE.matcher(revision).matches() || HOKKAIDO_FILE.matcher(revision).matches();
    }

    static boolean hasFollowup(JSONArray advisories, String revision) throws JSONException {
        for (int index = 0; index < advisories.length(); index++) {
            if (revision.equals(advisories.getJSONObject(index).optString("followupRevision"))) return true;
        }
        return false;
    }

    static JSONObject followupHeadline(JSONObject report) throws JSONException {
        JSONObject head = report.getJSONObject("Head");
        if (!"通常".equals(report.getJSONObject("Control").optString("Status"))
                || !(head.optString("Title").startsWith(FOLLOWUP) || HOKKAIDO.equals(head.optString("Title")))
                || "取消".equals(head.optString("InfoType"))) {
            throw new JSONException("Unexpected advisory bulletin");
        }
        return new JSONObject().put("headline", head.getJSONObject("Headline").getString("Text"));
    }

    private static JSONObject entry(String kind, String title, JSONObject report, String status) throws JSONException {
        return new JSONObject()
                .put("kind", kind)
                .put("title", title)
                .put("reportedAt", report.getString("rdt"))
                .put("status", "取消".equals(report.optString("ift")) ? "取消" : status);
    }

    private static String nankaiStatus(String title) {
        String normalized = title.replace('（', '(').replace('）', ')');
        for (String status : STATUSES) {
            if ((NANKAI + "(" + status + ")").equals(normalized)) return status;
        }
        return "発表あり";
    }

    private static void addFollowup(JSONObject target, JSONObject advisory, List<JSONObject> reports)
            throws JSONException {
        Instant issued = reportTime(advisory);
        for (JSONObject report : reports) {
            if (!reportTime(report).isAfter(issued)) break;
            String revision = report.optString("json");
            // VYSE51 is the ad hoc follow-up; VYSE52 is the monthly bulletin.
            if (report.optString("ttl").startsWith(FOLLOWUP) && FOLLOWUP_FILE.matcher(revision).matches()) {
                if (!"取消".equals(report.optString("ift"))) {
                    target.put("followupRevision", revision).put("followupAt", report.getString("rdt"));
                }
                break;
            }
        }
    }

    private static Instant reportTime(JSONObject report) {
        try {
            return OffsetDateTime.parse(report.optString("rdt")).toInstant();
        } catch (DateTimeParseException invalid) {
            return null;
        }
    }
}
