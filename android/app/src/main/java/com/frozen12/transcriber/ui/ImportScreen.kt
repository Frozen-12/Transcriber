package com.frozen12.transcriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frozen12.transcriber.engine.DeviceRecording
import com.frozen12.transcriber.engine.Formats
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Полноэкранный список записей из медиатеки устройства (системный Диктофон и др.). */
@Composable
fun ImportScreen(vm: AppViewModel, state: UiState) {
    BackHandler { vm.closeImport() }
    Column(
        Modifier
            .fillMaxSize()
            .background(Palette.bg)
            .safeDrawingPadding()
            .padding(horizontal = 16.dp),
    ) {
        TopBackBar(title = "Записи диктофона", onBack = { vm.closeImport() }) {
            AppIconButton(
                icon = AppIcons.Refresh,
                contentDescription = "Обновить список",
                onClick = { vm.refreshImport() },
                enabled = !state.importLoading,
                tint = Palette.accent2,
            )
        }
        val err = state.importError
        when {
            state.importLoading -> {
                Box(Modifier.fillMaxWidth().weight(1f), contentAlignment = Alignment.Center) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally) {
                        CircularProgressIndicator(color = Palette.accent, trackColor = Palette.panel2)
                        Spacer(Modifier.height(14.dp))
                        Text("Поиск записей…", color = Palette.muted, fontSize = 15.sp)
                    }
                }
            }
            err != null -> {
                Column(Modifier.fillMaxWidth().padding(top = 12.dp)) {
                    ErrorNotice(err)
                    Spacer(Modifier.height(12.dp))
                    SecondaryButton(
                        text = "Повторить",
                        icon = AppIcons.Refresh,
                        onClick = { vm.refreshImport() },
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
            }
            state.importItems.isEmpty() -> {
                Column(
                    Modifier.fillMaxWidth().weight(1f).padding(horizontal = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.Center,
                ) {
                    Icon(AppIcons.Folder, contentDescription = null, tint = Palette.field, modifier = Modifier.size(52.dp))
                    Spacer(Modifier.height(12.dp))
                    Text("Записей не найдено", style = MaterialTheme.typography.titleLarge, color = Palette.fg)
                    Spacer(Modifier.height(6.dp))
                    Text(
                        "Запишите что-нибудь в штатном «Диктофоне» или добавьте файл кнопкой «Выбрать файлы» в разделе «Файлы».",
                        color = Palette.muted,
                        fontSize = 15.sp,
                        lineHeight = 22.sp,
                        textAlign = TextAlign.Center,
                    )
                }
            }
            else -> {
                Text(
                    "Найдено записей: ${state.importItems.size}. Отметьте нужные — они встанут в очередь распознавания.",
                    color = Palette.muted,
                    fontSize = 14.sp,
                    lineHeight = 20.sp,
                    modifier = Modifier.padding(bottom = 10.dp),
                )
                LazyColumn(
                    Modifier.weight(1f),
                    verticalArrangement = Arrangement.spacedBy(8.dp),
                    contentPadding = PaddingValues(bottom = 8.dp),
                ) {
                    items(state.importItems, key = { it.id }) { rec ->
                        ImportRow(
                            rec = rec,
                            selected = rec.id in state.importSelected,
                            onToggle = { vm.toggleImport(rec.id) },
                        )
                    }
                }
                PrimaryButton(
                    text = if (state.importSelected.isEmpty()) "Добавить в очередь"
                    else "Добавить в очередь (${state.importSelected.size})",
                    icon = AppIcons.Plus,
                    onClick = { vm.addSelectedImports() },
                    enabled = state.importSelected.isNotEmpty(),
                    modifier = Modifier.fillMaxWidth().padding(vertical = 10.dp),
                    height = 58.dp,
                )
            }
        }
    }
}

@Composable
private fun ImportRow(rec: DeviceRecording, selected: Boolean, onToggle: () -> Unit) {
    val shape = RoundedCornerShape(18.dp)
    Surface(
        color = if (selected) Palette.panel2 else Palette.panel,
        shape = shape,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Palette.accent else Palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .toggleable(value = selected, role = Role.Checkbox, onValueChange = { onToggle() }),
    ) {
        Row(
            Modifier.padding(horizontal = 10.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Checkbox(
                checked = selected,
                onCheckedChange = null,
                colors = CheckboxDefaults.colors(
                    checkedColor = Palette.accentStrong,
                    checkmarkColor = Color.White,
                    uncheckedColor = Palette.field,
                ),
            )
            Spacer(Modifier.width(8.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    rec.name,
                    color = Palette.fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    lineHeight = 22.sp,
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
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
}
