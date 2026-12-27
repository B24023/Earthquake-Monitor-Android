package jp.earthquakemonitor.app;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.regex.Pattern;

final class EarthquakeNewsFeed {
    private static final String JMA = "https://www.data.jma.go.jp";
    private static final String XML_PATH = "/developer/xml/";
    private static final Pattern REPORT = Pattern.compile(
            "[0-9]{14}_[0-9]+_(?:VXSE5[123]|VXSE6[12]|VYSE5[012])_[A-Za-z0-9]+\\.xml");
    private static final int MAX_BYTES = 2 * 1024 * 1024;

    private EarthquakeNewsFeed() {}

    static byte[] read(String filename) throws IOException {
        if ("weather".equals(filename)) return readURL("https://217.142.233.105/api/weather");
        String path;
        switch (filename) {
            case "latest.xml": path = XML_PATH + "feed/eqvol.xml"; break;
            case "history.xml": path = XML_PATH + "feed/eqvol_l.xml"; break;
            case "forecasts.html": path = "/eew/data/nc/fc_hist/index.html"; break;
            default:
                if (!REPORT.matcher(filename).matches()) return null;
                path = XML_PATH + "data/" + filename;
        }
        return readURL(JMA + path);
    }

    static byte[] hazard(String name) throws IOException {
        String path;
        switch (name) {
            case "warnings": path = "warning/data/r8/map.json"; break;
            case "areas": path = "common/const/area.json"; break;
            case "volcano": path = "volcano/data/warning.json"; break;
            default: return null;
        }
        return readURL("https://www.jma.go.jp/bosai/" + path, 12 * 1024 * 1024);
    }

    private static byte[] readURL(String url) throws IOException {
        return readURL(url, MAX_BYTES);
    }

    private static byte[] readURL(String url, int maxBytes) throws IOException {
        HttpURLConnection connection = (HttpURLConnection) new URL(url).openConnection();
        connection.setConnectTimeout(4_000);
        connection.setReadTimeout(6_000);
        connection.setInstanceFollowRedirects(false);
        try {
            int status = connection.getResponseCode();
            if (status == HttpURLConnection.HTTP_NOT_FOUND) return null;
            if (status != HttpURLConnection.HTTP_OK) throw new IOException("JMA returned HTTP " + status);
            try (InputStream input = connection.getInputStream();
                 ByteArrayOutputStream content = new ByteArrayOutputStream()) {
                byte[] buffer = new byte[4096];
                int count;
                while ((count = input.read(buffer)) != -1) {
                    if (content.size() + count > maxBytes) throw new IOException("JMA response exceeds size limit");
                    content.write(buffer, 0, count);
                }
                return content.toByteArray();
            }
        } finally {
            connection.disconnect();
        }
    }
}
