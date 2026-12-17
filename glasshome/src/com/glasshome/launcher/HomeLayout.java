package com.glasshome.launcher;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * Where everything on the home screen sits: pages of 12 x 4 small squares. A normal app icon takes 2 x 2 of them, a small
 * one 1 x 1, the music card 4 x 4. Only the arithmetic (what fits where, who moves aside); HomeGrid draws it.
 */
final class HomeLayout {
    private HomeLayout() {}

    static final int COLS = 12, ROWS = 4, MAX_PAGES = 5;

    static final class Item {
        final String key;
        int page, x, y, w, h;
        /** Its app isn't on the unit right now: the place is free, but the item is remembered in case the app comes back. */
        boolean gone;

        Item(String key, int page, int x, int y, int w, int h) {
            this.key = key;
            this.page = page;
            this.x = x;
            this.y = y;
            this.w = w;
            this.h = h;
        }

        Item copy() {
            Item i = new Item(key, page, x, y, w, h);
            i.gone = gone;
            return i;
        }

        boolean hits(int page, int x, int y, int w, int h) {
            return !gone && this.page == page && this.x < x + w && x < this.x + this.w && this.y < y + h && y < this.y + this.h;
        }
    }

    static List<Item> copy(List<Item> l) {
        List<Item> out = new ArrayList<>();
        for (Item i : l) out.add(i.copy());
        return out;
    }

    static Item find(List<Item> l, String key) {
        for (Item i : l) if (i.key.equals(key)) return i;
        return null;
    }

    /** Pages in use (at least 1). */
    static int pages(List<Item> l) {
        int n = 1;
        for (Item i : l) if (!i.gone) n = Math.max(n, i.page + 1);
        return n;
    }

    private static boolean free(List<Item> l, int page, int x, int y, int w, int h) {
        if (x < 0 || y < 0 || x + w > COLS || y + h > ROWS) return false;
        for (Item i : l) if (i.hits(page, x, y, w, h)) return false;
        return true;
    }

    /** Things an even number of squares wide or high move two squares at a time, so icons stay lined up with each other. */
    private static int step(int size) { return size % 2 == 0 ? 2 : 1; }

    /** The place the thing may take that is nearest to x, y (which may be between squares). */
    static int snap(float at, int size, int limit) {
        int s = step(size);
        return Math.max(0, Math.min(limit - size, Math.round(at / s) * s));
    }

    /** The free place on a page nearest to (nearX, nearY), or null. Lined-up places first, then any. */
    static int[] spot(List<Item> l, int page, int w, int h, int nearX, int nearY) {
        for (int pass = 0; pass < 2; pass++) {
            int sx = pass == 0 ? step(w) : 1, sy = pass == 0 ? step(h) : 1;
            int[] best = null;
            int bestD = Integer.MAX_VALUE;
            for (int y = 0; y + h <= ROWS; y += sy) for (int x = 0; x + w <= COLS; x += sx) {
                int d = (x - nearX) * (x - nearX) + (y - nearY) * (y - nearY);
                if (d < bestD && free(l, page, x, y, w, h)) { bestD = d; best = new int[]{x, y}; }
            }
            if (best != null) return best;
        }
        return null;
    }

    /** Puts a new thing on the first page (from {@code from} on, then the earlier ones) with room for it. False: every page is full. */
    static boolean add(List<Item> l, Item it, int from) {
        for (int n = 0; n < MAX_PAGES; n++) {
            int p = (from + n) % MAX_PAGES;
            int[] at = spot(l, p, it.w, it.h, 0, 0);
            if (at == null) continue;
            it.page = p;
            it.x = at[0];
            it.y = at[1];
            l.add(it);
            return true;
        }
        return false;
    }

    /**
     * The layout with {@code key} at this place and size, and whatever was there moved to the nearest free places: on the
     * same page, or on the next one if this is full. Null if every page is full. {@code l} itself isn't changed.
     */
    static List<Item> place(List<Item> l, String key, int page, int x, int y, int w, int h) {
        List<Item> out = copy(l);
        Item it = find(out, key);
        if (it == null || x < 0 || y < 0 || x + w > COLS || y + h > ROWS) return null;
        it.page = page;
        it.x = x;
        it.y = y;
        it.w = w;
        it.h = h;
        List<Item> moved = new ArrayList<>();
        for (Item i : out) if (i != it && i.hits(page, x, y, w, h)) moved.add(i);
        out.removeAll(moved);
        Collections.sort(moved, new Comparator<Item>() {          // the big ones choose first: they have the fewest places
            @Override public int compare(Item a, Item b) {
                int d = b.w * b.h - a.w * a.h;
                return d != 0 ? d : a.y != b.y ? a.y - b.y : a.x - b.x;
            }
        });
        for (Item i : moved) {
            int[] at = spot(out, page, i.w, i.h, i.x, i.y);
            if (at != null) {
                i.x = at[0];
                i.y = at[1];
                out.add(i);
            } else if (!add(out, i, page + 1)) return null;       // no room left here: it goes to the next page that has some
        }
        return out;
    }

    /** Empty pages between used ones go away. */
    static void closeGaps(List<Item> l) {
        for (int p = pages(l) - 1; p >= 0; p--) {
            boolean used = false;
            for (Item i : l) if (!i.gone && i.page == p) used = true;
            if (!used) for (Item i : l) if (i.page > p) i.page--;
        }
    }

    /**
     * An app that came back (updated, installed again) may find something else in its old place: it then gets the
     * nearest free one, on its page or another.
     */
    static void settle(List<Item> l) {
        List<Item> ok = new ArrayList<>(), lost = new ArrayList<>();
        for (Item i : l) {
            if (i.gone || free(ok, i.page, i.x, i.y, i.w, i.h)) ok.add(i); else lost.add(i);
        }
        l.clear();
        l.addAll(ok);
        for (Item i : lost) {
            int[] at = spot(l, i.page, i.w, i.h, i.x, i.y);
            if (at != null) { i.x = at[0]; i.y = at[1]; l.add(i); }
            else add(l, i, 0);
        }
    }

    // ------------------------------------------------------------ saved as text: key,page,x,y,w,h|...

    static String write(List<Item> l) {
        StringBuilder b = new StringBuilder();
        for (Item i : l) {
            if (b.length() > 0) b.append('|');
            b.append(i.key).append(',').append(i.page).append(',').append(i.x).append(',').append(i.y)
                    .append(',').append(i.w).append(',').append(i.h);
        }
        return b.toString();
    }

    /** Reads what {@link #write} wrote; an entry that makes no sense is left out. Call {@link #settle} once it is known which apps are gone. */
    static List<Item> read(String s) {
        List<Item> l = new ArrayList<>();
        for (String e : s.split("\\|")) {
            String[] f = e.split(",");
            if (f.length != 6 || f[0].isEmpty() || find(l, f[0]) != null) continue;
            try {
                Item i = new Item(f[0], Integer.parseInt(f[1]), Integer.parseInt(f[2]), Integer.parseInt(f[3]),
                        Integer.parseInt(f[4]), Integer.parseInt(f[5]));
                if (i.page >= 0 && i.page < MAX_PAGES && i.x >= 0 && i.y >= 0 && i.w > 0 && i.h > 0
                        && i.x + i.w <= COLS && i.y + i.h <= ROWS) l.add(i);
            } catch (NumberFormatException ignored) {}
        }
        return l;
    }
}
