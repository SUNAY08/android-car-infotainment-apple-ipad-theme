package com.glasshome.launcher;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothProfile;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.net.wifi.ScanResult;
import android.net.wifi.WifiConfiguration;
import android.net.wifi.WifiInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.view.Gravity;
import android.view.View;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/**
 * iOS-style Wi-Fi and Bluetooth sheet, opened from the Control Center tiles instead of the unit's
 * own settings screens. Two panes: on the left a big status card (switch, what you're connected to,
 * Disconnect / Forget); on the right the lists. Wi-Fi: My Networks, Other Networks (tap to join,
 * password box when needed, long-press a saved one to forget). Bluetooth: My Devices (connected
 * first; tap to connect / disconnect, long-press to forget) and New Devices, which searches by
 * itself when nothing is connected (tap one to pair). "More settings" opens the unit's own screen.
 */
final class ConnectSheet {
    static final int WIFI = 0, BT = 1;
    private static final int BLUE = 0xFF0A84FF, GREEN = 0xFF30D158, RED = 0xFFFF453A,
            SUB = 0x99EBEBF5, CARD = 0xFF2C2C2E, CARD2 = 0xFF3A3A3C, OFF = 0xFF48484A;

    private final MainActivity a;
    private final FrameLayout root;
    private final Handler h = new Handler(Looper.getMainLooper());
    private FrameLayout overlay;
    private LinearLayout hero, list;
    private TextView tabWifi, tabBt;
    private int tab;
    private final WifiManager wm;
    private final BluetoothAdapter ba = BluetoothAdapter.getDefaultAdapter();
    private BluetoothProfile a2dpSink, hfpClient;
    private final Map<String, BluetoothDevice> found = new LinkedHashMap<>();
    private final Set<String> acl = new HashSet<>();
    private boolean searching, autoSearched;
    // what the switch shows right after a tap, while the radio is still turning on/off
    private boolean wifiWant, btWant;
    private long wifiFlipAt, btFlipAt;
    private final float[] togglePos = {-1f, -1f};

    ConnectSheet(MainActivity a, FrameLayout root) {
        this.a = a;
        this.root = root;
        wm = (WifiManager) a.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        try {
            if (ba != null) {
                BluetoothProfile.ServiceListener l = new BluetoothProfile.ServiceListener() {
                    @Override public void onServiceConnected(int p, BluetoothProfile proxy) {
                        if (gone) { release(p, proxy); return; }
                        if (p == 11) a2dpSink = proxy; else if (p == 16) hfpClient = proxy;
                        refreshSoon();
                    }
                    @Override public void onServiceDisconnected(int p) { if (p == 11) a2dpSink = null; else if (p == 16) hfpClient = null; }
                };
                ba.getProfileProxy(a.getApplicationContext(), l, 11);   // A2DP sink: phone music to the car
                ba.getProfileProxy(a.getApplicationContext(), l, 16);   // hands-free client: calls
            }
        } catch (Throwable ignored) {}
    }

    boolean showing() { return overlay != null; }

    private boolean gone;

    /** The screen is gone: stop listening and let go of the Bluetooth service. */
    void destroy() {
        gone = true;
        h.removeCallbacksAndMessages(null);
        if (overlay != null) try { a.unregisterReceiver(rx); } catch (Throwable ignored) {}
        release(11, a2dpSink);
        release(16, hfpClient);
        a2dpSink = null;
        hfpClient = null;
    }

    private void release(int profile, BluetoothProfile proxy) {
        try { if (proxy != null) ba.closeProfileProxy(profile, proxy); } catch (Throwable ignored) {}
    }

    // ------------------------------------------------------------ open / close

