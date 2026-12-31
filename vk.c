#include <jni.h>
#include <stdlib.h>
#include <string.h>
#include <android/native_window_jni.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libswscale/swscale.h>
#include <libswresample/swresample.h>

/* One Reader decodes one stream (video or audio) of a file. */
typedef struct {
    AVFormatContext *fmt;
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame, *yuv;
    struct SwsContext *sws;
    SwrContext *swr;
    ANativeWindow *win;
    int v, eof, w, h, ww, wh;
} Reader;

#define JNI(type, name) JNIEXPORT type JNICALL Java_com_xyc_video_kit_Media_##name
#define R ((Reader *)(intptr_t)handle)

static void reader_free(Reader *r) {
    if (!r) return;
    sws_freeContext(r->sws);
    swr_free(&r->swr);
    if (r->win) ANativeWindow_release(r->win);
    avcodec_free_context(&r->ctx);
    avformat_close_input(&r->fmt);
    av_packet_free(&r->pkt);
    av_frame_free(&r->frame);
    av_frame_free(&r->yuv);
    free(r);
}

static AVFormatContext *open_file(JNIEnv *env, jstring jpath) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    AVFormatContext *fmt = NULL;
    if (avformat_open_input(&fmt, path, NULL, NULL) < 0) fmt = NULL;
    else if (avformat_find_stream_info(fmt, NULL) < 0) avformat_close_input(&fmt);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return fmt;
}

JNI(jlong, open)(JNIEnv *env, jclass cls, jstring path, jboolean audio, jint stream, jlong startUs) {
    const AVCodec *codec = NULL;
    Reader *r = calloc(1, sizeof(Reader));
    if (!r) return 0;
    r->fmt = open_file(env, path);
    if (!r->fmt) goto fail;
    r->v = av_find_best_stream(r->fmt, audio ? AVMEDIA_TYPE_AUDIO : AVMEDIA_TYPE_VIDEO,
                               stream, -1, &codec, 0);
    if (r->v < 0 || !codec || !(r->ctx = avcodec_alloc_context3(codec))) goto fail;
    if (avcodec_parameters_to_context(r->ctx, r->fmt->streams[r->v]->codecpar) < 0) goto fail;
    r->ctx->thread_count = audio ? 1 : 0;
    r->ctx->pkt_timebase = r->fmt->streams[r->v]->time_base;
    if (avcodec_open2(r->ctx, codec, NULL) < 0) goto fail;
    r->pkt = av_packet_alloc();
    r->frame = av_frame_alloc();
    if (!r->pkt || !r->frame) goto fail;
    r->w = r->ctx->width & ~1;
    r->h = r->ctx->height & ~1;
    if (startUs > 0) {
        int64_t base = r->fmt->start_time == AV_NOPTS_VALUE ? 0 : r->fmt->start_time;
        av_seek_frame(r->fmt, -1, base + startUs, AVSEEK_FLAG_BACKWARD);
    }
    return (jlong)(intptr_t)r;
fail:
    reader_free(r);
    return 0;
}

JNI(void, close)(JNIEnv *env, jclass cls, jlong handle) { reader_free(R); }
JNI(jint, width)(JNIEnv *env, jclass cls, jlong handle) { return R->w; }
JNI(jint, height)(JNIEnv *env, jclass cls, jlong handle) { return R->h; }

JNI(jlong, duration)(JNIEnv *env, jclass cls, jlong handle) {
    return R->fmt->duration == AV_NOPTS_VALUE ? 0 : R->fmt->duration;
}

