package com.glasshome.launcher;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;

/** The one iOS switch of the theme: it slides and turns green. The padding around it is extra room for the finger. */
class Toggle extends View {
    interface Changed { void to(boolean on); }

    private static final int OFF = 0xFF39393D, ON = 0xFF34C759;
    private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final RectF r = new RectF();
    private final Motion.Ease pos = new Motion.Ease();
    private boolean on;

    Toggle(Context c, boolean on, String name) {
        super(c);
        this.on = on;
        pos.snap(on ? 1f : 0f);
        setContentDescription(name);
        setClickable(true);
        Ui.pressable(this, 0.94f);
    }

    /** Flips itself on a tap and says so. Without this, the owner sets a click listener and calls {@link #set}. */
    Toggle onChange(final Changed c) {
        setOnClickListener(new OnClickListener() { @Override public void onClick(View v) { set(!on); c.to(on); } });
        return this;
    }

    void set(boolean v) { on = v; pos.to = v ? 1f : 0f; invalidate(); }

    /** Where the knob is (0..1): a list that is built again hands it over, so the slide carries on. */
    float at() { return pos.v; }
    void from(float at) { pos.v = at; invalidate(); }

    @Override protected void onDraw(Canvas c) {
        if (pos.step(16f)) postInvalidateOnAnimation();
        float l = getPaddingLeft(), t = getPaddingTop(), w = getWidth() - l - getPaddingRight(), h = getHeight() - t - getPaddingBottom();
        float rad = h / 2f, k = pos.v, cx = l + rad + k * (w - 2 * rad), cy = t + rad;
        r.set(l, t, l + w, t + h);
        p.setColor(Motion.mix(OFF, ON, k));
        c.drawRoundRect(r, rad, rad, p);
        p.setColor(0x33000000);
        c.drawCircle(cx, cy + h * 0.03f, rad - h * 0.065f, p);
        p.setColor(0xFFFFFFFF);
        c.drawCircle(cx, cy, rad - h * 0.075f, p);
    }

    @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo i) {
        super.onInitializeAccessibilityNodeInfo(i);
        i.setClassName("android.widget.Switch");
        i.setCheckable(true);
        i.setChecked(on);
    }
}
