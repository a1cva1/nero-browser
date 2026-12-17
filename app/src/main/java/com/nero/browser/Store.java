package com.nero.browser;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;

/** All persistence: settings, bookmarks, history, home shortcuts. */
public final class Store {

    public static final String PREFS = "nero";

    public static final String KEY_SEARCH_ENGINE = "search_engine";
    public static final String KEY_HOMEPAGE = "homepage";
    public static final String KEY_USER_AGENT = "user_agent";
    public static final String KEY_CUSTOM_UA = "custom_ua";
    public static final String KEY_AD_BLOCK = "ad_block";
    public static final String KEY_AD_BLOCK_CHOICE = "ad_block_choice_made";
    public static final String KEY_DESKTOP_DEFAULT = "desktop_default";
    public static final String KEY_JAVASCRIPT = "javascript";
    public static final String KEY_LOAD_IMAGES = "load_images";
    public static final String KEY_NIGHT_MODE = "night_mode";
    public static final String KEY_TEXT_SIZE = "text_size";
    public static final String KEY_CLEAR_ON_EXIT = "clear_on_exit";
    public static final String KEY_THIRD_PARTY_COOKIES = "third_party_cookies";
    public static final String KEY_AD_ALLOWLIST = "ad_allowlist";

    private static final String KEY_BOOKMARKS = "bookmarks";
    private static final String KEY_HISTORY = "history";
    private static final String KEY_SHORTCUTS = "shortcuts";

    public static final String[] SEARCH_ENGINES = {"Google", "Bing", "DuckDuckGo", "Brave"};
    public static final String[] SEARCH_URLS = {
            "https://www.google.com/search?q=",
            "https://www.bing.com/search?q=",
            "https://duckduckgo.com/?q=",
            "https://search.brave.com/search?q="
    };

    public static final String UA_MOBILE = "Mobile";
    public static final String UA_DESKTOP = "Desktop";
    public static final String UA_IPHONE = "iPhone";
    public static final String UA_CUSTOM = "Custom";
    public static final String[] UA_PRESETS = {UA_MOBILE, UA_DESKTOP, UA_IPHONE, UA_CUSTOM};

    public static final String DESKTOP_UA =
            "Mozilla/5.0 (X11; Linux x86_64) AppleWebKit/537.36 (KHTML, like Gecko) "
                    + "Chrome/124.0.0.0 Safari/537.36";
    public static final String IPHONE_UA =
            "Mozilla/5.0 (iPhone; CPU iPhone OS 17_4 like Mac OS X) AppleWebKit/605.1.15 "
                    + "(KHTML, like Gecko) Version/17.4 Mobile/15E148 Safari/604.1";

    public static final class Item {
        public String title;
        public String url;
        public long time;

        public Item(String title, String url, long time) {
            this.title = title == null ? "" : title;
            this.url = url == null ? "" : url;
            this.time = time;
        }
    }

    private Store() {
    }

