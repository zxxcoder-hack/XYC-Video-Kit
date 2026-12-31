package com.xyc.video.kit;

import android.app.Activity;
import android.content.Intent;
import android.graphics.Color;
import android.graphics.Matrix;
import android.graphics.SurfaceTexture;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.os.Bundle;
import android.text.InputType;
import android.view.*;
import android.widget.*;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.os.Handler;
import java.io.*;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private TextureView view;
    private ProgressBar spinner;
    private TextView status;
    private EditText from, to;
    private Button open, play, stopButton, split, download, back, forward, audio, speed;
    private EditText seconds;
    private TextView time;
    private SeekBar seek;
    private boolean dragging;
    private final Handler handler = new Handler();
    private final Runnable tick = new Runnable() {
        @Override public void run() {
            if (player != null) {
                if (!dragging) seek.setProgress(player.getCurrentDuration());
                time.setText(clock(player.getCurrentDuration()) + " / " + clock(player.getDuration()));
                play.setText(player.isPlaying() ? "Pause" : "Play");
            }
            handler.postDelayed(this, 250);
        }
    };
    private SoftPlayer player;
    private Surface surface;
    private File input;
    private android.os.ParcelFileDescriptor source;
    private boolean busy;
    private int videoW, videoH, rotation;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        ScrollView scroll = new ScrollView(this);
        scroll.setFitsSystemWindows(true);
        scroll.setBackgroundColor(0xFF101218);
        LinearLayout root = column();
        root.setPadding(dp(16), dp(16), dp(16), dp(16));
        scroll.addView(root);

        TextView title = text("XYC Video Kit", 22, Color.WHITE);
        title.setPadding(0, 0, 0, dp(12));
        root.addView(title);

        FrameLayout stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        stage.addView(view, new FrameLayout.LayoutParams(-1, -1));
        spinner = new ProgressBar(this);
        spinner.setVisibility(View.GONE);
        stage.addView(spinner, new FrameLayout.LayoutParams(-2, -2, Gravity.CENTER));
        root.addView(stage, new LinearLayout.LayoutParams(-1, dp(220)));

        status = text("Open a video to begin", 14, 0xFFB0B6C3);
        status.setPadding(0, dp(10), 0, dp(4));
        root.addView(status);

        download = button(root, "Download library (" + NativeLib.abi() + ")");
        open = button(root, "Open video");
        seek = new SeekBar(this);
        root.addView(seek);
        time = text("0:00 / 0:00", 13, 0xFFB0B6C3);
        root.addView(time);
        LinearLayout controls = row(root);
        back = button(controls, "Backward");
        play = button(controls, "Play");
        forward = button(controls, "Forward");
        LinearLayout more = row(root);
        stopButton = button(more, "Stop");
        audio = button(more, "Audio");
        speed = button(more, "1x");
        seconds = field(root, "Seconds to skip");
        seconds.setInputType(InputType.TYPE_CLASS_NUMBER);
        seconds.setText("10");
        seek.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar s, int value, boolean fromUser) { }
            @Override public void onStartTrackingTouch(SeekBar s) { dragging = true; }
            @Override public void onStopTrackingTouch(SeekBar s) {
                dragging = false;
                if (player != null) player.seekTo(s.getProgress());
            }
        });
        back.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (player != null) player.backword(skip() * 1000); }
        });
        forward.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { if (player != null) player.forword(skip() * 1000); }
        });
        audio.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { chooseAudio(); }
        });
        speed.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (player == null || android.os.Build.VERSION.SDK_INT < 23) return;
                String next = speed.getText().equals("1x") ? "1.5x"
                        : speed.getText().equals("1.5x") ? "2x"
                        : speed.getText().equals("2x") ? "0.5x" : "1x";
                speed.setText(next);
                player.setSpeed(Float.parseFloat(next.replace("x", "")));
            }
        });
        TextView heading = text("Split (with audio)", 16, Color.WHITE);
        heading.setPadding(0, dp(20), 0, dp(4));
        root.addView(heading);
        LinearLayout times = row(root);
        from = field(times, "Start m:ss");
        to = field(times, "End m:ss");
        split = button(root, "Split");
        setContentView(scroll);

        open.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                startActivityForResult(i, 1);
            }
        });
        play.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (player == null) play();
                else if (player.isPlaying()) player.pause();
                else player.resume();
            }
        });
        stopButton.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { stop(); status.setText("Stopped"); }
        });
        split.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { split(); }
        });
        download.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { download(); }
        });
        try {
            NativeLib.loadSaved(this, BuildConfig.VERSION_NAME);
        } catch (LinkageError e) {
            status.setText("Saved library failed to load. Download it again.");
        }
        update();
    }

    private void download() {
        if (busy) return;
        busy = true;
        loading(true);
        status.setText("Downloading...");
        update();
        new Thread() {
            @Override public void run() {
                try {
                    NativeLib.download(getApplicationContext(), BuildConfig.RELEASE_URL,
                            BuildConfig.VERSION_NAME, new NativeLib.Progress() {
                        @Override public void update(final int percent) {
                            runOnUiThread(new Runnable() {
                                @Override public void run() {
                                    status.setText("Downloading " + percent + "%");
                                }
                            });
                        }
                    });
                    done("Library ready", null);
                } catch (Throwable e) {
                    done("Download failed: " + e.getMessage(), null);
                }
            }
        }.start();
    }

    private int dp(int v) { return (int) (v * getResources().getDisplayMetrics().density); }

    private LinearLayout column() {
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        return l;
    }

    private LinearLayout row(LinearLayout parent) {
        LinearLayout l = new LinearLayout(this);
        parent.addView(l);
        return l;
    }

    private TextView text(String value, int size, int color) {
        TextView t = new TextView(this);
        t.setText(value);
        t.setTextSize(size);
        t.setTextColor(color);
        return t;
    }

    private LinearLayout.LayoutParams cell(LinearLayout parent) {
        boolean horizontal = parent.getOrientation() == LinearLayout.HORIZONTAL;
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(
                horizontal ? 0 : -1, dp(48), horizontal ? 1 : 0);
        p.setMargins(dp(3), dp(6), dp(3), 0);
        return p;
    }

    private Button button(LinearLayout parent, String label) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(0xFF4F6BED);
        bg.setCornerRadius(dp(12));
        b.setBackground(bg);
        parent.addView(b, cell(parent));
        return b;
    }

    private EditText field(LinearLayout parent, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF777E8C);
        e.setInputType(InputType.TYPE_CLASS_DATETIME | InputType.TYPE_DATETIME_VARIATION_TIME);
        parent.addView(e, cell(parent));
        return e;
    }

    private void update() {
        enable(open, !busy);
        enable(play, !busy && input != null && NativeLib.isLoaded());
        enable(stopButton, player != null);
        for (View v : new View[] {back, forward, audio, speed, seek}) enable(v, player != null);
        enable(split, !busy && input != null && NativeLib.isLoaded());
        enable(download, !busy && !NativeLib.isLoaded());
    }

    private void enable(View v, boolean on) {
        v.setEnabled(on);
        v.setAlpha(on ? 1f : 0.4f);
    }

    private void loading(boolean on) { spinner.setVisibility(on ? View.VISIBLE : View.GONE); }

    @Override protected void onActivityResult(int request, int result, final Intent data) {
        if (result != RESULT_OK || data == null || busy) return;
        stop();
        input = null;
        busy = true;
        loading(true);
        status.setText("Loading video...");
        update();
        new Thread() {
            @Override public void run() {
                File file = direct(data.getData());
                if (file == null) {
                    // Cloud and other non-seekable files still need a local copy
                    file = new File(getCacheDir(), "input.video");
                    try (InputStream in = getContentResolver().openInputStream(data.getData());
                         OutputStream out = new FileOutputStream(file)) {
                        byte[] buf = new byte[1 << 20];
                        int n;
                        while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    } catch (Exception e) {
                        done("Open failed: " + e.getMessage(), null);
                        return;
                    }
                }
                readSize(file);
                done("Ready", file);
            }
        }.start();
    }

    /* Reads the picked file in place, without copying it. */
    private File direct(android.net.Uri uri) {
        closeSource();
        try {
            source = getContentResolver().openFileDescriptor(uri, "r");
            File file = new File("/proc/self/fd/" + source.getFd());
            new FileInputStream(file).close();
            return file;
        } catch (Exception e) {
            closeSource();
            return null;
        }
    }

    private void closeSource() {
        try { if (source != null) source.close(); } catch (IOException ignored) { }
        source = null;
    }

    private void readSize(File file) {
        MediaMetadataRetriever r = new MediaMetadataRetriever();
        videoW = videoH = rotation = 0;
        try {
            r.setDataSource(file.getPath());
            videoW = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_WIDTH));
            videoH = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_HEIGHT));
            rotation = Integer.parseInt(r.extractMetadata(MediaMetadataRetriever.METADATA_KEY_VIDEO_ROTATION));
        } catch (RuntimeException e) {
            android.util.Log.w("XYC", "No size information", e);
        } finally {
            try { r.release(); } catch (Exception ignored) { }
        }
    }

    /** Keeps the picture's shape and rotation inside the TextureView. */
    private void fit() {
        float w = view.getWidth(), h = view.getHeight();
        if (w == 0 || h == 0 || videoW == 0 || videoH == 0) return;
        boolean side = rotation % 180 != 0;
        float scale = Math.min(w / (side ? videoH : videoW), h / (side ? videoW : videoH));
        Matrix m = new Matrix();
        m.postScale(videoW / w, videoH / h);
        m.postTranslate(-videoW / 2f, -videoH / 2f);
        m.postRotate(rotation);
        m.postScale(scale, scale);
        m.postTranslate(w / 2, h / 2);
        view.setTransform(m);
    }

    private void done(final String message, final File file) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                busy = false;
                if (file != null) input = file;
                loading(false);
                status.setText(message);
                fit();
                update();
            }
        });
    }

    private void play() {
        stop();
        if (input == null || busy || !view.isAvailable() || !NativeLib.isLoaded()) return;
        loading(true);
        status.setText("Loading...");
        fit();
        surface = new Surface(view.getSurfaceTexture());
        view.setKeepScreenOn(true);
        player = new SoftPlayer(input.getPath(), surface, new SoftPlayer.Callback() {
            @Override public void onFirstFrame() { show("Playing", null); }
            @Override public void onEnd(boolean ok) { show(ok ? "Finished" : "Cannot play this video", null); }
            @Override public void onAudioError() { show(null, "Cannot play this audio track"); }
        });
        seek.setMax(player.getDuration());
        speed.setText("1x");
        player.start();
        update();
    }

    /* Ignores messages that arrive after that player was stopped. */
    private void show(final String message, final String warning) {
        final SoftPlayer from = player;
        runOnUiThread(new Runnable() {
            @Override public void run() {
                if (from == null || player != from) return;
                loading(false);
                if (message != null) status.setText(message);
                if (warning != null) Toast.makeText(MainActivity.this, warning, Toast.LENGTH_LONG).show();
            }
        });
    }

    private void stop() {
        if (player != null) player.release();
        if (surface != null) surface.release();
        player = null;
        surface = null;
        view.setKeepScreenOn(false);
        play.setText("Play");
        seek.setProgress(0);
        if (!busy) loading(false);
        update();
    }

    private int skip() {
        try { return Math.min(36000, Integer.parseInt(seconds.getText().toString())); }
        catch (NumberFormatException e) { return 0; }
    }

    private static String clock(int ms) {
        return String.format("%d:%02d", ms / 60000, ms / 1000 % 60);
    }

    private void chooseAudio() {
        if (player == null) return;
        String[] names = player.getAudioTracks();
        if (names.length == 0) { status.setText("No audio tracks"); return; }
        new AlertDialog.Builder(this).setTitle("Audio track")
                .setItems(names, new DialogInterface.OnClickListener() {
                    @Override public void onClick(DialogInterface d, int which) {
                        if (player != null) player.setAudioTrack(which);
                    }
                }).show();
    }

    @Override protected void onResume() {
        super.onResume();
        handler.post(tick);
    }

    @Override protected void onPause() {
        handler.removeCallbacks(tick);
        if (player != null) player.pause();
        super.onPause();
    }

    private long millis(EditText field) {
        long total = 0;
        for (String part : field.getText().toString().trim().split(":"))
            total = total * 60 + Long.parseLong(part);
        return total * 1000;
    }

    private void split() {
        if (input == null || busy || !NativeLib.isLoaded()) return;
        final long start, end;
        try {
            start = millis(from);
            end = millis(to);
        } catch (NumberFormatException e) {
            status.setText("Enter times like 1:30");
            return;
        }
        stop();
        busy = true;
        loading(true);
        status.setText("Splitting...");
        update();
        final File out = new File(getExternalFilesDir(null), "part_" + System.currentTimeMillis() + ".mp4");
        new Thread() {
            @Override public void run() {
                try {
                    VideoSplitter.split(input.getPath(), out.getPath(), start, end);
                    done("Saved: " + out, null);
                } catch (Throwable e) {
                    done("Split failed: " + e.getMessage(), null);
                }
            }
        }.start();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { fit(); }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { fit(); }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { stop(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
}
