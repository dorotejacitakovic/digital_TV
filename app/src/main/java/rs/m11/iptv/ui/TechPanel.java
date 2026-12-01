package rs.m11.iptv.ui;

import android.content.Context;
import android.graphics.Typeface;
import android.text.SpannableStringBuilder;
import android.text.Spanned;
import android.text.style.ForegroundColorSpan;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.Locale;
import java.util.Map;

import m11.core.model.StreamInfo;
import m11.core.ts.PmtTable;
import m11.core.ts.StreamTypes;

/**
 * Tehnički panel (taster T): podaci iz sopstvenog PAT/PMT parsera, tokovi, RTP prijem i Timeshift bafer, složeni
 * u odeljke. Samo prikaz – vrednosti dolaze iz {@link StreamInfo} aktivnog ulaza (Java ili C++).
 */
final class TechPanel extends LinearLayout {
    private static final int OK_BG = 0xFF123524, OK_FG = 0xFF7EE2A8;
    private static final int WARN_BG = 0xFF3A2A0E, WARN_FG = 0xFFFFB547;
    private static final int ERR_BG = 0xFF3A1216, ERR_FG = 0xFFFF7A85;
    private static final int TILE = 0xFF1C1D22;
    private static final Typeface MONO = Typeface.MONOSPACE;

    TechPanel(Context c) {
        super(c);
        setOrientation(VERTICAL);
    }

    /**
     * @param channel      npr. „Sport“ (bez oznake projekta)
     * @param inputName    aktivni ulaz („Java“ / „C++“)
     * @param audioProblem razlog isključenog zvuka ili null
     */
    void update(StreamInfo si, String channel, String inputName, String audioProblem) {
        removeAllViews();
        Context c = getContext();

        LinearLayout header = row();
        TextView title = Ui.text(c, 18, Ui.TEXT, true);
        title.setText("Tehnički podaci");
        header.addView(title);
        TextView src = Ui.text(c, 13, Ui.TEXT3, false);
        src.setText("  ·  sopstveni PAT/PMT parser");
        header.addView(src);
        header.addView(new View(c), new LayoutParams(0, 1, 1));
        TextView ch = Ui.text(c, 14, Ui.TEXT2, false);
        ch.setText(si == null ? channel : channel + "  ·  program " + si.expectedProgramNumber);
        header.addView(ch);
        TextView input = Ui.pill(c, inputName, Ui.ACCENT, 13);
        LayoutParams inLp = new LayoutParams(-2, -2);
        inLp.leftMargin = Ui.dp(c, 10);
        header.addView(input, inLp);
        addView(header);

        if (si == null) {
            TextView none = Ui.text(c, 15, Ui.TEXT2, false);
            none.setText("Nema aktivnog toka");
            addView(none, topMargin(14));
            return;
        }

        // oznake stanja: zelena = u redu, narandžasta = čeka se, crvena = greška
        LinearLayout chips = row();
        switch (si.psiState) {
            case WAITING: chips.addView(chip("Čekam PAT/PMT…", WARN_BG, WARN_FG)); break;
            case TIMEOUT: chips.addView(chip("PAT/PMT nisu primljeni", ERR_BG, ERR_FG)); break;
            default: chips.addView(chip("✓ PAT/PMT primljeni", OK_BG, OK_FG)); break;
        }
        if (si.pmt != null) {
            chips.addView(si.programMismatch
                    ? chip("katalog " + si.expectedProgramNumber + " ≠ PMT " + si.pmt.programNumber + "!", ERR_BG, ERR_FG)
                    : chip("✓ katalog = PMT (" + si.pmt.programNumber + ")", OK_BG, OK_FG), chipLp());
        }
        chips.addView(si.crcErrors == 0 ? chip("CRC greške 0", OK_BG, OK_FG)
                : chip("CRC greške " + si.crcErrors, ERR_BG, ERR_FG), chipLp());
        addView(chips, topMargin(14));

        // PSI tabele
        addView(label("PSI tabele"), topMargin(16));
        if (si.pat != null) {
            for (Map.Entry<Integer, Integer> e : si.pat.programs.entrySet()) {
                addView(kv("PAT", new SpannableStringBuilder("program " + e.getKey() + " → PMT PID "), hex(e.getValue())),
                        topMargin(6));
            }
        }
        if (si.pmt != null) {
            addView(kv("PMT", new SpannableStringBuilder("program " + si.pmt.programNumber + ", PCR PID "),
                    hex(si.pmt.pcrPid)), topMargin(4));
        }
        if (si.pat == null && si.pmt == null) addView(muted("još nisu primljene"), topMargin(6));

        // tokovi iz PMT-a
        if (si.pmt != null && !si.pmt.streams.isEmpty()) {
            addView(label("Tokovi"), topMargin(16));
            for (PmtTable.Stream st : si.pmt.streams) addView(stream(st), topMargin(6));
        }

        // merenja
        LinearLayout tiles = row();
        tiles.addView(tile("Protok", grouped(si.bitrateBps / 1000) + " kb/s", Ui.TEXT), tileLp(false));
        tiles.addView(tile("RTP paketa", grouped(si.rtpPackets), Ui.TEXT), tileLp(true));
        tiles.addView(tile("Izgubljeno", grouped(si.rtpLost), si.rtpLost == 0 ? OK_FG : ERR_FG), tileLp(true));
        addView(tiles, topMargin(16));

        // Timeshift bafer
        LinearLayout bufHead = row();
        bufHead.addView(label("Timeshift bafer"), new LayoutParams(0, -2, 1));
        TextView bufVal = Ui.text(c, 13, Ui.TEXT, false);
        bufVal.setText(String.format(Locale.ROOT, "%.1f / %d s", si.bufferedMs / 1000.0, si.bufferCapacityMs / 1000)
                .replace('.', ','));
        bufHead.addView(bufVal);
        addView(bufHead, topMargin(16));
        addView(bar(si.bufferCapacityMs <= 0 ? 0f : (float) si.bufferedMs / si.bufferCapacityMs), topMargin(6));

        if (audioProblem != null) {
            TextView a = Ui.text(c, 13, ERR_FG, false);
            a.setText("Zvuk isključen – " + audioProblem);
            addView(a, topMargin(12));
        }
    }

