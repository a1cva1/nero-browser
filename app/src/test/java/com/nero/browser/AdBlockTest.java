package com.nero.browser;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import org.junit.After;
import org.junit.Test;

/**
 * JVM unit tests for rule parsing and request matching. No Android APIs:
 * AdBlock's parsing/matching path is pure Java by design.
 */
public class AdBlockTest {

    @After
    public void tearDown() {
        AdBlock.resetForTest();
    }

    // ------------------------------------------------------------- parseRule

    @Test
    public void plainRuleAccepted() {
        AdBlock.Rule rule = AdBlock.parseRule("||ads.example.com^");
        assertNotNull(rule);
        assertEquals("ads.example.com", rule.domain);
        assertFalse(rule.exception);
        assertNull(rule.thirdParty);
    }

    @Test
    public void pathRuleRejected() {
        assertNull(AdBlock.parseRule("||example.com/ads/banner.js"));
        assertNull(AdBlock.parseRule("||example.com^/ads/"));
        assertNull(AdBlock.parseRule("||example.com/ads$third-party"));
    }

    @Test
    public void otherOptionsRejected() {
        assertNull(AdBlock.parseRule("||example.com^$script"));
        assertNull(AdBlock.parseRule("||example.com^$image"));
        assertNull(AdBlock.parseRule("||example.com^$domain=news.example.org"));
        assertNull(AdBlock.parseRule("||example.com^$important"));
        assertNull(AdBlock.parseRule("||example.com^$third-party,script"));
        assertNull(AdBlock.parseRule("||example.com^$third-party,~third-party"));
    }

    @Test
    public void thirdPartyOptionsAccepted() {
        AdBlock.Rule third = AdBlock.parseRule("||tracker.example.net^$third-party");
        assertNotNull(third);
        assertEquals(Boolean.TRUE, third.thirdParty);

        AdBlock.Rule first = AdBlock.parseRule("||cdn.example.com^$~third-party");
        assertNotNull(first);
        assertEquals(Boolean.FALSE, first.thirdParty);

        AdBlock.Rule alias = AdBlock.parseRule("||tracker.example.net^$3p");
        assertNotNull(alias);
        assertEquals(Boolean.TRUE, alias.thirdParty);

        AdBlock.Rule aliasFirst = AdBlock.parseRule("||cdn.example.com^$~3p");
        assertNotNull(aliasFirst);
        assertEquals(Boolean.FALSE, aliasFirst.thirdParty);
    }

    @Test
    public void exceptionRuleParsed() {
        AdBlock.Rule rule = AdBlock.parseRule("@@||good.example.com^");
        assertNotNull(rule);
        assertEquals("good.example.com", rule.domain);
        assertTrue(rule.exception);
        assertNull(rule.thirdParty);

        AdBlock.Rule third = AdBlock.parseRule("@@||good.example.com^$third-party");
        assertNotNull(third);
        assertTrue(third.exception);
        assertEquals(Boolean.TRUE, third.thirdParty);
    }

    @Test
    public void nonDomainRulesRejected() {
        assertNull(AdBlock.parseRule("! comment"));
        assertNull(AdBlock.parseRule("[Adblock Plus 2.0]"));
        assertNull(AdBlock.parseRule("##.ad-banner"));
        assertNull(AdBlock.parseRule("example.com##.ad-banner"));
        assertNull(AdBlock.parseRule("|http://ads.example.com/"));
        assertNull(AdBlock.parseRule("/ads/banner[0-9]+/"));
        assertNull(AdBlock.parseRule("||*.example.com^"));
        assertNull(AdBlock.parseRule("||example.*^"));
        assertNull(AdBlock.parseRule("||localhost^"));
        assertNull(AdBlock.parseRule(""));
        assertNull(AdBlock.parseRule(null));
    }

    // -------------------------------------------------------------- matching

    @Test
    public void subdomainOfBlockedDomainIsBlocked() {
        AdBlock.loadRulesForTest("||ads.example.com^");
        assertTrue(AdBlock.isBlocked("https://ads.example.com/banner.js",
                "https://news.example.org/", false, false));
        assertTrue(AdBlock.isBlocked("https://deep.sub.ads.example.com/banner.js",
                "https://news.example.org/", false, false));
        // The parent of a blocked subdomain is not itself blocked, and
        // look-alike hosts do not match across a label boundary.
        assertFalse(AdBlock.isBlocked("https://example.com/",
                "https://news.example.org/", false, false));
        assertFalse(AdBlock.isBlocked("https://notads.example.com/",
                "https://news.example.org/", false, false));
        assertFalse(AdBlock.isBlocked("https://ads.example.com.evil.example.net/",
                "https://news.example.org/", false, false));
    }

    @Test
    public void mainFrameNeverBlocked() {
        AdBlock.loadRulesForTest("||ads.example.com^");
        assertFalse(AdBlock.isBlocked("https://ads.example.com/",
                "https://news.example.org/", true, false));
    }

    @Test
    public void allowlistedSiteNeverBlocked() {
        AdBlock.loadRulesForTest("||ads.example.com^");
        assertFalse(AdBlock.isBlocked("https://ads.example.com/banner.js",
                "https://news.example.org/", false, true));
    }

