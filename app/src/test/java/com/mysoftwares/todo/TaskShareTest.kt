package com.mysoftwares.todo

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class TaskShareTest {
    @Test fun sharedTaskComesBackWithItsSettings() {
        val t = Task(
            id = 7, title = "GST \"return\" filing", notes = "GSTR-3B, 20th", startAt = 1_000, dueAt = 2_000,
            repeat = Repeat.MONTHLY, important = true, priority = Priority.HIGH, advances = listOf(1440),
            checklist = listOf(CheckItem("Reconcile", true), CheckItem("File", false, 17 * 60)),
            labels = listOf("GST"),
        )
        val message = "📌 GST return filing\nDue soon\n\nOpen in My To do: ${TaskShare.encode(t)}\n"
        val back = TaskShare.decode(message)!!
        assertEquals(t.title, back.title)
        assertEquals(t.notes, back.notes)
        assertEquals(Repeat.MONTHLY, back.repeat)
        assertEquals(Priority.HIGH, back.priority)
        assertEquals(listOf(1440), back.advances)
        assertEquals(listOf("GST"), back.labels)
        assertEquals(2, back.checklist.size)
    }

    @Test fun textWithoutTokenIsNotATask() {
        assertNull(TaskShare.decode("hello, pay the invoice tomorrow"))
        assertNull(TaskShare.decode("mytodo1:@@@"))
    }
}