    public static SharedPreferences prefs(Context context) {
        return context.getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    /** Ad blocker is OFF unless the user explicitly turned it on.
     *  One-time migration: installs that never made a choice (the old
     *  default was on) are forced off; after that the user's own
     *  toggle choice persists. */
    public static boolean adBlockEnabled(SharedPreferences prefs) {
        if (!prefs.getBoolean(KEY_AD_BLOCK_CHOICE, false)) {
            prefs.edit()
                    .putBoolean(KEY_AD_BLOCK, false)
                    .putBoolean(KEY_AD_BLOCK_CHOICE, true)
                    .apply();
            return false;
        }
        return prefs.getBoolean(KEY_AD_BLOCK, false);
    }

    /** Hosts where the user allowed ads (ad blocker skips these sites).
     *  Stored as a StringSet of normalized hosts: lowercase, no "www.". */
    public static boolean isAdAllowlisted(SharedPreferences prefs, String host) {
        String normalized = normalizeAllowlistHost(host);
        if (normalized.isEmpty()) return false;
        Set<String> hosts = prefs.getStringSet(KEY_AD_ALLOWLIST, null);
        return hosts != null && hosts.contains(normalized);
    }

    public static void setAdAllowlisted(SharedPreferences prefs, String host,
                                        boolean allowed) {
        String normalized = normalizeAllowlistHost(host);
        if (normalized.isEmpty()) return;
        Set<String> current = prefs.getStringSet(KEY_AD_ALLOWLIST, null);
        // Copy: the set returned by getStringSet must not be modified.
        Set<String> hosts = current == null ? new HashSet<>() : new HashSet<>(current);
        if (allowed) {
            hosts.add(normalized);
        } else {
            hosts.remove(normalized);
        }
        prefs.edit().putStringSet(KEY_AD_ALLOWLIST, hosts).apply();
    }

    private static String normalizeAllowlistHost(String host) {
        if (host == null) return "";
        String normalized = host.trim().toLowerCase(Locale.ROOT);
        if (normalized.startsWith("www.")) normalized = normalized.substring(4);
        return normalized;
    }

    /** Record the user's own ad-blocker choice (menu or Settings). */
    public static void setAdBlock(SharedPreferences prefs, boolean on) {
        prefs.edit()
                .putBoolean(KEY_AD_BLOCK, on)
                .putBoolean(KEY_AD_BLOCK_CHOICE, true)
                .apply();
    }

    public static String searchUrl(Context context, String query) {
        int index = prefs(context).getInt(KEY_SEARCH_ENGINE, 0);
        if (index < 0 || index >= SEARCH_URLS.length) index = 0;
        return SEARCH_URLS[index] + android.net.Uri.encode(query);
    }

    /** Returns null for the Mobile preset, meaning "keep the WebView default". */
    public static String userAgentFor(Context context, String preset) {
        if (UA_DESKTOP.equals(preset)) return DESKTOP_UA;
        if (UA_IPHONE.equals(preset)) return IPHONE_UA;
        if (UA_CUSTOM.equals(preset)) {
            String custom = prefs(context).getString(KEY_CUSTOM_UA, "");
            return custom == null || custom.trim().isEmpty() ? null : custom.trim();
        }
        return null;
    }

    // ---- generic JSON list storage ----

    private static List<Item> readList(Context context, String key) {
        List<Item> out = new ArrayList<>();
        String raw = prefs(context).getString(key, null);
        if (raw == null) return out;
        try {
            JSONArray array = new JSONArray(raw);
            for (int i = 0; i < array.length(); i++) {
                JSONObject obj = array.getJSONObject(i);
                out.add(new Item(obj.optString("title"), obj.optString("url"),
                        obj.optLong("time", 0)));
            }
        } catch (JSONException ignored) {
        }
        return out;
    }

    private static void writeList(Context context, String key, List<Item> items) {
        JSONArray array = new JSONArray();
        try {
            for (Item item : items) {
                JSONObject obj = new JSONObject();
                obj.put("title", item.title);
                obj.put("url", item.url);
                obj.put("time", item.time);
                array.put(obj);
            }
        } catch (JSONException ignored) {
        }
        prefs(context).edit().putString(key, array.toString()).apply();
    }

    // ---- bookmarks ----

    public static List<Item> bookmarks(Context context) {
        return readList(context, KEY_BOOKMARKS);
    }

    public static void addBookmark(Context context, String title, String url) {
        List<Item> items = bookmarks(context);
        for (Item item : items) {
            if (item.url.equals(url)) {
                item.title = title;
                writeList(context, KEY_BOOKMARKS, items);
                return;
            }
        }
        items.add(0, new Item(title, url, System.currentTimeMillis()));
        writeList(context, KEY_BOOKMARKS, items);
    }

    public static void saveBookmarks(Context context, List<Item> items) {
        writeList(context, KEY_BOOKMARKS, items);
    }

    // ---- history ----

    public static List<Item> history(Context context) {
        return readList(context, KEY_HISTORY);
    }

    public static void addHistory(Context context, String title, String url) {
        if (url == null || url.startsWith("about:")) return;
        List<Item> items = history(context);
        if (!items.isEmpty() && items.get(0).url.equals(url)) {
            items.get(0).title = title;
            items.get(0).time = System.currentTimeMillis();
        } else {
            items.add(0, new Item(title, url, System.currentTimeMillis()));
        }
        while (items.size() > 1000) items.remove(items.size() - 1);
        writeList(context, KEY_HISTORY, items);
    }

    public static void saveHistory(Context context, List<Item> items) {
        writeList(context, KEY_HISTORY, items);
    }

    public static void clearHistory(Context context) {
        prefs(context).edit().remove(KEY_HISTORY).apply();
    }

    // ---- home shortcuts ----

    /** Home shortcuts are only what the user added. No default sites.
     *  Migration: installs from older versions were seeded with a fixed
     *  default set (Google/YouTube/Facebook/Wikipedia/GitHub/DuckDuckGo);
     *  if the saved list is still exactly that set, clear it once so the
     *  home screen starts clean. Any user edit keeps the list. */
    public static List<Item> shortcuts(Context context) {
        if (!prefs(context).contains(KEY_SHORTCUTS)) {
            writeList(context, KEY_SHORTCUTS, new ArrayList<>());
            return new ArrayList<>();
        }
        List<Item> items = readList(context, KEY_SHORTCUTS);
        String[] oldDefaults = {
                "https://www.google.com", "https://www.youtube.com",
                "https://www.facebook.com", "https://en.wikipedia.org",
                "https://github.com", "https://duckduckgo.com"
        };
        if (items.size() == oldDefaults.length) {
            boolean untouched = true;
            for (int i = 0; i < oldDefaults.length; i++) {
                if (!oldDefaults[i].equals(items.get(i).url)) {
                    untouched = false;
                    break;
                }
            }
            if (untouched) {
                writeList(context, KEY_SHORTCUTS, new ArrayList<>());
                return new ArrayList<>();
            }
        }
        return items;
    }

    public static void saveShortcuts(Context context, List<Item> items) {
        writeList(context, KEY_SHORTCUTS, items);
    }
}
