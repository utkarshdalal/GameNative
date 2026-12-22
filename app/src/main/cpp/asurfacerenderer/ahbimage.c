#include <jni.h>
#include <android/hardware_buffer.h>
#include <android/log.h>
#include <unistd.h>
#include <stdint.h>
#include <inttypes.h>
#include <limits.h>
#include <string.h>
#include <errno.h>
#include <poll.h>
#include "../ahb_pixels.h"

#define AHB_IMAGE_LOCK_READ 1
#define AHB_IMAGE_LOCK_WRITE 2

#define LOG_TAG "AHBImage"
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR,  LOG_TAG, __VA_ARGS__)
#define LOGD(...) __android_log_print(ANDROID_LOG_DEBUG,  LOG_TAG, __VA_ARGS__)

#define UNUSED_JNI_ARGS JNIEnv *env __attribute__((unused)), jclass clazz __attribute__((unused))

static void dump_ahb_usage(uint64_t usage)
{
    LOGD("AHB usage=0x%016" PRIx64 "\n", usage);

    if ((usage & AHARDWAREBUFFER_USAGE_CPU_READ_MASK) ==
        AHARDWAREBUFFER_USAGE_CPU_READ_RARELY)
        LOGD("  CPU_READ_RARELY\n");

    if ((usage & AHARDWAREBUFFER_USAGE_CPU_READ_MASK) ==
        AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN)
        LOGD("  CPU_READ_OFTEN\n");

    if ((usage & AHARDWAREBUFFER_USAGE_CPU_WRITE_MASK) ==
        AHARDWAREBUFFER_USAGE_CPU_WRITE_RARELY)
        LOGD("  CPU_WRITE_RARELY\n");

    if ((usage & AHARDWAREBUFFER_USAGE_CPU_WRITE_MASK) ==
        AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN)
        LOGD("  CPU_WRITE_OFTEN\n");

    if (usage & AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE)
        LOGD("  GPU_SAMPLED_IMAGE\n");

    if (usage & AHARDWAREBUFFER_USAGE_GPU_FRAMEBUFFER)
        LOGD("  GPU_FRAMEBUFFER\n");

    if (usage & AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY)
        LOGD("  COMPOSER_OVERLAY\n");

    if (usage & AHARDWAREBUFFER_USAGE_PROTECTED_CONTENT)
        LOGD("  PROTECTED_CONTENT\n");

    if (usage & AHARDWAREBUFFER_USAGE_VIDEO_ENCODE)
        LOGD("  VIDEO_ENCODE\n");

    if (usage & AHARDWAREBUFFER_USAGE_SENSOR_DIRECT_DATA)
        LOGD("  SENSOR_DIRECT_DATA\n");

    if (usage & AHARDWAREBUFFER_USAGE_GPU_DATA_BUFFER)
        LOGD("  GPU_DATA_BUFFER\n");

    if (usage & AHARDWAREBUFFER_USAGE_GPU_CUBE_MAP)
        LOGD("  GPU_CUBE_MAP\n");

    if (usage & AHARDWAREBUFFER_USAGE_GPU_MIPMAP_COMPLETE)
        LOGD("  GPU_MIPMAP_COMPLETE\n");

    if (usage & AHARDWAREBUFFER_USAGE_FRONT_BUFFER)
        LOGD("  FRONT_BUFFER\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_0)
        LOGD("  VENDOR_0\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_1)
        LOGD("  VENDOR_1\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_2)
        LOGD("  VENDOR_2\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_3)
        LOGD("  VENDOR_3\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_4)
        LOGD("  VENDOR_4\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_5)
        LOGD("  VENDOR_5\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_6)
        LOGD("  VENDOR_6\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_7)
        LOGD("  VENDOR_7\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_8)
        LOGD("  VENDOR_8\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_9)
        LOGD("  VENDOR_9\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_10)
        LOGD("  VENDOR_10\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_11)
        LOGD("  VENDOR_11\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_12)
        LOGD("  VENDOR_12\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_13)
        LOGD("  VENDOR_13\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_14)
        LOGD("  VENDOR_14\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_15)
        LOGD("  VENDOR_15\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_16)
        LOGD("  VENDOR_16\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_17)
        LOGD("  VENDOR_17\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_18)
        LOGD("  VENDOR_18\n");

    if (usage & AHARDWAREBUFFER_USAGE_VENDOR_19)
        LOGD("  VENDOR_19\n");

    LOGD("===");
}

JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_AHBImage_hardwareBufferFromSocket(
        JNIEnv *env, jobject obj, jint fd)
{
    jclass cls = (*env)->GetObjectClass(env, obj);
    if (cls == NULL) {
        LOGE("Failed to get Java class reference\n");
        return 0;
    }

    jmethodID setStride = (*env)->GetMethodID(env, cls, "setStride", "(S)V");
    if (setStride == NULL) {
        LOGE("Failed to get setStride method ID\n");
        return 0;
    }

    uint8_t ready = 1;
    if (write((int)fd, &ready, 1) != 1) {
        LOGE("nativeHardwareBufferFromSocket: write handshake failed");
        return 0;
    }
    AHardwareBuffer *ahb = NULL;
    if (AHardwareBuffer_recvHandleFromUnixSocket((int)fd, &ahb) != 0 || !ahb) {
        LOGE("nativeHardwareBufferFromSocket: recvHandle failed");
        return 0;
    }

    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(ahb, &desc);

    LOGD("RemoteAHB: format=%u width=%u height=%u layers=%u\n",
         desc.format,
         desc.width,
         desc.height,
         desc.layers);

    dump_ahb_usage(desc.usage);

    if (!valid_pixel_buffer(&desc)) {
        LOGE("RemoteAHB: invalid format=%u %ux%u stride=%u", desc.format, desc.width, desc.height, desc.stride);
        AHardwareBuffer_release(ahb);
        return 0;
    }

    // Set Stride to AHBImage
    (*env)->CallVoidMethod(env, obj, setStride, (jshort)desc.stride);
    if ((*env)->ExceptionCheck(env)) {
        AHardwareBuffer_release(ahb);
        return 0;
    }

    LOGD("RemoteAHB: (value=%u)", desc.format);
    return (jlong)(uintptr_t)ahb;
}

/* The X server writes B,G,R,A bytes; an RGBA_8888 slot wants R,G,B,A. */
static void copy_row_swap_rb(uint32_t *dst, const uint32_t *src, size_t count)
{
    for (size_t i = 0; i < count; i++) {
        uint32_t p = src[i];
        dst[i] = (p & 0xff00ff00u) | ((p & 0x00ff0000u) >> 16) | ((p & 0x000000ffu) << 16);
    }
}

JNIEXPORT jboolean JNICALL
Java_com_winlator_renderer_AHBImage_copyHardwareBuffer(
        JNIEnv *env, jobject obj, jlong srcPtr, jlong dstPtr,
        jshort width, jshort height, jint waitFence, jboolean swapRB, jintArray fenceOut)
{
    (void)obj;
    AHardwareBuffer *srcAhb = (AHardwareBuffer *)(uintptr_t)srcPtr;
    AHardwareBuffer *dstAhb = (AHardwareBuffer *)(uintptr_t)dstPtr;
    if (!srcAhb || !dstAhb || srcAhb == dstAhb || width <= 0 || height <= 0 ||
        !fenceOut || (*env)->GetArrayLength(env, fenceOut) < 1) return JNI_FALSE;

    // Borrow the slot fence. Java retains it on failure, including a failed source lock.
    if (waitFence >= 0) {
        struct pollfd pfd = {.fd = waitFence, .events = POLLIN};
        int ready;
        do { ready = poll(&pfd, 1, -1); } while (ready < 0 && errno == EINTR);
        if (ready <= 0 || !(pfd.revents & POLLIN)) return JNI_FALSE;
    }

    void *srcAddrVoid = NULL;
    int srcLockResult = AHardwareBuffer_lock(srcAhb, AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN, -1, NULL, &srcAddrVoid);
    if (srcLockResult != 0 || srcAddrVoid == NULL) {
        LOGE("nativeCopyHardwareBuffer: src lock failed: %d", srcLockResult);
        if (srcLockResult == 0) AHardwareBuffer_unlock(srcAhb, NULL);
        return JNI_FALSE;
    }

    int32_t unlockFence = -1;
    void *dstAddrVoid = NULL;
    int lockResult = AHardwareBuffer_lock(dstAhb, AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN, -1, NULL, &dstAddrVoid);
    if (lockResult != 0 || dstAddrVoid == NULL) {
        LOGE("nativeCopyHardwareBuffer: dst lock failed: %d", lockResult);
        if (lockResult == 0) AHardwareBuffer_unlock(dstAhb, NULL);
        AHardwareBuffer_unlock(srcAhb, NULL);
        return JNI_FALSE;
    }

    AHardwareBuffer_Desc srcDesc;
    AHardwareBuffer_Desc dstDesc;
    memset(&srcDesc, 0, sizeof(srcDesc));
    memset(&dstDesc, 0, sizeof(dstDesc));
    AHardwareBuffer_describe(srcAhb, &srcDesc);
    AHardwareBuffer_describe(dstAhb, &dstDesc);

    const uint32_t srcStride = srcDesc.stride;
    const uint32_t dstStride = dstDesc.stride;
    if (!valid_pixel_buffer(&srcDesc) || !valid_pixel_buffer(&dstDesc) ||
        (uint32_t)width > srcDesc.width || (uint32_t)height > srcDesc.height ||
        (uint32_t)width > dstDesc.width || (uint32_t)height > dstDesc.height) {
        LOGE("nativeCopyHardwareBuffer: invalid dimensions/stride");
        AHardwareBuffer_unlock(dstAhb, NULL);
        AHardwareBuffer_unlock(srcAhb, NULL);
        return JNI_FALSE;
    }

    const uint32_t* srcAddr = (const uint32_t*)srcAddrVoid;
    uint32_t* dstAddr = (uint32_t*)dstAddrVoid;
    if (swapRB) {
        if ((uint32_t)width == srcStride && (uint32_t)width == dstStride) {
            copy_row_swap_rb(dstAddr, srcAddr, (size_t)width * (size_t)height);
        } else {
            for (int y = 0; y < height; y++) {
                copy_row_swap_rb(dstAddr + (size_t)y * dstStride,
                                 srcAddr + (size_t)y * srcStride,
                                 (size_t)width);
            }
        }
    } else if ((uint32_t)width == srcStride && (uint32_t)width == dstStride) {
        memcpy(dstAddr, srcAddr, (size_t)width * (size_t)height * 4);
    } else {
        for (int y = 0; y < height; y++) {
            memcpy(dstAddr + (size_t)y * dstStride,
                   srcAddr + (size_t)y * srcStride,
                   (size_t)width * 4);
        }
    }

    if (AHardwareBuffer_unlock(srcAhb, NULL) != 0) {
        AHardwareBuffer_unlock(dstAhb, NULL);
        return JNI_FALSE;
    }
    const int unlockResult = AHardwareBuffer_unlock(dstAhb, &unlockFence);
    if (unlockResult != 0) {
        LOGE("nativeCopyHardwareBuffer: unlock failed: %d", unlockResult);
        if (unlockFence >= 0) close(unlockFence);
        return JNI_FALSE;
    }

    (*env)->SetIntArrayRegion(env, fenceOut, 0, 1, &unlockFence);
    if ((*env)->ExceptionCheck(env)) {
        if (unlockFence >= 0) close(unlockFence);
        return JNI_FALSE;
    }
    return JNI_TRUE;
}

JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_AHBImage_createHardwareBuffer(
        JNIEnv *env, jobject obj, jshort width, jshort height, jboolean rgba)
{
    (void)env;
    (void)obj;
    if (width <= 0 || height <= 0) {
        LOGE("nativeCreateHardwareBuffer: invalid dimensions %d x %d", width, height);
        return 0;
    }

    AHardwareBuffer_Desc desc;
    memset(&desc, 0, sizeof(desc));
    desc.width  = (uint32_t)width;
    desc.height = (uint32_t)height;
    desc.layers = 1;
    desc.format = rgba ? AHARDWAREBUFFER_FORMAT_R8G8B8A8_UNORM : HAL_PIXEL_FORMAT_BGRA_8888;
    desc.usage  = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE
                  | AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN
                  | AHARDWAREBUFFER_USAGE_GPU_COLOR_OUTPUT
                  | AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN
                  | AHARDWAREBUFFER_USAGE_COMPOSER_OVERLAY;

    AHardwareBuffer *ahb = NULL;
    if (AHardwareBuffer_allocate(&desc, &ahb) != 0) {
        LOGE("nativeCreateHardwareBuffer: alloc failed (%u x %u)", desc.width, desc.height);
        return 0;
    }
    LOGD("nativeCreateHardwareBuffer: %u x %u -> %p", desc.width, desc.height, (void*)ahb);

    AHardwareBuffer_Desc rdesc;
    AHardwareBuffer_describe(ahb, &rdesc);

    if (!valid_pixel_buffer(&rdesc)) {
        LOGE("nativeCreateHardwareBuffer: invalid stride/dimensions %ux%u stride=%u",
             rdesc.width, rdesc.height, rdesc.stride);
        AHardwareBuffer_release(ahb);
        return 0;
    }

    LOGD("LocalAHB: format=%u width=%u height=%u layers=%u\n",
         rdesc.format,
         rdesc.width,
         rdesc.height,
         rdesc.layers);

    dump_ahb_usage(rdesc.usage);
    return (jlong)(uintptr_t)ahb;
}

JNIEXPORT void JNICALL
Java_com_winlator_renderer_AHBImage_acquireHardwareBuffer(UNUSED_JNI_ARGS, jlong ptr)
{
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (ahb) {
        AHardwareBuffer_acquire(ahb);
    }
}

JNIEXPORT void JNICALL
Java_com_winlator_renderer_AHBImage_destroyHardwareBuffer(UNUSED_JNI_ARGS, jlong ptr)
{
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (ahb) {
        LOGD("nativeDestroyHardwareBuffer: %p", (void*)ahb);
        AHardwareBuffer_release(ahb);
    }
}

JNIEXPORT jint JNICALL
Java_com_winlator_renderer_AHBImage_unlockHardwareBuffer(UNUSED_JNI_ARGS, jlong ptr)
{
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (!ahb) return -1;

    int result = AHardwareBuffer_unlock(ahb, NULL);
    if (result != 0) {
        LOGE("nativeUnlockHardwareBuffer: unlock failed: %d", result);
    }
    return -1;
}

JNIEXPORT jobject JNICALL
Java_com_winlator_renderer_AHBImage_lockHardwareBuffer(
        JNIEnv *env, jobject obj, jlong ptr, jint accessMode)
{
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)(uintptr_t)ptr;
    if (!hardwareBuffer) {
        LOGE("Invalid AHardwareBuffer pointer\n");
        return NULL;
    }

    if ((accessMode & ~(AHB_IMAGE_LOCK_READ | AHB_IMAGE_LOCK_WRITE)) != 0 || accessMode == 0) {
        LOGE("Invalid AHardwareBuffer access mode: %d\n", accessMode);
        return NULL;
    }

    uint64_t usage = 0;
    if (accessMode & AHB_IMAGE_LOCK_READ) usage |= AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN;
    if (accessMode & AHB_IMAGE_LOCK_WRITE) usage |= AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;

    void *virtualAddr = NULL;
    int result = AHardwareBuffer_lock(hardwareBuffer, usage, -1, NULL, &virtualAddr);
    if (result != 0 || !virtualAddr) {
        if (result == 0) AHardwareBuffer_unlock(hardwareBuffer, NULL);
        LOGE("Failed to lock AHardwareBuffer (usage=0x%" PRIx64 ")\n", usage);
        return NULL;
    }

    AHardwareBuffer_Desc buffDesc;
    memset(&buffDesc, 0, sizeof(buffDesc));
    AHardwareBuffer_describe(hardwareBuffer, &buffDesc);
    if (!valid_pixel_buffer(&buffDesc)) {
        LOGE("Invalid AHardwareBuffer format/dimensions/stride\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    jclass cls = (*env)->GetObjectClass(env, obj);
    if (cls == NULL) {
        LOGE("Failed to get Java class reference\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    jmethodID setStride = (*env)->GetMethodID(env, cls, "setStride", "(S)V");
    (*env)->DeleteLocalRef(env, cls);
    if (setStride == NULL) {
        LOGE("Failed to get setStride method ID\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }
    (*env)->CallVoidMethod(env, obj, setStride, (jshort)buffDesc.stride);
    if ((*env)->ExceptionCheck(env)) {
        LOGE("Exception raised while calling setStride\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    jlong size = (jlong)buffDesc.stride * (jlong)buffDesc.height * 4;
    jobject buffer = (*env)->NewDirectByteBuffer(env, virtualAddr, size);
    if (buffer == NULL || (*env)->ExceptionCheck(env)) {
        LOGE("Failed to create Java ByteBuffer\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    return buffer;
}

JNIEXPORT jshort JNICALL
Java_com_winlator_renderer_AHBImage_getStride(
        JNIEnv *env, jobject obj, jlong ptr)
{
    (void)env;
    (void)obj;
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (!ahb) return -1;

    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(ahb, &desc);
    return (jshort)desc.stride;
}

JNIEXPORT jshort JNICALL
Java_com_winlator_renderer_AHBImage_nativeGetWidth(UNUSED_JNI_ARGS, jlong ptr)
{
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (!ahb) return -1;

    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(ahb, &desc);
    return (jshort)desc.width;
}

JNIEXPORT jshort JNICALL
Java_com_winlator_renderer_AHBImage_nativeGetHeight(UNUSED_JNI_ARGS, jlong ptr)
{
    AHardwareBuffer *ahb = (AHardwareBuffer *)(uintptr_t)ptr;
    if (!ahb) return -1;

    AHardwareBuffer_Desc desc;
    AHardwareBuffer_describe(ahb, &desc);
    return (jshort)desc.height;
}

JNIEXPORT void JNICALL
Java_com_winlator_renderer_AHBImage_nativeCloseFd(UNUSED_JNI_ARGS, jint fd) {
    if (fd >= 0) close(fd);
}
