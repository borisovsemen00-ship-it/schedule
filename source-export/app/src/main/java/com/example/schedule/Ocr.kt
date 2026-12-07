package com.example.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File

data class W(val t: String, val r: Rect)
data class ParsedBlock(val lessons: List<Lesson>, val detectedDay: Int?)
data class ParsedSchedule(val blocks: List<ParsedBlock>, val foundClass: Boolean, val foundTimes: Boolean)
private data class TimeRow(val n: Int, val top: Int, val left: Int, val right: Int)
private data class Header(val label: String, val rect: Rect)

object Ocr {
    fun loadBitmap(c: Context, u: Uri): Bitmap {
        var bm = c.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it) }
            ?: error("Не удалось открыть изображение")
        val rot = try {
            c.contentResolver.openInputStream(u)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (rot != 0f) bm = Bitmap.createBitmap(bm, 0, 0, bm.width, bm.height, Matrix().apply { postRotate(rot) }, true)
        val side = maxOf(bm.width, bm.height)
        val k = when { side > 3200 -> 3200f / side; side < 1800 -> 2f; else -> 1f }
        return if (k == 1f) bm else Bitmap.createScaledBitmap(bm, (bm.width * k).toInt(), (bm.height * k).toInt(), true)
    }

    fun words(c: Context, bm: Bitmap): List<W> {
        val dir = File(c.filesDir, "tess")
        val td = File(dir, "tessdata"); td.mkdirs()
        val f = File(td, "rus.traineddata")
        if (!f.exists()) c.assets.open("rus.traineddata").use { i -> f.outputStream().use { o -> i.copyTo(o) } }
        val api = TessBaseAPI()
        try {
            if (!api.init(dir.absolutePath, "rus")) return emptyList()
            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)
            api.setImage(bm); api.getUTF8Text()
            val out = ArrayList<W>()
            val ri = api.getResultIterator()
            if (ri != null) {
                ri.begin()
                do {
                    val t = ri.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    val r = ri.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                    if (t != null && t.isNotBlank()) out.add(W(t.trim(), r))
                } while (ri.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
            }
            return out
        } finally { api.recycle() }
    }

    private val TM = Regex("\\d{1,2}[:.;]\\d{2}")
    private val ROOM = Regex("\\d{3}(/\\d{3})?")
    private val CLASS = Regex("^\\d{1,2}[А-ЯЁA-Z]$")
    private val dayNames = listOf(
        listOf("понедельник", "пн"), listOf("вторник", "вт"), listOf("среда", "ср"),
        listOf("четверг", "чт"), listOf("пятница", "пт"), listOf("суббота", "сб"), listOf("воскресенье", "вс")
    )
    private val ABBR = listOf(
        "англ" to "Английский", "геогр" to "География", "литерат" to "Литература", "биолог" to "Биология",
        "геометр" to "Геометрия", "физкульт" to "Физкультура", "обществ" to "Обществознание",
        "матем" to "Математика", "информ" to "Информатика"
    )

    private fun norm(s: String) = s.uppercase().filter { it.isLetterOrDigit() }.map {
        when (it) { 'A' -> 'А'; 'B' -> 'В'; 'C' -> 'С'; 'E' -> 'Е'; 'H' -> 'Н'; 'K' -> 'К'; 'M' -> 'М'; 'O' -> 'О'; 'P' -> 'Р'; 'T' -> 'Т'; 'X' -> 'Х'; else -> it }
    }.joinToString("")

    private fun headers(ws: List<W>, imgW: Int): List<Header> {
        val out = ArrayList<Header>()
        val used = mutableSetOf<Int>()
        ws.forEachIndexed { i, w ->
            if (i in used) return@forEachIndexed
            val one = norm(w.t)
            if (CLASS.matches(one)) { out.add(Header(one, Rect(w.r))); return@forEachIndexed }
            if (!w.t.filter { it.isDigit() }.matches(Regex("\\d{1,2}"))) return@forEachIndexed
            val digit = w.t.filter { it.isDigit() }
            val next = ws.withIndex().filter { (j, v) ->
                j != i && j !in used && v.t.filter { it.isLetter() }.let { norm(it).length == 1 } &&
                    kotlin.math.abs(v.r.centerY() - w.r.centerY()) <= maxOf(w.r.height(), v.r.height()) &&
                    v.r.left >= w.r.right - 2 && v.r.left - w.r.right <= imgW * 0.035
            }.minByOrNull { kotlin.math.abs(it.value.r.centerY() - w.r.centerY()) + kotlin.math.abs(it.value.r.left - w.r.right) }
            if (next != null) {
                used.add(next.index)
                val combined = digit + next.value.t.filter { it.isLetter() }
                if (CLASS.matches(norm(combined))) out.add(Header(norm(combined), Rect(w.r.left, minOf(w.r.top, next.value.r.top), next.value.r.right, maxOf(w.r.bottom, next.value.r.bottom))))
            }
        }
        return out
    }

    private fun dayAt(headerBand: List<W>): Int? {
        val text = headerBand.joinToString(" ") { it.t.lowercase() }
            .replace("ё", "е").filter { it.isLetter() || it.isWhitespace() }
        val padded = " $text "
        return dayNames.indexOfFirst { names -> names.any { name -> padded.contains(" $name ") } }
            .takeIf { it >= 0 }?.plus(1)
    }

    private fun cell(n: Int, text: String): Lesson? {
        val t = text.trim()
        if (t.isBlank() || t.startsWith("ПУ", true)) return null
        val rooms = ROOM.findAll(t).map { it.value }.toList()
        var name = ROOM.replace(t, "").replace(Regex("[^А-Яа-яЁёA-Za-z\\s.\\-—]"), " ").replace(Regex("\\s+"), " ").trim()
        if (name.length < 2) return null
        val low = name.lowercase()
        for ((key, value) in ABBR) if (low.startsWith(key) && name.length < value.length) { name = value; break }
        return Lesson(n, name.replaceFirstChar { it.uppercase() }, rooms.joinToString("/"))
    }

    /** A block is returned only when an explicit target-class header bounds its lesson column. */
    fun parse(ws: List<W>, cls: String, imgW: Int): ParsedSchedule {
        val byStart = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val rows = ws.mapNotNull { w ->
            val m = TM.find(w.t) ?: return@mapNotNull null
            if (m.range.first != 0) return@mapNotNull null
            val n = byStart[m.value.replace(Regex("[.;]"), ":")] ?: return@mapNotNull null
            TimeRow(n, w.r.top, w.r.left, w.r.right)
        }
        if (rows.isEmpty()) return ParsedSchedule(emptyList(), false, false)
        val want = norm(cls)
        val hdrs = headers(ws, imgW)
        val targetHdrs = hdrs.filter { it.label == want }
        if (targetHdrs.isEmpty()) return ParsedSchedule(emptyList(), false, true)
        val groups = mutableListOf<MutableList<TimeRow>>()
        rows.sortedBy { it.left }.forEach { row ->
            val group = groups.lastOrNull()
            val center = group?.map { it.left }?.average()
            if (group == null || center == null || kotlin.math.abs(row.left - center) > imgW * 0.025) groups.add(mutableListOf(row))
            else group.add(row)
        }
        val result = mutableListOf<ParsedBlock>()
        val claimedHeaders = mutableSetOf<Header>()
        groups.forEach { group ->
            val sorted = group.sortedBy { it.top }
            val runs = mutableListOf<MutableList<TimeRow>>()
            sorted.forEach { row ->
                val run = runs.lastOrNull()
                if (run == null || row.n <= run.last().n) runs.add(mutableListOf(row)) else run.add(row)
            }
            runs.forEach { run ->
                val first = run.first()
                val nearby = targetHdrs.filter { it !in claimedHeaders && it.rect.bottom <= first.top + 30 && first.top - it.rect.bottom <= 500 }
                val target = nearby.maxByOrNull { it.rect.bottom } ?: return@forEach
                claimedHeaders.add(target)
                val band = hdrs.filter { kotlin.math.abs(it.rect.centerY() - target.rect.centerY()) <= maxOf(12, target.rect.height()) }
                val peers = band.sortedBy { it.rect.centerX() }
                val index = peers.indexOfFirst { it.label == want && it.rect == target.rect }
                val cx = target.rect.centerX()
                val left: Double = if (index > 0) (peers[index - 1].rect.centerX() + cx) / 2.0 else cx - imgW * 0.06
                val right: Double = if (index >= 0 && index + 1 < peers.size) (cx + peers[index + 1].rect.centerX()) / 2.0 else cx + imgW * 0.06
                val timeRight = run.maxOf { it.right }
                val colL = maxOf(left, timeRight + 3.0)
                val lessons = mutableListOf<Lesson>()
                run.forEachIndexed { i, row ->
                    val top = row.top - 4
                    val bottom = if (i + 1 < run.size) run[i + 1].top - 4 else row.top + (run.getOrNull(1)?.let { it.top - row.top } ?: 80)
                    val words = ws.filter { w ->
                        val cxWord = w.r.centerX(); val cyWord = w.r.centerY()
                        cyWord in top until bottom && cxWord in colL.toInt()..right.toInt() &&
                            !TM.containsMatchIn(w.t) && !CLASS.matches(norm(w.t)) && norm(w.t).filter(Char::isDigit).length < 2
                    }.sortedBy { it.r.top }
                    val text = words.joinToString(" ") { it.t }
                    cell(row.n, text)?.let(lessons::add)
                }
                if (lessons.isNotEmpty()) {
                    val bandWords = ws.filter { kotlin.math.abs(it.r.centerY() - target.rect.centerY()) <= maxOf(16, target.rect.height() * 2) }
                    result.add(ParsedBlock(lessons, dayAt(bandWords)))
                }
            }
        }
        return ParsedSchedule(result, true, true)
    }
}
