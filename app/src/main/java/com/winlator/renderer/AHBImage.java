package com.winlator.renderer;

import androidx.annotation.Keep;

import java.lang.ref.WeakReference;
import java.nio.ByteBuffer;

public class AHBImage extends NativeTexture {
    private long hardwareBufferPtr;
    private volatile short stride;
    private int width = -1;
    private int height = -1;
    private final int[] swapchainFences = {-1, -1, -1};
    private final boolean[] swapchainInFlight = new boolean[3];
    private final int[] acquireFence = new int[1];
    private final long[] swapchainAhbs = new long[3];
    private int swapchainIndex = 0;
    private boolean destroyed = false;
    private boolean pendingRetry = false;
    private WeakReference<ASurfaceRenderer> pendingRetryRenderer = null;
    private int pendingRetryWindowId = -1;
    private long preparedRendererGeneration = -1;
    private static boolean supported = false;
    /**
     * Scan-out layout of the CPU swapchain slots handed to SurfaceFlinger, the same rule the gndrm daemon
     * applies to its pool: RGBA_8888 where the render engine cannot wrap a BGRA_8888 buffer (Android 16 on
     * Skia GLES aborts surfaceflinger on one), BGRA_8888 elsewhere. The X server keeps writing B,G,R,A bytes
     * into the front buffer; an RGBA slot gets them swapped on the copy.
     */
    private static volatile boolean cpuScanoutRgba = false;
    private final boolean scanoutRgba;

    /** Set before a session's first drawable: every AHBImage created afterwards follows it. */
    public static void setCpuScanoutRgba(boolean rgba) {
        cpuScanoutRgba = rgba;
    }

    public static boolean isCpuScanoutRgba() {
        return cpuScanoutRgba;
    }

    /** Whether this image's scan-out slots are RGBA_8888 with R,G,B,A bytes (no conversion needed). */
    public boolean isScanoutRgba() {
        return scanoutRgba;
    }

    static {
        System.loadLibrary("ahbimage");
    }

    public AHBImage(short width, short height) {
        scanoutRgba = cpuScanoutRgba;
        // The front buffer is only ever CPU-written and read back; its declared format does not matter.
        hardwareBufferPtr = createHardwareBuffer(width, height, false);
        if (hardwareBufferPtr == 0) {
            System.err.println("Error: Failed to create hardware buffer");
            return;
        }

        this.width = nativeGetWidth(hardwareBufferPtr);
        this.height = nativeGetHeight(hardwareBufferPtr);
        this.stride = getStride(hardwareBufferPtr);
        if (this.width <= 0 || this.height <= 0 || this.stride <= 0) {
            System.err.println("Error: Invalid hardware buffer dimensions/stride");
            destroyHardwareBuffer(hardwareBufferPtr);
            hardwareBufferPtr = 0;
            return;
        }

        boolean swapchainOk = true;
        for (int i = 0; i < swapchainAhbs.length; i++) {
            swapchainAhbs[i] = createHardwareBuffer(width, height, scanoutRgba);
            if (swapchainAhbs[i] == 0) swapchainOk = false;
        }

        if (!swapchainOk) {
            System.err.println("Error: Failed to create CPU scanout swapchain");
            for (int i = 0; i < swapchainAhbs.length; i++) {
                if (swapchainAhbs[i] != 0) {
                    destroyHardwareBuffer(swapchainAhbs[i]);
                    swapchainAhbs[i] = 0;
                }
            }
        }
    }

