# JTV Server (companion)

Self-hostable **credential broker + streaming proxy + web player + M3U provider** for the JTV
Android TV app — and a full JioTV experience in any browser.

- **Log in once, everywhere** — stores your Jio login and refreshes the tokens centrally; every TV
  pulls current credentials instead of logging in separately. Re-login only ever happens on the server.
- **Watch in the browser** — a built-in web player streams channels through the server (fresh token
  injected server-side), with a channel grid, TV guide, catch-up, favourites and a language filter.
- **Use any IPTV player** — generate an **M3U playlist** (with EPG + catch-up) for VLC, TiviMate,
  OTT Navigator, Kodi, …
- **Self-host** — one Docker image (Node/TypeScript API + React web UI), `docker compose up`.

## Playback: what works where

| Stream type | Web player | External players (M3U) | Notes |
|---|---|---|---|
| **Non-DRM HLS** (most channels) | ✅ over **plain HTTP** | ✅ | Played with **hls.js** (software AES-128), so no HTTPS/Web-Crypto needed. The AES key is fetched with the license headers the key host expects. |
| **DRM DASH / Widevine** (some premium) | ✅ over **HTTPS** only | ✅ by default, Widevine players only | Browser Widevine needs a secure context — use the HTTPS URL. External: Kodi (inputstream.adaptive), TiviMate, OTT Navigator. VLC can't decrypt Widevine. |

The web player uses **hls.js** for non-DRM HLS (works on `http://<lan-ip>`) and **Shaka Player** for
DRM DASH. Every manifest/segment/key is proxied through the server so the browser never talks to the
Jio CDN directly and never sees an expired token.

## Install

The ready-made image is `ghcr.io/f-e-n-y-x/jiotv-server:latest` (amd64 and arm64). It uses **one port,
29180**, for the web page, the app and finding the server on your network. Pick one way:

### Portainer (stack)

**Stacks → Add stack → Web editor**, paste [`stack.yml`](stack.yml), then **Deploy the stack**:

```yaml
services:
  jtv-server:
    image: ghcr.io/f-e-n-y-x/jiotv-server:latest
    container_name: jtv-server
    restart: unless-stopped
    init: true
    environment:
      - SERVER_NAME=JTV server
    ports:
      - "29180:29180"
      - "8443:8443"   # optional: HTTPS, only for DRM channels in the browser
    volumes:
      - jtv-data:/app/data

volumes:
  jtv-data:
```

To update later: **Stacks → jtv → Editor → Update the stack** with *Re-pull image* on.

### docker run

```bash
docker volume create jtv-data
docker run -d --name jtv-server --restart unless-stopped --init \
  -p 29180:29180 -p 8443:8443 \
  -e SERVER_NAME="JTV server" \
  -v jtv-data:/app/data \
  ghcr.io/f-e-n-y-x/jiotv-server:latest
```

Update: `docker pull ghcr.io/f-e-n-y-x/jiotv-server:latest && docker rm -f jtv-server`, then run the
same `docker run` again (your login and codes stay in the `jtv-data` volume).

### docker compose

```bash
mkdir jtv && cd jtv
curl -fsSLo compose.yml https://raw.githubusercontent.com/F-e-n-y-x/JioTV-AndroidTV-/main/server/stack.yml
docker compose up -d
```

Update: `docker compose pull && docker compose up -d`.

Building from source instead: `cd server && docker compose up -d --build` (uses
[`docker-compose.yml`](docker-compose.yml)).

Then set everything up **in the browser** (nothing to edit on disk):

1. Open `http://<host>:29180`. On first run either **set an admin password** or choose
   **“Continue without a password”** (open on your LAN). Saved to `data/config.json`.
2. **Account** tab → **Send OTP → Verify** with your Jio number (one time). All TVs pick this up.
3. **TV access codes** → add a short code per device.
4. On each TV: **Settings → Sign-in Method → Connect to JTV Proxy Server**, enter the server URL +
   a code. Add as many TVs as you like — no per-device login.

