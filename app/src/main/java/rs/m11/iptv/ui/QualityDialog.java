package rs.m11.iptv.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.Window;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;

import java.util.function.Consumer;

import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;

/** Izbor kvaliteta slike (Q): LOW / MEDIUM / HIGH sa rezolucijom; OK potvrđuje, Back odustaje. */
final class QualityDialog extends Dialog {

    QualityDialog(Context c, PlaybackStatus current, Consumer<Quality> choose) {
        super(c, android.R.style.Theme_Translucent_NoTitleBar);
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.55f);
            w.addFlags(android.view.WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.dialogCard(c));
        int pad = Ui.dp(c, 28);
        card.setPadding(pad, pad, pad, Ui.dp(c, 20));

        TextView title = Ui.text(c, 26, Ui.TEXT, true);
        title.setText("Izbor kvaliteta slike");
        card.addView(title);
        TextView sub = Ui.text(c, 15, Ui.TEXT2, false);
        sub.setText("Gledate: " + (current.playingQuality != null ? current.playingQuality : "—")
                + "   ·   slika se menja bez prekida");
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
        subLp.topMargin = Ui.dp(c, 8);
        subLp.bottomMargin = Ui.dp(c, 16);
        card.addView(sub, subLp);

        View focus = null;
        for (Quality q : Quality.values()) {
            View row = row(c, q, q == current.selectedQuality, () -> {
                dismiss();
                choose.accept(q);
            });
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-1, -2);
            lp.bottomMargin = Ui.dp(c, 8);
            card.addView(row, lp);
            if (q == current.selectedQuality || focus == null) focus = row;
        }

        Button cancel = Ui.button(c, "Otkaži", this::dismiss);
        LinearLayout.LayoutParams cancelLp = new LinearLayout.LayoutParams(-2, -2);
        cancelLp.gravity = Gravity.END;
        cancelLp.topMargin = Ui.dp(c, 8);
        card.addView(cancel, cancelLp);

        LinearLayout root = new LinearLayout(c);
        root.setGravity(Gravity.CENTER);
        root.addView(card, new LinearLayout.LayoutParams(Ui.dp(c, 560), -2));
        setContentView(root);
        if (focus != null) {
            View f = focus;
            f.post(f::requestFocus);
        }
    }

    private static View row(Context c, Quality q, boolean selected, Runnable click) {
        LinearLayout row = new LinearLayout(c);
        row.setOrientation(LinearLayout.HORIZONTAL);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setFocusable(true);
        row.setClickable(true);
        row.setOnClickListener(v -> click.run());
        StateListDrawable bg = new StateListDrawable();
        GradientDrawable focused = Ui.selectedRow(c); // izabrana opcija: blaga roze podloga i roze okvir
        bg.addState(new int[]{android.R.attr.state_focused}, focused);
        bg.addState(new int[]{}, Ui.rounded(0x14FFFFFF, Ui.dp(c, 12)));
        row.setBackground(bg);
        // fokus → „selected“ za decu reda, da tekst na roze podlozi bude beo
        row.setOnFocusChangeListener((v, has) -> v.setSelected(has));
        int p = Ui.dp(c, 16);
        row.setPadding(p, Ui.dp(c, 12), p, Ui.dp(c, 12));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(c, 22, Ui.TEXT, true);
        name.setText(q.name());
        top.addView(name);
        TextView tag = Ui.pill(c, Ui.qualityTag(q), Ui.NEUTRAL, 12);
        LinearLayout.LayoutParams tagLp = new LinearLayout.LayoutParams(-2, -2);
        tagLp.leftMargin = Ui.dp(c, 12);
        top.addView(tag, tagLp);
        texts.addView(top);
        TextView detail = Ui.text(c, 15, Ui.TEXT2, false);
        detail.setTextColor(Ui.selectable(Ui.TEXT2));
        detail.setText(Ui.resolution(q) + "   ·   " + Ui.bitrate(q));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-2, -2);
        dLp.topMargin = Ui.dp(c, 4);
        texts.addView(detail, dLp);
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));

        if (selected) {
            TextView mark = Ui.pill(c, "✓ Izabran", Ui.OK, 13);
            row.addView(mark);
        }
        return row;
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getKeyCode() == KeyEvent.KEYCODE_ESCAPE) {
            if (e.getAction() == KeyEvent.ACTION_UP) dismiss();
            return true;
        }
        return super.dispatchKeyEvent(e);
    }
}
