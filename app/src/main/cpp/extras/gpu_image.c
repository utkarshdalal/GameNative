#include <android/log.h>
#include <android/hardware_buffer.h>
#include <android/native_window.h>

#define EGL_EGLEXT_PROTOTYPES
#define GL_GLEXT_PROTOTYPES

#include <EGL/egl.h>
#include <EGL/eglext.h>
#include <GLES2/gl2.h>
#include <GLES2/gl2ext.h>
#include <jni.h>
#include <limits.h>
#include <stdint.h>
#include <unistd.h>
#include <string.h>

#define LOG_TAG "System.out"
#define printf(...) __android_log_print(ANDROID_LOG_DEBUG, LOG_TAG, __VA_ARGS__)
#include "../ahb_pixels.h"
#define GPU_IMAGE_LOCK_READ 1
#define GPU_IMAGE_LOCK_WRITE 2

static int describeAndSetStride(JNIEnv *env, jobject obj, AHardwareBuffer *hardwareBuffer, AHardwareBuffer_Desc *outDesc) {
    AHardwareBuffer_Desc buffDesc;
    memset(&buffDesc, 0, sizeof(buffDesc));
    AHardwareBuffer_describe(hardwareBuffer, &buffDesc);

    if (!valid_pixel_buffer(&buffDesc)) {
        printf("Invalid AHardwareBuffer format=%u %ux%u stride=%u\n",
               buffDesc.format, buffDesc.width, buffDesc.height, buffDesc.stride);
        return -1;
    }

    jclass cls = (*env)->GetObjectClass(env, obj);
    if (cls == NULL) {
        printf("Failed to get Java class reference\n");
        return -1;
    }

    jmethodID setStride = (*env)->GetMethodID(env, cls, "setStride", "(S)V");
    (*env)->DeleteLocalRef(env, cls);
    if (setStride == NULL) {
        printf("Failed to get setStride method ID\n");
        return -1;
    }

    (*env)->CallVoidMethod(env, obj, setStride, (jshort)buffDesc.stride);
    if ((*env)->ExceptionCheck(env)) {
        printf("Exception raised while calling setStride\n");
        return -1;
    }

    if (outDesc) *outDesc = buffDesc;
    return 0;
}

// Function to create an EGL image from a hardware buffer
EGLImageKHR createImageKHR(AHardwareBuffer* hardwareBuffer, int textureId) {
    if (!hardwareBuffer) {
        printf("createImageKHR: Invalid AHardwareBuffer pointer\n");
        return NULL;
    }

    const EGLint attribList[] = {EGL_IMAGE_PRESERVED_KHR, EGL_TRUE, EGL_NONE};
    AHardwareBuffer_acquire(hardwareBuffer);

    EGLClientBuffer clientBuffer = eglGetNativeClientBufferANDROID(hardwareBuffer);
    if (!clientBuffer) {
        printf("Failed to get native client buffer\n");
        AHardwareBuffer_release(hardwareBuffer);
        return NULL;
    }

    EGLDisplay eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
    if (eglDisplay == EGL_NO_DISPLAY) {
        printf("Invalid EGLDisplay\n");
        AHardwareBuffer_release(hardwareBuffer);
        return NULL;
    }

    EGLImageKHR imageKHR = eglCreateImageKHR(eglDisplay, EGL_NO_CONTEXT, EGL_NATIVE_BUFFER_ANDROID, clientBuffer, attribList);
    if (!imageKHR) {
        printf("Failed to create EGLImageKHR\n");
        AHardwareBuffer_release(hardwareBuffer);
        return NULL;
    }

    glBindTexture(GL_TEXTURE_2D, textureId);
    if (glGetError() != GL_NO_ERROR) {
        printf("Failed to bind texture\n");
        eglDestroyImageKHR(eglDisplay, imageKHR);
        AHardwareBuffer_release(hardwareBuffer);
        return NULL;
    }

    glEGLImageTargetTexture2DOES(GL_TEXTURE_2D, imageKHR);
    if (glGetError() != GL_NO_ERROR) {
        printf("Failed to bind EGLImage to texture\n");
        eglDestroyImageKHR(eglDisplay, imageKHR);
        AHardwareBuffer_release(hardwareBuffer);
        return NULL;
    }

    glBindTexture(GL_TEXTURE_2D, 0);
    AHardwareBuffer_release(hardwareBuffer);
    return imageKHR;
}

// Function to create a hardware buffer
AHardwareBuffer* createHardwareBuffer(int width, int height) {
    if (width <= 0 || height <= 0) {
        printf("Invalid AHardwareBuffer dimensions: %dx%d\n", width, height);
        return NULL;
    }

    AHardwareBuffer_Desc buffDesc = {};
    buffDesc.width = width;
    buffDesc.height = height;
    buffDesc.layers = 1;
    buffDesc.usage = AHARDWAREBUFFER_USAGE_GPU_SAMPLED_IMAGE |
                     AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN |
                     AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;
    buffDesc.format = HAL_PIXEL_FORMAT_BGRA_8888;

    AHardwareBuffer *hardwareBuffer = NULL;
    if (AHardwareBuffer_allocate(&buffDesc, &hardwareBuffer) != 0) {
        printf("Failed to allocate AHardwareBuffer\n");
        return NULL;
    }

    return hardwareBuffer;
}

