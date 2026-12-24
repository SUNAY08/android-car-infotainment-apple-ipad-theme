package com.glasshome.launcher;

import android.Manifest;
import android.content.pm.PackageManager;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.os.Build;
import android.provider.ContactsContract;
import android.text.Editable;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.BaseAdapter;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import org.json.JSONArray;
import org.json.JSONObject;

import java.text.Collator;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;

/** CarPlay-style phone screen: Recents / Contacts list on the left, keypad on the right. Calls go through the unit's Bluetooth phone. */
final class PhoneScreen {
    private final MainActivity a;
    private final Tw tw;
    final View view;
    private final TextView number, status, tabRecents, tabContacts;
    private final EditText search;
    private final ListView list;
    private final RowAdapter adapter = new RowAdapter();
    private boolean showingContacts;

    static final class Row {
        String title, sub, number;
        int kind;
        Row(String t, String s, String n, int k) { title = t; sub = s; number = n; kind = k; }
    }

    private final List<Row> contacts = new ArrayList<>();
    private final HashMap<String, String> nameByNumber = new HashMap<>();

    PhoneScreen(MainActivity act, Tw t) {
        a = act;
        tw = t;
        LinearLayout v = new LinearLayout(a);
        v.setOrientation(LinearLayout.VERTICAL);
        v.setBackgroundColor(0x8C000000);
        v.setClickable(true);
        v.addView(a.statusBar(), new LinearLayout.LayoutParams(-1, Ui.dp(76)));
        LinearLayout body = new LinearLayout(a);
        body.setPadding(Ui.dp(28), 0, Ui.dp(28), Ui.dp(14));
        v.addView(body, MainActivity.lp(-1, 0, 1));

        // left: recents / contacts
        LinearLayout left = a.card(LinearLayout.VERTICAL, 18);
        body.addView(left, MainActivity.lp(0, -1, 1));

        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout seg = new LinearLayout(a);
        seg.setBackground(new Ui.Glass(Ui.dp(22), 0x1FFFFFFF));
        seg.setPadding(Ui.dp(4), Ui.dp(4), Ui.dp(4), Ui.dp(4));
        tabRecents = tab("Recents");
        tabContacts = tab("Contacts");
        seg.addView(tabRecents, MainActivity.sized(150, 40));
        seg.addView(tabContacts, MainActivity.sized(150, 40));
        head.addView(seg);
        head.addView(new View(a), MainActivity.lp(0, 1, 1));
        status = Ui.text(a, 16, Ui.DIM, Ui.REG);
        head.addView(status);
        left.addView(head);

        LinearLayout pill = new LinearLayout(a);
        pill.setGravity(Gravity.CENTER_VERTICAL);
        pill.setBackground(new Ui.Glass(Ui.dp(22), 0x1AFFFFFF));
        pill.setPadding(Ui.dp(16), 0, Ui.dp(16), 0);
        pill.addView(new Ui.GlyphView(a, Glyphs.SEARCH, Ui.DIM), MainActivity.sized(20, 20));
        search = new EditText(a);
        search.setBackground(null);
        search.setHint("Search contacts");
        search.setHintTextColor(0x99FFFFFF);
        search.setTextColor(Ui.WHITE);
        search.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(18));
        search.setSingleLine(true);
        search.setPadding(Ui.dp(10), 0, 0, 0);
        Ui.pressable(search, 0.99f);
        search.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void onTextChanged(CharSequence s, int x, int y, int z) {}
            @Override public void afterTextChanged(Editable s) { if (showingContacts) showContacts(); }
        });
        pill.addView(search, MainActivity.lp(0, -1, 1));
        LinearLayout.LayoutParams pl = new LinearLayout.LayoutParams(-1, Ui.dp(46));
        pl.topMargin = Ui.dp(14);
        left.addView(pill, pl);

        list = new ListView(a);
        list.setDivider(null);
        android.graphics.drawable.GradientDrawable rowPressed = new android.graphics.drawable.GradientDrawable();
        rowPressed.setColor(0x2EFFFFFF);
        rowPressed.setCornerRadius(Ui.dp(16));
        android.graphics.drawable.StateListDrawable rowSel = new android.graphics.drawable.StateListDrawable();
        rowSel.addState(new int[]{android.R.attr.state_pressed}, rowPressed);
        rowSel.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0x00000000));
        list.setSelector(rowSel);
        list.setDrawSelectorOnTop(true);
        list.setVerticalScrollBarEnabled(false);
        list.setAdapter(adapter);
        list.setOnItemClickListener(new AdapterView.OnItemClickListener() {
            @Override public void onItemClick(AdapterView<?> p, View view, int pos, long id) {
                tw.call(adapter.rows.get(pos).number);
            }
        });
        LinearLayout.LayoutParams lsl = MainActivity.lp(-1, 0, 1);
        lsl.topMargin = Ui.dp(8);
        left.addView(list, lsl);

        // right: keypad
        LinearLayout pad = a.card(LinearLayout.VERTICAL, 18);
        pad.setGravity(Gravity.CENTER);
        LinearLayout.LayoutParams padl = MainActivity.sized(430, -1);
        padl.leftMargin = Ui.dp(18);
        body.addView(pad, padl);

        LinearLayout numRow = new LinearLayout(a);
        numRow.setGravity(Gravity.CENTER_VERTICAL);
        number = Ui.text(a, 34, Ui.WHITE, Ui.LIGHT);
        number.setGravity(Gravity.CENTER);
        number.setEllipsize(android.text.TextUtils.TruncateAt.START);
        numRow.addView(new View(a), MainActivity.sized(44, 44));
        numRow.addView(number, MainActivity.lp(0, -2, 1));
        Ui.GlyphView del = new Ui.GlyphView(a, Glyphs.BACK, Ui.DIM);
        del.scale = 0.5f;
        del.setClickable(true);
        Ui.pressable(del);
        del.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                CharSequence s = number.getText();
                if (s.length() > 0) number.setText(s.subSequence(0, s.length() - 1));
            }
        });
        del.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) { number.setText(""); return true; }
        });
        numRow.addView(del, MainActivity.sized(44, 44));
        pad.addView(numRow, new LinearLayout.LayoutParams(-1, Ui.dp(44)));

        String[] keys = {"1", "2", "3", "4", "5", "6", "7", "8", "9", "*", "0", "#"};
        String[] sub = {"", "ABC", "DEF", "GHI", "JKL", "MNO", "PQRS", "TUV", "WXYZ", "", "+", ""};
        for (int r = 0; r < 4; r++) {
            LinearLayout row = new LinearLayout(a);
            row.setGravity(Gravity.CENTER);
            for (int c = 0; c < 3; c++) {
                int k = r * 3 + c;
                LinearLayout.LayoutParams kl = MainActivity.sized(70, 70);
                kl.leftMargin = Ui.dp(13);
                kl.rightMargin = Ui.dp(13);
                row.addView(key(keys[k], sub[k]), kl);
            }
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
            rl.topMargin = Ui.dp(r == 0 ? 4 : 8);
            pad.addView(row, rl);
        }
        View callBtn = roundButton(Glyphs.PHONE, 0xFF30D158, 62);
        callBtn.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) {
                String n = number.getText().toString();
                if (n.isEmpty()) {
                    JSONArray r = tw.recents();
                    try { if (r.length() > 0) number.setText(r.getJSONObject(0).getString("n")); } catch (Exception ignored) {}
                } else tw.call(n);
            }
        });
        LinearLayout.LayoutParams cbl = MainActivity.sized(62, 62);
        cbl.topMargin = Ui.dp(10);
        pad.addView(callBtn, cbl);

        tabRecents.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { showRecents(); } });
        tabContacts.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { showContacts(); } });
        a.addDock(v, 3);
        view = v;
        showRecents();
    }

    private TextView tab(String s) {
        TextView t = Ui.text(a, 17, Ui.WHITE, Ui.MED);
        t.setText(s);
        t.setGravity(Gravity.CENTER);
        t.setClickable(true);
        Ui.pressable(t, 0.96f);
        return t;
    }

    private void selectTab(boolean contactsTab) {
        showingContacts = contactsTab;
        Ui.fill(tabRecents, Ui.dp(18), contactsTab ? 0 : 0x40FFFFFF);
        Ui.fill(tabContacts, Ui.dp(18), contactsTab ? 0x40FFFFFF : 0);
        ((View) search.getParent()).setVisibility(contactsTab ? View.VISIBLE : View.GONE);
    }

    private View key(final String k, String sub) {
        LinearLayout b = new LinearLayout(a);
        b.setOrientation(LinearLayout.VERTICAL);
        b.setGravity(Gravity.CENTER);
        android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
        circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
        circle.setColor(0x2EFFFFFF);
        circle.setStroke(Math.max(1, Ui.dp(1)), 0x33FFFFFF);
        b.setBackground(circle);
        TextView t = Ui.text(a, 28, Ui.WHITE, Ui.REG);
        t.setText(k);
        t.setGravity(Gravity.CENTER);
        b.addView(t, new LinearLayout.LayoutParams(-1, -2));
        TextView s = Ui.text(a, 11, Ui.DIM, Ui.MED);
        s.setText(sub.isEmpty() ? " " : sub);
        s.setLetterSpacing(0.15f);
        s.setGravity(Gravity.CENTER);
        b.addView(s, new LinearLayout.LayoutParams(-1, -2));
        b.setClickable(true);
        Ui.pressable(b);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View x) { number.append(k); }
        });
        if (k.equals("0")) b.setOnLongClickListener(new View.OnLongClickListener() {
            @Override public boolean onLongClick(View x) { number.append("+"); return true; }
        });
        return b;
    }

    private View roundButton(int glyph, int color, int size) {
        ImageView iv = new ImageView(a);
        Bitmap bm = Bitmap.createBitmap(Ui.dp(size), Ui.dp(size), Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(color);
        float s = Ui.dp(size);
        c.drawCircle(s / 2f, s / 2f, s / 2f, p);
        float g = s * 0.46f;
        Glyphs.draw(c, glyph, (s - g) / 2f, (s - g) / 2f, g, Ui.WHITE, color);
        iv.setImageBitmap(bm);
        iv.setContentDescription(Glyphs.name(glyph));
        iv.setClickable(true);
        Ui.pressable(iv);
        return iv;
    }

    // ---------------------------------------------------------------- data

    void refresh() {
        boolean on = Tw.phoneConnected();
        status.setText(on ? "Phone connected" : "Phone not connected");
        status.setTextColor(on ? 0xFF30D158 : 0xFFFF9F0A);
        loadContacts();
    }

    void showRecents() {
        selectTab(false);
        List<Row> rows = new ArrayList<>();
        JSONArray r = tw.recents();
        SimpleDateFormat today = new SimpleDateFormat("HH:mm", Locale.US), older = new SimpleDateFormat("MMM d, HH:mm", Locale.US);
        long dayStart = System.currentTimeMillis() - (System.currentTimeMillis() + 19800000L) % 86400000L;
        for (int i = 0; i < r.length(); i++) {
            try {
                JSONObject o = r.getJSONObject(i);
                String n = o.getString("n");
                int k = o.getInt("k");
                long t = o.getLong("t");
                String name = lookup(n);
                String kind = k == Tw.MISSED ? "Missed" : k == Tw.OUT ? "Outgoing" : "Incoming";
                String when = (t >= dayStart ? today : older).format(new Date(t));
                rows.add(new Row(name != null ? name : n, kind + " · " + when, n, k));
            } catch (Exception ignored) {}
        }
        if (rows.isEmpty()) rows.add(new Row("No recent calls", "Calls you make or get will show here", "", 0));
        adapter.set(rows);
    }

    void showContacts() {
        selectTab(true);
        String q = search.getText().toString().trim().toLowerCase(Locale.ROOT);
        List<Row> rows = new ArrayList<>();
        for (Row c : contacts) if (q.isEmpty() || c.title.toLowerCase(Locale.ROOT).contains(q) || c.number.contains(q)) rows.add(c);
        if (rows.isEmpty()) rows.add(new Row(contacts.isEmpty() ? "No contacts yet" : "No match",
                contacts.isEmpty() ? "Contacts sync from your phone over Bluetooth" : "", "", 0));
        adapter.set(rows);
    }

    private static String key10(String n) {
        String d = n == null ? "" : n.replaceAll("[^0-9]", "");
        return d.length() > 10 ? d.substring(d.length() - 10) : d;
    }

    private String lookup(String n) { return nameByNumber.get(key10(n)); }

    private void loadContacts() {
        if (Build.VERSION.SDK_INT >= 23 && a.checkSelfPermission(Manifest.permission.READ_CONTACTS) != PackageManager.PERMISSION_GRANTED) return;
        new Thread(new Runnable() {
            @Override public void run() {
                final List<Row> out = new ArrayList<>();
                final HashMap<String, String> map = new HashMap<>();
                Cursor c = null;
                try {
                    c = a.getContentResolver().query(ContactsContract.CommonDataKinds.Phone.CONTENT_URI,
                            new String[]{ContactsContract.CommonDataKinds.Phone.DISPLAY_NAME, ContactsContract.CommonDataKinds.Phone.NUMBER},
                            null, null, null);
                    java.util.HashSet<String> seen = new java.util.HashSet<>();
                    while (c != null && c.moveToNext()) {
                        String name = c.getString(0), num = c.getString(1);
                        if (num == null) continue;
                        if (name == null || name.isEmpty()) name = num;
                        if (!seen.add(name + "|" + key10(num))) continue;
                        out.add(new Row(name, num, num, 0));
                        map.put(key10(num), name);
                    }
                } catch (Exception ignored) {
                } finally {
                    if (c != null) c.close();
                }
                final Collator col = Collator.getInstance();
                Collections.sort(out, new Comparator<Row>() {
                    @Override public int compare(Row x, Row y) { return col.compare(x.title, y.title); }
                });
                a.runOnUiThread(new Runnable() {
                    @Override public void run() {
                        contacts.clear();
                        contacts.addAll(out);
                        nameByNumber.clear();
                        nameByNumber.putAll(map);
                        if (showingContacts) showContacts(); else showRecents();
                    }
                });
            }
        }).start();
    }

    // ---------------------------------------------------------------- list rows

    private static final int[] AVATAR = {0xFF5E5CE6, 0xFF0A84FF, 0xFF30B0C7, 0xFF30D158, 0xFFFF9F0A, 0xFFFF375F, 0xFFBF5AF2, 0xFF64D2FF};

    final class RowAdapter extends BaseAdapter {
        List<Row> rows = new ArrayList<>();
        void set(List<Row> r) { rows = r; notifyDataSetChanged(); }
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public boolean isEnabled(int i) { return !rows.get(i).number.isEmpty(); }

        @Override public View getView(int i, View cv, ViewGroup parent) {
            LinearLayout t;
            if (cv == null) {
                t = new LinearLayout(a);
                t.setGravity(Gravity.CENTER_VERTICAL);
                t.setPadding(Ui.dp(6), Ui.dp(10), Ui.dp(10), Ui.dp(10));
                TextView av = Ui.text(a, 20, Ui.WHITE, Ui.MED);
                av.setGravity(Gravity.CENTER);
                t.addView(av, MainActivity.sized(48, 48));
                LinearLayout tx = new LinearLayout(a);
                tx.setOrientation(LinearLayout.VERTICAL);
                LinearLayout.LayoutParams tl = MainActivity.lp(0, -2, 1);
                tl.leftMargin = Ui.dp(16);
                t.addView(tx, tl);
                tx.addView(Ui.text(a, 20, Ui.WHITE, Ui.MED));
                TextView s = Ui.text(a, 15, Ui.DIM, Ui.REG);
                LinearLayout.LayoutParams sl = new LinearLayout.LayoutParams(-2, -2);
                sl.topMargin = Ui.dp(4);
                tx.addView(s, sl);
                Ui.GlyphView g = new Ui.GlyphView(a, Glyphs.PHONE, 0xFF30D158);
                g.scale = 0.6f;
                t.addView(g, MainActivity.sized(40, 40));
            } else t = (LinearLayout) cv;
            Row r = rows.get(i);
            TextView av = (TextView) t.getChildAt(0);
            LinearLayout tx = (LinearLayout) t.getChildAt(1);
            View g = t.getChildAt(2);
            boolean real = !r.number.isEmpty();
            av.setVisibility(real ? View.VISIBLE : View.INVISIBLE);
            String init = r.title.isEmpty() ? "#" : r.title.substring(0, 1).toUpperCase(Locale.ROOT);
            if (!Character.isLetter(init.charAt(0))) init = "#";
            av.setText(init);
            android.graphics.drawable.GradientDrawable circle = new android.graphics.drawable.GradientDrawable();
            circle.setShape(android.graphics.drawable.GradientDrawable.OVAL);
            circle.setColor(AVATAR[Math.abs(r.title.hashCode()) % AVATAR.length]);
            av.setBackground(circle);
            ((TextView) tx.getChildAt(0)).setText(r.title);
            ((TextView) tx.getChildAt(0)).setTextColor(r.kind == Tw.MISSED ? 0xFFFF453A : Ui.WHITE);
            ((TextView) tx.getChildAt(1)).setText(r.sub);
            g.setVisibility(real ? View.VISIBLE : View.INVISIBLE);
            return t;
        }
    }
}
