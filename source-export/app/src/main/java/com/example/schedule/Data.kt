package com.example.schedule

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject
import java.time.*

data class Lesson(val n: Int, val name: String, val room: String)
data class Data(val base: Map<Int, List<Lesson>>, val ov: Map<String, List<Lesson>>)
data class Slot(val l: Lesson, val start: LocalDateTime, val end: LocalDateTime)

private fun t(h: Int, m: Int) = LocalTime.of(h, m)
val BELLS: Map<Int, Pair<LocalTime, LocalTime>> = mapOf(
    1 to (t(8, 0) to t(8, 40)), 2 to (t(8, 50) to t(9, 30)), 3 to (t(9, 45) to t(10, 25)),
    4 to (t(10, 40) to t(11, 20)), 5 to (t(11, 35) to t(12, 15)), 6 to (t(12, 30) to t(13, 10)),
    7 to (t(13, 25) to t(14, 5)), 8 to (t(14, 20) to t(15, 0)), 9 to (t(15, 15) to t(15, 55)),
    10 to (t(16, 5) to t(16, 45)), 11 to (t(16, 55) to t(17, 35))
)
val DAYS = listOf("Пн", "Вт", "Ср", "Чт", "Пт", "Сб", "Вс")
val MONTHS = listOf("января", "февраля", "марта", "апреля", "мая", "июня", "июля", "августа", "сентября", "октября", "ноября", "декабря")
val DAYS_FULL = listOf("Понедельник", "Вторник", "Среда", "Четверг", "Пятница", "Суббота", "Воскресенье")

private fun L(n: Int, s: String, r: String) = Lesson(n, s, r)

// 9А, основное расписание (ПУ-занятия не включены, добавь в редакторе если нужно)
val DEFAULT_BASE: Map<Int, List<Lesson>> = mapOf(
    1 to listOf(L(1, "Разговоры о важном", "311"), L(2, "Физика", "207"), L(3, "Физика", "207"),
        L(4, "История", "310"), L(5, "История", "310"), L(6, "Английский", "205/210"), L(7, "Русский", "309")),
    2 to listOf(L(1, "Биология", "306"), L(2, "География", "307"), L(3, "География", "307"),
        L(4, "Физкультура", "212"), L(5, "Химия", "305"), L(6, "Алгебра", "216"), L(7, "Алгебра", "216")),
    3 to listOf(L(3, "Россия — мои горизонты", "214"), L(4, "Обществознание", "307"), L(5, "Геометрия", "216"),
        L(6, "Геометрия", "216"), L(7, "Физкультура", "212"), L(8, "Русский", "307"), L(9, "Русский", "307"),
        L(10, "Мат. грамотность", "216")),
    4 to listOf(L(1, "Труд", "310"), L(2, "Химия", "305"), L(3, "Литература", "309"),
        L(4, "Английский", "205/210"), L(5, "Английский", "205/210"), L(6, "ИКТ", "218/301"), L(7, "ИКТ", "218/301")),
    5 to listOf(L(1, "Вероятность и статистика", "216"), L(2, "Алгебра", "216"), L(3, "Биология", "306"),
        L(4, "Физика", "207"), L(5, "ОБЖ", "305"), L(6, "Литература", "312"), L(7, "Литература", "312"))
)
// Замена на среду 2 декабря
val DEFAULT_OV: Map<String, List<Lesson>> = mapOf(
    "2026-12-02" to listOf(L(4, "Обществознание", "307"), L(5, "Россия — мои горизонты", "216"),
        L(6, "Мат. грамотность", "216"), L(7, "Физкультура", "212"), L(8, "Русский", "307"), L(9, "Русский", "307"))
)

