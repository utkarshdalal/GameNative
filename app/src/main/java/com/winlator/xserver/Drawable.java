package com.winlator.xserver;

import android.graphics.Bitmap;

import com.winlator.core.Callback;
import com.winlator.math.Mathf;
import com.winlator.renderer.AHBImage;
import com.winlator.renderer.GPUImage;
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

    private static native void drawAlphaMaskedBitmap(byte b, byte b2, byte b3, byte b4, byte b5, byte b6, ByteBuffer byteBuffer, ByteBuffer byteBuffer2, ByteBuffer byteBuffer3);

    private static native void drawBitmap(short s, short s2, ByteBuffer byteBuffer, ByteBuffer byteBuffer2);

    private static native void drawLine(short s, short s2, short s3, short s4, int i, short s5, short s6, ByteBuffer byteBuffer);

    private static native void fillRect(short s, short s2, short s3, short s4, int i, short s5, ByteBuffer byteBuffer);

    private static native void fromBitmap(Bitmap bitmap, ByteBuffer byteBuffer);

    public static void DRAWABLE_ASR_MODE(boolean value) {
        DRAWABLE_FOR_ASR = value;
    }

    public static boolean IS_ASR() {
        return DRAWABLE_FOR_ASR;
    }

    static {
        System.loadLibrary("winlator_11");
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
            AHBImage g = new AHBImage((short) width, (short) height);
            this.texture = g;
            this.data = g.getVirtualData();
        } else {
            this.data = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        }
    }

    public static Drawable fromBitmap(Bitmap bitmap) {
        Drawable drawable = new Drawable(0, bitmap.getWidth(), bitmap.getHeight(), null);
        fromBitmap(bitmap, drawable.data);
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
        if (texture instanceof NativeTexture) data = ((NativeTexture)texture).getVirtualData();
        this.texture = texture;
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

    private short getStride(Texture texture) {
        return texture instanceof NativeTexture ? ((NativeTexture)texture).getStride() : width;
    }

    // A GPUImage has no lasting mapping: its pixels are only valid between lockData and unlockData,
    // which must be called with the same texture, also when lockData returns null. Writes lock for
    // reading too, so bytes of a cache line the write does not cover are not written back stale.
    public ByteBuffer lockData(Texture texture, int access) {
        return texture instanceof GPUImage ? ((GPUImage)texture).lockPixels(access) : data;
    }

    public static void unlockData(Texture texture) {
        if (texture instanceof GPUImage) ((GPUImage)texture).unlockPixels();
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
        Texture texture = this.texture;
        ByteBuffer byteBuffer = lockData(texture, GPUImage.READ | GPUImage.WRITE);
        try {
            if (byteBuffer == null) {
                return;
            }
            if (depth == 1) {
                drawBitmap(width, height, data, byteBuffer);
            }
            else {
                if (depth == 24 || depth == 32) {
                    dstX = (short)Mathf.clamp(dstX, 0, this.width-1);
                    dstY = (short)Mathf.clamp(dstY, 0, this.height-1);
                    if ((dstX + width) > this.width) width = (short)((this.width - dstX));
                    if ((dstY + height) > this.height) height = (short)((this.height - dstY));

                    copyArea(srcX, srcY, dstX, dstY, width, height, totalWidth, getStride(texture), data, byteBuffer);
                }
            }
            byteBuffer.rewind();
            data.rewind();
        }
        finally {
            unlockData(texture);
        }
        forceUpdate();
    }

    public ByteBuffer getImage(short x, short y, short width, short height) {
        ByteBuffer dstData = ByteBuffer.allocateDirect(width * height * 4).order(ByteOrder.LITTLE_ENDIAN);
        Texture texture = this.texture;
        ByteBuffer srcData = lockData(texture, GPUImage.READ);
        try {
            if (srcData == null) {
                return dstData;
            }
            x = (short)Mathf.clamp(x, 0, this.width-1);
            y = (short)Mathf.clamp(y, 0, this.height-1);
            if ((x + width) > this.width) width = (short)(this.width - x);
            if ((y + height) > this.height) height = (short)(this.height - y);

            copyArea(x, y, (short)0, (short)0, width, height, getStride(texture), width, srcData, dstData);

            srcData.rewind();
        }
        finally {
            unlockData(texture);
        }
        dstData.rewind();
        return dstData;
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable) {
        copyArea(srcX, srcY, dstX, dstY, width, height, drawable, GraphicsContext.Function.COPY);
    }

    public void copyArea(short srcX, short srcY, short dstX, short dstY, short width, short height, Drawable drawable, GraphicsContext.Function gcFunction) {
        Texture dstTexture = this.texture;
        Texture srcTexture = drawable.texture;
        ByteBuffer dstData = lockData(dstTexture, GPUImage.READ | GPUImage.WRITE);
        ByteBuffer srcData = drawable.lockData(srcTexture, GPUImage.READ);
        try {
            if (dstData == null || srcData == null) {
                return;
            }
            dstX = (short)Mathf.clamp(dstX, 0, this.width-1);
            dstY = (short)Mathf.clamp(dstY, 0, this.height-1);
            if ((dstX + width) > this.width) width = (short)(this.width - dstX);
            if ((dstY + height) > this.height) height = (short)(this.height - dstY);

            if (gcFunction == GraphicsContext.Function.COPY) {
                copyArea(srcX, srcY, dstX, dstY, width, height, drawable.getStride(srcTexture), getStride(dstTexture), srcData, dstData);
            }
            else copyAreaOp(srcX, srcY, dstX, dstY, width, height, drawable.getStride(srcTexture), getStride(dstTexture), srcData, dstData, gcFunction.ordinal());

            dstData.rewind();
            srcData.rewind();
        }
        finally {
            unlockData(srcTexture);
            unlockData(dstTexture);
        }
        forceUpdate();
    }

    public void fillColor(int color) {
        fillRect(0, 0, width, height, color);
    }

    public void fillRect(int x, int y, int width, int height, int color) {
        fillRects(color, (short)x, (short)y, (short)width, (short)height);
    }

    /** Fills each (x, y, width, height) quadruple in rects. */
    public void fillRects(int color, short... rects) {
        if (rects.length < 4) return;
        Texture texture = this.texture;
        ByteBuffer byteBuffer = lockData(texture, GPUImage.READ | GPUImage.WRITE);
        try {
            if (byteBuffer == null) {
                return;
            }
            for (int i = 0; i + 3 < rects.length; i += 4) {
                int x = rects[i], y = rects[i+1], width = rects[i+2], height = rects[i+3];
                x = (short)Mathf.clamp(x, 0, this.width-1);
                y = (short)Mathf.clamp(y, 0, this.height-1);
                if ((x + width) > this.width) width = (short)((this.width - x));
                if ((y + height) > this.height) height = (short)((this.height - y));

                fillRect((short)x, (short)y, (short)width, (short)height, color, getStride(texture), byteBuffer);
                byteBuffer.rewind();
            }
        }
        finally {
            unlockData(texture);
        }
        forceUpdate();
    }

    public void drawLines(int color, int lineWidth, short... points) {
        if (points.length < 4) return;
        Texture texture = this.texture;
        ByteBuffer byteBuffer = lockData(texture, GPUImage.READ | GPUImage.WRITE);
        try {
            if (byteBuffer == null) {
                return;
            }
            for (int i = 2; i < points.length; i += 2) {
                drawLineSegment(points[i-2], points[i-1], points[i+0], points[i+1], color, lineWidth, getStride(texture), byteBuffer);
            }
        }
        finally {
            unlockData(texture);
        }
        forceUpdate();
    }

    public void drawLine(int x0, int y0, int x1, int y1, int color, int lineWidth) {
        drawLines(color, lineWidth, (short)x0, (short)y0, (short)x1, (short)y1);
    }

    private void drawLineSegment(int x0, int y0, int x1, int y1, int color, int lineWidth, short stride, ByteBuffer byteBuffer) {
        x0 = Mathf.clamp(x0, 0, width-lineWidth);
        y0 = Mathf.clamp(y0, 0, height-lineWidth);
        x1 = Mathf.clamp(x1, 0, width-lineWidth);
        y1 = Mathf.clamp(y1, 0, height-lineWidth);

        drawLine((short)x0, (short)y0, (short)x1, (short)y1, color, (short)lineWidth, stride, byteBuffer);
        byteBuffer.rewind();
    }

    public void drawAlphaMaskedBitmap(byte foreRed, byte foreGreen, byte foreBlue, byte backRed, byte backGreen, byte backBlue, Drawable srcDrawable, Drawable maskDrawable) {
        Texture dstTexture = this.texture;
        Texture srcTexture = srcDrawable.texture;
        Texture maskTexture = maskDrawable.texture;
        ByteBuffer dstData = lockData(dstTexture, GPUImage.READ | GPUImage.WRITE);
        ByteBuffer srcData = srcDrawable.lockData(srcTexture, GPUImage.READ);
        ByteBuffer maskData = maskDrawable.lockData(maskTexture, GPUImage.READ);
        try {
            if (dstData == null || srcData == null || maskData == null) {
                return;
            }
            drawAlphaMaskedBitmap(foreRed, foreGreen, foreBlue, backRed, backGreen, backBlue, srcData, maskData, dstData);
            dstData.rewind();
        }
        finally {
            unlockData(maskTexture);
            unlockData(srcTexture);
            unlockData(dstTexture);
        }
        forceUpdate();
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
