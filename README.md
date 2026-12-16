<p align="center">
  <img src="assets/logo.png" alt="NERO Browser" width="520">
</p>

# NERO Browser

A tiny, fast Android browser in the spirit of Via Browser: the phone's own
Android System WebView does the rendering, so the APK stays a few MB and RAM
use stays low. Black wordmark on white; the O is a globe. English UI, clean
line icons, no news feed, no account, no tracking, no analytics.

Package: `com.nero.browser` · minSdk 26 · targetSdk 34 · Pure Java, no
AndroidX. The only dependency is ZXing core for QR decoding.

## Features

- Tabs: new, close, switch, tab list, restore closed tab, swipe the bottom
  bar left/right to switch tabs, no tab limit. Inactive tabs hibernate
  (state saved, WebView destroyed) so they use no RAM.
- Bottom bar: Back, Forward, Home, tab count, menu. Top address/search bar
  with lock icon, reload/stop and progress.
- Home page: NERO logo, central search box with QR button, editable shortcut
  grid, Bookmarks / History / Downloads shortcuts.
- Incognito tabs: no history, no cache, session cookies cleared on close.
- Bookmarks and history: add, list, edit, delete, search history.
- Clear browsing data: cache, cookies, history and site data, separately or
  all at once. Optional clear-on-exit.
- Desktop site toggle per tab; user agent presets (Mobile, Desktop, iPhone,
  custom).
- View source with in-page search and copy.
- QR code scanner (camera permission only when scanning).
- Resource sniffer: every image, video, audio, CSS, JS and other request on
  the page, with copy / open / download.
- Ad blocker: built-in domain blocklist, cosmetic hiding, and an
  "Update filter list" action that downloads EasyList and activates its
  domain rules.
- Find in page, night mode, search engine choice (Google, Bing, DuckDuckGo,
  Brave), save page as .mht, downloads through Android DownloadManager,
  share, copy link.
- Settings: search engine, homepage, user agent, ad blocker, desktop site
  default, JavaScript, load images, night mode, text size, third-party
  cookies, clear-on-exit.
- Opens http/https links from other apps, file uploads, popup windows as new
  tabs, SSL warning dialog, long-press link/image menu, geolocation and
  device permissions denied by default.

## Build

Builds run on GitHub Actions (`.github/workflows/build.yml`): JDK 17,
Gradle 8.7, `gradle assembleRelease`. Each run publishes a GitHub Release
tagged `v1.0.<run number>` with `NERO-Browser.apk` as a direct installable
asset.

To build by hand you need JDK 17, Gradle 8.7 and the Android SDK (platform
34), then run `gradle assembleRelease`.

## Signing key

The workflow signs the APK with a personal key. On the first run it
generates the key and commits it back to the repo as
`signing/nero.keystore.b64`, so every later build is signed with the same
key and installs over the previous version. This is a personal sideloading
key stored in the repo on purpose — it is **not** suitable for the Play
Store or for distributing the app to other people. If you fork this, delete
`signing/nero.keystore.b64` so your fork generates its own key.

## Honest limits

- No Google account sync: bookmarks, history and passwords do not sync with
  Chrome. That is Chrome-only.
- Ad blocking runs inside WebView, so it is weaker than uBlock Origin in a
  full browser. Some ads, especially YouTube ads, may still appear.
- Incognito uses the shared WebView cookie store: history is never recorded
  and session cookies are cleared when the incognito tab closes, but a site
  you are already logged into in a normal tab may still recognise you.
- Page rendering quality and speed depend on the phone's WebView version;
  keep Android System WebView updated.
- `blob:` and `data:` downloads are not supported.
