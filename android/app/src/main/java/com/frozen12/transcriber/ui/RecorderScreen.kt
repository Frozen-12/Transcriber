package com.frozen12.transcriber.ui

import android.Manifest
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.ProcessedRecord
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
import com.frozen12.transcriber.monitor.WatchedFile
import com.frozen12.transcriber.recorder.LocalRecording
import com.frozen12.transcriber.recorder.RecordingPlayer
import com.frozen12.transcriber.recorder.LocalRecordings
import com.frozen12.transcriber.recorder.RecorderController
import com.frozen12.transcriber.recorder.RecorderService
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

@Composable
fun RecorderScreen(vm: AppViewModel, state: UiState, modifier: Modifier = Modifier, onOpenWatchFolders: () -> Unit = {}) {
    val ctx = LocalContext.current
    val rec = state.recorder
    var rename by remember { mutableStateOf<LocalRecording?>(null) }
    var delete by remember { mutableStateOf<LocalRecording?>(null) }
    var language by rememberSaveable { mutableStateOf(false) }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            vm.startRecording()
        } else vm.setStatus("Разрешите доступ к микрофону в настройках Android → Приложения → Умный диктофон.")
    }
    fun start() {
        val needed = buildList {
            add(Manifest.permission.RECORD_AUDIO)
            if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
        }.filter { ContextCompat.checkSelfPermission(ctx, it) != PackageManager.PERMISSION_GRANTED }
        if (needed.isEmpty()) vm.startRecording() else permissions.launch(needed.toTypedArray())
    }

    if (rec.active || rec.starting) {
        ActiveRecording(vm, state, modifier)
        return
    }
    val linked = remember(state.items) { state.items.associateBy { it.uri } }
    val archived = remember(state.processed) { state.processed.associateBy { it.sourceKey } }
    val entries = remember(state.recordings, state.watchedFiles) {
        (state.recordings.map { MyRecordingEntry.Local(it) } + state.watchedFiles.map { MyRecordingEntry.Watched(it) })
            .sortedWith(compareByDescending<MyRecordingEntry> { if (it.timestamp > 0) it.timestamp else Long.MIN_VALUE }
                .thenBy { it.key })
    }
    val totalBytes = remember(state.recordings, state.watchedFiles) {
        state.recordings.sumOf { it.sizeBytes } + state.watchedFiles.sumOf { it.sizeBytes.coerceAtLeast(0) }
    }
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 20.dp, vertical = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        item {
            ScreenHeader("Диктофон") {
                TextButton(onClick = { language = true }, modifier = Modifier.heightIn(min = 48.dp),
                    colors = ButtonDefaults.textButtonColors(containerColor = Palette.panel, contentColor = Palette.accent2)) {
                    Icon(AppIcons.Globe, null, Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(when (state.language) { "ru" -> "RU"; "en" -> "EN"; else -> "Авто" })
                    Icon(AppIcons.ChevronDown, "Выбрать язык", Modifier.size(18.dp))
                }
            }
        }
        if (state.calls.inCall || state.calls.recording) {
            item {
                SectionCard {
                    Text(state.calls.title, color = Palette.fg, style = MaterialTheme.typography.titleMedium)
                    StatusLine(state.calls.message)
                    Spacer(Modifier.height(8.dp))
                    CallAction(state.calls.recording)
                }
            }
        } else item {
            RecordButton(state, ::start)
            if (state.calls.enabled) StatusLine(state.calls.message)
        }
        item {
            SectionCard(inset = 6.dp) {
                val ready = state.modelReady[TranscriberModel.TINYASR] == true
                SwitchRow(AppIcons.Levels, "Живая расшифровка",
                    if (ready || !state.liveTranscriptEnabled) "Текст во время записи" else "При старте загрузится TinyASR · 45 МБ",
                    state.liveTranscriptEnabled, onChange = vm::setLiveTranscriptEnabled)
                HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                SwitchRow(AppIcons.Tune, "Очистка от шума",
                    if (state.noiseSuppressionAvailable) "Фильтр Android при записи" else "Недоступна на этом устройстве",
                    checked = state.noiseSuppressionAvailable && state.noiseSuppressionEnabled,
                    enabled = state.noiseSuppressionAvailable, onChange = vm::setNoiseSuppressionEnabled)
                HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                SwitchRow(AppIcons.Document, "Автообработка",
                    if (state.autoProcessRecording) "Распознать после остановки" else "Запуск вручную в «Файлах»",
                    state.autoProcessRecording, tint = Palette.green, onChange = vm::setAutoProcessRecording)
            }
        }
        if (rec.status.isNotBlank()) {
            item { ErrorNotice(rec.status) }
        }
        if (state.status.isNotBlank() && state.status !in listOf("Готов к работе", "Обработка завершена", "Идёт запись…")) {
            item { StatusLine(state.status) }
        }
        item {
            Row(Modifier.fillMaxWidth().padding(top = 16.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                SectionLabel("Мои записи", Modifier.weight(1f))
                if (entries.isNotEmpty()) {
                    Text("${entries.size}  ·  %.1f МБ".format(totalBytes / 1e6),
                        style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                }
            }
        }
        if (entries.isEmpty()) {
            item {
                SectionCard {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        IconTile(AppIcons.Library, Palette.accent2)
                        Column(Modifier.padding(start = 12.dp)) {
                            Text(
                                if (state.watchedFolders.isEmpty()) "После остановки запись появится здесь. Можно также показывать файлы из выбранных папок."
                                else "Записей пока нет. Положите аудио или видео в отслеживаемую папку или начните запись.",
                                color = Palette.muted, style = MaterialTheme.typography.bodyMedium,
                            )
                            LinkButton(if (state.watchedFolders.isEmpty()) "Выбрать папки" else "Настроить папки",
                                onClick = onOpenWatchFolders)
                        }
                    }
                }
            }
        }
        items(entries, key = { it.key }) { entry ->
            when (entry) {
                is MyRecordingEntry.Local -> {
                    val recording = entry.rec
                    val fileUri = Uri.fromFile(recording.file)
                    RecordingCard(vm, state, recording, linked[fileUri], archived[fileUri.toString()],
                        onRename = { rename = recording }, onDelete = { delete = recording })
                }
                is MyRecordingEntry.Watched -> {
                    val rec = entry.rec
                    val uri = remember(rec.uri) { Uri.parse(rec.uri) }
                    WatchedRecordingCard(vm, state, rec, linked[uri], archived[rec.uri])
                }
            }
        }
    }
    if (language) LanguageSheet(vm, state) { language = false }
    rename?.let { target ->
        var name by rememberSaveable(target.name) { mutableStateOf(target.name.removeSuffix(".wav")) }
        val valid = LocalRecordings.sanitizeStem(name).isNotEmpty()
        AlertDialog(
            onDismissRequest = { rename = null },
            title = { Text("Переименовать запись") },
            text = {
                OutlinedTextField(value = name, onValueChange = { name = it }, singleLine = true,
                    label = { Text("Новое имя") }, isError = !valid,
                    supportingText = { Text(when {
                        !valid -> "Введите имя записи."
                        target.isCall -> "Расширение .wav добавится автоматически."
                        else -> "Копия в «Загрузки/Transcriber» тоже сменит имя. Расширение .wav добавится автоматически."
                    }) })
            },
            confirmButton = { TextButton({ vm.renameRecording(target, name); rename = null }, enabled = valid) { Text("Переименовать") } },
            dismissButton = { TextButton({ rename = null }) { Text("Отмена") } },
        )
    }
    delete?.let { target ->
        val copy = if (target.isCall) "" else "его копия в «Загрузки/Transcriber», "
        ConfirmRemoval("Удалить запись?", "Файл «${target.name}», ${copy}связанные элементы очереди и результаты обработки будут удалены. Это действие нельзя отменить.",
            onDismiss = { delete = null }, onConfirm = { vm.deleteRecording(target); delete = null })
    }
}

