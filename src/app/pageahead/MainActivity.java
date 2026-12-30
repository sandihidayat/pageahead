package app.pageahead;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.net.ConnectivityManager;
import android.net.Network;
import android.net.NetworkCapabilities;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Iterator;
import java.util.List;
import java.util.Locale;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * PageAhead: a small offline-first chapter reader.
 * Reads in a WebView, prefetches the next chapters in a second hidden
 * WebView, saves each as an .mht archive in a per-title folder, and
 * intercepts Next/Prev taps so downloaded chapters open offline.
 * Cloudflare challenges are completed manually in the visible reader;
 * the prefetch queue pauses and resumes around them.
 */
public class MainActivity extends Activity {

    // ---- palette (dark, easy on the eyes) ----
    static final int BG = 0xFF12141C;
    static final int CARD = 0xFF1C1F2B;
    static final int CARD2 = 0xFF262B3D;
    static final int TEXT = 0xFFF0F2F8;
    static final int MUTED = 0xFF9AA3B8;
    static final int ACCENT = 0xFFFF7A1A;
    static final int GREEN = 0xFF3ECF7A;
    static final int RED = 0xFFFF5A5A;

    static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/126.0.0.0 Safari/537.36";

    final Handler handler = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;

    // settings
    int pagesAhead = 5;
    boolean wifiOnly = false;
    boolean deleteBehind = false;
    boolean desktopUa = false;

    // views
    FrameLayout root;
    LinearLayout libraryView;
    LinearLayout readerView;
    LinearLayout listContainer;
    EditText urlInput;
    TextView readerTitle;
    TextView statusBar;
    LinearLayout queuePanel;
    TextView queueText;
    Button pauseBtn;
    WebView reader;
    WebView loader;

    // current title / page
    Title cur;
    String currentUrl = "";
    String currentNext = "";
    String currentPrev = "";
    boolean currentIsLocal = false;

    // prefetch state
    boolean downloading = false;
    boolean paused = false;
    boolean verifyNeeded = false;
    String downloadingUrl = "";
    String verifyUrl = "";
    String returnAfterVerify = "";
    String guessFromUrl = "";
    int dlImgs = 0;
    int dlImgsDone = 0;
    String statusNote = "";
    int readerPollToken = 0;
    int loaderPollToken = 0;

    static class Title {
        File dir;
        JSONObject meta = new JSONObject();
        JSONObject index = new JSONObject(); // url -> page object
        String title() { return meta.optString("title", dir.getName()); }
        String prefix() { return meta.optString("prefix", ""); }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        pagesAhead = prefs.getInt("pagesAhead", 5);
        wifiOnly = prefs.getBoolean("wifiOnly", false);
        deleteBehind = prefs.getBoolean("deleteBehind", false);
        desktopUa = prefs.getBoolean("desktopUa", false);

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        buildLibrary();
        buildReader();
        root.addView(libraryView);
        root.addView(readerView);
        readerView.setVisibility(View.GONE);
        setContentView(root);

        refreshLibrary();
        handleIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleIntent(intent);
    }

