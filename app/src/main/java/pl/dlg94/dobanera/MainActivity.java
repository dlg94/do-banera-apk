package pl.dlg94.dobanera;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Insets;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.webkit.CookieManager;
import android.webkit.JavascriptInterface;
import android.webkit.JsPromptResult;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import android.window.OnBackInvokedDispatcher;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;

import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Dwie karty: Allegro (przeglądarka) i Panel (api-allegro.d4g.pl/admin, zalogowany na stałe – ciasteczka WebView).
 * Gdy skopiujesz link z Allegro (w karcie Allegro albo w aplikacji Allegro) lub udostępnisz go do tej aplikacji,
 * aplikacja otwiera ofertę, uruchamia zakładkę „➕ Do banera” z panelu (podając jej link) i przechodzi do panelu
 * z uzupełnionym formularzem. Gdy zakładki nie ma – sama odczytuje tytuł, cenę i zdjęcie i wypełnia formularz.
 */
public class MainActivity extends Activity {

    static final String PANEL_HOST = "api-allegro.d4g.pl";
    static final String PANEL_URL = "https://" + PANEL_HOST + "/admin";
    static final String ALLEGRO_URL = "https://allegro.pl/";
    static final String SHARE_URL = "https://allegro.pl/moje-allegro/zakupy/allegro-share";
    static final int ORANGE = 0xFFFF5A00;

    static final Pattern URL_RE = Pattern.compile("https?://[^\\s\"'<>]+");
    static final Pattern OFFER_ID_RE = Pattern.compile("/oferta/(?:[^/?#]*-)?(\\d{6,})");

    final Handler h = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;
    ClipboardManager clipboard;

    WebView allegro, panel;
    FrameLayout content;
    Button tabAllegro, tabShare, tabPanel;
    ProgressBar progress;
    boolean onPanel;

    /** Odpowiedź dla window.prompt() zakładki „Do banera” (link Allegro Share). */
    String promptAnswer;
    /** Link, dla którego czekamy aż karta Allegro załaduje ofertę. */
    String pendingShareLink;
    /** Dane do wpisania w formularz panelu (gdy zakładka niedostępna). */
    JSONObject pendingFill;
    Runnable bookmarkletTimeout, openOfferTimeout;
    AlertDialog askDialog;
    /** Do kiedy (ms) wolno automatycznie kliknąć „Dodaj ofertę” w panelu. */
    long autoSubmitUntil;
    /** Seria – półautomatyczne odnawianie zaznaczonych ofert; Nauka – logi kliknięć (Ustawienia). */
    Nauka nauka;
    Seria seria;

    static final String OPT_AUTO_SUBMIT = "autoSubmit";
    static final String OPT_ASK = "askOnCopy";
    static final String OPT_WATCH_CLIPBOARD = "watchClipboard";
    static final String OPT_START_PANEL = "startPanel";

    static final String REPO = "dlg94/do-banera-apk";
    static final String RELEASES_API = "https://api.github.com/repos/" + REPO + "/releases/latest";
    static final String APK_URL = "https://github.com/" + REPO + "/releases/latest/download/DoBanera.apk";
    static final long UPDATE_EVERY_MS = 12L * 3600 * 1000;

    // ---------------------------------------------------------------- cykl życia

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        prefs = getSharedPreferences("app", MODE_PRIVATE);
        clipboard = (ClipboardManager) getSystemService(Context.CLIPBOARD_SERVICE);
        nauka = new Nauka(this);
        seria = new Seria(this, nauka);
        buildUi();

        CookieManager.getInstance().setAcceptCookie(true);
        WebView.setWebContentsDebuggingEnabled(true); // diagnoza przez chrome://inspect (USB)
        allegro.loadUrl(ALLEGRO_URL);
        panel.loadUrl(PANEL_URL);
        if (prefs.getBoolean(OPT_START_PANEL, false)) showPanel();
        else showAllegro();

        clipboard.addPrimaryClipChangedListener(() -> h.postDelayed(() -> checkClipboard(true), 150));

