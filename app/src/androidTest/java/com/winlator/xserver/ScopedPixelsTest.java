package com.winlator.xserver;

import static com.winlator.renderer.NativeTexture.LOCK_READ;
import static com.winlator.renderer.NativeTexture.LOCK_WRITE;
import static org.junit.Assert.*;
import static org.junit.Assume.assumeTrue;

import android.graphics.Bitmap;

import com.winlator.renderer.AHBImage;
import com.winlator.renderer.GPUImage;
import com.winlator.renderer.NativeTexture;

import org.junit.Test;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class ScopedPixelsTest {
    private static final class Pixels extends NativeTexture {
        final long id;
        final short stride;
        final ByteBuffer bytes;
        int acquisitions, refs, locks, unlocks, mode;
        boolean fail;

        Pixels(long id, int stride) {
            this.id = id;
            this.stride = (short)stride;
            bytes = ByteBuffer.allocateDirect(2 * stride * 4).order(ByteOrder.nativeOrder());
        }

        @Override public short getStride() { return stride; }
        @Override public boolean isValid() { return true; }
        @Override protected long acquireBufferRef() { acquisitions++; refs++; return id; }
        @Override protected void nativeReleaseHardwareBuffer(long ptr) { refs--; }
        @Override protected ByteBuffer nativeLockHardwareBuffer(long ptr, int access) {
            mode = access;
            if (fail) return null;
            locks++;
            return bytes;
        }
        @Override protected void nativeUnlockHardwareBuffer(long ptr) {
            unlocks++;
        }
    }

    private static Drawable drawable(Pixels pixels) {
        Drawable d = new Drawable(0, 2, 2, null);
        d.setTexture(pixels);
        assertNull(d.getData());
        return d;
    }

    @Test public void validateBeforeAcquiringAndCombineDuplicateModes() {
        Pixels p = new Pixels(1, 3);
        try {
            NativeTexture.lockMultiple(new NativeTexture[]{p}, new int[0]);
            fail("Expected invalid mode count");
        } catch (IllegalArgumentException expected) {
            assertEquals(0, p.acquisitions);
            assertEquals(0, p.locks);
            assertEquals(0, p.unlocks);
        }
        try (NativeTexture.MultiBufferLock locks = NativeTexture.lockMultiple(
                new NativeTexture[]{p, null, p}, new int[]{LOCK_READ, 0, LOCK_WRITE})) {
            assertNotNull(locks);
            assertEquals(1, p.refs);
            assertEquals(1, p.locks);
            assertEquals(0, p.unlocks);
            assertEquals(LOCK_READ | LOCK_WRITE, p.mode);
        }
        assertEquals(0, p.refs);
        assertEquals(1, p.locks);
        assertEquals(1, p.unlocks);
    }

    @Test public void clipCopyAndReadXorDestination() {
        Pixels src = new Pixels(2, 3), dst = new Pixels(1, 4);
        Drawable from = drawable(src), to = drawable(dst);
        src.bytes.putInt(0, 0xff123456);
        to.copyArea((short)-1, (short)-1, (short)0, (short)0, (short)2, (short)2, from);
        assertEquals(LOCK_WRITE, dst.mode);
        assertEquals(1, src.locks);
        assertEquals(1, src.unlocks);
        assertEquals(1, dst.locks);
        assertEquals(1, dst.unlocks);
        assertEquals(0, dst.bytes.getInt(0));
        assertEquals(0xff123456, dst.bytes.getInt(20));
        to.copyArea((short)0, (short)0, (short)1, (short)1, (short)1, (short)1, from, GraphicsContext.Function.XOR);
        assertEquals(LOCK_READ | LOCK_WRITE, dst.mode);
        assertEquals(2, src.locks);
        assertEquals(2, src.unlocks);
        assertEquals(2, dst.locks);
        assertEquals(2, dst.unlocks);
        assertEquals(0, dst.bytes.getInt(20) & 0xffffff);
    }

    @Test public void paddedMaskAndFailedRecolorDoNotConfuseVisibility() {
        Pixels src = new Pixels(1, 3), mask = new Pixels(2, 4), dst = new Pixels(3, 5);
        Cursor cursor = new Cursor(1, 0, 0, drawable(dst), drawable(src), drawable(mask));
        CursorManager manager = new CursorManager(null);
        mask.bytes.putInt(8, -1); // padding
        assertTrue(recolor(manager, cursor));
        assertFalse(cursor.isVisible());
        assertEquals(1, src.locks);
        assertEquals(1, src.unlocks);
        assertEquals(1, mask.locks);
        assertEquals(1, mask.unlocks);
        assertEquals(1, dst.locks);
        assertEquals(1, dst.unlocks);
        mask.bytes.putInt(16, 0xffffff);
        src.bytes.putInt(12, 0xffffff);
        assertTrue(recolor(manager, cursor));
        assertTrue(cursor.isVisible());
        assertEquals(0xff123456, dst.bytes.getInt(20));
        Bitmap icon = new Pixmap(cursor.cursorImage).toBitmap(new Pixmap(cursor.maskImage));
        assertEquals(0xff123456, icon.getPixel(0, 1));
        assertEquals(2, src.locks);
        assertEquals(3, mask.locks);
        assertEquals(3, dst.locks);
        assertEquals(src.locks, src.unlocks);
        assertEquals(mask.locks, mask.unlocks);
        assertEquals(dst.locks, dst.unlocks);
        int srcLocksBeforeFail = src.locks;
        int maskLocksBeforeFail = mask.locks;
        int dstLocksBeforeFail = dst.locks;
        mask.fail = true;
        assertFalse(recolor(manager, cursor));
        assertTrue(cursor.isVisible());
        assertEquals(0xff123456, dst.bytes.getInt(20));
        assertEquals(0, src.refs + mask.refs + dst.refs);
        assertEquals(srcLocksBeforeFail + 1, src.locks);
        assertEquals(maskLocksBeforeFail, mask.locks);
        assertEquals(dstLocksBeforeFail, dst.locks);
        assertEquals(src.locks, src.unlocks);
        assertEquals(mask.locks, mask.unlocks);
        assertEquals(dst.locks, dst.unlocks);
    }

    private static boolean recolor(CursorManager manager, Cursor cursor) {
        return manager.recolorCursor(cursor, (byte)0x12, (byte)0x34, (byte)0x56, (byte)0, (byte)0, (byte)0);
    }

    private static void checkMapping(NativeTexture image) {
        try {
            assumeTrue(image.isValid());
            try (NativeTexture.BufferLock lock = image.lock(LOCK_WRITE)) {
                assertNotNull(lock);
                lock.data.putInt(0, 42);
            }
            try (NativeTexture.BufferLock lock = image.lock(LOCK_READ)) {
                assertNotNull(lock);
                assertEquals(42, lock.data.getInt(0));
            }
        } finally {
            image.destroy();
        }
    }

    @Test public void gpuMapping() { checkMapping(new GPUImage((short)8, (short)8)); }
    @Test public void scanoutMapping() {
        AHBImage image = new AHBImage((short)8, (short)8);
        checkMapping(image);
        image.setSwapchainFence(0, -1);
    }
}
