package com.davort.airbuzz

import android.content.Context
import androidx.activity.ComponentActivity
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ApplicationProvider
import com.davort.airbuzz.band.AirHaptics
import com.davort.airbuzz.band.BandCommand
import com.davort.airbuzz.band.BandResult
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.data.Result
import com.davort.airbuzz.data.SettingsStore
import com.davort.airbuzz.rules.MatchField
import com.davort.airbuzz.rules.MessageFrom
import com.davort.airbuzz.rules.MessagePriority
import com.davort.airbuzz.rules.MessageRule
import com.davort.airbuzz.rules.Moment
import com.davort.airbuzz.rules.Settings
import com.davort.airbuzz.rules.ThemeMode
import com.davort.airbuzz.ui.AirBuzzTheme
import com.davort.airbuzz.ui.LocalAirColors
import com.davort.airbuzz.ui.SettingsScreen
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w390dp-h844dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ReconnectCatchUpEngineTest {

    @get:Rule
    val composeRule = createAndroidComposeRule<ComponentActivity>()

    private val ntfy = "io.heckel.ntfy"
    private val gmail = "com.google.android.gm"
    private var fakeNow = System.currentTimeMillis()

    private fun okResult(taps: Int) = BandResult(
        ok = true, message = "Buzzed.", firstBuzzMs = 300L, totalMs = 500L,
        taps = taps, handshakes = 1, wrongKeys = 0, lostRaces = 0, link = "open", phases = emptyMap(),
    )

    private fun failResult(msg: String = "Couldn't reach your Fitbit Air.") = BandResult(
        ok = false, message = msg, firstBuzzMs = null, totalMs = 500L,
        taps = 0, handshakes = 0, wrongKeys = 0, lostRaces = 0, link = "new", phases = emptyMap(),
    )

    private fun setupEngine(
        apps: Set<String> = setOf(gmail),
        rules: List<MessageRule> = listOf(
            MessageRule(id = "r-alert", pkg = ntfy, matchField = MatchField.TEXT_OR_TITLE, pattern = "🚨", taps = 3, strong = true, bypassMerge = true),
            MessageRule(id = "r-ping", pkg = ntfy, matchField = MatchField.TEXT_OR_TITLE, pattern = "💬", taps = 2, strong = null, bypassMerge = false),
        ),
        buzzOnReconnect: Boolean = true,
        quietHours: Boolean = false,
        quietDnd: Boolean = true,
    ): Engine {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val engine = app.engine
        engine.reconnectQueue.clear()
        engine.clockMs = { fakeNow }
        engine.messageRetryForMs = 0L // fail immediately after 1st failed attempt for deterministic tests
        engine.reconnectDeliverDelayMs = 3_200L
        engine.canReachBandHardware = { true }
        engine.wakeAlarmScheduler = {}
        engine.isShowing = { true }
        engine.currentMoment = { Moment(nowMs = fakeNow, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false) }
        engine.store.update {
            Settings(
                enabled = true,
                onboarded = true,
                theme = ThemeMode.DARK,
                apps = apps,
                messageTaps = 1,
                strong = false,
                quietHours = quietHours,
                quietDnd = quietDnd,
                messageRules = rules,
                buzzOnReconnect = buzzOnReconnect,
            )
        }
        return engine
    }

    private fun flushMain(advanceMs: Long = 0L) {
        val looper = Shadows.shadowOf(android.os.Looper.getMainLooper())
        if (advanceMs > 0) looper.idleFor(advanceMs, TimeUnit.MILLISECONDS) else looper.idle()
    }

    @Test
    fun buzzOnReconnectDefaultsTrueAcrossFreshAndLegacySettings() {
        assertTrue(Settings().buzzOnReconnect)
        val legacy = SettingsStore.decode(JSONObject().put("enabled", true))
        assertTrue(legacy.buzzOnReconnect)
        val off = SettingsStore.decode(SettingsStore.encode(Settings(buzzOnReconnect = false)))
        assertFalse(off.buzzOnReconnect)
    }

    @Test
    fun missedAlertsAcrossRulesAndOtherMessagesDeliverCoalescedStrongestOnReconnect() {
        val engine = setupEngine()
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) {
                delivered += t
                buzzed()
                done(okResult(t.count))
            } else {
                done(failResult())
            }
        }

        // Band is out of range: 1x default Gmail + 2x Ping + 3x Strong Alert all miss
        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)

        engine.onMessage("k-gmail", gmail, "Gmail", "Newsletter", MessageFrom(title = "Newsletter", body = "Hi"), m0, t0)
        flushMain()
        fakeNow += 20_000L
        engine.onMessage("k-ping", ntfy, "ntfy", "Ping", MessageFrom(title = "Ping", body = "💬 Hello"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()
        fakeNow += 20_000L
        engine.onMessage("k-alert", ntfy, "ntfy", "Alert", MessageFrom(title = "Alert", body = "🚨 URGENT"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()

        assertEquals(3, engine.reconnectQueue.size)
        assertTrue(delivered.isEmpty())

        // User walks back into BLE range 5 minutes later
        fakeNow += 5 * 60_000L
        bandInRange = true
        engine.onBandLinkChanged(true)
        // Before 3.2s settle delay finishes, nothing fired yet
        flushMain(1_500L)
        assertTrue(delivered.isEmpty())

        // After settle delay -> single coalesced 3x STRONG catch-up buzz!
        flushMain(2_500L)
        assertEquals(1, delivered.size)
        assertEquals(3, delivered[0].count)
        assertEquals(AirHaptics.HIGH, delivered[0].strength)
        assertTrue(engine.reconnectQueue.isEmpty)

        // All 3 original ActivityLog entries updated from FAILED -> BUZZED (on reconnect)
        val entries = engine.log.entries.value.filter { it.kind == Kind.MESSAGE && it.time >= t0 }
        assertEquals(3, entries.size)
        assertTrue(entries.all { it.result == Result.BUZZED && it.reason == Engine.RECONNECT_REASON })
        assertEquals(listOf(1, 2, 3), entries.map { it.taps })
    }

    @Test
    fun briefLinkFlickerDuringSettleWindowCancelsUntilStableReconnect() {
        val engine = setupEngine()
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k1", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 Hey"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        // Link flickers UP then drops 1s later -> must NOT buzz
        bandInRange = true
        engine.onBandLinkChanged(true)
        flushMain(1_000L)
        engine.onBandLinkChanged(false)
        flushMain(4_000L)
        assertTrue(delivered.isEmpty())
        assertEquals(1, engine.reconnectQueue.size)

        // Real stable reconnect -> delivers 2x cleanly
        engine.onBandLinkChanged(true)
        flushMain(3_500L)
        assertEquals(1, delivered.size)
        assertEquals(2, delivered[0].count)
        assertTrue(engine.reconnectQueue.isEmpty)
    }

    @Test
    fun unlockingPhoneOrDismissingNotificationCancelsCatchUp() {
        val engine = setupEngine()
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k1", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 First"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        // 1. Unlock phone -> clears queue; later reconnect produces zero buzz
        engine.onUnlocked()
        assertTrue(engine.reconnectQueue.isEmpty)
        bandInRange = true
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertTrue(delivered.isEmpty())

        // 2. Notification dismissed / read elsewhere -> zero buzz on reconnect
        bandInRange = false
        engine.onBandLinkChanged(false)
        fakeNow += 30_000L
        engine.onMessage("k2", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 Dismissed"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()
        fakeNow += 20_000L
        engine.onMessage("k3", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 ReadElsewhere"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()
        assertEquals(2, engine.reconnectQueue.size)

        engine.onMessageDismissed("k2")
        engine.isShowing = { key -> key != "k3" }
        bandInRange = true
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertTrue(delivered.isEmpty())
        assertTrue(engine.reconnectQueue.isEmpty)
    }

    @Test
    fun quietHoursAndDndDeferCatchUpUntilQuietEnds() {
        val engine = setupEngine(quietHours = true, quietDnd = true)
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 22 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k1", ntfy, "ntfy", "Alert", MessageFrom(body = "🚨 Late"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        // Band reconnects during DND -> must NOT buzz, stays safely queued
        bandInRange = true
        engine.currentMoment = { Moment(nowMs = fakeNow, minuteOfDay = 22 * 60 + 5, doNotDisturb = true, phoneInUse = false) }
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertTrue(delivered.isEmpty())
        assertEquals(1, engine.reconnectQueue.size)

        // DND ends and band reconnects again -> delivers 3x Strong
        engine.onBandLinkChanged(false)
        engine.currentMoment = { Moment(nowMs = fakeNow, minuteOfDay = 22 * 60 + 10, doNotDisturb = false, phoneInUse = false) }
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertEquals(1, delivered.size)
        assertEquals(3, delivered[0].count)
        assertEquals(AirHaptics.HIGH, delivered[0].strength)
    }

    @Test
    fun failedCatchUpRequeuesForNextReconnectWithoutLosingAlert() {
        val engine = setupEngine()
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k1", ntfy, "ntfy", "Alert", MessageFrom(body = "🚨 Urgent"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        // Brief doorway reconnect: link says up, but BLE write fails (band already walked away)
        bandInRange = false
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertTrue(delivered.isEmpty())
        assertEquals(1, engine.reconnectQueue.size) // Re-queued, not lost!

        // Real reconnect later succeeds
        engine.onBandLinkChanged(false)
        bandInRange = true
        engine.onBandLinkChanged(true)
        flushMain(4_000L)
        assertEquals(1, delivered.size)
        assertEquals(3, delivered[0].count)
        assertTrue(engine.reconnectQueue.isEmpty)
    }

    @Test
    fun silentSpellRecoveryAndMixedUrgencyFreshMessageWorkCleanly() {
        val engine = setupEngine()
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        // 1. Urgent 3x Strong misses while away
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k-urg", ntfy, "ntfy", "Alert", MessageFrom(body = "🚨 Critical"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        // 2. Band recovers and a weaker 2x message arrives immediately -> must NOT swallow the 3x Strong!
        bandInRange = true
        fakeNow += 25_000L
        engine.onMessage("k-ping", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 Normal"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain(1_000L)
        assertEquals(2, delivered.size)
        assertEquals(listOf(2, 3), delivered.map { it.count })
        assertEquals(AirHaptics.HIGH, delivered[1].strength)
        assertTrue(engine.reconnectQueue.isEmpty)

        // 3. Silent spell recovery via onHeardAgain delivers immediately
        delivered.clear()
        bandInRange = false
        fakeNow += 25_000L
        engine.onMessage("k-silent", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 AfterSilent"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)
        bandInRange = true
        engine.onHeardAgain()
        flushMain()
        assertEquals(1, delivered.size)
        assertEquals(2, delivered[0].count)
        assertTrue(engine.reconnectQueue.isEmpty)
    }

    @Test
    fun settingsToggleDisablesBuzzOnReconnectAndClearsPendingQueue() {
        val engine = setupEngine(buzzOnReconnect = true)
        engine.runBand = { _, _, done -> done(failResult()) }
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k1", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 Pending"), m0, t0)
        flushMain()
        assertEquals(1, engine.reconnectQueue.size)

        composeRule.setContent {
            val s by engine.store.settings.collectAsStateWithLifecycle()
            AirBuzzTheme(s) {
                Box(Modifier.fillMaxSize().background(LocalAirColors.current.bg)) {
                    SettingsScreen(engine = engine, s = s, go = {})
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Buzz on reconnect").performScrollTo().assertIsDisplayed().performClick()
        composeRule.waitForIdle()
        flushMain()

        assertFalse(engine.store.settings.value.buzzOnReconnect)
        assertTrue(engine.reconnectQueue.isEmpty)

        // Further missed messages are not queued while disabled
        fakeNow += 25_000L
        engine.onMessage("k2", ntfy, "ntfy", "Ping", MessageFrom(body = "💬 IgnoredForReconnect"), m0.copy(nowMs = fakeNow), fakeNow)
        flushMain()
        assertTrue(engine.reconnectQueue.isEmpty)
    }

    @Test
    fun recoverableOutOfReachDefersQuietlyWithoutMissedComplaintAndUsesWakeAlarm() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        nm.cancelAll()

        val engine = setupEngine(buzzOnReconnect = true)
        val alarmCalls = mutableListOf<Long?>()
        engine.wakeAlarmScheduler = { alarmCalls += it }
        var bandInRange = false
        val delivered = mutableListOf<BandCommand.Taps>()
        engine.runBand = { cmd, buzzed, done ->
            val t = cmd as BandCommand.Taps
            if (bandInRange) { delivered += t; buzzed(); done(okResult(t.count)) } else done(failResult())
        }

        engine.onBandLinkChanged(false)
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k-quiet", ntfy, "ntfy", "gmail", MessageFrom(title = "gmail", body = "💬 Новое письмо"), m0, t0)
        flushMain()

        // Queued silently: NO loud "your Fitbit Air didn't buzz" notification, ActivityLog shows waiting, wake alarm armed
        assertEquals(1, engine.reconnectQueue.size)
        assertFalse(com.davort.airbuzz.service.Notifications.missedShowing(app))
        val waitingEntry = engine.log.entries.value.last { it.time == t0 && it.pkg == ntfy }
        assertEquals(Engine.WAITING_RECONNECT_REASON, waitingEntry.reason)
        assertEquals("Waiting for your Fitbit Air", com.davort.airbuzz.ui.describe(waitingEntry).second)
        assertTrue("Expected Doze wake alarm to be scheduled", alarmCalls.any { it != null && it > 0L })

        // Reconnect succeeds -> delivers 2x, updates ActivityLog to delivered on reconnect, cancels wake alarm
        bandInRange = true
        engine.onBandLinkChanged(true)
        flushMain(3_500L)
        assertEquals(1, delivered.size)
        assertEquals(2, delivered[0].count)
        assertTrue(engine.reconnectQueue.isEmpty)
        val deliveredEntry = engine.log.entries.value.last { it.time == t0 && it.pkg == ntfy }
        assertEquals(Result.BUZZED, deliveredEntry.result)
        assertEquals(Engine.RECONNECT_REASON, deliveredEntry.reason)
        assertEquals(null, alarmCalls.last())
    }

    @Test
    fun unrecoverableFailureStillNotifiesAndWakeCheckExpiresStaleWaitingAlerts() {
        val app = ApplicationProvider.getApplicationContext<AirBuzzApp>()
        val nm = app.getSystemService(android.app.NotificationManager::class.java)
        nm.cancelAll()

        // 1. Hardware unavailable (e.g. Bluetooth off / no paired Air) -> MUST still notify user immediately
        val engine = setupEngine(buzzOnReconnect = true)
        engine.canReachBandHardware = { false }
        engine.runBand = { _, _, done -> done(failResult("Bluetooth is off.")) }
        val t0 = fakeNow
        val m0 = Moment(nowMs = t0, minuteOfDay = 14 * 60, doNotDisturb = false, phoneInUse = false)
        engine.onMessage("k-bt-off", ntfy, "ntfy", "gmail", MessageFrom(body = "💬 BT off"), m0, t0)
        flushMain()
        assertTrue(com.davort.airbuzz.service.Notifications.missedShowing(app))

        // 2. Unlocking while waiting marks entry as seen (SKIPPED), and >4h expiry marks as FAILED
        nm.cancelAll()
        engine.canReachBandHardware = { true }
        engine.runBand = { _, _, done -> done(failResult()) }
        fakeNow += 30_000L
        val t1 = fakeNow
        engine.onMessage("k-unlock", ntfy, "ntfy", "gmail", MessageFrom(body = "💬 Unlock"), m0.copy(nowMs = t1), t1)
        flushMain()
        assertEquals(Engine.WAITING_RECONNECT_REASON, engine.log.entries.value.last { it.time == t1 }.reason)
        engine.onUnlocked()
        assertEquals(Result.SKIPPED, engine.log.entries.value.last { it.time == t1 }.result)

        fakeNow += 30_000L
        val t2 = fakeNow
        engine.onMessage("k-expire", ntfy, "ntfy", "gmail", MessageFrom(body = "💬 Expire"), m0.copy(nowMs = t2), t2)
        flushMain()
        assertEquals(Engine.WAITING_RECONNECT_REASON, engine.log.entries.value.last { it.time == t2 }.reason)
        // Advance > 4 hours and run Doze wake check
        fakeNow += com.davort.airbuzz.rules.ReconnectQueue.DEFAULT_MAX_AGE_MS + 60_000L
        engine.onWakeCheck()
        assertTrue(engine.reconnectQueue.isEmpty)
        val expiredEntry = engine.log.entries.value.last { it.time == t2 }
        assertEquals(Result.FAILED, expiredEntry.result)
        assertEquals("Couldn’t reach your Fitbit Air", com.davort.airbuzz.ui.describe(expiredEntry).second)
    }
}
