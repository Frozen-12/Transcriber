package com.frozen12.transcriber.ui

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
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.Button
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.CheckboxDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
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
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

@Composable
internal fun narrowTextLayout() = LocalConfiguration.current.screenWidthDp / LocalDensity.current.fontScale < 280

@Composable
fun ScreenHeader(title: String, action: @Composable () -> Unit = {}) {
    if (narrowTextLayout()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 8.dp)) {
            Text(title, style = MaterialTheme.typography.headlineLarge, color = Palette.fg,
                modifier = Modifier.semantics { heading() })
            action()
        }
        return
    }
    Row(Modifier.fillMaxWidth().padding(vertical = 8.dp).heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, style = MaterialTheme.typography.headlineLarge, color = Palette.fg,
            modifier = Modifier.weight(1f).semantics { heading() })
        action()
    }
}

@Composable
fun OptionRow(
    icon: ImageVector, title: String, detail: String, tint: Color = Palette.accent2,
    enabled: Boolean = true, onClick: () -> Unit,
) {
    Row(
        Modifier.fillMaxWidth().clip(MaterialTheme.shapes.small)
            .clickable(enabled = enabled, role = Role.Button, onClick = onClick)
            .heightIn(min = 68.dp).padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val compact = narrowTextLayout()
        if (!compact) IconTile(icon, tint)
        Column(Modifier.weight(1f).padding(start = if (compact) 0.dp else 12.dp, end = 8.dp)) {
            Text(title, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
            Text(detail, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        }
        if (enabled) Icon(AppIcons.ChevronRight, null, tint = Palette.muted, modifier = Modifier.size(22.dp))
    }
}

@Composable
fun IconTile(icon: ImageVector, tint: Color) {
    Box(Modifier.size(40.dp).background(tint.copy(alpha = 0.12f), RoundedCornerShape(13.dp)), contentAlignment = Alignment.Center) {
        Icon(icon, null, tint = tint, modifier = Modifier.size(22.dp))
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun OptionsSheet(title: String, onClose: () -> Unit, content: @Composable ColumnScope.() -> Unit) {
    ModalBottomSheet(onDismissRequest = onClose, containerColor = Palette.panel,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        Column(Modifier.fillMaxWidth().padding(start = 20.dp, end = 20.dp, bottom = 16.dp)) {
            SectionLabel(title)
            Spacer(Modifier.height(12.dp))
            content()
        }
    }
}

data class MenuAction(val title: String, val icon: ImageVector, val destructive: Boolean = false, val run: () -> Unit)

@Composable
fun MoreActions(description: String, actions: List<MenuAction>) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        AppIconButton(AppIcons.More, description, { expanded = true })
        DropdownMenu(expanded, { expanded = false }, containerColor = Palette.panel2) {
            actions.forEach { action ->
                val color = if (action.destructive) Palette.red else Palette.fg
                DropdownMenuItem(
                    text = { Text(action.title, color = color) },
                    leadingIcon = { Icon(action.icon, null, tint = color, modifier = Modifier.size(20.dp)) },
                    onClick = { expanded = false; action.run() },
                )
            }
        }
    }
}

@Composable
fun ConfirmRemoval(title: String, detail: String, onDismiss: () -> Unit, onConfirm: () -> Unit, confirm: String = "Удалить") {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(title) },
        text = { Text(detail) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(confirm, color = Palette.red) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text("Отмена") } },
    )
}

@Composable
fun StatusLine(text: String) {
    if (text.isNotBlank() && text != "Готов к работе") {
        Text(text, Modifier.fillMaxWidth().padding(vertical = 4.dp).semantics { liveRegion = LiveRegionMode.Polite },
            style = MaterialTheme.typography.bodySmall, color = Palette.muted)
    }
}

/** Верхняя панель вложенного экрана (результат, импорт): стрелка «Назад», заголовок, действия. */
@Composable
fun TopBackBar(
    title: String,
    onBack: () -> Unit,
    actions: @Composable RowScope.() -> Unit = {},
) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 4.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        AppIconButton(
            icon = AppIcons.ArrowBack,
            contentDescription = "Назад",
            onClick = onBack,
            tint = Palette.fg,
        )
        Text(
            title,
            style = MaterialTheme.typography.titleLarge,
            color = Palette.fg,
            maxLines = 2, autoSize = TextAutoSize.StepBased(12.sp, 20.sp),
            modifier = Modifier.weight(1f).padding(start = 4.dp),
        )
        actions()
    }
}

