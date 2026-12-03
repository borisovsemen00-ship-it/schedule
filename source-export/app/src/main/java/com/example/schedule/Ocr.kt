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
private class Row(val n: Int, val top: Int, val left: Int, val right: Int)

object Ocr {
    fun loadBitmap(c: Context, u: Uri): Bitmap {
        var bm = c.contentResolver.openInputStream(u)!!.use { BitmapFactory.decodeStream(it) }
        val rot = try {
            c.contentResolver.openInputStream(u)!!.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            }
        } catch (e: Exception) { 0f }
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
            api.setImage(bm)
            api.getUTF8Text()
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
    private val HDR = Regex("^\\d{1,2}[А-ЯЁ]$")
    private val ABBR = listOf(
        "англ" to "Английский", "геогр" to "География", "литерат" to "Литература", "биолог" to "Биология",
        "геометр" to "Геометрия", "физкульт" to "Физкультура", "обществ" to "Обществознание",
        "матем" to "Математика", "информ" to "Информатика"
    )

    private fun normCls(s: String) = s.uppercase().filter { it.isLetterOrDigit() }.map {
        when (it) { 'A' -> 'А'; 'B' -> 'В'; 'C' -> 'С'; 'E' -> 'Е'; 'H' -> 'Н'; 'K' -> 'К'; 'M' -> 'М'; 'O' -> 'О'; 'P' -> 'Р'; 'T' -> 'Т'; 'X' -> 'Х'; else -> it }
    }.joinToString("")

    private fun cell(n: Int, text: String): Lesson? {
        val t = text.trim()
        if (t.isBlank() || t.startsWith("ПУ", true)) return null
        val rooms = ROOM.findAll(t).map { it.value }.toList()
        var name = ROOM.replace(t, "").replace(Regex("[^А-Яа-яЁёA-Za-z\\s.\\-—]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (name.length < 2) return null
        val l = name.lowercase()
        for ((k, v) in ABBR) if (l.startsWith(k) && name.length < v.length) { name = v; break }
        name = name.replaceFirstChar { it.uppercase() }
        return Lesson(n, name, rooms.joinToString("/"))
    }

    /** Возвращает блоки (дни) уроков для класса cls. */
    fun parse(ws: List<W>, cls: String, imgW: Int): List<List<Lesson>> {
        val byStart = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val rows = ArrayList<Row>()
        for (w in ws) {
            val m = TM.find(w.t) ?: continue
            if (m.range.first != 0) continue
            val n = byStart[m.value.replace(Regex("[.;]"), ":")] ?: continue
            rows.add(Row(n, w.r.top, w.r.left, w.r.right))
        }
        if (rows.isEmpty()) return emptyList()
        val clusters = ArrayList<MutableList<Row>>()
        for (r in rows.sortedBy { it.left }) {
            if (clusters.isEmpty() || r.left - clusters.last().minOf { it.left } > imgW * 0.08) clusters.add(mutableListOf(r))
            else clusters.last().add(r)
        }
        val want = normCls(cls)
        val result = ArrayList<List<Lesson>>()
        clusters.forEachIndexed { ci, cl ->
            val xMin = cl.minOf { it.left }
            val xMax = if (ci + 1 < clusters.size) clusters[ci + 1].minOf { it.left } else imgW
            val timeRight = ws.filter { TM.containsMatchIn(it.t) && it.r.left >= xMin - 5 && it.r.left < xMin + imgW * 0.2 }
                .maxOfOrNull { it.r.right } ?: cl.maxOf { it.right }
            val hdrs = ws.filter { it.r.left >= xMin - 5 && it.r.left < xMax && HDR.matches(normCls(it.t)) }
            val mine = hdrs.filter { normCls(it.t) == want }
            val blocks = ArrayList<MutableList<Row>>()
            for (r in cl.sortedBy { it.top }) {
                if (blocks.isEmpty() || r.n <= blocks.last().last().n) blocks.add(mutableListOf(r)) else blocks.last().add(r)
            }
            for (b in blocks) {
                val h = mine.filter { it.r.top < b.first().top + 15 }.maxByOrNull { it.r.top } ?: mine.firstOrNull()
                var colL = timeRight + 4
                var colR = xMax
                if (h != null) {
                    val c = h.r.centerX()
                    val cs = hdrs.filter { Math.abs(it.r.top - h.r.top) < h.r.height() }.map { it.r.centerX() }.sorted()
                    val i = cs.indexOf(c)
                    val half = imgW * 0.06
                    colL = if (i > 0) (cs[i - 1] + c) / 2 else if (cs.size > 1) c - (cs[1] - c) / 2 else (c - half).toInt()
                    colR = if (i >= 0 && i + 1 < cs.size) (cs[i + 1] + c) / 2 else if (cs.size > 1) c + (c - cs[cs.size - 2]) / 2 else (c + half).toInt()
                }
                val lessons = ArrayList<Lesson>()
                b.forEachIndexed { i, row ->
                    val top = row.top - 4
                    val bot = if (i + 1 < b.size) b[i + 1].top - 4 else row.top + (if (b.size > 1) (b[1].top - b[0].top) else 80)
                    val cw = ws.filter {
                        val cy = it.r.centerY(); val cx = it.r.centerX()
                        cy in top until bot && cx in colL..colR && !TM.containsMatchIn(it.t) && !HDR.matches(normCls(it.t))
                    }.sortedBy { it.r.top }
                    val sb = StringBuilder(); var lastTop = -9999
                    val line = ArrayList<W>()
                    fun flush() { sb.append(line.sortedBy { it.r.left }.joinToString(" ") { it.t }).append(' '); line.clear() }
                    for (w in cw) {
                        if (line.isNotEmpty() && w.r.top - lastTop > w.r.height() * 0.6) flush()
                        if (line.isEmpty()) lastTop = w.r.top
                        line.add(w)
                    }
                    if (line.isNotEmpty()) flush()
                    cell(row.n, sb.toString())?.let { lessons.add(it) }
                }
                if (lessons.isNotEmpty()) result.add(lessons)
            }
        }
        return result
    }
}
