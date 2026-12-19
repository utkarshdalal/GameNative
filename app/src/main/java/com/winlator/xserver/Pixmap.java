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
        if (colorTex != null || maskTex != null) {
            try (NativeTexture.MultiBufferLock locks = NativeTexture.lockMultiple(
                    new NativeTexture[]{colorTex, maskTex},
                    new int[]{NativeTexture.LOCK_READ, NativeTexture.LOCK_READ})) {
                if (locks == null) return bitmap;
                ByteBuffer colorData = colorTex != null ? locks.bufferFor(colorTex) : drawable.getData();
                ByteBuffer maskData = maskPixmap != null ? (maskTex != null ? locks.bufferFor(maskTex) : maskPixmap.drawable.getData()) : null;
                if (colorData != null) toBitmap(colorData, maskData, bitmap);
            }
            return bitmap;
        }
        ByteBuffer maskData = maskPixmap != null ? maskPixmap.drawable.getData() : null;
        if (drawable.getData() != null) toBitmap(drawable.getData(), maskData, bitmap);
        return bitmap;
    }

    private static native void toBitmap(ByteBuffer colorData, ByteBuffer maskData, Bitmap bitmap);
}
