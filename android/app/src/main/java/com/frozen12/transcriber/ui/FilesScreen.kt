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
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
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
    var clear by rememberSaveable { mutableStateOf(false) }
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
                        if (hasQueue && canAdd) {
                            TextButton({ picker = Picker.ADD }, Modifier.heightIn(min = 48.dp)) {
                                Icon(AppIcons.Plus, null)
                                Text("Добавить")
                            }
                        }
                    }
                    if (!hasQueue) {
                        PrimaryButton("Выбрать файлы", onPickFiles, Modifier.fillMaxWidth(), canAdd, AppIcons.Plus)
                        Spacer(Modifier.height(8.dp))
                        SecondaryButton("Из диктофона телефона", ::importAudio, Modifier.fillMaxWidth(), canAdd, AppIcons.Library)
                    }
                }
                val redundantStatus = state.status in listOf("Готов к работе", "Обработка завершена", "Добавлено файлов: ${state.items.size}")
                if ((!redundantStatus && state.status.isNotBlank()) || state.downloadProgress != null) {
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
                            if (state.aiEnabled) add("ИИ-саммари")
                        }
                        OptionRow(AppIcons.Document, "Формат вывода", formats.joinToString(" · "), Palette.green) {
                            picker = Picker.FORMAT
                        }
                    }
                }
                if (hasQueue) {
                    item {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            SectionLabel("Очередь · ${state.items.size}", Modifier.weight(1f))
                            if (!state.busy && state.items.any { it.status == ItemStatus.DONE }) {
                                LinkButton("Убрать готовые") { clear = true }
                            } else {
                                val estimate = pending.mapNotNull { it.estSec }.sum()
                                if (estimate > 0) Text("≈ ${Formats.fmtDur(estimate)}", color = Palette.muted)
                            }
                        }
                    }
                    items(state.items, key = { it.id }) { QueueItemCard(vm, it) }
                } else {
                    item {
                        Text("Можно добавить аудио и видео через «Поделиться» в другом приложении.",
                            color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if (!inline && showBar) ProcessingBar(vm, state)
        }
    }
    if (clear) ConfirmRemoval("Убрать готовые файлы?", "Результаты исчезнут из очереди. Файлы в «Загрузки/Transcriber» останутся.",
        { clear = false }, { vm.clearFinished(); clear = false }, "Убрать")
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
                CheckRow(
                    label = "ИИ-саммари (конспект нейросетью)",
                    checked = state.aiEnabled,
                    onChange = vm::setAiEnabled,
                    supporting = "Тема встречи добавится в имя файла; ответ сохранится в <имя>.ai.txt в «Загрузки/Transcriber»",
                )
                if (state.aiEnabled) {
                    Spacer(Modifier.height(6.dp))
                    if (narrowTextLayout()) {
                        PromptTemplatePicker(state.aiPromptTemplate, vm::selectAiPromptTemplate)
                        LinkButton("Настроить ИИ") { close(); onConfigure() }
                    } else {
                        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                            PromptTemplatePicker(state.aiPromptTemplate, vm::selectAiPromptTemplate, Modifier.weight(1f))
                            AppIconButton(AppIcons.Controls, "Настроить ИИ", { close(); onConfigure() }, tint = Palette.accent2)
                        }
                    }
                    val problem = aiNotConfiguredReason(state)
                    if (problem != null) {
                        ErrorNotice(problem, Modifier.padding(top = 8.dp))
                        LinkButton("Настроить ИИ") { close(); onConfigure() }
                    } else {
                        val destination = if (state.aiProvider == "server") "на ваш сервер" else "в ${aiProviderLabel(state)}"
                        Text("${aiProviderLabel(state)} · ${aiModelLabel(state)}. Расшифровка отправится $destination.",
                            Modifier.padding(top = 8.dp), style = MaterialTheme.typography.bodySmall, color = Palette.muted)
                    }
                }
                Text("Папка результатов: Загрузки/Transcriber", Modifier.padding(vertical = 12.dp),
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
    val ctx = LocalContext.current
    var remove by remember { mutableStateOf(false) }
    val done = item.status == ItemStatus.DONE
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Column(Modifier.weight(1f)) {
                Text(item.displayName(), color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                val info = buildList {
                    add(queueStatusText(item))
                    item.durationSec?.let { add(Formats.fmtDur(it)) }
                    if (item.isRecording) add("Микрофон")
                    if (item.status == ItemStatus.PENDING) item.estSec?.let { add("≈ ${Formats.fmtDur(it)}") }
                    item.realSec?.let { add("Обработка: %.1f с".format(it)) }
                }
                Text(info.joinToString(" · "), color = queueStatusColor(item), style = MaterialTheme.typography.bodySmall)
            }
            if (item.status != ItemStatus.PROCESSING) {
                MoreActions("Действия с файлом ${item.name}", buildList {
                    if (done) {
                        add(MenuAction("Поделиться текстом", AppIcons.Share) {
                            ResultExporter.shareText(ctx, item.resultBase() + ".txt", "text/plain", item.resultText.orEmpty())
                        })
                        add(MenuAction("Повторить обработку", AppIcons.Refresh) { vm.reprocessItem(item.id) })
                    }
                    add(MenuAction("Убрать из очереди", AppIcons.Close, true) { remove = true })
                })
            }
        }
        item.error?.let { ErrorNotice(it, color = Palette.red) }
        if (done) {
            FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                LinkButton("Открыть текст") { vm.openResult(item.id) }
                if (!item.aiText.isNullOrBlank()) LinkButton("Саммари") { vm.openResult(item.id, showAi = true) }
            }
            if (item.aiError != null && item.aiText.isNullOrBlank()) ErrorNotice("Саммари не готово: ${item.aiError}")
            if (item.txtFile == null) ErrorNotice("Текст не сохранён в «Загрузки». Откройте меню и выберите «Поделиться текстом».")
        }
        if (item.status == ItemStatus.ERROR || item.status == ItemStatus.SKIPPED) {
            LinkButton("Повторить") { vm.reprocessItem(item.id) }
        }
    }
    if (remove) ConfirmRemoval("Убрать файл из очереди?", "«${item.displayName()}» исчезнет из списка. Сохранённые файлы останутся на устройстве.",
        { remove = false }, { vm.removeItem(item.id); remove = false }, "Убрать")
}

@Composable
private fun ProcessingBar(vm: AppViewModel, state: UiState) {
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
        if (state.busy) {
            state.items.firstOrNull { it.status == ItemStatus.PROCESSING }?.let {
                InlineProgress(it.progress, Modifier.padding(bottom = 8.dp))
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