    // ------------------------------------------------------------------ delovi

    private LinearLayout row() {
        LinearLayout r = new LinearLayout(getContext());
        r.setOrientation(HORIZONTAL);
        r.setGravity(Gravity.CENTER_VERTICAL);
        return r;
    }

    private LayoutParams topMargin(float dp) {
        LayoutParams lp = new LayoutParams(-1, -2);
        lp.topMargin = Ui.dp(getContext(), dp);
        return lp;
    }

    private LayoutParams chipLp() {
        LayoutParams lp = new LayoutParams(-2, -2);
        lp.leftMargin = Ui.dp(getContext(), 8);
        return lp;
    }

    private LayoutParams tileLp(boolean gap) {
        LayoutParams lp = new LayoutParams(0, -2, 1);
        if (gap) lp.leftMargin = Ui.dp(getContext(), 8);
        return lp;
    }

    private TextView chip(String text, int bg, int fg) {
        TextView t = Ui.text(getContext(), 13, fg, false);
        t.setText(text);
        t.setBackground(Ui.rounded(bg, Ui.dp(getContext(), 100)));
        t.setPadding(Ui.dp(getContext(), 10), Ui.dp(getContext(), 4), Ui.dp(getContext(), 10), Ui.dp(getContext(), 5));
        return t;
    }

    private TextView label(String text) {
        TextView t = Ui.text(getContext(), 12, Ui.TEXT3, false);
        t.setText(text);
        return t;
    }

    private TextView muted(String text) {
        TextView t = Ui.text(getContext(), 14, Ui.TEXT3, false);
        t.setText(text);
        return t;
    }

