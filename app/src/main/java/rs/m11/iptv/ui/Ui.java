package rs.m11.iptv.ui;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.widget.Button;
import android.widget.TextView;

import m11.core.model.EpgEvent;
import m11.core.model.Quality;

/**
 * Zajednički vizuelni stil korisničkog interfejsa (boje, kartice, oznake, pločice kanala, dugmad, trake napretka).
 * Samo izgled – ne sadrži logiku i ne menja ponašanje aplikacije.
 */
final class Ui {
    static final int BG = 0xFF0E0F13;
    static final int SURFACE = 0xD9141519;
    static final int SURFACE_SOLID = 0xFF17181D;
    static final int SURFACE_HI = 0xFF23252C;
    static final int STROKE = 0x1AFFFFFF;
    // paleta: samo roze (sa ombre prelazom na popunjenim delovima) + crvena LIVE i narandžasta ODLOŽENO
    static final int ACCENT = 0xFFF472B6;
    static final int ACCENT_SOFT = 0x29F472B6;
    /** Tamnija roze za ombre prelaz na popunjenim delovima (dugme u fokusu, trake). */
    static final int ACCENT_DEEP = 0xFFDB2777;
    static final int LIVE = 0xFFFF4D5E;
    static final int DELAYED = 0xFFFFB547;
    static final int PAUSED = 0xFF5B6170;
    static final int NEUTRAL = 0x29FFFFFF;
    static final int OK = 0xFFF472B6;
    static final int ON_LIGHT = 0xFF101114;
    static final int TEXT = 0xFFFFFFFF;
    static final int TEXT2 = 0xFFC9CDD6;
    static final int TEXT3 = 0xFF8A909C;


    private Ui() {}

    static int dp(Context c, float v) {
        return Math.round(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, c.getResources().getDisplayMetrics()));
    }

    static TextView text(Context c, float sp, int color, boolean bold) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setTextColor(color);
        t.setIncludeFontPadding(false);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    /** Boja teksta u redu liste: u izabranom redu malo svetlija (bela), inače zadata. */
    static ColorStateList selectable(int normal) {
        int onPink = normal == TEXT ? TEXT : 0xE6FFFFFF;
        return new ColorStateList(new int[][]{{android.R.attr.state_selected}, {}}, new int[]{onPink, normal});
    }

    static GradientDrawable rounded(int color, float radiusPx) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** Preliv sa leva na desno (ili odozgo na dole) u zaobljenom pravougaoniku. */
    static GradientDrawable gradient(int from, int to, float radiusPx, boolean vertical) {
        GradientDrawable d = new GradientDrawable(vertical ? GradientDrawable.Orientation.BOTTOM_TOP
                : GradientDrawable.Orientation.LEFT_RIGHT, new int[]{from, to});
        d.setCornerRadius(radiusPx);
        return d;
    }

    /** Izabrani red (lista, vodič, kvalitet): blaga roze podloga sa roze okvirom. */
    static GradientDrawable selectedRow(Context c) {
        GradientDrawable d = rounded(ACCENT_SOFT, dp(c, 14));
        d.setStroke(dp(c, 2), ACCENT);
        return d;
    }

    static GradientDrawable card(Context c) {
        GradientDrawable d = rounded(SURFACE, dp(c, 16));
        d.setStroke(dp(c, 1), STROKE);
        return d;
    }

    /** Neprovidna kartica za dijaloge (kvalitet, detalji emisije), da se tekst ispod ne providi. */
    static GradientDrawable dialogCard(Context c) {
        GradientDrawable d = rounded(SURFACE_SOLID, dp(c, 20));
        d.setStroke(dp(c, 1), STROKE);
        return d;
    }

    /** Mala zaobljena oznaka (LIVE, PAUZA, Ulaz: C++, Gledate…). */
    static void pill(TextView t, String label, int color) {
        Context c = t.getContext();
        t.setText(label);
        t.setTextColor(color == ACCENT || color == DELAYED || color == TEXT ? ON_LIGHT : TEXT);
        t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        t.setBackground(rounded(color, dp(c, 100)));
        t.setPadding(dp(c, 10), dp(c, 3), dp(c, 10), dp(c, 4));
        t.setGravity(Gravity.CENTER);
    }

    static TextView pill(Context c, String label, int color, float sp) {
        TextView t = new TextView(c);
        t.setTextSize(sp);
        t.setIncludeFontPadding(false);
        pill(t, label, color);
        return t;
    }

    /** Dugme za daljinski: u fokusu puno roze sa ombre prelazom (svetlija → tamnija roze), inače providno. */
    static Button button(Context c, String label, Runnable click) {
        Button b = new Button(c);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextSize(15);
        b.setSingleLine(true);
        b.setTextColor(TEXT);
        b.setStateListAnimator(null);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[]{android.R.attr.state_focused}, gradient(ACCENT, ACCENT_DEEP, dp(c, 24), false));
        bg.addState(new int[]{android.R.attr.state_pressed}, gradient(ACCENT, ACCENT_DEEP, dp(c, 24), false));
        bg.addState(new int[]{}, rounded(0x1FFFFFFF, dp(c, 24)));
        b.setBackground(bg);
        b.setPadding(dp(c, 16), dp(c, 8), dp(c, 16), dp(c, 8));
        b.setMinHeight(dp(c, 40));
        b.setMinimumHeight(dp(c, 40));
        b.setOnClickListener(v -> click.run());
        return b;
    }

    /** Traka napretka emisije sa kružićem na mestu do kog je slika stigla (0–1000). */
    static ProgressLine progress(Context c) {
        return new ProgressLine(c);
    }

    /**
     * Naziv kanala za prikaz, bez oznake projekta „M11“ (npr. „M11 Vesti“ → „Vesti“). Katalog na serveru se ne
     * menja – samo ono što piše na ekranu.
     */
    static String channelName(String name) {
        if (name == null) return "";
        String n = name.trim();
        return n.regionMatches(true, 0, "M11 ", 0, 4) && n.length() > 4 ? n.substring(4).trim() : n;
    }

    /** Koliko je emisije prošlo (0–1000) u trenutku now. */
    static int progressOf(EpgEvent e, long now) {
        if (e == null || e.endUtcMs <= e.startUtcMs) return 0;
        long p = (now - e.startUtcMs) * 1000 / (e.endUtcMs - e.startUtcMs);
        return (int) Math.max(0, Math.min(1000, p));
    }

    static String qualityTag(Quality q) {
        if (q == null) return "—";
        switch (q) {
            case LOW: return "SD";
            case MEDIUM: return "HD";
            default: return "FULL HD";
        }
    }

    static String resolution(Quality q) {
        if (q == null) return "";
        switch (q) {
            case LOW: return "640×360";
            case MEDIUM: return "1280×720";
            default: return "1920×1080";
        }
    }

    static String bitrate(Quality q) {
        if (q == null) return "";
        switch (q) {
            case LOW: return "0,8 Mb/s";
            case MEDIUM: return "2,5 Mb/s";
            default: return "5 Mb/s";
        }
    }
}
