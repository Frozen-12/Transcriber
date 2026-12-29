package com.frozen12.transcriber.ui

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.AiSummary
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
import com.frozen12.transcriber.recorder.RecorderService
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

@Composable
fun TranscriberApp(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
    val rid = state.resultItemId
    val resultItem = if (rid != null) state.items.firstOrNull { it.id == rid } else null
    when {
        resultItem != null -> ResultScreen(vm, state, resultItem)
        state.importOpen -> ImportScreen(vm, state)
        state.showSettings -> SettingsScreen(vm, state)
        else -> MainScreen(vm, state, onPickFiles)
    }
    if (rid != null && resultItem == null) {
        LaunchedEffect(rid) { vm.closeResult() }
    }
}

// ---------- общие элементы ----------

@Composable
private fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Palette.panel,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, Palette.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 14.dp, vertical = 12.dp)) {
            if (title != null) {
                Text(
                    title.uppercase(),
                    color = Palette.muted,
                    fontSize = 11.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(bottom = 8.dp),
                )
            }
            content()
        }
    }
}

@Composable
private fun ChoiceRow(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    badgeColor: Color = Palette.muted,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        color = if (selected) Palette.panel2 else Palette.panel,
        shape = shape,
        border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) Palette.accent else Palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 3.dp)
            .clip(shape)
            .clickable(enabled = enabled, onClick = onClick),
    ) {
        Row(
            Modifier.padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                if (selected) "●" else "○",
                color = if (selected) Palette.accent else Palette.muted,
                fontSize = 14.sp,
                modifier = Modifier.padding(end = 10.dp),
            )
            Column(Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(title, color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                    if (badge != null) {
                        Spacer(Modifier.width(8.dp))
                        Text(badge, color = badgeColor, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
                if (subtitle != null) {
                    Text(subtitle, color = Palette.muted, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
        }
    }
}

@Composable
private fun CheckRow(label: String, checked: Boolean, onChange: (Boolean) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(6.dp))
            .clickable { onChange(!checked) }
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            colors = CheckboxDefaults.colors(checkedColor = Palette.accent, uncheckedColor = Palette.field),
        )
        Text(label, color = Palette.fg, fontSize = 14.sp, modifier = Modifier.padding(start = 6.dp))
    }
}

@Composable
private fun ChipButton(label: String, selected: Boolean, modifier: Modifier = Modifier, onClick: () -> Unit) {
    val shape = RoundedCornerShape(8.dp)
    Surface(
        color = if (selected) Palette.accent else Palette.panel2,
        shape = shape,
        border = BorderStroke(1.dp, if (selected) Palette.accent else Palette.border),
        modifier = modifier
            .clip(shape)
            .clickable(onClick = onClick),
    ) {
        Text(
            label,
            color = if (selected) Color.White else Palette.fg,
            fontSize = 13.sp,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp, horizontal = 6.dp),
        )
    }
}

// ---------- главный экран ----------

@Composable
private fun MainScreen(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
    val ctx = LocalContext.current

    val recordPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) vm.startRecording()
        else vm.setStatus("Нужно разрешение на микрофон (Настройки Android → Приложения → Транскрибатор)")
    }
    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.openImport()
        else vm.setStatus("Нужно разрешение на чтение аудио, чтобы показать записи диктофона")
    }

    fun onRecordClick() {
        val needed = ArrayList<String>()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.RECORD_AUDIO)
        }
        if (Build.VERSION.SDK_INT >= 33 &&
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS)
        }
        if (needed.isEmpty()) vm.startRecording() else recordPermLauncher.launch(needed.toTypedArray())
    }

    fun onImportClick() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED) vm.openImport()
        else audioPermLauncher.launch(perm)
    }

    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .safeDrawingPadding()
            .padding(horizontal = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(top = 10.dp, bottom = 6.dp),
        ) {
            Column(Modifier.weight(1f)) {
                Text("Транскрибатор", color = Palette.fg, fontSize = 24.sp, fontWeight = FontWeight.Bold)
                Text("аудио и видео → текст · локально", color = Palette.muted, fontSize = 12.sp)
            }
            TextButton(onClick = { vm.setShowSettings(true) }) {
                Text("Настройки", color = Palette.muted, fontSize = 14.sp)
            }
        }

        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(10.dp),
            contentPadding = PaddingValues(bottom = 8.dp),
        ) {
            item { ModelCard(vm, state) }
            item { LanguageCard(vm, state) }
            item { FormatCard(vm, state) }
            item { FilesCard(state, onPickFiles, ::onImportClick) }
            item { RecorderCard(vm, state, ::onRecordClick) }
            if (state.items.isNotEmpty()) {
                item { QueueHeader(state) }
            }
            items(state.items, key = { it.id }) { item -> QueueItemCard(vm, item) }
        }

        BottomBar(vm, state)
    }
}

