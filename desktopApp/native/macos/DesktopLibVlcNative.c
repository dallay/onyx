#include <jni.h>
#include <vlc/vlc.h>

#include <pthread.h>
#include <stdbool.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#define MAX_VIDEO_WIDTH 1280
#define MAX_VIDEO_HEIGHT 720
#define ERROR_BUFFER_SIZE 2048

typedef struct {
    libvlc_instance_t *instance;
    libvlc_media_player_t *media_player;
    pthread_mutex_t frame_mutex;
    uint8_t *frames[2];
    size_t frame_size;
    unsigned frame_width;
    unsigned frame_height;
    unsigned frame_pitch;
    unsigned frame_lines;
    int latest_frame;
    uint32_t frame_sequence;
    bool frame_available;
    bool has_video;
    char last_error[ERROR_BUFFER_SIZE];
} OnyxLibVlcPlayer;

static void ThrowIllegalState(JNIEnv *env, const char *message) {
    jclass exception_class = (*env)->FindClass(env, "java/lang/IllegalStateException");
    if (exception_class != NULL) {
        (*env)->ThrowNew(env, exception_class, message);
    }
}

static OnyxLibVlcPlayer *PlayerFromHandle(jlong handle) {
    return (OnyxLibVlcPlayer *)(intptr_t)handle;
}

static void LibVlcLogCallback(
    void *data,
    int level,
    const libvlc_log_t *log_context,
    const char *format,
    va_list arguments
) {
    if (level < LIBVLC_ERROR) return;
    OnyxLibVlcPlayer *player = data;
    if (player == NULL) return;

    char message[ERROR_BUFFER_SIZE];
    va_list arguments_copy;
    va_copy(arguments_copy, arguments);
    vsnprintf(message, sizeof(message), format, arguments_copy);
    va_end(arguments_copy);

    const char *module = NULL;
    libvlc_log_get_context(log_context, &module, NULL, NULL);
    pthread_mutex_lock(&player->frame_mutex);
    snprintf(player->last_error, sizeof(player->last_error), "[%s] %s", module ?: "libvlc", message);
    pthread_mutex_unlock(&player->frame_mutex);
}

static unsigned ConfigureVideoBuffers(
    OnyxLibVlcPlayer *player,
    char *chroma,
    unsigned *width,
    unsigned *height,
    unsigned *pitches,
    unsigned *lines
) {
    if (player == NULL || chroma == NULL || width == NULL || height == NULL ||
            pitches == NULL || lines == NULL || *width == 0 || *height == 0) return 0;

    double scale = 1.0;
    if (*width > MAX_VIDEO_WIDTH) scale = (double)MAX_VIDEO_WIDTH / *width;
    if (*height * scale > MAX_VIDEO_HEIGHT) scale = (double)MAX_VIDEO_HEIGHT / *height;
    if (scale < 1.0) {
        *width = (unsigned)(*width * scale);
        *height = (unsigned)(*height * scale);
    }
    *width &= ~7U;
    if (*width == 0 || *height == 0) return 0;

    memcpy(chroma, "RV32", 4);
    pitches[0] = *width * 4;
    lines[0] = (*height + 31U) & ~31U;
    size_t frame_size = (size_t)pitches[0] * lines[0];
    uint8_t *first = NULL;
    uint8_t *second = NULL;
    bool first_allocated = posix_memalign((void **)&first, 32, frame_size) == 0;
    bool second_allocated = first_allocated && posix_memalign((void **)&second, 32, frame_size) == 0;
    if (!first_allocated || !second_allocated) {
        free(first);
        free(second);
        return 0;
    }

    pthread_mutex_lock(&player->frame_mutex);
    free(player->frames[0]);
    free(player->frames[1]);
    player->frames[0] = first;
    player->frames[1] = second;
    player->frame_size = frame_size;
    player->frame_width = *width;
    player->frame_height = *height;
    player->frame_pitch = pitches[0];
    player->frame_lines = lines[0];
    player->latest_frame = -1;
    player->frame_sequence = 0;
    player->frame_available = false;
    pthread_mutex_unlock(&player->frame_mutex);
    return 1;
}

static void VideoCleanup(void *opaque) {
    OnyxLibVlcPlayer *player = opaque;
    if (player == NULL) return;

    pthread_mutex_lock(&player->frame_mutex);
    free(player->frames[0]);
    free(player->frames[1]);
    player->frames[0] = NULL;
    player->frames[1] = NULL;
    player->frame_size = 0;
    player->frame_width = 0;
    player->frame_height = 0;
    player->frame_pitch = 0;
    player->frame_lines = 0;
    player->latest_frame = -1;
    player->frame_sequence = 0;
    player->frame_available = false;
    pthread_mutex_unlock(&player->frame_mutex);
}

