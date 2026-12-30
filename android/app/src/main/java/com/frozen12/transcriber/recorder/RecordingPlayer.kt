package com.frozen12.transcriber.recorder

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Проигрывание записей диктофона (WAV) и документов из выбранных папок через MediaPlayer. */
class RecordingPlayer(private val scope: CoroutineScope, private val context: Context) {
    data class PlayerState(
        /** Ключ источника: абсолютный путь для файла или URI для документа. */
        val path: String? = null,
        val playing: Boolean = false,
        val positionMs: Int = 0,
        val durationMs: Int = 0,
    )

    private val _state = MutableStateFlow(PlayerState())
    val state: StateFlow<PlayerState> = _state
    private var player: MediaPlayer? = null
    private var ticker: Job? = null

    /** Включить/поставить на паузу запись; другой файл переключает проигрывание. */
    fun toggle(file: File): Boolean {
        val p = file.absolutePath
        if (_state.value.path != p && !file.isFile) return false
        return toggleSource(p) { mp -> mp.setDataSource(p) }
    }

    /** Проигрывание содержимого content:// из выбранной SAF-папки. */
    fun toggle(uri: Uri): Boolean = toggleSource(uri.toString()) { mp -> mp.setDataSource(context, uri) }

    private fun toggleSource(key: String, configure: (MediaPlayer) -> Unit): Boolean {
        val cur = player
        if (cur != null && _state.value.path == key) {
            try {
                if (cur.isPlaying) {
                    cur.pause()
                    _state.update { it.copy(playing = false, positionMs = cur.currentPosition) }
                } else {
                    cur.start()
                    _state.update { it.copy(playing = true) }
                    startTicker()
                }
                return true
            } catch (_: Exception) {
                stop()
                return false
            }
        }
        stop()
        try {
            val mp = MediaPlayer()
            configure(mp)
            mp.prepare()
            mp.setOnCompletionListener {
                _state.update { st -> st.copy(playing = false, positionMs = st.durationMs) }
            }
            mp.setOnErrorListener { _, _, _ ->
                stop()
                true
            }
            mp.start()
            player = mp
            _state.value = PlayerState(
                path = key, playing = true, positionMs = 0, durationMs = mp.duration.coerceAtLeast(0),
            )
            startTicker()
            return true
        } catch (_: Exception) {
            stop()
            return false
        }
    }

    private fun startTicker() {
        ticker?.cancel()
        ticker = scope.launch {
            while (isActive) {
                val mp = player ?: break
                if (runCatching { mp.isPlaying }.getOrDefault(false)) {
                    val pos = runCatching { mp.currentPosition }.getOrDefault(0)
                    _state.update { it.copy(positionMs = pos) }
                }
                delay(200)
            }
        }
    }

    fun stop() {
        ticker?.cancel()
        ticker = null
        val mp = player
        player = null
        if (mp != null) {
            runCatching { if (mp.isPlaying) mp.stop() }
            runCatching { mp.release() }
        }
        _state.value = PlayerState()
    }

    fun release() = stop()
}
