package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AlarmQueueTest {
    @Test fun keepsOrderAndIgnoresDuplicates() {
        val q = AlarmQueue()
        assertTrue(q.add(3)); assertTrue(q.add(1)); assertFalse(q.add(3)); assertTrue(q.add(2))
        assertEquals(listOf(3L, 1L, 2L), q.toList())
        assertEquals(3, q.size())
    }

    @Test fun popNextSkipsTasksThatAreNoLongerDue() {
        val q = AlarmQueue()
        q.add(10); q.add(11); q.add(12)
        val due = setOf(12L)
        assertEquals(12L, q.popNext { it in due }) // 10 and 11 were snoozed meanwhile
        assertEquals(0, q.size())
        assertEquals(-1L, q.popNext { true })
    }

    @Test fun removeReportsWhetherItWasQueued() {
        val q = AlarmQueue()
        q.add(5)
        assertTrue(q.remove(5)); assertFalse(q.remove(5))
    }

    @Test fun clearEmptiesTheQueue() {
        val q = AlarmQueue()
        q.add(1); q.add(2); q.clear()
        assertEquals(emptyList<Long>(), q.toList())
    }

    @Test fun quietHoursCrossMidnight() {
        // 22:00 -> 07:00
        assertTrue(QuietHours.contains(22 * 60, 7 * 60, 23 * 60))
        assertTrue(QuietHours.contains(22 * 60, 7 * 60, 3 * 60))
        assertFalse(QuietHours.contains(22 * 60, 7 * 60, 7 * 60))
        assertFalse(QuietHours.contains(22 * 60, 7 * 60, 12 * 60))
        // same-day window and empty window
        assertTrue(QuietHours.contains(13 * 60, 14 * 60, 13 * 60 + 30))
        assertFalse(QuietHours.contains(8 * 60, 8 * 60, 8 * 60))
    }
}
