package com.example.viewmodel

import android.content.Context
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.example.data.dota.AttributeFilter
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.PhaseTimingConfig
import com.example.data.local.RoomSessionConfig
import com.example.data.local.RoomStatus
import com.example.web.LanAnswerOutcome
import com.example.web.LanJoinOutcome
import com.example.web.LanStateOutcome
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import java.time.Duration
import java.util.Collections

/**
 * Streak announcer cues are per player: each device plays only the streak of the player using it.
 * The Host plays hero voices, plus its own streak when the host is playing (none while spectating).
 * A joined phone plays its own streak at the reveal. A silent match plays none anywhere.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class StreakAnnouncerTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    private fun awaitCondition(timeoutMs: Long = 5_000, predicate: () -> Boolean) {
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        val until = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            looper.idleFor(Duration.ofMillis(25))
            if (predicate()) return
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out after ${timeoutMs}ms")
            Thread.sleep(10)
        }
    }

    private fun LiveRoomViewModel.data(): LiveRoomUiData = (uiState.value as UiState.Success).data

    private fun host(
        cues: MutableList<Int>,
        hostParticipating: Boolean = true,
        soundEnabled: Boolean = true,
        lan: Boolean = false
    ) = LiveRoomViewModel(
        sessionConfig = RoomSessionConfig.HostSession(
            hostName = "Host",
            hostAvatar = HeroAttribute.STRENGTH,
            roundCount = 5,
            timeLimitSec = 20,
            attributeFilter = AttributeFilter.ALL,
            hostParticipating = hostParticipating,
            soundEnabled = soundEnabled
        ),
        appContext = context,
        timingConfig = PhaseTimingConfig(getReadyMs = 40L, revealMs = 0L, leaderboardMs = 0L, fastRevealMs = 60_000L),
        enableLanServer = lan,
        enableAudio = false,
        enableDiscovery = false,
        lanPortRange = 0..0,
        lanAddressProvider = { "127.0.0.1" },
        streakCueObserver = { cues += it }
    ).also { vm -> awaitCondition { vm.uiState.value is UiState.Success } }

    private suspend fun LiveRoomViewModel.correctIndex(): Int =
        (lanDelegate.buildStateSnapshot(data().room.code, null) as LanStateOutcome.Snapshot).data.question!!.correctIndex

    /**
     * Plays round [round] to its REVEAL. The host answers correctly when [hostRight]; each guest token
     * maps to whether that guest answers correctly. Afterwards the host moves on to the next round.
     */
    private suspend fun playRound(vm: LiveRoomViewModel, round: Int, hostRight: Boolean, guests: Map<String, Boolean>) {
        if (round == 0) vm.startMatch() else vm.nextRound()
        awaitCondition { vm.data().room.status == RoomStatus.QUESTION && vm.data().room.currentQuestionIndex == round }
        val correct = vm.correctIndex()
        val wrong = (correct + 1) % 4
        val code = vm.data().room.code
        guests.forEach { (token, right) ->
            assertEquals(
                LanAnswerOutcome.Accepted,
                vm.lanDelegate.onRemotePlayerAnswer(code, token, round, if (right) correct else wrong, vm.data().room.matchGeneration)
            )
        }
        if (vm.data().room.hostParticipating) {
            vm.submitMyAnswer(if (hostRight) correct else wrong)
            awaitCondition { vm.data().localPickedIndex != null }
        }
        vm.revealAnswer()
        awaitCondition { vm.data().room.status == RoomStatus.REVEAL }
    }

    private fun toLeaderboard(vm: LiveRoomViewModel) {
        vm.showStandings()
        awaitCondition { vm.data().room.status == RoomStatus.LEADERBOARD }
    }

    private suspend fun LiveRoomViewModel.guest(name: String): String =
        (lanDelegate.onRemotePlayerJoin(data().room.code, name, HeroAttribute.AGILITY, ClientType.APP, null) as LanJoinOutcome.Joined).token

    @Test
    fun `a playing host announces only its own streak`() = runBlocking {
        val cues = Collections.synchronizedList(mutableListOf<Int>())
        val vm = host(cues)
        try {
            val lina = vm.guest("Lina")
            // Lina builds a streak while the host misses: the host device stays quiet.
            playRound(vm, 0, hostRight = false, guests = mapOf(lina to true))
            toLeaderboard(vm)
            playRound(vm, 1, hostRight = true, guests = mapOf(lina to true))
            assertEquals(emptyList<Int>(), cues.toList())
            toLeaderboard(vm)
            playRound(vm, 2, hostRight = true, guests = mapOf(lina to true))
            assertEquals(listOf(2), cues.toList())
            toLeaderboard(vm)
            playRound(vm, 3, hostRight = true, guests = mapOf(lina to false))
            assertEquals(listOf(2, 3), cues.toList())
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `a spectating host announces no streaks`() = runBlocking {
        val cues = Collections.synchronizedList(mutableListOf<Int>())
        val vm = host(cues, hostParticipating = false)
        try {
            val lina = vm.guest("Lina")
            playRound(vm, 0, hostRight = false, guests = mapOf(lina to true))
            toLeaderboard(vm)
            playRound(vm, 1, hostRight = false, guests = mapOf(lina to true))
            assertEquals(2, vm.data().players.single().streak)
            assertEquals(emptyList<Int>(), cues.toList())
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `a silent match announces no streaks on the host`() = runBlocking {
        val cues = Collections.synchronizedList(mutableListOf<Int>())
        val vm = host(cues, soundEnabled = false)
        try {
            playRound(vm, 0, hostRight = true, guests = emptyMap())
            toLeaderboard(vm)
            playRound(vm, 1, hostRight = true, guests = emptyMap())
            assertEquals(false, vm.data().room.soundOn)
            assertEquals(emptyList<Int>(), cues.toList())
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `a joined phone announces its own streak over the LAN`() = runBlocking {
        val hostCues = Collections.synchronizedList(mutableListOf<Int>())
        val phoneCues = Collections.synchronizedList(mutableListOf<Int>())
        val hostVm = host(hostCues, lan = true)
        awaitCondition { hostVm.activeLanPort != null }
        val phone = LiveRoomViewModel(
            sessionConfig = RoomSessionConfig.JoinSession(
                serverBaseUrl = "http://127.0.0.1:${hostVm.activeLanPort}",
                roomCode = hostVm.data().room.code,
                playerName = "Lina",
                playerAvatar = HeroAttribute.INTELLIGENCE
            ),
            appContext = context,
            enableAudio = false,
            enableDiscovery = false,
            clientPollIntervalMs = 40L,
            streakCueObserver = { phoneCues += it }
        )
        try {
            awaitCondition { (phone.uiState.value as? UiState.Success)?.data?.myPlayer != null }
            awaitCondition { hostVm.data().players.size == 2 }

            suspend fun phoneRound(round: Int, phoneRight: Boolean) {
                if (round == 0) hostVm.startMatch() else hostVm.nextRound()
                awaitCondition { phone.data().room.status == RoomStatus.QUESTION && phone.data().room.currentQuestionIndex == round }
                val correct = hostVm.correctIndex()
                phone.submitMyAnswer(if (phoneRight) correct else (correct + 1) % 4)
                awaitCondition { hostVm.data().players.first { it.uid != hostVm.data().room.hostUid }.answered }
                hostVm.submitMyAnswer((correct + 1) % 4)
                awaitCondition { hostVm.data().localPickedIndex != null }
                hostVm.revealAnswer()
                awaitCondition { phone.data().room.status == RoomStatus.REVEAL }
                // Several more polls during the reveal: the cue doesn't repeat.
                val until = System.currentTimeMillis() + 300
                awaitCondition { System.currentTimeMillis() > until }
                toLeaderboard(hostVm)
                awaitCondition { phone.data().room.status == RoomStatus.LEADERBOARD }
            }

            phoneRound(0, phoneRight = true)
            phoneRound(1, phoneRight = true)
            assertEquals(listOf(2), phoneCues.toList())
            phoneRound(2, phoneRight = true)
            assertEquals(listOf(2, 3), phoneCues.toList())
            phoneRound(3, phoneRight = false)
            assertEquals(listOf(2, 3), phoneCues.toList())
            // The host missed every round, so its device announced nothing.
            assertEquals(emptyList<Int>(), hostCues.toList())
        } finally {
            phone.leaveOrCloseRoom {}
            hostVm.leaveOrCloseRoom {}
        }
    }
}
