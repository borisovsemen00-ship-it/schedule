package com.example.schedule

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay
import java.time.*

class MainActivity : ComponentActivity() {
    private var sharedImage by mutableStateOf<Uri?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        sharedImage = imageFrom(intent)
        setContent { App(sharedImage) { sharedImage = null } }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        sharedImage = imageFrom(intent)
    }

    private fun imageFrom(intent: Intent?): Uri? {
        if (intent?.action != Intent.ACTION_SEND || intent.type?.startsWith("image/") != true) return null
        @Suppress("DEPRECATION")
        val extra = intent.getParcelableExtra<Uri>(Intent.EXTRA_STREAM)
        return extra ?: intent.clipData?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.uri
    }
}

private val PALETTE = listOf(0xFFF19AB4, 0xFFE783A3, 0xFFF4ADC0, 0xFFD66E91, 0xFFF3C0CE)
fun colorOf(name: String) = Color(PALETTE[Math.floorMod(name.hashCode(), PALETTE.size)])

@Composable
fun AppTheme(content: @Composable () -> Unit) = MaterialTheme(
    colorScheme = darkColorScheme(
        primary = Color(0xFFF19AB4), onPrimary = Color(0xFF32121F),
        secondary = Color(0xFFD887A1), onSecondary = Color(0xFF32121F),
        background = Color(0xFF160D13), surface = Color(0xFF21151D),
        surfaceVariant = Color(0xFF30202A), onSurface = Color(0xFFFFF5F8), onBackground = Color(0xFFFFF5F8),
        onSurfaceVariant = Color(0xFFC9AAB6), error = Color(0xFFFF9EAA), outline = Color(0xFF76515F)
    ),
    content = content
)

@Composable
fun App(sharedUri: Uri? = null, onSharedUriHandled: () -> Unit = {}) {
    val ctx = LocalContext.current
    var d by remember { mutableStateOf(Store.load(ctx)) }
    var tab by remember { mutableStateOf(0) }
    val change = { nd: Data -> d = nd; Store.save(ctx, nd); ScheduleWidget.refresh(ctx) }
    LaunchedEffect(Unit) { ScheduleWidget.refresh(ctx) }
    LaunchedEffect(sharedUri) { if (sharedUri != null) tab = 2 }
    AppTheme {
        Scaffold(
            containerColor = MaterialTheme.colorScheme.background,
            bottomBar = {
                NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
                    NavigationBarItem(tab == 0, { tab = 0 }, icon = { Text("📅") }, label = { Text("Сегодня") }, colors = navColors())
                    NavigationBarItem(tab == 1, { tab = 1 }, icon = { Text("✏️") }, label = { Text("Редактор") }, colors = navColors())
                    NavigationBarItem(tab == 2, { tab = 2 }, icon = { Text("📷") }, label = { Text("Фото") }, colors = navColors())
                }
            }
        ) { p ->
            Box(Modifier.padding(p)) { when (tab) {
                    0 -> TodayScreen(d)
                    1 -> EditScreen(d, change)
                    else -> ImportScreen(d, change, { tab = 1 }, sharedUri, onSharedUriHandled)
                } }
        }
    }
}

@Composable
private fun navColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = MaterialTheme.colorScheme.onPrimary,
    selectedTextColor = MaterialTheme.colorScheme.primary,
    indicatorColor = MaterialTheme.colorScheme.primary,
    unselectedIconColor = MaterialTheme.colorScheme.onSurfaceVariant,
    unselectedTextColor = MaterialTheme.colorScheme.onSurfaceVariant
)

