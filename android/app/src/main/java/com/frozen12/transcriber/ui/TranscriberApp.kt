package com.frozen12.transcriber.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.text.TextAutoSize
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

/**
 * Корень интерфейса: три раздела нижней навигации («Диктофон», «Файлы», «Настройки»)
 * плюс полноэкранные экраны результата и импорта записей.
 */
@Composable
fun TranscriberApp(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit, onPickWatchFolder: () -> Unit) {
    val resultItem = state.resultDocument()
    val resultId = state.resultItemId ?: state.resultProcessedId
    val screens = rememberSaveableStateHolder()
    when {
        resultItem != null -> ResultScreen(vm, state, resultItem)
        state.importOpen -> ImportScreen(vm, state)
        else -> screens.SaveableStateProvider("main") { MainTabs(vm, state, onPickFiles, onPickWatchFolder) }
    }
    if (resultId != null && resultItem == null) {
        LaunchedEffect(resultId) { vm.closeResult() }
    }
}

@Composable
private fun MainTabs(vm: AppViewModel, state: UiState, onPickFiles: () -> Unit, onPickWatchFolder: () -> Unit) {
    val recording = state.recorder.active || state.recorder.starting || state.calls.recording
    val pendingCount = state.items.count { it.status == ItemStatus.PENDING || it.status == ItemStatus.PROCESSING }
    val tabs = rememberSaveableStateHolder()
    var page by rememberSaveable { mutableStateOf<SettingsPage?>(null) }
    var fromFiles by rememberSaveable { mutableStateOf(false) }
    fun navigate(tab: MainTab) {
        page = null
        fromFiles = false
        vm.setTab(tab)
    }
    fun back() {
        when {
            state.tab == MainTab.SETTINGS && fromFiles -> navigate(MainTab.FILES)
            state.tab == MainTab.SETTINGS && page != null -> page = null
            else -> navigate(MainTab.RECORDER)
        }
    }
    fun openWatchFolders() {
        page = SettingsPage.WATCHED
        fromFiles = false
        vm.setTab(MainTab.SETTINGS)
    }
    BackHandler(enabled = state.tab != MainTab.RECORDER) { back() }
    Box(Modifier.fillMaxSize()) {
        Scaffold(
            containerColor = Palette.bg,
            bottomBar = {
                NavigationBar(
                    containerColor = Palette.nav,
                    tonalElevation = 0.dp,
                ) {
                    NavigationBarItem(
                        selected = state.tab == MainTab.RECORDER,
                        onClick = { navigate(MainTab.RECORDER) },
                        icon = {
                            BadgedBox(
                                badge = {
                                    if (recording) Badge(containerColor = Palette.record)
                                }
                            ) {
                                Icon(AppIcons.Microphone, contentDescription = if (recording) "Идёт запись" else null, modifier = Modifier.size(24.dp))
                            }
                        },
                        label = { TabLabel(MainTab.RECORDER) },
                        colors = navItemColors(),
                    )
                    NavigationBarItem(
                        selected = state.tab == MainTab.FILES,
                        onClick = { navigate(MainTab.FILES) },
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
                                Icon(AppIcons.Library, contentDescription = null, modifier = Modifier.size(24.dp))
                            }
                        },
                        label = { TabLabel(MainTab.FILES) },
                        colors = navItemColors(),
                    )
                    NavigationBarItem(
                        selected = state.tab == MainTab.SETTINGS,
                        onClick = { navigate(MainTab.SETTINGS) },
                        icon = { Icon(AppIcons.Controls, contentDescription = null, modifier = Modifier.size(24.dp)) },
                        label = { TabLabel(MainTab.SETTINGS) },
                        colors = navItemColors(),
                    )
                }
            },
        ) { inner ->
            Box(Modifier.fillMaxSize().padding(inner).consumeWindowInsets(inner).imePadding(), contentAlignment = Alignment.TopCenter) {
                val contentModifier = Modifier.widthIn(max = 680.dp).fillMaxSize()
                tabs.SaveableStateProvider(state.tab.name) {
                    when (state.tab) {
                        MainTab.RECORDER -> RecorderScreen(vm, state, contentModifier, ::openWatchFolders)
                        MainTab.FILES -> FilesScreen(vm, state, onPickFiles, contentModifier) {
                            page = SettingsPage.AI
                            fromFiles = true
                            vm.setTab(MainTab.SETTINGS)
                        }
                        MainTab.SETTINGS -> SettingsScreen(vm, state, page, { page = it }, ::back, contentModifier, onPickWatchFolder)
                    }
                }
            }
        }
    }
}

@Composable
private fun TabLabel(tab: MainTab) {
    Text(tab.title, Modifier.padding(horizontal = 4.dp), maxLines = 1, autoSize = TextAutoSize.StepBased(8.sp, 13.sp))
}

@Composable
private fun navItemColors() = NavigationBarItemDefaults.colors(
    selectedIconColor = Palette.accent2,
    selectedTextColor = Palette.accent2,
    indicatorColor = Palette.panel3,
    unselectedIconColor = Palette.muted,
    unselectedTextColor = Palette.muted,
)
