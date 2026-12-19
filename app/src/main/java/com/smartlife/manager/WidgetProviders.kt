package com.smartlife.manager

import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.Context
import android.content.Intent
import android.os.Bundle

/** ثلاثة أحجام افتراضية للويدجت؛ يمكن تغيير الحجم بعد الإضافة (الرسم يتكيّف مع المقاس الفعلي). */
open class WgBase : AppWidgetProvider() {
    override fun onReceive(c: Context, i: Intent) {
        if (i.action == WidgetRenderer.ACT_TICK) WidgetRenderer.updateAll(c) else super.onReceive(c, i)
    }
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) { ids.forEach { WidgetRenderer.update(c, m, it) }; WidgetRenderer.scheduleTick(c) }
    override fun onAppWidgetOptionsChanged(c: Context, m: AppWidgetManager, id: Int, o: Bundle) { WidgetRenderer.update(c, m, id) }
    override fun onDeleted(c: Context, ids: IntArray) { ids.forEach { WidgetStore.unmap(c, it) }; WidgetRenderer.scheduleTick(c) }
}
class Wg2x2 : WgBase()
class Wg4x1 : WgBase()
class Wg4x2 : WgBase()
