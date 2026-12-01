package rs.m11.iptv.ui;

import android.app.Dialog;
import android.content.Context;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.GradientDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.BaseAdapter;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;

import m11.core.api.Iptv;
import m11.core.model.EpgEvent;
import m11.core.model.NowNext;
import m11.core.model.PlaybackStatus;
import m11.core.model.Service;

/**
 * Lista kanala i programski vodič preko slike (program se i dalje vidi desno). Pregled kataloga i programa koristi
 * istu TV sesiju dok korisnik pretražuje.
 */
final class ProgramBrowser extends Dialog {
    private final Iptv api;
    private final Consumer<String> watch;
    private final TextView heading, clock, switcher, subtitle;
    private final ListView list;
    private final RowAdapter adapter = new RowAdapter();
    private final ArrayList<String> ids = new ArrayList<>();
    private final SimpleDateFormat day = new SimpleDateFormat("dd.MM.", Locale.getDefault());
    private final SimpleDateFormat start = new SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault());
    private final SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final Button toggle;
    private final String activeAtOpen;
    private final String inputName;
    private final List<EpgEvent> visibleEvents = new ArrayList<>();
    private final List<Row> rows = new ArrayList<>();
    private Dialog details;
    private boolean guide;
    private String channel;

    /** Jedan red liste: kanal (lista kanala) ili emisija (vodič). */
    private static final class Row {
        Service service;
        NowNext nowNext;
        EpgEvent event;
        boolean watching;
    }

    ProgramBrowser(Context context, Iptv api, boolean guide, Consumer<String> watch, Runnable quality,
                   String inputName, Runnable switchInput) {
        super(context, android.R.style.Theme_Translucent_NoTitleBar_Fullscreen);
        this.api = api;
        this.inputName = inputName;
        this.watch = watch;
        this.guide = guide;
        PlaybackStatus status = api.getStatus();
        activeAtOpen = status == null ? null : status.serviceId;
        channel = activeAtOpen;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setLayout(WindowManager.LayoutParams.MATCH_PARENT, WindowManager.LayoutParams.MATCH_PARENT);
        }

        FrameLayout root = new FrameLayout(context);
        root.setBackgroundResource(rs.m11.iptv.R.drawable.bg_scrim_left);
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        page.setPadding(Ui.dp(context, 48), Ui.dp(context, 36), Ui.dp(context, 32), Ui.dp(context, 24));
        int width = Math.round(context.getResources().getDisplayMetrics().widthPixels * 0.68f);
        root.addView(page, new FrameLayout.LayoutParams(width, -1));

        LinearLayout header = new LinearLayout(context);
        header.setGravity(Gravity.CENTER_VERTICAL);
        heading = Ui.text(context, 28, Ui.TEXT, false);
        header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
        clock = Ui.text(context, 26, Ui.TEXT, false);
        clock.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        header.addView(clock);
        page.addView(header);

        switcher = Ui.text(context, 24, Ui.TEXT, true);
        LinearLayout.LayoutParams swLp = new LinearLayout.LayoutParams(-2, -2);
        swLp.topMargin = Ui.dp(context, 18);
        page.addView(switcher, swLp);
        subtitle = Ui.text(context, 16, Ui.TEXT2, false);
        LinearLayout.LayoutParams subLp = new LinearLayout.LayoutParams(-2, -2);
        subLp.topMargin = Ui.dp(context, 10);
        page.addView(subtitle, subLp);

        LinearLayout actions = new LinearLayout(context);
        LinearLayout.LayoutParams aLp = new LinearLayout.LayoutParams(-2, -2);
        aLp.topMargin = Ui.dp(context, 18);
        aLp.bottomMargin = Ui.dp(context, 14);
        page.addView(actions, aLp);
        toggle = addButton(actions, "", this::toggleMode);
        addButton(actions, "Kvalitet", () -> { dismiss(); quality.run(); });
        addButton(actions, "Nazad na TV", this::dismiss);
        addButton(actions, "Ulaz: Java / C++", () -> { dismiss(); switchInput.run(); });

        list = new ListView(context);
        list.setAdapter(adapter);
        list.setDivider(new ColorDrawable(Color.TRANSPARENT));
        list.setDividerHeight(Ui.dp(context, 6));
        GradientDrawable selector = Ui.selectedRow(context); // izabrani red: blaga roze podloga i roze okvir
        list.setSelector(selector);
        list.setDrawSelectorOnTop(false);
        list.setVerticalScrollBarEnabled(false);
        list.setClipToPadding(false);
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setOnItemClickListener((parent, row, position, id) -> {
            if (this.guide) {
                showDetails(visibleEvents.get(position));
            } else {
                dismiss();
                this.watch.accept(ids.get(position));
            }
        });
        setContentView(root);
        refresh(false);
        list.requestFocus();
        if (guide) api.ensureEpgFresh();
        list.postDelayed(tick, TICK_MS);
    }

    /** Dok je lista otvorena, trake emisija (kružić) i sat se osvežavaju dok video teče. */
    private static final long TICK_MS = 5_000;
    private final Runnable tick = new Runnable() {
        @Override
        public void run() {
            if (!isShowing()) return;
            clock.setText(hm.format(new Date()));
            adapter.notifyDataSetChanged();
            list.postDelayed(this, TICK_MS);
        }
    };

    private Button addButton(LinearLayout actions, String label, Runnable click) {
        Button b = Ui.button(getContext(), label, click);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
        lp.rightMargin = Ui.dp(getContext(), 10);
        actions.addView(b, lp);
        return b;
    }

    private void showDetails(EpgEvent event) {
        Context c = getContext();
        String description = event.description == null || event.description.isEmpty()
                ? "Opis nije dostupan" : event.description;
        String interval = start.format(new Date(event.startUtcMs)) + " – " + hm.format(new Date(event.endUtcMs));
        Dialog d = new Dialog(c, android.R.style.Theme_Translucent_NoTitleBar);
        d.requestWindowFeature(Window.FEATURE_NO_TITLE);
        Window w = d.getWindow();
        if (w != null) {
            w.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            w.setDimAmount(0.6f);
            w.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
        }
        LinearLayout card = new LinearLayout(c);
        card.setOrientation(LinearLayout.VERTICAL);
        card.setBackground(Ui.dialogCard(c));
        int pad = Ui.dp(c, 32);
        card.setPadding(pad, pad, pad, Ui.dp(c, 24));
        if (event.imageUrl != null) {
            ImageView poster = ShowImages.view(c, 14);
            LinearLayout.LayoutParams iLp = new LinearLayout.LayoutParams(-1, Ui.dp(c, 180));
            iLp.bottomMargin = Ui.dp(c, 18);
            card.addView(poster, iLp);
            ShowImages.load(poster, event.imageUrl, true);
        }
        Service svc = serviceById(event.serviceId);
        TextView chan = Ui.text(c, 15, Ui.ACCENT, true);
        chan.setText(svc == null ? "" : svc.number + "  " + Ui.channelName(svc.name));
        card.addView(chan);
        TextView title = Ui.text(c, 30, Ui.TEXT, true);
        title.setText(event.title);
        LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-2, -2);
        tLp.topMargin = Ui.dp(c, 10);
        card.addView(title, tLp);
        LinearLayout when = new LinearLayout(c);
        when.setGravity(Gravity.CENTER_VERTICAL);
        TextView time = Ui.text(c, 17, Ui.TEXT2, false);
        time.setText(interval);
        when.addView(time);
        long now = System.currentTimeMillis();
        if (event.isOnAir(now)) {
            TextView live = Ui.pill(c, "Sada", Ui.LIVE, 12);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-2, -2);
            lLp.leftMargin = Ui.dp(c, 12);
            when.addView(live, lLp);
        }
        LinearLayout.LayoutParams wLp = new LinearLayout.LayoutParams(-2, -2);
        wLp.topMargin = Ui.dp(c, 8);
        card.addView(when, wLp);
        if (event.isOnAir(now)) {
            ProgressLine p = Ui.progress(c);
            p.setProgress(Ui.progressOf(event, now));
            LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(Ui.dp(c, 320), -2);
            pLp.topMargin = Ui.dp(c, 10);
            card.addView(p, pLp);
        }
        TextView desc = Ui.text(c, 19, Ui.TEXT, false);
        desc.setText(description);
        desc.setLineSpacing(Ui.dp(c, 4), 1f);
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-1, -2);
        dLp.topMargin = Ui.dp(c, 20);
        card.addView(desc, dLp);
        Button back = Ui.button(c, "Nazad", d::dismiss);
        LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
        bLp.topMargin = Ui.dp(c, 24);
        card.addView(back, bLp);
        LinearLayout root = new LinearLayout(c);
        root.setGravity(Gravity.CENTER);
        root.addView(card, new LinearLayout.LayoutParams(Ui.dp(c, 640), -2));
        d.setContentView(root);
        d.setOnKeyListener((dialog, code, key) -> {
            if (code != KeyEvent.KEYCODE_ESCAPE) return false;
            if (key.getAction() == KeyEvent.ACTION_UP) dialog.dismiss();
            return true;
        });
        d.setOnDismissListener(dialog -> {
            details = null;
            int index = ids.indexOf(event.id);
            if (index >= 0 && isShowing()) {
                list.requestFocus();
                list.setSelection(index);
            }
        });
        details = d;
        d.show();
        back.requestFocus();
    }

    @Override
    public void dismiss() {
        list.removeCallbacks(tick);
        if (details != null) details.dismiss();
        super.dismiss();
    }

    private void toggleMode() {
        if (!guide && selection() != null) channel = selection();
        guide = !guide;
        refresh(false);
        list.requestFocus();
        if (guide) api.ensureEpgFresh();
    }

    private String selection() {
        int i = list.getSelectedItemPosition();
        return i >= 0 && i < ids.size() ? ids.get(i) : null;
    }

    private Service serviceById(String id) {
        for (Service s : api.getServices()) if (s.id.equals(id)) return s;
        return null;
    }

    void refresh(boolean preserveSelection) {
        String selected = preserveSelection ? selection() : null;
        ids.clear();
        visibleEvents.clear();
        rows.clear();
        List<Service> services = api.getServices();
        String target = null;
        for (Service s : services) if (s.id.equals(channel)) target = s.id;
        if (target == null && !services.isEmpty()) target = services.get(0).id;
        channel = target;
        long now = System.currentTimeMillis();
        heading.setText((guide ? "Programski vodič" : "Lista kanala") + "   ·   ulaz " + inputName);
        clock.setText(hm.format(new Date(now)));
        toggle.setText(guide ? "Lista kanala" : "Programski vodič");
        String hint = services.isEmpty() ? "Lista kanala još nije dostupna." : "Izaberi kanal i pritisni OK za gledanje.";
        String switchText = null;
        String preferred = channel;
        for (Service s : services) {
            NowNext nn = api.getNowNext(s.id);
            if (!guide) {
                ids.add(s.id);
                Row r = new Row();
                r.service = s;
                r.nowNext = nn;
                r.watching = s.id.equals(activeAtOpen);
                rows.add(r);
            } else if (s.id.equals(channel)) {
                List<EpgEvent> events = api.getEpg(channel, now - 3_600_000L, now + 86_400_000L);
                switchText = "◀   " + s.number + "   " + Ui.channelName(s.name) + "   ▶";
                hint = "Levo/desno: kanal   ·   OK: detalji"
                        + (nn.stale ? "   ·   Podaci možda nisu ažurni." : "")
                        + (events.isEmpty() ? "   ·   Nema podataka o programu." : "");
                preferred = null;
                for (EpgEvent event : events) {
                    ids.add(event.id);
                    visibleEvents.add(event);
                    if (event.isOnAir(now)) preferred = event.id;
                    Row r = new Row();
                    r.event = event;
                    rows.add(r);
                }
            }
        }
        switcher.setText(switchText == null ? "" : switchText);
        switcher.setVisibility(switchText == null ? View.GONE : View.VISIBLE);
        subtitle.setText(hint);
        adapter.notifyDataSetChanged();
        int index = ids.indexOf(selected);
        list.setSelection(Math.max(0, index >= 0 ? index : ids.indexOf(preferred)));
    }

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        int code = e.getKeyCode();
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        if (code == KeyEvent.KEYCODE_ESCAPE) { dismiss(); return true; }
        if (guide && (list.hasFocus() || ids.isEmpty())
                && (code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT)) {
            Service next = api.adjacentService(channel, code == KeyEvent.KEYCODE_DPAD_LEFT ? -1 : 1);
            if (next != null) { channel = next.id; refresh(false); }
            return true;
        }
        return super.dispatchKeyEvent(e);
    }

    // ------------------------------------------------------------------ redovi liste

    private final class RowAdapter extends BaseAdapter {
        @Override public int getCount() { return rows.size(); }
        @Override public Object getItem(int i) { return rows.get(i); }
        @Override public long getItemId(int i) { return i; }
        @Override public int getViewTypeCount() { return 2; }
        @Override public int getItemViewType(int i) { return rows.get(i).event != null ? 1 : 0; }

        @Override
        public View getView(int i, View convert, ViewGroup parent) {
            Row r = rows.get(i);
            return r.event != null ? eventRow(r.event) : channelRow(r);
        }
    }

    private View channelRow(Row r) {
        Context c = getContext();
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(c, 16), Ui.dp(c, 14), Ui.dp(c, 16), Ui.dp(c, 14));
        TextView number = Ui.text(c, 28, Ui.ACCENT, false);
        number.setTypeface(android.graphics.Typeface.create("sans-serif-light", android.graphics.Typeface.NORMAL));
        number.setText(Integer.toString(r.service.number));
        number.setGravity(Gravity.CENTER);
        row.addView(number, new LinearLayout.LayoutParams(Ui.dp(c, 56), -2));
        EpgEvent current = r.nowNext == null ? null : r.nowNext.now;
        if (current != null && current.imageUrl != null) {
            row.addView(thumbnail(c, current.imageUrl, 96));
        }

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView name = Ui.text(c, 21, Ui.TEXT, true);
        name.setText(Ui.channelName(r.service.name));
        top.addView(name);
        if (r.watching) {
            TextView badge = Ui.pill(c, "• Gledate", Ui.ACCENT, 12);
            LinearLayout.LayoutParams bLp = new LinearLayout.LayoutParams(-2, -2);
            bLp.leftMargin = Ui.dp(c, 12);
            top.addView(badge, bLp);
        }
        texts.addView(top);
        TextView prog = Ui.text(c, 16, Ui.TEXT2, false);
        prog.setTextColor(Ui.selectable(Ui.TEXT2));
        prog.setSingleLine(true);
        prog.setEllipsize(TextUtils.TruncateAt.END);
        prog.setText(current == null ? "Nema podataka o programu"
                : hm.format(new Date(current.startUtcMs)) + " – " + hm.format(new Date(current.endUtcMs)) + "   "
                + current.title);
        LinearLayout.LayoutParams pLp = new LinearLayout.LayoutParams(-1, -2);
        pLp.topMargin = Ui.dp(c, 6);
        texts.addView(prog, pLp);
        if (current != null) {
            ProgressLine bar = Ui.progress(c);
            bar.setProgress(Ui.progressOf(current, System.currentTimeMillis()));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(Ui.dp(c, 260), -2);
            barLp.topMargin = Ui.dp(c, 4);
            texts.addView(bar, barLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        if (r.nowNext != null && r.nowNext.next != null) {
            TextView next = Ui.text(c, 14, Ui.TEXT3, false);
            next.setTextColor(Ui.selectable(Ui.TEXT3));
            next.setGravity(Gravity.END);
            next.setMaxWidth(Ui.dp(c, 220));
            next.setMaxLines(2);
            next.setEllipsize(TextUtils.TruncateAt.END);
            next.setText("Zatim " + hm.format(new Date(r.nowNext.next.startUtcMs)) + "\n" + r.nowNext.next.title);
            row.addView(next);
        }
        return row;
    }

    private View eventRow(EpgEvent e) {
        Context c = getContext();
        long now = System.currentTimeMillis();
        boolean onAir = e.isOnAir(now);
        LinearLayout row = new LinearLayout(c);
        row.setGravity(Gravity.CENTER_VERTICAL);
        row.setPadding(Ui.dp(c, 16), Ui.dp(c, 12), Ui.dp(c, 16), Ui.dp(c, 12));

        LinearLayout when = new LinearLayout(c);
        when.setOrientation(LinearLayout.VERTICAL);
        TextView time = Ui.text(c, 18, Ui.TEXT, true);
        time.setTextColor(Ui.selectable(onAir ? Ui.ACCENT : Ui.TEXT));
        time.setText(hm.format(new Date(e.startUtcMs)) + " – " + hm.format(new Date(e.endUtcMs)));
        when.addView(time);
        TextView date = Ui.text(c, 13, Ui.TEXT3, false);
        date.setTextColor(Ui.selectable(Ui.TEXT3));
        date.setText(day.format(new Date(e.startUtcMs)));
        LinearLayout.LayoutParams dLp = new LinearLayout.LayoutParams(-2, -2);
        dLp.topMargin = Ui.dp(c, 4);
        when.addView(date, dLp);
        row.addView(when, new LinearLayout.LayoutParams(Ui.dp(c, 150), -2));
        if (e.imageUrl != null) row.addView(thumbnail(c, e.imageUrl, 112));

        LinearLayout texts = new LinearLayout(c);
        texts.setOrientation(LinearLayout.VERTICAL);
        LinearLayout top = new LinearLayout(c);
        top.setGravity(Gravity.CENTER_VERTICAL);
        TextView title = Ui.text(c, 20, Ui.TEXT, onAir);
        title.setText(e.title);
        top.addView(title);
        if (onAir) {
            TextView live = Ui.pill(c, "• Sada", Ui.LIVE, 12);
            LinearLayout.LayoutParams lLp = new LinearLayout.LayoutParams(-2, -2);
            lLp.leftMargin = Ui.dp(c, 12);
            top.addView(live, lLp);
        }
        texts.addView(top);
        if (e.description != null && !e.description.isEmpty()) {
            TextView desc = Ui.text(c, 14, Ui.TEXT3, false);
            desc.setTextColor(Ui.selectable(Ui.TEXT3));
            desc.setSingleLine(true);
            desc.setEllipsize(TextUtils.TruncateAt.END);
            desc.setText(e.description);
            LinearLayout.LayoutParams tLp = new LinearLayout.LayoutParams(-1, -2);
            tLp.topMargin = Ui.dp(c, 5);
            texts.addView(desc, tLp);
        }
        if (onAir) {
            ProgressLine bar = Ui.progress(c);
            bar.setProgress(Ui.progressOf(e, now));
            LinearLayout.LayoutParams barLp = new LinearLayout.LayoutParams(Ui.dp(c, 260), -2);
            barLp.topMargin = Ui.dp(c, 4);
            texts.addView(bar, barLp);
        }
        row.addView(texts, new LinearLayout.LayoutParams(0, -2, 1));
        return row;
    }

    /** Mala slika emisije 16:9 ispred teksta reda. */
    private static View thumbnail(Context c, String url, int widthDp) {
        ImageView img = ShowImages.view(c, 8);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(Ui.dp(c, widthDp), Ui.dp(c, widthDp * 9f / 16f));
        lp.rightMargin = Ui.dp(c, 16);
        img.setLayoutParams(lp);
        ShowImages.load(img, url, false);
        return img;
    }
}