@Composable
private fun ModelCard(vm: AppViewModel, state: UiState) {
    SectionCard("Модель") {
        TranscriberModel.entries.forEach { m ->
            val ready = state.modelReady[m] == true
            val sizeMb = (state.modelSize[m] ?: 0L) / 1048576.0
            val badge = if (ready) "скачана · %.0f МБ".format(sizeMb) else "скачается при старте"
            val subtitle = when (m) {
                TranscriberModel.GIGAAM -> "Лучшая для русского языка и английского · процессор · ~240 МБ"
                TranscriberModel.TINYASR -> "Лёгкая · процессор · ~45 МБ · русский, английский, украинский"
                TranscriberModel.WHISPER_TINY -> "Whisper (whisper.cpp) · процессор · ~32 МБ · ~99 языков · быстро"
                TranscriberModel.WHISPER_BASE -> "Whisper (whisper.cpp) · процессор · ~60 МБ · ~99 языков"
                TranscriberModel.WHISPER_SMALL -> "Whisper (whisper.cpp) · процессор · ~190 МБ · ~99 языков"
                TranscriberModel.WHISPER_TURBO -> "Whisper (whisper.cpp) · процессор · ~574 МБ (Q5_0) · лучшее качество Whisper, медленно"
            }
            ChoiceRow(
                selected = state.model == m,
                enabled = !state.busy,
                title = m.title,
                subtitle = subtitle,
                badge = badge,
                badgeColor = if (ready) Palette.green else Palette.yellow,
                onClick = { vm.setModel(m) },
            )
        }
    }
}

