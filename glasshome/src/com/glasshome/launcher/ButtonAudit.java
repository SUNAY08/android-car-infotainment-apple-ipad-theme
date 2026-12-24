package com.glasshome.launcher;

import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;

/**
 * Test builds only (am start ... --ez buttons true): walks through the screen that is showing and logs every button
 * that lacks the shared press feedback, is too small for a finger, or says nothing to a screen reader.
 */
final class ButtonAudit {
    private ButtonAudit() {}

    private static final int SMALL = 36;
    private static int seen, bad;

    static void run(View root, String screen) {
        seen = bad = 0;
        walk(root, root.getWidth() * (long) root.getHeight());
        android.util.Log.i("GlassHome", "buttons on " + screen + ": " + seen + " checked, " + bad + " to fix");
    }

    private static void walk(View v, long screenArea) {
        if (v.getVisibility() != View.VISIBLE || v.getAlpha() < 0.05f) return;
        // a layer behind a sheet ("tap beside it to close") is no button
        boolean layer = v.getWidth() * (long) v.getHeight() > screenArea * 0.45f;
        if (v.hasOnClickListeners() && !layer && v.getWidth() > 0 && !(v instanceof android.widget.EditText)) {
            seen++;
            StringBuilder why = new StringBuilder();
            if (!Ui.hasPressFx(v)) why.append(" no-press-feedback");
            float d = Ui.density;
            Integer more = Ui.REACH.get(v);
            int reach = more == null ? 0 : 2 * more;
            if (Math.min(v.getWidth() + reach, v.getHeight() + reach) / d < SMALL - 0.5f) why.append(" small ").append(Math.round(v.getWidth() / d)).append('x').append(Math.round(v.getHeight() / d));
            if (words(v).isEmpty()) why.append(" no-name");
            if (why.length() > 0) {
                bad++;
                android.util.Log.w("GlassHome", "button:" + why + " - " + v.getClass().getSimpleName() + " \"" + words(v) + "\"");
            }
        }
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) walk(((ViewGroup) v).getChildAt(i), screenArea);
    }

    private static String words(View v) {
        if (v.getContentDescription() != null) return v.getContentDescription().toString();
        if (v instanceof TextView) return ((TextView) v).getText().toString();
        StringBuilder b = new StringBuilder();
        if (v instanceof ViewGroup) for (int i = 0; i < ((ViewGroup) v).getChildCount(); i++) {
            String s = words(((ViewGroup) v).getChildAt(i));
            if (!s.isEmpty()) b.append(b.length() > 0 ? ", " : "").append(s);
        }
        return b.toString();
    }
}
