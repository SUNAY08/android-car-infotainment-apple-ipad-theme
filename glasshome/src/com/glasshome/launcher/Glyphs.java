package com.glasshome.launcher;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;

/** Simple white glyphs drawn with Paths, so the app needs no image resources. */
final class Glyphs {
    static final int RADIO = 1, PHONE = 2, EQ = 3, FOLDER = 4, CAR = 5, GEAR = 6, MUSIC = 7,
            VIDEO = 8, PHOTO = 9, AUX = 10, BAG = 11, GRID = 12, PREV = 13, NEXT = 14, PLAY = 15,
            PAUSE = 16, WIFI = 17, BT = 18, SUN = 19, CLOUD = 20, RAIN = 21, STORM = 22, FOG = 23,
            SEARCH = 24, GAUGE = 25, BACK = 26, CAMERA = 27, NAV = 28, HOME = 29, APPS4 = 30, SPEAKER = 31, SPLIT = 32, MOON = 33, CHECK = 34, ANTENNA = 35, LIST = 36, COVERS = 37, SUN_CLOUD = 38, MOON_CLOUD = 39, SNOW = 40, DRIZZLE = 41, QUOTE = 42, CRESCENT = 43, EXIT = 44;

    private Glyphs() {}

    /** What a button that shows only this symbol is called, for a screen reader. */
    static String name(int glyph) {
        switch (glyph) {
            case PHONE: return "Call"; case EQ: return "Equalizer"; case GEAR: return "Settings"; case MUSIC: return "Music";
            case GRID: case APPS4: return "Apps"; case PREV: return "Previous"; case NEXT: return "Next";
            case PLAY: return "Play"; case PAUSE: return "Pause"; case WIFI: return "Wi-Fi"; case BT: return "Bluetooth";
            case SEARCH: return "Search"; case BACK: return "Back"; case NAV: return "Navigation"; case HOME: return "Home";
            case SPEAKER: return "Volume"; case LIST: return "Lyrics"; case COVERS: return "Album covers"; case QUOTE: return "Lyrics";
            case CRESCENT: return "Dark Mode"; case EXIT: return "Exit"; case SUN: return "Brightness"; case CAMERA: return "Camera";
            default: return null;
        }
    }

    private static final double SYNODIC = 29.530588853;         // days from one new moon to the next
    private static final long NEW_MOON_2000 = 947182440000L;    // a known new moon: 6 Jan 2000, 18:14 UTC

    /** Where the moon is in its cycle right now: 0 = new, 0.25 = first quarter (half), 0.5 = full, 0.75 = last quarter. */
    static double moonPhase() {
        double days = (System.currentTimeMillis() - NEW_MOON_2000) / 86400000.0;
        double f = (days % SYNODIC) / SYNODIC;
        return f < 0 ? f + 1 : f;
    }

    /** How much of the moon is lit, 0..1 (0.5 = half moon). */
    static double moonLitFraction() { return (1 - Math.cos(2 * Math.PI * moonPhase())) / 2; }

    /**
     * The lit part of the moon as seen from India (northern sky): growing moons are lit on the right,
     * shrinking ones on the left. Outer edge is a half circle; the shadow line is a half ellipse.
     */
    static Path moonLit(float cx, float cy, float r, double phase) {
        Path p = new Path();
        double lit = (1 - Math.cos(2 * Math.PI * phase)) / 2;
        if (lit < 0.015) return p;                                  // new moon: nothing lit
        if (lit > 0.985) { p.addCircle(cx, cy, r, Path.Direction.CW); return p; }   // full moon
        float rx = (float) (r * Math.abs(Math.cos(2 * Math.PI * phase)));
        RectF limb = new RectF(cx - r, cy - r, cx + r, cy + r), term = new RectF(cx - rx, cy - r, cx + rx, cy + r);
        p.arcTo(limb, -90, 180);                                    // right edge, top to bottom
        p.arcTo(term, 90, lit < 0.5 ? -180 : 180);                  // shadow line back up: crescent bulges right, gibbous left
        p.close();
        if (phase > 0.5) {                                          // waning: mirror to the left side
            android.graphics.Matrix m = new android.graphics.Matrix();
            m.setScale(-1, 1, cx, cy);
            p.transform(m);
        }
        return p;
    }

    static void draw(Canvas c, int type, float x, float y, float s, int color) {
        draw(c, type, x, y, s, color, 0xFF000000);
    }

