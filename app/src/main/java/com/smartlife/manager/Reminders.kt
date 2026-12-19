package com.smartlife.manager

import android.app.AlarmManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.provider.OpenableColumns
import android.widget.RemoteViews
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.Calendar

/** كل منطق التنبيهات الأصلية: الجدولة، العرض، الإكمال، التأجيل، تكرار الصوت، عادات بعدّ تنازلي. */
object Reminders {
    const val ACT_ALARM = "com.smartlife.manager.ALARM"
    const val ACT_REPEAT = "com.smartlife.manager.REPEAT"
    const val ACT_HAB = "com.smartlife.manager.HABIT"
    const val ACT_DONE = "com.smartlife.manager.DONE"
    const val ACT_ACK = "com.smartlife.manager.ACK"
    const val ACT_SNOOZE = "com.smartlife.manager.SNOOZE"
    const val ACT_HAB_DONE = "com.smartlife.manager.HABIT_DONE"
    private const val FL = PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
    private const val REPEAT_GAP = 30_000L          // الفاصل بين تكرارات الصوت
    private val HM = Regex("^\\d{1,2}:\\d{2}$")

    private fun p(c: Context) = c.getSharedPreferences("slm_native", Context.MODE_PRIVATE)
    private fun am(c: Context) = c.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private fun nmgr(c: Context) = c.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

    private fun load(c: Context, name: String): MutableList<JSONObject> {
        val a = try { JSONArray(p(c).getString(name, "[]")) } catch (e: Exception) { JSONArray() }
        return MutableList(a.length()) { a.getJSONObject(it) }
    }

    private fun store(c: Context, name: String, l: List<JSONObject>) {
        val a = JSONArray()
        l.forEach { a.put(it) }
        p(c).edit().putString(name, a.toString()).apply()
    }

    // ---------- الإعدادات ----------
    private fun sk(habit: Boolean) = if (habit) "hsound" else "sound"

    /** الصوت المختار: null = صامت. الافتراضي: منبه للمهام، إشعار للعادات. */
    fun soundUri(c: Context, habit: Boolean = false): Uri? {
        val s = p(c).getString(sk(habit), null)
        return when (s) {
            null -> RingtoneManager.getDefaultUri(if (habit) RingtoneManager.TYPE_NOTIFICATION else RingtoneManager.TYPE_ALARM)
            "" -> null
            else -> Uri.parse(s)
        }
    }

    fun setSound(c: Context, uri: Uri?, habit: Boolean = false, name: String = "") {
        p(c).edit().putString(sk(habit), uri?.toString() ?: "").putString(sk(habit) + "_name", name).apply()
    }

    fun soundName(c: Context, habit: Boolean = false): String {
        val u = soundUri(c, habit) ?: return "صامت"
        val n = p(c).getString(sk(habit) + "_name", "") ?: ""
        if (n.isNotEmpty()) return n
        return try { RingtoneManager.getRingtone(c, u)?.getTitle(c) ?: "افتراضي" } catch (e: Exception) { "افتراضي" }
    }

    fun vibrate(c: Context) = p(c).getBoolean("vib", true)
    fun setVibrate(c: Context, v: Boolean) { p(c).edit().putBoolean("vib", v).apply() }
    fun snoozeMin(c: Context) = p(c).getInt("snooze", 10)
    fun setSnooze(c: Context, m: Int) { p(c).edit().putInt("snooze", m.coerceIn(1, 120)).apply() }

    /** تكرار الصوت: 0 = بدون (مرة واحدة)، 2، 3، أو -1 = لا يتوقف حتى تتفاعل. */
    fun repeat(c: Context) = p(c).getInt("repeat", 0)
    fun setRepeat(c: Context, n: Int) { p(c).edit().putInt("repeat", if (n == -1) -1 else n.coerceIn(0, 3)).apply() }
    private fun plays(c: Context): Int { val r = repeat(c); return if (r == -1) -1 else if (r <= 1) 1 else r }