> DRM channels in the **browser** need HTTPS. The server also listens on `https://<host>:8443` with a
> self-signed cert (accept the one-time warning), or use the optional Caddy profile for a real domain:
> edit `Caddyfile`, then `docker compose --profile https up -d`.

## Upgrading: data volume permissions

The image now runs as the unprivileged **`node` user (uid/gid 1000)** instead of root. A **new**
named volume gets the right owner automatically. A volume (or bind-mounted folder) created by an
**older image** still holds root-owned files (`jtv.sqlite`, `config.json`, `tls-*.pem`), and the
server refuses to start with a message listing them. Fix it **once**, then start the new image:

```bash
docker stop jtv-server
# named volume (compose default; Portainer stacks prefix it, e.g. jtv_jtv-data — check `docker volume ls`)
docker run --rm -v jtv-data:/app/data alpine chown -R 1000:1000 /app/data
# bind mount instead of a volume
sudo chown -R 1000:1000 /path/to/data
```

In Portainer: stop the stack, run the `docker run … chown` line above from the host shell (or a
one-off `alpine` container in the Portainer UI with the volume mounted at `/app/data` and the
command `chown -R 1000:1000 /app/data`), then pull/redeploy the stack.

## Found automatically on your network

The app's **Self-hosted server** screen lists the JTV servers on your home network. Each server answers
on port **29180** (`GET /jtv-server`). By default that one port also serves the web page and the app,
so it's the only port to open on your LAN.

| Setting | Default | Meaning |
|---|---|---|
| `SERVER_NAME` | `JTV server` | Name shown in the app's list |
| `PORT` | `29180` | Web page + app port (older setups may keep `8080`; then also map `29180:29180` for discovery) |
| `PUBLIC_PORT` | `PORT` | The host port the app should use, if Docker maps a different one |
| `DISCOVERY_PORT` | `29180` | Discovery port; `0` turns discovery off |

Don't forward 29180 from your router to the internet.

## Reverse proxy (Cloudflare / Caddy)