@Composable
fun SectionCard(
    title: String? = null,
    modifier: Modifier = Modifier,
    inset: Dp = 14.dp,
    content: @Composable ColumnScope.() -> Unit,
) {
    Surface(
        color = Palette.panel,
        shape = RoundedCornerShape(22.dp),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = inset)) {
            if (title != null) {
                SectionLabel(title)
                Spacer(Modifier.height(10.dp))
            }
            content()
        }
    }
}

@Composable
fun SectionLabel(text: String, modifier: Modifier = Modifier) {
    Text(
        text,
        color = Palette.fg,
        style = MaterialTheme.typography.titleLarge,
        modifier = modifier.semantics { heading() },
    )
}

@Composable
fun PrimaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    containerColor: Color = Palette.accent,
    contentColor: Color = Palette.onAccent,
    height: Dp = 56.dp,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = height),
        shape = RoundedCornerShape(16.dp),
        colors = ButtonDefaults.buttonColors(
            containerColor = containerColor,
            contentColor = contentColor,
            disabledContainerColor = Palette.panel2,
            disabledContentColor = Palette.muted,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(10.dp))
        }
        Text(text, fontSize = 16.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun SecondaryButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    icon: ImageVector? = null,
    height: Dp = 56.dp,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.heightIn(min = height),
        shape = RoundedCornerShape(16.dp),
        border = BorderStroke(1.dp, Palette.border),
        colors = ButtonDefaults.buttonColors(
            containerColor = Palette.panel2,
            contentColor = Palette.fg,
            disabledContainerColor = Palette.panel2,
            disabledContentColor = Palette.muted,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(8.dp))
        }
        Text(text, fontSize = 15.sp, fontWeight = FontWeight.SemiBold, textAlign = TextAlign.Center)
    }
}

@Composable
fun AppIconButton(
    icon: ImageVector,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    tint: Color = Palette.muted,
) {
    IconButton(onClick = onClick, enabled = enabled, modifier = modifier.size(48.dp)) {
        Icon(
            icon,
            contentDescription = contentDescription,
            tint = if (enabled) tint else Palette.field,
            modifier = Modifier.size(26.dp),
        )
    }
}

@Composable
fun RadioMark(selected: Boolean, enabled: Boolean = true) {
    val color = when {
        !enabled -> Palette.field
        selected -> Palette.accent
        else -> Palette.field
    }
    Box(
        Modifier
            .size(22.dp)
            .clip(CircleShape)
            .border(2.dp, color, CircleShape),
        contentAlignment = Alignment.Center,
    ) {
        if (selected) {
            Box(Modifier.size(10.dp).clip(CircleShape).background(color))
        }
    }
}

