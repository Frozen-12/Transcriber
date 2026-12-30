package com.frozen12.transcriber.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.calls.Calls
import com.frozen12.transcriber.engine.ProcessedRecord
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt

private enum class Picker { MODEL, LANGUAGE, FORMAT, ADD }

@Composable
fun FilesScreen(
    vm: AppViewModel, state: UiState, onPickFiles: () -> Unit,
    modifier: Modifier = Modifier, onConfigure: () -> Unit,
) {
    val ctx = LocalContext.current
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        if (granted) vm.openImport()
        else vm.setStatus("Разрешите доступ к аудио в настройках Android или нажмите «Выбрать файлы».")
    }
    fun importAudio() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED) vm.openImport()
        else permission.launch(perm)
    }
    var picker by rememberSaveable { mutableStateOf<Picker?>(null) }
    val section = state.filesSection
    val pending = state.items.filter { it.status == ItemStatus.PENDING }
    val canAdd = !state.busy && !state.downloading
    val hasQueue = state.items.isNotEmpty()
    val showBar = state.busy || pending.isNotEmpty()
    BoxWithConstraints(modifier.padding(horizontal = 20.dp)) {
        val inline = maxHeight < 360.dp || LocalDensity.current.fontScale > 1.5f
        Column(Modifier.fillMaxSize()) {
            LazyColumn(Modifier.weight(1f), contentPadding = PaddingValues(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                item {
                    ScreenHeader("Файлы") {
                        if (canAdd && (hasQueue || section == FilesSection.PROCESSED)) {
                            TextButton({ picker = Picker.ADD }, Modifier.heightIn(min = 48.dp)) {
                                Icon(AppIcons.Plus, null)
                                Text("Добавить")
                            }
                        }
                    }
                    Spacer(Modifier.height(2.dp))
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        val queueLabel = "Очередь" + if (state.items.isNotEmpty()) " · ${state.items.size}" else ""
                        val doneLabel = "Обработанные" + if (state.processed.isNotEmpty()) " · ${state.processed.size}" else ""
                        ChipButton(queueLabel, section == FilesSection.QUEUE, Modifier.weight(1f)) {
                            vm.setFilesSection(FilesSection.QUEUE)
                        }
                        ChipButton(doneLabel, section == FilesSection.PROCESSED, Modifier.weight(1f)) {
                            vm.setFilesSection(FilesSection.PROCESSED)
                        }
                    }
                }
                if (section == FilesSection.QUEUE) {
                    if (!hasQueue) {
                        item {
                            PrimaryButton("Выбрать файлы", onPickFiles, Modifier.fillMaxWidth(), canAdd, AppIcons.Plus)
                            Spacer(Modifier.height(8.dp))
                            SecondaryButton("Из диктофона телефона", ::importAudio, Modifier.fillMaxWidth(), canAdd, AppIcons.Library)
                        }
                    }
                    // во время обработки статус и прогресс показывает нижняя панель
                    val redundantStatus = state.status in listOf("Готов к работе", "Обработка завершена", "Добавлено файлов: ${state.items.size}")
                    if (!state.busy && ((!redundantStatus && state.status.isNotBlank()) || state.downloadProgress != null)) {
                        item {
                            Column {
                                StatusLine(state.status)
                                state.downloadProgress?.let { InlineProgress(it) }
                            }
                        }
                    }
                    if (inline && showBar) item { ProcessingBar(vm, state) }
                    item {
                        SectionCard(inset = 6.dp) {
                            val language = if (state.model == TranscriberModel.GIGAAM) "RU + EN" else languageLabel(state.language)
                            val download = if (state.modelReady[state.model] == true) "" else " · ${modelApproxSize(state.model)}"
                            OptionRow(AppIcons.Levels, "Распознавание", "${state.model.title} · $language$download", enabled = canAdd) {
                                picker = Picker.MODEL
                            }
                            HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                            val formats = buildList {
                                add(if (state.structured) "TXT с таймкодами" else "TXT")
                                if (state.srt) add("SRT")
                                if (state.diarization) add("Участники")
                            }
                            OptionRow(AppIcons.Document, "Формат вывода", formats.joinToString(" · "), Palette.green) {
                                picker = Picker.FORMAT
                            }
                            HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                            SwitchRow(AppIcons.Sparkles, "ИИ-саммари",
                                if (state.aiEnabled) "${aiProviderLabel(state)} · ${aiModelLabel(state)}" else "Конспект по шаблону",
                                state.aiEnabled, tint = Palette.yellow, onChange = vm::setAiEnabled)
                            if (state.aiEnabled) {
                                Row(Modifier.fillMaxWidth().padding(bottom = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                                    PromptTemplatePicker(state.aiPromptTemplate, vm::selectAiPromptTemplate, Modifier.weight(1f))
                                    AppIconButton(AppIcons.Controls, "Настроить ИИ", onConfigure, tint = Palette.accent2)
                                }
                                val problem = aiNotConfiguredReason(state)
                                if (problem != null) {
                                    ErrorNotice(problem, Modifier.padding(top = 8.dp))
                                    LinkButton("Настроить ИИ", onClick = onConfigure)
                                } else {
                                    val destination = if (state.aiProvider == "server") "на ваш сервер" else "в ${aiProviderLabel(state)}"
                                    val skipCalls = state.items.any { it.isCall } && !Calls.prefs(ctx).getBoolean("ai", false)
                                    val notice = when {
                                        skipCalls && state.items.all { it.isCall } -> "Для звонков отправка текста отключена в настройках записи звонков."
                                        skipCalls -> "Текст отправится $destination, кроме расшифровок звонков."
                                        else -> "Расшифровка отправится $destination."
                                    }
                                    Text(notice, Modifier.padding(bottom = 6.dp),
                                        style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                                }
                            }
                        }
                    }
                    if (hasQueue) {
                        item {
                            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel("Очередь · ${state.items.size}", Modifier.weight(1f))
                                val estimate = pending.mapNotNull { it.estSec }.sum()
                                if (estimate > 0) Text("≈ ${Formats.fmtDur(estimate)}", color = Palette.muted)
                            }
                        }
                        items(state.items, key = { it.id }) { QueueItemCard(vm, it) }
                    } else {
                        item {
                            if (state.processed.isNotEmpty()) {
                                SectionCard {
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        IconTile(AppIcons.CheckCircle, Palette.green)
                                        Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                                            Text("Очередь пуста", color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                                            Text("Результаты сохранены в «Обработанных»: ${state.processed.size}.",
                                                color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                                        }
                                        LinkButton("Открыть") { vm.setFilesSection(FilesSection.PROCESSED) }
                                    }
                                }
                            } else {
                                Text("Можно добавить аудио и видео через «Поделиться» в другом приложении.",
                                    color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                } else {
                    if (state.processed.isEmpty()) {
                        item { EmptyProcessedHint(hasQueue) }
                    } else {
                        item {
                            Row(Modifier.fillMaxWidth().padding(top = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                                SectionLabel("Обработанные записи · ${state.processed.size}", Modifier.weight(1f))
                            }
                        }
                        items(state.processed, key = { it.id }) { rec -> ProcessedCard(vm, state, rec) }
                        item {
                            Text("Результаты сохраняются до удаления. Исходные записи остаются на своих местах.",
                                color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                                modifier = Modifier.padding(horizontal = 4.dp))
                        }
                    }
                }
            }
            if (section == FilesSection.QUEUE && !inline && showBar) ProcessingBar(vm, state)
        }
    }
    val close = { picker = null }
    when (picker) {
        Picker.MODEL -> OptionsSheet("Распознавание", close) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OptionRow(AppIcons.Globe, "Язык", languageLabel(state.language), Palette.green) { picker = Picker.LANGUAGE }
                Text(if (state.model == TranscriberModel.GIGAAM) "GigaAM определяет язык сам. Выбор языка действует для TinyASR и Whisper."
                    else "Недостающая модель загрузится при первом запуске.",
                    color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(bottom = 8.dp))
                TranscriberModel.entries.forEach { model ->
                    val ready = state.modelReady[model] == true
                    ChoiceRow(state.model == model, canAdd, model.title, modelSubtitle(model),
                        if (ready) "На устройстве" else "Загрузка ${modelApproxSize(model)}",
                        if (ready) Palette.green else Palette.muted) { vm.setModel(model); close() }
                }
            }
        }
        Picker.LANGUAGE -> LanguageSheet(vm, state, close)
        Picker.FORMAT -> OptionsSheet("Формат вывода", close) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                CheckRow("Таймкоды в TXT", state.structured, vm::setStructured, supporting = "Время начала каждой реплики")
                CheckRow("Субтитры SRT", state.srt, vm::setSrt, supporting = "Отдельный файл для видеоплеера")
                CheckRow("Разделить по участникам", state.diarization, vm::setDiarization,
                    supporting = if (state.diarizationReady) "Подписи «Участник 1», «Участник 2» в тексте и субтитрах"
                    else "При первом запуске загрузятся модели · 35 МБ")
                Text("Папка результатов: Загрузки/Transcriber", Modifier.padding(vertical = 16.dp),
                    color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                PrimaryButton("Готово", close, Modifier.fillMaxWidth())
            }
        }
        Picker.ADD -> OptionsSheet("Добавить в очередь", close) {
            Column(Modifier.verticalScroll(rememberScrollState())) {
                OptionRow(AppIcons.Library, "Выбрать файлы", "Аудио и видео", enabled = canAdd) { close(); onPickFiles() }
                OptionRow(AppIcons.Microphone, "Из диктофона телефона", "Записи на устройстве", Palette.green, canAdd) { close(); importAudio() }
            }
        }
        null -> Unit
    }
}

private fun languageLabel(value: String) = when (value) {
    "ru" -> "Русский"
    "en" -> "Английский"
    else -> "Авто"
}

@Composable
internal fun LanguageSheet(vm: AppViewModel, state: UiState, close: () -> Unit) {
    OptionsSheet("Язык речи", close) {
        Column(Modifier.verticalScroll(rememberScrollState())) {
            listOf("auto", "ru", "en").forEach { value ->
                ChoiceRow(state.language == value, true, languageLabel(value)) { vm.setLanguage(value); close() }
            }
            Text("В режиме «Авто» TinyASR распознаёт русский, английский и украинский, Whisper — около 99 языков. GigaAM всегда распознаёт русский и английский.",
                color = Palette.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(top = 8.dp))
        }
    }
}

internal fun modelSubtitle(m: TranscriberModel): String = when (m) {
    TranscriberModel.GIGAAM -> "Русский и английский · высокая точность"
    TranscriberModel.TINYASR -> "Быстрая · русский, английский, украинский"
    TranscriberModel.WHISPER_TINY -> "99 языков · самая быстрая из Whisper"
    TranscriberModel.WHISPER_BASE -> "99 языков · быстрее small"
    TranscriberModel.WHISPER_SMALL -> "99 языков · средняя скорость"
    TranscriberModel.WHISPER_TURBO -> "99 языков · лучшее качество Whisper, медленно"
}

internal fun modelApproxSize(m: TranscriberModel): String = when (m) {
    TranscriberModel.GIGAAM -> "≈240 МБ"
    TranscriberModel.TINYASR -> "≈45 МБ"
    TranscriberModel.WHISPER_TINY -> "≈32 МБ"
    TranscriberModel.WHISPER_BASE -> "≈60 МБ"
    TranscriberModel.WHISPER_SMALL -> "≈190 МБ"
    TranscriberModel.WHISPER_TURBO -> "≈574 МБ"
}

internal fun aiNotConfiguredReason(state: UiState): String? = when (state.aiProvider) {
    "kimi" -> if (state.aiKimiKey.trim().length < 16) "Укажите API-ключ Kimi в настройках ИИ." else null
    "server" -> if (state.aiServerUrl.isBlank()) "Укажите адрес сервера в настройках ИИ." else null
    else -> if (state.aiGoKey.isBlank()) "Укажите API-ключ OpenCode Go в настройках ИИ." else null
}

internal fun aiProviderLabel(state: UiState): String = when (state.aiProvider) {
    "kimi" -> "Kimi API"
    "server" -> "Свой сервер"
    else -> "OpenCode Go"
}

internal fun aiModelLabel(state: UiState): String = when (state.aiProvider) {
    "kimi" -> state.aiKimiModel.trim().ifEmpty { "k3-256k" }
    "server" -> state.aiServerModel.trim().ifEmpty { "модель не выбрана" }
    else -> state.aiGoModel.trim().ifEmpty { "qwen3.8-flash" }
}

internal fun queueStatusText(item: QueueItem): String = when (item.status) {
    ItemStatus.PENDING -> "Ожидает обработки"
    ItemStatus.PROCESSING -> "Распознавание · ${(item.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
    ItemStatus.DONE -> "Готово"
    ItemStatus.ERROR -> "Ошибка"
    ItemStatus.SKIPPED -> "Пропущен"
}

internal fun queueStatusColor(item: QueueItem): Color = when (item.status) {
    ItemStatus.PENDING -> Palette.muted
    ItemStatus.PROCESSING -> Palette.accent2
    ItemStatus.DONE -> Palette.green
    ItemStatus.ERROR -> Palette.red
    ItemStatus.SKIPPED -> Palette.yellow
}

@Composable
private fun QueueItemCard(vm: AppViewModel, item: QueueItem) {
    var remove by remember { mutableStateOf(false) }
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.name, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                val info = buildList {
                    add(queueStatusText(item))
                    item.durationSec?.let { add(Formats.fmtDur(it)) }
                    if (item.isRecording) add(if (item.isCall) "Звонок" else "Микрофон")
                    if (item.status == ItemStatus.PENDING) item.estSec?.let { add("≈ ${Formats.fmtDur(it)}") }
                }
                Text(info.joinToString(" · "), color = queueStatusColor(item), style = MaterialTheme.typography.bodySmall)
            }
            if (item.status != ItemStatus.PROCESSING) {
                MoreActions("Действия с файлом ${item.name}", buildList {
                    add(MenuAction("Убрать из очереди", AppIcons.Close, true) { remove = true })
                })
            }
        }
        item.error?.let { ErrorNotice(it, color = Palette.red) }
        if (item.status == ItemStatus.ERROR || item.status == ItemStatus.SKIPPED) {
            LinkButton("Повторить") { vm.reprocessItem(item.id) }
        }
    }
    if (remove) ConfirmRemoval("Убрать файл из очереди?", "«${item.name}» исчезнет из списка. Уже сохранённые обработанные записи останутся.",
        { remove = false }, { vm.removeItem(item.id); remove = false }, "Убрать")
}

