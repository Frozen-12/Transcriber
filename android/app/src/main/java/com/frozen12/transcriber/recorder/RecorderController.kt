package com.frozen12.transcriber.recorder

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.engine.ModelStore
import com.frozen12.transcriber.engine.TinyAsrEngine
import com.frozen12.transcriber.engine.TinyAsrSession
import com.frozen12.transcriber.export.ResultExporter
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import java.io.File
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.max
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Диктофон приложения: запись с микрофона в WAV (16 кГц моно, PCM16) + живая расшифровка
 * потоковой сессией TinyASR. Работает в фоне (процесс держит RecorderService).
 */
object RecorderController {
    data class State(
        val active: Boolean = false,
        val paused: Boolean = false,
        val starting: Boolean = false,
        val stopping: Boolean = false,
        val noiseSuppressionActive: Boolean? = null,
        val elapsedMs: Long = 0,
        val liveText: String = "",
        val liveLang: String? = null,
        val liveEnabled: Boolean = true,
        val status: String = "",
    )

    data class Finished(
        val file: File,
        val name: String,
        val durationSec: Double,
        val savedTo: String?,
        val liveText: String,
    )

    private const val SAMPLE_RATE = 16000
    val noiseSuppressionAvailable: Boolean get() = AndroidNoiseFilter.available

    private val _state = MutableStateFlow(State())
    val state: StateFlow<State> = _state
    // Уровень звука нужен только открытому экрану записи, не сервису уведомлений.
    private val _levels = MutableStateFlow(FloatArray(64))
    val levels: StateFlow<FloatArray> = _levels
    private val _finished = MutableSharedFlow<Finished>(extraBufferCapacity = 4)
    val finished: SharedFlow<Finished> = _finished

    private var appContext: Context? = null

    @Volatile private var running = false
    @Volatile private var paused = false
    @Volatile private var thread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var suppressor: RecordingFilter? = null
    private var liveQueue: LivePcmQueue? = null
    private var session: TinyAsrSession? = null
    private var liveEngine: TinyAsrEngine? = null

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun app(): Context = appContext ?: throw IllegalStateException("RecorderController не инициализирован")

    /** Начать запись (вызывать из корутины на Dispatchers.IO). */
    @Synchronized
    fun start(live: Boolean, noiseSuppression: Boolean, language: String, status: (String) -> Unit, progress: (Float?) -> Unit) {
        if (running || _state.value.starting || _state.value.active) return
        val ctx = app()
        if (ContextCompat.checkSelfPermission(ctx, Manifest.permission.RECORD_AUDIO) != PackageManager.PERMISSION_GRANTED) {
            throw RuntimeException("Нет разрешения на доступ к микрофону")
        }
        _state.update {
            it.copy(
                starting = true, paused = false, elapsedMs = 0, liveText = "", liveLang = null,
                liveEnabled = live, status = "",
            )
        }
        var createdFile: File? = null
        var writer: WavFileWriter? = null
        try {
            // 1. Живая расшифровка — потоковая сессия TinyASR
            var liveOk = live
            if (live) {
                try {
                    status("Подготовка живой расшифровки…")
                    val store = ModelStore(File(ctx.filesDir, "models"))
                    store.ensureTinyAsr(status = { status(it) }, progress = { progress(it) })
                    progress(null)
                    status("Загрузка TinyASR для расшифровки…")
                    val eng = TinyAsrEngine(store.tinyasrDir)
                    liveEngine = eng
                    eng.ensure { status(it) }
                    val langs = when (language) {
                        "ru" -> "ru"
                        "en" -> "en"
                        else -> "ru,en,uk"
                    }
                    session = eng.openSession(langs, beam = 4, lowCpu = true)
                } catch (e: Exception) {
                    android.util.Log.w("Transcriber", "live transcribe unavailable: ${e.message}")
                    runCatching { session?.close() }; session = null
                    runCatching { liveEngine?.close() }; liveEngine = null
                    liveOk = false
                    _state.update {
                        it.copy(status = "Живая расшифровка недоступна: " + (e.message ?: "ошибка").take(140))
                    }
                }
            }
            // 2. Файл и WAV-писатель
            val dir = File(ctx.filesDir, "recordings").apply { mkdirs() }
            val stamp = SimpleDateFormat("yyyy-MM-dd HH-mm-ss", Locale.US).format(Date())
            var file = File(dir, "Запись $stamp.wav")
            var suffix = 1
            while (!file.createNewFile()) file = File(dir, "Запись $stamp (${suffix++}).wav")
            createdFile = file
            val wav = WavFileWriter(file)
            writer = wav
            // 3. AudioRecord (16 кГц, моно, PCM16)
            val minBuf = AudioRecord.getMinBufferSize(
                SAMPLE_RATE, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
            )
            val bufBytes = max(minBuf, SAMPLE_RATE * 2)
            val rec = createAudioRecord(bufBytes)
            if (rec.state != AudioRecord.STATE_INITIALIZED) {
                rec.release()
                throw RuntimeException("Не удалось инициализировать микрофон")
            }
            audioRecord = rec
            paused = false
            suppressor = startCapture(createFilter = {
                if (noiseSuppression) AndroidNoiseFilter.attach(rec.audioSessionId) else null
            }) {
                rec.startRecording()
                check(rec.recordingState == AudioRecord.RECORDSTATE_RECORDING) {
                    "Микрофон недоступен (возможно, занят другим приложением)"
                }
            }
            val filtered = if (noiseSuppression) suppressor != null else null
            session?.let { s ->
                liveQueue = LivePcmQueue(onFailure = { message ->
                    _state.update { it.copy(liveEnabled = false, status = message) }
                }) { chunk ->
                    val text = s.push(chunk)
                    _state.update { it.copy(liveText = text, liveLang = s.currentLang ?: it.liveLang) }
                }
            }
            status("")
            _levels.value = FloatArray(64)
            running = true
            _state.update { it.copy(starting = false, active = true, paused = false, liveEnabled = liveOk,
                noiseSuppressionActive = filtered) }
            // 4. Foreground-сервис с уведомлением
            runCatching { RecorderService.start(ctx) }
            // 5. Поток чтения
            val t = Thread({ recordLoop(rec, wav, file) }, "TranscriberRecorder")
            thread = t
            t.start()
        } catch (e: Exception) {
            running = false
            releaseMicrophone()
            runCatching { writer?.close() }
            runCatching { createdFile?.delete() }
            closeLive()
            thread = null
            _state.value = State(liveEnabled = live)
            throw e
        }
    }

