package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import com.example.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.Locale

enum class VoicePlaybackStatus {
    IDLE,
    LOADING,
    PLAYING_HERO_VOICE,
    PLAYING_SPOKEN_FALLBACK,
    READY,
    MUTED
}

data class HostVoiceUiState(
    val status: VoicePlaybackStatus = VoicePlaybackStatus.IDLE,
    val isMuted: Boolean = false,
    val sourceLabel: String? = null,
    /** Silent match chosen at setup: stays muted for the whole match and hides the voice controls. */
    val soundOff: Boolean = false
)

/**
 * Plays bundled offline hero voice recordings during questions and classic Dota 2 announcer cues at
 * reveal. Unrecorded heroes (e.g. Kez, Ringmaster) fall back to on-device TextToSpeech with a
 * distinct status. Used only on the Host and in Solo Practice.
 *
 * Every playback request gets a generation number. MediaPlayer and TTS callbacks carry the
 * generation they were started with and are ignored once [stop], a newer request or [release] has
 * moved on, so a late "prepared" or "utterance done" can never restart audio in the next phase.
 * All MediaPlayer work runs on the main thread.
 */
class HostVoicePlayer(
    private val appContext: Context,
    private val scope: CoroutineScope,
    private val soundOff: Boolean = false
) {
    private val _state = MutableStateFlow(
        if (soundOff) {
            HostVoiceUiState(status = VoicePlaybackStatus.MUTED, isMuted = true, soundOff = true)
        } else {
            HostVoiceUiState()
        }
    )
    val state: StateFlow<HostVoiceUiState> = _state.asStateFlow()

    private val mainHandler = Handler(Looper.getMainLooper())

    private var mediaPlayer: MediaPlayer? = null

    /** Killstreak cue. Kept apart from [mediaPlayer] so muting hero voices never cuts it. */
    private var announcerPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingTts: Pair<Int, String>? = null
    private var tempClipFile: File? = null

    private var activePlaybackJob: Job? = null
    private var lastQuoteId: String? = null
    private var lastQuoteText: String? = null
    private var prefetched: Triple<String, String, ResolvedHeroVoice?>? = null

    @Volatile
    private var generation = 0

    @Volatile
    private var released = false

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    private fun isCurrent(gen: Int): Boolean = !released && gen == generation

    private fun setState(gen: Int, transform: (HostVoiceUiState) -> HostVoiceUiState) {
        if (isCurrent(gen)) _state.value = transform(_state.value)
    }

    private fun ensureTtsInitialized() {
        if (tts != null || released) return
        tts = TextToSpeech(appContext) { status ->
            onMain {
                if (released || status != TextToSpeech.SUCCESS) return@onMain
                tts?.language = Locale.US
                tts?.setSpeechRate(0.95f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        val gen = generationOf(utteranceId) ?: return
                        setState(gen) {
                            it.copy(
                                status = VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK,
                                sourceLabel = appContext.getString(R.string.voice_source_spoken_fallback)
                            )
                        }
                    }

                    override fun onDone(utteranceId: String?) {
                        val gen = generationOf(utteranceId) ?: return
                        setState(gen) { if (it.isMuted) it else it.copy(status = VoicePlaybackStatus.READY) }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        val gen = generationOf(utteranceId) ?: return
                        setState(gen) { if (it.isMuted) it else it.copy(status = VoicePlaybackStatus.READY) }
                    }
                })
                ttsReady = true
                val pending = pendingTts
                pendingTts = null
                if (pending != null && isCurrent(pending.first) && !_state.value.isMuted) {
                    speakWithTts(pending.first, pending.second)
                }
            }
        }
    }

    private fun generationOf(utteranceId: String?): Int? =
        utteranceId?.removePrefix(UTTERANCE_PREFIX)?.toIntOrNull()

    /** Loads the voice manifest so the first question resolves quickly. */
    fun prefetch() {
        scope.launch {
            DotaVoiceResolver.prefetch(appContext)
        }
    }

    /** Resolves the upcoming question's clip during GET_READY so QUESTION starts it from memory. */
    fun prefetch(quoteId: String, quoteText: String) {
        if (released) return
        scope.launch {
            val resolved = DotaVoiceResolver.resolveVoiceForQuote(appContext, quoteId, quoteText)
            onMain { prefetched = Triple(quoteId, quoteText, resolved) }
        }
    }

    fun playQuestionVoice(quoteId: String, quoteText: String) = onMain {
        if (released) return@onMain
        lastQuoteId = quoteId
        lastQuoteText = quoteText
        val gen = ++generation
        stopActiveMedia()
        releaseAnnouncerPlayer()
        activePlaybackJob?.cancel()

        if (_state.value.isMuted) {
            _state.value = _state.value.copy(status = VoicePlaybackStatus.MUTED)
            return@onMain
        }
        _state.value = _state.value.copy(status = VoicePlaybackStatus.LOADING, sourceLabel = null)

        val cached = prefetched?.takeIf { it.first == quoteId && it.second == quoteText }
        activePlaybackJob = scope.launch {
            val resolved = if (cached != null) {
                cached.third
            } else {
                DotaVoiceResolver.resolveVoiceForQuote(appContext, quoteId, quoteText)
            }
            if (!isCurrent(gen) || _state.value.isMuted) return@launch

            val started = when (resolved) {
                is ResolvedHeroVoice.BundledAsset -> playBundledAsset(gen, resolved.assetPath, quoteText)
                is ResolvedHeroVoice.RemoteUrl -> playMp3Url(gen, resolved.url, quoteText)
                null -> false
            }
            if (!started && isCurrent(gen) && !_state.value.isMuted) {
                triggerTtsFallback(gen, quoteText)
            }
        }
    }

    /**
     * The Mute control silences hero voice lines only, so cues still play while muted. A silent
     * match ([soundOff]) plays none.
     */
    fun playKillstreak(streak: Int) = onMain {
        val clip = when (streak) {
            2 -> R.raw.double_kill
            3 -> R.raw.triple_kill_killing_spree
            4 -> R.raw.ultra_kill_dominating
            5 -> R.raw.rampage_mega_kill
            6 -> R.raw.unstoppable
            7 -> R.raw.wicked_sick
            8 -> R.raw.monster_kill
            9 -> R.raw.godlike
            10 -> R.raw.beyond_godlike
            else -> return@onMain
        }
        if (released || soundOff) return@onMain

        stopNow()
        try {
            val player = MediaPlayer.create(appContext, clip) ?: return@onMain
            announcerPlayer = player
            player.setOnCompletionListener { if (announcerPlayer === it) releaseAnnouncerPlayer() }
            player.start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play announcer cue for streak $streak", e)
            releaseAnnouncerPlayer()
        }
    }

    fun replay() = onMain {
        if (soundOff) return@onMain
        val qId = lastQuoteId ?: return@onMain
        val quote = lastQuoteText ?: return@onMain
        if (_state.value.isMuted) {
            _state.value = _state.value.copy(isMuted = false)
        }
        playQuestionVoice(qId, quote)
    }

    fun toggleMute() = onMain {
        if (soundOff) return@onMain
        val nowMuted = !_state.value.isMuted
        if (nowMuted) {
            generation++
            stopActiveMedia()
            activePlaybackJob?.cancel()
            _state.value = HostVoiceUiState(
                status = VoicePlaybackStatus.MUTED,
                isMuted = true,
                sourceLabel = null
            )
        } else {
            _state.value = _state.value.copy(isMuted = false, status = VoicePlaybackStatus.READY)
            replay()
        }
    }

    /** Silences everything now and invalidates callbacks from earlier playback. */
    fun stop() = onMain { stopNow() }

    private fun stopNow() {
        generation++
        activePlaybackJob?.cancel()
        activePlaybackJob = null
        stopActiveMedia()
        releaseAnnouncerPlayer()
        _state.value = _state.value.copy(
            status = if (_state.value.isMuted) VoicePlaybackStatus.MUTED else VoicePlaybackStatus.IDLE
        )
    }

    /** Releases native resources. Safe to call more than once and from onCleared(). */
    fun release() = onMain {
        if (released) return@onMain
        stopNow()
        released = true
        cleanupTempClip()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
        prefetched = null
    }

    private suspend fun playBundledAsset(
        gen: Int,
        assetPath: String,
        fallbackQuote: String
    ): Boolean = withContext(Dispatchers.Main) {
        if (!isCurrent(gen)) return@withContext true
        val sourceLabel = appContext.getString(R.string.voice_source_offline_clip)
        try {
            releaseMediaPlayerOnly()
            cleanupTempClip()
            val player = MediaPlayer()
            player.setAudioAttributes(speechAudioAttributes())
            var setViaFd = false
            try {
                appContext.assets.openFd(assetPath).use { afd ->
                    player.setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                    setViaFd = true
                }
            } catch (_: Exception) {
                // The asset is compressed in this build; copy it to a cache file instead.
            }
            if (!setViaFd) {
                val temp = withContext(Dispatchers.IO) {
                    val file = File(appContext.cacheDir, "aegis_voice_active.mp3")
                    appContext.assets.open(assetPath).use { input ->
                        FileOutputStream(file).use { output -> input.copyTo(output) }
                    }
                    file
                }
                if (!isCurrent(gen)) {
                    player.release()
                    return@withContext true
                }
                tempClipFile = temp
                player.setDataSource(temp.absolutePath)
            }
            attachPlaybackListeners(gen, player, sourceLabel, fallbackQuote, assetPath)
            mediaPlayer = player
            player.prepareAsync()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play bundled asset $assetPath: ${e.message}")
            releaseMediaPlayerOnly()
            false
        }
    }

    private suspend fun playMp3Url(
        gen: Int,
        mp3Url: String,
        fallbackQuote: String
    ): Boolean = withContext(Dispatchers.Main) {
        if (!isCurrent(gen)) return@withContext true
        val sourceLabel = appContext.getString(R.string.voice_source_hosted_clip)
        try {
            releaseMediaPlayerOnly()
            val player = MediaPlayer()
            player.setAudioAttributes(speechAudioAttributes())
            player.setDataSource(mp3Url)
            attachPlaybackListeners(gen, player, sourceLabel, fallbackQuote, mp3Url)
            mediaPlayer = player
            player.prepareAsync()
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to prepare MediaPlayer for $mp3Url: ${e.message}")
            releaseMediaPlayerOnly()
            false
        }
    }

    private fun speechAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun attachPlaybackListeners(
        gen: Int,
        player: MediaPlayer,
        sourceLabel: String,
        fallbackQuote: String,
        debugTarget: String
    ) {
        player.setOnPreparedListener { mp ->
            if (!isCurrent(gen) || mediaPlayer !== mp) return@setOnPreparedListener
            if (_state.value.isMuted) {
                releaseMediaPlayerOnly()
            } else {
                _state.value = _state.value.copy(
                    status = VoicePlaybackStatus.PLAYING_HERO_VOICE,
                    sourceLabel = sourceLabel
                )
                mp.start()
            }
        }
        player.setOnCompletionListener { mp ->
            if (!isCurrent(gen) || mediaPlayer !== mp) return@setOnCompletionListener
            setState(gen) { if (it.isMuted) it else it.copy(status = VoicePlaybackStatus.READY, sourceLabel = sourceLabel) }
        }
        player.setOnErrorListener { mp, what, extra ->
            if (!isCurrent(gen) || mediaPlayer !== mp) return@setOnErrorListener true
            Log.w(TAG, "MediaPlayer error ($what/$extra) for $debugTarget; using spoken fallback")
            releaseMediaPlayerOnly()
            if (!_state.value.isMuted) {
                triggerTtsFallback(gen, fallbackQuote)
            }
            true
        }
    }

    private fun triggerTtsFallback(gen: Int, quoteText: String) {
        if (!isCurrent(gen)) return
        val cleanText = quoteText.trim().removePrefix("*").removeSuffix("*").trim()
        if (cleanText.isBlank()) {
            _state.value = _state.value.copy(status = VoicePlaybackStatus.READY)
            return
        }
        _state.value = _state.value.copy(
            status = VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK,
            sourceLabel = appContext.getString(R.string.voice_source_spoken_fallback)
        )
        ensureTtsInitialized()
        if (ttsReady) {
            speakWithTts(gen, cleanText)
        } else {
            pendingTts = gen to cleanText
        }
    }

    private fun speakWithTts(gen: Int, cleanText: String) {
        if (!isCurrent(gen)) return
        try {
            tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, "$UTTERANCE_PREFIX$gen")
        } catch (e: Exception) {
            Log.w(TAG, "TTS fallback failed: ${e.message}")
            setState(gen) { it.copy(status = VoicePlaybackStatus.READY) }
        }
    }

    private fun stopActiveMedia() {
        pendingTts = null
        releaseMediaPlayerOnly()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    private fun releaseMediaPlayerOnly() {
        val mp = mediaPlayer
        mediaPlayer = null
        releasePlayer(mp)
    }

    private fun releaseAnnouncerPlayer() {
        val mp = announcerPlayer
        announcerPlayer = null
        releasePlayer(mp)
    }

    private fun releasePlayer(mp: MediaPlayer?) {
        try {
            mp?.let {
                if (it.isPlaying) it.stop()
                it.reset()
                it.release()
            }
        } catch (_: Exception) {
        }
    }

    private fun cleanupTempClip() {
        runCatching { tempClipFile?.delete() }
        tempClipFile = null
    }

    companion object {
        private const val TAG = "HostVoicePlayer"
        private const val UTTERANCE_PREFIX = "aegis_quote_"
    }
}
