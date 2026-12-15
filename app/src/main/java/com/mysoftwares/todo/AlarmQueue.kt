package com.mysoftwares.todo

/**
 * Tasks that came due while another one is ringing. First in, first out, no duplicates.
 * Plain Kotlin (no Android) so it can be unit-tested.
 */
class AlarmQueue {
    private val ids = LinkedHashSet<Long>()

    @Synchronized fun add(id: Long): Boolean = ids.add(id)
    @Synchronized fun remove(id: Long): Boolean = ids.remove(id)
    @Synchronized fun clear() = ids.clear()
    @Synchronized fun toList(): List<Long> = ids.toList()
    @Synchronized fun size(): Int = ids.size

    /**
     * Takes the queued task with the highest [rank] among those for which [valid] is true (first in, first out on a tie).
     * Tasks that are no longer due are dropped. -1 if none.
     */
    @Synchronized fun popNext(rank: (Long) -> Int = { 0 }, valid: (Long) -> Boolean): Long {
        ids.retainAll(valid)
        val best = ids.maxByOrNull { rank(it) } ?: return -1 // maxBy keeps the first of equal ranks
        ids.remove(best)
        return best
    }
}