    private fun releaseMicrophone() {
        runCatching { suppressor?.close() }
        suppressor = null
        runCatching { audioRecord?.release() }
        audioRecord = null
    }

    @SuppressLint("MissingPermission")
    private fun createAudioRecord(bufBytes: Int): AudioRecord {
        val fmt = AudioFormat.Builder()
            .setSampleRate(SAMPLE_RATE)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
            .build()
        return try {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.VOICE_RECOGNITION)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufBytes)
                .build()
        } catch (e: Exception) {
            AudioRecord.Builder()
                .setAudioSource(MediaRecorder.AudioSource.MIC)
                .setAudioFormat(fmt)
                .setBufferSizeInBytes(bufBytes)
                .build()
        }
    }

    fun setPaused(value: Boolean) {
        if (!running || !_state.value.active) return
        if (value == paused) return
        paused = value
        _state.update { it.copy(paused = value) }
    }

    private fun recordLoop(rec: AudioRecord, wav: WavFileWriter, file: File) {
        val reader = ShortArray(1600) // 100 мс
        var error = ""
        try {
            while (running) {
                val n = try {
                    rec.read(reader, 0, reader.size)
                } catch (e: Exception) {
                    if (!running) break
                    throw e
                }
                if (n < 0) {
                    if (running) error = "Микрофон перестал передавать звук (код $n)."
                    break
                }
                if (n == 0 || paused) continue
                wav.write(reader, n)
                liveQueue?.offer(reader, n)
                if (_levels.subscriptionCount.value > 0) {
                    var peak = 0f
                    for (i in 0 until n) peak = max(peak, abs(reader[i].toInt()) / 32768f)
                    val previous = _levels.value
                    val next = FloatArray(previous.size)
                    previous.copyInto(next, startIndex = 1)
                    next[next.lastIndex] = sqrt(peak)
                    _levels.value = next
                }
                val elapsed = wav.samplesWritten * 1000 / SAMPLE_RATE
                if (elapsed - _state.value.elapsedMs >= 200) _state.update { it.copy(elapsedMs = elapsed) }
            }
        } catch (e: Exception) {
            error = "Запись прервана: ${(e.message ?: "ошибка аудио").take(140)}"
        } finally {
            finishRecording(wav, file, error)
        }
    }

    /** И экран, и уведомление могут запросить остановку. Файл закрывает только поток записи. */
    fun stop() {
        val t = synchronized(this) {
            if (running) {
                running = false
                _state.update { it.copy(stopping = true) }
                runCatching { audioRecord?.stop() }
            }
            thread
        }
        t?.join()
    }

    private fun finishRecording(wav: WavFileWriter, file: File, error: String) {
        synchronized(this) {
            running = false
            _state.update { it.copy(stopping = true) }
            releaseMicrophone()
        }
        val closed = runCatching { wav.close() }.isSuccess
        val liveTxt = closeLive()
        val durationSec = wav.samplesWritten / SAMPLE_RATE.toDouble()
        val name = file.name
        val liveEnabled = _state.value.liveEnabled
        val ctx = appContext
        var result: Finished? = null
        if (closed && file.isFile && durationSec >= 0.5) {
            val savedTo = if (ctx != null) ResultExporter.saveFileToDownloads(ctx, name, "audio/wav", file) else null
            result = Finished(file, name, durationSec, savedTo, liveTxt)
        } else if (closed) {
            runCatching { file.delete() }
        }
        if (ctx != null) runCatching { RecorderService.stop(ctx) }
        thread = null
        _state.value = State(liveEnabled = liveEnabled, status = if (closed) error else "Не удалось завершить WAV-файл.")
        if (result != null) _finished.tryEmit(result)
    }

    private fun closeLive(): String {
        liveQueue?.close()
        liveQueue = null
        val text = runCatching { session?.finish() }.getOrNull() ?: _state.value.liveText
        runCatching { session?.close() }
        session = null
        runCatching { liveEngine?.close() }
        liveEngine = null
        return text
    }
}