    /** Red „PAT  program 102 → PMT PID 0x1000“ – PID istaknut roze. */
    private View kv(String key, SpannableStringBuilder value, String pid) {
        LinearLayout r = row();
        TextView k = Ui.text(getContext(), 14, Ui.TEXT3, false);
        k.setTypeface(MONO);
        k.setText(key);
        r.addView(k, new LayoutParams(Ui.dp(getContext(), 56), -2));
        int start = value.length();
        value.append(pid);
        value.setSpan(new ForegroundColorSpan(Ui.ACCENT), start, value.length(), Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
        TextView v = Ui.text(getContext(), 14, Ui.TEXT, false);
        v.setTypeface(MONO);
        v.setText(value);
        r.addView(v);
        return r;
    }

    /** Kartica toka: vrsta, PID, stream_type i kodek. */
    private View stream(PmtTable.Stream st) {
        Context c = getContext();
        LinearLayout r = row();
        r.setBackground(Ui.rounded(TILE, Ui.dp(c, 10)));
        r.setPadding(Ui.dp(c, 12), Ui.dp(c, 8), Ui.dp(c, 12), Ui.dp(c, 8));
        TextView dot = Ui.text(c, 14, Ui.ACCENT, true);
        dot.setText(st.kind() == StreamTypes.Kind.VIDEO ? "▶" : st.kind() == StreamTypes.Kind.AUDIO ? "♪" : "•");
        r.addView(dot, new LayoutParams(Ui.dp(c, 22), -2));
        TextView kind = Ui.text(c, 14, Ui.TEXT, false);
        kind.setText(st.kind() == StreamTypes.Kind.VIDEO ? "Video" : st.kind() == StreamTypes.Kind.AUDIO ? "Audio" : "Ostalo");
        r.addView(kind, new LayoutParams(Ui.dp(c, 64), -2));
        TextView pid = Ui.text(c, 14, Ui.TEXT, false);
        pid.setTypeface(MONO);
        pid.setText(hex(st.pid));
        r.addView(pid);
        r.addView(new View(c), new LayoutParams(0, 1, 1));
        TextView type = Ui.text(c, 14, Ui.TEXT2, false);
        type.setText(String.format(Locale.ROOT, "0x%02X · %s", st.streamType, st.typeName()));
        r.addView(type);
        return r;
    }

    private View tile(String name, String value, int valueColor) {
        Context c = getContext();
        LinearLayout t = new LinearLayout(c);
        t.setOrientation(VERTICAL);
        t.setBackground(Ui.rounded(TILE, Ui.dp(c, 10)));
        t.setPadding(Ui.dp(c, 12), Ui.dp(c, 10), Ui.dp(c, 12), Ui.dp(c, 10));
        t.addView(label(name));
        TextView v = Ui.text(c, 19, valueColor, true);
        v.setText(value);
        LayoutParams lp = new LayoutParams(-2, -2);
        lp.topMargin = Ui.dp(c, 4);
        t.addView(v, lp);
        return t;
    }

    /** Traka popunjenosti bafera (roze ombre). */
    private View bar(float fraction) {
        Context c = getContext();
        float f = Math.max(0f, Math.min(1f, fraction));
        LinearLayout track = new LinearLayout(c);
        track.setBackground(Ui.rounded(0xFF2A2B31, Ui.dp(c, 3)));
        View fill = new View(c);
        fill.setBackground(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, Ui.dp(c, 3), false));
        track.addView(fill, new LayoutParams(0, Ui.dp(c, 6), f));
        track.addView(new View(c), new LayoutParams(0, Ui.dp(c, 6), 1f - f));
        return track;
    }

    private static String hex(int pid) {
        return String.format(Locale.ROOT, "0x%04X", pid);
    }

    private static String grouped(long n) {
        return String.format(Locale.ROOT, "%,d", n).replace(',', ' ');
    }
}