        if (Build.VERSION.SDK_INT >= 33) {
            getOnBackInvokedDispatcher().registerOnBackInvokedCallback(
                    OnBackInvokedDispatcher.PRIORITY_DEFAULT, this::goBack);
        }
        handleIntent(getIntent());
        h.postDelayed(() -> checkUpdate(false), 4000);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        // Schowek można czytać dopiero gdy aplikacja ma fokus (Android 10+).
        if (hasFocus && prefs.getBoolean(OPT_WATCH_CLIPBOARD, true)) h.postDelayed(() -> checkClipboard(false), 300);
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
    }

    @SuppressWarnings("deprecation")
    @Override
    public void onBackPressed() {
        goBack();
    }

    void goBack() {
        if (popup != null) {
            if (popup.canGoBack()) popup.goBack();
            else closePopup();
            return;
        }
        WebView w = onPanel ? panel : allegro;
        if (w.canGoBack()) w.goBack();
        else if (onPanel) showAllegro();
        else finish();
    }

    void handleIntent(Intent intent) {
        if (intent == null || !Intent.ACTION_SEND.equals(intent.getAction())) return;
        String text = intent.getStringExtra(Intent.EXTRA_TEXT);
        String link = extractAllegroLink(text);
        intent.setAction(Intent.ACTION_MAIN); // nie obsługuj ponownie po obrocie
        if (link == null) {
            toast("W udostępnionym tekście nie ma linku do Allegro");
            return;
        }
        if (seria.onLink(link)) return;
        h.postDelayed(() -> startAdd(link, false), 300);
    }

    // ---------------------------------------------------------------- UI

    int dp(float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }

    Button barButton(String text) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setTextSize(13);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.TRANSPARENT);
        b.setPadding(dp(6), 0, dp(6), 0);
        b.setSingleLine(true);
        b.setMinWidth(0);
        b.setMinimumWidth(0);
        return b;
    }

    void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(0xFF222222);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(0xFF222222);

        tabAllegro = barButton("Allegro");
        tabShare = barButton("Share");
        tabPanel = barButton("Panel");
        Button series = barButton("Seria");
        series.setOnClickListener(v -> seria.choose());
        Button add = barButton("➕ Baner");
        add.setPadding(dp(8), 0, dp(8), 0);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(ORANGE);
        bg.setCornerRadius(dp(18));
        add.setBackground(bg);
        Button reload = barButton("⟳");
        reload.setTextSize(20);

        LinearLayout.LayoutParams tabLp = new LinearLayout.LayoutParams(0, dp(48), 1);
        bar.addView(tabAllegro, tabLp);
        bar.addView(tabShare, new LinearLayout.LayoutParams(0, dp(48), 1));
        bar.addView(tabPanel, new LinearLayout.LayoutParams(0, dp(48), 1));
        bar.addView(series, new LinearLayout.LayoutParams(0, dp(48), 1));
        LinearLayout.LayoutParams addLp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, dp(36));
        addLp.setMargins(dp(4), 0, dp(4), 0);
        bar.addView(add, addLp);
        bar.addView(reload, new LinearLayout.LayoutParams(dp(38), dp(48)));
        Button settings = barButton("⚙");
        settings.setTextSize(20);
        settings.setOnClickListener(v -> showSettings());
        bar.addView(settings, new LinearLayout.LayoutParams(dp(38), dp(48)));

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);

        content = new FrameLayout(this);
        allegro = makeWebView();
        panel = makeWebView();
        content.addView(allegro, new FrameLayout.LayoutParams(-1, -1));
        content.addView(panel, new FrameLayout.LayoutParams(-1, -1));

        root.addView(bar, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));
        root.addView(progress, new LinearLayout.LayoutParams(-1, dp(3)));
        root.addView(content, new LinearLayout.LayoutParams(-1, 0, 1));
        setContentView(root);

        // Android 15+: aplikacja rysuje pod paskami systemowymi – odsuwamy treść.
        root.setOnApplyWindowInsetsListener((v, ins) -> {
            if (Build.VERSION.SDK_INT >= 30) {
                Insets i = ins.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.ime());
                v.setPadding(i.left, i.top, i.right, i.bottom);
                return WindowInsets.CONSUMED;
            }
            return ins;
        });

        tabAllegro.setOnClickListener(v -> {
            // Z karty Share wracamy na stronę główną Allegro.
            if (!onPanel && isShare(allegro.getUrl())) allegro.loadUrl(ALLEGRO_URL);
            showAllegro();
        });
        tabShare.setOnClickListener(v -> {
            if (!isShare(allegro.getUrl())) allegro.loadUrl(SHARE_URL);
            showAllegro();
            markTabs(true);
        });
        tabPanel.setOnClickListener(v -> showPanel());
        reload.setOnClickListener(v -> (onPanel ? panel : allegro).reload());
        // Przytrzymaj ⟳ → otwórz bieżącą stronę w zwykłej przeglądarce
        reload.setOnLongClickListener(v -> {
            String u = (onPanel ? panel : allegro).getUrl();
            try {
                if (u != null) startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(u)));
            } catch (Exception ignored) {
            }
            return true;
        });
        add.setOnClickListener(v -> onAddButton());

        setupAllegro();
        setupPanel();
    }

    void showAllegro() {
        onPanel = false;
        allegro.setVisibility(View.VISIBLE);
        panel.setVisibility(View.GONE);
        markTabs(isShare(allegro.getUrl()));
    }

    static boolean isShare(String url) {
        return url != null && url.contains("/moje-allegro/zakupy/allegro-share");
    }

    /** Podświetla kartę Allegro albo Share (obie pokazują tę samą przeglądarkę Allegro). */
    void markTabs(boolean share) {
        if (onPanel) return;
        tabAllegro.setTextColor(share ? Color.WHITE : ORANGE);
        tabShare.setTextColor(share ? ORANGE : Color.WHITE);
        tabPanel.setTextColor(Color.WHITE);
    }

    void showPanel() {
        onPanel = true;
        panel.setVisibility(View.VISIBLE);
        allegro.setVisibility(View.GONE);
        tabPanel.setTextColor(ORANGE);
        tabAllegro.setTextColor(Color.WHITE);
        tabShare.setTextColor(Color.WHITE);
    }

    WebView makeWebView() {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setSupportMultipleWindows(true); // window.open / logowanie w okienku → onCreateWindow
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        // Zwykły mobilny Chrome zamiast „WebView” – mniej blokad po stronie stron.
        s.setUserAgentString(s.getUserAgentString().replace("; wv", "").replaceAll("Version/\\S+ ", ""));
        CookieManager.getInstance().setAcceptThirdPartyCookies(w, true);
        return w;
    }

    WebChromeClient progressClient(WebView me) {
        return new WebChromeClient() {
            @Override
            public void onProgressChanged(WebView view, int p) {
                if ((view == allegro) != onPanel) {
                    progress.setProgress(p);
                    progress.setVisibility(p < 100 ? View.VISIBLE : View.GONE);
                }
            }

            @Override
            public boolean onCreateWindow(WebView view, boolean isDialog, boolean userGesture, android.os.Message msg) {
                return openPopup(msg);
            }

            @Override
            public boolean onJsPrompt(WebView view, String url, String message, String def, JsPromptResult result) {
                if (view == allegro && promptAnswer != null) {
                    String a = promptAnswer;
                    promptAnswer = null;
                    result.confirm(a);
                    return true;
                }
                return false;
            }
        };
    }

    // ---------------------------------------------------------------- karta Allegro

    void setupAllegro() {
        allegro.addJavascriptInterface(new Object() {
            @JavascriptInterface
            public void copy(String text) {
                h.post(() -> clipboard.setPrimaryClip(ClipData.newPlainText("link", text)));
            }
        }, "DoBaneraBridge");
        nauka.attach(allegro);

        allegro.setWebChromeClient(progressClient(allegro));
        allegro.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return filterNav(view, req);
            }

            @Override
            public boolean onRenderProcessGone(WebView view, android.webkit.RenderProcessGoneDetail d) {
                recreate();
                return true;
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Uri u = Uri.parse(url);
                if (PANEL_HOST.equalsIgnoreCase(u.getHost())) cancel(bookmarkletTimeout);
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                view.evaluateJavascript(JS_CLIPBOARD_HOOK, null);
                markTabs(isShare(url));
                nauka.onPage(view, url);
                seria.onPageFinished(url);
                if (pendingShareLink != null && offerId(url) != null) {
                    String link = pendingShareLink;
                    pendingShareLink = null;
                    cancel(openOfferTimeout);
                    h.postDelayed(() -> runOnOffer(link), 1200); // niech strona dorysuje dane
                }
            }
        });
    }

    /**
     * Wspólne reguły nawigacji: tylko główna ramka; link do panelu → karta Panel;
     * intent:// (np. „otwórz w aplikacji Allegro”) → strona zapasowa w tej samej karcie.
     */
    boolean filterNav(WebView view, WebResourceRequest req) {
        if (!req.isForMainFrame()) return false;
        Uri u = req.getUrl();
        String url = u.toString();
        String scheme = u.getScheme() == null ? "" : u.getScheme().toLowerCase();
        if (scheme.equals("http") || scheme.equals("https")) {
            if (view != panel && PANEL_HOST.equalsIgnoreCase(u.getHost())) {
                // Zakładka „Do banera” przechodzi do panelu → otwieramy to w karcie Panel.
                cancel(bookmarkletTimeout);
                if (view == popup) closePopup();
                panel.loadUrl(url);
                showPanel();
                return true;
            }
            return false;
        }
        if (scheme.equals("intent")) {
            try {
                Intent it = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
                String fb = it.getStringExtra("browser_fallback_url");
                if (fb != null && fb.startsWith("http")) view.loadUrl(fb);
            } catch (Exception ignored) {
            }
            return true;
        }
        if (scheme.equals("about") || scheme.equals("data") || scheme.equals("blob") || scheme.equals("javascript")) {
            return false;
        }
        // allegro://, market:// itp. – zostajemy w przeglądarce w aplikacji
        return true;
    }

    // ---------------------------------------------------------------- okienka (logowanie Google/Apple, window.open)

    WebView popup;
    View popupBox;

    boolean openPopup(android.os.Message resultMsg) {
        closePopup();
        WebView p = makeWebView();
        p.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                return filterNav(view, req);
            }

            @Override
            public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
                Uri u = Uri.parse(url);
                if (PANEL_HOST.equalsIgnoreCase(u.getHost())) {
                    // window.open do panelu (zakładka „Do banera”) → karta Panel
                    view.stopLoading();
                    cancel(bookmarkletTimeout);
                    closePopup();
                    panel.loadUrl(url);
                    showPanel();
                }
            }
        });
        p.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onCloseWindow(WebView w) {
                closePopup();
            }
        });

        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setBackgroundColor(Color.WHITE);
        Button close = barButton("✕ Zamknij okno");
        close.setBackgroundColor(0xFF444444);
        close.setOnClickListener(v -> closePopup());
        box.addView(close, new LinearLayout.LayoutParams(-1, dp(40)));
        box.addView(p, new LinearLayout.LayoutParams(-1, 0, 1));
        content.addView(box, new FrameLayout.LayoutParams(-1, -1));
        popup = p;
        popupBox = box;

        WebView.WebViewTransport t = (WebView.WebViewTransport) resultMsg.obj;
        t.setWebView(p);
        resultMsg.sendToTarget();
        return true;
    }

    void closePopup() {
        if (popupBox != null) content.removeView(popupBox);
        if (popup != null) popup.destroy();
        popup = null;
        popupBox = null;
    }

    // ---------------------------------------------------------------- karta Panel

    void setupPanel() {
        panel.setWebChromeClient(progressClient(panel));
        panel.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest req) {
                Uri u = req.getUrl();
                if (!req.isForMainFrame() || PANEL_HOST.equalsIgnoreCase(u.getHost())) return false;
                // Linki z panelu (np. podgląd oferty) – w zewnętrznej przeglądarce.
                try {
                    startActivity(new Intent(Intent.ACTION_VIEW, u));
                } catch (Exception ignored) {
                }
                return true;
            }

            @Override
            public void onPageFinished(WebView view, String url) {
                Uri u = Uri.parse(url);
                String path = u.getPath() == null ? "" : u.getPath();
                if (path.startsWith("/admin")) {
                    view.evaluateJavascript(JS_FIND_BOOKMARKLET, v -> {
                        String code = jsString(v);
                        if (code != null && code.length() > 20) prefs.edit().putString("bookmarklet", code).apply();
                    });
                }
                if (pendingFill != null) {
                    view.evaluateJavascript("(" + JS_FILL + ")(" + pendingFill + ")", v -> {
                        String r = jsString(v);
                        if ("ok".equals(r)) {
                            pendingFill = null;
                            if (autoSubmitArmed()) h.postDelayed(() -> autoSubmit(view), 600);
                            else toast("Sprawdź pola i kliknij „Dodaj ofertę”");
                        } else if (path.startsWith("/login")) {
                            toast("Zaloguj się – potem uzupełnię formularz");
                        }
                    });
                } else if (autoSubmitArmed() && !path.startsWith("/login")) {
                    // Formularz wypełniła zakładka „Do banera” – daj jej chwilę.
                    h.postDelayed(() -> autoSubmit(view), 1200);
                }
            }
        });
    }

    // ---------------------------------------------------------------- dodawanie do banera

    void onAddButton() {
        String clip = readClipboard();
        String link = extractAllegroLink(clip);
        if (link != null) {
            startAdd(link, !onPanel);
            return;
        }
        EditText in = new EditText(this);
        in.setHint("https://allegro.pl/oferta/…");
        in.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        new AlertDialog.Builder(this)
                .setTitle("Link Allegro Share")
                .setMessage("Na Allegro kliknij „Udostępnij” → „Kopiuj”, a potem wklej link tutaj.")
                .setView(in)
                .setPositiveButton("Dodaj", (d, w) -> {
                    String l = extractAllegroLink(in.getText().toString());
                    if (l == null) toast("To nie jest link do Allegro");
                    else startAdd(l, true);
                })
                .setNegativeButton("Anuluj", null)
                .show();
    }

    /** Sprawdza schowek; fromCopy = link skopiowano przed chwilą w karcie Allegro. */
    void checkClipboard(boolean fromCopy) {
        if (seria != null && seria.active) {
            // W serii liczy się tylko link skopiowany przed chwilą (nie stary ze schowka po powrocie).
            if (fromCopy) {
                String l = extractAllegroLink(readClipboard());
                if (l != null) {
                    markHandled(l);
                    seria.onLink(l);
                }
            }
            return;
        }
        if (!hasWindowFocus() && !fromCopy) return;
        String link = extractAllegroLink(readClipboard());
        if (link == null || link.equals(prefs.getString("lastLink", null))) return;
        if (askDialog != null && askDialog.isShowing()) return;
        boolean here = fromCopy && !onPanel;
        markHandled(link);
        if (!prefs.getBoolean(OPT_ASK, true)) {
            startAdd(link, here);
            return;
        }
        askDialog = new AlertDialog.Builder(this)
                .setTitle("Dodać do banera?")
                .setMessage(shorten(link) + "\n\nTytuł, cenę i zdjęcie pobiorę z oferty.")
                .setPositiveButton("Dodaj", (d, w) -> startAdd(link, here))
                .setNegativeButton("Nie", null)
                .show();
    }

    /**
     * here = link pochodzi z oferty otwartej teraz w karcie Allegro (nawet jeśli to krótki link bez numeru oferty).
     */
    void startAdd(String link, boolean here) {
        markHandled(link);
        autoSubmitUntil = prefs.getBoolean(OPT_AUTO_SUBMIT, false) ? System.currentTimeMillis() + 120000 : 0;
        String cur = allegro.getUrl();
        String idCur = offerId(cur), idLink = offerId(link);
        boolean sameOffer = idCur != null && (idLink == null ? here : idLink.equals(idCur));
        if (sameOffer) {
            runOnOffer(link);
            return;
        }
        // Otwórz ofertę (bez parametrów polecającego – to nie jest „wejście z polecenia”), potem uruchom zakładkę.
        pendingShareLink = link;
        showAllegro();
        allegro.loadUrl(stripQuery(link));
        toast("Otwieram ofertę…");
        cancel(openOfferTimeout);
        openOfferTimeout = () -> {
            if (link.equals(pendingShareLink)) {
                pendingShareLink = null;
                toast("Nie udało się odczytać oferty – uzupełnij pola ręcznie");
                fillPanel(link, new JSONObject());
            }
        };
        h.postDelayed(openOfferTimeout, 40000);
    }

    /** Karta Allegro pokazuje ofertę: uruchom zakładkę „Do banera” z panelu albo wypełnij formularz sami. */
    void runOnOffer(String link) {
        String bm = prefs.getString("bookmarklet", null);
        if (bm == null) {
            scrapeAndFill(link);
            return;
        }
        promptAnswer = link;
        cancel(bookmarkletTimeout);
        bookmarkletTimeout = () -> {
            promptAnswer = null;
            scrapeAndFill(link);
        };
        h.postDelayed(bookmarkletTimeout, 6000);
        allegro.evaluateJavascript("try{" + bm + "\n}catch(e){}", null);
    }

    void scrapeAndFill(String link) {
        allegro.evaluateJavascript(JS_SCRAPE, v -> {
            JSONObject o;
            try {
                o = new JSONObject(v);
            } catch (Exception e) {
                o = new JSONObject();
            }
            fillPanel(link, o);
        });
    }

    void fillPanel(String link, JSONObject data) {
        try {
            data.put("link", link);
        } catch (Exception ignored) {
        }
        pendingFill = data;
        showPanel();
        panel.loadUrl(PANEL_URL);
    }

    boolean autoSubmitArmed() {
        return autoSubmitUntil > System.currentTimeMillis();
    }

    void autoSubmit(WebView view) {
        if (!autoSubmitArmed()) return;
        view.evaluateJavascript(JS_SUBMIT, v -> {
            String r = jsString(v);
            if ("ok".equals(r)) {
                autoSubmitUntil = 0;
                toast("Dodano do banera ✓");
            } else if ("empty".equals(r)) {
                toast("Formularz jest pusty – sprawdź pola i kliknij „Dodaj ofertę”");
            }
        });
    }

    // ---------------------------------------------------------------- ustawienia

    Switch option(LinearLayout box, String key, boolean def, String title, String hint) {
        Switch sw = new Switch(this);
        sw.setText(title);
        sw.setTextSize(16);
        sw.setChecked(prefs.getBoolean(key, def));
        sw.setPadding(0, dp(12), 0, dp(2));
        sw.setOnCheckedChangeListener((b, on) -> prefs.edit().putBoolean(key, on).apply());
        box.addView(sw);
        TextView t = new TextView(this);
        t.setText(hint);
        t.setTextSize(13);
        t.setTextColor(0xFF777777);
        t.setPadding(0, 0, dp(48), dp(6));
        box.addView(t);
        return sw;
    }

    void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(22), dp(4), dp(22), dp(8));

        option(box, OPT_ASK, true, "Pytaj przed dodaniem",
                "Po skopiowaniu linku pokaż „Dodać do banera?”. Wyłączone – dodawanie startuje od razu.");
        option(box, OPT_AUTO_SUBMIT, false, "Sam klikaj „Dodaj ofertę”",
                "Po wypełnieniu formularza aplikacja od razu zapisze ofertę, bez sprawdzania pól.");
        option(box, OPT_WATCH_CLIPBOARD, true, "Sprawdzaj schowek po powrocie",
                "Gdy skopiujesz link w aplikacji Allegro i wrócisz tutaj, aplikacja go zauważy.");
        option(box, OPT_START_PANEL, false, "Startuj od karty Panel",
                "Po uruchomieniu pokaż panel zamiast Allegro.");

        // --- seria
        option(box, Seria.OPT_AUTO, false, "Seria: klikaj sam",
                "Aplikacja sama klika „Udostępnij” i „Kopiuj link”. Trzymaj ją na ekranie. Staje i daje sygnał, gdy "
                        + "oferta wygasła, brakuje przycisku albo Allegro chce logowania. Automatyczne klikanie może "
                        + "być niezgodne z regulaminem Allegro – włączasz na własną odpowiedzialność.");
        Button delayBtn = new Button(this);
        delayBtn.setAllCaps(false);
        delayBtn.setText("Seria: przerwa między ofertami " + seria.delay() + " s");
        delayBtn.setOnClickListener(v -> {
            int cur = seria.delay(), nx = Seria.DELAYS[0];
            for (int i = 0; i < Seria.DELAYS.length; i++) {
                if (Seria.DELAYS[i] == cur) nx = Seria.DELAYS[(i + 1) % Seria.DELAYS.length];
            }
            prefs.edit().putInt(Seria.OPT_DELAY, nx).apply();
            delayBtn.setText("Seria: przerwa między ofertami " + nx + " s");
        });
        LinearLayout.LayoutParams lpd = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        lpd.topMargin = dp(8);
        box.addView(delayBtn, lpd);

        // --- tryb nauki
        Switch learn = option(box, Nauka.OPT, false, "Tryb nauki (logi dla AI)",
                "Zapisuje, gdzie klikasz na stronach Allegro w tej aplikacji: jaki to przycisk, jego napis "
                        + "i mały wycinek ekranu z ikonką, plus przebieg serii. Bez wpisywanych tekstów, haseł "
                        + "i stron logowania. Nic nie wychodzi z telefonu, dopóki nie klikniesz „Wyślij logi”.");
        Button sendLogs = new Button(this);
        sendLogs.setAllCaps(false);
        Button clearLogs = new Button(this);
        clearLogs.setAllCaps(false);
        Runnable logLabel = () -> {
            int n = nauka.count();
            sendLogs.setText("Wyślij logi (" + n + " wpisów, " + (nauka.file.length() / 1024) + " KB)");
            clearLogs.setText("Wyczyść logi");
        };
        logLabel.run();
        learn.setOnCheckedChangeListener((b, on) -> {
            prefs.edit().putBoolean(Nauka.OPT, on).apply();
            if (on) {
                allegro.evaluateJavascript(Nauka.JS_LEARN, null);
                toast("Tryb nauki włączony – poklikaj normalnie na Allegro");
            }
        });
        sendLogs.setOnClickListener(v -> {
            nauka.send();
            h.postDelayed(logLabel, 4000);
        });
        clearLogs.setOnClickListener(v -> new AlertDialog.Builder(this)
                .setMessage("Usunąć zapisane logi z telefonu?")
                .setPositiveButton("Usuń", (d, w) -> {
                    nauka.clear();
                    logLabel.run();
                })
                .setNegativeButton("Anuluj", null)
                .show());
        LinearLayout logRow = new LinearLayout(this);
        logRow.setOrientation(LinearLayout.HORIZONTAL);
        logRow.addView(sendLogs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 2));
        logRow.addView(clearLogs, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1));
        box.addView(logRow, new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT));

        Button refresh = new Button(this);
        refresh.setAllCaps(false);
        refresh.setText("Odśwież zakładkę „➕ Do banera”");
        refresh.setOnClickListener(v -> {
            prefs.edit().remove("bookmarklet").apply();
            panel.loadUrl(PANEL_URL);
            toast("Pobiorę ją ponownie z panelu");
        });
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = dp(12);
        box.addView(refresh, lp);

        Button upd = new Button(this);
        upd.setAllCaps(false);
        upd.setText("Sprawdź aktualizacje");
        upd.setOnClickListener(v -> checkUpdate(true));
        LinearLayout.LayoutParams lp2 = new LinearLayout.LayoutParams(-1, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp2.topMargin = dp(6);
        box.addView(upd, lp2);

        TextView ver = new TextView(this);
        String bm = prefs.getString("bookmarklet", null) != null ? "pobrana" : "jeszcze nie pobrana (otwórz Panel po zalogowaniu)";
        String vn = "";
        try {
            vn = getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception ignored) {
        }
        ver.setText("Zakładka: " + bm + "\nWersja " + vn);
        ver.setTextSize(12);
        ver.setTextColor(0xFF999999);
        ver.setPadding(0, dp(10), 0, 0);
        box.addView(ver);

        ScrollView sv = new ScrollView(this);
        sv.addView(box);
        new AlertDialog.Builder(this)
                .setTitle("Ustawienia")
                .setView(sv)
                .setPositiveButton("Gotowe", null)
                .show();
    }

    // ---------------------------------------------------------------- aktualizacje (GitHub Releases)

    String myVersion() {
        try {
            return getPackageManager().getPackageInfo(getPackageName(), 0).versionName;
        } catch (Exception e) {
            return "0";
        }
    }

    /** -1, 0, 1 – porównanie wersji typu 1.2.0 (brakujące części = 0, litery pomijane). */
    static int compareVersions(String a, String b) {
        String[] x = a.replaceAll("[^0-9.]", "").split("\\."), y = b.replaceAll("[^0-9.]", "").split("\\.");
        for (int i = 0; i < Math.max(x.length, y.length); i++) {
            long p = i < x.length && !x[i].isEmpty() ? Long.parseLong(x[i]) : 0;
            long q = i < y.length && !y[i].isEmpty() ? Long.parseLong(y[i]) : 0;
            if (p != q) return p < q ? -1 : 1;
        }
        return 0;
    }

    /** Sprawdza najnowsze wydanie na GitHubie. Automatycznie co 12 h, ręcznie z Ustawień. */
    void checkUpdate(boolean manual) {
        long now = System.currentTimeMillis();
        if (!manual && now - prefs.getLong("updChecked", 0) < UPDATE_EVERY_MS) return;
        prefs.edit().putLong("updChecked", now).apply();
        if (manual) toast("Sprawdzam…");
        new Thread(() -> {
            String tag = null, notes = "";
            try {
                HttpURLConnection c = (HttpURLConnection) new URL(RELEASES_API).openConnection();
                c.setConnectTimeout(10000);
                c.setReadTimeout(10000);
                c.setRequestProperty("Accept", "application/vnd.github+json");
                c.setRequestProperty("User-Agent", "DoBanera-Android");
                if (c.getResponseCode() == 200) {
                    ByteArrayOutputStream out = new ByteArrayOutputStream();
                    try (InputStream in = c.getInputStream()) {
                        byte[] buf = new byte[8192];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    }
                    JSONObject j = new JSONObject(out.toString("UTF-8"));
                    tag = j.optString("tag_name", null);
                    notes = j.optString("body", "");
                }
                c.disconnect();
            } catch (Exception ignored) {
            }
            final String t = tag, body = notes;
            h.post(() -> onUpdateInfo(t, body, manual));
        }).start();
    }

    void onUpdateInfo(String tag, String notes, boolean manual) {
        if (isFinishing()) return;
        if (tag == null) {
            if (manual) toast("Nie udało się sprawdzić – brak internetu albo GitHub nie odpowiada");
            return;
        }
        String latest = tag.replaceFirst("^[vV]", ""), mine = myVersion();
        if (compareVersions(latest, mine) <= 0) {
            if (manual) toast("Masz najnowszą wersję (" + mine + ")");
            return;
        }
        if (!manual && tag.equals(prefs.getString("updSkip", ""))) return;
        String msg = "Dostępna jest wersja " + latest + " (masz " + mine + ").";
        notes = notes.replaceAll("(?m)^\\*\\*Full Changelog\\*\\*.*$", "").replaceAll("##+ ?", "").trim();
        if (!notes.isEmpty()) msg += "\n\nCo nowego:\n" + (notes.length() > 600 ? notes.substring(0, 600) + "…" : notes);
        msg += "\n\nPo pobraniu otwórz plik DoBanera.apk i zainstaluj – ustawienia i logowanie zostaną.";
        new AlertDialog.Builder(this)
                .setTitle("Nowa wersja aplikacji")
                .setMessage(msg)
                .setPositiveButton("Pobierz", (d, w) -> startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(APK_URL))))
                .setNegativeButton("Później", null)
                .setNeutralButton("Pomiń tę wersję", (d, w) -> prefs.edit().putString("updSkip", tag).apply())
                .show();
    }

    // ---------------------------------------------------------------- pomocnicze

    void markHandled(String link) {
        prefs.edit().putString("lastLink", link).apply();
    }

    void cancel(Runnable r) {
        if (r != null) h.removeCallbacks(r);
    }

    String readClipboard() {
        try {
            ClipData c = clipboard.getPrimaryClip();
            if (c == null || c.getItemCount() == 0) return null;
            CharSequence t = c.getItemAt(0).coerceToText(this);
            return t == null ? null : t.toString();
        } catch (Exception e) {
            return null;
        }
    }

    static String extractAllegroLink(String text) {
        if (text == null) return null;
        Matcher m = URL_RE.matcher(text);
        while (m.find()) {
            String url = m.group().replaceAll("[.,;)]+$", "");
            String host = Uri.parse(url).getHost();
            if (host != null && (host.equals("allegro.pl") || host.endsWith(".allegro.pl"))) return url;
        }
        return null;
    }

    static String offerId(String url) {
        if (url == null) return null;
        Matcher m = OFFER_ID_RE.matcher(url);
        return m.find() ? m.group(1) : null;
    }

    static String stripQuery(String url) {
        int i = url.indexOf('?');
        if (i < 0) i = url.indexOf('#');
        return i < 0 ? url : url.substring(0, i);
    }

    static String shorten(String s) {
        return s.length() > 90 ? s.substring(0, 87) + "…" : s;
    }

    /** Wynik evaluateJavascript to JSON – zamienia "\"tekst\"" na tekst. */
    static String jsString(String v) {
        if (v == null || v.equals("null")) return null;
        try {
            return new org.json.JSONTokener(v).nextValue().toString();
        } catch (Exception e) {
            return null;
        }
    }

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show();
    }

    // ---------------------------------------------------------------- JavaScript

    /** navigator.clipboard.writeText w WebView bywa zablokowane – przekazujemy tekst do Androida. */
    static final String JS_CLIPBOARD_HOOK =
            "(function(){if(window.__doBanera)return;window.__doBanera=1;try{var c=navigator.clipboard;" +
            "if(c){c.writeText=function(t){try{DoBaneraBridge.copy(String(t))}catch(e){}return Promise.resolve()}}}catch(e){}})()";

    /** Kod zakładki „➕ Do banera” z panelu (link javascript:...). */
    static final String JS_FIND_BOOKMARKLET =
            "(function(){var a=[].slice.call(document.querySelectorAll('a[href^=\"javascript:\"]'));" +
            "var b=a.filter(function(x){return /banera/i.test(x.textContent)})[0]||a[0];if(!b)return '';" +
            "var h=b.getAttribute('href').slice(11);try{return decodeURIComponent(h)}catch(e){return h}})()";

    /** Tytuł, cena, zdjęcie z oferty Allegro (JSON-LD → meta → nagłówek). */
    static final String JS_SCRAPE =
            "(function(){var o={title:'',price:'',image:''};" +
            "function m(p){var e=document.querySelector('meta[property=\"'+p+'\"],meta[name=\"'+p+'\"],meta[itemprop=\"'+p+'\"]');return e?(e.getAttribute('content')||''):''}" +
            "[].forEach.call(document.querySelectorAll('script[type=\"application/ld+json\"]'),function(s){try{var d=JSON.parse(s.textContent);" +
            "[].concat(d['@graph']||d).forEach(function(x){if(!x||!/Product/.test(String(x['@type'])))return;" +
            "o.title=o.title||x.name||'';var im=x.image;if(Array.isArray(im))im=im[0];if(im&&im.url)im=im.url;o.image=o.image||im||'';" +
            "var of=x.offers;if(Array.isArray(of))of=of[0];if(of&&!o.price)o.price=String(of.price||of.lowPrice||'')})}catch(e){}});" +
            "o.title=o.title||m('og:title')||((document.querySelector('h1')||{}).textContent)||document.title;" +
            "o.image=o.image||m('og:image');o.price=o.price||m('price')||m('product:price:amount');" +
            "o.title=String(o.title).replace(/\\s*[-|–]\\s*Allegro.*$/i,'').replace(/\\s+/g,' ').trim();" +
            "var n=parseFloat(String(o.price).replace(/\\s/g,'').replace(',','.'));" +
            "if(!isNaN(n))o.price=n.toFixed(2).replace('.',',').replace(/\\B(?=(\\d{3})+(?!\\d))/g,' ')+' zł';" +
            "return o})()";

    /** Klika „Dodaj ofertę” – tylko w formularzu z polem zdjęcia i z linkiem do Allegro. */
    static final String JS_SUBMIT =
            "(function(){var f=[].slice.call(document.forms).filter(function(f){return f.querySelector('input[name=image]')})[0];" +
            "if(!f)return 'noform';" +
            "var has=[].slice.call(f.querySelectorAll('input,textarea')).some(function(e){return /allegro\\./i.test(e.value||'')&&!/image|zdj|img/i.test(e.name||'')});" +
            "if(!has)return 'empty';" +
            "var b=f.querySelector('button[type=submit],input[type=submit],button:not([type])');" +
            "if(f.requestSubmit)f.requestSubmit(b||undefined);else if(b)b.click();else f.submit();return 'ok'})()";

    /** Wypełnia formularz „Dodaj ofertę” w panelu (pola rozpoznawane po nazwie / etykiecie). */
    static final String JS_FILL =
            "function(d){var fs=[].slice.call(document.forms);" +
            "var f=fs.filter(function(f){return f.querySelector('input[name=image]')})[0]||" +
            "fs.filter(function(f){return !f.querySelector('input[type=password]')&&f.querySelectorAll('input,textarea').length>=3})[0];" +
            "if(!f)return 'noform';" +
            "function key(e){var l='';if(e.id){var lb=document.querySelector('label[for=\"'+e.id+'\"]');if(lb)l=lb.textContent}" +
            "if(!l&&e.closest('label'))l=e.closest('label').textContent;var p=e.previousElementSibling;if(!l&&p&&p.tagName==='LABEL')l=p.textContent;" +
            "return ((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+l).toLowerCase()}" +
            "var els=[].slice.call(f.querySelectorAll('input,textarea')).filter(function(e){return !/^(hidden|submit|button|checkbox|radio|file|password)$/i.test(e.type)});" +
            "var used=[];function set(e,v){var pr=e.tagName==='TEXTAREA'?HTMLTextAreaElement.prototype:HTMLInputElement.prototype;" +
            "Object.getOwnPropertyDescriptor(pr,'value').set.call(e,v);e.dispatchEvent(new Event('input',{bubbles:true}));" +
            "e.dispatchEvent(new Event('change',{bubbles:true}));e.style.outline='2px solid #ff5a00';used.push(e)}" +
            "function put(re,v,not){if(!v)return false;for(var i=0;i<els.length;i++){var e=els[i],k=key(e);" +
            "if(used.indexOf(e)<0&&re.test(k)&&!(not&&not.test(k))){set(e,v);return true}}return false}" +
            "put(/image|zdj|img|foto|obraz/,d.image);" +
            "if(!put(/link|url|share|adres/,d.link,/image|zdj|img|foto/)){var e0=els.filter(function(e){return used.indexOf(e)<0&&!e.value})[0];if(e0)set(e0,d.link)}" +
            "put(/tytu|title|nazwa/,d.title);put(/cen|price/,d.price);" +
            "f.scrollIntoView({block:'start'});return 'ok'}";
}
