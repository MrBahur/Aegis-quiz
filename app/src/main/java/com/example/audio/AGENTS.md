# AGENTS.md — Hero Voice Audio Subsystem (`com.example.audio`)

This directory implements automatic Dota 2 hero voice playback on the **Host** device and in **Solo Practice**.

## Playback

- At build time, the `:app:syncQuizVoiceAssets` Gradle task in `app/build.gradle.kts` stages `website/assets/audio/quiz-voices.json` and only the MP3 files referenced by that manifest into the APK under `assets/quiz-voices/` (excluding unreferenced clips such as `dota-plus`).
- `DotaVoiceResolver.kt` loads the bundled `quiz-voices/quiz-voices.json` manifest first and resolves recorded lines to `ResolvedHeroVoice.BundledAsset` so hero voice playback works offline on a phone hotspot with zero internet. It returns `null` immediately for unrecorded heroes (such as `kez` and `ringmaster`), and only falls back to remote GitHub Pages URLs if a bundled clip is absent.
- `HostVoicePlayer.kt` exposes playback state through `StateFlow<HostVoiceUiState>`, plays bundled clips directly from `AssetManager` (`AssetFileDescriptor`, with cache-file fallback if compressed) via `MediaPlayer`, and falls back to Android `TextToSpeech` with a distinct spoken-fallback status when a quote has no recorded clip or playback fails.
- The build-time importer and shared asset documentation are in `scripts/download-voice-audio.py` and `scripts/README.md`.

## Rules & Gotchas for Agents Modifying Audio

- **Host & Solo Rule:** `HostVoicePlayer` must only be triggered when `isHostMode == true` (including Solo Practice) inside `LiveRoomViewModel` — joining LAN clients stay silent so the room shares one speaker.
- **Pre-fetch Timing:** Always call `prefetch(...)` during `RoomStatus.GET_READY` (3s window) so `playQuestionVoice(...)` resolves from memory immediately on `RoomStatus.QUESTION`.
- **Distinct Recorded vs Fallback Status:** Keep `HostVoiceStatus.PLAYING_HERO_VOICE` strictly for recorded clips and `HostVoiceStatus.PLAYING_SPOKEN_FALLBACK` for Android TTS.
- **Lifecycle Cleanup:** `MediaPlayer` and `TextToSpeech` hold native resources. Ensure `stop()` runs on `LEADERBOARD`/`FINISHED`/leave/rematch and `release()` always runs in `LiveRoomViewModel.onCleared()`.
