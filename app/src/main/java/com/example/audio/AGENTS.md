# AGENTS.md — Hero Voice Audio Subsystem (`com.example.audio`)

This directory implements automatic Dota 2 hero voice playback on the **Host** device and in **Solo Practice**.

## Playback

- At build time, the `:app:syncQuizVoiceAssets` Gradle task in `app/build.gradle.kts` stages `website/assets/audio/quiz-voices.json` and only the MP3 files referenced by that manifest into the APK under `assets/quiz-voices/` (excluding unreferenced clips such as `dota-plus`).
- `DotaVoiceResolver.kt` loads the bundled `quiz-voices/quiz-voices.json` manifest first and resolves recorded lines to `ResolvedHeroVoice.BundledAsset` so hero voice playback works offline on a phone hotspot with zero internet. It returns `null` immediately for unrecorded heroes (such as `kez` and `ringmaster`), and only falls back to remote GitHub Pages URLs if a bundled clip is absent.
- `HostVoicePlayer.kt` exposes playback state through `StateFlow<HostVoiceUiState>`, plays bundled clips directly from `AssetManager` (`AssetFileDescriptor`, with cache-file fallback if compressed) via `MediaPlayer`, and falls back to Android `TextToSpeech` with a distinct spoken-fallback status when a quote has no recorded clip or playback fails.
- The build-time importer and shared asset documentation are in `scripts/download-voice-audio.py` and `scripts/README.md`.

## Rules & Gotchas for Agents Modifying Audio

- **Host & Solo Rule:** `HostVoicePlayer` must only be triggered when `isHostMode == true` (including Solo Practice) inside `LiveRoomViewModel` — joining LAN clients stay silent so the room shares one speaker.
- **Silent Matches:** The Host and Solo setup sheets have a "Hero Voices" switch (`soundEnabled` on `RoomSessionConfig.HostSession`/`SoloSession`). When it is off, `HostVoicePlayer` is created with `soundOff = true`: questions and killstreak cues stay silent for the whole match, `replay()`/`toggleMute()` do nothing, and `HostVoiceUiState.soundOff` hides `HostVoiceControlBar`. Sound can't be turned on mid-game. The web edition mirrors this with `soundOn` on the `HostSession` config (`VoicePlayer.soundOff`).
- **Mute vs. Silent Match:** The in-match Mute control (`toggleMute()`) silences hero voice lines only. Killstreak announcer cues still play while muted, and pressing Mute during a cue doesn't cut it (Android keeps the cue on its own `announcerPlayer`; the web `VoicePlayer` tracks `cueActive`). Only `soundOff` suppresses the announcer. Covered by `HostVoicePlayerAnnouncerTest` and `website/tests/announcer-mute.test.mjs`.
- **Pre-fetch Timing:** `LiveRoomViewModel` calls `voicePlayer.stop()` then `prefetch(quoteId, quote)` on entering `RoomStatus.GET_READY`, so `playQuestionVoice(...)` uses the resolved clip immediately on `RoomStatus.QUESTION`. `prefetch()` with no arguments only warms the manifest at room creation.
- **Stale Callbacks:** Every `stop()`/new playback bumps a generation counter. `MediaPlayer` and TTS callbacks check both the generation and the player instance before touching state, so a late `onPrepared`/`onCompletion` from the previous round can't start or report audio for the next one. All player state changes happen on the main thread.
- **Resolver Cache:** `DotaVoiceResolver` marks the bundled manifest as attempted only after the load returns. A load cancelled when a room closes is retried by the next session instead of being cached as missing (`bundledManifestLoader` is swappable for tests).
- **Distinct Recorded vs Fallback Status:** Keep `HostVoiceStatus.PLAYING_HERO_VOICE` strictly for recorded clips and `HostVoiceStatus.PLAYING_SPOKEN_FALLBACK` for Android TTS.
- **Lifecycle Cleanup:** `MediaPlayer` and `TextToSpeech` hold native resources. `stop()` runs on `LEADERBOARD`/`FINISHED`/`LOBBY`/leave/rematch (replay only works in `QUESTION`/`REVEAL`), and `release()` (idempotent) runs in `LiveRoomViewModel.onCleared()`. The room ViewModel lives in `RoomShellViewModel`'s store, so a rotation keeps it and the voice player alive, and leaving the room clears that store.
