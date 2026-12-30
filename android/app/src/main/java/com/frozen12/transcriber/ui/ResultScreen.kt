package com.frozen12.transcriber.ui

import android.content.ClipData
import android.content.ClipboardManager
import android.os.Build
import android.widget.Toast
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.export.ResultExporter

// Подсветка реплик не меняет исходный текст при выделении, копировании и отправке.
private val speakerPrefix = Regex("""(?m)^(?:\[[^\]\n]+] )?((?:Участник (\d+)|Я|Собеседник):)""")

private fun readableText(text: String) = buildAnnotatedString {
    append(text)
    val colors = listOf(Palette.accent2, Palette.green, Palette.yellow, Palette.red)
    for (match in speakerPrefix.findAll(text)) {
        val label = match.groups[1] ?: continue
        val number = when (label.value) {
            "Я:" -> 1
            "Собеседник:" -> 2
            else -> match.groupValues[2].toIntOrNull() ?: continue
        }
        if (number < 1) continue
        addStyle(SpanStyle(color = colors[(number - 1) % colors.size], fontWeight = FontWeight.SemiBold),
            label.range.first, label.range.last + 1)
    }
}

@Composable
fun ResultScreen(vm: AppViewModel, state: UiState, item: QueueItem) {
    BackHandler { vm.closeResult() }
    val ctx = LocalContext.current
    val archived = state.processed.firstOrNull { it.id == state.resultProcessedId }
        ?: state.processed.firstOrNull { it.sourceKey == item.uri.toString() }
    val hasAi = !item.aiText.isNullOrBlank()
    var ai by rememberSaveable(item.id) { mutableStateOf(state.resultShowAi && hasAi) }
    var hadAi by remember(item.id) { mutableStateOf(hasAi) }
    LaunchedEffect(hasAi) {
        if (hasAi && !hadAi) ai = true
        hadAi = hasAi
    }
    val showingAi = ai && hasAi
    val text = (if (showingAi) item.aiText else item.resultText).orEmpty().trim()
    val name = item.resultBase() + if (showingAi) ".ai.txt" else ".txt"
    val summaryBusy = archived != null && state.summaryBusyId == archived.id
    val canSummarize = archived != null && !archived.resultText.isNullOrBlank()
    Box(Modifier.fillMaxSize().background(Palette.bg).safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
        Column(Modifier.widthIn(max = 680.dp).fillMaxSize().padding(horizontal = 16.dp)) {
            TopBackBar("Результат", vm::closeResult) {
                AppIconButton(AppIcons.Copy, if (showingAi) "Скопировать саммари" else "Скопировать текст", {
                    runCatching { ctx.getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText(name, text)) }
                        .onFailure { Toast.makeText(ctx, "Не удалось скопировать. Попробуйте «Поделиться».", Toast.LENGTH_LONG).show() }
                        .onSuccess { if (Build.VERSION.SDK_INT < 33) Toast.makeText(ctx, "Текст скопирован", Toast.LENGTH_SHORT).show() }
                }, enabled = text.isNotEmpty())
                AppIconButton(AppIcons.Share, if (showingAi) "Поделиться саммари" else "Поделиться текстом", {
                    ResultExporter.shareText(ctx, name, "text/plain", text)
                }, tint = Palette.accent2)
            }
            if (hasAi) {
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ChipButton("Текст", !showingAi, Modifier.weight(1f)) { ai = false }
                    ChipButton("Саммари", showingAi, Modifier.weight(1f)) { ai = true }
                }
            }
            val transcriptScroll = rememberScrollState()
            val summaryScroll = rememberScrollState()
            Column(Modifier.weight(1f).verticalScroll(if (showingAi) summaryScroll else transcriptScroll)
                .padding(horizontal = 4.dp, vertical = 16.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                SectionLabel(item.topic?.takeIf { it.isNotBlank() } ?: item.resultBase())
                val info = buildList {
                    if (!item.topic.isNullOrBlank()) add(item.name)
                    item.durationSec?.let { add(Formats.fmtDur(it)) }
                    if (item.isRecording) add(if (item.isCall) "Звонок" else "Микрофон")
                    item.realSec?.let { add("Обработка: %.1f с".format(it)) }
                }
                if (info.isNotEmpty()) Text(info.joinToString("  ·  "), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                HorizontalDivider(color = Palette.border)
                SelectionContainer {
                    Text(remember(text) { readableText(text.ifBlank { "Речь не распознана. Проверьте язык и повторите обработку." }) },
                        style = MaterialTheme.typography.bodyLarge, color = Palette.fg)
                }
                item.aiError?.let {
                    ErrorNotice(if (hasAi) "Не удалось обновить саммари: $it" else "Саммари не готово: $it")
                }
                if (canSummarize) {
                    state.summaryNotice?.let { ErrorNotice(it) }
                    if (summaryBusy) {
                        Text("Подготовка саммари по готовой расшифровке…", color = Palette.accent2,
                            style = MaterialTheme.typography.bodySmall)
                        IndeterminateProgress(Modifier.padding(top = 6.dp))
                        LinkButton("Остановить подготовку") { vm.cancelSummary() }
                    } else {
                        SecondaryButton(
                            if (hasAi) "Обновить саммари" else "Подготовить саммари",
                            {
                                if (hasAi) ai = true
                                vm.prepareSummary(archived!!.id)
                            },
                            Modifier.fillMaxWidth(),
                            icon = AppIcons.Sparkles,
                        )
                        Text(
                            if (hasAi) "По сохранённой расшифровке — аудио не распознаётся заново."
                            else "По готовой расшифровке — без повторного распознавания аудио.",
                            color = Palette.muted, style = MaterialTheme.typography.bodySmall,
                        )
                    }
                }
                val paths = listOfNotNull(item.txtFile, item.aiFile, item.srtFile)
                if (paths.isNotEmpty()) SectionCard(inset = 4.dp) {
                    var expanded by rememberSaveable(item.id) { mutableStateOf(false) }
                    OptionRow(AppIcons.Library, if (expanded) "Скрыть пути к файлам" else "Сохранённые файлы",
                        listOfNotNull(item.txtFile?.let { "Текст" }, item.aiFile?.let { "Саммари" }, item.srtFile?.let { "Субтитры" })
                            .joinToString(" · "), Palette.green) { expanded = !expanded }
                    if (expanded) paths.forEach {
                        Text(it, Modifier.padding(bottom = 8.dp), color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                    }
                }
                item.srtText?.let { srt ->
                    SecondaryButton("Поделиться субтитрами", {
                        ResultExporter.shareText(ctx, item.resultBase() + ".srt", "application/x-subrip", srt)
                    }, Modifier.fillMaxWidth(), icon = AppIcons.Subtitles)
                }
            }
        }
    }
}
