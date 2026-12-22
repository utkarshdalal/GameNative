#include <jni.h>
#include <string.h>
#include <stdbool.h>
#include <android/bitmap.h>
#include <android/log.h>

#define WHITE 0xffffff
#define BLACK 0x000000
#define printf(...) __android_log_print(ANDROID_LOG_DEBUG, "System.out", __VA_ARGS__);

static int packColor(int8_t r, int8_t g, int8_t b) {
    return ((r & 0xFF) << 16) | ((g & 0xFF) << 8) | (b & 0xFF);
}

static int8_t getBit(uint8_t *line, int x) {
    uint8_t mask = (1 << (x & 7));
    line += (x >> 3);
    return (*line & mask) ? 1 : 0;
}

static int getBitmapBytePad(int width) {
    return ((width + 32 - 1) >> 5) << 2;
}

static bool fitsPixels(JNIEnv *env, jobject data, int stride, int width, int height) {
    return width > 0 && height > 0 && stride >= width &&
           (*env)->GetDirectBufferCapacity(env, data) >= (jlong)stride * height * 4;
}

JNIEXPORT void JNICALL
Java_com_winlator_xserver_Drawable_drawBitmapStrided(JNIEnv *env, jclass obj,
        jshort width, jshort height, jobject srcData, jobject dstData, jshort dstStride) {
    (void)obj;
    if (!fitsPixels(env, dstData, dstStride, width, height) ||
        (*env)->GetDirectBufferCapacity(env, srcData) < (jlong)getBitmapBytePad(width) * height) return;
    uint8_t *srcDataAddr = (*env)->GetDirectBufferAddress(env, srcData);
    int *dstDataAddr = (*env)->GetDirectBufferAddress(env, dstData);

    if (!srcDataAddr || !dstDataAddr) {
        printf("Error: NULL buffer address in drawBitmap\n");
        return;
    }

    int stride = getBitmapBytePad(width);
    for (int16_t y = 0, x; y < height; y++) {
        for (x = 0; x < width; x++) dstDataAddr[y * dstStride + x] = getBit(srcDataAddr, x) ? WHITE : BLACK;
        srcDataAddr += stride;
    }
}

JNIEXPORT jint JNICALL
Java_com_winlator_xserver_Drawable_drawAlphaMaskedBitmapStrided(JNIEnv *env, jclass obj,
        jbyte foreRed, jbyte foreGreen, jbyte foreBlue, jbyte backRed, jbyte backGreen, jbyte backBlue,
        jshort width, jshort height, jobject srcData, jshort srcStride, jobject maskData, jshort maskStride,
        jobject dstData, jshort dstStride) {
    (void)obj;
    if (!fitsPixels(env, srcData, srcStride, width, height) ||
        !fitsPixels(env, maskData, maskStride, width, height) ||
        !fitsPixels(env, dstData, dstStride, width, height)) return -1;
    int *srcDataAddr = (*env)->GetDirectBufferAddress(env, srcData);
    int *maskDataAddr = (*env)->GetDirectBufferAddress(env, maskData);
    int *dstDataAddr = (*env)->GetDirectBufferAddress(env, dstData);

    if (!srcDataAddr || !maskDataAddr || !dstDataAddr) {
        printf("Error: NULL buffer address in drawAlphaMaskedBitmap\n");
        return -1;
    }

    int foreColor = packColor(foreRed, foreGreen, foreBlue);
    int backColor = packColor(backRed, backGreen, backBlue);

    bool visible = false;
    for (int y = 0; y < height; ++y) {
        for (int x = 0; x < width; ++x) {
            bool opaque = maskDataAddr[y * maskStride + x] != 0;
            visible |= opaque;
            int color = srcDataAddr[y * srcStride + x] == WHITE ? foreColor : backColor;
            dstDataAddr[y * dstStride + x] = opaque ? color | 0xff000000 : 0;
        }
    }
    return visible;
}

JNIEXPORT void JNICALL
Java_com_winlator_xserver_Drawable_fromBitmapStrided(JNIEnv *env, jclass obj,
        jobject bitmap, jobject data, jshort dstStride) {
    (void)obj;
    uint8_t *dst = (*env)->GetDirectBufferAddress(env, data);
    if (!dst) {
        printf("Error: NULL buffer address in fromBitmap\n");
        return;
    }

    AndroidBitmapInfo info;
    uint8_t *pixels;

    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0 || info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        !fitsPixels(env, data, dstStride, info.width, info.height)) return;
    if (AndroidBitmap_lockPixels(env, bitmap, (void **)&pixels) < 0) return;

    for (uint32_t y = 0; y < info.height; ++y)
        memcpy(dst + (size_t)y * dstStride * 4, pixels + (size_t)y * info.stride, (size_t)info.width * 4);

    AndroidBitmap_unlockPixels(env, bitmap);
}

JNIEXPORT void JNICALL
Java_com_winlator_xserver_Pixmap_toBitmapStrided(JNIEnv *env, jclass obj, jobject colorData,
        jshort colorStride, jobject maskData, jshort maskStride, jobject bitmap) {
    (void)obj;
    char *colorDataAddr = (*env)->GetDirectBufferAddress(env, colorData);
    char *maskDataAddr = maskData ? (*env)->GetDirectBufferAddress(env, maskData) : NULL;

    if (!colorDataAddr || (maskData && !maskDataAddr)) {
        printf("Error: NULL color data address in toBitmap\n");
        return;
    }

    AndroidBitmapInfo info;
    uint8_t *pixels;

    if (AndroidBitmap_getInfo(env, bitmap, &info) < 0) {
        printf("Error: Failed to get bitmap info in toBitmap\n");
        return;
    }
    if (info.format != ANDROID_BITMAP_FORMAT_RGBA_8888 ||
        !fitsPixels(env, colorData, colorStride, info.width, info.height) ||
        (maskData && !fitsPixels(env, maskData, maskStride, info.width, info.height))) return;
    if (AndroidBitmap_lockPixels(env, bitmap, (void**)&pixels) < 0) {
        printf("Error: Failed to lock bitmap pixels in toBitmap\n");
        return;
    }

    for (uint32_t y = 0; y < info.height; ++y) {
        const char *color = colorDataAddr + (size_t)y * colorStride * 4;
        const char *mask = maskDataAddr ? maskDataAddr + (size_t)y * maskStride * 4 : NULL;
        uint8_t *row = pixels + (size_t)y * info.stride;
        for (uint32_t i = 0; i < info.width * 4; i += 4) {
            row[i+2] = color[i];
            row[i+1] = color[i+1];
            row[i] = color[i+2];
            row[i+3] = mask ? mask[i] : color[i+3];
        }
    }

    AndroidBitmap_unlockPixels(env, bitmap);
}