    fun canExact(c: Context) = Build.VERSION.SDK_INT < 31 || am(c).canScheduleExactAlarms()

    // ---------- استيراد ملف صوتي من الهاتف ----------
    private fun displayName(c: Context, u: Uri): String? = try {
        c.contentResolver.query(u, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
            ?.use { if (it.moveToFirst()) it.getString(0) else null }
    } catch (e: Exception) { null }

    /**
     * ملف صوتي اختاره المستخدم: نسخه إلى مكان يستطيع النظام تشغيله كصوت إشعار.
     * أندرويد 10+: يُسجَّل في MediaStore (مجلد Notifications/SmartLife) دون أي إذن.
     * أقدم: نسخة داخل التطبيق عبر FileProvider مع منح صلاحية القراءة لواجهة النظام.
     */
    fun importSound(c: Context, src: Uri, habit: Boolean): Boolean {
        val name = displayName(c, src) ?: "sound"
        val mime = c.contentResolver.getType(src) ?: "audio/mpeg"
        val kind = if (habit) "habit" else "task"
        return try {
            val dst: Uri
            if (Build.VERSION.SDK_INT >= 29) {
                p(c).getString(sk(habit) + "_own", null)?.let { try { c.contentResolver.delete(Uri.parse(it), null, null) } catch (e: Exception) { } }
                val v = ContentValues().apply {
                    put(MediaStore.Audio.Media.DISPLAY_NAME, "slm_" + kind + "_" + name)
                    put(MediaStore.Audio.Media.MIME_TYPE, mime)
                    put(MediaStore.Audio.Media.RELATIVE_PATH, Environment.DIRECTORY_NOTIFICATIONS + "/SmartLife")
                    put(MediaStore.Audio.Media.IS_NOTIFICATION, 1)
                    put(MediaStore.Audio.Media.IS_PENDING, 1)
                }
                dst = c.contentResolver.insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v) ?: return false
                c.contentResolver.openOutputStream(dst)?.use { o -> c.contentResolver.openInputStream(src)?.use { it.copyTo(o) } }
                val done = ContentValues().apply { put(MediaStore.Audio.Media.IS_PENDING, 0) }
                c.contentResolver.update(dst, done, null, null)
                p(c).edit().putString(sk(habit) + "_own", dst.toString()).apply()
            } else {
                val dir = File(c.filesDir, "sounds").apply { mkdirs() }
                dir.listFiles()?.filter { it.name.startsWith(kind + "_") }?.forEach { it.delete() }
                val f = File(dir, kind + "_" + System.currentTimeMillis() + "_" + name.replace(Regex("[^A-Za-z0-9._-]"), "_"))
                c.contentResolver.openInputStream(src)?.use { i -> f.outputStream().use { i.copyTo(it) } }
                dst = FileProvider.getUriForFile(c, c.packageName + ".files", f)
                c.grantUriPermission("com.android.systemui", dst, Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            setSound(c, dst, habit, name.substringBeforeLast('.'))
            true
        } catch (e: Exception) { false }
    }

    // ---------- الجدولة ----------
    private fun alarmPi(c: Context, e: JSONObject): PendingIntent {
        val key = e.getString("key")
        val i = Intent(c, AlarmReceiver::class.java).setAction(ACT_ALARM)
            .setData(Uri.parse("slm://alarm/" + Uri.encode(key)))
            .putExtra("key", key).putExtra("taskId", e.getString("taskId")).putExtra("title", e.getString("title"))
        return PendingIntent.getBroadcast(c, key.hashCode(), i, FL)
    }

    private fun cancelAlarm(c: Context, e: JSONObject) { am(c).cancel(alarmPi(c, e)) }

    private fun setSoon(c: Context, at: Long, pi: PendingIntent) {
        if (canExact(c)) am(c).setExactAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        else am(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
    }

    private fun schedule(c: Context, e: JSONObject) {
        val at = e.getLong("at")
        val pi = alarmPi(c, e)
        if (canExact(c)) {
            val open = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), FL)
            am(c).setAlarmClock(AlarmManager.AlarmClockInfo(at, open), pi)
        } else {
            am(c).setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }

    /** json = {"open":[ids], "rem":[{key,taskId,title,at}], "hab":[{id,n,s,e,dn}]} يُرسل من الواجهة بعد كل حفظ. */
    fun sync(c: Context, json: String) {
        val root = JSONObject(json)
        load(c, "schedule").forEach { cancelAlarm(c, it) }
        val doneIds = load(c, "pending").filter { it.optString("act") == "done" }.map { it.optString("taskId") }.toSet()
        val open = HashSet<String>()
        root.getJSONArray("open").let { a -> for (i in 0 until a.length()) open.add(a.getString(i)) }
        val now = System.currentTimeMillis()
        val rem = root.getJSONArray("rem")
        val fresh = mutableListOf<JSONObject>()
        for (i in 0 until rem.length()) {
            val o = rem.getJSONObject(i)
            if (o.getLong("at") > now && o.getString("taskId") !in doneIds) { fresh.add(o); schedule(c, o) }
        }
        store(c, "schedule", fresh)
        val snz = load(c, "snz")
        val keep = mutableListOf<JSONObject>()
        for (e in snz) { if (e.getString("taskId") in open || e.getString("taskId").isEmpty()) keep.add(e) else cancelAlarm(c, e) }
        store(c, "snz", keep)
        // العادات
        load(c, "habs").forEach { am(c).cancel(habPi(c, it.getString("id"))) }
        val hs = mutableListOf<JSONObject>()
        root.optJSONArray("hab")?.let { a ->
            for (i in 0 until a.length()) {
                val o = a.getJSONObject(i)
                if (HM.matches(o.optString("s")) && HM.matches(o.optString("e"))) { hs.add(o); schedHab(c, o, o.optBoolean("dn")) }
            }
        }
        store(c, "habs", hs)
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        for (n in listOf("schedule", "snz")) {
            val keep = mutableListOf<JSONObject>()
            for (e in load(c, n)) {
                val at = e.getLong("at")
                if (at > now) { schedule(c, e); keep.add(e) }
                else if (at > now - 6 * 3600_000L) show(c, e.getString("key"), e.getString("taskId"), e.getString("title"))
            }
            store(c, n, keep)
        }
        load(c, "habs").forEach { schedHab(c, it, it.optBoolean("dn")) }
    }

    // ---------- العرض: إشعار المهمة بثلاثة أزرار ----------
    private fun channel(c: Context, nm: NotificationManager, habit: Boolean): String {
        val u = soundUri(c, habit)
        val vib = vibrate(c)
        val pre = if (habit) "hab_" else "rem_"
        val id = pre + (u?.toString()?.hashCode() ?: 0) + "_" + vib
        if (Build.VERSION.SDK_INT >= 26) {
            nm.notificationChannels.filter { it.id.startsWith(pre) && it.id != id }.forEach { nm.deleteNotificationChannel(it.id) }
            if (nm.getNotificationChannel(id) == null) {
                val ch = NotificationChannel(id, if (habit) "تنبيهات العادات" else "تذكيرات المهام", NotificationManager.IMPORTANCE_HIGH)
                ch.description = if (habit) "عدّ تنازلي لوقت العادة" else "تنبيه منبثق مع أزرار أكملت / فهمت / تأجيل"
                ch.setSound(u, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM)
                    .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION).build())
                ch.enableVibration(vib)
                if (vib) ch.vibrationPattern = longArrayOf(0, 600, 400, 600, 400, 600)
                ch.lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                nm.createNotificationChannel(ch)
            }
        }
        return id
    }

