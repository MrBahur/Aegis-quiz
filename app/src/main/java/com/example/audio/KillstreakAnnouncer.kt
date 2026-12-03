package com.example.audio

import android.content.Context
import android.media.MediaPlayer
import android.os.Handler
import android.os.Looper
import android.util.Log
import androidx.annotation.RawRes
import com.example.R

/**
 * Plays the classic Dota 2 streak announcer cue for one player's new streak (2..10) at the reveal.
 *
 * Streak cues are per player: every device plays only the streak of the player using it. The Host
 * plays the host's own streak through [HostVoicePlayer] (none while spectating), a joined phone plays
 * its own from [com.example.viewmodel.LiveRoomViewModel], and the browser page served by
 * [com.example.web.LocalLanWebServer] fetches the same clips from `/announcer/<name>.mp3`. Hero voice
 * lines stay on the Host. All MediaPlayer work runs on the main thread.
 */
class KillstreakAnnouncer(private val appContext: Context) {

    private val mainHandler = Handler(Looper.getMainLooper())
    private var player: MediaPlayer? = null

    @Volatile
    private var released = false

    private fun onMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) block() else mainHandler.post(block)
    }

    /** Starts the cue for [streak], replacing any cue still playing. Other streaks do nothing. */
    fun play(streak: Int) = onMain {
        val clip = clipFor(streak) ?: return@onMain
        if (released) return@onMain
        stopNow()
        try {
            val mp = MediaPlayer.create(appContext, clip.resId) ?: return@onMain
            player = mp
            mp.setOnCompletionListener { if (player === it) stopNow() }
            mp.start()
        } catch (e: Exception) {
            Log.w(TAG, "Unable to play announcer cue for streak $streak", e)
            stopNow()
        }
    }

    fun stop() = onMain { stopNow() }

    /** Idempotent. */
    fun release() {
        released = true
        onMain { stopNow() }
    }

    private fun stopNow() {
        val mp = player
        player = null
        try {
            mp?.let {
                if (it.isPlaying) it.stop()
                it.reset()
                it.release()
            }
        } catch (_: Exception) {
        }
    }

    /** A bundled cue: the raw resource and the name the LAN server publishes it under. */
    data class Clip(@RawRes val resId: Int, val name: String)

    companion object {
        private const val TAG = "KillstreakAnnouncer"

        private val CLIPS = listOf(
            Clip(R.raw.double_kill, "double_kill"),
            Clip(R.raw.triple_kill_killing_spree, "triple_kill_killing_spree"),
            Clip(R.raw.ultra_kill_dominating, "ultra_kill_dominating"),
            Clip(R.raw.rampage_mega_kill, "rampage_mega_kill"),
            Clip(R.raw.unstoppable, "unstoppable"),
            Clip(R.raw.wicked_sick, "wicked_sick"),
            Clip(R.raw.monster_kill, "monster_kill"),
            Clip(R.raw.godlike, "godlike"),
            Clip(R.raw.beyond_godlike, "beyond_godlike")
        )

        /** The cue for a new streak of 2..10, or null. */
        fun clipFor(streak: Int): Clip? = CLIPS.getOrNull(streak - 2)

        /** The cue published as `/announcer/<name>.mp3`, or null for any other name. */
        fun clipNamed(name: String): Clip? = CLIPS.firstOrNull { it.name == name }
    }
}
