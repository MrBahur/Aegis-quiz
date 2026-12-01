package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.net.Uri
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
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
    val sourceLabel: String? = null
)

/**
 * Plays authentic Dota 2 hero voice MP3 audio on the Host's screen when a question appears,
 * with automatic pre-fetching during GET_READY and clean on-device TextToSpeech fallback
 * when offline or if a specific line's audio clip is unavailable.
 */
class HostVoicePlayer(
    private val appContext: Context,
    private val scope: CoroutineScope
) {
    private val _state = MutableStateFlow(HostVoiceUiState())
    val state: StateFlow<HostVoiceUiState> = _state.asStateFlow()

    private var mediaPlayer: MediaPlayer? = null
    private var tts: TextToSpeech? = null
    private var ttsReady = false
    private var pendingTtsQuote: String? = null

    private var activePlaybackJob: Job? = null
    private var lastQuoteId: String? = null
    private var lastHeroName: String? = null
    private var lastQuoteText: String? = null

    private fun ensureTtsInitialized() {
        if (tts != null) return
        tts = TextToSpeech(appContext) { status ->
            if (status == TextToSpeech.SUCCESS) {
                tts?.language = Locale.US
                tts?.setSpeechRate(0.95f)
                tts?.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
                    override fun onStart(utteranceId: String?) {
                        _state.value = _state.value.copy(
                            status = VoicePlaybackStatus.PLAYING_SPOKEN_FALLBACK,
                            sourceLabel = "Spoken Audio"
                        )
                    }

                    override fun onDone(utteranceId: String?) {
                        if (!_state.value.isMuted) {
                            _state.value = _state.value.copy(status = VoicePlaybackStatus.READY)
                        }
                    }

                    @Deprecated("Deprecated in Java")
                    override fun onError(utteranceId: String?) {
                        if (!_state.value.isMuted) {
                            _state.value = _state.value.copy(status = VoicePlaybackStatus.READY)
                        }
                    }
                })
                ttsReady = true
                val pending = pendingTtsQuote
                if (pending != null && !_state.value.isMuted) {
                    pendingTtsQuote = null
                    speakWithTts(pending)
                }
            }
        }
    }

    fun prefetch(quoteId: String, heroName: String, quoteText: String) {
        scope.launch {
            DotaVoiceResolver.resolveAudioForQuote(quoteId, heroName, quoteText)
        }
    }

    fun playQuestionVoice(quoteId: String, heroName: String, quoteText: String) {
        lastQuoteId = quoteId
        lastHeroName = heroName
        lastQuoteText = quoteText

        if (_state.value.isMuted) {
            _state.value = _state.value.copy(status = VoicePlaybackStatus.MUTED)
            return
        }

        stopActiveMedia()
        activePlaybackJob?.cancel()
        _state.value = _state.value.copy(
            status = VoicePlaybackStatus.LOADING,
            sourceLabel = null
        )

        activePlaybackJob = scope.launch {
            val resolved = DotaVoiceResolver.resolveAudioForQuote(quoteId, heroName, quoteText)
            if (_state.value.isMuted) return@launch

            if (resolved != null) {
                val started = playMp3Url(resolved.mp3Url, resolved.source, quoteText)
                if (!started && !_state.value.isMuted) {
                    triggerTtsFallback(quoteText)
                }
            } else {
                triggerTtsFallback(quoteText)
            }
        }
    }

    fun replay() {
        val qId = lastQuoteId ?: return
        val hero = lastHeroName ?: return
        val quote = lastQuoteText ?: return
        if (_state.value.isMuted) {
            _state.value = _state.value.copy(isMuted = false)
        }
        playQuestionVoice(qId, hero, quote)
    }

    fun toggleMute() {
        val nowMuted = !_state.value.isMuted
        if (nowMuted) {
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

    fun stop() {
        activePlaybackJob?.cancel()
        activePlaybackJob = null
        stopActiveMedia()
        _state.value = _state.value.copy(
            status = if (_state.value.isMuted) VoicePlaybackStatus.MUTED else VoicePlaybackStatus.IDLE
        )
    }

    fun release() {
        stop()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
    }

    private suspend fun playMp3Url(
        mp3Url: String,
        sourceLabel: String,
        fallbackQuote: String
    ): Boolean = withContext(Dispatchers.Main) {
        try {
            releaseMediaPlayerOnly()
            val player = MediaPlayer().apply {
                setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                        .build()
                )
                setDataSource(
                    appContext,
                    Uri.parse(mp3Url),
                    mapOf("User-Agent" to "AegisQuizAndroid/1.0 (https://github.com/aegis-quiz)")
                )
                setOnPreparedListener { mp ->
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
                setOnCompletionListener {
                    if (!_state.value.isMuted) {
                        _state.value = _state.value.copy(
                            status = VoicePlaybackStatus.READY,
                            sourceLabel = sourceLabel
                        )
                    }
                }
                setOnErrorListener { _, what, extra ->
                    Log.w(TAG, "MediaPlayer error ($what/$extra) for $mp3Url; using spoken fallback")
                    releaseMediaPlayerOnly()
                    if (!_state.value.isMuted) {
                        triggerTtsFallback(fallbackQuote)
                    }
                    true
                }
                prepareAsync()
            }
            mediaPlayer = player
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to prepare MediaPlayer for $mp3Url: ${e.message}")
            releaseMediaPlayerOnly()
            false
        }
    }

    private fun triggerTtsFallback(quoteText: String) {
        val cleanText = quoteText.trim().removePrefix("*").removeSuffix("*").trim()
        if (cleanText.isBlank()) {
            _state.value = _state.value.copy(status = VoicePlaybackStatus.READY)
            return
        }
        ensureTtsInitialized()
        if (ttsReady) {
            speakWithTts(cleanText)
        } else {
            pendingTtsQuote = cleanText
        }
    }

    private fun speakWithTts(cleanText: String) {
        try {
            tts?.speak(cleanText, TextToSpeech.QUEUE_FLUSH, null, "aegis_quote_${System.currentTimeMillis()}")
        } catch (e: Exception) {
            Log.w(TAG, "TTS fallback failed: ${e.message}")
            _state.value = _state.value.copy(status = VoicePlaybackStatus.READY)
        }
    }

    private fun stopActiveMedia() {
        pendingTtsQuote = null
        releaseMediaPlayerOnly()
        try {
            tts?.stop()
        } catch (_: Exception) {
        }
    }

    private fun releaseMediaPlayerOnly() {
        try {
            mediaPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.reset()
                mp.release()
            }
        } catch (_: Exception) {
        }
        mediaPlayer = null
    }

    companion object {
        private const val TAG = "HostVoicePlayer"
    }
}
