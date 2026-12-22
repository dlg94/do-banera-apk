package pl.dlg94.dobanera;

import android.webkit.CookieManager;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;

/**
 * Wywołania /api/app/... panelu api-allegro. Logowanie = ciasteczko sesji z karty Panel (WebView),
 * zapis wymaga nagłówka X-Csrf z odpowiedzi /api/app/oferty. Wywoływać poza wątkiem UI.
 */
final class Api {

    static final String BASE = "https://" + MainActivity.PANEL_HOST;
    static volatile String csrf;

    private Api() {
    }

    /** Lista ofert zalogowanego użytkownika; przy okazji zapamiętuje token zapisu. */
    static JSONObject offers() {
        JSONObject j = call("GET", "/api/app/oferty", null);
        if (j.optBoolean("ok")) csrf = j.optString("csrf", null);
        return j;
    }

    /** POST JSON; gdy brak tokenu albo jest nieaktualny – pobiera go i ponawia raz. */
    static JSONObject post(String path, String json) {
        if (csrf == null) {
            JSONObject o = offers();
            if (!o.optBoolean("ok")) return o;
        }
        JSONObject j = call("POST", path, json);
        if (j.optInt("_code") == 400 && j.optString("error").contains("token")) {
            JSONObject o = offers();
            if (!o.optBoolean("ok")) return o;
            j = call("POST", path, json);
        }
        return j;
    }

    static JSONObject call(String method, String path, String json) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(BASE + path).openConnection();
            c.setConnectTimeout(15000);
            c.setReadTimeout(40000);
            c.setRequestMethod(method);
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept", "application/json");
            c.setRequestProperty("User-Agent", "DoBanera-Android");
            String ck = CookieManager.getInstance().getCookie(BASE);
            if (ck != null) c.setRequestProperty("Cookie", ck);
            if (csrf != null) c.setRequestProperty("X-Csrf", csrf);
            if (json != null) {
                byte[] body = json.getBytes(StandardCharsets.UTF_8);
                c.setDoOutput(true);
                c.setRequestProperty("Content-Type", "application/json; charset=utf-8");
                c.setFixedLengthStreamingMode(body.length);
                try (OutputStream out = c.getOutputStream()) {
                    out.write(body);
                }
            }
            int code = c.getResponseCode();
            // Serwer może odświeżyć ciasteczko sesji (np. przy nowym tokenie) – przekaż je do WebView,
            // inaczej kolejne zapytanie wyśle stare ciasteczko bez tokenu.
            Map<String, List<String>> hd = c.getHeaderFields();
            for (Map.Entry<String, List<String>> e : hd.entrySet()) {
                if (e.getKey() != null && e.getKey().equalsIgnoreCase("Set-Cookie")) {
                    for (String v : e.getValue()) CookieManager.getInstance().setCookie(BASE, v);
                }
            }
            CookieManager.getInstance().flush();
            InputStream in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            String txt = in == null ? "" : read(in);
            JSONObject j;
            try {
                j = new JSONObject(txt);
            } catch (Exception e) {
                j = new JSONObject();
                j.put("ok", false);
                j.put("error", code >= 300 && code < 400
                        ? "Zaloguj się w karcie Panel."
                        : "Serwer odpowiedział błędem (HTTP " + code + ").");
            }
            j.put("_code", code);
            return j;
        } catch (Exception e) {
            JSONObject j = new JSONObject();
            try {
                j.put("ok", false);
                j.put("error", "Brak połączenia z panelem – sprawdź internet.");
                j.put("_code", 0);
            } catch (Exception ignored) {
            }
            return j;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    static String read(InputStream in) throws Exception {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        try (InputStream i = in) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = i.read(buf)) > 0) out.write(buf, 0, n);
        }
        return out.toString("UTF-8");
    }
}
