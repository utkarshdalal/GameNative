package com.winlator.xserver;

import android.graphics.Bitmap;

import com.winlator.core.Callback;
import com.winlator.math.Mathf;
import com.winlator.renderer.AHBImage;
import com.winlator.renderer.Texture;
import com.winlator.renderer.NativeTexture;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

public class Drawable extends XResource {
    private static boolean DRAWABLE_FOR_ASR = false;
    private ByteBuffer data;
    public final short height;
    private boolean offscreenStorage;
    private Callback<Drawable> onDestroyListener;
    private Runnable onDrawListener;
    public final Object renderLock;
    private Texture texture;
    private boolean useSharedData;
    public final Visual visual;
    public final short width;

    private static native void copyArea(short s, short s2, short s3, short s4, short s5, short s6, short s7, short s8, ByteBuffer byteBuffer, ByteBuffer byteBuffer2);

    private static native void copyAreaOp(short s, short s2, short s3, short s4, short s5, short s6, short s7, short s8, ByteBuffer byteBuffer, ByteBuffer byteBuffer2, int i);

    private static native int drawAlphaMaskedBitmapStrided(byte foreRed, byte foreGreen, byte foreBlue,
            byte backRed, byte backGreen, byte backBlue, short width, short height,
            ByteBuffer src, short srcStride, ByteBuffer mask, short maskStride, ByteBuffer dst, short dstStride);

    private static native void drawBitmapStrided(short width, short height, ByteBuffer src, ByteBuffer dst, short dstStride);

    private static native void drawLine(short s, short s2, short s3, short s4, int i, short s5, short s6, ByteBuffer byteBuffer);

    private static native void fillRect(short s, short s2, short s3, short s4, int i, short s5, ByteBuffer byteBuffer);

    private static native void fromBitmapStrided(Bitmap bitmap, ByteBuffer dst, short dstStride);

    public static void DRAWABLE_ASR_MODE(boolean value) {
        DRAWABLE_FOR_ASR = value;
    }

    public static boolean IS_ASR() {
        return DRAWABLE_FOR_ASR;
    }

    static {
        System.loadLibrary("winlator_11");
        System.loadLibrary("drawable");
    }

