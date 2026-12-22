package com.winlator.renderer;

import androidx.annotation.Keep;
import com.winlator.xserver.Drawable;
import java.nio.ByteBuffer;
import java.util.Locale;
import java.util.concurrent.locks.ReentrantLock;

public class GPUImage extends NativeTexture {
    public static final int READ = 1;
    public static final int WRITE = 2;
    // One lock for every CPU mapping of every GPUImage: X threads can hold several images at once
    // (CopyArea, cursors), and destroy() must wait for any open mapping.
    private static final ReentrantLock cpuAccess = new ReentrantLock();
    // PowerVR is not I/O-coherent: a mapping kept across GPU writes reads stale cache lines there, so
    // its pixels are mapped for each access only. Other GPUs keep one mapping, which costs nothing per frame.
    private static volatile boolean scopedCpuAccess;
    private long hardwareBufferPtr;
    private long imageKHRPtr;
    private ByteBuffer mappedData;
    private int mappedAccess;
    private int lockDepth;
    private short stride;
    private static boolean supported = false;

    static {
        System.loadLibrary("extras");
    }

    public GPUImage(short width, short height) {
        hardwareBufferPtr = createHardwareBuffer(width, height);
        if (hardwareBufferPtr == 0) System.err.println("Error: Failed to create hardware buffer");
    }

    public GPUImage(int socketFd) {
        hardwareBufferPtr = hardwareBufferFromSocket(socketFd);
        if (hardwareBufferPtr == 0) System.err.println("Error: Failed to create hardware buffer");
    }

    @Override
    public void allocateTexture(short width, short height, ByteBuffer data) {
        if (isAllocated()) return;
        super.allocateTexture(width, height, null);
        if (hardwareBufferPtr != 0) {
            imageKHRPtr = createImageKHR(hardwareBufferPtr, textureId);
            if (imageKHRPtr == 0) {
                System.err.println("Error: Failed to create EGL image");
                cpuAccess.lock();
                try {
                    unmap();
                    destroyHardwareBuffer(hardwareBufferPtr);
                    hardwareBufferPtr = 0;
                }
                finally {
                    cpuAccess.unlock();
                }
            }
        }
    }

    @Override
    public void updateFromDrawable(Drawable drawable) {
        if (!isAllocated()) allocateTexture(drawable.width, drawable.height, null);
        needsUpdate = false;
    }

    public short getStride() {
        return stride;
    }

    @Keep
    private void setStride(short stride) {
        this.stride = stride;
    }

    /** Read and write the pixels between {@link #lockPixels} and {@link #unlockPixels} only. */
    @Override
    public ByteBuffer getVirtualData() {
        return null;
    }

    /**
     * Maps the pixels for CPU access (READ, WRITE or both). Returns null if they cannot be mapped.
     * Every call must be followed by {@link #unlockPixels}, also when it returns null. A nested call
     * on the same image returns the open mapping when it covers the requested access, else null.
     */
    public ByteBuffer lockPixels(int access) {
        cpuAccess.lock();
        if (++lockDepth > 1 || mappedData != null) return (access & ~mappedAccess) == 0 ? mappedData : null;
        if (hardwareBufferPtr != 0) {
            mappedData = lockHardwareBuffer(hardwareBufferPtr, scopedCpuAccess ? access : WRITE);
            mappedAccess = mappedData == null ? 0 : scopedCpuAccess ? access : READ | WRITE;
        }
        return mappedData;
    }

    public void unlockPixels() {
        try {
            if (--lockDepth == 0 && scopedCpuAccess) unmap();
        }
        finally {
            cpuAccess.unlock();
        }
    }

    private void unmap() {
        if (mappedData == null) return;
        unlockHardwareBuffer(hardwareBufferPtr);
        mappedData = null;
        mappedAccess = 0;
    }

    public static void configureCpuAccess(String gpuRenderer) {
        scopedCpuAccess = gpuRenderer != null && gpuRenderer.toLowerCase(Locale.ROOT).contains("powervr");
    }

    @Override
    public void destroy() {
        cpuAccess.lock();
        try {
            if (imageKHRPtr != 0) {
                destroyImageKHR(imageKHRPtr);
                imageKHRPtr = 0;
            }
            if (hardwareBufferPtr != 0) {
                unmap();
                destroyHardwareBuffer(hardwareBufferPtr);
                hardwareBufferPtr = 0;
            }
        }
        finally {
            cpuAccess.unlock();
        }
        super.destroy();
    }

    public static boolean isSupported() {
        return supported;
    }

    public static void checkIsSupported() {
        final short size = 8;
        GPUImage gpuImage = new GPUImage(size, size);
        gpuImage.allocateTexture(size, size, null);
        boolean mapped;
        try {
            mapped = gpuImage.lockPixels(READ | WRITE) != null;
        }
        finally {
            gpuImage.unlockPixels();
        }
        supported = gpuImage.hardwareBufferPtr != 0 && gpuImage.imageKHRPtr != 0 && mapped;
        gpuImage.destroy();
    }

    public long getHardwareBufferPtr() {
        return this.hardwareBufferPtr;
    }

    private native long hardwareBufferFromSocket(int fd);

    private native long createHardwareBuffer(short width, short height);

    private native void destroyHardwareBuffer(long hardwareBufferPtr);

    private native ByteBuffer lockHardwareBuffer(long hardwareBufferPtr, int access);

    private native int unlockHardwareBuffer(long hardwareBufferPtr);

    private native long createImageKHR(long hardwareBufferPtr, int textureId);

    private native void destroyImageKHR(long imageKHRPtr);
}
