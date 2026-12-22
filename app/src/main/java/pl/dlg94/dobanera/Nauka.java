package pl.dlg94.dobanera;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.net.Uri;
import android.os.Build;
import android.util.Base64;
import android.webkit.JavascriptInterface;
import android.webkit.WebView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.BufferedReader;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStreamReader;
import java.nio.charset.StandardCharsets;

/**
 * Tryb nauki (Ustawienia → „Tryb nauki”): zapisuje, w co klikasz na stronach Allegro – rodzaj elementu,
 * napis, etykietę, klasy, położenie i mały wycinek ekranu z ikonką – oraz zdarzenia serii.
 * Nie zapisuje wpisywanych tekstów, haseł ani stron logowania. Logi wysyłasz sam przyciskiem w Ustawieniach.
 */
final class Nauka {

    static final String OPT = "learnMode";
    static final long MAX_BYTES = 6L * 1024 * 1024;

    final MainActivity a;
    final File file;
    /** Zrzut karty Allegro z chwili dotknięcia (połowa rozdzielczości) – z niego wycinamy ikonkę. */
    Bitmap shot;
    long shotAt;
    boolean fullWarned;

    Nauka(MainActivity a) {
        this.a = a;
        this.file = new File(a.getFilesDir(), "nauka.jsonl");
    }

    boolean on() {
        return a.prefs.getBoolean(OPT, false);
    }