@Composable
private fun LanguageCard(vm: AppViewModel, state: UiState) {
    SectionCard("Язык") {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("ru" to "Русский", "auto" to "Авто", "en" to "Английский").forEach { (value, label) ->
                ChipButton(
                    label = label,
                    selected = state.language == value,
                    modifier = Modifier.weight(1f),
                ) { vm.setLanguage(value) }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            when {
                state.model == TranscriberModel.GIGAAM ->
                    "GigaAM-v4 понимает русскую и английскую речь — выбор языка на неё не влияет."
                state.model.isWhisper ->
                    "Whisper понимает ~99 языков; «Авто» определяет язык записи. Для русского и английского язык можно указать явно."
                else ->
                    "TinyASR: «Авто» определяет язык речи (русский, английский, украинский)."
            },
            color = Palette.muted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun FormatCard(vm: AppViewModel, state: UiState) {
    SectionCard("Формат вывода") {
        CheckRow("субтитры .srt", state.srt) { vm.setSrt(it) }
        CheckRow(".txt с таймкодами (структурированный)", state.structured) { vm.setStructured(it) }
    }
}

@Composable
private fun FilesCard(state: UiState, onPickFiles: () -> Unit, onImport: () -> Unit) {
    SectionCard {
        Button(
            onClick = onPickFiles,
            enabled = !state.busy && !state.downloading,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Palette.panel2,
                contentColor = Palette.fg,
                disabledContainerColor = Palette.panel2,
                disabledContentColor = Palette.muted,
            ),
        ) {
            Text("＋  Выбрать файлы…", fontSize = 15.sp, modifier = Modifier.padding(vertical = 4.dp))
        }
        Spacer(Modifier.height(6.dp))
        OutlinedButton(
            onClick = onImport,
            enabled = !state.busy && !state.downloading,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, Palette.border),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.fg, disabledContentColor = Palette.muted),
        ) {
            Text("Импорт записей из Диктофона", fontSize = 14.sp, modifier = Modifier.padding(vertical = 2.dp))
        }
        Spacer(Modifier.height(8.dp))
        Text(
            "Можно поделиться аудио или видео из любого приложения — выберите «Транскрибатор» в меню «Поделиться».",
            color = Palette.muted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun RecorderCard(vm: AppViewModel, state: UiState, onStart: () -> Unit) {
    val rec = state.recorder
    SectionCard("Запись с микрофона") {
        if (rec.active || rec.starting) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    Modifier
                        .size(12.dp)
                        .clip(CircleShape)
                        .background(if (rec.paused) Palette.muted else Color(0xFFE5484D))
                )
                Spacer(Modifier.width(10.dp))
                Text(
                    if (rec.starting) "Подготовка…" else RecorderService.formatClock(rec.elapsedMs),
                    color = Palette.fg,
                    fontSize = 28.sp,
                    fontWeight = FontWeight.Bold,
                )
                Spacer(Modifier.weight(1f))
                if (rec.liveEnabled && rec.active) {
                    val lang = rec.liveLang
                    Text(
                        (if (lang != null) lang.uppercase() + " · " else "") + "живая расшифровка",
                        color = Palette.muted,
                        fontSize = 11.sp,
                    )
                }
            }
            if (rec.starting) {
                Spacer(Modifier.height(8.dp))
                Text(state.status, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
                if (state.downloadProgress != null) {
                    Spacer(Modifier.height(6.dp))
                    val dp = state.downloadProgress ?: 0f
                    LinearProgressIndicator(
                        progress = { dp.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Palette.yellow,
                        trackColor = Palette.panel2,
                    )
                }
            } else {
                if (rec.liveEnabled) {
                    Spacer(Modifier.height(8.dp))
                    val scroll = rememberScrollState()
                    LaunchedEffect(rec.liveText) { scroll.scrollTo(scroll.maxValue) }
                    Surface(
                        color = Palette.panel2,
                        shape = RoundedCornerShape(8.dp),
                        modifier = Modifier.fillMaxWidth(),
                    ) {
                        Column(
                            Modifier
                                .fillMaxWidth()
                                .heightIn(max = 170.dp)
                                .verticalScroll(scroll)
                                .padding(10.dp)
                        ) {
                            Text(
                                rec.liveText.ifEmpty { "Расшифровка появится по мере речи…" },
                                color = if (rec.liveText.isEmpty()) Palette.muted else Palette.fg,
                                fontSize = 14.sp,
                                lineHeight = 20.sp,
                            )
                        }
                    }
                }
                if (rec.status.isNotEmpty()) {
                    Spacer(Modifier.height(6.dp))
                    Text(rec.status, color = Palette.yellow, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            Spacer(Modifier.height(10.dp))
            Row(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                OutlinedButton(
                    onClick = { if (rec.paused) vm.resumeRecording() else vm.pauseRecording() },
                    enabled = rec.active && !rec.starting,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, Palette.border),
                    colors = ButtonDefaults.outlinedButtonColors(
                        contentColor = Palette.fg,
                        disabledContentColor = Palette.muted,
                    ),
                ) {
                    Text(if (rec.paused) "▶ Продолжить" else "⏸ Пауза", fontSize = 13.sp)
                }
                Button(
                    onClick = { vm.stopRecording() },
                    enabled = !rec.starting,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Color(0xFFE5484D),
                        contentColor = Color.White,
                        disabledContainerColor = Palette.panel2,
                        disabledContentColor = Palette.muted,
                    ),
                ) {
                    Text("■ Остановить", fontSize = 13.sp, fontWeight = FontWeight.Bold)
                }
            }
        } else {
            Button(
                onClick = onStart,
                enabled = !state.busy && !state.downloading,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = Color(0xFFE5484D),
                    contentColor = Color.White,
                    disabledContainerColor = Palette.panel2,
                    disabledContentColor = Palette.muted,
                ),
            ) {
                Text("●  Записать", fontSize = 15.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(vertical = 3.dp))
            }
            Spacer(Modifier.height(4.dp))
            CheckRow("живая расшифровка во время записи", state.liveTranscriptEnabled) { vm.setLiveTranscriptEnabled(it) }
            CheckRow("распознавать сразу после остановки", state.autoProcessRecording) { vm.setAutoProcessRecording(it) }
            Text(
                if (state.modelReady[TranscriberModel.TINYASR] == true) {
                    "Пишет с микрофона, в том числе при свёрнутом приложении. Живая расшифровка — TinyASR; после остановки запись сохранится в «Загрузки/Transcriber» и распознается выбранной моделью."
                } else {
                    "Пишет с микрофона, в том числе при свёрнутом приложении. Для живой расшифровки при первом старте скачается TinyASR (~45 МБ). После остановки запись сохранится в «Загрузки/Transcriber» и распознается выбранной моделью."
                },
                color = Palette.muted,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(top = 4.dp),
            )
        }
    }
}

@Composable
private fun QueueHeader(state: UiState) {
    val pending = state.items.filter { it.status == ItemStatus.PENDING }
    val totalEst = pending.mapNotNull { it.estSec }.sum()
    Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "ОЧЕРЕДЬ · ${state.items.size}",
            color = Palette.muted,
            fontSize = 11.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.sp,
            modifier = Modifier.weight(1f),
        )
        if (pending.isNotEmpty() && totalEst > 0) {
            Text("≈ ${Formats.fmtDur(totalEst)}", color = Palette.muted, fontSize = 12.sp)
        }
    }
}

