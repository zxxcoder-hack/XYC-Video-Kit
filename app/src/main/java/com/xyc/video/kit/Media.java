package com.xyc.video.kit;

import android.view.Surface;
import java.nio.ByteBuffer;

/** Native functions in libxycmedia.so. Load it with NativeLib first. */
class Media {
    static native long open(String path, boolean audio, int stream, long startUs);
    static native void close(long reader);
    static native int width(long reader);
    static native int height(long reader);
    static native long duration(long reader);
    static native String[] tracks(String path);
    static native void skip(long reader, boolean unused);
    static native long next(long reader);
    static native int audio(long reader, ByteBuffer out);
    static native boolean render(long reader, Surface surface);
    static native boolean copy(long reader, ByteBuffer y, ByteBuffer u, ByteBuffer v,
            int yRow, int uRow, int vRow, int yStep, int uStep, int vStep);
}
