package com.example.schedule

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.ColorMatrix
import android.graphics.ColorMatrixColorFilter
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Rect
import android.media.ExifInterface
import android.net.Uri
import com.googlecode.tesseract.android.TessBaseAPI
import java.io.File
import kotlin.math.abs
import kotlin.math.roundToInt

data class W(val t: String, val r: Rect, val confidence: Int = 100)
data class ParsedBlock(
    val lessons: List<Lesson>,
    val detectedDay: Int?,
    val uncertainLessons: Set<Int> = emptySet(),
    val unreadableLessons: List<Int> = emptyList(),
    val confidence: Int = 0
)
data class ParsedSchedule(
    val blocks: List<ParsedBlock>,
    val foundClass: Boolean,
    val foundTimes: Boolean,
    val meanConfidence: Int = 0,
    val strategy: String = "",
    val rawText: String = ""
)
private data class TimeRow(val n: Int, val top: Int, val left: Int, val right: Int)
private data class Header(val label: String, val rect: Rect, val confidence: Int)
private data class Candidate(val result: ParsedSchedule, val raw: String, val score: Int)

object Ocr {
    fun loadBitmap(c: Context, u: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        val boundsStream = c.contentResolver.openInputStream(u) ?: error("Не удалось открыть изображение")
        boundsStream.use { BitmapFactory.decodeStream(it, null, bounds) }
        if (bounds.outWidth <= 0 || bounds.outHeight <= 0) error("Не удалось определить размер изображения")
        val longestOriginalSide = maxOf(bounds.outWidth, bounds.outHeight)
        var sample = 1
        while (longestOriginalSide / sample > 3000) sample *= 2
        val options = BitmapFactory.Options().apply {
            inSampleSize = sample
            inPreferredConfig = Bitmap.Config.ARGB_8888
        }
        var bitmap = c.contentResolver.openInputStream(u)?.use { BitmapFactory.decodeStream(it, null, options) }
            ?: error("Формат изображения не поддержан")
        val rotation = try {
            c.contentResolver.openInputStream(u)?.use {
                when (ExifInterface(it).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1)) {
                    6 -> 90f; 3 -> 180f; 8 -> 270f; else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) { 0f }
        if (rotation != 0f) {
            val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, Matrix().apply { postRotate(rotation) }, true)
            if (rotated !== bitmap) bitmap.recycle()
            bitmap = rotated
        }
        val longest = maxOf(bitmap.width, bitmap.height)
        val scale = when {
            longest > 3000 -> 3000f / longest
            longest < 1800 -> minOf(2.5f, 1800f / longest)
            else -> 1f
        }
        if (scale == 1f) return bitmap
        val scaled = Bitmap.createScaledBitmap(bitmap, (bitmap.width * scale).roundToInt(), (bitmap.height * scale).roundToInt(), true)
        if (scaled !== bitmap) bitmap.recycle()
        return scaled
    }

    /** Runs several bounded OCR passes and keeps the result with the strongest class/lesson evidence. */
    fun recognize(c: Context, bitmap: Bitmap, cls: String): ParsedSchedule {
        val dir = File(c.filesDir, "tess")
        val td = File(dir, "tessdata")
        td.mkdirs()
        val trainedData = File(td, "rus.traineddata")
        if (!trainedData.exists()) c.assets.open("rus.traineddata").use { input ->
            trainedData.outputStream().use { output -> input.copyTo(output) }
        }

        val api = TessBaseAPI()
        try {
            if (!api.init(dir.absolutePath, "rus")) return ParsedSchedule(emptyList(), false, false)
            val passes = listOf(
                TessBaseAPI.PageSegMode.PSM_AUTO to "Обычное фото · авторазметка",
                TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT to "Обычное фото · поиск текста",
                TessBaseAPI.PageSegMode.PSM_AUTO to "Улучшенный контраст · авторазметка"
            )
            var best: Candidate? = null
            passes.forEachIndexed { index, (mode, strategy) ->
                val image = if (index == 2) enhance(bitmap) else bitmap
                try {
                    api.setPageSegMode(mode)
                    api.setImage(image)
                    val raw = api.getUTF8Text().orEmpty()
                    val words = readWords(api)
                    val mean = words.map { it.confidence }.average().takeIf { it.isFinite() }?.roundToInt() ?: 0
                    val parsed = parse(words, cls, bitmap.width).copy(meanConfidence = mean, strategy = strategy)
                    val score = (if (parsed.foundClass) 50_000 else 0) +
                        (if (parsed.foundTimes) 5_000 else 0) +
                        parsed.blocks.size * 1_000 + parsed.blocks.sumOf { it.lessons.size } * 100 + mean + words.size
                    if (best?.let { score > it.score } != false) best = Candidate(parsed, raw, score)
                } finally {
                    if (image !== bitmap) image.recycle()
                }
            }
            return best?.let { it.result.copy(rawText = it.raw) } ?: ParsedSchedule(emptyList(), false, false)
        } finally {
            api.recycle()
        }
    }

