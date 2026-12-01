# Aegis Quiz: Web Edition

A static, server-less version of Aegis Quiz that anyone can play from a URL. It needs no build step, backend, accounts or API keys, so any free static host works.

## How it works

| Piece | File | Android equivalent |
| :--- | :--- | :--- |
| Hub, setup forms, live room UI | `index.html`, `styles.css`, `app.js` (UI section) | `ArenaHubScreen`, `LiveRoomScreen` |
| Authoritative room engine | `app.js` → `HostSession` | `LiveRoomViewModel` (host mode) |
| Player connection | `app.js` → `ClientSession` | `LiveRoomViewModel` (client mode) + `LocalLanClient` |
| Hero voice playback (host only) | `app.js` → `VoicePlayer`, `resolveQuoteAudio` | `HostVoicePlayer`, `DotaVoiceResolver` |
| Hero catalog | `heroes.js` (generated) | `DotaHeroCatalogPart1.kt` / `Part2.kt` |

- **Multiplayer:** The host's browser tab runs the game. Players connect to it directly over WebRTC data channels through [PeerJS](https://peerjs.com). PeerJS's free public broker only introduces the browsers to each other, and the STUN servers in `ICE_SERVERS` (`app.js`) help them find a direct path. That works when both devices are on the same home Wi-Fi.
- **Cross-network play needs TURN:** A phone on mobile data, guest/office Wi-Fi with client isolation, or strict NAT needs a TURN relay. The relays PeerJS used to bundle (`*.turn.peerjs.com`) have been shut down, so add your own: either a static entry in `ICE_SERVERS`, or a `TURN_CREDENTIALS_URL` repository secret (Settings → Secrets and variables → Actions) holding an endpoint that returns ICE servers as JSON, such as Metered Open Relay (`https://<app>.metered.live/api/v1/turn/credentials?apiKey=<key>`). The deploy workflow writes it into `config.js`; never commit it. Without one, players on those networks see a "couldn't open a connection to the host's device" message.
- **Room codes:** A room code maps to the PeerJS id `aegisquiz-v1-<CODE>`. Join links look like `https://<site>/?code=K7M9P2`.
- **No answer leaks:** During `QUESTION` the host never sends `correctIndex`, other players' picks, or score changes. Points are applied at `REVEAL`.
- **Rejoin:** Each player gets a token in `sessionStorage`. If they refresh or drop mid-match, they come back as the same player.
- **Voices:** Only the host plays audio. The browser loads clips from this site, and Android streams the same files from the GitHub Pages deployment. The browser reads lines aloud with `speechSynthesis` when a matching clip is unavailable.
- **Solo Practice** works without multiplayer networking. A locally served copy also plays its bundled voice clips without internet access.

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

## Deploy (free)

**GitHub Pages (preconfigured):** `.github/workflows/deploy-website.yml` publishes `website/` on every push to `main` that touches it. One-time setup: **Settings → Pages → Source: GitHub Actions**. The site goes live at `https://<user>.github.io/<repo>/`.

**Alternatives** (all free, no config file needed): set the publish directory to `website` and leave the build command empty.
- Netlify: drag and drop the `website` folder at app.netlify.com/drop, or connect the repo.
- Cloudflare Pages: connect the repo, output directory `website`.
- Vercel: import the repo, root directory `website`, framework "Other".
