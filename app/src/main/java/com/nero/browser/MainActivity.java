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
import android.view.WindowManager;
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
import android.webkit.WebResourceError;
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
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Calendar;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Set;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import androidx.webkit.ProfileStore;
import androidx.webkit.ServiceWorkerClientCompat;
import androidx.webkit.ServiceWorkerControllerCompat;
import androidx.webkit.WebViewCompat;
import androidx.webkit.WebViewFeature;
import androidx.work.Constraints;
import androidx.work.ExistingPeriodicWorkPolicy;
import androidx.work.NetworkType;
import androidx.work.PeriodicWorkRequest;
import androidx.work.PeriodicWorkRequestBuilder;
import androidx.work.WorkManager;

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
        // Ads blocked on the current page (reset on each main-frame load).
        final AtomicInteger blockedCount = new AtomicInteger(0);
        // True after the user chose "Continue anyway" on a certificate
        // error for sslErrorUrl; the lock icon must not show for it.
        boolean sslError = false;
        String sslErrorUrl = null;
        // Host the user typed as a bare host (upgraded to https by
        // normalizeInput); only this host may offer an HTTP fallback.
        String pendingHttpsFallbackHost = null;
        // Host already offered the HTTP fallback in this tab (once only).
        String httpsFallbackWarnedHost = null;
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
    private Dialog menuDialog;
    private GridLayout tabOverviewGrid;
    private LinearLayout tabOverviewRoot;
    private ScrollView tabOverviewScroll;
    private TextView tabNormalSegment;
    private TextView tabIncognitoSegment;
    private ImageButton tabNewButton;
    private ImageButton tabRestoreButton;
    private ImageButton tabCloseButton;
    private boolean overviewIncognito = false;
    private final Set<String> faviconDownloads = new HashSet<>();
    // Host from the most recent normalizeInput bare-host upgrade; consumed
    // by loadInCurrentTab/openInNewTab into Tab.pendingHttpsFallbackHost.
    private String lastTypedBareHost = null;
    // One shared-data warning per session on devices without multi-profile.
    private boolean incognitoSharedToastShown = false;

    // ------------------------------------------------------------------ setup

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = Store.prefs(this);
        // Ad blocker defaults OFF; one-time migration for old installs.
        Store.adBlockEnabled(prefs);
        AdBlock.init(this);
        // No incognito tabs exist yet: wipe any incognito profile left
        // behind by a killed process so a new session starts clean.
        deleteIncognitoProfile();
        installServiceWorkerBlocker();
        scheduleFilterUpdates();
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
        if (isFinishing()) deleteIncognitoProfile();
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

        // Logo: globe icon only, no name text, black on white.
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(false);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("NERO Browser");
        // True 1:1 square box for the 1:1 icon: never zoomed/cropped.
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(
                dp(180), dp(180));
        logoParams.gravity = Gravity.CENTER_HORIZONTAL;
        logoParams.setMargins(0, 0, 0, dp(24));
        body.addView(logo, logoParams);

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
            // Parse directly (adding a scheme for bare hosts) instead of
            // normalizeInput, whose bare-host tracking must only reflect
            // what the user actually typed.
            String lower = url.toLowerCase(Locale.ROOT);
            String parseable = (lower.startsWith("http://")
                    || lower.startsWith("https://")) ? url : "https://" + url;
            String host = Uri.parse(parseable).getHost();
            return host == null ? "" : host.toLowerCase(Locale.ROOT);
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
        downloadFavicon(host, pageUrl, null);
    }

    private void downloadFavicon(String host, String pageUrl,
                                 Runnable onDownloaded) {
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
                    if (onDownloaded != null) onDownloaded.run();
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
        if (incognito) warnIncognitoSharedData();
        // Consume any typed bare host so it cannot leak into a later tab.
        if (url != null && lastTypedBareHost != null
                && lastTypedBareHost.equals(hostOfUrl(url))) {
            tab.pendingHttpsFallbackHost = lastTypedBareHost;
        }
        lastTypedBareHost = null;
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
        if (closing.incognito) {
            boolean anyIncognitoLeft = false;
            for (Tab tab : tabs) {
                if (tab.incognito) {
                    anyIncognitoLeft = true;
                    break;
                }
            }
            if (!anyIncognitoLeft) {
                if (multiProfileSupported()) {
                    // Delete the whole incognito profile (cookies, storage).
                    // Do NOT clearSessionCookies here: that acts on the
                    // normal profile and would log the user out there.
                    deleteIncognitoProfile();
                } else {
                    clearSessionCookies();
                }
            } else if (!multiProfileSupported()) {
                // No separate profile: keep the old behavior of clearing
                // session cookies when an incognito tab closes.
                clearSessionCookies();
            }
        }
        // Incognito tabs are never restorable.
        if (!closing.incognito) {
            closedTabs.add(closing);
            while (closedTabs.size() > 20) closedTabs.remove(0);
        }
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
        // A home tab must not keep the last site's favicon (it showed a
        // stale Google "G" on Home cards).
        if (tab.favicon != null) {
            tab.favicon.recycle();
            tab.favicon = null;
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
        // Only a bare host the user just typed (upgraded to https by
        // normalizeInput) may later offer the insecure HTTP fallback.
        tab.pendingHttpsFallbackHost = (lastTypedBareHost != null
                && lastTypedBareHost.equals(hostOfUrl(url)))
                ? lastTypedBareHost : null;
        lastTypedBareHost = null;
        if (HOME_URL.equals(url)) {
            showHome(tab);
            return;
        }
        // Navigating to a different host: drop the old site's favicon and
        // preview so the tab card never shows stale branding.
        if (!hostOfUrl(url).equals(hostOfUrl(tab.url))) {
            if (tab.favicon != null) {
                tab.favicon.recycle();
                tab.favicon = null;
            }
            if (tab.preview != null) {
                tab.preview.recycle();
                tab.preview = null;
            }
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

    /** Address-bar resolution, like a real browser: a typed host loads
     *  directly, anything else is a search and the address bar then shows
     *  the search-engine URL (tab.url is set to the returned URL). Queries
     *  like "site:blogger.com", single words and sentences must search,
     *  never be forced into an https:// redirect. */
    private String normalizeInput(String text) {
        String input = text.trim();
        // Track typed bare hosts for the HTTPS-first fallback warning;
        // every other input (explicit scheme, search) clears it, so an
        // explicitly typed https:// URL never offers an HTTP fallback.
        lastTypedBareHost = null;
        if (input.isEmpty()) return HOME_URL;
        if (HOME_URL.equals(input)) return HOME_URL;
        String lower = input.toLowerCase(Locale.ROOT);
        if (lower.startsWith("http://") || lower.startsWith("https://")
                || lower.startsWith("about:") || lower.startsWith("data:")
                || lower.startsWith("view-source:")
                || lower.startsWith("file:")) {
            return input;
        }
        if (looksLikeHost(input)) {
            lastTypedBareHost = hostOfUrl(input);
            return "https://" + input;
        }
        return Store.searchUrl(this, input);
    }

    /** True only for a real host: domain with a letter TLD, localhost, or
     *  an IPv4 address, each with optional port/path/query/fragment. Any
     *  whitespace, a search operator colon ("site:..."), an "@", or a
     *  single word means it is a search, not a host. */
    private boolean looksLikeHost(String input) {
        for (int i = 0; i < input.length(); i++) {
            if (Character.isWhitespace(input.charAt(i))) return false;
        }
        // Split off path/query/fragment; what remains is host[:port].
        int cut = input.length();
        for (char c : new char[]{'/', '?', '#'}) {
            int at = input.indexOf(c);
            if (at >= 0 && at < cut) cut = at;
        }
        String hostPort = input.substring(0, cut);
        if (hostPort.isEmpty() || hostPort.contains("@")) return false;
        String host = hostPort;
        int colon = hostPort.lastIndexOf(':');
        if (colon >= 0) {
            // Only a numeric port may follow a colon; "site:blogger.com"
            // and friends are searches.
            String port = hostPort.substring(colon + 1);
            if (port.isEmpty() || !port.matches("[0-9]{1,5}")) return false;
            host = hostPort.substring(0, colon);
        }
        if (host.isEmpty()) return false;
        String lowerHost = host.toLowerCase(Locale.ROOT);
        if (lowerHost.equals("localhost")) return true;
        if (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        // IPv4 address.
        if (host.matches("[0-9]+\\.[0-9]+\\.[0-9]+\\.[0-9]+")) {
            for (String octet : host.split("\\.")) {
                try {
                    if (Integer.parseInt(octet) > 255) return false;
                } catch (NumberFormatException e) {
                    return false;
                }
            }
            return true;
        }
        // Domain: dot-separated labels, last label a TLD of 2+ letters
        // (punycode xn-- labels also pass the label pattern).
        return host.toLowerCase(Locale.ROOT).matches(
                "[a-z0-9]([a-z0-9-]*[a-z0-9])?"
                        + "(\\.[a-z0-9]([a-z0-9-]*[a-z0-9])?)*"
                        + "\\.[a-z]{2,}");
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
        boolean secure = tab.url != null && tab.url.startsWith("https://")
                && !tab.sslError;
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

    private void deleteIncognitoProfile() {
        if (!multiProfileSupported()) return;
        try {
            ProfileStore.getInstance().deleteProfile("incognito");
        } catch (Exception ignored) {
        }
    }

    /** The cookie manager for a tab's profile. CookieManager.getInstance()
     *  is the default (normal) profile only. */
    private CookieManager cookieManagerFor(Tab tab) {
        if (tab != null && tab.incognito && multiProfileSupported()) {
            try {
                return ProfileStore.getInstance()
                        .getOrCreateProfile("incognito").getCookieManager();
            } catch (Exception ignored) {
            }
        }
        return CookieManager.getInstance();
    }

    private boolean multiProfileSupported() {
        try {
            return WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE);
        } catch (Exception e) {
            return false;
        }
    }

    /** On devices without WebView multi-profile support, incognito tabs
     *  share cookies/site data with normal browsing; say so once. */
    private void warnIncognitoSharedData() {
        if (incognitoSharedToastShown || multiProfileSupported()) return;
        incognitoSharedToastShown = true;
        Toast.makeText(this,
                "Incognito: cookies and site data are shared with normal "
                        + "browsing on this device",
                Toast.LENGTH_LONG).show();
    }

    /** Block ad requests made by service workers too. The page URL is not
     *  known here, so the per-site allowlist cannot apply to these. */
    private void installServiceWorkerBlocker() {
        try {
            if (!WebViewFeature.isFeatureSupported(
                    WebViewFeature.SERVICE_WORKER_BASIC_USAGE)) {
                return;
            }
            ServiceWorkerControllerCompat.getInstance().setServiceWorkerClient(
                    new ServiceWorkerClientCompat() {
                        @Override
                        public WebResourceResponse shouldInterceptRequest(
                                WebResourceRequest request) {
                            String url = request.getUrl() == null ? null
                                    : request.getUrl().toString();
                            if (url != null && Store.adBlockEnabled(prefs)
                                    && AdBlock.isBlocked(url, null, false, false)) {
                                return new WebResourceResponse("text/plain",
                                        "utf-8",
                                        new ByteArrayInputStream(new byte[0]));
                            }
                            return null;
                        }
                    });
        } catch (Exception ignored) {
        }
    }

    /** Weekly filter-list update in the background (network required).
     *  The worker itself checks whether the ad blocker is enabled. */
    private void scheduleFilterUpdates() {
        try {
            PeriodicWorkRequest request =
                    new PeriodicWorkRequestBuilder<>(FilterUpdateWorker.class,
                            7, TimeUnit.DAYS)
                            .setConstraints(new Constraints.Builder()
                                    .setRequiredNetworkType(NetworkType.CONNECTED)
                                    .build())
                            .build();
            WorkManager.getInstance(this).enqueueUniquePeriodicWork(
                    "nero-filter-update", ExistingPeriodicWorkPolicy.KEEP, request);
        } catch (Exception ignored) {
        }
    }

    private WebView createWebView(Tab tab) {
        WebView web = new WebView(this);
        // Incognito tabs get their own WebView profile (separate cookies
        // and site data), set before any settings or content load. This
        // also reapplies when a hibernated incognito tab is recreated.
        if (tab.incognito && multiProfileSupported()) {
            try {
                WebViewCompat.setProfile(web, "incognito");
            } catch (Exception ignored) {
            }
        }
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
        settings.setMixedContentMode(WebSettings.MIXED_CONTENT_NEVER_ALLOW);
        settings.setSupportMultipleWindows(true);
        // Popups only from a real user gesture (see onCreateWindow).
        settings.setJavaScriptCanOpenWindowsAutomatically(false);
        settings.setMediaPlaybackRequiresUserGesture(true);
        settings.setCacheMode(tab.incognito
                ? WebSettings.LOAD_NO_CACHE : WebSettings.LOAD_DEFAULT);
        settings.setGeolocationEnabled(false);

        String preset = prefs.getString(Store.KEY_USER_AGENT, Store.UA_MOBILE);
        String ua = tab.desktop ? Store.DESKTOP_UA : Store.userAgentFor(this, preset);
        settings.setUserAgentString(ua);

        CookieManager cookies = cookieManagerFor(tab);
        cookies.setAcceptCookie(true);
        cookies.setAcceptThirdPartyCookies(web,
                prefs.getBoolean(Store.KEY_THIRD_PARTY_COOKIES, false));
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
                if (Store.adBlockEnabled(prefs)
                        && AdBlock.isBlocked(url, tab.url,
                                request.isForMainFrame(),
                                Store.isAdAllowlisted(prefs, hostOfUrl(tab.url)))) {
                    tab.blockedCount.incrementAndGet();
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
            tab.blockedCount.set(0);
            // A certificate error the user continued past belongs to one
            // URL; navigating anywhere else clears the warning state.
            if (url == null || !url.equals(tab.sslErrorUrl)) {
                tab.sslError = false;
                tab.sslErrorUrl = null;
            }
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
            if (Store.adBlockEnabled(prefs)
                    && !Store.isAdAllowlisted(prefs, hostOfUrl(url))) {
                view.evaluateJavascript(AdBlock.cosmeticJs(), null);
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
            String errorUrl = error == null ? null : error.getUrl();
            String reason;
            switch (error == null ? -1 : error.getPrimaryError()) {
                case SslError.SSL_EXPIRED:
                    reason = "certificate expired";
                    break;
                case SslError.SSL_IDMISMATCH:
                    reason = "hostname mismatch";
                    break;
                case SslError.SSL_NOTYETVALID:
                    reason = "certificate not yet valid";
                    break;
                case SslError.SSL_UNTRUSTED:
                    reason = "untrusted certificate authority";
                    break;
                case SslError.SSL_DATE_INVALID:
                    reason = "certificate date invalid";
                    break;
                case SslError.SSL_INVALID:
                    reason = "invalid certificate";
                    break;
                default:
                    reason = "certificate error";
                    break;
            }
            // Safe choice first: "Go back" is the negative (default)
            // button and dismissing the dialog also cancels the load.
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Certificate problem")
                    .setMessage("The security certificate for "
                            + (errorUrl == null ? "this site" : errorUrl)
                            + " could not be verified (" + reason + "). "
                            + "Someone could be intercepting your connection. "
                            + "Go back to stay safe.")
                    .setNegativeButton("Go back",
                            (dialog, which) -> handler.cancel())
                    .setPositiveButton("Continue anyway", (dialog, which) -> {
                        tab.sslError = true;
                        tab.sslErrorUrl = errorUrl;
                        handler.proceed();
                        if (tab == currentTab()) updateChrome();
                    })
                    .setOnCancelListener(dialog -> handler.cancel())
                    .show();
        }

        @Override
        public void onReceivedError(WebView view, WebResourceRequest request,
                                    WebResourceError error) {
            super.onReceivedError(view, request, error);
            if (request == null || !request.isForMainFrame()
                    || request.getUrl() == null || error == null) {
                return;
            }
            int code = error.getErrorCode();
            if (code != ERROR_CONNECT && code != ERROR_HOST_LOOKUP
                    && code != ERROR_TIMEOUT
                    && code != ERROR_FAILED_SSL_HANDSHAKE) {
                return;
            }
            String failingUrl = request.getUrl().toString();
            if (!failingUrl.startsWith("https://")) return;
            String host = hostOfUrl(failingUrl);
            // Only for a bare host the user typed (upgraded to https by
            // normalizeInput), and only once per host in this tab. An
            // explicitly typed https:// URL never offers HTTP.
            if (host.isEmpty() || !host.equals(tab.pendingHttpsFallbackHost)
                    || host.equals(tab.httpsFallbackWarnedHost)) {
                return;
            }
            tab.httpsFallbackWarnedHost = host;
            final String httpUrl = "http://" + failingUrl.substring("https://".length());
            new AlertDialog.Builder(MainActivity.this)
                    .setTitle("Secure connection failed")
                    .setMessage("Could not load the secure (HTTPS) version of "
                            + host + ". Load the insecure HTTP version instead? "
                            + "Information sent over HTTP is not encrypted.")
                    .setNegativeButton("Cancel", null)
                    .setPositiveButton("Load HTTP", (dialog, which) -> {
                        tab.pendingHttpsFallbackHost = null;
                        if (tab.web != null) tab.web.loadUrl(httpUrl);
                    })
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
            // No automatic popups: only a real tap may open a new tab.
            if (!isUserGesture) return false;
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
        // Tapping the menu button again closes the sheet.
        if (menuDialog != null && menuDialog.isShowing()) {
            menuDialog.dismiss();
            return;
        }
        Tab tab = currentTab();
        boolean adBlock = Store.adBlockEnabled(prefs);
        boolean desktop = tab != null && tab.desktop;

        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable rootBg = new GradientDrawable();
        rootBg.setShape(GradientDrawable.RECTANGLE);
        // Compact floating sheet above the bottom bar: all corners
        // rounded, tight padding so it stays about half the screen.
        rootBg.setCornerRadius(dp(20));
        rootBg.setColor(Color.WHITE);
        root.setBackground(rootBg);
        root.setPadding(dp(10), dp(8), dp(10), dp(10));

        View handle = new View(this);
        GradientDrawable handleBg = new GradientDrawable();
        handleBg.setShape(GradientDrawable.RECTANGLE);
        handleBg.setCornerRadius(dp(999));
        handleBg.setColor(Color.rgb(209, 213, 219));
        handle.setBackground(handleBg);
        LinearLayout.LayoutParams handleParams =
                new LinearLayout.LayoutParams(dp(44), dp(5));
        handleParams.gravity = Gravity.CENTER_HORIZONTAL;
        handleParams.setMargins(0, 0, 0, dp(6));
        root.addView(handle, handleParams);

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
                adBlock && tab != null
                        ? "On \u00b7 " + tab.blockedCount.get()
                        : (adBlock ? "On" : "Off"),
                this::toggleAdBlock));
        String currentHost = tab == null || tab.home ? "" : hostOfUrl(tab.url);
        boolean adsAllowed = !currentHost.isEmpty()
                && Store.isAdAllowlisted(prefs, currentHost);
        items.add(new MenuEntry(R.drawable.ic_eye, "Allow ads on this site",
                adsAllowed ? "On" : "Off", this::toggleAdAllowlist));
        items.add(new MenuEntry(R.drawable.ic_search, "Find in page", null, () -> {
            findBar.setVisibility(View.VISIBLE);
            findField.requestFocus();
        }));
        items.add(new MenuEntry(R.drawable.ic_code, "View source", null,
                this::viewSource));
        items.add(new MenuEntry(R.drawable.ic_list, "Resource sniffer", null,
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
        // Cap the sheet at ~58% of the screen height; scroll inside
        // only if a short screen needs it.
        final int maxSheetHeight = (int) (getResources()
                .getDisplayMetrics().heightPixels * 0.58f);
        ScrollView scroll = new ScrollView(this) {
            @Override
            protected void onMeasure(int widthSpec, int heightSpec) {
                int capped = MeasureSpec.makeMeasureSpec(
                        maxSheetHeight, MeasureSpec.AT_MOST);
                super.onMeasure(widthSpec, capped);
            }
        };
        scroll.addView(grid);
        root.addView(scroll);

        dialog.setContentView(root);
        // Any tap outside the sheet dismisses it, including taps on
        // the bottom bar / menu button area below the sheet.
        dialog.setCanceledOnTouchOutside(true);
        menuDialog = dialog;
        dialog.setOnDismissListener(d -> menuDialog = null);
        Window window = dialog.getWindow();
        if (window != null) {
            int screenWidth = getResources().getDisplayMetrics().widthPixels;
            // 12dp margin on each side, centered.
            window.setLayout(screenWidth - dp(24),
                    ViewGroup.LayoutParams.WRAP_CONTENT);
            window.setGravity(Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
            // Float fully above the bottom bar (bar is ~48dp tall):
            // bottom edge 64dp above the screen bottom, so the bar
            // stays visible and its area tap dismisses the sheet.
            WindowManager.LayoutParams attrs = window.getAttributes();
            attrs.y = dp(64);
            attrs.dimAmount = 0.35f;
            window.setAttributes(attrs);
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.setWindowAnimations(R.style.BottomSheetAnimation);
        }
        dialog.show();
    }

    private GridLayout.LayoutParams menuCellParams() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = GridLayout.LayoutParams.WRAP_CONTENT;
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(2), dp(3), dp(2), dp(3));
        return params;
    }

    private LinearLayout menuCell(MenuEntry item, Dialog dialog) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        cell.setPadding(dp(2), dp(3), dp(2), dp(3));

        FrameLayout circle = new FrameLayout(this);
        GradientDrawable circleBg = new GradientDrawable();
        circleBg.setShape(GradientDrawable.OVAL);
        boolean active = item.state != null && item.state.startsWith("On");
        circleBg.setColor(active ? Color.BLACK : Color.rgb(243, 244, 246));
        circle.setBackground(circleBg);
        ImageView icon = new ImageView(this);
        icon.setImageResource(item.icon);
        if (active) icon.setColorFilter(Color.WHITE);
        icon.setPadding(dp(13), dp(13), dp(13), dp(13));
        circle.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        cell.addView(circle, new LinearLayout.LayoutParams(dp(50), dp(50)));

        TextView label = new TextView(this);
        label.setText(item.state == null
                ? item.label : item.label + " " + item.state);
        label.setTextSize(11);
        label.setMaxLines(2);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.rgb(17, 17, 17));
        label.setPadding(0, dp(4), 0, 0);
        cell.addView(label);

        cell.setOnClickListener(v -> {
            dialog.dismiss();
            item.action.run();
        });
        return cell;
    }

    private void toggleAdBlock() {
        boolean now = !Store.adBlockEnabled(prefs);
        Store.setAdBlock(prefs, now);
        Toast.makeText(this, now ? "Ad blocker on" : "Ad blocker off",
                Toast.LENGTH_SHORT).show();
        Tab tab = currentTab();
        if (tab != null && tab.web != null && !tab.home) tab.web.reload();
    }

    private void toggleAdAllowlist() {
        Tab tab = currentTab();
        String host = tab == null || tab.home ? "" : hostOfUrl(tab.url);
        if (host.isEmpty()) {
            Toast.makeText(this, "Open a site first", Toast.LENGTH_SHORT).show();
            return;
        }
        boolean now = !Store.isAdAllowlisted(prefs, host);
        Store.setAdAllowlisted(prefs, host, now);
        Toast.makeText(this,
                now ? "Ads allowed on " + host : "Ads blocked on " + host,
                Toast.LENGTH_SHORT).show();
        if (tab.web != null && !tab.home) tab.web.reload();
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

        // Top icon bar: close on the left, restore and new tab on the
        // right. Icons only, no text labels, like a normal browser.
        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(8), dp(6), dp(8), dp(2));
        tabCloseButton = iconButton(R.drawable.ic_close, "Close");
        tabCloseButton.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(tabCloseButton, new LinearLayout.LayoutParams(
                dp(44), dp(44)));
        View spacer = new View(this);
        topBar.addView(spacer, new LinearLayout.LayoutParams(0, 1, 1f));
        tabRestoreButton = iconButton(R.drawable.ic_restore,
                "Restore closed tab");
        tabRestoreButton.setOnClickListener(v -> {
            if (closedTabs.isEmpty()) {
                Toast.makeText(this, "No closed tab", Toast.LENGTH_SHORT).show();
            } else {
                dialog.dismiss();
                restoreClosedTab();
            }
        });
        topBar.addView(tabRestoreButton, new LinearLayout.LayoutParams(
                dp(44), dp(44)));
        tabNewButton = iconButton(R.drawable.ic_plus, "New tab");
        tabNewButton.setOnClickListener(v -> {
            dialog.dismiss();
            openInNewTab(null, overviewIncognito);
        });
        LinearLayout.LayoutParams newParams = new LinearLayout.LayoutParams(
                dp(44), dp(44));
        newParams.setMargins(dp(4), 0, 0, 0);
        topBar.addView(tabNewButton, newParams);
        tabOverviewRoot.addView(topBar);

        // Segmented control: Normal | Incognito
        LinearLayout segmentWrap = new LinearLayout(this);
        segmentWrap.setOrientation(LinearLayout.HORIZONTAL);
        segmentWrap.setGravity(Gravity.CENTER_VERTICAL);
        segmentWrap.setPadding(dp(16), dp(6), dp(16), dp(8));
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
        // Top icon bar follows the section theme; icons only.
        int iconColor = dark ? Color.WHITE : Color.BLACK;
        tabCloseButton.setColorFilter(iconColor);
        tabRestoreButton.setColorFilter(iconColor);
        tabRestoreButton.setVisibility(
                closedTabs.isEmpty() ? View.GONE : View.VISIBLE);
        GradientDrawable newBg = new GradientDrawable();
        newBg.setShape(GradientDrawable.OVAL);
        newBg.setColor(dark ? Color.WHITE : Color.BLACK);
        tabNewButton.setBackground(newBg);
        tabNewButton.setColorFilter(dark ? Color.BLACK : Color.WHITE);
        tabNewButton.setContentDescription(
                dark ? "New incognito tab" : "New tab");
        // Segment track darkens with the incognito section.
        LinearLayout segmentWrap =
                (LinearLayout) tabOverviewRoot.getChildAt(1);
        GradientDrawable segmentBg = new GradientDrawable();
        segmentBg.setShape(GradientDrawable.RECTANGLE);
        segmentBg.setCornerRadius(dp(999));
        segmentBg.setColor(dark
                ? Color.rgb(31, 41, 55) : Color.rgb(229, 231, 235));
        segmentWrap.getChildAt(0).setBackground(segmentBg);

        tabOverviewGrid.removeAllViews();
        boolean any = false;
        int slot = 0;
        for (int i = 0; i < tabs.size(); i++) {
            Tab tab = tabs.get(i);
            if (tab.incognito != overviewIncognito) continue;
            any = true;
            // Explicit row/column so cards can never drift or overlap.
            tabOverviewGrid.addView(tabCard(tab, i == current, dark),
                    tabCardParams(slot / 2, slot % 2));
            slot++;
        }
        if (!any) {
            TextView empty = new TextView(this);
            empty.setText(dark ? "No incognito tabs." : "No normal tabs.");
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

    private int tabCardWidth() {
        int screenWidth = getResources().getDisplayMetrics().widthPixels;
        return (screenWidth - dp(20) - dp(24)) / 2;
    }

    private GridLayout.LayoutParams tabCardParams(int row, int column) {
        int cardWidth = tabCardWidth();
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.rowSpec = GridLayout.spec(row);
        params.columnSpec = GridLayout.spec(column);
        params.width = cardWidth;
        params.height = cardWidth * 16 / 9;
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
        // Fixed 9:16 box with explicit pixel heights for both parts.
        // Weight-based sizing collapsed home cards to just the title bar
        // and let the preview float outside the card.
        int cardWidth = tabCardWidth();
        int cardHeight = cardWidth * 16 / 9;
        int topBarHeight = dp(42);
        card.setMinimumWidth(cardWidth);
        card.setMinimumHeight(cardHeight);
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
        if (tab.home) {
            // Home always uses the home icon, never a stale site favicon.
            favicon.setImageResource(R.drawable.ic_home);
            if (dark) favicon.setColorFilter(Color.WHITE);
        } else if (tab.favicon != null && !tab.favicon.isRecycled()) {
            favicon.setImageBitmap(tab.favicon);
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
        card.addView(topRow, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, topBarHeight));

        // Site preview filling the rest of the 9:16 card, clipped inside
        // it. Explicit height: card height minus the title bar.
        int previewHeight = cardHeight - topBarHeight;
        FrameLayout previewWrap = new FrameLayout(this);
        previewWrap.setClipChildren(true);
        GradientDrawable previewBg = new GradientDrawable();
        previewBg.setShape(GradientDrawable.RECTANGLE);
        // Home preview is white filling the whole area (dark in the
        // incognito section), never a floating white square.
        previewBg.setColor(tab.home
                ? (dark ? Color.rgb(17, 24, 39) : Color.WHITE)
                : (dark ? Color.rgb(17, 24, 39)
                        : Color.rgb(243, 244, 246)));
        previewWrap.setBackground(previewBg);
        ImageView preview = new ImageView(this);
        preview.setAdjustViewBounds(false);
        if (tab.home) {
            preview.setImageResource(R.drawable.logo);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSize = Math.round(cardWidth * 0.55f);
            FrameLayout.LayoutParams iconParams =
                    new FrameLayout.LayoutParams(iconSize, iconSize);
            iconParams.gravity = Gravity.CENTER;
            previewWrap.addView(preview, iconParams);
        } else if (tab.preview != null && !tab.preview.isRecycled()) {
            preview.setImageBitmap(tab.preview);
            preview.setScaleType(ImageView.ScaleType.CENTER_CROP);
            previewWrap.addView(preview, new FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT));
        } else if (tab.favicon != null && !tab.favicon.isRecycled()) {
            preview.setImageBitmap(tab.favicon);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            int iconSize = Math.round(cardWidth * 0.4f);
            FrameLayout.LayoutParams iconParams =
                    new FrameLayout.LayoutParams(iconSize, iconSize);
            iconParams.gravity = Gravity.CENTER;
            previewWrap.addView(preview, iconParams);
        } else {
            preview.setImageResource(R.drawable.ic_globe);
            preview.setScaleType(ImageView.ScaleType.FIT_CENTER);
            if (dark) preview.setColorFilter(Color.WHITE);
            int iconSize = Math.round(cardWidth * 0.4f);
            FrameLayout.LayoutParams iconParams =
                    new FrameLayout.LayoutParams(iconSize, iconSize);
            iconParams.gravity = Gravity.CENTER;
            previewWrap.addView(preview, iconParams);
        }
        card.addView(previewWrap, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, previewHeight));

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

    /** History page like Chrome: full screen, back + "History" + clear
     *  all on top, entries grouped by day, favicon in a light circle,
     *  title over domain, x on the right deletes one entry. */
    private void showHistory() {
        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout topBar = new LinearLayout(this);
        topBar.setOrientation(LinearLayout.HORIZONTAL);
        topBar.setGravity(Gravity.CENTER_VERTICAL);
        topBar.setPadding(dp(6), dp(8), dp(6), dp(8));
        ImageButton back = iconButton(R.drawable.ic_back, "Back");
        back.setOnClickListener(v -> dialog.dismiss());
        topBar.addView(back, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView heading = new TextView(this);
        heading.setText("History");
        heading.setTextSize(20);
        heading.setTextColor(Color.rgb(17, 17, 17));
        heading.setPadding(dp(8), 0, 0, 0);
        topBar.addView(heading, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageButton clearAll = iconButton(R.drawable.ic_trash, "Clear all history");
        clearAll.setOnClickListener(v -> {
            if (Store.history(this).isEmpty()) return;
            new AlertDialog.Builder(this)
                    .setTitle("Clear history?")
                    .setMessage("All browsing history will be deleted.")
                    .setPositiveButton("Clear", (d, which) -> {
                        Store.clearHistory(this);
                        Toast.makeText(this, "History cleared",
                                Toast.LENGTH_SHORT).show();
                        dialog.dismiss();
                        showHistory();
                    })
                    .setNegativeButton("Cancel", null)
                    .show();
        });
        topBar.addView(clearAll, new LinearLayout.LayoutParams(dp(44), dp(44)));
        root.addView(topBar);

        ScrollView scroll = new ScrollView(this);
        LinearLayout list = new LinearLayout(this);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, dp(4), 0, dp(24));
        scroll.addView(list);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        buildHistoryList(dialog, list);

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        }
        dialog.show();
    }

    private void buildHistoryList(Dialog dialog, LinearLayout list) {
        list.removeAllViews();
        List<Store.Item> items = Store.history(this);
        // Newest first; entries from older versions have time 0 and fall
        // into the "Earlier" group at the end.
        items.sort((a, b) -> Long.compare(b.time, a.time));
        if (items.isEmpty()) {
            TextView empty = new TextView(this);
            empty.setText("No history yet");
            empty.setTextSize(15);
            empty.setGravity(Gravity.CENTER);
            empty.setTextColor(Color.rgb(107, 114, 128));
            empty.setPadding(dp(24), dp(64), dp(24), dp(24));
            list.addView(empty);
            return;
        }
        String lastGroup = null;
        for (Store.Item item : items) {
            String group = historyGroupLabel(item.time);
            if (!group.equals(lastGroup)) {
                lastGroup = group;
                TextView header = new TextView(this);
                header.setText(group);
                header.setTextSize(15);
                header.setTextColor(Color.rgb(55, 65, 81));
                header.setPadding(dp(20), dp(22), dp(20), dp(10));
                list.addView(header);
            }
            list.addView(historyRow(dialog, list, item));
        }
    }

    private String historyGroupLabel(long time) {
        if (time <= 0) return "Earlier";
        Calendar then = Calendar.getInstance();
        then.setTimeInMillis(time);
        Calendar today = Calendar.getInstance();
        SimpleDateFormat format = new SimpleDateFormat("d MMM yyyy", Locale.US);
        if (sameDay(then, today)) return "Today";
        Calendar yesterday = Calendar.getInstance();
        yesterday.add(Calendar.DAY_OF_YEAR, -1);
        if (sameDay(then, yesterday)) {
            return "Yesterday - " + format.format(then.getTime());
        }
        return format.format(then.getTime());
    }

    private boolean sameDay(Calendar a, Calendar b) {
        return a.get(Calendar.YEAR) == b.get(Calendar.YEAR)
                && a.get(Calendar.DAY_OF_YEAR) == b.get(Calendar.DAY_OF_YEAR);
    }

    private LinearLayout historyRow(Dialog dialog, LinearLayout list,
                                    Store.Item item) {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(dp(20), dp(10), dp(16), dp(10));

        // Site favicon inside a light circle, like Chrome. Real favicon
        // from cache/download; globe fallback, never a letter.
        FrameLayout circle = new FrameLayout(this);
        GradientDrawable circleBg = new GradientDrawable();
        circleBg.setShape(GradientDrawable.OVAL);
        circleBg.setColor(Color.rgb(241, 245, 249));
        circle.setBackground(circleBg);
        ImageView icon = new ImageView(this);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        String host = hostOfUrl(item.url);
        Bitmap cached = host.isEmpty() ? null : readCachedFavicon(host);
        if (cached != null) {
            icon.setImageBitmap(cached);
            icon.setPadding(dp(9), dp(9), dp(9), dp(9));
        } else {
            icon.setImageResource(R.drawable.ic_globe);
            icon.setPadding(dp(11), dp(11), dp(11), dp(11));
            if (!host.isEmpty()) {
                downloadFavicon(host, item.url, () -> {
                    if (dialog.isShowing()) buildHistoryList(dialog, list);
                });
            }
        }
        circle.addView(icon, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));
        row.addView(circle, new LinearLayout.LayoutParams(dp(42), dp(42)));

        LinearLayout texts = new LinearLayout(this);
        texts.setOrientation(LinearLayout.VERTICAL);
        texts.setPadding(dp(16), 0, dp(8), 0);
        TextView title = new TextView(this);
        title.setText(item.title == null || item.title.isEmpty()
                ? item.url : item.title);
        title.setTextSize(16);
        title.setMaxLines(1);
        title.setEllipsize(TextUtils.TruncateAt.END);
        title.setTextColor(Color.rgb(17, 17, 17));
        texts.addView(title);
        TextView domain = new TextView(this);
        domain.setText(host.isEmpty() ? item.url : host);
        domain.setTextSize(14);
        domain.setMaxLines(1);
        domain.setEllipsize(TextUtils.TruncateAt.END);
        domain.setTextColor(Color.rgb(107, 114, 128));
        domain.setPadding(0, dp(2), 0, 0);
        texts.addView(domain);
        row.addView(texts, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        ImageButton delete = iconButton(R.drawable.ic_close, "Delete entry");
        GradientDrawable deleteBg = new GradientDrawable();
        deleteBg.setShape(GradientDrawable.OVAL);
        deleteBg.setColor(Color.rgb(75, 85, 99));
        delete.setBackground(deleteBg);
        delete.setColorFilter(Color.WHITE);
        delete.setPadding(dp(7), dp(7), dp(7), dp(7));
        delete.setOnClickListener(v -> {
            List<Store.Item> updated = Store.history(this);
            for (int i = 0; i < updated.size(); i++) {
                Store.Item entry = updated.get(i);
                if (entry.url.equals(item.url) && entry.time == item.time) {
                    updated.remove(i);
                    break;
                }
            }
            Store.saveHistory(this, updated);
            buildHistoryList(dialog, list);
        });
        row.addView(delete, new LinearLayout.LayoutParams(dp(28), dp(28)));

        row.setOnClickListener(v -> {
            dialog.dismiss();
            loadInCurrentTab(item.url);
        });
        return row;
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
        String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
        String host = hostOfUrl(url);
        StringBuilder message = new StringBuilder();
        message.append(fileName);
        if (!host.isEmpty()) message.append("\nFrom: ").append(host);
        if (fileName != null
                && fileName.toLowerCase(Locale.ROOT).endsWith(".apk")) {
            message.append("\n\nWarning: APK files can install apps. "
                    + "Only install files from sources you trust.");
        }
        new AlertDialog.Builder(this)
                .setTitle("Download file?")
                .setMessage(message.toString())
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Download", (dialog, which) ->
                        startDownload(url, userAgent, contentDisposition, mimeType))
                .show();
    }

    private void startDownload(String url, String userAgent,
                               String contentDisposition, String mimeType) {
        try {
            DownloadManager.Request request =
                    new DownloadManager.Request(Uri.parse(url));
            String fileName = URLUtil.guessFileName(url, contentDisposition, mimeType);
            request.setTitle(fileName);
            request.setDescription(url);
            if (mimeType != null) request.setMimeType(mimeType);
            String cookie = cookieManagerFor(currentTab()).getCookie(url);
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