    private fun enhance(source: Bitmap): Bitmap {
        val result = Bitmap.createBitmap(source.width, source.height, Bitmap.Config.ARGB_8888)
        val contrast = 1.32f
        val offset = 128f * (1f - contrast)
        val red = 0.213f * contrast
        val green = 0.715f * contrast
        val blue = 0.072f * contrast
        val matrix = ColorMatrix(floatArrayOf(
            red, green, blue, 0f, offset,
            red, green, blue, 0f, offset,
            red, green, blue, 0f, offset,
            0f, 0f, 0f, 1f, 0f
        ))
        val paint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG).apply {
            colorFilter = ColorMatrixColorFilter(matrix)
        }
        Canvas(result).drawBitmap(source, 0f, 0f, paint)
        return result
    }

    private fun readWords(api: TessBaseAPI): List<W> {
        val out = ArrayList<W>()
        val iterator = api.getResultIterator() ?: return out
        iterator.begin()
        do {
            val text = iterator.getUTF8Text(TessBaseAPI.PageIteratorLevel.RIL_WORD)
            val rect = iterator.getBoundingRect(TessBaseAPI.PageIteratorLevel.RIL_WORD)
            if (!text.isNullOrBlank() && rect != null) {
                val confidence = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD).roundToInt().coerceIn(0, 100)
                out.add(W(text.trim(), Rect(rect), confidence))
            }
        } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
        return out
    }

    private val TIME_TOKEN = Regex("^\\s*(\\d{1,2})\\s*[:;.,]\\s*([0-5OО][0-9OО])\\s*$", RegexOption.IGNORE_CASE)
    private val TIME_WITH_SPACE = Regex("^\\s*(\\d{1,2})\\s+([0-5OО][0-9OО])\\s*$", RegexOption.IGNORE_CASE)
    private val ROOM = Regex("\\d{3}(/\\d{3})?")
    private val CLASS = Regex("^\\d{1,2}[А-ЯЁA-Z]$")
    private val dayNames = listOf(
        listOf("понедельник", "понед", "пн"), listOf("вторник", "втор", "вт"),
        listOf("среда", "среду", "ср"), listOf("четверг", "четв", "чт"),
        listOf("пятница", "пятницу", "пт"), listOf("суббота", "суб", "сб"),
        listOf("воскресенье", "воскр", "вс")
    )
    private val ABBR = listOf(
        "англ" to "Английский", "геогр" to "География", "литерат" to "Литература", "биолог" to "Биология",
        "геометр" to "Геометрия", "физкульт" to "Физкультура", "обществ" to "Обществознание",
        "матем" to "Математика", "алгеб" to "Алгебра", "физик" to "Физика", "истор" to "История",
        "хими" to "Химия", "русск" to "Русский язык", "информ" to "Информатика"
    )

    private fun norm(s: String) = s.uppercase().filter { it.isLetterOrDigit() }.map {
        when (it) { 'A' -> 'А'; 'B' -> 'В'; 'C' -> 'С'; 'E' -> 'Е'; 'H' -> 'Н'; 'K' -> 'К'; 'M' -> 'М'; 'O' -> 'О'; 'P' -> 'Р'; 'T' -> 'Т'; 'X' -> 'Х'; else -> it }
    }.joinToString("")

    private fun headers(words: List<W>, imageWidth: Int): List<Header> {
        val out = ArrayList<Header>()
        val usedLetters = mutableSetOf<Int>()
        words.forEachIndexed { index, word ->
            val token = norm(word.t)
            if (CLASS.matches(token)) {
                out.add(Header(token, Rect(word.r), word.confidence))
                return@forEachIndexed
            }
            val digits = word.t.filter(Char::isDigit)
            if (!digits.matches(Regex("\\d{1,2}"))) return@forEachIndexed
            val letter = words.withIndex().filter { (otherIndex, other) ->
                val letters = other.t.filter(Char::isLetter)
                val gap = other.r.left - word.r.right
                val maxGap = maxOf(imageWidth * 0.045, maxOf(word.r.height(), other.r.height()) * 1.8)
                otherIndex != index && otherIndex !in usedLetters && norm(letters).length == 1 &&
                    abs(other.r.centerY() - word.r.centerY()) <= maxOf(word.r.height(), other.r.height()) * 0.75 &&
                    gap >= -2 && gap <= maxGap
            }.minByOrNull { (_, other) -> abs(other.r.centerY() - word.r.centerY()) + abs(other.r.left - word.r.right) }
            if (letter != null) {
                usedLetters.add(letter.index)
                val rect = Rect(word.r.left, minOf(word.r.top, letter.value.r.top), letter.value.r.right, maxOf(word.r.bottom, letter.value.r.bottom))
                val label = norm(digits + letter.value.t.filter(Char::isLetter))
                if (CLASS.matches(label)) out.add(Header(label, rect, (word.confidence + letter.value.confidence) / 2))
            }
        }
        return out
    }

    private fun dayNumber(text: String): Int? {
        val token = text.lowercase().replace("ё", "е").filter(Char::isLetter)
        val matches = dayNames.indices.filter { index -> dayNames[index].any { token == it || token.startsWith(it) } }
        return matches.singleOrNull()?.plus(1)
    }

    private fun dayAt(words: List<W>, blockTop: Int, blockBottom: Int, timeColumnLeft: Int, imageWidth: Int): Int? {
        val marginLeft = timeColumnLeft - (imageWidth * 0.1).toInt()
        val labels = words.filter { word ->
            word.r.centerX() in marginLeft until timeColumnLeft && word.r.centerY() in blockTop..blockBottom
        }.mapNotNull { dayNumber(it.t) }.distinct()
        return labels.singleOrNull()
    }

    private fun parseBell(text: String, byStart: Map<String, Int>): Int? {
        val normalized = text.trim().replace('О', '0').replace('о', '0').replace('O', '0').replace('o', '0')
        val match = TIME_TOKEN.matchEntire(normalized) ?: TIME_WITH_SPACE.matchEntire(normalized) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].replace('О', '0').replace('O', '0').toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return byStart["$hour:${minute.toString().padStart(2, '0')}"]
    }

    private fun isTimeToken(text: String): Boolean {
        val normalized = text.trim().replace('О', '0').replace('о', '0').replace('O', '0').replace('o', '0')
        return TIME_TOKEN.matches(normalized) || TIME_WITH_SPACE.matches(normalized)
    }

    private fun cellText(words: List<W>): String {
        val lines = mutableListOf<MutableList<W>>()
        var lineCenter = 0.0
        words.sortedWith(compareBy<W> { it.r.centerY() }.thenBy { it.r.left }).forEach { word ->
            val line = lines.lastOrNull()
            val threshold = maxOf(4.0, word.r.height() * 0.6)
            if (line == null || abs(word.r.centerY() - lineCenter) > threshold) {
                lines.add(mutableListOf(word))
                lineCenter = word.r.centerY().toDouble()
            } else {
                line.add(word)
                lineCenter = line.map { it.r.centerY() }.average()
            }
        }
        return lines.joinToString(" ") { line -> line.sortedBy { it.r.left }.joinToString(" ") { it.t } }
    }

    private fun cell(n: Int, text: String): Lesson? {
        val value = text.trim()
        if (value.isBlank() || value.startsWith("ПУ", true)) return null
        val rooms = ROOM.findAll(value).map { it.value }.toList()
        var name = ROOM.replace(value, "").replace(Regex("[^А-Яа-яЁёA-Za-z\\s.\\-—]"), " ")
            .replace(Regex("\\s+"), " ").trim()
        if (name.length < 2) return null
        val low = name.lowercase()
        for ((key, replacement) in ABBR) {
            if (low.startsWith(key) && name.length < replacement.length) { name = replacement; break }
        }
        return Lesson(n, name.replaceFirstChar { it.uppercase() }, rooms.joinToString("/"))
    }

    /** Accepts a class column only when its explicit normalized header is present. */
    fun parse(words: List<W>, cls: String, imageWidth: Int): ParsedSchedule {
        val byStart = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val rows = words.mapNotNull { word ->
            val lessonNo = parseBell(word.t, byStart) ?: return@mapNotNull null
            TimeRow(lessonNo, word.r.top, word.r.left, word.r.right)
        }
        if (rows.isEmpty()) return ParsedSchedule(emptyList(), false, false)
        val target = norm(cls)
        val allHeaders = headers(words, imageWidth)
        if (allHeaders.none { it.label == target }) return ParsedSchedule(emptyList(), false, true)

        val columns = mutableListOf<MutableList<TimeRow>>()
        rows.sortedBy { it.left }.forEach { row ->
            val column = columns.lastOrNull()
            val center = column?.map { it.left }?.average()
            if (column == null || center == null || abs(row.left - center) > imageWidth * 0.025) columns.add(mutableListOf(row))
            else column.add(row)
        }

        val result = mutableListOf<ParsedBlock>()
        columns.forEachIndexed { columnIndex, column ->
            val sectionLeft = column.minOf { it.left } - (imageWidth * 0.02).toInt()
            val sectionRight = columns.getOrNull(columnIndex + 1)?.minOf { it.left } ?: imageWidth
            val ordered = column.sortedBy { it.top }
            val blocks = mutableListOf<MutableList<TimeRow>>()
            ordered.forEach { row ->
                val block = blocks.lastOrNull()
                if (block == null || row.n <= block.last().n) blocks.add(mutableListOf(row)) else block.add(row)
            }
            blocks.forEach blockLoop@{ block ->
                val first = block.first()
                val localHeaders = allHeaders.filter {
                    it.rect.centerX() >= sectionLeft && it.rect.centerX() < sectionRight &&
                        it.rect.bottom <= first.top + 30
                }
                val lineAnchor = localHeaders.maxByOrNull { it.rect.bottom } ?: return@blockLoop
                val headerLine = allHeaders.filter {
                    it.rect.centerX() >= sectionLeft && it.rect.centerX() < sectionRight &&
                        abs(it.rect.centerY() - lineAnchor.rect.centerY()) <= maxOf(14.0, lineAnchor.rect.height() * 1.25)
                }.sortedBy { it.rect.centerX() }
                val classHeader = headerLine.filter { it.label == target }.maxByOrNull { it.confidence } ?: return@blockLoop
                val peers = headerLine
                val peerIndex = peers.indexOfFirst { it == classHeader }
                val centerX = classHeader.rect.centerX()
                val left = if (peerIndex > 0) (peers[peerIndex - 1].rect.centerX() + centerX) / 2.0 else centerX - imageWidth * 0.07
                val right = if (peerIndex >= 0 && peerIndex + 1 < peers.size) (centerX + peers[peerIndex + 1].rect.centerX()) / 2.0 else centerX + imageWidth * 0.07
                val lessonColumnLeft = maxOf(left, block.maxOf { it.right } + 3.0)
                val lessons = mutableListOf<Lesson>()
                val unreadable = mutableListOf<Int>()
                val uncertain = mutableSetOf<Int>()
                val usedConfidences = mutableListOf<Int>()

                block.forEachIndexed { index, row ->
                    val top = row.top - 6
                    val bottom = if (index + 1 < block.size) block[index + 1].top - 4
                    else row.top + (block.getOrNull(1)?.let { it.top - row.top } ?: 90)
                    val inCell = words.filter { word ->
                        val x = word.r.centerX(); val y = word.r.centerY()
                        y in top until bottom && x in lessonColumnLeft.toInt()..right.toInt() &&
                            !isTimeToken(word.t) && !CLASS.matches(norm(word.t))
                    }
                    val subjectText = cellText(inCell)
                    val lesson = cell(row.n, subjectText)
                    if (lesson == null) {
                        if (!subjectText.trim().startsWith("ПУ", true)) unreadable.add(row.n)
                    } else {
                        lessons.add(lesson)
                        val confidence = inCell.map { it.confidence }.average().takeIf { it.isFinite() }?.roundToInt() ?: 0
                        usedConfidences.add(confidence)
                        if (confidence < 45 || lesson.name.length <= 2) uncertain.add(row.n)
                    }
                }
                val cellConfidence = if (usedConfidences.isEmpty()) 0 else usedConfidences.average().roundToInt()
                val headerConfidence = classHeader.confidence
                if (lessons.isNotEmpty() || unreadable.isNotEmpty()) {
                    val blockBottom = block.last().top + (block.getOrNull(block.lastIndex - 1)?.let { block.last().top - it.top } ?: 90)
                    val day = dayAt(words, block.first().top, blockBottom, column.minOf { it.left }, imageWidth)
                    result.add(ParsedBlock(lessons, day, uncertain, unreadable, minOf(cellConfidence, headerConfidence)))
                }
            }
        }
        return ParsedSchedule(result, true, true)
    }
}
