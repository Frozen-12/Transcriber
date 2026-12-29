package com.frozen12.transcriber.ui

import android.content.Context
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
import kotlin.math.roundToInt

@Composable
fun TranscriberApp(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
    val rid = state.resultItemId
    val resultItem = if (rid != null) state.items.firstOrNull { it.id == rid } else null
    when {
        resultItem != null -> ResultScreen(vm, resultItem)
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

// ---------- главный экран ----------

@Composable
private fun MainScreen(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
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
            item { FilesCard(state, onPickFiles) }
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
                val sel = state.language == value
                val shape = RoundedCornerShape(8.dp)
                Surface(
                    color = if (sel) Palette.accent else Palette.panel2,
                    shape = shape,
                    border = BorderStroke(1.dp, if (sel) Palette.accent else Palette.border),
                    modifier = Modifier
                        .weight(1f)
                        .clip(shape)
                        .clickable(enabled = !state.busy) { vm.setLanguage(value) },
                ) {
                    Text(
                        label,
                        color = if (sel) Color.White else Palette.fg,
                        fontSize = 13.sp,
                        fontWeight = if (sel) FontWeight.Bold else FontWeight.Normal,
                        textAlign = TextAlign.Center,
                        modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        Text(
            if (state.model == TranscriberModel.GIGAAM) {
                "GigaAM-v4 понимает русскую и английскую речь — выбор языка на неё не влияет."
            } else {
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
private fun FilesCard(state: UiState, onPickFiles: () -> Unit) {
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
        Spacer(Modifier.height(8.dp))
        Text(
            "Можно поделиться аудио или видео из другого приложения — выберите «Транскрибатор» в меню «Поделиться».",
            color = Palette.muted,
            fontSize = 12.sp,
            lineHeight = 16.sp,
        )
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
            val saved = listOfNotNull(item.txtFile, item.srtFile)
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
        Button(
            onClick = { vm.startProcessing() },
            enabled = !state.busy && !state.downloading && hasPending,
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

// ---------- экран результата ----------

@Composable
private fun ResultScreen(vm: AppViewModel, item: QueueItem) {
    val ctx = LocalContext.current
    val base = item.name.substringBeforeLast('.', item.name)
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
                ResultExporter.shareText(ctx, base + ".txt", "text/plain", item.resultText ?: "")
            }) {
                Text("Поделиться", color = Palette.accent2, fontSize = 14.sp)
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
                        item.resultText?.trim().orEmpty().ifEmpty { "(пусто — речь не распознана)" },
                        color = Palette.fg,
                        fontSize = 15.sp,
                        lineHeight = 23.sp,
                    )
                }
            }
        }
        Spacer(Modifier.height(8.dp))
        if (item.txtFile != null) {
            Text("Сохранено: ${item.txtFile}", color = Palette.muted, fontSize = 12.sp)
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
private fun SettingsScreen(vm: AppViewModel, state: UiState) {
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
            TextButton(onClick = { vm.setShowSettings(false) }) {
                Text("← Назад", color = Palette.accent2, fontSize = 14.sp)
            }
            Text("Настройки", color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 18.sp)
        }
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            run {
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
                                        enabled = !state.busy && !state.downloading,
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
                SectionCard("О программе") {
                    Text("Транскрибатор для Android · версия 1.0.0", color = Palette.fg, fontSize = 13.sp)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Распознавание идёт локально на устройстве: аудио и видео никуда не отправляются.\n\n" +
                            "GigaAM-v4 — SaluteDevices / ai-sage (MIT), ONNX-экспорт istupakov/gigaam-v4-onnx " +
                            "(RNN-T E2E INT8 + Silero VAD).\n" +
                            "TinyASR — Telegram Messenger / dkaraush (GPL-3.0), libtinyasr.so.\n" +
                            "Silero VAD — MIT.",
                        color = Palette.muted,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                    )
                }
            }
        }
    }
}
