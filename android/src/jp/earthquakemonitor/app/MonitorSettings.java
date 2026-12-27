package jp.earthquakemonitor.app;

import android.content.Context;
import android.content.SharedPreferences;
import android.net.Uri;
import android.webkit.WebMessage;
import android.webkit.WebMessagePort;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

/** A settings-only channel bound to the packaged monitor's origin. */
final class MonitorSettings {
    private static final List<String> OPTIONAL_TABS =
            Arrays.asList("weather", "landslide", "snow", "volcano", "wave");
    private final Context app;
    private final SharedPreferences preferences;
    private WebMessagePort port;

    MonitorSettings(Context context) {
        app = context.getApplicationContext();
        preferences = app.getSharedPreferences("monitor_display", Context.MODE_PRIVATE);
    }

    void connect(WebView view, Uri home) {
        if (port != null) return;
        WebMessagePort[] pair = view.createWebMessageChannel();
        port = pair[0];
        port.setWebMessageCallback(new WebMessagePort.WebMessageCallback() {
            @Override public void onMessage(WebMessagePort from, WebMessage message) {
                if (from != port) return;
                String data = message.getData();
                if (data == null || data.length() > 512) return;
                JSONArray response = new JSONArray();
                try {
                    JSONArray request = new JSONArray(data);
                    response.put(request.getInt(0));
                    response.put(handle(request.getString(1), request.get(2)));
                } catch (JSONException | IllegalArgumentException problem) {
                    response.put(JSONObject.NULL);
                }
                from.postMessage(new WebMessage(response.toString()));
            }
        });
        view.postWebMessage(new WebMessage("monitor-settings", new WebMessagePort[]{pair[1]}), home);
    }

    void close() {
        if (port != null) port.close();
        port = null;
    }

    private JSONArray handle(String key, Object value) throws JSONException {
        boolean tabs = "tabs".equals(key);
        if (!tabs && !"regions".equals(key)) throw new IllegalArgumentException("Unknown setting");
        TsunamiAlerts alerts = TsunamiAlerts.get(app);
        if (value == JSONObject.NULL) {
            return tabs ? new JSONArray(preferences.getString("tabs", "[\"weather\"]"))
                    : new JSONArray(alerts.codes());
        }
        if (!(value instanceof JSONArray)) throw new IllegalArgumentException("List required");
        JSONArray items = (JSONArray) value;
        if (items.length() > (tabs ? OPTIONAL_TABS.size() : 3)) throw new IllegalArgumentException("Too many entries");
        List<String> codes = new ArrayList<>();
        for (int i = 0; i < items.length(); i++) {
            Object raw = items.get(i);
            if (!(raw instanceof String)) throw new IllegalArgumentException("String required");
            String code = (String) raw;
            if (codes.contains(code) || (tabs ? !OPTIONAL_TABS.contains(code) : TsunamiRegions.find(app, code) == null)) {
                throw new IllegalArgumentException("Invalid selection");
            }
            codes.add(code);
        }
        if (tabs) preferences.edit().putString("tabs", items.toString()).apply();
        else alerts.setRegions(codes);
        return items;
    }
}
