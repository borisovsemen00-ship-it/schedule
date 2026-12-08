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
private data class Candidate(val result: ParsedSchedule, val raw: String, val words: List<W>, val score: Int)
private data class GridColumn(
    val left: Int, val right: Int, val headerCenterY: Int,
    val tableLeft: Int, val periodLeft: Int, val periodRight: Int, val timeRight: Int
)
private data class GridRead(val parsed: ParsedSchedule, val rawText: String)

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
                    if (best?.let { score > it.score } != false) best = Candidate(parsed, raw, words, score)
                } finally {
                    if (image !== bitmap) image.recycle()
                }
            }
            val selected = best ?: return ParsedSchedule(emptyList(), false, false)
            var result = selected.result
            var raw = selected.raw
            val recognizedWords = selected.words.toMutableList()
            if (result.foundTimes && (!result.foundClass || result.blocks.isEmpty())) {
                val (headerWords, headerText) = recoverClassHeaders(api, bitmap, selected.words, cls)
                if (headerWords.isNotEmpty()) {
                    headerWords.forEach { extra ->
                        val duplicate = recognizedWords.any { original ->
                            norm(original.t) == norm(extra.t) && abs(original.r.centerX() - extra.r.centerX()) < maxOf(8, extra.r.width()) &&
                                abs(original.r.centerY() - extra.r.centerY()) < maxOf(8, extra.r.height())
                        }
                        if (!duplicate) recognizedWords.add(extra)
                    }
                    val recovered = parse(recognizedWords, cls, bitmap.width)
                        .copy(meanConfidence = selected.result.meanConfidence, strategy = selected.result.strategy)
                    if (recovered.foundClass && recovered.blocks.isNotEmpty()) result = recovered
                    if (headerText.isNotBlank()) raw = "$raw\n$headerText"
                }
            }
            if (result.foundTimes) {
                var targetHeader = headers(recognizedWords, bitmap.width)
                    .filter { it.label == norm(cls) }
                    .maxByOrNull { it.confidence }
                if (targetHeader == null) {
                    val (headerWords, headerText) = recoverClassHeaders(api, bitmap, recognizedWords, cls)
                    headerWords.forEach { extra ->
                        val duplicate = recognizedWords.any { original ->
                            norm(original.t) == norm(extra.t) && abs(original.r.centerX() - extra.r.centerX()) < maxOf(8, extra.r.width()) &&
                                abs(original.r.centerY() - extra.r.centerY()) < maxOf(8, extra.r.height())
                        }
                        if (!duplicate) recognizedWords.add(extra)
                    }
                    targetHeader = headers(recognizedWords, bitmap.width)
                        .filter { it.label == norm(cls) }
                        .maxByOrNull { it.confidence }
                    if (headerText.isNotBlank()) raw = "$raw\nЗаголовки таблицы:\n$headerText"
                }
                val gridColumn = targetHeader?.let { findGridColumn(bitmap, it.rect) }
                if (gridColumn != null) {
                    val gridRead = readGridColumn(api, bitmap, gridColumn, recognizedWords, selected.result.meanConfidence, cls)
                    raw = "Уроки $cls по отдельным ячейкам:\n${gridRead.rawText}\n\nТекст всего фото:\n$raw"
                    if (gridRead.parsed.blocks.isNotEmpty()) {
                        result = gridRead.parsed
                    }
                }
            }
            if (result.blocks.any { it.detectedDay == null }) {
                val (dayWords, dayText) = recoverVerticalDays(api, bitmap, recognizedWords)
                dayWords.forEach { extra ->
                    val duplicate = recognizedWords.any { original ->
                        norm(original.t) == norm(extra.t) && abs(original.r.centerX() - extra.r.centerX()) < maxOf(8, extra.r.width()) &&
                            abs(original.r.centerY() - extra.r.centerY()) < maxOf(8, extra.r.height())
                    }
                    if (!duplicate) recognizedWords.add(extra)
                }
                if (dayWords.isNotEmpty()) {
                    val withDays = parse(recognizedWords, cls, bitmap.width)
                        .copy(meanConfidence = selected.result.meanConfidence, strategy = selected.result.strategy)
                    if (withDays.foundClass && withDays.blocks.isNotEmpty()) result = withDays
                    if (dayText.isNotBlank()) raw = "$raw\n$dayText"
                }
            }
            return result.copy(rawText = raw)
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

    /** Finds the table's class row from its grid, then reads each class cell separately. */
    private fun readClassHeaderCells(api: TessBaseAPI, source: Bitmap, firstTimeTop: Int, targetClass: String): Pair<List<W>, String> {
        val searchTop = (firstTimeTop - maxOf(220, (source.width * 0.2).roundToInt())).coerceAtLeast(0)
        val searchBottom = (firstTimeTop + 24).coerceAtMost(source.height)
        if (searchBottom - searchTop < 24) return emptyList<W>() to ""

        val searchHeight = searchBottom - searchTop
        val pixels = IntArray(source.width * searchHeight)
        source.getPixels(pixels, 0, source.width, 0, searchTop, source.width, searchHeight)
        val horizontal = mutableListOf<Int>()
        for (y in 0 until searchHeight) {
            var dark = 0
            val row = y * source.width
            for (x in 0 until source.width) {
                val color = pixels[row + x]
                if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 330) dark++
            }
            if (dark >= source.width * 0.48) horizontal.add(searchTop + y)
        }
        val horizontalRules = horizontal.groupRuns(2)
        val candidates = horizontalRules.zipWithNext { upper, lower ->
            (upper + 2) to (lower - 2)
        }.filter { (top, bottom) ->
            top >= searchTop && bottom < firstTimeTop && bottom - top in 12..100
        }.takeLast(4).asReversed()
        if (candidates.isEmpty()) return emptyList<W>() to ""

        val found = mutableListOf<W>()
        val raw = mutableListOf<String>()
        val target = norm(targetClass)
        for ((bandTop, bandBottom) in candidates) {
            val bandHeight = bandBottom - bandTop
            val bandPixels = IntArray(source.width * bandHeight)
            source.getPixels(bandPixels, 0, source.width, 0, bandTop, source.width, bandHeight)
            val vertical = mutableListOf<Int>()
            for (x in 0 until source.width) {
                var dark = 0
                for (y in 0 until bandHeight) {
                    val color = bandPixels[y * source.width + x]
                    if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 330) dark++
                }
                if (dark >= bandHeight * 0.55) vertical.add(x)
            }
            val borders = vertical.groupRuns(2)
            if (borders.size < 3) continue

            val bandWords = mutableListOf<W>()
            for (index in 0 until borders.lastIndex) {
                val left = borders[index] + 3
                val right = borders[index + 1] - 3
                if (right - left < 28) continue
                val cell = Bitmap.createBitmap(source, left, bandTop, right - left, bandHeight)
                val scale = (84f / cell.height).coerceIn(1.4f, 3f)
                val enlarged = Bitmap.createScaledBitmap(cell, (cell.width * scale).roundToInt(), (cell.height * scale).roundToInt(), true)
                try {
                    for (mode in listOf(TessBaseAPI.PageSegMode.PSM_SINGLE_WORD, TessBaseAPI.PageSegMode.PSM_SINGLE_LINE, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)) {
                        api.setPageSegMode(mode)
                        api.setImage(enlarged)
                        val recognizedText = api.getUTF8Text().orEmpty()
                        raw.add(recognizedText)
                        val cellWords = readWords(api)
                        cellWords.forEach { local ->
                            val token = norm(local.t)
                            val classLike = CLASS.matches(token) || token.matches(Regex("\\d{1,2}")) || token.length == 1 && token.first().isLetter()
                            if (classLike) {
                                val mapped = Rect(
                                    left + (local.r.left / scale).roundToInt(), bandTop + (local.r.top / scale).roundToInt(),
                                    left + (local.r.right / scale).roundToInt(), bandTop + (local.r.bottom / scale).roundToInt()
                                )
                                val duplicate = bandWords.any { existing ->
                                    norm(existing.t) == token && abs(existing.r.centerX() - mapped.centerX()) < maxOf(8, mapped.width()) &&
                                        abs(existing.r.centerY() - mapped.centerY()) < maxOf(8, mapped.height())
                                }
                                if (!duplicate) bandWords.add(local.copy(r = mapped))
                            }
                        }
                        if (norm(recognizedText) == target && bandWords.none { norm(it.t) == target }) {
                            val confidence = maxOf(60, cellWords.maxOfOrNull { it.confidence } ?: 0)
                            bandWords.add(W(target, Rect(left, bandTop, right, bandBottom), confidence))
                        }
                    }
                } finally {
                    enlarged.recycle()
                    cell.recycle()
                }
            }
            found.addAll(bandWords)
            if (bandWords.count { CLASS.matches(norm(it.t)) } >= 2) break
        }
        return found to raw.filter { it.isNotBlank() }.joinToString("\n")
    }

    private fun List<Int>.groupRuns(maxGap: Int): List<Int> {
        if (isEmpty()) return emptyList()
        val groups = mutableListOf<MutableList<Int>>()
        forEach { value ->
            val last = groups.lastOrNull()
            if (last == null || value - last.last() > maxGap) groups.add(mutableListOf(value)) else last.add(value)
        }
        return groups.map { it[it.size / 2] }
    }

    /** Uses long table rules to recover the exact class column and keep OCR inside its cells. */
    private fun findGridColumn(source: Bitmap, header: Rect): GridColumn? {
        val wideRules = scanHorizontalRules(source, 0, source.width, 0, source.height, 0.48)
        val upper = wideRules.lastOrNull { it < header.centerY() } ?: return null
        val lower = wideRules.firstOrNull { it > header.centerY() } ?: return null
        val borders = scanVerticalRules(source, upper, source.height)
        val headerCenter = header.centerX()
        val leftIndex = borders.indexOfLast { it < headerCenter }
        val rightIndex = borders.indexOfFirst { it > headerCenter }
        if (leftIndex < 0 || rightIndex <= leftIndex || rightIndex >= borders.size || borders.size < 5) return null
        return GridColumn(
            left = borders[leftIndex] + 2,
            right = borders[rightIndex] - 2,
            headerCenterY = header.centerY(),
            tableLeft = borders.first() + 1,
            periodLeft = borders.getOrNull(1) ?: return null,
            periodRight = borders.getOrNull(2) ?: return null,
            timeRight = borders.getOrNull(3) ?: return null
        )
    }

    private fun scanVerticalRules(source: Bitmap, fromY: Int, toY: Int): List<Int> {
        val top = fromY.coerceIn(0, source.height - 1)
        val bottom = toY.coerceIn(top + 1, source.height)
        val scanHeight = bottom - top
        val pixels = IntArray(source.width * scanHeight)
        source.getPixels(pixels, 0, source.width, 0, top, source.width, scanHeight)
        val hits = mutableListOf<Int>()
        for (x in 0 until source.width) {
            var dark = 0
            for (y in 0 until scanHeight) {
                val color = pixels[y * source.width + x]
                if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 420) dark++
            }
            if (dark >= maxOf(45.0, scanHeight * 0.32)) hits.add(x)
        }
        return hits.groupRuns(2)
    }

    private fun scanHorizontalRules(source: Bitmap, fromX: Int, toX: Int, fromY: Int, toY: Int, coverage: Double): List<Int> {
        val left = fromX.coerceIn(0, source.width - 1)
        val right = toX.coerceIn(left + 1, source.width)
        val top = fromY.coerceIn(0, source.height - 1)
        val bottom = toY.coerceIn(top + 1, source.height)
        val scanWidth = right - left
        val scanHeight = bottom - top
        val pixels = IntArray(scanWidth * scanHeight)
        source.getPixels(pixels, 0, scanWidth, left, top, scanWidth, scanHeight)
        val hits = mutableListOf<Int>()
        for (y in 0 until scanHeight) {
            var dark = 0
            val row = y * scanWidth
            for (x in 0 until scanWidth) {
                val color = pixels[row + x]
                if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 420) dark++
            }
            if (dark >= scanWidth * coverage) hits.add(top + y)
        }
        return hits.groupRuns(2)
    }

    private fun readGridColumn(api: TessBaseAPI, source: Bitmap, grid: GridColumn, words: List<W>, pageConfidence: Int, targetClass: String): GridRead {
        val rowRules = scanHorizontalRules(
            source, grid.tableLeft, grid.timeRight, grid.headerCenterY + 1, source.height, 0.42
        )
        val bodyRules = rowRules.filter { it > grid.headerCenterY }
        if (bodyRules.size < 3) return GridRead(ParsedSchedule(emptyList(), true, false), "Не удалось выделить строки таблицы")
        val bottom = bodyRules.last()
        val subjectWhitelist = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZabcdefghijklmnopqrstuvwxyzАБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯабвгдеёжзийклмнопрстуфхцчшщъыьэюя/.-"
        api.setVariable(TessBaseAPI.VAR_CHAR_WHITELIST, subjectWhitelist)
        val (day, dayText) = readGridDay(api, source, grid, bodyRules.first(), bottom)
        val timeStarts = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val times = words.mapNotNull { word ->
            val n = parseBell(word.t, timeStarts) ?: return@mapNotNull null
            TimeRow(n, word.r.top, word.r.left, word.r.right)
        }

        val lessons = mutableListOf<Lesson>()
        val uncertain = mutableSetOf<Int>()
        val unreadable = mutableListOf<Int>()
        val confidences = mutableListOf<Int>()
        val reviewLines = mutableListOf<String>()
        var fallbackNumber = 0
        bodyRules.zipWithNext().forEachIndexed { index, (lineTop, lineBottom) ->
            val rowTop = lineTop + 2
            val rowBottom = lineBottom - 2
            val rowHeight = rowBottom - rowTop
            if (rowHeight !in 14..120) return@forEachIndexed
            fallbackNumber = maxOf(fallbackNumber + 1, index + 1)
            val alignedTime = times.filter { it.top in lineTop until lineBottom }
                .minByOrNull { abs((it.top + 10) - (lineTop + lineBottom) / 2) }
            val n = alignedTime?.n ?: fallbackNumber
            if (n !in 1..11) return@forEachIndexed

            val left = grid.left + 2
            val right = grid.right - 2
            if (right - left < 24) return@forEachIndexed
            val crop = Bitmap.createBitmap(source, left, rowTop, right - left, rowHeight)
            val scale = (86f / rowHeight).coerceIn(1f, 3f)
            val enlarged = Bitmap.createScaledBitmap(crop, (crop.width * scale).roundToInt(), (crop.height * scale).roundToInt(), true)
            try {
                var bestText = ""
                var bestConfidence = 0
                var bestScore = Int.MIN_VALUE
                for (mode in listOf(TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK, TessBaseAPI.PageSegMode.PSM_AUTO)) {
                    api.setPageSegMode(mode)
                    api.setImage(enlarged)
                    val recognized = api.getUTF8Text().orEmpty().trim()
                    val cellWords = readWords(api)
                    val confidence = cellWords.map { it.confidence }.average().takeIf { it.isFinite() }?.roundToInt() ?: 0
                    val letters = recognized.count(Char::isLetter)
                    val score = letters * 100 + cellWords.size * 20 + confidence
                    if (score > bestScore) {
                        bestScore = score
                        bestText = if (recognized.isNotBlank()) recognized else cellText(cellWords)
                        bestConfidence = confidence
                    }
                }

                val lesson = cell(n, bestText)
                val ink = hasInk(source, Rect(left, rowTop, right, rowBottom))
                if (lesson != null) {
                    lessons.add(lesson)
                    confidences.add(bestConfidence)
                    if (bestConfidence < 42 || lesson.name.length <= 2) uncertain.add(n)
                    reviewLines.add("$n\t${bestText.replace('\n', ' ').trim()}")
                } else if (ink && !bestText.trim().startsWith("ПУ", true)) {
                    unreadable.add(n)
                    reviewLines.add("$n\t${bestText.replace('\n', ' ').trim().ifBlank { "[текст не прочитан]" }}")
                } else if (bestText.isNotBlank()) {
                    reviewLines.add("$n\t${bestText.replace('\n', ' ').trim()}")
                }
            } finally {
                enlarged.recycle()
                crop.recycle()
            }
        }

        val confidence = if (confidences.isEmpty()) pageConfidence else confidences.average().roundToInt()
        val block = ParsedBlock(lessons.sortedBy { it.n }, day, uncertain, unreadable.distinct(), confidence)
        val parsed = ParsedSchedule(
            blocks = if (lessons.isEmpty() && unreadable.isEmpty()) emptyList() else listOf(block),
            foundClass = true, foundTimes = times.isNotEmpty() || bodyRules.size >= 3,
            meanConfidence = confidence, strategy = "Таблица · $targetClass по отдельным ячейкам"
        )
        val raw = (listOfNotNull(dayText.takeIf { it.isNotBlank() }?.let { "День: $it" }) + reviewLines).joinToString("\n")
        return GridRead(parsed, raw)
    }

    private fun readGridDay(api: TessBaseAPI, source: Bitmap, grid: GridColumn, topLine: Int, bottomLine: Int): Pair<Int?, String> {
        val left = grid.tableLeft + 2
        val right = grid.periodLeft - 2
        val top = (topLine + 2).coerceAtLeast(0)
        val bottom = (bottomLine - 2).coerceAtMost(source.height)
        if (right - left < 20 || bottom - top < 32) return null to ""
        val strip = Bitmap.createBitmap(source, left, top, right - left, bottom - top)
        val detected = mutableListOf<Int>()
        val raw = mutableListOf<String>()
        try {
            for (rotation in listOf(90f, 270f)) {
                val rotated = Bitmap.createBitmap(strip, 0, 0, strip.width, strip.height, Matrix().apply { postRotate(rotation) }, true)
                try {
                    api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
                    api.setImage(rotated)
                    val text = api.getUTF8Text().orEmpty()
                    raw.add(text)
                    dayNumber(text)?.let(detected::add)
                    readWords(api).mapNotNull { dayNumber(it.t) }.forEach(detected::add)
                } finally { rotated.recycle() }
            }
        } finally { strip.recycle() }
        return detected.distinct().singleOrNull() to raw.filter { it.isNotBlank() }.joinToString(" ")
    }

    private fun hasInk(source: Bitmap, rect: Rect): Boolean {
        val left = rect.left.coerceIn(0, source.width - 1)
        val top = rect.top.coerceIn(0, source.height - 1)
        val right = rect.right.coerceIn(left + 1, source.width)
        val bottom = rect.bottom.coerceIn(top + 1, source.height)
        val width = right - left
        val height = bottom - top
        val pixels = IntArray(width * height)
        source.getPixels(pixels, 0, width, left, top, width, height)
        var dark = 0
        for (color in pixels) if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 420) dark++
        return dark >= maxOf(5.0, pixels.size * 0.002)
    }

    /** Reads rotated weekday labels from the narrow table column beside the lesson times. */
    private fun recoverVerticalDays(api: TessBaseAPI, source: Bitmap, words: List<W>): Pair<List<W>, String> {
        val byStart = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val rows = words.mapNotNull { word ->
            val n = parseBell(word.t, byStart) ?: return@mapNotNull null
            TimeRow(n, word.r.top, word.r.left, word.r.right)
        }
        val columns = mutableListOf<MutableList<TimeRow>>()
        rows.sortedBy { it.left }.forEach { row ->
            val column = columns.lastOrNull()
            val center = column?.map { it.left }?.average()
            if (column == null || center == null || abs(row.left - center) > source.width * 0.025) columns.add(mutableListOf(row))
            else column.add(row)
        }

        val found = mutableListOf<W>()
        val raw = mutableListOf<String>()
        columns.forEach { column ->
            val ordered = column.sortedBy { it.top }
            val blocks = mutableListOf<MutableList<TimeRow>>()
            ordered.forEach { row ->
                val block = blocks.lastOrNull()
                if (block == null || row.n <= block.last().n) blocks.add(mutableListOf(row)) else block.add(row)
            }
            blocks.forEach blockLoop@{ block ->
                val timeLeft = block.minOf { it.left }
                val top = (block.first().top - 12).coerceAtLeast(0)
                val last = block.last()
                val lastGap = block.getOrNull(block.lastIndex - 1)?.let { last.top - it.top } ?: 90
                val bottom = (last.top + maxOf(48, lastGap)).coerceAtMost(source.height)
                if (bottom - top < 32) return@blockLoop

                val scanLeft = (timeLeft - (source.width * 0.18).roundToInt()).coerceAtLeast(0)
                val scanRight = timeLeft.coerceAtMost(source.width)
                val scanWidth = scanRight - scanLeft
                val scanHeight = bottom - top
                if (scanWidth < 30) return@blockLoop
                val pixels = IntArray(scanWidth * scanHeight)
                source.getPixels(pixels, 0, scanWidth, scanLeft, top, scanWidth, scanHeight)
                val vertical = mutableListOf<Int>()
                for (x in 0 until scanWidth) {
                    var dark = 0
                    for (y in 0 until scanHeight) {
                        val color = pixels[y * scanWidth + x]
                        if (((color shr 16) and 0xFF) + ((color shr 8) and 0xFF) + (color and 0xFF) < 330) dark++
                    }
                    if (dark >= scanHeight * 0.52) vertical.add(scanLeft + x)
                }
                val borders = vertical.groupRuns(2).filter { it < timeLeft - 2 }
                if (borders.size < 3) return@blockLoop
                val dayLeft = borders[borders.lastIndex - 2] + 3
                val dayRight = borders[borders.lastIndex - 1] - 3
                if (dayRight - dayLeft < 24) return@blockLoop

                val strip = Bitmap.createBitmap(source, dayLeft, top, dayRight - dayLeft, scanHeight)
                try {
                    for (rotation in listOf(90f, 270f)) {
                        val rotated = Bitmap.createBitmap(strip, 0, 0, strip.width, strip.height, Matrix().apply { postRotate(rotation) }, true)
                        try {
                            api.setPageSegMode(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE)
                            api.setImage(rotated)
                            raw.add(api.getUTF8Text().orEmpty())
                            readWords(api).forEach { local ->
                                if (dayNumber(local.t) != null) {
                                    val mapped = if (rotation == 90f) {
                                        Rect(
                                            dayLeft + local.r.top, top + strip.height - local.r.right,
                                            dayLeft + local.r.bottom, top + strip.height - local.r.left
                                        )
                                    } else {
                                        Rect(
                                            dayLeft + strip.width - local.r.bottom, top + local.r.left,
                                            dayLeft + strip.width - local.r.top, top + local.r.right
                                        )
                                    }
                                    found.add(local.copy(r = mapped))
                                }
                            }
                        } finally { rotated.recycle() }
                    }
                } finally { strip.recycle() }
            }
        }
        return found to raw.filter { it.isNotBlank() }.joinToString("\n")
    }

    /** Re-reads only the class-heading strip when the full-page pass misses short labels like 9A. */
    private fun recoverClassHeaders(api: TessBaseAPI, source: Bitmap, words: List<W>, targetClass: String): Pair<List<W>, String> {
        val byStart = BELLS.entries.associate { hmt(it.value.first) to it.key }
        val rows = words.mapNotNull { word ->
            val n = parseBell(word.t, byStart) ?: return@mapNotNull null
            TimeRow(n, word.r.top, word.r.left, word.r.right)
        }
        if (rows.isEmpty()) return emptyList<W>() to ""
        val columns = mutableListOf<MutableList<TimeRow>>()
        rows.sortedBy { it.left }.forEach { row ->
            val column = columns.lastOrNull()
            val center = column?.map { it.left }?.average()
            if (column == null || center == null || abs(row.left - center) > source.width * 0.025) columns.add(mutableListOf(row))
            else column.add(row)
        }

        val recovered = mutableListOf<W>()
        val rawParts = mutableListOf<String>()
        val whitelist = "0123456789ABCDEFGHIJKLMNOPQRSTUVWXYZАБВГДЕЁЖЗИЙКЛМНОПРСТУФХЦЧШЩЪЫЬЭЮЯ"
        api.setVariable(TessBaseAPI.VAR_CHAR_WHITELIST, whitelist)
        columns.forEachIndexed { columnIndex, column ->
            val nextColumnLeft = columns.getOrNull(columnIndex + 1)?.minOf { it.left } ?: source.width
            val ordered = column.sortedBy { it.top }
            val runStarts = ordered.filterIndexed { index, row -> index == 0 || row.n <= ordered[index - 1].n }
            runStarts.forEach cropLoop@{ first ->
                val (cellWords, cellText) = readClassHeaderCells(api, source, first.top, targetClass)
                if (cellText.isNotBlank()) rawParts.add(cellText)
                cellWords.forEach { word ->
                    if (recovered.none { norm(it.t) == norm(word.t) && abs(it.r.centerX() - word.r.centerX()) < maxOf(8, word.r.width()) && abs(it.r.centerY() - word.r.centerY()) < maxOf(8, word.r.height()) }) {
                        recovered.add(word)
                    }
                }
                val cropLeft = column.minOf { it.left }.coerceAtLeast(0)
                val cropRight = nextColumnLeft.coerceAtMost(source.width)
                val cropHeight = maxOf(120, (source.width * 0.065).roundToInt())
                val cropTop = (first.top - cropHeight).coerceAtLeast(0)
                val cropBottom = (first.top + 10).coerceAtMost(source.height)
                if (cropRight - cropLeft < 20 || cropBottom - cropTop < 20) return@cropLoop
                val crop = Bitmap.createBitmap(source, cropLeft, cropTop, cropRight - cropLeft, cropBottom - cropTop)
                try {
                    for (mode in listOf(TessBaseAPI.PageSegMode.PSM_SINGLE_LINE, TessBaseAPI.PageSegMode.PSM_SPARSE_TEXT)) {
                        api.setPageSegMode(mode)
                        api.setImage(crop)
                        rawParts.add(api.getUTF8Text().orEmpty())
                        readWords(api).forEach { local ->
                            val rect = Rect(local.r).apply { offset(cropLeft, cropTop) }
                            val duplicate = recovered.any { existing ->
                                norm(existing.t) == norm(local.t) && abs(existing.r.centerX() - rect.centerX()) < maxOf(8, rect.width()) &&
                                    abs(existing.r.centerY() - rect.centerY()) < maxOf(8, rect.height())
                            }
                            if (!duplicate) recovered.add(local.copy(r = rect))
                        }
                    }
                } finally { crop.recycle() }
            }
        }
        return recovered to rawParts.filter { it.isNotBlank() }.joinToString("\n")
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
        val marginLeft = timeColumnLeft - (imageWidth * 0.18).toInt()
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