    private fun actPi(c: Context, a: String, rc: Int, key: String, taskId: String, title: String): PendingIntent =
        PendingIntent.getBroadcast(
            c, key.hashCode() + rc,
            Intent(c, ActionReceiver::class.java).setAction(a).setData(Uri.parse("slm://act/$a/" + Uri.encode(key)))
                .putExtra("key", key).putExtra("taskId", taskId).putExtra("title", title), FL)

    /** left: عدد مرات تشغيل الصوت المتبقية (يُستخدم داخلياً عند التكرار). */
    fun show(c: Context, key: String, taskId: String, title: String, left: Int = Int.MIN_VALUE) {
        val nm = nmgr(c)
        val ch = channel(c, nm, false)
        val id = key.hashCode()
        val total = plays(c)
        val remaining = if (left == Int.MIN_VALUE) total else left
        val rv = RemoteViews(c.packageName, R.layout.notif_task)
        rv.setTextViewText(R.id.n_title, title)
        rv.setTextViewText(R.id.b_snz, "⏰ تأجيل " + snoozeMin(c) + " د")
        rv.setOnClickPendingIntent(R.id.b_ack, actPi(c, ACT_ACK, 4, key, taskId, title))
        rv.setOnClickPendingIntent(R.id.b_done, actPi(c, ACT_DONE, 2, key, taskId, title))
        rv.setOnClickPendingIntent(R.id.b_snz, actPi(c, ACT_SNOOZE, 3, key, taskId, title))
        val open = PendingIntent.getActivity(
            c, id + 1,
            Intent(c, MainActivity::class.java).putExtra("taskId", taskId)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FL)
        val b = NotificationCompat.Builder(c, ch)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle(title)
            .setContentText("⏰ حان موعد التذكير")
            .setStyle(NotificationCompat.DecoratedCustomViewStyle())
            .setCustomContentView(rv)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(false).setAutoCancel(false)
            .setContentIntent(open)
        if (total != -1) b.setTimeoutAfter(10 * 60_000L)
        if (Build.VERSION.SDK_INT < 26) {
            soundUri(c)?.let { b.setSound(it, android.media.AudioManager.STREAM_ALARM) }
            if (vibrate(c)) b.setVibrate(longArrayOf(0, 600, 400, 600))
        }
        val n = b.build()
        if (total == -1) n.flags = n.flags or Notification.FLAG_INSISTENT   // «لا يتوقف أبداً»
        nm.notify(id, n)
        if (total != -1 && remaining > 1) scheduleRepeat(c, key, taskId, title, remaining - 1)
    }