@Composable
fun LessonCard(s: Lesson, active: Boolean, modifier: Modifier = Modifier) {
    val c = colorOf(s.name)
    val (st, en) = BELLS[s.n] ?: (LocalTime.MIN to LocalTime.MIN)
    Row(
        modifier.fillMaxWidth().clip(RoundedCornerShape(18.dp))
            .background(if (active) c.copy(alpha = .25f) else MaterialTheme.colorScheme.surface).padding(14.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(Modifier.width(5.dp).height(40.dp).clip(RoundedCornerShape(3.dp)).background(c))
        Spacer(Modifier.width(12.dp))
        Column(Modifier.weight(1f)) {
            Text(s.name, fontWeight = FontWeight.SemiBold, fontSize = 16.sp)
            Text("${s.n} урок · каб. ${s.room}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Text("${hmt(st)}–${hmt(en)}", fontSize = 13.sp, color = c)
    }
}

@Composable
fun TimelineRow(s: Slot, now: LocalDateTime) {
    val c = colorOf(s.l.name)
    val done = !now.isBefore(s.end)
    val active = !now.isBefore(s.start) && now.isBefore(s.end)
    Row(Modifier.fillMaxWidth().alpha(if (done) .4f else 1f), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.width(50.dp)) {
            Text(hm(s.start), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
            Text(hm(s.end), fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        Box(Modifier.size(10.dp).clip(CircleShape).background(c))
        Spacer(Modifier.width(10.dp))
        Row(
            Modifier.weight(1f).clip(RoundedCornerShape(16.dp))
                .background(if (active) c.copy(alpha = .28f) else MaterialTheme.colorScheme.surface)
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(Modifier.weight(1f)) {
                Text(s.l.name, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                Text("${s.l.n} урок" + if (done) " · прошёл" else "", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Text(s.l.room, color = c, fontWeight = FontWeight.Bold, fontSize = 15.sp)
        }
    }
}

@Composable
fun TodayScreen(d: Data) {
    var now by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) { while (true) { now = LocalDateTime.now(); delay(10000) } }
    val date = now.toLocalDate()
    val all = slots(d, date, 8)
    val todaySlots = all.filter { it.start.toLocalDate() == date }
    val cur = all.firstOrNull { !now.isBefore(it.start) && now.isBefore(it.end) }
    val fut = all.filter { it.start.isAfter(now) }
    val next = fut.firstOrNull()
    val w = widgetState(d, now)
    val replaced = d.ov.containsKey(date.toString())
    val tomorrow = slots(d, date.plusDays(1), 1)

    LazyColumn(Modifier.fillMaxSize().padding(horizontal = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Column(Modifier.padding(top = 20.dp, bottom = 4.dp)) {
                Text(DAYS_FULL[date.dayOfWeek.value - 1].uppercase(), fontSize = 12.sp, letterSpacing = 2.sp,
                    fontWeight = FontWeight.Bold, color = MaterialTheme.colorScheme.primary)
                Text("${date.dayOfMonth} ${MONTHS[date.monthValue - 1]}", fontSize = 36.sp, fontWeight = FontWeight.ExtraBold)
                Text(
                    if (todaySlots.isEmpty()) "Сегодня уроков нет 🎉"
                    else "Уроков: ${todaySlots.size} · ${hm(todaySlots.first().start)}–${hm(todaySlots.last().end)}" + if (replaced) " · замена" else "",
                    fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        item {
            Column(
                Modifier.fillMaxWidth().clip(RoundedCornerShape(28.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .padding(20.dp)
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.clip(RoundedCornerShape(50)).background(Color.White.copy(alpha = .16f)).padding(horizontal = 10.dp, vertical = 4.dp)) {
                        Text(w.label, fontSize = 11.sp, fontWeight = FontWeight.Bold, letterSpacing = 1.sp)
                    }
                    Spacer(Modifier.weight(1f))
                    if (cur != null) Text(mins(Duration.between(now, cur.end).toMinutes() + 1), fontSize = 20.sp, fontWeight = FontWeight.Bold)
                    else if (next != null && next.start.toLocalDate() == date)
                        Text("через " + mins(Duration.between(now, next.start).toMinutes() + 1), fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.height(14.dp))
                Text(
                    when {
                        cur != null -> cur.l.name
                        w.label == "ПЕРЕМЕНА" -> "Перемена"
                        w.label == "СКОРО УРОКИ" -> "Скоро уроки"
                        else -> "На сегодня всё"
                    }, fontSize = 28.sp, fontWeight = FontWeight.ExtraBold
                )
                if (cur != null) {
                    Text("каб. ${cur.l.room} · ${hm(cur.start)}–${hm(cur.end)}", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    val total = Duration.between(cur.start, cur.end).seconds.toFloat()
                    val gone = Duration.between(cur.start, now).seconds.toFloat()
                    Spacer(Modifier.height(12.dp))
                    LinearProgressIndicator(progress = { (gone / total).coerceIn(0f, 1f) }, modifier = Modifier.fillMaxWidth(), color = Color.White, trackColor = Color.White.copy(alpha = .2f))
                }
                if (next != null) {
                    Spacer(Modifier.height(16.dp))
                    Box(Modifier.fillMaxWidth().height(1.dp).background(Color.White.copy(alpha = .12f)))
                    Spacer(Modifier.height(12.dp))
                    Text("СЛЕДУЮЩИЙ УРОК", fontSize = 10.sp, letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.primary, fontWeight = FontWeight.Bold)
                    Text(next.l.name, fontSize = 19.sp, fontWeight = FontWeight.Bold)
                    Text(
                        (if (next.start.toLocalDate() == date) "" else DAYS_FULL[next.start.dayOfWeek.value - 1] + ", ") +
                            "${hm(next.start)} · каб. ${next.l.room}",
                        fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
        }
        if (todaySlots.isNotEmpty()) item { Text("РАСПИСАНИЕ НА СЕГОДНЯ", fontSize = 11.sp, letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold, modifier = Modifier.padding(top = 6.dp)) }
        items(todaySlots) { TimelineRow(it, now) }
        if (tomorrow.isNotEmpty()) item {
            val t = date.plusDays(1)
            Column(Modifier.fillMaxWidth().padding(top = 6.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surface).padding(14.dp)) {
                Text("ЗАВТРА · " + DAYS_FULL[t.dayOfWeek.value - 1].uppercase(), fontSize = 10.sp, letterSpacing = 1.5.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, fontWeight = FontWeight.Bold)
                Text("Уроков: ${tomorrow.size} · начало в ${hm(tomorrow.first().start)}", fontSize = 14.sp)
                Text("Первый: ${tomorrow.first().l.name}, каб. ${tomorrow.first().l.room}", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
        item { Text("NEXT LESSON · расписание", fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(vertical = 16.dp)) }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditScreen(d: Data, onChange: (Data) -> Unit) {
    var dow by remember { mutableStateOf(minOf(LocalDate.now().dayOfWeek.value, 5)) }
    var date by remember { mutableStateOf<LocalDate?>(null) }
    var showPicker by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf<Lesson?>(null) }
    var isNew by remember { mutableStateOf(false) }
    val dt = date
    val list = (if (dt != null) lessonsOn(d, dt) else d.base[dow].orEmpty()).sortedBy { it.n }
    fun save(l: List<Lesson>) {
        val s = l.sortedBy { it.n }
        onChange(if (dt != null) d.copy(ov = d.ov + (dt.toString() to s)) else d.copy(base = d.base + (dow to s)))
    }
    Column(Modifier.fillMaxSize().padding(16.dp)) {
        Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            for (i in 1..5) FilterChip(dt == null && dow == i, { date = null; dow = i }, label = { Text(DAYS[i - 1]) })
            FilterChip(dt != null, { showPicker = true },
                label = { Text(dt?.let { "${it.dayOfMonth}.${it.monthValue}" } ?: "Замена на дату") })
        }
        Spacer(Modifier.height(8.dp))
        if (dt != null) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text("Замена только на эту дату. Основное расписание не меняется.", Modifier.weight(1f), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (d.ov.containsKey(dt.toString())) TextButton({ onChange(d.copy(ov = d.ov - dt.toString())) }) { Text("Сбросить") }
            }
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            items(list) { l -> LessonCard(l, false, Modifier.clickable { editing = l; isNew = false }) }
        }
        Button({
            editing = Lesson((list.maxOfOrNull { it.n } ?: 0) + 1, "", ""); isNew = true
        }, Modifier.fillMaxWidth()) { Text("＋ Добавить урок") }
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
    editing?.let { e ->
        var n by remember(e) { mutableStateOf(e.n.toString()) }
        var name by remember(e) { mutableStateOf(e.name) }
        var room by remember(e) { mutableStateOf(e.room) }
        AlertDialog(
            onDismissRequest = { editing = null },
            title = { Text(if (isNew) "Новый урок" else "Урок") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(n, { v -> n = v.filter { ch -> ch.isDigit() } }, label = { Text("Номер урока (1–11)") }, singleLine = true)
                    OutlinedTextField(name, { v -> name = v }, label = { Text("Предмет") }, singleLine = true)
                    OutlinedTextField(room, { v -> room = v }, label = { Text("Кабинет") }, singleLine = true)
                }
            },
            confirmButton = {
                TextButton({
                    val num = n.toIntOrNull() ?: e.n
                    if (num in 1..11 && name.isNotBlank()) {
                        save(list.filter { it !== e } + Lesson(num, name.trim(), room.trim())); editing = null
                    }
                }) { Text("Сохранить") }
            },
            dismissButton = {
                Row {
                    if (!isNew) TextButton({ save(list.filter { it !== e }); editing = null }) { Text("Удалить") }
                    TextButton({ editing = null }) { Text("Отмена") }
                }
            }
        )
    }
}