/* "streamIndex|description" for each audio track */
JNI(jobjectArray, tracks)(JNIEnv *env, jclass cls, jstring path) {
    AVFormatContext *fmt = open_file(env, path);
    int count = 0, n = 0;
    for (unsigned i = 0; fmt && i < fmt->nb_streams; i++)
        if (fmt->streams[i]->codecpar->codec_type == AVMEDIA_TYPE_AUDIO) count++;
    jobjectArray out = (*env)->NewObjectArray(env, count,
            (*env)->FindClass(env, "java/lang/String"), NULL);
    for (unsigned i = 0; out && fmt && i < fmt->nb_streams; i++) {
        AVCodecParameters *p = fmt->streams[i]->codecpar;
        if (p->codec_type != AVMEDIA_TYPE_AUDIO) continue;
        AVDictionaryEntry *lang = av_dict_get(fmt->streams[i]->metadata, "language", NULL, 0);
        char text[128];
        int j;
        snprintf(text, sizeof text, "%u|%s %s %dch", i, lang ? lang->value : "und",
                 avcodec_get_name(p->codec_id), p->ch_layout.nb_channels);
        for (j = 0; text[j]; j++) if ((unsigned char)text[j] > 127) text[j] = '?';
        jstring s = (*env)->NewStringUTF(env, text);
        (*env)->SetObjectArrayElement(env, out, n++, s);
        (*env)->DeleteLocalRef(env, s);
    }
    avformat_close_input(&fmt);
    return out;
}

JNI(void, skip)(JNIEnv *env, jclass cls, jlong handle, jboolean on) {
    R->ctx->skip_frame = on ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
}

/* Decodes the next frame; returns its time in microseconds, or -1 at the end. */
JNI(jlong, next)(JNIEnv *env, jclass cls, jlong handle) {
    Reader *r = R;
    for (;;) {
        int ret = avcodec_receive_frame(r->ctx, r->frame);
        if (ret == 0) {
            int64_t pts = r->frame->best_effort_timestamp;
            if (pts == AV_NOPTS_VALUE) continue;
            int64_t us = av_rescale_q(pts, r->fmt->streams[r->v]->time_base, AV_TIME_BASE_Q);
            if (r->fmt->start_time != AV_NOPTS_VALUE) us -= r->fmt->start_time;
            return us < 0 ? 0 : us;
        }
        if (ret != AVERROR(EAGAIN) || r->eof) return -1;
        if (av_read_frame(r->fmt, r->pkt) < 0) {
            r->eof = 1;
            avcodec_send_packet(r->ctx, NULL);
        } else {
            if (r->pkt->stream_index == r->v) avcodec_send_packet(r->ctx, r->pkt);
            av_packet_unref(r->pkt);
        }
    }
}

/* Current audio frame as 48 kHz stereo 16-bit; returns the number of bytes. */
JNI(jint, audio)(JNIEnv *env, jclass cls, jlong handle, jobject buffer) {
    Reader *r = R;
    AVFrame *f = r->frame;
    if (!r->swr) {
        AVChannelLayout stereo = AV_CHANNEL_LAYOUT_STEREO, in = f->ch_layout;
        if (in.order == AV_CHANNEL_ORDER_UNSPEC) av_channel_layout_default(&in, in.nb_channels);
        if (swr_alloc_set_opts2(&r->swr, &stereo, AV_SAMPLE_FMT_S16, 48000,
                &in, f->format, f->sample_rate, 0, NULL) < 0 || swr_init(r->swr) < 0) return -1;
    }
    uint8_t *out = (*env)->GetDirectBufferAddress(env, buffer);
    int room = (int)((*env)->GetDirectBufferCapacity(env, buffer) / 4);
    int n = swr_convert(r->swr, &out, room, (const uint8_t **)f->extended_data, f->nb_samples);
    return n < 0 ? -1 : n * 4;
}