    private fun repPi(c: Context, key: String, taskId: String = "", title: String = "", left: Int = 0): PendingIntent {
        val i = Intent(c, AlarmReceiver::class.java).setAction(ACT_REPEAT)
            .setData(Uri.parse("slm://rep/" + Uri.encode(key)))
            .putExtra("key", key).putExtra("taskId", taskId).putExtra("title", title).putExtra("left", left)
        return PendingIntent.getBroadcast(c, ("r" + key).hashCode(), i, FL)
    }

    private fun scheduleRepeat(c: Context, key: String, taskId: String, title: String, left: Int) {
        setSoon(c, System.currentTimeMillis() + REPEAT_GAP, repPi(c, key, taskId, title, left))
    }

    private fun cancelRepeat(c: Context, key: String) { am(c).cancel(repPi(c, key)) }

    fun fire(c: Context, key: String, taskId: String, title: String) {
        for (n in listOf("schedule", "snz")) store(c, n, load(c, n).filter { it.getString("key") != key })
        show(c, key, taskId, title)
    }

    fun repeatFire(c: Context, key: String, taskId: String, title: String, left: Int) {
        show(c, key, taskId, title, left)
    }

    // ---------- الإجراءات ----------
    /** «فهمت»: يُسكت الإشعار ويوقف التكرار فقط دون تغيير المهمة. */
    fun ack(c: Context, key: String) {
        nmgr(c).cancel(key.hashCode())
        cancelRepeat(c, key)
    }

