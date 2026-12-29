package com.xyc.video.kit;

import android.media.*;
import android.os.Build;
import android.view.Surface;
import java.io.File;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Cuts start..end into an H.264 MP4 and copies the audio. Run off the UI thread. */
public class VideoSplitter {

    public static void split(String in, String out, long startMs, long endMs) throws IOException {
        if (startMs < 0 || endMs <= startMs) throw new IllegalArgumentException("Bad time range");
        if (new File(in).getCanonicalFile().equals(new File(out).getCanonicalFile()))
            throw new IllegalArgumentException("Output must differ from input");
        long start = startMs * 1000, end = endMs * 1000;
        MediaExtractor video = new MediaExtractor(), audio = new MediaExtractor();
        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        Surface surface = null;
        boolean success = false;
        File temp = new File(out + ".audio.m4a");
        try {
            video.setDataSource(in);
            audio.setDataSource(in);
            MediaFormat vf = select(video, "video/");
            if (vf == null) throw new IOException("No video track");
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

            MediaFormat ef = MediaFormat.createVideoFormat("video/avc",
                    vf.getInteger(MediaFormat.KEY_WIDTH), vf.getInteger(MediaFormat.KEY_HEIGHT));
            ef.setInteger(MediaFormat.KEY_COLOR_FORMAT,
                    MediaCodecInfo.CodecCapabilities.COLOR_FormatSurface);
            ef.setInteger(MediaFormat.KEY_BIT_RATE, (int) Math.min(40000000L,
                    5L * vf.getInteger(MediaFormat.KEY_WIDTH) * vf.getInteger(MediaFormat.KEY_HEIGHT)));
            ef.setInteger(MediaFormat.KEY_FRAME_RATE, 30);
            ef.setInteger(MediaFormat.KEY_I_FRAME_INTERVAL, 1);
            enc = MediaCodec.createEncoderByType("video/avc");
            enc.configure(ef, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
            surface = enc.createInputSurface();
            enc.start();

            // Ask for HDR to SDR tone mapping where the device supports it
            if (Build.VERSION.SDK_INT >= 31) vf.setInteger("color-transfer-request", 3);
            dec = MediaCodec.createDecoderByType(vf.getString(MediaFormat.KEY_MIME));
            dec.configure(vf, surface, null, 0);
            dec.start();

            mux = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
            if (vf.containsKey("rotation-degrees"))
                mux.setOrientationHint(vf.getInteger("rotation-degrees"));
            video.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inputDone = false, decodeDone = false, encodeDone = false;
            int videoTrack = -1, audioTrack = -1, frames = 0;
            long lastProgress = System.currentTimeMillis();
            while (!encodeDone) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                if (!inputDone) {
                    int i = dec.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        int size = video.readSampleData(dec.getInputBuffer(i), 0);
                        if (size < 0) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(i, 0, size, video.getSampleTime(), 0);
                            video.advance();
                        }
                    }
                }
                if (!decodeDone) {
                    int i = dec.dequeueOutputBuffer(info, 5000);
                    if (i >= 0) {
                        long t = info.presentationTimeUs;
                        boolean keep = info.size > 0 && t >= start && t < end;
                        decodeDone = t >= end
                                || (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        if (keep) dec.releaseOutputBuffer(i, (t - start) * 1000);
                        else dec.releaseOutputBuffer(i, false);
                        if (keep) frames++;
                        if (decodeDone) {
                            if (frames == 0) throw new IOException("No frames in that range");
                            enc.signalEndOfInputStream();
                        }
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
                if (System.currentTimeMillis() - lastProgress > 10000)
                    throw new IOException("Codec stalled on this device");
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
            if (dec != null) dec.release();
            if (enc != null) enc.release();
            if (surface != null) surface.release();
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