    void handleIntent(Intent intent) {
        if (intent == null) return;
        String shared = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            shared = intent.getData().toString();
        }
        if (shared != null) {
            Matcher m = Pattern.compile("https?://[^\\s]+").matcher(shared);
            if (m.find()) openUrl(m.group(), false);
        }
    }

    // ------------------------------------------------------------------ UI

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    GradientDrawable rounded(int color, int radiusDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(radiusDp));
        return g;
    }

    TextView text(String s, int sp, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(sp);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    Button button(String label, int bg, int fg) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(fg);
        b.setTextSize(14);
        b.setAllCaps(false);
        b.setBackground(rounded(bg, 10));
        b.setPadding(dp(14), dp(8), dp(14), dp(8));
        return b;
    }

    void buildLibrary() {
        libraryView = new LinearLayout(this);
        libraryView.setOrientation(LinearLayout.VERTICAL);
        libraryView.setPadding(dp(16), dp(16), dp(16), dp(16));

        TextView h = text("PageAhead", 26, TEXT, true);
        libraryView.addView(h);
        TextView sub = text("Read now, next chapters download ahead for offline.", 13, MUTED, false);
        sub.setPadding(0, dp(2), 0, dp(14));
        libraryView.addView(sub);

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        urlInput = new EditText(this);
        urlInput.setHint("Paste a title or chapter URL");
        urlInput.setHintTextColor(MUTED);
        urlInput.setTextColor(TEXT);
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setBackground(rounded(CARD, 10));
        urlInput.setPadding(dp(12), dp(10), dp(12), dp(10));
        row.addView(urlInput, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button open = button("Open", ACCENT, Color.WHITE);
        LinearLayout.LayoutParams op = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        op.leftMargin = dp(8);
        row.addView(open, op);
        open.setOnClickListener(v -> {
            String u = urlInput.getText().toString().trim();
            if (u.isEmpty()) { toast("Paste a URL first"); return; }
            if (!u.startsWith("http")) u = "https://" + u;
            urlInput.setText("");
            openUrl(u, false);
        });
        libraryView.addView(row);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(10), 0, dp(6));
        TextView libLabel = text("Library", 16, TEXT, true);
        row2.addView(libLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button settings = button("Settings", CARD2, TEXT);
        settings.setOnClickListener(v -> showSettings());
        row2.addView(settings);
        libraryView.addView(row2);

        ScrollView scroll = new ScrollView(this);
        listContainer = new LinearLayout(this);
        listContainer.setOrientation(LinearLayout.VERTICAL);
        scroll.addView(listContainer);
        libraryView.addView(scroll, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    void buildReader() {
        readerView = new LinearLayout(this);
        readerView.setOrientation(LinearLayout.VERTICAL);

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(8), dp(6), dp(8), dp(6));
        bar.setBackgroundColor(CARD);

        Button lib = button("Library", CARD2, TEXT);
        lib.setOnClickListener(v -> showLibrary());
        bar.addView(lib);

        readerTitle = text("", 14, TEXT, true);
        readerTitle.setSingleLine(true);
        readerTitle.setPadding(dp(10), 0, dp(6), 0);
        bar.addView(readerTitle, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));

        Button prev = button("‹ Prev", CARD2, TEXT);
        prev.setOnClickListener(v -> {
            if (!currentPrev.isEmpty()) openUrl(currentPrev, false);
            else toast("No previous chapter link found");
        });
        bar.addView(prev);
        Button next = button("Next ›", ACCENT, Color.WHITE);
        LinearLayout.LayoutParams np = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        np.leftMargin = dp(6);
        bar.addView(next, np);
        next.setOnClickListener(v -> {
            if (!currentNext.isEmpty()) openUrl(currentNext, false);
            else toast("No next chapter link found yet");
        });
        Button refresh = button("↻", CARD2, TEXT);
        LinearLayout.LayoutParams rp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        rp.leftMargin = dp(6);
        bar.addView(refresh, rp);
        refresh.setOnClickListener(v -> {
            if (!currentUrl.isEmpty()) openUrl(currentUrl, true);
        });
        readerView.addView(bar);

        statusBar = text("", 13, TEXT, false);
        statusBar.setPadding(dp(12), dp(7), dp(12), dp(7));
        statusBar.setBackgroundColor(0xFF1A2A1E);
        statusBar.setOnClickListener(v -> {
            if (verifyNeeded) {
                // Bring the challenge into the visible reader to verify manually,
                // then return to the chapter that was being read.
                verifyNeeded = false;
                returnAfterVerify = currentUrl;
                openUrl(verifyUrl, true);
            } else {
                queuePanel.setVisibility(
                        queuePanel.getVisibility() == View.VISIBLE ? View.GONE : View.VISIBLE);
                updateStatus();
            }
        });
        readerView.addView(statusBar);

        queuePanel = new LinearLayout(this);
        queuePanel.setOrientation(LinearLayout.VERTICAL);
        queuePanel.setPadding(dp(12), dp(8), dp(12), dp(10));
        queuePanel.setBackgroundColor(CARD);
        queuePanel.setVisibility(View.GONE);
        queueText = text("", 13, MUTED, false);
        queuePanel.addView(queueText);
        pauseBtn = button("Pause downloads", CARD2, TEXT);
        LinearLayout.LayoutParams pp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        pp.topMargin = dp(8);
        queuePanel.addView(pauseBtn, pp);
        pauseBtn.setOnClickListener(v -> {
            paused = !paused;
            if (!paused) ensurePrefetch();
            updateStatus();
        });
        readerView.addView(queuePanel);

        FrameLayout stack = new FrameLayout(this);
        loader = makeWebView(true);
        loader.setAlpha(0f);
        stack.addView(loader, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reader = makeWebView(false);
        stack.addView(reader, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        readerView.addView(stack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    WebView makeWebView(boolean isLoader) {
        WebView w = new WebView(this);
        WebSettings s = w.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setAllowFileAccess(true);
        s.setAllowContentAccess(true);
        s.setLoadWithOverviewMode(true);
        s.setUseWideViewPort(true);
        s.setBuiltInZoomControls(true);
        s.setDisplayZoomControls(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(false);
        s.setMediaPlaybackRequiresUserGesture(true);
        if (desktopUa) s.setUserAgentString(DESKTOP_UA);
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);
        w.setWebChromeClient(new WebChromeClient());
        w.setWebViewClient(isLoader ? new LoaderClient() : new ReaderClient());
        return w;
    }

    void applyUserAgent() {
        String ua = desktopUa ? DESKTOP_UA : null;
        // null restores the default WebView UA; both views must match so a
        // Cloudflare clearance earned in one is accepted by the other.
        reader.getSettings().setUserAgentString(ua);
        loader.getSettings().setUserAgentString(ua);
    }

    // ------------------------------------------------------------- storage

    File libraryRoot() {
        File ext = getExternalFilesDir(null);
        File base = ext != null ? ext : getFilesDir();
        File root = new File(base, "library");
        if (!root.exists()) root.mkdirs();
        return root;
    }

    String readFile(File f) {
        try (FileInputStream in = new FileInputStream(f)) {
            byte[] buf = new byte[(int) f.length()];
            int off = 0, n;
            while ((n = in.read(buf, off, buf.length - off)) > 0) off += n;
            return new String(buf, 0, off, StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        }
    }

    void writeFile(File f, String content) {
        try (FileOutputStream out = new FileOutputStream(f)) {
            out.write(content.getBytes(StandardCharsets.UTF_8));
        } catch (Exception ignored) { }
    }

    Title loadTitle(File dir) {
        Title t = new Title();
        t.dir = dir;
        String meta = readFile(new File(dir, "meta.json"));
        String index = readFile(new File(dir, "index.json"));
        try { if (meta != null) t.meta = new JSONObject(meta); } catch (Exception ignored) { }
        try { if (index != null) t.index = new JSONObject(index); } catch (Exception ignored) { }
        return t;
    }

    void saveTitle(Title t) {
        if (t == null) return;
        try {
            t.meta.put("updated", System.currentTimeMillis());
            writeFile(new File(t.dir, "meta.json"), t.meta.toString());
            writeFile(new File(t.dir, "index.json"), t.index.toString());
        } catch (Exception ignored) { }
    }

    List<Title> allTitles() {
        List<Title> out = new ArrayList<>();
        File[] dirs = libraryRoot().listFiles();
        if (dirs != null) {
            for (File d : dirs) if (d.isDirectory()) out.add(loadTitle(d));
        }
        Collections.sort(out, (a, b) -> Long.compare(
                b.meta.optLong("updated", 0), a.meta.optLong("updated", 0)));
        return out;
    }

    long folderSize(File dir) {
        long total = 0;
        File[] files = dir.listFiles();
        if (files != null) for (File f : files) if (f.isFile()) total += f.length();
        return total;
    }

    String fmtSize(long bytes) {
        if (bytes < 1024) return bytes + " B";
        if (bytes < 1024 * 1024) return String.format(Locale.US, "%.0f KB", bytes / 1024.0);
        if (bytes < 1024L * 1024 * 1024)
            return String.format(Locale.US, "%.1f MB", bytes / 1048576.0);
        return String.format(Locale.US, "%.2f GB", bytes / 1073741824.0);
    }

    int downloadedCount(Title t) {
        int n = 0;
        Iterator<String> keys = t.index.keys();
        while (keys.hasNext()) {
            JSONObject p = t.index.optJSONObject(keys.next());
            if (p != null && new File(t.dir, p.optString("file")).exists()) n++;
        }
        return n;
    }

    void refreshLibrary() {
        listContainer.removeAllViews();
        List<Title> titles = allTitles();
        if (titles.isEmpty()) {
            TextView empty = text(
                    "No titles yet.\n\nPaste a title or chapter URL above, or share one "
                            + "from your browser into PageAhead. A folder is created per title, "
                            + "and the next chapters download ahead while you read.",
                    14, MUTED, false);
            empty.setPadding(dp(4), dp(16), dp(4), dp(4));
            listContainer.addView(empty);
            return;
        }
        for (Title t : titles) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(CARD, 14));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = dp(8);
            card.setLayoutParams(cp);

            boolean active = cur != null && cur.dir.equals(t.dir) && downloading;
            TextView name = text(t.title() + (active ? "   ⬇" : ""), 16, TEXT, true);
            card.addView(name);
            String last = t.meta.optString("lastChapter", "");
            String sub = downloadedCount(t) + " chapters downloaded · " + fmtSize(folderSize(t.dir))
                    + (last.isEmpty() ? "" : " · last read: chapter " + last)
                    + (active ? " · downloading…" : "");
            TextView subTv = text(sub, 13, MUTED, false);
            subTv.setPadding(0, dp(3), 0, 0);
            card.addView(subTv);

            card.setOnClickListener(v -> {
                String lastUrl = t.meta.optString("lastUrl", t.prefix());
                if (!lastUrl.isEmpty()) openUrl(lastUrl, false);
            });
            card.setOnLongClickListener(v -> {
                showTitleMenu(t);
                return true;
            });
            listContainer.addView(card);
        }
    }

    void showTitleMenu(Title t) {
        new AlertDialog.Builder(this)
                .setTitle(t.title())
                .setItems(new String[]{"Rename", "Delete folder"}, (d, which) -> {
                    if (which == 0) {
                        EditText input = new EditText(this);
                        input.setText(t.title());
                        input.setTextColor(TEXT);
                        new AlertDialog.Builder(this)
                                .setTitle("Rename")
                                .setView(input)
                                .setPositiveButton("Save", (d2, w2) -> {
                                    try {
                                        t.meta.put("title", input.getText().toString().trim());
                                        t.meta.put("titleLocked", true);
                                    } catch (Exception ignored) { }
                                    saveTitle(t);
                                    refreshLibrary();
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    } else {
                        new AlertDialog.Builder(this)
                                .setTitle("Delete this folder?")
                                .setMessage("All downloaded chapters of \"" + t.title()
                                        + "\" will be removed.")
                                .setPositiveButton("Delete", (d2, w2) -> {
                                    deleteRecursive(t.dir);
                                    if (cur != null && cur.dir.equals(t.dir)) cur = null;
                                    refreshLibrary();
                                })
                                .setNegativeButton("Cancel", null)
                                .show();
                    }
                })
                .show();
    }

    void deleteRecursive(File f) {
        if (f.isDirectory()) {
            File[] kids = f.listFiles();
            if (kids != null) for (File k : kids) deleteRecursive(k);
        }
        f.delete();
    }

    void showLibrary() {
        readerView.setVisibility(View.GONE);
        libraryView.setVisibility(View.VISIBLE);
        refreshLibrary();
    }

    void showReader() {
        libraryView.setVisibility(View.GONE);
        readerView.setVisibility(View.VISIBLE);
    }

    // ----------------------------------------------------------- URL logic

    String normalize(String url) {
        if (url == null) return "";
        String u = url.trim();
        int hash = u.indexOf('#');
        if (hash >= 0) u = u.substring(0, hash);
        try {
            Uri uri = Uri.parse(u);
            String scheme = uri.getScheme() == null ? "https" : uri.getScheme().toLowerCase(Locale.US);
            String host = uri.getHost() == null ? "" : uri.getHost().toLowerCase(Locale.US);
            String path = uri.getPath() == null ? "/" : uri.getPath();
            if (path.length() > 1 && path.endsWith("/")) path = path.substring(0, path.length() - 1);
            String q = uri.getQuery();
            return scheme + "://" + host + path + (q == null || q.isEmpty() ? "" : "?" + q);
        } catch (Exception e) {
            return u;
        }
    }

    /** Title-folder prefix for a URL, e.g. https://site/webtoon/some-slug */
    String prefixOf(String url) {
        Uri uri = Uri.parse(normalize(url));
        List<String> seg = uri.getPathSegments();
        String base = uri.getScheme() + "://" + uri.getHost();
        String[] markers = {"webtoon", "manga", "manhwa", "manhua", "comic", "comics",
                "series", "title", "book", "novel", "read"};
        for (int i = 0; i + 1 < seg.size(); i++) {
            for (String m : markers) {
                if (seg.get(i).equalsIgnoreCase(m)) {
                    return base + "/" + seg.get(i) + "/" + seg.get(i + 1);
                }
            }
        }
        for (int i = 0; i < seg.size(); i++) {
            if (chapterLabel(seg.get(i)) != null && i > 0) {
                StringBuilder sb = new StringBuilder(base);
                for (int j = 0; j < i; j++) sb.append("/").append(seg.get(j));
                return sb.toString();
            }
        }
        if (!seg.isEmpty()) return base + "/" + seg.get(0);
        return base;
    }

    String slugOf(String prefix) {
        Uri uri = Uri.parse(prefix);
        List<String> seg = uri.getPathSegments();
        return seg.isEmpty() ? uri.getHost() : seg.get(seg.size() - 1);
    }

    String prettifySlug(String slug) {
        String s = slug.replace('-', ' ').replace('_', ' ').trim();
        StringBuilder sb = new StringBuilder();
        for (String w : s.split("\\s+")) {
            if (w.isEmpty()) continue;
            if (sb.length() > 0) sb.append(' ');
            sb.append(Character.toUpperCase(w.charAt(0)));
            if (w.length() > 1) sb.append(w.substring(1));
        }
        return sb.length() == 0 ? slug : sb.toString();
    }

    /** "chapter-24-5" -> "24.5", "chapter-0" -> "0", else null. */
    String chapterLabel(String segmentOrUrl) {
        if (segmentOrUrl == null) return null;
        Matcher m = Pattern.compile("(?i)chapter[-_/]?(\\d+)(?:[-.](\\d+))?")
                .matcher(segmentOrUrl);
        if (!m.find()) {
            m = Pattern.compile("(?i)(?:^|[-_/])ch[-_]?(\\d+)(?:[-.](\\d+))?(?:$|[-_/])")
                    .matcher(segmentOrUrl);
            if (!m.find()) return null;
        }
        return m.group(2) == null ? m.group(1) : m.group(1) + "." + m.group(2);
    }

    double chapterNum(String label) {
        try { return label == null ? -1 : Double.parseDouble(label); }
        catch (Exception e) { return -1; }
    }

    boolean isChapterUrl(String url) {
        return chapterLabel(Uri.parse(normalize(url)).getPath()) != null;
    }

    Title titleForUrl(String url) {
        String prefix = prefixOf(url);
        for (Title t : allTitles()) {
            if (prefix.equals(t.prefix())) return t;
        }
        String slug = slugOf(prefix).replaceAll("[^A-Za-z0-9._-]", "-");
        String hash = String.format(Locale.US, "%06x", prefix.hashCode() & 0xFFFFFF);
        File dir = new File(libraryRoot(), slug + "-" + hash);
        dir.mkdirs();
        Title t = loadTitle(dir);
        try {
            t.meta.put("prefix", prefix);
            t.meta.put("title", prettifySlug(slugOf(prefix)));
            t.meta.put("created", System.currentTimeMillis());
        } catch (Exception ignored) { }
        saveTitle(t);
        return t;
    }

    JSONObject pageEntry(Title t, String url) {
        if (t == null) return null;
        JSONObject p = t.index.optJSONObject(normalize(url));
        if (p == null) return null;
        File f = new File(t.dir, p.optString("file"));
        return f.exists() && f.length() > 0 ? p : null;
    }

    String cleanTitle(String pageTitle) {
        if (pageTitle == null) return "";
        String s = pageTitle.trim();
        s = s.split("\\s*[|–—]\\s*")[0].trim();
        s = s.replaceAll("(?i)^read\\s+", "");
        s = s.replaceAll("(?i)[-–—:]?\\s*chapter\\s*[\\d.]+.*$", "").trim();
        s = s.replaceAll("(?i)\\s+(online|manhwa|manga|webtoon)$", "").trim();
        return s;
    }

    // ------------------------------------------------------------ page JS

    static final String EXTRACT_JS =
            "(function(){try{"
            + "var A=[].slice.call(document.querySelectorAll('a[href]'));"
            + "function abs(h){try{return new URL(h,location.href).href}catch(e){return ''}}"
            + "function pick(re){var best='',bs=-1;"
            + "for(var i=0;i<A.length;i++){var a=A[i];"
            + "if(/disabled/i.test(a.className||''))continue;"
            + "var img=a.querySelector('img');"
            + "var t=((a.innerText||'')+' '+(a.className||'')+' '+(a.id||'')+' '"
            + "+(a.getAttribute('aria-label')||'')+' '+(a.title||'')+' '+(a.rel||'')+' '"
            + "+(img?(img.alt||''):'' )).trim();"
            + "if(!re.test(t))continue;"
            + "var h=abs(a.getAttribute('href'));"
            + "if(!h||h.indexOf('http')!==0||h===location.href)continue;"
            + "var s=0;if(t.length<50)s+=2;if(/chapter/i.test(h))s+=3;"
            + "if(a.rel==='next'||a.rel==='prev')s+=5;"
            + "if(s>bs){bs=s;best=h}}return best}"
            + "var next='',prev='';"
            + "var ln=document.querySelector('link[rel=\"next\"]');"
            + "if(ln)next=abs(ln.getAttribute('href'));"
            + "var lp=document.querySelector('link[rel=\"prev\"]');"
            + "if(lp)prev=abs(lp.getAttribute('href'));"
            + "if(!next)next=pick(/(^|\\s)(next|next chapter|next page)(\\s|$)|›|»|→/i);"
            + "if(!prev)prev=pick(/(^|\\s)(prev|previous|prev chapter|previous chapter)(\\s|$)|‹|«|←/i);"
            + "var imgs=document.querySelectorAll('img'),done=0;"
            + "for(var j=0;j<imgs.length;j++){if(imgs[j].complete&&imgs[j].naturalWidth>0)done++}"
            + "var title=document.title||'';"
            + "var body=(document.body?document.body.innerText:'').slice(0,3000);"
            + "var ch=/just a moment|attention required|checking your browser|verify you are human|"
            + "are you a robot|cloudflare/i.test(title)"
            + "||/verify you are human|checking your browser|needs to review the security|"
            + "enable javascript and cookies/i.test(body)"
            + "||!!document.querySelector('#challenge-form,.cf-challenge,#cf-challenge-running,"
            + "iframe[src*=\"challenges.cloudflare.com\"]');"
            + "return JSON.stringify({title:title,next:next,prev:prev,challenge:ch,"
            + "imgs:imgs.length,done:done});"
            + "}catch(e){return JSON.stringify({error:String(e)})}})()";

    static String forceImagesJs(boolean scroll) {
        return "(function(){try{"
                + "document.querySelectorAll('img').forEach(function(im){"
                + "var s=im.getAttribute('data-src')||im.getAttribute('data-lazy-src')"
                + "||im.getAttribute('data-original')||im.getAttribute('data-srcset');"
                + "if(s&&(!im.src||im.src.indexOf('data:')===0)){im.src=s.trim().split(' ')[0]}"
                + "im.loading='eager';im.classList.remove('lazy','lazyload','lazy-loaded');});"
                + (scroll
                    ? "window.scrollTo(0,document.body?document.body.scrollHeight:0);"
                    : "")
                + "return 1}catch(e){return 0}})()";
    }

    interface ExtractCallback { void onResult(JSONObject info); }

    void extract(WebView w, ExtractCallback cb) {
        w.evaluateJavascript(EXTRACT_JS, value -> {
            JSONObject info = new JSONObject();
            try {
                if (value != null && !"null".equals(value)) {
                    // evaluateJavascript returns a JSON-encoded string.
                    String inner = new org.json.JSONTokener(value).nextValue().toString();
                    info = new JSONObject(inner);
                }
            } catch (Exception ignored) { }
            cb.onResult(info);
        });
    }

    // -------------------------------------------------------------- reader

    void openUrl(String url, boolean forceLive) {
        String u = normalize(url);
        if (!u.startsWith("http")) return;
        Title t = titleForUrl(u);
        // Switching titles stops the old queue; it resumes from the new page.
        if (cur == null || !cur.dir.equals(t.dir)) {
            downloading = false;
            loader.stopLoading();
            loaderPollToken++;
            verifyNeeded = false;
        }
        cur = t;
        currentUrl = u;
        currentNext = "";
        currentPrev = "";
        JSONObject p = pageEntry(cur, u);
        if (p != null) {
            currentNext = normalize(p.optString("next", ""));
            currentPrev = normalize(p.optString("prev", ""));
        }
        try {
            cur.meta.put("lastUrl", u);
            String label = chapterLabel(Uri.parse(u).getPath());
            if (label != null) cur.meta.put("lastChapter", label);
        } catch (Exception ignored) { }
        saveTitle(cur);
        showReader();
        updateReaderTitle();
        maybeDeleteBehind(u);

        if (p != null && !forceLive) {
            currentIsLocal = true;
            File f = new File(cur.dir, p.optString("file"));
            reader.loadUrl(Uri.fromFile(f).toString());
            statusNote = "";
            ensurePrefetch();
        } else {
            currentIsLocal = false;
            reader.loadUrl(u);
            statusNote = "Loading…";
        }
        updateStatus();
    }

    void updateReaderTitle() {
        if (cur == null) { readerTitle.setText(""); return; }
        String label = chapterLabel(Uri.parse(currentUrl).getPath());
        readerTitle.setText(cur.title() + (label == null ? "" : " · Ch. " + label));
    }

    void maybeDeleteBehind(String url) {
        if (!deleteBehind || cur == null) return;
        double curNum = chapterNum(chapterLabel(Uri.parse(url).getPath()));
        if (curNum < 0) return;
        List<String> remove = new ArrayList<>();
        Iterator<String> keys = cur.index.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject p = cur.index.optJSONObject(k);
            if (p == null) continue;
            double n = chapterNum(p.optString("chapter", null));
            if (n >= 0 && n < curNum - 1) {
                new File(cur.dir, p.optString("file")).delete();
                remove.add(k);
            }
        }
        for (String k : remove) cur.index.remove(k);
        if (!remove.isEmpty()) saveTitle(cur);
    }

    class ReaderClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String u = request.getUrl().toString();
            if (u.startsWith("http://") || u.startsWith("https://")) {
                openUrl(u, false);
                return true;
            }
            return true; // block intent:/market:/etc.
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (url == null) return;
            if (url.startsWith("file://")) {
                // Downloaded copy: read its Next/Prev links, then top up the buffer.
                extract(view, info -> {
                    if (!info.optString("next").isEmpty())
                        currentNext = normalize(info.optString("next"));
                    if (!info.optString("prev").isEmpty())
                        currentPrev = normalize(info.optString("prev"));
                    recordLinks(currentUrl, info);
                    ensurePrefetch();
                    updateStatus();
                });
            } else if (url.startsWith("http")) {
                String finalUrl = normalize(url);
                if (!finalUrl.equals(currentUrl) && isChapterUrl(finalUrl)) {
                    // Redirect landed on a chapter; adopt it as current.
                    currentUrl = finalUrl;
                    cur = titleForUrl(finalUrl);
                    try { cur.meta.put("lastUrl", finalUrl); } catch (Exception ignored) { }
                    saveTitle(cur);
                    updateReaderTitle();
                }
                pollReaderSave(finalUrl, ++readerPollToken, System.currentTimeMillis(), -1, 0);
            }
        }
    }

    /** Store next/prev/title learned from a page into its index entry. */
    void recordLinks(String url, JSONObject info) {
        if (cur == null) return;
        String u = normalize(url);
        JSONObject p = cur.index.optJSONObject(u);
        if (p == null) return;
        try {
            if (!info.optString("next").isEmpty()) p.put("next", normalize(info.optString("next")));
            if (!info.optString("prev").isEmpty()) p.put("prev", normalize(info.optString("prev")));
            cur.index.put(u, p);
            String cleaned = cleanTitle(info.optString("title"));
            if (cleaned.length() > 2 && !cur.meta.optBoolean("titleLocked", false)) {
                cur.meta.put("title", cleaned);
            }
        } catch (Exception ignored) { }
        saveTitle(cur);
        updateReaderTitle();
    }

    void pollReaderSave(String url, int token, long started, int lastDone, int stable) {
        if (token != readerPollToken) return;
        reader.evaluateJavascript(forceImagesJs(false), null);
        extract(reader, info -> {
            if (token != readerPollToken) return;
            if (info.optBoolean("challenge", false)) {
                statusNote = "Cloudflare verification — complete it above, then reading continues.";
                updateStatus();
                // Keep watching; once cleared, onPageFinished or this poll saves the page.
                handler.postDelayed(
                        () -> pollReaderSave(url, token, started, -1, 0), 1500);
                return;
            }
            if (!info.optString("next").isEmpty()) currentNext = normalize(info.optString("next"));
            if (!info.optString("prev").isEmpty()) currentPrev = normalize(info.optString("prev"));
            int imgs = info.optInt("imgs", 0);
            int done = info.optInt("done", 0);
            long elapsed = System.currentTimeMillis() - started;
            boolean settled = imgs == 0 || done >= imgs
                    || (done == lastDone && stable >= 3 && elapsed > 4000)
                    || elapsed > 40000;
            if (!settled) {
                int nextStable = done == lastDone ? stable + 1 : 0;
                handler.postDelayed(
                        () -> pollReaderSave(url, token, started, done, nextStable), 800);
                return;
            }
            statusNote = "";
            if (isChapterUrl(url)) {
                saveArchive(reader, url, info, ok -> {
                    if (!returnAfterVerify.isEmpty()
                            && !normalize(returnAfterVerify).equals(normalize(url))) {
                        String back = returnAfterVerify;
                        returnAfterVerify = "";
                        openUrl(back, false);
                    } else {
                        returnAfterVerify = "";
                        ensurePrefetch();
                        updateStatus();
                    }
                });
            } else {
                // Title/index page: learn the series name, wait for a chapter.
                String cleaned = cleanTitle(info.optString("title"));
                if (cleaned.length() > 2 && cur != null
                        && !cur.meta.optBoolean("titleLocked", false)) {
                    try { cur.meta.put("title", cleaned); } catch (Exception ignored) { }
                    saveTitle(cur);
                    updateReaderTitle();
                }
                statusNote = "Open a chapter to start downloading ahead.";
                updateStatus();
            }
        });
    }

    interface SaveCallback { void onDone(boolean ok); }

    void saveArchive(WebView w, String url, JSONObject info, SaveCallback cb) {
        if (cur == null) { cb.onDone(false); return; }
        String u = normalize(url);
        String label = chapterLabel(Uri.parse(u).getPath());
        String fileName = label != null
                ? "chapter-" + label + ".mht"
                : "page-" + String.format(Locale.US, "%08x", u.hashCode()) + ".mht";
        File tmp = new File(cur.dir, fileName + ".tmp.mht");
        File dest = new File(cur.dir, fileName);
        w.saveWebArchive(tmp.getAbsolutePath(), false, savedPath -> {
            boolean ok = savedPath != null && tmp.exists() && tmp.length() > 0;
            if (ok) {
                if (dest.exists()) dest.delete();
                ok = tmp.renameTo(dest);
            }
            if (ok) {
                try {
                    JSONObject p = new JSONObject();
                    p.put("file", fileName);
                    if (label != null) p.put("chapter", label);
                    p.put("title", info.optString("title"));
                    if (!info.optString("next").isEmpty())
                        p.put("next", normalize(info.optString("next")));
                    if (!info.optString("prev").isEmpty())
                        p.put("prev", normalize(info.optString("prev")));
                    p.put("size", dest.length());
                    p.put("savedAt", System.currentTimeMillis());
                    cur.index.put(u, p);
                    String cleaned = cleanTitle(info.optString("title"));
                    if (cleaned.length() > 2 && !cur.meta.optBoolean("titleLocked", false)) {
                        cur.meta.put("title", cleaned);
                    }
                } catch (Exception ignored) { }
                saveTitle(cur);
                updateReaderTitle();
            } else {
                tmp.delete();
            }
            cb.onDone(ok);
        });
    }

    // ------------------------------------------------------------- prefetch

    boolean onWifi() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
                    || caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET));
        } catch (Exception e) {
            return false;
        }
    }

    boolean online() {
        try {
            ConnectivityManager cm = (ConnectivityManager) getSystemService(CONNECTIVITY_SERVICE);
            Network n = cm.getActiveNetwork();
            if (n == null) return false;
            NetworkCapabilities caps = cm.getNetworkCapabilities(n);
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET);
        } catch (Exception e) {
            return false;
        }
    }

    /** Downloaded chapters contiguous ahead of current, and the next missing URL. */
    int aheadCount(String[] frontierOut) {
        int ahead = 0;
        String u = currentUrl;
        for (int i = 0; i < 100; i++) {
            JSONObject p = cur == null ? null : cur.index.optJSONObject(u);
            String nxt = p != null ? normalize(p.optString("next", ""))
                    : (u.equals(currentUrl) ? currentNext : "");
            if (nxt.isEmpty()) break;
            if (pageEntry(cur, nxt) != null) {
                ahead++;
                u = nxt;
            } else {
                if (frontierOut != null) frontierOut[0] = nxt;
                break;
            }
        }
        return ahead;
    }

    String guessNextUrl(String url) {
        Matcher m = Pattern.compile("(?i)(chapter[-_/])(\\d+)(?![-.]\\d)")
                .matcher(url);
        if (!m.find()) return "";
        int n = Integer.parseInt(m.group(2));
        return url.substring(0, m.start()) + m.group(1) + (n + 1) + url.substring(m.end());
    }

    void ensurePrefetch() {
        if (cur == null || downloading || paused || verifyNeeded) { updateStatus(); return; }
        if (!isChapterUrl(currentUrl)) { updateStatus(); return; }
        if (pagesAhead <= 0) { updateStatus(); return; }
        if (!online()) { statusNote = "Offline — reading downloaded chapters."; updateStatus(); return; }
        if (wifiOnly && !onWifi()) {
            statusNote = "Downloads paused — Wi-Fi only is on.";
            updateStatus();
            return;
        }
        String[] frontier = {""};
        int ahead = aheadCount(frontier);
        if (ahead >= pagesAhead) { statusNote = ""; updateStatus(); return; }
        String target = frontier[0];
        guessFromUrl = "";
        if (target.isEmpty()) {
            // No Next link known from the frontier page; try chapter N+1 and
            // validate it by its Prev link before keeping it.
            String base = currentUrl;
            for (int i = 0; i < ahead; i++) {
                JSONObject p = cur.index.optJSONObject(base);
                if (p == null) break;
                base = normalize(p.optString("next", base));
            }
            target = guessNextUrl(base);
            if (target.isEmpty() || pageEntry(cur, target) != null) {
                statusNote = "No next chapter found from here.";
                updateStatus();
                return;
            }
            guessFromUrl = base;
        }
        startDownload(target);
    }

    void startDownload(String url) {
        downloading = true;
        downloadingUrl = normalize(url);
        dlImgs = 0;
        dlImgsDone = 0;
        statusNote = "";
        updateStatus();
        loader.loadUrl(downloadingUrl);
    }

    class LoaderClient extends WebViewClient {
        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String u = request.getUrl().toString();
            if (!(u.startsWith("http://") || u.startsWith("https://"))) return true;
            // Stay on the target site (plus Cloudflare challenge hosts);
            // block ad/redirect navigations away from the chapter.
            String host = request.getUrl().getHost();
            String targetHost = Uri.parse(downloadingUrl).getHost();
            if (host == null) return true;
            return !(host.equals(targetHost) || host.endsWith(".cloudflare.com")
                    || host.equals("challenges.cloudflare.com"));
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (!downloading || url == null || !url.startsWith("http")) return;
            pollLoader(++loaderPollToken, System.currentTimeMillis(), -1, 0);
        }
    }

    void pollLoader(int token, long started, int lastDone, int stable) {
        if (token != loaderPollToken || !downloading) return;
        loader.evaluateJavascript(forceImagesJs(true), null);
        extract(loader, info -> {
            if (token != loaderPollToken || !downloading) return;
            if (info.optBoolean("challenge", false)) {
                downloading = false;
                verifyNeeded = true;
                verifyUrl = downloadingUrl;
                statusNote = "";
                updateStatus();
                toast("Cloudflare verification needed — tap the status bar");
                return;
            }
            dlImgs = info.optInt("imgs", 0);
            dlImgsDone = info.optInt("done", 0);
            updateStatus();
            long elapsed = System.currentTimeMillis() - started;
            boolean settled = dlImgs == 0 || dlImgsDone >= dlImgs
                    || (dlImgsDone == lastDone && stable >= 4 && elapsed > 6000)
                    || elapsed > 60000;
            if (!settled) {
                int nextStable = dlImgsDone == lastDone ? stable + 1 : 0;
                handler.postDelayed(() -> pollLoader(token, started, dlImgsDone, nextStable), 800);
                return;
            }
            // Validate a guessed URL: its Prev link must point back to the base.
            if (!guessFromUrl.isEmpty()) {
                String prev = normalize(info.optString("prev", ""));
                if (!prev.isEmpty() && !prev.equals(normalize(guessFromUrl))) {
                    downloading = false;
                    statusNote = "No next chapter found from here.";
                    updateStatus();
                    return;
                }
            }
            String finishedUrl = downloadingUrl;
            saveArchive(loader, finishedUrl, info, ok -> {
                downloading = false;
                downloadingUrl = "";
                if (!ok) {
                    statusNote = "A chapter failed to save; it will retry when you move on.";
                    updateStatus();
                    return;
                }
                // Small pause between chapters to stay polite to the site.
                handler.postDelayed(() -> ensurePrefetch(), 800);
                updateStatus();
            });
        });
    }

    // --------------------------------------------------------------- status

    void updateStatus() {
        if (statusBar == null) return;
        pauseBtn.setText(paused ? "Resume downloads" : "Pause downloads");
        String[] frontier = {""};
        int ahead = cur == null ? 0 : aheadCount(frontier);
        String main;
        int bg;
        if (verifyNeeded) {
            String label = chapterLabel(Uri.parse(verifyUrl).getPath());
            main = "⚠ Cloudflare verification needed"
                    + (label == null ? "" : " for chapter " + label) + " — tap to verify";
            bg = 0xFF3A2A12;
            statusBar.setTextColor(0xFFFFC46B);
        } else if (downloading) {
            String label = chapterLabel(Uri.parse(downloadingUrl).getPath());
            main = "⬇ Downloading chapter " + (label == null ? "…" : label)
                    + (dlImgs > 0 ? " · " + dlImgsDone + "/" + dlImgs + " images" : " · loading…")
                    + " · " + ahead + "/" + pagesAhead + " ahead  ▾";
            bg = 0xFF16283A;
            statusBar.setTextColor(0xFF9AD1FF);
        } else if (paused) {
            main = "⏸ Downloads paused · " + ahead + "/" + pagesAhead + " ahead  ▾";
            bg = 0xFF2A2A33;
            statusBar.setTextColor(MUTED);
        } else if (!statusNote.isEmpty()) {
            main = statusNote + "  ▾";
            bg = 0xFF2A2A33;
            statusBar.setTextColor(MUTED);
        } else if (pagesAhead > 0 && isChapterUrl(currentUrl)) {
            main = "✓ " + ahead + " chapter" + (ahead == 1 ? "" : "s") + " ahead ready  ▾";
            bg = 0xFF1A2A1E;
            statusBar.setTextColor(GREEN);
        } else {
            main = "Downloads idle  ▾";
            bg = 0xFF2A2A33;
            statusBar.setTextColor(MUTED);
        }
        statusBar.setText(main);
        statusBar.setBackgroundColor(bg);

        // Queue dropdown detail.
        StringBuilder sb = new StringBuilder();
        sb.append("Setting: keep ").append(pagesAhead).append(" chapters ahead");
        if (wifiOnly) sb.append(" · Wi-Fi only");
        sb.append("\n");
        if (cur != null) {
            String u = currentUrl;
            List<String> ready = new ArrayList<>();
            for (int i = 0; i < 100; i++) {
                JSONObject p = cur.index.optJSONObject(u);
                String nxt = p != null ? normalize(p.optString("next", ""))
                        : (u.equals(currentUrl) ? currentNext : "");
                if (nxt.isEmpty() || pageEntry(cur, nxt) == null) break;
                String l = chapterLabel(Uri.parse(nxt).getPath());
                ready.add(l == null ? "?" : l);
                u = nxt;
            }
            sb.append("Ready ahead: ")
                    .append(ready.isEmpty() ? "none" : String.join(", ", ready)).append("\n");
            if (downloading) {
                String l = chapterLabel(Uri.parse(downloadingUrl).getPath());
                sb.append("Downloading: chapter ").append(l == null ? "…" : l)
                        .append(dlImgs > 0 ? " (" + dlImgsDone + "/" + dlImgs + " images)" : "")
                        .append("\n");
            }
            if (!frontier[0].isEmpty() && !downloading) {
                String l = chapterLabel(Uri.parse(frontier[0]).getPath());
                sb.append("Next to fetch: chapter ").append(l == null ? "…" : l).append("\n");
            }
            sb.append("Folder: ").append(downloadedCount(cur)).append(" chapters · ")
                    .append(fmtSize(folderSize(cur.dir)));
        }
        queueText.setText(sb.toString());
    }

    // ------------------------------------------------------------- settings

    void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        TextView label = text("Chapters to download ahead: " + pagesAhead, 15, TEXT, false);
        box.addView(label);
        SeekBar seek = new SeekBar(this);
        seek.setMax(20);
        seek.setProgress(pagesAhead);
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            public void onProgressChanged(SeekBar s, int p, boolean fromUser) {
                label.setText("Chapters to download ahead: " + p);
            }
            public void onStartTrackingTouch(SeekBar s) { }
            public void onStopTrackingTouch(SeekBar s) { }
        });
        box.addView(seek);

        CheckBox wifi = new CheckBox(this);
        wifi.setText("Download only on Wi-Fi");
        wifi.setTextColor(TEXT);
        wifi.setChecked(wifiOnly);
        box.addView(wifi);

        CheckBox del = new CheckBox(this);
        del.setText("Delete chapters behind me (keep previous one)");
        del.setTextColor(TEXT);
        del.setChecked(deleteBehind);
        box.addView(del);

        CheckBox desk = new CheckBox(this);
        desk.setText("Desktop user agent (may re-trigger Cloudflare)");
        desk.setTextColor(TEXT);
        desk.setChecked(desktopUa);
        box.addView(desk);

        new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setView(box)
                .setPositiveButton("Save", (d, w) -> {
                    pagesAhead = seek.getProgress();
                    wifiOnly = wifi.isChecked();
                    deleteBehind = del.isChecked();
                    boolean uaChanged = desktopUa != desk.isChecked();
                    desktopUa = desk.isChecked();
                    prefs.edit()
                            .putInt("pagesAhead", pagesAhead)
                            .putBoolean("wifiOnly", wifiOnly)
                            .putBoolean("deleteBehind", deleteBehind)
                            .putBoolean("desktopUa", desktopUa)
                            .apply();
                    if (uaChanged) applyUserAgent();
                    ensurePrefetch();
                    updateStatus();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------ lifecycle

    void toast(String s) {
        Toast.makeText(this, s, Toast.LENGTH_SHORT).show();
    }

    @Override
    public void onBackPressed() {
        if (readerView.getVisibility() == View.VISIBLE) {
            showLibrary();
        } else {
            super.onBackPressed();
        }
    }

    @Override
    protected void onPause() {
        super.onPause();
        CookieManager.getInstance().flush();
        if (cur != null) saveTitle(cur);
    }

    @Override
    protected void onDestroy() {
        readerPollToken++;
        loaderPollToken++;
        if (reader != null) reader.destroy();
        if (loader != null) loader.destroy();
        super.onDestroy();
    }
}