@Composable
private fun RecordButton(state: UiState, onStart: () -> Unit) {
    val enabled = !state.downloading
    val presses = remember { MutableInteractionSource() }
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.TopCenter) {
            // Статичная заставка. Во время записи показываем только реальные уровни микрофона.
            Canvas(Modifier.fillMaxWidth().height(160.dp)) {
                val color = if (enabled) Palette.micBottom else Palette.field
                drawCircle(Brush.radialGradient(listOf(color.copy(alpha = .24f), Color.Transparent), radius = 80.dp.toPx()), 80.dp.toPx())
                for (radius in listOf(58, 68)) {
                    drawCircle(color.copy(alpha = if (radius == 58) .38f else .15f), radius.dp.toPx(), style = Stroke(1.dp.toPx()))
                }
                val heights = intArrayOf(9, 17, 26, 13, 32, 54, 74, 46, 22, 38, 17, 12, 27, 38, 18, 8, 15, 6, 3)
                val space = center.x - 78.dp.toPx()
                for (i in heights.indices) {
                    val t = i.toFloat() / heights.lastIndex
                    val dx = 76.dp.toPx() + t * space
                    val half = heights[i].dp.toPx() / 2
                    for (sign in -1..1 step 2) {
                        val x = center.x + sign * dx
                        drawLine(Palette.accent.copy(alpha = .92f - t * .76f),
                            Offset(x, center.y - half), Offset(x, center.y + half),
                            (space / 34).coerceIn(2.dp.toPx(), 4.dp.toPx()), StrokeCap.Round)
                    }
                }
            }
            Column(
                Modifier.padding(top = 30.dp).clickable(interactionSource = presses, indication = null,
                    enabled = enabled, role = Role.Button, onClick = onStart),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Box(Modifier.size(100.dp).clip(CircleShape)
                    .background(if (enabled) Brush.linearGradient(listOf(Palette.micTop, Palette.micBottom))
                        else Brush.linearGradient(listOf(Palette.panel2, Palette.panel3)))
                    .indication(presses, ripple(bounded = false)), contentAlignment = Alignment.Center) {
                    Icon(AppIcons.Microphone, null, Modifier.size(44.dp), tint = if (enabled) Palette.micInk else Palette.muted)
                }
                Text(if (enabled) "Начать запись" else "Загрузка модели…",
                    Modifier.padding(top = 41.dp, bottom = 11.dp),
                    style = MaterialTheme.typography.titleLarge, color = Palette.fg)
            }
        }
        if (state.busy) Text("Обработка файлов продолжится", color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun ActiveRecording(vm: AppViewModel, state: UiState, modifier: Modifier) {
    val rec = state.recorder
    val color = if (rec.paused) Palette.yellow else Palette.red
    BoxWithConstraints(modifier.padding(horizontal = 20.dp)) {
        val compact = maxHeight < 420.dp || LocalDensity.current.fontScale > 1.4f
        val transcriptHeight = (maxHeight - 256.dp).coerceAtLeast(220.dp)
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 12.dp),
            horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
            if (rec.starting) {
                SectionLabel("Подготовка записи")
                StatusLine(state.status)
                state.downloadProgress?.let { InlineProgress(it) }
                return@Column
            }
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(if (rec.paused) AppIcons.Pause else AppIcons.RecordDot, null, Modifier.size(18.dp), tint = color)
                Spacer(Modifier.width(6.dp))
                Text(when {
                    rec.stopping -> "Сохранение записи…"
                    rec.paused -> "Пауза"
                    else -> "Идёт запись"
                }, color = color, style = MaterialTheme.typography.titleMedium)
            }
            Text(RecorderService.formatClock(rec.elapsedMs), style = MaterialTheme.typography.displayLarge,
                autoSize = TextAutoSize.StepBased(22.sp, if (compact) 38.sp else 56.sp), maxLines = 1, color = Palette.fg)
            val levels = RecorderController.levels.collectAsState()
            Canvas(Modifier.fillMaxWidth().height(if (compact) 28.dp else 56.dp)) {
                val bars = levels.value
                val step = size.width / bars.size
                bars.forEachIndexed { index, level ->
                    val x = (index + .5f) * step
                    val h = level * center.y
                    drawLine(color, Offset(x, center.y - h), Offset(x, center.y + h), step * .56f, StrokeCap.Round)
                }
            }
            val stack = narrowTextLayout() || (this@BoxWithConstraints.maxWidth < 336.dp && rec.paused)
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (stack) 1 else 2) {
                SecondaryButton(if (rec.paused) "Продолжить" else "Пауза",
                    { if (rec.paused) vm.resumeRecording() else vm.pauseRecording() }, Modifier.weight(1f),
                    enabled = !rec.stopping, icon = if (rec.paused) AppIcons.Play else AppIcons.Pause)
                PrimaryButton("Стоп", vm::stopRecording, Modifier.weight(1f), enabled = !rec.stopping, icon = AppIcons.Stop,
                    containerColor = Palette.record, contentColor = Color.White)
            }
            if (!rec.stopping) rec.noiseSuppressionActive?.let { active ->
                Text(if (active) "Очистка от шума включена" else "Не удалось включить очистку. Запись идёт без фильтра.",
                    style = MaterialTheme.typography.bodyMedium, color = if (active) Palette.green else Palette.yellow,
                    textAlign = TextAlign.Center)
            }
            if (rec.status.isNotBlank()) ErrorNotice(rec.status)
            if (rec.liveEnabled) {
                SectionCard {
                    Text("Живая расшифровка" + (rec.liveLang?.let { " · ${it.uppercase()}" } ?: ""),
                        style = MaterialTheme.typography.titleMedium, color = Palette.accent2)
                    Spacer(Modifier.height(8.dp))
                    val scroll = rememberScrollState()
                    LaunchedEffect(rec.liveText) { scroll.scrollTo(scroll.maxValue) }
                    Text(rec.liveText.ifBlank { if (rec.paused) "Запись приостановлена" else "Говорите — здесь появится текст." },
                        modifier = Modifier.fillMaxWidth().heightIn(max = transcriptHeight).verticalScroll(scroll),
                        color = if (rec.liveText.isBlank()) Palette.muted else Palette.fg, style = MaterialTheme.typography.bodyLarge)
                }
            } else Text("Живая расшифровка выключена", color = Palette.muted, textAlign = TextAlign.Center)
        }
    }
}