object Store {
    private fun enc(l: List<Lesson>) = JSONArray().also { a ->
        l.forEach { a.put(JSONObject().put("n", it.n).put("s", it.name).put("r", it.room)) }
    }
    private fun dec(a: JSONArray) = (0 until a.length()).map {
        val o = a.getJSONObject(it); Lesson(o.getInt("n"), o.getString("s"), o.getString("r"))
    }
    fun load(c: Context): Data {
        val p = c.getSharedPreferences("sch", 0)
        val b = p.getString("base", null)
        val o = p.getString("ov", null)
        val base = if (b == null) DEFAULT_BASE else JSONObject(b).let { j ->
            j.keys().asSequence().associate { k -> k.toInt() to dec(j.getJSONArray(k)) }
        }
        val ov = if (o == null) DEFAULT_OV else JSONObject(o).let { j ->
            j.keys().asSequence().associate { k -> k to dec(j.getJSONArray(k)) }
        }
        return Data(base, ov)
    }
    fun save(c: Context, d: Data) {
        val b = JSONObject().also { j -> d.base.forEach { (k, v) -> j.put(k.toString(), enc(v)) } }
        val o = JSONObject().also { j -> d.ov.forEach { (k, v) -> j.put(k, enc(v)) } }
        c.getSharedPreferences("sch", 0).edit().putString("base", b.toString()).putString("ov", o.toString()).apply()
    }
}

fun lessonsOn(d: Data, date: LocalDate): List<Lesson> =
    (d.ov[date.toString()] ?: d.base[date.dayOfWeek.value] ?: emptyList()).sortedBy { it.n }

fun slots(d: Data, from: LocalDate, days: Int): List<Slot> = (0 until days).flatMap { i ->
    val date = from.plusDays(i.toLong())
    lessonsOn(d, date).mapNotNull { l -> BELLS[l.n]?.let { (s, e) -> Slot(l, date.atTime(s), date.atTime(e)) } }
}

fun hmt(t: LocalTime) = String.format("%d:%02d", t.hour, t.minute)
fun hm(t: LocalDateTime) = hmt(t.toLocalTime())

class WState(val label: String, val title: String, val sub: String, val next: List<String>, val finish: String)

fun widgetState(d: Data, now: LocalDateTime): WState {
    val today = now.toLocalDate()
    val all = slots(d, today, 8)
    val cur = all.firstOrNull { !now.isBefore(it.start) && now.isBefore(it.end) }
    val fut = all.filter { it.start.isAfter(now) }
    val todaySlots = all.filter { it.start.toLocalDate() == today }
    val lastToday = todaySlots.lastOrNull()
    val finish = when {
        lastToday == null -> "Сегодня свободный день"
        lastToday.end.isAfter(now) -> "Свободен в ${hm(lastToday.end)} · ${mins(Duration.between(now, lastToday.end).toMinutes() + 1)}"
        else -> "На сегодня всё"
    }
    fun line(s: Slot) = (if (s.start.toLocalDate() == today) "" else DAYS[s.start.dayOfWeek.value - 1] + " ") +
        hm(s.start) + "  " + s.l.name + " " + s.l.room
    val todayLeft = fut.any { it.start.toLocalDate() == today }
    val started = all.any { it.start.toLocalDate() == today && !it.start.isAfter(now) }
    return when {
        cur != null -> WState("СЕЙЧАС · ${cur.l.n} УРОК", cur.l.name, "каб. ${cur.l.room} · до ${hm(cur.end)}",
            fut.take(2).map(::line), finish)
        todayLeft -> WState(if (started) "ПЕРЕМЕНА" else "СКОРО УРОКИ", "Дальше: " + fut[0].l.name,
            "каб. ${fut[0].l.room} · в ${hm(fut[0].start)}", fut.drop(1).take(2).map(::line), finish)
        fut.isNotEmpty() -> WState("УРОКИ ЗАКОНЧИЛИСЬ", "Дальше: " + fut[0].l.name,
            "${DAYS[fut[0].start.dayOfWeek.value - 1]} ${hm(fut[0].start)} · каб. ${fut[0].l.room}",
            fut.drop(1).take(2).map(::line), finish)
        else -> WState("РАСПИСАНИЕ", "Уроков нет", "", emptyList(), finish)
    }
}

fun mins(m: Long) = if (m >= 60) "${m / 60} ч ${String.format("%02d", m % 60)} мин" else "$m мин"
