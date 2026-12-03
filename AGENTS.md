# AGENTS.md — Aegis Quiz Engineering Guide

This guide provides essential architectural context, product invariants, and build rules for AI agents modifying **Aegis Quiz**.

Sub-module guides with domain-specific details:
- Audio subsystem: `app/src/main/java/com/example/audio/AGENTS.md`
- Local Wi-Fi networking & browser client: `app/src/main/java/com/example/web/AGENTS.md`
- Static web edition (hosted on GitHub Pages): `website/README.md`

---

## 1. Product Invariants (Do Not Violate)

1. **100% Local Wi-Fi, Zero Login:**
   - Do **not** re-introduce Google Sign-In, Firebase Auth, Firebase Firestore, or Match History unless the user explicitly asks for them.
   - The app must launch directly into `ArenaHubScreen` with zero authentication gates and zero external API keys/secrets required to build or run.
2. **Authentic Hero Lines Only (No Dota Plus Chat Wheel):**
   - `DotaHeroCatalogPart1.kt` and `DotaHeroCatalogPart2.kt` cover all 126 Dota 2 heroes with authentic hero voice lines only.
   - Each line must be the verbatim Dota 2 Wiki transcript of one of that hero's own `Vo_*` recordings, so it maps to a hosted clip. Paraphrased or invented lines have no clip and fall back to text-to-speech. Kez and Ringmaster are the only exception, because the Wiki has no recordings for them.
   - Never add Dota Plus chat wheel lines or AI-generated quotes.
3. **Host-Only Hero Voices, Per-Player Streak Announcer:**
   - Hero voice clips (`HostVoicePlayer`) must play **only on the Host device** (`isHost == true`) when entering `RoomStatus.QUESTION` (pre-fetched during `RoomStatus.GET_READY`). Never play hero voice lines on client phones or browsers (causes room echo).
   - Streak announcer cues are per player: at `RoomStatus.REVEAL`, each device plays only the streak of the player using it (`KillstreakAnnouncer` on Android clients, `/announcer/*.mp3` on the LAN browser page, `StreakAnnouncer` on web players). The Host plays its own streak only when the host is playing, never another player's. A silent match (`soundOn == false`) plays no cue on any device.
4. **Browser Parity:**
   - Any change to game phases, scoring, or `/api/*` JSON fields in `LocalLanWebServer.kt` must remain compatible with **both** `LocalLanClient.kt` (Android clients) and `app/src/main/assets/web/index.html` (browser players).

5. **Web Edition Parity:**
   - `website/heroes.js` is generated from the Kotlin catalog. Re-run `node website/scripts/build-catalog.mjs` after any catalog change (the Pages deploy fails if it is stale).
   - After a catalog change, also run `python3 scripts/download-voice-audio.py` and `node website/scripts/verify-voice-audio.mjs`. The Pages deploy fails if any quote lacks a valid clip.
   - The web host must never send `correctIndex`, other players' picks, or score changes while `status == QUESTION`, and only the host tab plays hero voice audio. Each player tab plays only its own streak cue.
   - Web players treat the host as untrusted: every host message passes `website/peer-schema.js` before it is stored or rendered, and peer text is rendered escaped (never raw into `innerHTML`). If you change what the host sends, update `peer-schema.js` and run `node --test website/tests/*.test.mjs`. A new external script or service must be added to the CSP in `website/index.html`.

6. **Local Hero Minimap Icons:**
   - Hero choices show the hero's Dota 2 Wiki minimap icon (a custom icon when the Wiki has one), never geometric shapes. Liquipedia (`LIQUIPEDIA_FILES` in the importer) is used only when the Wiki has no icon, currently for Ringmaster. Unknown heroes, and heroes without an icon, show initials.
   - After a catalog change, run `python3 scripts/download-hero-icons.py` and `node website/scripts/verify-hero-icons.mjs --online`. The importer writes the website icons, `website/hero-icons.js` and the APK copies in `app/src/main/assets/hero-minimap-icons/`, and the Pages and APK workflows fail if they drift. See `scripts/README.md`.

---

## 2. Architecture & Ownership Map

