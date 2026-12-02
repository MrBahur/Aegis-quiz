# Aegis Quiz — Dota 2 Hero Lines Trivia

**Aegis Quiz** is a Kahoot-style live multiplayer trivia app for **Dota 2 hero voice lines**, built with Kotlin and Jetpack Compose. It offers two multiplayer modes: the Android app hosts on a local Wi-Fi network, while the separate browser-based web edition can connect players across networks using WebRTC and an optional Cloudflare TURN relay. Both modes work without login or accounts.

---

## Key Features

- **Android App — Local Wi-Fi Multiplayer:** No Google Sign-In or Firebase. Android hosts and players join over the same Wi-Fi network (or the Host's mobile hotspot).
- **Play from Browser or Android App:** The Host phone runs an embedded HTTP server (`http://<host-ip>:8080`) serving a full mobile-friendly web client (`index.html`) AND a JSON API for Android devices.
- **Auto-Discovery on Android:** Nearby Android phones on the same Wi-Fi automatically see hosted rooms under **Nearby Wi-Fi Rooms** via DNS-SD/mDNS (`NsdManager`) for 1-tap joining.
- **Complete Hero Vault:** All **126 Dota 2 heroes** and **378 authentic hero lines** across Strength, Agility, Intelligence, and Universal pools (no Dota Plus chat wheel lines).
- **Automatic Host Hero Voice Playback:** As soon as a question appears on the Host screen, the Host phone automatically plays the hero's real Dota 2 voice clip (pre-fetched during the countdown), with **Replay** and **Mute/Unmute** controls and an offline spoken fallback.
- **Kahoot-Style Scoring & Killstreaks:** Speed-based points (500–1,000 pts per correct answer), streak bonuses, and classic Dota killstreak callouts (*Triple Kill → Killing Spree*, *Ultra Kill → Dominating*, *Rampage → Mega Kill*, *Unstoppable*, *Wicked Sick*, *Monster Kill*, *Godlike*, *Beyond Godlike*).

---

## Play in the Browser (Web Edition)

The `website/` folder holds a static, server-less version of the game that runs from a URL. The host's browser runs the match and players can join from other networks over WebRTC using the room code. Cross-network connections may use the optional Cloudflare TURN relay; it supplies temporary connection credentials and does not host or store the game. Same-network play can work without the relay. The Android app remains local-Wi-Fi only. Solo Practice mode is included. The site deploys to **GitHub Pages** automatically through `.github/workflows/deploy-website.yml` (one-time setup: **Settings → Pages → Source: GitHub Actions**), and it works on Netlify, Cloudflare Pages or Vercel too. See [`website/README.md`](website/README.md).

---

## Complete App Flow

```
App Launch
   │
   ▼
Arena Hub (ArenaHubScreen)
   ├──► Host a Local Room ──► Configure Match Sheet (Nickname, Rounds, Timer, Attribute Pool, Crest, Host Plays Too)
   │                              │
   │                              ▼
   │                       Host starts LocalLanWebServer (ports 8080–8090) + NsdManager mDNS broadcast
   │                              │
   └──► Join on Wi-Fi ◄───────────┘ (1-tap Nearby Wi-Fi Room OR manual IP:port entry OR open link in Browser)
           │
           ▼
    Live Room (LiveRoomScreen)
      1. LOBBY       — Shows Room Code, Local Wi-Fi URL (copy/share), and live Android + Web player roster.
                       Host taps "Start Match" (requires ≥ 1 player in lobby).
      2. GET_READY   — 3-second countdown ("INCOMING HERO LINE").
                       Host resolves the round's bundled hero voice clip in the background.
      3. QUESTION    — Displays the hero quote, live countdown bar, and 2×2 Kahoot answer tiles.
                       Host device automatically plays the hero's voice clip (with Replay & Mute bar).
                       All players lock in an answer; if everyone locks in early, Host auto-advances after 650ms.
      4. REVEAL      — Reveals the correct Dota 2 hero, title, attribute, points earned, killstreak badge,
                       and room-wide vote breakdown bars. Host can still Replay the hero voice.
      5. LEADERBOARD — Live ranked standings after each round (Host taps "Next Round").
      6. FINISHED    — Top-3 Aegis Champions podium + full match scoreboard.
```

---

## Architecture Overview

### 1. Local Wi-Fi Networking (`com.example.web` & `assets/web`)
- **`LocalLanWebServer.kt`**: Embedded `ServerSocket` HTTP server on the Host phone (binds to the first available port in `8080..8090`). Serves both the browser UI and a JSON API (wire protocol 2; the full contract is in [`app/src/main/java/com/example/web/AGENTS.md`](app/src/main/java/com/example/web/AGENTS.md)):
  - `GET /` — Serves `app/src/main/assets/web/index.html` (prefills the room code from `?code=`).
  - `GET /api/probe` — Room code, status and player count, so a guest can check the Host before joining.
  - `GET /api/state?code=XXXXXX` — Match state, timer, players and the active question. The private session token travels only in the `X-Aegis-Token` header. Nothing derived from the answer (correct hero, vote counts, other players' picks, round points, the internal quote id) is sent until `REVEAL`.
  - `POST /api/join` — Admits a player and returns a public `playerId` plus a private session `token` (used to resume after a dropped connection).
  - `POST /api/answer` — Submits a pick, bound to its match and round, to the Host's authoritative scoring engine.
  - `POST /api/leave` — Leaves the room. In the lobby the seat is freed; mid-match the player stays on the scoreboard but no longer counts as active.
- **`LanRoomDiscovery.kt`**: Uses Android's built-in `NsdManager` (`_aegisquiz._tcp.`) to advertise the Host's room and discover nearby Host rooms on the same Wi-Fi network.
- **`LocalLanClient.kt`**: Lightweight `HttpURLConnection` client used by joining Android phones to join, poll `/api/state` every 450ms, submit answers, and leave cleanly.
- **`assets/web/index.html`**: Self-contained single-file dark Dota 2 web client with zero external dependencies, matching the Android app's 2×2 tiles, vote bars, standings, and podium.

### 2. Hero Voice Audio Pipeline (`com.example.audio`)
- **`DotaVoiceResolver.kt`**: Resolves each quote to its recorded clip from the `quiz-voices.json` manifest. The APK bundles the manifest and every referenced MP3 under `assets/quiz-voices/`, so voices play offline on a hotspot; the GitHub Pages copy of the same manifest is only a fallback for a missing bundled clip. Heroes without recordings (Kez, Ringmaster) resolve to nothing and use the spoken fallback.
- **`HostVoicePlayer.kt`**: Plays the clip via Android `MediaPlayer` **on the Host device (and in Solo) only**, so the room shares one speaker. Resolves the round's clip during `GET_READY`, plays on `QUESTION`, stops on `LEADERBOARD`/`FINISHED`, supports **Replay** and **Mute/Unmute**, and falls back to on-device `TextToSpeech` when a quote has no clip or playback fails.

### 3. Quiz Engine & Curated Vault (`com.example.data.dota`)
- **`DotaHeroCatalogPart1.kt` & `DotaHeroCatalogPart2.kt`**: Static in-app catalog of all 126 Dota 2 heroes and 378 authentic hero lines.
- **`DotaQuizEngine.kt`**: Samples distinct-hero rounds by attribute filter (`ALL`, `STRENGTH`, `AGILITY`, `INTELLIGENCE`, `UNIVERSAL`) and deterministically generates 4-choice options (preferring same-attribute distractors for authentic difficulty).
- **`KahootScoring`** (in `DotaModels.kt`): Computes speed-weighted points (`500..1000`), streak bonuses (`+100` to `+300`), and Dota killstreak titles.

### 4. UI & State (`com.example.viewmodel` & `com.example.ui`)
- **`ArenaHubViewModel.kt`**: Manages local Wi-Fi room discovery (`discoveredRooms`, `isScanning`).
- **`LiveRoomViewModel.kt`**: Single ViewModel supporting both **Host Mode** (authoritative room state, `Mutex`-protected scoring, timers, LAN server, mDNS registration, `HostVoicePlayer`) and **Client Mode** (HTTP join + state polling).
- **`ArenaHubScreen.kt` & `LiveRoomScreen.kt`**: Material 3 Jetpack Compose UI styled in the Dark Dota 2 Arena palette (`#0B0E14` obsidian, `#E6B84C` Aegis gold, `#2DD4BF` Radiant teal) with bundled **Cinzel**, **Space Grotesk**, and **Inter** typography.

---

## Project Structure

```
.
├── .github/workflows/build-apk.yml       # Automated GitHub Actions debug APK builder
├── README.md                             # This file
├── AGENTS.md                             # Root guidelines for AI coding agents
├── gradle/libs.versions.toml             # Centralized Gradle version catalog
└── app/
    ├── build.gradle.kts                  # App Gradle config (AGP 9.1.1, Kotlin 2.4.21, SDK 36.1)
    └── src/main/
        ├── AndroidManifest.xml           # Permissions (INTERNET, Wi-Fi state, multicast) + cleartext LAN HTTP
        ├── assets/web/index.html         # Self-contained browser player client
        ├── res/
        │   ├── font/                     # Bundled cinzel.ttf, space_grotesk.ttf, inter.ttf
        │   ├── drawable/                 # Arena banner & emblem artwork
        │   └── values/strings.xml        # All user-facing UI strings
        └── java/com/example/
            ├── MainActivity.kt           # Entry point & Hub ↔ LiveRoom shell
            ├── audio/                    # DotaVoiceResolver.kt, HostVoicePlayer.kt, AGENTS.md
            ├── data/
            │   ├── dota/                 # DotaModels, HeroCatalog Part 1 & 2, DotaQuizEngine
            │   └── local/                # LocalRoomModels.kt (RoomStatus, LocalPlayer, LocalRoomState)
            ├── ui/
            │   ├── components/           # ArenaComponents.kt (Kahoot tiles, countdown, podium, crests)
            │   ├── screens/              # ArenaHubScreen.kt, LiveRoomScreen.kt
            │   └── theme/                # Color.kt, Type.kt, Theme.kt
            ├── viewmodel/                # ArenaHubViewModel.kt, LiveRoomViewModel.kt
            └── web/                      # LocalLanWebServer.kt, LocalLanClient.kt, LanRoomDiscovery.kt, AGENTS.md
```

---

## Building & Installing the APK

### Option 1: GitHub Actions (No Android Studio Needed)
Every push to GitHub automatically triggers `.github/workflows/build-apk.yml` (JDK 21 + Android SDK 36.1 + Gradle 9.3.1) with **no secrets required**:
1. Open your GitHub repository → **Actions** tab.
2. Click the latest **Build Debug APK** workflow run.
3. Scroll to **Artifacts** and download **`aegis-quiz-debug-apk`**.
4. Unzip and install `app-debug.apk` on your Android phone (enable *Install unknown apps* if prompted).

### Option 2: Local Build
Requires **JDK 21**, **Android SDK (API 36.1)**, and **Gradle 9.3.1**:
```bash
gradle :app:assembleDebug
```
The APK is generated at `app/build/outputs/apk/debug/app-debug.apk`.

---

## Local Wi-Fi Play Tips

- Ensure the Host phone and all players (phones or laptops) are connected to the **same Wi-Fi network** (or connected to the Host's mobile hotspot).
- If a router blocks mDNS auto-discovery, Android players can tap **Join on Wi-Fi** and type the Host's IP and port shown in the lobby (e.g., `192.168.1.5:8080`).
- Browser players need **zero app installation**—just open the Host's link in Chrome or Safari.
- The Host device needs internet access only to stream the authentic Dota 2 hero voice MP3 clips; if offline, it automatically falls back to speaking the quote via Android Text-to-Speech.