    public Drawable(int id, int width, int height, Visual visual) {
        super(id);
        this.texture = new Texture();
        this.offscreenStorage = false;
        this.renderLock = new Object();
        this.width = (short)width;
        this.height = (short)height;
        this.visual = visual;

        if (Drawable.DRAWABLE_FOR_ASR) {
            this.texture = new AHBImage((short) width, (short) height);
            this.data = null;
        } else {
            this.data = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    public static Drawable fromBitmap(Bitmap bitmap) {
        Drawable drawable = new Drawable(0, bitmap.getWidth(), bitmap.getHeight(), null);
        if (drawable.texture instanceof NativeTexture) {
            try (NativeTexture.BufferLock dstLock = ((NativeTexture)drawable.texture).lock(NativeTexture.LOCK_WRITE)) {
                if (dstLock != null) fromBitmapStrided(bitmap, dstLock.data, dstLock.stride);
            }
        } else {
            fromBitmapStrided(bitmap, drawable.data, drawable.width);
        }
        return drawable;
    }

    public boolean isOffscreenStorage() {
        return this.offscreenStorage;
    }

    public void setOffscreenStorage(boolean offscreenStorage) {
        this.offscreenStorage = offscreenStorage;
    }

    public Texture getTexture() {
        return texture;
    }

    public void setTexture(Texture texture) {
        this.texture = texture;
        if (texture instanceof NativeTexture) data = null;
    }

    public ByteBuffer getData() {
        return data;
    }

    // Alias for {@link #getData()}. Added to mirror the API expected by
    // {@code com.winlator.renderer.VulkanRenderer} (ported from Winlator-Ludashi),
    // which uses {@code getBuffer()}. Keeping the alias avoids diverging from upstream.
    public ByteBuffer getBuffer() {
        return data;
    }

    public boolean isDirectScanout() {
        return false;
    }

    public void setData(ByteBuffer data) {
        this.data = data;
    }

    private short getStride() {
        if (texture instanceof NativeTexture) {
            short nativeStride = ((NativeTexture)texture).getStride();
            if (nativeStride > 0) return nativeStride;
        }
        return width;
    }

    public Runnable getOnDrawListener() {
        return onDrawListener;
    }

    public void setOnDrawListener(Runnable onDrawListener) {
        this.onDrawListener = onDrawListener;
    }

    public Callback<Drawable> getOnDestroyListener() {
        return onDestroyListener;
    }

    public void setOnDestroyListener(Callback<Drawable> onDestroyListener) {
        this.onDestroyListener = onDestroyListener;
    }

    public void drawImage(short srcX, short srcY, short dstX, short dstY, short width, short height, byte depth, ByteBuffer data, short totalWidth, short totalHeight) {
        if (width <= 0 || height <= 0) return;

        if (depth == 24 || depth == 32) {
            dstX = (short)Mathf.clamp(dstX, 0, this.width-1);
            dstY = (short)Mathf.clamp(dstY, 0, this.height-1);
            if ((dstX + width) > this.width) width = (short)((this.width - dstX));
            if ((dstY + height) > this.height) height = (short)((this.height - dstY));
            if (width <= 0 || height <= 0) return;
        }

        if (texture instanceof NativeTexture) {
            try (NativeTexture.BufferLock dstLock = ((NativeTexture)texture).lock(NativeTexture.LOCK_WRITE)) {
                if (dstLock == null) return;
                if (depth == 1) {
                    drawBitmapStrided(width, height, data, dstLock.data, dstLock.stride);
                }
                else if (depth == 24 || depth == 32) {
                    copyArea(srcX, srcY, dstX, dstY, width, height, totalWidth, dstLock.stride, data, dstLock.data);
                }
                dstLock.data.rewind();
                data.rewind();
            }
        }
        else {
            ByteBuffer byteBuffer = this.data;
            if (byteBuffer == null) return;
            if (depth == 1) {
                drawBitmapStrided(width, height, data, byteBuffer, this.width);
            }
            else if (depth == 24 || depth == 32) {
                copyArea(srcX, srcY, dstX, dstY, width, height, totalWidth, this.getStride(), data, this.data);
            }
            this.data.rewind();
            data.rewind();
        }
        forceUpdate();
    }

    public ByteBuffer getImage(short x, short y, short width, short height) {
        ByteBuffer dstData = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        if (width <= 0 || height <= 0) return dstData;

        x = (short)Mathf.clamp(x, 0, this.width-1);
        y = (short)Mathf.clamp(y, 0, this.height-1);
        if ((x + width) > this.width) width = (short)(this.width - x);
        if ((y + height) > this.height) height = (short)(this.height - y);
        if (width <= 0 || height <= 0) return dstData;

        if (texture instanceof NativeTexture) {
            try (NativeTexture.BufferLock srcLock = ((NativeTexture)texture).lock(NativeTexture.LOCK_READ)) {
                if (srcLock == null) return dstData;
                copyArea(x, y, (short)0, (short)0, width, height, srcLock.stride, width, srcLock.data, dstData);
                srcLock.data.rewind();
            }
        }
        else {
            if (this.data == null) return dstData;
            copyArea(x, y, (short)0, (short)0, width, height, this.getStride(), width, this.data, dstData);
            this.data.rewind();
        }
        dstData.rewind();
        return dstData;
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable) {
        copyArea(srcX, srcY, dstX, dstY, width, height, drawable, GraphicsContext.Function.COPY);
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable, GraphicsContext.Function gcFunction) {
        // Intersect both rectangles in copy-relative coordinates before narrowing to shorts.
        int left = Math.max(0, Math.max(-srcX, -dstX));
        int top = Math.max(0, Math.max(-srcY, -dstY));
        int right = Math.min(width, Math.min(drawable.width - srcX, this.width - dstX));
        int bottom = Math.min(height, Math.min(drawable.height - srcY, this.height - dstY));
        if (right <= left || bottom <= top) return;
        srcX += left;
        dstX += left;
        srcY += top;
        dstY += top;
        width = (short)(right - left);
        height = (short)(bottom - top);

        NativeTexture srcTex = drawable.texture instanceof NativeTexture ? (NativeTexture)drawable.texture : null;
        NativeTexture dstTex = this.texture instanceof NativeTexture ? (NativeTexture)this.texture : null;
        if ((srcTex == null && drawable.data == null) || (dstTex == null && this.data == null)) return;

        if (srcTex != null || dstTex != null) {
            int dstMode = gcFunction == GraphicsContext.Function.COPY ? NativeTexture.LOCK_WRITE
                    : NativeTexture.LOCK_READ | NativeTexture.LOCK_WRITE;
            try (NativeTexture.MultiBufferLock locks = NativeTexture.lockMultiple(
                    new NativeTexture[]{srcTex, dstTex}, new int[]{NativeTexture.LOCK_READ, dstMode})) {
                if (locks == null) return;
                ByteBuffer srcBuf = srcTex != null ? locks.bufferFor(srcTex) : drawable.data;
                ByteBuffer dstBuf = dstTex != null ? locks.bufferFor(dstTex) : this.data;
                short srcStride = srcTex != null ? locks.strideFor(srcTex) : drawable.getStride();
                short dstStride = dstTex != null ? locks.strideFor(dstTex) : this.getStride();

                if (gcFunction == GraphicsContext.Function.COPY) {
                    copyArea(srcX, srcY, dstX, dstY, width, height, srcStride, dstStride, srcBuf, dstBuf);
                }
                else copyAreaOp(srcX, srcY, dstX, dstY, width, height, srcStride, dstStride, srcBuf, dstBuf, gcFunction.ordinal());

                dstBuf.rewind();
                srcBuf.rewind();
            }
        }
        else {
            if (gcFunction == GraphicsContext.Function.COPY) {
                copyArea(srcX, srcY, dstX, dstY, width, height, drawable.getStride(), this.getStride(), drawable.data, this.data);
            }
            else copyAreaOp(srcX, srcY, dstX, dstY, width, height, drawable.getStride(), this.getStride(), drawable.data, this.data, gcFunction.ordinal());

            this.data.rewind();
            drawable.data.rewind();
        }
        forceUpdate();
    }

    public void fillColor(int color) {
        fillRect(0, 0, width, height, color);
    }

    public void fillRect(int x, int y, int width, int height, int color) {
        if (width <= 0 || height <= 0) return;

        x = (short)Mathf.clamp(x, 0, this.width-1);
        y = (short)Mathf.clamp(y, 0, this.height-1);
        if ((x + width) > this.width) width = (short)((this.width - x));
        if ((y + height) > this.height) height = (short)((this.height - y));
        if (width <= 0 || height <= 0) return;

        if (texture instanceof NativeTexture) {
            try (NativeTexture.BufferLock dstLock = ((NativeTexture)texture).lock(NativeTexture.LOCK_WRITE)) {
                if (dstLock == null) return;
                fillRect((short)x, (short)y, (short)width, (short)height, color, dstLock.stride, dstLock.data);
                dstLock.data.rewind();
            }
        }
        else {
            if (this.data == null) return;
            fillRect((short)x, (short)y, (short)width, (short)height, color, this.getStride(), this.data);
            this.data.rewind();
        }
        forceUpdate();
    }

    public void drawLines(int color, int lineWidth, short... points) {
        for (int i = 2; i < points.length; i += 2) {
            drawLine(points[i-2], points[i-1], points[i+0], points[i+1], color, (short)lineWidth);
        }
    }

    public void drawLine(int x0, int y0, int x1, int y1, int color, int lineWidth) {
        x0 = Mathf.clamp(x0, 0, width-lineWidth);
        y0 = Mathf.clamp(y0, 0, height-lineWidth);
        x1 = Mathf.clamp(x1, 0, width-lineWidth);
        y1 = Mathf.clamp(y1, 0, height-lineWidth);

        if (texture instanceof NativeTexture) {
            try (NativeTexture.BufferLock dstLock = ((NativeTexture)texture).lock(NativeTexture.LOCK_WRITE)) {
                if (dstLock == null) return;
                drawLine((short)x0, (short)y0, (short)x1, (short)y1, color, (short)lineWidth, dstLock.stride, dstLock.data);
                dstLock.data.rewind();
            }
        }
        else {
            if (this.data == null) return;
            drawLine((short)x0, (short)y0, (short)x1, (short)y1, color, (short)lineWidth, this.getStride(), this.data);
            this.data.rewind();
        }
        forceUpdate();
    }

    // Negative on failure; otherwise the visibility of the mask read during compositing.
    int drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue, byte backRed, byte backGreen, byte backBlue, Drawable srcDrawable, Drawable maskDrawable) {
        NativeTexture srcTex = srcDrawable.texture instanceof NativeTexture ? (NativeTexture)srcDrawable.texture : null;
        NativeTexture maskTex = maskDrawable.texture instanceof NativeTexture ? (NativeTexture)maskDrawable.texture : null;
        NativeTexture dstTex = this.texture instanceof NativeTexture ? (NativeTexture)this.texture : null;
        int visible;
        try (NativeTexture.MultiBufferLock locks = NativeTexture.lockMultiple(
                new NativeTexture[]{srcTex, maskTex, dstTex},
                new int[]{NativeTexture.LOCK_READ, NativeTexture.LOCK_READ, NativeTexture.LOCK_WRITE})) {
            if (locks == null) return -1;
            ByteBuffer src = srcTex != null ? locks.bufferFor(srcTex) : srcDrawable.data;
            ByteBuffer mask = maskTex != null ? locks.bufferFor(maskTex) : maskDrawable.data;
            ByteBuffer dst = dstTex != null ? locks.bufferFor(dstTex) : data;
            if (src == null || mask == null || dst == null) return -1;
            visible = drawAlphaMaskedBitmapStrided(foreRed, foreGreen, foreBlue, backRed, backGreen, backBlue,
                    width, height, src, srcTex != null ? locks.strideFor(srcTex) : srcDrawable.width,
                    mask, maskTex != null ? locks.strideFor(maskTex) : maskDrawable.width,
                    dst, dstTex != null ? locks.strideFor(dstTex) : width);
        }
        if (visible >= 0) forceUpdate();
        return visible;
    }

    public void forceUpdate() {
        if (!this.offscreenStorage) {
            this.texture.setNeedsUpdate(true);
            Runnable runnable = this.onDrawListener;
            if (runnable != null) {
                runnable.run();
            }
        }
    }

    public boolean isUseSharedData() {
        return this.useSharedData;
    }

    public void setUseSharedData(boolean useSharedData) {
        this.useSharedData = useSharedData;
    }
}
