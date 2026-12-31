/*
 * Changelog
 * 0.4.0  Changeable storage folder (files are moved). Import of MHTML pages,
 *        including files without an extension, by folder or multi-select.
 * 0.3.0  Downloaded-chapter list. Next is disabled when it cannot open anything.
 *        Offline taps no longer leave the current page. Prev/Next fall back to
 *        the nearest downloaded chapter.
 * 0.2.0  Fix blank page and no-download after Cloudflare (redirect loop, frame
 *        hijack, stale page polls). Folders are named by title and created only
 *        after a page really loads. Two-row reader toolbar, URL keyboard fix,
 *        cached library, "Reset site check". Desktop user agent removed.
 * 0.1.0  First release.
 */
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
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.DocumentsContract;
import android.provider.OpenableColumns;
import android.app.ProgressDialog;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.DialogInterface;
import android.graphics.Bitmap;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.WindowManager;
import android.view.inputmethod.EditorInfo;
import android.webkit.CookieManager;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebStorage;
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

import org.json.JSONArray;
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
import java.util.HashSet;
import java.util.Set;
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

    final Handler handler = new Handler(Looper.getMainLooper());
    SharedPreferences prefs;

    // settings
    int pagesAhead = 5;
    boolean wifiOnly = false;
    boolean deleteBehind = false;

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
    FrameLayout stack;
    Button prevBtn;
    Button nextBtn;
    Button pauseBtn;
    WebView reader;
    WebView loader;

    // current title / page. cur stays null until a page has really loaded.
    Title cur;
    String currentUrl = "";
    String currentNext = "";
    String currentPrev = "";
    boolean currentIsLocal = false;
    boolean userEntered = false;   // URL was pasted or shared: it gets a folder
    boolean initialLoad = false;   // allow the site to redirect the first load
    boolean readerFailed = false;
    int readerHttpError = 0;       // 403/429/503: a challenge, or a real error
    int loaderHttpError = 0;

    // prefetch state
    boolean downloading = false;
    boolean saving = false;
    boolean paused = false;
    boolean verifyNeeded = false;
    String downloadingUrl = "";
    String verifyUrl = "";
    String returnAfterVerify = "";
    String guessFromUrl = "";
    final Set<String> failed = new HashSet<String>();
    int dlImgs = 0;
    int dlImgsDone = 0;
    String statusNote = "";
    int readerPollToken = 0;
    int loaderPollToken = 0;

    List<Title> titles;
    boolean busy = false;          // files are being moved or imported
    boolean storageOk = true;
    static final int PICK_FILES = 41;

    static class Title {
        File dir;
        JSONObject meta = new JSONObject();
        JSONObject index = new JSONObject(); // Urls.key(url) -> page object
        int count;
        long bytes;
        String title() { return meta.optString("title", dir.getName()); }
        String series() { return meta.optString("series", ""); }
    }

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences("settings", MODE_PRIVATE);
        pagesAhead = prefs.getInt("pagesAhead", 5);
        wifiOnly = prefs.getBoolean("wifiOnly", false);
        deleteBehind = prefs.getBoolean("deleteBehind", false);

        root = new FrameLayout(this);
        root.setBackgroundColor(BG);
        buildLibrary();
        buildReader();
        loadLibrary();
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
        if (intent == null || busy) return;
        String shared = null;
        if (Intent.ACTION_SEND.equals(intent.getAction())) {
            shared = intent.getStringExtra(Intent.EXTRA_TEXT);
        } else if (Intent.ACTION_VIEW.equals(intent.getAction()) && intent.getData() != null) {
            shared = intent.getData().toString();
        }
        if (shared != null) {
            Matcher m = Pattern.compile("https?://[^\\s]+").matcher(shared);
            if (m.find()) enterUrl(m.group());
            intent.setAction(Intent.ACTION_MAIN); // do not reopen on recreate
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
        b.setTextSize(13);
        b.setMaxLines(1);
        b.setAllCaps(false);
        b.setBackground(rounded(bg, 10));
        b.setPadding(dp(10), dp(8), dp(10), dp(8));
        b.setMinWidth(0);
        b.setMinimumWidth(0);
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

        urlInput = new EditText(this);
        urlInput.setHint("Paste a title or chapter URL");
        urlInput.setHintTextColor(MUTED);
        urlInput.setTextColor(TEXT);
        urlInput.setTextSize(15);
        urlInput.setSingleLine(true);
        urlInput.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        urlInput.setImeOptions(EditorInfo.IME_ACTION_GO);
        urlInput.setBackground(rounded(CARD, 10));
        urlInput.setPadding(dp(12), dp(12), dp(12), dp(12));
        urlInput.setOnEditorActionListener(new TextView.OnEditorActionListener() {
            public boolean onEditorAction(TextView v, int id, KeyEvent e) {
                if (e != null && e.getAction() != KeyEvent.ACTION_DOWN) return true;
                submitInput();
                return true;
            }
        });
        libraryView.addView(urlInput, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(8), 0, 0);
        Button paste = button("Paste", CARD2, TEXT);
        paste.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pasteUrl(); }
        });
        row.addView(paste, weighted(0));
        Button open = button("Open", ACCENT, Color.WHITE);
        open.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { submitInput(); }
        });
        row.addView(open, weighted(8));
        libraryView.addView(row);

        LinearLayout imports = new LinearLayout(this);
        imports.setOrientation(LinearLayout.HORIZONTAL);
        imports.setPadding(0, dp(8), 0, 0);
        Button addFiles = button("Add files", CARD2, TEXT);
        addFiles.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickFiles(); }
        });
        imports.addView(addFiles, weighted(0));
        Button addFolder = button("Add folder", CARD2, TEXT);
        addFolder.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { pickImportFolder(); }
        });
        imports.addView(addFolder, weighted(8));
        libraryView.addView(imports);

        LinearLayout row2 = new LinearLayout(this);
        row2.setOrientation(LinearLayout.HORIZONTAL);
        row2.setPadding(0, dp(10), 0, dp(6));
        TextView libLabel = text("Library", 16, TEXT, true);
        row2.addView(libLabel, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button settings = button("Settings", CARD2, TEXT);
        settings.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showSettings(); }
        });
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

        LinearLayout head = new LinearLayout(this);
        head.setOrientation(LinearLayout.VERTICAL);
        head.setPadding(dp(8), dp(6), dp(8), dp(6));
        head.setBackgroundColor(CARD);
        readerTitle = text("", 15, TEXT, true);
        readerTitle.setMaxLines(2);
        readerTitle.setEllipsize(TextUtils.TruncateAt.END);
        readerTitle.setPadding(dp(4), 0, dp(4), dp(6));
        head.addView(readerTitle, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        Button lib = button("Library", CARD2, TEXT);
        lib.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showLibrary(); }
        });
        bar.addView(lib, weighted(0));
        prevBtn = button("\u2039 Prev", CARD2, TEXT);
        prevBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = prevTarget();
                if (!u.isEmpty()) openUrl(u, false);
            }
        });
        bar.addView(prevBtn, weighted(4));
        nextBtn = button("Next \u203a", ACCENT, Color.WHITE);
        nextBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                String u = nextTarget();
                if (!u.isEmpty()) openUrl(u, false);
            }
        });
        bar.addView(nextBtn, weighted(4));
        Button list = button("List", CARD2, TEXT);
        list.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { showChapterList(); }
        });
        bar.addView(list, weighted(4));
        Button refresh = button("Reload", CARD2, TEXT);
        refresh.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!currentUrl.isEmpty()) openUrl(currentUrl, true);
            }
        });
        bar.addView(refresh, weighted(4));
        head.addView(bar);
        readerView.addView(head);

        statusBar = text("", 13, TEXT, false);
        statusBar.setPadding(dp(12), dp(7), dp(12), dp(7));
        statusBar.setBackgroundColor(0xFF1A2A1E);
        statusBar.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (verifyNeeded) {
                    // Show the challenge in the visible reader, then come back.
                    verifyNeeded = false;
                    String back = currentUrl;
                    openUrl(verifyUrl, true);
                    returnAfterVerify = back;
                } else {
                    queuePanel.setVisibility(queuePanel.getVisibility() == View.VISIBLE
                            ? View.GONE : View.VISIBLE);
                    updateStatus();
                }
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
        pauseBtn.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                if (!paused && !failed.isEmpty()) {   // button reads "Retry downloads"
                    failed.clear();
                    statusNote = "";
                } else {
                    paused = !paused;
                }
                if (!paused) ensurePrefetch();
                updateStatus();
            }
        });
        Button reset = button("Reset site check", CARD2, TEXT);
        reset.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) { confirmReset(); }
        });
        queuePanel.addView(reset, pp);
        readerView.addView(queuePanel);

        stack = new FrameLayout(this);
        makeWebViews();
        readerView.addView(stack, new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
    }

    LinearLayout.LayoutParams weighted(int leftDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f);
        p.leftMargin = dp(leftDp);
        return p;
    }

    void submitInput() {
        String u = urlInput.getText().toString().trim();
        if (u.isEmpty()) { toast("Paste a URL first"); return; }
        Matcher m = Pattern.compile("https?://[^\\s]+").matcher(u);
        if (m.find()) u = m.group();
        else u = "https://" + u;
        if (Urls.parse(u) == null) { toast("That is not a valid URL"); return; }
        urlInput.setText("");
        hideKeyboard();
        enterUrl(u);
    }

    void pasteUrl() {
        ClipboardManager cb = (ClipboardManager) getSystemService(CLIPBOARD_SERVICE);
        ClipData d = cb.getPrimaryClip();
        if (d == null || d.getItemCount() == 0) { toast("Clipboard is empty"); return; }
        CharSequence t = d.getItemAt(0).coerceToText(this);
        urlInput.setText(t == null ? "" : t.toString().trim());
        urlInput.setSelection(urlInput.length());
    }

    void hideKeyboard() {
        android.view.inputmethod.InputMethodManager im =
                (android.view.inputmethod.InputMethodManager) getSystemService(INPUT_METHOD_SERVICE);
        im.hideSoftInputFromWindow(urlInput.getWindowToken(), 0);
        urlInput.clearFocus();
    }

    void makeWebViews() {
        loader = makeWebView(true);
        loader.setAlpha(0f);
        stack.addView(loader, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
        reader = makeWebView(false);
        stack.addView(reader, new FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT));
    }

    void confirmReset() {
        new AlertDialog.Builder(this)
                .setTitle("Reset site check?")
                .setMessage("Use this when verification keeps failing or the page stays blank. "
                        + "It clears cookies and cache for all sites in PageAhead. "
                        + "Downloaded chapters are kept.")
                .setPositiveButton("Reset", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { resetWeb(); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void resetWeb() {
        stopDownload();
        readerPollToken++;
        verifyNeeded = false;
        returnAfterVerify = "";
        failed.clear();
        CookieManager.getInstance().removeAllCookies(null);
        CookieManager.getInstance().flush();
        WebStorage.getInstance().deleteAllData();
        reader.clearCache(true);
        stack.removeAllViews();
        reader.destroy();
        loader.destroy();
        makeWebViews();
        if (!currentUrl.isEmpty()) openUrl(currentUrl, true);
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
        // The default user agent is left alone: changing it breaks challenges.
        CookieManager cm = CookieManager.getInstance();
        cm.setAcceptCookie(true);
        cm.setAcceptThirdPartyCookies(w, true);
        w.setWebChromeClient(new WebChromeClient());
        w.setWebViewClient(isLoader ? new LoaderClient() : new ReaderClient());
        return w;
    }

    // ------------------------------------------------------------- storage

    File libraryRoot() {
        String custom = prefs.getString("libraryDir", "");
        return custom.isEmpty() ? defaultRoot() : new File(custom);
    }

    boolean customRoot() { return !prefs.getString("libraryDir", "").isEmpty(); }

    File defaultRoot() {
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
        try {
            if (index != null) {
                JSONObject old = new JSONObject(index);
                Iterator<String> keys = old.keys();
                while (keys.hasNext()) {
                    String k = keys.next();
                    t.index.put(Urls.key(k), old.get(k));
                }
            }
        } catch (Exception ignored) { }
        return t;
    }

    void saveTitle(Title t) {
        if (t == null || !t.dir.isDirectory()) return;
        try {
            t.meta.put("updated", System.currentTimeMillis());
            writeFile(new File(t.dir, "meta.json"), t.meta.toString());
            writeFile(new File(t.dir, "index.json"), t.index.toString());
        } catch (Exception ignored) { }
    }

    /** Reads the library once; also upgrades 0.1.0 folders. */
    void loadLibrary() {
        titles = new ArrayList<Title>();
        storageOk = !customRoot() || (hasStorage() && libraryRoot().isDirectory());
        if (!storageOk) return;
        File[] dirs = libraryRoot().listFiles();
        if (dirs == null) return;
        for (File d : dirs) {
            // A chosen folder may hold other things. Only touch our own title folders.
            if (!d.isDirectory() || !new File(d, "meta.json").exists()) continue;
            Title t = loadTitle(d);
            recount(t);
            if (t.series().isEmpty() && !t.meta.has("prefix")) continue; // not ours
            if (t.series().isEmpty()) {
                // 0.1.0 also made folders for ad and challenge frames. Those hold nothing.
                if (t.count == 0 && !customRoot()) { deleteRecursive(d); continue; }
                try { t.meta.put("series", Urls.seriesKey(t.meta.optString("prefix", ""))); }
                catch (Exception ignored) { }
                renameFolder(t, t.title());
                saveTitle(t);
            }
            titles.add(t);
        }
    }

    File freeDir(String title) {
        String base = Urls.folderName(title);
        File d = new File(libraryRoot(), base);
        for (int i = 2; d.exists(); i++) d = new File(libraryRoot(), base + " (" + i + ")");
        return d;
    }

    void renameFolder(Title t, String title) {
        if (Urls.folderName(title).equals(t.dir.getName())) return;
        File dest = freeDir(title);
        if (t.dir.renameTo(dest)) t.dir = dest;
    }

    Title findTitle(String url) {
        String series = Urls.seriesKey(url);
        for (Title t : titles) if (series.equals(t.series())) return t;
        for (Title t : titles) if (t.index.has(Urls.key(url))) return t;
        return null;
    }

    Title createTitle(String url, JSONObject info) {
        Title t = findTitle(url);
        if (t != null) return t;
        String name = pageName(url, info);
        t = findImported(name);
        if (t != null) {                 // imported earlier without a web address
            try { t.meta.put("series", Urls.seriesKey(url)); } catch (Exception ignored) { }
            return t;
        }
        t = new Title();
        t.dir = freeDir(name);
        t.dir.mkdirs();
        try {
            t.meta.put("series", Urls.seriesKey(url));
            t.meta.put("title", name);
            t.meta.put("lastUrl", url);
        } catch (Exception ignored) { }
        saveTitle(t);
        titles.add(t);
        return t;
    }

    /** Series name: breadcrumb link to the series, else page title, else slug. */
    String pageName(String url, JSONObject info) {
        String series = Urls.seriesKey(url);
        JSONArray crumbs = info.optJSONArray("crumbs");
        for (int i = 0; crumbs != null && i < crumbs.length(); i++) {
            JSONObject c = crumbs.optJSONObject(i);
            if (c == null || Urls.chapter(c.optString("h")) != null) continue;
            String name = c.optString("t").trim();
            if (name.length() > 1 && series.equals(Urls.seriesKey(c.optString("h")))) return name;
        }
        String cleaned = Urls.cleanTitle(info.optString("title"), url);
        return cleaned.length() > 1 ? cleaned : Urls.nameFromKey(series);
    }

    void recount(Title t) {
        t.count = 0;
        Iterator<String> keys = t.index.keys();
        while (keys.hasNext()) {
            JSONObject p = t.index.optJSONObject(keys.next());
            if (p != null && new File(t.dir, p.optString("file")).exists()) t.count++;
        }
        t.bytes = folderSize(t.dir);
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

    void refreshLibrary() {
        listContainer.removeAllViews();
        Collections.sort(titles, new Comparator<Title>() {
            public int compare(Title a, Title b) {
                return Long.compare(b.meta.optLong("updated", 0), a.meta.optLong("updated", 0));
            }
        });
        if (!storageOk) {
            TextView lost = text("Cannot open the storage folder:\n" + libraryRoot()
                    + "\n\nTap here to allow file access, or choose another folder in Settings.",
                    14, MUTED, false);
            lost.setPadding(dp(4), dp(16), dp(4), dp(4));
            lost.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) { requestStorage(); }
            });
            listContainer.addView(lost);
            return;
        }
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
        for (final Title t : titles) {
            LinearLayout card = new LinearLayout(this);
            card.setOrientation(LinearLayout.VERTICAL);
            card.setBackground(rounded(CARD, 14));
            card.setPadding(dp(14), dp(12), dp(14), dp(12));
            LinearLayout.LayoutParams cp = new LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
            cp.topMargin = dp(8);
            card.setLayoutParams(cp);

            boolean active = cur == t && downloading;
            TextView name = text(t.title() + (active ? "   ⬇" : ""), 16, TEXT, true);
            card.addView(name);
            String last = t.meta.optString("lastChapter", "");
            String sub = t.count + " chapters downloaded · " + fmtSize(t.bytes)
                    + (last.isEmpty() ? "" : " · last read: chapter " + last)
                    + (active ? " · downloading…" : "");
            TextView subTv = text(sub, 13, MUTED, false);
            subTv.setPadding(0, dp(3), 0, 0);
            card.addView(subTv);

            card.setOnClickListener(new View.OnClickListener() {
                public void onClick(View v) {
                    String lastUrl = t.meta.optString("lastUrl", "");
                    if (!online() && pageEntry(t, lastUrl) == null) {
                        List<String> saved = downloaded(t);
                        if (!saved.isEmpty()) lastUrl = saved.get(saved.size() - 1);
                    }
                    if (!lastUrl.isEmpty()) openUrl(lastUrl, false);
                }
            });
            card.setOnLongClickListener(new View.OnLongClickListener() {
                public boolean onLongClick(View v) {
                    showTitleMenu(t);
                    return true;
                }
            });
            listContainer.addView(card);
        }
    }

    void showTitleMenu(final Title t) {
        new AlertDialog.Builder(this)
                .setTitle(t.title())
                .setItems(new String[]{"Rename", "Delete folder"},
                        new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        if (which == 0) askRename(t);
                        else askDelete(t);
                    }
                })
                .show();
    }

    void askRename(final Title t) {
        final EditText input = new EditText(this);
        input.setText(t.title());
        input.setTextColor(TEXT);
        new AlertDialog.Builder(this)
                .setTitle("Rename")
                .setView(input)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        String name = input.getText().toString().trim();
                        if (name.isEmpty()) return;
                        if (cur == t) stopDownload();
                        try { t.meta.put("title", name); } catch (Exception ignored) { }
                        renameFolder(t, name);
                        saveTitle(t);
                        refreshLibrary();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void askDelete(final Title t) {
        new AlertDialog.Builder(this)
                .setTitle("Delete this folder?")
                .setMessage("All downloaded chapters of \"" + t.title() + "\" will be removed.")
                .setPositiveButton("Delete", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        if (cur == t) { stopDownload(); cur = null; currentUrl = ""; }
                        deleteRecursive(t.dir);
                        titles.remove(t);
                        refreshLibrary();
                    }
                })
                .setNegativeButton("Cancel", null)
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

    double chapterNum(String label) {
        try { return label == null ? -1 : Double.parseDouble(label); }
        catch (Exception e) { return -1; }
    }

    boolean isChapterUrl(String url) { return Urls.chapter(url) != null; }

    JSONObject pageEntry(Title t, String url) {
        if (t == null) return null;
        JSONObject p = t.index.optJSONObject(Urls.key(url));
        if (p == null) return null;
        File f = new File(t.dir, p.optString("file"));
        return f.exists() && f.length() > 0 ? p : null;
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
            + "var og=document.querySelector('meta[property=\"og:title\"]');"
            + "var title=document.title||(og?og.content:'');"
            + "var crumbs=[].slice.call(document.querySelectorAll("
            + "'.breadcrumb a[href],[class*=breadcrumb] a[href]')).slice(0,12)"
            + ".map(function(a){return{h:a.href,t:(a.textContent||'').trim()}});"
            + "var body=(document.body?document.body.innerText:'').slice(0,3000);"
            // A Turnstile widget on a normal page (comment box, login) is not a challenge.
            + "var ch=!!window._cf_chl_opt"
            + "||/^(just a moment|attention required|checking your browser)/i.test(document.title)"
            + "||!!document.querySelector('#challenge-form,#challenge-running,#challenge-stage,"
            + "#cf-challenge-running,.cf-browser-verification');"
            + "var blocked=/sorry, you have been blocked|error code:? 10[01]\\d/i.test(body);"
            + "return JSON.stringify({title:title,next:next,prev:prev,challenge:ch,"
            + "blocked:blocked,crumbs:crumbs,text:body.length,"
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

    void extract(WebView w, final ExtractCallback cb) {
        w.evaluateJavascript(EXTRACT_JS, new ValueCallback<String>() {
            public void onReceiveValue(String value) {
                JSONObject info = new JSONObject();
                try {
                    if (value != null && !"null".equals(value)) {
                        // evaluateJavascript returns a JSON-encoded string.
                        String inner = new org.json.JSONTokener(value).nextValue().toString();
                        info = new JSONObject(inner);
                    }
                } catch (Exception ignored) { }
                cb.onResult(info);
            }
        });
    }

    // -------------------------------------------------------------- reader

    /** Keys of the downloaded chapters of a title, in chapter order. */
    List<String> downloaded(final Title t) {
        List<String> out = new ArrayList<String>();
        if (t == null) return out;
        Iterator<String> keys = t.index.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            if (pageEntry(t, k) != null) out.add(k);
        }
        Collections.sort(out, new Comparator<String>() {
            public int compare(String a, String b) {
                return Double.compare(chapterNum(Urls.chapter(a)), chapterNum(Urls.chapter(b)));
            }
        });
        return out;
    }

    /** Closest downloaded chapter before (dir -1) or after (dir 1) the current one. */
    String nearest(int dir) {
        double here = chapterNum(Urls.chapter(currentUrl));
        if (here < 0) return "";
        String best = "";
        for (String k : downloaded(cur)) {
            double n = chapterNum(Urls.chapter(k));
            if (dir > 0 && n > here) return k;
            if (dir < 0 && n >= 0 && n < here) best = k;
        }
        return best;
    }

    /** The site's link if it can be opened now, else the nearest saved chapter, else "". */
    String target(String link, int dir) {
        if (!link.isEmpty() && (pageEntry(cur, link) != null
                || (online() && !Urls.LOCAL.equals(Urls.host(link))))) return link;
        return nearest(dir);
    }

    String nextTarget() { return target(currentNext, 1); }

    String prevTarget() { return target(currentPrev, -1); }

    void updateNav() {
        if (nextBtn == null) return;
        setUsable(nextBtn, !nextTarget().isEmpty());
        setUsable(prevBtn, !prevTarget().isEmpty());
    }

    void setUsable(Button b, boolean on) {
        b.setEnabled(on);
        b.setAlpha(on ? 1f : 0.35f);
    }

    void showChapterList() {
        final List<String> keys = downloaded(cur);
        if (keys.isEmpty()) { toast("No downloaded chapters yet"); return; }
        String[] names = new String[keys.size()];
        int checked = -1;
        for (int i = 0; i < names.length; i++) {
            String label = Urls.chapter(keys.get(i));
            names[i] = label == null ? "Page " + (i + 1) : "Chapter " + label;
            if (keys.get(i).equals(Urls.key(currentUrl))) checked = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("Downloaded (" + names.length + ")")
                .setSingleChoiceItems(names, checked, new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int which) {
                        d.dismiss();
                        openUrl(keys.get(which), false);
                    }
                })
                .setNegativeButton("Close", null)
                .show();
    }

    /** A URL the user pasted or shared. */
    void enterUrl(String url) {
        failed.clear();
        if (openUrl(url, false)) userEntered = true;
    }

    /** Returns false, leaving the current page, when the URL cannot be opened now. */
    boolean openUrl(String url, boolean forceLive) {
        if (Urls.parse(url) == null) return false;
        if (!storageOk) { toast("Fix the storage folder first"); return false; }
        if (!online() || Urls.LOCAL.equals(Urls.host(url))) {
            if (pageEntry(findTitle(url), url) == null) {
                toast("That page is not downloaded");
                return false;
            }
            forceLive = false; // Reload while offline shows the saved copy
        }
        readerPollToken++;              // forget polls belonging to the old page
        reader.stopLoading();
        returnAfterVerify = "";
        userEntered = false;
        readerFailed = false;
        switchTitle(findTitle(url));
        JSONObject p = pageEntry(cur, url);
        setCurrent(url, p);
        showReader();
        maybeDeleteBehind(url);
        if (p != null && !forceLive) {
            currentIsLocal = true;
            initialLoad = false;
            statusNote = "";
            reader.loadUrl(Uri.fromFile(new File(cur.dir, p.optString("file"))).toString());
            ensurePrefetch();
        } else {
            currentIsLocal = false;
            initialLoad = true;
            statusNote = "Loading\u2026";
            // Load the address as given. A trimmed URL gets redirected back and loops.
            reader.loadUrl(url);
        }
        updateStatus();
        return true;
    }

    void switchTitle(Title t) {
        if (cur != t) {
            stopDownload();
            verifyNeeded = false;
        }
        cur = t;
    }

    void stopDownload() {
        loaderPollToken++;
        downloading = false;
        saving = false;
        downloadingUrl = "";
        if (loader != null) loader.stopLoading();
    }

    void setCurrent(String url, JSONObject p) {
        currentUrl = url;
        currentNext = p == null ? "" : p.optString("next", "");
        currentPrev = p == null ? "" : p.optString("prev", "");
        rememberPosition();
        updateReaderTitle();
    }

    void rememberPosition() {
        if (cur == null) return;
        try {
            cur.meta.put("lastUrl", currentUrl);
            String label = Urls.chapter(currentUrl);
            if (label != null) cur.meta.put("lastChapter", label);
        } catch (Exception ignored) { }
        saveTitle(cur);
    }

    void updateReaderTitle() {
        String label = Urls.chapter(currentUrl);
        String name = cur != null ? cur.title() : Urls.host(currentUrl);
        readerTitle.setText(name + (label == null ? "" : " · Ch. " + label));
    }

    void maybeDeleteBehind(String url) {
        if (!deleteBehind || cur == null) return;
        double curNum = chapterNum(Urls.chapter(url));
        if (curNum < 0) return;
        List<String> remove = new ArrayList<String>();
        Iterator<String> keys = cur.index.keys();
        while (keys.hasNext()) {
            String k = keys.next();
            JSONObject p = cur.index.optJSONObject(k);
            if (p == null || p.optBoolean("imported")) continue;
            double n = chapterNum(p.optString("chapter", null));
            if (n >= 0 && n < curNum - 1) {
                new File(cur.dir, p.optString("file")).delete();
                remove.add(k);
            }
        }
        for (String k : remove) cur.index.remove(k);
        if (!remove.isEmpty()) { recount(cur); saveTitle(cur); }
    }

    static boolean isHttp(String u) {
        return u.startsWith("http://") || u.startsWith("https://");
    }

    /** Frames (Turnstile uses about:blank and about:srcdoc) must load untouched. */
    static boolean blockFrame(String u) {
        return !(isHttp(u) || u.startsWith("about:") || u.startsWith("data:")
                || u.startsWith("blob:"));
    }

    static boolean isRedirect(WebResourceRequest r) {
        try { // API 24; looked up this way so the build also works on an API 23 jar
            return Boolean.TRUE.equals(
                    WebResourceRequest.class.getMethod("isRedirect").invoke(r));
        } catch (Exception e) {
            return false;
        }
    }

    static boolean sameSite(String a, String b) {
        String h = Urls.host(a);
        return !h.isEmpty() && (h.equals(Urls.host(b)) || h.endsWith("cloudflare.com"));
    }

    class ReaderClient extends WebViewClient {
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String u = request.getUrl().toString();
            if (!request.isForMainFrame()) return blockFrame(u);
            if (!isHttp(u)) return !u.startsWith("about:"); // block intent:, market:
            if (currentIsLocal) { openUrl(u, false); return true; }
            if (!sameSite(u, currentUrl)) {
                return !(initialLoad && isRedirect(request)); // ad jumps are blocked
            }
            if (!isRedirect(request) && pageEntry(findTitle(u), u) != null
                    && !Urls.key(u).equals(Urls.key(currentUrl))) {
                openUrl(u, false);      // downloaded: open the saved copy
                return true;
            }
            if (!online() && !isRedirect(request)) {
                toast("Offline: that page is not downloaded");
                return true;
            }
            return false;               // let the WebView keep POSTs and redirects
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap icon) {
            if (url == null || !isHttp(url) || view != reader) return;
            readerPollToken++;
            readerFailed = false;
            readerHttpError = 0;
            currentIsLocal = false;
            if (!Urls.key(url).equals(Urls.key(currentUrl))) {
                switchTitle(findTitle(url));
                setCurrent(url, pageEntry(cur, url));
            } else {
                currentUrl = url;
            }
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (url == null || view != reader) return;
            if (url.startsWith("file://")) {
                if (currentIsLocal) ensurePrefetch(); // links come from the index
            } else if (isHttp(url) && Urls.key(url).equals(Urls.key(currentUrl))) {
                initialLoad = false;
                pollReaderSave(url, ++readerPollToken, System.currentTimeMillis(), -1, 0);
            }
        }

        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (view != reader || !req.isForMainFrame() || currentIsLocal) return;
            readerFailed = true;
            statusNote = "Page failed to load: " + err.getDescription() + ". Tap Reload.";
            updateStatus();
        }

        public void onReceivedHttpError(WebView view, WebResourceRequest req,
                                        WebResourceResponse res) {
            if (view != reader || !req.isForMainFrame()) return;
            // Challenges answer 403 or 503; the page poll decides what those are.
            int code = res.getStatusCode();
            if (code == 403 || code == 503 || code == 429) {
                readerHttpError = code;
            } else {
                readerFailed = true;
                statusNote = "The site returned error " + code + ".";
                updateStatus();
            }
        }
    }

    void pollReaderSave(final String url, final int token, final long started,
                        final int lastDone, final int stable) {
        if (token != readerPollToken || readerFailed) return;
        extract(reader, new ExtractCallback() {
            public void onResult(JSONObject info) {
                if (token != readerPollToken) return;
                if (info.optBoolean("challenge") || info.optBoolean("blocked")) {
                    statusNote = info.optBoolean("blocked")
                            ? "The site blocked this request."
                            : "Complete the verification below. Stuck? Open this bar, Reset.";
                    updateStatus();
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            pollReaderSave(url, token, System.currentTimeMillis(), -1, 0);
                        }
                    }, 1500);
                    return;
                }
                reader.evaluateJavascript(forceImagesJs(false), null);
                final int imgs = info.optInt("imgs", 0);
                final int done = info.optInt("done", 0);
                long elapsed = System.currentTimeMillis() - started;
                boolean empty = imgs == 0 && info.optInt("text") < 20;
                boolean settled = (!empty && done >= imgs && elapsed > 1000)
                        || (!empty && done == lastDone && stable >= 3 && elapsed > 4000)
                        || elapsed > 40000;
                if (!settled) {
                    final int nextStable = done == lastDone ? stable + 1 : 0;
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            pollReaderSave(url, token, started, done, nextStable);
                        }
                    }, 800);
                    return;
                }
                if (readerHttpError != 0) {
                    statusNote = "The site returned error " + readerHttpError
                            + ". Nothing was saved.";
                    updateStatus();
                    return;
                }
                if (empty) {
                    statusNote = "The page is blank. Tap Reload, or open this bar and Reset.";
                    updateStatus();
                    return;
                }
                onPageReady(url, token, info);
            }
        });
    }

    void onPageReady(final String url, final int token, final JSONObject info) {
        statusNote = "";
        boolean chapter = isChapterUrl(url);
        if (chapter || userEntered || cur != null) {
            cur = createTitle(url, info);
            userEntered = false;
            rememberPosition();
            updateReaderTitle();
        }
        currentNext = info.optString("next");
        currentPrev = info.optString("prev");
        if (!chapter || cur == null) {
            statusNote = "Open a chapter to start downloading ahead.";
            updateStatus();
            return;
        }
        saveArchive(reader, cur, url, info, new SaveCallback() {
            public void onDone(boolean ok) {
                if (token != readerPollToken) return;
                if (!returnAfterVerify.isEmpty()
                        && !Urls.key(returnAfterVerify).equals(Urls.key(url))) {
                    openUrl(returnAfterVerify, false);
                    return;
                }
                returnAfterVerify = "";
                if (!ok) statusNote = "This chapter could not be saved. Tap Reload.";
                ensurePrefetch();
                updateStatus();
            }
        });
    }

    interface SaveCallback { void onDone(boolean ok); }

    void saveArchive(WebView w, final Title t, String url, final JSONObject info,
                     final SaveCallback cb) {
        final String u = Urls.key(url);
        final String label = Urls.chapter(url);
        final String fileName = label != null
                ? "chapter-" + label + ".mht"
                : "page-" + String.format(Locale.US, "%08x", u.hashCode()) + ".mht";
        final File tmp = new File(t.dir, fileName + ".tmp.mht");
        w.saveWebArchive(tmp.getAbsolutePath(), false, new ValueCallback<String>() {
            public void onReceiveValue(String savedPath) {
                File dest = new File(t.dir, fileName);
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
                        p.put("next", info.optString("next"));
                        p.put("prev", info.optString("prev"));
                        t.index.put(u, p);
                    } catch (Exception ignored) { }
                    recount(t);
                    saveTitle(t);
                } else {
                    tmp.delete();
                }
                cb.onDone(ok);
            }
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
            return caps != null && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                    && caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_VALIDATED);
        } catch (Exception e) {
            return false;
        }
    }

    /** Downloaded chapters ahead of the current one; frontierOut gets the next missing URL. */
    int aheadCount(String[] frontierOut, List<String> ready) {
        int ahead = 0;
        String u = currentUrl;
        Set<String> seen = new HashSet<String>();
        seen.add(Urls.key(u));
        for (int i = 0; i < 100 && cur != null; i++) {
            JSONObject p = cur.index.optJSONObject(Urls.key(u));
            String nxt = p != null ? p.optString("next", "")
                    : (i == 0 ? currentNext : "");
            if (nxt.isEmpty() || !seen.add(Urls.key(nxt))) break;
            if (pageEntry(cur, nxt) == null) {
                if (frontierOut != null) { frontierOut[0] = nxt; frontierOut[1] = u; }
                return ahead;
            }
            ahead++;
            u = nxt;
            if (ready != null) ready.add(String.valueOf(Urls.chapter(nxt)));
        }
        if (frontierOut != null) frontierOut[1] = u;
        return ahead;
    }

    void ensurePrefetch() {
        if (cur == null || downloading || saving || paused || verifyNeeded
                || !isChapterUrl(currentUrl) || pagesAhead <= 0
                || Urls.LOCAL.equals(Urls.host(currentUrl))) {
            updateStatus();
            return;
        }
        if (!online()) { statusNote = "Offline. Reading downloaded chapters."; updateStatus(); return; }
        if (wifiOnly && !onWifi()) {
            statusNote = "Downloads paused: Wi-Fi only is on.";
            updateStatus();
            return;
        }
        String[] frontier = {"", ""};
        int ahead = aheadCount(frontier, null);
        if (ahead >= pagesAhead) { updateStatus(); return; }
        String target = frontier[0];
        guessFromUrl = "";
        if (target.isEmpty()) {
            // No Next link: try chapter N+1, kept only if its Prev points back.
            target = Urls.guessNext(frontier[1]);
            guessFromUrl = frontier[1];
        }
        if (target.isEmpty() || pageEntry(cur, target) != null
                || failed.contains(Urls.key(target))) {
            updateStatus();
            return;
        }
        startDownload(target);
    }

    void startDownload(String url) {
        downloading = true;
        downloadingUrl = url;
        dlImgs = 0;
        dlImgsDone = 0;
        statusNote = "";
        final int token = ++loaderPollToken;
        updateStatus();
        loader.loadUrl(url);
        handler.postDelayed(new Runnable() {
            public void run() {
                if (token == loaderPollToken && downloading && dlImgs == 0) {
                    failDownload("The next chapter timed out. Retry from this bar.");
                }
            }
        }, 90000);
    }

    void failDownload(String note) {
        failed.add(Urls.key(downloadingUrl));
        stopDownload();
        statusNote = note;
        updateStatus();
    }

    class LoaderClient extends WebViewClient {
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            String u = request.getUrl().toString();
            if (!request.isForMainFrame()) return blockFrame(u);
            if (!isHttp(u)) return true;
            return !(isRedirect(request) || sameSite(u, downloadingUrl));
        }

        @Override
        public void onPageStarted(WebView view, String url, Bitmap icon) {
            loaderHttpError = 0;
        }

        public void onReceivedError(WebView view, WebResourceRequest req, WebResourceError err) {
            if (view != loader || !downloading || !req.isForMainFrame()) return;
            failDownload("The next chapter failed to load. Retry from this bar.");
        }

        public void onReceivedHttpError(WebView view, WebResourceRequest req,
                                        WebResourceResponse res) {
            if (view != loader || !downloading || !req.isForMainFrame()) return;
            int code = res.getStatusCode();
            if (code == 403 || code == 503 || code == 429) loaderHttpError = code;
            else failDownload("No next chapter (error " + code + ").");
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            CookieManager.getInstance().flush();
            if (view != loader || !downloading || saving || url == null || !isHttp(url)) return;
            pollLoader(url, ++loaderPollToken, System.currentTimeMillis(), -1, 0);
        }
    }

    void pollLoader(final String pageUrl, final int token, final long started,
                    final int lastDone, final int stable) {
        if (token != loaderPollToken || !downloading) return;
        extract(loader, new ExtractCallback() {
            public void onResult(JSONObject info) {
                if (token != loaderPollToken || !downloading) return;
                if (info.optBoolean("challenge")) {
                    verifyUrl = downloadingUrl;
                    stopDownload();
                    verifyNeeded = true;
                    statusNote = "";
                    updateStatus();
                    toast("Verification needed. Tap the status bar.");
                    return;
                }
                if (info.optBoolean("blocked") || loaderHttpError != 0) {
                    failDownload("The site blocked the download.");
                    return;
                }
                loader.evaluateJavascript(forceImagesJs(true), null);
                dlImgs = info.optInt("imgs", 0);
                dlImgsDone = info.optInt("done", 0);
                updateStatus();
                long elapsed = System.currentTimeMillis() - started;
                boolean settled = (dlImgs > 0 && dlImgsDone >= dlImgs && elapsed > 1500)
                        || (dlImgsDone == lastDone && stable >= 4 && elapsed > 6000)
                        || elapsed > 60000;
                if (!settled) {
                    final int done = dlImgsDone;
                    final int nextStable = done == lastDone ? stable + 1 : 0;
                    handler.postDelayed(new Runnable() {
                        public void run() {
                            pollLoader(pageUrl, token, started, done, nextStable);
                        }
                    }, 800);
                    return;
                }
                boolean wrongPage = !isChapterUrl(pageUrl)
                        || !Urls.seriesKey(pageUrl).equals(Urls.seriesKey(currentUrl))
                        || (!guessFromUrl.isEmpty() && !Urls.key(info.optString("prev"))
                                .equals(Urls.key(guessFromUrl)));
                if (wrongPage || dlImgsDone + info.optInt("text") == 0) {
                    failDownload("No next chapter found from here.");
                    return;
                }
                saving = true;
                saveArchive(loader, cur, downloadingUrl, info, new SaveCallback() {
                    public void onDone(boolean ok) {
                        if (token != loaderPollToken) return;
                        if (!ok) { failDownload("A chapter failed to save."); return; }
                        stopDownload();
                        // Small pause between chapters to stay polite to the site.
                        handler.postDelayed(new Runnable() {
                            public void run() { ensurePrefetch(); }
                        }, 800);
                        updateStatus();
                    }
                });
            }
        });
    }

    // --------------------------------------------------------------- status

    void updateStatus() {
        if (statusBar == null) return;
        updateNav();
        pauseBtn.setText(paused ? "Resume downloads"
                : !failed.isEmpty() ? "Retry downloads" : "Pause downloads");
        String[] frontier = {"", ""};
        List<String> ready = new ArrayList<String>();
        int ahead = aheadCount(frontier, ready);
        String main;
        int bg;
        if (verifyNeeded) {
            String label = Urls.chapter(verifyUrl);
            main = "⚠ Cloudflare verification needed"
                    + (label == null ? "" : " for chapter " + label) + ": tap to verify";
            bg = 0xFF3A2A12;
            statusBar.setTextColor(0xFFFFC46B);
        } else if (downloading) {
            String label = Urls.chapter(downloadingUrl);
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
            sb.append("Ready ahead: ")
                    .append(ready.isEmpty() ? "none" : TextUtils.join(", ", ready)).append("\n");
            if (downloading) {
                String l = Urls.chapter(downloadingUrl);
                sb.append("Downloading: chapter ").append(l == null ? "…" : l)
                        .append(dlImgs > 0 ? " (" + dlImgsDone + "/" + dlImgs + " images)" : "")
                        .append("\n");
            }
            if (!frontier[0].isEmpty() && !downloading) {
                String l = Urls.chapter(frontier[0]);
                sb.append("Next to fetch: chapter ").append(l == null ? "…" : l).append("\n");
            }
            sb.append("Folder: ").append(cur.count).append(" chapters · ")
                    .append(fmtSize(cur.bytes));
        }
        queueText.setText(sb.toString());
    }

    // ------------------------------------------------------------- settings

    void showSettings() {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        box.setPadding(dp(20), dp(12), dp(20), dp(4));

        final TextView label = text("Chapters to download ahead: " + pagesAhead, 15, TEXT, false);
        box.addView(label);
        final SeekBar seek = new SeekBar(this);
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

        final CheckBox wifi = new CheckBox(this);
        wifi.setText("Download only on Wi-Fi");
        wifi.setTextColor(TEXT);
        wifi.setChecked(wifiOnly);
        box.addView(wifi);

        final CheckBox del = new CheckBox(this);
        del.setText("Delete chapters behind me (keep previous one)");
        del.setTextColor(TEXT);
        del.setChecked(deleteBehind);
        box.addView(del);

        TextView where = text("Storage folder: "
                + (customRoot() ? libraryRoot().getPath() : "app folder (default)"), 13, MUTED, false);
        where.setPadding(0, dp(12), 0, dp(6));
        box.addView(where);
        Button change = button("Change folder and move files", CARD2, TEXT);
        box.addView(change);

        final AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Settings")
                .setView(box)
                .setPositiveButton("Save", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        pagesAhead = seek.getProgress();
                        wifiOnly = wifi.isChecked();
                        deleteBehind = del.isChecked();
                        prefs.edit()
                                .putInt("pagesAhead", pagesAhead)
                                .putBoolean("wifiOnly", wifiOnly)
                                .putBoolean("deleteBehind", deleteBehind)
                                .remove("desktopUa")
                                .apply();
                        ensurePrefetch();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
        change.setOnClickListener(new View.OnClickListener() {
            public void onClick(View v) {
                dialog.dismiss();
                pickStorageFolder();
            }
        });
    }

    // ------------------------------------------------------ storage access

    boolean hasStorage() {
        if (Build.VERSION.SDK_INT >= 30) {
            try { // looked up this way so the build also works on an API 23 jar
                return Boolean.TRUE.equals(
                        Environment.class.getMethod("isExternalStorageManager").invoke(null));
            } catch (Exception e) {
                return false;
            }
        }
        return checkSelfPermission("android.permission.WRITE_EXTERNAL_STORAGE")
                == PackageManager.PERMISSION_GRANTED;
    }

    void requestStorage() {
        if (Build.VERSION.SDK_INT < 30) {
            requestPermissions(new String[]{"android.permission.WRITE_EXTERNAL_STORAGE"}, 42);
            return;
        }
        toast("Allow file access for PageAhead, then come back and try again");
        try {
            startActivity(new Intent("android.settings.MANAGE_APP_ALL_FILES_ACCESS_PERMISSION",
                    Uri.parse("package:" + getPackageName())));
        } catch (Exception e) {
            startActivity(new Intent("android.settings.MANAGE_ALL_FILES_ACCESS_PERMISSION"));
        }
    }

    @Override
    public void onRequestPermissionsResult(int code, String[] perms, int[] results) {
        if (!busy) { loadLibrary(); refreshLibrary(); }
    }

    interface FolderCallback { void onPick(File dir); }

    void browse(final File dir, final String title, final FolderCallback cb) {
        final File top = Environment.getExternalStorageDirectory();
        final List<File> entries = new ArrayList<File>();
        List<String> names = new ArrayList<String>();
        if (!dir.equals(top)) { entries.add(dir.getParentFile()); names.add("\u2191 Up"); }
        File[] kids = dir.listFiles();
        if (kids != null) {
            java.util.Arrays.sort(kids);
            for (File k : kids) {
                if (k.isDirectory() && !k.getName().startsWith(".")) {
                    entries.add(k);
                    names.add(k.getName());
                }
            }
        }
        TextView head = text(title + "\n" + dir.getPath(), 14, TEXT, true);
        head.setPadding(dp(20), dp(16), dp(20), dp(8));
        new AlertDialog.Builder(this)
                .setCustomTitle(head)
                .setItems(names.toArray(new String[0]), new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int i) {
                        browse(entries.get(i), title, cb);
                    }
                })
                .setPositiveButton("Use this folder", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { cb.onPick(dir); }
                })
                .setNeutralButton("New folder", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { newFolder(dir, title, cb); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void newFolder(final File parent, final String title, final FolderCallback cb) {
        final EditText input = new EditText(this);
        input.setText("PageAhead");
        input.setTextColor(TEXT);
        new AlertDialog.Builder(this)
                .setTitle("New folder")
                .setView(input)
                .setPositiveButton("Create", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) {
                        File made = new File(parent,
                                Urls.folderName(input.getText().toString()));
                        if (!made.isDirectory() && !made.mkdirs()) toast("Could not create it");
                        browse(made.isDirectory() ? made : parent, title, cb);
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------- move and import

    interface Job { String run() throws Exception; }

    /** Runs file work off the screen thread, then reloads the library. */
    void runJob(String message, final Job job) {
        busy = true;
        stopDownload();
        readerPollToken++;
        reader.stopLoading();
        reader.loadUrl("about:blank");
        cur = null;
        currentUrl = "";
        showLibrary();
        final ProgressDialog wait = ProgressDialog.show(this, null, message, true, false);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        new Thread(new Runnable() {
            public void run() {
                String result;
                try {
                    result = job.run();
                } catch (Exception e) {
                    result = "Failed: " + e.getMessage();
                }
                final String shown = result;
                runOnUiThread(new Runnable() {
                    public void run() {
                        busy = false;
                        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                        if (isFinishing() || isDestroyed()) return;
                        wait.dismiss();
                        loadLibrary();
                        refreshLibrary();
                        new AlertDialog.Builder(MainActivity.this)
                                .setMessage(shown).setPositiveButton("OK", null).show();
                    }
                });
            }
        }).start();
    }

    void pickStorageFolder() {
        if (!hasStorage()) { requestStorage(); return; }
        browse(Environment.getExternalStorageDirectory(), "New storage folder", new FolderCallback() {
            public void onPick(final File dest) { moveLibrary(dest); }
        });
    }

    void moveLibrary(final File dest) {
        final File old = libraryRoot();
        String from = old.getAbsolutePath() + "/";
        String to = dest.getAbsolutePath() + "/";
        if (to.startsWith(from) || from.startsWith(to) && !from.equals(to) && !customRoot()) {
            toast("Choose a folder outside the current one");
            return;
        }
        if (!storageOk) {   // old folder is unreachable, so there is nothing to move
            prefs.edit().putString("libraryDir", dest.getAbsolutePath()).commit();
            loadLibrary();
            refreshLibrary();
            return;
        }
        final List<File> folders = new ArrayList<File>();
        for (Title t : titles) folders.add(t.dir);
        runJob("Moving " + folders.size() + " title folders\u2026", new Job() {
            public String run() throws Exception {
                FileOps.moveFolders(folders, dest, new Runnable() {
                    public void run() { // switch only after every copy is verified
                        prefs.edit().putString("libraryDir", dest.getAbsolutePath()).commit();
                    }
                });
                return "Moved " + folders.size() + " title folders to\n" + dest.getPath();
            }
        });
    }

    void pickFiles() {
        if (!storageOk) { toast("Fix the storage folder first"); return; }
        Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
        i.addCategory(Intent.CATEGORY_OPENABLE);
        i.setType("*/*");
        i.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
        startActivityForResult(i, PICK_FILES);
    }

    @Override
    protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request != PICK_FILES || result != RESULT_OK || data == null) return;
        final List<Uri> uris = new ArrayList<Uri>();
        if (data.getClipData() != null) {
            for (int i = 0; i < data.getClipData().getItemCount(); i++) {
                uris.add(data.getClipData().getItemAt(i).getUri());
            }
        } else if (data.getData() != null) {
            uris.add(data.getData());
        }
        if (uris.isEmpty()) return;
        askMove(uris.size() + " files selected", new MoveChoice() {
            public void onChoose(boolean move) { importUris(uris, move); }
        });
    }

    interface MoveChoice { void onChoose(boolean move); }

    void askMove(String title, final MoveChoice choice) {
        new AlertDialog.Builder(this)
                .setTitle(title)
                .setMessage("Move removes the originals after they are added. Copy keeps them.")
                .setPositiveButton("Move", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { choice.onChoose(true); }
                })
                .setNeutralButton("Copy", new DialogInterface.OnClickListener() {
                    public void onClick(DialogInterface d, int w) { choice.onChoose(false); }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    void pickImportFolder() {
        if (!storageOk) { toast("Fix the storage folder first"); return; }
        if (!hasStorage()) { requestStorage(); return; }
        browse(Environment.getExternalStorageDirectory(), "Folder with saved pages",
                new FolderCallback() {
            public void onPick(final File dir) {
                askMove(dir.getName(), new MoveChoice() {
                    public void onChoose(boolean move) { importFolder(dir, move); }
                });
            }
        });
    }

    static final int ADDED = 0, DUPLICATE = 1, NOT_PAGE = 2;

    String summary(int[] n, int notRemoved) {
        return "Added " + n[ADDED] + " pages."
                + (n[DUPLICATE] > 0 ? "\nAlready in the library (originals kept): " + n[DUPLICATE] : "")
                + (n[NOT_PAGE] > 0 ? "\nSkipped, not saved web pages or unreadable: " + n[NOT_PAGE] : "")
                + (notRemoved > 0 ? "\nAdded, but the original could not be removed: " + notRemoved : "");
    }

    void importFolder(final File dir, final boolean move) {
        runJob("Adding pages\u2026", new Job() {
            public String run() throws Exception {
                File[] files = dir.listFiles();
                if (files == null) return "Cannot read that folder.";
                Set<String> known = new HashSet<String>();
                for (Title t : titles) {
                    Iterator<String> keys = t.index.keys();
                    while (keys.hasNext()) {
                        JSONObject p = t.index.optJSONObject(keys.next());
                        if (p != null) {
                            known.add(new File(t.dir, p.optString("file")).getAbsolutePath());
                        }
                    }
                }
                int[] n = new int[3];
                int stuck = 0;
                for (File f : files) {
                    String name = f.getName();
                    if (!f.isFile() || name.endsWith(".json") || name.endsWith(".tmp.mht")
                            || known.contains(f.getAbsolutePath())) continue;
                    int r;
                    try { r = importPage(f, name); } catch (Exception e) { r = NOT_PAGE; }
                    n[r]++;
                    if (r == ADDED && move && !f.equals(lastDest) && !f.delete()) stuck++;
                }
                // Remove the source folder only when nothing is left in it.
                if (move && !dir.equals(libraryRoot())) dir.delete();
                return summary(n, stuck);
            }
        });
    }

    void importUris(final List<Uri> uris, final boolean move) {
        runJob("Adding " + uris.size() + " files\u2026", new Job() {
            public String run() throws Exception {
                int[] n = new int[3];
                int stuck = 0;
                File tmp = new File(getCacheDir(), "import.tmp");
                for (Uri uri : uris) {
                    int r;
                    try {
                        FileOps.copy(getContentResolver().openInputStream(uri), tmp);
                        r = importPage(tmp, displayName(uri));
                    } catch (Exception e) {
                        r = NOT_PAGE;
                    }
                    n[r]++;
                    if (r == ADDED && move) {
                        try {
                            if (!DocumentsContract.deleteDocument(getContentResolver(), uri)) stuck++;
                        } catch (Exception e) {
                            stuck++;
                        }
                    }
                }
                tmp.delete();
                return summary(n, stuck);
            }
        });
    }

    String displayName(Uri uri) {
        Cursor c = getContentResolver().query(uri,
                new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null);
        try {
            if (c != null && c.moveToFirst() && c.getString(0) != null) return c.getString(0);
        } finally {
            if (c != null) c.close();
        }
        return "page";
    }

    Title findImported(String name) {
        for (Title t : titles) {
            if (t.series().startsWith(Urls.LOCAL) && Urls.norm(name).equals(Urls.norm(t.title()))) {
                return t;
            }
        }
        return null;
    }

    File lastDest;

    /** Copies one saved page into its title folder and indexes it. */
    int importPage(File source, String fileName) throws Exception {
        lastDest = null;
        Mhtml page = Mhtml.read(source);
        if (page == null) return NOT_PAGE;
        String heading = !page.title.isEmpty() ? page.title
                : fileName.replaceAll("(?i)\\.(mht|mhtml)$", "").replace('_', ' ');
        boolean web = page.url.startsWith("http") && Urls.parse(page.url) != null;
        String chapter = web ? Urls.chapter(page.url) : null;
        if (chapter == null) chapter = Urls.chapterInTitle(heading);
        String name = Urls.cleanTitle(heading, web ? page.url : "");
        if (name.length() < 2) {
            name = web ? Urls.nameFromKey(Urls.seriesKey(page.url)) : "Imported";
        }
        String url = web ? page.url : Urls.localUrl(name, chapter, fileName);
        String series = Urls.seriesKey(url);

        Title t = findTitle(url);
        if (t == null) {   // same name: join it unless both have different web addresses
            for (Title other : titles) {
                if (Urls.norm(name).equals(Urls.norm(other.title()))
                        && (!web || other.series().startsWith(Urls.LOCAL))) {
                    t = other;
                    break;
                }
            }
        }
        if (t != null) {
            if (pageEntry(t, url) != null) return DUPLICATE;
            if (chapter != null) {
                for (String k : downloaded(t)) {
                    if (chapter.equals(t.index.optJSONObject(k).optString("chapter"))) {
                        return DUPLICATE;
                    }
                }
            }
            if (web && t.series().startsWith(Urls.LOCAL)) t.meta.put("series", series);
        }
        boolean fresh = t == null;
        if (fresh) {
            t = new Title();
            t.dir = freeDir(name);
            if (!t.dir.mkdirs()) throw new java.io.IOException("Cannot create folder");
            t.meta.put("series", series);
            t.meta.put("title", name);
            t.meta.put("lastUrl", url);
        }
        String base = chapter != null ? "chapter-" + chapter
                : "page-" + Integer.toHexString(Urls.key(url).hashCode());
        File dest = new File(t.dir, base + ".mht");
        for (int i = 2; dest.exists() && !dest.equals(source); i++) {
            dest = new File(t.dir, base + "-" + i + ".mht");
        }
        if (!dest.equals(source)) FileOps.copyFile(source, dest);
        lastDest = dest;
        JSONObject p = new JSONObject();
        p.put("file", dest.getName());
        if (chapter != null) p.put("chapter", chapter);
        p.put("next", page.next);
        p.put("prev", page.prev);
        p.put("imported", true);
        t.index.put(Urls.key(url), p);
        recount(t);
        saveTitle(t);
        if (fresh) titles.add(t);
        return ADDED;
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

    final Runnable navTick = new Runnable() {
        public void run() {
            updateNav();
            handler.postDelayed(this, 2000);
        }
    };

    @Override
    protected void onResume() {
        super.onResume();
        handler.post(navTick);
        if (!busy && !storageOk) {       // back from the permission screen
            loadLibrary();
            refreshLibrary();
        }
    }

    @Override
    protected void onPause() {
        handler.removeCallbacks(navTick);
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