static void *VideoLock(void *opaque, void **planes) {
    OnyxLibVlcPlayer *player = opaque;
    if (player == NULL) return NULL;
    if (planes == NULL) return NULL;

    pthread_mutex_lock(&player->frame_mutex);
    int write_index = player->latest_frame == 0 ? 1 : 0;
    if (player->frames[write_index] == NULL) {
        pthread_mutex_unlock(&player->frame_mutex);
        return NULL;
    }
    planes[0] = player->frames[write_index];
    return player->frames[write_index];
}

static void VideoUnlock(void *opaque, void *picture, void *const *planes) {
    (void)planes;
    OnyxLibVlcPlayer *player = opaque;
    if (player != NULL && picture != NULL) pthread_mutex_unlock(&player->frame_mutex);
}

static void VideoDisplay(void *opaque, void *picture) {
    OnyxLibVlcPlayer *player = opaque;
    if (player == NULL || picture == NULL) return;

    pthread_mutex_lock(&player->frame_mutex);
    if (picture == player->frames[0]) {
        player->latest_frame = 0;
    } else if (picture == player->frames[1]) {
        player->latest_frame = 1;
    } else {
        pthread_mutex_unlock(&player->frame_mutex);
        return;
    }
    player->frame_available = true;
    player->frame_sequence++;
    pthread_mutex_unlock(&player->frame_mutex);
}

JNIEXPORT jlong JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_create(
    JNIEnv *env,
    jclass type,
    jstring media_path,
    jstring runtime_root,
    jboolean has_video
) {
    (void)type;
    if (media_path == NULL || runtime_root == NULL) {
        ThrowIllegalState(env, "The media path or LibVLC runtime path is missing.");
        return 0;
    }

    const char *path = (*env)->GetStringUTFChars(env, media_path, NULL);
    const char *root = (*env)->GetStringUTFChars(env, runtime_root, NULL);
    if (path == NULL || root == NULL) {
        if (path != NULL) (*env)->ReleaseStringUTFChars(env, media_path, path);
        if (root != NULL) (*env)->ReleaseStringUTFChars(env, runtime_root, root);
        return 0;
    }

    size_t plugin_path_size = strlen(root) + sizeof("/plugins");
    char *plugin_path = malloc(plugin_path_size);
    if (plugin_path == NULL) {
        (*env)->ReleaseStringUTFChars(env, media_path, path);
        (*env)->ReleaseStringUTFChars(env, runtime_root, root);
        ThrowIllegalState(env, "The LibVLC plugin directory could not be allocated.");
        return 0;
    }
    snprintf(plugin_path, plugin_path_size, "%s/plugins", root);
    if (setenv("VLC_PLUGIN_PATH", plugin_path, 1) != 0) {
        free(plugin_path);
        (*env)->ReleaseStringUTFChars(env, media_path, path);
        (*env)->ReleaseStringUTFChars(env, runtime_root, root);
        ThrowIllegalState(env, "The LibVLC plugin directory could not be configured.");
        return 0;
    }
    free(plugin_path);

    OnyxLibVlcPlayer *player = calloc(1, sizeof(*player));
    if (player == NULL || pthread_mutex_init(&player->frame_mutex, NULL) != 0) {
        free(player);
        (*env)->ReleaseStringUTFChars(env, media_path, path);
        (*env)->ReleaseStringUTFChars(env, runtime_root, root);
        ThrowIllegalState(env, "The LibVLC player could not be allocated.");
        return 0;
    }
    player->latest_frame = -1;
    player->has_video = has_video == JNI_TRUE;
    const char *arguments[] = {"--no-video-title-show", "--ignore-config"};
    player->instance = libvlc_new(2, arguments);
    (*env)->ReleaseStringUTFChars(env, runtime_root, root);
    if (player->instance == NULL) {
        pthread_mutex_destroy(&player->frame_mutex);
        free(player);
        (*env)->ReleaseStringUTFChars(env, media_path, path);
        ThrowIllegalState(env, "LibVLC could not initialize the approved runtime.");
        return 0;
    }
    libvlc_log_set(player->instance, LibVlcLogCallback, player);

    libvlc_media_t *media = libvlc_media_new_path(player->instance, path);
    (*env)->ReleaseStringUTFChars(env, media_path, path);
    if (media == NULL) {
        libvlc_release(player->instance);
        pthread_mutex_destroy(&player->frame_mutex);
        free(player);
        ThrowIllegalState(env, "LibVLC could not open this media file.");
        return 0;
    }
    libvlc_media_add_option(media, ":avcodec-hw=none");

    player->media_player = libvlc_media_player_new_from_media(media);
    libvlc_media_release(media);
    if (player->media_player == NULL) {
        libvlc_release(player->instance);
        pthread_mutex_destroy(&player->frame_mutex);
        free(player);
        ThrowIllegalState(env, "LibVLC could not create a media player.");
        return 0;
    }

    if (player->has_video) {
        char chroma[5] = {0};
        unsigned width = MAX_VIDEO_WIDTH;
        unsigned height = MAX_VIDEO_HEIGHT;
        unsigned pitches[1];
        unsigned lines[1];
        if (ConfigureVideoBuffers(player, chroma, &width, &height, pitches, lines) == 0) {
            libvlc_media_player_release(player->media_player);
            libvlc_release(player->instance);
            pthread_mutex_destroy(&player->frame_mutex);
            free(player);
            ThrowIllegalState(env, "LibVLC could not allocate video frames.");
            return 0;
        }
        libvlc_video_set_callbacks(player->media_player, VideoLock, VideoUnlock, VideoDisplay, player);
        libvlc_video_set_format(player->media_player, chroma, width, height, pitches[0]);
    }

    return (jlong)(intptr_t)player;
}

