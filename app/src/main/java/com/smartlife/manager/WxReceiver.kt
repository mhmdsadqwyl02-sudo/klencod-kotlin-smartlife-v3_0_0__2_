package com.smartlife.manager

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/** ويدجت الطقس: ضغطتان متتاليتان تُظهران زر التاج الصغير لثوانٍ، والضغط عليه يحدّث الطقس. */
class WxReceiver : BroadcastReceiver() {
    companion object {
        const val ACT_TAP = "com.smartlife.manager.WX_TAP"
        const val ACT_REFRESH = "com.smartlife.manager.WX_REFRESH"
        const val ACT_HIDE = "com.smartlife.manager.WX_HIDE"
    }

    override fun onReceive(c: Context, i: Intent) {
        val id = i.getIntExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, AppWidgetManager.INVALID_APPWIDGET_ID)
        if (id == AppWidgetManager.INVALID_APPWIDGET_ID) return
        val m = AppWidgetManager.getInstance(c)
        val fl = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        when (i.action) {
            ACT_TAP -> {
                val now = System.currentTimeMillis()
                val last = WidgetStore.lastTap(c, id)
                WidgetStore.setLastTap(c, id, now)
                if (now - last < 700) {
                    WidgetStore.setBtnUntil(c, id, now + 8000)
                    WidgetRenderer.update(c, m, id)
                    val am = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
                    val pi = PendingIntent.getBroadcast(c, 6000 + id, Intent(c, WxReceiver::class.java).setAction(ACT_HIDE)
                        .putExtra(AppWidgetManager.EXTRA_APPWIDGET_ID, id), fl)
                    am.set(AlarmManager.RTC, now + 8200, pi)      // غير مُوقِظ: لا يستهلك بطارية
                } else {
                    WidgetRenderer.actionIntent(c, id)?.let { try { c.startActivity(it) } catch (e: Exception) { } }
                }
            }
            ACT_REFRESH -> {
                WidgetStore.setBtnUntil(c, id, 0L)
                WidgetRenderer.update(c, m, id)
                WeatherStore.refreshNow(c, WidgetStore.snap(c)) { WidgetRenderer.updateAll(c) }
            }
            ACT_HIDE -> WidgetRenderer.update(c, m, id)
        }
    }
}
