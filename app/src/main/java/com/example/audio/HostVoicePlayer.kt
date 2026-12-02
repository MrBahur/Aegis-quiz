package com.example.audio

import android.content.Context
import android.media.AudioAttributes
import android.media.MediaPlayer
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
    val sourceLabel: String? = null
)

/**
 * Plays bundled offline hero voice recordings during questions and classic Dota 2 announcer cues at reveal.
 * Unrecorded heroes (e.g. Kez, Ringmaster) cleanly fall back to on-device TextToSpeech with a distinct status.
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
    private var tempClipFile: File? = null

    private var activePlaybackJob: Job? = null
    private var lastQuoteId: String? = null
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
                            sourceLabel = appContext.getString(R.string.voice_source_spoken_fallback)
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

    fun prefetch() {
        scope.launch {
            DotaVoiceResolver.prefetch(appContext)
        }
    }

    fun playQuestionVoice(quoteId: String, quoteText: String) {
        lastQuoteId = quoteId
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
            val resolved = DotaVoiceResolver.resolveVoiceForQuote(appContext, quoteId, quoteText)
            if (_state.value.isMuted) return@launch

            val started = when (resolved) {
                is ResolvedHeroVoice.BundledAsset -> playBundledAsset(resolved.assetPath, quoteText)
                is ResolvedHeroVoice.RemoteUrl -> playMp3Url(resolved.url, quoteText)
                null -> false
            }
            if (!started && !_state.value.isMuted) {
                triggerTtsFallback(quoteText)
            }
        }
    }

    fun playKillstreak(streak: Int) {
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
            else -> return
        }
        if (_state.value.isMuted) return

        stop()
        try {
            val player = MediaPlayer.create(appContext, clip) ?: return
            mediaPlayer = player
            player.setOnCompletionListener { if (mediaPlayer === it) releaseMediaPlayerOnly() }
            player.start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play announcer cue for streak $streak", e)
            releaseMediaPlayerOnly()
        }
    }

    fun replay() {
        val qId = lastQuoteId ?: return
        val quote = lastQuoteText ?: return
        if (_state.value.isMuted) {
            _state.value = _state.value.copy(isMuted = false)
        }
        playQuestionVoice(qId, quote)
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
        cleanupTempClip()
        try {
            tts?.stop()
            tts?.shutdown()
        } catch (_: Exception) {
        }
        tts = null
        ttsReady = false
    }

    private suspend fun playBundledAsset(
        assetPath: String,
        fallbackQuote: String
    ): Boolean = withContext(Dispatchers.Main) {
        val sourceLabel = appContext.getString(R.string.voice_source_offline_clip)
        try {
            releaseMediaPlayerOnly()
            cleanupTempClip()
            val player = MediaPlayer().apply {
                setAudioAttributes(speechAudioAttributes())
                var setViaFd = false
                try {
                    appContext.assets.openFd(assetPath).use { afd ->
                        setDataSource(afd.fileDescriptor, afd.startOffset, afd.length)
                        setViaFd = true
                    }
                } catch (_: Exception) {
                    // Fallback if asset was compressed in a custom APK build
                }
                if (!setViaFd) {
                    val temp = withContext(Dispatchers.IO) {
                        val file = File(appContext.cacheDir, "aegis_voice_active.mp3")
                        appContext.assets.open(assetPath).use { input ->
                            FileOutputStream(file).use { output -> input.copyTo(output) }
                        }
                        file
                    }
                    tempClipFile = temp
                    setDataSource(temp.absolutePath)
                }
                attachPlaybackListeners(this, sourceLabel, fallbackQuote, assetPath)
                prepareAsync()
            }
            mediaPlayer = player
            true
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play bundled asset $assetPath: ${e.message}")
            releaseMediaPlayerOnly()
            false
        }
    }

    private suspend fun playMp3Url(
        mp3Url: String,
        fallbackQuote: String
    ): Boolean = withContext(Dispatchers.Main) {
        val sourceLabel = appContext.getString(R.string.voice_source_hosted_clip)
        try {
            releaseMediaPlayerOnly()
            val player = MediaPlayer().apply {
                setAudioAttributes(speechAudioAttributes())
                setDataSource(mp3Url)
                attachPlaybackListeners(this, sourceLabel, fallbackQuote, mp3Url)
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

    private fun speechAudioAttributes(): AudioAttributes =
        AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
            .build()

    private fun attachPlaybackListeners(
        player: MediaPlayer,
        sourceLabel: String,
        fallbackQuote: String,
        debugTarget: String
    ) {
        player.setOnPreparedListener { mp ->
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
        player.setOnCompletionListener {
            if (!_state.value.isMuted) {
                _state.value = _state.value.copy(
                    status = VoicePlaybackStatus.READY,
                    sourceLabel = sourceLabel
                )
            }
        }
        player.setOnErrorListener { _, what, extra ->
            Log.w(TAG, "MediaPlayer error ($what/$extra) for $debugTarget; using spoken fallback")
            releaseMediaPlayerOnly()
            if (!_state.value.isMuted) {
                triggerTtsFallback(fallbackQuote)
            }
            true
        }
    }

    private fun triggerTtsFallback(quoteText: String) {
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

    private fun cleanupTempClip() {
        runCatching { tempClipFile?.delete() }
        tempClipFile = null
    }

    companion object {
        private const val TAG = "HostVoicePlayer"
    }
}
