@file:Suppress("DEPRECATION", "OVERRIDE_DEPRECATION")

package com.frozen12.transcriber.calls

import android.Manifest
import android.app.NotificationManager
import android.app.NotificationChannel
import android.app.PendingIntent
import android.app.Service
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.ServiceConnection
import android.content.pm.PackageManager
import android.os.IBinder
import android.os.SystemClock
import android.telephony.PhoneStateListener
import android.telephony.TelephonyManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.frozen12.transcriber.BuildConfig
import com.frozen12.transcriber.MainActivity
import com.frozen12.transcriber.R
import com.frozen12.transcriber.recorder.LocalRecordings
import com.frozen12.transcriber.recorder.RecorderController
import kotlinx.coroutines.*
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import rikka.shizuku.Shizuku
import java.io.File

data class CallState(
    val enabled: Boolean = false,
    val connected: Boolean = false,
    val inCall: Boolean = false,
    val recording: Boolean = false,
    val message: String = "",
    val waitingForShizuku: Boolean = false,
) {
    val title get() = when {
        !enabled -> "Запись звонков выключена"
        !connected && waitingForShizuku -> "Ожидание Shizuku"
        !connected -> "Подключение к Shizuku…"
        recording -> "Идёт запись звонка"
        inCall -> "Разговор без записи"
        else -> "Ожидание звонка"
    }
}

object Calls {
    const val ENABLE = "enable"
    const val DISABLE = "disable"
    const val RECORD = "record"
    const val STOP = "stop"
    const val CHANNEL = "cellular_calls"
    val current = MutableStateFlow(CallState())
    val state = current.asStateFlow()
    val saved = Channel<File>(Channel.UNLIMITED)
    val finished = saved.receiveAsFlow()

    fun prefs(ctx: Context) = ctx.getSharedPreferences("calls", Context.MODE_PRIVATE)
    fun mode(ctx: Context) = CallMode.entries.find { it.name == prefs(ctx).getString("mode", null) } ?: CallMode.MANUAL
    fun available() = runCatching { Shizuku.pingBinder() && Shizuku.getVersion() >= 13 && Shizuku.getUid() == 2000 }.getOrDefault(false)
    fun authorized() = runCatching {
        available() && Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED
    }.getOrDefault(false)

    /** Разрешения Android, без проверки текущего состояния Shizuku. */
    fun localAllowed(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE &&
            ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
    }

    fun allowed(ctx: Context): Boolean = localAllowed(ctx) && authorized()

    fun send(ctx: Context, action: String) {
        val intent = Intent(ctx, CallService::class.java).setAction(action)
        runCatching {
            if (action == ENABLE) ContextCompat.startForegroundService(ctx, intent) else ctx.startService(intent)
        }.onFailure { current.value = current.value.copy(message = "Откройте приложение и повторите запуск.") }
    }
}

/** Started only by the visible settings screen. Never re-arm after process death or reboot. */
class CallService : Service(), ServiceConnection {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private val nm by lazy { getSystemService(NotificationManager::class.java) }
    private val phone by lazy { getSystemService(TelephonyManager::class.java) }
    private val gate by lazy { CallGate(Calls.mode(this)) }
    private val args by lazy {
        Shizuku.UserServiceArgs(ComponentName(this, CallAudioService::class.java))
            .daemon(false).processNameSuffix("call_audio").version(BuildConfig.VERSION_CODE)
    }
    private var bound = false
    private var remote: ICallAudio? = null
    private var capture: Job? = null
    private var connectJob: Job? = null
    private var monitorJob: Job? = null
    private var retryCount = 0
    private var waitingForBinder = false
    private var listening = false
    private var shuttingDown = false
    private var message = ""
    private var startedAt = 0L
    private val died = Shizuku.OnBinderDeadListener {
        onShizukuLost("Shizuku остановлен. Подключение восстановится автоматически.")
    }
    private val received = Shizuku.OnBinderReceivedListener { onShizukuBack() }
    private val listener = object : PhoneStateListener() {
        override fun onCallStateChanged(state: Int, number: String?) {
            if (shuttingDown || remote == null) return
            when (state) {
                TelephonyManager.CALL_STATE_RINGING -> gate.ring()
                TelephonyManager.CALL_STATE_IDLE -> {
                    gate.idle()
                    capture?.cancel()
                }
                TelephonyManager.CALL_STATE_OFFHOOK -> {
                    if (!gate.active) message = ""
                    if (gate.offHook()) record()
                }
            }
            show()
        }
    }

