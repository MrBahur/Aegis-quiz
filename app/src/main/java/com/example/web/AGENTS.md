# AGENTS.md — Local Wi-Fi Networking & Browser Client (`com.example.web`)

This package powers 100% local Wi-Fi multiplayer for **both** Android app clients and browser clients (Chrome/Safari on the same Wi-Fi).

## Files

- **`LocalLanWebServer.kt`**: Embedded `ServerSocket` HTTP/1.1 server running on the Host phone (ports `8080..8090`).
- **`LanHttpRequest.kt`**: Bounded HTTP/1.x request reader (`LanHttpRequestReader`, capturing lowercase headers) and listener limits (`LanHttpLimits`).
- **`LanProtocolValidator.kt`**: Bounded, phase-aware JSON validator mirroring `website/peer-schema.js` plus LAN URL parser (`parseLanAddress`).
- **`LocalLanClient.kt`**: Lightweight `HttpURLConnection` client used by joining Android devices (`probeRoom`, `joinRoom`, `fetchState`, `submitAnswer`, `leaveRoom`).
- **`LanRoomDiscovery.kt`**: Android `NsdManager` DNS-SD/mDNS broadcaster (Host) and scanner (Hub).
- **Paired Asset:** `app/src/main/assets/web/index.html` (must stay in sync with `LocalLanWebServer.kt`).

## HTTP API Contract (Host Server, protocol 2)

All JSON responses include `"ok": true|false`, plus `"error"` and a `"reason"` on failure: `removed` (403), `closed` / `wrong_room` (404), `session_expired` / `unauthorized` (401), `full` / `started` / `invalid` (400), `stale_match` / `stale_round` / `closed_round` / `time_up` (409 from `/api/answer`), `forbidden` (403, cross-origin write), `rate_limited` (429), `busy` (503).

| Method & Path | Consumer | Request | Response |
| :--- | :--- | :--- | :--- |
| `GET /` or `/index.html` | Browser | Optional `?code=XXXXXX` | `text/html` with `Content-Security-Policy` (`connect-src 'self'`, `media-src 'self' data:`), `nosniff`, `no-referrer` |
| `GET /api/probe` | Android & Browser | none (20 per 10 s) | `{ ok, protocol, code, status: LOBBY\|IN_PROGRESS, playerCount, maxPlayers, hostName }` |
| `GET /api/state` | Android & Browser | `?code=XXXXXX`; token only in the `X-Aegis-Token` header | see "State snapshot" |
| `GET /hero-minimap-icons/<heroId>.png` | Browser | none | `image/png` from the APK's `assets/hero-minimap-icons/`; `404` for unknown ids |
| `GET /announcer/<name>.mp3` | Browser | optional single `Range: bytes=a-b` | `audio/mpeg` streak cue from `res/raw` (`KillstreakAnnouncer` names), `206` for a range; `404` for any other name |
| `POST /api/join` | Android & Browser | `{ protocol: 2, code, displayName, avatarKey, clientType }`; resume token in `X-Aegis-Token` | `{ ok, protocol, playerId, token, roomCode, matchGeneration }` |
| `POST /api/answer` | Android & Browser | `{ protocol: 2, code, roundIndex, answerIndex, matchGeneration }` + `X-Aegis-Token` | `{ ok }` |
| `POST /api/leave` | Android & Browser | `{ protocol: 2, code }` + `X-Aegis-Token` | `{ ok }` |

- **Identity:** `playerId`/`uid` is public and never authorizes anything. Only the private `token` does. Tokens are never read from a query string. A token the Host no longer knows (or whose lobby seat was freed) gets `401 session_expired`, never an anonymous view.
- **Integers and booleans are strict:** `"1"`, `1.5` or `"true"` are rejected with `400 invalid`, never coerced. `answerIndex` must be `0..3`.
- **No CORS:** the server sends no `Access-Control-*` headers and answers no preflight. A `POST` whose `Origin` doesn't match `http://<Host header>` gets `403 forbidden`. Native clients send no `Origin`.
- **Old APKs (protocol 1):** a join with no `protocol` field and `clientType: "ANDROID"` is a protocol-1 client that only knows one `playerId`. The Host returns the private token *as* its `playerId`, accepts it back from `?playerId=` (state) and body `playerId` (answer, leave) only when no `protocol` field or header token is present, and shows that client its own roster entry under that id. Every other client only ever sees the public uid. Clients that send `clientType: "APP"` with a header token (the a42ba34 build) need no special path.