@Composable
private fun EmptyProcessedHint(hasQueue: Boolean) {
    SectionCard {
        Column(Modifier.fillMaxWidth().padding(vertical = 16.dp, horizontal = 8.dp),
            horizontalAlignment = Alignment.CenterHorizontally) {
            Icon(AppIcons.CheckCircle, null, tint = Palette.field, modifier = Modifier.size(42.dp))
            Spacer(Modifier.height(10.dp))
            Text("Обработанных записей пока нет", style = MaterialTheme.typography.titleMedium,
                color = Palette.fg, textAlign = TextAlign.Center)
            Spacer(Modifier.height(6.dp))
            Text(
                if (hasQueue) "Завершите обработку в очереди — результаты появятся здесь и сохранятся до удаления."
                else "Загрузите аудио или видео и запустите обработку. Готовые расшифровки, саммари и субтитры появятся здесь и останутся после закрытия приложения.",
                color = Palette.muted, style = MaterialTheme.typography.bodyMedium, textAlign = TextAlign.Center,
                lineHeight = 22.sp,
            )
        }
    }
}

private val archiveDate = SimpleDateFormat("d MMM yyyy, HH:mm", Locale.forLanguageTag("ru"))

@Composable
private fun ProcessedCard(vm: AppViewModel, state: UiState, rec: ProcessedRecord) {
    val ctx = LocalContext.current
    var remove by remember { mutableStateOf(false) }
    val summaryBusy = state.summaryBusyId == rec.id
    val date = remember(rec.processedAt) { archiveDate.format(Date(rec.processedAt)) }
    SectionCard {
        Row(verticalAlignment = Alignment.Top) {
            IconTile(when { rec.isCall -> AppIcons.Phone; rec.isRecording -> AppIcons.Microphone; else -> AppIcons.FileText }, Palette.accent2)
            Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                Text(rec.displayTitle(), color = Palette.fg, style = MaterialTheme.typography.titleMedium)
                val meta = buildList {
                    add(date)
                    rec.durationSec?.let { add(Formats.fmtDur(it)) }
                    add(when { rec.isCall -> "Звонок"; rec.isRecording -> "Микрофон"; else -> "Файл" })
                }
                Text(meta.joinToString(" · "), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                if (!rec.topic.isNullOrBlank()) {
                    Text(rec.name, color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
            }
            MoreActions("Действия с обработанной записью ${rec.name}", buildList {
                add(MenuAction("Повторить обработку", AppIcons.Refresh) { vm.reprocessProcessed(rec.id) })
                if (!rec.resultText.isNullOrBlank()) add(MenuAction(
                    if (rec.hasAi()) "Обновить саммари" else "Подготовить саммари", AppIcons.Sparkles,
                ) { vm.prepareSummary(rec.id) })
                add(MenuAction("Поделиться текстом", AppIcons.Share) {
                    ResultExporter.shareText(ctx, rec.resultBaseName() + ".txt", "text/plain", rec.resultText.orEmpty())
                })
                add(MenuAction("Удалить из обработанных", AppIcons.Trash, true) { remove = true })
            })
        }
        val brief = remember(rec.id, rec.aiText, rec.resultText) { rec.meetingSummary() }
        if (brief.isNotBlank()) {
            Spacer(Modifier.height(10.dp))
            Text(brief, color = Palette.fg, style = MaterialTheme.typography.bodyMedium,
                maxLines = 3, overflow = TextOverflow.Ellipsis)
        }
        rec.aiError?.let {
            Spacer(Modifier.height(6.dp))
            ErrorNotice(if (rec.hasAi()) "Не удалось обновить саммари: $it" else "Саммари не готово: $it")
        }
        val outputs = buildList {
            if (!rec.resultText.isNullOrBlank() || rec.txtFile != null) add("Текст")
            if (rec.hasAi()) add("Саммари")
            if (!rec.srtText.isNullOrBlank() || rec.srtFile != null) add("Субтитры")
        }
        if (outputs.isNotEmpty()) {
            Spacer(Modifier.height(8.dp))
            Text("Результаты: " + outputs.joinToString(" · "), color = Palette.green,
                style = MaterialTheme.typography.bodySmall)
        }
        FlowRow(Modifier.padding(top = 2.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            LinkButton("Открыть текст") { vm.openProcessedResult(rec.id) }
            if (rec.hasAi()) LinkButton("Саммари") { vm.openProcessedResult(rec.id, showAi = true) }
            if (summaryBusy) Text("Подготовка саммари…", Modifier.padding(horizontal = 8.dp, vertical = 12.dp),
                color = Palette.accent2, style = MaterialTheme.typography.bodySmall)
            else if (!rec.hasAi() && !rec.resultText.isNullOrBlank()) LinkButton("Подготовить саммари") {
                vm.prepareSummary(rec.id)
            }
            val srt = rec.srtText
            if (!srt.isNullOrBlank()) LinkButton("Субтитры") {
                ResultExporter.shareText(ctx, rec.resultBaseName() + ".srt", "application/x-subrip", srt)
            }
        }
    }
    if (remove) ConfirmRemoval(
        "Удалить обработанную запись?",
        "«${rec.displayTitle()}» и её сохранённые результаты (TXT, саммари, SRT) исчезнут из приложения и из «Загрузки/Transcriber». Исходный аудиофайл не удалится.",
        { remove = false }, { vm.deleteProcessed(rec.id); remove = false },
    )
}

@Composable
private fun ProcessingBar(vm: AppViewModel, state: UiState) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (state.busy) {
            val active = state.items.firstOrNull { it.status == ItemStatus.PROCESSING }
            val ind = processingIndicator(
                busy = true,
                downloadProgress = state.downloadProgress,
                stage = state.processingStage,
                modelTitle = state.model.title,
                activeProgress = active?.progress,
            )
            if (ind != null) {
                Text(
                    ind.label,
                    modifier = Modifier.fillMaxWidth().padding(bottom = 6.dp)
                        .semantics { liveRegion = LiveRegionMode.Polite },
                    color = Palette.accent2,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                if (ind.progress != null) {
                    InlineProgress(ind.progress, Modifier.padding(bottom = 8.dp))
                } else {
                    IndeterminateProgress(Modifier.padding(bottom = 8.dp))
                }
            }
            PrimaryButton(if (state.stopNowRequested) "Остановка…" else "Остановить обработку",
                vm::stopProcessingNow, Modifier.fillMaxWidth(), !state.stopNowRequested, AppIcons.Stop,
                containerColor = Palette.record, contentColor = Color.White)
            TextButton(vm::requestStop, Modifier.fillMaxWidth(), enabled = !state.stopRequested && !state.stopNowRequested) {
                Text(if (state.stopRequested) "Остановка после текущего файла" else "Остановить после текущего файла")
            }
        } else {
            PrimaryButton("Начать обработку", vm::startProcessing, Modifier.fillMaxWidth(), !state.downloading, AppIcons.Play)
        }
    }
}
