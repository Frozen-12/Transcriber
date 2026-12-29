package com.frozen12.transcriber.ui

import android.Manifest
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
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.PromptTemplates
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.export.ResultExporter
import kotlin.math.roundToInt

/** Раздел «Файлы»: добавление файлов, модель, язык, формат вывода и очередь распознавания. */
@Composable
fun FilesScreen(
    vm: AppViewModel,
    state: UiState,
    onPickFiles: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val ctx = LocalContext.current
    val audioPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) vm.openImport()
        else vm.setStatus("Нужно разрешение на чтение аудио, чтобы показать записи диктофона")
    }

    fun onImportClick() {
        val perm = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO
        else Manifest.permission.READ_EXTERNAL_STORAGE
        if (ContextCompat.checkSelfPermission(ctx, perm) == PackageManager.PERMISSION_GRANTED) vm.openImport()
        else audioPermLauncher.launch(perm)
    }

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader("Файлы", "Модель, язык, формат и очередь распознавания")
        LazyColumn(
            Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(12.dp),
            contentPadding = PaddingValues(bottom = 12.dp),
        ) {
            item { AddFilesCard(state, onPickFiles, ::onImportClick) }
            item { ModelCard(vm, state) }
            item { LanguageCard(vm, state) }
            item { FormatCard(vm, state) }
            if (state.items.isNotEmpty()) {
                item { QueueHeader(state) }
                items(state.items, key = { it.id }) { item -> QueueItemCard(vm, item) }
            } else {
                item { EmptyQueueHint() }
            }
        }
        BottomActionBar(vm, state)
    }
}

