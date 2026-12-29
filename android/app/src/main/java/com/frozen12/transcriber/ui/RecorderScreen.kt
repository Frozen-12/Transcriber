package com.frozen12.transcriber.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.recorder.RecorderController
import com.frozen12.transcriber.recorder.RecorderService

/**
 * Раздел «Диктофон»: большая кнопка записи, настройки живой расшифровки и крупное окно
 * с текстом, который TinyASR печатает во время записи.
 */
@Composable
fun RecorderScreen(vm: AppViewModel, state: UiState, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    val rec = state.recorder

    val recordPermLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { res ->
        if (res[Manifest.permission.RECORD_AUDIO] == true) vm.startRecording()
        else vm.setStatus("Нужно разрешение на микрофон (Настройки Android → Приложения → Умный диктофон)")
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

    Column(modifier.fillMaxSize().padding(horizontal = 16.dp)) {
        ScreenHeader("Умный диктофон", "Запись, расшифровка и конспект — локально")
        if (rec.active || rec.starting) {
            Column(Modifier.weight(1f)) {
                ActiveControlCard(vm, state)
                Spacer(Modifier.height(12.dp))
                LiveTranscriptPanel(rec = rec, modifier = Modifier.weight(1f))
            }
        } else {
            Column(
                Modifier.weight(1f).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                IdleHeroCard(vm, state, ::onRecordClick)
                if (state.status.isNotBlank() && state.status != "Готов к работе") {
                    Text(
                        state.status,
                        color = Palette.muted,
                        fontSize = 14.sp,
                        lineHeight = 20.sp,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
                state.items.lastOrNull { it.isRecording }?.let { last ->
                    LastRecordingCard(vm, last)
                }
                LiveTranscriptPanel(
                    rec = rec,
                    modifier = Modifier.fillMaxWidth().heightIn(min = 230.dp),
                )
                Spacer(Modifier.height(4.dp))
            }
        }
    }
}

@Composable
private fun IdleHeroCard(vm: AppViewModel, state: UiState, onStart: () -> Unit) {
    val canRecord = !state.busy && !state.downloading
    Surface(
        color = Palette.panel,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(1.dp, Palette.border),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(
            Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Box(
                Modifier
                    .size(116.dp)
                    .clip(CircleShape)
                    .background(if (canRecord) Palette.record.copy(alpha = 0.14f) else Palette.panel2),
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    Modifier
                        .size(96.dp)
                        .clip(CircleShape)
                        .background(
                            Brush.verticalGradient(
                                listOf(
                                    if (canRecord) Palette.record else Palette.panel3,
                                    if (canRecord) Palette.recordDark else Palette.panel3,
                                )
                            )
                        )
                        .clickable(
                            enabled = canRecord,
                            role = Role.Button,
                            onClickLabel = "Начать запись",
                            onClick = onStart,
                        ),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        AppIcons.Mic,
                        contentDescription = null,
                        tint = if (canRecord) Color.White else Palette.muted,
                        modifier = Modifier.size(42.dp),
                    )
                }
            }
            Spacer(Modifier.height(10.dp))
            Text(
                when {
                    state.downloading -> "Идёт загрузка модели…"
                    state.busy -> "Идёт обработка файлов…"
                    else -> "Начать запись"
                },
                style = MaterialTheme.typography.titleLarge,
                color = if (canRecord) Palette.fg else Palette.muted,
            )
            Spacer(Modifier.height(2.dp))
            Text(
                when {
                    state.downloading -> "Дождитесь окончания загрузки — запись станет доступна"
                    state.busy -> "Запись доступна после завершения обработки очереди"
                    else -> "Нажмите, чтобы записать речь с микрофона"
                },
                style = MaterialTheme.typography.bodyMedium,
                color = Palette.muted,
                textAlign = TextAlign.Center,
            )
            HorizontalDivider(color = Palette.border, modifier = Modifier.padding(vertical = 10.dp))
            val tinyReady = state.modelReady[TranscriberModel.TINYASR] == true
            SwitchRow(
                icon = AppIcons.Waveform,
                title = "Живая расшифровка",
                subtitle = if (tinyReady) "TinyASR печатает текст во время записи"
                else "TinyASR печатает текст во время записи · модель ~45 МБ скачается при старте",
                checked = state.liveTranscriptEnabled,
                onChange = { vm.setLiveTranscriptEnabled(it) },
            )
            SwitchRow(
                icon = AppIcons.Sparkles,
                title = "Распознать после остановки",
                subtitle = "Сразу поставить запись в очередь распознавания",
                checked = state.autoProcessRecording,
                onChange = { vm.setAutoProcessRecording(it) },
            )
        }
    }
}

@Composable
private fun ActiveControlCard(vm: AppViewModel, state: UiState) {
    val rec = state.recorder
    Surface(
        color = Palette.panel,
        shape = RoundedCornerShape(26.dp),
        border = BorderStroke(1.dp, if (rec.paused) Palette.border else Palette.record.copy(alpha = 0.55f)),
        modifier = Modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (!rec.starting) {
                    PulsingDot(color = if (rec.paused) Palette.yellow else Palette.red, pulsing = !rec.paused)
                    Spacer(Modifier.width(12.dp))
                }
                Text(
                    if (rec.starting) "Подготовка…" else RecorderService.formatClock(rec.elapsedMs),
                    style = MaterialTheme.typography.displayLarge,
                    color = Palette.fg,
                    maxLines = 1,
                )
                Spacer(Modifier.weight(1f))
                if (!rec.starting) {
                    Pill(
                        text = if (rec.paused) "Пауза" else "Идёт запись",
                        color = if (rec.paused) Palette.yellow else Color(0xFFFFB4B6),
                        background = if (rec.paused) Palette.yellow.copy(alpha = 0.15f) else Palette.record.copy(alpha = 0.22f),
                    )
                }
            }
            if (rec.starting) {
                Spacer(Modifier.height(8.dp))
                Text(state.status, color = Palette.muted, fontSize = 14.sp, lineHeight = 20.sp)
                val dp = state.downloadProgress
                if (dp != null) {
                    Spacer(Modifier.height(10.dp))
                    InlineProgress(dp)
                }
            } else {
                if (rec.status.isNotBlank()) {
                    Spacer(Modifier.height(6.dp))
                    ErrorNotice(rec.status, color = Palette.yellow)
                }
                Spacer(Modifier.height(12.dp))
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                ) {
                    SecondaryButton(
                        text = if (rec.paused) "Продолжить" else "Пауза",
                        icon = if (rec.paused) AppIcons.Play else AppIcons.Pause,
                        onClick = { if (rec.paused) vm.resumeRecording() else vm.pauseRecording() },
                        enabled = !rec.starting,
                        modifier = Modifier.weight(1f),
                        height = 58.dp,
                    )
                    PrimaryButton(
                        text = "Остановить",
                        icon = AppIcons.Stop,
                        onClick = { vm.stopRecording() },
                        enabled = !rec.starting,
                        modifier = Modifier.weight(1f),
                        containerColor = Palette.record,
                        height = 58.dp,
                    )
                }
            }
        }
    }
}

