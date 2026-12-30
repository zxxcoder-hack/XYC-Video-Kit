package com.xyc.video.kit;

import android.graphics.SurfaceTexture;
import android.media.MediaPlayer;
import android.view.Surface;
import android.view.TextureView;
import java.io.IOException;

/** Plays a file in a TextureView with the device's own decoders. */
public class VideoPlayer implements TextureView.SurfaceTextureListener {
    private final String path;
    private MediaPlayer player;
    private Surface surface;

    public VideoPlayer(TextureView view, String path) {
        this.path = path;
        view.setSurfaceTextureListener(this);
        if (view.isAvailable()) open(view.getSurfaceTexture());
    }

    private void open(SurfaceTexture texture) {
        release();
        surface = new Surface(texture);
        player = new MediaPlayer();
        try {
            player.setDataSource(path);
            player.setSurface(surface);
            player.setOnPreparedListener(new MediaPlayer.OnPreparedListener() {
                @Override public void onPrepared(MediaPlayer mp) { mp.start(); }
            });
            player.prepareAsync();
        } catch (IOException e) {
            android.util.Log.e("VideoPlayer", "Cannot open " + path, e);
            release();
        }
    }

    public void release() {
        if (player != null) player.release();
        if (surface != null) surface.release();
        player = null;
        surface = null;
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { open(t); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { release(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
}
