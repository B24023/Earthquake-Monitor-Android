package jp.earthquakemonitor.app;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

final class ReleaseUpdate {
    static final String REPOSITORY = "B24023/Earthquake-Monitor-Android";
    private static final String APK_NAME = "earthquake-monitor.apk";
    private static final Pattern VERSION = Pattern.compile("v?([0-9]{1,9})\\.([0-9]{1,9})\\.([0-9]{1,9})");

    final String tag;
    final String downloadUrl;

    private ReleaseUpdate(String tag) {
        this.tag = tag;
        downloadUrl = "https://github.com/" + REPOSITORY + "/releases/download/" + tag + "/" + APK_NAME;
    }

    static ReleaseUpdate forTag(String tag, String installedVersion) {
        return forTag(tag, installedVersion, false);
    }

    static ReleaseUpdate forTag(String tag, String installedVersion, boolean allowSameVersion) {
        if (tag == null || installedVersion == null) return null;
        Matcher available = VERSION.matcher(tag);
        Matcher installed = VERSION.matcher(installedVersion);
        if (!available.matches() || !installed.matches()) return null;
        for (int part = 1; part <= 3; part++) {
            int order = Integer.compare(Integer.parseInt(available.group(part)), Integer.parseInt(installed.group(part)));
            if (order != 0) return order > 0 ? new ReleaseUpdate(tag) : null;
        }
        return allowSameVersion ? new ReleaseUpdate(tag) : null;
    }

    static ReleaseUpdate fromRelease(JSONObject release, String installedVersion) {
        if (release.optBoolean("draft") || release.optBoolean("prerelease")) return null;
        ReleaseUpdate update = forTag(release.optString("tag_name"), installedVersion);
        JSONArray assets = release.optJSONArray("assets");
        if (update == null || assets == null) return null;
        for (int index = 0; index < assets.length(); index++) {
            JSONObject asset = assets.optJSONObject(index);
            if (asset != null && APK_NAME.equals(asset.optString("name"))
                    && "uploaded".equals(asset.optString("state")) && asset.optLong("size") > 0
                    && update.downloadUrl.equals(asset.optString("browser_download_url"))) {
                return update;
            }
        }
        return null;
    }
}
