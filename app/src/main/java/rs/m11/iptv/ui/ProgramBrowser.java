package rs.m11.iptv.ui;

import android.app.AlertDialog;
import android.app.Dialog;
import android.content.Context;
import android.view.KeyEvent;
import android.view.Window;
import android.widget.ArrayAdapter;
import android.widget.Button;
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

/** Pregled kataloga i programa koristi istu TV sesiju dok korisnik pretražuje. */
final class ProgramBrowser extends Dialog {
    private final Iptv api;
    private final Consumer<String> watch;
    private final TextView heading, subtitle;
    private final ListView list;
    private final ArrayList<String> ids = new ArrayList<>();
    private final SimpleDateFormat start = new SimpleDateFormat("dd.MM. HH:mm", Locale.getDefault());
    private final SimpleDateFormat end = new SimpleDateFormat("HH:mm", Locale.getDefault());
    private final Button toggle;
    private final String activeAtOpen;
    private final String inputName;
    private final List<EpgEvent> visibleEvents = new ArrayList<>();
    private AlertDialog details;
    private boolean guide;
    private String channel;

    ProgramBrowser(Context context, Iptv api, boolean guide, Consumer<String> watch, Runnable quality,
                   String inputName, Runnable switchInput) {
        super(context, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen);
        this.api = api;
        this.inputName = inputName;
        this.watch = watch;
        this.guide = guide;
        PlaybackStatus status = api.getStatus();
        activeAtOpen = status == null ? null : status.serviceId;
        channel = activeAtOpen;
        requestWindowFeature(Window.FEATURE_NO_TITLE);
        LinearLayout page = new LinearLayout(context);
        page.setOrientation(LinearLayout.VERTICAL);
        int pad = Math.round(24 * context.getResources().getDisplayMetrics().density);
        page.setPadding(pad, pad, pad, pad);
        page.setBackgroundColor(0xff101828);
        heading = new TextView(context);
        heading.setTextSize(28);
        page.addView(heading);
        subtitle = new TextView(context);
        subtitle.setTextSize(17);
        page.addView(subtitle);

        LinearLayout actions = new LinearLayout(context);
        page.addView(actions);
        toggle = button(actions, "", this::toggleMode);
        button(actions, "Kvalitet", () -> { dismiss(); quality.run(); });
        button(actions, "Nazad na TV", this::dismiss);
        button(actions, "Ulaz: Java / C++", () -> { dismiss(); switchInput.run(); });

        list = new ListView(context);
        page.addView(list, new LinearLayout.LayoutParams(-1, 0, 1));
        list.setOnItemClickListener((parent, row, position, id) -> {
            if (this.guide) {
                showDetails(visibleEvents.get(position));
            } else {
                dismiss();
                this.watch.accept(ids.get(position));
            }
        });
        setContentView(page);
        refresh(false);
        list.requestFocus();
        if (guide) api.ensureEpgFresh();
    }

    private void showDetails(EpgEvent event) {
        String description = event.description == null || event.description.isEmpty()
                ? "Opis nije dostupan" : event.description;
        String interval = start.format(new Date(event.startUtcMs)) + " – " + start.format(new Date(event.endUtcMs));
        details = new AlertDialog.Builder(getContext())
                .setTitle(event.title)
                .setMessage(interval + "\n\n" + description)
                .setPositiveButton("Nazad", null)
                .setOnKeyListener((dialog, code, key) -> {
                    if (code != KeyEvent.KEYCODE_ESCAPE) return false;
                    if (key.getAction() == KeyEvent.ACTION_UP) dialog.dismiss();
                    return true;
                }).create();
        details.setOnDismissListener(dialog -> {
            details = null;
            int index = ids.indexOf(event.id);
            if (index >= 0 && isShowing()) {
                list.requestFocus();
                list.setSelection(index);
            }
        });
        details.show();
    }

    @Override
    public void dismiss() {
        if (details != null) details.dismiss();
        super.dismiss();
    }

    private Button button(LinearLayout actions, String label, Runnable click) {
        Button b = new Button(getContext());
        b.setText(label);
        b.setOnClickListener(v -> click.run());
        actions.addView(b);
        return b;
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

    void refresh(boolean preserveSelection) {
        String selected = preserveSelection ? selection() : null;
        ids.clear();
        visibleEvents.clear();
        List<String> labels = new ArrayList<>();
        List<Service> services = api.getServices();
        String target = null;
        for (Service s : services) if (s.id.equals(channel)) target = s.id;
        if (target == null && !services.isEmpty()) target = services.get(0).id;
        channel = target;
        heading.setText((guide ? "Programski vodič" : "Lista kanala") + "   ·   ulaz " + inputName);
        toggle.setText(guide ? "Lista kanala" : "Programski vodič");
        String hint = services.isEmpty() ? "Lista kanala još nije dostupna." : "Izaberi kanal i pritisni OK za gledanje.";
        String preferred = channel;
        for (Service s : services) {
            NowNext nn = api.getNowNext(s.id);
            if (!guide) {
                ids.add(s.id);
                labels.add(s.number + "   " + s.name + (s.id.equals(activeAtOpen) ? "   • Gledate" : "")
                        + "      " + (nn.now == null ? "Nema podataka o programu" : nn.now.title));
            } else if (s.id.equals(channel)) {
                long now = System.currentTimeMillis();
                List<EpgEvent> events = api.getEpg(channel, now - 3_600_000L, now + 86_400_000L);
                hint = "◀   " + s.number + "   " + s.name + "   ▶     Levo/desno: kanal     OK: detalji"
                        + (nn.stale ? "     Podaci možda nisu ažurni." : "")
                        + (events.isEmpty() ? "     Nema podataka o programu." : "");
                preferred = null;
                for (EpgEvent event : events) {
                    ids.add(event.id);
                    visibleEvents.add(event);
                    if (event.isOnAir(now)) preferred = event.id;
                    labels.add(start.format(new Date(event.startUtcMs)) + " – " + end.format(new Date(event.endUtcMs))
                            + (event.isOnAir(now) ? "   • Sada" : "") + "     " + event.title);
                }
            }
        }
        subtitle.setText(hint);
        list.setAdapter(new ArrayAdapter<>(getContext(), android.R.layout.simple_list_item_1, labels) {
            @Override
            public android.view.View getView(int i, android.view.View row, android.view.ViewGroup parent) {
                TextView text = (TextView) super.getView(i, row, parent);
                text.setSingleLine(false);
                text.setLayoutParams(new android.widget.AbsListView.LayoutParams(-1, -2));
                return text;
            }
        });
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
}
