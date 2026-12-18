package com.davort.airbuzz

import com.davort.airbuzz.data.Entry
import com.davort.airbuzz.data.Kind
import com.davort.airbuzz.data.Result
import com.davort.airbuzz.rules.PendingBuzz
import com.davort.airbuzz.rules.ReconnectQueue
import com.davort.airbuzz.ui.describe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReconnectQueueTest {
    private val ntfy = "io.heckel.ntfy"
    private val t0 = 1_700_000_000_000L

    private fun item(
        key: String,
        taps: Int = 2,
        strong: Boolean = false,
        at: Long = t0,
        pkg: String = ntfy,
    ) = PendingBuzz(
        alertKey = key,
        pkg = pkg,
        appLabel = "ntfy",
        entryTime = at,
        taps = taps,
        strong = strong,
        queuedAtMs = at,
    )

    @Test fun coalescesMultipleMissedAlertsToStrongestTier() {
        val q = ReconnectQueue()
        q.add(item("k1", taps = 1, strong = false, at = t0), t0)
        q.add(item("k2", taps = 2, strong = false, at = t0 + 10_000), t0 + 10_000)
        q.add(item("k3", taps = 3, strong = true, at = t0 + 20_000), t0 + 20_000)
        q.add(item("k4", taps = 2, strong = false, at = t0 + 30_000), t0 + 30_000)

        val batch = q.takeBatch(t0 + 60_000) { true }
        assertNotNull(batch)
        assertEquals(4, batch!!.items.size)
        assertEquals(3, batch.taps)
        assertTrue(batch.strong)
        assertTrue(q.isEmpty)
    }

    @Test fun deduplicatesByKeyKeepingStrongestPattern() {
        val q = ReconnectQueue()
        q.add(item("same", taps = 2, strong = false, at = t0), t0)
        q.add(item("same", taps = 3, strong = true, at = t0 + 5_000), t0 + 5_000)
        q.add(item("same", taps = 1, strong = false, at = t0 + 10_000), t0 + 10_000)

        assertEquals(1, q.size)
        val batch = q.takeBatch(t0 + 15_000) { true }!!
        assertEquals(3, batch.taps)
        assertTrue(batch.strong)
    }

    @Test fun prunesExpiredAndReadElsewhereNotifications() {
        val q = ReconnectQueue(maxAgeMs = 60_000L)
        q.add(item("old", taps = 3, strong = true, at = t0), t0)
        q.add(item("read-on-pc", taps = 2, strong = false, at = t0 + 50_000), t0 + 50_000)
        q.add(item("still-unread", taps = 1, strong = false, at = t0 + 55_000), t0 + 55_000)

        val batch = q.takeBatch(nowMs = t0 + 70_000) { key -> key != "read-on-pc" }
        assertNotNull(batch)
        assertEquals(listOf("still-unread"), batch!!.items.map { it.alertKey })
        assertEquals(1, batch.taps)
        assertFalse(batch.strong)
    }

    @Test fun returnsNullWhenAllItemsDismissedOrExpired() {
        val q = ReconnectQueue(maxAgeMs = 10_000L)
        q.add(item("k1", taps = 2, at = t0), t0)
        assertTrue(q.removeByKey("k1"))
        assertFalse(q.removeByKey("k1"))
        assertNull(q.takeBatch(t0 + 1_000) { true })

        q.add(item("k2", taps = 3, at = t0), t0)
        assertNull(q.takeBatch(t0 + 20_000) { true })
        assertTrue(q.isEmpty)
    }

    @Test fun requeuePreservesUnexpiredAndDropsExpired() {
        val q = ReconnectQueue(maxAgeMs = 60_000L)
        val a = item("a", taps = 2, at = t0)
        val b = item("b", taps = 3, strong = true, at = t0 + 40_000)
        q.requeue(listOf(a, b), nowMs = t0 + 70_000)
        assertEquals(listOf("b"), q.snapshot().map { it.alertKey })
    }

    @Test fun drainCoveredByCoversWeakerAndPreservesStronger() {
        val q = ReconnectQueue()
        q.add(item("weak", taps = 1, strong = false, at = t0), t0)
        q.add(item("same", taps = 2, strong = false, at = t0 + 1_000), t0 + 1_000)
        q.add(item("stronger-strength", taps = 2, strong = true, at = t0 + 2_000), t0 + 2_000)
        q.add(item("more-taps", taps = 3, strong = false, at = t0 + 3_000), t0 + 3_000)

        val covered = q.drainCoveredBy(taps = 2, strong = false, nowMs = t0 + 5_000)
        assertEquals(setOf("weak", "same"), covered.map { it.alertKey }.toSet())
        assertEquals(setOf("stronger-strength", "more-taps"), q.snapshot().map { it.alertKey }.toSet())
    }

    @Test fun respectsMaxItemsCapacity() {
        val q = ReconnectQueue(maxItems = 3)
        (1..5).forEach { i -> q.add(item("k$i", taps = 1, at = t0 + i * 1_000L), t0 + i * 1_000L) }
        assertEquals(listOf("k3", "k4", "k5"), q.snapshot().map { it.alertKey })
    }

    @Test fun describeFormatsReconnectEntryCleanly() {
        val e = Entry(
            time = t0,
            kind = Kind.MESSAGE,
            pkg = ntfy,
            appLabel = "ntfy",
            who = "Alert",
            number = null,
            result = Result.BUZZED,
            reason = Engine.RECONNECT_REASON,
            taps = 3,
        )
        assertEquals("ntfy · Alert" to "Buzzed 3× · on reconnect", describe(e))
        assertEquals("ntfy · Alert" to "Buzzed · on reconnect", describe(e.copy(taps = null)))
    }
}