// JNI method to extract a hardware buffer from a socketpair
JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_hardwareBufferFromSocket(JNIEnv *env, jobject obj, jint fd) {
    AHardwareBuffer *ahb = NULL;
    uint8_t buf = 1;

    if ((write(fd, &buf, 1)) == -1) {
        printf("Failed to write data to socketpair\n");
        return 0;
    }

    if ((AHardwareBuffer_recvHandleFromUnixSocket(fd, &ahb)) != 0 || ahb == NULL) {
        printf("Failed to extract hardware buffer from socketpair\n");
        return 0;
    }

    if (describeAndSetStride(env, obj, ahb, NULL) != 0) {
        AHardwareBuffer_release(ahb);
        return 0;
    }

    return (jlong)ahb;
}

// JNI method to create a hardware buffer
JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_createScopedBuffer(JNIEnv *env, jobject obj, jshort width, jshort height) {
    AHardwareBuffer *buffer = createHardwareBuffer(width, height);
    if (!buffer) {
        printf("Failed to create hardware buffer\n");
        return 0;
    }

    if (describeAndSetStride(env, obj, buffer, NULL) != 0) {
        AHardwareBuffer_release(buffer);
        return 0;
    }

    return (jlong)buffer;
}

// JNI method to create an EGL image
JNIEXPORT jlong JNICALL
Java_com_winlator_renderer_GPUImage_createScopedImageKHR(JNIEnv *env, jobject obj, jlong hardwareBufferPtr, jint textureId) {
    (void)env;
    (void)obj;
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (!hardwareBuffer) {
        printf("Invalid AHardwareBuffer pointer\n");
        return 0;
    }
    return (jlong)createImageKHR(hardwareBuffer, textureId);
}

// JNI method to acquire an extra reference to a hardware buffer
JNIEXPORT void JNICALL
Java_com_winlator_renderer_GPUImage_acquireHardwareBuffer(JNIEnv *env, jclass obj, jlong hardwareBufferPtr) {
    (void)env;
    (void)obj;
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (hardwareBuffer) {
        AHardwareBuffer_acquire(hardwareBuffer);
    }
}

// JNI method to destroy/release a hardware buffer reference (must not double-unlock)
JNIEXPORT void JNICALL
Java_com_winlator_renderer_GPUImage_releaseScopedBuffer(JNIEnv *env, jclass obj, jlong hardwareBufferPtr) {
    (void)env;
    (void)obj;
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (hardwareBuffer) {
        AHardwareBuffer_release(hardwareBuffer);
    }
}

// JNI method to lock a hardware buffer for a scoped CPU operation
JNIEXPORT jobject JNICALL
Java_com_winlator_renderer_GPUImage_lockScopedBuffer(JNIEnv *env, jobject obj, jlong hardwareBufferPtr, jint accessMode) {
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (!hardwareBuffer) {
        printf("Invalid AHardwareBuffer pointer\n");
        return NULL;
    }

    if ((accessMode & ~(GPU_IMAGE_LOCK_READ | GPU_IMAGE_LOCK_WRITE)) != 0 || accessMode == 0) {
        printf("Invalid AHardwareBuffer access mode: %d\n", accessMode);
        return NULL;
    }

    uint64_t usage = 0;
    if (accessMode & GPU_IMAGE_LOCK_READ) usage |= AHARDWAREBUFFER_USAGE_CPU_READ_OFTEN;
    if (accessMode & GPU_IMAGE_LOCK_WRITE) usage |= AHARDWAREBUFFER_USAGE_CPU_WRITE_OFTEN;

    void *virtualAddr = NULL;
    int result = AHardwareBuffer_lock(hardwareBuffer, usage, -1, NULL, &virtualAddr);
    if (result != 0 || !virtualAddr) {
        if (result == 0) AHardwareBuffer_unlock(hardwareBuffer, NULL);
        printf("Failed to lock AHardwareBuffer (usage=0x%llx)\n", (unsigned long long)usage);
        return NULL;
    }

    AHardwareBuffer_Desc buffDesc;
    if (describeAndSetStride(env, obj, hardwareBuffer, &buffDesc) != 0) {
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    jlong size = (jlong)buffDesc.stride * (jlong)buffDesc.height * 4;
    jobject buffer = (*env)->NewDirectByteBuffer(env, virtualAddr, size);
    if (buffer == NULL || (*env)->ExceptionCheck(env)) {
        printf("Failed to create Java ByteBuffer\n");
        AHardwareBuffer_unlock(hardwareBuffer, NULL);
        return NULL;
    }

    return buffer;
}

// JNI method to unlock a hardware buffer synchronously so CPU reads/writes complete before return
JNIEXPORT jint JNICALL
Java_com_winlator_renderer_GPUImage_unlockHardwareBuffer(JNIEnv *env, jclass obj, jlong hardwareBufferPtr) {
    (void)env;
    (void)obj;
    AHardwareBuffer* hardwareBuffer = (AHardwareBuffer*)hardwareBufferPtr;
    if (hardwareBuffer) {
        if (AHardwareBuffer_unlock(hardwareBuffer, NULL) != 0) {
            printf("Failed to unlock AHardwareBuffer\n");
        }
    }
    return -1;
}

// JNI method to destroy an EGL image
JNIEXPORT void JNICALL
Java_com_winlator_renderer_GPUImage_destroyScopedImageKHR(JNIEnv *env, jclass obj, jlong imageKHRPtr) {
    (void)env;
    (void)obj;
    EGLImageKHR imageKHR = (EGLImageKHR)imageKHRPtr;
    if (imageKHR) {
        EGLDisplay eglDisplay = eglGetDisplay(EGL_DEFAULT_DISPLAY);
        eglDestroyImageKHR(eglDisplay, imageKHR);
    }
}