@Composable
private fun AddFilesCard(state: UiState, onPickFiles: () -> Unit, onImport: () -> Unit) {
    val enabled = !state.busy && !state.downloading
    SectionCard {
        PrimaryButton(
            text = "Выбрать файлы",
            icon = AppIcons.Plus,
            onClick = onPickFiles,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        SecondaryButton(
            text = "Импорт записей из Диктофона",
            icon = AppIcons.Folder,
            onClick = onImport,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Или поделитесь аудио или видео из любого приложения — выберите «Умный диктофон» в меню «Поделиться».",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
    }
}

private fun modelSubtitle(m: TranscriberModel): String = when (m) {
    TranscriberModel.GIGAAM -> "Лучшая для русского и английского · процессор"
    TranscriberModel.TINYASR -> "Лёгкая · процессор · русский, английский, украинский"
    TranscriberModel.WHISPER_TINY -> "whisper.cpp · процессор · быстро"
    TranscriberModel.WHISPER_BASE -> "whisper.cpp · процессор · быстрее small"
    TranscriberModel.WHISPER_SMALL -> "whisper.cpp · процессор · средняя скорость"
    TranscriberModel.WHISPER_TURBO -> "whisper.cpp · процессор · лучшее качество Whisper, медленно"
}

internal fun modelApproxSize(m: TranscriberModel): String = when (m) {
    TranscriberModel.GIGAAM -> "~240 МБ"
    TranscriberModel.TINYASR -> "~45 МБ"
    TranscriberModel.WHISPER_TINY -> "~32 МБ"
    TranscriberModel.WHISPER_BASE -> "~60 МБ"
    TranscriberModel.WHISPER_SMALL -> "~190 МБ"
    TranscriberModel.WHISPER_TURBO -> "~574 МБ"
}

@Composable
private fun ModelCard(vm: AppViewModel, state: UiState) {
    SectionCard("Модель распознавания") {
        TranscriberModel.entries.forEach { m ->
            if (m == TranscriberModel.WHISPER_TINY) {
                Text(
                    "WHISPER (WHISPER.CPP) · ~99 ЯЗЫКОВ",
                    color = Palette.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(start = 4.dp, top = 10.dp, bottom = 2.dp),
                )
            }
            val ready = state.modelReady[m] == true
            val sizeMb = (state.modelSize[m] ?: 0L) / 1_000_000.0
            val badge = if (ready) "скачана · %.0f МБ".format(sizeMb)
            else "не скачана · ${modelApproxSize(m)} · скачается при старте"
            ChoiceRow(
                selected = state.model == m,
                enabled = !state.busy && !state.downloading,
                title = m.title,
                subtitle = modelSubtitle(m),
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
        Spacer(Modifier.height(10.dp))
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
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
    }
}

internal fun aiNotConfiguredReason(state: UiState): String? = when (state.aiProvider) {
    "kimi" -> if (state.aiKimiKey.trim().length < 16) "Укажите API-ключ Kimi API в настройках" else null
    "server" -> if (state.aiServerUrl.isBlank()) "Укажите адрес сервера в настройках" else null
    else -> if (state.aiGoKey.isBlank()) "Укажите API-ключ OpenCode Go в настройках" else null
}

internal fun aiProviderLabel(state: UiState): String = when (state.aiProvider) {
    "kimi" -> "Kimi API"
    "server" -> "Свой сервер"
    else -> "OpenCode Go"
}

internal fun aiModelLabel(state: UiState): String = when (state.aiProvider) {
    "kimi" -> state.aiKimiModel.trim().ifEmpty { "k3-256k" }
    "server" -> state.aiServerModel.trim().ifEmpty { "не выбрана" }
    else -> state.aiGoModel.trim().ifEmpty { "qwen3.8-flash" }
}

@Composable
private fun FormatCard(vm: AppViewModel, state: UiState) {
    SectionCard("Формат вывода") {
        CheckRow(
            label = ".txt с таймкодами (структурированный)",
            checked = state.structured,
            onChange = { vm.setStructured(it) },
            supporting = "Без галочки — обычный текст без таймкодов",
        )
        CheckRow(
            label = "субтитры .srt",
            checked = state.srt,
            onChange = { vm.setSrt(it) },
            supporting = "Отдельный файл субтитров рядом с текстом",
        )
        CheckRow(
            label = "разделять по участникам (диаризация)",
            checked = state.diarization,
            onChange = { vm.setDiarization(it) },
            supporting = if (state.diarizationReady) "Подписи «Участник 1, 2…» в тексте, субтитрах и саммари"
            else "Подписи «Участник 1, 2…» в тексте и субтитрах · модели ~35 МБ скачаются при первом использовании",
        )
        CheckRow(
            label = "саммари (конспект) нейросетью",
            checked = state.aiEnabled,
            onChange = { vm.setAiEnabled(it) },
            supporting = "Краткая тема встречи добавится в имя файла; ответ сохранится в <имя>.ai.txt",
        )
        if (state.aiEnabled) {
            Spacer(Modifier.height(4.dp))
            val problem = aiNotConfiguredReason(state)
            if (problem != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    ErrorNotice(problem, modifier = Modifier.weight(1f))
                    LinkButton("Настроить") { vm.setTab(MainTab.SETTINGS) }
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Icon(AppIcons.Sparkles, contentDescription = null, tint = Palette.accent2, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(8.dp))
                    Text(
                        "${aiProviderLabel(state)} · ${aiModelLabel(state)}",
                        color = Palette.muted,
                        fontSize = 13.sp,
                        modifier = Modifier.weight(1f),
                    )
                    LinkButton("Настроить") { vm.setTab(MainTab.SETTINGS) }
                }
            }
            // Смена шаблона промпта прямо здесь, без захода в настройки
            Spacer(Modifier.height(10.dp))
            PromptTemplatePicker(
                currentId = state.aiPromptTemplate,
                onPick = { id -> vm.selectAiPromptTemplate(id) },
                label = "Шаблон промпта — нажмите, чтобы сменить",
            )
            val tpl = PromptTemplates.byId(state.aiPromptTemplate)
            Spacer(Modifier.height(6.dp))
            Text(
                tpl?.hint ?: "Свой текст промпта — изменить его можно в «Настройках».",
                color = Palette.muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
            )
        }
        Text(
            "Распознанный текст и файлы сохраняются в «Загрузки/Transcriber».",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
            modifier = Modifier.padding(top = 4.dp),
        )
    }
}

@Composable
private fun QueueHeader(state: UiState) {
    val pending = state.items.filter { it.status == ItemStatus.PENDING }
    val totalEst = pending.mapNotNull { it.estSec }.sum()
    Row(Modifier.fillMaxWidth().padding(top = 6.dp, start = 4.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(
            "ОЧЕРЕДЬ · ${state.items.size}",
            color = Palette.muted,
            fontSize = 13.sp,
            fontWeight = FontWeight.Bold,
            letterSpacing = 1.2.sp,
            modifier = Modifier.weight(1f),
        )
        if (pending.isNotEmpty() && totalEst > 0) {
            Text("≈ ${Formats.fmtDur(totalEst)}", color = Palette.muted, fontSize = 14.sp, fontWeight = FontWeight.Medium)
        }
    }
}

internal fun queueStatusText(item: QueueItem): String = when (item.status) {
    ItemStatus.PENDING -> "ожидает"
    ItemStatus.PROCESSING -> "обрабатываю… ${(item.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
    ItemStatus.DONE -> "готово"
    ItemStatus.ERROR -> "ошибка"
    ItemStatus.SKIPPED -> "пропущен"
}

internal fun queueStatusColor(item: QueueItem): Color = when (item.status) {
    ItemStatus.PENDING -> Palette.muted
    ItemStatus.PROCESSING -> Palette.accent2
    ItemStatus.DONE -> Palette.green
    ItemStatus.ERROR -> Palette.red
    ItemStatus.SKIPPED -> Palette.yellow
}

private fun fmtReal(sec: Double): String =
    if (sec < 60) "%.1f с".format(sec).replace('.', ',') else Formats.fmtDur(sec)

@Composable
internal fun ActionChip(text: String, icon: ImageVector, color: Color = Palette.accent2, onClick: () -> Unit) {
    val shape = RoundedCornerShape(12.dp)
    Surface(
        color = Palette.panel2,
        shape = shape,
        border = BorderStroke(1.dp, Palette.border),
        modifier = Modifier.clip(shape).clickable(role = Role.Button, onClick = onClick),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, contentDescription = null, tint = color, modifier = Modifier.size(18.dp))
            Spacer(Modifier.width(6.dp))
            Text(text, color = color, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun QueueItemCard(vm: AppViewModel, item: QueueItem) {
    val ctx = LocalContext.current
    SectionCard {
        Row(verticalAlignment = Alignment.Top) {
            Column(Modifier.weight(1f)) {
                Text(
                    item.displayName(),
                    color = Palette.fg,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
                Spacer(Modifier.height(4.dp))
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(9.dp).clip(CircleShape).background(queueStatusColor(item)))
                    Spacer(Modifier.width(8.dp))
                    Text(queryStatus(item), color = queueStatusColor(item), fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                }
                val meta = ArrayList<String>()
                item.durationSec?.let { meta.add("длительность ${Formats.fmtDur(it)}") }
                if (item.status == ItemStatus.PENDING && item.estSec != null) meta.add("≈ ${Formats.fmtDur(item.estSec)}")
                item.realSec?.let { meta.add("факт ${fmtReal(it)}") }
                if (item.isRecording) meta.add("с микрофона")
                if (meta.isNotEmpty()) {
                    Text(meta.joinToString("  ·  "), color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.padding(top = 4.dp))
                }
            }
            if (item.status != ItemStatus.PROCESSING) {
                AppIconButton(
                    icon = AppIcons.Close,
                    contentDescription = "Убрать из очереди",
                    onClick = { vm.removeItem(item.id) },
                    tint = Palette.muted,
                )
            }
        }
        if (item.status == ItemStatus.PROCESSING) {
            Spacer(Modifier.height(10.dp))
            InlineProgress(item.progress)
        }
        item.error?.let {
            Spacer(Modifier.height(6.dp))
            ErrorNotice(it, color = Palette.red)
        }
        if (item.status == ItemStatus.DONE) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip("Открыть", AppIcons.FileText) { vm.openResult(item.id) }
                if (!item.aiText.isNullOrBlank()) {
                    ActionChip("Саммари", AppIcons.Sparkles) { vm.openResult(item.id, showAi = true) }
                }
                ActionChip("Поделиться", AppIcons.Share) {
                    ResultExporter.shareText(ctx, item.resultBase() + ".txt", "text/plain", item.resultText ?: "")
                }
                ActionChip("Повторить", AppIcons.Refresh) { vm.reprocessItem(item.id) }
            }
            if (item.aiError != null && item.aiText.isNullOrBlank()) {
                Spacer(Modifier.height(8.dp))
                ErrorNotice("Саммари не готово: ${item.aiError}", color = Palette.yellow)
            }
            val saved = listOfNotNull(item.txtFile, item.srtFile, item.aiFile)
            Spacer(Modifier.height(8.dp))
            Text(
                if (saved.isNotEmpty()) "Сохранено: " + saved.joinToString(", ")
                else "Не удалось сохранить в «Загрузки» — доступно «Поделиться»",
                color = if (saved.isNotEmpty()) Palette.muted else Palette.yellow,
                fontSize = 13.sp,
                lineHeight = 18.sp,
            )
        }
        if (item.status == ItemStatus.ERROR || item.status == ItemStatus.SKIPPED) {
            Spacer(Modifier.height(10.dp))
            FlowRow(
                Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ActionChip("Повторить", AppIcons.Refresh) { vm.reprocessItem(item.id) }
            }
        }
    }
}

/** Текст статуса без многоточия-обрезки (для карточек). */
private fun queryStatus(item: QueueItem): String = when (item.status) {
    ItemStatus.PENDING -> "Ожидает обработки"
    ItemStatus.PROCESSING -> "Распознаю… ${(item.progress.coerceIn(0f, 1f) * 100).roundToInt()}%"
    ItemStatus.DONE -> "Готово"
    ItemStatus.ERROR -> "Ошибка"
    ItemStatus.SKIPPED -> "Пропущен"
}

@Composable
private fun EmptyQueueHint() {
    Column(
        Modifier.fillMaxWidth().padding(vertical = 22.dp, horizontal = 24.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        Icon(AppIcons.Queue, contentDescription = null, tint = Palette.field, modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(10.dp))
        Text("Очередь пуста", style = MaterialTheme.typography.titleMedium, color = Palette.fg)
        Spacer(Modifier.height(4.dp))
        Text(
            "Добавьте файлы кнопками выше или запишите речь в разделе «Диктофон».",
            color = Palette.muted,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            textAlign = TextAlign.Center,
        )
    }
}

@Composable
private fun BottomActionBar(vm: AppViewModel, state: UiState) {
    val hasPending = state.items.any { it.status == ItemStatus.PENDING }
    val hasDone = state.items.any { it.status == ItemStatus.DONE }
    Column(Modifier.fillMaxWidth().padding(top = 8.dp, bottom = 8.dp)) {
        val dp = state.downloadProgress
        if (dp != null) {
            InlineProgress(dp, color = Palette.yellow)
            Spacer(Modifier.height(8.dp))
        }
        Text(
            state.status,
            color = Palette.muted,
            fontSize = 14.sp,
            lineHeight = 19.sp,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        )
        if (state.busy) {
            PrimaryButton(
                text = if (state.stopNowRequested) "Остановка…" else "Остановить обработку",
                icon = AppIcons.Stop,
                onClick = { vm.stopProcessingNow() },
                enabled = !state.stopNowRequested,
                containerColor = Palette.record,
                contentColor = Color.White,
                modifier = Modifier.fillMaxWidth(),
                height = 58.dp,
            )
            Spacer(Modifier.height(8.dp))
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                SecondaryButton(
                    text = "Стоп после текущего",
                    icon = AppIcons.Stop,
                    onClick = { vm.requestStop() },
                    enabled = !state.stopRequested,
                    modifier = Modifier.weight(1f),
                    height = 48.dp,
                )
                if (hasDone) {
                    TextButton(
                        onClick = { vm.clearFinished() },
                        enabled = false,
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Очистить готовые", color = Palette.field, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        } else {
            PrimaryButton(
                text = "Начать обработку",
                icon = AppIcons.Play,
                onClick = { vm.startProcessing() },
                // Обработку можно запускать и во время записи — они работают параллельно.
                enabled = !state.downloading && hasPending,
                containerColor = Palette.green,
                contentColor = Palette.onGreen,
                modifier = Modifier.fillMaxWidth(),
                height = 58.dp,
            )
            if (hasDone) {
                Row(Modifier.fillMaxWidth().padding(top = 4.dp), horizontalArrangement = Arrangement.End) {
                    TextButton(
                        onClick = { vm.clearFinished() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                    ) {
                        Text("Очистить готовые", color = Palette.accent2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
                    }
                }
            }
        }
    }
}
