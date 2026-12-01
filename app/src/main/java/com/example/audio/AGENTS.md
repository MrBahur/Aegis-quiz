# AGENTS.md — Hero Voice Audio Subsystem (`com.example.audio`)

This directory implements automatic Dota 2 hero voice playback on the **Host** device.

## Files

- **`DotaVoiceResolver.kt`**: Fetches hero response pages from MediaWiki APIs and resolves a direct HTTPS `.mp3`/`.ogg` audio URL for a given `(quoteId, heroName, quoteText)`.
- **`HostVoicePlayer.kt`**: Lifecycle-managed audio controller exposing `state: StateFlow<HostVoiceUiState>` (`VoicePlaybackStatus`: `IDLE`, `LOADING`, `PLAYING_HERO_VOICE`, `PLAYING_SPOKEN_FALLBACK`, `READY`, `MUTED`).

## Current Resolution Pipeline

1. Checks in-memory `resolvedQuoteCache` and `failedQuotes`.
2. Fetches `<Hero_Name>/Responses` wikitext via MediaWiki `action=parse&prop=wikitext&redirects=1&format=json`:
   - Primary: `https://dota2.fandom.com/api.php`
   - Fallback: `https://liquipedia.net/dota2/api.php`
3. Extracts audio filenames and trailing transcripts matching `<sm2>file.mp3</sm2>` or `{{sm2|file.mp3}}`.
4. Matches the displayed quote using contraction-normalized Dice token overlap + substring boost (`threshold >= 0.45`). Non-verbal heroes (`io`, `marci`, `phoenix`, `primal beast`) pick a deterministic non-death clip.
5. Resolves the direct CDN URL via `action=query&titles=File:<name>&prop=imageinfo&iiprop=url` (falling back to `Special:FilePath/<name>`).
6. Streams via Android `MediaPlayer` with an explicit `User-Agent` header in `setDataSource(context, uri, headers)`.
7. Falls back to Android `TextToSpeech` (`Locale.US`) if offline, unresolvable, or if `MediaPlayer` fires `onError`.

## Rules & Gotchas for Agents Modifying Audio

- **Host-Only Rule:** `HostVoicePlayer` must only be triggered when `isHostMode == true` inside `LiveRoomViewModel`.
- **Pre-fetch Timing:** Always call `prefetch(...)` during `RoomStatus.GET_READY` (3s window) so `playQuestionVoice(...)` hits memory cache immediately on `RoomStatus.QUESTION`.
- **Do Not Permanently Cache Network Errors:** Only add a `quoteId` to `failedQuotes` when the wiki page loaded successfully and no audio entry matched—never on network timeout/offline errors, so tapping **Replay** recovers after reconnecting.
- **Lifecycle Cleanup:** `MediaPlayer` and `TextToSpeech` hold native resources. Ensure `stop()` runs on `LEADERBOARD`/`FINISHED`/leave and `release()` always runs in `LiveRoomViewModel.onCleared()`.
- **Improving Real-Voice Match Rate (Known Opportunity):**
  - If asked to raise the real-voice match rate toward ~100%, consider:
    1. Supporting Liquipedia's `{{Audio|file=...}}` / `[[File:...|...]]` templates in addition to `<sm2>`.
    2. Allowing `DotaVoiceResolver` to return a verified `(transcript, mp3Url)` pair directly from the hero's wiki `/Responses` page during `GET_READY` so the displayed question text always matches a real playable hero audio file.
    3. Handling `.ogg` / `.mp3` redirects cleanly (e.g., downloading small ~40KB audio clips to `context.cacheDir` with `HttpURLConnection` following redirects before feeding the local file descriptor to `MediaPlayer`).
