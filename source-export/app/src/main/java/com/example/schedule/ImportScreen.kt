package com.example.schedule

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneOffset

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportScreen(
    d: Data,
    onChange: (Data) -> Unit,
    onDone: () -> Unit,
    sharedUri: Uri? = null,
    onSharedUriHandled: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cls by remember { mutableStateOf("9А") }
    var status by remember { mutableStateOf("Выбери фото или отправь его в NEXT LESSON через меню «Поделиться».") }
    var blocks by remember { mutableStateOf<List<ParsedBlock>>(emptyList()) }
    var replaceMode by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var rawText by remember { mutableStateOf("") }
    var showRaw by remember { mutableStateOf(false) }
    var ocrConfidence by remember { mutableStateOf(0) }
    var ocrStrategy by remember { mutableStateOf("") }
    var editing by remember { mutableStateOf<Pair<Int, Int>?>(null) }
    var isWorking by remember { mutableStateOf(false) }

    fun recognize(uri: Uri) {
        status = "Улучшаю фото и проверяю несколько вариантов распознавания…"
        blocks = emptyList()
        isWorking = true
        scope.launch {
            try {
                val parsed = withContext(Dispatchers.IO) {
                    val bm = Ocr.loadBitmap(ctx, uri)
                    try { Ocr.recognize(ctx, bm, cls) } finally { bm.recycle() }
                }
                rawText = parsed.rawText
                blocks = parsed.blocks
                ocrConfidence = parsed.meanConfidence
                ocrStrategy = parsed.strategy
                status = when {
                    !parsed.foundTimes -> "Не нашёл время уроков. Попробуй более чёткое фото."
                    !parsed.foundClass -> "Не нашёл точный заголовок класса «$cls». Импорт остановлен, чтобы не захватить соседний класс."
                    parsed.blocks.isEmpty() -> "Заголовок «$cls» найден, но уроки в его колонке не удалось уверенно прочитать. Проверь фото или внеси расписание вручную."
                    else -> "Найдено блоков: ${parsed.blocks.size}. Сверь предметы и назначь день перед сохранением."
                }
            } catch (e: Throwable) {
                status = "Не удалось прочитать фото: ${e.message ?: "неизвестная ошибка"}"
            } finally {
                isWorking = false
            }
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        if (uri != null) recognize(uri)
    }
    LaunchedEffect(sharedUri) {
        if (sharedUri != null) {
            recognize(sharedUri)
            onSharedUriHandled()
        }
    }

    LazyColumn(
        Modifier.fillMaxSize().padding(horizontal = 16.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(24.dp))
                    .background(Brush.linearGradient(listOf(Color(0xFF422536), MaterialTheme.colorScheme.surface)))
                    .border(1.dp, Color.White.copy(alpha = .07f), RoundedCornerShape(24.dp))
                    .padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Text("УМНЫЙ ИМПОРТ", fontSize = 10.sp, letterSpacing = 1.8.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("Импорт расписания", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Распознавание найдёт таблицу, класс и уроки. Перед сохранением ты сможешь всё проверить.", color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
            }
        }
        item {
            OutlinedTextField(
                value = cls, onValueChange = { cls = it }, label = { Text("Класс") },
                supportingText = { Text("Поддерживаются варианты 9А, 9A, 9 А и 9-А") },
                singleLine = true, modifier = Modifier.fillMaxWidth()
            )
        }
        item {
            Button(
                onClick = { pick.launch("image/*") }, modifier = Modifier.fillMaxWidth().height(54.dp),
                enabled = !isWorking, shape = RoundedCornerShape(18.dp),
                colors = ButtonDefaults.buttonColors(containerColor = MaterialTheme.colorScheme.primary, contentColor = MaterialTheme.colorScheme.onPrimary)
            ) {
                Text(if (isWorking) "Распознаю расписание…" else "Выбрать фото расписания", fontWeight = FontWeight.Bold)
            }
        }
        if (isWorking) item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Проверяю заголовки классов и строки уроков", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item {
            val isError = status.startsWith("Не") || status.startsWith("Ошибка")
            Card(
                Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp),
                colors = CardDefaults.cardColors(containerColor = if (isError) MaterialTheme.colorScheme.error.copy(alpha = .10f) else MaterialTheme.colorScheme.surfaceVariant.copy(alpha = .7f))
            ) {
                Text(status, Modifier.padding(14.dp), fontSize = 13.sp,
                    color = if (isError) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (ocrStrategy.isNotEmpty()) item {
            Card(shape = RoundedCornerShape(18.dp), colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface)) {
                Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("КАЧЕСТВО РАСПОЗНАВАНИЯ", fontSize = 10.sp, letterSpacing = 1.2.sp, fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                    Text(ocrStrategy, fontSize = 13.sp)
                    Text("Средняя оценка Tesseract: $ocrConfidence из 100", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (ocrConfidence < 50) Text("Распознавание неуверенное. Проверь каждый урок, особенно строки с пометкой.", fontSize = 12.sp, color = MaterialTheme.colorScheme.error)
                }
            }
        }
        if (rawText.isNotEmpty()) item {
            Column {
                TextButton(onClick = { showRaw = !showRaw }) { Text(if (showRaw) "Скрыть распознанный текст" else "Показать распознанный текст") }
                if (showRaw) Text(rawText.take(1800), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        if (blocks.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = !replaceMode, onClick = { replaceMode = false }, label = { Text("Основное") })
                    FilterChip(selected = replaceMode, onClick = { replaceMode = true }, label = { Text("Замена на дату") })
                }
            }
            if (replaceMode) item {
                OutlinedButton(onClick = { showPicker = true }, modifier = Modifier.fillMaxWidth()) {
                    Text(date?.let { "Дата замены: ${it.dayOfMonth}.${it.monthValue}.${it.year}" } ?: "Выбрать дату замены")
                }
                Text("Для замены будет использован первый распознанный блок.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            itemsIndexed(blocks) { blockIndex, block ->
                if (!replaceMode || blockIndex == 0) {
                    Card(Modifier.fillMaxWidth(), shape = RoundedCornerShape(18.dp)) {
                        Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                Column(Modifier.weight(1f)) {
                                    Text("Блок ${blockIndex + 1}", style = MaterialTheme.typography.titleMedium)
                                    Text("Уверенность OCR: ${block.confidence}/100", fontSize = 12.sp, color = if (block.confidence < 50) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                                TextButton(onClick = { blocks = blocks.filterIndexed { index, _ -> index != blockIndex } }) { Text("Удалить блок") }
                            }
                            Text("День недели", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                                (1..7).forEach { day ->
                                    FilterChip(
                                        selected = block.detectedDay == day,
                                        onClick = { blocks = blocks.toMutableList().also { it[blockIndex] = block.copy(detectedDay = day) } },
                                        label = { Text(DAYS[day - 1]) }
                                    )
                                }
                            }
                            if (block.detectedDay == null) {
                                Text("День не распознан — выбери его вручную.", color = MaterialTheme.colorScheme.error, fontSize = 12.sp)
                            } else {
                                Text("Распознано: ${DAYS_FULL[block.detectedDay - 1]}. Нажми другой день, если нужно исправить.", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            HorizontalDivider()
                            block.lessons.forEachIndexed { lessonIndex, lesson ->
                                Row(
                                    Modifier.fillMaxWidth().clickable { editing = blockIndex to lessonIndex }.padding(vertical = 5.dp),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Column(Modifier.weight(1f)) {
                                        Text(
                                            "${lesson.n}. ${lesson.name.ifBlank { "Предмет не распознан" }}",
                                            style = MaterialTheme.typography.bodyLarge,
                                            color = if (lesson.name.isBlank() || lesson.n in block.uncertainLessons) MaterialTheme.colorScheme.error else MaterialTheme.colorScheme.onSurface
                                        )
                                        Text(if (lesson.room.isBlank()) "Кабинет не распознан" else "Каб. ${lesson.room}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                        if (lesson.n in block.uncertainLessons) Text("Проверь распознанное название", fontSize = 11.sp, color = MaterialTheme.colorScheme.error)
                                    }
                                    Text("Изменить", color = MaterialTheme.colorScheme.primary, fontSize = 12.sp)
                                }
                            }
                            block.unreadableLessons.forEach { lessonNumber ->
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Text("Урок $lessonNumber: текст не распознан", Modifier.weight(1f), color = MaterialTheme.colorScheme.error, fontSize = 13.sp)
                                    TextButton(onClick = {
                                        blocks = blocks.toMutableList().also { list ->
                                            val current = list[blockIndex]
                                            val added = current.lessons + Lesson(lessonNumber, "", "")
                                            list[blockIndex] = current.copy(lessons = added, unreadableLessons = current.unreadableLessons - lessonNumber)
                                            editing = blockIndex to added.lastIndex
                                        }
                                    }) { Text("Внести") }
                                }
                            }
                        }
                    }
                }
            }
            item {
                val missingDays = blocks.any { it.detectedDay == null }
                val duplicateDays = blocks.mapNotNull { it.detectedDay }.groupingBy { it }.eachCount().filterValues { it > 1 }.keys
                val incomplete = blocks.any { block -> block.lessons.isEmpty() || block.lessons.any { it.name.isBlank() } }
                if (missingDays) Text("Назначь день каждому блоку.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 6.dp))
                if (duplicateDays.isNotEmpty() && !replaceMode) Text("Есть несколько блоков на один день: ${duplicateDays.joinToString { DAYS[it - 1] }}. Проверь, прежде чем сохранять.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 6.dp))
                if (incomplete) Text("Исправь или удали все строки без предмета перед сохранением.", color = MaterialTheme.colorScheme.error, modifier = Modifier.padding(bottom = 6.dp))
                Button(
                    onClick = {
                        if (incomplete) status = "Сначала исправь строки без распознанного предмета."
                        else if (blocks.any { it.detectedDay == null }) status = "Сначала назначь день каждому блоку."
                        else if (replaceMode && date == null) status = "Сначала выбери дату замены."
                        else if (!replaceMode && duplicateDays.isNotEmpty()) status = "У блоков повторяются дни. Исправь назначение перед сохранением."
                        else if (replaceMode) {
                            val day = date!!
                            onChange(d.copy(ov = d.ov + (day.toString() to blocks.first().lessons)))
                            onDone()
                        } else {
                            val imported = blocks.associate { it.detectedDay!! to it.lessons }
                            onChange(d.copy(base = d.base + imported))
                            onDone()
                        }
                    }, modifier = Modifier.fillMaxWidth(), enabled = blocks.isNotEmpty() && !incomplete
                ) { Text("Проверить и сохранить") }
            }
        }
    }

    editing?.let { (bi, li) ->
        val lesson = blocks.getOrNull(bi)?.lessons?.getOrNull(li)
        if (lesson != null) {
            var n by remember(lesson) { mutableStateOf(lesson.n.toString()) }
            var name by remember(lesson) { mutableStateOf(lesson.name) }
            var room by remember(lesson) { mutableStateOf(lesson.room) }
            AlertDialog(
                onDismissRequest = { editing = null },
                title = { Text("Изменить урок") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(n, { n = it.filter(Char::isDigit).take(2) }, label = { Text("Номер урока") }, singleLine = true)
                        OutlinedTextField(name, { name = it }, label = { Text("Предмет") }, singleLine = true)
                        OutlinedTextField(room, { room = it }, label = { Text("Кабинет") }, singleLine = true)
                    }
                },
                confirmButton = {
                    TextButton(onClick = {
                        val num = n.toIntOrNull()
                        if (num != null && num in 1..11 && name.isNotBlank()) {
                            blocks = blocks.toMutableList().also { list ->
                                val b = list[bi]
                                list[bi] = b.copy(
                                    lessons = b.lessons.toMutableList().also { it[li] = Lesson(num, name.trim(), room.trim()) },
                                    uncertainLessons = b.uncertainLessons - num,
                                    unreadableLessons = b.unreadableLessons - num
                                )
                            }
                            editing = null
                        }
                    }) { Text("Сохранить") }
                },
                dismissButton = {
                    Row {
                        TextButton(onClick = {
                            blocks = blocks.toMutableList().also { list ->
                                val b = list[bi]
                                val remaining = b.lessons.filterIndexed { index, _ -> index != li }
                                if (remaining.isEmpty()) list.removeAt(bi) else list[bi] = b.copy(lessons = remaining, uncertainLessons = b.uncertainLessons - lesson.n)
                            }
                            editing = null
                        }) { Text("Удалить") }
                        TextButton(onClick = { editing = null }) { Text("Отмена") }
                    }
                }
            )
        }
    }

    if (showPicker) {
        val picker = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton(onClick = {
                    picker.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    showPicker = false
                }) { Text("Готово") }
            }
        ) { DatePicker(picker) }
    }
}
