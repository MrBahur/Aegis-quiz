# AGENTS.md — Hero Voice Audio Subsystem (`com.example.audio`)

This directory implements automatic Dota 2 hero voice playback on the **Host** device.

## Playback

- `DotaVoiceResolver.kt` downloads and caches the hosted `assets/audio/quiz-voices.json` manifest. It resolves clips by quote ID and checks the current quote text before returning the hosted MP3 URL.
- `HostVoicePlayer.kt` exposes playback state through `StateFlow<HostVoiceUiState>`, streams clips with Android `MediaPlayer`, and uses Android `TextToSpeech` when a clip is missing or playback fails.
- The build-time importer and shared asset documentation are in `scripts/download-voice-audio.py` and `scripts/README.md`.

## Rules & Gotchas for Agents Modifying Audio

- **Host-Only Rule:** `HostVoicePlayer` must only be triggered when `isHostMode == true` inside `LiveRoomViewModel`.
- **Pre-fetch Timing:** Always call `prefetch(...)` during `RoomStatus.GET_READY` (3s window) so `playQuestionVoice(...)` hits memory cache immediately on `RoomStatus.QUESTION`.
- **Do Not Permanently Cache Network Errors:** Cache a successfully loaded manifest so tapping **Replay** can retry after a connection failure.
- **Lifecycle Cleanup:** `MediaPlayer` and `TextToSpeech` hold native resources. Ensure `stop()` runs on `LEADERBOARD`/`FINISHED`/leave and `release()` always runs in `LiveRoomViewModel.onCleared()`.
