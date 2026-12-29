package com.frozen12.transcriber

import android.app.Application
import com.frozen12.transcriber.recorder.RecorderController

class TranscriberApp : Application() {
    override fun onCreate() {
        super.onCreate()
        RecorderController.init(this)
    }
}
