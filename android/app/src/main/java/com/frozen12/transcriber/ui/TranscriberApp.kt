package com.frozen12.transcriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Badge
import androidx.compose.material3.BadgedBox
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Корень интерфейса: три раздела нижней навигации («Диктофон», «Файлы», «Настройки»)
 * плюс полноэкранные экраны результата и импорта записей.
 */
@Composable
fun TranscriberApp(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
    val rid = state.resultItemId
    val resultItem = if (rid != null) state.items.firstOrNull { it.id == rid } else null
    when {
        resultItem != null -> ResultScreen(vm, state, resultItem)
        state.importOpen -> ImportScreen(vm, state)
        else -> MainTabs(vm, state, onPickFiles)
    }
    if (rid != null && resultItem == null) {
        LaunchedEffect(rid) { vm.closeResult() }
    }
}

@Composable
private fun MainTabs(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit) {
    val recording = state.recorder.active || state.recorder.starting
    val pendingCount = state.items.count { it.status == ItemStatus.PENDING || it.status == ItemStatus.PROCESSING }
    // Системная кнопка «Назад» из «Файлов» и «Настроек» возвращает на «Диктофон», а не закрывает приложение.
    BackHandler(enabled = state.tab != MainTab.RECORDER) { vm.setTab(MainTab.RECORDER) }
    Box(
        Modifier
            .fillMaxSize()
            .background(Brush.verticalGradient(listOf(Palette.bgTop, Palette.bg, Palette.bg)))
    ) {
        Scaffold(
            containerColor = Color.Transparent,
            bottomBar = {
                NavigationBar(
                    containerColor = Palette.panel,
                    tonalElevation = 0.dp,
                ) {
                    NavigationBarItem(
                        selected = state.tab == MainTab.RECORDER,
                        onClick = { vm.setTab(MainTab.RECORDER) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (recording) Badge(containerColor = Palette.record)
                                }
                            ) {
                                Icon(AppIcons.Mic, contentDescription = null, modifier = Modifier.size(26.dp))
                            }
                        },
                        label = { Text(MainTab.RECORDER.title, fontSize = 13.sp) },
                        colors = navItemColors(),
                    )
                    NavigationBarItem(
                        selected = state.tab == MainTab.FILES,
                        onClick = { vm.setTab(MainTab.FILES) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (pendingCount > 0) {
                                        Badge(containerColor = Palette.accentStrong, contentColor = Color.White) {
                                            Text(pendingCount.toString(), fontSize = 12.sp, fontWeight = FontWeight.Bold)
                                        }
                                    }
                                }
                            ) {
                                Icon(AppIcons.Queue, contentDescription = null, modifier = Modifier.size(26.dp))
                            }
                        },
                        label = { Text(MainTab.FILES.title, fontSize = 13.sp) },
                        colors = navItemColors(),
                    )
                    NavigationBarItem(
                        selected = state.tab == MainTab.SETTINGS,
                        onClick = { vm.setTab(MainTab.SETTINGS) },
                        icon = { Icon(AppIcons.Tune, contentDescription = null, modifier = Modifier.size(26.dp)) },
                        label = { Text(MainTab.SETTINGS.title, fontSize = 13.sp) },
                        colors = navItemColors(),
                    )
                }
            },
        ) { inner ->
            val contentModifier = Modifier.fillMaxSize().padding(inner)
            when (state.tab) {
                MainTab.RECORDER -> RecorderScreen(vm, state, contentModifier)
                MainTab.FILES -> FilesScreen(vm, state, onPickFiles, contentModifier)
                MainTab.SETTINGS -> SettingsScreen(vm, state, contentModifier)
            }
        }
    }
}

@Composable
private fun navItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = Palette.accent2,
    selectedTextColor = Palette.accent2,
    indicatorColor = Palette.panel3,
    unselectedIconColor = Palette.muted,
    unselectedTextColor = Palette.muted,
)
