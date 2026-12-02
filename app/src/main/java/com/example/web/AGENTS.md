# AGENTS.md — Local Wi-Fi Networking & Browser Client (`com.example.web`)

This package powers 100% local Wi-Fi multiplayer for **both** Android app clients and browser clients (Chrome/Safari on the same Wi-Fi).

## Files

- **`LocalLanWebServer.kt`**: Embedded `ServerSocket` HTTP/1.1 server running on the Host phone (ports `8080..8090`).
- **`LocalLanClient.kt`**: Lightweight `HttpURLConnection` client used by joining Android devices.
- **`LanRoomDiscovery.kt`**: Android `NsdManager` DNS-SD/mDNS broadcaster (Host) and scanner (Hub).
- **Paired Asset:** `app/src/main/assets/web/index.html` (must stay in sync with `LocalLanWebServer.kt`).

## HTTP API Contract (Host Server)

All JSON responses include `"ok": true|false` and `"error"` on failure.

| Method & Path | Consumer | Request / Query | Response |
| :--- | :--- | :--- | :--- |
| `GET /` or `/index.html` | Browser | Optional `?code=XXXXXX` | `text/html` (`assets/web/index.html`) |
| `GET /api/state` | Android & Browser | Optional `?code=XXXXXX&playerId=...` | `{ ok, code, hostUid, hostName, status, roundCount, timeLimitSec, attributeFilter, hostParticipating, currentQuestionIndex, remainingMs, answeredCount, players[], voteCounts[], question? }`. `question` has `quote`, `choices[]` (names), `choiceIds[]` (hero ids) and `choiceIcons[]` (icon URL or `null`) |
| `GET /hero-minimap-icons/<heroId>.png` | Browser | none | `image/png` from the APK's `assets/hero-minimap-icons/`, cacheable for a day; `404` for unknown ids |
| `POST /api/join` | Android & Browser | `{ code?, displayName, avatarKey, clientType? }` | `{ ok, playerId, roomCode }` |
| `POST /api/answer` | Android & Browser | `{ code, playerId, roundIndex, answerIndex }` | `{ ok }` |
| `POST /api/leave` | Android | `{ code, playerId }` | `{ ok }` |

## Critical Invariants

1. **No Answer Leaks:** `buildStateJson` in `LocalLanWebServer.kt` must **never** include `correctIndex`, `correctHeroName`, `correctHeroTitle`, or `correctHeroAttribute` while `status == RoomStatus.QUESTION`. Only emit them in `REVEAL`, `LEADERBOARD`, and `FINISHED`.
2. **Thread Safety:** `LocalLanWebServer` handles every incoming HTTP socket on `Dispatchers.IO`. Every state mutation delegated via `LanBridgeDelegate` must acquire `stateMutex` in `LiveRoomViewModel`.
3. **Cleartext LAN HTTP:** `AndroidManifest.xml` must keep `android:usesCleartextTraffic="true"` so `LocalLanClient` can talk to `http://192.168.x.x:8080` on Android 9+.
4. **mDNS Naming Format:** `LanRoomDiscovery` advertises service type `_aegisquiz._tcp.` with service name `Aegis_<ROOMCODE>_<HostName>`. If you change the prefix or delimiter, update `parseServiceName()` in the same file.
5. **Graceful Disconnects:** `LiveRoomViewModel` polls `/api/state` every `450ms` in client mode and tolerates up to 9 consecutive transient Wi-Fi glitches before showing a fatal disconnect error (unless the Host explicitly returns `"Room is no longer active."`).
6. **Keep `index.html` Self-Contained:** Do not add external CDN scripts or CSS links to `app/src/main/assets/web/index.html`; browser players must be able to load the page on an isolated local Wi-Fi/hotspot without internet access. Hero icons come from the Host's own `/hero-minimap-icons/` route for the same reason.
