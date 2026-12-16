package com.nero.browser;

import android.content.Context;
import android.net.Uri;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.InputStreamReader;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.util.HashSet;
import java.util.Set;

/**
 * Domain-based ad blocking. A request is blocked when its host, or any parent
 * domain of its host, is in the block set. The set starts with a built-in
 * starter list and grows when the user updates the filter list (EasyList).
 */
public final class AdBlock {

    private static final String FILTER_FILE = "filters.txt";
    private static final String EASYLIST_URL = "https://easylist.to/easylist/easylist.txt";

    private static final String[] BUILT_IN = {
            "doubleclick.net", "googlesyndication.com", "googleadservices.com",
            "google-analytics.com", "googletagmanager.com", "googletagservices.com",
            "adservice.google.com", "pagead2.googlesyndication.com",
            "amazon-adsystem.com", "adsystem.amazon.com", "aax.amazon-adsystem.com",
            "connect.facebook.net", "an.facebook.com",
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
            "chartbeat.com", "parsely.com", "hotjar.com", "fullstory.com",
            "mixpanel.com", "segment.com", "segment.io", "amplitude.com",
            "branch.io", "appsflyer.com", "adjust.com", "kochava.com",
            "onesignal.com", "pushwoosh.com", "onesignal.org",
            "smartadserver.com", "rubiconproject.com", "pubmatic.com",
            "openx.net", "casalemedia.com", "indexww.com", "lijit.com",
            "sovrn.com", "media.net", "contextweb.com", "yieldmo.com",
            "sharethrough.com", "teads.tv", "spotxchange.com", "spotx.tv",
            "tidaltv.com", "springserve.com", "loopme.com", "vungle.com",
            "unityads.unity3d.com", "applovin.com", "inmobi.com", "mopub.com",
            "chartboost.com", "adcolony.com", "ironsrc.com", "tapjoy.com",
            "fbsbx.com", "ads.yahoo.com", "analytics.yahoo.com",
            "gemini.yahoo.com", "adtechus.com", "serving-sys.com",
            "2mdn.net", "adform.net", "adition.com", "adscale.de",
            "bidswitch.net", "bluekai.com", "demdex.net", "everesttech.net",
            "exelator.com", "krxd.net", "rlcdn.com", "tapad.com",
            "turn.com", "tribalfusion.com", "zedo.com", "undertone.com",
            "yieldmanager.com", "adify.com", "burstnet.com", "casale.com",
            "fastclick.net", "interclick.com", "kontera.com", "linksynergy.com",
            "mathtag.com", "mediaplex.com", "pointroll.com", "qksz.net",
            "specificmedia.com", "valueclick.com", "vibrantmedia.com",
            "webtrends.com", "xiti.com", "yandex.ru", "mc.yandex.ru",
            "top.mail.ru", "ads.adfox.ru", "adfox.ru", "begun.ru",
            "cackle.me", "disqusads.com", "livefyre.com", "gigya.com",
            "addthis.com", "sharethis.com", "sumo.com", "sumome.com",
            "notifyvisitors.com", "pushengage.com", "subscribers.com",
            "fomo.com", "proof.io", "wisepops.com", "privy.com",
            "justuno.com", "optinmonster.com", "hellobar.com",
            "cookiebot.com", "onetrust.com", "trustarc.com", "quantcast.com",
            "comscore.com", "nielsen.com", "imrworldwide.com",
            "sentry.io", "bugsnag.com", "loggly.com", "newrelic.com",
            "nr-data.net", "datadoghq.com", "splunkcloud.com"
    };

    private static final Set<String> BLOCKED = new HashSet<>();
    private static boolean loaded = false;

    private AdBlock() {
    }

    public static synchronized void init(Context context) {
        if (loaded) return;
        loaded = true;
        for (String domain : BUILT_IN) BLOCKED.add(domain);
        File file = new File(context.getFilesDir(), FILTER_FILE);
        if (!file.exists()) return;
        try (BufferedReader reader = new BufferedReader(new InputStreamReader(
                new FileInputStream(file), StandardCharsets.UTF_8))) {
            String line;
            while ((line = reader.readLine()) != null) {
                line = line.trim();
                if (!line.isEmpty()) BLOCKED.add(line);
            }
        } catch (Exception ignored) {
        }
    }

