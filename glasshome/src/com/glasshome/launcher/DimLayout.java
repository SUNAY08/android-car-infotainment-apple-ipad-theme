package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.ColorMatrix;
import android.graphics.ColorMatrixColorFilter;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewParent;
import android.widget.FrameLayout;

import java.util.ArrayList;

/**
 * Root container that applies the theme-level brightness factor with a colour matrix on the GPU layer.
 * It scales the theme's RGB output (never alpha) from the safe dim floor of 60% through 100% up to the
 * extended 125% ceiling, and never draws an overlay view: text, icons, maps and controls keep their
 * contrast and remain readable, and nothing can black out the screen.
 */
final class DimLayout extends FrameLayout {
    private float factor = 1f;
    private final Paint paint = new Paint();
    private ColorMatrixColorFilter filter;

    DimLayout(Context c) {
        super(c);
        paint.setDither(false);
    }

    /** factor 1.0 = unchanged, 0.60 = safe minimum dim, 1.25 = maximum safe theme brightening. */
    void setThemeDim(float f) {
        if (Float.isNaN(f)) f = 1f;
        f = Math.max(NightDim.MIN_THEME_FACTOR, Math.min(NightDim.MAX_THEME_FACTOR, f));
        if (Math.abs(f - factor) < 0.0004f) return;
        factor = f;
        if (Math.abs(factor - 1f) < 0.0005f) {
            filter = null;
            paint.setColorFilter(null);
        } else {
            ColorMatrix m = new ColorMatrix();
            m.setScale(factor, factor, factor, 1f);
            filter = new ColorMatrixColorFilter(m);
            paint.setColorFilter(filter);
        }
        invalidate();
    }

    float themeFactor() { return factor; }

    // ---- pictures behind the window
    /**
     * A SurfaceView (the weather over the wallpaper, the car-start video) lies behind the window and shows through a hole it
     * cuts in it. Inside the brightness layer below it would only cut the layer, and the window's own black would show
     * through instead of the picture. So the same hole is cut in the window first, then the layer goes on top.
     */
    private final ArrayList<View> behind = new ArrayList<>();
    private final Rect hole = new Rect();

    /** The DimLayout this view is in, or null. */
    static DimLayout around(View v) {
        ViewParent p = v.getParent();
        while (p != null && !(p instanceof DimLayout)) p = p.getParent();
        return (DimLayout) p;
    }

    /** Call once for every SurfaceView that isn't on top of its window. */
    static void seeThrough(View surface) {
        surface.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            private DimLayout home;
            @Override public void onViewAttachedToWindow(View v) {
                home = around(v);
                if (home != null) { home.behind.add(v); home.invalidate(); }
            }
            @Override public void onViewDetachedFromWindow(View v) {
                if (home != null) { home.behind.remove(v); home.invalidate(); }
                home = null;
            }
        });
    }

    private void cutHoles(Canvas canvas) {
        if (!canvas.isHardwareAccelerated()) return;             // (a copy of the scene in a bitmap: nothing lies behind that)
        for (int i = 0; i < behind.size(); i++) {
            View v = behind.get(i);
            if (!v.isShown() || v.getWidth() <= 0 || v.getHeight() <= 0) continue;
            hole.set(0, 0, v.getWidth(), v.getHeight());
            offsetDescendantRectToMyCoords(v, hole);
            int save = canvas.save();
            canvas.clipRect(hole);
            canvas.drawColor(0, PorterDuff.Mode.CLEAR);
            canvas.restoreToCount(save);
        }
    }

    /** Draws the children without this container's theme factor (used when copying the scene into another themed window). */
    void drawUntinted(Canvas canvas) { super.dispatchDraw(canvas); }

    /**
     * Wraps the children in one offscreen layer with the colour filter. Overriding dispatchDraw (not draw) is what
     * makes this run on Android's hardware-accelerated display-list path too: a plain ViewGroup skips draw() there.
     */
    @Override protected void dispatchDraw(Canvas canvas) {
        if (Math.abs(factor - 1f) >= 0.0005f && getWidth() > 0 && getHeight() > 0) {
            cutHoles(canvas);
            int save = canvas.saveLayer(0, 0, getWidth(), getHeight(), paint);
            super.dispatchDraw(canvas);
            canvas.restoreToCount(save);
        } else {
            super.dispatchDraw(canvas);
        }
    }
}
