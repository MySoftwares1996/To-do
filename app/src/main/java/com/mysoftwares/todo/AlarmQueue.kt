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

    /** Takes the first queued task for which [valid] is true; skipped (no longer due) ones are dropped. -1 if none. */
    @Synchronized fun popNext(valid: (Long) -> Boolean): Long {
        while (ids.isNotEmpty()) {
            val first = ids.first().also { ids.remove(it) }
            if (valid(first)) return first
        }
        return -1
    }
}