    @Test
    public void exceptionDomainNotBlocked() {
        AdBlock.loadRulesForTest(
                "||example.com^",
                "@@||good.example.com^");
        assertFalse(AdBlock.isBlocked("https://good.example.com/app.js",
                "https://news.example.org/", false, false));
        assertFalse(AdBlock.isBlocked("https://cdn.good.example.com/app.js",
                "https://news.example.org/", false, false));
        assertTrue(AdBlock.isBlocked("https://ads.example.com/banner.js",
                "https://news.example.org/", false, false));
    }

    @Test
    public void thirdPartyRuleBlocksCrossSiteOnly() {
        AdBlock.loadRulesForTest("||tracker.example.net^$third-party");
        assertTrue(AdBlock.isBlocked("https://tracker.example.net/pixel.gif",
                "https://news.example.org/article", false, false));
        assertFalse(AdBlock.isBlocked("https://tracker.example.net/pixel.gif",
                "https://tracker.example.net/dashboard", false, false));
        assertFalse(AdBlock.isBlocked("https://tracker.example.net/pixel.gif",
                "https://www.tracker.example.net/dashboard", false, false));
    }

    @Test
    public void firstPartyRuleBlocksSameSiteOnly() {
        AdBlock.loadRulesForTest("||cdn.example.com^$~third-party");
        // Page host is the parent domain of the request host: same-site
        // under the documented approximation (sibling subdomains such as
        // www.example.com vs cdn.example.com count as third-party).
        assertTrue(AdBlock.isBlocked("https://cdn.example.com/ad.js",
                "https://example.com/", false, false));
        assertFalse(AdBlock.isBlocked("https://cdn.example.com/ad.js",
                "https://news.example.org/", false, false));
    }

    @Test
    public void unrelatedDomainNotBlocked() {
        AdBlock.loadRulesForTest("||ads.example.com^");
        assertFalse(AdBlock.isBlocked("https://images.example.org/photo.jpg",
                "https://news.example.org/", false, false));
        assertFalse(AdBlock.isBlocked("not a url",
                "https://news.example.org/", false, false));
        assertFalse(AdBlock.isBlocked(null, null, false, false));
    }

    @Test
    public void legacyIsBlockedAppliesPlainAndThirdPartyRules() {
        AdBlock.loadRulesForTest(
                "||ads.example.com^",
                "||tracker.example.net^$third-party",
                "||cdn.example.org^$~third-party");
        assertTrue(AdBlock.isBlocked("https://ads.example.com/banner.js"));
        // Unknown page context: $third-party applies, $~third-party does not.
        assertTrue(AdBlock.isBlocked("https://tracker.example.net/pixel.gif"));
        assertFalse(AdBlock.isBlocked("https://cdn.example.org/ad.js"));
    }

    @Test
    public void plainDomainLineFromOldFilterFileAccepted() {
        AdBlock.loadRulesForTest("ads.example.com");
        assertTrue(AdBlock.isBlocked("https://sub.ads.example.com/banner.js",
                "https://news.example.org/", false, false));
    }

    @Test
    public void hostExtractionHandlesUserinfoPortAndCase() {
        AdBlock.loadRulesForTest("||ads.example.com^");
        assertTrue(AdBlock.isBlocked(
                "https://user:pass@ADS.Example.COM:8443/banner.js?x=1",
                "https://news.example.org/", false, false));
        assertEquals("ads.example.com",
                AdBlock.hostOf("https://ads.example.com./banner.js"));
        assertNull(AdBlock.hostOf("about:blank"));
        assertNull(AdBlock.hostOf("data:text/html,hello"));
    }

    // -------------------------------------------------------------- cosmetic

    @Test
    public void cosmeticSelectorsParsedAndEscaped() {
        assertEquals(".promo-banner",
                AdBlock.parseCosmeticSelector("##.promo-banner"));
        assertNull(AdBlock.parseCosmeticSelector("example.com##.promo-banner"));
        assertNull(AdBlock.parseCosmeticSelector("#@#.promo-banner"));
        assertNull(AdBlock.parseCosmeticSelector("##.bad{color:red}"));
        assertNull(AdBlock.parseCosmeticSelector("##div:has-text(Ad)"));
        assertNull(AdBlock.parseCosmeticSelector("##+js(noeval)"));
        assertNull(AdBlock.parseCosmeticSelector("##"));

        AdBlock.loadRulesForTest(
                "##.promo-banner",
                "##[data-ad='slot']",
                "example.com##.domain-specific",
                "#@#.excepted");
        String js = AdBlock.cosmeticJs();
        assertTrue(js.contains(".promo-banner{display:none !important;}"));
        // Single quotes inside selectors are escaped for the JS string.
        assertTrue(js.contains("[data-ad=\\'slot\\']"));
        assertFalse(js.contains("domain-specific"));
        assertFalse(js.contains("excepted"));
        // Built-in cosmetic hiding is always included.
        assertTrue(js.contains(".adsbygoogle"));
    }

    @Test
    public void builtInsActiveAfterReset() {
        AdBlock.resetForTest();
        assertTrue(AdBlock.ruleCount() > 0);
        assertTrue(AdBlock.isBlocked("https://pagead2.googlesyndication.com/ads.js"));
        assertEquals(AdBlock.COSMETIC_JS, AdBlock.cosmeticJs());
    }
}
