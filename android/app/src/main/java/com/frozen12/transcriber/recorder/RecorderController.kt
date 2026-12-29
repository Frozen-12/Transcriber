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
    private const val PUSH_SAMPLES = 5120 // 0.32 c — такт потоковой расшифровки TinyASR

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
    @Volatile private var activeSession = false
    private var thread: Thread? = null
    private var audioRecord: AudioRecord? = null
    private var writer: WavFileWriter? = null
    private var session: TinyAsrSession? = null
    private var liveEngine: TinyAsrEngine? = null
    private var currentFile: File? = null
    private var currentName: String = ""
    private var pausedTotalMs = 0L
    private var pauseStartedAt = 0L
    private var recordedSamples = 0L
    private var lastLiveText = ""

    fun init(context: Context) {
        appContext = context.applicationContext
    }

    private fun app(): Context = appContext ?: throw IllegalStateException("RecorderController не инициализирован")

    /** Начать запись (вызывать из корутины на Dispatchers.IO). */
    fun start(live: Boolean, language: String, status: (String) -> Unit, progress: (Float?) -> Unit) {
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
                    eng.ensure { status(it) }
                    val langs = when (language) {
                        "ru" -> "ru"
                        "en" -> "en"
                        else -> "ru,en,uk"
                    }
                    session = eng.openSession(langs, beam = 4, lowCpu = true)
                    liveEngine = eng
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
            currentName = "Запись $stamp.wav"
            val file = File(dir, currentName)
            currentFile = file
            writer = WavFileWriter(file)
            recordedSamples = 0
            pausedTotalMs = 0
            lastLiveText = ""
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
            running = true
            paused = false
            activeSession = liveOk
            rec.startRecording()
            if (rec.recordingState != AudioRecord.RECORDSTATE_RECORDING) {
                running = false
                throw RuntimeException("Микрофон недоступен (возможно, занят другим приложением)")
            }
            status("")
            _levels.value = FloatArray(64)
            _state.update { it.copy(starting = false, active = true, paused = false, liveEnabled = liveOk) }
            // 4. Foreground-сервис с уведомлением
            runCatching { RecorderService.start(ctx) }
            // 5. Поток чтения
            val t = Thread({ recordLoop() }, "TranscriberRecorder")
            thread = t
            t.start()
        } catch (e: Exception) {
            running = false
            cleanup()
            _state.value = State(liveEnabled = live)
            throw e
        }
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
        if (value) {
            pauseStartedAt = System.currentTimeMillis()
        } else {
            if (pauseStartedAt > 0) pausedTotalMs += System.currentTimeMillis() - pauseStartedAt
            pauseStartedAt = 0
        }
        _state.update { it.copy(paused = value) }
    }

    private fun recordLoop() {
        val rec = audioRecord ?: return
        val reader = ShortArray(1600) // 100 мс
        val floatBuf = FloatArray(1600)
        var liveBuf = FloatArray(PUSH_SAMPLES)
        var liveLen = 0
        var lastTick = System.currentTimeMillis()
        val startedAt = System.currentTimeMillis()
        while (running) {
            val n = try {
                rec.read(reader, 0, reader.size)
            } catch (e: Exception) {
                -1
            }
            if (n < 0) break
            if (n == 0) continue
            if (!paused) {
                for (i in 0 until n) floatBuf[i] = reader[i] / 32768f
                if (_levels.subscriptionCount.value > 0) {
                    var peak = 0f
                    for (i in 0 until n) peak = max(peak, abs(floatBuf[i]))
                    val previous = _levels.value
                    val next = FloatArray(previous.size)
                    previous.copyInto(next, startIndex = 1)
                    next[next.lastIndex] = sqrt(peak)
                    _levels.value = next
                }
                runCatching { writer?.write(floatBuf, n) }
                recordedSamples += n
                if (activeSession && session != null) {
                    if (liveLen + n > liveBuf.size) {
                        val nb = FloatArray(max(liveBuf.size * 2, liveLen + n))
                        System.arraycopy(liveBuf, 0, nb, 0, liveLen)
                        liveBuf = nb
                    }
                    System.arraycopy(floatBuf, 0, liveBuf, liveLen, n)
                    liveLen += n
                    if (liveLen >= PUSH_SAMPLES) {
                        val chunk = liveBuf.copyOfRange(0, liveLen)
                        liveLen = 0
                        pushLive(chunk)
                    }
                }
            }
            val now = System.currentTimeMillis()
            if (now - lastTick >= 200) {
                lastTick = now
                val elapsed = ((if (paused) pauseStartedAt else now) - startedAt - pausedTotalMs).coerceAtLeast(0)
                _state.update { it.copy(elapsedMs = elapsed) }
            }
        }
    }

    private fun pushLive(chunk: FloatArray) {
        val s = session ?: return
        try {
            val txt = s.push(chunk)
            val lang = s.currentLang
            if (txt != lastLiveText || lang != null) {
                lastLiveText = txt
                _state.update { it.copy(liveText = txt, liveLang = lang ?: it.liveLang) }
            }
        } catch (_: Exception) {
        }
    }

    /** Остановить запись, сохранить WAV в «Загрузки/Transcriber»; итог приходит в [finished]. */
    fun stop(): Finished? {
        if (_state.value.starting) {
            _state.update { it.copy(starting = false, status = "") }
            return null
        }
        if (!running && !_state.value.active) return null
        running = false
        try {
            audioRecord?.stop()
        } catch (_: Exception) {
        }
        val t = thread
        if (t != null && t !== Thread.currentThread()) {
            runCatching { t.join(1500) }
        }
        thread = null
        val liveTxt = runCatching { session?.finish() }.getOrNull() ?: lastLiveText
        val totalSamples = writer?.samplesWritten ?: recordedSamples
        val durationSec = totalSamples / SAMPLE_RATE.toDouble()
        val file = currentFile
        val name = currentName
        val liveEnabled = _state.value.liveEnabled
        cleanup()
        val ctx = appContext
        var result: Finished? = null
        if (file != null && file.isFile && durationSec >= 0.5) {
            val savedTo = if (ctx != null) ResultExporter.saveFileToDownloads(ctx, name, "audio/wav", file) else null
            result = Finished(file, name, durationSec, savedTo, liveTxt)
        } else {
            runCatching { file?.delete() }
        }
        _state.value = State(liveEnabled = liveEnabled)
        if (ctx != null) runCatching { RecorderService.stop(ctx) }
        if (result != null) _finished.tryEmit(result)
        return result
    }

    private fun cleanup() {
        runCatching { session?.close() }
        session = null
        runCatching { liveEngine?.close() }
        liveEngine = null
        runCatching { writer?.close() }
        writer = null
        runCatching { audioRecord?.release() }
        audioRecord = null
        activeSession = false
        currentFile = null
        thread = null
    }
}
