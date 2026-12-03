package com.example.audio

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowMediaPlayer
import org.robolectric.shadows.ShadowMediaPlayer.State

/**
 * The host's Mute control silences hero voice lines only. Killstreak announcer cues keep playing,
 * in hosted rooms and solo practice alike (both use [HostVoicePlayer]). Only a silent match chosen
 * at setup (`soundOff`) turns the announcer off.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class HostVoicePlayerAnnouncerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined)
    private val players = mutableListOf<ShadowMediaPlayer>()

    @Before
    fun setUp() {
        // Every raw announcer clip "loads" as a 1s clip so MediaPlayer.create() succeeds.
        ShadowMediaPlayer.setMediaInfoProvider { ShadowMediaPlayer.MediaInfo(1_000, 0) }
        ShadowMediaPlayer.setCreateListener { _, shadow -> players += shadow }
    }

    @After
    fun tearDown() {
        scope.cancel()
        ShadowMediaPlayer.resetStaticState()
    }

    private fun idle() = Shadows.shadowOf(Looper.getMainLooper()).idle()

    private fun player(soundOff: Boolean = false) = HostVoicePlayer(context, scope, soundOff = soundOff)

    private fun startedCues() = players.count { it.state == State.STARTED }

    @Test
    fun `announcer plays a cue with sound on`() {
        val vp = player()
        vp.playKillstreak(2)
        idle()
        assertEquals(1, startedCues())
        vp.release()
        idle()
    }

    @Test
    fun `muting hero voices keeps the announcer`() {
        val vp = player()
        vp.toggleMute()
        idle()
        assertTrue(vp.state.value.isMuted)

        vp.playKillstreak(3)
        idle()

        assertEquals("announcer must play while hero voices are muted", 1, startedCues())
        assertTrue(vp.state.value.isMuted)
        assertEquals(VoicePlaybackStatus.MUTED, vp.state.value.status)
        vp.release()
        idle()
    }

    @Test
    fun `pressing Mute during a cue does not cut it`() {
        val vp = player()
        vp.playKillstreak(2)
        idle()
        assertEquals(1, startedCues())

        vp.toggleMute()
        idle()
        assertEquals("Mute cut the announcer cue", 1, startedCues())
        assertEquals(VoicePlaybackStatus.MUTED, vp.state.value.status)

        // Leaving the reveal still stops the cue.
        vp.stop()
        idle()
        assertEquals(0, startedCues())
        assertEquals(State.END, players.single().state)
        vp.release()
        idle()
    }

    @Test
    fun `a silent match plays no announcer`() {
        val vp = player(soundOff = true)
        for (streak in 2..10) vp.playKillstreak(streak)
        idle()
        assertEquals(0, players.size)
        vp.release()
        idle()
    }
}
