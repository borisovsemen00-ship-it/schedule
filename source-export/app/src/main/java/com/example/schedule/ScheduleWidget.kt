package com.example.schedule

import android.app.AlarmManager
import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.widget.RemoteViews
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleWidget : AppWidgetProvider() {
    override fun onUpdate(c: Context, m: AppWidgetManager, ids: IntArray) = render(c)
    override fun onReceive(c: Context, i: Intent) {
        super.onReceive(c, i)
        if (i.action == TICK) render(c)
    }

    companion object {
        const val TICK = "com.example.schedule.TICK"
        fun refresh(c: Context) = render(c)

        private fun render(c: Context) {
            val m = AppWidgetManager.getInstance(c)
            val ids = m.getAppWidgetIds(ComponentName(c, ScheduleWidget::class.java))
            if (ids.isEmpty()) return
            val d = Store.load(c)
            val now = LocalDateTime.now()
            val w = widgetState(d, now)
            val rv = RemoteViews(c.packageName, R.layout.widget)
            val dd = now.toLocalDate()
            rv.setTextViewText(R.id.w_label, DAYS[dd.dayOfWeek.value - 1].uppercase() + ", " + dd.dayOfMonth + " " + MONTHS[dd.monthValue - 1].uppercase() + "  ·  " + w.label)
            rv.setTextViewText(R.id.w_now, w.title)
            rv.setTextViewText(R.id.w_sub, w.sub)
            rv.setTextViewText(R.id.w_n1, w.next.getOrElse(0) { "" }.let { if (it.isEmpty()) it else "Далее · " + it })
            rv.setTextViewText(R.id.w_n2, w.next.getOrElse(1) { "" })
            rv.setOnClickPendingIntent(
                R.id.root,
                PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            )
            m.updateAppWidget(ids, rv)

            val nxt = slots(d, now.toLocalDate(), 8).flatMap { listOf(it.start, it.end) }
                .filter { it.isAfter(now) }.minOrNull() ?: now.plusHours(6)
            val pi = PendingIntent.getBroadcast(
                c, 1, Intent(c, ScheduleWidget::class.java).setAction(TICK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            )
            val at = nxt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli() + 1000
            (c.getSystemService(Context.ALARM_SERVICE) as AlarmManager).set(AlarmManager.RTC_WAKEUP, at, pi)
        }
    }
}