    /** Dołącza mostek JS do karty Allegro (raz, przy budowie widoku). */
    void attach(WebView w) {
        w.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void down() {
                a.h.post(() -> capture(w));
            }

            @JavascriptInterface
            public void click(String json) {
                a.h.post(() -> onClick(w, json));
            }
        }, "DoBaneraLearn");
    }

    void onPage(WebView w, String url) {
        if (!on() || !allowed(url)) return;
        w.evaluateJavascript(JS_LEARN, null);
        JSONObject e = new JSONObject();
        put(e, "path", path(url));
        put(e, "title", w.getTitle());
        event("strona", e);
    }

    /** Czy wolno logować na tej stronie: tylko allegro.pl i bez logowania / płatności. */
    static boolean allowed(String url) {
        if (url == null) return false;
        Uri u = Uri.parse(url);
        String host = u.getHost() == null ? "" : u.getHost().toLowerCase();
        if (!(host.equals("allegro.pl") || host.endsWith(".allegro.pl"))) return false;
        String p = u.getPath() == null ? "" : u.getPath().toLowerCase();
        return !p.matches(".*(login|logowanie|haslo|password|platnos|payment|checkout|zamowienie|koszyk/dostawa|dane-konta|ustawienia).*");
    }

    static String path(String url) {
        Uri u = Uri.parse(url == null ? "" : url);
        return (u.getHost() == null ? "" : u.getHost()) + (u.getPath() == null ? "" : u.getPath())
                + (u.getQuery() != null ? " (+parametry)" : "");
    }

    void capture(WebView w) {
        if (!on() || w.getWidth() <= 0 || w.getHeight() <= 0) return;
        try {
            int bw = Math.max(1, w.getWidth() / 2), bh = Math.max(1, w.getHeight() / 2);
            if (shot == null || shot.getWidth() != bw || shot.getHeight() != bh) {
                if (shot != null) shot.recycle();
                shot = Bitmap.createBitmap(bw, bh, Bitmap.Config.ARGB_8888);
            }
            Canvas c = new Canvas(shot);
            c.scale(0.5f, 0.5f);
            c.translate(-w.getScrollX(), -w.getScrollY());
            w.draw(c);
            shotAt = System.currentTimeMillis();
        } catch (Throwable t) {
            shot = null;
        }
    }

    void onClick(WebView w, String json) {
        if (!on() || !allowed(w.getUrl())) return;
        try {
            JSONObject e = new JSONObject(json);
            String icon = crop(e);
            if (icon != null) e.put("ikona_png", icon);
            event("klik", e);
        } catch (Exception ignored) {
        }
    }

    /** Wycinek z przyciskiem (albo 120×120 px CSS wokół palca, gdy element jest duży) jako PNG base64. */
    String crop(JSONObject e) {
        if (shot == null || System.currentTimeMillis() - shotAt > 2500) return null;
        double dpr = e.optDouble("dpr", 1), k = dpr / 2; // px CSS → px zrzutu (zrzut = połowa)
        JSONObject b = e.optJSONObject("box");
        double x, y, w, h;
        double vw = e.optDouble("vw", 400), vh = e.optDouble("vh", 800);
        if (b != null && b.optDouble("w") > 0 && b.optDouble("w") * b.optDouble("h") < vw * vh * 0.15) {
            x = b.optDouble("x") - 6;
            y = b.optDouble("y") - 6;
            w = b.optDouble("w") + 12;
            h = b.optDouble("h") + 12;
        } else {
            x = e.optDouble("x") - 60;
            y = e.optDouble("y") - 60;
            w = 120;
            h = 120;
        }
        int l = clamp((int) (x * k), shot.getWidth()), t = clamp((int) (y * k), shot.getHeight());
        int r = clamp((int) ((x + w) * k), shot.getWidth()), bt = clamp((int) ((y + h) * k), shot.getHeight());
        if (r - l < 4 || bt - t < 4) return null;
        Bitmap part = Bitmap.createBitmap(shot, l, t, r - l, bt - t);
        float s = Math.min(1f, 220f / Math.max(part.getWidth(), part.getHeight()));
        if (s < 1f) {
            Bitmap sc = Bitmap.createScaledBitmap(part, Math.max(1, (int) (part.getWidth() * s)),
                    Math.max(1, (int) (part.getHeight() * s)), true);
            part.recycle();
            part = sc;
        }
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        part.compress(Bitmap.CompressFormat.PNG, 100, out);
        part.recycle();
        return Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP);
    }

    static int clamp(int v, int max) {
        return Math.max(0, Math.min(max, v));
    }

    /** Zdarzenie do logu (także z serii); bez trybu nauki – nic. */
    void event(String type, JSONObject data) {
        if (!on()) return;
        if (file.length() > MAX_BYTES) {
            if (!fullWarned) {
                fullWarned = true;
                a.toast("Logi nauki są pełne (6 MB) – wyślij je w Ustawieniach");
            }
            return;
        }
        try {
            JSONObject e = data == null ? new JSONObject() : data;
            e.put("typ", type);
            e.put("czas", System.currentTimeMillis());
            try (FileOutputStream out = new FileOutputStream(file, true)) {
                out.write((e.toString() + "\n").getBytes(StandardCharsets.UTF_8));
            }
        } catch (Exception ignored) {
        }
    }

    int count() {
        if (!file.exists()) return 0;
        int n = 0;
        try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
            while (r.readLine() != null) n++;
        } catch (Exception ignored) {
        }
        return n;
    }

    void clear() {
        //noinspection ResultOfMethodCallIgnored
        file.delete();
        fullWarned = false;
    }

    /** Wysyła logi na serwer (logi-apki/ w api-allegro); po sukcesie czyści plik. */
    void send() {
        if (!file.exists() || file.length() == 0) {
            a.toast("Brak logów do wysłania – włącz tryb nauki i poklikaj na Allegro");
            return;
        }
        a.toast("Wysyłam logi…");
        new Thread(() -> {
            String msg;
            try {
                JSONArray arr = new JSONArray();
                try (BufferedReader r = new BufferedReader(new InputStreamReader(new FileInputStream(file), StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = r.readLine()) != null) {
                        try {
                            arr.put(new JSONObject(line));
                        } catch (Exception ignored) {
                        }
                    }
                }
                JSONObject body = new JSONObject();
                body.put("aplikacja", a.myVersion());
                body.put("telefon", Build.MANUFACTURER + " " + Build.MODEL);
                body.put("android", Build.VERSION.SDK_INT);
                body.put("wpisy", arr);
                JSONObject res = Api.post("/api/app/logi", body.toString());
                if (res.optBoolean("ok")) {
                    a.h.post(this::clear);
                    msg = "Wysłano " + arr.length() + " wpisów ✓";
                } else {
                    msg = "Nie wysłano: " + res.optString("error", "błąd");
                }
            } catch (Exception e) {
                msg = "Nie wysłano: " + e.getMessage();
            }
            final String m = msg;
            a.h.post(() -> a.toast(m));
        }).start();
    }

    static void put(JSONObject o, String k, Object v) {
        try {
            o.put(k, v);
        } catch (Exception ignored) {
        }
    }

    /** Nasłuch kliknięć na stronie: opis klikniętego elementu i 4 przodków, ramka przycisku, kod ikonki SVG. */
    static final String JS_LEARN =
            "(function(){if(window.__dbLearn)return;window.__dbLearn=1;" +
            "function s(v,n){v=(v==null?'':String(v)).replace(/\\s+/g,' ').trim();return v.length>n?v.slice(0,n)+'…':v}" +
            "function d(e){if(!e||e.nodeType!==1)return null;var r=e.getBoundingClientRect();" +
            "var o={tag:e.tagName.toLowerCase(),id:s(e.id,60),cls:s(e.getAttribute('class'),160),role:e.getAttribute('role')||''," +
            "aria:s(e.getAttribute('aria-label'),120),title:s(e.getAttribute('title'),120)," +
            "text:/^(input|textarea|select)$/i.test(e.tagName)?'':s(e.innerText||e.textContent,100)," +
            "x:Math.round(r.left),y:Math.round(r.top),w:Math.round(r.width),h:Math.round(r.height)};" +
            "var da={};for(var i=0;i<e.attributes.length;i++){var at=e.attributes[i];if(/^data-/.test(at.name))da[at.name]=s(at.value,80)}o.data=da;" +
            "if(e.tagName==='A'){try{var u=new URL(e.href,location.href);o.href=u.host+u.pathname}catch(x){}}" +
            "if(e.tagName==='IMG')o.src=s(String(e.src).split('?')[0],200);return o}" +
            "document.addEventListener('pointerdown',function(){try{DoBaneraLearn.down()}catch(x){}},true);" +
            "document.addEventListener('click',function(ev){try{var t=ev.target,ch=[],e=t;" +
            "for(var k=0;k<5&&e&&e!==document.body;k++){ch.push(d(e));e=e.parentElement}" +
            "var b=(t.closest&&t.closest('button,a,[role=button],[role=menuitem],label'))||t,rr=b.getBoundingClientRect();" +
            "var svg=(t.closest&&t.closest('svg'))||(b.querySelector&&b.querySelector('svg'));" +
            "DoBaneraLearn.click(JSON.stringify({x:Math.round(ev.clientX),y:Math.round(ev.clientY),vw:innerWidth,vh:innerHeight," +
            "dpr:devicePixelRatio,path:location.host+location.pathname,box:{x:rr.left,y:rr.top,w:rr.width,h:rr.height}," +
            "chain:ch,svg:svg?s(svg.outerHTML,3000):''}))}catch(x){}},true)})()";
}
