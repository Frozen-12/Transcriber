package com.frozen12.transcriber.ui

import android.app.Application
import android.content.Context
import android.content.Intent
import android.media.MediaMetadataRetriever
import android.net.Uri
import android.provider.OpenableColumns
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.frozen12.transcriber.audio.AudioDecoder
import com.frozen12.transcriber.engine.AiConfig
import com.frozen12.transcriber.engine.AiSummary
import com.frozen12.transcriber.engine.CancelSignal
import com.frozen12.transcriber.engine.DEFAULT_WHISPER_PROMPT
import com.frozen12.transcriber.engine.DeviceRecording
import com.frozen12.transcriber.engine.DeviceRecordings
import com.frozen12.transcriber.engine.DiarizationEngine
import com.frozen12.transcriber.engine.Formats
import com.frozen12.transcriber.engine.GigaAmEngine
import com.frozen12.transcriber.engine.ModelFiles
import com.frozen12.transcriber.engine.ModelStore
import com.frozen12.transcriber.engine.ProcessedRecord
import com.frozen12.transcriber.engine.ProcessedStore
import com.frozen12.transcriber.engine.PromptTemplates
import com.frozen12.transcriber.engine.Segment
import com.frozen12.transcriber.engine.SpeakerLabeler
import com.frozen12.transcriber.engine.TinyAsrEngine
import com.frozen12.transcriber.engine.TranscriberModel
import com.frozen12.transcriber.engine.WhisperEngine
import com.frozen12.transcriber.export.ResultExporter
import com.frozen12.transcriber.recorder.LocalRecording
import com.frozen12.transcriber.recorder.LocalRecordings
import com.frozen12.transcriber.recorder.RecorderController
import com.frozen12.transcriber.recorder.RecordingPlayer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.abs
import kotlin.math.max

enum class ItemStatus { PENDING, PROCESSING, DONE, ERROR, SKIPPED }

/** Основные разделы приложения (нижняя навигация). */
enum class MainTab(val title: String) {
    RECORDER("Диктофон"),
    FILES("Файлы"),
    SETTINGS("Настройки"),
}

/** Подразделы экрана «Файлы»: активная очередь и постоянный архив результатов. */
enum class FilesSection { QUEUE, PROCESSED }

data class QueueItem(
    val id: Long,
    val uri: Uri,
    val name: String,
    val durationSec: Double? = null,
    val progress: Float = 0f,
    val status: ItemStatus = ItemStatus.PENDING,
    val estSec: Double? = null,
    val realSec: Double? = null,
    val error: String? = null,
    val txtFile: String? = null,
    val srtFile: String? = null,
    val resultText: String? = null,
    val srtText: String? = null,
    val aiFile: String? = null,
    val aiText: String? = null,
    val aiError: String? = null,
    val isRecording: Boolean = false,
    /** Краткая тема встречи из саммари — добавляется в отображаемое имя и имена файлов результатов. */
    val topic: String? = null,
)

/** Отображаемое имя: «Запись 2026-12-29 18-10-40 — Согласование бюджета.wav». */
fun QueueItem.displayName(): String {
    if (topic.isNullOrBlank()) return name
    val dot = name.lastIndexOf('.')
    return if (dot > 0) name.substring(0, dot) + " — " + topic + name.substring(dot)
    else name + " — " + topic
}

/** Базовое имя файлов результатов (без расширения), с темой встречи, если она есть. */
fun QueueItem.resultBase(): String {
    val stem = name.substringBeforeLast('.', name)
    return if (topic.isNullOrBlank()) stem else "$stem — $topic"
}

/** Представление архивной записи в виде элемента для экрана результата. */
fun ProcessedRecord.toQueueItem(): QueueItem = QueueItem(
    id = -(abs(id.hashCode().toLong()) + 1L),
    uri = Uri.parse(sourceKey),
    name = name,
    durationSec = durationSec,
    status = ItemStatus.DONE,
    realSec = realSec,
    txtFile = txtFile,
    srtFile = srtFile,
    resultText = resultText,
    srtText = srtText,
    aiFile = aiFile,
    aiText = aiText,
    aiError = aiError,
    isRecording = isRecording,
    topic = topic,
)

/** Открытый результат: из очереди или из постоянного архива обработанных записей. */
fun UiState.resultDocument(): QueueItem? {
    val rid = resultItemId
    if (rid != null) items.firstOrNull { it.id == rid }?.let { return it }
    val pid = resultProcessedId ?: return null
    return processed.firstOrNull { it.id == pid }?.toQueueItem()
}

data class UiState(
    val model: TranscriberModel = TranscriberModel.GIGAAM,
    val language: String = "ru", // ru / en / auto
    val srt: Boolean = false,
    val structured: Boolean = true,
    val diarization: Boolean = false,
    val whisperPrompt: String = DEFAULT_WHISPER_PROMPT,
    val items: List<QueueItem> = emptyList(),
    /** Обработанные записи: хранятся до удаления, переживают перезапуск приложения. */
    val processed: List<ProcessedRecord> = emptyList(),
    val busy: Boolean = false,
    /** Этап обработки для нижней панели: «Подготовка модели», «Декодирование аудио», «Распознавание»… */
    val processingStage: String? = null,
    val stopRequested: Boolean = false,
    val stopNowRequested: Boolean = false,
    val downloading: Boolean = false,
    val diarizationReady: Boolean = false,
    val status: String = "Готов к работе",
    val downloadProgress: Float? = null,
    val modelReady: Map<TranscriberModel, Boolean> = emptyMap(),
    val modelSize: Map<TranscriberModel, Long> = emptyMap(),
    val resultItemId: Long? = null,
    val resultProcessedId: String? = null,
    val resultShowAi: Boolean = false,
    val tab: MainTab = MainTab.RECORDER,
    val filesSection: FilesSection = FilesSection.QUEUE,
    // запись с микрофона
    val recorder: RecorderController.State = RecorderController.State(),
    val liveTranscriptEnabled: Boolean = true,
    val noiseSuppressionAvailable: Boolean = false,
    val noiseSuppressionEnabled: Boolean = false,
    val autoProcessRecording: Boolean = true,
    val recordings: List<LocalRecording> = emptyList(),
    val player: RecordingPlayer.PlayerState = RecordingPlayer.PlayerState(),
    // ИИ-саммари
    val aiEnabled: Boolean = false,
    val aiProvider: String = "go", // go | kimi | server
    val aiGoKey: String = "",
    val aiGoModel: String = "qwen3.8-flash",
    val aiGoEffort: String = "",
    val aiKimiKey: String = "",
    val aiKimiRegion: String = "global",
    val aiKimiModel: String = "k3-256k",
    val aiServerUrl: String = "",
    val aiServerKey: String = "",
    val aiServerModel: String = "",
    val aiPrompt: String = AiSummary.DEFAULT_AI_PROMPT,
    /** Выбранный шаблон промпта: id из PromptTemplates или "custom". */
    val aiPromptTemplate: String = PromptTemplates.DEFAULT_ID,
    val aiGoModels: List<String> = AiSummary.GO_MODELS_DEFAULT,
    val aiKimiModels: List<String> = AiSummary.KIMI_MODELS,
    val aiServerModels: List<String> = emptyList(),
    val aiBusy: String? = null, // "models" — запрос списка моделей, "test" — проверка подключения
    val aiStatus: String? = null,
    val aiStatusOk: Boolean = false,
    // импорт из диктофона
    val importOpen: Boolean = false,
    val importLoading: Boolean = false,
    val importError: String? = null,
    val importItems: List<DeviceRecording> = emptyList(),
    val importSelected: Set<Long> = emptySet(),
)

