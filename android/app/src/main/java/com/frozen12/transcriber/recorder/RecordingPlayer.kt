package com.frozen12.transcriber.recorder

import android.media.MediaPlayer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.io.File

/** Проигрывание записей диктофона (WAV) через MediaPlayer: play/pause, прогресс. */
class RecordingPlayer(private val scope: CoroutineScope) {
    data class PlayerState(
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
    fun toggle(file: File) {
        val cur = player
        val p = file.absolutePath
        if (cur != null && _state.value.path == p) {
            try {
                if (cur.isPlaying) {
                    cur.pause()
                    _state.update { it.copy(playing = false, positionMs = cur.currentPosition) }
                } else {
                    cur.start()
                    _state.update { it.copy(playing = true) }
                    startTicker()
                }
            } catch (_: Exception) {
                stop()
            }
            return
        }
        stop()
        if (!file.isFile) return
        try {
            val mp = MediaPlayer()
            mp.setDataSource(p)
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
                path = p, playing = true, positionMs = 0, durationMs = mp.duration.coerceAtLeast(0),
            )
            startTicker()
        } catch (_: Exception) {
            stop()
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
