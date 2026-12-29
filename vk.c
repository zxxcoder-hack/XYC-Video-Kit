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
