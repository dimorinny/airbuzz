package com.davort.airbuzz.rules

/**
 * One missed message buzz saved for automatic delivery once the Fitbit Air reconnects.
 * Holds only routing metadata (never message body text).
 */
data class PendingBuzz(
    val alertKey: String,
    val pkg: String,
    val appLabel: String,
    val entryTime: Long,
    val taps: Int,
    val strong: Boolean,
    val queuedAtMs: Long,
)

/** Coalesced catch-up command taking the highest urgency across all active missed alerts. */
data class CatchUpBatch(
    val items: List<PendingBuzz>,
    val taps: Int,
    val strong: Boolean,
)

/**
 * Bounded, expiry-aware queue of unread missed message buzzes waiting for the Fitbit Air to come
 * back in BLE range. Deduplicates by notification [PendingBuzz.alertKey], drops items that expire
 * or are dismissed/read elsewhere, and coalesces multiple missed alerts into one strongest buzz.
 */
class ReconnectQueue(
    private val maxAgeMs: Long = DEFAULT_MAX_AGE_MS,
    private val maxItems: Int = DEFAULT_MAX_ITEMS,
) {
    private val items = ArrayList<PendingBuzz>()

    val size: Int get() = items.size
    val isEmpty: Boolean get() = items.isEmpty()

    fun snapshot(): List<PendingBuzz> = items.toList()

    /** Adds or upgrades a missed alert by [PendingBuzz.alertKey], pruning expired entries first. */
    fun add(item: PendingBuzz, nowMs: Long) {
        pruneExpired(nowMs)
        val clamped = item.copy(taps = item.taps.coerceIn(Rules.MIN_TAPS, Rules.MAX_TAPS))
        val idx = items.indexOfFirst { it.alertKey == clamped.alertKey }
        if (idx >= 0) {
            val prev = items[idx]
            items[idx] = clamped.copy(
                taps = maxOf(prev.taps, clamped.taps),
                strong = prev.strong || clamped.strong,
            )
        } else {
            items.add(clamped)
            while (items.size > maxItems) items.removeAt(0)
        }
    }

    /** Re-queues items whose catch-up buzz failed (e.g. a brief doorway reconnect), skipping expired ones. */
    fun requeue(failedItems: List<PendingBuzz>, nowMs: Long) {
        pruneExpired(nowMs)
        for (item in failedItems) {
            if (nowMs - item.queuedAtMs <= maxAgeMs) add(item, nowMs)
        }
    }

    /** Removes a pending buzz whose notification was dismissed by the user. */
    fun removeByKey(alertKey: String): Boolean = items.removeAll { it.alertKey == alertKey }

    /** Removes all pending buzzes (e.g. phone unlocked or AirBuzz turned off). */
    fun clear(): Int {
        val n = items.size
        items.clear()
        return n
    }

    /**
     * Removes pending buzzes that are already superseded by a fresh buzz that just reached the Air
     * (same or lower tap count and not stronger), returning the covered items.
     */
    fun drainCoveredBy(taps: Int, strong: Boolean, nowMs: Long): List<PendingBuzz> {
        pruneExpired(nowMs)
        val covered = items.filter { it.taps <= taps && (!it.strong || strong) }
        if (covered.isNotEmpty()) items.removeAll(covered.toSet())
        return covered
    }

    /**
     * Drains all non-expired pending buzzes whose notifications are still active on the phone,
     * coalescing them into one [CatchUpBatch] using the highest tap count and strongest haptic tier.
     */
    fun takeBatch(nowMs: Long, isShowing: (String) -> Boolean): CatchUpBatch? {
        pruneExpired(nowMs)
        items.removeAll { !isShowing(it.alertKey) }
        if (items.isEmpty()) return null
        val batchItems = items.toList()
        items.clear()
        val taps = batchItems.maxOf { it.taps }.coerceIn(Rules.MIN_TAPS, Rules.MAX_TAPS)
        val strong = batchItems.any { it.strong }
        return CatchUpBatch(items = batchItems, taps = taps, strong = strong)
    }

    private fun pruneExpired(nowMs: Long) {
        items.removeAll { nowMs - it.queuedAtMs > maxAgeMs }
    }

    companion object {
        /** Missed alerts older than 4 hours expire instead of buzzing unexpectedly much later. */
        const val DEFAULT_MAX_AGE_MS = 4 * 60 * 60_000L
        const val DEFAULT_MAX_ITEMS = 50
    }
}