    public static synchronized int ruleCount() {
        return BLOCKED.size();
    }

    public static boolean isBlocked(String url) {
        if (url == null) return false;
        String host;
        try {
            host = Uri.parse(url).getHost();
        } catch (Exception e) {
            return false;
        }
        if (host == null) return false;
        host = host.toLowerCase();
        synchronized (AdBlock.class) {
            String candidate = host;
            while (candidate.contains(".")) {
                if (BLOCKED.contains(candidate)) return true;
                int dot = candidate.indexOf('.');
                candidate = candidate.substring(dot + 1);
            }
        }
        return false;
    }

    public interface UpdateCallback {
        void onResult(boolean success, int rules, String error);
    }

    /**
     * Downloads EasyList on a background thread, keeps the plain
     * ||domain^ rules, saves them to filters.txt and activates them.
     */
    public static void updateFilterList(Context context, UpdateCallback callback) {
        final Context app = context.getApplicationContext();
        new Thread(() -> {
            HttpURLConnection connection = null;
            try {
                connection = (HttpURLConnection) new URL(EASYLIST_URL).openConnection();
                connection.setConnectTimeout(20000);
                connection.setReadTimeout(60000);
                connection.setRequestProperty("User-Agent", "NERO Browser");
                Set<String> domains = new HashSet<>();
                try (InputStream in = connection.getInputStream();
                     BufferedReader reader = new BufferedReader(
                             new InputStreamReader(in, StandardCharsets.UTF_8))) {
                    String line;
                    while ((line = reader.readLine()) != null) {
                        String domain = parseRule(line.trim());
                        if (domain != null) domains.add(domain);
                    }
                }
                if (domains.isEmpty()) {
                    callback.onResult(false, 0, "No rules found in the downloaded list");
                    return;
                }
                File file = new File(app.getFilesDir(), FILTER_FILE);
                try (FileOutputStream out = new FileOutputStream(file)) {
                    for (String domain : domains) {
                        out.write((domain + "\n").getBytes(StandardCharsets.UTF_8));
                    }
                }
                synchronized (AdBlock.class) {
                    for (String domain : BUILT_IN) BLOCKED.add(domain);
                    BLOCKED.addAll(domains);
                    loaded = true;
                }
                callback.onResult(true, domains.size(), null);
            } catch (Exception e) {
                callback.onResult(false, 0, e.getMessage());
            } finally {
                if (connection != null) connection.disconnect();
            }
        }).start();
    }

    /** Parses a "||domain^" style rule; returns null for anything else. */
    private static String parseRule(String line) {
        if (!line.startsWith("||")) return null;
        String rest = line.substring(2);
        int end = rest.length();
        for (char stop : new char[]{'^', '/', '$', ':', '*'}) {
            int at = rest.indexOf(stop);
            if (at >= 0 && at < end) end = at;
        }
        String domain = rest.substring(0, end).trim().toLowerCase();
        if (domain.isEmpty() || !domain.contains(".") || domain.contains(" ")
                || domain.contains("*") || domain.startsWith(".") || domain.endsWith(".")) {
            return null;
        }
        return domain;
    }

    /** CSS injected after page load to hide common ad containers. */
    public static final String COSMETIC_JS =
            "(function(){var s=document.createElement('style');s.id='nero-cosmetic';"
                    + "s.textContent='"
                    + ".adsbygoogle,ins.adsbygoogle,[id^=\"google_ads\"],[id^=\"div-gpt-ad\"],"
                    + "[class*=\"ad-banner\"],[class*=\"ads-banner\"],[id*=\"ad-banner\"],"
                    + ".ad-container,.ads-container,.advertisement,.ad-slot,.ad-wrapper,"
                    + "[data-ad-slot],[data-ad-client],.taboola,.outbrain,.mgid,"
                    + "iframe[src*=\"doubleclick\"],iframe[src*=\"googlesyndication\"]"
                    + "{display:none !important;}';"
                    + "var old=document.getElementById('nero-cosmetic');if(old)old.remove();"
                    + "(document.head||document.documentElement).appendChild(s);})()";
}
