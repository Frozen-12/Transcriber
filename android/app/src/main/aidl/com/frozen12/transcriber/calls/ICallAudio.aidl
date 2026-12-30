package com.frozen12.transcriber.calls;

interface ICallAudio {
    int open(boolean stereo) = 0;
    byte[] readPcm() = 1;
    void finish() = 2;
    // Reserved by Shizuku for UserService shutdown.
    void destroy() = 16777114;
}