class AppViewModel(app: Application) : AndroidViewModel(app) {
    private val prefs = app.getSharedPreferences("transcriber", Context.MODE_PRIVATE)
    private val processedFile = File(app.filesDir, "processed_records.json")
    private val store = ModelStore(File(app.filesDir, "models"))
    private val _state = MutableStateFlow(UiState())
    val state: StateFlow<UiState> = _state

    private var giga: GigaAmEngine? = null
    private var tiny: TinyAsrEngine? = null
    private var whisper: WhisperEngine? = null
    private var whisperModel: TranscriberModel? = null
    private val nextId = AtomicLong(1)
    private var processJob: Job? = null
    private var downloadJob: Job? = null
    @Volatile private var stopNow = false
    @Volatile private var aiSignal: CancelSignal? = null
    // Запись, завершившаяся во время обработки очереди: запустить её распознавание после текущей очереди.
    @Volatile private var autoStartAfterQueue = false
    private val player: RecordingPlayer by lazy { RecordingPlayer(viewModelScope) }

    init {
        val model = runCatching { TranscriberModel.valueOf(prefs.getString("model", "GIGAAM")!!) }
            .getOrDefault(TranscriberModel.GIGAAM)
        val savedPrompt = prefs.getString("ai_prompt", AiSummary.DEFAULT_AI_PROMPT) ?: AiSummary.DEFAULT_AI_PROMPT
        val savedTemplate = PromptTemplates.resolve(prefs.getString("ai_template", null), savedPrompt)
        _state.update {
            it.copy(
                model = model,
                language = prefs.getString("language", "ru") ?: "ru",
                srt = prefs.getBoolean("srt", false),
                structured = prefs.getBoolean("structured", true),
                diarization = prefs.getBoolean("diarization", false),
                whisperPrompt = prefs.getString("whisper_prompt", DEFAULT_WHISPER_PROMPT) ?: DEFAULT_WHISPER_PROMPT,
                liveTranscriptEnabled = prefs.getBoolean("live_transcript", true),
                noiseSuppressionAvailable = RecorderController.noiseSuppressionAvailable,
                noiseSuppressionEnabled = prefs.getBoolean("noise_suppression", false),
                autoProcessRecording = prefs.getBoolean("auto_process_recording", true),
                aiEnabled = prefs.getBoolean("ai_enabled", false),
                aiProvider = prefs.getString("ai_provider", "go") ?: "go",
                aiGoKey = prefs.getString("ai_go_key", "") ?: "",
                aiGoModel = prefs.getString("ai_go_model", "qwen3.8-flash") ?: "qwen3.8-flash",
                aiGoEffort = prefs.getString("ai_go_effort", "") ?: "",
                aiKimiKey = prefs.getString("ai_kimi_key", "") ?: "",
                aiKimiRegion = prefs.getString("ai_kimi_region", "global") ?: "global",
                aiKimiModel = prefs.getString("ai_kimi_model", "k3-256k") ?: "k3-256k",
                aiServerUrl = prefs.getString("ai_server_url", "") ?: "",
                aiServerKey = prefs.getString("ai_server_key", "") ?: "",
                aiServerModel = prefs.getString("ai_server_model", "") ?: "",
                aiPrompt = savedPrompt,
                aiPromptTemplate = savedTemplate,
                aiGoModels = loadList("ai_go_models", AiSummary.GO_MODELS_DEFAULT),
                aiKimiModels = loadList("ai_kimi_models", AiSummary.KIMI_MODELS),
                aiServerModels = loadList("ai_server_models", emptyList()),
                recorder = RecorderController.state.value,
                processed = ProcessedStore.load(processedFile),
            )
        }
        refreshModels()
        refreshRecordings()
        viewModelScope.launch {
            RecorderController.state.collect { st -> _state.update { it.copy(recorder = st) } }
        }
        viewModelScope.launch {
            RecorderController.finished.collect { fin -> onRecordingFinished(fin) }
        }
        viewModelScope.launch {
            player.state.collect { ps -> _state.update { it.copy(player = ps) } }
        }
    }

    private fun modelReady(m: TranscriberModel): Boolean = when {
        m.isWhisper -> store.whisperReady(m)
        m == TranscriberModel.GIGAAM -> store.gigaamReady()
        else -> store.tinyasrReady()
    }

    private fun modelSize(m: TranscriberModel): Long = when {
        m.isWhisper -> store.whisperSize(m)
        m == TranscriberModel.GIGAAM -> store.gigaamSize()
        else -> store.tinyasrSize()
    }

    private fun refreshModels() {
        _state.update {
            it.copy(
                modelReady = TranscriberModel.entries.associateWith { m -> modelReady(m) },
                modelSize = TranscriberModel.entries.associateWith { m -> modelSize(m) },
                diarizationReady = store.diarizationReady(),
            )
        }
    }

    fun setStatus(text: String) {
        _state.update { it.copy(status = text) }
    }

    // ---------- настройки ----------

    fun setModel(m: TranscriberModel) {
        if (_state.value.busy) return
        prefs.edit().putString("model", m.name).apply()
        _state.update { it.copy(model = m) }
        refreshEstimate()
    }

    fun setLanguage(v: String) {
        if (_state.value.busy || _state.value.recorder.active) return
        prefs.edit().putString("language", v).apply()
        _state.update { it.copy(language = v) }
    }

    fun setSrt(v: Boolean) {
        prefs.edit().putBoolean("srt", v).apply()
        _state.update { it.copy(srt = v) }
    }

    fun setStructured(v: Boolean) {
        prefs.edit().putBoolean("structured", v).apply()
        _state.update { it.copy(structured = v) }
    }

    fun setDiarization(v: Boolean) {
        prefs.edit().putBoolean("diarization", v).apply()
        _state.update { it.copy(diarization = v) }
    }

    fun setWhisperPrompt(v: String) {
        prefs.edit().putString("whisper_prompt", v).apply()
        _state.update { it.copy(whisperPrompt = v) }
    }

    fun setTab(tab: MainTab) {
        _state.update { it.copy(tab = tab) }
    }

    fun setFilesSection(section: FilesSection) {
        _state.update { it.copy(filesSection = section) }
    }

    fun openResult(id: Long, showAi: Boolean = false) {
        _state.update { it.copy(resultItemId = id, resultProcessedId = null, resultShowAi = showAi) }
    }

    /** Открыть результат из постоянного архива «Обработанные записи». */
    fun openProcessedResult(id: String, showAi: Boolean = false) {
        _state.update { it.copy(resultItemId = null, resultProcessedId = id, resultShowAi = showAi) }
    }

    fun closeResult() {
        _state.update { it.copy(resultItemId = null, resultProcessedId = null, resultShowAi = false) }
    }