@Composable
private fun QueueItemCard(vm: AppViewModel, item: QueueItem) {
    val ctx = LocalContext.current
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(
                    item.name,
                    color = Palette.fg,
                    fontWeight = FontWeight.Medium,
                    fontSize = 14.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(3.dp))
                Text(statusText(item), color = statusColor(item), fontSize = 13.sp, fontWeight = FontWeight.Medium)
                val meta = ArrayList<String>()
                item.durationSec?.let { meta.add("длительность ${Formats.fmtDur(it)}") }
                if (item.status == ItemStatus.PENDING && item.estSec != null) {
                    meta.add("≈ ${Formats.fmtDur(item.estSec)}")
                }
                item.realSec?.let { meta.add("факт ${fmtReal(it)}") }
                if (meta.isNotEmpty()) {
                    Text(meta.joinToString("  ·  "), color = Palette.muted, fontSize = 12.sp, modifier = Modifier.padding(top = 2.dp))
                }
            }
            if (item.status != ItemStatus.PROCESSING) {
                TextButton(
                    onClick = { vm.removeItem(item.id) },
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                ) {
                    Text("✕", color = Palette.muted, fontSize = 16.sp)
                }
            }
        }
        if (item.status == ItemStatus.PROCESSING) {
            Spacer(Modifier.height(6.dp))
            LinearProgressIndicator(
                progress = { item.progress.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                color = Palette.accent,
                trackColor = Palette.panel2,
            )
        }
        item.error?.let {
            Text(it, color = Palette.red, fontSize = 12.sp, lineHeight = 16.sp, modifier = Modifier.padding(top = 4.dp))
        }
        if (item.status == ItemStatus.DONE) {
            Row(Modifier.padding(top = 2.dp), verticalAlignment = Alignment.CenterVertically) {
                TextButton(onClick = { vm.openResult(item.id) }, contentPadding = PaddingValues(horizontal = 8.dp)) {
                    Text("Открыть", color = Palette.accent2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                if (!item.aiText.isNullOrBlank()) {
                    TextButton(
                        onClick = { vm.openResult(item.id, showAi = true) },
                        contentPadding = PaddingValues(horizontal = 8.dp),
                    ) {
                        Text("Саммари", color = Palette.accent2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
                TextButton(
                    onClick = {
                        val base = item.name.substringBeforeLast('.', item.name)
                        ResultExporter.shareText(ctx, base + ".txt", "text/plain", item.resultText ?: "")
                    },
                    contentPadding = PaddingValues(horizontal = 8.dp),
                ) {
                    Text("Поделиться", color = Palette.accent2, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
            }
            if (item.aiError != null && item.aiText.isNullOrBlank()) {
                Text("Саммари не готово: ${item.aiError}", color = Palette.yellow, fontSize = 11.sp, lineHeight = 15.sp)
            }
            val saved = listOfNotNull(item.txtFile, item.srtFile, item.aiFile)
            if (saved.isNotEmpty()) {
                Text("Сохранено: " + saved.joinToString(", "), color = Palette.muted, fontSize = 11.sp, lineHeight = 14.sp)
            } else {
                Text("Не удалось сохранить в «Загрузки» — доступно «Поделиться»", color = Palette.yellow, fontSize = 11.sp)
            }
        }
    }
}

private fun statusText(item: QueueItem): String = when (item.status) {
    ItemStatus.PENDING -> "ожидает"
    ItemStatus.PROCESSING -> "обрабатываю… ${(item.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
    ItemStatus.DONE -> "готово"
    ItemStatus.ERROR -> "ошибка"
    ItemStatus.SKIPPED -> "пропущен"
}

private fun statusColor(item: QueueItem): Color = when (item.status) {
    ItemStatus.PENDING -> Palette.muted
    ItemStatus.PROCESSING -> Palette.accent2
    ItemStatus.DONE -> Palette.green
    ItemStatus.ERROR -> Palette.red
    ItemStatus.SKIPPED -> Palette.yellow
}

private fun fmtReal(sec: Double): String =
    if (sec < 60) "%.1f с".format(sec).replace('.', ',') else Formats.fmtDur(sec)

@Composable
private fun BottomBar(vm: AppViewModel, state: UiState) {
    Column(Modifier.fillMaxWidth().padding(bottom = 8.dp)) {
        val dp = state.downloadProgress
        if (dp != null) {
            LinearProgressIndicator(
                progress = { dp.coerceIn(0f, 1f) },
                modifier = Modifier.fillMaxWidth().height(4.dp).padding(bottom = 2.dp).clip(RoundedCornerShape(2.dp)),
                color = Palette.yellow,
                trackColor = Palette.panel2,
            )
            Spacer(Modifier.height(4.dp))
        }
        Text(
            state.status,
            color = Palette.muted,
            fontSize = 12.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        )
        val hasPending = state.items.any { it.status == ItemStatus.PENDING }
        val hasDone = state.items.any { it.status == ItemStatus.DONE }
        val recording = state.recorder.active || state.recorder.starting
        Button(
            onClick = { vm.startProcessing() },
            enabled = !state.busy && !state.downloading && !recording && hasPending,
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Palette.green,
                contentColor = Palette.onGreen,
                disabledContainerColor = Palette.panel2,
                disabledContentColor = Palette.muted,
            ),
        ) {
            Text("▶  Начать обработку", fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(vertical = 3.dp))
        }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            OutlinedButton(
                onClick = { vm.requestStop() },
                enabled = state.busy && !state.stopRequested,
                modifier = Modifier.weight(1f),
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, Palette.border),
                colors = ButtonDefaults.outlinedButtonColors(
                    contentColor = Palette.fg,
                    disabledContentColor = Palette.muted,
                ),
            ) {
                Text("■ Стоп после текущего", fontSize = 13.sp)
            }
            if (hasDone) {
                TextButton(onClick = { vm.clearFinished() }, enabled = !state.busy) {
                    Text("Очистить готовые", color = Palette.muted, fontSize = 12.sp)
                }
            }
        }
    }
}

// ---------- импорт записей из диктофона ----------

@Composable
private fun ImportScreen(vm: AppViewModel, state: UiState) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .safeDrawingPadding()
            .padding(horizontal = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) {
            TextButton(onClick = { vm.closeImport() }) {
                Text("← Назад", color = Palette.accent2, fontSize = 14.sp)
            }
            Text(
                "Записи диктофона",
                color = Palette.fg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 17.sp,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            TextButton(onClick = { vm.refreshImport() }, enabled = !state.importLoading) {
                Text("Обновить", color = Palette.accent2, fontSize = 13.sp)
            }
        }
        val err = state.importError
        when {
            state.importLoading -> {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        LinearProgressIndicator(color = Palette.accent, trackColor = Palette.panel2)
                        Spacer(Modifier.height(10.dp))
                        Text("Поиск записей…", color = Palette.muted, fontSize = 13.sp)
                    }
                }
            }
            err != null -> {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    Text(err, color = Palette.yellow, fontSize = 13.sp, lineHeight = 18.sp)
                    TextButton(onClick = { vm.refreshImport() }) {
                        Text("Повторить", color = Palette.accent2, fontSize = 13.sp)
                    }
                }
            }
            state.importItems.isEmpty() -> {
                Text(
                    "Записей не найдено. Запишите что-нибудь в штатном «Диктофоне» или добавьте файл кнопкой «Выбрать файлы…».",
                    color = Palette.muted,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    modifier = Modifier.padding(top = 8.dp),
                )
            }
            else -> {
                Text(
                    "Найдено записей: ${state.importItems.size}. Выберите нужные — они встанут в очередь.",
                    color = Palette.muted,
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    modifier = Modifier.padding(vertical = 4.dp),
                )
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    contentPadding = PaddingValues(vertical = 4.dp),
                ) {
                    items(state.importItems, key = { it.id }) { rec ->
                        val sel = rec.id in state.importSelected
                        val shape = RoundedCornerShape(8.dp)
                        Surface(
                            color = if (sel) Palette.panel2 else Palette.panel,
                            shape = shape,
                            border = BorderStroke(1.dp, if (sel) Palette.accent else Palette.border),
                            modifier = Modifier.fillMaxWidth().clip(shape).clickable { vm.toggleImport(rec.id) },
                        ) {
                            Row(
                                Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                Checkbox(
                                    checked = sel,
                                    onCheckedChange = null,
                                    colors = CheckboxDefaults.colors(checkedColor = Palette.accent, uncheckedColor = Palette.field),
                                )
                                Column(Modifier.weight(1f).padding(start = 8.dp)) {
                                    Text(
                                        rec.name,
                                        color = Palette.fg,
                                        fontSize = 14.sp,
                                        maxLines = 2,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                    val meta = ArrayList<String>()
                                    rec.durationSec?.let { meta.add(Formats.fmtDur(it)) }
                                    if (rec.dateAddedSec > 0) {
                                        meta.add(SimpleDateFormat("dd.MM.yyyy HH:mm", Locale.getDefault()).format(Date(rec.dateAddedSec * 1000)))
                                    }
                                    if (rec.folder.isNotEmpty()) meta.add(rec.folder)
                                    Text(
                                        meta.joinToString(" · "),
                                        color = Palette.muted,
                                        fontSize = 11.sp,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis,
                                    )
                                }
                            }
                        }
                    }
                }
                Button(
                    onClick = { vm.addSelectedImports() },
                    enabled = state.importSelected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 8.dp),
                    shape = RoundedCornerShape(8.dp),
                    colors = ButtonDefaults.buttonColors(
                        containerColor = Palette.green,
                        contentColor = Palette.onGreen,
                        disabledContainerColor = Palette.panel2,
                        disabledContentColor = Palette.muted,
                    ),
                ) {
                    Text(
                        if (state.importSelected.isEmpty()) "Добавить в очередь"
                        else "Добавить в очередь (${state.importSelected.size})",
                        fontWeight = FontWeight.Bold, fontSize = 15.sp, modifier = Modifier.padding(vertical = 3.dp),
                    )
                }
            }
        }
    }
}

