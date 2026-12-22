package com.winlator.xserver;

import android.graphics.Bitmap;

import com.winlator.renderer.NativeTexture;

import java.nio.ByteBuffer;

public class Pixmap extends XResource {
    public final Drawable drawable;

    public Pixmap(Drawable drawable) {
        super(drawable.id);
        this.drawable = drawable;
    }

    public Bitmap toBitmap(Pixmap maskPixmap) {
        Bitmap bitmap = Bitmap.createBitmap(drawable.width, drawable.height, Bitmap.Config.ARGB_8888);
        NativeTexture colorTex = drawable.getTexture() instanceof NativeTexture ? (NativeTexture)drawable.getTexture() : null;
        NativeTexture maskTex = maskPixmap != null && maskPixmap.drawable.getTexture() instanceof NativeTexture ? (NativeTexture)maskPixmap.drawable.getTexture() : null;
        try (NativeTexture.MultiBufferLock locks = NativeTexture.lockMultiple(
                new NativeTexture[]{colorTex, maskTex}, new int[]{NativeTexture.LOCK_READ, NativeTexture.LOCK_READ})) {
            if (locks == null) return bitmap;
            ByteBuffer color = colorTex != null ? locks.bufferFor(colorTex) : drawable.getData();
            short colorStride = colorTex != null ? locks.strideFor(colorTex) : drawable.width;
            ByteBuffer mask = null;
            short maskStride = 0;
            if (maskPixmap != null) {
                mask = maskTex != null ? locks.bufferFor(maskTex) : maskPixmap.drawable.getData();
                maskStride = maskTex != null ? locks.strideFor(maskTex) : maskPixmap.drawable.width;
            }
            if (color != null) toBitmapStrided(color, colorStride, mask, maskStride, bitmap);
        }
        return bitmap;
    }

    private static native void toBitmapStrided(ByteBuffer color, short colorStride, ByteBuffer mask, short maskStride, Bitmap bitmap);
}