static int to_yuv_or_rgba(Reader *r, int format, int w, int h, uint8_t *const dst[], const int stride[]) {
    AVFrame *f = r->frame;
    r->sws = sws_getCachedContext(r->sws, f->width, f->height, f->format, w, h, format,
                                  SWS_FAST_BILINEAR, NULL, NULL, NULL);
    if (!r->sws) return 0;
    int rgb = format == AV_PIX_FMT_RGBA;
    int cs = !rgb ? SWS_CS_DEFAULT : f->colorspace == AVCOL_SPC_BT2020_NCL ? SWS_CS_BT2020
           : f->height >= 720 ? SWS_CS_ITU709 : SWS_CS_ITU601;
    sws_setColorspaceDetails(r->sws, sws_getCoefficients(cs), f->color_range == AVCOL_RANGE_JPEG,
            sws_getCoefficients(SWS_CS_DEFAULT), rgb, 0, 1 << 16, 1 << 16);
    sws_scale(r->sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height, dst, stride);
    return 1;
}

/* Draws the current video frame as YV12, so no RGB conversion is needed. */
JNI(jboolean, render)(JNIEnv *env, jclass cls, jlong handle, jobject surface) {
    Reader *r = R;
    AVFrame *f = r->frame;
    int w = r->w, h = r->h;
    r->ctx->skip_loop_filter = w * h > 1000000 ? AVDISCARD_NONREF : AVDISCARD_DEFAULT;
    if (!r->win) {
        r->win = ANativeWindow_fromSurface(env, surface);
        if (!r->win) return JNI_FALSE;
        ANativeWindow_setBuffersGeometry(r->win, w, h, 0x32315659 /* YV12 */);
    }
    ANativeWindow_Buffer b;
    if (ANativeWindow_lock(r->win, &b, NULL) != 0) return JNI_FALSE;
    if (b.width >= w && b.height >= h) {
        int cs = (b.stride / 2 + 15) & ~15;
        uint8_t *y = b.bits, *v = y + b.stride * b.height, *u = v + cs * (b.height / 2);
        uint8_t *dst[4] = { y, u, v };
        int stride[4] = { b.stride, cs, cs };
        if (f->format == AV_PIX_FMT_YUV420P && f->color_range != AVCOL_RANGE_JPEG
                && f->width >= w && f->height >= h) {
            for (int p = 0; p < 3; p++)
                for (int row = 0; row < (p ? h / 2 : h); row++)
                    memcpy(dst[p] + row * stride[p], f->data[p] + row * f->linesize[p], p ? w / 2 : w);
        } else {
            to_yuv_or_rgba(r, AV_PIX_FMT_YUV420P, w, h, dst, stride);
        }
    }
    return ANativeWindow_unlockAndPost(r->win) == 0;
}

/* Writes the current frame into an encoder's 8-bit YUV 4:2:0 planes. */
JNI(jboolean, copy)(JNIEnv *env, jclass cls, jlong handle, jobject yb, jobject ub, jobject vb,
                    jint ys, jint us, jint vs, jint yp, jint up, jint vp) {
    Reader *r = R;
    if (!r->yuv) {
        r->yuv = av_frame_alloc();
        if (!r->yuv) return JNI_FALSE;
        r->yuv->format = AV_PIX_FMT_YUV420P;
        r->yuv->width = r->w;
        r->yuv->height = r->h;
        if (av_frame_get_buffer(r->yuv, 0) < 0) return JNI_FALSE;
    }
    if (!to_yuv_or_rgba(r, AV_PIX_FMT_YUV420P, r->w, r->h, r->yuv->data, r->yuv->linesize))
        return JNI_FALSE;
    jobject buffers[3] = { yb, ub, vb };
    int stride[3] = { ys, us, vs }, step[3] = { yp, up, vp };
    for (int p = 0; p < 3; p++) {
        uint8_t *dst = (*env)->GetDirectBufferAddress(env, buffers[p]);
        if (!dst) return JNI_FALSE;
        int w = p ? r->w / 2 : r->w, h = p ? r->h / 2 : r->h;
        for (int y = 0; y < h; y++) {
            const uint8_t *src = r->yuv->data[p] + y * r->yuv->linesize[p];
            uint8_t *row = dst + y * stride[p];
            if (step[p] == 1) memcpy(row, src, w);
            else for (int x = 0; x < w; x++) row[x * step[p]] = src[x];
        }
    }
    return JNI_TRUE;
}