JNIEXPORT jboolean JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_play(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)env;
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    return player != NULL && player->media_player != NULL &&
            libvlc_media_player_play(player->media_player) == 0 ? JNI_TRUE : JNI_FALSE;
}

JNIEXPORT void JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_pause(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)env;
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player != NULL && player->media_player != NULL) {
        libvlc_media_player_set_pause(player->media_player, 1);
    }
}

JNIEXPORT void JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_stop(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)env;
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player != NULL && player->media_player != NULL) {
        libvlc_media_player_stop(player->media_player);
    }
}

JNIEXPORT void JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_release(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)env;
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player == NULL) return;

    if (player->media_player != NULL) {
        libvlc_media_player_stop(player->media_player);
        libvlc_media_player_release(player->media_player);
        player->media_player = NULL;
    }
    if (player->instance != NULL) {
        libvlc_release(player->instance);
        player->instance = NULL;
    }
    VideoCleanup(player);
    pthread_mutex_destroy(&player->frame_mutex);
    free(player);
}

JNIEXPORT jint JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_state(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)env;
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player == NULL || player->media_player == NULL) return libvlc_Error;
    return (jint)libvlc_media_player_get_state(player->media_player);
}

JNIEXPORT jstring JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_lastError(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player == NULL) return NULL;

    char message[ERROR_BUFFER_SIZE];
    pthread_mutex_lock(&player->frame_mutex);
    snprintf(message, sizeof(message), "%s", player->last_error);
    pthread_mutex_unlock(&player->frame_mutex);
    if (message[0] == '\0') return NULL;
    return (*env)->NewStringUTF(env, message);
}

JNIEXPORT jintArray JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_videoFrameSize(
    JNIEnv *env,
    jclass type,
    jlong handle
) {
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player == NULL) return NULL;

    jint dimensions[3];
    pthread_mutex_lock(&player->frame_mutex);
    bool initialized = player->frame_available && player->frame_width > 0 && player->frame_height > 0;
    dimensions[0] = (jint)player->frame_width;
    dimensions[1] = (jint)player->frame_height;
    dimensions[2] = (jint)player->frame_sequence;
    pthread_mutex_unlock(&player->frame_mutex);
    if (!initialized) return NULL;

    jintArray result = (*env)->NewIntArray(env, 3);
    if (result != NULL) (*env)->SetIntArrayRegion(env, result, 0, 3, dimensions);
    return result;
}

JNIEXPORT jboolean JNICALL Java_com_dallay_onyx_DesktopLibVlcNative_copyVideoFrame(
    JNIEnv *env,
    jclass type,
    jlong handle,
    jbyteArray destination
) {
    (void)type;
    OnyxLibVlcPlayer *player = PlayerFromHandle(handle);
    if (player == NULL || destination == NULL) return JNI_FALSE;

    pthread_mutex_lock(&player->frame_mutex);
    size_t output_size = (size_t)player->frame_width * player->frame_height * 4;
    if (!player->frame_available || player->latest_frame < 0 ||
            output_size > (size_t)(*env)->GetArrayLength(env, destination)) {
        pthread_mutex_unlock(&player->frame_mutex);
        return JNI_FALSE;
    }
    jbyte *target = (*env)->GetByteArrayElements(env, destination, NULL);
    if (target == NULL) {
        pthread_mutex_unlock(&player->frame_mutex);
        return JNI_FALSE;
    }
    const uint8_t *source = player->frames[player->latest_frame];
    size_t output_pitch = (size_t)player->frame_width * 4;
    for (unsigned row = 0; row < player->frame_height; row++) {
        memcpy(target + row * output_pitch, source + row * player->frame_pitch, output_pitch);
    }
    (*env)->ReleaseByteArrayElements(env, destination, target, 0);
    pthread_mutex_unlock(&player->frame_mutex);
    return JNI_TRUE;
}