package pl.dlg94.dobanera;

import android.app.AlertDialog;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioManager;
import android.media.ToneGenerator;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.webkit.WebView;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/**
 * Seria (półautomat): zaznaczasz oferty z historii panelu, aplikacja po kolei otwiera czysty link oferty
 * i podświetla „Udostępnij”. Ty klikasz „Udostępnij” → „Kopiuj”, aplikacja sama zapisuje nowy link
 * Allegro Share w panelu (oferta liczy czas od nowa) i po kilku sekundach otwiera następną.
 * Oferta zakończona → pytanie: „Wybierz inną” (zamiennik z Allegro) albo „Dalej”.
 */
final class Seria {

    static final String OPT_DELAY = "seriaDelay";
    static final String OPT_AUTO = "seriaAuto";
    static final int[] DELAYS = {3, 5, 8, 12};
    /** Ile czekać przed odświeżeniem strony, na której nie ma „Udostępnij” albo „Kopiuj link”. */
    static final int RELOAD_WAIT_MS = 5000;

    enum St { OPEN, WAIT, ENDED, REPLACE, SAVING, SAVED, ERROR }

    final MainActivity a;
    final Nauka nauka;
    final List<JSONObject> queue = new ArrayList<>();
    int idx;
    boolean active;
    St st;
    int renewed, replaced, skipped, ended;
    String lastLink;
    Runnable checkTimer, nextTimer, tick, autoTimer;
    /** Trwa automatyczne klikanie bieżącej oferty („Klikaj sam”). */
    boolean autoBusy;
    /** Strona bieżącej oferty była już raz odświeżona, bo brakowało „Udostępnij” albo „Kopiuj link”. */
    boolean reloaded;
    /** Zaplanowane odświeżenie (null = nic nie czeka). */
    Runnable reloadTimer;
    /** Link Allegro ze schowka z chwili, gdy oferta okazała się wygasła – „Dalej” reaguje tylko na nowszy. */
    String clipAtEnd;
    /** Skopiowany zamiennik odczytany ze strony (tytuł, cena, zdjęcie) i jego link. */
    String foundLink;
    JSONObject found;
    /** Link, którego użytkownik nie chciał dodać – nie pytaj o niego drugi raz. */
    String declined;
    /** Trwa odczyt danych zamiennika ze strony. */
    boolean scraping;
    int scrapeNo;
    AlertDialog proposal;

    LinearLayout box;
    TextView head, info;
    Button b1, b2, b3;

    Seria(MainActivity a, Nauka nauka) {
        this.a = a;
        this.nauka = nauka;
    }

    int delay() {
        return a.prefs.getInt(OPT_DELAY, 5);
    }

    // ---------------------------------------------------------------- wybór ofert

    void choose() {
        if (active) {
            show();
            a.toast("Seria trwa – „Stop” kończy ją");
            return;
        }
        a.toast("Pobieram oferty z panelu…");
        new Thread(() -> {
            JSONObject j = Api.offers();
            a.h.post(() -> onOffers(j));
        }).start();
    }