@Composable
fun ChoiceRow(
    selected: Boolean,
    enabled: Boolean,
    title: String,
    subtitle: String? = null,
    badge: String? = null,
    badgeColor: Color = Palette.muted,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(16.dp)
    Surface(
        color = if (selected) Palette.panel2 else Palette.panel,
        shape = shape,
        border = BorderStroke(if (selected) 2.dp else 1.dp, if (selected) Palette.accent else Palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .padding(vertical = 4.dp)
            .clip(shape)
            .selectable(selected, enabled = enabled, role = Role.RadioButton, onClick = onClick),
    ) {
        Row(
            Modifier.heightIn(min = 48.dp).padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            RadioMark(selected = selected, enabled = enabled)
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(
                    title,
                    color = if (enabled) Palette.fg else Palette.muted,
                    fontWeight = FontWeight.SemiBold,
                    fontSize = 16.sp,
                    lineHeight = 22.sp,
                )
                if (badge != null) {
                    Text(badge, color = badgeColor, fontSize = 13.sp, fontWeight = FontWeight.Medium)
                }
                if (subtitle != null) {
                    Spacer(Modifier.height(2.dp))
                    Text(subtitle, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
        }
    }
}

@Composable
fun CheckRow(
    label: String,
    checked: Boolean,
    onChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    supporting: String? = null,
    enabled: Boolean = true,
) {
    Row(
        modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(12.dp))
            .toggleable(value = checked, enabled = enabled, role = Role.Checkbox, onValueChange = onChange)
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Checkbox(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = CheckboxDefaults.colors(
                checkedColor = Palette.accentStrong,
                checkmarkColor = Color.White,
                uncheckedColor = Palette.field,
                disabledCheckedColor = Palette.panel3,
                disabledUncheckedColor = Palette.field,
            ),
        )
        Spacer(Modifier.width(8.dp))
        Column(Modifier.weight(1f)) {
            Text(
                label,
                color = if (enabled) Palette.fg else Palette.muted,
                fontSize = 16.sp,
                lineHeight = 22.sp,
                fontWeight = FontWeight.Medium,
            )
            if (supporting != null) {
                Text(supporting, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
            }
        }
    }
}

@Composable
fun ChipButton(
    label: String,
    selected: Boolean,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val shape = RoundedCornerShape(14.dp)
    val container = when {
        selected -> Palette.panel3
        else -> Palette.panel2
    }
    Surface(
        color = container,
        shape = shape,
        border = BorderStroke(1.dp, if (selected) Palette.accent else Palette.border),
        modifier = modifier
            .heightIn(min = 48.dp)
            .clip(shape)
            .selectable(selected, enabled = enabled, role = Role.Tab, onClick = onClick),
    ) {
        Box(Modifier.fillMaxWidth().padding(horizontal = 6.dp, vertical = 10.dp), contentAlignment = Alignment.Center) {
            Text(
                label,
                color = when {
                    !enabled -> Palette.muted
                    selected -> Color.White
                    else -> Palette.fg
                },
                fontSize = 14.sp,
                fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                textAlign = TextAlign.Center,
            )
        }
    }
}

/** Строка с иконкой, заголовком, пояснением и переключателем. */
@Composable
fun SwitchRow(
    icon: ImageVector,
    title: String,
    subtitle: String,
    checked: Boolean,
    enabled: Boolean = true,
    tint: Color = Palette.accent2,
    onChange: (Boolean) -> Unit,
) {
    Row(
        Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clip(RoundedCornerShape(14.dp))
            .toggleable(value = checked, enabled = enabled, role = Role.Switch, onValueChange = onChange)
            .padding(vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (!narrowTextLayout()) {
            IconTile(icon, tint)
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(title, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
            Text(subtitle, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
        }
        Spacer(Modifier.width(8.dp))
        Switch(
            checked = checked,
            onCheckedChange = null,
            enabled = enabled,
            colors = SwitchDefaults.colors(
                checkedThumbColor = Palette.onAccent,
                checkedTrackColor = Palette.accent,
                uncheckedThumbColor = Palette.muted,
                uncheckedTrackColor = Palette.panel2,
                uncheckedBorderColor = Palette.field,
                disabledUncheckedTrackColor = Palette.panel2,
            ),
        )
    }
}

@Composable
fun ErrorNotice(
    text: String,
    modifier: Modifier = Modifier,
    color: Color = Palette.yellow,
) {
    Row(modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalAlignment = Alignment.Top) {
        Icon(AppIcons.Warning, contentDescription = null, tint = color, modifier = Modifier.padding(top = 1.dp).size(18.dp))
        Spacer(Modifier.width(8.dp))
        Text(text, color = color, fontSize = 13.sp, lineHeight = 19.sp, modifier = Modifier.weight(1f))
    }
}

@Composable
fun InlineProgress(progress: Float, modifier: Modifier = Modifier, color: Color = Palette.accent) {
    androidx.compose.material3.LinearProgressIndicator(
        progress = { progress.coerceIn(0f, 1f) },
        modifier = modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        color = color,
        trackColor = Palette.panel2,
    )
}

/** Анимированный индикатор для этапов без измеримого прогресса (загрузка модели, декодирование). */
@Composable
fun IndeterminateProgress(modifier: Modifier = Modifier, color: Color = Palette.accent) {
    androidx.compose.material3.LinearProgressIndicator(
        modifier = modifier.fillMaxWidth().height(6.dp).clip(RoundedCornerShape(3.dp)),
        color = color,
        trackColor = Palette.panel2,
    )
}

@Composable
fun LinkButton(text: String, modifier: Modifier = Modifier, onClick: () -> Unit) {
    TextButton(onClick = onClick, modifier = modifier, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)) {
        Text(text, color = Palette.accent2, fontSize = 14.sp, fontWeight = FontWeight.SemiBold)
    }
}
