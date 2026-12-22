package com.winlator.xserver;

import android.graphics.Bitmap;

import com.winlator.renderer.GPUImage;
import com.winlator.renderer.Texture;

import java.nio.ByteBuffer;

public class Pixmap extends XResource {
    public final Drawable drawable;

    public Pixmap(Drawable drawable) {
        super(drawable.id);
        this.drawable = drawable;
    }

    public Bitmap toBitmap(Pixmap maskPixmap) {
        Drawable maskDrawable = maskPixmap != null ? maskPixmap.drawable : null;
        Texture texture = drawable.getTexture();
        Texture maskTexture = maskDrawable != null ? maskDrawable.getTexture() : null;
        ByteBuffer colorData = drawable.lockData(texture, GPUImage.READ);
        ByteBuffer maskData = maskDrawable != null ? maskDrawable.lockData(maskTexture, GPUImage.READ) : null;
        try {
            if (colorData == null || (maskDrawable != null && maskData == null)) return null;
            Bitmap bitmap = Bitmap.createBitmap(drawable.width, drawable.height, Bitmap.Config.ARGB_8888);
            toBitmap(colorData, maskData, bitmap);
            return bitmap;
        }
        finally {
            Drawable.unlockData(maskTexture);
            Drawable.unlockData(texture);
        }
    }

    private static native void toBitmap(ByteBuffer colorData, ByteBuffer maskData, Bitmap bitmap);
}