    void onOffers(JSONObject j) {
        if (a.isFinishing()) return;
        if (!j.optBoolean("ok")) {
            a.toast(j.optString("error", "Nie udało się pobrać ofert"));
            if (j.optInt("_code") == 401 || j.optInt("_code") == 302) {
                a.panel.loadUrl(MainActivity.PANEL_URL);
                a.showPanel();
            }
            return;
        }
        JSONArray arr = j.optJSONArray("offers");
        if (arr == null || arr.length() == 0) {
            a.toast("W panelu nie ma jeszcze ofert");
            return;
        }
        int n = arr.length();
        String[] items = new String[n];
        boolean[] checked = new boolean[n];
        List<JSONObject> list = new ArrayList<>();
        for (int i = 0; i < n; i++) {
            JSONObject o = arr.optJSONObject(i);
            list.add(o);
            String s = o.optString("status");
            String dot = s.equals("aktywna") ? "🟢 " : s.equals("wygasła") ? "⚪ " : "⏸ ";
            String price = o.optString("price");
            items[i] = dot + o.optString("title") + (price.isEmpty() ? "" : "  ·  " + price);
        }
        ListView lv = new ListView(a);
        lv.setChoiceMode(ListView.CHOICE_MODE_MULTIPLE);
        lv.setAdapter(new ArrayAdapter<>(a, android.R.layout.select_dialog_multichoice, items));
        lv.setOnItemClickListener((p, v, i, id) -> checked[i] = lv.isItemChecked(i));

        // Własne przyciski: systemowe okno układa je jeden pod drugim, gdy brakuje miejsca.
        Button expired = dialogButton("Zaznacz wygasłe");
        Button cancel = dialogButton("Anuluj");
        Button start = dialogButton("Start");
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.addView(cancel, new LinearLayout.LayoutParams(0, a.dp(48), 1));
        row.addView(start, new LinearLayout.LayoutParams(0, a.dp(48), 1));
        LinearLayout view = new LinearLayout(a);
        view.setOrientation(LinearLayout.VERTICAL);
        view.setPadding(a.dp(8), a.dp(8), a.dp(8), a.dp(4));
        view.addView(expired, new LinearLayout.LayoutParams(-1, a.dp(44)));
        view.addView(lv, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        view.addView(row, new LinearLayout.LayoutParams(-1, a.dp(48)));

        AlertDialog d = new AlertDialog.Builder(a)
                .setTitle("Seria – zaznacz oferty")
                .setView(view)
                .create();
        expired.setOnClickListener(v -> {
            for (int i = 0; i < n; i++) {
                checked[i] = "wygasła".equals(list.get(i).optString("status"));
                lv.setItemChecked(i, checked[i]);
            }
        });
        cancel.setOnClickListener(v -> d.dismiss());
        start.setOnClickListener(v -> {
            List<JSONObject> sel = new ArrayList<>();
            for (int i = 0; i < n; i++) if (checked[i]) sel.add(list.get(i));
            if (sel.isEmpty()) {
                a.toast("Zaznacz co najmniej jedną ofertę");
                return;
            }
            d.dismiss();
            start(sel);
        });
        d.show();
    }

    Button dialogButton(String text) {
        Button b = a.barButton(text);
        b.setTextColor(MainActivity.ORANGE);
        b.setTextSize(15);
        b.setTypeface(Typeface.DEFAULT_BOLD);
        return b;
    }

    // ---------------------------------------------------------------- przebieg

    void start(List<JSONObject> sel) {
        queue.clear();
        queue.addAll(sel);
        idx = 0;
        renewed = replaced = skipped = ended = 0;
        active = true;
        if (auto()) a.getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        JSONObject e = new JSONObject();
        Nauka.put(e, "auto", auto());
        Nauka.put(e, "ofert", sel.size());
        nauka.event("seria_start", e);
        open();
    }

    JSONObject cur() {
        return queue.get(idx);
    }

    void open() {
        cancelTimers();
        st = St.OPEN;
        reloaded = false;
        lastLink = null; // ta sama oferta może być w serii dwa razy – z identycznym linkiem
        JSONObject o = cur();
        String url = MainActivity.stripQuery(o.optString("link"));
        if (url.endsWith("#")) url = url.substring(0, url.length() - 1);
        show();
        setInfo("Otwieram ofertę…", Color.WHITE);
        buttons("Pomiń", this::skip, "Stop", this::stop, null, null);
        a.closePopup();
        a.showAllegro();
        a.allegro.loadUrl(url);
        JSONObject e = new JSONObject();
        Nauka.put(e, "id", o.optInt("id"));
        Nauka.put(e, "url", Nauka.path(url));
        nauka.event("seria_otwieram", e);
        checkTimer = this::check; // strona nie skończyła się ładować – sprawdź i tak
        a.h.postDelayed(checkTimer, 20000);
    }

    /** Wywoływane z onPageFinished karty Allegro. */
    void onPageFinished(String url) {
        if (!active) return;
        if (st == St.OPEN) {
            cancel(checkTimer);
            checkTimer = this::check;
            a.h.postDelayed(checkTimer, 1800); // niech strona dorysuje przyciski
        } else if (!autoBusy && (st == St.WAIT || st == St.REPLACE) && MainActivity.offerId(url) != null) {
            a.h.postDelayed(this::highlight, 1500);
        }
    }

    void check() {
        if (!active || st != St.OPEN) return;
        a.allegro.evaluateJavascript(JS_STATE, v -> {
            if (!active || st != St.OPEN) return;
            JSONObject r;
            try {
                r = new JSONObject(v);
            } catch (Exception e) {
                r = new JSONObject();
            }
            nauka.event("seria_stan", r);
            if (!r.optString("block").isEmpty()) onBlocked(r.optString("block"));
            else if (r.optBoolean("ended")) onEnded(r.optString("why"));
            else waitForShare();
        });
    }

    void waitForShare() {
        st = St.WAIT;
        setInfo("Kliknij „Udostępnij” (pomarańczowa ramka) → „Kopiuj link”.", Color.WHITE);
        buttons("Wygasła", () -> onEnded("zaznaczone ręcznie"), "Pomiń", this::skip, "Stop", this::stop);
        highlight();
        if (auto()) startAuto();
    }

    /** Logowanie albo captcha – to robi człowiek, seria czeka. */
    void onBlocked(String what) {
        cancelTimers();
        reloaded = true; // nie odświeżaj strony w trakcie logowania ani captchy
        st = St.WAIT;
        setInfo("⚠ Allegro pokazuje: " + what + ". Zrób to sam na stronie, potem „Sprawdź ponownie”.", 0xFFFFD27A);
        buttons("Sprawdź ponownie", this::open, "Pomiń", this::skip, "Stop", this::stop);
        attention();
    }

    // ---------------------------------------------------------------- „Klikaj sam”

    boolean auto() {
        return a.prefs.getBoolean(OPT_AUTO, false);
    }

    /** Dźwięk, gdy automat staje i czeka na użytkownika. */
    void attention() {
        if (!auto()) return;
        try {
            ToneGenerator t = new ToneGenerator(AudioManager.STREAM_NOTIFICATION, 80);
            t.startTone(ToneGenerator.TONE_PROP_BEEP2, 400);
            a.h.postDelayed(t::release, 800);
        } catch (RuntimeException ignored) {
        }
    }

    void startAuto() {
        autoBusy = true;
        setInfo("Automat: zaraz kliknę „Udostępnij”…", Color.WHITE);
        autoLater(() -> {
            if (!reloaded) {
                autoShare();
                return;
            }
            // Po odświeżeniu okno z „Kopiuj link” bywa już otwarte – wtedy nie klikaj „Udostępnij” drugi raz.
            a.allegro.evaluateJavascript(JS_HAS_COPY, v -> {
                if (!active || !autoBusy || st != St.WAIT) return;
                if ("ok".equals(MainActivity.jsString(v))) autoCopy();
                else autoShare();
            });
        }, 1800);
    }

    void autoShare() {
        autoClick(JS_CLICK_SHARE, "udostepnij", 6, () -> {
            setInfo("Automat: czekam na „Kopiuj link”…", Color.WHITE);
            autoLater(this::autoCopy, 1500);
        });
    }

    void autoCopy() {
        autoClick(JS_CLICK_COPY, "kopiuj", 12, () -> {
            // Link przychodzi przez schowek → onLink() → save(), które kasuje ten licznik.
            setInfo("Automat: odbieram link…", Color.WHITE);
            autoLater(() -> autoFail("link nie trafił do schowka"), 6000);
        });
    }

    /** Następny krok automatu; czeka, dopóki aplikacja i karta Allegro nie są na ekranie. */
    void autoLater(Runnable step, long ms) {
        cancel(autoTimer);
        autoTimer = () -> {
            if (!active || !autoBusy || st != St.WAIT) return;
            if (a.popup != null) autoFail("Allegro otworzyło dodatkowe okno");
            else if (!a.hasWindowFocus() || a.onPanel) autoLater(step, 1000);
            else step.run();
        };
        a.h.postDelayed(autoTimer, ms);
    }

    void autoClick(String js, String name, int tries, Runnable then) {
        if (MainActivity.offerId(a.allegro.getUrl()) == null) {
            autoBusy = false;
            onBlocked("inną stronę niż oferta (np. logowanie)");
            return;
        }
        a.allegro.evaluateJavascript(js, v -> {
            if (!active || !autoBusy || st != St.WAIT) return;
            if ("ok".equals(MainActivity.jsString(v))) {
                JSONObject e = new JSONObject();
                Nauka.put(e, "krok", name);
                nauka.event("seria_auto", e);
                then.run();
            } else if (tries > 1) {
                autoLater(() -> autoClick(js, name, tries - 1, then), 800);
            } else if (!reloadOnce(name.equals("kopiuj"))) {
                autoFail(name.equals("kopiuj") ? "nie widzę „Kopiuj link”" : "nie widzę „Udostępnij”");
            }
        });
    }

    /** Automat nie dał rady – ta oferta przechodzi w tryb ręczny. */
    void autoFail(String why) {
        cancel(autoTimer);
        autoBusy = false;
        JSONObject e = new JSONObject();
        Nauka.put(e, "blad", why);
        nauka.event("seria_auto", e);
        setInfo("⚠ Automat stanął: " + why + ".\nKliknij sam „Udostępnij” → „Kopiuj link” albo „Pomiń”.", 0xFFFFD27A);
        attention();
    }

    /**
     * Brak „Udostępnij” (albo „Kopiuj link”, gdy copy): poczekaj 5 s i odśwież stronę – raz na ofertę.
     * Zwraca false, gdy ta oferta była już odświeżana albo na ekranie nie ma strony oferty.
     */
    boolean reloadOnce(boolean copy) {
        if (reloaded || MainActivity.offerId(a.allegro.getUrl()) == null) return false;
        reloaded = true;
        setInfo("Nie widzę „" + (copy ? "Kopiuj link" : "Udostępnij") + "” – za 5 s odświeżę stronę…", 0xFFFFD27A);
        scheduleReload(RELOAD_WAIT_MS, copy);
        return true;
    }

    void scheduleReload(long ms, boolean copy) {
        cancel(reloadTimer);
        reloadTimer = () -> {
            if (!active || st != St.WAIT) return;
            // Otwarte okno, panel albo inna aplikacja na wierzchu – nie odświeżaj pod spodem.
            if (a.popup != null || !a.hasWindowFocus() || a.onPanel) {
                scheduleReload(1000, copy);
                return;
            }
            a.allegro.evaluateJavascript("[" + (copy ? JS_HAS_COPY : JS_HAS_SHARE) + "," + JS_STATE + ".block]", v -> {
                if (!active || st != St.WAIT || reloadTimer == null) return;
                JSONArray r;
                try {
                    r = new JSONArray(v);
                } catch (Exception ex) {
                    r = new JSONArray();
                }
                if (!r.optString(1).isEmpty()) {
                    onBlocked(r.optString(1));
                    return;
                }
                boolean found = "ok".equals(r.optString(0));
                JSONObject e = new JSONObject();
                Nauka.put(e, "brak", copy ? "kopiuj" : "udostepnij");
                Nauka.put(e, "pojawil_sie", found);
                nauka.event("seria_odswiez", e);
                cancelTimers();
                if (found) { // przycisk dorysował się w trakcie czekania
                    waitForShare();
                    return;
                }
                st = St.OPEN; // po załadowaniu check() sprawdzi ofertę od nowa
                setInfo("Odświeżam stronę…", Color.WHITE);
                a.allegro.reload();
                checkTimer = this::check;
                a.h.postDelayed(checkTimer, 20000);
            });
        };
        a.h.postDelayed(reloadTimer, ms);
    }

    void highlight() {
        a.allegro.evaluateJavascript(JS_HIGHLIGHT, v -> {
            JSONObject r;
            try {
                r = new JSONObject(v);
            } catch (Exception e) {
                r = new JSONObject();
            }
            nauka.event("seria_udostepnij", r);
            if (active && !autoBusy && reloadTimer == null && st == St.WAIT && !r.optBoolean("found")
                    && !reloadOnce(false)) {
                setInfo("Nie widzę przycisku „Udostępnij” – poszukaj go przy zdjęciu albo tytule oferty, "
                        + "potem „Kopiuj link”.", 0xFFFFD27A);
            }
        });
    }

    void onEnded(String why) {
        cancelTimers();
        st = St.ENDED;
        ended++;
        clipAtEnd = MainActivity.extractAllegroLink(a.readClipboard());
        foundLink = null;
        found = null;
        declined = null;
        JSONObject e = new JSONObject();
        Nauka.put(e, "id", cur().optInt("id"));
        Nauka.put(e, "powod", why);
        nauka.event("seria_wygasla", e);
        setInfo("⚠ Ta oferta już nie działa (" + why + ").\nOtwórz inną ofertę („Wybierz inną” = wyszukaj podobne) i skopiuj jej link – "
                + "zaproponuję zamianę. „Dalej” – następna zaznaczona.", 0xFFFF8A80);
        attention();
        buttons("Wybierz inną", this::replace, "Dalej", this::leave, "Stop", this::stop);
    }

    void replace() {
        st = St.REPLACE;
        setInfo("Wyszukaj na Allegro podobny produkt, otwórz ofertę i kliknij „Udostępnij” → „Kopiuj link”. "
                + "Zastąpi wygasłą w banerze.", 0xFFFFD27A);
        buttons("Dalej", this::leave, "Stop", this::stop, null, null);
        String t = cur().optString("title");
        String q = t.length() > 60 ? t.substring(0, 60) : t;
        a.allegro.loadUrl("https://allegro.pl/listing?string=" + android.net.Uri.encode(q));
    }

    /** Link z „Kopiuj” (schowek) albo z udostępnienia. Zwraca true, gdy seria go przejęła. */
    boolean onLink(String link) {
        if (!active) return false;
        if (link.equals(lastLink)) return true;
        if (st == St.WAIT) {
            String want = MainActivity.offerId(cur().optString("link"));
            String got = MainActivity.offerId(link);
            if (got != null && want != null && !got.equals(want)) {
                new AlertDialog.Builder(a)
                        .setTitle("Inna oferta")
                        .setMessage("Skopiowany link jest do innej oferty niż „" + shorten(cur().optString("title"))
                                + "”.\nZamienić ofertę w banerze na tę nową?")
                        .setPositiveButton("Zamień", (d, w) -> saveReplacement(link))
                        .setNegativeButton("Anuluj", null)
                        .show();
                return true;
            }
            confirmShare(link, () -> save(link, null));
            return true;
        }
        if (st == St.REPLACE) {
            if (!isOfferPage(page().getUrl())) {
                a.toast("Otwórz najpierw ofertę, którą chcesz wstawić, i skopiuj jej link");
                return true;
            }
            confirmShare(link, () -> saveReplacement(link));
            return true;
        }
        if (st == St.ENDED) propose(link, false);
        return true;
    }

    /** Strona, z której skopiowano link: dodatkowe okno, jeśli jest otwarte, albo karta Allegro. */
    WebView page() {
        return a.popup != null ? a.popup : a.allegro;
    }

    /** Strona oferty albo produktu (/produkt/…) – z obu da się skopiować link oferty. */
    static boolean isOfferPage(String url) {
        return url != null && (MainActivity.offerId(url) != null || url.contains("allegro.pl/produkt/"));
    }

    /** „Dalej” przy wygasłej ofercie: jeśli skopiowano link zamiennika, najpierw zapytaj, czy go wstawić. */
    void leave() {
        if (scraping) return; // zamiennik właśnie się odczytuje – za chwilę pytanie albo zapis
        String link = MainActivity.extractAllegroLink(a.readClipboard());
        if (link == null || link.equals(clipAtEnd) || link.equals(declined) || sameOffer(link)) {
            next();
            return;
        }
        propose(link, true);
    }

    boolean sameOffer(String link) {
        String id = MainActivity.offerId(link);
        return id != null && id.equals(MainActivity.offerId(cur().optString("link")));
    }

    /** Wygasła oferta + skopiowany link innej: pokaż, co to jest, i zaproponuj wstawienie w jej miejsce. */
    void propose(String link, boolean leaving) {
        if (scraping || (proposal != null && proposal.isShowing())) return;
        if (sameOffer(link)) {
            a.toast("To link do tej samej, wygasłej oferty – otwórz inną");
            return;
        }
        if (link.equals(foundLink) && found != null) {
            askReplace(link, found, leaving);
            return;
        }
        scrape(o -> {
            if (o.optString("title").isEmpty()) {
                declined = link; // następne „Dalej” ma po prostu przejść dalej
                setInfo("⚠ Nie odczytałem oferty ze skopiowanego linku. Otwórz ją i skopiuj link jeszcze raz "
                        + "albo „Dalej” – bez zamiany.", 0xFFFFD27A);
                return;
            }
            foundLink = link;
            found = o;
            askReplace(link, o, leaving);
        });
    }

    void askReplace(String link, JSONObject o, boolean leaving) {
        String price = o.optString("price");
        String msg = "Wygasła:\n" + shorten(cur().optString("title"))
                + "\n\nNowa:\n" + shorten(o.optString("title")) + (price.isEmpty() ? "" : "\n" + price)
                + (isShare(link) ? "" : "\n\n⚠ To nie jest link Allegro Share – nie da punktów.");
        proposal = new AlertDialog.Builder(a)
                .setTitle("Wstawić tę ofertę do banera?")
                .setMessage(msg)
                .setPositiveButton("Zamień", (d, w) -> {
                    logProposal("zamien", leaving);
                    Nauka.put(o, "replace", true);
                    save(link, o);
                })
                .setNegativeButton(leaving ? "Nie, dalej" : "Nie", (d, w) -> {
                    logProposal("nie", leaving);
                    declined = link;
                    if (leaving) next();
                })
                .create();
        // Szybkie stuknięcie w „Dalej” tuż po „Kopiuj link” nie może zamknąć pytania.
        proposal.setCanceledOnTouchOutside(false);
        proposal.show();
    }

    void logProposal(String answer, boolean leaving) {
        JSONObject e = new JSONObject();
        Nauka.put(e, "odpowiedz", answer);
        Nauka.put(e, "po_dalej", leaving);
        nauka.event("seria_propozycja", e);
    }

    /** Tytuł, cena i zdjęcie z otwartej strony; wynik przepada, gdy seria poszła w tym czasie dalej. */
    void scrape(Consumer<JSONObject> then) {
        int no = ++scrapeNo, at = idx;
        St was = st;
        scraping = true;
        Consumer<JSONObject> done = o -> {
            if (no != scrapeNo || !scraping) return;
            scraping = false;
            if (active && idx == at && st == was) then.accept(o);
        };
        page().evaluateJavascript(MainActivity.JS_SCRAPE, v -> {
            JSONObject o;
            try {
                o = new JSONObject(v);
            } catch (Exception e) {
                o = new JSONObject();
            }
            done.accept(o);
        });
        // Zamknięte w międzyczasie okno nie odpowie – nie blokuj wtedy „Dalej”.
        a.h.postDelayed(() -> done.accept(new JSONObject()), 3000);
    }

    static boolean isShare(String link) {
        return link.contains("utm_medium=afiliacja");
    }

    void confirmShare(String link, Runnable go) {
        if (isShare(link)) {
            go.run();
            return;
        }
        new AlertDialog.Builder(a)
                .setTitle("To nie jest link Allegro Share")
                .setMessage("Ten link nie da punktów. Zapisać mimo to?\n\n" + shorten(link))
                .setPositiveButton("Zapisz", (d, w) -> go.run())
                .setNegativeButton("Anuluj", null)
                .show();
    }

    void saveReplacement(String link) {
        if (scraping) return;
        scrape(o -> {
            if (o.optString("title").isEmpty()) {
                a.toast("Nie odczytałem tytułu oferty – otwórz stronę oferty i spróbuj ponownie");
                return;
            }
            Nauka.put(o, "replace", true);
            save(link, o);
        });
    }

    void save(String link, JSONObject extra) {
        cancelTimers();
        st = St.SAVING;
        lastLink = link;
        setInfo("Zapisuję w panelu…", Color.WHITE);
        buttons("Stop", this::stop, null, null, null, null);
        int id = cur().optInt("id");
        JSONObject body = extra == null ? new JSONObject() : extra;
        Nauka.put(body, "link", link);
        new Thread(() -> {
            JSONObject r = Api.post("/api/app/odnow/" + id, body.toString());
            a.h.post(() -> onSaved(r, extra != null));
        }).start();
    }

    void onSaved(JSONObject r, boolean replacement) {
        if (!active) return;
        nauka.event("seria_zapis", r);
        if (!r.optBoolean("ok")) {
            lastLink = null; // pozwól spróbować ponownie tym samym linkiem
            st = replacement ? St.REPLACE : St.WAIT;
            setInfo("✖ " + r.optString("error", "Nie zapisano") + "\nSkopiuj link jeszcze raz albo pomiń.", 0xFFFF8A80);
            buttons("Pomiń", this::skip, "Stop", this::stop, null, null);
            attention();
            return;
        }
        if (replacement) replaced++;
        else renewed++;
        st = St.SAVED;
        boolean last = idx + 1 >= queue.size();
        buttons(last ? "Koniec" : "Dalej teraz", this::next, "Stop", this::stop, null, null);
        final int[] left = {delay()};
        String done = replacement ? "✓ Zamieniono" : "✓ Odnowiono";
        tick = new Runnable() {
            @Override
            public void run() {
                if (!active || st != St.SAVED) return;
                if (left[0] <= 0) {
                    next();
                    return;
                }
                setInfo(done + (last ? " – koniec serii za " : " – następna za ") + left[0] + " s", 0xFFB9F6CA);
                left[0]--;
                a.h.postDelayed(this, 1000);
            }
        };
        tick.run();
    }

    void skip() {
        skipped++;
        next();
    }

    void next() {
        cancelTimers();
        if (!active) return;
        idx++;
        if (idx >= queue.size()) finish();
        else open();
    }

    void stop() {
        finish();
    }

    void finish() {
        cancelTimers();
        boolean was = active;
        active = false;
        a.getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        hide();
        if (!was) return;
        JSONObject e = new JSONObject();
        Nauka.put(e, "odnowione", renewed);
        Nauka.put(e, "zamienione", replaced);
        Nauka.put(e, "pominiete", skipped);
        Nauka.put(e, "wygasle", ended);
        nauka.event("seria_koniec", e);
        new AlertDialog.Builder(a)
                .setTitle("Seria zakończona")
                .setMessage("Odnowione: " + renewed + "\nZamienione na inne: " + replaced
                        + "\nPominięte: " + skipped + "\nWygasłe po drodze: " + ended)
                .setPositiveButton("OK", null)
                .setNeutralButton("Pokaż panel", (d, w) -> {
                    a.panel.loadUrl(MainActivity.PANEL_URL);
                    a.showPanel();
                })
                .show();
    }

    // ---------------------------------------------------------------- pasek serii

    void show() {
        if (box == null) build();
        box.setVisibility(View.VISIBLE);
        JSONObject o = cur();
        head.setText((idx + 1) + "/" + queue.size() + "  ·  " + o.optString("title"));
    }

    void hide() {
        if (box != null) box.setVisibility(View.GONE);
    }

    void build() {
        box = new LinearLayout(a);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(0xFF222222);
        box.setPadding(a.dp(12), a.dp(8), a.dp(12), a.dp(6));
        head = new TextView(a);
        head.setTextColor(MainActivity.ORANGE);
        head.setTypeface(Typeface.DEFAULT_BOLD);
        head.setTextSize(14);
        head.setSingleLine(true);
        head.setEllipsize(android.text.TextUtils.TruncateAt.END);
        info = new TextView(a);
        info.setTextSize(14);
        info.setPadding(0, a.dp(4), 0, a.dp(4));
        LinearLayout row = new LinearLayout(a);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.END);
        b1 = smallButton();
        b2 = smallButton();
        b3 = smallButton();
        row.addView(b1);
        row.addView(b2);
        row.addView(b3);
        box.addView(head);
        box.addView(info);
        box.addView(row, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        // Nad stroną, a nie na niej – menu „Udostępnij” → „Kopiuj link” wysuwa się od dołu.
        LinearLayout root = (LinearLayout) a.content.getParent();
        root.addView(box, root.indexOfChild(a.content),
                new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
    }

    Button smallButton() {
        Button b = a.barButton("");
        b.setTextSize(14);
        b.setTextColor(MainActivity.ORANGE);
        b.setPadding(a.dp(12), 0, a.dp(12), 0);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, a.dp(40));
        lp.leftMargin = a.dp(4);
        b.setLayoutParams(lp);
        return b;
    }

    void setInfo(String text, int color) {
        if (info == null) return;
        info.setText(text);
        info.setTextColor(color);
    }

    void buttons(String t1, Runnable r1, String t2, Runnable r2, String t3, Runnable r3) {
        setButton(b1, t1, r1);
        setButton(b2, t2, r2);
        setButton(b3, t3, r3);
    }

    static void setButton(Button b, String t, Runnable r) {
        if (b == null) return;
        if (t == null) {
            b.setVisibility(View.GONE);
            return;
        }
        b.setVisibility(View.VISIBLE);
        b.setText(t);
        b.setOnClickListener(v -> r.run());
    }

    void cancelTimers() {
        cancel(checkTimer);
        cancel(nextTimer);
        cancel(tick);
        cancel(autoTimer);
        cancel(reloadTimer);
        reloadTimer = null;
        scraping = false;
        autoBusy = false;
    }

    void cancel(Runnable r) {
        if (r != null) a.h.removeCallbacks(r);
    }

    static String shorten(String s) {
        return s.length() > 70 ? s.substring(0, 67) + "…" : s;
    }

    // ---------------------------------------------------------------- JavaScript

    /** Czy oferta się zakończyła: przekierowanie poza /oferta/ albo napis o zakończeniu. */
    static final String JS_STATE =
            "(function(){var p=location.pathname,t=((document.body&&document.body.innerText)||'').slice(0,30000).toLowerCase();" +
            "var r={path:location.host+p,ended:false,why:'',block:''};" +
            "if(/login|logowanie/i.test(p)){r.block='logowanie';return r}" +
            "if(!document.querySelector('[data-analytics-interaction-label=shareOffer]')&&" +
            "([].some.call(document.querySelectorAll('iframe[src*=captcha]'),function(f){return f.getBoundingClientRect().height>50})" +
            "||/potwierdź, że (nie )?jesteś|nie jesteś robotem/.test(t))){r.block='sprawdzenie, czy jesteś człowiekiem';return r}" +
            "if(!/\\/oferta\\//.test(p)&&!/\\/produkt\\//.test(p)){r.ended=true;r.why='Allegro przekierowało na inną stronę';return r}" +
            "var m=t.match(/(oferta|sprzedaż|aukcja|ogłoszenie)[^.\\n]{0,30}(została zakończona|zakończona|zakończyła się|wygasła|jest nieaktywna|nie jest już dostępna|jest niedostępna)|ta oferta jest już niedostępna|ten przedmiot nie jest już dostępny|nie znaleźliśmy (tej )?oferty|produkt (jest )?(chwilowo )?niedostępny/);" +
            "if(m){r.ended=true;r.why=m[0].slice(0,60)}" +
            "r.buy=/kup teraz|dodaj do koszyka/.test(t);return r})()";

    /** Oznaczenia przycisków z logów trybu nauki (22.12.2026); napis jako zapas. */
    static final String JS_CLICK_SHARE = clickJs("shareOffer", "udostępnij");
    static final String JS_CLICK_COPY = clickJs("ModalShare_CopyClick", "kopiuj link");

    static final String JS_HAS_SHARE = JS_CLICK_SHARE.replace("c[0].click();", "");
    static final String JS_HAS_COPY = JS_CLICK_COPY.replace("c[0].click();", "");

    static String clickJs(String label, String text) {
        return "(function(){function vis(e){var r=e.getBoundingClientRect();return r.width>0&&r.height>0&&!e.disabled}" +
                "var c=[].slice.call(document.querySelectorAll('[data-analytics-interaction-label=" + label + "]')).filter(vis);" +
                "if(!c.length)c=[].slice.call(document.querySelectorAll('button,[role=button]')).filter(function(e){" +
                "return vis(e)&&(e.getAttribute('aria-label')||e.textContent||'').trim().toLowerCase()==='" + text + "'});" +
                "if(!c.length)return 'brak';c[0].click();return 'ok'})()";
    }

    /** Podświetla przycisk „Udostępnij” (pomarańczowa, pulsująca ramka) i przewija do niego. */
    static final String JS_HIGHLIGHT =
            "(function(){var re=/udost[eę]pnij|share/i,c=[].slice.call(document.querySelectorAll('button,a,[role=button]'));" +
            "function lbl(e){return (e.getAttribute('aria-label')||'')+' '+(e.getAttribute('title')||'')+' '+(e.getAttribute('data-role')||'')+' '+(e.textContent||'')}" +
            "var f=c.filter(function(e){var r=e.getBoundingClientRect();return r.width>0&&r.height>0&&re.test(lbl(e))});" +
            "var r={found:f.length>0,count:f.length};if(!f.length)return r;var e=f[0];" +
            "if(!document.getElementById('__dbHl')){var st=document.createElement('style');st.id='__dbHl';" +
            "st.textContent='@keyframes dbhl{0%,100%{box-shadow:0 0 0 3px #ff5a00}50%{box-shadow:0 0 0 7px rgba(255,90,0,.35)}}" +
            ".__dbhl{outline:3px solid #ff5a00!important;animation:dbhl 1.2s infinite;border-radius:6px}';document.head.appendChild(st)}" +
            "e.classList.add('__dbhl');e.scrollIntoView({block:'center',behavior:'smooth'});" +
            "r.tag=e.tagName.toLowerCase();r.text=(e.textContent||'').trim().slice(0,60);r.aria=e.getAttribute('aria-label')||'';" +
            "r.cls=String(e.getAttribute('class')||'').slice(0,160);return r})()";
}
