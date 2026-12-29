package com.frozen12.transcriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.export.ResultExporter

/** Экран результата: вкладки «Текст» и «Саммари», крупный читаемый текст, пути сохранения. */
@Composable
fun ResultScreen(vm: AppViewModel, state: UiState, item: QueueItem) {
    BackHandler { vm.closeResult() }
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
            .padding(horizontal = 16.dp),
    ) {
        TopBackBar(title = base, onBack = { vm.closeResult() }) {
            AppIconButton(
                icon = AppIcons.Share,
                contentDescription = if (showingAi) "Поделиться саммари" else "Поделиться текстом",
                tint = Palette.accent2,
                onClick = {
                    if (showingAi) {
                        ResultExporter.shareText(ctx, base + ".ai.txt", "text/plain", item.aiText ?: "")
                    } else {
                        ResultExporter.shareText(ctx, base + ".txt", "text/plain", item.resultText ?: "")
                    }
                },
            )
        }
        val meta = ArrayList<Pair<ImageVector?, String>>()
        item.durationSec?.let { meta.add(AppIcons.Clock to Formats.fmtDur(it)) }
        item.realSec?.let { meta.add(null to "факт ${resultFmtReal(it)}") }
        if (item.isRecording) meta.add(AppIcons.Mic to "с микрофона")
        if (meta.isNotEmpty()) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                meta.forEach { (icon, text) ->
                    Pill(text = text, icon = icon, color = Palette.muted, background = Palette.panel2)
                }
            }
        }
        if (hasAi) {
            Row(
                Modifier.fillMaxWidth().padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
            ) {
                ResultTab("Текст", AppIcons.FileText, selected = tab == 0, modifier = Modifier.weight(1f)) { tab = 0 }
                ResultTab("Саммари", AppIcons.Sparkles, selected = tab == 1, modifier = Modifier.weight(1f)) { tab = 1 }
            }
        }
        Surface(
            color = Palette.panel,
            shape = RoundedCornerShape(24.dp),
            border = BorderStroke(1.dp, Palette.border),
            modifier = Modifier.weight(1f).fillMaxWidth(),
        ) {
            Column(
                Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(18.dp),
            ) {
                SelectionContainer {
                    Text(
                        if (showingAi) item.aiText!!.trim()
                        else item.resultText?.trim().orEmpty().ifEmpty { "(пусто — речь не распознана)" },
                        style = MaterialTheme.typography.bodyLarge,
                        color = Palette.fg,
                    )
                }
            }
        }
        if (item.aiError != null) {
            Spacer(Modifier.height(8.dp))
            ErrorNotice("Саммари не готово: ${item.aiError}", color = Palette.yellow)
        }
        Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
            item.txtFile?.let { SavedLine(AppIcons.FileText, "Текст", it) }
            item.aiFile?.let { SavedLine(AppIcons.Sparkles, "Саммари", it) }
            if (item.srtText != null && item.srtFile != null) {
                val srtText = item.srtText
                SavedLine(
                    icon = AppIcons.Subtitles,
                    label = "Субтитры",
                    path = item.srtFile,
                    action = {
                        LinkButton("Поделиться .srt") {
                            ResultExporter.shareText(ctx, base + ".srt", "application/x-subrip", srtText)
                        }
                    },
                )
            }
        }
    }
}

@Composable
private fun ResultTab(
    label: String,
    icon: ImageVector,
    selected: Boolean,
    modifier: Modifier = Modifier,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    Surface(
        color = if (selected) Palette.accentStrong else Palette.panel2,
        shape = shape,
        border = BorderStroke(1.dp, if (selected) Palette.accentStrong else Palette.border),
        modifier = modifier.height(48.dp).clip(shape).clickable(role = Role.Tab, onClick = onClick),
    ) {
        Row(
            Modifier.fillMaxSize(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.Center,
        ) {
            Icon(icon, contentDescription = null, tint = if (selected) Color.White else Palette.muted, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(8.dp))
            Text(
                label,
                color = if (selected) Color.White else Palette.fg,
                fontSize = 15.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            )
        }
    }
}

@Composable
private fun SavedLine(
    icon: ImageVector,
    label: String,
    path: String,
    action: (@Composable () -> Unit)? = null,
) {
    Row(
        Modifier.fillMaxWidth().padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(icon, contentDescription = null, tint = Palette.field, modifier = Modifier.size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(
            "$label: $path",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            modifier = Modifier.weight(1f),
        )
        if (action != null) action()
    }
}

private fun resultFmtReal(sec: Double): String =
    if (sec < 60) "%.1f с".format(sec).replace('.', ',') else Formats.fmtDur(sec)
