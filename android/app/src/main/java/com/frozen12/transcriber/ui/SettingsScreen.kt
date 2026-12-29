package com.frozen12.transcriber.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.OutlinedTextFieldDefaults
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
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frozen12.transcriber.engine.DEFAULT_WHISPER_PROMPT
import com.frozen12.transcriber.engine.PromptTemplates
import com.frozen12.transcriber.engine.TranscriberModel

@Composable
fun SettingsScreen(vm: AppViewModel, state: UiState, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxSize().imePadding().padding(horizontal = 16.dp)) {
        ScreenHeader("Настройки", "Модели, ИИ-саммари и подсказки распознавания")
        Column(
            Modifier.weight(1f).verticalScroll(rememberScrollState()).padding(bottom = 16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            ModelsCard(vm, state)
            AiSettingsCard(vm, state)
            WhisperPromptCard(vm, state)
            AboutCard()
        }
    }
}

@Composable
private fun ModelsCard(vm: AppViewModel, state: UiState) {
    SectionCard {
        SectionLabel("Модели")
        Spacer(Modifier.height(4.dp))
        Text(
            "Скачанные модели работают без интернета; загрузка — один раз.",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(6.dp))
        TranscriberModel.entries.forEachIndexed { index, m ->
            if (m == TranscriberModel.WHISPER_TINY) {
                Text(
                    "WHISPER (WHISPER.CPP) · ~99 ЯЗЫКОВ",
                    color = Palette.muted,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.Bold,
                    letterSpacing = 1.sp,
                    modifier = Modifier.padding(top = 10.dp, bottom = 2.dp),
                )
            } else if (index > 0) {
                HorizontalDivider(color = Palette.border, modifier = Modifier.padding(vertical = 8.dp))
            }
            ModelRow(vm, state, m)
        }
        if (state.downloading) {
            Spacer(Modifier.height(10.dp))
            val dp = state.downloadProgress ?: 0f
            InlineProgress(dp, color = Palette.accent)
            Spacer(Modifier.height(8.dp))
            Text(state.status, color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp)
        }
    }
}

@Composable
private fun ModelRow(vm: AppViewModel, state: UiState, m: TranscriberModel) {
    val ready = state.modelReady[m] == true
    val size = state.modelSize[m] ?: 0L
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(m.title, color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)
            Text(m.subtitle, color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
            Text(
                if (ready) "Скачана · %.0f МБ".format(size / 1_000_000.0)
                else "Не скачана · ${modelApproxSize(m)}",
                color = if (ready) Palette.green else Palette.yellow,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        if (!ready) {
            CompactButton(
                text = "Скачать",
                icon = AppIcons.Download,
                primary = true,
                enabled = !state.busy && !state.downloading,
                onClick = { vm.downloadModel(m) },
            )
        } else {
            CompactButton(
                text = "Удалить",
                icon = AppIcons.Trash,
                primary = false,
                enabled = !state.busy && !state.downloading && !state.recorder.active,
                onClick = { vm.deleteModel(m) },
            )
        }
    }
}

@Composable
private fun CompactButton(
    text: String,
    icon: ImageVector? = null,
    primary: Boolean,
    enabled: Boolean = true,
    modifier: Modifier = Modifier,
    height: Int = 48,
    onClick: () -> Unit,
) {
    Button(
        onClick = onClick,
        enabled = enabled,
        modifier = modifier.height(height.dp),
        shape = RoundedCornerShape(14.dp),
        border = if (primary) null else BorderStroke(1.dp, Palette.border),
        colors = ButtonDefaults.buttonColors(
            containerColor = if (primary) Palette.accentStrong else Palette.panel2,
            contentColor = if (primary) Color.White else Palette.fg,
            disabledContainerColor = Palette.panel2,
            disabledContentColor = Palette.muted,
        ),
        contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
    ) {
        if (icon != null) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(20.dp))
            Spacer(Modifier.width(6.dp))
        }
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.SemiBold, maxLines = 1)
    }
}

// ---------- ИИ-саммари ----------

@Composable
private fun appFieldColors() = OutlinedTextFieldDefaults.colors(
    focusedBorderColor = Palette.accent,
    unfocusedBorderColor = Palette.field,
    focusedTextColor = Palette.fg,
    unfocusedTextColor = Palette.fg,
    cursorColor = Palette.accent,
    focusedLabelColor = Palette.accent2,
    unfocusedLabelColor = Palette.muted,
    focusedContainerColor = Palette.panel2,
    unfocusedContainerColor = Palette.panel2,
    focusedPlaceholderColor = Palette.muted,
    unfocusedPlaceholderColor = Palette.muted,
)