// ---------- экран результата ----------

@Composable
private fun ResultScreen(vm: AppViewModel, state: UiState, item: QueueItem) {
    val ctx = LocalContext.current
    val base = item.name.substringBeforeLast('.', item.name)
    val hasAi = !item.aiText.isNullOrBlank()
    var tab by remember(item.id) { mutableStateOf(if (state.resultShowAi && hasAi) 1 else 0) }
    val showingAi = hasAi && tab == 1
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .safeDrawingPadding()
            .padding(horizontal = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) {
            TextButton(onClick = { vm.closeResult() }) {
                Text("← Назад", color = Palette.accent2, fontSize = 14.sp)
            }
            Text(
                base,
                color = Palette.fg,
                fontWeight = FontWeight.SemiBold,
                fontSize = 16.sp,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f).padding(horizontal = 4.dp),
            )
            TextButton(onClick = {
                if (showingAi) {
                    ResultExporter.shareText(ctx, base + ".ai.txt", "text/plain", item.aiText ?: "")
                } else {
                    ResultExporter.shareText(ctx, base + ".txt", "text/plain", item.resultText ?: "")
                }
            }) {
                Text("Поделиться", color = Palette.accent2, fontSize = 14.sp)
            }
        }
        if (hasAi) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                listOf(0 to "Текст", 1 to "Саммари").forEach { (idx, label) ->
                    val sel = tab == idx
                    val shape = RoundedCornerShape(8.dp)
                    Surface(
                        color = if (sel) Palette.accent else Palette.panel2,
                        shape = shape,
                        border = BorderStroke(1.dp, if (sel) Palette.accent else Palette.border),
                        modifier = Modifier.clip(shape).clickable { tab = idx },
                    ) {
                        Text(
                            label,
                            color = if (sel) Color.White else Palette.fg,
                            fontSize = 13.sp,
                            fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                            modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                        )
                    }
                }
            }
        }
        Surface(
            color = Palette.panel,
            shape = RoundedCornerShape(10.dp),
            border = BorderStroke(1.dp, Palette.border),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(14.dp),
            ) {
                SelectionContainer {
                    Text(
                        if (showingAi) item.aiText!!.trim()
                        else item.resultText?.trim().orEmpty().ifEmpty { "(пусто — речь не распознана)" },
                        color = Palette.fg,
                        fontSize = 15.sp,
                        lineHeight = 23.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (item.aiError != null) {
            Text(
                "Саммари не готово: ${item.aiError}",
                color = Palette.yellow,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                modifier = Modifier.padding(bottom = 4.dp),
            )
        }
        if (item.txtFile != null) {
            Text("Сохранено: ${item.txtFile}", color = Palette.muted, fontSize = 12.sp)
        }
        if (item.aiFile != null) {
            Text("Конспект: ${item.aiFile}", color = Palette.muted, fontSize = 12.sp)
        }
        if (item.srtText != null && item.srtFile != null) {
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(bottom = 6.dp)) {
                Text("Субтитры: ${item.srtFile}", color = Palette.muted, fontSize = 12.sp, modifier = Modifier.weight(1f))
                TextButton(onClick = {
                    ResultExporter.shareText(ctx, base + ".srt", "application/x-subrip", item.srtText)
                }) {
                    Text("Поделиться .srt", color = Palette.accent2, fontSize = 12.sp)
                }
            }
        } else {
            Spacer(Modifier.height(8.dp))
        }
    }
}

