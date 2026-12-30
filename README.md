<div align="center">

<img src="screenshot/readme/hero.png" width="100%" alt="JTV: Live TV, made easy. Your Jio channels and OTT on the big TV with a plain remote, and on your phone and tablet. A TV and a phone show JTV's Live TV page." />

# JTV

**The TV app for your Jio channels and OTT, built around the remote.**

[![Latest release](https://img.shields.io/github/v/release/F-e-n-y-x/JioTV-AndroidTV-?label=latest&color=F0A12E)](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases/latest)
[![Downloads](https://img.shields.io/github/downloads/F-e-n-y-x/JioTV-AndroidTV-/total?color=111113)](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases)
![Android](https://img.shields.io/badge/Android-7.0%20%E2%86%92%2016-3DDC84?logo=android&logoColor=white)
[![License](https://img.shields.io/badge/license-Apache--2.0-blue)](LICENSE)
[![Sponsor](https://img.shields.io/badge/Sponsor-GitHub-EA4AAA?logo=githubsponsors&logoColor=white)](https://github.com/sponsors/F-e-n-y-x)
[![Support by UPI](https://img.shields.io/badge/Support-UPI-F0A12E)](#-support-jtv)

<a href="https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases/latest"><b>⬇️ Download the latest APK</b></a>
&nbsp;·&nbsp;
<a href="#-get-started"><b>📥 How to install</b></a>
&nbsp;·&nbsp;
<a href="#-questions-and-fixes"><b>❓ Questions</b></a>
&nbsp;·&nbsp;
<a href="#-support-jtv"><b>💚 Support JTV</b></a>

</div>

---

## ✨ Why JTV

JTV is built for whoever in the house just wants to watch TV: the remote does the obvious thing, the screen tells you what's on, and nothing gets in the way of the picture.

- **Fast.** The channels above and below get ready while you watch, so Up and Down feel instant.
- **Easy on the eyes.** A plain black page where the show's own picture brings the colour, or a light one. The channel's logo is on every picture.
- **OTT in the same app.** Watch the services in your Jio plan that play through JioTV, with search and Continue watching.
- **Clear sound.** **Voice Boost** lifts speech over loud music; **Auto volume** tames adverts that shout.
- **Every screen.** TV, phone and tablet, each with its own layout. Favourites sync between them over home Wi-Fi, with no account.
- **Your playlists too.** Add M3U links or Xtream logins next to the Jio channels.
- **Light.** About 4 MB, Android 7 and newer, smooth on cheap TV sticks.
- **In English and हिन्दी.**

<div align="center">
  <img src="screenshot/readme/together.png" width="100%" alt="Your phone and TV, together. A phone sends a channel to the TV with Play on Living room TV. Play on TV: open a channel's menu on the phone and the TV switches to it. Favourites in sync over home Wi-Fi with a 4-digit pairing code, no account, no cloud." />
</div>

**What you need:** a Jio number that can sign in to JioTV (you get an OTP on it), and an Android TV, Google TV, Fire TV, Android box, phone or tablet. JTV uses Jio's own service, so it works on an Indian internet connection; Jio may refuse it abroad or through a VPN.

---

## 📥 Get started

1. **Download** the newest `JTV-….apk` from [Releases → Latest](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases/latest).
2. **Install it on your TV.**
   - Easiest: copy it to a USB stick and open it with a file manager such as **X-plore** or **File Commander** (allow "install unknown apps" for it when asked).
   - Or with ADB from a computer:
     ```bash
     adb connect <YOUR_TV_IP>:5555
     adb install -r JTV-<version>.apk
     ```
3. **Sign in** with your Jio number and the OTP, or with an access code from your own [JTV server](#%EF%B8%8F-your-own-server-optional).

That's it. Updates come through the app itself (**Settings → About → Check for updates**). On Android 12 and newer, **Automatic updates** is on: after the first update, which asks once, JTV updates itself when you leave the app. You can turn it off there. Every release is signed with the same key, so updating keeps your sign-in and favourites. Coming from the old 1.5 app? Install over it; your sign-in and favourites are kept.

---

## 📺 On the TV

<div align="center">
  <img src="screenshot/v3/tv-live.jpg" width="49%" alt="Live TV: the show's picture and details on top, channels below" />
  <img src="screenshot/v3/tv-guide.jpg" width="49%" alt="Guide: a time grid with a line at the current time" />
  <img src="screenshot/v3/tv-player.jpg" width="49%" alt="Player controls: pause, previous and next channel, show and time left" />
  <img src="screenshot/v3/tv-channels.jpg" width="49%" alt="Channel list: categories and channels over the picture" />
  <img src="screenshot/v3/tv-options.jpg" width="49%" alt="Options panel: language, picture quality, voice boost and more" />
  <img src="screenshot/v3/tv-search.jpg" width="49%" alt="Search: say or type a name; recently watched channels below" />
</div>

- **Live TV.** The show you're on fills the top of the page; every channel shows its picture, logo and number.
- **Guide with replays.** A time grid with a "now" line. Press OK on a past show to watch it from the start, up to 7 days back (on channels Jio offers replays for). Replays play in your language when Jio has it.
- **Channel card.** When you change channel, a see-through card shows the logo, number, show, time left and what's next.
- **Browse without stopping the show.** Press **Left** for categories and channels over the picture, as a list at the side or pictures along the bottom (**Settings → Watching → Channel list style**).
- **One Options panel.** Press **Right** for sound language, picture quality in plain words, picture size, Voice Boost, Auto volume, sleep timer and favourite.
- **Pause and rewind live TV.** Pause keeps your place; Left and Right rewind or skip; **Live** jumps back.
- **Voice search.** Press the remote's mic or Search button and say a channel name, also while watching. On Jio set-top boxes this works with the Jio remote through MicBridge.
- **Type a number.** Press 0–9 to jump to a channel. **Settings → Advanced → Channel number wait** sets how long it waits for the next digit.
- **Opens like a normal TV.** **Settings → General → Open when the TV turns on** with **Start with → Last channel** starts your last channel when the TV switches on.

### The remote, explained

<div align="center">
  <img src="screenshot/readme/remote.png" width="100%" alt="A TV remote with labels. Mic: say a channel name. Up and Down: next or previous channel. Left: channel list over the picture. Right: options. OK: shows the controls; hold it for the channel menu. Back: hides what's on screen, then back to the list. CH+ and CH−: change channel. 0–9: jump to a channel number." />
</div>

<details>
<summary>The same, as a table</summary>

| Button | On Home | While watching |
|---|---|---|
| **Up / Down** | Move | Change channel (CH+ / CH− too) |
| **Left** | Categories | Channel list over the picture |
| **Right** | — | Options |
| **OK** | Watch | Show the controls |
| **Hold OK** | Channel menu: favourite, move, replays, play on another device | Menu |
| **0–9** | Jump to a channel number | Jump to a channel number |
| **Mic / Search** | Voice search | Voice search |
| **Back** | Close / exit | Hide what's on screen, then back to the list |

</details>


---

## 🎬 OTT

<div align="center">
  <img src="screenshot/v3/tv-ott.jpg" width="66%" alt="OTT page on a TV: a big picture, sports to pick from, and the newest videos" />
  <img src="screenshot/v3/phone-ott.jpg" width="17%" alt="OTT page on a phone, with Continue watching" />
</div>

Some Jio plans include OTT services that play through JioTV. JTV finds the ones on your plan and puts them next to your channels.

1. Turn on **Settings → OTT → OTT**. An **OTT** tab appears.
2. Pick a video. It remembers where you stopped, under **Continue watching**.
3. To find something, open **Search** and choose **OTT**.

**Good to know**
- You see only what your own Jio plan includes. JTV doesn't unlock anything else.
- FanCode, SonyLIV, Lionsgate Play, Chaupal and Discovery+ have been tried so far.
- Some services, such as ZEE5 and Sun NXT, only open in their own app, and Hoichoi doesn't play yet. JioHotstar isn't part of JioTV.

---

## 📱 On your phone and tablet

<div align="center">
  <img src="screenshot/v3/phone-live.jpg" width="19%" alt="Live TV on a phone" />
  <img src="screenshot/v3/phone-player.jpg" width="19%" alt="Phone player with show details and what's next" />
  <img src="screenshot/v3/phone-mini.jpg" width="19%" alt="Mini player while browsing" />
  <img src="screenshot/v3/phone-guide.jpg" width="19%" alt="Guide on a phone" />
  <img src="screenshot/v3/phone-light.jpg" width="19%" alt="Live TV on a phone, light" />
</div>
<div align="center">
  <img src="screenshot/v3/tablet-live.jpg" width="70%" alt="Live TV on a tablet, with the menu at the side" />
</div>

- **A YouTube-style player.** On a phone the video sits on top with the show and channels below; on a tablet the channels sit beside it.
- **Mini player.** Press Back or ⌄ and the video shrinks to a bar (phone) or a floating card (tablet) while you browse.
- **Picture-in-picture.** Press Home and the channel keeps playing in a small window.
- **Play on TV.** Open a channel's menu on your phone and choose **Play on _your TV_**: the TV switches channel.
- **Light and dark.** Follows your phone, or pick one in **Settings → General → Appearance**.

---

## ⭐ Your channels

**Favourites**
1. **Add:** hold OK on a channel (long-press on a phone) and choose **Add to favourites**. Or press **Right** while watching and choose **Favourite**.
2. **Reorder:** in **Favourites**, hold OK on a channel and choose **Move**, then place it with the arrow keys and press OK. **Move to top** is one press.
3. **Sync:** **Settings → Sync and backup → Add a device** pairs your phone, tablet and TV once with a 4-digit code. After that, favourites stay the same on all of them over home Wi-Fi. No account or cloud needed.
4. **Back up:** **Settings → Sync and backup → Back up settings and favourites** saves a file in Downloads; **Restore backup** brings it back after a reinstall.

**Tidy the list**
- **Settings → Channels → Channel languages** and **Categories** choose what shows and in what order. There's an **HD** category with every HD channel.
- **Combine language versions** shows one entry per channel (pick the language while watching).
- **Hide channels not in my plan** hides paid add-ons Jio won't play for you.

**Your own playlists**
- **Settings → Playlists → Add playlist** takes an M3U link or an Xtream login. Each playlist gets its own button on Home, next to JioTV. **Add from phone or PC** lets you type the link on another device instead of with the remote.
- Pick a playlist in **Settings → Playlists** for its own options: extra programme guide links (XMLTV), guide time earlier or later, groups to hide, and how often it reloads. The page also says why a playlist doesn't load.
- Turn **JioTV** off there to use only your own playlists.
- **Settings → Advanced → Reload playlists** sets how often they download again (every 12 hours to every 30 minutes). If a playlist channel stops playing because its link ran out, JTV downloads that playlist again by itself. If its server goes quiet, JTV opens the channel again after a few seconds.

---

## 🔊 Sound

- **Voice Boost** (Options → Voice Boost: Off, Low, Medium, High, Max) lifts speech and lowers the background while keeping the bass. Medium or High suits most shows.
- **Auto volume** (Options) brings loud adverts and sudden peaks down and quiet dialogue up (Android 9 and newer; older devices get a simple volume lift).

---

## 🖥️ Your own server (optional)

A server at home lets you **sign in to Jio once and share it with every TV and phone**. Each device connects with a short access code, and the server keeps the sign-in fresh, so no TV needs its own OTP. The app still plays channels straight from Jio; the server only hands out the sign-in.

The app finds your server by itself: **Sign-in → Self-hosted server** lists the servers on your home network. Both kinds of server use port **29180**.

| | **JTV server** (full) | **JTV lite** |
|---|---|---|
| What it is | Docker image (Node + React) | One small file, **under 1 MB** |
| Runs on | NAS, home server, Raspberry Pi, any Docker host | OpenWrt routers, Raspberry Pi, any Linux or Windows PC, Docker |
| One sign-in for all TVs | ✅ | ✅ |
| Found automatically by the app | ✅ | ✅ |
| Web player in the browser | ✅ | — |
| M3U playlist + guide for VLC, TiviMate, Kodi… | ✅ | — |

**JTV server** (Portainer stack, `docker run` and compose in [`server/README.md`](server/README.md)):

```bash
docker run -d --name jtv-server --restart unless-stopped -p 29180:29180 \
  -v jtv-data:/app/data ghcr.io/f-e-n-y-x/jiotv-server:latest
```

**JTV lite** on an OpenWrt router (other machines: [Releases](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/releases/tag/lite-v0.1.0); details in [`lite/README.md`](lite/README.md)):

```sh
wget -qO- https://raw.githubusercontent.com/F-e-n-y-x/JioTV-AndroidTV-/main/lite/openwrt/install.sh | sh
```

Then open `http://<server-ip>:29180`, set a password, sign in to Jio with your number and OTP, and enter the access code in the app.

---

## ❓ Questions and fixes

<details>
<summary><b>Do I need a Jio SIM in the TV?</b></summary>

No. Sign in on the TV with your Jio number; the OTP arrives on your phone. Or sign in once on your own [server](#%EF%B8%8F-your-own-server-optional) and give each TV an access code.
</details>

<details>
<summary><b>A channel won't play, or says it isn't available</b></summary>

- **"Jio isn't providing this channel right now"** or **"This channel isn't in your Jio plan"**: Jio refused it for your account. **Settings → Channels → Hide channels not in my plan** hides these.
- **"This channel is offline at Jio right now"**: the stream is missing on Jio's side. Try again later.
- **"This channel's source is down right now"**: some channels (for example a few Zee, Sony and Star channels) come from outside sources, which sometimes go down for a while. JTV uses Jio's own stream when it can, and says so when it can't. They come back by themselves when the source does.
</details>

<details>
<summary><b>The picture freezes, goes black, or stutters</b></summary>

Open **Settings → Advanced**:
- **Tunnelling:** keep it off if the picture freezes or goes black.
- **Hardware decoder:** keep it on for most TVs. If one channel never shows a picture, try it off; it applies to the next channel.
- **Buffering:** Smooth or Smoothest keeps more video ready, at the cost of memory.
</details>

<details>
<summary><b>"Jio is refusing every channel"</b></summary>

Check that the number has an active plan with JioTV, turn off any VPN, and make sure the TV (or server) is on an Indian internet connection. If it still happens, choose **Settings → Account → Refresh sign-in and channels**, or sign out and in again.
</details>

<details>
<summary><b>Voice search does nothing</b></summary>

Use beta 39 or newer. On Jio set-top boxes, the Jio remote's mic reaches other apps through MicBridge, which JTV supports. On other TVs, pressing the remote's mic or Search button while JTV is open starts JTV's own search. If your TV opens Google Assistant instead, open **Search** in JTV and press **Speak**.
</details>

<details>
<summary><b>The OTT tab is missing or empty</b></summary>

Turn it on in **Settings → OTT**. If no service shows up, your Jio plan has none that play through JioTV. Many plans include OTT apps that open only in their own app; those can't play here.
</details>

<details>
<summary><b>Does it work on Fire TV?</b></summary>

Yes. Install the APK (for example with the Downloader app or ADB) and pick the **Fire TV** profile in **Settings → Watching → Remote buttons** if a button behaves oddly.
</details>

<details>
<summary><b>Will updating lose my sign-in or favourites?</b></summary>

No. Every release is signed with the same key, so an update installs over the old version and keeps everything. For extra safety, use **Settings → Sync and backup → Back up settings and favourites** first.
</details>

Something else? [Open an issue](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/issues) with your TV or box model and what you pressed. It really helps.

---

## 🤝 Contributing

- **Questions and ideas:** use [Discussions](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/discussions). Tell us [what JTV v3 should look like](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/discussions/99).
- **Bugs:** [open an issue](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/issues). Include your device and the JTV version (**Settings → About → App version**).
- **Code:** pull requests go to `main`. For anything big, open an issue first so we can agree on the shape; small, focused PRs are reviewed fastest. The app ships in English and Hindi, so new text goes in string resources for both.
- **What changed:** [.github/BETA_NOTES.md](.github/BETA_NOTES.md) for each beta, [CHANGELOG.md](CHANGELOG.md) for the 1.x versions.

<details>
<summary><b>🛠️ Building from source</b></summary>

You need the Android SDK and JDK 17 or later.

```bash
git clone https://github.com/F-e-n-y-x/JioTV-AndroidTV-.git
cd JioTV-AndroidTV-/android
./gradlew assembleDebug        # → app/build/outputs/apk/debug/app-debug.apk
./gradlew testDebugUnitTest    # unit tests
```

**Signed release builds**

1. Put a `keystore.properties` file next to `android/gradlew`. It's gitignored.
   ```properties
   storeFile=jtv-release.keystore
   storePassword=YOUR_STORE_PASSWORD
   keyAlias=YOUR_ALIAS
   keyPassword=YOUR_KEY_PASSWORD
   ```
2. Create the keystore once:
   ```bash
   keytool -genkeypair -v -keystore jtv-release.keystore -alias jtv -keyalg RSA -keysize 2048 -validity 10000
   ```
3. Build: `./gradlew assembleRelease`

| Area | Technology |
|---|---|
| UI | Jetpack Compose (Compose for TV on TV), custom "Stage" design system |
| Media | AndroidX Media3 / ExoPlayer (HLS + DASH/Widevine) |
| Architecture | MVVM · Kotlin Coroutines · StateFlow · Navigation 3 |
| Storage | DataStore + on-disk cache |
| Sync | Local-network discovery (NSD) with paired devices, no cloud |
| Server | Fastify + React (full), Go (lite) |

</details>

<details>
<summary><b>📸 The old 1.5 app</b></summary>

The 1.5.x app on a TV. It still works, and offers the 2.0 app as an update.

<div align="center">
  <img src="screenshot/v1/tv-home.png" width="49%" alt="1.5 home: channel grid with favourites starred" />
  <img src="screenshot/v1/tv-guide.png" width="49%" alt="1.5 guide view: now playing and what's next" />
  <img src="screenshot/v1/tv-favourites.png" width="49%" alt="1.5 favourites" />
  <img src="screenshot/v1/tv-settings.png" width="49%" alt="1.5 settings" />
</div>

</details>

---

## 💚 Support JTV

JTV is free, open source and built in spare time. If it's your everyday TV app, or saves you a set-top box, you can chip in. Contributions go into research (how Jio's streams, guide and replays work), test devices (TV boxes, sticks and remotes the app has to run on) and keeping the server and builds running.

### 🌍 Anywhere in the world: GitHub Sponsors

Monthly or one-time, by card, straight through GitHub (no fee taken by GitHub).

<p align="center">
  <a href="https://github.com/sponsors/F-e-n-y-x"><img src="https://img.shields.io/badge/Sponsor_on_GitHub-%E2%9D%A4-EA4AAA?style=for-the-badge&logo=githubsponsors&logoColor=white&labelColor=0F1115" alt="Sponsor JTV on GitHub"></a>
</p>

### 🇮🇳 In India: UPI

<p align="center">
  <img src="screenshot/jtv-support-upi.svg" width="640" alt="Support JTV by UPI. Scan the QR code with any UPI app, or pay to the UPI ID ayushsoni2911@okaxis (Ayush Soni).">
</p>

| | |
| :--- | :--- |
| **UPI ID** | `ayushsoni2911@okaxis` |
| **Name** | Ayush Soni |
| **Apps** | Google Pay, PhonePe, Paytm, BHIM or any UPI app (India) |

Can't send money? Starring the repo, [reporting a bug](https://github.com/F-e-n-y-x/JioTV-AndroidTV-/issues) or telling a friend about JTV helps just as much.

---

## 🙏 Credits

Built with reference to, and inspiration from:
- [dineshintry/plugin.kodi.jiotv](https://github.com/dineshintry/plugin.kodi.jiotv)
- [JioTV-Go/jiotv_go](https://github.com/JioTV-Go/jiotv_go)
- [rathee-ashish/zee-playlist](https://github.com/rathee-ashish/zee-playlist) — channel playlists and stream metadata for Zee and sports feeds
- Upstream live stream feeds and community playlist contributors

The UI font is [Google Sans](https://github.com/googlefonts/googlesans) (SIL Open Font License).

## ⚖️ Disclaimer

JTV is an independent, unofficial client made for **educational purposes**. It is **not** affiliated with, authorised, maintained, or endorsed by JioTV, Jio Platforms or Reliance. You need a valid Jio account to sign in, and you're responsible for how you use it.

## 📄 License

[Apache License 2.0](LICENSE). You're free to use, modify, fork or port JTV, as long as you keep the copyright and licence notice ([NOTICE](NOTICE)).