@Composable
private fun PulsingDot(color: Color, pulsing: Boolean, size: Int = 14) {
    val transition = rememberInfiniteTransition(label = "recordingPulse")
    val animated by transition.animateFloat(
        initialValue = 1f,
        targetValue = 0.35f,
        animationSpec = infiniteRepeatable(tween(650, easing = FastOutSlowInEasing), RepeatMode.Reverse),
        label = "pulseAlpha",
    )
    Box(
        Modifier
            .size(size.dp)
            .clip(CircleShape)
            .background(color.copy(alpha = if (pulsing) animated else 1f))
    )
}

@Composable
private fun LiveTranscriptPanel(rec: RecorderController.State, modifier: Modifier = Modifier) {
    Surface(
        color = Palette.panel,
        shape = RoundedCornerShape(24.dp),
        border = BorderStroke(1.dp, Palette.border),
        modifier = modifier.fillMaxWidth(),
    ) {
        Column(Modifier.fillMaxSize()) {
            Row(
                Modifier.fillMaxWidth().padding(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Box(
                    Modifier.size(40.dp).clip(RoundedCornerShape(12.dp)).background(Palette.panel2),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(AppIcons.Waveform, contentDescription = null, tint = Palette.accent2, modifier = Modifier.size(24.dp))
                }
                Spacer(Modifier.width(12.dp))
                Column(Modifier.weight(1f)) {
                    Text("Живая расшифровка", style = MaterialTheme.typography.titleMedium, color = Palette.fg)
                    val caption = when {
                        !rec.liveEnabled -> "выключена"
                        rec.liveLang != null -> "TinyASR · язык: ${rec.liveLang.uppercase()}"
                        else -> "TinyASR · язык определяется автоматически"
                    }
                    Text(caption, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
                }
                if (rec.active && rec.liveEnabled) {
                    Spacer(Modifier.width(8.dp))
                    Pill(
                        text = if (rec.paused) "ПАУЗА" else "LIVE",
                        icon = AppIcons.RecordDot,
                        color = Color.White,
                        background = if (rec.paused) Palette.yellow.copy(alpha = 0.35f) else Palette.record,
                    )
                }
            }
            HorizontalDivider(color = Palette.border)
            Box(Modifier.fillMaxWidth().weight(1f)) {
                when {
                    !rec.liveEnabled -> CenteredHint(
                        icon = AppIcons.Waveform,
                        title = "Живая расшифровка выключена",
                        text = "Включите переключатель «Живая расшифровка» перед началом записи — текст будет появляться здесь по мере речи.",
                    )
                    rec.liveText.isEmpty() -> CenteredHint(
                        icon = AppIcons.Waveform,
                        title = if (rec.starting) "Подготовка расшифровки…" else "Здесь появится текст",
                        text = if (rec.starting) "Загружаем модель и открываем потоковую сессию TinyASR."
                        else if (rec.active) "Слушаю… Говорите — текст появится по мере речи."
                        else "Во время записи TinyASR будет печатать сюда распознанный текст. Чем больше экрана — тем больше текста вы увидите.",
                    )
                    else -> LiveText(rec.liveText)
                }
            }
        }
    }
}

@Composable
private fun CenteredHint(icon: androidx.compose.ui.graphics.vector.ImageVector, title: String, text: String) {
    Column(
        Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 20.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Icon(icon, contentDescription = null, tint = Palette.accent.copy(alpha = 0.75f), modifier = Modifier.size(44.dp))
        Spacer(Modifier.height(10.dp))
        Text(title, style = MaterialTheme.typography.titleMedium, color = Palette.fg, textAlign = TextAlign.Center)
        Spacer(Modifier.height(4.dp))
        Text(text, color = Palette.muted, fontSize = 14.sp, lineHeight = 20.sp, textAlign = TextAlign.Center)
    }
}

@Composable
private fun LiveText(text: String) {
    val scroll = rememberScrollState()
    LaunchedEffect(text) { scroll.scrollTo(scroll.maxValue) }
    Column(
        Modifier
            .fillMaxSize()
            .verticalScroll(scroll)
            .padding(horizontal = 18.dp, vertical = 16.dp)
    ) {
        Text(
            text,
            style = MaterialTheme.typography.bodyLarge,
            color = Palette.fg,
        )
    }
}

@Composable
private fun LastRecordingCard(vm: AppViewModel, item: QueueItem) {
    val shape = RoundedCornerShape(18.dp)
    Surface(
        color = Palette.panel,
        shape = shape,
        border = BorderStroke(1.dp, Palette.border),
        modifier = Modifier
            .fillMaxWidth()
            .clip(shape)
            .clickable(role = Role.Button) {
                if (item.status == ItemStatus.DONE) vm.openResult(item.id) else vm.setTab(MainTab.FILES)
            },
    ) {
        Row(
            Modifier.padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                Modifier.size(42.dp).clip(RoundedCornerShape(12.dp)).background(Palette.panel2),
                contentAlignment = Alignment.Center,
            ) {
                Icon(AppIcons.Mic, contentDescription = null, tint = Palette.accent2, modifier = Modifier.size(22.dp))
            }
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text("Последняя запись", color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
                Text(
                    item.name,
                    color = Palette.fg,
                    fontSize = 15.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
                Text(
                    queueStatusText(item),
                    color = queueStatusColor(item),
                    fontSize = 13.sp,
                    fontWeight = FontWeight.Medium,
                )
            }
            Icon(AppIcons.ChevronRight, contentDescription = null, tint = Palette.muted, modifier = Modifier.size(24.dp))
        }
    }
}
