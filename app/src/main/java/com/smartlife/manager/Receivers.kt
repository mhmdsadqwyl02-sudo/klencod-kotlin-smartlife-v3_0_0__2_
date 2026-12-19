package com.smartlife.manager

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        when (i.action) {
            Reminders.ACT_HAB -> Reminders.habFire(c, i.getStringExtra("hid") ?: return)
            Reminders.ACT_REPEAT -> Reminders.repeatFire(
                c, i.getStringExtra("key") ?: return, i.getStringExtra("taskId") ?: "",
                i.getStringExtra("title") ?: "تذكير", i.getIntExtra("left", 1))
            else -> Reminders.fire(c, i.getStringExtra("key") ?: return,
                i.getStringExtra("taskId") ?: "", i.getStringExtra("title") ?: "تذكير")
        }
    }
}

class ActionReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val key = i.getStringExtra("key") ?: return
        val taskId = i.getStringExtra("taskId") ?: ""
        val title = i.getStringExtra("title") ?: "تذكير"
        when (i.action) {
            Reminders.ACT_ACK -> Reminders.ack(c, key)
            Reminders.ACT_DONE -> Reminders.done(c, taskId, key)
            Reminders.ACT_SNOOZE -> Reminders.snooze(c, taskId, key, title)
            Reminders.ACT_HAB_DONE -> Reminders.habDone(c, taskId, key)
        }
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) { Reminders.rescheduleAll(c) }
}