private sealed class MyRecordingEntry(val timestamp: Long, val key: String) {
    class Local(val rec: LocalRecording) : MyRecordingEntry(rec.modifiedMs, "local:${rec.file.absolutePath}")
    class Watched(val rec: WatchedFile) : MyRecordingEntry(rec.modifiedMs, "watch:${rec.uri}")
}

private val stamp = DateTimeFormatter.ofPattern("'Запись' yyyy-MM-dd HH-mm-ss'.wav'", Locale.ROOT)
private val callStamp = DateTimeFormatter.ofPattern("yyyy-MM-dd HH-mm-ss-SSS'.wav'", Locale.ROOT)
private val shortDate = DateTimeFormatter.ofPattern("d MMM yyyy", Locale.forLanguageTag("ru"))
private val time = DateTimeFormatter.ofPattern("HH:mm:ss")

@Composable
private fun RecordingCard(vm: AppViewModel, state: UiState, rec: LocalRecording, linked: QueueItem?, archived: ProcessedRecord?,
    onRename: () -> Unit, onDelete: () -> Unit) {
    val ctx = LocalContext.current
    val player = state.player
    val current = player.path == rec.file.absolutePath
    val playing = current && player.playing
    val created = remember(rec.name) { runCatching { LocalDateTime.parse(rec.name, stamp) }.getOrNull() }
    val direction = rec.name.substringBefore(' ')
    val callStart = remember(rec.name, rec.isCall) {
        if (rec.isCall && direction in listOf("Входящий", "Исходящий", "Звонок"))
            runCatching { LocalDateTime.parse(rec.name.substringAfter(' '), callStamp) }.getOrNull()
        else null
    }
    val date = created ?: callStart ?: Instant.ofEpochMilli(rec.modifiedMs).atZone(ZoneId.systemDefault()).toLocalDateTime()
    val title = archived?.topic?.takeIf { it.isNotBlank() }
        ?: callStart?.let { "$direction в ${it.format(time)}" }
        ?: created?.let { "Запись в ${it.format(time)}" }
        ?: rec.name.removeSuffix(".wav")
    val active = linked != null && linked.status != ItemStatus.DONE
    SectionCard(inset = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = { vm.togglePlayRecording(rec) }, modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (playing) Palette.accent else Palette.panel3,
                    contentColor = if (playing) Palette.onAccent else Palette.accent2)) {
                Icon(if (playing) AppIcons.Pause else AppIcons.Play,
                    if (playing) "Пауза: $title" else "Слушать: $title", Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)
                .then(if (archived != null) Modifier.clickable(role = Role.Button, onClickLabel = "Открыть текст") {
                    vm.openProcessedResult(archived.id)
                } else Modifier)) {
                Text(title, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                val prefix = if (rec.isCall) "Звонок  ·  " else ""
                Text("$prefix${Formats.fmtDur(rec.durationSec)}  ·  ${date.format(shortDate)}  ·  %.1f МБ".format(rec.sizeBytes / 1e6),
                    color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                if (linked != null && active) Text(queueStatusText(linked),
                    color = queueStatusColor(linked), style = MaterialTheme.typography.bodySmall)
            }
            MoreActions("Действия с записью ${rec.name}", buildList {
                if (linked == null) {
                    if (archived != null) add(MenuAction("Распознать заново", AppIcons.Refresh) { vm.reprocessProcessed(archived.id) })
                    else add(MenuAction("Добавить в очередь", AppIcons.Plus) { vm.addFiles(listOf(Uri.fromFile(rec.file))) })
                } else if (!active) {
                    add(MenuAction("Распознать заново", AppIcons.Refresh) { vm.reprocessItem(linked.id) })
                }
                add(MenuAction("Поделиться аудио", AppIcons.Share) { ResultExporter.shareFile(ctx, rec.name, "audio/wav", rec.file) })
                add(MenuAction("Переименовать", AppIcons.Edit, run = onRename))
                add(MenuAction("Удалить", AppIcons.Trash, true, onDelete))
            })
        }
        ArchivedDetails(archived, rec.isCall)
        PlaybackProgress(current, player, archived?.durationSec ?: linked?.durationSec ?: rec.durationSec)
        ProcessedLinks(vm, state, archived)
    }
}

