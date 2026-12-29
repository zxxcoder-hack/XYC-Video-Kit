package com.xyc.video.kit;

import android.media.*;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Cuts start..end into an H.264 MP4 and copies the audio. Run off the UI thread. */
public class VideoSplitter {

    private static native long open(String path, long startUs);
    private static native int width(long reader);
    private static native int height(long reader);
    private static native long next(long reader);
    private static native boolean copy(long reader, ByteBuffer y, ByteBuffer u, ByteBuffer v,
            int yRow, int uRow, int vRow, int yStep, int uStep, int vStep);
    private static native void close(long reader);


    public static void split(String in, String out, long startMs, long endMs) throws IOException {
        if (startMs < 0 || endMs <= startMs) throw new IllegalArgumentException("Bad time range");
        if (new File(in).getCanonicalFile().equals(new File(out).getCanonicalFile()))
            throw new IllegalArgumentException("Output must differ from input");
        long start = startMs * 1000, end = endMs * 1000;
        MediaExtractor video = new MediaExtractor(), audio = new MediaExtractor();
        MediaCodec enc = null;
        long reader = 0;
        MediaMuxer mux = null;
        boolean success = false;
        File temp = new File(out + ".audio.m4a");
        try {
            video.setDataSource(in);
            audio.setDataSource(in);
            MediaFormat vf = select(video, "video/");
                        MediaFormat af = select(audio, "audio/");
            long audioStart = start, audioEnd = end;
            // MP4 rejects many audio types, so convert anything that is not ready-made AAC
            if (af != null && !("audio/mp4a-latm".equals(af.getString(MediaFormat.KEY_MIME))
                    && af.containsKey("csd-0"))) {
                audio.release();
                audio = new MediaExtractor();
                af = null;
                if (AudioToAac.convert(in, temp.getPath(), start, end)) {
                    audio.setDataSource(temp.getPath());
                    af = select(audio, "audio/");
                    audioStart = 0;
                    audioEnd = end - start;
                }
            }

            reader = open(in, start);
            if (reader == 0) throw new IOException("Cannot decode this video");
            int w = width(reader), h = height(reader);
            int fps = 30;
            if (vf != null && vf.containsKey(MediaFormat.KEY_FRAME_RATE)) {
                try { fps = vf.getInteger(MediaFormat.KEY_FRAME_RATE); }
                catch (ClassCastException e) { fps = Math.round(vf.getFloat(MediaFormat.KEY_FRAME_RATE)); }
            }
            MediaFormat ef = MediaFormat.createVideoFormat("video/avc", w, h);
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatYUV420Flexible);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.min(40000000L, 5L * w * h));
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, Math.max(1, fps));
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            try {
                enc = MediaCodec.createEncoderByType("video/avc");
                enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                enc.start();
            } catch (RuntimeException e) {
                throw new IOException("This phone cannot encode H.264 at " + w + "x" + h);
            }

            mux = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (vf != null && vf.containsKey("rotation-degrees"))
                mux.setOrientationHint(vf.getInteger("rotation-degrees"));

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, encodeDone = false, pending = false;
            int videoTrack = -1, audioTrack = -1, frames = 0;
            long time = 0, last = 0;
            long lastProgress = System.currentTimeMillis();
            while (!encodeDone) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                if (!inputDone && !pending) {
                    time = next(reader);
                    if (time < 0 || time >= end) {
                        pending = true;
                        time = -1;
                    } else {
                        pending = time >= start;
                    }
                    lastProgress = System.currentTimeMillis();
                }
                if (!inputDone && pending) {
                    int i = enc.dequeueInputBuffer(10000);
                    if (i >= 0) {
                        if (time < 0) {
                            if (frames == 0) throw new IOException("No frames in that range");
                            enc.queueInputBuffer(i, 0, 0, last + 1, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            Image image = enc.getInputImage(i);
                            if (image == null) throw new IOException("Encoder gives no input image");
                            Image.Plane[] p = image.getPlanes();
                            if (!copy(reader, p[0].getBuffer(), p[1].getBuffer(), p[2].getBuffer(),
                                    p[0].getRowStride(), p[1].getRowStride(), p[2].getRowStride(),
                                    p[0].getPixelStride(), p[1].getPixelStride(), p[2].getPixelStride()))
                                throw new IOException("Cannot convert frame");
                            last = time - start;
                            enc.queueInputBuffer(i, 0, w * h * 3 / 2, last, 0);
                            frames++;
                        }
                        pending = false;
                        lastProgress = System.currentTimeMillis();
                    }
                }
                int o = enc.dequeueOutputBuffer(info, 5000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    videoTrack = mux.addTrack(enc.getOutputFormat());
                    if (af != null) audioTrack = mux.addTrack(af);
                    mux.start();
                } else if (o >= 0) {
                    if ((info.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && info.size > 0)
                        mux.writeSampleData(videoTrack, enc.getOutputBuffer(o), info);
                    encodeDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    enc.releaseOutputBuffer(o, false);
                    lastProgress = System.currentTimeMillis();
                }
                if (System.currentTimeMillis() - lastProgress > 20000)
                    throw new IOException("H.264 encoder stalled");
            }

            if (af != null) {
                ByteBuffer buf = ByteBuffer.allocate(1 << 20);
                audio.seekTo(audioStart, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                int size;
                while ((size = audio.readSampleData(buf, 0)) >= 0 && audio.getSampleTime() < audioEnd) {
                    long t = audio.getSampleTime();
                    if (t >= audioStart) {
                        info.set(0, size, t - audioStart, MediaCodec.BUFFER_FLAG_KEY_FRAME);
                        mux.writeSampleData(audioTrack, buf, info);
                    }
                    audio.advance();
                }
            }
            mux.stop();
            success = true;
        } finally {
            if (reader != 0) close(reader);
            if (enc != null) enc.release();
            if (mux != null) mux.release();
            video.release();
            audio.release();
            temp.delete();
            if (mux != null && !success) new File(out).delete();
        }
    }

    private static MediaFormat select(MediaExtractor e, String prefix) {
        for (int i = 0; i < e.getTrackCount(); i++) {
            MediaFormat f = e.getTrackFormat(i);
            if (f.getString(MediaFormat.KEY_MIME).startsWith(prefix)) {
                e.selectTrack(i);
                return f;
            }
        }
        return null;
    }
}
