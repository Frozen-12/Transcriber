package com.frozen12.transcriber.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.frozen12.transcriber.engine.DEFAULT_WHISPER_PROMPT
import com.frozen12.transcriber.BuildConfig
import com.frozen12.transcriber.engine.PromptTemplates
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.monitor.WatchedFolder

enum class SettingsPage(val title: String) {
    MODELS("Модели распознавания"), AI("Подключение к ИИ"), PROMPT("Промпт для саммари"),
    WHISPER("Словарь Whisper"), WATCHED("Папки для мониторинга"), CALLS("Запись звонков"), ABOUT("О приложении")
}

@Composable
fun SettingsScreen(vm: AppViewModel, state: UiState, page: SettingsPage?, open: (SettingsPage) -> Unit,
    back: () -> Unit, modifier: Modifier = Modifier, onAddWatchFolder: () -> Unit = {}) {
    Column(modifier.padding(horizontal = 20.dp)) {
        if (page != null) {
            TopBackBar(page.title, back, actions = {
                if (page == SettingsPage.WATCHED) {
                    AppIconButton(AppIcons.Refresh, "Обновить список файлов", { vm.refreshWatchedFiles() },
                        enabled = !state.watchedScanning, tint = Palette.accent2)
                }
            })
        }
        androidx.compose.runtime.key(page) {
            Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                when (page) {
                    SettingsPage.MODELS -> ModelsCard(vm, state)
                    SettingsPage.AI -> AiSettingsCard(vm, state)
                    SettingsPage.PROMPT -> PromptCard(vm, state)
                    SettingsPage.WHISPER -> WhisperPromptCard(vm, state)
                    SettingsPage.WATCHED -> WatchedFoldersCard(vm, state, onAddWatchFolder)
                    SettingsPage.CALLS -> CallSettings(state)
                    SettingsPage.ABOUT -> AboutCard()
                    null -> {
                        ScreenHeader("Настройки")
                        SectionLabel("Записи")
                        SectionCard(inset = 4.dp) {
                            val detail = if (state.watchedFolders.isEmpty()) "Выберите папки с аудио и видео"
                            else "Папок: ${state.watchedFolders.size} · файлов: ${state.watchedFiles.size}"
                            OptionRow(AppIcons.Folder, "Папки для мониторинга", detail) { open(SettingsPage.WATCHED) }
                            HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                            OptionRow(AppIcons.Phone, "Запись звонков",
                                if (state.calls.enabled) state.calls.title else "Shizuku · выключено", Palette.green) {
                                open(SettingsPage.CALLS)
                            }
                        }
                        SectionLabel("Распознавание", Modifier.padding(top = 8.dp))
                        SectionCard(inset = 4.dp) {
                            OptionRow(AppIcons.Layers, "Модели", "На устройстве: ${state.modelReady.values.count { it }} из ${TranscriberModel.entries.size}") {
                                open(SettingsPage.MODELS)
                            }
                            HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                            OptionRow(AppIcons.Edit, "Словарь Whisper", "Имена и специальные термины", Palette.green) { open(SettingsPage.WHISPER) }
                        }
                        SectionLabel("ИИ-саммари", Modifier.padding(top = 8.dp))
                        SectionCard(inset = 4.dp) {
                            OptionRow(AppIcons.Sparkles, "Подключение к ИИ", "${aiProviderLabel(state)} · ${if (state.aiEnabled) "включено" else "выключено"}", Palette.yellow) {
                                open(SettingsPage.AI)
                            }
                            HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                            OptionRow(AppIcons.Document, "Шаблон и текст промпта",
                                PromptTemplates.byId(state.aiPromptTemplate)?.title ?: PromptTemplates.CUSTOM_TITLE) { open(SettingsPage.PROMPT) }
                        }
                        Text("Аудио остаётся на устройстве. Для саммари приложение отправляет расшифровку выбранному ИИ-сервису.",
                            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp)
                        SectionCard(inset = 4.dp) {
                            OptionRow(AppIcons.Info, "О приложении", "Умный диктофон · ${BuildConfig.VERSION_NAME}", Palette.muted) { open(SettingsPage.ABOUT) }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun ModelsCard(vm: AppViewModel, state: UiState) {
    SectionCard {
        Text(
            "Скачанные модели работают без интернета; загрузка — один раз.",
            color = Palette.muted,
            fontSize = 13.sp,
            lineHeight = 19.sp,
        )
        Spacer(Modifier.height(6.dp))
        state.downloadProgress?.let { InlineProgress(it) }
        StatusLine(state.status)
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
    }
}

@Composable
private fun ModelRow(vm: AppViewModel, state: UiState, m: TranscriberModel) {
    val ready = state.modelReady[m] == true
    val size = state.modelSize[m] ?: 0L
    var confirm by remember { mutableStateOf(false) }
    Row(
        Modifier.fillMaxWidth().padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(Modifier.weight(1f).padding(end = 10.dp)) {
            Text(m.title, color = Palette.fg, fontWeight = FontWeight.SemiBold, fontSize = 16.sp, lineHeight = 22.sp)
            Text(modelSubtitle(m), color = Palette.muted, fontSize = 13.sp, lineHeight = 18.sp)
            Text(
                if (ready) "Скачана · %.0f МБ".format(size / 1_000_000.0)
                else "Не скачана · ${modelApproxSize(m)}",
                color = if (ready) Palette.green else Palette.muted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                lineHeight = 18.sp,
                modifier = Modifier.padding(top = 2.dp),
            )
        }
        AppIconButton(if (ready) AppIcons.Trash else AppIcons.Download,
            if (ready) "Удалить ${m.title}" else "Скачать ${m.title}",
            onClick = { if (ready) confirm = true else vm.downloadModel(m) },
            enabled = !state.busy && !state.downloading && !(ready && (state.recorder.active || state.recorder.starting)),
            tint = if (ready) Palette.muted else Palette.accent2)
    }
    if (confirm) ConfirmRemoval("Удалить ${m.title}?", "Записи останутся на устройстве. Для следующего запуска модели понадобится интернет.",
        { confirm = false }, { vm.deleteModel(m); confirm = false })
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
    Column(
        Modifier.fillMaxWidth().padding(top = 2.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        SecondaryButton(
            text = if (state.aiBusy == "models") "Загрузка…" else "Список моделей",
            icon = AppIcons.Layers,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            height = 50.dp,
            onClick = { vm.refreshAiModels() },
        )
        PrimaryButton(
            text = if (state.aiBusy == "test") "Проверка…" else "Проверить связь",
            icon = AppIcons.CheckCircle,
            enabled = !busy,
            modifier = Modifier.fillMaxWidth(),
            height = 50.dp,
            onClick = { vm.testAiConnection() },
        )
    }
    if (busy) {
        Spacer(Modifier.height(8.dp))
        androidx.compose.material3.LinearProgressIndicator(Modifier.fillMaxWidth())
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
        SwitchRow(AppIcons.Sparkles, "ИИ-саммари", "Отправлять текст выбранному сервису", state.aiEnabled,
            tint = Palette.yellow, onChange = vm::setAiEnabled)
        Spacer(Modifier.height(10.dp))
        FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (narrowTextLayout()) 1 else 3) {
            listOf("go" to "OpenCode Go", "kimi" to "Kimi API", "server" to "Свой сервер").forEach { (v, label) ->
                ChipButton(label, state.aiProvider == v, Modifier.weight(1f)) { vm.setAiProvider(v) }
            }
        }
        Spacer(Modifier.height(12.dp))
        when (state.aiProvider) {
            "kimi" -> {
                AiField("API-ключ Kimi Code", state.aiKimiKey, { vm.setAiKimiKey(it) }, secret = true)
                FlowRow(Modifier.fillMaxWidth().padding(bottom = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp), maxItemsInEachRow = if (narrowTextLayout()) 1 else 2) {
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
                    "Ключ можно получить в Kimi Code Console. Проверка отправит короткий тестовый запрос.",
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
                    "Подойдёт сервер с API OpenAI, например Ollama или LM Studio. Можно указать полный адрес до /v1/chat/completions.",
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
                    "Уровень рассуждения", state.aiGoEffort, { vm.setAiGoEffort(it) },
                    placeholder = "например, xhigh",
                )
                AiActions(vm, state)
                Spacer(Modifier.height(10.dp))
                Text(
                    "Ключ можно получить в opencode.ai/console → Go → API key. Уровень рассуждения можно оставить пустым.",
                    color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
                )
            }
        }
    }
}

@Composable
private fun PromptCard(vm: AppViewModel, state: UiState) {
    SectionCard {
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
        OutlinedTextField(
            label = { Text("Текст промпта") },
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
            "Изменения сохраняются автоматически. Выбор готового шаблона заменит текущий текст.",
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
    label: String = "Шаблон промпта",
) {
    var expanded by remember { mutableStateOf(false) }
    val current = PromptTemplates.byId(currentId)
    Box(modifier.fillMaxWidth()) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = 56.dp)
                .clip(RoundedCornerShape(14.dp))
                .background(Palette.panel2)
                .border(1.dp, Palette.field, RoundedCornerShape(14.dp))
                .clickable(role = Role.DropdownList) { expanded = true }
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
                )
            }
            Icon(
                AppIcons.ChevronDown,
                contentDescription = null,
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
                    modifier = Modifier.semantics { selected = t.id == currentId },
                    trailingIcon = { if (t.id == currentId) Icon(AppIcons.Check, "Выбран", tint = Palette.accent) },
                    text = {
                        Column(Modifier.padding(vertical = 6.dp)) {
                            Text(
                                t.title,
                                color = if (t.id == currentId) Palette.accent2 else Palette.fg,
                                fontSize = 15.sp,
                                fontWeight = if (t.id == currentId) FontWeight.SemiBold else FontWeight.Normal,
                            )
                            Text(t.hint, color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal)
                        }
                    },
                    onClick = {
                        onPick(t.id)
                        expanded = false
                    },
                )
            }
            DropdownMenuItem(
                modifier = Modifier.semantics { selected = currentId == PromptTemplates.CUSTOM_ID },
                trailingIcon = { if (currentId == PromptTemplates.CUSTOM_ID) Icon(AppIcons.Check, "Выбран", tint = Palette.accent) },
                text = {
                    Column {
                        Text(
                            PromptTemplates.CUSTOM_TITLE,
                            color = if (currentId == PromptTemplates.CUSTOM_ID) Palette.accent2 else Palette.fg,
                            fontSize = 15.sp,
                            fontWeight = if (currentId == PromptTemplates.CUSTOM_ID) FontWeight.SemiBold else FontWeight.Normal,
                        )
                        Text("Оставить текущий текст и редактировать в настройках", color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp, fontWeight = FontWeight.Normal)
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
private fun WatchedFoldersCard(vm: AppViewModel, state: UiState, onAddWatchFolder: () -> Unit) {
    var confirmRemove by remember { mutableStateOf<WatchedFolder?>(null) }
    SectionCard {
        Text(
            "Приложение показывает в «Моих записях» аудио и видео из выбранных папок, включая вложенные. " +
                "Файлы остаются на своих местах и не копируются. Список обновляется при открытии приложения " +
                "и каждые 30 секунд, пока оно открыто. Распознавание запускается вручную.",
            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
        )
        Spacer(Modifier.height(12.dp))
        PrimaryButton("Добавить папку", onAddWatchFolder, Modifier.fillMaxWidth(), true, AppIcons.Plus)
        if (state.watchedScanning) {
            Spacer(Modifier.height(10.dp))
            Text("Обновление списка файлов…", color = Palette.muted, fontSize = 13.sp)
            Spacer(Modifier.height(6.dp))
            IndeterminateProgress()
        }
    }
    state.watchedNotice?.let { StatusLine(it) }
    if (state.watchedFolders.isEmpty()) {
        SectionCard {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconTile(AppIcons.Folder, Palette.accent2)
                Text(
                    "Пока нет отслеживаемых папок. Нажмите «Добавить папку», чтобы выбрать папку с записями.",
                    Modifier.padding(start = 12.dp), color = Palette.muted, style = MaterialTheme.typography.bodyMedium,
                )
            }
        }
    } else {
        SectionCard(inset = 6.dp) {
            state.watchedFolders.forEachIndexed { index, folder ->
                if (index > 0) HorizontalDivider(Modifier.padding(start = 52.dp), color = Palette.border)
                val warning = state.watchedWarnings[folder.uri]
                val count = state.watchedFiles.count { it.folderUri == folder.uri }
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 64.dp).padding(vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    if (!narrowTextLayout()) {
                        IconTile(AppIcons.Folder, if (warning != null) Palette.yellow else Palette.accent2)
                        Spacer(Modifier.width(12.dp))
                    }
                    Column(Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(folder.name, color = Palette.fg, style = MaterialTheme.typography.titleSmall)
                        if (folder.location.isNotBlank()) {
                            Text(folder.location, color = Palette.muted, style = MaterialTheme.typography.bodySmall)
                        }
                        val detail = warning ?: if (count == 0) "Поддерживаемых файлов пока нет" else "Файлов: $count"
                        Text(detail, color = if (warning != null) Palette.yellow else Palette.muted,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    AppIconButton(AppIcons.Trash, "Убрать папку ${folder.name} из мониторинга",
                        onClick = { confirmRemove = folder }, tint = Palette.muted)
                }
            }
        }
    }
    confirmRemove?.let { folder ->
        ConfirmRemoval(
            "Убрать папку из мониторинга?",
            "Папка «${folder.name}» исчезнет из списка, а её файлы — из «Моих записей». Сами файлы и уже готовые расшифровки останутся на месте.",
            onDismiss = { confirmRemove = null },
            onConfirm = { vm.removeWatchedFolder(folder); confirmRemove = null },
            confirm = "Убрать",
        )
    }
}

@Composable
private fun WhisperPromptCard(vm: AppViewModel, state: UiState) {
    SectionCard {
        Text(
            "Термины и имена, которые Whisper должен писать именно так (через запятую). Поле можно оставить пустым. " +
                "GigaAM-v4 и TinyASR подсказку не используют.",
            color = Palette.muted, fontSize = 13.sp, lineHeight = 19.sp,
        )
        Spacer(Modifier.height(8.dp))
        OutlinedTextField(
            label = { Text("Имена и термины") },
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
        SectionLabel("Умный диктофон · ${BuildConfig.VERSION_NAME}")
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