    fun done(c: Context, taskId: String, key: String) {
        ack(c, key)
        if (taskId.isNotEmpty()) {
            for (n in listOf("schedule", "snz")) {
                val l = load(c, n)
                l.filter { it.getString("taskId") == taskId }.forEach { cancelAlarm(c, it) }
                store(c, n, l.filter { it.getString("taskId") != taskId })
            }
            val pe = load(c, "pending")
            pe.add(JSONObject().put("taskId", taskId).put("act", "done"))
            store(c, "pending", pe)
        }
    }

    fun snooze(c: Context, taskId: String, key: String, title: String) {
        ack(c, key)
        val at = System.currentTimeMillis() + snoozeMin(c) * 60_000L
        val e = JSONObject().put("key", "snz:$taskId:$at").put("taskId", taskId).put("title", title).put("at", at)
        val l = load(c, "snz"); l.add(e); store(c, "snz", l)
        schedule(c, e)
    }

    fun takePending(c: Context): String {
        val s = p(c).getString("pending", "[]") ?: "[]"
        p(c).edit().putString("pending", "[]").apply()
        return s
    }

    // ---------- العادات: تنبيه عند البدء + عدّ تنازلي حتى الانتهاء ----------
    private fun habPi(c: Context, id: String): PendingIntent {
        val i = Intent(c, AlarmReceiver::class.java).setAction(ACT_HAB)
            .setData(Uri.parse("slm://hab/" + Uri.encode(id))).putExtra("hid", id)
        return PendingIntent.getBroadcast(c, ("h" + id).hashCode(), i, FL)
    }

    private fun todayAt(hm: String): Calendar {
        val t = hm.split(":")
        return Calendar.getInstance().apply {
            set(Calendar.HOUR_OF_DAY, t[0].toInt()); set(Calendar.MINUTE, t[1].toInt())
            set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
        }
    }

    private fun schedHab(c: Context, h: JSONObject, skipToday: Boolean) {
        val cal = todayAt(h.getString("s"))
        if (skipToday || cal.timeInMillis <= System.currentTimeMillis()) cal.add(Calendar.DAY_OF_YEAR, 1)
        setSoon(c, cal.timeInMillis, habPi(c, h.getString("id")))
    }

    fun habFire(c: Context, id: String) {
        val h = load(c, "habs").firstOrNull { it.optString("id") == id } ?: return
        schedHab(c, h, true)                                  // موعد الغد
        val now = System.currentTimeMillis()
        val end = todayAt(h.getString("e")).timeInMillis
        if (end <= now) return
        val nm = nmgr(c)
        val ch = channel(c, nm, true)
        val key = "hab:$id"
        val b = NotificationCompat.Builder(c, ch)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("⏰ " + h.optString("n"))
            .setContentText("حان وقت العادة — المتبقي:")
            .setUsesChronometer(true).setChronometerCountDown(true)
            .setWhen(end).setShowWhen(true)
            .setOngoing(true).setOnlyAlertOnce(true)               // صوت واحد فقط
            .setCategory(NotificationCompat.CATEGORY_REMINDER)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setTimeoutAfter(end - now)
            .setContentIntent(PendingIntent.getActivity(c, key.hashCode(), Intent(c, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP), FL))
            .addAction(0, "✓ سجّلت", actPi(c, ACT_HAB_DONE, 2, key, id, h.optString("n")))
            .addAction(0, "فهمت", actPi(c, ACT_ACK, 4, key, id, h.optString("n")))
        if (Build.VERSION.SDK_INT < 26) {
            soundUri(c, true)?.let { b.setSound(it) }
            if (vibrate(c)) b.setVibrate(longArrayOf(0, 400, 200, 400))
        }
        nm.notify(key.hashCode(), b.build())
    }

    fun habDone(c: Context, id: String, key: String) {
        ack(c, key)
        val pe = load(c, "pending")
        pe.add(JSONObject().put("taskId", id).put("act", "habit"))
        store(c, "pending", pe)
    }
}
