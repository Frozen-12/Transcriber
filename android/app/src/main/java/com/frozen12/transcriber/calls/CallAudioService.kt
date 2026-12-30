package com.frozen12.transcriber.calls

import android.annotation.SuppressLint
import android.content.AttributionSource
import android.content.Context
import android.content.ContextWrapper
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder.AudioSource
import android.os.Binder
import android.os.Build
import android.os.Process
import androidx.annotation.RequiresApi
import kotlin.system.exitProcess

/**
 * Shizuku v13 UserService. No filesystem, network or general-purpose commands.
 * The application pulls PCM while a cellular call is active. No microphone fallback.
 */
class CallAudioService(context: Context) : ICallAudio.Stub() {
    private val owner = context.applicationInfo.uid
    // The constructor context loads our code, but the Shizuku process runs as shell.
    // Use the actual process package for Android's audio attribution checks.
    private val audioContext by lazy {
        val uid = Process.myUid()
        val packages = context.packageManager.getPackagesForUid(uid).orEmpty()
        val pkg = packages.find { it == "com.android.shell" } ?: packages.single()
        // createPackageContext retains the loader's opPackageName on Android 15.
        object : ContextWrapper(context) {
            override fun getOpPackageName() = pkg
            override fun getPackageName() = pkg
            @RequiresApi(31)
            override fun getAttributionSource(): AttributionSource =
                AttributionSource.Builder(uid).setPackageName(pkg).build()
        }
    }
    private var first: AudioRecord? = null
    private var second: AudioRecord? = null
    private val left = ByteArray(3200)
    private val right = ByteArray(3200)
    private var leftSize = 0
    private var rightSize = 0

    private fun checkOwner() {
        if (Binder.getCallingUid() != owner) throw SecurityException("Чужой процесс")
    }

    @SuppressLint("MissingPermission")
    private fun start(source: Int): AudioRecord {
        val format = AudioFormat.Builder().setSampleRate(16000)
            .setEncoding(AudioFormat.ENCODING_PCM_16BIT).setChannelMask(AudioFormat.CHANNEL_IN_MONO).build()
        val record = AudioRecord.Builder().setAudioSource(source).setAudioFormat(format)
            .apply { if (Build.VERSION.SDK_INT >= 31) setContext(audioContext) }
            .setBufferSizeInBytes(maxOf(16000, AudioRecord.getMinBufferSize(16000, format.channelMask, format.encoding)))
            .build()
        try {
            record.startRecording()
            check(record.recordingState == AudioRecord.RECORDSTATE_RECORDING)
            return record
        } catch (e: Exception) {
            record.release()
            throw e
        }
    }

    @Synchronized
    override fun open(stereo: Boolean): Int {
        checkOwner()
        val token = Binder.clearCallingIdentity()
        try {
            release()
            if (stereo) {
                try {
                    first = start(AudioSource.VOICE_UPLINK)
                    second = start(AudioSource.VOICE_DOWNLINK)
                    return 2
                } catch (_: Exception) {
                    release()
                }
            }
            first = start(AudioSource.VOICE_CALL)
            return 1
        } finally {
            Binder.restoreCallingIdentity(token)
        }
    }

    private fun AudioRecord.fill(buffer: ByteArray, offset: Int): Int {
        if (offset == buffer.size) return offset
        val size = read(buffer, offset, buffer.size - offset, AudioRecord.READ_NON_BLOCKING)
        check(size >= 0) { "AudioRecord: $size" }
        return offset + size
    }

    @Synchronized
    override fun readPcm(): ByteArray {
        checkOwner()
        leftSize = checkNotNull(first).fill(left, leftSize)
        val other = second
        if (other == null) return left.copyOf(leftSize).also { leftSize = 0 }
        rightSize = other.fill(right, rightSize)
        val size = minOf(leftSize, rightSize)
        val pcm = ByteArray(size * 2)
        for (i in 0 until size step 2) {
            pcm[i * 2] = left[i]
            pcm[i * 2 + 1] = left[i + 1]
            pcm[i * 2 + 2] = right[i]
            pcm[i * 2 + 3] = right[i + 1]
        }
        left.copyInto(left, 0, size, leftSize)
        right.copyInto(right, 0, size, rightSize)
        leftSize -= size
        rightSize -= size
        return pcm
    }

    @Synchronized
    override fun finish() {
        checkOwner()
        release()
    }

    private fun release() {
        first?.release()
        second?.release()
        first = null
        second = null
        leftSize = 0
        rightSize = 0
    }

    override fun destroy() = exitProcess(0)
}