`TRUST_PROXY` makes the server honour `X-Forwarded-Proto/Host/For` (and Cloudflare's `CF-Connecting-IP`),
so playlist and segment links come out as `https://your.domain/…` and rate limits see the real client IP.
The default `loopback,linklocal,uniquelocal` trusts those headers only when the request comes from a
loopback or private (10/8, 172.16/12, 192.168/16, fc00::/7) address, where cloudflared, Caddy and Docker
proxies sit; direct internet clients can't spoof them. It also accepts `true` (trust anyone), `false`,
or a list of proxy IPs/CIDRs.

Rate limits (per client IP): admin login / setup / OTP verify / `/api/credentials` 10 per minute,
OTP send 5/min, `/api/refresh` and `/api/admin/refresh` 10/min, `/playlist.m3u` 30/min, `/license` 60/min. Streaming
(`/live`, `/seg`, `/dash`, `/api/proxy`) is not limited. Access codes are masked (`code=[redacted]`,
`/dash/[redacted]/…`) in logs,
and Docker logs rotate at 3 × 10 MB.

New TV access codes must be **6–12** characters; older 4–5 character codes keep working.

## Web dashboard

- **Live TV**: every channel with what's on now, by category, with favourites (⭐, shared across all TVs).
- **Guide**: a time grid with a line at the current time, for past and coming days.
- **OTT**: films, shows and sports from the services on your Jio plan, with search. Protected videos need
  the HTTPS address, like protected channels.
- **Search**: channels and OTT together.
- **Player**: quality and audio menus, the programme list and **catch-up** (choose a past show to replay it).
- **Settings**: the Jio account, OTT logins, TVs and access codes, the playlist link, the guide source,
  colours and quality, password and HTTPS, and problem reports.

### OTT logins

The server's own Jio number is used for OTT first. Under **Settings → OTT logins** you can add more Jio
numbers, for example a family member's with a bigger plan, and choose which one each service uses. On
**Automatic** the server tries the others when one number's plan doesn't include a video. These are Jio
numbers: a SonyLIV or ZEE5 account of its own can't be added. Only the dashboard plays OTT; TV access
codes and the playlist don't open it.

## M3U playlist (external players)

Build a playlist URL under **Settings → Playlist link** with filters for **language, category, max
quality, favourites-only, EPG guide and catch-up**, then paste it into your player (or download the
`.m3u`). The same options work directly on the API:

```
http://<host>:29180/playlist.m3u?code=<accesscode>&lang=Hindi,English&group=News&quality=720&epg=1&catchup=1
```

Widevine channels are listed as Kodi-style DASH entries by default, so they play in Widevine players
(Kodi with inputstream.adaptive, TiviMate, OTT Navigator). For VLC add `drm=plain` or `drm=hide`; see
*Playlist options* below. EPG works best
with an **XMLTV** source selected.

## Local dev (Node 22+)

```bash
cd server
npm install
npm run dev            # tsx watch on :29180 (+ :8443 https)
npm run typecheck      # tsc --noEmit
npm test               # unit tests (node:test via tsx)
npm --prefix web run build   # build the web UI into web/dist
npm run build && npm start
```

## API

Dashboard/web-player endpoints use the **admin session cookie** (open when auth is disabled).
Machine/player endpoints use a **TV access code** (bearer header or `?code=`).

| Method | Path | Auth | Purpose |
|---|---|---|---|
| GET  | `/api/status` | none | Health + whether a login exists |
| GET  | `/api/setup/state` | none | First-run + auth state for the SPA |
| POST | `/api/setup` | none (first run) | Set password **or** choose no-password |
| POST | `/api/admin/login` · `/logout` | password / cookie | Dashboard session |
| GET  | `/api/admin/status` | cookie | Login state, mobile, IDs, refresh status |
| POST | `/api/login/otp/send` · `/verify` | cookie | Browser Jio OTP login |
| POST | `/api/admin/refresh` · `/logout-jio` | cookie | Refresh tokens / sign out Jio |
| GET/POST/DELETE | `/api/admin/codes…` | cookie | Manage TV access codes |
| GET/POST | `/api/admin/epg` · `/epg/refresh` | cookie | EPG source (native / XMLTV) |
| GET  | `/api/channels` | cookie | Channel list (name, logo, group, language) |
| GET  | `/api/epg/:id` | cookie | Programme guide for a channel |
| GET  | `/api/play/:id` | cookie | Manifest URL + DRM flags for the player |
| GET  | `/api/proxy` | cookie | Manifest/segment/key proxy (token injected) |
| POST | `/api/play/:id/license` | cookie | Widevine license proxy |
| GET  | `/api/ott` | cookie | OTT services on the plan, and the logins |
| POST/DELETE | `/api/ott/logins/send` · `/verify` · `/:id` | cookie | Add or remove an extra Jio number |
| PUT  | `/api/ott/services/:id/login` | cookie | Which number a service uses |
| GET  | `/api/ott/services/:id/items` · `/api/ott/search` | cookie | Browse and search |
| POST | `/api/ott/services/:id/play` | cookie | Playback address for a video |
| GET  | `/api/favorites` · `/tv/favorites` | cookie / code | Shared favourites |
| GET  | `/api/credentials` | **code** | **TVs pull the shared AuthData here** |
| GET  | `/playlist.m3u` | **code** | M3U playlist for external players |
| GET  | `/live/:id.m3u8` | **code** | Resolve + proxy a channel (HLS, quality/catch-up) |
| GET  | `/live/:id.mpd` | **code** | Rewritten Widevine DASH manifest (`drm=1` entries) |
| GET  | `/seg` | **code** | Segment/key proxy for external players |
| GET  | `/dash/:code/:id/*` | **code (in path)** | DASH segment proxy for `drm=1` entries |
| POST | `/license/:id` | **code** | Widevine license proxy for external players (raw challenge in/out, 60/min) |
| GET  | `/epg.xml` · `/epg.xml.gz` | **code** | XMLTV guide for external players (native guide streamed from `DATA_DIR/epg.xml.gz`) |
| POST | `/api/reports` | **code** | TV app uploads a crash / ANR report (redacted again on receipt) |
| GET/DELETE | `/api/admin/reports…` | cookie | Last 50 problem reports (also under Settings, Problem reports) |

### Playlist options worth knowing

- `hd=1` lists **every** Jio channel as a Widevine entry (`/live/hd.<id>.mpd`). Jio's plain stream of many
  HD channels (Colors HD and others) stops at 360p; the Widevine version goes up to 1080p. Where a
  channel's Widevine stream is dead it falls back to the plain one. Ignored with `drm=plain`/`drm=hide`.
  The web player does the same on its own when the page is https and the browser has Widevine.
- `drm=hide` leaves out channels that need Widevine (external players can't decrypt them). Jio's
  channel list has no reliable DRM flag, so the server learns it: on a channel's first live play the
  proxy checks whether Jio's non-DRM HLS works; if only the DASH does, it stores mode `drm` in the
  `stream_modes` SQLite table (`hls` otherwise). `drm=hide` hides the `drm` ones. A channel nobody has
  played yet is still listed; once a player gets the 415 from `/live` it is hidden from the next refresh.
- By default (and with `drm=1`) the same learned Widevine channels become Kodi-style DASH entries
  instead of being hidden. `drm=plain` gives the old list for VLC and other non-Widevine players:

  ```
  #KODIPROP:inputstream=inputstream.adaptive
  #KODIPROP:inputstream.adaptive.manifest_type=mpd
  #KODIPROP:inputstream.adaptive.license_type=com.widevine.alpha
  #KODIPROP:inputstream.adaptive.license_key=http://<host>:29180/license/<id>?code=<code>|Content-Type=application/octet-stream|R{SSM}|
  #EXTINF:-1 tvg-id="<id>" … ,<name>
  http://<host>:29180/live/<id>.mpd?ts=1&code=<code>
  ```

  The playlist never contains Jio tokens. `/live/<id>.mpd` returns Jio's manifest with its BaseURL
  pointed at `/dash/<code>/<id>/` (the code is in the path because players drop a BaseURL's query when
  resolving segment names); the server adds the `__hdnea__` cookie on the way to Jio's CDN.
  `/license/<id>` forwards the raw challenge to Jio's license server with the account headers, only to
  Jio hosts. A DRM channel that hasn't been learned yet stays a plain `.m3u8` entry until its first
  play (which answers 415 and learns it); refresh the playlist after that.
- The native XMLTV guide is built lazily on the first `/epg.xml` request, written through gzip straight
  to `DATA_DIR/epg.xml.gz` (never held in memory), reused after a restart and rebuilt every 6 h while
  players keep asking. `/epg.xml` is sent with `Content-Encoding: gzip` when the client accepts it.

### Upgrade notes (v2)

No manual migration. On start the server creates the `stream_modes` table, and writes
`DATA_DIR/epg.xml.gz` and `DATA_DIR/reports/` on first use. The channel list now comes from Jio's v3.1
list plus 7 allow-listed Zee regional channels from v1.4, so ~98 dead v1.4-only channels disappear
from `/playlist.m3u` and the guide.

## Layout

```
server/
├─ src/
│  ├─ config.ts            env + Jio constants
│  ├─ jio/                 auth · tokens · stream · epg · xmltvEpg · hdnea · channels · http · types
│  ├─ store/               db.ts (SQLite: credentials, favourites, codes) · settings.ts (config.json)
│  ├─ proxy/streamProxy.ts token injection, manifest rewrite, quality cap, license/key headers
│  ├─ refresh.ts           central token-refresh scheduler
│  ├─ api/                 routes.ts · play.ts (web player) · playlist.ts (M3U/API) · auth.ts
│  ├─ https.ts             self-signed cert (self-hosted HTTPS)
│  └─ server.ts            bootstrap (serves web/ + API on :29180 and :8443)
├─ web/                    React/Vite/Tailwind SPA (hls.js + Shaka), built to web/dist
├─ Dockerfile · docker-compose.yml · Caddyfile
```
