package com.mysoftwares.todo

import android.app.Activity
import android.content.Intent
import android.os.Bundle

/**
 * "Share → My To do": a task shared from another My To do, or any text (an email line, a WhatsApp
 * message) that becomes a new task. No screen of its own: it opens the task form filled in.
 */
class ShareReceiverActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT)?.toString().orEmpty().trim() // some apps share styled text
        val form = Intent(this, EditTaskActivity::class.java)
        val shared = TaskShare.decode(text)
        if (shared != null) {
            form.putExtra("import_task_json", Backup.toJson(listOf(shared)))
        } else if (text.isNotEmpty()) {
            val lines = text.lines().filter { it.isNotBlank() }
            val d = QuickAdd.parse(lines.first().take(200))
            form.putExtra("qa_title", d.title)
            if (lines.size > 1) form.putExtra("qa_notes", lines.drop(1).joinToString("\n").take(2000))
            d.whenAt?.let { form.putExtra("qa_when", it.toString()) }
            if (d.repeat != Repeat.NONE) form.putExtra("qa_repeat", d.repeat.name).putExtra("qa_param", d.param)
            if (d.priority != Priority.NONE) form.putExtra("qa_priority", d.priority.name)
        }
        startActivity(form)
        finish()
    }
}
