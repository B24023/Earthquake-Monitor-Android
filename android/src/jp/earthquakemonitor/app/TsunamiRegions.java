package jp.earthquakemonitor.app;

import android.content.Context;
import android.util.Log;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

final class TsunamiRegions {
    static final String LOOKUP = "https://www.jma.go.jp/jma/kishou/know/jishin/joho/tsunami-yohoku.html";
    private static List<Region> regions;

    private TsunamiRegions() {}

    static final class Region {
        final String code;
        final String name;
        final List<String> cities;
        private final String search;

        private Region(JSONObject entry) throws JSONException {
            code = entry.getString("code");
            name = entry.getString("name");
            cities = names(entry.getJSONArray("cities"));
            search = normalize(name + " " + String.join(" ", names(entry.getJSONArray("prefectures")))
                    + " " + String.join(" ", cities));
        }

        boolean matches(String query) {
            for (String term : normalize(query).split("\\s+")) {
                if (!search.contains(term)) return false;
            }
            return true;
        }

        String description(String query) {
            List<String> matched = new ArrayList<>();
            for (String city : cities) {
                if (!query.trim().isEmpty() && normalize(city).contains(normalize(query))) matched.add(city);
            }
            List<String> display = matched.isEmpty() ? cities : matched;
            int count = Math.min(display.size(), 3);
            return String.join("、", display.subList(0, count)) + (display.size() > count ? " など" : "");
        }
    }

    static List<Region> all(Context context) {
        if (regions != null) return regions;
        try (InputStream input = context.getAssets().open("assets/tsunami-regions.json");
             ByteArrayOutputStream bytes = new ByteArrayOutputStream()) {
            byte[] buffer = new byte[4096];
            int length;
            while ((length = input.read(buffer)) != -1) bytes.write(buffer, 0, length);
            JSONArray rows = new JSONArray(new String(bytes.toByteArray(), StandardCharsets.UTF_8));
            List<Region> entries = new ArrayList<>();
            for (int index = 0; index < rows.length(); index++) entries.add(new Region(rows.getJSONObject(index)));
            regions = Collections.unmodifiableList(entries);
            return regions;
        } catch (IOException | JSONException failure) {
            Log.e("QuakeMonitor", "Cannot load JMA tsunami regions", failure);
            return Collections.emptyList();
        }
    }

    static Region find(Context context, String code) {
        for (Region region : all(context)) {
            if (region.code.equals(code)) return region;
        }
        return null;
    }

    private static List<String> names(JSONArray items) throws JSONException {
        List<String> names = new ArrayList<>();
        for (int index = 0; index < items.length(); index++) names.add(items.getString(index));
        return names;
    }

    private static String normalize(String value) {
        return Normalizer.normalize(value, Normalizer.Form.NFKC).trim();
    }
}
