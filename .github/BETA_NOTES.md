# JTV 3.0 beta 2

## 🎉 Happy New Year 2027!
JTV starts the year with a new look and OTT. Thank you for every test, report and idea that got it here.

> **This is a beta.** It is new and can have bugs. Install `JTV-v3.0-beta.2.apk` over your current version: your login, favourites and playlists are kept. Going back to 2.0 means uninstalling JTV first, so save your favourites before that (**Settings → Back up settings and favourites**). Prefer to wait? Stay on [the latest stable version](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases/latest).

## New in beta 2
- **A simple home, if you prefer one (#82).** On a TV, **Settings → General → Home style → Simple list**: no big picture, one channel per line with a large number, name and what is on. It works in Simple mode too. Pictures stays the usual look.
- **A slim, see-through channel list (#82).** On a TV, **Left** while watching now opens one narrow list at the side, and you can see the show behind it. Press **Left** again for the categories.
- **A smaller picture strip (#82).** Prefer the pictures along the bottom? Choose them in **Settings → Watching → Channel list style**. They now take up much less of the picture.
- **Fixed:** the "This channel didn't load" message covered part of the Options menu.
- **Fixed:** Settings → Channels → **Channel view** did nothing on large tablets and on phones held sideways. List and Grid now work there too.

## New in 3.0
- **A new look.** A plain black page, or a light one, where the show's own picture leads. Live TV, Guide, Search, Settings and the player now share one design on TV, phone and tablet.
- **OTT in JTV (#44).** Watch the OTT services in your Jio plan that play through JioTV, with search and Continue watching. Turn it on in **Settings → OTT**. Services that only open in their own app can't play here. Thanks to kartikpro9599-hash for building the first version.
- **OTT search finds far more (#121).** Search → **OTT** now also asks Jio's own search, so films and shows JTV has not listed yet turn up too, with suggestions while you type. Press Search on the keyboard to get all results. Thanks to kartikpro9599-hash for building it.
- **Free videos.** The OTT page also has free videos from Jio, sorted by language.
- **A different Jio number for OTT (#108).** **Settings → OTT → OTT logins** adds more Jio numbers, and you can pick one for each service. Live TV stays on your main number.
- **Playlists have their own page.** **Settings → Playlists**, then pick one:
  - **Programme guide:** add your own guide links (XMLTV, one or more) and see how many channels they match.
  - **Guide time:** move the guide earlier or later when shows are listed at the wrong time.
  - **Groups:** hide the ones you don't watch.
  - **Reload by itself:** a different time for each playlist, or never.
  - If a playlist doesn't load, the page says why. For an Xtream login it also shows until when it is valid and how many connections are in use.
- **Playlists stay separate.** When you choose one of your playlists, All channels, Favourites, Recent, the player's list and the guide show only that playlist. Jio channels stay under JioTV.
- **Simple mode: one list of favourites (#120).** In Simple mode, Favourites again shows your favourites from JioTV and every playlist together.
- **Guides inside playlists are found more often.** If your playlist names its guide, what's on now appears on Live TV by itself.
- **Voice search inside JTV.** Press **Speak** and your words appear in the search field. Android asks for the microphone the first time.
- **Settings are easier to find.** They are grouped by what you want to do, each with an icon.
- **New dashboard for the JTV server.** The full server's web page has the same new look, an OTT page, and OTT logins for more Jio numbers. For now you have to build it from the `v3` branch: the ready-made Docker image does not have it yet. The Lite server is unchanged.

It also has everything in 2.0 beta 46, and more:
- **Choose Stable or Beta.** **Settings → About → Stable or beta.** On a 3.0 beta it starts on Beta, so you get the next betas. Choose Stable to stay on this one until a newer stable version is out.
- **9XM and the other 9X channels buffer less (#84).** Jio sends these from a slower place. JTV now keeps more video ready for them, so they play about 36 seconds behind live, and it reconnects sooner if the video runs out. **Not solved yet:** some people still see 9XM pause. Medium quality helps until we find the rest.
- **Picture size per channel (#82).** Change it while watching (Options → **Picture size**) and it is kept for that channel only. Settings → **Picture size** is the usual size for all other channels.
- **Channels start again when the internet is back.** If the internet drops while you watch, JTV says so and plays on by itself once it returns.
- **Playlist channels come back (#97).** When a playlist's server cuts the stream, JTV keeps trying for about 90 seconds with the last picture on screen. It also never opens a second stream with your playlist login, which some providers don't allow.
- **Black channels in your own playlists play.** Some Jio links in playlists, such as History TV18 HD, Nat Geo and Star Movies, stayed black because JTV sent extra details that Jio's server refuses. It no longer sends them.
- **Playlist channels open faster.** While you rest on a channel, JTV gets it ready, as it does for Jio channels. Links that carry a login are never opened early.
- **More kinds of playlist links play.** SmoothStreaming (`.ism`) and RTSP links now work. If a link turns out to be a different format than its name says, JTV opens it again the right way.
- **No more endless loading (playlists).** A channel whose link is dead now says so after a few seconds. Links without a file ending (.m3u8, .ts) are opened once instead of twice, which logins for one viewer refused.
- **No more silent black screens (playlists).** Radio stations, locked channels and pictures your device can't show now say so on screen.
- **More locked channels play (playlists).** Some streams don't say which key they need. If your playlist gives the key, they now play.
- **Replays play in the language you chose.** Playlist channels that freeze also recover sooner, after about 6 seconds instead of 24.
- **Fix:** "All channels" is listed only once.

### Please tell us
This beta was tested mostly on emulators. If something looks wrong or doesn't play, [open an issue](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/issues) with your device's name and what you see.

---

## Earlier betas

### Beta 43 (includes all beta 42 fixes)
- **JiotvPlus(CNCVerse) for all channels with latency-based primary/backup.** Every channel from `sxcce.dpdns.org/jtv.m3u` is now included: matching channels share JioTV's exact channel number and STB number (even when JioTV is turned off) and automatically pick whichever source responds faster, keeping the other as backup. Channels not in JioTV also appear right on Home. Turn it off in Settings → Playlists → **JiotvPlus(CNCVerse)**.
- **Server switcher in player Options.** While watching any channel that has both JioTV and CNCVerse sources, open **Options → Server** to switch between **Auto (fastest)**, **JioTV**, and **JiotvPlus(CNCVerse)** without leaving playback.
- **Zee channels play again (#92).** Zee TV HD, Zee Cinema HD, &pictures HD, Zee Bangla, Zee Tamil, Zee Marathi and more showed "offline" because one of Jio's two streams for them is down. JTV now uses the other one.
- **Channels start faster on TV.** While you rest on a channel, JTV gets it ready, so it opens in about half the time (0.6–0.8 seconds instead of 1.3–1.6, measured on an Android TV emulator). It follows Settings → **Fast channel switching**. On phones the gain is small.
- **Automatic updates are now on by default** (Android 12 and newer). The first time, press **Download and install** in the usual pop-up and Android asks once. After that, new versions install by themselves when you leave JTV. To turn it off: Settings → About → **Automatic updates**. If you already turned it off yourself, it stays off.
- **Programme guide for your own playlists (#82).** If a playlist names a guide, or it is an Xtream login, JTV shows what's on now and next on Home, in the player and on the Guide screen. Playlists you already added get theirs the next time they download. The guide is off by default: turn on Settings → **Programme guide** first.
- **User-Agent for playlists (#87).** Some providers only answer certain players. Add or edit a playlist to fill in the new, optional **User-Agent** field.
- **More playlists play.** JTV reads more of the ways playlists write their headers, cookies and licence keys.
- **A quick answer when a channel is down (#92).** When Jio's own server fails, JTV says the channel is offline after about 4 seconds instead of 25.

### Beta 41
- **Automatic updates (#80).** Settings → About → **Automatic updates** (Android 12 and newer, off by default). JTV downloads new versions by itself and installs them when you leave the app, so a show is never cut off. Handy on a parent's TV. The first update asks once; after that, updates are silent.
- **The Strip channel browser wraps around (#82).** Left on the first channel goes to the last, and Right on the last goes back to the first.

### Beta 40
- **Playlist channels keep playing (#71).** Many playlists put a code in each link that stops working after a few hours, so their channels stopped until you restarted the app. Now, when a playlist channel stops, JTV downloads that playlist again and plays on.
- **Reload playlists (new).** Settings → Playlists → **Reload playlists** sets how often your playlists download again: every 12 hours (default), 6, 3, 1 hour or 30 minutes. It works while JTV stays open too.
- **Star Sports Khel says its source is down (#65).** Jio's own stream for it shows a different channel (Aakash Aath). When the outside source is down, JTV now says so and offers **Next channel**, instead of playing the wrong channel.
- **Search shows full numbers.** Four-digit channel numbers are no longer cut off, and playlist channels show their own number.
- **Fixes:** Settings says "1 channel" instead of "1 channels".

### Beta 39
- **Voice search with the Jio remote works (#34).** On Jio set-top boxes the remote's mic goes through MicBridge. While a channel played, its search reached JTV and then vanished with no results. Now JTV opens Search with your words and the matching channels.

### Beta 38
- **Sony channels start much faster (#55, #56, #60).** Sony SAB, Sony Aath and other channels whose outside link has stopped working took 11–20 seconds or failed. The app now spots a dead link within a few seconds, plays Jio's own stream, and remembers the dead link for a few hours, even after a restart. In testing, Sony SAB started in about 3 seconds.
- **Faster channel changes (new).** While you watch, the app gets the channels above and below ready, so Up and Down change channel faster. It uses a little more data. Settings → **Fast channel switching**: Auto (default) turns it on for devices with enough memory and not on mobile data; you can also turn it On or Off.
- **Auto volume evens out loud adverts.** With **Auto volume** on (player Options), loud adverts and sudden peaks are brought down and quiet dialogue brought up, on Android 9 and newer. Older devices keep the simple volume lift.
- **A channel that won't load says so.** Instead of spinning for a minute or more, the player shows "This channel didn't load" with a **Next channel** button after about 25 seconds.
- **A mouse no longer keeps the controls on screen (#57, #50).** On TV, small or resting mouse movements are ignored; move the mouse properly or click to show the controls. Back now hides them and leaves as expected.
- **Voice search (#34).** The remote's Search or mic button opens JTV's search and starts listening, also while a channel is playing. Searches from the TV's assistant open in JTV too.
- **Channel number wait (#48).** Settings → **Channel number wait** sets how long the app waits for the next digit when you type a channel number: 1.5, 3 (default) or 5 seconds.
- **Big playlists load whole (#40).** A playlist can now hold up to 20,000 channels (it was 3,000), and its channels are listed in the playlist's own order.
- **Every playlist on Home (#37, #40).** Home shows a button for each playlist, with "Loading…" or "Couldn't load" when needed. Picking one shows that playlist's channels.
- **More DRM playlists play.** Playlists that put licence keys, headers or ClearKey details in other common formats now play.
- **Search groups language copies (#62).** Channels like History TV18 HD Hindi, Tamil and Telugu show as one result.
- **New "HD" category (#45)** on Home, with every HD channel.
- **Fixes:** crash reports work on Android 7; a channel that fails before it starts checks both of Jio's stream types again on retry; a brief error from Jio's stream service is asked again at once instead of failing the channel change.
- **Library updates:** Media3 1.11.2, Kotlin 2.5.0.
- **Server (Docker):** the outside token feed only updates a channel's own stream when the server starts. Rebuild your server to get this.

### Beta 37
- **Zee channels no longer show YRF Music (#30, #35, #36).** For some Zee channels (&Pictures HD, &TV HD, Zee Bangla, Zee Marathi, Zee Yuva, Zee Cinemalu, Zing), Jio sends YRF Music inside their high-quality stream. The app now plays Jio's other stream for Zee channels, which shows the real channel. It goes up to 720p; channels the outside Zee source carries still start in 1080p.
- **&Pictures HD and &Pictures use the 1080p outside stream again.** The outside source numbers these two the other way round from the app, so since beta 36 their links always expired and they fell back to Jio. Fixed.
- **Start with last channel works again (#38).** Since beta 35 the app often opened the channel list instead of playing your last channel. Fixed.
- **Xtream logins load (#37).** Playlists now sign in the way other IPTV players do. Many servers that showed "Couldn't load" now work. Passwords with symbols or spaces also work.
- **More DRM playlists play (#37).** Playlist channels with a Widevine licence link, or ClearKey keys written as JSON, now play instead of loading forever.
- **Fixes:**
  - Settings can no longer crash after restoring a backup.
  - Changing the app language no longer opens the player.
  - The Guide says when there are no channels instead of loading forever.
  - Changing quality no longer hides an error behind a black screen.
  - Typing a channel number on a playlist channel starts from its own number.
  - Xtream passwords are no longer written to the device log.
- **Library updates:** OkHttp 4.12.1 (security fix), Compose and Baseline Profile updates.
- **Server (Docker):** the outside token feed can no longer move a channel onto another stream, and the stream proxy no longer accepts look-alike web addresses. Rebuild your server to get these.

### Beta 36
- **Sony channels play again (#33).** Sony Aath, Sony SAB HD, SET HD, Sony PIX HD, Sony Pal, Sony Marathi and several Sony Sports Ten channels stopped with "The picture stopped". A source the app uses for Sony channels started sending links the app couldn't play. Fixed.
- **Channels with a dead outside link switch to Jio's own stream (#30).** Some Sony and Zee channels come from outside sources, and some of those links have stopped working (Sony SAB, SET, Sony MAX HD and others). The app now switches to Jio's own stream for that channel. The first time takes a second or two longer; for the next 15 minutes the channel starts straight from Jio.
- **A channel can't be moved onto another channel's stream.** The outside source can only renew a channel's own stream, never point it at a different one. This guards against things like Zee TV HD showing another channel (#30).
- **Voice search from anywhere (#34).** The remote's mic or Search button on Home or while watching now opens Search and starts listening straight away.
- **Your Jio number in Settings (#31).** Settings → Account shows the number this device is signed in with, partly hidden (like 98••••3210). Shown for phone-number (OTP) sign-ins.

### Beta 35
- **Your own playlists (#19, #22).** Settings → **Playlists** (at the top) takes up to 10 playlists: an M3U link or an Xtream login (server, username, password). Each playlist gets its own section on Home, with its own categories and its own channel numbers, so it never mixes with or changes your JioTV channels. You can turn a playlist off or remove it at any time.
- **Add a playlist from your phone or PC.** Settings → Playlists → **Add from phone or PC** shows an address and a 4-digit code on the TV. Open the address on a phone or computer on the same Wi-Fi and fill in the playlist there instead of typing with the remote. It only works while that screen is open, and stops after 10 minutes.
- **JioTV can be switched off.** Settings → Playlists → **JioTV** hides all JioTV channels and the Guide. The setup screen has a new **Skip** button for people who only want to use their own playlists. Turning JioTV back on asks you to sign in, and your playlists stay.
- **Replay: Down shows the seek bar.** When watching a replay or an older episode, Down now opens the seek bar first; Down again on the bar changes channel. Live channels change channel on Down as before.
- **Channels no longer all land in "Other" (#21).** When Jio's category list failed to load, every channel showed under "Other". The app now falls back to the usual categories.
- **Library and security updates** for the app and the server.

Backups include your playlists but never their passwords: after a restore, open an Xtream playlist and enter its password again.

### Beta 34
- **Back up all your settings (#18).** Settings → Backup now saves your settings (look, languages, picture and sound, categories, remote buttons and more) together with your favourites, to `Downloads/JTV-backup.json`. Restore brings the settings back and adds the favourites. Your sign-in is never put in the file. Old favourites-only backups still restore.
- **Simple mode (#18).** Settings → General → **Mode**. Simple shows your channels as a grid with a **Favourites | All channels** switch and no categories, hides the Guide tab, and keeps only the everyday settings. Settings → Channel view switches Simple mode between grid and list. Advanced is the app as before.

### Beta 33
- **Zee 24 Taas plays again (#15),** and so do other Zee channels Jio carries itself. The app used a backup Zee source first; when its link had expired, the channel failed. It now falls back to Jio's own stream.
- **No crash when pressing Back twice quickly.** On slower TV boxes, a fast double Back could close the app with a crash. Fixed.
- **Server (Docker) — update your stack to get these:**
  - **Full HD in the web player and in TiviMate / Kodi.** Jio's plain stream of many HD channels (Colors HD and others) stops at 360p. On the server's https address the web player now uses the Widevine stream, up to 1080p. In the playlist builder, tick **Full HD** (`&hd=1`) for TiviMate, Kodi and OTT Navigator.
  - **DRM channels are in the playlist by default.** Kodi, TiviMate and OTT Navigator play them without adding `drm=1`. For VLC use `&drm=plain`.
  - **A web player more like the app:** channel list next to the video, ↑/↓ and number keys to change channel, language switch for channels like History TV18 HD, Recent channels, channel numbers, Restart show, a Live button, picture-in-picture, and an accent colour picker (Account → Appearance). The web UI also has the app's logo.

### Beta 32
- **Languages are together again.** "Group languages together" is switched back on for everyone, so channels like History TV18 HD, Discovery and Animal Planet show once, and you pick Hindi, Tamil, Telugu or English in the player. The language list no longer shows "Default" next to English.
- **Speak to search.** Press **Speak** on the Search screen (or the remote's search key) and say a channel name. With the programme guide on, Search also finds shows, not only channels.
- **Continue watching on the Android TV home screen.** The last channel appears in the "Play next" row; press it to go straight back.
- **Works with Google Assistant and media keys.** "Pause", play and stop now work by voice and from TV remotes with media buttons.
- **After standby, the channel starts fresh** instead of trying an old, expired stream.
- **"This channel isn't in your Jio plan"** instead of a generic error, plus a new switch in Settings → Channels to hide those channels.
- **Steadier playback.** Picture quality no longer drops when the sign-in token renews, a stuck channel now shows an error instead of reloading forever, and the screen can turn off when paused or on an error.
- **Guide fixes.** The guide catches Jio sending the wrong day, and a TV left on overnight gets today's shows.
- **Fewer sign-in prompts.** The sign-in is renewed earlier, before it can expire between checks.
- **Safer updates.** The in-app update rejects a half-downloaded file.
- **Server: DRM channels in TiviMate / Kodi.** Add `&drm=1` to your playlist link to include Widevine channels. See the server README.

### Beta 31
- **Typing a channel number plays that channel.** After switching to a channel in another category (by number, from the channel browser or with "previous channel"), the player sometimes jumped straight back to the old channel. Fixed.
- **No more endless loading on start.** With "Open last channel" on and no channels available (for example, offline on first start), the app spun forever and Settings couldn't be reached. It now opens the home screen.
- **Voice Boost can't distort.** After the sound format changed in the middle of a channel, Voice Boost could keep turning the volume up until it distorted. Fixed.
- **Fewer "sign in again" prompts.** On a slow network, a new sign-in token could be lost while it was being saved. It is now always saved.
- **Server: safer.**
  - The stream proxy only sends your Jio sign-in to Jio's own servers, including after redirects.
  - Login attempt limits can no longer be dodged with a fake proxy header.
  - A disk error while building the guide no longer crashes the server.
  - If you run the server behind a proxy on another machine, see `TRUST_PROXY` in the server README.

---

### Beta 30
- **HD channels fill the screen again (#11).** Some HD channels, such as Sony Vizha, showed smaller with black bars on the sides in **Fit**. Fixed: the picture now keeps its real shape, while SD channels like Kalaignar TV still get the 4:3 fix.

---

### Beta 29
- **A much better Voice Boost.** Voice Boost now listens for speech and lifts voices only while someone is talking, turning the background down a little at the same time. Music between lines is left alone, so it no longer "pumps", and switching it on no longer makes the sound quieter. It works on the many channels that are close to mono, where the old Voice Boost made little difference. Try **Medium** first; **Max** gives the most voice lift.

---

## Earlier betas

### Beta 28
- **Watch from the start.** Missed the beginning of a show? On channels with replay, open **Options (→)** in the player or the show in the **Guide** and choose **Watch from the start**. When you catch up, it goes back to live by itself.
- **Faster.** The channel list appears straight away on start, channels start sooner after a zap, holding ↑ / ↓ no longer loads every channel on the way, and lists scroll more smoothly on slower boxes.
- **Works on boxes with a wrong clock.** The app now uses Jio's time, so channels no longer reload every few seconds when the TV's clock is off.
- **Better on Jio hotspot / JioFiber.** Connections no longer stall when the network's IPv6 is broken.
- **Fixes.**
  - The app no longer crashes on Android 7.
  - A bad entry in an outside playlist no longer empties the channel list.
  - Channels with an expired link show a message instead of loading forever.
  - Sign out now stays signed out.
  - Typing a number in Favourites plays the right channel, and tunes at once when no longer number matches.
  - Voice Boost keeps its setting.
  - No sound in the background after pressing Home.
  - Holding Back only closes the panel.
  - The playing channel stays the same when the list changes.

---

## Earlier betas

### Beta 27
- **Channel numbers show in full.** In the channel browser (press **←** while watching), 3, 4 and 5-digit numbers were cut to the first two digits. They now show in full (#13). The same fix applies to the Live TV grid, where 4-digit numbers next to the logo were cut off.
- **Smaller numbers.** Channel numbers in the channel browser and the Live TV grid are smaller, so names get more room.
- **Cleaner highlight.** The selected channel in the channel browser is now just the white highlight, without the yellow bar on its left.

---

## Earlier betas

### Beta 26
- **Replay on Sony channels.** Sony Yay (Hindi, Tamil, Telugu), SET, SET HD, Sony SAB, MAX, Pal, Aath, PIX, BBC Earth, Marathi and WAH had replay greyed out or failing with "This show can't be replayed right now". Replay now works on all of them. The first start after updating takes a little longer while the channel list is rebuilt once.
- **Sony Vizha.** Replay works for the shows Jio has made available. Many Vizha shows are still not on Jio's side, and those stay unavailable.

---

## Earlier betas

### Beta 25
- **Grid view for Live TV.** Switch between **List** and **Grid** with the toggle at the top of the Live TV page, or in **Settings → General → Channel view**. Each card shows the logo, number, full channel name and the show on now with a progress bar. A bar under the grid shows what's on and what's next for the channel you're on. Moving favourites around works in the grid too.
- **New channel browser in the player.** Press **←** while watching to open a two-pane list: categories on the left, channels on the right with the show on now. **↑ ↓** move through channels, **←** goes to the categories, **OK** watches. Prefer the old strip? Choose it in **Settings → Channel browser**.
- **No more "Ends 9:00 PM" pill** on the Live TV channel rows.

---

## Earlier betas

### Beta 24
- **Right channel from Favourites and global search.** Tapping a favourite in the Guide, or using **Start with → Last channel** after watching from Favourites or a global search, could open a different channel. Fixed. Favourites in a hidden language now play from the Guide too.
- **Player label.** A channel opened from global search shows "All 1000+ Channels" instead of a raw code.
- **Channel languages.** The in-stream multi-audio list is limited to Hungama, Super Hungama, Disney Channel, Disney Junior, Pogo, Sonic, Nickelodeon, Cartoon Network and Sony Yay, and the counts in **Settings → Channel languages** include them.

---

## Earlier betas

### Beta 23
- **Global Search across all 1000+ Channels (#12):**
  - Added a search scope toggle in the Search screen: toggle between searching all 1000+ channels globally or searching within your active language filters.
  - Channels selected from global search launch directly with seamless navigation.
- **Persistent Favorites across Language Filters (#11, #12):**
  - Favorited channels in any language remain permanently visible and accessible in the Favourites category and Search, even when that language is filtered out in Live TV settings.
  - Fixed the favorite channel count discrepancy: the category tab badge and the Live TV list header count now match 100% accurately.
- **Aspect Ratio "Fit" Framing for SD Channels (#11):**
  - Fixed PAL standard definition channels (e.g. Kalaignar TV, 720x576) squishing horizontally in "Fit" mode due to missing SAR metadata in HLS streams.
  - The player now recognizes Jio's declared 4:3 aspect ratio and standard PAL SD dimensions, accurately framing the picture in true 4:3 proportions without distortion.
- **Sony YAY Tamil Catch-up & Multi-Audio Channel Filtering (#10):**
  - Fixed catch-up replay for Sony YAY and other Sony channels by automatically falling back to Widevine DRM DASH streams when clear HLS catch-up manifests are missing or 404 on Jio's CDN.
  - Channels broadcast with multi-language in-stream audio (Hungama, Super Hungama, Disney Channel, Disney Junior, Pogo, Sonic, Nickelodeon, Cartoon Network, Sony Yay) remain visible when filtering by Tamil, Telugu, or other supported audio languages.

---

## Earlier betas

### Beta 22
- **Hardware-Accelerated Scaling & Full Aspect Ratio Fix for Zee Talkies & SD Channels:**
  - After examining and decoding the authentic live broadcast frames of Zee Talkies (`1024x576`), resolved the windowboxing (postage-stamp) and aspect ratio limitations on Android TV:
  - **Zoom (Crop Black Bars)**: Eliminates both the top/bottom letterbox bars and left/right pillarbox bars on SD movie channels like Zee Talkies, scaling the picture symmetrically to fill the 16:9 screen with 100% natural, undistorted proportions.
  - **Stretch (Full Screen)**: Anamorphically stretches 4:3 broadcast content horizontally to completely fill 16:9 widescreen with zero black bars.
  - **4:3 (Classic Box)**: Accurately squeezes wide streams into a centered 4:3 box ($1440 \times 1080$) for legacy content broadcast wide.
  - **Fit (Original View)**: Clean, uncropped 1.0x native presentation.
  - **16:9 (Widescreen)**: Forces full widescreen format.
  - **Unified Picture Size Controls**: Settings and Player Sidebar are now 100% synchronized with identical options and immediate visual feedback.

---

## Earlier betas

### Beta 21
- **Accurate Original View & Standard Aspect Presets.** Initial aspect ratio adjustments for Zee Talkies and removed recursive layout listeners.

### Beta 20
- **Aspect Ratio Fixed for Zee Talkies & SD Channels.** Direct `contentFrame` and hardware `SurfaceView` layout parameters for aspect ratio adjustments.

### Beta 19
- **Aspect Ratio & Picture Size Controls Fixed.** Restored functional aspect ratio handling across both Settings and the Player Sidebar.
- **Server Extra Channels & M3U Sharing.** The companion `server/` now automatically fetches, plays, and shares extra channels (Zee, Star Sports, Sony Sports & Entertainment) with automatic playlist updates from GitHub, token auto-renewal from live Akamai cookies, and built-in offline fallbacks. Serves M3U playlists with all extra channels directly to external IPTV players (VLC, TiviMate, OTT Navigator, Kodi) and in the web player.

### Beta 18
- **Full Sony Sports & Entertainment Channels.** Restored high-availability live HLS streams for Sony Sports Ten 1, 2, 3, 4, 5 (HD/SD), SET HD/SD, Sony SAB HD/SD, Sony MAX HD/SD, Sony MAX 2, Sony WAH, Sony PIX HD, Sony BBC Earth HD, Sony Yay, and DD Sports. Dynamic auto-token rotation and native AES-128 HLS decrypt ensure reliable streaming on all login methods without depending on Jio SIM authentication.
- **Auto-renewing tokens for Zee & Star Sports.** Integrated automated background token refresh from the live Akamai cookie source whenever tokens approach expiration, eliminating 48–72h playback cutoffs.
- **Accurate JioTV categorization & logos.** All Zee, Star Sports, and Sony channels are mapped into their official JioTV categories (Sports, Entertainment, Movies, News, Kids, Infotainment) with official channel numbers, STB numbers, and official high-resolution Jio CDN logos.

### Beta 17
- **Channel language filter.** Added a dedicated **Channel languages** setting (**Settings → Channels → Channel languages**): multi-select which languages you want to watch with channel counts, and show or hide channels language-wise across the entire app (Home, Categories, Guide, Search, and Player).
- **Fixed double audio & decoder stability.** Fixed ghost audio and channel playback stops caused by multiple background player instances and preference flow re-triggers when switching preview/picture settings (display fit, stretch, aspect ratio); background playback is now cleanly paused when entering Settings or other screens.
- **Live Star Sports & Sony Sports playback.** Updated sports streams upstream to an auto-renewing live feed (`mjelo`), resolving expired token errors (HTTP 403) across all Star Sports (Star Sports 1, 2, 3, Select 1/2 in English, Hindi, Tamil, Telugu, Kannada) and Sony Sports channels.
- **Added Zee Thirai & Zee Thirai HD.** Added Tamil movie channel Zee Thirai and Zee Thirai HD with ClearKey DRM playback.
- **Credits & Acknowledgments.** Huge thanks to [rathee-ashish/zee-playlist](https://github.com/rathee-ashish/zee-playlist) and community playlist contributors for channel stream metadata and Zee/sports playlist feeds.

### Beta 16
- **Added Star Sports & Sony Sports channels.** Added all 23 Star Sports channels (Star Sports 1, 2, 3, Select 1, Select 2 in English, Hindi, Tamil, Telugu, Kannada) and Sony Sports channels (Sony Sports Ten 1, 2, 3, 4, 5 HD/SD, Eurosport, DD Sports) with ClearKey DRM streams.
- **Added Zee Thirai & Zee Thirai HD.** Added Tamil movie channel Zee Thirai and Zee Thirai HD with ClearKey DRM playback and offline fallbacks.


### Beta 15
- **Working Zee channels & ClearKey DRM playback.** Restored working playback for Zee channels (Zee TV HD, Zee Cinema HD, &pictures HD, Zee News, Zee Marathi, Zing, Zee Talkies, and regional feeds) with ClearKey DRM support and official JioTV channel numbers and categories.
- **Fixed category reordering.** Reordering categories in Settings → Categories preserves any unlisted or custom channels without disrupting navigation order.
- **Background channel cache loading.** Asynchronous cache reading avoids IO pool stalls and thread deadlocks during app launch on Android TV and mobile devices.

### Beta 14
- **Find your server automatically.** Sign-in → *Self-hosted server* now lists the JTV servers on your home network (name, address, *Full* or *Lite*). Pick one and enter your access code. *Custom server* below still takes any address.
- Works with the full Docker server and the new tiny **JTV lite** server for routers (OpenWrt, Raspberry Pi, any PC). Both use one port, **29180**.

### Beta 13
- **Open when the TV turns on** (requested in #8). Settings → General → *Open when the TV turns on*: **After the box starts up**, or **Also after standby** for TVs that only sleep when switched off. With *Start with → Last channel*, it plays like a normal TV. On Android 10 and newer, a popup explains the one permission (*Display over other apps*) and opens that setting for you.
- **Guide fixed after midnight.** For a few hours after midnight Jio's guide still sends the previous day, so the Guide showed "Nothing scheduled". JTV now also loads the next day.
- **One loading sign on phone and tablet** in full screen (the spinner in the middle no longer shows while the controls' ring does).

### Beta 12
- **Favourites numbered everywhere.** In the Favourites category, the numbers 1, 2, 3 (your own order) now also show in the Guide, the player's channel card, the controls, the error card, the options panel, the mini player and the Home side panel. Other categories keep Jio's channel numbers.

### Beta 11
- **One loading sign.** While a channel loads with the controls open, only the ring around Play/Pause shows (there used to be a second spinner in the middle).
- **Tidier phone and tablet player.** In full screen, the show bar at the bottom spans the width with even gaps on all sides. On the portrait player, the channel tag is a small rounded label set in from the corner.

### Beta 10
- **Pictures of what's on.** On TV and tablet Home, the side panel shows a picture of the show playing on the channel you rest on, with its time and description, even with the programme guide setting off. The channels just above and below are loaded ahead, so moving down is quick.
- **Choose your categories.** **Settings → Categories**: show or hide any category and change their order (Move up, Move down, Move to top). Your choice applies to Home, the Guide and the player's channel list. All channels always stays.
- **Volume up / Volume down** can now be put on any button (Settings → Remote buttons), handy for game controllers.
- **Fixes for TV remotes:**
  - **Remove buttons** in Remote buttons works with remotes connected over HDMI-CEC (it used to record OK instead).
  - **Remove from favourites** now asks and then removes correctly with a remote.

### Beta 9
- **Works on more TV boxes.** Some boxes (for example MXQ Pro) were shown the phone layout. JTV now asks once at first start: **TV, Phone or Tablet**. You can change it any time in **Settings → Device type** (#6).
- **Favourites are numbered 1, 2, 3…** in your own order. Typing a number in Favourites picks that favourite (#7).
- **A calmer player:**
  - The channel card is now one wide, see-through bar with the channel logo, at the bottom of the screen.
  - The seek bar shows only when it's useful (paused, rewound, replays).
  - When a channel can't play, a small centred card shows the logo and two clear buttons.
  - ↑ goes to the next channel, the same as CH+. You can switch this back in Settings → Remote buttons.
- **Remote and game controller:** volume buttons and controller buttons (A, B, X, Y, L1, R1…) can now be given actions. There are new **Channel up / Channel down** actions too. A volume button with no action still changes the volume.
- **New version popup:** when an update is out, JTV offers it once with **Download and install**, **Later** or **Ignore this version**.
- **Mouse fix:** with an air mouse, lists no longer scroll by themselves under a still pointer.
- Smaller clock, channel names on focused tiles, Settings uses the full screen width.

### Beta 8
- **Clearer message when no channel plays.** When Jio refuses every channel, the problem is the connection or the account, not the channels. JTV now refreshes the sign-in once by itself. If Jio still refuses, it tells you what to check: an active Jio plan with JioTV, no VPN (Jio only streams to Indian networks), or signing in again. Before, every channel said "Jio isn't providing this channel" (#4).
- **No leftover picture.** When a channel can't load, the previous channel's video no longer stays on screen behind the message.

### Beta 7
- **हिन्दी में JTV.** The whole app can now be in Hindi: **Settings → General → App language** (Same as device / English / हिन्दी). Menus, buttons, categories, languages, days and months are translated. Channel names and show titles stay as Jio sends them.
- **Send a problem report.** If the app crashes or freezes, **Settings → About → Send problem report** shares what went wrong. Sign-in details are removed first. With a JTV server, reports are uploaded to it automatically.
- **Cleaner channel list.** JTV now uses Jio's newer channel list, so about 100 old or dead channels are gone. A few Zee regional channels that are only in the old list are kept.
- **For server users:**
  - Lighter TV guide download.
  - The server remembers each channel's stream type across restarts.
  - A crash-report inbox in the admin page.
  - The Docker image now runs as a normal user. **Before updating**, run once: `sudo chown -R 1000:1000 <your data folder>`.

### Beta 6
- **Replay category** in the guide: only the channels you can watch again. Each has an amber replay mark, and so does every past show you can replay.

### Beta 5
- **Catch-up from the guide:** press OK on a past show to watch it from the start, up to 7 days back, with a seek bar, **Go live** and **Watch next programme**.
- **Picture-in-picture** on phone and tablet.
- **Custom remote buttons on TV** (Settings → Remote buttons), with profiles for Standard, Fire TV, Basic and Air-mouse remotes.
- **Faster:**
  - The APK is about 27% smaller.
  - Near-instant zapping up and down.
  - HTTP/2 streaming.
  - The channel list loads faster.
- Fixed a crash on launch on some devices.

### Beta 4
- **Pause and rewind live TV:** a seek bar and a **Live** button. Controls work like YouTube's.
- **Recorded-schedule channels** (Sony Yay and similar) start at the right show, with a seek bar and **Back to schedule**.
- One smooth fade for every screen change, including the back gesture.
- The status bar stays visible on player pages (except full screen).
- Fixed playback stopping when Voice Boost was Off. Fixed the audio language names.

### Beta 3
- **Accent colour:** pick the highlight colour in Settings, on every device.
- Amber beta icon (stable stays purple).
- Better phone landscape layouts.

### Beta 2
- Back to the original JTV logo.

### Beta 1
- The new **JTV 2.0** design for TV, phone and tablet.
- **YouTube-style mini player** on phone and tablet, plus a tablet navigation rail.
- **Favourites sync over home Wi-Fi** between phone and TV (pair once with a 4-digit code), and **Play on TV**.
- **Recent** channels on the home screen and in Search.
- 12-hour time, favourites backup and restore, and a fix for holding OK on basic remotes.

---

Please report anything odd in [Issues](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/issues), with your device model. 🙏
