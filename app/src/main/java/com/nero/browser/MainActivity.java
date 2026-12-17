package com.nero.browser;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Dialog;
import android.app.DownloadManager;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.net.Uri;
import android.net.http.SslError;
import android.os.Bundle;
import android.os.Environment;
import android.text.InputType;
import android.text.TextUtils;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.webkit.CookieManager;
import android.webkit.DownloadListener;
import android.webkit.GeolocationPermissions;
import android.webkit.JsPromptResult;
import android.webkit.JsResult;
import android.webkit.PermissionRequest;
import android.webkit.SslErrorHandler;
import android.webkit.URLUtil;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebStorage;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.ArrayAdapter;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;

import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.List;

/**
 * NERO Browser main screen. One live WebView at a time; inactive tabs keep
 * only their saved state, which keeps RAM use low on small phones.
 */
public class MainActivity extends Activity {

    private static final int REQUEST_QR = 51;
    private static final int REQUEST_FILE = 52;
    private static final String HOME_URL = "about:home";

    private static final class Tab {
        String title = "Home";
        String url = HOME_URL;
        boolean incognito = false;
        boolean desktop = false;
        boolean home = true;
        WebView web = null;
        Bundle state = null;
        boolean noHistory = false;
        String sourceHtml = null;
        String sourceBase = null;
        Bitmap preview = null;
        Bitmap favicon = null;
        final LinkedHashSet<String> resources = new LinkedHashSet<>();
    }

    private final List<Tab> tabs = new ArrayList<>();
    private final List<Tab> closedTabs = new ArrayList<>();
    private int current = 0;

    private SharedPreferences prefs;
    private FrameLayout content;
    private ScrollView homeScroll;
    private GridLayout shortcutGrid;
    private EditText addressBar;
    private ImageView lockIcon;
    private ImageButton reloadButton;
    private ImageButton backButton;
    private ImageButton forwardButton;
    private TextView tabCount;
    private ProgressBar progress;
    private LinearLayout findBar;
    private EditText findField;
    private boolean loading = false;
    private ValueCallback<Uri[]> fileCallback;
    private Dialog tabOverviewDialog;
    private GridLayout tabOverviewGrid;
    private LinearLayout tabOverviewRoot;
    private ScrollView tabOverviewScroll;
    private TextView tabNormalSegment;
    private TextView tabIncognitoSegment;
    private LinearLayout tabNewPill;
    private LinearLayout tabRestorePill;
    private boolean overviewIncognito = false;
    private final Set<String> faviconDownloads = new HashSet<>();

    // ------------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Store.prefs(this);
        AdBlock.init(this);
        buildUi();