    public AHBImage(int socketFd) {
        scanoutRgba = false;
        hardwareBufferPtr = hardwareBufferFromSocket(socketFd);
        if (hardwareBufferPtr != 0) {
            width = nativeGetWidth(hardwareBufferPtr);
            height = nativeGetHeight(hardwareBufferPtr);
        } else {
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
        destroyHardwareBuffer(ptr);
    }

    @Override
    protected ByteBuffer nativeLockHardwareBuffer(long ptr, int accessMode) {
        return lockHardwareBuffer(ptr, accessMode);
    }

    @Override
    protected void nativeUnlockHardwareBuffer(long ptr) {
        unlockHardwareBuffer(ptr);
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

    private boolean hasCompleteScanoutSwapchain() {
        for (long ahb : swapchainAhbs) {
            if (ahb == 0) return false;
        }
        return true;
    }

    synchronized void prepareScanoutSources() {
        if (!hasCompleteScanoutSwapchain()) return;

        final long generation = ASurfaceRenderer.getNativeContextGeneration();
        if (generation <= 0) return;
        if (preparedRendererGeneration == generation) return;

        try {
            if (ASurfaceRenderer.nativePrepareCpuSourceBuffers(swapchainAhbs[0], swapchainAhbs[1], swapchainAhbs[2])) {
                preparedRendererGeneration = generation;
            }
        } catch (UnsatisfiedLinkError ignored) {
            // The ASurfaceRenderer native library may not be active.
        }
    }

    private void releaseScanoutSources() {
        if (!hasCompleteScanoutSwapchain()) return;
        try {
            ASurfaceRenderer.nativeReleaseCpuSourceBuffers(
                    swapchainAhbs[0], swapchainAhbs[1], swapchainAhbs[2]);
        } catch (UnsatisfiedLinkError ignored) {
            // The ASurfaceRenderer library/context may already be gone.
        } finally {
            preparedRendererGeneration = -1;
        }
    }

    private void clearPendingRetry() {
        pendingRetry = false;
        pendingRetryRenderer = null;
        pendingRetryWindowId = -1;
    }

    // Serialize with destroy() so the slot stays owned through native submission.
    // On the direct scanout path, SurfaceFlinger's OnComplete returns the release fence
    // and clears swapchainInFlight asynchronously.
    synchronized boolean submitScanout(ASurfaceRenderer renderer, int windowId, boolean convert) {
        if (destroyed || !hasCompleteScanoutSwapchain() || hardwareBufferPtr == 0) return false;
        int slot = -1;
        for (int i = 0; i < swapchainAhbs.length; i++) {
            int candidate = (swapchainIndex + i) % swapchainAhbs.length;
            if (!swapchainInFlight[candidate]) {
                slot = candidate;
                break;
            }
        }
        if (slot < 0) {
            if (renderer != null && windowId >= 0) {
                pendingRetry = true;
                pendingRetryRenderer = new WeakReference<>(renderer);
                pendingRetryWindowId = windowId;
            }
            return false;
        }
        prepareScanoutSources();
        long dst = swapchainAhbs[slot];
        cpuLock.lock();
        try {
            if (!copyHardwareBuffer(hardwareBufferPtr, dst, (short)width, (short)height,
                    swapchainFences[slot], scanoutRgba, acquireFence)) return false;
        } finally {
            cpuLock.unlock();
        }
        clearPendingRetry();
        if (swapchainFences[slot] >= 0) {
            nativeCloseFd(swapchainFences[slot]);
            swapchainFences[slot] = -1;
        }
        swapchainInFlight[slot] = true;
        swapchainIndex = (slot + 1) % swapchainAhbs.length;
        int fence = acquireFence[0];
        acquireFence[0] = -1;
        renderer.nativeSetWindowBuffer(windowId, dst, fence, 0, 0, this, slot, convert);
        return true;
    }

    @Keep
    public void setSwapchainFence(int slot, int fence) {
        ASurfaceRenderer retryRenderer = null;
        int retryWindowId = -1;
        synchronized (this) {
            if (destroyed || slot < 0 || slot >= swapchainFences.length) {
                if (fence >= 0) nativeCloseFd(fence);
                return;
            }

            if (swapchainFences[slot] >= 0) nativeCloseFd(swapchainFences[slot]);
            swapchainFences[slot] = fence;
            swapchainInFlight[slot] = false;
            if (pendingRetry) {
                retryRenderer = pendingRetryRenderer != null ? pendingRetryRenderer.get() : null;
                retryWindowId = pendingRetryWindowId;
                clearPendingRetry();
            }
        }
        // Schedule asynchronously outside this monitor (and without holding
        // Drawable.renderLock) so SurfaceFlinger's OnComplete binder thread never deadlocks.
        if (retryRenderer != null && retryWindowId >= 0) {
            retryRenderer.scheduleScanoutRetry(retryWindowId);
        }
    }

    public int getHeight() { return height; }

    public int getWidth() { return width; }

    @Keep
    private void setStride(short stride) {
        this.stride = stride;
    }

    @Override
    public synchronized void destroy() {
        destroyed = true;
        clearPendingRetry();
        for (int i = 0; i < swapchainFences.length; i++) {
            if (swapchainFences[i] >= 0) {
                nativeCloseFd(swapchainFences[i]);
                swapchainFences[i] = -1;
            }
            swapchainInFlight[i] = false;
        }
        releaseScanoutSources();
        long[] toReleaseSwapchain = new long[swapchainAhbs.length];
        long toReleaseFront;
        synchronized (stateLock) {
            for (int i = 0; i < swapchainAhbs.length; i++) {
                toReleaseSwapchain[i] = swapchainAhbs[i];
                swapchainAhbs[i] = 0;
            }
            toReleaseFront = hardwareBufferPtr;
            hardwareBufferPtr = 0;
        }
        for (long ahb : toReleaseSwapchain) {
            if (ahb != 0) destroyHardwareBuffer(ahb);
        }
        if (toReleaseFront != 0) {
            destroyHardwareBuffer(toReleaseFront);
        }
        super.destroy();
    }

    public static boolean isSupported() {
        return supported;
    }

    public long getHardwareBufferPtr() {
        synchronized (stateLock) {
            return this.hardwareBufferPtr;
        }
    }

    private native long hardwareBufferFromSocket(int fd);

    private native long createHardwareBuffer(short width, short height, boolean rgba);

    private static native void acquireHardwareBuffer(long hardwareBufferPtr);

    private static native void destroyHardwareBuffer(long hardwareBufferPtr);

    private native ByteBuffer lockHardwareBuffer(long hardwareBufferPtr, int accessMode);

    private static native int unlockHardwareBuffer(long hardwareBufferPtr);

    private native boolean copyHardwareBuffer(long srcPtr, long dstPtr, short width, short height,
                                              int waitFence, boolean swapRB, int[] fenceOut);

    private native short getStride(long ptr);

    public static native short nativeGetWidth(long ptr);

    public static native short nativeGetHeight(long ptr);

    private static native void nativeCloseFd(int fd);
}