// ---------- настройки ----------

@Composable
private fun aiFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Palette.accent,
    unfocusedBorderColor = Palette.border,
    focusedTextColor = Palette.fg,
    unfocusedTextColor = Palette.fg,
    cursorColor = Palette.accent,
    focusedLabelColor = Palette.accent2,
    unfocusedLabelColor = Palette.muted,
    focusedContainerColor = Palette.panel2,
    unfocusedContainerColor = Palette.panel2,
)

@Composable
private fun AiField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String? = null,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 12.sp) },
        placeholder = placeholder?.let { { Text(it, color = Palette.field, fontSize = 13.sp) } },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
        textStyle = TextStyle(color = Palette.fg, fontSize = 14.sp),
        colors = aiFieldColors(),
    )
}

@Composable
private fun AiModelField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    options: List<String>,
    placeholder: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label, fontSize = 12.sp) },
            placeholder = placeholder?.let { { Text(it, color = Palette.field, fontSize = 13.sp) } },
            singleLine = true,
            trailingIcon = {
                TextButton(
                    onClick = { expanded = true },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                ) {
                    Text("▾", color = Palette.accent2, fontSize = 20.sp, fontWeight = FontWeight.Bold)
                }
            },
            modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp),
            textStyle = TextStyle(color = Palette.fg, fontSize = 14.sp),
            colors = aiFieldColors(),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 320.dp),
            containerColor = Palette.panel2,
        ) {
            if (options.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("Список пуст — нажмите «Список моделей»", color = Palette.muted, fontSize = 12.sp) },
                    onClick = { expanded = false },
                )
            } else {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                opt,
                                color = if (opt == value) Palette.accent2 else Palette.fg,
                                fontSize = 13.sp,
                                fontWeight = if (opt == value) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            onChange(opt)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AiActions(vm: AppViewModel, state: UiState) {
    val busy = state.aiBusy != null
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        OutlinedButton(
            onClick = { vm.refreshAiModels() },
            enabled = !busy,
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(8.dp),
            border = BorderStroke(1.dp, Palette.border),
            colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.fg, disabledContentColor = Palette.muted),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text("Список моделей", fontSize = 12.sp, maxLines = 1)
        }
        Button(
            onClick = { vm.testAiConnection() },
            enabled = !busy,
            modifier = Modifier.weight(1f),
            shape = RoundedCornerShape(8.dp),
            colors = ButtonDefaults.buttonColors(
                containerColor = Palette.accent,
                contentColor = Color.White,
                disabledContainerColor = Palette.panel2,
                disabledContentColor = Palette.muted,
            ),
            contentPadding = PaddingValues(horizontal = 6.dp, vertical = 8.dp),
        ) {
            Text(if (state.aiBusy == "test") "Проверка…" else "Проверить связь", fontSize = 12.sp, maxLines = 1)
        }
    }
    if (busy) {
        Spacer(Modifier.height(6.dp))
        LinearProgressIndicator(
            modifier = Modifier.fillMaxWidth().height(3.dp).clip(RoundedCornerShape(2.dp)),
            color = Palette.accent,
            trackColor = Palette.panel2,
        )
    }
    val msg = state.aiStatus
    if (msg != null) {
        Spacer(Modifier.height(6.dp))
        Text(
            (if (state.aiStatusOk) "✓ " else "✗ ") + msg,
            color = if (state.aiStatusOk) Palette.green else Palette.yellow,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
    }
}

