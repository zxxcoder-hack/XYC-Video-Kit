package com.xyc.video.kit;

import android.view.Surface;
import java.util.concurrent.atomic.AtomicBoolean;

/** Software video decoding (no audio). Use one instance per playback. */
public class SoftPlayer {
    public interface Callback {
        /** Runs on the playback thread when the file ends or fails, not after stop(). */
        void onEnd(boolean ok);
    }

    static { System.loadLibrary("xycmedia"); }

    private final AtomicBoolean stop = new AtomicBoolean();
    private Thread thread;

    public void start(final String path, final Surface surface, final Callback callback) {
        thread = new Thread() {
            @Override public void run() {
                boolean ok = play(path, surface, stop) == 0;
                if (!stop.get()) callback.onEnd(ok);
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