| Layer | Path | Responsibility |
| :--- | :--- | :--- |
| Entry & Routing | `app/src/main/java/com/example/MainActivity.kt` | Root Compose shell toggling `ArenaHubScreen` ↔ `LiveRoomScreen` via `RoomSessionConfig` |
| Dota Catalog & Rules | `app/src/main/java/com/example/data/dota/` | 126 heroes, 378 quotes, deterministic question generator (`DotaQuizEngine`), `KahootScoring` |
| Local Room Models | `app/src/main/java/com/example/data/local/LocalRoomModels.kt` | Pure Kotlin `RoomStatus`, `ClientType`, `LocalPlayer`, `LocalRoomState`, `DiscoveredLanRoom`, `RoomSessionConfig` |
| Local Wi-Fi Stack | `app/src/main/java/com/example/web/` | `LocalLanWebServer` (Host HTTP server), `LocalLanClient` (Android HTTP client), `LanRoomDiscovery` (`NsdManager` mDNS) |
| Browser Client | `app/src/main/assets/web/index.html` | Single-file HTML/CSS/JS web client served by `LocalLanWebServer` |
| Hero Minimap Icons | `app/src/main/java/com/example/data/dota/HeroMinimapIcons.kt`, `ui/components/HeroMinimapIcon.kt` | Bundled `assets/hero-minimap-icons/<heroId>.png` index and the Compose icon badge with an initials fallback |
| Hero Voice Audio | `app/src/main/java/com/example/audio/` | `DotaVoiceResolver` (hosted `quiz-voices.json` manifest resolver), `HostVoicePlayer` (`MediaPlayer` + `TextToSpeech` fallback) |
| State Management | `app/src/main/java/com/example/viewmodel/` | `ArenaHubViewModel` (mDNS scanning), `LiveRoomViewModel` (authoritative Host engine + Client polling) |
| Web Edition | `website/` | Static, server-less port: host browser runs the engine (`HostSession`), players join over WebRTC (PeerJS). `heroes.js` is generated from the Kotlin catalog via `node website/scripts/build-catalog.mjs` |
| TURN Proxy | `turn-proxy/` | Cloudflare Worker that keeps the TURN key server-side and returns short-lived Cloudflare Realtime TURN credentials to the web edition (`GET /ice`). Secrets are Worker secrets only. See `website/README.md` → "TURN relay proxy" |
| UI & Theme | `app/src/main/java/com/example/ui/` | Material 3 Dark Dota 2 Arena theme (`Color.kt`, `Type.kt`, `Theme.kt`), `ArenaComponents.kt`, `ArenaHubScreen.kt`, `LiveRoomScreen.kt` |

---

## 3. Build, Toolchain & CI Rules

- **Toolchain:** AGP `9.1.1`, Kotlin `2.4.21`, JDK `21`, Gradle `9.3.1`, `compileSdk 36.1`, `minSdk 24`, `targetSdk 36`.
- **Do NOT modify:**
  - `signingConfigs` (`release` and `debugConfig`) or `buildTypes` signing assignments in `app/build.gradle.kts`.
  - `debug.keystore` or `debug.keystore.base64`.
  - `compileSdk`, `targetSdk`, `minSdk`, or AGP/Kotlin versions in `gradle/libs.versions.toml`.
  - `metadata.json` (`MAJOR_CAPABILITY_SERVER_SIDE_GEMINI_API` must remain intact; keep `name` synced with `app_name` in `strings.xml`).
- **Never create `local.properties`:** The environment provides `ANDROID_SDK_ROOT` automatically.
- **Gradle commands:** Use `gradle` (not `./gradlew`), e.g.:
  - Build debug APK: `gradle :app:assembleDebug`
  - Run unit/Robolectric tests: `gradle :app:testDebugUnitTest`
- **APK Size:** Keep unused dependencies in `app/build.gradle.kts` commented out (Firebase/Auth/Room/Retrofit are intentionally commented out).
- **Website deploys:** `.github/workflows/deploy-website.yml` publishes production (GitHub Pages) **only from `main`**; the Android app streams voice clips from it. Test other branches with `.github/workflows/deploy-website-staging.yml` (manual, Cloudflare Pages previews, staging PeerJS prefix). Never make a non-`main` ref publish to GitHub Pages. See `website/README.md` → "Staging deploys".
- **CI Workflow:** `.github/workflows/build-apk.yml` uses `ubuntu-latest` pre-installed Android SDK (`sdkmanager` directly, **not** deprecated `android-actions/setup-android@v3`). Keep it secret-free.

---

## 4. Kotlin & Jetpack Compose Conventions

- **Design System:** Material Design 3 with Dark Dota 2 Arena tokens from `com.example.ui.theme` (`ObsidianBg`, `ForgedSlate`, `IronCharcoal`, `AegisGold`, `RadiantTeal`, `DireEmber`, `IvoryPrimary`, `MistSecondary`). Avoid hardcoded hex colors in screens.
- **Strings:** Put all user-facing text in `app/src/main/res/values/strings.xml` with descriptive `snake_case` keys.
- **Accessibility & Testing:**
  - Minimum `48.dp` touch targets on interactive elements.
  - Non-null `contentDescription` on meaningful `Icon`/`Image`/`IconButton` composables (`null` only when purely decorative).
  - Add `Modifier.testTag("snake_case_name")` to all primary interactive controls.
- **Navigation & Back Handling:** `LiveRoomScreen` uses custom state switching in `MainActivity.kt` and **must** retain `BackHandler` to prompt/cleanly close the room and release `LocalLanWebServer` + `HostVoicePlayer`.
- **Concurrency:** Always mutate Host room/player state inside `stateMutex.withLock` in `LiveRoomViewModel` because LAN HTTP handlers run on `Dispatchers.IO` concurrently with UI actions and phase timers.
- **Permissions:** Only normal install-time permissions (`INTERNET`, `ACCESS_NETWORK_STATE`, `ACCESS_WIFI_STATE`, `CHANGE_WIFI_MULTICAST_STATE`) and `android:usesCleartextTraffic="true"` (for local LAN HTTP). Do not add dangerous runtime permissions unless required by a new user-requested feature.
