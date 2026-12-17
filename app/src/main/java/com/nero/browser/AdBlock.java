package com.nero.browser;

import android.content.Context;
import android.os.Handler;
import android.os.Looper;

import java.io.BufferedReader;
import java.io.BufferedWriter;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.io.OutputStreamWriter;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.concurrent.atomic.AtomicBoolean;

/**
 * Domain-based ad blocking.
 *
 * <p>Rules come from a built-in starter list plus the downloaded EasyList and
 * EasyPrivacy lists. Only a deliberately small, safe subset of Adblock Plus
 * syntax is honoured:
 *
 * <ul>
 *   <li>{@code ||domain^} block rules, optionally with {@code $third-party}
 *       (or {@code $3p}) / {@code $~third-party} (or {@code $~3p});</li>
 *   <li>{@code @@||domain^} exception rules with the same options (an
 *       exception match always wins over a block match);</li>
 *   <li>generic cosmetic rules {@code ##selector} (domain-specific cosmetic
 *       rules and {@code #@#} cosmetic exceptions are skipped).</li>
 * </ul>
 *
 * <p>Everything else is rejected rather than approximated: rules with paths,
 * any other option ({@code $script}, {@code $domain=...}, {@code $important},
 * ...), regex rules, {@code |http...} anchor rules and wildcard domains.
 * Approximating those as whole-domain blocks would over-block.
 *
 * <p>The active rules live in an immutable {@link Snapshot} behind a volatile
 * reference, so request threads never lock and never see a half-built set:
 * rebuilds construct a new snapshot off to the side and swap the reference.
 *
 * <p>Host extraction is done by hand from the URL string (no
 * {@code android.net.Uri}) so the matching logic runs in plain JVM unit tests.
 */
public final class AdBlock {

    private static final String FILTER_FILE = "filters.txt";
    private static final String FILTER_TMP_FILE = "filters.txt.tmp";
    private static final String[] LIST_URLS = {
            "https://easylist.to/easylist/easylist.txt",
            "https://easylist.to/easylist/easyprivacy.txt"
    };

    /** Cap on generic cosmetic selectors kept from downloaded lists. */
    private static final int MAX_COSMETIC_SELECTORS = 2000;
    /** Cap on the length of one cosmetic selector. */
    private static final int MAX_SELECTOR_LENGTH = 200;
    /** Selectors per injected style element in {@link #cosmeticJs()}. */
    private static final int COSMETIC_CHUNK = 100;
    /** Safety cap on lines read from one downloaded list. */
    private static final int MAX_LIST_LINES = 1000000;
    /**
     * A download yielding fewer network rules than this is treated as a
     * failure (captive portal, truncated response, ...) and the previous
     * filter file is kept. EasyList alone yields many thousands.
     */
    private static final int MIN_DOWNLOADED_RULES = 1000;