    override fun onCreate() {
        super.onCreate()
        Shizuku.addBinderDeadListener(died)
        Shizuku.addBinderReceivedListenerSticky(received)
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == Calls.ENABLE && !bound && !waitingForBinder -> {
                nm.createNotificationChannel(NotificationChannel(Calls.CHANNEL, "Запись звонков", NotificationManager.IMPORTANCE_LOW))
                startForeground(1002, notification(CallState(enabled = true)))
                if (!Calls.localAllowed(this)) {
                    shutdown("Проверьте доступ к телефону, микрофону и уведомлениям.")
                    return START_NOT_STICKY
                }
                startMonitor()
                show()
                if (Calls.authorized()) connect() else waitForShizuku("Запустите Shizuku и предоставьте доступ диктофону.")
            }
            intent?.action == Calls.DISABLE -> shutdown("")
            !bound && !waitingForBinder -> shutdown("")
            intent?.action == Calls.STOP -> capture?.cancel()
            intent?.action == Calls.RECORD -> record()
        }
        return START_NOT_STICKY
    }

    private fun connect() {
        if (shuttingDown || bound) return
        if (!Calls.authorized()) {
            waitForShizuku("Shizuku недоступен. Подключение восстановится автоматически.")
            return
        }
        waitingForBinder = false
        bound = true
        message = if (retryCount == 0) "Запуск службы записи…" else "Подключение… попытка ${retryCount + 1} из ${CallConnection.MAX_ATTEMPTS}"
        show()
        try {
            Shizuku.bindUserService(args, this)
        } catch (_: Exception) {
            bound = false
            retryOrFail("Не удалось запустить службу Shizuku")
            return
        }
        connectJob?.cancel()
        connectJob = scope.launch {
            delay(CallConnection.TIMEOUT_MS)
            if (!shuttingDown && bound && remote == null) {
                dropBinding(remove = true)
                retryOrFail("Shizuku не запустил службу записи")
            }
        }
    }

    private fun retryOrFail(reason: String) {
        if (shuttingDown) return
        if (!CallConnection.canRetry(retryCount)) {
            shutdown("$reason. Проверьте Shizuku и повторите подключение.")
            return
        }
        retryCount++
        message = "$reason. Повторная попытка ${retryCount + 1} из ${CallConnection.MAX_ATTEMPTS}…"
        show()
        connectJob?.cancel()
        connectJob = scope.launch {
            delay(CallConnection.retryDelayMs(retryCount))
            if (shuttingDown) return@launch
            if (Calls.authorized()) connect() else waitForShizuku("Shizuku недоступен. Подключение восстановится автоматически.")
        }
    }

    private fun dropBinding(remove: Boolean) {
        connectJob?.cancel()
        connectJob = null
        remote = null
        val wasBound = bound
        bound = false
        if (wasBound) runCatching { Shizuku.unbindUserService(args, this, remove) }
    }

    private fun waitForShizuku(reason: String) {
        dropBinding(remove = false)
        waitingForBinder = true
        retryCount = 0
        message = reason
        show()
    }

    private fun onShizukuLost(reason: String) {
        if (shuttingDown) return
        capture?.cancel()
        waitingForBinder = true
        retryCount = 0
        dropBinding(remove = false)
        message = reason
        show()
    }

    private fun onShizukuBack() {
        if (shuttingDown || !waitingForBinder) return
        if (!Calls.localAllowed(this)) {
            shutdown("Проверьте доступ к телефону, микрофону и уведомлениям.")
            return
        }
        if (!Calls.authorized()) {
            message = "Shizuku запущен. Предоставьте доступ диктофону."
            show()
            return
        }
        waitingForBinder = false
        retryCount = 0
        connect()
    }

    private fun startMonitor() {
        if (monitorJob?.isActive == true) return
        monitorJob = scope.launch {
            while (isActive && !shuttingDown) {
                delay(if (waitingForBinder) 5_000 else 30_000)
                if (!Calls.localAllowed(this@CallService)) {
                    shutdown("Доступ отозван. Проверьте разрешения.")
                    break
                }
                if (waitingForBinder) {
                    if (Shizuku.pingBinder()) onShizukuBack()
                } else if (!Shizuku.pingBinder()) {
                    onShizukuLost("Shizuku остановлен. Подключение восстановится автоматически.")
                } else if (!Calls.authorized()) {
                    shutdown("Доступ к Shizuku отозван. Проверьте разрешения и Shizuku.")
                    break
                }
            }
        }
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (shuttingDown || !bound) return
        remote = ICallAudio.Stub.asInterface(service)
        connectJob?.cancel()
        connectJob = null
        retryCount = 0
        message = ""
        try {
            if (!listening) {
                phone.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
                listening = true
            }
            show()
        } catch (_: Exception) {
            shutdown("Android не разрешил отслеживать состояние звонка.")
        }
    }

    override fun onServiceDisconnected(name: ComponentName) {
        if (shuttingDown || !bound) return
        capture?.cancel()
        dropBinding(remove = true)
        retryOrFail("Связь со службой Shizuku потеряна")
    }

    private fun record() {
        val source = remote ?: return
        if (!gate.active || capture != null || shuttingDown) return
        if (!Calls.localAllowed(this)) return shutdown("Проверьте разрешения и Shizuku.")
        if (!Calls.authorized()) {
            if (Shizuku.pingBinder()) shutdown("Доступ к Shizuku отозван.") else onShizukuLost("Shizuku остановлен. Подключение восстановится автоматически.")
            return
        }
        val mic = RecorderController.state.value
        if (mic.active || mic.starting) {
            message = "Сначала остановите диктофон."
            show()
            return
        }
        val incoming = gate.incoming.takeIf { gate.directionKnown }
        val stereo = Calls.prefs(this).getBoolean("stereo", false)
        startedAt = System.currentTimeMillis()
        message = "Подготовка аудио…"
        var result = "Запись остановлена"
        val job = scope.launch(Dispatchers.IO, start = CoroutineStart.LAZY) {
            try {
                val channels = source.open(stereo)
                val dir = LocalRecordings.calls(LocalRecordings.dir(filesDir))
                check(dir.isDirectory || dir.mkdirs()) { "Нет доступа к папке записей" }
                CallRecording(dir, incoming, channels).use { wav ->
                    withContext(Dispatchers.Main) {
                        message = if (channels == 2) "Два канала" else "Общий канал"
                        show()
                    }
                    var lastData = SystemClock.elapsedRealtime()
                    var lastPermissionCheck = lastData
                    var interrupted = false
                    try {
                        while (isActive) {
                            if (SystemClock.elapsedRealtime() - lastPermissionCheck >= 3000) {
                                lastPermissionCheck = SystemClock.elapsedRealtime()
                                if (!Calls.localAllowed(this@CallService) || (Shizuku.pingBinder() && !Calls.authorized())) {
                                    withContext(Dispatchers.Main) { shutdown("Доступ к записи звонков отозван.") }
                                    break
                                }
                            }
                            val pcm = source.readPcm()
                            val now = SystemClock.elapsedRealtime()
                            if (pcm.isEmpty()) {
                                if (now - lastData > 5000) { interrupted = true; break }
                                delay(20)
                            } else {
                                wav.write(pcm)
                                lastData = now
                            }
                        }
                    } catch (_: CancellationException) {
                        // Hang-up, Shizuku restart or explicit stop: finalize the WAV even when cancelled.
                    } catch (_: Exception) {
                        interrupted = true
                    }
                    val file = wav.publish()
                    result = when {
                        interrupted -> "Поток прерван. Сохранена часть разговора."
                        wav.oneSided -> "Один канал без звука. Попробуйте общий канал."
                        else -> "Звонок сохранён в «Моих записях»"
                    }
                    Calls.saved.trySend(file)
                }
            } catch (_: CancellationException) {
                result = "Запись отменена"
            } catch (e: Exception) {
                android.util.Log.w("CallAudio", "Capture failed", e)
                result = if (e is IllegalStateException && e.message?.startsWith("Нет звука") == true) e.message!!
                    else "Не удалось записать звонок. Проверьте Shizuku, поддержку аудио и свободное место."
            } finally {
                runCatching { source.finish() }
            }
        }
        capture = job
        job.invokeOnCompletion {
            scope.launch {
                capture = null
                if (!waitingForBinder && remote != null) message = result
                show()
            }
        }
        show()
        job.start()
    }

    private fun show() {
        if (shuttingDown) return
        val state = CallState(
            enabled = true, connected = remote != null, inCall = gate.active,
            recording = capture != null, message = message, waitingForShizuku = waitingForBinder,
        )
        Calls.current.value = state
        nm.notify(1002, notification(state))
    }

    private fun notification(st: CallState): android.app.Notification {
        fun action(id: String) = PendingIntent.getService(this, 0,
            Intent(this, CallService::class.java).setAction(id), PendingIntent.FLAG_IMMUTABLE)
        val open = PendingIntent.getActivity(this, 2, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val builder = NotificationCompat.Builder(this, Calls.CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_record).setContentTitle(st.title)
            .setContentText(st.message.ifBlank { "Режим: ${Calls.mode(this).label}" })
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true).setSilent(true)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
        if (st.recording) builder.setWhen(startedAt).setUsesChronometer(true)
            .addAction(0, "Остановить", action(Calls.STOP))
        else if (st.inCall && st.connected) builder.addAction(0, "Записать", action(Calls.RECORD))
        return builder.addAction(0, "Выключить режим", action(Calls.DISABLE)).build()
    }

    private fun shutdown(reason: String) {
        if (shuttingDown) return
        shuttingDown = true
        capture?.cancel()
        Calls.current.value = CallState(message = reason)
        stopSelf()
    }

    override fun onDestroy() {
        if (!shuttingDown) Calls.current.value = CallState()
        shuttingDown = true
        scope.cancel()
        if (listening) runCatching { phone.listen(listener, PhoneStateListener.LISTEN_NONE) }
        listening = false
        Shizuku.removeBinderDeadListener(died)
        Shizuku.removeBinderReceivedListener(received)
        if (bound) runCatching { Shizuku.unbindUserService(args, this, true) }
        bound = false
        super.onDestroy()
    }
}