@Composable
private fun WatchedRecordingCard(vm: AppViewModel, state: UiState, rec: WatchedFile, linked: QueueItem?,
    archived: ProcessedRecord?) {
    val ctx = LocalContext.current
    val player = state.player
    val current = player.path == rec.uri
    val playing = current && player.playing
    val title = archived?.topic?.takeIf { it.isNotBlank() }
        ?: rec.name.substringBeforeLast('.', rec.name).trim().ifBlank { rec.name }
    val active = linked != null && linked.status != ItemStatus.DONE
    val date = if (rec.modifiedMs > 0) {
        Instant.ofEpochMilli(rec.modifiedMs).atZone(ZoneId.systemDefault()).toLocalDateTime().format(shortDate)
    } else null
    val meta = buildList {
        (archived?.durationSec ?: linked?.durationSec)?.let { add(Formats.fmtDur(it)) }
        add(rec.folderName)
        date?.let { add(it) }
        formatWatchedSize(rec.sizeBytes)?.let { add(it) }
    }.joinToString("  ·  ")
    SectionCard(inset = 12.dp) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            FilledIconButton(onClick = { vm.togglePlayWatched(rec) }, modifier = Modifier.size(48.dp),
                colors = IconButtonDefaults.filledIconButtonColors(
                    containerColor = if (playing) Palette.accent else Palette.panel3,
                    contentColor = if (playing) Palette.onAccent else Palette.accent2)) {
                Icon(if (playing) AppIcons.Pause else AppIcons.Play,
                    if (playing) "Пауза: $title" else "Слушать: $title", Modifier.size(26.dp))
            }
            Column(Modifier.weight(1f).padding(start = 12.dp)
                .then(if (archived != null) Modifier.clickable(role = Role.Button, onClickLabel = "Открыть текст") {
                    vm.openProcessedResult(archived.id)
                } else Modifier)) {
                Text(title, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                Text(meta, color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (linked != null && active) Text(queueStatusText(linked),
                    color = queueStatusColor(linked), style = MaterialTheme.typography.bodySmall)
            }
            MoreActions("Действия с файлом ${rec.name}", buildList {
                if (linked == null) {
                    if (archived != null) add(MenuAction("Распознать заново", AppIcons.Refresh) { vm.reprocessProcessed(archived.id) })
                    else add(MenuAction("Распознать", AppIcons.Play) { vm.transcribeWatched(rec) })
                } else if (!active) {
                    add(MenuAction("Распознать заново", AppIcons.Refresh) { vm.reprocessItem(linked.id) })
                }
                if (linked != null) add(MenuAction("Показать в очереди", AppIcons.Library) { vm.showQueue() })
                add(MenuAction("Поделиться файлом", AppIcons.Share) {
                    ResultExporter.shareDocument(ctx, rec.name, Uri.parse(rec.uri))
                })
            })
        }
        ArchivedDetails(archived)
        PlaybackProgress(current, player, archived?.durationSec ?: linked?.durationSec)
        ProcessedLinks(vm, state, archived)
    }
}

