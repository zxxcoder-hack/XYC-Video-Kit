package com.xyc.video.kit;

import android.media.*;
import android.os.Build;
import android.view.Surface;
import java.nio.ByteBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/**
 * Software player with audio. Call every method from one thread (the UI thread).
 * Callbacks arrive on a playback thread.
 */
public class SoftPlayer {
    public interface Callback {
        void onFirstFrame();
        void onEnd(boolean ok);
        void onAudioError();
    }

    private final String path;
    private final Surface surface;
    private final Callback callback;
    private final String[] tracks;
    private final long durationUs;
    private Session session;
    private int audioStream = -1;
    private float speed = 1f, volume = 1f;

    public SoftPlayer(String path, Surface surface, Callback callback) {
        this.path = path;
        this.surface = surface;
        this.callback = callback;
        tracks = Media.tracks(path);
        long r = Media.open(path, false, -1, 0);
        durationUs = r == 0 ? 0 : Media.duration(r);
        if (r != 0) Media.close(r);
    }

    public void start() { restart(0, false); }
    public void pause() { if (session != null) session.setPaused(true); }

    public void resume() {
        if (session == null) return;
        if (session.ended) restart(0, false);
        else session.setPaused(false);
    }

    /** Current playing position in milliseconds. */
    public int getCurrentDuration() { return getPosition(); }

    public boolean isPlaying() { return session != null && !session.paused && !session.ended; }
    /** Total length in milliseconds. */
    public int getDuration() { return (int) (durationUs / 1000); }
    public int getPosition() { return session == null ? 0 : (int) (session.position() / 1000); }

    public void seekTo(int ms) {
        if (session == null) return;
        long us = Math.max(0, ms * 1000L);
        if (durationUs > 0) us = Math.min(us, Math.max(0, durationUs - 500000));
        restart(us, session.paused);
    }

    public void forword(int ms) { seekTo(getPosition() + ms); }
    public void backword(int ms) { seekTo(getPosition() - ms); }

    /** Names of the audio tracks, for a chooser. */
    public String[] getAudioTracks() {
        String[] names = new String[tracks.length];
        for (int i = 0; i < names.length; i++)
            names[i] = (i + 1) + ". " + tracks[i].substring(tracks[i].indexOf('|') + 1);
        return names;
    }

    public void setAudioTrack(int number) {
        audioStream = Integer.parseInt(tracks[number].substring(0, tracks[number].indexOf('|')));
        if (session != null) restart(session.position(), session.paused);
    }

    public void setVolume(float value) {
        volume = Math.max(0f, Math.min(1f, value));
        if (session != null) session.settings();
    }

    /** Any value from 0.5 to 2, e.g. 1.6f. Needs Android 6 or later. */
    public void setSpeed(float value) {
        if (Build.VERSION.SDK_INT < 23) return;
        long at = session == null ? 0 : session.position();
        speed = Math.max(0.5f, Math.min(2f, value));
        if (session != null) restart(at, session.paused);
    }

    public void release() {
        if (session != null) session.stop();
        session = null;
    }

    private void restart(long us, boolean paused) {
        release();
        session = new Session(us, paused);
        session.video.start();
        session.audio.start();
    }

    private class Session {
        volatile boolean stopped, paused, ended;
        private long anchorUs, anchorNanos = System.nanoTime();
        private AudioTrack track;
        private final long start;
        private final CountDownLatch firstFrame = new CountDownLatch(1);
        final Thread video = new Thread() { @Override public void run() { playVideo(); } };
        final Thread audio = new Thread() { @Override public void run() { playAudio(); } };

        Session(long start, boolean paused) {
            this.start = anchorUs = start;
            this.paused = paused;
        }

        /* The clock: audio corrects it, video follows it. */
        synchronized long position() {
            long us = anchorUs;
            if (!paused && !ended && firstFrame.getCount() == 0)
                us += (long) ((System.nanoTime() - anchorNanos) / 1000 * speed);
            return durationUs > 0 ? Math.min(us, durationUs) : us;
        }

        synchronized void sync(long us) {
            if (paused) return;
            anchorUs = us;
            anchorNanos = System.nanoTime();
        }

