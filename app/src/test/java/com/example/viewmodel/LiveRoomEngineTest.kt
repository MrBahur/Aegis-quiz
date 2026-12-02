package com.example.viewmodel

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.audio.DotaVoiceResolver
import com.example.audio.ResolvedHeroVoice
import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.MAX_ROOM_PLAYERS
import com.example.data.local.PhaseTimingConfig
import com.example.data.local.PlayerPrefsStore
import com.example.data.local.RoomSessionConfig
import com.example.data.local.RoomStatus
import com.example.web.LanAnswerOutcome
import com.example.web.LanJoinOutcome
import com.example.web.LanStateOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveRoomEngineTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun awaitCondition(timeoutMs: Long = 3_000, predicate: () -> Boolean) {
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        val until = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            looper.idleFor(Duration.ofMillis(25))
            if (predicate()) return
            if (System.currentTimeMillis() > until) {
                throw AssertionError("Timed out after ${timeoutMs}ms waiting for condition")
            }
            Thread.sleep(15)
        }
    }

    private fun LiveRoomViewModel.data(): LiveRoomUiData =
        (uiState.value as UiState.Success).data

    @Test
    fun `answers stay private during QUESTION and apply exactly once at REVEAL`() = runBlocking {
        val vm = LiveRoomViewModel(
            sessionConfig = RoomSessionConfig.HostSession(
                hostName = "Host",
                hostAvatar = HeroAttribute.STRENGTH,
                roundCount = 3,
                timeLimitSec = 15,
                attributeFilter = AttributeFilter.ALL,
                hostParticipating = true
            ),
            appContext = context,
            timingConfig = PhaseTimingConfig(
                getReadyMs = 50L,
                revealMs = 0L, // manual advance for deterministic assertion
                leaderboardMs = 0L,
                fastRevealMs = 5_000L // keep in QUESTION while verifying privacy
            ),
            enableLanServer = false,
            enableAudio = false
        )
        try {
            awaitCondition { vm.uiState.value is UiState.Success }
            val code = vm.data().room.code

            val g1 = vm.lanDelegate.onRemotePlayerJoin(code, "Lina", HeroAttribute.INTELLIGENCE, ClientType.APP, null) as LanJoinOutcome.Joined
            val g2 = vm.lanDelegate.onRemotePlayerJoin(code, "Axe", HeroAttribute.STRENGTH, ClientType.WEB, null) as LanJoinOutcome.Joined

            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }

            val q = (vm.lanDelegate.buildStateSnapshot(code, null) as LanStateOutcome.Snapshot).data.question!!
            val correctIdx = q.correctIndex
            val wrongIdx = (correctIdx + 1) % 4

            // Guest 1 submits correct answer; repeat submission is idempotent
            assertEquals(LanAnswerOutcome.Accepted, vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 0, correctIdx, 1))
            assertEquals(LanAnswerOutcome.Accepted, vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 0, wrongIdx, 1))

            // During QUESTION, score is still 0 and other players / anonymous polls see no pick or vote
            val g2Snap = (vm.lanDelegate.buildStateSnapshot(code, g2.token) as LanStateOutcome.Snapshot).data
            assertEquals(1, g2Snap.answeredCount)
            assertEquals(listOf(0, 0, 0, 0), g2Snap.voteCounts)
            val g1FromG2 = g2Snap.players.first { it.uid == g1.playerId }
            assertEquals(0, g1FromG2.score)
            assertEquals(0, g1FromG2.lastRoundPoints)
            assertTrue(g1FromG2.answered)
            assertNull(g2Snap.requesterPickedIndex)

            val g1Snap = (vm.lanDelegate.buildStateSnapshot(code, g1.token) as LanStateOutcome.Snapshot).data
            assertEquals(correctIdx, g1Snap.requesterPickedIndex)

            // Trigger reveal twice in quick succession to prove once-only application
            vm.revealAnswer()
            vm.revealAnswer()
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }

            val revealedG1 = vm.data().players.first { it.uid == g1.playerId }
            val revealedG2 = vm.data().players.first { it.uid == g2.playerId }
            assertTrue(revealedG1.score >= 500)
            assertEquals(revealedG1.lastRoundPoints, revealedG1.score)
            assertEquals(1, revealedG1.correctCount)
            assertEquals(1, revealedG1.streak)
            assertTrue(revealedG1.lastAnswerMs >= 0L)
            assertEquals(0, revealedG2.score)
            assertFalse(revealedG2.lastAnswerCorrect)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `auto-advance timers progress REVEAL and LEADERBOARD and missed answer breaks streak`() = runBlocking {
        val vm = LiveRoomViewModel(
            sessionConfig = RoomSessionConfig.HostSession(
                hostName = "Host",
                hostAvatar = HeroAttribute.STRENGTH,
                roundCount = 3,
                timeLimitSec = 10,
                attributeFilter = AttributeFilter.ALL,
                hostParticipating = true
            ),
            appContext = context,
            timingConfig = PhaseTimingConfig(
                getReadyMs = 40L,
                revealMs = 120L,
                leaderboardMs = 120L,
                fastRevealMs = 40L
            ),
            enableLanServer = false,
            enableAudio = false
        )
        try {
            awaitCondition { vm.uiState.value is UiState.Success }
            val code = vm.data().room.code
            vm.startMatch()

            // Round 0: answer correctly -> streak 1
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION && vm.data().room.currentQuestionIndex == 0 }
            val q0 = (vm.lanDelegate.buildStateSnapshot(code, null) as LanStateOutcome.Snapshot).data.question!!
            vm.submitMyAnswer(q0.correctIndex)
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }
            assertEquals(120L, vm.data().phaseMs)
            assertEquals(1, vm.data().myPlayer?.streak)

            // Auto-advances through LEADERBOARD into Round 1 QUESTION without manual clicks
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION && vm.data().room.currentQuestionIndex == 1 }
            val q1 = (vm.lanDelegate.buildStateSnapshot(code, null) as LanStateOutcome.Snapshot).data.question!!
            vm.submitMyAnswer(q1.correctIndex)
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL && vm.data().room.currentQuestionIndex == 1 }
            assertEquals(2, vm.data().myPlayer?.streak)

            // Round 2: skip answer and reveal -> streak broken!
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION && vm.data().room.currentQuestionIndex == 2 }
            vm.revealAnswer()
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL && vm.data().room.currentQuestionIndex == 2 }
            val meAfterMiss = vm.data().myPlayer!!
            assertEquals(0, meAfterMiss.streak)
            assertTrue(meAfterMiss.lastStreakBroken)

            // Last round auto-advances directly to FINISHED
            awaitCondition { vm.data().room.status == RoomStatus.FINISHED }
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `lobby kick revokes token and full-room rejoin plus rematch work cleanly`() = runBlocking {
        val vm = LiveRoomViewModel(
            sessionConfig = RoomSessionConfig.HostSession(
                hostName = "Host",
                hostAvatar = HeroAttribute.STRENGTH,
                roundCount = 1,
                timeLimitSec = 10,
                attributeFilter = AttributeFilter.ALL,
                hostParticipating = true
            ),
            appContext = context,
            timingConfig = PhaseTimingConfig(getReadyMs = 40L, revealMs = 0L, leaderboardMs = 0L, fastRevealMs = 40L),
            enableLanServer = false,
            enableAudio = false
        )
        try {
            awaitCondition { vm.uiState.value is UiState.Success }
            val code = vm.data().room.code
            val guest = vm.lanDelegate.onRemotePlayerJoin(code, "Pudge", HeroAttribute.STRENGTH, ClientType.WEB, null) as LanJoinOutcome.Joined

            // Kick guest in lobby -> token revoked with explicit removal reason
            vm.kickPlayer(guest.playerId)
            awaitCondition { vm.data().players.none { it.uid == guest.playerId } }
            val kickedPoll = vm.lanDelegate.buildStateSnapshot(code, guest.token)
            assertTrue(kickedPoll is LanStateOutcome.Removed)
            assertEquals("The host removed you from the room.", (kickedPoll as LanStateOutcome.Removed).message)
            assertTrue(vm.lanDelegate.onRemotePlayerJoin(code, "Pudge", HeroAttribute.STRENGTH, ClientType.WEB, guest.token) is LanJoinOutcome.Removed)

            // Fill room to MAX_ROOM_PLAYERS (host + 39 guests)
            val joinedGuests = mutableListOf<LanJoinOutcome.Joined>()
            repeat(MAX_ROOM_PLAYERS - 1) { i ->
                val res = vm.lanDelegate.onRemotePlayerJoin(code, "G$i", HeroAttribute.AGILITY, ClientType.APP, null)
                assertTrue(res is LanJoinOutcome.Joined)
                joinedGuests += res as LanJoinOutcome.Joined
            }
            // Fresh join rejected when full
            assertTrue(vm.lanDelegate.onRemotePlayerJoin(code, "Overflow", HeroAttribute.AGILITY, ClientType.APP, null) is LanJoinOutcome.Rejected)
            // Existing guest with valid resume token succeeds even at capacity!
            val resumed = vm.lanDelegate.onRemotePlayerJoin(code, "G0", HeroAttribute.AGILITY, ClientType.APP, joinedGuests.first().token)
            assertTrue(resumed is LanJoinOutcome.Joined)
            assertEquals(joinedGuests.first().playerId, (resumed as LanJoinOutcome.Joined).playerId)

            // Play 1-round match to FINISHED
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            // Fresh join refused mid-match
            assertTrue(vm.lanDelegate.onRemotePlayerJoin(code, "Late", HeroAttribute.AGILITY, ClientType.APP, null) is LanJoinOutcome.Rejected)
            val q0 = (vm.lanDelegate.buildStateSnapshot(code, null) as LanStateOutcome.Snapshot).data.question!!
            vm.submitMyAnswer(q0.correctIndex)
            vm.revealAnswer()
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }
            vm.showStandings()
            awaitCondition { vm.data().room.status == RoomStatus.FINISHED }
            assertTrue(vm.data().myPlayer!!.score >= 500)

            // Rematch resets scores, keeps code & connected roster, increments matchGeneration
            vm.rematch()
            awaitCondition { vm.data().room.status == RoomStatus.LOBBY }
            assertEquals(code, vm.data().room.code)
            assertEquals(2, vm.data().room.matchGeneration)
            assertEquals(0, vm.data().myPlayer!!.score)
            assertEquals(MAX_ROOM_PLAYERS, vm.data().players.size)

            // Delayed answer from matchGeneration 1 is rejected once match 2 starts
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val staleAns = vm.lanDelegate.onRemotePlayerAnswer(code, joinedGuests.first().token, 0, 0, matchGeneration = 1)
            assertTrue(staleAns is LanAnswerOutcome.Rejected)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `solo practice starts directly in GET_READY, completes without LAN, and replays`() = runBlocking {
        val vm = LiveRoomViewModel(
            sessionConfig = RoomSessionConfig.SoloSession(
                playerName = "SoloHero",
                playerAvatar = HeroAttribute.INTELLIGENCE,
                roundCount = 1,
                timeLimitSec = 10,
                attributeFilter = AttributeFilter.ALL
            ),
            appContext = context,
            timingConfig = PhaseTimingConfig(getReadyMs = 40L, soloRevealMs = 80L, soloLeaderboardMs = 80L, fastRevealMs = 30L),
            enableLanServer = true,
            enableAudio = false
        )
        try {
            awaitCondition { vm.uiState.value is UiState.Success }
            assertTrue(vm.data().isSolo)
            assertNull(vm.data().lanServerUrl)

            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            vm.submitMyAnswer(0)
            awaitCondition { vm.data().room.status == RoomStatus.FINISHED }

            // Play again in Solo jumps straight back into GET_READY/QUESTION with matchGeneration 2
            vm.rematch()
            awaitCondition { vm.data().room.matchGeneration == 2 && vm.data().room.status != RoomStatus.FINISHED }
            assertEquals(0, vm.data().myPlayer?.score)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `offline bundled hero voices resolve locally and unrecorded heroes return null`() = runBlocking {
        DotaVoiceResolver.resetCacheForTests()
        val axeQuote = DotaQuizEngine.allQuotes.first { it.heroId == "axe" }
        val resolved = DotaVoiceResolver.resolveVoiceForQuote(context, axeQuote.id, axeQuote.quote)
        assertNotNull("Expected bundled offline clip for Axe", resolved)
        assertTrue(resolved is ResolvedHeroVoice.BundledAsset)

        val kezQuote = DotaQuizEngine.allQuotes.first { it.heroId == "kez" }
        val fallback = DotaVoiceResolver.resolveVoiceForQuote(context, kezQuote.id, kezQuote.quote)
        assertNull("Expected null (spoken fallback) for unrecorded hero Kez", fallback)
    }

    @Test
    fun `player prefs store persists nickname crest and room resume token`() {
        val store = PlayerPrefsStore(context)
        store.saveProfile("InvokerMain", HeroAttribute.INTELLIGENCE)
        assertEquals("InvokerMain", store.getLastNickname())
        assertEquals(HeroAttribute.INTELLIGENCE, store.getLastCrest())

        store.saveResumeToken("http://192.168.1.5:8080", "K7M9P2", "secret_tok")
        assertEquals("secret_tok", store.getResumeToken("http://192.168.1.5:8080/", "k7m9p2"))
        store.clearResumeToken("http://192.168.1.5:8080", "K7M9P2")
        assertNull(store.getResumeToken("http://192.168.1.5:8080", "K7M9P2"))
    }
}