    // ---------- обработанные записи (постоянный архив) ----------

    @Synchronized
    private fun saveProcessed(list: List<ProcessedRecord>) {
        runCatching { ProcessedStore.save(processedFile, list) }
            .onFailure { android.util.Log.w("Transcriber", "save processed: ${it.message}") }
    }

    /** Перенести готовый элемент очереди в архив (повторная обработка заменяет прежнюю запись). */
    private fun finishIntoProcessed(queueId: Long, rec: ProcessedRecord): ProcessedRecord {
        val st = _state.value
        val old = st.processed.firstOrNull { it.sourceKey == rec.sourceKey }
        val finalRec = if (old != null) rec.copy(id = old.id) else rec
        val list = (st.processed.filterNot { it.sourceKey == rec.sourceKey } + finalRec)
            .sortedByDescending { it.processedAt }
        saveProcessed(list)
        _state.update { cur ->
            cur.copy(
                processed = list,
                items = cur.items.filterNot { it.id == queueId },
                resultItemId = if (cur.resultItemId == queueId) null else cur.resultItemId,
            )
        }
        return finalRec
    }

    private fun deleteDownloadsOf(ctx: Context, rec: ProcessedRecord) {
        listOfNotNull(rec.txtFile, rec.aiFile, rec.srtFile)
            .map { it.substringAfterLast('/') }
            .filter { it.isNotBlank() }
            .distinct()
            .forEach { ResultExporter.deleteDownload(ctx, it) }
    }