@Composable
private fun AiField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    placeholder: String? = null,
    secret: Boolean = false,
) {
    OutlinedTextField(
        value = value,
        onValueChange = onChange,
        label = { Text(label, fontSize = 13.sp) },
        placeholder = placeholder?.let { { Text(it, color = Palette.muted, fontSize = 14.sp) } },
        singleLine = true,
        visualTransformation = if (secret) PasswordVisualTransformation() else VisualTransformation.None,
        modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
        textStyle = TextStyle(color = Palette.fg, fontSize = 16.sp),
        shape = RoundedCornerShape(14.dp),
        colors = appFieldColors(),
    )
}

@Composable
private fun AiModelField(
    label: String,
    value: String,
    onChange: (String) -> Unit,
    options: List<String>,
    placeholder: String? = null,
) {
    var expanded by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxWidth()) {
        OutlinedTextField(
            value = value,
            onValueChange = onChange,
            label = { Text(label, fontSize = 13.sp) },
            placeholder = placeholder?.let { { Text(it, color = Palette.muted, fontSize = 14.sp) } },
            singleLine = true,
            trailingIcon = {
                TextButton(
                    onClick = { expanded = true },
                    contentPadding = PaddingValues(horizontal = 4.dp, vertical = 0.dp),
                    modifier = Modifier.heightIn(min = 48.dp),
                ) {
                    Icon(AppIcons.ChevronDown, contentDescription = "Список моделей", tint = Palette.accent2, modifier = Modifier.size(26.dp))
                }
            },
            modifier = Modifier.fillMaxWidth().padding(bottom = 8.dp),
            textStyle = TextStyle(color = Palette.fg, fontSize = 16.sp),
            shape = RoundedCornerShape(14.dp),
            colors = appFieldColors(),
        )
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 340.dp).background(Palette.panel),
            containerColor = Palette.panel,
        ) {
            if (options.isEmpty()) {
                DropdownMenuItem(
                    text = { Text("Список пуст — нажмите «Список моделей»", color = Palette.muted, fontSize = 14.sp) },
                    onClick = { expanded = false },
                )
            } else {
                options.forEach { opt ->
                    DropdownMenuItem(
                        text = {
                            Text(
                                opt,
                                color = if (opt == value) Palette.accent2 else Palette.fg,
                                fontSize = 15.sp,
                                fontWeight = if (opt == value) FontWeight.SemiBold else FontWeight.Normal,
                            )
                        },
                        onClick = {
                            onChange(opt)
                            expanded = false
                        },
                    )
                }
            }
        }
    }
}

@Composable
private fun AiActions(vm: AppViewModel, state: UiState) {
    val busy = state.aiBusy != null
    Row(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        CompactButton(
            text = "Список моделей",
            icon = AppIcons.Queue,
            primary = false,
            enabled = !busy,
            modifier = Modifier.weight(1f),
            height = 50,
            onClick = { vm.refreshAiModels() },
        )
        CompactButton(
            text = if (state.aiBusy == "test") "Проверка…" else "Проверить связь",
            icon = AppIcons.CheckCircle,
            primary = true,
            enabled = !busy,
            modifier = Modifier.weight(1f),
            height = 50,
            onClick = { vm.testAiConnection() },
        )
    }
    if (busy) {
        Spacer(Modifier.height(8.dp))
        InlineProgress(if (state.aiBusy == "test") 0.6f else 0.3f)
    }
    val msg = state.aiStatus
    if (msg != null) {
        Spacer(Modifier.height(8.dp))
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.Top) {
            Icon(
                if (state.aiStatusOk) AppIcons.CheckCircle else AppIcons.Warning,
                contentDescription = null,
                tint = if (state.aiStatusOk) Palette.green else Palette.yellow,
                modifier = Modifier.padding(top = 1.dp).size(20.dp),
            )
            Spacer(Modifier.width(8.dp))
            Text(
                msg,
                color = if (state.aiStatusOk) Palette.green else Palette.yellow,
                fontSize = 14.sp,
                lineHeight = 20.sp,
                modifier = Modifier.weight(1f),
            )
        }
    }
}

