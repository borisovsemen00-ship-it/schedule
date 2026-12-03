package com.example.schedule

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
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
fun ImportScreen(d: Data, onChange: (Data) -> Unit, onDone: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var cls by remember { mutableStateOf("9А") }
    var status by remember { mutableStateOf("Выбери фото расписания. Лучше чёткий скриншот или фото без бликов.") }
    var blocks by remember { mutableStateOf<List<List<Lesson>>>(emptyList()) }
    var days by remember { mutableStateOf<List<Int>>(emptyList()) }
    var replaceMode by remember { mutableStateOf(false) }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var rawText by remember { mutableStateOf("") }
    var showRaw by remember { mutableStateOf(false) }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.GetContent()) { uri: Uri? ->
        if (uri != null) {
            status = "Распознаю… может занять до минуты"
            blocks = emptyList()
            scope.launch {
                try {
                    val (res, raw) = withContext(Dispatchers.Default) {
                        val bm = Ocr.loadBitmap(ctx, uri)
                        val ws = Ocr.words(ctx, bm)
                        Ocr.parse(ws, cls, bm.width) to ws.joinToString(" ") { it.t }
                    }
                    blocks = res
                    rawText = raw
                    days = res.indices.map { minOf(it + 1, 5) }
                    status = if (res.isEmpty()) "Не нашёл время уроков (слов: ${raw.split(" ").size}). Сделай фото чётче или обрежь до колонок времени и своего класса."
                    else "Найдено дней: ${res.size}. Проверь и примени, неточности поправишь в редакторе."
                } catch (e: Throwable) { status = "Ошибка: ${e.message}" }
            }
        }
    }

    LazyColumn(Modifier.fillMaxSize().padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            OutlinedTextField(cls, { cls = it }, label = { Text("Твой класс") }, singleLine = true, modifier = Modifier.fillMaxWidth())
        }
        item { Button({ pick.launch("image/*") }, Modifier.fillMaxWidth()) { Text("📷 Выбрать фото расписания") } }
        item { Text(status, fontSize = 13.sp, color = Color.Gray) }
        if (rawText.isNotEmpty()) item {
            Column {
                TextButton({ showRaw = !showRaw }) { Text(if (showRaw) "Скрыть прочитанный текст" else "Показать, что прочитал") }
                if (showRaw) Text(rawText.take(1500), fontSize = 11.sp, color = Color.Gray)
            }
        }
        if (blocks.isNotEmpty()) {
            item {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(!replaceMode, { replaceMode = false }, label = { Text("В основное") })
                    FilterChip(replaceMode, { replaceMode = true }, label = { Text("Замена на дату") })
                }
            }
            if (replaceMode) item {
                OutlinedButton({ showPicker = true }) {
                    Text(date?.let { "${it.dayOfMonth}.${it.monthValue}" } ?: "Выбрать дату")
                }
            }
            itemsIndexed(blocks) { i, b ->
                if (!replaceMode || i == 0) Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(12.dp)) {
                        if (!replaceMode) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                            for (k in 1..5) FilterChip(days.getOrNull(i) == k, {
                                days = days.toMutableList().also { l -> l[i] = k }
                            }, label = { Text(DAYS[k - 1]) })
                        }
                        b.forEach { Text("${it.n}. ${it.name} ${it.room}", fontSize = 14.sp) }
                    }
                }
            }
            item {
                Button({
                    if (replaceMode) {
                        val dt = date
                        if (dt == null) status = "Сначала выбери дату"
                        else { onChange(d.copy(ov = d.ov + (dt.toString() to blocks[0]))); onDone() }
                    } else {
                        var nb = d.base
                        blocks.forEachIndexed { i, b -> nb = nb + (days[i] to b) }
                        onChange(d.copy(base = nb)); onDone()
                    }
                }, Modifier.fillMaxWidth()) { Text("Применить") }
            }
        }
    }
    if (showPicker) {
        val st = rememberDatePickerState()
        DatePickerDialog(
            onDismissRequest = { showPicker = false },
            confirmButton = {
                TextButton({
                    st.selectedDateMillis?.let { date = Instant.ofEpochMilli(it).atZone(ZoneOffset.UTC).toLocalDate() }
                    showPicker = false
                }) { Text("OK") }
            }
        ) { DatePicker(st) }
    }
}
