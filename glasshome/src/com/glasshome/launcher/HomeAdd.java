package com.glasshome.launcher;

import android.appwidget.AppWidgetProviderInfo;
import android.content.ComponentName;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.FrameLayout;
import android.widget.GridView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.List;

/**
 * "Add", opened from the home screen while you edit it: apps and widgets for the home screen, or what is on the Dock.
 * A tap puts a thing there, another tap takes it off again.
 */
final class HomeAdd {
    interface Host {
        List<MainActivity.App> apps();
        boolean has(String key);
        void toggle(String key);
        List<AppWidgetProviderInfo> offered();
        String label(AppWidgetProviderInfo i);
        void pick(AppWidgetProviderInfo i);
    }

    private final MainActivity a;
    private final FrameLayout root;
    private final Host host;
    private FrameLayout over;
    private static final int APPS = 0, WIDGETS = 1, DOCK = 2;
    private static final String[] TABS = {"Apps", "Widgets", "Dock"};
    private final TextView[] tabs = new TextView[TABS.length];
    private FrameLayout body;

    HomeAdd(MainActivity a, FrameLayout root, Host host) {
        this.a = a;
        this.root = root;
        this.host = host;
    }

    boolean showing() { return over != null; }

    void hide() {
        final FrameLayout o = over;
        over = null;
        if (o == null) return;
        o.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() { @Override public void run() { root.removeView(o); } }).start();
    }

    void show() {
        if (over != null) return;
        over = new FrameLayout(a);
        over.setBackgroundColor(0x66000000);
        over.setClickable(true);
        over.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hide(); } });   // beside the sheet

        LinearLayout sheet = new LinearLayout(a);
        sheet.setOrientation(LinearLayout.VERTICAL);
        sheet.setBackground(new Ui.Glass(Ui.dp(32), 0xF21C1C1E));
        sheet.setPadding(Ui.dp(26), Ui.dp(20), Ui.dp(26), Ui.dp(8));
        sheet.setClickable(true);
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(a, 26, Ui.WHITE, Ui.SEMI);
        title.setText("Add");
        head.addView(title, MainActivity.lp(0, -2, 1));
        LinearLayout seg = new LinearLayout(a);
        seg.setBackground(new Ui.Glass(Ui.dp(16), 0x1FFFFFFF));
        seg.setPadding(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4));
        for (int i = 0; i < TABS.length; i++) {
            tabs[i] = tab(i);
            seg.addView(tabs[i], MainActivity.sized(130, 46));
        }
        head.addView(seg);
        FrameLayout end = new FrameLayout(a);
        TextView done = pill("Done", 0xFF0A84FF);
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { hide(); } });
        end.addView(done, new FrameLayout.LayoutParams(Ui.dp(110), Ui.dp(50), Gravity.END | Gravity.CENTER_VERTICAL));
        head.addView(end, MainActivity.lp(0, -2, 1));
        sheet.addView(head, new LinearLayout.LayoutParams(-1, -2));
        body = new FrameLayout(a);
        LinearLayout.LayoutParams bl = MainActivity.lp(-1, 0, 1);
        bl.topMargin = Ui.dp(14);
        sheet.addView(body, bl);

        over.addView(sheet, new FrameLayout.LayoutParams(Ui.dp(1080), Ui.dp(630), Gravity.CENTER));
        root.addView(over, new FrameLayout.LayoutParams(-1, -1));
        open(APPS);
        over.setAlpha(0f);
        over.animate().alpha(1f).setDuration(180).start();
    }

    private TextView tab(final int which) {
        TextView t = Ui.text(a, 18, Ui.WHITE, Ui.MED);
        t.setText(TABS[which]);
        t.setGravity(Gravity.CENTER);
        t.setClickable(true);
        Ui.pressable(t, 0.95f);
        t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { open(which); } });
        return t;
    }

    private TextView pill(String s, int color) {
        TextView t = Ui.text(a, 18, Ui.WHITE, Ui.MED);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setBackground(new Ui.Glass(Ui.dp(25), color));
        t.setClickable(true);
        Ui.pressable(t);
        return t;
    }

    private void open(int which) {
        for (int i = 0; i < tabs.length; i++) Ui.fill(tabs[i], Ui.dp(13), i == which ? 0x40FFFFFF : 0);
        body.removeAllViews();
        List<Row> rows = which == WIDGETS ? widgetRows() : which == DOCK ? dockRows() : appRows();
        body.addView(list(rows, which == WIDGETS), new FrameLayout.LayoutParams(-1, -1));
    }

    // ------------------------------------------------------------ the lists

    private abstract static class Row {
        String name, note;                // (a widget of another app is never "on": it can be added more than once)
        /** It is on the home screen (or the Dock) already. */
        boolean on() { return false; }
        abstract android.graphics.Bitmap icon(int size);
        abstract void tap();
    }

    private List<Row> appRows() {
        List<Row> l = new ArrayList<>();
        for (final MainActivity.App p : host.apps()) {
            Row r = new Row() {
                @Override android.graphics.Bitmap icon(int size) { return Icons.get(a, p.cn, size); }
                @Override boolean on() { return host.has(Dock.appKey(p.cn)); }
                @Override void tap() { host.toggle(Dock.appKey(p.cn)); }
            };
            r.name = p.label;
            l.add(r);
        }
        return l;
    }

    /** Everything the Dock can hold: the theme's own things first, then the apps. */
    private List<Row> dockRows() {
        List<Row> l = new ArrayList<>();
        for (String k : Dock.SYSTEM) l.add(dockRow(k, Dock.name(k), null));
        for (MainActivity.App p : host.apps()) if (Dock.system(p.cn) == null) l.add(dockRow(Dock.appKey(p.cn), p.label, p.cn));
        return l;
    }

    private Row dockRow(final String key, String name, final ComponentName cn) {
        Row r = new Row() {
            @Override android.graphics.Bitmap icon(int size) { return cn == null ? Dock.sysTile(key, size) : Icons.get(a, cn, size); }
            @Override boolean on() { return Dock.has(a, key); }
            @Override void tap() { if (on()) Dock.remove(a, key); else Dock.add(a, key); }
        };
        r.name = name;
        return r;
    }

    private List<Row> widgetRows() {
        List<Row> l = new ArrayList<>();
        for (final HomeWidgets.Kind k : HomeWidgets.ALL) {
            Row r = new Row() {
                @Override android.graphics.Bitmap icon(int size) { return HomeWidgets.icon(k.key, size); }
                @Override boolean on() { return host.has(k.key); }
                @Override void tap() { host.toggle(k.key); }
            };
            r.name = k.name;
            r.note = k.note;
            l.add(r);
        }
        for (final AppWidgetProviderInfo i : host.offered()) {
            Row r = new Row() {
                @Override android.graphics.Bitmap icon(int size) { return Icons.get(a, appOf(i), size); }
                @Override void tap() { hide(); host.pick(i); }
            };
            r.name = host.label(i);
            r.note = appName(i.provider.getPackageName());
            l.add(r);
        }
        return l;
    }

    /** The app a widget belongs to, as the home screen knows it (for its icon). */
    private ComponentName appOf(AppWidgetProviderInfo i) {
        for (MainActivity.App p : host.apps()) if (p.cn.getPackageName().equals(i.provider.getPackageName())) return p.cn;
        return i.provider;
    }

    private String appName(String pkg) {
        for (MainActivity.App p : host.apps()) if (p.cn.getPackageName().equals(pkg)) return p.label;
        return pkg;
    }

    /** Apps: icons with their names, six in a row. Widgets: two columns, each with what it shows. */
    private GridView list(final List<Row> rows, final boolean wide) {
        final GridView g = new GridView(a);
        g.setNumColumns(wide ? 2 : 6);
        g.setVerticalSpacing(Ui.dp(wide ? 10 : 14));
        g.setHorizontalSpacing(Ui.dp(wide ? 14 : 4));
        g.setStretchMode(GridView.STRETCH_COLUMN_WIDTH);
        android.graphics.drawable.GradientDrawable itemPressed = new android.graphics.drawable.GradientDrawable();
        itemPressed.setColor(0x30FFFFFF);
        itemPressed.setCornerRadius(Ui.dp(18));
        android.graphics.drawable.StateListDrawable itemSel = new android.graphics.drawable.StateListDrawable();
        itemSel.addState(new int[]{android.R.attr.state_pressed}, itemPressed);
        itemSel.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0x00000000));
        g.setSelector(itemSel);
        g.setDrawSelectorOnTop(true);
        g.setPadding(0, Ui.dp(6), 0, Ui.dp(16));
        g.setClipToPadding(false);
        g.setVerticalScrollBarEnabled(false);
        g.setOverScrollMode(View.OVER_SCROLL_NEVER);
        final BaseAdapter ad = new BaseAdapter() {
            @Override public int getCount() { return rows.size(); }
            @Override public Object getItem(int i) { return rows.get(i); }
            @Override public long getItemId(int i) { return i; }
            @Override public View getView(int i, View v, ViewGroup parent) {
                Holder h;
                if (v == null) { h = new Holder(wide); v = h.view; v.setTag(h); } else h = (Holder) v.getTag();
                h.show(rows.get(i));
                return v;
            }
        };
        g.setAdapter(ad);
        g.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View v, int pos, long id) {
                rows.get(pos).tap();
                ad.notifyDataSetChanged();
            }
        });
        return g;
    }

    private final class Holder {
        final LinearLayout view = new LinearLayout(a);
        final ImageView icon = new ImageView(a);
        final TextView name, note;
        final Ui.GlyphView mark = new Ui.GlyphView(a, Glyphs.CHECK, Ui.WHITE);

        Holder(boolean wide) {
            name = Ui.text(a, wide ? 19 : 16, Ui.WHITE, Ui.MED);
            note = Ui.text(a, 15, Ui.DIM, Ui.REG);
            android.graphics.drawable.GradientDrawable blue = new android.graphics.drawable.GradientDrawable();
            blue.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            blue.setColor(0xFF0A84FF);
            mark.setBackground(blue);
            mark.scale = 0.6f;
            if (wide) {
                view.setGravity(Gravity.CENTER_VERTICAL);
                view.setBackground(new Ui.Glass(Ui.dp(20), 0x1FFFFFFF));
                view.setPadding(Ui.dp(16), Ui.dp(12), Ui.dp(18), Ui.dp(12));
                view.addView(icon, MainActivity.sized(64, 64));
                LinearLayout t = new LinearLayout(a);
                t.setOrientation(LinearLayout.VERTICAL);
                t.addView(name);
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
                nl.topMargin = Ui.dp(4);
                t.addView(note, nl);
                LinearLayout.LayoutParams tl = MainActivity.lp(0, -2, 1);
                tl.leftMargin = Ui.dp(16);
                view.addView(t, tl);
                view.addView(mark, MainActivity.sized(30, 30));
            } else {
                view.setOrientation(LinearLayout.VERTICAL);
                view.setGravity(Gravity.CENTER_HORIZONTAL);
                FrameLayout f = new FrameLayout(a);
                f.addView(icon, new FrameLayout.LayoutParams(Ui.dp(88), Ui.dp(88), Gravity.CENTER));
                f.addView(mark, new FrameLayout.LayoutParams(Ui.dp(30), Ui.dp(30), Gravity.TOP | Gravity.END));
                view.addView(f, MainActivity.sized(104, 100));
                name.setGravity(Gravity.CENTER);
                LinearLayout.LayoutParams nl = new LinearLayout.LayoutParams(-1, -2);
                nl.topMargin = Ui.dp(4);
                view.addView(name, nl);
            }
        }

        void show(Row r) {
            icon.setImageBitmap(r.icon(Ui.dp(96)));
            name.setText(r.name);
            note.setText(r.note == null ? "" : r.note);
            mark.setVisibility(r.on() ? View.VISIBLE : View.INVISIBLE);
        }
    }
}