@Composable
private fun AiSettingsCard(vm: AppViewModel, state: UiState) {
    SectionCard {
        Row(verticalAlignment = Alignment.CenterVertically) {
            SectionLabel("ИИ-саммари (конспект)", modifier = Modifier.weight(1f))
            Pill(
                text = if (state.aiEnabled) "включено" else "выключено",
                color = if (state.aiEnabled) Palette.green else Palette.muted,
                background = if (state.aiEnabled) Palette.green.copy(alpha = 0.14f) else Palette.panel2,
            )
        }
        Spacer(Modifier.height(8.dp))
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                "Включается в разделе «Файлы → Формат вывода» рядом с субтитрами и таймкодами.",
                color = Palette.muted,
                fontSize = 13.sp,
                lineHeight = 19.sp,
                modifier = Modifier.weight(1f),
            )
            LinkButton("К формату") { vm.setTab(MainTab.FILES) }
        }
        Spacer(Modifier.height(10.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            listOf("go" to "OpenCode Go", "kimi" to "Kimi API", "server" to "Свой сервер").forEach { (v, label) ->
                ChipButton(label, state.aiProvider == v, Modifier.weight(1f)) { vm.setAiProvider(v) }
            }
        }
        Spacer(Modifier.height(12.dp))
        when (state.aiProvider) {
            "kimi" -> {
                AiField("API-ключ Kimi Code", state.aiKimiKey, { vm.setAiKimiKey(it) }, secret = true)
                Row(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("global" to "global", "mainland-cn" to "mainland-cn").forEach { (v, label) ->
                        ChipButton(label, state.aiKimiRegion == v, Modifier.weight(1f)) { vm.setAiKimiRegion(v) }
                    }
                }
                AiModelField(
                    "Модель", state.aiKimiModel, { vm.setAiKimiModel(it) },
                    state.aiKimiModels, placeholder = "k3-256k",
                )
                AiActions(vm, state)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Ключ — из Kimi Code Console. Стрелка ▾ открывает список моделей Kimi; «Список моделей» запрашивает каталог /models, " +
                        "«Проверить связь» отправляет минимальный тестовый запрос выбранной модели.",
                    color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
            "server" -> {
                AiField(
                    "Адрес сервера", state.aiServerUrl, { vm.setAiServerUrl(it) },
                    placeholder = "http://192.168.1.10:11434",
                )
                AiModelField(
                    "Модель", state.aiServerModel, { vm.setAiServerModel(it) },
                    state.aiServerModels, placeholder = "нажмите «Список моделей» или введите вручную",
                )
                AiField("Ключ (если нужен)", state.aiServerKey, { vm.setAiServerKey(it) }, secret = true)
                AiActions(vm, state)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Любой OpenAI-совместимый сервер: Ollama (http://IP:11434), LM Studio, OpenCode-сервер и т.п. " +
                        "Адрес можно указать полностью — до /v1/chat/completions. «Список моделей» запрашивает /v1/models " +
                        "и заполняет список (▾), «Проверить связь» шлёт тестовый запрос.",
                    color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
            else -> {
                AiField("API-ключ OpenCode Go", state.aiGoKey, { vm.setAiGoKey(it) }, secret = true)
                AiModelField(
                    "Модель", state.aiGoModel, { vm.setAiGoModel(it) },
                    state.aiGoModels, placeholder = "qwen3.8-flash",
                )
                AiField(
                    "Уровень рассуждения (необязательно)", state.aiGoEffort, { vm.setAiGoEffort(it) },
                    placeholder = "например, xhigh",
                )
                AiActions(vm, state)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Ключ — в opencode.ai/console (раздел Go → API key). Запросы идут напрямую через API, OpenCode CLI не нужен. " +
                        "«Список моделей» загружает актуальный каталог из API в список (▾), " +
                        "«Проверить связь» отправляет минимальный тестовый запрос выбранной модели.",
                    color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
        }
        Spacer(Modifier.height(12.dp))
        Text("Шаблон промпта", color = Palette.fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        PromptTemplatePicker(
            currentId = state.aiPromptTemplate,
            onPick = { id -> vm.selectAiPromptTemplate(id) },
        )
        val tpl = PromptTemplates.byId(state.aiPromptTemplate)
        Spacer(Modifier.height(8.dp))
        Text(
            tpl?.hint ?: "Свой текст промпта — отредактируйте поле ниже.",
            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
        )
        Spacer(Modifier.height(10.dp))
        Text("Промпт для саммари (можно отредактировать)", color = Palette.fg, fontSize = 15.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        OutlinedTextField(
            value = state.aiPrompt,
            onValueChange = { vm.setAiPrompt(it) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 4,
            maxLines = 10,
            textStyle = TextStyle(color = Palette.fg, fontSize = 15.sp, lineHeight = 22.sp),
            shape = RoundedCornerShape(14.dp),
            colors = appFieldColors(),
        )
        Spacer(Modifier.height(10.dp))
        Text(
            "Ответ сохраняется в <имя>.ai.txt в «Загрузки/Transcriber» и открывается на экране результата вкладкой «Саммари». " +
                "В сеть уходит только распознанный текст — и только если саммари включено. Ключи хранятся в приватных настройках приложения на устройстве.",
            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
        )
    }
}

/** Выпадающий список готовых шаблонов промпта (используется в «Файлах» и в «Настройках»). */
@Composable
internal fun PromptTemplatePicker(
    currentId: String,
    onPick: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String = "Выберите ситуацию",
) {
    var expanded by remember { mutableStateOf(false) }
    val current = PromptTemplates.byId(currentId)
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Palette.panel2)
                .border(1.dp, Palette.field, RoundedCornerShape(14.dp))
                .clickable { expanded = true }
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                Text(label, color = Palette.muted, fontSize = 12.sp)
                Text(
                    current?.title ?: PromptTemplates.CUSTOM_TITLE,
                    color = Palette.fg,
                    fontSize = 16.sp,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Icon(
                AppIcons.ChevronDown,
                contentDescription = "Выбрать шаблон промпта",
                tint = Palette.accent2,
                modifier = Modifier.size(26.dp),
            )
        }
        DropdownMenu(
            expanded = expanded,
            onDismissRequest = { expanded = false },
            modifier = Modifier.heightIn(max = 460.dp).background(Palette.panel),
            containerColor = Palette.panel,
        ) {
            PromptTemplates.ALL.forEach { t ->
                DropdownMenuItem(
                    text = {
                        Column {
                            Text(
                                t.title,
                                color = if (t.id == currentId) Palette.accent2 else Palette.fg,
                                fontSize = 15.sp,
                                fontWeight = if (t.id == currentId) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(t.hint, color = Palette.muted, fontSize = 12.sp, lineHeight = 16.sp)
                        }
                    },
                    onClick = {
                        onPick(t.id)
                        expanded = false
                    },
                )
            }
            DropdownMenuItem(
                text = {
                    Column {
                        Text(
                            PromptTemplates.CUSTOM_TITLE,
                            color = if (currentId == PromptTemplates.CUSTOM_ID) Palette.accent2 else Palette.fg,
                            fontSize = 15.sp,
                            fontWeight = if (currentId == PromptTemplates.CUSTOM_ID) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text("Оставить текущий текст и редактировать вручную", color = Palette.muted, fontSize = 12.sp, lineHeight = 16.sp)
                    }
                },
                onClick = {
                    onPick(PromptTemplates.CUSTOM_ID)
                    expanded = false
                },
            )
        }
    }
}

@Composable
private fun WhisperPromptCard(vm: AppViewModel, state: UiState) {
    SectionCard {
        SectionLabel("Whisper: подсказка распознавания")
        Spacer(Modifier.height(8.dp))
        Text(
            "Термины и имена, которые Whisper должен писать именно так (через запятую). Поле можно оставить пустым. " +
                "GigaAM-v4 и TinyASR подсказку не используют.",
            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            value = state.whisperPrompt,
            onValueChange = { vm.setWhisperPrompt(it) },
            modifier = Modifier.fillMaxWidth(),
            minLines = 3,
            maxLines = 9,
            textStyle = TextStyle(color = Palette.fg, fontSize = 15.sp, lineHeight = 22.sp),
            shape = RoundedCornerShape(14.dp),
            colors = appFieldColors(),
        )
        if (state.whisperPrompt != DEFAULT_WHISPER_PROMPT) {
            Spacer(Modifier.height(4.dp))
            LinkButton("Вернуть подсказку по умолчанию") { vm.setWhisperPrompt(DEFAULT_WHISPER_PROMPT) }
        }
    }
}

@Composable
private fun AboutCard() {
    SectionCard {
        SectionLabel("О программе")
        Spacer(Modifier.height(8.dp))
        Text("Умный диктофон · версия 1.6.1", color = Palette.fg, fontSize = 16.sp, fontWeight = FontWeight.SemiBold)
        Spacer(Modifier.height(6.dp))
        Text(
            "Запись с микрофона, импорт из Диктофона, распознавание и конспект. " +
                "Распознавание идёт локально на устройстве: аудио и видео никуда не отправляются " +
                "(кроме текста в ИИ-сервис, если включено саммари).\n\n" +
                "GigaAM-v4 — SaluteDevices / ai-sage (MIT), ONNX-экспорт istupakov/gigaam-v4-onnx " +
                "(RNN-T E2E INT8 + Silero VAD).\n" +
                "TinyASR — Telegram Messenger / dkaraush (GPL-3.0), libtinyasr.so.\n" +
                "Whisper — OpenAI (MIT), движок whisper.cpp (MIT), libwhisperwrap.so; модели ggml от ggerganov/whisper.cpp.\n" +
                "sherpa-onnx — k2-fsa (Apache-2.0), модели диаризации pyannote segmentation 3.0 (MIT) и CAM++ (Apache-2.0).\n" +
                "Silero VAD — MIT.",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
    }
}