        String intentUrl = intentUrl(getIntent());
        Tab first = new Tab();
        first.desktop = prefs.getBoolean(Store.KEY_DESKTOP_DEFAULT, false);
        tabs.add(first);
        current = 0;
        if (intentUrl != null) {
            first.home = false;
            first.url = intentUrl;
        } else {
            String homepage = prefs.getString(Store.KEY_HOMEPAGE, "");
            if (homepage != null && !homepage.trim().isEmpty()
                    && !HOME_URL.equals(homepage.trim())) {
                first.home = false;
                first.url = normalizeInput(homepage.trim());
            }
        }
        activate(first);
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        String url = intentUrl(intent);
        if (url != null) openInNewTab(url, false);
    }

    private String intentUrl(Intent intent) {
        if (intent != null && Intent.ACTION_VIEW.equals(intent.getAction())
                && intent.getData() != null) {
            String scheme = intent.getData().getScheme();
            if ("http".equals(scheme) || "https".equals(scheme)) {
                return intent.getData().toString();
            }
        }
        return null;
    }

    @Override
    protected void onResume() {
        super.onResume();
        Tab tab = currentTab();
        if (tab != null && tab.web != null) {
            applySettings(tab);
            injectNightMode(tab);
        }
        refreshHome();
        updateChrome();
    }

    @Override
    protected void onDestroy() {
        if (isFinishing() && prefs.getBoolean(Store.KEY_CLEAR_ON_EXIT, false)) {
            clearCacheData();
            clearCookies();
            Store.clearHistory(this);
            WebStorage.getInstance().deleteAllData();
        }
        for (Tab tab : tabs) {
            if (tab.web != null) {
                tab.web.destroy();
                tab.web = null;
            }
        }
        super.onDestroy();
    }

    private Tab currentTab() {
        if (tabs.isEmpty()) return null;
        if (current < 0) current = 0;
        if (current >= tabs.size()) current = tabs.size() - 1;
        return tabs.get(current);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        // Top bar: lock, address, reload/stop.
        LinearLayout top = new LinearLayout(this);
        top.setOrientation(LinearLayout.HORIZONTAL);
        top.setGravity(Gravity.CENTER_VERTICAL);
        top.setPadding(dp(10), dp(8), dp(6), dp(8));

        lockIcon = new ImageView(this);
        lockIcon.setImageResource(R.drawable.ic_lock);
        top.addView(lockIcon, new LinearLayout.LayoutParams(dp(20), dp(20)));

        addressBar = new EditText(this);
        addressBar.setHint("Search or type URL");
        addressBar.setSingleLine(true);
        addressBar.setTextSize(14);
        addressBar.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        addressBar.setImeOptions(EditorInfo.IME_ACTION_GO);
        addressBar.setBackground(pillBackground());
        addressBar.setPadding(dp(14), dp(8), dp(14), dp(8));
        LinearLayout.LayoutParams addressParams = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        addressParams.setMargins(dp(8), 0, dp(4), 0);
        top.addView(addressBar, addressParams);
        addressBar.setOnEditorActionListener((view, actionId, event) -> {
            if (actionId == EditorInfo.IME_ACTION_GO
                    || (event != null && event.getKeyCode() == KeyEvent.KEYCODE_ENTER)) {
                String text = addressBar.getText().toString().trim();
                hideKeyboard();
                addressBar.clearFocus();
                if (!text.isEmpty()) loadInCurrentTab(normalizeInput(text));
                return true;
            }
            return false;
        });
        addressBar.setOnFocusChangeListener((view, hasFocus) -> {
            if (hasFocus) addressBar.selectAll();
        });

        reloadButton = iconButton(R.drawable.ic_refresh, "Reload");
        reloadButton.setOnClickListener(v -> {
            Tab tab = currentTab();
            if (tab == null || tab.home || tab.web == null) return;
            if (loading) tab.web.stopLoading();
            else tab.web.reload();
        });
        top.addView(reloadButton);
        root.addView(top);

        progress = new ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal);
        progress.setMax(100);
        progress.setVisibility(View.GONE);
        root.addView(progress, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(3)));

        content = new FrameLayout(this);
        root.addView(content, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        homeScroll = buildHome();
        content.addView(homeScroll, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        findBar = buildFindBar();
        findBar.setVisibility(View.GONE);
        root.addView(findBar);

        root.addView(buildBottomBar());
        setContentView(root);
    }

    private GradientDrawable pillBackground() {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setShape(GradientDrawable.RECTANGLE);
        drawable.setCornerRadius(dp(999));
        drawable.setColor(Color.rgb(243, 244, 246));
        return drawable;
    }

    private ImageButton iconButton(int icon, String description) {
        ImageButton button = new ImageButton(this);
        button.setImageResource(icon);
        button.setContentDescription(description);
        button.setBackgroundColor(Color.TRANSPARENT);
        button.setPadding(dp(10), dp(8), dp(10), dp(8));
        return button;
    }

    private LinearLayout buildBottomBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setBackgroundColor(Color.WHITE);
        bar.setPadding(dp(6), dp(4), dp(6), dp(4));

        backButton = iconButton(R.drawable.ic_back, "Back");
        backButton.setOnClickListener(v -> goBack());
        forwardButton = iconButton(R.drawable.ic_forward, "Forward");
        forwardButton.setOnClickListener(v -> {
            Tab tab = currentTab();
            if (tab != null && tab.web != null && tab.web.canGoForward()) {
                tab.web.goForward();
            }
        });
        ImageButton homeButton = iconButton(R.drawable.ic_home, "Home");
        homeButton.setOnClickListener(v -> showHome(currentTab()));

        tabCount = new TextView(this);
        tabCount.setText("1");
        tabCount.setTextSize(13);
        tabCount.setTypeface(Typeface.DEFAULT_BOLD);
        tabCount.setGravity(Gravity.CENTER);
        tabCount.setTextColor(Color.rgb(17, 17, 17));
        GradientDrawable box = new GradientDrawable();
        box.setShape(GradientDrawable.RECTANGLE);
        box.setCornerRadius(dp(6));
        box.setStroke(dp(2), Color.rgb(17, 17, 17));
        box.setColor(Color.WHITE);
        tabCount.setBackground(box);
        tabCount.setOnClickListener(v -> showTabs());

        ImageButton menuButton = iconButton(R.drawable.ic_menu, "Menu");
        menuButton.setOnClickListener(v -> showMenu());

        LinearLayout.LayoutParams weight = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        bar.addView(backButton, weight);
        bar.addView(forwardButton, weight);
        bar.addView(homeButton, weight);
        LinearLayout tabWrap = new LinearLayout(this);
        tabWrap.setGravity(Gravity.CENTER);
        tabWrap.addView(tabCount, new LinearLayout.LayoutParams(dp(30), dp(26)));
        bar.addView(tabWrap, weight);
        bar.addView(menuButton, weight);

        // Swipe left/right anywhere on the bar switches tabs.
        View.OnTouchListener swipe = new View.OnTouchListener() {
            private float downX = 0;
            private boolean swiped = false;

            @Override
            public boolean onTouch(View view, MotionEvent event) {
                if (event.getAction() == MotionEvent.ACTION_DOWN) {
                    downX = event.getX();
                    swiped = false;
                } else if (event.getAction() == MotionEvent.ACTION_MOVE) {
                    float dx = event.getX() - downX;
                    if (!swiped && Math.abs(dx) > dp(48)) {
                        swiped = true;
                        switchTabBy(dx < 0 ? 1 : -1);
                        return true;
                    }
                } else if (event.getAction() == MotionEvent.ACTION_UP && swiped) {
                    return true;
                }
                return false;
            }
        };
        applySwipeListener(bar, swipe);
        return bar;
    }

    /** Attaches the swipe listener to a view and all its children. The
     *  listener returns false for taps, so buttons still receive clicks. */
    private void applySwipeListener(View view, View.OnTouchListener listener) {
        view.setOnTouchListener(listener);
        if (view instanceof ViewGroup) {
            ViewGroup group = (ViewGroup) view;
            for (int i = 0; i < group.getChildCount(); i++) {
                applySwipeListener(group.getChildAt(i), listener);
            }
        }
    }

    private LinearLayout buildFindBar() {
        LinearLayout bar = new LinearLayout(this);
        bar.setOrientation(LinearLayout.HORIZONTAL);
        bar.setGravity(Gravity.CENTER_VERTICAL);
        bar.setPadding(dp(10), dp(6), dp(6), dp(6));
        bar.setBackgroundColor(Color.rgb(249, 250, 251));

        findField = new EditText(this);
        findField.setHint("Find in page");
        findField.setSingleLine(true);
        findField.setImeOptions(EditorInfo.IME_ACTION_SEARCH);
        bar.addView(findField, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        findField.setOnEditorActionListener((view, actionId, event) -> {
            findInPage(true);
            return true;
        });

        Button previous = new Button(this);
        previous.setText("Prev");
        previous.setOnClickListener(v -> findInPage(false));
        bar.addView(previous);
        Button next = new Button(this);
        next.setText("Next");
        next.setOnClickListener(v -> findInPage(true));
        bar.addView(next);
        ImageButton close = iconButton(R.drawable.ic_close, "Close find");
        close.setOnClickListener(v -> {
            findBar.setVisibility(View.GONE);
            Tab tab = currentTab();
            if (tab != null && tab.web != null) tab.web.clearMatches();
            hideKeyboard();
        });
        bar.addView(close);
        return bar;
    }

    private void findInPage(boolean forward) {
        Tab tab = currentTab();
        if (tab == null || tab.web == null) return;
        String query = findField.getText().toString();
        if (query.isEmpty()) return;
        tab.web.findAllAsync(query);
        tab.web.findNext(forward);
    }

    private void hideKeyboard() {
        InputMethodManager imm = (InputMethodManager)
                getSystemService(Context.INPUT_METHOD_SERVICE);
        View focus = getCurrentFocus();
        if (imm != null && focus != null) {
            imm.hideSoftInputFromWindow(focus.getWindowToken(), 0);
        }
    }

    // -------------------------------------------------------------- home page

    private ScrollView buildHome() {
        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.WHITE);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setGravity(Gravity.CENTER_HORIZONTAL);
        body.setPadding(dp(24), dp(12), dp(24), dp(32));
        scroll.addView(body);

        // Logo image: NERO wordmark (globe as the O) + BROWSER, black on
        // white. One centered image so it always sits straight.
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(false);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("NERO Browser");
        // True 1:1 square box for the 1:1 logo image: never zoomed/cropped.
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(
                dp(220), dp(220));
        logoParams.gravity = Gravity.CENTER_HORIZONTAL;
        body.addView(logo, logoParams);

        TextView tagline = new TextView(this);
        tagline.setText("Fast, light, private");
        tagline.setTextSize(12);
        tagline.setTextColor(Color.GRAY);
        tagline.setGravity(Gravity.CENTER);
        tagline.setPadding(0, dp(2), 0, dp(28));
        body.addView(tagline);

        LinearLayout searchRow = new LinearLayout(this);
        searchRow.setOrientation(LinearLayout.HORIZONTAL);
        searchRow.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable searchBg = new GradientDrawable();
        searchBg.setShape(GradientDrawable.RECTANGLE);
        searchBg.setCornerRadius(dp(999));
        searchBg.setStroke(dp(1), Color.rgb(209, 213, 219));
        searchBg.setColor(Color.WHITE);
        searchRow.setBackground(searchBg);
        searchRow.setPadding(dp(16), dp(4), dp(6), dp(4));

        EditText homeSearch = new EditText(this);
        homeSearch.setHint("Search or type URL");
        homeSearch.setSingleLine(true);
        homeSearch.setTextSize(14);
        homeSearch.setBackgroundColor(Color.TRANSPARENT);
        homeSearch.setImeOptions(EditorInfo.IME_ACTION_GO);
        searchRow.addView(homeSearch, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        homeSearch.setOnEditorActionListener((view, actionId, event) -> {
            String text = homeSearch.getText().toString().trim();
            if (!text.isEmpty()) {
                homeSearch.setText("");
                hideKeyboard();
                loadInCurrentTab(normalizeInput(text));
            }
            return true;
        });

        ImageButton qr = iconButton(R.drawable.ic_qr, "Scan QR code");
        qr.setOnClickListener(v -> startActivityForResult(
                new Intent(this, QrActivity.class), REQUEST_QR));
        searchRow.addView(qr);
        body.addView(searchRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        shortcutGrid = new GridLayout(this);
        shortcutGrid.setColumnCount(4);
        shortcutGrid.setPadding(0, dp(30), 0, 0);
        body.addView(shortcutGrid, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));

        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setPadding(0, dp(30), 0, 0);
        row.addView(homeButton(R.drawable.ic_bookmark, "Bookmarks",
                v -> showBookmarks()), weightParams());
        row.addView(homeButton(R.drawable.ic_clock, "History",
                v -> showHistory()), weightParams());
        row.addView(homeButton(R.drawable.ic_download, "Downloads",
                v -> openDownloads()), weightParams());
        body.addView(row, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT,
                LinearLayout.LayoutParams.WRAP_CONTENT));
        return scroll;
    }

    private LinearLayout.LayoutParams weightParams() {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f);
        params.setMargins(dp(4), 0, dp(4), 0);
        return params;
    }

    private LinearLayout homeButton(int icon, String text,
                                    View.OnClickListener listener) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(999));
        bg.setColor(Color.rgb(243, 244, 246));
        pill.setBackground(bg);
        pill.setPadding(dp(8), dp(10), dp(8), dp(10));
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        pill.addView(image, new LinearLayout.LayoutParams(dp(17), dp(17)));
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(12);
        label.setTypeface(Typeface.DEFAULT_BOLD);
        label.setTextColor(Color.rgb(17, 17, 17));
        label.setPadding(dp(6), 0, 0, 0);
        pill.addView(label);
        pill.setOnClickListener(listener);
        return pill;
    }

    private void refreshHome() {
        if (shortcutGrid == null) return;
        shortcutGrid.removeAllViews();
        List<Store.Item> shortcuts = Store.shortcuts(this);
        for (int i = 0; i < shortcuts.size(); i++) {
            final Store.Item item = shortcuts.get(i);
            final int index = i;
            LinearLayout cell = shortcutCell(item);
            cell.setOnClickListener(v -> loadInCurrentTab(normalizeInput(item.url)));
            cell.setOnLongClickListener(v -> {
                new AlertDialog.Builder(this)
                        .setTitle(item.title)
                        .setItems(new String[]{"Edit", "Delete"}, (dialog, which) -> {
                            if (which == 0) editShortcut(index);
                            else {
                                List<Store.Item> items = Store.shortcuts(this);
                                if (index < items.size()) items.remove(index);
                                Store.saveShortcuts(this, items);
                                refreshHome();
                            }
                        })
                        .show();
                return true;
            });
            shortcutGrid.addView(cell, cellParams());
        }
        LinearLayout add = addShortcutCell();
        add.setOnClickListener(v -> editShortcut(-1));
        shortcutGrid.addView(add, cellParams());
    }

    private GridLayout.LayoutParams cellParams() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = GridLayout.LayoutParams.WRAP_CONTENT;
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(4), dp(6), dp(4), dp(6));
        return params;
    }

    /** Shortcut tile: the site's real favicon in a light rounded square.
     *  Never a letter. Globe icon only while loading / if fetch fails. */
    private LinearLayout shortcutCell(Store.Item item) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout tile = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(16));
        bg.setColor(Color.rgb(243, 244, 246));
        bg.setStroke(dp(1), Color.rgb(229, 231, 235));
        tile.setBackground(bg);
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        String host = hostOfUrl(item.url);
        Bitmap cached = host.isEmpty() ? null : readCachedFavicon(host);
        if (cached != null) {
            icon.setImageBitmap(cached);
            icon.setPadding(dp(11), dp(11), dp(11), dp(11));
        } else {
            icon.setImageResource(R.drawable.ic_globe);
            icon.setPadding(dp(13), dp(13), dp(13), dp(13));
            if (!host.isEmpty()) downloadFavicon(host, item.url);
        }
        tile.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        cell.addView(tile, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView label = new TextView(this);
        label.setText(item.title);
        label.setTextSize(11);
        label.setMaxLines(1);
        label.setEllipsize(TextUtils.TruncateAt.END);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.rgb(55, 65, 81));
        label.setPadding(0, dp(6), 0, 0);
        cell.addView(label);
        return cell;
    }

    private LinearLayout addShortcutCell() {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        FrameLayout tile = new FrameLayout(this);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(16));
        bg.setColor(Color.WHITE);
        bg.setStroke(dp(1), Color.rgb(156, 163, 175), dp(5), dp(4));
        tile.setBackground(bg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.drawable.ic_plus);
        icon.setPadding(dp(15), dp(15), dp(15), dp(15));
        tile.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        cell.addView(tile, new LinearLayout.LayoutParams(dp(54), dp(54)));
        TextView label = new TextView(this);
        label.setText("Add");
        label.setTextSize(11);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.rgb(55, 65, 81));
        label.setPadding(0, dp(6), 0, 0);
        cell.addView(label);
        return cell;
    }

    private String hostOfUrl(String url) {
        if (url == null) return "";
        try {
            String host = Uri.parse(normalizeInput(url)).getHost();
            return host == null ? "" : host.toLowerCase();
        } catch (Exception e) {
            return "";
        }
    }

    private File faviconFile(String host) {
        File dir = new File(getCacheDir(), "favicons");
        if (!dir.exists()) dir.mkdirs();
        return new File(dir, host.replaceAll("[^A-Za-z0-9._-]", "_") + ".png");
    }

    private Bitmap readCachedFavicon(String host) {
        try {
            File file = faviconFile(host);
            if (file.exists() && file.length() > 0) {
                return BitmapFactory.decodeFile(file.getAbsolutePath());
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private void saveCachedFavicon(String host, Bitmap bitmap) {
        if (host == null || host.isEmpty() || bitmap == null) return;
        try (FileOutputStream out = new FileOutputStream(faviconFile(host))) {
            bitmap.compress(Bitmap.CompressFormat.PNG, 100, out);
        } catch (Exception ignored) {
        }
    }

    /** Downloads https://<host>/favicon.ico once, caches it as PNG, then
     *  refreshes the home grid. No third-party favicon service is used. */
    private void downloadFavicon(String host, String pageUrl) {
        synchronized (faviconDownloads) {
            if (faviconDownloads.contains(host)) return;
            faviconDownloads.add(host);
        }
        new Thread(() -> {
            Bitmap bitmap = null;
            HttpURLConnection connection = null;
            try {
                URL url = new URL("https://" + host + "/favicon.ico");
                connection = (HttpURLConnection) url.openConnection();
                connection.setConnectTimeout(6000);
                connection.setReadTimeout(6000);
                connection.setInstanceFollowRedirects(true);
                connection.setRequestProperty("User-Agent", "Mozilla/5.0");
                try (InputStream in = connection.getInputStream()) {
                    bitmap = BitmapFactory.decodeStream(in);
                }
            } catch (Exception ignored) {
            } finally {
                if (connection != null) connection.disconnect();
            }
            final Bitmap result = bitmap;
            runOnUiThread(() -> {
                synchronized (faviconDownloads) {
                    faviconDownloads.remove(host);
                }
                if (result != null) {
                    saveCachedFavicon(host, result);
                    if (homeScroll != null
                            && homeScroll.getVisibility() == View.VISIBLE) {
                        refreshHome();
                    }
                }
            });
        }).start();
    }

    private void editShortcut(int index) {
        List<Store.Item> items = Store.shortcuts(this);
        Store.Item existing = index >= 0 && index < items.size() ? items.get(index) : null;
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        EditText titleField = new EditText(this);
        titleField.setHint("Name");
        titleField.setSingleLine(true);
        if (existing != null) titleField.setText(existing.title);
        form.addView(titleField);
        EditText urlField = new EditText(this);
        urlField.setHint("URL");
        urlField.setSingleLine(true);
        urlField.setInputType(InputType.TYPE_CLASS_TEXT
                | InputType.TYPE_TEXT_VARIATION_URI);
        if (existing != null) urlField.setText(existing.url);
        form.addView(urlField);
        new AlertDialog.Builder(this)
                .setTitle(existing == null ? "Add shortcut" : "Edit shortcut")
                .setView(form)
                .setPositiveButton("Save", (dialog, which) -> {
                    String url = urlField.getText().toString().trim();
                    if (url.isEmpty()) return;
                    String title = titleField.getText().toString().trim();
                    if (title.isEmpty()) title = url;
                    List<Store.Item> updated = Store.shortcuts(this);
                    if (existing != null && index < updated.size()) {
                        updated.set(index, new Store.Item(title, url, 0));
                    } else {
                        updated.add(new Store.Item(title, url, 0));
                    }
                    Store.saveShortcuts(this, updated);
                    refreshHome();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    // ------------------------------------------------------------------- tabs

    private void openInNewTab(String url, boolean incognito) {
        Tab tab = new Tab();
        tab.incognito = incognito;
        tab.desktop = prefs.getBoolean(Store.KEY_DESKTOP_DEFAULT, false);
        if (url != null) {
            tab.home = false;
            tab.url = url;
        }
        hibernate(currentTab());
        tabs.add(tab);
        current = tabs.size() - 1;
        activate(tab);
    }

    private void switchTabBy(int delta) {
        if (tabs.size() < 2) return;
        int target = current + delta;
        if (target < 0) target = tabs.size() - 1;
        if (target >= tabs.size()) target = 0;
        switchTo(target);
    }

    private void switchTo(int index) {
        if (index == current || index < 0 || index >= tabs.size()) return;
        hibernate(currentTab());
        current = index;
        activate(tabs.get(current));
    }

    private void closeTab(int index) {
        if (index < 0 || index >= tabs.size()) return;
        boolean wasCurrent = index == current;
        Tab closing = tabs.remove(index);
        if (closing.web != null) {
            if (closing.web.getParent() != null) {
                content.removeView(closing.web);
            }
            closing.web.destroy();
            closing.web = null;
        }
        if (closing.preview != null) {
            closing.preview.recycle();
            closing.preview = null;
        }
        if (closing.favicon != null) {
            closing.favicon.recycle();
            closing.favicon = null;
        }
        if (closing.incognito) clearSessionCookies();
        closedTabs.add(closing);
        while (closedTabs.size() > 20) closedTabs.remove(0);
        if (tabs.isEmpty()) {
            Tab fresh = new Tab();
            tabs.add(fresh);
            current = 0;
            activate(fresh);
            return;
        }
        if (index < current) {
            current--;
        } else if (wasCurrent) {
            current = Math.min(index, tabs.size() - 1);
        }
        if (current < 0) current = 0;
        if (current >= tabs.size()) current = tabs.size() - 1;
        Tab now = tabs.get(current);
        if (wasCurrent || (!now.home && now.web == null)) {
            activate(now);
        } else {
            updateChrome();
        }
    }

    private void restoreClosedTab() {
        if (closedTabs.isEmpty()) {
            Toast.makeText(this, "No closed tab", Toast.LENGTH_SHORT).show();
            return;
        }
        Tab tab = closedTabs.remove(closedTabs.size() - 1);
        tab.state = null;
        hibernate(currentTab());
        tabs.add(tab);
        current = tabs.size() - 1;
        activate(tab);
    }

    /** Captures a small preview bitmap of the live page for the tab card.
     *  Capped at 360x640 so many tabs stay cheap on a low-RAM phone. */
    private void capturePreview(Tab tab) {
        if (tab == null || tab.web == null || tab.home) return;
        WebView web = tab.web;
        int width = web.getWidth();
        int height = web.getHeight();
        if (width <= 0 || height <= 0) return;
        try {
            float scale = Math.min(360f / width, 640f / height);
            if (scale > 1f) scale = 1f;
            int outWidth = Math.max(1, Math.round(width * scale));
            int outHeight = Math.max(1, Math.round(height * scale));
            Bitmap bitmap = Bitmap.createBitmap(outWidth, outHeight,
                    Bitmap.Config.ARGB_8888);
            Canvas canvas = new Canvas(bitmap);
            canvas.scale(scale, scale);
            web.draw(canvas);
            if (tab.preview != null && tab.preview != bitmap) {
                tab.preview.recycle();
            }
            tab.preview = bitmap;
        } catch (Exception ignored) {
        }
    }

    /** Saves state and destroys the WebView so inactive tabs use no RAM. */
    private void hibernate(Tab tab) {
        if (tab == null || tab.web == null) return;
        capturePreview(tab);
        if (tab.web.getUrl() != null) tab.url = tab.web.getUrl();
        if (tab.web.getTitle() != null) tab.title = tab.web.getTitle();
        Bundle state = new Bundle();
        tab.web.saveState(state);
        tab.state = state;
        content.removeView(tab.web);
        tab.web.destroy();
        tab.web = null;
    }

    private void activate(Tab tab) {
        // Remove any other live WebView from the container.
        for (int i = content.getChildCount() - 1; i >= 0; i--) {
            View child = content.getChildAt(i);
            if (child instanceof WebView) content.removeView(child);
        }
        if (tab.home) {
            homeScroll.setVisibility(View.VISIBLE);
            refreshHome();
        } else {
            homeScroll.setVisibility(View.GONE);
            if (tab.web == null) tab.web = createWebView(tab);
            content.addView(tab.web, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            if (tab.sourceHtml != null) {
                tab.state = null;
                tab.web.loadDataWithBaseURL(tab.sourceBase, tab.sourceHtml,
                        "text/html", "utf-8", null);
            } else {
                boolean restored = false;
                if (tab.state != null) {
                    restored = tab.web.restoreState(tab.state) != null;
                    tab.state = null;
                }
                if ((!restored || tab.web.getUrl() == null)
                        && tab.url != null && !HOME_URL.equals(tab.url)) {
                    tab.web.loadUrl(tab.url);
                }
            }
        }
        updateChrome();
    }

    private void showHome(Tab tab) {
        if (tab == null) return;
        tab.home = true;
        tab.title = "Home";
        tab.url = HOME_URL;
        tab.noHistory = false;
        tab.sourceHtml = null;
        tab.sourceBase = null;
        if (tab.preview != null) {
            tab.preview.recycle();
            tab.preview = null;
        }
        if (tab.web != null) {
            content.removeView(tab.web);
            tab.web.destroy();
            tab.web = null;
            tab.state = null;
        }
        homeScroll.setVisibility(View.VISIBLE);
        refreshHome();
        updateChrome();
    }

    private void loadInCurrentTab(String url) {
        Tab tab = currentTab();
        if (tab == null) return;
        if (HOME_URL.equals(url)) {
            showHome(tab);
            return;
        }
        tab.home = false;
        tab.url = url;
        tab.noHistory = false;
        tab.sourceHtml = null;
        tab.sourceBase = null;
        homeScroll.setVisibility(View.GONE);
        if (tab.web == null) {
            tab.web = createWebView(tab);
            content.addView(tab.web, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        }
        tab.resources.clear();
        tab.web.loadUrl(url);
        updateChrome();
    }

    private String normalizeInput(String text) {
        String input = text.trim();
        if (input.isEmpty()) return HOME_URL;
        if (HOME_URL.equals(input)) return HOME_URL;
        String lower = input.toLowerCase();
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("about:") || lower.startsWith("data:")
                || lower.startsWith("view-source:")
                || lower.startsWith("file:")) {
            return input;
        }
        boolean looksLikeHost = !input.contains(" ")
                && input.contains(".")
                && !input.startsWith(".")
                && !input.endsWith(".");
        if (looksLikeHost) return "https://" + input;
        return Store.searchUrl(this, input);
    }

    private void updateChrome() {
        Tab tab = currentTab();
        if (tab == null) return;
        tabCount.setText(String.valueOf(tabs.size()));
        if (!addressBar.hasFocus()) {
            String shown = tab.home ? "" : tab.url;
            if (tab.sourceHtml != null && tab.url != null) {
                shown = "view-source:" + tab.url;
            }
            addressBar.setText(shown);
        }
        boolean secure = tab.url != null && tab.url.startsWith("https://");
        lockIcon.setImageResource(secure ? R.drawable.ic_lock : R.drawable.ic_globe);
        lockIcon.setAlpha(tab.home ? 0.4f : 1f);
        reloadButton.setImageResource(loading ? R.drawable.ic_close
                : R.drawable.ic_refresh);
        boolean canBack = tab.web != null && tab.web.canGoBack();
        boolean canForward = tab.web != null && tab.web.canGoForward();
        backButton.setAlpha(canBack || !tab.home ? 1f : 0.3f);
        forwardButton.setAlpha(canForward ? 1f : 0.3f);
        if (tab.incognito) {
            addressBar.setHint("Incognito - search or type URL");
        } else {
            addressBar.setHint("Search or type URL");
        }
    }

    private void goBack() {
        Tab tab = currentTab();
        if (tab == null) return;
        if (findBar.getVisibility() == View.VISIBLE) {
            findBar.setVisibility(View.GONE);
            if (tab.web != null) tab.web.clearMatches();
            return;
        }
        if (tab.web != null && tab.web.canGoBack()) {
            tab.web.goBack();
        } else if (!tab.home) {
            showHome(tab);
        } else {
            moveTaskToBack(true);
        }
    }

    @Override
    public void onBackPressed() {
        goBack();
    }

    // ---------------------------------------------------------------- WebView

    private WebView createWebView(Tab tab) {
        WebView web = new WebView(this);
        web.setLayoutParams(new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        applySettings(tab, web);
        web.setWebViewClient(new NeroWebViewClient(tab));
        web.setWebChromeClient(new NeroChromeClient(tab));
        web.setDownloadListener((url, userAgent, contentDisposition, mimeType, length) ->
                download(url, userAgent, contentDisposition, mimeType));
        registerForContextMenu(web);
        return web;
    }

    private void applySettings(Tab tab) {
        if (tab != null && tab.web != null) applySettings(tab, tab.web);
    }

    private void applySettings(Tab tab, WebView web) {
        WebSettings settings = web.getSettings();
        settings.setJavaScriptEnabled(prefs.getBoolean(Store.KEY_JAVASCRIPT, true));
        settings.setDomStorageEnabled(true);
        settings.setDatabaseEnabled(true);
        settings.setLoadsImagesAutomatically(
                prefs.getBoolean(Store.KEY_LOAD_IMAGES, true));
        settings.setBlockNetworkImage(!prefs.getBoolean(Store.KEY_LOAD_IMAGES, true));
        settings.setBuiltInZoomControls(true);
        settings.setDisplayZoomControls(false);
        settings.setSupportZoom(true);
        // Mobile: honor the page viewport at device width.
        // Desktop: wide viewport + overview zoom-out, plus a forced
        // width=1280 viewport meta injected after load (see
        // injectDesktopViewport), so responsive sites really switch layout.
        settings.setUseWideViewPort(true);
        settings.setLoadWithOverviewMode(tab.desktop);
        web.setInitialScale(0);
        settings.setTextZoom(prefs.getInt(Store.KEY_TEXT_SIZE, 100));
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        settings.setSupportMultipleWindows(true);
        settings.setJavaScriptCanOpenWindowsAutomatically(true);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setCacheMode(tab.incognito
                ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        settings.setGeolocationEnabled(false);

        String preset = prefs.getString(Store.KEY_USER_AGENT, Store.UA_MOBILE);
        String ua = tab.desktop ? Store.DESKTOP_UA : Store.userAgentFor(this, preset);
        settings.setUserAgentString(ua);

        CookieManager cookies = CookieManager.getInstance();
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web,
                prefs.getBoolean(Store.KEY_THIRD_PARTY_COOKIES, true));
    }

    /** Forces a desktop-width viewport so responsive sites render their
     *  desktop layout. Injected on page commit/finish and on toggle. */
    private void injectDesktopViewport(Tab tab) {
        if (tab == null || tab.web == null) return;
        String js = tab.desktop
                ? "(function(){var m=document.querySelector('meta[name=viewport]');"
                + "if(!m){m=document.createElement('meta');m.name='viewport';"
                + "(document.head||document.documentElement).appendChild(m);}"
                + "m.setAttribute('content','width=1280');})()"
                : "(function(){var m=document.querySelector('meta[name=viewport]');"
                + "if(m)m.setAttribute('content',"
                + "'width=device-width, initial-scale=1');})()";
        tab.web.evaluateJavascript(js, null);
    }

    private void injectNightMode(Tab tab) {
        if (tab == null || tab.web == null) return;
        boolean night = prefs.getBoolean(Store.KEY_NIGHT_MODE, false);
        String js = night
                ? "(function(){var s=document.getElementById('nero-night');"
                + "if(!s){s=document.createElement('style');s.id='nero-night';"
                + "(document.head||document.documentElement).appendChild(s);}"
                + "s.textContent='html{filter:invert(1) hue-rotate(180deg);"
                + "background:#111;}img,video,canvas,iframe{"
                + "filter:invert(1) hue-rotate(180deg);}';})()"
                : "(function(){var s=document.getElementById('nero-night');"
                + "if(s)s.remove();})()";
        tab.web.evaluateJavascript(js, null);
    }

    private final class NeroWebViewClient extends WebViewClient {
        private final Tab tab;

        NeroWebViewClient(Tab tab) {
            this.tab = tab;
        }

        @Override
        public WebResourceResponse shouldInterceptRequest(WebView view,
                                                          WebResourceRequest request) {
            String url = request.getUrl() == null ? null : request.getUrl().toString();
            if (url != null && (url.startsWith("http://") || url.startsWith("https://"))) {
                tab.resources.add(url);
                if (prefs.getBoolean(Store.KEY_AD_BLOCK, true)
                        && AdBlock.isBlocked(url)) {
                    return new WebResourceResponse("text/plain", "utf-8",
                            new ByteArrayInputStream(new byte[0]));
                }
            }
            return null;
        }

        @Override
        public boolean shouldOverrideUrlLoading(WebView view, WebResourceRequest request) {
            Uri uri = request.getUrl();
            if (uri == null) return false;
            String scheme = uri.getScheme();
            if ("http".equals(scheme) || "https".equals(scheme)
                    || "about".equals(scheme) || "data".equals(scheme)) {
                return false;
            }
            try {
                Intent intent = new Intent(Intent.ACTION_VIEW, uri);
                startActivity(intent);
            } catch (Exception e) {
                Toast.makeText(MainActivity.this,
                        "No app can open this link", Toast.LENGTH_SHORT).show();
            }
            return true;
        }

        @Override
        public void onPageStarted(WebView view, String url, android.graphics.Bitmap favicon) {
            tab.url = url;
            tab.home = false;
            if (tab == currentTab()) {
                loading = true;
                progress.setVisibility(View.VISIBLE);
                updateChrome();
            }
        }

        @Override
        public void onPageCommitVisible(WebView view, String url) {
            if (tab.desktop) injectDesktopViewport(tab);
        }

        @Override
        public void onPageFinished(WebView view, String url) {
            tab.url = url;
            if (view.getTitle() != null && tab.sourceHtml == null) {
                tab.title = view.getTitle();
            }
            boolean recordable = url != null
                    && (url.startsWith("http://") || url.startsWith("https://"));
            if (!tab.incognito && !tab.noHistory && recordable) {
                Store.addHistory(MainActivity.this, tab.title, url);
            }
            if (tab.desktop) injectDesktopViewport(tab);
            if (prefs.getBoolean(Store.KEY_AD_BLOCK, true)) {
                view.evaluateJavascript(AdBlock.COSMETIC_JS, null);
            }
            injectNightMode(tab);
            view.postDelayed(() -> {
                if (tab.web == view) capturePreview(tab);
            }, 350);
            if (tab == currentTab()) {
                loading = false;
                progress.setVisibility(View.GONE);
                updateChrome();
            }
        }

        @Override
        public void onReceivedSslError(WebView view, SslErrorHandler handler,
                                       SslError error) {
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Certificate problem")
                    .setMessage("The security certificate for this site could not be "
                            + "verified. Continue anyway?")
                    .setPositiveButton("Continue", (dialog, which) -> handler.proceed())
                    .setNegativeButton("Go back", (dialog, which) -> handler.cancel())
                    .setOnCancelListener(dialog -> handler.cancel())
                    .show();
        }
    }

    private final class NeroChromeClient extends WebChromeClient {
        private final Tab tab;

        NeroChromeClient(Tab tab) {
            this.tab = tab;
        }

        @Override
        public void onProgressChanged(WebView view, int newProgress) {
            if (tab != currentTab()) return;
            progress.setProgress(newProgress);
            progress.setVisibility(newProgress >= 100 ? View.GONE : View.VISIBLE);
            loading = newProgress < 100;
            updateChrome();
        }

        @Override
        public void onReceivedTitle(WebView view, String title) {
            if (title != null) tab.title = title;
        }

        @Override
        public void onReceivedIcon(WebView view, Bitmap icon) {
            if (icon == null) return;
            try {
                Bitmap scaled = icon;
                if (icon.getWidth() > 96 || icon.getHeight() > 96) {
                    scaled = Bitmap.createScaledBitmap(icon, 96, 96, true);
                }
                if (tab.favicon != null && tab.favicon != scaled) {
                    tab.favicon.recycle();
                }
                tab.favicon = scaled;
                String host = hostOfUrl(tab.url);
                if (!host.isEmpty()) {
                    saveCachedFavicon(host, scaled);
                    for (Store.Item item : Store.shortcuts(MainActivity.this)) {
                        if (host.equals(hostOfUrl(item.url))
                                && homeScroll != null
                                && homeScroll.getVisibility() == View.VISIBLE) {
                            refreshHome();
                            break;
                        }
                    }
                }
            } catch (Exception ignored) {
            }
        }

        @Override
        public boolean onShowFileChooser(WebView webView,
                                         ValueCallback<Uri[]> callback,
                                         FileChooserParams params) {
            if (fileCallback != null) fileCallback.onReceiveValue(null);
            fileCallback = callback;
            Intent intent = new Intent(Intent.ACTION_GET_CONTENT);
            intent.setType("*/*");
            intent.addCategory(Intent.CATEGORY_OPENABLE);
            intent.putExtra(Intent.EXTRA_ALLOW_MULTIPLE, true);
            try {
                startActivityForResult(
                        Intent.createChooser(intent, "Choose file"), REQUEST_FILE);
            } catch (Exception e) {
                fileCallback = null;
                return false;
            }
            return true;
        }

        @Override
        public boolean onCreateWindow(WebView view, boolean isDialog,
                                      boolean isUserGesture, android.os.Message resultMsg) {
            Tab popup = new Tab();
            popup.incognito = tab.incognito;
            popup.desktop = tab.desktop;
            popup.home = false;
            popup.url = "about:blank";
            hibernate(currentTab());
            tabs.add(popup);
            current = tabs.size() - 1;
            popup.web = createWebView(popup);
            homeScroll.setVisibility(View.GONE);
            content.addView(popup.web, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
            WebView.WebViewTransport transport =
                    (WebView.WebViewTransport) resultMsg.obj;
            transport.setWebView(popup.web);
            resultMsg.sendToTarget();
            updateChrome();
            return true;
        }

        @Override
        public boolean onJsAlert(WebView view, String url, String message,
                                 JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("OK", (dialog, which) -> result.confirm())
                    .setOnCancelListener(dialog -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onJsConfirm(WebView view, String url, String message,
                                   JsResult result) {
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setPositiveButton("OK", (dialog, which) -> result.confirm())
                    .setNegativeButton("Cancel", (dialog, which) -> result.cancel())
                    .setOnCancelListener(dialog -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public boolean onJsPrompt(WebView view, String url, String message,
                                  String defaultValue, JsPromptResult result) {
            EditText input = new EditText(MainActivity.this);
            input.setText(defaultValue == null ? "" : defaultValue);
            new AlertDialog.Builder(MainActivity.this)
                    .setMessage(message)
                    .setView(input)
                    .setPositiveButton("OK", (dialog, which) ->
                            result.confirm(input.getText().toString()))
                    .setNegativeButton("Cancel", (dialog, which) -> result.cancel())
                    .setOnCancelListener(dialog -> result.cancel())
                    .show();
            return true;
        }

        @Override
        public void onGeolocationPermissionsShowPrompt(
                String origin, GeolocationPermissions.Callback callback) {
            callback.invoke(origin, false, false);
        }

        @Override
        public void onPermissionRequest(PermissionRequest request) {
            request.deny();
        }
    }

    @Override
    public void onCreateContextMenu(ContextMenu menu, View view,
                                    ContextMenu.ContextMenuInfo menuInfo) {
        super.onCreateContextMenu(menu, view, menuInfo);
        Tab tab = currentTab();
        if (tab == null || tab.web == null) return;
        WebView.HitTestResult result = tab.web.getHitTestResult();
        final String extra = result.getExtra();
        if (extra == null) return;
        int type = result.getType();
        boolean isLink = type == WebView.HitTestResult.SRC_ANCHOR_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        boolean isImage = type == WebView.HitTestResult.IMAGE_TYPE
                || type == WebView.HitTestResult.SRC_IMAGE_ANCHOR_TYPE;
        if (!isLink && !isImage) return;
        menu.setHeaderTitle(extra);
        if (isLink) {
            menu.add(0, 1, 0, "Open in new tab");
            menu.add(0, 2, 0, "Copy link");
        }
        if (isImage) {
            menu.add(0, 3, 0, "Download image");
            menu.add(0, 4, 0, "Copy image link");
        }
        menuExtra = extra;
    }

    private String menuExtra;

    @Override
    public boolean onContextItemSelected(MenuItem item) {
        if (menuExtra == null) return super.onContextItemSelected(item);
        switch (item.getItemId()) {
            case 1:
                openInNewTab(menuExtra, currentTab() != null && currentTab().incognito);
                return true;
            case 2:
            case 4:
                copyText(menuExtra);
                return true;
            case 3:
                download(menuExtra, null, null, null);
                return true;
            default:
                return super.onContextItemSelected(item);
        }
    }

    // ------------------------------------------------------------- menu/lists

    private static final class MenuEntry {
        final int icon;
        final String label;
        final String state;
        final Runnable action;

        MenuEntry(int icon, String label, String state, Runnable action) {
            this.icon = icon;
            this.label = label;
            this.state = state;
            this.action = action;
        }
    }

    /** Bottom-sheet menu: 4-column grid of icon + label items. */
    private void showMenu() {
        Tab tab = currentTab();
        boolean adBlock = prefs.getBoolean(Store.KEY_AD_BLOCK, true);
        boolean desktop = tab != null && tab.desktop;

        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setShape(GradientDrawable.RECTANGLE);
        rootBg.setCornerRadii(new float[]{
                dp(24), dp(24), dp(24), dp(24), 0, 0, 0, 0});
        rootBg.setColor(Color.WHITE);
        root.setBackground(rootBg);
        root.setPadding(dp(14), dp(10), dp(14), dp(18));

        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setShape(GradientDrawable.RECTANGLE);
        handleBg.setCornerRadius(dp(999));
        handleBg.setColor(Color.rgb(209, 213, 219));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleParams =
                new LinearLayout.LayoutParams(dp(44), dp(5));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, dp(12));
        root.addView(handle, handleParams);

        TextView heading = new TextView(this);
        heading.setText(tab != null && tab.incognito ? "Menu - Incognito" : "Menu");
        heading.setTextSize(17);
        heading.setTypeface(Typeface.DEFAULT_BOLD);
        heading.setTextColor(Color.BLACK);
        heading.setPadding(dp(6), 0, 0, dp(10));
        root.addView(heading);

        List<MenuEntry> items = new ArrayList<>();
        items.add(new MenuEntry(R.drawable.ic_plus, "New tab", null,
                () -> openInNewTab(null, false)));
        items.add(new MenuEntry(R.drawable.ic_incognito, "Incognito", null,
                () -> openInNewTab(null, true)));
        items.add(new MenuEntry(R.drawable.ic_restore, "Restore", null,
                this::restoreClosedTab));
        items.add(new MenuEntry(R.drawable.ic_bookmark, "Bookmarks", null,
                this::showBookmarks));
        items.add(new MenuEntry(R.drawable.ic_clock, "History", null,
                this::showHistory));
        items.add(new MenuEntry(R.drawable.ic_download, "Downloads", null,
                this::openDownloads));
        items.add(new MenuEntry(R.drawable.ic_star, "Add bookmark", null,
                this::addCurrentBookmark));
        items.add(new MenuEntry(R.drawable.ic_monitor, "Desktop site",
                desktop ? "On" : "Off", this::toggleDesktop));
        items.add(new MenuEntry(R.drawable.ic_shield, "Ad blocker",
                adBlock ? "On" : "Off", this::toggleAdBlock));
        items.add(new MenuEntry(R.drawable.ic_search, "Find in page", null, () -> {
            findBar.setVisibility(View.VISIBLE);
            findField.requestFocus();
        }));
        items.add(new MenuEntry(R.drawable.ic_code, "View source", null,
                this::viewSource));
        items.add(new MenuEntry(R.drawable.ic_eye, "Resource sniffer", null,
                this::showSniffer));
        items.add(new MenuEntry(R.drawable.ic_qr, "QR scan", null,
                () -> startActivityForResult(
                        new Intent(this, QrActivity.class), REQUEST_QR)));
        items.add(new MenuEntry(R.drawable.ic_save, "Save page", null,
                this::savePage));
        items.add(new MenuEntry(R.drawable.ic_share, "Share", null,
                this::shareCurrent));
        items.add(new MenuEntry(R.drawable.ic_link, "Copy link", null, () -> {
            Tab current = currentTab();
            if (current != null) copyText(current.url);
        }));
        items.add(new MenuEntry(R.drawable.ic_id, "User agent", null,
                this::chooseUserAgent));
        items.add(new MenuEntry(R.drawable.ic_trash, "Clear data", null,
                this::showClearData));
        items.add(new MenuEntry(R.drawable.ic_gear, "Settings", null,
                () -> startActivity(new Intent(this, SettingsActivity.class))));

        GridLayout grid = new GridLayout(this);
        grid.setColumnCount(4);
        for (MenuEntry item : items) {
            grid.addView(menuCell(item, dialog), menuCellParams());
        }
        ScrollView scroll = new ScrollView(this);
        scroll.addView(grid);
        root.addView(scroll);

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
        }
        dialog.show();
    }

    private GridLayout.LayoutParams menuCellParams() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = GridLayout.LayoutParams.WRAP_CONTENT;
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(2), dp(6), dp(2), dp(6));
        return params;
    }

    private LinearLayout menuCell(MenuEntry item, Dialog dialog) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(2), dp(6), dp(2), dp(6));

        FrameLayout circle = new FrameLayout(this);
        GradientDrawable circleBg = new GradientDrawable();
        circleBg.setShape(GradientDrawable.OVAL);
        boolean active = "On".equals(item.state);
        circleBg.setColor(active ? Color.BLACK : Color.rgb(243, 244, 246));
        circle.setBackground(circleBg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(item.icon);
        if (active) icon.setColorFilter(Color.WHITE);
        icon.setPadding(dp(13), dp(13), dp(13), dp(13));
        circle.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        cell.addView(circle, new LinearLayout.LayoutParams(dp(52), dp(52)));

        TextView label = new TextView(this);
        label.setText(item.state == null
                ? item.label : item.label + " " + item.state);
        label.setTextSize(11);
        label.setMaxLines(2);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.rgb(17, 17, 17));
        label.setPadding(0, dp(6), 0, 0);
        cell.addView(label);

        cell.setOnClickListener(v -> {
            dialog.dismiss();
            item.action.run();
        });
        return cell;
    }

    private void toggleAdBlock() {
        boolean now = !prefs.getBoolean(Store.KEY_AD_BLOCK, true);
        prefs.edit().putBoolean(Store.KEY_AD_BLOCK, now).apply();
        Toast.makeText(this, now ? "Ad blocker on" : "Ad blocker off",
                Toast.LENGTH_SHORT).show();
        Tab tab = currentTab();
        if (tab != null && tab.web != null && !tab.home) tab.web.reload();
    }

    /** Full-screen tab overview: Normal / Incognito sections, 9:16 cards
     *  with real page previews, like a normal browser. */
    private void showTabs() {
        capturePreview(currentTab());
        Tab current = currentTab();
        overviewIncognito = current != null && current.incognito;

        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        tabOverviewDialog = dialog;

        tabOverviewRoot = new LinearLayout(this);
        tabOverviewRoot.setOrientation(LinearLayout.VERTICAL);

        // Segmented control: Normal | Incognito
        LinearLayout segmentWrap = new LinearLayout(this);
        segmentWrap.setOrientation(LinearLayout.HORIZONTAL);
        segmentWrap.setGravity(Gravity.CENTER_VERTICAL);
        segmentWrap.setPadding(dp(16), dp(14), dp(16), dp(4));
        LinearLayout segment = new LinearLayout(this);
        segment.setOrientation(LinearLayout.HORIZONTAL);
        GradientDrawable segmentBg = new GradientDrawable();
        segmentBg.setShape(GradientDrawable.RECTANGLE);
        segmentBg.setCornerRadius(dp(999));
        segmentBg.setColor(Color.rgb(229, 231, 235));
        segment.setBackground(segmentBg);
        segment.setPadding(dp(4), dp(4), dp(4), dp(4));
        tabNormalSegment = segmentButton(false);
        tabNormalSegment.setOnClickListener(v -> {
            overviewIncognito = false;
            rebuildTabOverview();
        });
        tabIncognitoSegment = segmentButton(true);
        tabIncognitoSegment.setOnClickListener(v -> {
            overviewIncognito = true;
            rebuildTabOverview();
        });
        segment.addView(tabNormalSegment, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        segment.addView(tabIncognitoSegment, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        segmentWrap.addView(segment, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        tabOverviewRoot.addView(segmentWrap);

        // Header actions: Restore | New | Close, as icon+label pills.
        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(8), dp(16), dp(10));
        tabRestorePill = pillButton(R.drawable.ic_restore, "Restore");
        tabRestorePill.setOnClickListener(v -> {
            if (closedTabs.isEmpty()) {
                Toast.makeText(this, "No closed tab", Toast.LENGTH_SHORT).show();
            } else {
                dialog.dismiss();
                restoreClosedTab();
            }
        });
        header.addView(tabRestorePill);
        View spacer = new View(this);
        header.addView(spacer, new LinearLayout.LayoutParams(
                0, 1, 1f));
        tabNewPill = pillButton(R.drawable.ic_plus, "New tab");
        tabNewPill.setOnClickListener(v -> {
            dialog.dismiss();
            openInNewTab(null, overviewIncognito);
        });
        header.addView(tabNewPill);
        LinearLayout closePill = pillButton(R.drawable.ic_close, "Close");
        closePill.setOnClickListener(v -> dialog.dismiss());
        LinearLayout.LayoutParams closeParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT,
                LinearLayout.LayoutParams.WRAP_CONTENT);
        closeParams.setMargins(dp(8), 0, 0, 0);
        header.addView(closePill, closeParams);
        tabOverviewRoot.addView(header);

        tabOverviewScroll = new ScrollView(this);
        tabOverviewGrid = new GridLayout(this);
        tabOverviewGrid.setColumnCount(2);
        tabOverviewGrid.setPadding(dp(10), dp(4), dp(10), dp(20));
        tabOverviewScroll.addView(tabOverviewGrid);
        tabOverviewRoot.addView(tabOverviewScroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(tabOverviewRoot);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        }
        rebuildTabOverview();
        dialog.show();
    }

    private TextView segmentButton(boolean incognitoSide) {
        TextView button = new TextView(this);
        button.setGravity(Gravity.CENTER);
        button.setTextSize(14);
        button.setTypeface(Typeface.DEFAULT_BOLD);
        button.setPadding(dp(10), dp(9), dp(10), dp(9));
        return button;
    }

    private void styleSegment(TextView button, boolean selected,
                              boolean darkTheme, String label) {
        button.setText(label);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(999));
        if (selected) {
            bg.setColor(darkTheme ? Color.WHITE : Color.BLACK);
            button.setTextColor(darkTheme ? Color.BLACK : Color.WHITE);
        } else {
            bg.setColor(Color.TRANSPARENT);
            button.setTextColor(darkTheme
                    ? Color.rgb(209, 213, 219) : Color.rgb(55, 65, 81));
        }
        button.setBackground(bg);
    }

    /** Clean icon+label pill button used in the tab overview header. */
    private LinearLayout pillButton(int icon, String label) {
        LinearLayout pill = new LinearLayout(this);
        pill.setOrientation(LinearLayout.HORIZONTAL);
        pill.setGravity(Gravity.CENTER);
        pill.setPadding(dp(14), dp(9), dp(14), dp(9));
        ImageView image = new ImageView(this);
        image.setImageResource(icon);
        image.setTag("pillIcon");
        pill.addView(image, new LinearLayout.LayoutParams(dp(17), dp(17)));
        TextView text = new TextView(this);
        text.setText(label);
        text.setTextSize(13);
        text.setTypeface(Typeface.DEFAULT_BOLD);
        text.setPadding(dp(7), 0, 0, 0);
        text.setTag("pillLabel");
        pill.addView(text);
        return pill;
    }

    private void stylePill(LinearLayout pill, boolean darkTheme,
                           boolean primary, String label) {
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(999));
        int fg;
        if (primary) {
            bg.setColor(darkTheme ? Color.WHITE : Color.BLACK);
            fg = darkTheme ? Color.BLACK : Color.WHITE;
        } else {
            bg.setColor(darkTheme
                    ? Color.rgb(55, 65, 81) : Color.rgb(243, 244, 246));
            fg = darkTheme ? Color.WHITE : Color.BLACK;
        }
        pill.setBackground(bg);
        for (int i = 0; i < pill.getChildCount(); i++) {
            View child = pill.getChildAt(i);
            if (child instanceof ImageView) {
                ((ImageView) child).setColorFilter(fg);
            } else if (child instanceof TextView) {
                TextView text = (TextView) child;
                text.setTextColor(fg);
                if (label != null) text.setText(label);
            }
        }
    }

    private int countTabs(boolean incognito) {
        int count = 0;
        for (Tab tab : tabs) if (tab.incognito == incognito) count++;
        return count;
    }

    private void rebuildTabOverview() {
        if (tabOverviewGrid == null) return;
        boolean dark = overviewIncognito;
        int bgColor = dark ? Color.rgb(17, 24, 39) : Color.rgb(243, 244, 246);
        tabOverviewRoot.setBackgroundColor(bgColor);
        tabOverviewScroll.setBackgroundColor(bgColor);
        styleSegment(tabNormalSegment, !dark, dark,
                "Normal (" + countTabs(false) + ")");
        styleSegment(tabIncognitoSegment, dark, dark,
                "Incognito (" + countTabs(true) + ")");
        stylePill(tabRestorePill, dark, false, "Restore");
        tabRestorePill.setVisibility(
                closedTabs.isEmpty() ? View.GONE : View.VISIBLE);
        stylePill(tabNewPill, dark, true,
                dark ? "New incognito" : "New tab");
        // Close pill is the last header child after Restore/spacer/New.
        LinearLayout header = (LinearLayout) tabOverviewRoot.getChildAt(1);
        stylePill((LinearLayout) header.getChildAt(3), dark, false, "Close");

        tabOverviewGrid.removeAllViews();
        boolean any = false;
        for (int i = 0; i < tabs.size(); i++) {
            Tab tab = tabs.get(i);
            if (tab.incognito != overviewIncognito) continue;
            any = true;
            tabOverviewGrid.addView(tabCard(tab, i == current, dark),
                    tabCardParams());
        }
        if (!any) {
            TextView empty = new TextView(this);
            empty.setText(dark
                    ? "No incognito tabs. Tap New incognito to open one."
                    : "No normal tabs.");
            empty.setTextSize(14);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(dark
                    ? Color.rgb(209, 213, 219) : Color.rgb(107, 114, 128));
            empty.setPadding(dp(24), dp(48), dp(24), dp(24));
            GridLayout.LayoutParams params = new GridLayout.LayoutParams();
            params.columnSpec = GridLayout.spec(0, 2, 1f);
            params.width = 0;
            tabOverviewGrid.addView(empty, params);
        }
    }

    private GridLayout.LayoutParams tabCardParams() {
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        int cardWidth = (screenWidth - dp(20) - dp(24)) / 2;
        int cardHeight = cardWidth * 16 / 9;
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = cardWidth;
        params.height = cardHeight;
        params.setMargins(dp(6), dp(6), dp(6), dp(6));
        return params;
    }

    private LinearLayout tabCard(Tab tab, boolean isCurrent, boolean dark) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(16));
        bg.setColor(dark ? Color.rgb(31, 41, 55) : Color.WHITE);
        bg.setStroke(dp(isCurrent ? 2 : 1),
                isCurrent ? (dark ? Color.WHITE : Color.BLACK)
                        : (dark ? Color.rgb(75, 85, 99)
                                : Color.rgb(229, 231, 235)));
        card.setBackground(bg);
        card.setClipToOutline(true);
        int mainColor = dark ? Color.WHITE : Color.BLACK;
        int subColor = dark ? Color.rgb(209, 213, 219)
                : Color.rgb(107, 114, 128);

        // Top bar: favicon, title, close.
        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        topRow.setPadding(dp(10), dp(8), dp(4), dp(8));
        ImageView favicon = new ImageView(this);
        favicon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        if (tab.favicon != null && !tab.favicon.isRecycled()) {
            favicon.setImageBitmap(tab.favicon);
        } else if (tab.home) {
            favicon.setImageResource(R.drawable.ic_home);
            if (dark) favicon.setColorFilter(Color.WHITE);
        } else {
            favicon.setImageResource(R.drawable.ic_globe);
            if (dark) favicon.setColorFilter(Color.WHITE);
        }
        topRow.addView(favicon, new LinearLayout.LayoutParams(dp(18), dp(18)));
        TextView title = new TextView(this);
        title.setText(tab.title == null || tab.title.isEmpty()
                ? "Home" : tab.title);
        title.setTextSize(13);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(mainColor);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setPadding(dp(8), 0, dp(4), 0);
        topRow.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageButton close = iconButton(R.drawable.ic_close, "Close tab");
        if (dark) close.setColorFilter(Color.WHITE);
        close.setOnClickListener(v -> {
            int index = tabs.indexOf(tab);
            if (index >= 0) closeTab(index);
            rebuildTabOverview();
        });
        topRow.addView(close, new LinearLayout.LayoutParams(dp(34), dp(34)));
        card.addView(topRow);

        // Site preview filling the rest of the 9:16 card.
        FrameLayout previewWrap = new FrameLayout(this);
        GradientDrawable previewBg = new GradientDrawable();
        previewBg.setShape(GradientDrawable.RECTANGLE);
        previewBg.setColor(dark ? Color.rgb(17, 24, 39)
                : Color.rgb(243, 244, 246));
        previewWrap.setBackground(previewBg);
        ImageView preview = new ImageView(this);
        if (tab.home) {
            preview.setImageResource(R.drawable.logo);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setPadding(dp(18), dp(18), dp(18), dp(18));
        } else if (tab.preview != null && !tab.preview.isRecycled()) {
            preview.setImageBitmap(tab.preview);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
        } else if (tab.favicon != null && !tab.favicon.isRecycled()) {
            preview.setImageBitmap(tab.favicon);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setPadding(dp(42), dp(42), dp(42), dp(42));
        } else {
            preview.setImageResource(R.drawable.ic_globe);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            preview.setPadding(dp(48), dp(48), dp(48), dp(48));
            if (dark) preview.setColorFilter(Color.WHITE);
        }
        previewWrap.addView(preview, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        card.addView(previewWrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        card.setOnClickListener(v -> {
            int index = tabs.indexOf(tab);
            if (tabOverviewDialog != null) tabOverviewDialog.dismiss();
            if (index >= 0 && index != current) switchTo(index);
            else updateChrome();
        });
        return card;
    }

    private String hostOf(Tab tab) {
        if (tab == null || tab.home || tab.url == null) return "";
        try {
            String host = Uri.parse(tab.url).getHost();
            return host == null ? "" : host;
        } catch (Exception e) {
            return "";
        }
    }

    private void showBookmarks() {
        List<Store.Item> items = Store.bookmarks(this);
        if (items.isEmpty()) {
            Toast.makeText(this, "No bookmarks yet", Toast.LENGTH_SHORT).show();
            return;
        }
        List<String> labels = new ArrayList<>();
        for (Store.Item item : items) labels.add(item.title + "\n" + item.url);
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, labels));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Bookmarks")
                .setView(list)
                .setNegativeButton("Close", null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            loadInCurrentTab(items.get(position).url);
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            Store.Item item = items.get(position);
            new AlertDialog.Builder(this)
                    .setTitle(item.title)
                    .setItems(new String[]{"Open in new tab", "Edit", "Delete"},
                            (d, which) -> {
                                dialog.dismiss();
                                if (which == 0) {
                                    openInNewTab(item.url, false);
                                } else if (which == 1) {
                                    editBookmark(position);
                                } else {
                                    List<Store.Item> updated = Store.bookmarks(this);
                                    if (position < updated.size()) {
                                        updated.remove(position);
                                    }
                                    Store.saveBookmarks(this, updated);
                                    showBookmarks();
                                }
                            })
                    .show();
            return true;
        });
        dialog.show();
    }

    private void editBookmark(int index) {
        List<Store.Item> items = Store.bookmarks(this);
        if (index < 0 || index >= items.size()) return;
        Store.Item item = items.get(index);
        LinearLayout form = new LinearLayout(this);
        form.setOrientation(LinearLayout.VERTICAL);
        form.setPadding(dp(20), dp(8), dp(20), 0);
        EditText titleField = new EditText(this);
        titleField.setText(item.title);
        titleField.setSingleLine(true);
        form.addView(titleField);
        EditText urlField = new EditText(this);
        urlField.setText(item.url);
        urlField.setSingleLine(true);
        form.addView(urlField);
        new AlertDialog.Builder(this)
                .setTitle("Edit bookmark")
                .setView(form)
                .setPositiveButton("Save", (dialog, which) -> {
                    List<Store.Item> updated = Store.bookmarks(this);
                    if (index < updated.size()) {
                        updated.set(index, new Store.Item(
                                titleField.getText().toString().trim(),
                                urlField.getText().toString().trim(),
                                System.currentTimeMillis()));
                        Store.saveBookmarks(this, updated);
                    }
                    showBookmarks();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void addCurrentBookmark() {
        Tab tab = currentTab();
        if (tab == null || tab.home) {
            Toast.makeText(this, "Open a page first", Toast.LENGTH_SHORT).show();
            return;
        }
        Store.addBookmark(this,
                tab.title == null || tab.title.isEmpty() ? tab.url : tab.title,
                tab.url);
        Toast.makeText(this, "Bookmark added", Toast.LENGTH_SHORT).show();
    }

    private void showHistory() {
        List<Store.Item> all = Store.history(this);
        LinearLayout body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        EditText search = new EditText(this);
        search.setHint("Search history");
        search.setSingleLine(true);
        body.addView(search);
        ListView list = new ListView(this);
        body.addView(list, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(380)));
        List<Store.Item> shown = new ArrayList<>(all);
        ArrayAdapter<String> adapter = new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, historyLabels(shown));
        list.setAdapter(adapter);
        search.addTextChangedListener(new android.text.TextWatcher() {
            @Override
            public void beforeTextChanged(CharSequence s, int start, int count, int after) {
            }

            @Override
            public void onTextChanged(CharSequence s, int start, int before, int count) {
                String query = s.toString().toLowerCase();
                shown.clear();
                for (Store.Item item : all) {
                    if (item.title.toLowerCase().contains(query)
                            || item.url.toLowerCase().contains(query)) {
                        shown.add(item);
                    }
                }
                adapter.clear();
                adapter.addAll(historyLabels(shown));
                adapter.notifyDataSetChanged();
            }

            @Override
            public void afterTextChanged(android.text.Editable s) {
            }
        });
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("History")
                .setView(body)
                .setPositiveButton("Clear all", (d, which) -> {
                    Store.clearHistory(this);
                    Toast.makeText(this, "History cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Close", null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            dialog.dismiss();
            loadInCurrentTab(shown.get(position).url);
        });
        list.setOnItemLongClickListener((parent, view, position, id) -> {
            Store.Item item = shown.get(position);
            List<Store.Item> updated = Store.history(this);
            updated.removeIf(entry -> entry.url.equals(item.url)
                    && entry.time == item.time);
            Store.saveHistory(this, updated);
            dialog.dismiss();
            showHistory();
            return true;
        });
        dialog.show();
    }

    private List<String> historyLabels(List<Store.Item> items) {
        List<String> labels = new ArrayList<>();
        for (Store.Item item : items) labels.add(item.title + "\n" + item.url);
        if (labels.isEmpty()) labels.add("No history");
        return labels;
    }

    private void openDownloads() {
        try {
            startActivity(new Intent(DownloadManager.ACTION_VIEW_DOWNLOADS));
        } catch (Exception e) {
            Toast.makeText(this, "Downloads are in the Downloads folder",
                    Toast.LENGTH_LONG).show();
        }
    }

    // --------------------------------------------------------------- features

    private void toggleDesktop() {
        Tab tab = currentTab();
        if (tab == null) return;
        tab.desktop = !tab.desktop;
        applySettings(tab);
        Toast.makeText(this, tab.desktop ? "Desktop site on" : "Desktop site off",
                Toast.LENGTH_SHORT).show();
        if (tab.web == null || tab.home) return;
        String url = tab.web.getUrl() != null ? tab.web.getUrl() : tab.url;
        if (tab.desktop && url != null) {
            // Many sites serve a stripped page from m.* even to desktop
            // user agents; go to the www. host instead.
            try {
                Uri uri = Uri.parse(url);
                String host = uri.getHost();
                if (host != null && host.startsWith("m.")) {
                    String www = uri.buildUpon()
                            .authority("www." + host.substring(2))
                            .build().toString();
                    tab.resources.clear();
                    tab.web.loadUrl(www);
                    return;
                }
            } catch (Exception ignored) {
            }
        }
        // Apply the viewport change to the live page immediately, then
        // reload so the server also sees the new user agent.
        injectDesktopViewport(tab);
        tab.web.reload();
    }

    private void chooseUserAgent() {
        String currentPreset = prefs.getString(Store.KEY_USER_AGENT, Store.UA_MOBILE);
        int selected = 0;
        for (int i = 0; i < Store.UA_PRESETS.length; i++) {
            if (Store.UA_PRESETS[i].equals(currentPreset)) selected = i;
        }
        new AlertDialog.Builder(this)
                .setTitle("User agent")
                .setSingleChoiceItems(Store.UA_PRESETS, selected, (dialog, which) -> {
                    dialog.dismiss();
                    String preset = Store.UA_PRESETS[which];
                    if (Store.UA_CUSTOM.equals(preset)) {
                        askCustomUserAgent();
                    } else {
                        prefs.edit().putString(Store.KEY_USER_AGENT, preset).apply();
                        Tab tab = currentTab();
                        applySettings(tab);
                        if (tab != null && tab.web != null && !tab.home) tab.web.reload();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void askCustomUserAgent() {
        EditText input = new EditText(this);
        input.setHint("Custom user agent");
        input.setText(prefs.getString(Store.KEY_CUSTOM_UA, ""));
        new AlertDialog.Builder(this)
                .setTitle("Custom user agent")
                .setView(input)
                .setPositiveButton("Save", (dialog, which) -> {
                    prefs.edit()
                            .putString(Store.KEY_USER_AGENT, Store.UA_CUSTOM)
                            .putString(Store.KEY_CUSTOM_UA,
                                    input.getText().toString().trim())
                            .apply();
                    Tab tab = currentTab();
                    applySettings(tab);
                    if (tab != null && tab.web != null && !tab.home) tab.web.reload();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void viewSource() {
        Tab tab = currentTab();
        if (tab == null || tab.web == null || tab.home) {
            Toast.makeText(this, "Open a page first", Toast.LENGTH_SHORT).show();
            return;
        }
        final String pageUrl = tab.web.getUrl() != null
                ? tab.web.getUrl() : tab.url;
        if (!prefs.getBoolean(Store.KEY_JAVASCRIPT, true)) {
            Toast.makeText(this,
                    "JavaScript is off, opening view-source instead",
                    Toast.LENGTH_SHORT).show();
            openInNewTab("view-source:" + pageUrl, tab.incognito);
            return;
        }
        tab.web.evaluateJavascript(
                "(function(){return document.documentElement.outerHTML;})()",
                value -> {
                    String html = null;
                    if (value != null && !"null".equals(value)) {
                        try {
                            html = new JSONArray("[" + value + "]").getString(0);
                        } catch (Exception ignored) {
                        }
                    }
                    if (html == null || html.trim().isEmpty()) {
                        openInNewTab("view-source:" + pageUrl, tab.incognito);
                    } else {
                        openSourceTab(html, pageUrl, tab.incognito);
                    }
                });
    }

    /** Opens page source as a rendered monospace page in its own tab. */
    private void openSourceTab(String html, String pageUrl, boolean incognito) {
        String host = "";
        try {
            String parsed = Uri.parse(pageUrl).getHost();
            if (parsed != null) host = parsed;
        } catch (Exception ignored) {
        }
        String escaped = html.replace("&", "&amp;")
                .replace("<", "&lt;").replace(">", "&gt;");
        String page = "<!doctype html><html><head><meta charset=\"utf-8\">"
                + "<meta name=\"viewport\" "
                + "content=\"width=device-width, initial-scale=1\">"
                + "<title>Source: " + host + "</title>"
                + "<style>body{margin:0;background:#ffffff;}"
                + "pre{font:12px monospace;white-space:pre;overflow-x:auto;"
                + "padding:12px;margin:0;color:#111111;}</style></head>"
                + "<body><pre>" + escaped + "</pre></body></html>";

        Tab source = new Tab();
        source.incognito = incognito;
        source.desktop = false;
        source.home = false;
        source.noHistory = true;
        source.title = "Source: " + host;
        source.url = pageUrl;
        source.sourceHtml = page;
        source.sourceBase = pageUrl;
        hibernate(currentTab());
        tabs.add(source);
        current = tabs.size() - 1;
        activate(source);
    }

    private String resourceCategory(String url) {
        String path = url.toLowerCase();
        int query = path.indexOf('?');
        if (query >= 0) path = path.substring(0, query);
        if (path.endsWith(".png") || path.endsWith(".jpg") || path.endsWith(".jpeg")
                || path.endsWith(".gif") || path.endsWith(".webp")
                || path.endsWith(".svg") || path.endsWith(".ico")
                || path.endsWith(".avif")) return "Image";
        if (path.endsWith(".mp4") || path.endsWith(".webm") || path.endsWith(".mkv")
                || path.endsWith(".mov") || path.endsWith(".m3u8")) return "Video";
        if (path.endsWith(".mp3") || path.endsWith(".ogg") || path.endsWith(".wav")
                || path.endsWith(".m4a")) return "Audio";
        if (path.endsWith(".css")) return "CSS";
        if (path.endsWith(".js") || path.endsWith(".mjs")) return "JS";
        return "Other";
    }

    private void showSniffer() {
        Tab tab = currentTab();
        if (tab == null || tab.resources.isEmpty()) {
            Toast.makeText(this, "No resources captured yet. Open a page first.",
                    Toast.LENGTH_LONG).show();
            return;
        }
        List<String> urls = new ArrayList<>(tab.resources);
        List<String> labels = new ArrayList<>();
        for (String url : urls) labels.add("[" + resourceCategory(url) + "] " + url);
        ListView list = new ListView(this);
        list.setAdapter(new ArrayAdapter<>(this,
                android.R.layout.simple_list_item_1, labels));
        AlertDialog dialog = new AlertDialog.Builder(this)
                .setTitle("Resources (" + urls.size() + ")")
                .setView(list)
                .setNegativeButton("Close", null)
                .create();
        list.setOnItemClickListener((parent, view, position, id) -> {
            String url = urls.get(position);
            new AlertDialog.Builder(this)
                    .setTitle(resourceCategory(url) + ": " + url)
                    .setItems(new String[]{"Copy link", "Open", "Download"},
                            (d, which) -> {
                                if (which == 0) copyText(url);
                                else if (which == 1) {
                                    dialog.dismiss();
                                    openInNewTab(url, tab.incognito);
                                } else download(url, null, null, null);
                            })
                    .show();
        });
        dialog.show();
    }

    private void savePage() {
        Tab tab = currentTab();
        if (tab == null || tab.web == null || tab.home) {
            Toast.makeText(this, "Open a page first", Toast.LENGTH_SHORT).show();
            return;
        }
        String name = tab.title == null || tab.title.isEmpty() ? "page" : tab.title;
        name = name.replaceAll("[^A-Za-z0-9._-]", "_");
        if (name.length() > 60) name = name.substring(0, 60);
        File dir = getExternalFilesDir(Environment.DIRECTORY_DOWNLOADS);
        if (dir == null) dir = getFilesDir();
        File file = new File(dir, name + ".mht");
        tab.web.saveWebArchive(file.getAbsolutePath(), false, saved -> {
            if (saved != null) {
                Toast.makeText(this, "Saved: " + saved, Toast.LENGTH_LONG).show();
            } else {
                Toast.makeText(this, "Save failed", Toast.LENGTH_SHORT).show();
            }
        });
    }

    private void shareCurrent() {
        Tab tab = currentTab();
        if (tab == null || tab.home) return;
        Intent intent = new Intent(Intent.ACTION_SEND);
        intent.setType("text/plain");
        intent.putExtra(Intent.EXTRA_SUBJECT, tab.title);
        intent.putExtra(Intent.EXTRA_TEXT, tab.url);
        startActivity(Intent.createChooser(intent, "Share"));
    }

    private void copyText(String text) {
        if (text == null) return;
        ClipboardManager clipboard = (ClipboardManager)
                getSystemService(Context.CLIPBOARD_SERVICE);
        if (clipboard != null) {
            clipboard.setPrimaryClip(ClipData.newPlainText("NERO Browser", text));
            Toast.makeText(this, "Copied", Toast.LENGTH_SHORT).show();
        }
    }

    private void download(String url, String userAgent,
                          String contentDisposition, String mimeType) {
        if (url == null) return;
        if (url.startsWith("data:") || url.startsWith("blob:")) {
            Toast.makeText(this, "This download type is not supported",
                    Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));
            String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
            request.setTitle(fileName);
            request.setDescription(url);
            if (mimeType != null) request.setMimeType(mimeType);
            String cookie = CookieManager.getInstance().getCookie(url);
            if (cookie != null) request.addRequestHeader("Cookie", cookie);
            if (userAgent != null) request.addRequestHeader("User-Agent", userAgent);
            request.setNotificationVisibility(
                    DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED);
            request.setDestinationInExternalPublicDir(
                    Environment.DIRECTORY_DOWNLOADS, fileName);
            DownloadManager manager = (DownloadManager)
                    getSystemService(Context.DOWNLOAD_SERVICE);
            if (manager != null) {
                manager.enqueue(request);
                Toast.makeText(this, "Downloading " + fileName,
                        Toast.LENGTH_SHORT).show();
            }
        } catch (Exception e) {
            Toast.makeText(this, "Download failed", Toast.LENGTH_SHORT).show();
        }
    }

    // ------------------------------------------------------------ clear data

    private void showClearData() {
        String[] items = {"Cache", "Cookies", "History", "Site data", "All of the above"};
        new AlertDialog.Builder(this)
                .setTitle("Clear browsing data")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0: clearCacheData(); break;
                        case 1: clearCookies(); break;
                        case 2: Store.clearHistory(this); break;
                        case 3: WebStorage.getInstance().deleteAllData(); break;
                        case 4:
                            clearCacheData();
                            clearCookies();
                            Store.clearHistory(this);
                            WebStorage.getInstance().deleteAllData();
                            break;
                        default: break;
                    }
                    Toast.makeText(this, "Cleared", Toast.LENGTH_SHORT).show();
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private void clearCacheData() {
        Tab tab = currentTab();
        if (tab != null && tab.web != null) {
            tab.web.clearCache(true);
        } else {
            new WebView(this).clearCache(true);
        }
    }

    private void clearCookies() {
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeAllCookies(null);
        cookies.flush();
    }

    private void clearSessionCookies() {
        CookieManager cookies = CookieManager.getInstance();
        cookies.removeSessionCookies(null);
        cookies.flush();
    }

    // ------------------------------------------------------------- activities

    @Override
    protected void onActivityResult(int requestCode, int resultCode, Intent data) {
        super.onActivityResult(requestCode, resultCode, data);
        if (requestCode == REQUEST_QR && resultCode == RESULT_OK && data != null) {
            String text = data.getStringExtra("result");
            if (text != null && !text.trim().isEmpty()) {
                loadInCurrentTab(normalizeInput(text.trim()));
            }
        } else if (requestCode == REQUEST_FILE) {
            if (fileCallback == null) return;
            Uri[] results = null;
            if (resultCode == RESULT_OK && data != null) {
                if (data.getClipData() != null) {
                    int count = data.getClipData().getItemCount();
                    results = new Uri[count];
                    for (int i = 0; i < count; i++) {
                        results[i] = data.getClipData().getItemAt(i).getUri();
                    }
                } else if (data.getData() != null) {
                    results = new Uri[]{data.getData()};
                }
            }
            fileCallback.onReceiveValue(results);
            fileCallback = null;
        }
    }
}
