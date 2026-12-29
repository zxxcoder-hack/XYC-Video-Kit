#include <jni.h>
#include <android/native_window_jni.h>
#include <libavcodec/avcodec.h>
#include <libavformat/avformat.h>
#include <libswscale/swscale.h>
#include <libavutil/time.h>

typedef struct {
    ANativeWindow *win;
    struct SwsContext *sws;
    int w, h;
    int64_t first_pts, first_clock;
} Out;

static int draw(Out *o, AVFrame *f, AVRational tb) {
    if (f->width != o->w || f->height != o->h) {
        o->w = f->width;
        o->h = f->height;
        ANativeWindow_setBuffersGeometry(o->win, o->w, o->h, WINDOW_FORMAT_RGBA_8888);
    }
    o->sws = sws_getCachedContext(o->sws, f->width, f->height, f->format,
            f->width, f->height, AV_PIX_FMT_RGBA, SWS_FAST_BILINEAR, NULL, NULL, NULL);
    if (!o->sws) return -1;
    int cs = f->colorspace == AVCOL_SPC_BT2020_NCL ? SWS_CS_BT2020
           : f->height >= 720 ? SWS_CS_ITU709 : SWS_CS_ITU601;
    sws_setColorspaceDetails(o->sws, sws_getCoefficients(cs), f->color_range == AVCOL_RANGE_JPEG,
            sws_getCoefficients(SWS_CS_DEFAULT), 1, 0, 1 << 16, 1 << 16);

    int64_t pts = f->best_effort_timestamp;
    if (pts != AV_NOPTS_VALUE) {
        int64_t us = av_rescale_q(pts, tb, AV_TIME_BASE_Q);
        if (o->first_pts == AV_NOPTS_VALUE) { o->first_pts = us; o->first_clock = av_gettime_relative(); }
        int64_t wait = (us - o->first_pts) - (av_gettime_relative() - o->first_clock);
        if (wait > 0 && wait < 1000000) av_usleep(wait);
    }
    ANativeWindow_Buffer b;
    if (ANativeWindow_lock(o->win, &b, NULL) != 0) return -1;
    uint8_t *dst[4] = { b.bits };
    int stride[4] = { b.stride * 4 };
    if (b.width >= f->width && b.height >= f->height)
        sws_scale(o->sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height, dst, stride);
    return ANativeWindow_unlockAndPost(o->win);
}

/* Returns 0 on success, a negative number on failure. Blocks until the end or stop. */
JNIEXPORT jint JNICALL Java_com_xyc_video_kit_SoftPlayer_play(JNIEnv *env, jclass cls, jstring jpath,
                                               jobject surface, jobject stop) {
    jclass flag = (*env)->GetObjectClass(env, stop);
    jmethodID get = (*env)->GetMethodID(env, flag, "get", "()Z");
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    AVFormatContext *fmt = NULL;
    AVCodecContext *ctx = NULL;
    AVPacket *pkt = av_packet_alloc();
    AVFrame *frame = av_frame_alloc();
    Out o = { .first_pts = AV_NOPTS_VALUE };
    const AVCodec *codec = NULL;
    int ret = -1, v, eof = 0;

    o.win = ANativeWindow_fromSurface(env, surface);
    if (!o.win || !pkt || !frame) goto done;
    if (avformat_open_input(&fmt, path, NULL, NULL) < 0) goto done;
    if (avformat_find_stream_info(fmt, NULL) < 0) goto done;
    v = av_find_best_stream(fmt, AVMEDIA_TYPE_VIDEO, -1, -1, &codec, 0);
    if (v < 0 || !codec) goto done;
    ctx = avcodec_alloc_context3(codec);
    if (!ctx || avcodec_parameters_to_context(ctx, fmt->streams[v]->codecpar) < 0) goto done;
    ctx->thread_count = 0;
    if (avcodec_open2(ctx, codec, NULL) < 0) goto done;

    while (!(*env)->CallBooleanMethod(env, stop, get)) {
        if (!eof) {
            if (av_read_frame(fmt, pkt) < 0) {
                eof = 1;
                avcodec_send_packet(ctx, NULL);
            } else {
                if (pkt->stream_index == v) avcodec_send_packet(ctx, pkt);
                av_packet_unref(pkt);
            }
        }
        int r;
        while ((r = avcodec_receive_frame(ctx, frame)) == 0) {
            if (draw(&o, frame, fmt->streams[v]->time_base) != 0) goto done;
            av_frame_unref(frame);
            if ((*env)->CallBooleanMethod(env, stop, get)) break;
        }
        if (r == AVERROR_EOF) break;
    }
    ret = 0;
done:
    sws_freeContext(o.sws);
    avcodec_free_context(&ctx);
    avformat_close_input(&fmt);
    av_frame_free(&frame);
    av_packet_free(&pkt);
    if (o.win) ANativeWindow_release(o.win);
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    return ret;
}