private fun formatWatchedSize(bytes: Long): String? = when {
    bytes < 0 -> null
    bytes >= 1_000_000 -> "%.1f МБ".format(bytes / 1e6)
    bytes >= 1000 -> "${bytes / 1000} КБ"
    else -> "$bytes Б"
}

@Composable
private fun ArchivedDetails(archived: ProcessedRecord?, isCall: Boolean = false) {
    if (archived == null) return
    Spacer(Modifier.height(10.dp))
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(14.dp)).background(Palette.panel2)
        .padding(horizontal = 12.dp, vertical = 10.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Icon(AppIcons.Sparkles, null, tint = Palette.yellow, modifier = Modifier.size(16.dp))
            Spacer(Modifier.width(6.dp))
            val fallback = when {
                !isCall -> "Встреча обработана"
                archived.resultText.isNullOrBlank() -> "Речь не распознана"
                else -> "Звонок обработан"
            }
            Text(archived.topic?.takeIf { it.isNotBlank() } ?: fallback,
                color = Palette.fg, style = MaterialTheme.typography.titleSmall)
        }
        val brief = remember(archived.id, archived.aiText, archived.resultText) { archived.meetingSummary() }
        if (brief.isNotBlank()) {
            Spacer(Modifier.height(4.dp))
            Text(brief, color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun PlaybackProgress(current: Boolean, player: RecordingPlayer.PlayerState, fallbackDurationSec: Double?) {
    if (!current) return
    val duration = player.durationMs.takeIf { it > 0 } ?: ((fallbackDurationSec ?: 0.0) * 1000).toInt()
    Spacer(Modifier.height(12.dp))
    InlineProgress(player.positionMs.toFloat() / duration.coerceAtLeast(1))
    Text("${Formats.fmtDur(player.positionMs / 1000.0)} / ${Formats.fmtDur(duration / 1000.0)}",
        color = Palette.muted, style = MaterialTheme.typography.bodySmall)
}

@Composable
private fun ProcessedLinks(vm: AppViewModel, state: UiState, archived: ProcessedRecord?) {
    if (archived == null) return
    val summaryBusy = state.summaryBusyId == archived.id
    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        LinkButton("Открыть текст") { vm.openProcessedResult(archived.id) }
        if (archived.hasAi()) LinkButton("Саммари") { vm.openProcessedResult(archived.id, showAi = true) }
        if (summaryBusy) Text("Подготовка саммари…", Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
            color = Palette.accent2, style = MaterialTheme.typography.bodySmall)
        else if (!archived.hasAi() && !archived.resultText.isNullOrBlank()) LinkButton("Подготовить саммари") {
            vm.prepareSummary(archived.id)
        }
    }
}