    /** Draws glyph {@code type} in a square of side {@code s} at (x,y); {@code holeColor} fills cut-outs. */
    /** Reused per thread: every icon on screen is drawn through here, many times a second (was 3 Paints + a Path each time). */
    private static final ThreadLocal<Object[]> TOOLS = new ThreadLocal<Object[]>() {
        @Override protected Object[] initialValue() {
            return new Object[]{new Paint(Paint.ANTI_ALIAS_FLAG), new Paint(Paint.ANTI_ALIAS_FLAG), new Paint(Paint.ANTI_ALIAS_FLAG), new Path()};
        }
    };

    private static final android.graphics.PathEffect ROUND5 = new android.graphics.CornerPathEffect(5),
            ROUND7 = new android.graphics.CornerPathEffect(7);

    static void draw(Canvas c, int type, float x, float y, float s, int color, int holeColor) {
        Object[] tools = TOOLS.get();
        Paint st = (Paint) tools[0];
        st.reset();
        st.setFlags(Paint.ANTI_ALIAS_FLAG);
        st.setStyle(Paint.Style.STROKE);
        st.setStrokeCap(Paint.Cap.ROUND);
        st.setStrokeJoin(Paint.Join.ROUND);
        st.setColor(color);
        st.setStrokeWidth(Math.max(1.5f, s * 0.08f) * 100f / s);
        Paint fl = (Paint) tools[1];
        fl.reset();
        fl.setFlags(Paint.ANTI_ALIAS_FLAG);
        fl.setStyle(Paint.Style.FILL);
        fl.setColor(color);
        Paint hole = (Paint) tools[2];
        hole.reset();
        hole.setFlags(Paint.ANTI_ALIAS_FLAG);
        hole.setColor(holeColor);
        c.save();
        c.translate(x, y);
        c.scale(s / 100f, s / 100f);
        Path p = (Path) tools[3];
        p.reset();
        switch (type) {
            case RADIO:
                c.drawRoundRect(new RectF(14, 34, 86, 82), 10, 10, st);
                c.drawCircle(36, 58, 11, st);
                c.drawLine(56, 50, 74, 50, st);
                c.drawLine(56, 64, 74, 64, st);
                c.drawLine(28, 34, 66, 16, st);
                break;
            case PHONE:                                   // iOS handset: earpiece top-left, mouthpiece bottom-right
                p.moveTo(25, 10); p.cubicTo(29, 8, 33, 10, 35, 14); p.lineTo(43, 30); p.cubicTo(45, 34, 44, 38, 41, 41);
                p.lineTo(36, 45); p.cubicTo(41, 56, 46, 61, 56, 66);
                p.lineTo(60, 61); p.cubicTo(63, 58, 67, 57, 71, 59); p.lineTo(87, 67); p.cubicTo(91, 69, 93, 73, 91, 77);
                p.lineTo(87, 85); p.cubicTo(84, 90, 79, 92, 73, 91);
                p.cubicTo(40, 86, 14, 60, 9, 27); p.cubicTo(8, 21, 10, 16, 15, 13); p.close();
                c.drawPath(p, fl);
                break;
            case EQ:
                c.drawLine(26, 16, 26, 84, st); c.drawLine(50, 16, 50, 84, st); c.drawLine(74, 16, 74, 84, st);
                c.drawCircle(26, 60, 10, fl); c.drawCircle(50, 34, 10, fl); c.drawCircle(74, 66, 10, fl);
                break;
            case FOLDER:
                p.moveTo(14, 30); p.lineTo(14, 78); p.lineTo(86, 78); p.lineTo(86, 36);
                p.lineTo(48, 36); p.lineTo(40, 24); p.lineTo(14, 24); p.close();
                c.drawPath(p, fl);
                break;
            case CAR:
                p.moveTo(18, 56); p.lineTo(28, 34); p.lineTo(72, 34); p.lineTo(82, 56);
                c.drawPath(p, st);
                c.drawRoundRect(new RectF(12, 54, 88, 74), 8, 8, fl);
                c.drawCircle(30, 78, 8, fl); c.drawCircle(70, 78, 8, fl);
                break;
            case GEAR:
                for (int i = 0; i < 8; i++) {
                    c.save(); c.rotate(i * 45, 50, 50);
                    c.drawRoundRect(new RectF(43, 10, 57, 28), 3, 3, fl);
                    c.restore();
                }
                c.drawCircle(50, 50, 26, fl);
                c.drawCircle(50, 50, 11, hole);
                break;
            case MUSIC:
                c.drawLine(40, 26, 40, 72, st); c.drawLine(78, 18, 78, 64, st);
                p.moveTo(40, 26); p.lineTo(78, 18); p.lineTo(78, 30); p.lineTo(40, 38); p.close();
                c.drawPath(p, fl);
                c.drawOval(new RectF(20, 64, 42, 82), fl); c.drawOval(new RectF(58, 56, 80, 74), fl);
                break;
            case VIDEO:
            case PLAY:
                p.moveTo(30, 16); p.lineTo(84, 50); p.lineTo(30, 84); p.close();
                c.drawPath(p, fl);
                break;
            case PAUSE:
                c.drawRoundRect(new RectF(24, 16, 42, 84), 5, 5, fl);
                c.drawRoundRect(new RectF(58, 16, 76, 84), 5, 5, fl);
                break;
            case PREV:
                p.moveTo(52, 50); p.lineTo(86, 24); p.lineTo(86, 76); p.close();
                p.moveTo(16, 50); p.lineTo(50, 24); p.lineTo(50, 76); p.close();
                c.drawPath(p, fl);
                break;
            case NEXT:
                p.moveTo(48, 50); p.lineTo(14, 24); p.lineTo(14, 76); p.close();
                p.moveTo(84, 50); p.lineTo(50, 24); p.lineTo(50, 76); p.close();
                c.drawPath(p, fl);
                break;
            case PHOTO:
                c.drawRoundRect(new RectF(14, 22, 86, 78), 8, 8, st);
                p.moveTo(20, 72); p.lineTo(42, 46); p.lineTo(58, 64); p.lineTo(66, 56); p.lineTo(80, 72); p.close();
                c.drawPath(p, fl);
                c.drawCircle(66, 38, 6, fl);
                break;
            case AUX:
                c.drawRoundRect(new RectF(40, 12, 60, 50), 6, 6, fl);
                c.drawLine(50, 50, 50, 70, st);
                p.moveTo(50, 70); p.cubicTo(50, 90, 76, 90, 76, 72);
                c.drawPath(p, st);
                break;
            case BAG:
                c.drawRoundRect(new RectF(18, 36, 82, 86), 8, 8, fl);
                p.moveTo(36, 40); p.cubicTo(36, 12, 64, 12, 64, 40);
                c.drawPath(p, st);
                break;
            case GRID:
                for (int r = 0; r < 3; r++) for (int k = 0; k < 3; k++) c.drawCircle(26 + k * 24, 26 + r * 24, 8, fl);
                break;
            case APPS4:
                c.drawRoundRect(new RectF(16, 16, 44, 44), 8, 8, fl); c.drawRoundRect(new RectF(56, 16, 84, 44), 8, 8, fl);
                c.drawRoundRect(new RectF(16, 56, 44, 84), 8, 8, fl); c.drawRoundRect(new RectF(56, 56, 84, 84), 8, 8, fl);
                break;
            case HOME:
                p.moveTo(14, 48); p.lineTo(50, 16); p.lineTo(86, 48); p.lineTo(78, 48); p.lineTo(78, 84);
                p.lineTo(58, 84); p.lineTo(58, 62); p.lineTo(42, 62); p.lineTo(42, 84); p.lineTo(22, 84);
                p.lineTo(22, 48); p.close();
                c.drawPath(p, fl);
                break;
            case WIFI: {                                  // iOS style: a filled wedge and two thick bands with round ends
                st.setStrokeWidth(12f);
                st.setStrokeCap(Paint.Cap.ROUND);
                c.drawArc(new RectF(50 - 56, 84 - 56, 50 + 56, 84 + 56), 228, 84, false, st);
                c.drawArc(new RectF(50 - 34, 84 - 34, 50 + 34, 84 + 34), 228, 84, false, st);
                fl.setPathEffect(ROUND5);
                p.moveTo(50, 86); p.lineTo(50 + 14 * (float) Math.cos(Math.toRadians(312)), 84 + 14 * (float) Math.sin(Math.toRadians(312)));
                p.arcTo(new RectF(50 - 14, 84 - 14, 50 + 14, 84 + 14), 312, -84);
                p.close();
                c.drawPath(p, fl);
                break;
            }
            case BT:                                      // iOS style: the rune, bold, with rounded joints
                st.setStrokeWidth(9f);
                p.moveTo(28, 32); p.lineTo(72, 68); p.lineTo(50, 88); p.lineTo(50, 12); p.lineTo(72, 32); p.lineTo(28, 68);
                c.drawPath(p, st);
                break;
            case SUN:
                c.drawCircle(50, 50, 18, fl);
                for (int i = 0; i < 8; i++) { c.save(); c.rotate(i * 45, 50, 50); c.drawLine(50, 10, 50, 20, st); c.restore(); }
                break;
            case CLOUD:
            case RAIN:
            case STORM:
            case FOG:
            case SNOW:
            case DRIZZLE:
                c.drawCircle(38, 50, 16, fl); c.drawCircle(58, 42, 20, fl);
                c.drawRoundRect(new RectF(20, 48, 84, 66), 9, 9, fl);
                if (type == RAIN) { c.drawLine(36, 74, 32, 86, st); c.drawLine(52, 74, 48, 86, st); c.drawLine(68, 74, 64, 86, st); }
                if (type == STORM) { p.moveTo(54, 68); p.lineTo(44, 82); p.lineTo(54, 82); p.lineTo(46, 96); c.drawPath(p, st); }
                if (type == FOG) { c.drawLine(22, 78, 78, 78, st); c.drawLine(30, 90, 70, 90, st); }
                if (type == SNOW) { c.drawCircle(36, 78, 5, fl); c.drawCircle(52, 86, 5, fl); c.drawCircle(68, 78, 5, fl); c.drawCircle(44, 94, 4, fl); c.drawCircle(60, 96, 4, fl); }
                if (type == DRIZZLE) { c.drawCircle(38, 78, 3.5f, fl); c.drawCircle(52, 84, 3.5f, fl); c.drawCircle(66, 78, 3.5f, fl); c.drawCircle(45, 92, 3.5f, fl); c.drawCircle(59, 92, 3.5f, fl); }
                break;
            case SEARCH:
                c.drawCircle(44, 44, 24, st); c.drawLine(62, 62, 84, 84, st);
                break;
            case GAUGE:
                c.drawArc(new RectF(14, 22, 86, 94), 180, 180, false, st);
                c.drawLine(50, 58, 70, 38, st);
                c.drawCircle(50, 58, 6, fl);
                break;
            case BACK:
                p.moveTo(62, 18); p.lineTo(30, 50); p.lineTo(62, 82);
                c.drawPath(p, st);
                break;
            case CAMERA:
                c.drawRoundRect(new RectF(12, 30, 88, 80), 10, 10, fl);
                c.drawRoundRect(new RectF(36, 20, 64, 34), 4, 4, fl);
                c.drawCircle(50, 55, 14, hole);
                break;
            case NAV:                                     // iOS "location" arrow: filled, with softly rounded corners
                fl.setPathEffect(ROUND7);
                p.moveTo(86, 14); p.lineTo(55, 88); p.lineTo(46, 54); p.lineTo(12, 45); p.close();
                c.drawPath(p, fl);
                break;
            case SPLIT:
                c.drawRoundRect(new RectF(10, 22, 46, 78), 8, 8, fl);
                c.drawRoundRect(new RectF(54, 22, 90, 78), 8, 8, st);
                break;
            case SPEAKER:
                p.moveTo(12, 38); p.lineTo(30, 38); p.lineTo(52, 18); p.lineTo(52, 82); p.lineTo(30, 62); p.lineTo(12, 62); p.close();
                c.drawPath(p, fl);
                c.drawArc(new RectF(46, 34, 70, 66), -55, 110, false, st);
                c.drawArc(new RectF(48, 20, 88, 80), -55, 110, false, st);
                break;
            case MOON: {                                  // tonight's real moon: lit part bright, dark part faint
                Paint dark = new Paint(fl);
                dark.setAlpha(Color.alpha(color) * 46 / 255);
                c.drawCircle(50, 50, 36, dark);
                c.drawPath(moonLit(50, 50, 36, moonPhase()), fl);
                break;
            }
            case EXIT: {                                  // "Exit Theme": an open door frame with an arrow leaving it, like SF Symbols "rectangle.portrait.and.arrow.right"
                p.moveTo(50, 16); p.lineTo(30, 16); p.quadTo(18, 16, 18, 28); p.lineTo(18, 72); p.quadTo(18, 84, 30, 84); p.lineTo(50, 84);
                c.drawPath(p, st);
                c.drawLine(40, 50, 84, 50, st);
                p.reset();
                p.moveTo(68, 33); p.lineTo(85, 50); p.lineTo(68, 67);
                c.drawPath(p, st);
                break;
            }
            case CRESCENT: {                              // Dark Mode button: crescent, like SF Symbols "moon.fill"
                Path full = new Path(), bite = new Path();
                full.addCircle(48, 52, 34, Path.Direction.CW);
                bite.addCircle(70, 34, 30, Path.Direction.CW);
                full.op(bite, Path.Op.DIFFERENCE);
                c.drawPath(full, fl);
                break;
            }
            case ANTENNA: {                               // radio mast with waves, like SF Symbols "antenna.radiowaves"
                c.drawCircle(50, 40, 8, fl);
                p.moveTo(47, 48); p.lineTo(53, 48); p.lineTo(62, 90); p.lineTo(38, 90); p.close();
                c.drawPath(p, fl);
                Paint w = new Paint(st);
                w.setStrokeWidth(7.5f);
                for (int rr : new int[]{17, 31}) {
                    RectF o = new RectF(50 - rr, 40 - rr, 50 + rr, 40 + rr);
                    c.drawArc(o, 140, 80, false, w);
                    c.drawArc(o, -40, 80, false, w);
                }
                break;
            }
            case LIST:                                    // queue: three rows, a dot and a line each
                for (int r = 0; r < 3; r++) {
                    c.drawCircle(20, 26 + r * 24, 6, fl);
                    c.drawLine(36, 26 + r * 24, 84, 26 + r * 24, st);
                }
                break;
            case COVERS:                                  // cover flow: a big square with tilted ones either side
                p.moveTo(8, 30); p.lineTo(26, 36); p.lineTo(26, 64); p.lineTo(8, 70); p.close();
                p.moveTo(92, 30); p.lineTo(74, 36); p.lineTo(74, 64); p.lineTo(92, 70); p.close();
                c.drawPath(p, fl);
                c.drawRoundRect(new RectF(32, 24, 68, 76), 6, 6, fl);
                break;
            case SUN_CLOUD:                               // partly cloudy, day: yellow sun behind a cloud
            case MOON_CLOUD: {                            // partly cloudy, night: pale moon behind a cloud
                Paint back = new Paint(fl);
                if (type == SUN_CLOUD) {
                    back.setColor(0xFFFFD60A);
                    c.drawCircle(38, 38, 15, back);
                    Paint ray = new Paint(st);
                    ray.setColor(0xFFFFD60A);
                    for (int i = 0; i < 8; i++) { c.save(); c.rotate(i * 45, 38, 38); c.drawLine(38, 8, 38, 16, ray); c.restore(); }
                } else {
                    back.setColor(0x2EE5E5EA);                // tonight's real moon behind the cloud
                    c.drawCircle(38, 38, 22, back);
                    back.setColor(0xFFE5E5EA);
                    c.drawPath(moonLit(38, 38, 22, moonPhase()), back);
                }
                c.drawCircle(50, 62, 14, fl); c.drawCircle(66, 55, 17, fl);
                c.drawRoundRect(new RectF(34, 60, 90, 76), 8, 8, fl);
                break;
            }
            case QUOTE: {                                 // lyrics: a speech bubble with a quote in it, like Apple Music
                RectF b = new RectF(10, 16, 90, 70);
                c.drawRoundRect(b, 16, 16, fl);
                p.moveTo(28, 66); p.lineTo(22, 86); p.lineTo(44, 68); p.close();
                c.drawPath(p, fl);
                Paint q = new Paint(fl);
                q.setColor(holeColor);
                c.drawCircle(38, 40, 7, q); c.drawCircle(60, 40, 7, q);
                Path t1 = new Path(); t1.moveTo(44, 40); t1.quadTo(44, 54, 34, 58); t1.lineTo(33, 54); t1.quadTo(38, 50, 37, 44); t1.close();
                Path t2 = new Path(); t2.moveTo(66, 40); t2.quadTo(66, 54, 56, 58); t2.lineTo(55, 54); t2.quadTo(60, 50, 59, 44); t2.close();
                c.drawPath(t1, q); c.drawPath(t2, q);
                break;
            }
            case CHECK:
                p.moveTo(24, 52); p.lineTo(42, 70); p.lineTo(76, 32);
                c.drawPath(p, st);
                break;
            default:
                c.drawCircle(50, 50, 22, fl);
        }
        c.restore();
    }
}
