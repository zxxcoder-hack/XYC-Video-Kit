package com.xyc.video.kit;

import android.content.Context;
import android.os.Build;
import java.io.*;
import java.net.HttpURLConnection;
import java.net.URL;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;

/** Downloads libxycmedia.so for this device and loads it. */
public class NativeLib {
    public interface Progress { void update(int percent); }

    private static boolean loaded;

    public static synchronized boolean isLoaded() { return loaded; }

    public static String abi() {
        if (Build.VERSION.SDK_INT >= 23 && !android.os.Process.is64Bit())
            return Build.SUPPORTED_32_BIT_ABIS[0];
        return Build.SUPPORTED_ABIS[0];
    }

    private static File file(Context c, String version) {
        return new File(c.getFilesDir(), "native/" + version + "/libxycmedia-" + abi() + ".so");
    }

    /** Loads an earlier download. Returns false if there is none. */
    public static synchronized boolean loadSaved(Context c, String version) {
        File so = file(c, version);
        if (!loaded && so.isFile()) {
            System.load(so.getAbsolutePath());
            loaded = true;
        }
        return loaded;
    }

    /** Blocking: call off the UI thread. baseUrl is the folder of the release's files. */
    public static void download(Context c, String baseUrl, String version, Progress progress)
            throws IOException {
        File so = file(c, version);
        File temp = new File(so.getPath() + ".tmp");
        if (!so.getParentFile().isDirectory() && !so.getParentFile().mkdirs())
            throw new IOException("Cannot create folder");
        String url = baseUrl + "/" + so.getName();
        ByteArrayOutputStream sum = new ByteArrayOutputStream();
        fetch(url + ".sha256", sum, null);
        try {
            MessageDigest digest = MessageDigest.getInstance("SHA-256");
            try (OutputStream out = new java.security.DigestOutputStream(
                    new FileOutputStream(temp), digest)) {
                fetch(url, out, progress);
            }
            StringBuilder hex = new StringBuilder();
            for (byte b : digest.digest()) hex.append(String.format("%02x", b & 255));
            if (!sum.toString("UTF-8").trim().startsWith(hex.toString()))
                throw new IOException("Checksum mismatch");
            temp.setReadOnly();
            if (!temp.renameTo(so)) throw new IOException("Cannot save library");
            loadSaved(c, version);
        } catch (NoSuchAlgorithmException e) {
            throw new IOException(e.getMessage());
        } finally {
            temp.delete();
        }
    }

    private static void fetch(String url, OutputStream out, Progress progress) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        c.setConnectTimeout(15000);
        c.setReadTimeout(30000);
        try {
            if (c.getResponseCode() != 200)
                throw new IOException("HTTP " + c.getResponseCode() + " for " + url);
            long total = c.getContentLength(), done = 0;
            int shown = -1, n;
            byte[] buf = new byte[16384];
            try (InputStream in = c.getInputStream()) {
                while ((n = in.read(buf)) > 0) {
                    out.write(buf, 0, n);
                    done += n;
                    int percent = total > 0 ? (int) (done * 100 / total) : 0;
                    if (progress != null && percent != shown) progress.update(shown = percent);
                }
            }
        } finally {
            c.disconnect();
        }
    }
}