@Composable
private fun AiSettingsCard(vm: AppViewModel, state: UiState) {
    SectionCard("ИИ-саммари (конспект)") {
        CheckRow("после распознавания делать саммари нейросетью", state.aiEnabled) { vm.setAiEnabled(it) }
        Spacer(Modifier.height(6.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            listOf("go" to "OpenCode Go", "kimi" to "Kimi API", "server" to "Свой сервер").forEach { (v, label) ->
                ChipButton(label, state.aiProvider == v, Modifier.weight(1f)) { vm.setAiProvider(v) }
            }
        }
        Spacer(Modifier.height(8.dp))
        when (state.aiProvider) {
            "kimi" -> {
                AiField("API-ключ Kimi Code", state.aiKimiKey, { vm.setAiKimiKey(it) }, secret = true)
                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    listOf("global" to "global", "mainland-cn" to "mainland-cn").forEach { (v, label) ->
                        ChipButton(label, state.aiKimiRegion == v, Modifier.weight(1f)) { vm.setAiKimiRegion(v) }
                    }
                }
                AiModelField(
                    "Модель", state.aiKimiModel, { vm.setAiKimiModel(it) },
                    state.aiKimiModels, placeholder = "k3-256k",
                )
                AiActions(vm, state)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Ключ — из Kimi Code Console. Раскрывающийся список (▾) — модели Kimi; «Список моделей» запрашивает каталог /models, " +
                        "«Проверить связь» отправляет минимальный тестовый запрос выбранной модели.",
                    color = Palette.muted, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }
            "server" -> {
                AiField(
                    "Адрес сервера", state.aiServerUrl, { vm.setAiServerUrl(it) },
                    placeholder = "http://192.168.1.10:11434",
                )
                AiModelField(
                    "Модель", state.aiServerModel, { vm.setAiServerModel(it) },
                    state.aiServerModels, placeholder = "нажмите «Список моделей» или введите вручную",
                )
                AiField("Ключ (если нужен)", state.aiServerKey, { vm.setAiServerKey(it) }, secret = true)
                AiActions(vm, state)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Любой OpenAI-совместимый сервер: Ollama (http://IP:11434), LM Studio, OpenCode-сервер и т.п. " +
                        "Адрес можно указать полностью — до /v1/chat/completions. «Список моделей» запрашивает /v1/models " +
                        "и заполняет раскрывающийся список (▾), «Проверить связь» шлёт тестовый запрос.",
                    color = Palette.muted, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }
            else -> {
                AiField("API-ключ OpenCode Go", state.aiGoKey, { vm.setAiGoKey(it) }, secret = true)
                AiModelField(
                    "Модель", state.aiGoModel, { vm.setAiGoModel(it) },
                    state.aiGoModels, placeholder = "qwen3.8-flash",
                )
                AiField(
                    "Уровень рассуждения (необязательно)", state.aiGoEffort, { vm.setAiGoEffort(it) },
                    placeholder = "например, xhigh",
                )
                AiActions(vm, state)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Ключ — в opencode.ai/console (раздел Go → API key). Запросы идут напрямую через API, OpenCode CLI не нужен. " +
                        "«Список моделей» загружает актуальный каталог из API в раскрывающийся список (▾), " +
                        "«Проверить связь» отправляет минимальный тестовый запрос выбранной модели.",
                    color = Palette.muted, fontSize = 11.sp, lineHeight = 15.sp,
                )
            }
        }
        Spacer(Modifier.height(8.dp))
        Text("Промпт", color = Palette.muted, fontSize = 12.sp)
        Spacer(Modifier.height(4.dp))
        OutlinedTextField(
            value = state.aiPrompt,
            onValueChange = { vm.setAiPrompt(it) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 6,
            textStyle = TextStyle(color = Palette.fg, fontSize = 13.sp, lineHeight = 18.sp),
            colors = aiFieldColors(),
        )
        Spacer(Modifier.height(6.dp))
        Text(
            "Ответ сохраняется в <имя>.ai.txt в «Загрузки/Transcriber» и открывается на экране результата вкладкой «Саммари». " +
                "В сеть уходит только распознанный текст — и только если саммари включено. Ключи хранятся в приватных настройках приложения на устройстве.",
            color = Palette.muted, fontSize = 11.sp, lineHeight = 15.sp,
        )
    }
}

@Composable
private fun WhisperPromptCard(vm: AppViewModel, state: UiState) {
    SectionCard("Whisper: подсказка распознавания") {
        Text(
            "Термины и имена, которые Whisper должен писать именно так (через запятую). Поле можно оставить пустым. " +
                "GigaAM-v4 и TinyASR подсказку не используют.",
            color = Palette.muted, fontSize = 11.sp, lineHeight = 15.sp,
        )
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = state.whisperPrompt,
            onValueChange = { vm.setWhisperPrompt(it) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 10,
            textStyle = TextStyle(color = Palette.fg, fontSize = 13.sp, lineHeight = 18.sp),
            colors = aiFieldColors(),
        )
    }
}

@Composable
private fun SettingsScreen(vm: AppViewModel, state: UiState) {
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .safeDrawingPadding()
            .imePadding()
            .padding(horizontal = 14.dp),
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth().padding(vertical = 6.dp),
        ) {
            TextButton(onClick = { vm.setShowSettings(false) }) {
                Text("← Назад", color = Palette.accent2, fontSize = 14.sp)
            }
            Text("Настройки", color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            SectionCard("Модели") {
                TranscriberModel.entries.forEach { m ->
                    val ready = state.modelReady[m] == true
                    val size = state.modelSize[m] ?: 0L
                    Column(Modifier.padding(vertical = 6.dp)) {
                        Text(m.title, color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 15.sp)
                        Text(m.subtitle, color = Palette.muted, fontSize = 12.sp, lineHeight = 16.sp)
                        Text(
                            if (ready) "Скачана · %.0f МБ".format(size / 1048576.0)
                            else "Не скачана — загрузится при первом запуске или по кнопке",
                            color = if (ready) Palette.green else Palette.yellow,
                            fontSize = 12.sp,
                            modifier = Modifier.padding(top = 2.dp),
                        )
                        Row(Modifier.padding(top = 6.dp)) {
                            if (!ready) {
                                Button(
                                    onClick = { vm.downloadModel(m) },
                                    enabled = !state.busy && !state.downloading,
                                    shape = RoundedCornerShape(8.dp),
                                    colors = ButtonDefaults.buttonColors(containerColor = Palette.accent, contentColor = Color.White),
                                ) {
                                    Text("Скачать", fontSize = 13.sp)
                                }
                            } else {
                                OutlinedButton(
                                    onClick = { vm.deleteModel(m) },
                                    enabled = !state.busy && !state.downloading && !state.recorder.active,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, Palette.border),
                                    colors = ButtonDefaults.outlinedButtonColors(contentColor = Palette.muted),
                                ) {
                                    Text("Удалить", fontSize = 13.sp)
                                }
                            }
                        }
                    }
                    if (m != TranscriberModel.entries.last()) {
                        HorizontalDivider(color = Palette.border, modifier = Modifier.padding(vertical = 4.dp))
                    }
                }
                if (state.downloading) {
                    Spacer(Modifier.height(6.dp))
                    val dp = state.downloadProgress ?: 0f
                    LinearProgressIndicator(
                        progress = { dp.coerceIn(0f, 1f) },
                        modifier = Modifier.fillMaxWidth().height(4.dp).clip(RoundedCornerShape(2.dp)),
                        color = Palette.accent,
                        trackColor = Palette.panel2,
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(state.status, color = Palette.muted, fontSize = 12.sp, lineHeight = 16.sp)
                }
            }
            AiSettingsCard(vm, state)
            WhisperPromptCard(vm, state)
            SectionCard("О программе") {
                Text("Транскрибатор для Android · версия 1.2.0", color = Palette.fg, fontSize = 13.sp)
                Spacer(Modifier.height(6.dp))
                Text(
                    "Распознавание идёт локально на устройстве: аудио и видео никуда не отправляются " +
                        "(кроме текста в ИИ-сервис, если включено саммари).\n\n" +
                        "GigaAM-v4 — SaluteDevices / ai-sage (MIT), ONNX-экспорт istupakov/gigaam-v4-onnx " +
                        "(RNN-T E2E INT8 + Silero VAD).\n" +
                        "TinyASR — Telegram Messenger / dkaraush (GPL-3.0), libtinyasr.so.\n" +
                        "Whisper — OpenAI (MIT), движок whisper.cpp (MIT), libwhisperwrap.so; модели ggml от ggerganov/whisper.cpp.\n" +
                        "Silero VAD — MIT.",
                    color = Palette.muted,
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                )
            }
        }
    }
}
