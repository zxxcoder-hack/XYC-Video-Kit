package com.xyc.video.kit;

import android.view.Surface;
import java.util.concurrent.atomic.AtomicBoolean;

/** Software video decoding (no audio). Use one instance per playback. */
public class SoftPlayer {
    static { System.loadLibrary("vk"); }

    private final AtomicBoolean stop = new AtomicBoolean();
    private Thread thread;

    public void start(final String path, final Surface surface) {
        thread = new Thread() {
            @Override public void run() {
                if (play(path, surface, stop) != 0) android.util.Log.e("SoftPlayer", "Playback failed");
            }
        };
        thread.start();
    }

    /** Call before releasing the Surface. */
    public void stop() {
        stop.set(true);
        if (thread == null) return;
        try { thread.join(); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
    }

    private static native int play(String path, Surface surface, AtomicBoolean stop);
}
