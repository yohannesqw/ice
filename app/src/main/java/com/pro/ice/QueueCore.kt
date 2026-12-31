package com.pro.ice

/**
 * Pure queue-state logic (v2.14.1 queue-shrink fix).
 *
 * The player timeline is the live queue; the persisted queue is only a
 * restore snapshot. A transition snapshot must never replace a large
 * saved queue with a much smaller one (e.g. a single externally opened
 * track or a preview list), or restoring later replays a tiny queue of
 * already-played songs. Explicit user queue choices go through
 * playSongs(), which saves directly and is unaffected by this guard.
 */
object QueueCore {
    fun serialize(ids: List<Long>): String = ids.joinToString(",")

    fun deserialize(raw: String?): List<Long> =
        raw?.split(",")?.mapNotNull { it.trim().toLongOrNull() } ?: emptyList()

    /**
     * Decide what a transition snapshot may persist.
     * Returns (idsToSave, indexToSave), or null to keep the saved queue.
     */
    fun snapshotToSave(
        savedIds: List<Long>,
        currentIds: List<Long>,
        currentIndex: Int
    ): Pair<List<Long>, Int>? {
        if (currentIds.isEmpty()) return null
        val safeIndex = currentIndex.coerceIn(0, currentIds.lastIndex)
        // Same queue (or a superset / explicit new queue of similar size):
        // always persist the live state.
        if (savedIds.isEmpty() || currentIds.size >= savedIds.size ||
            currentIds.toSet().containsAll(savedIds.toSet())
        ) {
            return currentIds to safeIndex
        }
        // Live queue shrank drastically versus the saved one and the
        // current track exists in the saved queue: keep the full saved
        // queue, only advancing its index. This is the shrink/replay bug.
        val currentId = currentIds.getOrNull(safeIndex)
        val savedIndex = if (currentId != null) savedIds.indexOf(currentId) else -1
        return if (savedIndex >= 0) savedIds to savedIndex else currentIds to safeIndex
    }

    /** Index to resume at when restoring [savedIds] against the library. */
    fun restoreIndex(savedIds: List<Long>, savedIndex: Int, availableIds: Set<Long>): Int {
        val restored = savedIds.filter { it in availableIds }
        if (restored.isEmpty()) return 0
        val wantedId = savedIds.getOrNull(savedIndex.coerceIn(0, savedIds.lastIndex))
        val index = if (wantedId != null) restored.indexOf(wantedId) else -1
        return if (index >= 0) index else savedIndex.coerceIn(0, restored.lastIndex)
    }

    /** Advancing through a queue never changes its size or order. */
    fun advance(ids: List<Long>, index: Int, repeatAll: Boolean): Int = when {
        ids.isEmpty() -> -1
        index < ids.lastIndex -> index + 1
        repeatAll -> 0
        else -> index
    }
}