/* ---- Software frame reader used by VideoSplitter ---- */
#include <stdlib.h>
#include <string.h>

typedef struct {
    AVFormatContext *fmt;
    AVCodecContext *ctx;
    AVPacket *pkt;
    AVFrame *frame, *yuv;
    struct SwsContext *sws;
    int v, eof, w, h;
} Reader;

static void reader_free(Reader *r) {
    if (!r) return;
    sws_freeContext(r->sws);
    avcodec_free_context(&r->ctx);
    avformat_close_input(&r->fmt);
    av_packet_free(&r->pkt);
    av_frame_free(&r->frame);
    av_frame_free(&r->yuv);
    free(r);
}

#define JNI(type, name) JNIEXPORT type JNICALL Java_com_xyc_video_kit_VideoSplitter_##name

JNI(jlong, open)(JNIEnv *env, jclass cls, jstring jpath, jlong startUs) {
    const char *path = (*env)->GetStringUTFChars(env, jpath, NULL);
    const AVCodec *codec = NULL;
    Reader *r = calloc(1, sizeof(Reader));
    int ok = r && avformat_open_input(&r->fmt, path, NULL, NULL) >= 0
            && avformat_find_stream_info(r->fmt, NULL) >= 0;
    (*env)->ReleaseStringUTFChars(env, jpath, path);
    if (ok) {
        r->v = av_find_best_stream(r->fmt, AVMEDIA_TYPE_VIDEO, -1, -1, &codec, 0);
        ok = r->v >= 0 && codec && (r->ctx = avcodec_alloc_context3(codec))
                && avcodec_parameters_to_context(r->ctx, r->fmt->streams[r->v]->codecpar) >= 0;
    }
    if (ok) {
        r->ctx->thread_count = 0;
        ok = avcodec_open2(r->ctx, codec, NULL) >= 0;
    }
    if (ok) {
        r->w = r->ctx->width & ~1;
        r->h = r->ctx->height & ~1;
        r->pkt = av_packet_alloc();
        r->frame = av_frame_alloc();
        r->yuv = av_frame_alloc();
        ok = r->w > 0 && r->h > 0 && r->pkt && r->frame && r->yuv;
    }
    if (ok) {
        r->yuv->format = AV_PIX_FMT_YUV420P;
        r->yuv->width = r->w;
        r->yuv->height = r->h;
        ok = av_frame_get_buffer(r->yuv, 0) >= 0;
    }
    if (!ok) { reader_free(r); return 0; }
    if (startUs > 0) {
        int64_t base = r->fmt->start_time == AV_NOPTS_VALUE ? 0 : r->fmt->start_time;
        av_seek_frame(r->fmt, -1, base + startUs, AVSEEK_FLAG_BACKWARD);
    }
    return (jlong)(intptr_t)r;
}

JNI(jint, width)(JNIEnv *env, jclass cls, jlong h) { return ((Reader *)(intptr_t)h)->w; }
JNI(jint, height)(JNIEnv *env, jclass cls, jlong h) { return ((Reader *)(intptr_t)h)->h; }

/* Decodes the next frame; returns its time in microseconds, or -1 at the end. */
JNI(jlong, next)(JNIEnv *env, jclass cls, jlong handle) {
    Reader *r = (Reader *)(intptr_t)handle;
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

/* Writes the current frame into the encoder's 8-bit YUV 4:2:0 planes. */
JNI(jboolean, copy)(JNIEnv *env, jclass cls, jlong handle, jobject yb, jobject ub, jobject vb,
                    jint ys, jint us, jint vs, jint yp, jint up, jint vp) {
    Reader *r = (Reader *)(intptr_t)handle;
    AVFrame *f = r->frame;
    r->sws = sws_getCachedContext(r->sws, f->width, f->height, f->format,
            r->w, r->h, AV_PIX_FMT_YUV420P, SWS_BILINEAR, NULL, NULL, NULL);
    if (!r->sws) return JNI_FALSE;
    sws_setColorspaceDetails(r->sws, sws_getCoefficients(SWS_CS_DEFAULT),
            f->color_range == AVCOL_RANGE_JPEG, sws_getCoefficients(SWS_CS_DEFAULT), 0,
            0, 1 << 16, 1 << 16);
    sws_scale(r->sws, (const uint8_t *const *)f->data, f->linesize, 0, f->height,
            r->yuv->data, r->yuv->linesize);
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

JNI(void, close)(JNIEnv *env, jclass cls, jlong handle) { reader_free((Reader *)(intptr_t)handle); }
