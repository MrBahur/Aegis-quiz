# Aegis Quiz: Web Edition

A static, server-less version of Aegis Quiz that anyone can play from a URL. The site needs no build step, backend, accounts or API keys, so any free static host works. Cross-network play optionally uses a tiny Cloudflare Worker for TURN credentials (see [TURN relay proxy](#turn-relay-proxy)).

## How it works

| Piece | File | Android equivalent |
| :--- | :--- | :--- |
| Hub, setup forms, live room UI | `index.html`, `styles.css`, `app.js` (UI section) | `ArenaHubScreen`, `LiveRoomScreen` |
| Authoritative room engine | `app.js` → `HostSession` | `LiveRoomViewModel` (host mode) |
| Player connection | `app.js` → `ClientSession` | `LiveRoomViewModel` (client mode) + `LocalLanClient` |
| Hero voice playback (host only) | `app.js` → `VoicePlayer`, `resolveQuoteAudio` | `HostVoicePlayer`, `DotaVoiceResolver` |
| Hero catalog | `heroes.js` (generated) | `DotaHeroCatalogPart1.kt` / `Part2.kt` |
| Join-link QR (host lobby) | `app.js` → `qrSvg`, `assets/qr/` | none (web only) |
| Hero minimap icons | `hero-icons.js`, `assets/images/hero-minimap-icons/` (generated) | `HeroMinimapIcon`, `assets/hero-minimap-icons/` |
| TURN credentials | `../turn-proxy` (Cloudflare Worker) | not needed on a LAN |

- **Theme ("Battle HUD"):** Dark chamfered panels, Radiant green for correct / go, Dire red for wrong / leave, and gold only for rank #1, streaks and the winner. Design tokens are CSS custom properties at the top of `styles.css`. The Barlow, Barlow Condensed and JetBrains Mono fonts are bundled in `assets/fonts/` (SIL OFL 1.1), so the site needs no font CDN. The host's lobby and question screens switch to a TV layout at 1024px and wider, and players can answer with the Q / W / E / R keys. `assets/trophy.svg` is original artwork, not Valve's Aegis.
- **Join QR:** The host lobby shows a QR code of the join link (beside the room code at 1024px and wider, behind a SHOW QR button on phones). It is encoded locally with [qrcode-generator](https://github.com/kazuhikoarase/qrcode-generator) 2.0.4, bundled unmodified in `assets/qr/qr-encoder.js` (MIT, licence in `assets/qr/LICENSE-qrcode-generator.txt`), and drawn as inline SVG: dark modules on a light tile with a 4-module quiet zone, since that scans on every phone camera. No network is involved. If the host's room code changes, the QR follows. If the encoder script is blocked or fails to load, the lobby says so (and logs a console warning) instead of hiding the QR.
- **Multiplayer:** The host's browser tab runs the game. Players connect to it directly over WebRTC data channels through [PeerJS](https://peerjs.com). PeerJS's free public broker only introduces the browsers to each other, and the STUN servers in `ICE_SERVERS` (`app.js`) help them find a direct path. That works when both devices are on the same home Wi-Fi.
- **Cross-network play needs TURN:** A phone on mobile data, guest/office Wi-Fi with client isolation, or strict NAT needs a TURN relay. The relays PeerJS used to bundle (`*.turn.peerjs.com`) have been shut down, so the site asks the [TURN relay proxy](#turn-relay-proxy) for a short-lived Cloudflare TURN credential when a room is created or joined. If the proxy is unreachable or not configured, the site falls back to STUN only. Same-Wi-Fi play still works, and players on blocked networks see a "couldn't open a connection to the host's device" message.
- **Room codes:** A room code maps to the PeerJS id `aegisquiz-v1-<CODE>`. Join links look like `https://<site>/?code=K7M9P2`.
- **Room lookup:** Once 6 characters are typed, the Join screen opens a short-lived connection and sends `{ type: "probe" }`. The host replies once with `probeInfo` (`status` `LOBBY` / `IN_PROGRESS`, `playerCount`, `maxPlayers`, `hostName`), then closes it. A probe never joins or appears in the roster, carries no question data, and the host answers at most 20 per 10 s. No reply within 5 s shows "Couldn't reach the room yet", not "Room not found".
- **No answer leaks:** During `QUESTION` the host never sends `correctIndex`, other players' picks, or score changes. Points are applied at `REVEAL`.
- **Rejoin:** Each player gets a token in `sessionStorage`. If they refresh or drop mid-match, they come back as the same player.
- **Round flow:** Get ready (3 s) → question → reveal (the host taps **Show standings**) → scoreboard → next round. The scoreboard advances on its own after 5 s (3 s in Solo Practice) and shows "Next in Ns" on every screen. The host's **Next round** button skips the wait. The delay is `LEADERBOARD_MS` / `SOLO_LEADERBOARD_MS` in `app.js`, and a room can override it with `config.leaderboardMs` (`0` waits for the button).
- **Voices:** Only the host plays audio. The browser loads clips from this site, and Android streams the same files from the GitHub Pages deployment. The browser reads lines aloud only for Kez and Ringmaster, whose lines lack recordings. If another hero's clip fails to load or play, the host can tap Replay to retry it.
- The **classic Dota 2 streak announcer** plays on the host at reveal for the highest new streak milestone that round, from 2 through 10 consecutive correct answers. Three, four and five answers chain two lines: Triple Kill then Killing Spree, Ultra Kill then Dominating, and Rampage then Mega Kill. Both editions bundle the clips locally. [Dota 2 Wiki recordings](https://dota2.fandom.com/wiki/Category:Sounds_vo_announcer_killing_spree)
- **Solo Practice** works without multiplayer networking. A locally served copy also plays its bundled voice clips without internet access.

## TURN relay proxy

`../turn-proxy` is a Cloudflare Worker (free plan) that keeps the TURN key off the client. A TURN key is a long-lived secret, so it must never appear in `config.js` or anywhere else the browser can read.

```
browser ──GET /ice──▶ Worker (holds TURN key as a Worker secret)
                        │ checks Origin, rate-limits per IP
                        └─POST generate-ice-servers (ttl 3 h)──▶ Cloudflare Realtime TURN
browser ◀── { iceServers: [turn:turn.cloudflare.com…, username, credential], expiresAt }
```

- **Per-request, short-lived credentials:** Each `/ice` call mints a new TURN username and password that expires after `CREDENTIAL_TTL_SECONDS` (3 h, maximum 48 h). A leaked credential stops working on its own. The site refreshes its credential 30 minutes before expiry, so new connections to a long-running host keep working.
- **Locked down:** CORS allows only `ALLOWED_ORIGINS` (`https://mrbahur.github.io`) plus `http://localhost:<port>` and `http://127.0.0.1:<port>` (`ALLOW_LOCALHOST`). Every other origin, and requests with no `Origin`, get `403` with no CORS headers. A rate-limit binding allows 30 requests per minute per IP, and each page load uses one. Origin checks stop other websites, not scripts that fake the header, so the short TTL and the rate limit are what bound abuse.
- **Fallback:** If the Worker is down, returns an error, or takes longer than 5 s, the site uses its built-in STUN servers.
- **Cost:** Cloudflare Realtime TURN's first 1,000 GB per month are free, then $0.05/GB. A quiz sends a few kB per player, and only relayed connections count.

### Why not Metered

Metered's free tier only offers one long-lived credential. Its credential API (creating expiring credentials) returns "not available with the Free Tier", and new Metered credentials also take up to 2 minutes to start working. Cloudflare's credentials are per-request and work immediately.

### One-time setup

1. **TURN key:** Cloudflare dashboard → **Realtime → TURN Server → Create**. Note the *Turn Token ID* and *API Token*.
2. **Worker secrets:** from `turn-proxy/`, run `npm ci`, then `npx wrangler login`, then:
   ```bash
   npx wrangler secret put TURN_KEY_ID          # paste the Turn Token ID
   npx wrangler secret put TURN_KEY_API_TOKEN   # paste the API Token
   npx wrangler deploy
   ```
   Wrangler prints the Worker URL, e.g. `https://aegis-quiz-turn-proxy.<subdomain>.workers.dev`.
3. **Deploy from CI:** create a Cloudflare API token from the **Edit Cloudflare Workers** template and add repository secrets `CLOUDFLARE_API_TOKEN` and `CLOUDFLARE_ACCOUNT_ID`. `.github/workflows/deploy-turn-proxy.yml` tests the Worker on pull requests and deploys it on pushes to `main` that touch `turn-proxy/`. It never handles the TURN key.
4. **Point the site at it:** add a repository **variable** (not a secret, since the URL is public anyway) `TURN_CREDENTIALS_URL` = `https://aegis-quiz-turn-proxy.<subdomain>.workers.dev/ice`, then re-run **Deploy Website**. The workflow writes it into `config.js` and refuses URLs with a query string, so an API key can't slip back in.

To rotate the TURN key, create a new one, run the two `wrangler secret put` commands again, then delete the old key. The site needs no redeploy. To serve another domain, add it to `ALLOWED_ORIGINS` in `turn-proxy/wrangler.toml`.

### Develop and test the Worker

```bash
cd turn-proxy && npm ci && npm test          # unit tests, no network
# Local Worker with real TURN: pass the key through the environment (never a file)
TURN_KEY_ID=… TURN_KEY_API_TOKEN=… CLOUDFLARE_INCLUDE_PROCESS_ENV=true npx wrangler dev --port 8787
```

To point a local copy of the site at it, temporarily set `turnCredentialsUrl: "http://127.0.0.1:8787/ice"` in `config.js`, but don't commit that.

## Run locally

```bash
cd website && python3 -m http.server 8000
# open http://localhost:8000
```

To try multiplayer on one machine, open the host in one tab and join from another tab or a private window.

## Keep the catalog in sync

`heroes.js` is generated from the Kotlin catalog. After editing hero lines in the app, run:

```bash
node website/scripts/build-catalog.mjs
```

The deploy workflow fails if `heroes.js` is stale.

## Refresh voice assets

Follow the [sound import guide](../scripts/README.md) to download new Wiki audio and refresh the manifests used by the web and Android hosts. Then run `node website/scripts/verify-voice-audio.mjs` to confirm every quote has a valid clip.

## Refresh hero minimap icons

Answer tiles and reveal vote bars show each hero's Dota 2 minimap icon from `assets/images/hero-minimap-icons/`, using the hero id → path map in `hero-icons.js`. Every catalog hero has an icon. Ringmaster's comes from Liquipedia because the Dota 2 Wiki has none. An unknown hero, or an icon that fails to load, shows the hero's initials. To refresh the icons after a catalog change, follow the [icon import guide](../scripts/README.md#refresh-hero-minimap-icons), then run `node website/scripts/verify-hero-icons.mjs`.

## Deploy (free)

**GitHub Pages (preconfigured):** `.github/workflows/deploy-website.yml` publishes `website/` on every push to `main` that touches it. One-time setup: **Settings → Pages → Source: GitHub Actions**. The site goes live at `https://<user>.github.io/<repo>/`.

**Alternatives** (all free, no config file needed): set the publish directory to `website` and leave the build command empty.
- Netlify: drag and drop the `website` folder at app.netlify.com/drop, or connect the repo.
- Cloudflare Pages: connect the repo, output directory `website`.
- Vercel: import the repo, root directory `website`, framework "Other".