    /** Удалить запись из архива и её результаты из «Загрузки/Transcriber»; исходник не трогаем. */
    fun deleteProcessed(id: String) {
        val rec = _state.value.processed.firstOrNull { it.id == id } ?: return
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            deleteDownloadsOf(ctx, rec)
            val list = _state.value.processed.filterNot { it.id == id }
            saveProcessed(list)
            _state.update { cur ->
                cur.copy(
                    processed = list,
                    resultProcessedId = if (cur.resultProcessedId == id) null else cur.resultProcessedId,
                    status = "Удалено из обработанных: ${rec.displayTitle()}",
                )
            }
        }
    }

    /** Повторить обработку записи из архива (добавляет исходник в очередь и запускает его). */
    fun reprocessProcessed(id: String) {
        val st = _state.value
        if (st.busy || st.downloading) {
            _state.update { it.copy(status = "Дождитесь окончания обработки или остановите её") }
            return
        }
        val rec = st.processed.firstOrNull { it.id == id } ?: return
        val uri = Uri.parse(rec.sourceKey)
        if (uri.scheme == "file") {
            val path = rec.sourcePath ?: uri.path
            if (path == null || !File(path).isFile) {
                _state.update { it.copy(status = "Исходная запись не найдена — возможно, она удалена") }
                return
            }
        }
        val existing = st.items.firstOrNull { it.uri == uri }
        if (existing != null && (existing.status == ItemStatus.PENDING || existing.status == ItemStatus.PROCESSING)) {
            _state.update { it.copy(status = "Файл уже в очереди") }
            return
        }
        if (existing != null) {
            updateItem(existing.id) {
                it.copy(
                    status = ItemStatus.PENDING, progress = 0f, error = null,
                    estSec = estimate(st.model, it.durationSec), realSec = null,
                    txtFile = null, srtFile = null, resultText = null, srtText = null,
                    aiFile = null, aiText = null, aiError = null, topic = null,
                )
            }
        } else {
            val item = QueueItem(
                id = nextId.getAndIncrement(), uri = uri, name = rec.name,
                durationSec = rec.durationSec, estSec = estimate(st.model, rec.durationSec),
                isRecording = rec.isRecording,
            )
            _state.update { it.copy(items = it.items + item) }
        }
        _state.update { it.copy(tab = MainTab.FILES, filesSection = FilesSection.QUEUE, status = "Повторная обработка: ${rec.name}") }
        startProcessing()
    }

    fun setLiveTranscriptEnabled(v: Boolean) {
        prefs.edit().putBoolean("live_transcript", v).apply()
        _state.update { it.copy(liveTranscriptEnabled = v) }
    }

    fun setNoiseSuppressionEnabled(v: Boolean) {
        prefs.edit().putBoolean("noise_suppression", v).apply()
        _state.update { it.copy(noiseSuppressionEnabled = v) }
    }

    fun setAutoProcessRecording(v: Boolean) {
        prefs.edit().putBoolean("auto_process_recording", v).apply()
        _state.update { it.copy(autoProcessRecording = v) }
    }

    // ---------- настройки ИИ-саммари ----------

    private fun setStr(key: String, value: String) = prefs.edit().putString(key, value).apply()

    private fun loadList(key: String, fallback: List<String>): List<String> {
        val raw = prefs.getString(key, null) ?: return fallback
        val list = raw.split('\n').map { it.trim() }.filter { it.isNotEmpty() }.distinct()
        return if (list.isEmpty()) fallback else list
    }

    private fun saveList(key: String, list: List<String>) {
        prefs.edit().putString(key, list.joinToString("\n")).apply()
    }

    fun setAiEnabled(v: Boolean) {
        prefs.edit().putBoolean("ai_enabled", v).apply()
        _state.update { it.copy(aiEnabled = v) }
    }

    fun setAiProvider(v: String) {
        setStr("ai_provider", v)
        _state.update { it.copy(aiProvider = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiGoKey(v: String) {
        setStr("ai_go_key", v)
        _state.update { it.copy(aiGoKey = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiGoModel(v: String) {
        setStr("ai_go_model", v)
        _state.update { it.copy(aiGoModel = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiGoEffort(v: String) {
        setStr("ai_go_effort", v)
        _state.update { it.copy(aiGoEffort = v) }
    }

    fun setAiKimiKey(v: String) {
        setStr("ai_kimi_key", v)
        _state.update { it.copy(aiKimiKey = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiKimiRegion(v: String) {
        setStr("ai_kimi_region", v)
        _state.update { it.copy(aiKimiRegion = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiKimiModel(v: String) {
        setStr("ai_kimi_model", v)
        _state.update { it.copy(aiKimiModel = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiServerUrl(v: String) {
        setStr("ai_server_url", v)
        _state.update { it.copy(aiServerUrl = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiServerKey(v: String) {
        setStr("ai_server_key", v)
        _state.update { it.copy(aiServerKey = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiServerModel(v: String) {
        setStr("ai_server_model", v)
        _state.update { it.copy(aiServerModel = v, aiStatus = null, aiStatusOk = false) }
    }

    fun setAiPrompt(v: String) {
        val tpl = PromptTemplates.idForPrompt(v)
        setStr("ai_prompt", v)
        setStr("ai_template", tpl)
        _state.update { it.copy(aiPrompt = v, aiPromptTemplate = tpl) }
    }

    /** Выбрать готовый шаблон промпта (подставляет его текст) или "custom" (оставить текст как есть). */
    fun selectAiPromptTemplate(id: String) {
        val t = PromptTemplates.byId(id)
        if (t == null) {
            setStr("ai_template", PromptTemplates.CUSTOM_ID)
            _state.update { it.copy(aiPromptTemplate = PromptTemplates.CUSTOM_ID) }
            return
        }
        setStr("ai_prompt", t.prompt)
        setStr("ai_template", t.id)
        _state.update { it.copy(aiPrompt = t.prompt, aiPromptTemplate = t.id) }
    }

    /** Запросить у провайдера список доступных моделей (для раскрывающегося списка). */
    fun refreshAiModels() {
        val st = _state.value
        if (st.aiBusy != null) return
        val provider = st.aiProvider
        _state.update { it.copy(aiBusy = "models", aiStatus = "Запрос списка моделей…", aiStatusOk = false) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                when (provider) {
                    "kimi" -> {
                        val models = AiSummary.fetchKimiModels(st.aiKimiKey, st.aiKimiRegion).map { it.id }
                        saveList("ai_kimi_models", models)
                        _state.update {
                            it.copy(
                                aiBusy = null, aiKimiModels = models,
                                aiStatus = "Доступно моделей Kimi: ${models.size}", aiStatusOk = true,
                            )
                        }
                    }
                    "server" -> {
                        val models = AiSummary.fetchServerModels(st.aiServerUrl, st.aiServerKey).map { it.id }
                        saveList("ai_server_models", models)
                        var chosen = st.aiServerModel
                        var extra = ""
                        if (chosen.isBlank() && models.isNotEmpty()) {
                            chosen = models.first()
                            setStr("ai_server_model", chosen)
                            extra = " · выбрана $chosen"
                        }
                        _state.update {
                            it.copy(
                                aiBusy = null, aiServerModels = models, aiServerModel = chosen,
                                aiStatus = "Сервер доступен, моделей: ${models.size}$extra", aiStatusOk = true,
                            )
                        }
                    }
                    else -> {
                        val models = AiSummary.fetchGoCatalog(st.aiGoKey).map { it.id }
                        saveList("ai_go_models", models)
                        _state.update {
                            it.copy(
                                aiBusy = null, aiGoModels = models,
                                aiStatus = "Доступно моделей OpenCode Go: ${models.size}", aiStatusOk = true,
                            )
                        }
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        aiBusy = null,
                        aiStatus = (e.message ?: "не удалось получить список моделей").take(240),
                        aiStatusOk = false,
                    )
                }
            }
        }
    }

    /** Проверить подключение к API: список моделей + минимальный запрос выбранной модели. */
    fun testAiConnection() {
        val st = _state.value
        if (st.aiBusy != null) return
        val cfg = aiConfig(st)
        _state.update { it.copy(aiBusy = "test", aiStatus = "Проверка подключения…", aiStatusOk = false) }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val res = AiSummary.testConnection(cfg)
                val fetched = res.models
                if (fetched != null) {
                    val ids = fetched.map { it.id }
                    when (cfg.provider) {
                        "kimi" -> {
                            saveList("ai_kimi_models", ids)
                            _state.update { it.copy(aiKimiModels = ids) }
                        }
                        "server" -> {
                            saveList("ai_server_models", ids)
                            _state.update { it.copy(aiServerModels = ids) }
                        }
                        else -> {
                            saveList("ai_go_models", ids)
                            _state.update { it.copy(aiGoModels = ids) }
                        }
                    }
                }
                if (cfg.provider == "server" && cfg.serverModel.isBlank()) {
                    fetched?.firstOrNull()?.let { first ->
                        setStr("ai_server_model", first.id)
                        _state.update { it.copy(aiServerModel = first.id) }
                    }
                }
                _state.update { it.copy(aiBusy = null, aiStatus = res.message, aiStatusOk = res.ok) }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        aiBusy = null,
                        aiStatus = (e.message ?: "ошибка проверки подключения").take(240),
                        aiStatusOk = false,
                    )
                }
            }
        }
    }

    private fun aiConfig(s: UiState): AiConfig = AiConfig(
        enabled = s.aiEnabled, provider = s.aiProvider,
        goKey = s.aiGoKey, goModel = s.aiGoModel, goEffort = s.aiGoEffort,
        kimiKey = s.aiKimiKey, kimiRegion = s.aiKimiRegion, kimiModel = s.aiKimiModel,
        serverUrl = s.aiServerUrl, serverKey = s.aiServerKey, serverModel = s.aiServerModel,
        prompt = s.aiPrompt,
    )

    // ---------- оценка времени ----------

    private fun speedKey(m: TranscriberModel) = "speed_${m.name}"

    private fun speedFor(m: TranscriberModel): Double {
        val saved = prefs.getFloat(speedKey(m), 0f).toDouble()
        if (saved > 0) return saved
        return when (m) {
            TranscriberModel.TINYASR -> 50.0
            TranscriberModel.GIGAAM -> 20.0
            TranscriberModel.WHISPER_TINY -> 8.0
            TranscriberModel.WHISPER_BASE -> 5.0
            TranscriberModel.WHISPER_SMALL -> 2.0
            TranscriberModel.WHISPER_TURBO -> 0.5
        }
    }

    private fun estimate(m: TranscriberModel, dur: Double?): Double? {
        if (dur == null) return null
        return dur / speedFor(m) + 1.0
    }

    private fun refreshEstimate() {
        val m = _state.value.model
        _state.update { st ->
            st.copy(items = st.items.map { item ->
                if (item.status == ItemStatus.PENDING) item.copy(estSec = estimate(m, item.durationSec)) else item
            })
        }
    }

    private fun calibrate(m: TranscriberModel, dur: Double, realSec: Double) {
        if (dur <= 0 || realSec <= 0) return
        val fNew = (dur / max(realSec - 0.5, 0.5)).coerceIn(1.0, 500.0)
        val old = prefs.getFloat(speedKey(m), 0f)
        val merged = if (old > 0f) (old + fNew) / 2.0 else fNew
        prefs.edit().putFloat(speedKey(m), merged.toFloat()).apply()
    }

    // ---------- запись с микрофона ----------

    fun startRecording() {
        val st = _state.value
        // Запись можно начинать и во время обработки очереди (распознавание идёт в другой корутине,
        // у диктофона своя потоковая сессия TinyASR). Нельзя только во время загрузки модели.
        if (st.downloading || st.recorder.active || st.recorder.starting) return
        val prevStatus = st.status
        runCatching { player.stop() }
        _state.update { it.copy(status = "Подготовка записи…") }
        viewModelScope.launch(Dispatchers.IO) {
            try {
                RecorderController.start(
                    live = st.liveTranscriptEnabled,
                    noiseSuppression = st.noiseSuppressionAvailable && st.noiseSuppressionEnabled,
                    language = st.language,
                    status = { s -> _state.update { it.copy(status = s) } },
                    progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                )
                _state.update { cur ->
                    cur.copy(
                        downloadProgress = null,
                        // если параллельно идёт обработка — возвращаем её статус, а не «Идёт запись…»
                        status = if (cur.busy && prevStatus.isNotBlank() && prevStatus != "Готов к работе") prevStatus
                        else "Идёт запись…",
                    )
                }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        downloadProgress = null,
                        status = "Не удалось начать запись: " + (e.message ?: "ошибка").take(140),
                    )
                }
            }
        }
    }

    fun pauseRecording() = RecorderController.setPaused(true)

    fun resumeRecording() = RecorderController.setPaused(false)

    fun stopRecording() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { RecorderController.stop() }
                .onFailure { e -> _state.update { it.copy(status = "Ошибка остановки записи: ${e.message}") } }
        }
    }

    private fun onRecordingFinished(fin: RecorderController.Finished) {
        val st = _state.value
        val item = QueueItem(
            id = nextId.getAndIncrement(),
            uri = Uri.fromFile(fin.file),
            name = fin.name,
            durationSec = fin.durationSec,
            estSec = estimate(st.model, fin.durationSec),
            isRecording = true,
        )
        val saved = when {
            fin.savedTo != null -> "Запись сохранена: ${fin.savedTo}"
            else -> "Запись готова: ${fin.name} (не удалось скопировать в «Загрузки»)"
        }
        // Синхронно снимаем флаг записи в UiState: событие finished приходит после сброса
        // состояния RecorderController, а коллектор StateFlow может ещё не успеть обновиться.
        _state.update { it.copy(items = it.items + item, status = saved, recorder = RecorderController.state.value) }
        refreshRecordings()
        if (_state.value.autoProcessRecording) {
            // Если очередь сейчас обрабатывается (или качается модель) — запустим новую запись
            // автоматически, как только текущая обработка завершится.
            autoStartAfterQueue = true
            maybeAutoProcess()
        }
    }

    /**
     * Запустить ожидающую запись, если включено «Распознать после остановки» и ничего не мешает
     * (нет активной обработки, загрузки модели или другой записи). Вызывается после окончания
     * обработки очереди, загрузки модели и остановки записи.
     */
    @Synchronized
    private fun maybeAutoProcess() {
        if (!autoStartAfterQueue) return
        val st = _state.value
        if (!st.autoProcessRecording) {
            autoStartAfterQueue = false
            return
        }
        if (st.busy || st.downloading || st.recorder.active || st.recorder.starting) return
        if (st.items.none { it.status == ItemStatus.PENDING }) {
            autoStartAfterQueue = false
            return
        }
        autoStartAfterQueue = false
        startProcessing()
    }

    // ---------- мои записи: проигрывание, переименование, удаление ----------

    fun refreshRecordings() {
        viewModelScope.launch(Dispatchers.IO) {
            val dir = LocalRecordings.dir(getApplication<Application>().filesDir)
            val list = LocalRecordings.list(dir)
            _state.update { it.copy(recordings = list) }
        }
    }

    /** Включить/поставить на паузу запись с микрофона. */
    fun togglePlayRecording(rec: LocalRecording) {
        runCatching { player.toggle(rec.file) }
    }

    fun stopPlayer() {
        runCatching { player.stop() }
    }

    /** Переименовать запись (файл в приватной папке + копию в «Загрузки/Transcriber»). */
    fun renameRecording(rec: LocalRecording, rawNewName: String) {
        val stem = LocalRecordings.sanitizeStem(rawNewName)
        if (stem.isEmpty()) {
            _state.update { it.copy(status = "Имя файла не может быть пустым") }
            return
        }
        val oldFile = rec.file
        val newName = stem + ".wav"
        if (newName == oldFile.name) return
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val dir = LocalRecordings.dir(ctx.filesDir)
            val target = File(dir, newName)
            if (target.exists()) {
                _state.update { it.copy(status = "Файл «$newName» уже существует") }
                return@launch
            }
            if (_state.value.player.path == oldFile.absolutePath) {
                withContext(Dispatchers.Main) { runCatching { player.stop() } }
            }
            val ok = runCatching { oldFile.renameTo(target) }.getOrDefault(false)
            if (!ok) {
                _state.update { it.copy(status = "Не удалось переименовать запись") }
                return@launch
            }
            ResultExporter.renameDownload(ctx, oldFile.name, newName, target)
            val oldUri = Uri.fromFile(oldFile)
            val newUri = Uri.fromFile(target)
            val archived = _state.value.processed
            val renamedArchive = archived.map { rec ->
                if (rec.sourceKey == oldUri.toString() || rec.sourcePath == oldFile.absolutePath) {
                    rec.copy(
                        sourceKey = newUri.toString(), sourcePath = target.absolutePath,
                        name = newName, isRecording = true,
                    )
                } else rec
            }
            if (renamedArchive != archived) {
                saveProcessed(renamedArchive)
                _state.update { it.copy(processed = renamedArchive) }
            }
            _state.update { st ->
                st.copy(
                    items = st.items.map { item ->
                        if (item.uri == oldUri) item.copy(uri = newUri, name = newName) else item
                    },
                    status = "Переименовано: ${oldFile.name} → $newName",
                )
            }
            val list = LocalRecordings.list(dir)
            _state.update { it.copy(recordings = list) }
        }
    }

    /** Удалить запись: приватный файл, копию в «Загрузки/Transcriber» и связанные элементы очереди. */
    fun deleteRecording(rec: LocalRecording) {
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val file = rec.file
            if (_state.value.player.path == file.absolutePath) {
                withContext(Dispatchers.Main) { runCatching { player.stop() } }
            }
            runCatching { file.delete() }
            ResultExporter.deleteDownload(ctx, rec.name)
            val uri = Uri.fromFile(file)
            val linked = _state.value.processed.filter {
                it.sourceKey == uri.toString() || it.sourcePath == file.absolutePath
            }
            val removedIds = linked.map { it.id }.toSet()
            linked.forEach { deleteDownloadsOf(ctx, it) }
            val remaining = _state.value.processed.filterNot { it.id in removedIds }
            if (removedIds.isNotEmpty()) saveProcessed(remaining)
            _state.update { st ->
                st.copy(
                    items = st.items.filterNot { it.uri == uri },
                    processed = remaining,
                    resultProcessedId = st.resultProcessedId?.takeIf { it !in removedIds },
                    status = "Запись удалена: ${rec.name}",
                )
            }
            val dir = LocalRecordings.dir(ctx.filesDir)
            val list = LocalRecordings.list(dir)
            _state.update { it.copy(recordings = list) }
        }
    }

    // ---------- добавление файлов ----------

    fun addFiles(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch(Dispatchers.IO) {
            val ctx = getApplication<Application>()
            val added = ArrayList<QueueItem>()
            var skipped = 0
            for (uri in uris) {
                try {
                    ctx.contentResolver.takePersistableUriPermission(uri, Intent.FLAG_GRANT_READ_URI_PERMISSION)
                } catch (_: Exception) {
                }
                var name: String? = null
                try {
                    ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use { c ->
                        if (c.moveToFirst()) {
                            val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                            if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                        }
                    }
                } catch (e: Exception) {
                    android.util.Log.w("Transcriber", "query display name: ${e.message}")
                }
                if (name.isNullOrBlank()) {
                    try {
                        ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                            if (c.moveToFirst()) {
                                val ni = c.getColumnIndex(OpenableColumns.DISPLAY_NAME)
                                if (ni >= 0 && !c.isNull(ni)) name = c.getString(ni)
                            }
                        }
                    } catch (e: Exception) {
                        android.util.Log.w("Transcriber", "query display name (all): ${e.message}")
                    }
                }
                var display = name?.takeIf { it.isNotBlank() }
                    ?: (uri.lastPathSegment?.substringAfterLast('/') ?: "audio")
                var dot = display.lastIndexOf('.')
                if (dot < 0) {
                    // имя без расширения (например, content://media/.../<id>) — берём по MIME-типу
                    val mime = try {
                        ctx.contentResolver.getType(uri)
                    } catch (_: Exception) {
                        null
                    }
                    val ext = MIME_EXT[mime] ?: MIME_EXT[mime?.substringBefore(';')?.trim()]
                    if (ext != null) {
                        display += ext
                        dot = display.lastIndexOf('.')
                    }
                }
                val ext = if (dot >= 0) display.substring(dot).lowercase() else ""
                if (ext !in MEDIA_EXT) {
                    skipped++
                    continue
                }
                if (_state.value.items.any { it.uri == uri }) continue
                val dur = probeDuration(ctx, uri)
                val m = _state.value.model
                val recDir = LocalRecordings.dir(ctx.filesDir).absolutePath
                val localRecording = uri.scheme == "file" && uri.path?.startsWith(recDir) == true
                added.add(
                    QueueItem(
                        id = nextId.getAndIncrement(), uri = uri, name = display,
                        durationSec = dur, estSec = estimate(m, dur),
                        isRecording = localRecording,
                    )
                )
            }
            when {
                added.isNotEmpty() -> {
                    val extra = if (skipped > 0) " (пропущено: $skipped)" else ""
                    _state.update {
                        it.copy(
                            items = it.items + added,
                            tab = MainTab.FILES,
                            filesSection = FilesSection.QUEUE,
                            status = "Добавлено файлов: ${added.size}$extra",
                        )
                    }
                }
                skipped > 0 -> _state.update { it.copy(status = "Файлы не добавлены — неподдерживаемый формат") }
                else -> _state.update { it.copy(status = "Файлы не выбраны") }
            }
        }
    }

    private fun probeDuration(ctx: Context, uri: Uri): Double? {
        val mmr = MediaMetadataRetriever()
        return try {
            if (uri.scheme == "file" && uri.path != null) mmr.setDataSource(uri.path)
            else mmr.setDataSource(ctx, uri)
            val ms = mmr.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)?.toLongOrNull()
            if (ms != null && ms > 0) ms / 1000.0 else null
        } catch (_: Exception) {
            null
        } finally {
            runCatching { mmr.release() }
        }
    }

    // ---------- импорт записей из диктофона ----------

    fun openImport() {
        _state.update {
            it.copy(
                importOpen = true, importLoading = true, importError = null,
                importItems = emptyList(), importSelected = emptySet(),
            )
        }
        refreshImport()
    }

    fun refreshImport() {
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val list = DeviceRecordings.list(getApplication())
                _state.update { it.copy(importItems = list, importLoading = false, importError = null) }
            } catch (e: Exception) {
                _state.update {
                    it.copy(
                        importItems = emptyList(), importLoading = false,
                        importError = "Нет доступа к записям: " + (e.message ?: "разрешение не выдано"),
                    )
                }
            }
        }
    }

    fun closeImport() {
        _state.update { it.copy(importOpen = false) }
    }

    fun toggleImport(id: Long) {
        _state.update { st ->
            st.copy(importSelected = if (id in st.importSelected) st.importSelected - id else st.importSelected + id)
        }
    }

    fun addSelectedImports() {
        val st = _state.value
        val uris = st.importItems.filter { it.id in st.importSelected }.map { it.uri }
        if (uris.isEmpty()) return
        _state.update { it.copy(importOpen = false, importSelected = emptySet()) }
        addFiles(uris)
    }

    // ---------- очередь ----------

    fun removeItem(id: Long) {
        _state.update { st ->
            if (st.items.any { it.id == id && it.status == ItemStatus.PROCESSING }) st
            else st.copy(items = st.items.filterNot { it.id == id }, resultItemId = if (st.resultItemId == id) null else st.resultItemId)
        }
    }

    fun clearFinished() {
        _state.update { st -> st.copy(items = st.items.filterNot { it.status == ItemStatus.DONE }) }
    }

    fun requestStop() {
        if (_state.value.busy) _state.update { it.copy(stopRequested = true) }
    }

    private fun updateItem(id: Long, transform: (QueueItem) -> QueueItem) {
        _state.update { st ->
            st.copy(items = st.items.map { if (it.id == id) transform(it) else it })
        }
    }

    private fun langArg(v: String): String? = when (v) {
        "ru" -> "ru"
        "en" -> "en"
        else -> null // «Авто» — TinyASR определит язык (tinylid)
    }

    // ---------- загрузка моделей ----------

    private fun closeOtherEngines(keep: TranscriberModel) {
        if (!keep.isWhisper && whisper != null) {
            whisper?.close(); whisper = null; whisperModel = null
        }
        if (keep != TranscriberModel.GIGAAM && giga != null) {
            giga?.close(); giga = null
        }
        if (keep != TranscriberModel.TINYASR && tiny != null) {
            tiny?.close(); tiny = null
        }
    }

    private fun ensureEngine(model: TranscriberModel) {
        closeOtherEngines(model)
        when {
            model.isWhisper -> {
                if (whisper != null && whisperModel == model) return
                if (whisper != null) {
                    whisper?.close(); whisper = null; whisperModel = null
                }
                store.ensureWhisper(
                    model,
                    status = { s -> _state.update { it.copy(status = s) } },
                    progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                )
                _state.update { it.copy(downloadProgress = null, status = "Загрузка ${model.title}…") }
                val file = store.whisperFile(model) ?: throw RuntimeException("Не найден файл модели ${model.title}")
                val eng = WhisperEngine(file)
                try {
                    eng.ensure { s -> _state.update { it.copy(status = s) } }
                } catch (e: Exception) {
                    eng.close()
                    throw e
                }
                whisper = eng
                whisperModel = model
                refreshModels()
            }
            model == TranscriberModel.GIGAAM -> {
                if (giga != null) return
                store.ensureGigaam(
                    status = { s -> _state.update { it.copy(status = s) } },
                    progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                )
                _state.update { it.copy(downloadProgress = null, status = "Загрузка GigaAM-v4…") }
                val pre = getApplication<Application>().assets.open("gigaam_v4.onnx").use { it.readBytes() }
                giga = GigaAmEngine(store.gigaamDir, pre, store.vadDir)
                refreshModels()
            }
            else -> {
                if (tiny != null) return
                store.ensureTinyAsr(
                    status = { s -> _state.update { it.copy(status = s) } },
                    progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                )
                _state.update { it.copy(downloadProgress = null, status = "Загрузка TinyASR…") }
                val eng = TinyAsrEngine(store.tinyasrDir)
                try {
                    eng.ensure { s -> _state.update { it.copy(status = s) } }
                } catch (e: Exception) {
                    eng.close()
                    throw e
                }
                tiny = eng
                refreshModels()
            }
        }
    }

    /** Заранее скачать модель (кнопка «Скачать» в настройках). */
    fun downloadModel(model: TranscriberModel) {
        if (_state.value.busy || downloadJob?.isActive == true) return
        downloadJob = viewModelScope.launch(Dispatchers.IO) {
            _state.update { it.copy(downloading = true, downloadProgress = 0f, status = "Подготовка к загрузке…") }
            try {
                when {
                    model.isWhisper -> store.ensureWhisper(
                        model,
                        status = { s -> _state.update { it.copy(status = s) } },
                        progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                    )
                    model == TranscriberModel.GIGAAM -> store.ensureGigaam(
                        status = { s -> _state.update { it.copy(status = s) } },
                        progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                    )
                    else -> store.ensureTinyAsr(
                        status = { s -> _state.update { it.copy(status = s) } },
                        progress = { p -> _state.update { it.copy(downloadProgress = p) } },
                    )
                }
                _state.update { it.copy(status = "Модель ${model.title} скачана") }
            } catch (e: Exception) {
                _state.update { it.copy(status = e.message ?: "Ошибка загрузки") }
            } finally {
                _state.update { it.copy(downloading = false, downloadProgress = null) }
                refreshModels()
                maybeAutoProcess()
            }
        }
    }

    fun deleteModel(model: TranscriberModel) {
        if (_state.value.busy || _state.value.downloading || _state.value.recorder.active) return
        when {
            model.isWhisper -> {
                if (whisperModel == model) {
                    whisper?.close(); whisper = null; whisperModel = null
                }
                store.deleteWhisper(model)
            }
            model == TranscriberModel.GIGAAM -> {
                giga?.close(); giga = null
                store.deleteGigaam()
            }
            else -> {
                tiny?.close(); tiny = null
                store.deleteTinyAsr()
            }
        }
        refreshModels()
        _state.update { it.copy(status = "Модель ${model.title} удалена") }
    }

    // ---------- обработка ----------

    /** Повторить обработку файла (например, с другой моделью распознавания или настройками ИИ). */
    fun reprocessItem(id: Long) {
        val st = _state.value
        if (st.busy || st.downloading) {
            _state.update { it.copy(status = "Дождитесь окончания обработки или остановите её") }
            return
        }
        val item = st.items.firstOrNull { it.id == id } ?: return
        if (item.status == ItemStatus.PROCESSING) return
        updateItem(id) {
            it.copy(
                status = ItemStatus.PENDING, progress = 0f, error = null,
                estSec = estimate(st.model, it.durationSec), realSec = null,
                txtFile = null, srtFile = null, resultText = null, srtText = null,
                aiFile = null, aiText = null, aiError = null, topic = null,
            )
        }
        _state.update { it.copy(tab = MainTab.FILES, filesSection = FilesSection.QUEUE, status = "Повторная обработка: ${item.name}") }
        startProcessing()
    }

    /** Немедленно остановить обработку: текущий файл возвращается в «ожидает». */
    fun stopProcessingNow() {
        val st = _state.value
        if (!st.busy) {
            _state.update { it.copy(status = "Обработка не идёт") }
            return
        }
        stopNow = true
        _state.update { it.copy(stopNowRequested = true, status = "Останавливаю обработку…") }
        runCatching { aiSignal?.cancel() }
        processJob?.cancel()
    }

    fun startProcessing() {
        val st = _state.value
        if (st.busy || st.downloading) {
            _state.update { it.copy(status = "Обработка уже идёт — остановите её или дождитесь завершения") }
            return
        }
        val pending = st.items.filter { it.status == ItemStatus.PENDING }
        if (pending.isEmpty()) {
            _state.update {
                it.copy(
                    status = if (st.items.isEmpty()) "Очередь пуста — добавьте файлы"
                    else "Нет файлов в статусе «ожидает» — они уже обработаны или в работе"
                )
            }
            return
        }
        stopNow = false
        aiSignal = null
        _state.update {
            it.copy(
                busy = true, stopRequested = false, stopNowRequested = false,
                status = "Подготовка…", processingStage = "Подготовка модели",
            )
        }
        processJob = viewModelScope.launch(Dispatchers.IO) {
            runQueue(pending.map { it.id })
        }
    }

    private fun checkStopped() {
        if (stopNow) throw CancellationException("Остановлено пользователем")
    }

    private suspend fun runQueue(ids: List<Long>) {
        try {
            val modelAtStart = _state.value.model
            _state.update { it.copy(status = "Подготовка модели…", processingStage = "Подготовка модели") }
            ensureEngine(modelAtStart)
            for (id in ids) {
                checkStopped()
                if (_state.value.stopRequested) {
                    updateItem(id) { it.copy(status = ItemStatus.SKIPPED, progress = 0f) }
                    continue
                }
                val item = _state.value.items.firstOrNull { it.id == id } ?: continue
                val diarOn = _state.value.diarization
                updateItem(id) {
                    it.copy(status = ItemStatus.PROCESSING, progress = 0f, error = null, topic = null)
                }
                _state.update { it.copy(status = "Распознаю: ${item.name}", processingStage = "Декодирование аудио") }
                val t0 = System.currentTimeMillis()
                try {
                    val ctx = getApplication<Application>()
                    val pcm = AudioDecoder.decode(ctx, item.uri)
                    checkStopped()
                    if (pcm.size < 1600) throw RuntimeException("Слишком короткая запись")
                    val dur = pcm.size / 16000.0
                    updateItem(id) { it.copy(durationSec = dur) }
                    _state.update { it.copy(processingStage = "Распознавание") }
                    val langNow = langArg(_state.value.language)
                    val progressCb: (Float) -> Unit = { p ->
                        checkStopped()
                        updateItem(id) { it.copy(progress = if (diarOn) p * 0.7f else p) }
                    }
                    var segments: List<Segment> = when {
                        whisper != null -> whisper!!.transcribe(
                            pcm, langNow, _state.value.whisperPrompt, progressCb,
                        )
                        tiny != null -> tiny!!.transcribe(pcm, langNow, progressCb)
                        else -> giga!!.transcribe(pcm, progressCb)
                    }
                    checkStopped()
                    // Диаризация: подписи «Участник N» для фраз (sherpa-onnx, модели ~35 МБ)
                    if (diarOn && segments.any { it.text.isNotBlank() }) {
                        _state.update { it.copy(processingStage = "Определение участников") }
                        try {
                            val df = File(store.diarizationDir, ModelFiles.DIARIZATION_SEG_NAME)
                            val ef = File(store.diarizationDir, ModelFiles.DIARIZATION_EMB_NAME)
                            if (!store.diarizationReady()) {
                                _state.update { it.copy(status = "Загрузка моделей диаризации…") }
                                store.ensureDiarization(
                                    status = { s -> _state.update { it.copy(status = s) } },
                                    progress = { p ->
                                        _state.update { it.copy(downloadProgress = p) }
                                        updateItem(id) { it.copy(progress = (0.7f * p).coerceIn(0f, 0.7f)) }
                                    },
                                )
                                _state.update { it.copy(downloadProgress = null) }
                                checkStopped()
                            }
                            _state.update { it.copy(status = "Определяю участников: ${item.name}") }
                            val eng = DiarizationEngine(df, ef)
                            val spans = try {
                                eng.diarize(pcm, shouldStop = { stopNow }) { p ->
                                    if (stopNow) throw CancellationException("Остановлено пользователем")
                                    updateItem(id) { it.copy(progress = (0.7f + 0.3f * p).coerceIn(0f, 1f)) }
                                }
                            } finally {
                                eng.close()
                            }
                            checkStopped()
                            segments = SpeakerLabeler.label(segments, spans)
                            updateItem(id) { it.copy(progress = 1f) }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            _state.update {
                                it.copy(status = "Диаризация не удалась: " + (e.message ?: "ошибка").take(120))
                            }
                        }
                    }
                    checkStopped()
                    val realSec = (System.currentTimeMillis() - t0) / 1000.0
                    val structured = _state.value.structured
                    val wantSrt = _state.value.srt
                    val plain = Formats.plainText(segments)
                    val txt = if (structured) Formats.structuredText(segments) else plain + "\n"
                    val srtText = if (wantSrt) Formats.srt(segments) else null
                    // ИИ-саммари с краткой темой встречи (попадает в имена файлов)
                    var aiText: String? = null
                    var aiFile: String? = null
                    var aiErr: String? = null
                    var topic: String? = null
                    val cfg = aiConfig(_state.value)
                    if (cfg.enabled && plain.isNotEmpty()) {
                        _state.update {
                            it.copy(status = "Саммари (${cfg.label}): ${item.name}", processingStage = "ИИ-саммари")
                        }
                        val signal = CancelSignal()
                        aiSignal = signal
                        try {
                            val res = AiSummary.summarizeWithTopic(cfg, plain, signal = signal)
                            if (signal.cancelled || stopNow) throw CancellationException("Остановлено пользователем")
                            topic = res.topic
                            aiText = res.text
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            if (signal.cancelled || stopNow) throw CancellationException("Остановлено пользователем")
                            aiErr = (e.message ?: "ошибка ИИ").take(240)
                            _state.update { it.copy(status = "ИИ: $aiErr") }
                        } finally {
                            aiSignal = null
                        }
                    }
                    checkStopped()
                    val stem = item.name.substringBeforeLast('.', item.name)
                    val fileBase = if (topic.isNullOrBlank()) stem else "$stem — $topic"
                    val txtPath = ResultExporter.saveToDownloads(ctx, "$fileBase.txt", "text/plain", txt)
                    val srtPath = srtText?.let {
                        ResultExporter.saveToDownloads(ctx, "$fileBase.srt", "application/x-subrip", it)
                    }
                    if (aiText != null) {
                        val aiBody = aiText!!.trim()
                        val aiSave = (if (!topic.isNullOrBlank()) "Тема: $topic\n\n" else "") + aiBody + "\n"
                        aiFile = ResultExporter.saveToDownloads(ctx, "$fileBase.ai.txt", "text/plain", aiSave)
                    }
                    val done = finishIntoProcessed(
                        id,
                        ProcessedRecord(
                            id = UUID.randomUUID().toString(),
                            sourceKey = item.uri.toString(),
                            sourcePath = item.uri.path?.takeIf { item.uri.scheme == "file" },
                            name = item.name,
                            topic = topic,
                            durationSec = dur,
                            realSec = realSec,
                            processedAt = System.currentTimeMillis(),
                            resultText = txt,
                            aiText = aiText,
                            aiError = aiErr,
                            txtFile = txtPath,
                            aiFile = aiFile,
                            srtFile = srtPath,
                            srtText = srtText,
                            isRecording = item.isRecording,
                        ),
                    )
                    // Калибруем скорость только по записям с распознанной речью: тишина обрабатывается
                    // мгновенно и сильно завышала бы оценку времени.
                    if (plain.isNotBlank()) calibrate(modelAtStart, dur, realSec)
                    _state.update { it.copy(status = "Готово: ${done.displayTitle()}") }
                } catch (e: CancellationException) {
                    updateItem(id) {
                        it.copy(status = ItemStatus.PENDING, progress = 0f, error = null, topic = null)
                    }
                    throw e
                } catch (e: Exception) {
                    val msg = (e.message ?: e.javaClass.simpleName).take(180)
                    updateItem(id) { it.copy(status = ItemStatus.ERROR, error = msg, progress = 0f) }
                    _state.update { it.copy(status = "Ошибка: ${item.name} — $msg") }
                }
            }
            if (!stopNow) _state.update { it.copy(status = "Обработка завершена") }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _state.update { it.copy(status = "Ошибка: " + (e.message ?: e.javaClass.simpleName)) }
        } finally {
            aiSignal = null
            val stopped = stopNow
            val skippedRest = _state.value.stopRequested
            stopNow = false
            _state.update {
                it.copy(
                    busy = false, processingStage = null, stopRequested = false, stopNowRequested = false,
                    downloadProgress = null,
                    status = if (stopped) "Обработка остановлена" else it.status,
                )
            }
            // Если пользователь остановил обработку, новую запись автоматически не запускаем.
            if (stopped || skippedRest) autoStartAfterQueue = false
            refreshModels()
            refreshEstimate()
            maybeAutoProcess()
        }
    }

    override fun onCleared() {
        super.onCleared()
        processJob?.cancel()
        runCatching { player.release() }
        runCatching { giga?.close() }
        runCatching { tiny?.close() }
        runCatching { whisper?.close() }
    }

    companion object {
        val MIME_EXT = mapOf(
            "audio/mp4" to ".m4a", "audio/x-m4a" to ".m4a", "audio/mp4a-latm" to ".m4a",
            "video/mp4" to ".mp4", "audio/mpeg" to ".mp3", "audio/mp3" to ".mp3",
            "audio/wav" to ".wav", "audio/x-wav" to ".wav", "audio/wave" to ".wav",
            "audio/flac" to ".flac", "audio/x-flac" to ".flac", "audio/ogg" to ".ogg",
            "audio/opus" to ".opus", "audio/webm" to ".webm", "video/webm" to ".webm",
            "audio/aac" to ".aac", "audio/x-aac" to ".aac", "audio/3gpp" to ".3gp",
            "video/3gpp" to ".3gp", "video/x-matroska" to ".mkv", "audio/x-matroska" to ".mka",
            "video/quicktime" to ".mov", "audio/amr" to ".amr", "video/x-msvideo" to ".avi",
            "video/x-ms-wmv" to ".wmv", "video/mpeg" to ".mpg", "audio/x-ms-wma" to ".wma",
            "audio/aiff" to ".aiff", "audio/x-aiff" to ".aiff",
        )

        val MEDIA_EXT = setOf(
            ".mp3", ".mp2", ".wav", ".m4a", ".m4b", ".aac", ".flac", ".ogg", ".opus", ".wma",
            ".aiff", ".aif", ".caf", ".amr", ".ac3", ".mka", ".wv", ".ape",
            ".mp4", ".m4v", ".mkv", ".avi", ".mov", ".webm", ".wmv", ".asf", ".flv", ".f4v",
            ".mpg", ".mpeg", ".mpe", ".m2v", ".ts", ".mts", ".m2ts", ".m2t", ".3gp", ".3g2",
            ".vob", ".ogv", ".rm", ".rmvb", ".divx", ".dv", ".mxf",
        )
    }
}
