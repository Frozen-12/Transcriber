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
) {
    val title get() = when {
        !enabled -> "Запись звонков выключена"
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

    fun allowed(ctx: Context): Boolean {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        return nm.areNotificationsEnabled() && nm.getNotificationChannel(CHANNEL)?.importance != NotificationManager.IMPORTANCE_NONE &&
            ctx.checkSelfPermission(Manifest.permission.READ_PHONE_STATE) == PackageManager.PERMISSION_GRANTED &&
            ctx.checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED && authorized()
    }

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
    private var shuttingDown = false
    private var message = ""
    private var startedAt = 0L
    private val died = Shizuku.OnBinderDeadListener { shutdown("Shizuku остановлен. Подключитесь снова.") }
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

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when {
            intent?.action == Calls.ENABLE && !bound -> {
                nm.createNotificationChannel(NotificationChannel(Calls.CHANNEL, "Запись звонков", NotificationManager.IMPORTANCE_LOW))
                startForeground(1002, notification(CallState(enabled = true)))
                if (!Calls.allowed(this)) {
                    shutdown("Проверьте доступ к телефону, микрофону, уведомлениям и Shizuku.")
                    return START_NOT_STICKY
                }
                show()
                Shizuku.addBinderDeadListener(died)
                try {
                    Shizuku.bindUserService(args, this)
                    bound = true
                    scope.launch {
                        delay(12000)
                        if (remote == null) shutdown("Shizuku не запустил сервис записи. Повторите подключение.")
                        while (isActive && !shuttingDown) {
                            delay(30000)
                            if (!Calls.allowed(this@CallService)) {
                                shutdown("Доступ отозван. Проверьте разрешения и Shizuku.")
                                break
                            }
                        }
                    }
                } catch (_: Exception) {
                    shutdown("Не удалось подключиться к Shizuku.")
                }
            }
            !bound || intent?.action == Calls.DISABLE -> shutdown("")
            intent?.action == Calls.STOP -> capture?.cancel()
            intent?.action == Calls.RECORD -> record()
        }
        return START_NOT_STICKY
    }

    override fun onServiceConnected(name: ComponentName, service: IBinder) {
        if (shuttingDown || !bound) return
        remote = ICallAudio.Stub.asInterface(service)
        try {
            phone.listen(listener, PhoneStateListener.LISTEN_CALL_STATE)
            show()
        } catch (_: Exception) {
            shutdown("Android не разрешил отслеживать состояние звонка.")
        }
    }

    override fun onServiceDisconnected(name: ComponentName) = shutdown("Потеряно соединение с Shizuku.")

    private fun record() {
        val source = remote ?: return
        if (!gate.active || capture != null || shuttingDown) return
        if (!Calls.allowed(this)) return shutdown("Проверьте разрешения и Shizuku.")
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
                                if (!Calls.allowed(this@CallService)) {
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
                        // Hang-up or explicit stop: finalize the WAV even when cancelled.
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
                message = result
                show()
            }
        }
        show()
        job.start()
    }

    private fun show() {
        if (shuttingDown) return
        val state = CallState(true, remote != null, gate.active, capture != null, message)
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
        else if (st.inCall) builder.addAction(0, "Записать", action(Calls.RECORD))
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
        runCatching { phone.listen(listener, PhoneStateListener.LISTEN_NONE) }
        Shizuku.removeBinderDeadListener(died)
        if (bound) runCatching { Shizuku.unbindUserService(args, this, true) }
        bound = false
        super.onDestroy()
    }
}
