package com.xyc.video.kit;

import android.media.*;
import java.io.IOException;
import java.nio.ByteBuffer;

/** Converts start..end of the first audio track to an AAC .m4a file. */
class AudioToAac {

    /** Returns false if there is no audio in the range. */
    static boolean convert(String in, String out, long start, long end) throws IOException {
        MediaExtractor ex = new MediaExtractor();
        MediaCodec dec = null, enc = null;
        MediaMuxer mux = null;
        String mime = "unknown";
        try {
            ex.setDataSource(in);
            MediaFormat format = null;
            for (int i = 0; i < ex.getTrackCount() && format == null; i++) {
                MediaFormat f = ex.getTrackFormat(i);
                if (f.getString(MediaFormat.KEY_MIME).startsWith("audio/")) {
                    format = f;
                    ex.selectTrack(i);
                }
            }
            if (format == null) return false;
            mime = format.getString(MediaFormat.KEY_MIME);
            format.setInteger("max-output-channel-count", 2);
            dec = MediaCodec.createDecoderByType(mime);
            dec.configure(format, null, null, 0);
            dec.start();
            ex.seekTo(start, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);

            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            MediaCodec.BufferInfo encoded = new MediaCodec.BufferInfo();
            ByteBuffer pcm = null;
            int out_i = -1, track = -1, rate = 0, channels = 0;
            long bytes = 0, offset = 0;
            boolean inputDone = false, decodeDone = false, eosSent = false, wrote = false;
            long progress = System.currentTimeMillis();
            while (true) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Cancelled");
                if (System.currentTimeMillis() - progress > 10000)
                    throw new IOException("Audio codec stalled");
                if (!inputDone) {
                    int i = dec.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        int size = ex.readSampleData(dec.getInputBuffer(i), 0);
                        long t = ex.getSampleTime();
                        if (size < 0 || t >= end) {
                            dec.queueInputBuffer(i, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inputDone = true;
                        } else {
                            dec.queueInputBuffer(i, 0, size, t, 0);
                            ex.advance();
                        }
                    }
                }
                if (pcm == null && !decodeDone) {
                    int i = dec.dequeueOutputBuffer(info, 5000);
                    if (i >= 0) {
                        progress = System.currentTimeMillis();
                        decodeDone = (info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                        long t = info.presentationTimeUs;
                        if (info.size > 0 && t >= start && t < end) {
                            if (enc == null) {
                                MediaFormat d = dec.getOutputFormat();
                                if (d.containsKey("pcm-encoding") && d.getInteger("pcm-encoding") != 2)
                                    throw new IOException("Unsupported PCM format");
                                rate = d.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                                channels = d.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                                MediaFormat e = MediaFormat.createAudioFormat("audio/mp4a-latm", rate, channels);
                                e.setInteger(MediaFormat.KEY_AAC_PROFILE,
                                        MediaCodecInfo.CodecProfileLevel.AACObjectLC);
                                e.setInteger(MediaFormat.KEY_BIT_RATE, 96000 * channels);
                                enc = MediaCodec.createEncoderByType("audio/mp4a-latm");
                                enc.configure(e, null, null, MediaCodec.CONFIGURE_FLAG_ENCODE);
                                enc.start();
                                offset = t - start;
                            }
                            ByteBuffer b = dec.getOutputBuffer(i);
                            b.position(info.offset);
                            b.limit(info.offset + info.size);
                            pcm = b;
                            out_i = i;
                        } else {
                            dec.releaseOutputBuffer(i, false);
                        }
                    }
                }
                if (decodeDone && enc == null) return false;
                if (enc == null) continue;
                if (pcm != null || (decodeDone && !eosSent)) {
                    int i = enc.dequeueInputBuffer(5000);
                    if (i >= 0) {
                        ByteBuffer b = enc.getInputBuffer(i);
                        b.clear();
                        long pts = offset + bytes * 1000000L / (rate * channels * 2);
                        int n = 0;
                        if (pcm != null) {
                            n = Math.min(b.remaining(), pcm.remaining());
                            ByteBuffer part = pcm.duplicate();
                            part.limit(part.position() + n);
                            b.put(part);
                            pcm.position(pcm.position() + n);
                            bytes += n;
                            if (!pcm.hasRemaining()) {
                                dec.releaseOutputBuffer(out_i, false);
                                pcm = null;
                            }
                        }
                        eosSent = n == 0 && decodeDone;
                        enc.queueInputBuffer(i, 0, n, pts,
                                eosSent ? MediaCodec.BUFFER_FLAG_END_OF_STREAM : 0);
                        progress = System.currentTimeMillis();
                    }
                }
                int o = enc.dequeueOutputBuffer(encoded, 5000);
                if (o == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    mux = new MediaMuxer(out, MediaMuxer.OutputFormat.MUXER_OUTPUT_MPEG_4);
                    track = mux.addTrack(enc.getOutputFormat());
                    mux.start();
                } else if (o >= 0) {
                    progress = System.currentTimeMillis();
                    if ((encoded.flags & MediaCodec.BUFFER_FLAG_CODEC_CONFIG) == 0 && encoded.size > 0) {
                        mux.writeSampleData(track, enc.getOutputBuffer(o), encoded);
                        wrote = true;
                    }
                    boolean last = (encoded.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0;
                    enc.releaseOutputBuffer(o, false);
                    if (last) break;
                }
            }
            if (wrote) mux.stop();
            return wrote;
        } catch (RuntimeException e) {
            throw new IOException("Cannot convert " + mime + " audio on this device: " + e);
        } finally {
            if (dec != null) dec.release();
            if (enc != null) enc.release();
            if (mux != null) mux.release();
            ex.release();
        }
    }
}