    /**
     * Built-in starter list: clearly ad / tracker-network domains only.
     * Whole-service domains whose blocking breaks unrelated functionality
     * (social SDKs, consent managers, error monitoring, identity, comments,
     * file serving, general-purpose product analytics / push services, whole
     * search engines) are deliberately NOT here; the downloaded lists can
     * still block their ad/tracker subdomains with scoped rules.
     */
    private static final String[] BUILT_IN = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "google-analytics.com", "googletagmanager.com", "googletagservices.com",
            "adservice.google.com", "pagead2.googlesyndication.com",
            "amazon-adsystem.com", "adsystem.amazon.com", "aax.amazon-adsystem.com",
            "an.facebook.com",
            "ads.twitter.com", "analytics.twitter.com", "static.ads-twitter.com",
            "ads.linkedin.com", "snap.licdn.com",
            "bat.bing.com", "ads.microsoft.com",
            "adnxs.com", "adsrvr.org", "advertising.com", "adroll.com",
            "criteo.com", "criteo.net", "taboola.com", "outbrain.com",
            "mgid.com", "revcontent.com", "content.ad", "zergnet.com",
            "popads.net", "popcash.net", "propellerads.com", "adcash.com",
            "exoclick.com", "juicyads.com", "trafficjunky.net", "trafficfactory.biz",
            "adsterra.com", "hilltopads.net", "clickadu.com", "pushground.com",
            "moatads.com", "scorecardresearch.com", "quantserve.com",
            "chartbeat.com", "parsely.com",
            "appsflyer.com", "adjust.com", "kochava.com",
            "pushwoosh.com",
            "smartadserver.com", "rubiconproject.com", "pubmatic.com",
            "openx.net", "casalemedia.com", "indexww.com", "lijit.com",
            "sovrn.com", "media.net", "contextweb.com", "yieldmo.com",
            "sharethrough.com", "teads.tv", "spotxchange.com", "spotx.tv",
            "tidaltv.com", "springserve.com", "loopme.com", "vungle.com",
            "unityads.unity3d.com", "applovin.com", "inmobi.com", "mopub.com",
            "chartboost.com", "adcolony.com", "ironsrc.com", "tapjoy.com",
            "ads.yahoo.com", "analytics.yahoo.com",
            "gemini.yahoo.com", "adtechus.com", "serving-sys.com",
            "2mdn.net", "adform.net", "adition.com", "adscale.de",
            "bidswitch.net", "bluekai.com", "demdex.net", "everesttech.net",
            "exelator.com", "krxd.net", "rlcdn.com", "tapad.com",
            "turn.com", "tribalfusion.com", "zedo.com", "undertone.com",
            "yieldmanager.com", "adify.com", "burstnet.com", "casale.com",
            "fastclick.net", "interclick.com", "kontera.com", "linksynergy.com",
            "mathtag.com", "mediaplex.com", "pointroll.com", "qksz.net",
            "specificmedia.com", "valueclick.com", "vibrantmedia.com",
            "webtrends.com", "xiti.com", "mc.yandex.ru",
            "top.mail.ru", "ads.adfox.ru", "adfox.ru", "begun.ru",
            "disqusads.com",
            "addthis.com", "sharethis.com", "sumo.com", "sumome.com",
            "notifyvisitors.com", "pushengage.com", "subscribers.com",
            "fomo.com", "proof.io", "wisepops.com", "privy.com",
            "justuno.com", "optinmonster.com", "hellobar.com",
            "quantcast.com", "comscore.com", "nielsen.com", "imrworldwide.com"
    };

    /** Built-in cosmetic CSS (common ad containers), without downloaded rules. */
    private static final String BUILTIN_COSMETIC_CSS =
            ".adsbygoogle,ins.adsbygoogle,[id^=\"google_ads\"],[id^=\"div-gpt-ad\"],"
                    + "[class*=\"ad-banner\"],[class*=\"ads-banner\"],[id*=\"ad-banner\"],"
                    + ".ad-container,.ads-container,.advertisement,.ad-slot,.ad-wrapper,"
                    + "[data-ad-slot],[data-ad-client],.taboola,.outbrain,.mgid,"
                    + "iframe[src*=\"doubleclick\"],iframe[src*=\"googlesyndication\"]"
                    + "{display:none !important;}";

    /**
     * CSS injected after page load to hide common ad containers (built-in
     * selectors only). Kept for compatibility; prefer {@link #cosmeticJs()},
     * which also includes generic selectors from the downloaded lists.
     */
    public static final String COSMETIC_JS =
            "(function(){var old=document.querySelectorAll('[data-nero-cosmetic]');"
                    + "for(var i=0;i<old.length;i++)old[i].remove();"
                    + "var s=document.getElementById('nero-cosmetic');"
                    + "if(!s){s=document.createElement('style');s.id='nero-cosmetic';"
                    + "(document.head||document.documentElement).appendChild(s);}"
                    + "s.textContent='" + BUILTIN_COSMETIC_CSS + "';})()";

    private static final Object SNAPSHOT_LOCK = new Object();
    private static final Object UPDATE_LOCK = new Object();
    private static final AtomicBoolean INIT_STARTED = new AtomicBoolean(false);

    /** Built-ins are active from class load, before {@link #init} returns. */
    private static volatile Snapshot snapshot = buildBuiltinSnapshot();
    /** Guarded by SNAPSHOT_LOCK: a download finished, so a late init load
     *  of the old filter file must not overwrite the newer snapshot. */
    private static boolean updateCompleted = false;

    private AdBlock() {
    }

    // ------------------------------------------------------------------ API

    /**
     * Loads the built-in rules immediately (they are already the active
     * snapshot) and loads the saved filter file on a background thread,
     * swapping the snapshot atomically when done. Safe to call repeatedly;
     * only the first call does work.
     */
    public static void init(Context context) {
        if (context == null) return;
        if (!INIT_STARTED.compareAndSet(false, true)) return;
        final Context app = context.getApplicationContext();
        Thread loader = new Thread(() -> {
            File file = new File(app.getFilesDir(), FILTER_FILE);
            if (!file.exists()) return;
            Builder fromFile = new Builder();
            try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                    new FileInputStream(file), StandardCharsets.UTF_8))) {
                readLines(reader, fromFile);
            } catch (Exception ignored) {
                return; // Keep the built-in snapshot.
            }
            if (fromFile.isEmpty()) return; // Corrupt/empty file: keep built-ins.
            Builder merged = new Builder();
            merged.addBuiltIns();
            merged.addAll(fromFile);
            synchronized (SNAPSHOT_LOCK) {
                if (!updateCompleted) snapshot = merged.build();
            }
        }, "nero-filter-load");
        loader.setDaemon(true);
        loader.start();
    }

    /**
     * Number of active rules: unique network rule entries (block and
     * exception, per third-party variant) plus cosmetic selectors.
     */
    public static int ruleCount() {
        return snapshot.ruleCount;
    }

    /**
     * Legacy check with no page context. Delegates to
     * {@link #isBlocked(String, String, boolean, boolean)} with an unknown
     * page, so plain and $third-party rules apply and $~third-party rules
     * do not.
     */
    public static boolean isBlocked(String url) {
        return isBlocked(url, null, false, false);
    }

    /**
     * Decides whether a request should be blocked.
     *
     * @param url             the request URL
     * @param pageUrl         URL of the page making the request, or null if
     *                        unknown (then plain and $third-party rules apply,
     *                        $~third-party rules do not)
     * @param isMainFrame     main-frame requests are never blocked
     * @param siteAllowlisted requests from an allowlisted site are never blocked
     */
    public static boolean isBlocked(String url, String pageUrl,
                                    boolean isMainFrame, boolean siteAllowlisted) {
        if (isMainFrame || siteAllowlisted) return false;
        String host = hostOf(url);
        if (host == null) return false;
        String pageHost = hostOf(pageUrl);
        // null = unknown context; TRUE = third-party; FALSE = same-site.
        Boolean thirdParty = pageHost == null ? null : !sameSite(host, pageHost);
        Snapshot snap = snapshot;
        if (matchesApplicable(host, snap.exceptionAny, snap.exceptionThird,
                snap.exceptionFirst, thirdParty)) {
            return false; // An exception match wins over any block match.
        }
        return matchesApplicable(host, snap.blockAny, snap.blockThird,
                snap.blockFirst, thirdParty);
    }

    /**
     * JavaScript that hides ad containers: the built-in selectors plus up to
     * {@value #MAX_COSMETIC_SELECTORS} generic {@code ##} selectors from the
     * downloaded lists, batched {@value #COSMETIC_CHUNK} selectors per style
     * element. Each selector gets its own CSS rule inside its batch, so one
     * selector the WebView does not understand cannot invalidate the rest.
     * The string is built once per snapshot, not per page load.
     */
    public static String cosmeticJs() {
        return snapshot.cosmeticJs;
    }

    public interface UpdateCallback {
        void onResult(boolean success, int rules, String error);
    }

    /**
     * Downloads EasyList and EasyPrivacy on a background thread, merges them,
     * saves them atomically (temp file + rename) and activates them. If
     * either list fails, nothing is saved and the previous rules stay active.
     * The callback is posted to the main thread; {@code rules} is the total
     * number of downloaded rules (network + cosmetic, both lists merged,
     * built-ins not included).
     */
    public static void updateFilterList(Context context, UpdateCallback callback) {
        if (context == null) {
            postCallback(callback, false, 0, "No context");
            return;
        }
        final Context app = context.getApplicationContext();
        Thread updater = new Thread(() -> {
            UpdateResult result = downloadAndInstall(app);
            postCallback(callback, result.success, result.rules, result.error);
        }, "nero-filter-update");
        updater.setDaemon(true);
        updater.start();
    }

    /**
     * Synchronous update for WorkManager: downloads both lists, saves them
     * atomically and rebuilds the in-memory snapshot. Returns success.
     * Callers decide whether updating is wanted (e.g. ad-block enabled);
     * this method only downloads. Must not be called on the main thread.
     */
    public static boolean updateFilterListsSync(Context context) {
        if (context == null) return false;
        return downloadAndInstall(context.getApplicationContext()).success;
    }

    // ------------------------------------------------------------- rule model

    /** One parsed network rule. Package-private for unit tests. */
    static final class Rule {
        final String domain;
        final boolean exception;
        /** TRUE = only third-party, FALSE = only first-party, null = both. */
        final Boolean thirdParty;

        Rule(String domain, boolean exception, Boolean thirdParty) {
            this.domain = domain;
            this.exception = exception;
            this.thirdParty = thirdParty;
        }

        @Override
        public String toString() {
            return (exception ? "@@" : "") + "||" + domain + "^"
                    + (thirdParty == null ? ""
                            : thirdParty ? "$third-party" : "$~third-party");
        }
    }

    /**
     * Parses one network rule line. Accepts {@code ||domain^},
     * {@code ||domain^$third-party}, {@code ||domain^$~third-party} (and the
     * {@code $3p} / {@code $~3p} aliases), each optionally prefixed with
     * {@code @@} for an exception. The {@code ^} may be omitted when the rule
     * ends at the domain or goes straight to {@code $options}.
     *
     * <p>Returns null for everything else: comments, headers, cosmetic rules,
     * rules with paths, rules with any other option, regex rules,
     * {@code |http...} rules and wildcard domains.
     */
    static Rule parseRule(String line) {
        if (line == null) return null;
        String s = line.trim();
        boolean exception = false;
        if (s.startsWith("@@")) {
            exception = true;
            s = s.substring(2);
        }
        if (!s.startsWith("||")) return null;
        String rest = s.substring(2);

        // Split domain from the separator / options tail.
        String domain;
        String tail;
        int caret = rest.indexOf('^');
        int dollar = rest.indexOf('$');
        if (caret >= 0 && (dollar < 0 || caret < dollar)) {
            domain = rest.substring(0, caret);
            tail = rest.substring(caret + 1);
            // After '^' only end-of-rule or $options may follow; anything
            // else (a path, more pattern) is a rule we do not honour.
            if (!tail.isEmpty() && !tail.startsWith("$")) return null;
        } else if (dollar >= 0) {
            domain = rest.substring(0, dollar);
            tail = rest.substring(dollar);
        } else {
            domain = rest;
            tail = "";
        }

        domain = domain.toLowerCase(Locale.ROOT);
        if (!isValidDomain(domain, false)) return null;

        Boolean thirdParty = null;
        if (!tail.isEmpty()) {
            // tail is "$option,option,..."; every option must be a
            // third-party flag, with no contradictions.
            String[] options = tail.substring(1).split(",", -1);
            for (String rawOption : options) {
                String option = rawOption.trim().toLowerCase(Locale.ROOT);
                Boolean value;
                if (option.equals("third-party") || option.equals("3p")) {
                    value = Boolean.TRUE;
                } else if (option.equals("~third-party") || option.equals("~3p")) {
                    value = Boolean.FALSE;
                } else {
                    return null; // $script, $domain=..., $important, etc.
                }
                if (thirdParty != null && !thirdParty.equals(value)) return null;
                thirdParty = value;
            }
        }
        return new Rule(domain, exception, thirdParty);
    }

    /**
     * Parses a generic cosmetic rule line ({@code ##selector}) and returns
     * the selector, or null for domain-specific cosmetic rules, {@code #@#}
     * exceptions, procedural selectors the WebView cannot evaluate as plain
     * CSS, and selectors that could break out of the injected style element.
     */
    static String parseCosmeticSelector(String line) {
        if (line == null) return null;
        String s = line.trim();
        if (!s.startsWith("##")) return null;
        String selector = s.substring(2).trim();
        if (selector.isEmpty() || selector.length() > MAX_SELECTOR_LENGTH) return null;
        if (selector.startsWith("+")) return null; // ##+js(...) scriptlets.
        for (int i = 0; i < selector.length(); i++) {
            char c = selector.charAt(i);
            if (c == '{' || c == '}' || c == '<' || c == '>'
                    || c == '\n' || c == '\r') {
                return null;
            }
        }
        // Procedural pseudo-classes are not plain CSS; an unknown
        // pseudo-class would make the whole CSS rule invalid.
        String lower = selector.toLowerCase(Locale.ROOT);
        String[] procedural = {
                ":has-text", ":contains", ":matches-css", ":xpath", ":upward",
                ":remove", ":-abp-", ":watch-attr", ":min-text-length",
                ":style(", ":has(", ":others", ":if(", ":if-not("
        };
        for (String marker : procedural) {
            if (lower.contains(marker)) return null;
        }
        return selector;
    }

    /**
     * Validates a lower-case domain: dot-separated labels of letters, digits,
     * hyphens and underscores, no empty label, no label starting or ending
     * with a hyphen, no wildcards. With {@code requireAlphaTld} the last
     * label must be alphabetic (used for plain-domain fallback lines, so
     * version numbers and the like are not mistaken for domains); network
     * rules may also target IP addresses.
     */
    private static boolean isValidDomain(String domain, boolean requireAlphaTld) {
        if (domain == null || domain.isEmpty() || domain.length() > 253) return false;
        if (!domain.contains(".")) return false;
        String[] labels = domain.split("\\.", -1);
        for (String label : labels) {
            if (label.isEmpty() || label.length() > 63) return false;
            if (label.startsWith("-") || label.endsWith("-")) return false;
            for (int i = 0; i < label.length(); i++) {
                char c = label.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= '0' && c <= '9')
                        || c == '-' || c == '_';
                if (!ok) return false;
            }
        }
        String tld = labels[labels.length - 1];
        if (requireAlphaTld) {
            if (tld.length() < 2) return false;
            for (int i = 0; i < tld.length(); i++) {
                char c = tld.charAt(i);
                if (c < 'a' || c > 'z') return false;
            }
        }
        return true;
    }

    // --------------------------------------------------------------- matching

    /**
     * Extracts the host from a URL string by hand (scheme, userinfo, port,
     * path, query and fragment stripped), lower-cased, or null when the URL
     * has no usable host. No android.net.Uri, so this runs in JVM tests.
     */
    static String hostOf(String url) {
        if (url == null) return null;
        String s = url.trim();
        if (s.isEmpty()) return null;
        String authority;
        if (s.startsWith("//")) {
            authority = s.substring(2);
        } else {
            int schemeEnd = s.indexOf("://");
            if (schemeEnd <= 0) return null;
            // Validate the scheme so e.g. blob:https://... is not misread.
            for (int i = 0; i < schemeEnd; i++) {
                char c = s.charAt(i);
                boolean ok = (c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z')
                        || (i > 0 && ((c >= '0' && c <= '9')
                                || c == '+' || c == '-' || c == '.'));
                if (!ok) return null;
            }
            authority = s.substring(schemeEnd + 3);
        }
        int end = authority.length();
        for (char stop : new char[]{'/', '?', '#'}) {
            int at = authority.indexOf(stop);
            if (at >= 0 && at < end) end = at;
        }
        authority = authority.substring(0, end);
        int atSign = authority.lastIndexOf('@');
        if (atSign >= 0) authority = authority.substring(atSign + 1);
        String host;
        if (authority.startsWith("[")) {
            int close = authority.indexOf(']');
            if (close < 0) return null;
            host = authority.substring(1, close);
        } else {
            int colon = authority.indexOf(':');
            host = colon >= 0 ? authority.substring(0, colon) : authority;
        }
        host = host.toLowerCase(Locale.ROOT);
        while (host.endsWith(".")) host = host.substring(0, host.length() - 1);
        if (host.isEmpty() || host.contains(" ") || host.contains("%")) return null;
        return host;
    }

    /**
     * Approximation of "same site" without a public-suffix list: hosts are
     * same-site when equal or when one is a subdomain of the other. This
     * treats sibling subdomains (a.example.com vs b.example.com) and hosts
     * under multi-part suffixes (a.example.co.uk vs b.example.co.uk) as
     * third-party to each other, which only affects $third-party /
     * $~third-party rules, never plain rules.
     */
    private static boolean sameSite(String host, String pageHost) {
        return host.equals(pageHost)
                || host.endsWith("." + pageHost)
                || pageHost.endsWith("." + host);
    }

    /** True when host or any parent domain is in an applicable set. */
    private static boolean matchesApplicable(String host, Set<String> any,
                                             Set<String> thirdOnly,
                                             Set<String> firstOnly,
                                             Boolean thirdParty) {
        // Unknown page context: plain and $third-party rules apply,
        // $~third-party rules do not.
        boolean useThird = thirdParty == null || thirdParty;
        boolean useFirst = thirdParty != null && !thirdParty;
        String candidate = host;
        while (true) {
            if (any.contains(candidate)) return true;
            if (useThird && thirdOnly.contains(candidate)) return true;
            if (useFirst && firstOnly.contains(candidate)) return true;
            int dot = candidate.indexOf('.');
            if (dot < 0) return false;
            candidate = candidate.substring(dot + 1);
        }
    }

    // --------------------------------------------------------- snapshot/builder

    /** Immutable active rule set; swapped atomically as a whole. */
    private static final class Snapshot {
        final Set<String> blockAny;
        final Set<String> blockThird;
        final Set<String> blockFirst;
        final Set<String> exceptionAny;
        final Set<String> exceptionThird;
        final Set<String> exceptionFirst;
        final List<String> cosmeticSelectors;
        final String cosmeticJs;
        final int ruleCount;

        Snapshot(Builder builder) {
            // A plain rule for a domain makes the third/first-party-only
            // variants of the same kind redundant; drop them so ruleCount
            // does not double-count.
            builder.blockThird.removeAll(builder.blockAny);
            builder.blockFirst.removeAll(builder.blockAny);
            builder.exceptionThird.removeAll(builder.exceptionAny);
            builder.exceptionFirst.removeAll(builder.exceptionAny);
            this.blockAny = freeze(builder.blockAny);
            this.blockThird = freeze(builder.blockThird);
            this.blockFirst = freeze(builder.blockFirst);
            this.exceptionAny = freeze(builder.exceptionAny);
            this.exceptionThird = freeze(builder.exceptionThird);
            this.exceptionFirst = freeze(builder.exceptionFirst);
            this.cosmeticSelectors = Collections.unmodifiableList(
                    new ArrayList<>(builder.cosmetic));
            this.cosmeticJs = buildCosmeticJs(this.cosmeticSelectors);
            this.ruleCount = blockAny.size() + blockThird.size() + blockFirst.size()
                    + exceptionAny.size() + exceptionThird.size()
                    + exceptionFirst.size() + cosmeticSelectors.size();
        }

        private static Set<String> freeze(Set<String> set) {
            return Collections.unmodifiableSet(new HashSet<>(set));
        }
    }

    /** Mutable accumulator used while loading/downloading, then frozen. */
    private static final class Builder {
        final Set<String> blockAny = new HashSet<>();
        final Set<String> blockThird = new HashSet<>();
        final Set<String> blockFirst = new HashSet<>();
        final Set<String> exceptionAny = new HashSet<>();
        final Set<String> exceptionThird = new HashSet<>();
        final Set<String> exceptionFirst = new HashSet<>();
        final LinkedHashSet<String> cosmetic = new LinkedHashSet<>();

        void addRule(Rule rule) {
            Set<String> target;
            if (rule.exception) {
                target = rule.thirdParty == null ? exceptionAny
                        : rule.thirdParty ? exceptionThird : exceptionFirst;
            } else {
                target = rule.thirdParty == null ? blockAny
                        : rule.thirdParty ? blockThird : blockFirst;
            }
            target.add(rule.domain);
        }

        /**
         * Ingests one line from a filter list or the saved filter file:
         * network rules, generic cosmetic rules, and (for backward
         * compatibility with filter files written by older versions) plain
         * domain lines, treated as {@code ||domain^}. Comments, headers and
         * everything {@link #parseRule} rejects are skipped.
         */
        void addLine(String rawLine) {
            if (rawLine == null) return;
            String line = rawLine.trim();
            if (line.isEmpty() || line.startsWith("!") || line.startsWith("[")) return;
            if (line.startsWith("##")) {
                String selector = parseCosmeticSelector(line);
                if (selector != null && cosmetic.size() < MAX_COSMETIC_SELECTORS) {
                    cosmetic.add(selector);
                }
                return;
            }
            Rule rule = parseRule(line);
            if (rule != null) {
                addRule(rule);
                return;
            }
            String plain = line.toLowerCase(Locale.ROOT);
            if (isValidDomain(plain, true)) blockAny.add(plain);
        }

        void addBuiltIns() {
            for (String domain : BUILT_IN) blockAny.add(domain);
        }

        void addAll(Builder other) {
            blockAny.addAll(other.blockAny);
            blockThird.addAll(other.blockThird);
            blockFirst.addAll(other.blockFirst);
            exceptionAny.addAll(other.exceptionAny);
            exceptionThird.addAll(other.exceptionThird);
            exceptionFirst.addAll(other.exceptionFirst);
            for (String selector : other.cosmetic) {
                if (cosmetic.size() >= MAX_COSMETIC_SELECTORS) break;
                cosmetic.add(selector);
            }
        }

        int networkRuleCount() {
            return blockAny.size() + blockThird.size() + blockFirst.size()
                    + exceptionAny.size() + exceptionThird.size()
                    + exceptionFirst.size();
        }

        boolean isEmpty() {
            return networkRuleCount() == 0 && cosmetic.isEmpty();
        }

        Snapshot build() {
            return new Snapshot(this);
        }
    }

    private static Snapshot buildBuiltinSnapshot() {
        Builder builder = new Builder();
        builder.addBuiltIns();
        return builder.build();
    }

    private static void readLines(BufferedReader reader, Builder builder)
            throws IOException {
        String line;
        int lines = 0;
        while ((line = reader.readLine()) != null) {
            if (++lines > MAX_LIST_LINES) break;
            builder.addLine(line);
        }
    }

    // ------------------------------------------------------------ cosmetic JS

    private static String buildCosmeticJs(List<String> selectors) {
        if (selectors.isEmpty()) return COSMETIC_JS;
        StringBuilder js = new StringBuilder();
        js.append("(function(){")
                .append("var old=document.querySelectorAll('[data-nero-cosmetic]');")
                .append("for(var i=0;i<old.length;i++)old[i].remove();")
                .append("var byId=document.getElementById('nero-cosmetic');")
                .append("if(byId)byId.remove();")
                .append("var head=document.head||document.documentElement;")
                .append("function add(css){var s=document.createElement('style');")
                .append("s.setAttribute('data-nero-cosmetic','1');")
                .append("s.textContent=css;head.appendChild(s);}");
        js.append("add('").append(escapeJsString(BUILTIN_COSMETIC_CSS)).append("');");
        for (int start = 0; start < selectors.size(); start += COSMETIC_CHUNK) {
            StringBuilder css = new StringBuilder();
            int end = Math.min(start + COSMETIC_CHUNK, selectors.size());
            for (int i = start; i < end; i++) {
                // One CSS rule per selector: an unsupported selector
                // invalidates only its own rule, not the whole batch.
                css.append(selectors.get(i)).append("{display:none !important;}");
            }
            js.append("add('").append(escapeJsString(css.toString())).append("');");
        }
        js.append("})()");
        return js.toString();
    }

    /** Escapes text for embedding in a single-quoted JS string literal. */
    private static String escapeJsString(String text) {
        StringBuilder out = new StringBuilder(text.length() + 16);
        for (int i = 0; i < text.length(); i++) {
            char c = text.charAt(i);
            switch (c) {
                case '\\':
                    out.append("\\\\");
                    break;
                case '\'':
                    out.append("\\'");
                    break;
                case '\n':
                    out.append("\\n");
                    break;
                case '\r':
                    out.append("\\r");
                    break;
                default:
                    out.append(c);
                    break;
            }
        }
        return out.toString();
    }

    // ---------------------------------------------------------------- update

    private static final class UpdateResult {
        final boolean success;
        final int rules;
        final String error;

        UpdateResult(boolean success, int rules, String error) {
            this.success = success;
            this.rules = rules;
            this.error = error;
        }
    }

    /**
     * Downloads both lists, and only when both succeed saves the merged
     * rules atomically and swaps the snapshot. Serialised so a manual update
     * and a scheduled update cannot interleave.
     */
    private static UpdateResult downloadAndInstall(Context app) {
        synchronized (UPDATE_LOCK) {
            Builder downloaded = new Builder();
            try {
                for (String url : LIST_URLS) {
                    downloadInto(url, downloaded);
                }
                if (downloaded.networkRuleCount() < MIN_DOWNLOADED_RULES) {
                    return new UpdateResult(false, 0,
                            "Downloaded lists contained too few rules");
                }
                saveFilterFile(app, downloaded);
                Builder merged = new Builder();
                merged.addBuiltIns();
                merged.addAll(downloaded);
                synchronized (SNAPSHOT_LOCK) {
                    snapshot = merged.build();
                    updateCompleted = true;
                }
                int total = downloaded.networkRuleCount() + downloaded.cosmetic.size();
                return new UpdateResult(true, total, null);
            } catch (Exception e) {
                String message = e.getMessage();
                if (message == null || message.isEmpty()) {
                    message = e.getClass().getSimpleName();
                }
                return new UpdateResult(false, 0, message);
            }
        }
    }

    private static void downloadInto(String url, Builder builder) throws IOException {
        HttpURLConnection connection =
                (HttpURLConnection) new URL(url).openConnection();
        try {
            connection.setConnectTimeout(20000);
            connection.setReadTimeout(60000);
            connection.setRequestProperty("User-Agent", "NERO Browser");
            int status = connection.getResponseCode();
            if (status != HttpURLConnection.HTTP_OK) {
                throw new IOException("HTTP " + status + " from " + url);
            }
            try (InputStream in = connection.getInputStream();
                 BufferedReader reader = new BufferedReader(
                         new InputStreamReader(in, StandardCharsets.UTF_8))) {
                readLines(reader, builder);
            }
        } finally {
            connection.disconnect();
        }
    }

    /**
     * Writes the downloaded rules (built-ins are not persisted, so removing
     * a built-in in an app update cannot be undone by an old filter file) in
     * normalised, re-parseable form: {@code ||domain^},
     * {@code ||domain^$third-party}, {@code @@||domain^}, {@code ##selector}.
     * Written to a temp file in the same directory and renamed over the old
     * file, so a crash mid-write never leaves a truncated filter file.
     */
    private static void saveFilterFile(Context app, Builder downloaded)
            throws IOException {
        File dir = app.getFilesDir();
        File tmp = new File(dir, FILTER_TMP_FILE);
        File target = new File(dir, FILTER_FILE);
        try {
            try (FileOutputStream stream = new FileOutputStream(tmp);
                 BufferedWriter writer = new BufferedWriter(
                         new OutputStreamWriter(stream, StandardCharsets.UTF_8))) {
                writeRules(writer, downloaded.blockAny, "||", "^");
                writeRules(writer, downloaded.blockThird, "||", "^$third-party");
                writeRules(writer, downloaded.blockFirst, "||", "^$~third-party");
                writeRules(writer, downloaded.exceptionAny, "@@||", "^");
                writeRules(writer, downloaded.exceptionThird, "@@||", "^$third-party");
                writeRules(writer, downloaded.exceptionFirst, "@@||", "^$~third-party");
                for (String selector : downloaded.cosmetic) {
                    writer.write("##");
                    writer.write(selector);
                    writer.write('\n');
                }
                writer.flush();
                stream.getFD().sync();
            }
            if (!tmp.renameTo(target)) {
                // renameTo replaces the target on Android/Linux; this is a
                // fallback for filesystems where it refuses to.
                if (target.exists() && !target.delete()) {
                    throw new IOException("Could not replace filter file");
                }
                if (!tmp.renameTo(target)) {
                    throw new IOException("Could not replace filter file");
                }
            }
        } finally {
            if (tmp.exists()) {
                // Best effort cleanup of a leftover temp file.
                boolean ignored = tmp.delete();
            }
        }
    }

    private static void writeRules(BufferedWriter writer, Set<String> domains,
                                   String prefix, String suffix) throws IOException {
        List<String> sorted = new ArrayList<>(domains);
        Collections.sort(sorted);
        for (String domain : sorted) {
            writer.write(prefix);
            writer.write(domain);
            writer.write(suffix);
            writer.write('\n');
        }
    }

    private static void postCallback(UpdateCallback callback, boolean success,
                                     int rules, String error) {
        if (callback == null) return;
        // Existing Settings code already hops to the UI thread itself, but
        // posting here keeps every caller safe.
        new Handler(Looper.getMainLooper()).post(
                () -> callback.onResult(success, rules, error));
    }

    // ------------------------------------------------------------------ tests

    /**
     * Test hook: replaces the active snapshot with exactly the given lines
     * (parsed the same way as filter-file lines, but WITHOUT the built-in
     * list) so unit tests are deterministic. Package-private; production
     * code must not call this.
     */
    static void loadRulesForTest(String... lines) {
        Builder builder = new Builder();
        for (String line : lines) builder.addLine(line);
        synchronized (SNAPSHOT_LOCK) {
            snapshot = builder.build();
            updateCompleted = true;
        }
    }

    /** Test hook: restores the built-in-only snapshot. */
    static void resetForTest() {
        synchronized (SNAPSHOT_LOCK) {
            snapshot = buildBuiltinSnapshot();
            updateCompleted = true;
        }
    }
}
