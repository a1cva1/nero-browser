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
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashSet;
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
    private TextView tabOverviewTitle;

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
        body.setPadding(dp(24), dp(36), dp(24), dp(32));
        scroll.addView(body);

        // Logo image: NERO wordmark (globe as the O) + BROWSER, black on
        // white. One centered image so it always sits straight.
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.logo);
        logo.setAdjustViewBounds(true);
        logo.setScaleType(ImageView.ScaleType.FIT_CENTER);
        logo.setContentDescription("NERO Browser");
        LinearLayout.LayoutParams logoParams = new LinearLayout.LayoutParams(
                dp(250), LinearLayout.LayoutParams.WRAP_CONTENT);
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
        row.addView(homeButton("Bookmarks", v -> showBookmarks()), weightParams());
        row.addView(homeButton("History", v -> showHistory()), weightParams());
        row.addView(homeButton("Downloads", v -> openDownloads()), weightParams());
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

    private Button homeButton(String text, View.OnClickListener listener) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(12);
        button.setAllCaps(false);
        button.setOnClickListener(listener);
        return button;
    }

    private void refreshHome() {
        if (shortcutGrid == null) return;
        shortcutGrid.removeAllViews();
        List<Store.Item> shortcuts = Store.shortcuts(this);
        int[] palette = {
                Color.rgb(55, 48, 163), Color.rgb(185, 28, 28),
                Color.rgb(29, 78, 216), Color.rgb(4, 120, 87),
                Color.rgb(17, 17, 17), Color.rgb(194, 65, 12),
                Color.rgb(190, 24, 93), Color.rgb(3, 105, 161)
        };
        for (int i = 0; i < shortcuts.size(); i++) {
            final Store.Item item = shortcuts.get(i);
            final int index = i;
            LinearLayout cell = shortcutCell(item.title,
                    palette[i % palette.length], false);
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
        LinearLayout add = shortcutCell("Add", Color.GRAY, true);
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

    private LinearLayout shortcutCell(String title, int color, boolean dashed) {
        LinearLayout cell = new LinearLayout(this);
        cell.setOrientation(LinearLayout.VERTICAL);
        cell.setGravity(Gravity.CENTER_HORIZONTAL);
        TextView circle = new TextView(this);
        circle.setGravity(Gravity.CENTER);
        circle.setTextSize(17);
        circle.setTypeface(Typeface.DEFAULT_BOLD);
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.OVAL);
        if (dashed) {
            bg.setColor(Color.WHITE);
            bg.setStroke(dp(1), Color.rgb(156, 163, 175), dp(4), dp(3));
            circle.setText("+");
            circle.setTextColor(Color.GRAY);
        } else {
            bg.setColor(color);
            String letter = title == null || title.isEmpty()
                    ? "?" : title.substring(0, 1).toUpperCase();
            circle.setText(letter);
            circle.setTextColor(Color.WHITE);
        }
        circle.setBackground(bg);
        cell.addView(circle, new LinearLayout.LayoutParams(dp(46), dp(46)));
        TextView label = new TextView(this);
        label.setText(title);
        label.setTextSize(11);
        label.setMaxLines(1);
        label.setGravity(Gravity.CENTER);
        label.setTextColor(Color.rgb(55, 65, 81));
        label.setPadding(0, dp(5), 0, 0);
        cell.addView(label);
        return cell;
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

    /** Saves state and destroys the WebView so inactive tabs use no RAM. */
    private void hibernate(Tab tab) {
        if (tab == null || tab.web == null) return;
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

    private void showMenu() {
        Tab tab = currentTab();
        String desktopLabel = tab != null && tab.desktop
                ? "Desktop site: On" : "Desktop site: Off";
        String[] items = {
                "New tab", "New incognito tab", "Restore closed tab",
                "Bookmarks", "History", "Downloads", "Add bookmark",
                desktopLabel, "Find in page", "View source",
                "Resource sniffer", "Scan QR code", "Save page",
                "Share", "Copy link", "User agent",
                "Clear browsing data", "Settings"
        };
        new AlertDialog.Builder(this)
                .setTitle(tab != null && tab.incognito ? "Menu (Incognito)" : "Menu")
                .setItems(items, (dialog, which) -> {
                    switch (which) {
                        case 0: openInNewTab(null, false); break;
                        case 1: openInNewTab(null, true); break;
                        case 2: restoreClosedTab(); break;
                        case 3: showBookmarks(); break;
                        case 4: showHistory(); break;
                        case 5: openDownloads(); break;
                        case 6: addCurrentBookmark(); break;
                        case 7: toggleDesktop(); break;
                        case 8:
                            findBar.setVisibility(View.VISIBLE);
                            findField.requestFocus();
                            break;
                        case 9: viewSource(); break;
                        case 10: showSniffer(); break;
                        case 11:
                            startActivityForResult(new Intent(this, QrActivity.class),
                                    REQUEST_QR);
                            break;
                        case 12: savePage(); break;
                        case 13: shareCurrent(); break;
                        case 14:
                            if (tab != null) copyText(tab.url);
                            break;
                        case 15: chooseUserAgent(); break;
                        case 16: showClearData(); break;
                        case 17:
                            startActivity(new Intent(this, SettingsActivity.class));
                            break;
                        default: break;
                    }
                })
                .show();
    }

    /** Full-screen tab overview: 2-column grid of cards, like Chrome/Via. */
    private void showTabs() {
        Dialog dialog = new Dialog(this,
                android.R.style.Theme_Material_Light_NoActionBar);
        tabOverviewDialog = dialog;

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.WHITE);

        LinearLayout header = new LinearLayout(this);
        header.setOrientation(LinearLayout.HORIZONTAL);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setPadding(dp(16), dp(10), dp(8), dp(10));

        tabOverviewTitle = new TextView(this);
        tabOverviewTitle.setTextSize(18);
        tabOverviewTitle.setTypeface(Typeface.DEFAULT_BOLD);
        tabOverviewTitle.setTextColor(Color.BLACK);
        header.addView(tabOverviewTitle, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));

        Button restore = headerButton("Restore");
        restore.setOnClickListener(v -> {
            if (closedTabs.isEmpty()) {
                Toast.makeText(this, "No closed tab", Toast.LENGTH_SHORT).show();
            } else {
                dialog.dismiss();
                restoreClosedTab();
            }
        });
        header.addView(restore);

        Button incognito = headerButton("Incognito");
        incognito.setOnClickListener(v -> {
            dialog.dismiss();
            openInNewTab(null, true);
        });
        header.addView(incognito);

        Button newTab = headerButton("+ New");
        newTab.setOnClickListener(v -> {
            dialog.dismiss();
            openInNewTab(null, false);
        });
        header.addView(newTab);

        ImageButton close = iconButton(R.drawable.ic_close, "Close tabs overview");
        close.setOnClickListener(v -> dialog.dismiss());
        header.addView(close);
        root.addView(header);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.rgb(243, 244, 246));
        tabOverviewGrid = new GridLayout(this);
        tabOverviewGrid.setColumnCount(2);
        tabOverviewGrid.setPadding(dp(8), dp(8), dp(8), dp(16));
        scroll.addView(tabOverviewGrid);
        root.addView(scroll, new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        dialog.setContentView(root);
        Window window = dialog.getWindow();
        if (window != null) {
            window.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT);
            window.setBackgroundDrawable(new ColorDrawable(Color.WHITE));
        }
        rebuildTabOverview();
        dialog.show();
    }

    private Button headerButton(String text) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(13);
        button.setAllCaps(false);
        button.setTextColor(Color.BLACK);
        return button;
    }

    private void rebuildTabOverview() {
        if (tabOverviewGrid == null) return;
        tabOverviewTitle.setText("Tabs (" + tabs.size() + ")");
        tabOverviewGrid.removeAllViews();
        for (int i = 0; i < tabs.size(); i++) {
            tabOverviewGrid.addView(tabCard(tabs.get(i), i == current),
                    tabCardParams());
        }
    }

    private GridLayout.LayoutParams tabCardParams() {
        GridLayout.LayoutParams params = new GridLayout.LayoutParams();
        params.width = 0;
        params.height = GridLayout.LayoutParams.WRAP_CONTENT;
        params.columnSpec = GridLayout.spec(GridLayout.UNDEFINED, 1f);
        params.setMargins(dp(6), dp(6), dp(6), dp(6));
        return params;
    }

    private LinearLayout tabCard(Tab tab, boolean isCurrent) {
        LinearLayout card = new LinearLayout(this);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setPadding(dp(12), dp(10), dp(8), dp(12));
        GradientDrawable bg = new GradientDrawable();
        bg.setShape(GradientDrawable.RECTANGLE);
        bg.setCornerRadius(dp(14));
        bg.setColor(tab.incognito ? Color.rgb(31, 41, 55) : Color.WHITE);
        bg.setStroke(dp(isCurrent ? 2 : 1),
                isCurrent ? Color.BLACK : Color.rgb(209, 213, 219));
        card.setBackground(bg);
        int mainColor = tab.incognito ? Color.WHITE : Color.BLACK;
        int subColor = tab.incognito ? Color.rgb(209, 213, 219)
                : Color.rgb(107, 114, 128);

        LinearLayout topRow = new LinearLayout(this);
        topRow.setOrientation(LinearLayout.HORIZONTAL);
        topRow.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = new TextView(this);
        title.setText(tab.title == null || tab.title.isEmpty()
                ? "Home" : tab.title);
        title.setTextSize(14);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setTextColor(mainColor);
        title.setMaxLines(2);
        title.setEllipsize(TextUtils.TruncateAt.END);
        topRow.addView(title, new LinearLayout.LayoutParams(
                0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        ImageButton close = iconButton(R.drawable.ic_close, "Close tab");
        if (tab.incognito) close.setColorFilter(Color.WHITE);
        close.setOnClickListener(v -> {
            int index = tabs.indexOf(tab);
            if (index >= 0) closeTab(index);
            rebuildTabOverview();
        });
        topRow.addView(close, new LinearLayout.LayoutParams(dp(36), dp(36)));
        card.addView(topRow);

        // Preview placeholder with the site initial (tabs hibernate, so
        // there is no live screenshot to show).
        TextView preview = new TextView(this);
        String host = hostOf(tab);
        preview.setText(host.isEmpty() ? "N"
                : host.substring(0, 1).toUpperCase());
        preview.setTextSize(30);
        preview.setTypeface(Typeface.DEFAULT_BOLD);
        preview.setGravity(Gravity.CENTER);
        preview.setTextColor(subColor);
        GradientDrawable previewBg = new GradientDrawable();
        previewBg.setShape(GradientDrawable.RECTANGLE);
        previewBg.setCornerRadius(dp(10));
        previewBg.setColor(tab.incognito ? Color.rgb(55, 65, 81)
                : Color.rgb(243, 244, 246));
        preview.setBackground(previewBg);
        LinearLayout.LayoutParams previewParams = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.MATCH_PARENT, dp(76));
        previewParams.setMargins(0, dp(8), dp(4), dp(8));
        card.addView(preview, previewParams);

        TextView url = new TextView(this);
        url.setText(tab.home ? "Home page" : tab.url);
        url.setTextSize(12);
        url.setTextColor(subColor);
        url.setMaxLines(1);
        url.setEllipsize(TextUtils.TruncateAt.END);
        card.addView(url);

        if (tab.incognito || isCurrent) {
            TextView badge = new TextView(this);
            badge.setText(tab.incognito ? "Incognito" : "Current tab");
            badge.setTextSize(11);
            badge.setTypeface(Typeface.DEFAULT_BOLD);
            badge.setTextColor(tab.incognito ? Color.BLACK : Color.WHITE);
            badge.setGravity(Gravity.CENTER);
            GradientDrawable badgeBg = new GradientDrawable();
            badgeBg.setShape(GradientDrawable.RECTANGLE);
            badgeBg.setCornerRadius(dp(999));
            badgeBg.setColor(tab.incognito ? Color.WHITE : Color.BLACK);
            badge.setBackground(badgeBg);
            badge.setPadding(dp(10), dp(3), dp(10), dp(3));
            LinearLayout.LayoutParams badgeParams =
                    new LinearLayout.LayoutParams(
                            LinearLayout.LayoutParams.WRAP_CONTENT,
                            LinearLayout.LayoutParams.WRAP_CONTENT);
            badgeParams.setMargins(0, dp(8), 0, 0);
            card.addView(badge, badgeParams);
        }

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