### State snapshot

`{ ok, protocol, code, hostUid, hostName, hostParticipating, soundOn, status, roundCount, timeLimitSec, attributeFilter, currentQuestionIndex, matchGeneration, remainingMs, phaseMs, answeredCount, activeCount, maxPlayers, players[], voteCounts?, question? }`

- `roundCount` is the number of sampled rounds and `currentQuestionIndex` is always `< roundCount`.
- `soundOn` is `false` in a silent match, and clients then skip their own streak cue. It is optional (older hosts omit it, meaning `true`) but must be a strict boolean when present.
- Each player: `{ uid, displayName, avatar, avatarKey, clientType, score, streak, bestStreak, correctCount, connected, answered, rank?, prevRank?, lastRoundIndex, lastAnswerIndex, ... }`. `avatarKey` duplicates `avatar` for older clients.
- **Ranks:** after the first reveal the Host publishes `rank` (1..n) and `prevRank` (rank before the latest reveal) using `PlayerRanking`: score desc, correct answers desc, lowercased name by UTF-16 code unit, then uid. Clients show that order and movement as-is and only fall back to the same policy for older hosts or a rank list that isn't a permutation of 1..n. `app/src/test/resources/fixtures/rank-ties.json` is shared by the Kotlin and browser tests.
- `answeredCount`/`activeCount` come from one roster: during `QUESTION` the active players (participating host plus connected guests that haven't left); after the reveal, active players plus anyone whose answer was recorded.
- `question` is present in `QUESTION` and `REVEAL`: `{ quote, choices[4], choiceIds[4], choiceIconUrls[4] (null for heroes without an icon), choiceIcons }`. **It has no `id`:** the internal quote id names the speaking hero.
- **Answer data is omitted, not zeroed, before `REVEAL`.** `voteCounts`, `question.correctIndex`/`correctHeroName`/`correctHeroTitle`/`correctHeroAttribute` and the per-player result fields (`lastAnswerCorrect`, `lastRoundPoints`, `lastAnswerMs`, `lastStreakBroken`, `lastBasePoints`, `lastSpeedPoints`, `lastStreakPoints`) only appear in `REVEAL` (`voteCounts`) or `REVEAL`/`LEADERBOARD`/`FINISHED` (the rest). In `QUESTION` a player's `lastRoundIndex` only says whether they answered, and `lastAnswerIndex` is `-1` except for the authenticated requester's own pick.

### Invite address

`start()` returns the bound port and an invite base URL built from `selectLanIpv4`: a private IPv4 address on a Wi-Fi/hotspot interface (`wlan`, `swlan`, `ap`, `softap`, ...), else USB/Ethernet tethering. Cellular (`rmnet`, `ccmni`, ...), VPN (`tun`, `ppp`, `ipsec`), loopback and link-local addresses are never used. With no fitting address the lobby shows `lan_invite_unavailable` and no QR code, never `127.0.0.1`. The Host re-checks the address every few seconds. `QrCodeEncoderTest` keeps the QR encoder identical to ZXing's reference encoder, and `LanProtocolValidatorTest` decodes the QR for invite URLs.

## Listener Limits

Defaults live in `LanHttpLimits` (`LanHttpRequest.kt`). Every refusal is JSON `{ ok: false, error }` with `Connection: close`.

| Limit | Default | Over the limit |
| :--- | :--- | :--- |
| Request line | 2 KiB | `414` |
| One header line / all headers / header count | 4 KiB / 16 KiB / 64 | `431` |
| Request body (`Content-Length`) | 16 KiB | `413`. Chunked bodies get `411`, a bad `Content-Length` gets `400` |
| Silence while reading a request | 5 s | `408` |
| Whole connection, accept to close | 15 s | socket closed |
| Sockets served at once | 64 | `503` (`reason: busy`) with `Retry-After: 1`. At most 8 rejections run at once (each drains ≤ 8 KiB for ≤ 250 ms); beyond that the socket is closed straight away |
| `/api/probe` burst | 20 requests / 10 s | `429` with `Retry-After: 2` |
| Players in a room (host included) | 40 (`MAX_ROOM_PLAYERS`, same as the web edition) | `/api/join` returns `{ ok: false, error: "This room is full." }` |

Malformed request lines, headers or query strings get `400`, and a failure while building a response gets `500`. Each connection's failures stay inside `serveConnection`, which rethrows only `CancellationException`, so one bad client never stops the accept loop. A transient `accept()` failure backs off 50 ms and keeps hosting. A socket is registered before its handler is launched and released in `invokeOnCompletion`, so `stop()` (which closes the listener and every active or rejecting socket, because blocking socket I/O ignores coroutine cancellation) also frees connections whose handler never started.

## Critical Invariants

1. **Private Round Results Until Reveal:** During `RoomStatus.QUESTION`, `buildStateJson` must **never** emit the question `id`, `correctIndex`, `correctHeroName`, `correctHeroTitle`, `correctHeroAttribute`, `voteCounts`, other players' picks, correctness, answer time, or current-round points. Only aggregate `answeredCount`/`activeCount`, per-player `answered`, and the authenticated requester's own `lastAnswerIndex` are visible until `REVEAL`.
2. **Private Token Separation:** Public roster IDs (`player.uid`) are broadcast to everyone, whereas private session `token`s (header only) authorize `/api/answer`, `/api/leave`, the requester's own pick in `/api/state`, and resume via `/api/join`. Kicking a player revokes their token and returns `403` with `reason: "removed"`. Tokens are stored in the `aegis_quiz_sessions` prefs file, which `backup_rules.xml` and `data_extraction_rules.xml` exclude.
3. **Thread Safety:** `LocalLanWebServer` handles every incoming HTTP socket on `Dispatchers.IO`. Every state mutation delegated via `LanBridgeDelegate` must acquire `stateMutex` in `LiveRoomViewModel`.
4. **Cleartext LAN HTTP:** `AndroidManifest.xml` must keep `android:usesCleartextTraffic="true"` so `LocalLanClient` can talk to `http://192.168.x.x:8080` on Android 9+.
5. **mDNS Naming Format:** `LanRoomDiscovery` advertises service type `_aegisquiz._tcp.` with service name `Aegis_<ROOMCODE>_<HostName>`. If you change the prefix or delimiter, update `parseServiceName()` in the same file.
6. **Presence, Disconnects & Reconnects:** An explicit leave, inactivity and a rejoin are separate. Leave revokes the token (lobby: seat freed; mid-match: kept on the scoreboard, never counted active again). A guest silent for `STALE_PLAYER_MS` is inactive: in the lobby its seat is freed (the token can rejoin while there is room), mid-match it stops counting until its next authenticated request. Client mode polls every `450ms`, retries up to 5 transient failures, rejoins with the room-scoped token at most twice on `session_expired` or a missing own entry, and stops on `removed`, `closed`, `wrong_room` or an incompatible protocol, clearing stored credentials on every terminal exit.
7. **Keep `index.html` Self-Contained:** Do not add external CDN scripts or CSS links to `app/src/main/assets/web/index.html`; browser players must be able to load the page on an isolated local Wi-Fi/hotspot without internet access. Hero icons come from the Host's own `/hero-minimap-icons/` route for the same reason.
8. **Host Actions Bind to Their Phase:** Host buttons (`startMatch`, `revealAnswer`, `showStandings`, `nextRound`, `kickPlayer`, `rematch`) capture the visible match generation, round and status and do nothing if the room has moved on, so a double tap can't skip a phase. Answers must carry their `matchGeneration` and `roundIndex` and arrive before the Host's monotonic deadline (`time_up` otherwise). The fast reveal re-checks that every active player has answered when it fires.
9. **Browser Page Rules (`assets/web/index.html`):** One join request at a time. Typed name/code drafts live in state, so re-renders and probe replies never drop them. A probe reply only updates the banner and is ignored if a newer probe started. Every host reply passes the page's `sanitizeSnapshot`/`parseJoinReply` (the same rules as `LanProtocolValidator`) and all peer text is escaped. The token lives in `sessionStorage`, scoped to host and room. A refresh that can't reach the Host keeps it and offers Retry. `node --test app/src/test/web/*.test.mjs` runs the real page in a `vm` harness. CI runs it in `build-apk.yml`.
