package com.winlator.renderer;

import androidx.annotation.Keep;
import com.winlator.xserver.Drawable;
import java.nio.ByteBuffer;

public class GPUImage extends NativeTexture {
    private long hardwareBufferPtr;
    private long imageKHRPtr;
    private volatile short stride;
    private static boolean supported = false;

    static {
        System.loadLibrary("extras");
    }

    public GPUImage(short width, short height) {
        hardwareBufferPtr = createScopedBuffer(width, height);
        if (hardwareBufferPtr == 0) {
            System.err.println("Error: Failed to create hardware buffer");
        }
    }

    public GPUImage(int socketFd) {
        hardwareBufferPtr = hardwareBufferFromSocket(socketFd);
        if (hardwareBufferPtr == 0) {
            System.err.println("Error: Failed to create hardware buffer");
        }
    }

    @Override
    protected long acquireBufferRef() {
        synchronized (stateLock) {
            if (hardwareBufferPtr == 0) return 0;
            acquireHardwareBuffer(hardwareBufferPtr);
            return hardwareBufferPtr;
        }
    }

    @Override
    protected void nativeReleaseHardwareBuffer(long ptr) {
        releaseScopedBuffer(ptr);
    }

    @Override
    protected ByteBuffer nativeLockHardwareBuffer(long ptr, int accessMode) {
        return lockScopedBuffer(ptr, accessMode);
    }

    @Override
    protected void nativeUnlockHardwareBuffer(long ptr) {
        unlockHardwareBuffer(ptr);
    }

    @Override
    public void allocateTexture(short width, short height, ByteBuffer data) {
        if (isAllocated()) return;
        super.allocateTexture(width, height, null);
        long ref = acquireBufferRef();
        if (ref != 0) {
            long imgPtr = 0;
            try {
                imgPtr = createScopedImageKHR(ref, textureId);
            } finally {
                releaseScopedBuffer(ref);
            }
            if (imgPtr != 0) {
                synchronized (stateLock) {
                    if (hardwareBufferPtr != 0) {
                        imageKHRPtr = imgPtr;
                    } else {
                        destroyScopedImageKHR(imgPtr);
                    }
                }
            } else {
                System.err.println("Error: Failed to create EGL image");
                long toRelease;
                synchronized (stateLock) {
                    toRelease = hardwareBufferPtr;
                    hardwareBufferPtr = 0;
                }
                if (toRelease != 0) releaseScopedBuffer(toRelease);
            }
        }
    }

    @Override
    public void updateFromDrawable(Drawable drawable) {
        if (!isAllocated()) allocateTexture(drawable.width, drawable.height, null);
        needsUpdate = false;
    }

    @Override
    public boolean isValid() {
        synchronized (stateLock) {
            return hardwareBufferPtr != 0 && stride > 0;
        }
    }

    @Override
    public short getStride() {
        return stride;
    }

    @Keep
    private void setStride(short stride) {
        this.stride = stride;
    }

    @Override
    public void destroy() {
        long imgPtr;
        long bufPtr;
        synchronized (stateLock) {
            imgPtr = imageKHRPtr;
            imageKHRPtr = 0;
            bufPtr = hardwareBufferPtr;
            hardwareBufferPtr = 0;
        }
        if (imgPtr != 0) {
            destroyScopedImageKHR(imgPtr);
        }
        if (bufPtr != 0) {
            releaseScopedBuffer(bufPtr);
        }
        super.destroy();
    }

    public static boolean isSupported() {
        return supported;
    }

    public static void checkIsSupported() {
        final short size = 8;
        GPUImage gpuImage = new GPUImage(size, size);
        try {
            gpuImage.allocateTexture(size, size, null);
            boolean lockOk = false;
            if (gpuImage.hardwareBufferPtr != 0 && gpuImage.imageKHRPtr != 0) {
                try (BufferLock lock = gpuImage.lock(LOCK_WRITE)) {
                    lockOk = lock != null && lock.data != null && lock.stride > 0;
                }
            }
            supported = gpuImage.hardwareBufferPtr != 0 && gpuImage.imageKHRPtr != 0 && lockOk;
        } finally {
            gpuImage.destroy();
        }
    }

    public long getHardwareBufferPtr() {
        synchronized (stateLock) {
            return this.hardwareBufferPtr;
        }
    }

    private native long hardwareBufferFromSocket(int fd);

    // Avoid legacy GPUImage JNI symbols also exported by libwinlator_11.
    private native long createScopedBuffer(short width, short height);

    private static native void acquireHardwareBuffer(long hardwareBufferPtr);

    private static native void releaseScopedBuffer(long hardwareBufferPtr);

    private native ByteBuffer lockScopedBuffer(long hardwareBufferPtr, int accessMode);

    private static native int unlockHardwareBuffer(long hardwareBufferPtr);

    private native long createScopedImageKHR(long hardwareBufferPtr, int textureId);

    private static native void destroyScopedImageKHR(long imageKHRPtr);
}
