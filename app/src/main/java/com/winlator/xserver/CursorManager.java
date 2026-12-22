package com.winlator.xserver;

import android.util.SparseArray;

import com.winlator.xserver.errors.BadAlloc;

public class CursorManager extends XResourceManager {
    private final SparseArray<Cursor> cursors = new SparseArray<>();
    private final DrawableManager drawableManager;

    public CursorManager(DrawableManager drawableManager) {
        this.drawableManager = drawableManager;
    }

    public Cursor getCursor(int id) {
        return cursors.get(id);
    }

    public Cursor createCursor(int id, short x, short y, Pixmap sourcePixmap, Pixmap maskPixmap,
                               byte foreRed, byte foreGreen, byte foreBlue,
                               byte backRed, byte backGreen, byte backBlue) throws BadAlloc {
        if (cursors.indexOfKey(id) >= 0) return null;
        Drawable drawable = drawableManager.createDrawable(0, sourcePixmap.drawable.width, sourcePixmap.drawable.height, sourcePixmap.drawable.visual);
        Cursor cursor = new Cursor(id, x, y, drawable, sourcePixmap.drawable, maskPixmap != null ? maskPixmap.drawable : null);
        if (!recolorCursor(cursor, foreRed, foreGreen, foreBlue, backRed, backGreen, backBlue)) {
            drawable.getTexture().destroy();
            throw new BadAlloc();
        }
        cursors.put(id, cursor);
        triggerOnCreateResourceListener(cursor);
        return cursor;
    }

    public void freeCursor(int id) {
        triggerOnFreeResourceListener(cursors.get(id));
        cursors.remove(id);
    }

    public boolean recolorCursor(Cursor cursor, byte foreRed, byte foreGreen, byte foreBlue,
                                 byte backRed, byte backGreen, byte backBlue) {
        if (cursor.maskImage == null) return true;
        int visible = cursor.cursorImage.drawAlphaMaskedBitmap(foreRed, foreGreen, foreBlue,
                backRed, backGreen, backBlue, cursor.sourceImage, cursor.maskImage);
        if (visible < 0) return false;
        cursor.setVisible(visible != 0);
        return true;
    }
}
