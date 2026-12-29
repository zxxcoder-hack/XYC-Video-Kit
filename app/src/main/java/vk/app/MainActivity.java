package vk.app;

import android.app.Activity;
import android.content.Intent;
import android.graphics.SurfaceTexture;
import android.os.Bundle;
import android.text.InputType;
import android.view.Surface;
import android.view.TextureView;
import android.view.View;
import android.widget.*;
import java.io.*;
import vk.SoftPlayer;
import vk.VideoSplitter;

public class MainActivity extends Activity implements TextureView.SurfaceTextureListener {
    private TextureView view;
    private TextView status;
    private EditText from, to;
    private SoftPlayer player;
    private Surface surface;
    private File input;
    private volatile boolean busy;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setFitsSystemWindows(true);
        view = new TextureView(this);
        view.setSurfaceTextureListener(this);
        root.addView(view, new LinearLayout.LayoutParams(-1,
                getResources().getDisplayMetrics().widthPixels * 9 / 16));
        status = new TextView(this);
        status.setText("Open a video");
        root.addView(status);
        button(root, "Open", new View.OnClickListener() {
            @Override public void onClick(View v) {
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("video/*");
                startActivityForResult(i, 1);
            }
        });
        button(root, "Play (software, no audio)", new View.OnClickListener() {
            @Override public void onClick(View v) { play(); }
        });
        from = field(root, "Start (seconds)");
        to = field(root, "End (seconds)");
        button(root, "Split with audio", new View.OnClickListener() {
            @Override public void onClick(View v) { split(); }
        });
        setContentView(root);
    }

    private void button(LinearLayout root, String text, View.OnClickListener click) {
        Button b = new Button(this);
        b.setText(text);
        b.setOnClickListener(click);
        root.addView(b);
    }

    private EditText field(LinearLayout root, String hint) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(InputType.TYPE_CLASS_NUMBER);
        root.addView(e);
        return e;
    }

    @Override protected void onActivityResult(int request, int result, final Intent data) {
        if (result != RESULT_OK || data == null || busy) return;
        stop();
        input = null;
        busy = true;
        status.setText("Copying...");
        new Thread() {
            @Override public void run() {
                final File file = new File(getCacheDir(), "input.video");
                try (InputStream in = getContentResolver().openInputStream(data.getData());
                     OutputStream out = new FileOutputStream(file)) {
                    byte[] buf = new byte[65536];
                    int n;
                    while ((n = in.read(buf)) > 0) out.write(buf, 0, n);
                    done("Ready", file);
                } catch (Exception e) {
                    done("Open failed: " + e.getMessage(), null);
                }
            }
        }.start();
    }

    private void done(final String text, final File file) {
        runOnUiThread(new Runnable() {
            @Override public void run() {
                busy = false;
                if (file != null) input = file;
                status.setText(text);
            }
        });
    }

    private void play() {
        stop();
        if (input == null || busy || !view.isAvailable()) return;
        surface = new Surface(view.getSurfaceTexture());
        player = new SoftPlayer();
        player.start(input.getPath(), surface);
    }

    private void stop() {
        if (player != null) player.stop();
        if (surface != null) surface.release();
        player = null;
        surface = null;
    }

    private void split() {
        if (input == null || busy) return;
        final long start, end;
        try {
            start = Long.parseLong(from.getText().toString()) * 1000;
            end = Long.parseLong(to.getText().toString()) * 1000;
        } catch (NumberFormatException e) {
            status.setText("Enter start and end seconds");
            return;
        }
        stop();
        busy = true;
        status.setText("Splitting...");
        final File out = new File(getExternalFilesDir(null), "part_" + System.currentTimeMillis() + ".mp4");
        new Thread() {
            @Override public void run() {
                try {
                    VideoSplitter.split(input.getPath(), out.getPath(), start, end);
                    done("Saved: " + out, null);
                } catch (Exception e) {
                    done("Split failed: " + e.getMessage(), null);
                }
            }
        }.start();
    }

    @Override public void onSurfaceTextureAvailable(SurfaceTexture t, int w, int h) { }
    @Override public void onSurfaceTextureSizeChanged(SurfaceTexture t, int w, int h) { }
    @Override public boolean onSurfaceTextureDestroyed(SurfaceTexture t) { stop(); return true; }
    @Override public void onSurfaceTextureUpdated(SurfaceTexture t) { }
}
