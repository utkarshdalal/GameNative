package com.winlator.renderer;

import java.nio.ByteBuffer;
import java.util.concurrent.locks.ReentrantLock;

public abstract class NativeTexture extends Texture {
    public static final int LOCK_READ = 1;
    public static final int LOCK_WRITE = 2;

    protected final Object stateLock = new Object();
    protected final ReentrantLock cpuLock = new ReentrantLock();

    public static final class BufferLock implements AutoCloseable {
        public final ByteBuffer data;
        public final short stride;
        private final NativeTexture owner;
        private long bufferPtr;
        private boolean closed;

        private BufferLock(NativeTexture owner, long bufferPtr, ByteBuffer data, short stride) {
            this.owner = owner;
            this.bufferPtr = bufferPtr;
            this.data = data;
            this.stride = stride;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            try {
                if (bufferPtr != 0) {
                    owner.nativeUnlockHardwareBuffer(bufferPtr);
                }
            } finally {
                long ptr = bufferPtr;
                bufferPtr = 0;
                try {
                    if (ptr != 0) {
                        owner.nativeReleaseHardwareBuffer(ptr);
                    }
                } finally {
                    owner.cpuLock.unlock();
                }
            }
        }
    }

    public static final class MultiBufferLock implements AutoCloseable {
        private final NativeTexture[] owners;
        private final long[] refs;
        private final ByteBuffer[] buffers;
        private final short[] strides;
        private final int count;
        private boolean closed;

        private MultiBufferLock(NativeTexture[] owners, long[] refs, ByteBuffer[] buffers, short[] strides, int count) {
            this.owners = owners;
            this.refs = refs;
            this.buffers = buffers;
            this.strides = strides;
            this.count = count;
        }

        public ByteBuffer bufferFor(NativeTexture image) {
            for (int i = 0; i < count; i++) {
                if (owners[i] == image) return buffers[i];
            }
            return null;
        }

        public short strideFor(NativeTexture image) {
            for (int i = 0; i < count; i++) {
                if (owners[i] == image) return strides[i];
            }
            return 0;
        }

        @Override
        public void close() {
            if (closed) return;
            closed = true;
            closeEntries(owners, refs, buffers, count, count, count);
        }
    }

    private static void closeEntries(NativeTexture[] owners, long[] refs, ByteBuffer[] buffers,
                                     int lockedCount, int acquiredCount, int lockHeldCount) {
        for (int i = lockedCount - 1; i >= 0; i--) {
            if (buffers[i] != null && refs[i] != 0) {
                try {
                    owners[i].nativeUnlockHardwareBuffer(refs[i]);
                } catch (Throwable ignored) {
                } finally {
                    buffers[i] = null;
                }
            }
        }
        for (int i = acquiredCount - 1; i >= 0; i--) {
            if (refs[i] != 0) {
                long ptr = refs[i];
                refs[i] = 0;
                try {
                    owners[i].nativeReleaseHardwareBuffer(ptr);
                } catch (Throwable ignored) {
                }
            }
        }
        for (int i = lockHeldCount - 1; i >= 0; i--) {
            owners[i].cpuLock.unlock();
        }
    }

    /**
     * Acquires scoped CPU locks across NativeTextures (GPUImage and/or AHBImage),
     * coalescing duplicate underlying AHardwareBuffer pointers with combined access
     * flags and ordering lock acquisition by native pointer address to prevent deadlocks.
     */
    public static MultiBufferLock lockMultiple(NativeTexture[] requestedImages, int[] requestedModes) {
        if (requestedImages == null || requestedModes == null || requestedImages.length != requestedModes.length) {
            throw new IllegalArgumentException("Expected one access mode per texture");
        }
        int max = requestedImages.length;
        NativeTexture[] owners = new NativeTexture[max];
        long[] refs = new long[max];
        int[] modes = new int[max];
        int count = 0;

        try {
            for (int i = 0; i < max; i++) {
                NativeTexture img = requestedImages[i];
                if (img == null) continue;
                long ref = img.acquireBufferRef();
                if (ref == 0) {
                    closeEntries(owners, refs, new ByteBuffer[count], 0, count, 0);
                    return null;
                }
                int found = -1;
                for (int j = 0; j < count; j++) {
                    if (refs[j] == ref) {
                        found = j;
                        break;
                    }
                }
                if (found >= 0) {
                    img.nativeReleaseHardwareBuffer(ref);
                    modes[found] |= requestedModes[i];
                } else {
                    owners[count] = img;
                    refs[count] = ref;
                    modes[count] = requestedModes[i];
                    count++;
                }
            }
        } catch (Throwable t) {
            closeEntries(owners, refs, new ByteBuffer[count], 0, count, 0);
            throw t;
        }

        if (count == 0) {
            return new MultiBufferLock(owners, refs, new ByteBuffer[0], new short[0], 0);
        }

        for (int i = 1; i < count; i++) {
            NativeTexture keyImg = owners[i];
            long keyRef = refs[i];
            int keyMode = modes[i];
            int j = i - 1;
            while (j >= 0 && Long.compareUnsigned(refs[j], keyRef) > 0) {
                owners[j + 1] = owners[j];
                refs[j + 1] = refs[j];
                modes[j + 1] = modes[j];
                j--;
            }
            owners[j + 1] = keyImg;
            refs[j + 1] = keyRef;
            modes[j + 1] = keyMode;
        }

        ByteBuffer[] buffers = new ByteBuffer[count];
        short[] strides = new short[count];
        int lockHeldCount = 0;
        int acquiredCount = count;
        int lockedCount = 0;

        try {
            for (int i = 0; i < count; i++) {
                owners[i].cpuLock.lock();
                lockHeldCount++;
            }

            for (int i = 0; i < count; i++) {
                ByteBuffer buf = owners[i].nativeLockHardwareBuffer(refs[i], modes[i]);
                if (buf == null) {
                    closeEntries(owners, refs, buffers, lockedCount, acquiredCount, lockHeldCount);
                    return null;
                }
                buffers[i] = buf;
                strides[i] = owners[i].getStride();
                lockedCount++;
            }

            return new MultiBufferLock(owners, refs, buffers, strides, count);
        } catch (Throwable t) {
            closeEntries(owners, refs, buffers, lockedCount, acquiredCount, lockHeldCount);
            throw t;
        }
    }

    public BufferLock lock(int accessMode) {
        cpuLock.lock();
        long ref = 0;
        boolean locked = false;
        try {
            ref = acquireBufferRef();
            if (ref == 0) {
                cpuLock.unlock();
                return null;
            }
            ByteBuffer buffer = nativeLockHardwareBuffer(ref, accessMode);
            if (buffer == null) {
                nativeReleaseHardwareBuffer(ref);
                cpuLock.unlock();
                return null;
            }
            locked = true;
            return new BufferLock(this, ref, buffer, getStride());
        } catch (Throwable t) {
            if (locked) {
                try {
                    nativeUnlockHardwareBuffer(ref);
                } catch (Throwable ignored) {
                }
            }
            if (ref != 0) {
                try {
                    nativeReleaseHardwareBuffer(ref);
                } catch (Throwable ignored) {
                }
            }
            cpuLock.unlock();
            throw t;
        }
    }

    public abstract short getStride();

    public abstract boolean isValid();

    protected abstract long acquireBufferRef();

    protected abstract void nativeReleaseHardwareBuffer(long ptr);

    protected abstract ByteBuffer nativeLockHardwareBuffer(long ptr, int accessMode);

    protected abstract void nativeUnlockHardwareBuffer(long ptr);
}
