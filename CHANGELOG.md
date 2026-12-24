# Changelog

What changed in each version of JTV.

- **2.0 betas:** see [.github/BETA_NOTES.md](.github/BETA_NOTES.md) (newest first) and the [Releases page](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases).
- **1.x:** below.

## v2.0-beta

The **"Everyday"** redesign for TV, phone and tablet:
- New home, guide, player strap, channel browser, options panel and search.
- YouTube-style phone and tablet player, with a mini player.
- Light and near-black dark themes, and 12-hour time.
- One clean Language menu, with plain-word picture quality.
- Show details: type, genre, rating, cast and director.
- A Recent category.
- Wi-Fi favourites sync with "Play on TV", plus favourites backup.

## v1.5.8
- **Hold OK now keeps the menu open** (reported in issue #1). On remotes without a mouse, releasing a
  held OK used to count as a click: the channel opened at once and the menu disappeared, so you
  couldn't pick **Add to Favorites** or **Move**. Now the menu stays open until you press OK on the
  option you want.
- **Back up and restore favourites.** In **Settings → Favourites**, save your favourites to
  `Downloads/JTV-favourites-backup.json` and restore them after reinstalling. Restore adds to your
  current favourites and never deletes any. On boxes without a file picker, open the backup file
  with JTV from a file manager.

## v1.5.7
- **Stays signed in even if Jio drops the session.** If Jio ever rejects the saved login, JTV now
  rebuilds the session from your existing sign-in (the same token exchange the JioTV apps use)
  instead of asking for a new OTP. Works for phone sign-in (after signing in once on v1.5.7) and the
  JTV server.
- **No more refresh spam from an error screen.** While the player shows an error, it stops
  re-requesting the stream every minute.
- **Server: full TV guide for IPTV players.** `/epg.xml` (and the new `/epg.xml.gz`) now include the
  programme schedule (yesterday–tomorrow) for every channel, built in the background from Jio's own
  guide. Before, TiviMate/Kodi showed an empty guide.
- **Server: safer stream proxy.** It only fetches from Jio's own servers, so your Jio tokens can never be
  sent anywhere else.
- **Server: crash-safe settings.** `config.json` is written atomically with a `.bak` copy, so a power cut
  can't wipe the admin password.

## v1.5.6
- **Streams no longer stop after a while** (issue #3). Jio's login has a 12-hour access token and a
  refresh token that breaks if it's used several times at once. JTV used to refresh only *after* the
  token had expired, and also on every channel Jio refuses (each Zee channel press), sometimes in
  parallel. That eventually made Jio reject the refresh token, and only a new sign-in helped.
  Now the app and the server:
  - refresh **before** the token expires (and in the background while the TV is idle),
  - allow **only one refresh at a time**,
  - never refresh because of a refused channel,
  - and, if Jio does end the session, say so clearly ("sign in again") instead of retrying forever.

## v1.5.5
- **More Zee channels play again.** Zee Bangla, Zee Tamil, Zee Yuva, Zee Cinemalu, Zee Sarthak,
  Zee Classic and Zee Bangla Sonar were failing because Jio sends a broken DASH link for them. JTV now
  checks it and switches to the working HLS stream, and sends the correct headers for its decryption key.
- **Clear message when Jio doesn't carry a channel.** Most other Zee Entertainment channels (Zee TV,
  Zee Cinema, &Pictures, Zee Talkies…) have been removed from JioTV by Jio itself: every Jio endpoint
  refuses them or returns an empty stream. Instead of retrying 5 times and then wrongly saying
  "login expired", the player now tells you straight away that the channel isn't available from Jio.

## v1.5.4
- **Reorder your favorites.** In ★ Favorites, hold OK on a channel and pick **Move**, then place it with
  the arrow keys (▲▼ jump a whole row). Press OK to save or BACK to cancel. The menu also has
  **Move to top**, **Move to bottom** and **Remove from Favorites**.
- **Group favorites by category.** One press lines your favorites up by category, e.g. all News, then
  all Movies, then Music. Categories keep the order they first appear in, so move one News channel to
  the top first to put News first.
- **Favorites everywhere.** Hold OK on any channel to add it to favorites without opening it. The
  sidebar shows how many you have, and the player's category list (press ← twice) now starts with ★ Favorites,
  so CH+/CH− follow your own order.
- Mouse, air-mouse and touch taps now always act on the item you tapped.

## v1.5.3
- **Self-Healing Token Refresh**: Fixed a nested control-flow bug in `refreshToken` ensuring non-2xx failures correctly propagate and auto-recovery reliably re-authenticates.
- **7-Day Catch-Up Horizon & VOD Replay**: Expanded EPG program parsing with show IDs (`srno`, `showId`, `showtime`, and `isCatchupAvailable`) and added `stream_type=Catchup` VOD playback support.
- **Upstream Upgrades**: Modernized API version code to `422` (JioTV v7.1.8), OkHttp headers to `4.12.0`, and stream user-agents to `plaYtv/7.1.8`.
- **Companion Server Negative Caching**: Added 60s cooldown cache for 404/403 dead channels to protect against upstream IP rate limiting.
- **IPTV Catch-Up & DRM Filtering**: Enhanced M3U playlists with `?drm=hide` and `?catchup=1` support for TiviMate, Kodi, and OTT Navigator.

## v1.5.2
- **No more reload a second into every channel.** The saved quality preference loaded *after* playback
  had already started and (needlessly) re-fetched the stream and re-prepared the player. Quality never
  affected the stream URL in the first place — it now applies to track selection only, so each channel
  loads exactly once.
- **Smoother picture on TV boxes.** Resolution switches are no longer allowed when they'd force the
  secure hardware decoder to tear down and re-initialise (which these MediaTek/Amlogic chips can't do
  seamlessly), and live-edge speed correction is now gentle and infrequent instead of nudging playback
  speed every second.
- Reverted two experimental playback options from v1.5.1 (Media3 dynamic scheduling, Widevine
  multi-session) — unproven, and not worth the risk to a steady picture.

## v1.5.1
- **Video quality now actually follows your setting.** Picking **High (1080p)** used to be a *ceiling*
  only, so playback still began on Jio's lowest rendition (as low as 320×180) and slowly crept up. The
  chosen quality is now a **floor as well as a ceiling**, and the player starts on the top rendition
  immediately instead of ramping. *(Verified on-device: 1080p @2.3 Mbps selected from the first segment.)*
- **Faster channel zaps on DRM channels** — playback no longer blocks on the Widevine license round-trip
  before rendering.
- **Lighter playback loop** on weak TV CPUs (Media3 1.11 dynamic scheduling).
- Toolchain/library currency: Kotlin 2.4.0 · Gradle 9.6.1 · AGP 9.2.1 · Compose 2026.06.01 ·
  Navigation3 1.1.4 · DataStore 1.2.1 · Coroutines 1.11.0 · core-ktx 1.19.0.

## v1.5.0
- **Platform modernization** — updated the build toolchain and core libraries: AGP 9.2 · Gradle 9.4.1 ·
  Kotlin 2.3.21 · Jetpack Compose 2026.06 · **AndroidX Media3 1.11** · Lifecycle 2.11 · Coil 2.7
  (`compileSdk 37`; `minSdk`/`targetSdk` unchanged).
- **Baseline Profile groundwork** — added a `:baselineprofile` module + ProfileInstaller so a
  generated launch→browse→play profile can be embedded for faster cold start on low-end TV boxes.
- **Tests** — added unit tests for stream-token extraction/expiry and EPG timestamp parsing.
- **Cleanup** — removed unused settings keys and a stale dependency entry.

## v1.4.0
- **Companion server** (self-hostable, Docker): log in once and share it across every TV, a full
  **browser web player** (channel grid, TV guide, catch-up, favourites, language filter), and an
  **M3U playlist generator** for external IPTV players (VLC/TiviMate/OTT Navigator) with EPG + catch-up.
- Non-DRM channels now **play in the browser over plain HTTP** (hls.js + server-side AES-key handling);
  DRM channels play over the server's HTTPS URL.
- **App:** fixed token auto-refresh (captures the refresh token at login and calls the refresh endpoint
  correctly), so the app recovers stale sessions on its own.

## v1.3.2
- Reworked **Voice Boost** into a 5-level dialogue enhancer (center-channel processing) with **bass preserved** and a presence boost for clarity — no more thin/hollow sound. The old "Reduce Background" toggle is merged in.

## v1.3
- In-player **audio controls** (Voice Boost, Auto Volume), a **real audio-track/language selector**, the current channel is kept when opening Settings, and the player side panel now scrolls.

## v1.2
- **DRM channels no longer cut out every ~2 minutes** (transparent stream-token refresh), fixed release-build crashes, off-by-default tunneling, smoother buffering, instant cached startup, app-icon fix, and `targetSdk 36`.