        synchronized void setPaused(boolean value) {
            if (value == paused) return;
            anchorUs = position();
            anchorNanos = System.nanoTime();
            paused = value;
            if (track != null) {
                if (value) track.pause();
                else track.play();
            }
        }

        synchronized void settings() {
            if (track == null) return;
            track.setStereoVolume(volume, volume);
        }

        void stop() {
            stopped = true;
            join(video);
            join(audio);
        }

        private void join(Thread t) {
            boolean interrupted = false;
            while (t.isAlive()) {
                try { t.join(); } catch (InterruptedException e) { interrupted = true; }
            }
            if (interrupted) Thread.currentThread().interrupt();
        }

        private void pauseBriefly() {
            try { Thread.sleep(5); } catch (InterruptedException e) { stopped = true; }
        }

        private void playVideo() {
            long reader = Media.open(path, false, -1, start);
            boolean shown = false, ok = reader != 0;
            int dropped = 0;
            try {
                while (ok && !stopped) {
                    long t = Media.next(reader);
                    // Decode less while catching up to the seek target
                    Media.skip(reader, !shown && t < start - 1000000);
                    if (t < 0) { ok = shown; break; }
                    if (t < start) continue;
                    if (shown) {
                        while (!stopped && (paused || position() < t)) pauseBriefly();
                        if (stopped) break;
                        if (position() - t > 100000 && ++dropped < 10) continue;
                    }
                    dropped = 0;
                    if (!Media.render(reader, surface)) { ok = false; break; }
                    if (!shown) {
                        shown = true;
                        synchronized (this) { anchorNanos = System.nanoTime(); }
                        firstFrame.countDown();
                        callback.onFirstFrame();
                    }
                }
            } finally {
                if (reader != 0) Media.close(reader);
            }
            if (!stopped) {
                while (audio.isAlive() && !stopped) pauseBriefly();
                if (stopped) return;
                synchronized (this) {
                    anchorUs = ok && durationUs > 0 ? durationUs : position();
                    ended = true;
                }
                callback.onEnd(ok);
            }
        }

        private void playAudio() {
            if (tracks.length == 0) return;
            long reader = Media.open(path, true, audioStream, start);
            AudioTrack out = null;
            try {
                if (reader == 0) throw new IllegalStateException("Unsupported audio");
                int size = Math.max(19200, AudioTrack.getMinBufferSize(48000,
                        AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT) * 2);
                out = new AudioTrack(AudioManager.STREAM_MUSIC, 48000,
                        AudioFormat.CHANNEL_OUT_STEREO, AudioFormat.ENCODING_PCM_16BIT,
                        size, AudioTrack.MODE_STREAM);
                if (Build.VERSION.SDK_INT >= 23)
                    out.setPlaybackParams(new PlaybackParams().setSpeed(speed).setPitch(1f));
                while (!stopped && !firstFrame.await(10, TimeUnit.MILLISECONDS)) {
                    if (!video.isAlive()) return;
                }
                synchronized (this) {
                    track = out;
                    settings();
                    if (!paused) out.play();
                }
                ByteBuffer pcm = ByteBuffer.allocateDirect(1 << 20);
                long base = -1, t;
                while (!stopped && (t = Media.next(reader)) >= 0) {
                    if (t < start) continue;
                    int n = Media.audio(reader, pcm);
                    if (n < 0) throw new IllegalStateException("Cannot convert audio");
                    if (base < 0) base = t;
                    pcm.clear();
                    pcm.limit(n);
                    while (!stopped && pcm.hasRemaining()) {
                        int written = out.write(pcm, pcm.remaining(), AudioTrack.WRITE_NON_BLOCKING);
                        if (written < 0) throw new IllegalStateException("Audio output failed");
                        int head = out.getPlaybackHeadPosition();
                        if (head > 0) sync(base + head * 1000000L / 48000);
                        if (written == 0) pauseBriefly();
                    }
                }
                if (!stopped) out.stop(); // lets the buffered end play out
            } catch (InterruptedException e) {
                stopped = true;
            } catch (RuntimeException e) {
                android.util.Log.e("SoftPlayer", "Audio failed", e);
                if (!stopped) callback.onAudioError();
            } finally {
                synchronized (this) { track = null; }
                if (out != null) out.release();
                if (reader != 0) Media.close(reader);
            }
        }
    }
}