    void show(int which) {
        if (overlay != null) { select(which); return; }
        autoSearched = false;
        overlay = new FrameLayout(a);
        overlay.setBackgroundColor(0xA6000000);
        overlay.setClickable(true);
        overlay.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { close(); } });

        LinearLayout panel = new LinearLayout(a);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setBackground(new Ui.Glass(Ui.dp(30), 0xF51C1C1E));
        panel.setPadding(Ui.dp(22), Ui.dp(16), Ui.dp(22), Ui.dp(18));
        panel.setClickable(true);
        panel.setElevation(Ui.dp(20));

        // header: segmented control ........ More settings  Done
        LinearLayout head = new LinearLayout(a);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout seg = new LinearLayout(a);
        seg.setBackground(new Ui.Glass(Ui.dp(21), 0x33FFFFFF));
        seg.setPadding(Ui.dp(3), Ui.dp(3), Ui.dp(3), Ui.dp(3));
        tabWifi = segment("Wi-Fi", WIFI);
        tabBt = segment("Bluetooth", BT);
        seg.addView(tabWifi, MainActivity.sized(190, 52));
        seg.addView(tabBt, MainActivity.sized(190, 52));
        head.addView(seg, new LinearLayout.LayoutParams(-2, -2));
        head.addView(new View(a), MainActivity.lp(0, 1, 1));
        TextView more = Ui.text(a, 18, BLUE, Ui.MED);
        more.setText("More settings");
        more.setPadding(Ui.dp(16), Ui.dp(14), Ui.dp(16), Ui.dp(14));
        more.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                close();
                a.openSystemSettings(tab == WIFI ? android.provider.Settings.ACTION_WIFI_SETTINGS : android.provider.Settings.ACTION_BLUETOOTH_SETTINGS,
                        tab == WIFI ? null : "com.tw.bt");
            }
        });
        head.addView(more);
        TextView done = Ui.text(a, 20, BLUE, Ui.SEMI);
        done.setText("Done");
        done.setGravity(Gravity.CENTER);
        done.setMinWidth(Ui.dp(96));
        done.setMinHeight(Ui.dp(52));
        done.setBackground(new Ui.Glass(Ui.dp(16), 0x33FFFFFF));
        done.setPadding(Ui.dp(18), Ui.dp(10), Ui.dp(18), Ui.dp(10));
        done.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { close(); } });
        head.addView(done);
        panel.addView(head, new LinearLayout.LayoutParams(-1, -2));

        // body: status card | lists
        LinearLayout body = new LinearLayout(a);
        body.setPadding(0, Ui.dp(14), 0, 0);

        ScrollView hs = new ScrollView(a);
        hs.setVerticalScrollBarEnabled(false);
        hs.setOverScrollMode(View.OVER_SCROLL_NEVER);
        hero = new LinearLayout(a);
        hero.setOrientation(LinearLayout.VERTICAL);
        hero.setBackground(new Ui.Glass(Ui.dp(24), CARD));
        hero.setPadding(Ui.dp(22), Ui.dp(22), Ui.dp(22), Ui.dp(22));
        hs.addView(hero, new ScrollView.LayoutParams(-1, -2));
        body.addView(hs, new LinearLayout.LayoutParams(Ui.dp(380), -1));

        ScrollView sv = new ScrollView(a);
        sv.setVerticalScrollBarEnabled(false);
        sv.setOverScrollMode(View.OVER_SCROLL_NEVER);
        list = new LinearLayout(a);
        list.setOrientation(LinearLayout.VERTICAL);
        list.setPadding(0, 0, 0, Ui.dp(10));
        sv.addView(list, new ScrollView.LayoutParams(-1, -2));
        LinearLayout.LayoutParams ll = MainActivity.lp(0, -1, 1);
        ll.leftMargin = Ui.dp(18);
        body.addView(sv, ll);
        panel.addView(body, new LinearLayout.LayoutParams(-1, 0, 1));

        int sw = a.getResources().getDisplayMetrics().widthPixels;
        int sh = a.getResources().getDisplayMetrics().heightPixels;
        int pw = Math.min(sw - Ui.dp(180), Ui.dp(980));
        int ph = sh - Ui.dp(150);
        FrameLayout.LayoutParams pl = new FrameLayout.LayoutParams(pw, ph, Gravity.CENTER);
        overlay.addView(panel, pl);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        overlay.setAlpha(0f);
        panel.setTranslationY(Ui.dp(40));
        overlay.animate().alpha(1f).setDuration(200).start();
        panel.animate().translationY(0).setDuration(260).setInterpolator(new android.view.animation.DecelerateInterpolator(1.8f)).start();

        IntentFilter f = new IntentFilter();
        f.addAction(WifiManager.SCAN_RESULTS_AVAILABLE_ACTION);
        f.addAction(WifiManager.NETWORK_STATE_CHANGED_ACTION);
        f.addAction(WifiManager.WIFI_STATE_CHANGED_ACTION);
        f.addAction(BluetoothAdapter.ACTION_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_FOUND);
        f.addAction(BluetoothDevice.ACTION_NAME_CHANGED);
        f.addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED);
        f.addAction(BluetoothDevice.ACTION_ACL_CONNECTED);
        f.addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_STARTED);
        f.addAction(BluetoothAdapter.ACTION_DISCOVERY_FINISHED);
        f.addAction("android.bluetooth.a2dp-sink.profile.action.CONNECTION_STATE_CHANGED");
        f.addAction("android.bluetooth.headsetclient.profile.action.CONNECTION_STATE_CHANGED");
        a.registerReceiver(rx, f);
        select(which);
        h.post(scanLoop);
    }

    void close() {
        if (dialog != null) { dismissDialog(); return; }        // Back closes the little dialog first
        final FrameLayout o = overlay;
        if (o == null) return;
        overlay = null;
        h.removeCallbacks(scanLoop);
        h.removeCallbacks(refreshNow);
        try { a.unregisterReceiver(rx); } catch (Throwable ignored) {}
        try { if (ba != null && ba.isDiscovering()) ba.cancelDiscovery(); } catch (Throwable ignored) {}
        searching = false;
        o.animate().alpha(0f).setDuration(160).withEndAction(new Runnable() { @Override public void run() { root.removeView(o); } }).start();
    }

    private final BroadcastReceiver rx = new BroadcastReceiver() {
        @Override public void onReceive(Context c, Intent i) {
            String act = i.getAction();
            BluetoothDevice d = null;
            try { d = i.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE); } catch (Throwable ignored) {}
            if ((BluetoothDevice.ACTION_FOUND.equals(act) || BluetoothDevice.ACTION_NAME_CHANGED.equals(act))
                    && d != null && d.getBondState() != BluetoothDevice.BOND_BONDED) found.put(d.getAddress(), d);
            else if (BluetoothDevice.ACTION_ACL_CONNECTED.equals(act) && d != null) acl.add(d.getAddress());
            else if (BluetoothDevice.ACTION_ACL_DISCONNECTED.equals(act) && d != null) acl.remove(d.getAddress());
            else if (BluetoothAdapter.ACTION_DISCOVERY_STARTED.equals(act)) searching = true;
            else if (BluetoothAdapter.ACTION_DISCOVERY_FINISHED.equals(act)) searching = false;
            else if (BluetoothDevice.ACTION_BOND_STATE_CHANGED.equals(act) && d != null
                    && i.getIntExtra(BluetoothDevice.EXTRA_BOND_STATE, -1) == BluetoothDevice.BOND_BONDED) {
                found.remove(d.getAddress());
                quietConnect(d);           // just paired: hook up music and calls straight away
            }
            refreshSoon();
        }
    };

    private final Runnable scanLoop = new Runnable() {
        @Override public void run() {
            if (overlay == null) return;
            if (tab == WIFI) try { if (wm.isWifiEnabled()) wm.startScan(); } catch (Throwable ignored) {}
            refresh();
            h.postDelayed(this, 8000);
        }
    };

    private final Runnable refreshNow = new Runnable() { @Override public void run() { refresh(); } };
    private void refreshSoon() { h.removeCallbacks(refreshNow); h.postDelayed(refreshNow, 250); }

    private TextView segment(String label, final int which) {
        TextView t = Ui.text(a, 19, Ui.WHITE, Ui.SEMI);
        t.setText(label);
        t.setGravity(Gravity.CENTER);
        t.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { select(which); } });
        return t;
    }

    private void select(int which) {
        tab = which;
        tabWifi.setBackground(which == WIFI ? new Ui.Glass(Ui.dp(18), 0x80636366) : null);
        tabBt.setBackground(which == BT ? new Ui.Glass(Ui.dp(18), 0x80636366) : null);
        tabWifi.setTextColor(which == WIFI ? Ui.WHITE : SUB);
        tabBt.setTextColor(which == BT ? Ui.WHITE : SUB);
        if (which == WIFI) try { wm.startScan(); } catch (Throwable ignored) {}
        refresh();
    }

    // ------------------------------------------------------------ switch state

    private boolean wifiShownOn() {
        int st = WifiManager.WIFI_STATE_UNKNOWN;
        try { st = wm.getWifiState(); } catch (Throwable ignored) {}
        boolean on = st == WifiManager.WIFI_STATE_ENABLED || st == WifiManager.WIFI_STATE_ENABLING;
        if (wifiFlipAt != 0) {
            boolean settled = wifiWant ? st == WifiManager.WIFI_STATE_ENABLED : st == WifiManager.WIFI_STATE_DISABLED;
            if (settled || System.currentTimeMillis() - wifiFlipAt > 8000) wifiFlipAt = 0;
            else return wifiWant;
        }
        return on;
    }

    private boolean btShownOn() {
        int st = BluetoothAdapter.STATE_OFF;
        try { st = ba.getState(); } catch (Throwable ignored) {}
        boolean on = st == BluetoothAdapter.STATE_ON || st == BluetoothAdapter.STATE_TURNING_ON;
        if (btFlipAt != 0) {
            boolean settled = btWant ? st == BluetoothAdapter.STATE_ON : st == BluetoothAdapter.STATE_OFF;
            if (settled || System.currentTimeMillis() - btFlipAt > 8000) btFlipAt = 0;
            else return btWant;
        }
        return on;
    }

    // ------------------------------------------------------------ building the panes

    private void refresh() {
        if (list == null || overlay == null) return;
        hero.removeAllViews();
        list.removeAllViews();
        if (tab == WIFI) wifi(); else bt();
    }

    private void wifi() {
        final boolean shown = wifiShownOn();
        boolean ready = false;
        try { ready = wm.isWifiEnabled(); } catch (Throwable ignored) {}
        WifiInfo info = null;
        try { info = wm.getConnectionInfo(); } catch (Throwable ignored) {}
        String current = info == null ? null : strip(info.getSSID());
        if (current != null && (current.isEmpty() || "<unknown ssid>".equals(current) || info.getNetworkId() == -1)) current = null;
        if (!ready) current = null;

        String status = !shown ? "Off" : !ready ? "Turning on…" : current != null ? "Connected" : "On · not connected";
        heroTop(Glyphs.WIFI, "Wi-Fi", status, WIFI, shown, new Runnable() {
            @Override public void run() {
                wifiWant = !shown;
                wifiFlipAt = System.currentTimeMillis();
                try { wm.setWifiEnabled(wifiWant); } catch (Throwable ignored) {}
                refresh();
            }
        });

        if (current != null) {
            final String cur = current;
            String sub = "Connected";
            int ip = info.getIpAddress();
            if (ip != 0) sub += "  ·  " + (ip & 255) + "." + ((ip >> 8) & 255) + "." + ((ip >> 16) & 255) + "." + ((ip >>> 24) & 255);
            connectedCard(-1, bars(level(info.getRssi()), false), cur, sub,
                    "Disconnect", new Runnable() { @Override public void run() { try { wm.disconnect(); } catch (Throwable ignored) {} refreshSoon(); } },
                    "Forget", new Runnable() { @Override public void run() { forgetWifi(cur); } });
        } else heroNote(!shown ? "Wi-Fi is off. Turn it on to join a network or your phone's hotspot."
                : ready ? "Not connected. Pick a network on the right." : "Starting Wi-Fi…");

        if (!shown || !ready) {
            header(shown ? "STARTING…" : "NETWORKS", shown);
            note(shown ? "Networks will show up in a moment." : "Turn on Wi-Fi to see networks.");
            return;
        }

        Set<String> saved = new HashSet<>();
        try {
            List<WifiConfiguration> cs = wm.getConfiguredNetworks();
            if (cs != null) for (WifiConfiguration wc : cs) saved.add(strip(wc.SSID));
        } catch (Throwable ignored) {}

        Map<String, ScanResult> best = new LinkedHashMap<>();
        try {
            for (ScanResult r : wm.getScanResults()) {
                if (r.SSID == null || r.SSID.isEmpty() || r.SSID.equals(current)) continue;
                ScanResult o = best.get(r.SSID);
                if (o == null || r.level > o.level) best.put(r.SSID, r);
            }
        } catch (Throwable ignored) {}
        List<ScanResult> mine = new ArrayList<>(), other = new ArrayList<>();
        for (ScanResult r : best.values()) (saved.contains(r.SSID) ? mine : other).add(r);
        Comparator<ScanResult> byLevel = new Comparator<ScanResult>() {
            @Override public int compare(ScanResult x, ScanResult y) { return y.level - x.level; }
        };
        Collections.sort(mine, byLevel);
        Collections.sort(other, byLevel);

        if (!mine.isEmpty()) {
            header("MY NETWORKS", false);
            netGroup(mine, true);
        }
        header("OTHER NETWORKS", true);
        if (other.isEmpty()) note("Looking for networks…");
        else netGroup(other, false);
    }

    private void netGroup(List<ScanResult> nets, final boolean isSaved) {
        LinearLayout n = group();
        boolean first = true;
        for (final ScanResult r : nets) {
            if (!first) divider(n);
            first = false;
            final boolean secure = secure(r);
            View v = row(-1, 0, r.SSID, isSaved ? "Saved · tap to join" : null, SUB, bars(level(r.level), secure), null, new Runnable() {
                @Override public void run() { join(r.SSID, secure, isSaved); }
            });
            if (isSaved) v.setOnLongClickListener(new View.OnLongClickListener() {
                @Override public boolean onLongClick(View x) { forgetWifi(r.SSID); return true; }
            });
            n.addView(v);
        }
    }

    private void bt() {
        if (ba == null) { heroTop(Glyphs.BT, "Bluetooth", "Not available", BT, false, null); note("This unit has no Bluetooth for apps."); return; }
        final boolean shown = btShownOn();
        boolean ready = false;
        try { ready = ba.isEnabled() && ba.getState() == BluetoothAdapter.STATE_ON; } catch (Throwable ignored) {}

        List<BluetoothDevice> bonded = new ArrayList<>();
        if (ready) try { bonded.addAll(ba.getBondedDevices()); } catch (Throwable ignored) {}
        final List<BluetoothDevice> on = new ArrayList<>(), off = new ArrayList<>();
        for (BluetoothDevice d : bonded) (connected(d) ? on : off).add(d);

        String status = !shown ? "Off" : !ready ? "Turning on…"
                : on.isEmpty() ? "On · not connected" : on.size() == 1 ? "Connected" : on.size() + " devices connected";
        heroTop(Glyphs.BT, "Bluetooth", status, BT, shown, new Runnable() {
            @Override public void run() {
                btWant = !shown;
                btFlipAt = System.currentTimeMillis();
                try { if (btWant) ba.enable(); else ba.disable(); } catch (Throwable ignored) {}
                refresh();
            }
        });

        for (final BluetoothDevice d : on) {
            connectedCard(typeGlyph(d), null, name(d), "Connected · music & calls",
                    "Disconnect", new Runnable() { @Override public void run() { disconnect(d); } },
                    "Forget", new Runnable() { @Override public void run() { forgetBt(d); } });
        }
        if (!shown) heroNote("Bluetooth is off. Turn it on to play music and take calls from your phone.");
        else if (!ready) heroNote("Starting Bluetooth…");
        else if (on.isEmpty()) heroNote("No phone connected. Tap your phone on the right, or pair a new one.");
        if (ready) {
            String me = null;
            try { me = ba.getName(); } catch (Throwable ignored) {}
            if (me != null && !me.isEmpty()) heroFoot("Visible as “" + me + "”");
        }

        if (!shown || !ready) {
            header("MY DEVICES", shown);
            note(shown ? "Your devices will show up in a moment." : "Turn on Bluetooth to connect your phone.");
            return;
        }

        // first open with nothing connected: look for new devices by itself
        if (!autoSearched && on.isEmpty()) {
            autoSearched = true;
            startSearch();
        }

        header("MY DEVICES", false);
        if (bonded.isEmpty()) note("No paired devices yet. New ones show below.");
        else {
            LinearLayout m = group();
            boolean first = true;
            List<BluetoothDevice> all = new ArrayList<>(on);
            all.addAll(off);
            for (final BluetoothDevice d : all) {
                if (!first) divider(m);
                first = false;
                final boolean conn = on.contains(d);
                View right;
                if (conn) right = check();
                else {
                    TextView c = Ui.text(a, 20, BLUE, Ui.SEMI);
                    c.setText("Connect");
                    c.setPadding(Ui.dp(8), Ui.dp(10), Ui.dp(4), Ui.dp(10));
                    right = c;
                }
                View v = row(typeGlyph(d), conn ? BLUE : OFF, name(d), conn ? "Connected" : "Not Connected",
                        conn ? GREEN : SUB, null, right, new Runnable() {
                    @Override public void run() { if (connected(d)) disconnect(d); else connect(d); }
                });
                v.setOnLongClickListener(new View.OnLongClickListener() {
                    @Override public boolean onLongClick(View x) { forgetBt(d); return true; }
                });
                m.addView(v);
            }
        }

        header("NEW DEVICES", searching);
        List<BluetoothDevice> fresh = new ArrayList<>();
        for (BluetoothDevice d : found.values()) {
            if (d.getBondState() == BluetoothDevice.BOND_BONDED) continue;
            String n = null;
            try { n = d.getName(); } catch (Throwable ignored) {}
            if (n == null || n.trim().isEmpty()) continue;     // nameless beacons are just noise
            fresh.add(d);
        }
        LinearLayout o = group();
        boolean first = true;
        for (final BluetoothDevice d : fresh) {
            if (!first) divider(o);
            first = false;
            boolean bonding = d.getBondState() == BluetoothDevice.BOND_BONDING;
            o.addView(row(typeGlyph(d), OFF, name(d), bonding ? "Pairing… check your phone" : "Tap to pair",
                    bonding ? BLUE : SUB, null, null, new Runnable() {
                @Override public void run() {
                    try { ba.cancelDiscovery(); d.createBond(); } catch (Throwable t) { toast("Couldn't pair"); }
                    refreshSoon();
                }
            }));
        }
        if (fresh.isEmpty()) {
            TextView t = Ui.text(a, 18, SUB, Ui.REG);
            t.setSingleLine(false);
            t.setText(searching ? "Looking for nearby devices… keep your phone's Bluetooth screen open."
                    : "Tap Search to find a new phone or speaker.");
            t.setPadding(Ui.dp(18), Ui.dp(16), Ui.dp(18), Ui.dp(14));
            o.addView(t);
        }
        divider(o);
        TextView s = Ui.text(a, 20, BLUE, Ui.SEMI);
        s.setText(searching ? "Stop Searching" : "Search for Devices");
        s.setGravity(Gravity.CENTER);
        s.setMinHeight(Ui.dp(64));
        s.setPadding(Ui.dp(18), Ui.dp(18), Ui.dp(18), Ui.dp(18));
        s.setBackground(pressBg());
        s.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                try {
                    if (searching) { ba.cancelDiscovery(); searching = false; }
                    else startSearch();
                } catch (Throwable t) { toast("Couldn't search"); }
                refreshSoon();
            }
        });
        o.addView(s, new LinearLayout.LayoutParams(-1, -2));
    }

    private void startSearch() {
        try {
            found.clear();
            if (ba.isDiscovering()) ba.cancelDiscovery();
            searching = ba.startDiscovery();
        } catch (Throwable t) { searching = false; }
    }

    // ------------------------------------------------------------ Wi-Fi actions

    private static String strip(String s) {
        if (s == null) return null;
        return s.length() > 1 && s.startsWith("\"") && s.endsWith("\"") ? s.substring(1, s.length() - 1) : s;
    }

    private static boolean secure(ScanResult r) {
        String c = r.capabilities == null ? "" : r.capabilities;
        return c.contains("WPA") || c.contains("WEP") || c.contains("PSK") || c.contains("EAP");
    }

    private static int level(int rssi) { return WifiManager.calculateSignalLevel(rssi, 4); }

    private void join(final String ssid, boolean secure, boolean saved) {
        try {
            if (saved) {
                for (WifiConfiguration wc : wm.getConfiguredNetworks()) {
                    if (ssid.equals(strip(wc.SSID))) { wm.disconnect(); wm.enableNetwork(wc.networkId, true); wm.reconnect(); toast("Joining " + ssid + "…"); return; }
                }
            }
        } catch (Throwable ignored) {}
        if (!secure) { connectWith(ssid, null); return; }
        ask("Enter the password for “" + ssid + "”", null, true, "Join", false, new Answer() {
            @Override public void ok(String pw) { connectWith(ssid, pw); }
        });
    }

    private void connectWith(String ssid, String password) {
        try {
            WifiConfiguration wc = new WifiConfiguration();
            wc.SSID = "\"" + ssid + "\"";
            if (password == null) wc.allowedKeyManagement.set(WifiConfiguration.KeyMgmt.NONE);
            else wc.preSharedKey = "\"" + password + "\"";
            int id = wm.addNetwork(wc);
            if (id < 0) { toast("Couldn't add " + ssid); return; }
            wm.saveConfiguration();
            wm.disconnect();
            wm.enableNetwork(id, true);
            wm.reconnect();
            toast("Joining " + ssid + "…");
        } catch (Throwable t) {
            toast("Couldn't join " + ssid);
        }
        refreshSoon();
    }

    private void forgetWifi(final String ssid) {
        ask("Forget “" + ssid + "”?", "The unit won't join this network by itself any more.", false, "Forget", true, new Answer() {
            @Override public void ok(String x) {
                try {
                    for (WifiConfiguration wc : wm.getConfiguredNetworks())
                        if (ssid.equals(strip(wc.SSID))) wm.removeNetwork(wc.networkId);
                    wm.saveConfiguration();
                } catch (Throwable ignored) {}
                refreshSoon();
            }
        });
    }

    // ------------------------------------------------------------ Bluetooth actions

    private static String name(BluetoothDevice d) {
        String n = null;
        try { n = d.getName(); } catch (Throwable ignored) {}
        return n == null || n.isEmpty() ? d.getAddress() : n;
    }

    private boolean connected(BluetoothDevice d) {
        try {
            if (a2dpSink != null && a2dpSink.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED) return true;
            if (hfpClient != null && hfpClient.getConnectionState(d) == BluetoothProfile.STATE_CONNECTED) return true;
        } catch (Throwable ignored) {}
        if (acl.contains(d.getAddress())) return true;
        try {          // hidden BluetoothDevice.isConnected(): true while the phone has a link to the unit
            Object r = d.getClass().getMethod("isConnected").invoke(d);
            return r instanceof Boolean && (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    /** The unit's music (A2DP sink) and calls (hands-free) profiles; their connect() is hidden, so by reflection. */
    private static boolean call(BluetoothProfile p, String m, BluetoothDevice d) {
        if (p == null) return false;
        try {
            Method x = p.getClass().getMethod(m, BluetoothDevice.class);
            Object r = x.invoke(p, d);
            return !(r instanceof Boolean) || (Boolean) r;
        } catch (Throwable t) {
            return false;
        }
    }

    private void connect(BluetoothDevice d) {
        boolean ok = call(hfpClient, "connect", d) | call(a2dpSink, "connect", d);
        if (ok) toast("Connecting to " + name(d) + "…");
        else {     // the unit keeps that for its own Bluetooth app
            toast("Opening the unit's Bluetooth to connect");
            close();
            a.openSystemSettings(android.provider.Settings.ACTION_BLUETOOTH_SETTINGS, "com.tw.bt");
        }
        refreshSoon();
    }

    private void quietConnect(BluetoothDevice d) {
        call(hfpClient, "connect", d);
        call(a2dpSink, "connect", d);
    }

    private static int typeGlyph(BluetoothDevice d) {
        try {
            android.bluetooth.BluetoothClass c = d.getBluetoothClass();
            if (c != null) switch (c.getMajorDeviceClass()) {
                case android.bluetooth.BluetoothClass.Device.Major.PHONE: return Glyphs.PHONE;
                case android.bluetooth.BluetoothClass.Device.Major.AUDIO_VIDEO: return Glyphs.SPEAKER;
                case android.bluetooth.BluetoothClass.Device.Major.COMPUTER: return Glyphs.GRID;
                default: break;
            }
        } catch (Throwable ignored) {}
        return Glyphs.BT;
    }

    private void disconnect(final BluetoothDevice d) {
        ask("Disconnect “" + name(d) + "”?", "Music and calls from this phone will stop until it connects again.", false, "Disconnect", true, new Answer() {
            @Override public void ok(String x) {
                call(a2dpSink, "disconnect", d);
                call(hfpClient, "disconnect", d);
                refreshSoon();
            }
        });
    }

    private void forgetBt(final BluetoothDevice d) {
        ask("Forget “" + name(d) + "”?", "You'll need to pair it again to use it.", false, "Forget Device", true, new Answer() {
            @Override public void ok(String x) {
                try { d.getClass().getMethod("removeBond").invoke(d); } catch (Throwable t) { toast("Couldn't forget it"); }
                refreshSoon();
            }
        });
    }

    // ------------------------------------------------------------ glass dialog (instead of the old Android pop-up)

    interface Answer { void ok(String text); }

    private FrameLayout dialog;
    private GlassKeyboard keys;

    /** iOS-style alert inside the sheet: title, optional message, optional password field, Cancel + action. */
    private void ask(String title, String message, final boolean password, String action, boolean destructive, final Answer answer) {
        if (overlay == null) return;
        dismissDialog();
        final FrameLayout layer = new FrameLayout(a);
        layer.setBackgroundColor(0x66000000);
        layer.setClickable(true);
        layer.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismissDialog(); } });

        LinearLayout card = new LinearLayout(a);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(new Ui.Glass(Ui.dp(26), 0xF72C2C2E));
        card.setClickable(true);
        card.setElevation(Ui.dp(24));

        LinearLayout top = new LinearLayout(a);
        top.setOrientation(LinearLayout.VERTICAL);
        top.setGravity(Gravity.CENTER_HORIZONTAL);
        top.setPadding(Ui.dp(26), Ui.dp(24), Ui.dp(26), Ui.dp(20));
        TextView t = Ui.text(a, 20, Ui.WHITE, Ui.SEMI);
        t.setSingleLine(false);
        t.setGravity(Gravity.CENTER);
        t.setText(title);
        top.addView(t);
        if (message != null) {
            TextView m = Ui.text(a, 15, SUB, Ui.REG);
            m.setSingleLine(false);
            m.setGravity(Gravity.CENTER);
            m.setLineSpacing(Ui.dp(2), 1f);
            m.setText(message);
            m.setPadding(0, Ui.dp(8), 0, 0);
            top.addView(m);
        }

        final TextView go = Ui.text(a, 18, destructive ? RED : BLUE, Ui.SEMI);
        EditText field = null;
        if (password) {
            LinearLayout box = new LinearLayout(a);
            box.setGravity(Gravity.CENTER_VERTICAL);
            box.setBackground(new Ui.Glass(Ui.dp(14), 0xFF1C1C1E));
            box.setPadding(Ui.dp(16), 0, Ui.dp(6), 0);
            final EditText pw = new EditText(a);
            pw.setBackground(null);
            pw.setTextColor(Ui.WHITE);
            pw.setHintTextColor(0x66EBEBF5);
            pw.setHint("Password");
            pw.setTypeface(Ui.REG);
            pw.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, Ui.sp(19));
            pw.setSingleLine(true);
            pw.setPadding(0, Ui.dp(14), 0, Ui.dp(14));
            pw.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD);
            pw.setImeOptions(android.view.inputmethod.EditorInfo.IME_ACTION_GO | android.view.inputmethod.EditorInfo.IME_FLAG_NO_EXTRACT_UI
                    | android.view.inputmethod.EditorInfo.IME_FLAG_NO_FULLSCREEN);
            box.addView(pw, MainActivity.lp(0, -2, 1));
            final TextView eye = Ui.text(a, 15, BLUE, Ui.MED);
            eye.setText("Show");
            eye.setPadding(Ui.dp(12), Ui.dp(14), Ui.dp(12), Ui.dp(14));
            eye.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) {
                    boolean hidden = (pw.getInputType() & InputType.TYPE_TEXT_VARIATION_PASSWORD) == InputType.TYPE_TEXT_VARIATION_PASSWORD;
                    int at = pw.getSelectionEnd();
                    pw.setInputType(InputType.TYPE_CLASS_TEXT | (hidden ? InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD : InputType.TYPE_TEXT_VARIATION_PASSWORD));
                    pw.setTypeface(Ui.REG);
                    pw.setSelection(Math.max(0, Math.min(at, pw.length())));
                    eye.setText(hidden ? "Hide" : "Show");
                }
            });
            box.addView(eye);
            LinearLayout.LayoutParams bl = new LinearLayout.LayoutParams(-1, -2);
            bl.topMargin = Ui.dp(18);
            top.addView(box, bl);
            // Join only lights up once the password is long enough for Wi-Fi (8+)
            go.setAlpha(0.35f);
            go.setEnabled(false);
            pw.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence x, int st, int c, int af) {}
                @Override public void onTextChanged(CharSequence x, int st, int b, int c) {}
                @Override public void afterTextChanged(android.text.Editable e) {
                    boolean ok = e.length() >= 8;
                    go.setEnabled(ok);
                    go.setAlpha(ok ? 1f : 0.35f);
                    if (keys != null) keys.setGoEnabled(ok);
                }
            });
            pw.setOnEditorActionListener(new TextView.OnEditorActionListener() {
                @Override public boolean onEditorAction(TextView v, int id, android.view.KeyEvent e) {
                    if (go.isEnabled()) go.performClick();
                    return true;
                }
            });
            field = pw;
        }
        card.addView(top, new LinearLayout.LayoutParams(-1, -2));

        View hair = new View(a);
        hair.setBackgroundColor(0x40545458);
        card.addView(hair, new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(1))));
        LinearLayout btns = new LinearLayout(a);
        TextView cancel = Ui.text(a, 18, BLUE, Ui.REG);
        cancel.setText("Cancel");
        cancel.setGravity(Gravity.CENTER);
        cancel.setBackground(pressBg());
        cancel.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { dismissDialog(); } });
        btns.addView(cancel, MainActivity.lp(0, Ui.dp(64), 1));
        View vbar = new View(a);
        vbar.setBackgroundColor(0x40545458);
        btns.addView(vbar, new LinearLayout.LayoutParams(Math.max(1, Ui.dp(1)), -1));
        go.setText(action);
        go.setGravity(Gravity.CENTER);
        go.setBackground(pressBg());
        final EditText f = field;
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String text = f == null ? null : f.getText().toString();
                dismissDialog();
                answer.ok(text);
            }
        });
        btns.addView(go, MainActivity.lp(0, Ui.dp(64), 1));
        card.addView(btns, new LinearLayout.LayoutParams(-1, -2));

        // with a keyboard coming up, sit near the top so nothing hides behind it
        FrameLayout.LayoutParams cl = new FrameLayout.LayoutParams(Ui.dp(password ? 500 : 420), -2,
                password ? Gravity.TOP | Gravity.CENTER_HORIZONTAL : Gravity.CENTER);
        if (password) cl.topMargin = Ui.dp(40);
        layer.addView(card, cl);
        // the sheet's panel has elevation 20dp, so the dialog must sit higher or it is drawn (and touched) underneath it
        layer.setOutlineProvider(null);
        layer.setElevation(Ui.dp(60));
        overlay.addView(layer, new FrameLayout.LayoutParams(-1, -1));
        dialog = layer;

        layer.setAlpha(0f);
        layer.animate().alpha(1f).setDuration(160).start();
        card.setScaleX(1.12f);
        card.setScaleY(1.12f);
        card.animate().scaleX(1f).scaleY(1f).setDuration(220).setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f)).start();

        if (f != null) {
            if (keys == null) keys = new GlassKeyboard(a);
            keys.attach(f, action, new Runnable() { @Override public void run() { if (go.isEnabled()) go.performClick(); } });
            keys.setGoEnabled(false);
            f.requestFocus();
            f.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { if (overlay != null) keys.showIn(overlay); } });
            keys.showIn(overlay);
        }
    }

    private void dismissDialog() {
        final FrameLayout d = dialog;
        if (d == null) return;
        dialog = null;
        if (keys != null) keys.hide();
        try {
            android.view.inputmethod.InputMethodManager im =
                    (android.view.inputmethod.InputMethodManager) a.getSystemService(Context.INPUT_METHOD_SERVICE);
            im.hideSoftInputFromWindow(d.getWindowToken(), 0);
        } catch (Throwable ignored) {}
        d.animate().alpha(0f).setDuration(140).withEndAction(new Runnable() {
            @Override public void run() { if (d.getParent() != null) ((android.view.ViewGroup) d.getParent()).removeView(d); }
        }).start();
    }

    private void toast(String s) { Toast.makeText(a, s, Toast.LENGTH_SHORT).show(); }

    // ------------------------------------------------------------ status card (left)

    private void heroTop(int glyph, String title, String status, int which, boolean on, final Runnable flip) {
        LinearLayout top = new LinearLayout(a);
        top.setGravity(Gravity.CENTER_VERTICAL);
        Ui.GlyphView g = new Ui.GlyphView(a, glyph, 0xFFFFFFFF);
        g.setBackground(new Ui.Glass(Ui.dp(36), on ? BLUE : OFF));
        g.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(16));
        g.scale = 0.55f;
        top.addView(g, MainActivity.sized(72, 72));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(Ui.dp(16), 0, Ui.dp(8), 0);
        TextView t = Ui.text(a, 26, Ui.WHITE, Ui.BOLD);
        t.setText(title);
        tx.addView(t);
        TextView s = Ui.text(a, 17, on && status.startsWith("Connected") ? GREEN : SUB, Ui.MED);
        s.setText(status);
        s.setPadding(0, Ui.dp(4), 0, 0);
        tx.addView(s);
        top.addView(tx, MainActivity.lp(0, -2, 1));
        if (flip != null) {
            top.addView(toggle(which, on, flip));
            top.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { flip.run(); } });
        }
        hero.addView(top, new LinearLayout.LayoutParams(-1, -2));
    }

    /** The thing you're on now, with its two buttons. */
    private void connectedCard(int glyph, View badge, String name, String sub,
                               String b1, Runnable r1, String b2, Runnable r2) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(new Ui.Glass(Ui.dp(18), CARD2));
        c.setPadding(Ui.dp(16), Ui.dp(16), Ui.dp(16), Ui.dp(14));
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        if (glyph >= 0) {
            Ui.GlyphView g = new Ui.GlyphView(a, glyph, 0xFFFFFFFF);
            g.setBackground(new Ui.Glass(Ui.dp(22), BLUE));
            g.scale = 0.55f;
            LinearLayout.LayoutParams gl = MainActivity.sized(44, 44);
            gl.rightMargin = Ui.dp(14);
            r.addView(g, gl);
        }
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(a, 23, Ui.WHITE, Ui.SEMI);
        t.setText(name);
        t.setSingleLine(true);
        tx.addView(t);
        TextView s = Ui.text(a, 16, GREEN, Ui.MED);
        s.setText("● " + sub);
        s.setPadding(0, Ui.dp(4), 0, 0);
        tx.addView(s);
        r.addView(tx, MainActivity.lp(0, -2, 1));
        if (badge != null) r.addView(badge);
        c.addView(r, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout btns = new LinearLayout(a);
        btns.setPadding(0, Ui.dp(14), 0, 0);
        btns.addView(pill(b1, Ui.WHITE, r1), MainActivity.lp(0, Ui.dp(56), 1));
        View gap = new View(a);
        btns.addView(gap, new LinearLayout.LayoutParams(Ui.dp(12), 1));
        btns.addView(pill(b2, RED, r2), MainActivity.lp(0, Ui.dp(56), 1));
        c.addView(btns, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout.LayoutParams cl = new LinearLayout.LayoutParams(-1, -2);
        cl.topMargin = Ui.dp(20);
        hero.addView(c, cl);
    }

    private TextView pill(String label, int color, final Runnable tap) {
        TextView p = Ui.text(a, 18, color, Ui.SEMI);
        p.setText(label);
        p.setGravity(Gravity.CENTER);
        p.setBackground(new Ui.Glass(Ui.dp(12), OFF));
        p.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { tap.run(); } });
        Ui.pressable(p);
        return p;
    }

    private void heroNote(String s) {
        TextView t = Ui.text(a, 17, SUB, Ui.REG);
        t.setSingleLine(false);
        t.setLineSpacing(Ui.dp(3), 1f);
        t.setText(s);
        t.setPadding(Ui.dp(2), Ui.dp(22), Ui.dp(2), 0);
        hero.addView(t);
    }

    private void heroFoot(String s) {
        TextView t = Ui.text(a, 16, 0x66EBEBF5, Ui.REG);
        t.setText(s);
        t.setPadding(Ui.dp(2), Ui.dp(20), Ui.dp(2), 0);
        hero.addView(t);
    }

    // ------------------------------------------------------------ list pieces (right)

    private LinearLayout group() {
        LinearLayout g = new LinearLayout(a);
        g.setOrientation(LinearLayout.VERTICAL);
        g.setBackground(new Ui.Glass(Ui.dp(16), CARD));
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, -2);
        l.topMargin = Ui.dp(8);
        list.addView(g, l);
        return g;
    }

    private void header(String s, boolean spin) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(18), list.getChildCount() == 0 ? Ui.dp(4) : Ui.dp(22), Ui.dp(18), 0);
        TextView t = Ui.text(a, 16, SUB, Ui.MED);
        t.setText(s);
        t.setLetterSpacing(0.04f);
        r.addView(t);
        if (spin) {
            LinearLayout.LayoutParams sl = MainActivity.sized(16, 16);
            sl.leftMargin = Ui.dp(10);
            r.addView(spinner(), sl);
        }
        list.addView(r);
    }

    private void note(String s) {
        TextView t = Ui.text(a, 17, SUB, Ui.REG);
        t.setSingleLine(false);
        t.setText(s);
        t.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(18), Ui.dp(4));
        list.addView(t);
    }

    private void divider(LinearLayout g) {
        View d = new View(a);
        d.setBackgroundColor(0x33545458);
        LinearLayout.LayoutParams l = new LinearLayout.LayoutParams(-1, Math.max(1, Ui.dp(1)));
        l.leftMargin = Ui.dp(18);
        g.addView(d, l);
    }

    /** One row: [icon] title / subtitle ........ [extra] [right] */
    private View row(int glyph, int glyphBg, String title, String sub, int subColor, View extra, View right, final Runnable tap) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.setPadding(Ui.dp(18), Ui.dp(14), Ui.dp(16), Ui.dp(14));
        r.setMinimumHeight(Ui.dp(88));
        if (glyph >= 0) {
            Ui.GlyphView g = new Ui.GlyphView(a, glyph, 0xFFFFFFFF);
            g.setBackground(new Ui.Glass(Ui.dp(24), glyphBg));
            g.scale = 0.55f;
            LinearLayout.LayoutParams gl = MainActivity.sized(48, 48);
            gl.rightMargin = Ui.dp(16);
            r.addView(g, gl);
        } else r.setPadding(Ui.dp(20), Ui.dp(14), Ui.dp(16), Ui.dp(14));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        TextView t = Ui.text(a, 22, Ui.WHITE, Ui.MED);
        t.setText(title);
        t.setSingleLine(true);
        tx.addView(t);
        if (sub != null) {
            TextView s = Ui.text(a, 16, subColor, Ui.REG);
            s.setText(sub);
            s.setPadding(0, Ui.dp(3), 0, 0);
            tx.addView(s);
        }
        r.addView(tx, MainActivity.lp(0, -2, 1));
        if (extra != null) r.addView(extra);
        if (right != null) {
            LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(-2, -2);
            rl.leftMargin = Ui.dp(12);
            r.addView(right, rl);
        }
        if (tap != null) {
            r.setClickable(true);
            r.setBackground(pressBg());
            r.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View v) { tap.run(); } });
        }
        return r;
    }

    private static android.graphics.drawable.Drawable pressBg() {
        android.graphics.drawable.StateListDrawable s = new android.graphics.drawable.StateListDrawable();
        s.addState(new int[]{android.R.attr.state_pressed}, new android.graphics.drawable.ColorDrawable(0x22FFFFFF));
        s.addState(new int[]{}, new android.graphics.drawable.ColorDrawable(0));
        return s;
    }

    private View check() {
        Ui.GlyphView g = new Ui.GlyphView(a, Glyphs.CHECK, BLUE);
        g.setLayoutParams(MainActivity.sized(28, 28));
        return g;
    }

    /** Small iOS activity spinner. */
    private View spinner() {
        return new View(a) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                float s = Math.min(getWidth(), getHeight()), w = Math.max(2f, s * 0.14f);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(w);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(SUB);
                float ang = (android.os.SystemClock.uptimeMillis() % 900L) / 900f * 360f;
                c.drawArc(w, w, s - w, s - w, ang, 270, false, p);
                if (isShown()) postInvalidateOnAnimation();
            }
        };
    }

    /** iOS switch: slides and turns green, carrying its position across list rebuilds. */
    private View toggle(final int which, final boolean on, final Runnable flip) {
        final float target = on ? 1f : 0f;
        final float[] pos = {togglePos[which] < 0 ? target : togglePos[which]};
        View v = new View(a) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                if (Math.abs(pos[0] - target) > 0.01f) { pos[0] += (target - pos[0]) * 0.28f; postInvalidateOnAnimation(); }
                else pos[0] = target;
                togglePos[which] = pos[0];
                // big switch drawn in the middle; the padding around it is extra touch area
                float l = getPaddingLeft(), t = getPaddingTop();
                float w = getWidth() - l - getPaddingRight(), h = getHeight() - t - getPaddingBottom(), r = h / 2f, k = pos[0];
                p.setColor(mix(0xFF39393D, 0xFF34C759, k));
                c.drawRoundRect(l, t, l + w, t + h, r, r, p);
                float cx = l + r + k * (w - 2 * r), cy = t + r;
                p.setColor(0x40000000);
                c.drawCircle(cx, cy + Ui.dp(1.5f), r - Ui.dp(3), p);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy, r - Ui.dp(3.5f), p);
            }
        };
        v.setPadding(Ui.dp(8), Ui.dp(8), Ui.dp(4), Ui.dp(8));
        v.setLayoutParams(MainActivity.sized(120, 80));
        v.setOnClickListener(new View.OnClickListener() { @Override public void onClick(View x) { flip.run(); } });
        return v;
    }

    private static int mix(int c0, int c1, float t) {
        int a0 = c0 >>> 24, r0 = (c0 >> 16) & 255, g0 = (c0 >> 8) & 255, b0 = c0 & 255;
        int a1 = c1 >>> 24, r1 = (c1 >> 16) & 255, g1 = (c1 >> 8) & 255, b1 = c1 & 255;
        return ((int) (a0 + (a1 - a0) * t) << 24) | ((int) (r0 + (r1 - r0) * t) << 16)
                | ((int) (g0 + (g1 - g0) * t) << 8) | (int) (b0 + (b1 - b0) * t);
    }

    /** Wi-Fi strength fan (0..3), with a small lock when it needs a password. */
    private View bars(final int lvl, final boolean lock) {
        View v = new View(a) {
            final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
            @Override protected void onDraw(Canvas c) {
                float w = getWidth(), h = getHeight();
                float s = h * 0.85f, x = w - s, y = (h - s) / 2f;
                if (lock) {
                    p.setColor(0xCCFFFFFF);
                    float lw = h * 0.36f, lx = x - lw - Ui.dp(8), ly = h * 0.42f;
                    c.drawRoundRect(lx, ly, lx + lw, ly + lw * 0.85f, lw * 0.15f, lw * 0.15f, p);
                    p.setStyle(Paint.Style.STROKE);
                    p.setStrokeWidth(Math.max(1.5f, lw * 0.16f));
                    c.drawArc(lx + lw * 0.2f, ly - lw * 0.55f, lx + lw * 0.8f, ly + lw * 0.3f, 180, 180, false, p);
                    p.setStyle(Paint.Style.FILL);
                }
                // three arcs + dot, filled up to the level
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setStrokeWidth(s * 0.11f);
                float cx = x + s / 2f, cy = y + s * 0.9f;
                for (int i = 1; i <= 3; i++) {
                    float rr = s * 0.28f * i;
                    p.setColor(lvl >= i ? 0xFFFFFFFF : 0x40FFFFFF);
                    c.drawArc(cx - rr, cy - rr, cx + rr, cy + rr, 225, 90, false, p);
                }
                p.setStyle(Paint.Style.FILL);
                p.setColor(0xFFFFFFFF);
                c.drawCircle(cx, cy - s * 0.02f, s * 0.07f, p);
            }
        };
        v.setLayoutParams(MainActivity.sized(lock ? 78 : 44, 40));
        return v;
    }
}
