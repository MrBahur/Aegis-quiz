package com.example.viewmodel

import android.content.Context
import android.os.Looper
import android.os.SystemClock
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewmodel.CreationExtras
import androidx.test.core.app.ApplicationProvider
import com.example.audio.DotaVoiceResolver
import com.example.data.dota.AttributeFilter
import com.example.data.dota.DotaQuizEngine
import com.example.data.dota.HeroAttribute
import com.example.data.local.ClientType
import com.example.data.local.PhaseTimingConfig
import com.example.data.local.PlayerPrefsStore
import com.example.data.local.RoomSessionConfig
import com.example.data.local.RoomStatus
import com.example.data.local.STALE_PLAYER_MS
import com.example.web.LanAnswerOutcome
import com.example.web.LanJoinOutcome
import com.example.web.LanStateOutcome
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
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
import java.net.ConnectException
import java.net.Socket
import java.time.Duration

/** Regressions for the Android parity fixes: presence, deadlines, phase binding, ranks, routes, audio. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class LiveRoomParityTest {

    private val context: Context get() = ApplicationProvider.getApplicationContext()

    /**
     * Monotonic test clock: follows Robolectric's looper clock (so phase timers progress while the
     * looper idles) plus a skew tests can bump to jump straight to a deadline or a stale presence.
     */
    private var skewMs = 0L
    private var nowMs: Long
        get() = SystemClock.uptimeMillis() + skewMs
        set(value) { skewMs = value - SystemClock.uptimeMillis() }

    private fun awaitCondition(timeoutMs: Long = 4_000, predicate: () -> Boolean) {
        val looper = Shadows.shadowOf(Looper.getMainLooper())
        val until = System.currentTimeMillis() + timeoutMs
        while (!predicate()) {
            looper.idleFor(Duration.ofMillis(25))
            if (predicate()) return
            if (System.currentTimeMillis() > until) throw AssertionError("Timed out after ${timeoutMs}ms")
            Thread.sleep(10)
        }
    }

    /** Idles the main looper for [ms] of looper time (presence ticks, fast-reveal delays). */
    private fun idle(ms: Long) {
        Shadows.shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(ms))
    }

    private fun LiveRoomViewModel.data(): LiveRoomUiData = (uiState.value as UiState.Success).data

    private fun host(
        rounds: Int = 3,
        timeLimitSec: Int = 30,
        timing: PhaseTimingConfig = PhaseTimingConfig(getReadyMs = 40L, revealMs = 0L, leaderboardMs = 0L, fastRevealMs = 5_000L),
        hostParticipating: Boolean = true,
        lan: Boolean = false,
        address: () -> String? = { "192.168.43.1" }
    ) = LiveRoomViewModel(
        sessionConfig = RoomSessionConfig.HostSession(
            hostName = "Host",
            hostAvatar = HeroAttribute.STRENGTH,
            roundCount = rounds,
            timeLimitSec = timeLimitSec,
            attributeFilter = AttributeFilter.ALL,
            hostParticipating = hostParticipating
        ),
        appContext = context,
        timingConfig = timing,
        enableLanServer = lan,
        enableAudio = false,
        clockMs = { nowMs },
        enableDiscovery = false,
        lanPortRange = 0..0,
        lanAddressProvider = address
    ).also { vm -> awaitCondition { vm.uiState.value is UiState.Success } }

    private suspend fun LiveRoomViewModel.join(name: String, type: ClientType = ClientType.WEB, token: String? = null) =
        lanDelegate.onRemotePlayerJoin(data().room.code, name, HeroAttribute.AGILITY, type, token)

    private suspend fun LiveRoomViewModel.poll(token: String?) =
        lanDelegate.buildStateSnapshot(data().room.code, token)

    private suspend fun LiveRoomViewModel.snap(token: String? = null) =
        (poll(token) as LanStateOutcome.Snapshot).data

    private suspend fun LiveRoomViewModel.correctIndex() = snap().question!!.correctIndex

    @Test
    fun `answers at or after the authoritative deadline are refused before the timer fires`() = runBlocking {
        val vm = host(timeLimitSec = 10)
        try {
            val g1 = vm.join("Lina") as LanJoinOutcome.Joined
            val g2 = vm.join("Axe") as LanJoinOutcome.Joined
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val code = vm.data().room.code

            // Jump to 1 ms before the deadline the host itself publishes.
            nowMs += vm.snap().remainingMs - 1
            assertEquals(LanAnswerOutcome.Accepted, vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 0, 1, 1))
            nowMs += 1
            val late = vm.lanDelegate.onRemotePlayerAnswer(code, g2.token, 0, 1, 1)
            assertTrue(late is LanAnswerOutcome.Rejected)
            assertEquals("time_up", (late as LanAnswerOutcome.Rejected).reason)
            assertEquals(RoomStatus.QUESTION, vm.data().room.status)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `answers bound to another match or round are refused`() = runBlocking {
        val vm = host()
        try {
            val g1 = vm.join("Lina") as LanJoinOutcome.Joined
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val code = vm.data().room.code
            val stale = vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 1, 0, 1) as LanAnswerOutcome.Rejected
            assertEquals("stale_round", stale.reason)
            val oldMatch = vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 0, 0, 7) as LanAnswerOutcome.Rejected
            assertEquals("stale_match", oldMatch.reason)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `a double tap on the host controls advances one phase only`() = runBlocking {
        val vm = host(rounds = 3)
        try {
            vm.join("Lina")
            vm.startMatch()
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            assertEquals(0, vm.data().room.currentQuestionIndex)

            vm.revealAnswer()
            vm.revealAnswer()
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }
            vm.showStandings()
            vm.showStandings() // bound to REVEAL; must not skip the scoreboard
            awaitCondition { vm.data().room.status == RoomStatus.LEADERBOARD }
            idle(200)
            assertEquals(RoomStatus.LEADERBOARD, vm.data().room.status)
            assertEquals(0, vm.data().room.currentQuestionIndex)

            vm.nextRound()
            vm.nextRound() // bound to round 0's LEADERBOARD; must not skip round 2
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            assertEquals(1, vm.data().room.currentQuestionIndex)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `stale lobby guests free their seat and can rejoin with their token`() = runBlocking {
        val vm = host()
        try {
            val g1 = vm.join("Lina") as LanJoinOutcome.Joined
            val g2 = vm.join("Axe") as LanJoinOutcome.Joined
            assertEquals(3, vm.data().players.size)

            nowMs += STALE_PLAYER_MS + 1
            vm.poll(g2.token) // g2 keeps polling, g1 went quiet
            awaitCondition { vm.data().players.none { it.uid == g1.playerId } }
            assertTrue(vm.data().players.any { it.uid == g2.playerId })
            assertTrue(vm.poll(g1.token) is LanStateOutcome.SessionExpired)

            val back = vm.join("Lina", token = g1.token) as LanJoinOutcome.Joined
            assertEquals(g1.playerId, back.playerId)
            assertEquals(3, vm.data().players.size)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `leave, inactivity and rejoin stay separate mid-match and counts share one roster`() = runBlocking {
        val vm = host(timeLimitSec = 60)
        try {
            val g1 = vm.join("Lina") as LanJoinOutcome.Joined
            val g2 = vm.join("Axe") as LanJoinOutcome.Joined
            val g3 = vm.join("Pudge") as LanJoinOutcome.Joined
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val code = vm.data().room.code
            assertEquals(4, vm.snap().activeCount)

            // g1 leaves explicitly: revoked, counted out, never revived by later traffic.
            vm.lanDelegate.onRemotePlayerLeave(code, g1.token)
            assertTrue(vm.poll(g1.token) is LanStateOutcome.SessionExpired)
            val rejoin = vm.join("Lina", token = g1.token) as LanJoinOutcome.Rejected
            assertEquals("session_expired", rejoin.reason)
            assertEquals("started", (vm.join("Late") as LanJoinOutcome.Rejected).reason)

            // g2 goes quiet: inactive, but keeps its seat and comes back on its next poll.
            nowMs += STALE_PLAYER_MS + 1
            vm.poll(g3.token)
            awaitCondition { vm.data().players.first { it.uid == g2.playerId }.connected.not() }
            assertFalse(vm.data().players.first { it.uid == g1.playerId }.connected)

            vm.lanDelegate.onRemotePlayerAnswer(code, g3.token, 0, 0, 1)
            val counts = vm.snap(g3.token)
            assertEquals("host + g3", 2, counts.activeCount)
            assertEquals(1, counts.answeredCount)
            assertTrue(counts.answeredCount <= counts.activeCount)

            vm.poll(g2.token)
            assertTrue(vm.data().players.first { it.uid == g2.playerId }.connected)
            assertEquals(3, vm.snap().activeCount)
            idle(1_500) // presence ticks must not resurrect the leaver
            assertFalse(vm.data().players.first { it.uid == g1.playerId }.connected)
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `fast reveal rechecks eligibility when an inactive player returns`() = runBlocking {
        val vm = host(
            timeLimitSec = 60,
            timing = PhaseTimingConfig(getReadyMs = 40L, revealMs = 0L, leaderboardMs = 0L, fastRevealMs = 400L)
        )
        try {
            val g1 = vm.join("Lina") as LanJoinOutcome.Joined
            val g2 = vm.join("Axe") as LanJoinOutcome.Joined
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val code = vm.data().room.code

            nowMs += STALE_PLAYER_MS + 1
            vm.poll(g1.token)
            awaitCondition { !vm.data().players.first { it.uid == g2.playerId }.connected }

            val correct = vm.correctIndex()
            vm.submitMyAnswer(correct)
            vm.lanDelegate.onRemotePlayerAnswer(code, g1.token, 0, correct, 1)
            awaitCondition { runBlocking { vm.snap().answeredCount } == 2 }
            // Everyone active has answered, so the fast reveal is pending. g2 comes back first.
            vm.poll(g2.token)
            idle(800)
            assertEquals(RoomStatus.QUESTION, vm.data().room.status)

            vm.lanDelegate.onRemotePlayerAnswer(code, g2.token, 0, correct, 1)
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `the host publishes ranks and pre-round ranks with the shared tie policy`() = runBlocking {
        val vm = host(rounds = 2, hostParticipating = false)
        try {
            val emile = vm.join("Émile") as LanJoinOutcome.Joined
            val emma = vm.join("emma") as LanJoinOutcome.Joined
            val zed = vm.join("Zed") as LanJoinOutcome.Joined
            vm.startMatch()
            awaitCondition { vm.data().room.status == RoomStatus.QUESTION }
            val code = vm.data().room.code
            val correct = vm.correctIndex()
            // Same instant -> same points for both correct answers: a tie broken by name code units.
            vm.lanDelegate.onRemotePlayerAnswer(code, emile.token, 0, correct, 1)
            vm.lanDelegate.onRemotePlayerAnswer(code, emma.token, 0, correct, 1)
            vm.lanDelegate.onRemotePlayerAnswer(code, zed.token, 0, (correct + 1) % 4, 1)
            vm.revealAnswer()
            awaitCondition { vm.data().room.status == RoomStatus.REVEAL }

            val players = vm.snap().players.filter { it.uid != vm.data().room.hostUid }
            val byUid = players.associateBy { it.uid }
            assertEquals(byUid.getValue(emile.playerId).score, byUid.getValue(emma.playerId).score)
            assertEquals(1, byUid.getValue(emma.playerId).rank)
            assertEquals(2, byUid.getValue(emile.playerId).rank)
            assertEquals(3, byUid.getValue(zed.playerId).rank)
            players.forEach { assertTrue("prevRank published for ${it.displayName}", it.prevRank > 0) }
        } finally {
            vm.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `invite address is reported unavailable instead of advertising loopback`() = runBlocking {
        val none = host(lan = true, address = { null })
        try {
            assertNull(none.data().lanServerUrl)
            assertNull(none.data().lanJoinUrl)
            assertNotNull(none.data().lanServerError)
            assertNotNull(none.activeLanPort)
        } finally {
            none.leaveOrCloseRoom {}
        }
        val wifi = host(lan = true, address = { "192.168.43.1" })
        try {
            val port = wifi.activeLanPort!!
            assertEquals("http://192.168.43.1:$port/?code=${wifi.data().room.code}", wifi.data().lanJoinUrl)
            assertNull(wifi.data().lanServerError)
        } finally {
            wifi.leaveOrCloseRoom {}
        }
    }

    @Test
    fun `the room shell keeps the room across recreation and ending it frees the port`() {
        val handle = SavedStateHandle()
        val shell = RoomShellViewModel(handle)
        val route = shell.startSession(
            RoomSessionConfig.HostSession("Host", HeroAttribute.STRENGTH, 3, 15, AttributeFilter.ALL, true)
        )
        val factory = object : ViewModelProvider.Factory {
            @Suppress("UNCHECKED_CAST")
            override fun <T : androidx.lifecycle.ViewModel> create(modelClass: Class<T>, extras: CreationExtras): T =
                LiveRoomViewModel(
                    route.config, context, enableAudio = false, enableDiscovery = false,
                    lanPortRange = 0..0, lanAddressProvider = { "192.168.43.1" }
                ) as T
        }
        fun roomVm() = ViewModelProvider.create(shell.roomStoreOwner, factory)["room_${route.id}", LiveRoomViewModel::class.java]

        val first = roomVm()
        awaitCondition { first.activeLanPort != null }
        val port = first.activeLanPort!!
        // A configuration change re-resolves the same ViewModel from the surviving shell store.
        assertTrue(first === roomVm())
        Socket("127.0.0.1", port).close()

        shell.endSession()
        assertNull(shell.route.value)
        awaitCondition { runCatching { Socket("127.0.0.1", port).close() }.exceptionOrNull() is ConnectException }

        // Host routes are not restored after process death; guest routes are.
        assertNull(RoomShellViewModel(handle).route.value)
        val guest = shell.startSession(
            RoomSessionConfig.JoinSession("http://192.168.43.1:8080", "K7M9P2", "Lina", HeroAttribute.INTELLIGENCE)
        )
        val restored = RoomShellViewModel(handle).route.value!!
        assertEquals(guest.id, restored.id)
        assertEquals(guest.config, restored.config)
        shell.endSession()
        assertNull(RoomShellViewModel(handle).route.value)
    }

    @Test
    fun `a cancelled bundled manifest load is retried by the next session`() = runBlocking {
        DotaVoiceResolver.resetCacheForTests()
        val original = DotaVoiceResolver.bundledManifestLoader
        val started = CompletableDeferred<Unit>()
        try {
            DotaVoiceResolver.bundledManifestLoader = { started.complete(Unit); awaitCancellation() }
            val axe = DotaQuizEngine.allQuotes.first { it.heroId == "axe" }
            val pending = async(Dispatchers.Default) { DotaVoiceResolver.resolveVoiceForQuote(context, axe.id, axe.quote) }
            withTimeout(5_000) { started.await() }
            pending.cancel()
            runCatching { pending.await() }

            DotaVoiceResolver.bundledManifestLoader = original
            val resolved = DotaVoiceResolver.resolveVoiceForQuote(context, axe.id, axe.quote)
            assertNotNull("the cancelled attempt must not mark the bundled manifest as missing", resolved)
        } finally {
            DotaVoiceResolver.bundledManifestLoader = original
            DotaVoiceResolver.resetCacheForTests()
        }
    }

    @Test
    fun `resume tokens move out of the backed-up profile prefs`() {
        val profile = context.getSharedPreferences("aegis_quiz_prefs", Context.MODE_PRIVATE)
        val legacyKey = "resume_token_http://192.168.1.5:8080_K7M9P2"
        profile.edit().putString(legacyKey, "old_secret").putString("last_nickname", "Lina").commit()

        val store = PlayerPrefsStore(context)
        assertEquals("old_secret", store.getResumeToken("http://192.168.1.5:8080", "K7M9P2"))
        assertFalse(profile.contains(legacyKey))
        val sessions = context.getSharedPreferences(PlayerPrefsStore.SESSION_PREFS_NAME, Context.MODE_PRIVATE)
        assertTrue(sessions.contains(legacyKey))
    }

    @Test
    fun `backup rules exclude the session prefs`() {
        for (res in listOf(com.example.R.xml.backup_rules, com.example.R.xml.data_extraction_rules)) {
            val xml = context.resources.getXml(res)
            val excluded = mutableListOf<String>()
            while (xml.next() != org.xmlpull.v1.XmlPullParser.END_DOCUMENT) {
                if (xml.eventType == org.xmlpull.v1.XmlPullParser.START_TAG && xml.name == "exclude") {
                    excluded += xml.getAttributeValue(null, "path").orEmpty()
                }
            }
            assertTrue("$res excludes: $excluded", "${PlayerPrefsStore.SESSION_PREFS_NAME}.xml" in excluded)
        }
    }
}
