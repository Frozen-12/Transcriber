package com.frozen12.transcriber.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.edit
import androidx.core.net.toUri
import com.frozen12.transcriber.calls.CallMode
import com.frozen12.transcriber.calls.Calls
import rikka.shizuku.Shizuku

@Composable
internal fun CallSettings(state: UiState) {
    val ctx = LocalContext.current
    val prefs = remember { Calls.prefs(ctx) }
    val calls = state.calls
    var mode by remember { mutableStateOf(Calls.mode(ctx)) }
    var stereo by remember { mutableStateOf(prefs.getBoolean("stereo", false)) }
    var auto by remember { mutableStateOf(prefs.getBoolean("auto", false)) }
    var ai by remember { mutableStateOf(prefs.getBoolean("ai", false)) }
    var available by remember { mutableStateOf(Calls.available()) }
    var authorized by remember { mutableStateOf(Calls.authorized()) }
    var confirm by remember { mutableStateOf(false) }
    var problem by remember { mutableStateOf("") }
    fun checkConnection() {
        available = Calls.available()
        authorized = Calls.authorized()
        problem = ""
    }
    DisposableEffect(Unit) {
        val received = Shizuku.OnBinderReceivedListener { checkConnection() }
        val dead = Shizuku.OnBinderDeadListener { checkConnection() }
        val permission = Shizuku.OnRequestPermissionResultListener { code, result ->
            if (code == 101) {
                checkConnection()
                if (result != PackageManager.PERMISSION_GRANTED) problem = "Разрешите доступ в Shizuku → Авторизованные приложения."
            }
        }
        Shizuku.addBinderReceivedListenerSticky(received)
        Shizuku.addBinderDeadListener(dead)
        Shizuku.addRequestPermissionResultListener(permission)
        onDispose {
            Shizuku.removeBinderReceivedListener(received)
            Shizuku.removeBinderDeadListener(dead)
            Shizuku.removeRequestPermissionResultListener(permission)
        }
    }
    fun enable() {
        checkConnection()
        if (Calls.allowed(ctx)) Calls.send(ctx, Calls.ENABLE)
        else problem = "Разрешите доступ к телефону и микрофону, включите уведомления приложения."
    }
    val permissions = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { enable() }

    SectionCard {
        Text(calls.title, style = MaterialTheme.typography.titleMedium, color = if (calls.recording) Palette.red else Palette.fg)
        StatusLine(when {
            !available -> "Запустите Shizuku 13 или новее в режиме ADB и проверьте подключение."
            !authorized -> "Shizuku запущен. Предоставьте диктофону доступ."
            else -> "Shizuku подключён · ${mode.label}"
        })
        StatusLine(calls.message)
        StatusLine(problem)
        Spacer(Modifier.height(10.dp))
        when {
            calls.enabled -> {
                if (calls.inCall || calls.recording) {
                    CallAction(calls.recording)
                    Spacer(Modifier.height(8.dp))
                }
                SecondaryButton("Выключить режим", { Calls.send(ctx, Calls.DISABLE) }, Modifier.fillMaxWidth())
            }
            !available -> SecondaryButton("Проверить подключение", { checkConnection()
                if (!available) problem = "Нет связи с Shizuku."
            }, Modifier.fillMaxWidth(), icon = AppIcons.Refresh)
            !authorized -> PrimaryButton("Разрешить в Shizuku", {
                runCatching { Shizuku.requestPermission(101) }.onFailure { checkConnection() }
            }, Modifier.fillMaxWidth())
            else -> PrimaryButton(
                if (calls.message.isNotBlank()) "Повторить подключение" else "Включить режим",
                { confirm = true }, Modifier.fillMaxWidth(), icon = AppIcons.Phone,
            )
        }
        if (problem.isNotEmpty() && authorized) LinkButton("Настройки Android") {
            ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, "package:${ctx.packageName}".toUri()))
        }
    }
    SectionLabel("Когда записывать")
    SectionCard {
        CallMode.entries.chunked(2).forEach { pair ->
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                pair.forEach { choice ->
                    ChipButton(choice.label, mode == choice, Modifier.weight(1f), enabled = !calls.enabled) {
                        mode = choice
                        prefs.edit { putString("mode", choice.name) }
                    }
                }
            }
            Spacer(Modifier.height(8.dp))
        }
        StatusLine(when {
            calls.enabled -> "Чтобы сменить режим, сначала выключите его."
            mode == CallMode.MANUAL -> "Во время разговора нажмите «Записать» в уведомлении или на главной странице."
            else -> "Запись начнётся автоматически. При исходящем звонке в неё могут попасть гудки."
        })
        SwitchRow(AppIcons.Levels, "Раздельные каналы", "Для подписей «Я» и «Собеседник» включите «Разделить по участникам» в «Файлах»", stereo, enabled = !calls.enabled) {
            stereo = it
            prefs.edit { putBoolean("stereo", it) }
        }
    }
    SectionLabel("После звонка")
    SectionCard {
        SwitchRow(AppIcons.Document, "Авторасшифровка", "На устройстве · текст в «Загрузках»", auto) {
            auto = it
            prefs.edit { putBoolean("auto", it) }
        }
        SwitchRow(AppIcons.Sparkles, "ИИ-саммари звонков",
            if (state.aiEnabled) "Отправлять текст в ИИ-сервис при автоматической и ручной обработке"
            else "Сначала включите ИИ в настройках",
            ai, enabled = state.aiEnabled || ai, tint = Palette.yellow) {
            ai = it
            prefs.edit { putBoolean("ai", it) }
        }
    }
    Text("Экспериментальная функция для сотовых звонков. Проверьте оба голоса на коротком разговоре. " +
        "Записи хранятся в «Моих записях». После перезагрузки телефона снова запустите Shizuku и включите режим.",
        color = Palette.muted, style = MaterialTheme.typography.bodySmall)
    if (confirm) AlertDialog(
        onDismissRequest = { confirm = false },
        title = { Text("Включить запись звонков?") },
        text = { Text("Режим: ${mode.label}. " +
            (if (mode != CallMode.MANUAL) "Подходящие звонки будут записываться автоматически. " else "") +
            "Предупредите собеседника и получите согласие. Приложение не оповещает его за вас. " +
            "Для управления записью в фоне будет видно уведомление.") },
        confirmButton = { TextButton({
            confirm = false
            val needed = buildList {
                add(Manifest.permission.READ_PHONE_STATE)
                add(Manifest.permission.RECORD_AUDIO)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.filter { ctx.checkSelfPermission(it) != PackageManager.PERMISSION_GRANTED }
            if (needed.isEmpty()) enable() else permissions.launch(needed.toTypedArray())
        }) { Text("Включить") } },
        dismissButton = { TextButton({ confirm = false }) { Text("Отмена") } },
    )
}

@Composable
internal fun CallAction(recording: Boolean) {
    val ctx = LocalContext.current
    PrimaryButton(if (recording) "Остановить запись звонка" else "Записать звонок",
        { Calls.send(ctx, if (recording) Calls.STOP else Calls.RECORD) }, Modifier.fillMaxWidth(),
        icon = if (recording) AppIcons.Stop else AppIcons.Phone)
}
