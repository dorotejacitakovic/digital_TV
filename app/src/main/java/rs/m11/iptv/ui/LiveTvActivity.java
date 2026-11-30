package rs.m11.iptv.ui;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.Intent;
import android.media.tv.TvView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;

import androidx.media3.common.util.UnstableApi;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Date;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

import m11.core.api.Ack;
import m11.core.api.IptvApi;
import m11.core.api.IptvListener;
import m11.core.model.EpgEvent;
import m11.core.model.Notice;
import m11.core.model.NowNext;
import m11.core.model.PlaybackMode;
import m11.core.model.PlaybackStatus;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.ts.PmtTable;
import rs.m11.iptv.Middleware;
import rs.m11.iptv.R;
import rs.m11.iptv.platform.AudioTest;

/**
 * Live TV aplikacija (APP-01 View + APP-02 Controller; Deo 5 – PoC). Video ide kroz sopstveni TV ulaz:
 * TvView.tune(inputId, kanal) → TIF-01 onTune → IPTV API. M11 komande (Pause, Go LIVE, kvalitet, zvuk) idu
 * direktno IPTV API-ju u istom procesu (O18: TIF timeshift API se ne koristi). Prikaz koristi samo potvrđeno
 * stanje iz statusChanged.
 *
 * <p>Tasteri (odgovori t. 20): ↑/↓ kanal, 0–9 + ENTER broj, P/razmak pauza-nastavak, V Go LIVE, L lista, E vodič, Q izbor kvaliteta, N ulaz Java/C++,
 * + / − / M zvuk, I info, T tehnički panel, Back zatvara prikaz.
 */
@UnstableApi
public final class LiveTvActivity extends Activity implements IptvListener {
    private static final long INFO_MS = 5_000;
    private static final long DIGIT_TIMEOUT_MS = 2_000;
    private static final long NOTICE_MS = 3_000;

    private final Handler main = new Handler(Looper.getMainLooper());
    /** TIF-02 upis u TV Provider: jedna nit, redom – kanali uvek pre programa (oba ulaza, bez trke). */
    private final ExecutorService provider = Executors.newSingleThreadExecutor(r -> new Thread(r, "m11-provider"));
    private Middleware mw;
    private TvView tv;
    private TextView osd, info, tech, notice, digits;
    private ProgramBrowser browser;
    private AlertDialog qualityDialog;
    private String lastRequested;
    private boolean firstTuneDone;
    private PlaybackStatus status;
    private String infoServiceShown;
    private final StringBuilder digitBuffer = new StringBuilder();
    private final Runnable commitDigits = this::commitNumber;
    private final Runnable hideInfo = () -> info.setVisibility(View.GONE);
    private final Runnable hideNotice = () -> notice.setVisibility(View.GONE);
    private Notice persistentNotice;
    private long lastProgramSync;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_live_tv);
        tv = findViewById(R.id.tv_view);
        osd = findViewById(R.id.osd);
        info = findViewById(R.id.info);
        tech = findViewById(R.id.tech);
        notice = findViewById(R.id.notice);
        digits = findViewById(R.id.digits);
        mw = Middleware.get(this, Middleware.kindOf(this, getIntent().getComponent()));
        tv.setCallback(new TvView.TvInputCallback() {
            @Override
            public void onConnectionFailed(String inputId) {
                mw.diag.e("APP", "TV ulaz nije dostupan: " + inputId + " (R01)");
                showText("TV ulaz nije dostupan", false);
            }

            @Override
            public void onVideoAvailable(String inputId) {
                mw.diag.i("APP", "TvView: video dostupan");
            }

            @Override
            public void onVideoUnavailable(String inputId, int reason) {
                mw.diag.i("APP", "TvView: video nedostupan, razlog " + reason);
            }
        });
        mw.api.subscribe(this);
        // t. 21: jačina iz aplikacije ide kroz TvView → TIF sesija → player (sistemska jačina se ne menja).
        mw.api.setVolumeOutput(v -> main.post(() -> tv.setStreamVolume(v)));
        osd.setText("Ulaz: " + mw.inputName() + "\nUčitavam kanale…");
        if (mw.api.state() == IptvApi.State.NEW) {
            mw.api.initialize();
        } else if (!mw.api.getServices().isEmpty()) {
            servicesChanged(mw.api.getServices());
        }
    }

    /** Java i C++ ulaz otvaraju ovu aktivnost (singleTask); zahtev za drugi ulaz je pokreće iznova. */
    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        if (Middleware.kindOf(this, intent.getComponent()) != mw.kind) restartWith(intent);
    }

    /** Taster N / dugme „Ulaz: Java / C++“: prelazak na drugi TV ulaz sa istim korisničkim interfejsom. */
    private void switchInput() {
        Middleware.Kind other = mw.kind == Middleware.Kind.NATIVE ? Middleware.Kind.JAVA : Middleware.Kind.NATIVE;
        mw.diag.i("APP", "prelazak na ulaz " + (other == Middleware.Kind.NATIVE ? "C++" : "Java"));
        restartWith(new Intent(Intent.ACTION_MAIN).setComponent(Middleware.liveTvComponent(this, other)));
    }

    private void restartWith(Intent intent) {
        // Plejer starog ulaza prvo otpušta Surface (dok je SurfaceView još živ), pa se tek onda zatvara TV sesija:
        // inače dekoder može da crta u već uništen Surface (DECODING_FAILED pri prelazu ulaza).
        mw.player.setSurface(null);
        tv.reset(); // stari ulaz oslobađa plejer i dekoder pre nego što novi krene
        startActivity(new Intent(intent).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK));
    }

    @Override
    protected void onDestroy() {
        if (browser != null) browser.dismiss();
        if (qualityDialog != null) qualityDialog.dismiss();
        main.removeCallbacksAndMessages(null);
        mw.api.unsubscribe(this);
        provider.shutdown(); // započeti upis u TV Provider se završava, novi se ne prihvataju
        tv.reset();
        super.onDestroy();
    }

    // ------------------------------------------------------------------ događaji middleware-a (nit MW → UI)

    @Override
    public void servicesChanged(List<Service> services) {
        runProvider(() -> {
            mw.provider.syncChannels(services); // TIF-02
            main.post(() -> {
                if (browser != null) browser.refresh(true);
                if (!firstTuneDone && !services.isEmpty()) {
                    firstTuneDone = true;
                    tuneService(services.get(0).id); // FR-006.02: najmanji broj
                }
            });
        });
    }

    /** Upis u TV Provider u niti „m11-provider“; posle onDestroy se novi upis tiho preskače. */
    private void runProvider(Runnable task) {
        try {
            provider.execute(task);
        } catch (java.util.concurrent.RejectedExecutionException ignored) {
            // aktivnost je zatvorena
        }
    }

    @Override
    public void epgChanged() {
        main.post(() -> {
            if (browser != null) browser.refresh(true);
            if (info.getVisibility() == View.VISIBLE && status != null) renderInfo(status.serviceId);
        });
        long now = System.currentTimeMillis();
        if (now - lastProgramSync < 60_000) return;
        lastProgramSync = now;
        runProvider(() -> { // posle upisa kanala (ista nit, redom), da programi imaju svoj kanal
            Map<String, List<EpgEvent>> m = new HashMap<>();
            for (Service s : mw.api.getServices()) {
                m.put(s.id, new ArrayList<>(mw.api.getEpg(s.id, now - 3_600_000L, now + 24 * 3_600_000L)));
            }
            mw.provider.syncPrograms(m); // FR-048.04
        });
    }

    @Override
    public void statusChanged(PlaybackStatus s) {
        main.post(() -> {
            PlaybackStatus prev = status;
            status = s;
            renderOsd(s);
            // FR-012.01: info dijalog posle uspešne aktivacije servisa
            if (s.serviceId != null && s.videoAvailable && !s.serviceId.equals(infoServiceShown)) {
                infoServiceShown = s.serviceId;
                renderInfo(s.serviceId);
            }
            if (prev == null || prev.tuning != s.tuning) renderOsd(s);
        });
    }

    @Override
    public void streamInfoChanged(StreamInfo si) {
        main.post(() -> {
            if (tech.getVisibility() == View.VISIBLE) renderTech(si);
        });
    }

    @Override
    public void notice(Notice n, boolean active) {
        main.post(() -> {
            if (active) {
                if (n.persistent) persistentNotice = n;
                showText(n.text, n.persistent);
            } else if (n == persistentNotice) {
                persistentNotice = null;
                notice.setVisibility(View.GONE);
            }
        });
    }

    private void showText(String text, boolean persistent) {
        notice.setText(text);
        notice.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideNotice);
        if (!persistent) main.postDelayed(hideNotice, NOTICE_MS);
    }

    // ------------------------------------------------------------------ prikaz (View)

    private void renderOsd(PlaybackStatus s) {
        StringBuilder b = new StringBuilder("Ulaz: ").append(mw.inputName()).append('\n'); // uvek vidljiv aktivni ulaz
        Service svc = find(s.serviceId);
        if (svc != null) b.append(svc.number).append("  ").append(svc.name).append('\n');
        if (s.tuning) {
            b.append("Menjam kanal…");
        } else if (s.mode == null) {
            b.append(s.signalLost ? "Nema signala" : "Čekam sliku…");
        } else {
            String mode = s.mode == PlaybackMode.PAUSED ? "❚❚ PAUZA" : s.mode == PlaybackMode.DELAYED ? "▶ ODLOŽENO" : "▶ LIVE";
            b.append(mode).append("   ").append(s.mode == PlaybackMode.PAUSED || !s.atLive ? s.positionText() : "LIVE");
        }
        b.append('\n').append("Gledate: ").append(s.playingQuality != null ? s.playingQuality : "—");
        b.append("   Izabran: ").append(s.selectedQuality);
        if (s.pendingQuality != null) b.append("  → ").append(s.pendingQuality).append(" (u toku)");
        b.append('\n').append("Zvuk: ").append(s.muted ? "UTIŠANO" : s.volume);
        osd.setText(b.toString());
    }

    private void renderInfo(String serviceId) {
        Service svc = find(serviceId);
        if (svc == null) return;
        NowNext nn = mw.api.getNowNext(serviceId);
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        StringBuilder b = new StringBuilder();
        b.append(svc.number).append("  ").append(svc.name);
        if (status != null && status.playingQuality != null) b.append("      Kvalitet: ").append(status.playingQuality);
        b.append("      Ulaz: ").append(mw.inputName());
        b.append('\n');
        if (nn.now != null) {
            b.append("Sada: ").append(hm.format(new Date(nn.now.startUtcMs))).append("–")
                    .append(hm.format(new Date(nn.now.endUtcMs))).append("  ").append(nn.now.title);
        } else {
            b.append("Nema podataka o programu");
        }
        if (nn.next != null) b.append('\n').append("Zatim: ").append(hm.format(new Date(nn.next.startUtcMs)))
                .append("  ").append(nn.next.title);
        if (nn.stale) b.append('\n').append("(podaci možda nisu ažurni)");
        info.setText(b.toString());
        info.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideInfo);
        main.postDelayed(hideInfo, INFO_MS); // FR-012.09
    }

    private void renderTech(StreamInfo si) {
        if (si == null) {
            tech.setText("Nema aktivnog toka");
            return;
        }
        StringBuilder b = new StringBuilder("TEHNIČKI PANEL (sopstveni PAT/PMT parser)\n");
        b.append(si.psiStateText()).append('\n');
        if (si.pat != null) {
            for (Map.Entry<Integer, Integer> e : si.pat.programs.entrySet()) {
                b.append(String.format(Locale.ROOT, "PAT: program_number %d → PMT PID 0x%04X%n", e.getKey(), e.getValue()));
            }
        }
        if (si.pmt != null) {
            b.append(String.format(Locale.ROOT, "PMT: program_number %d, PCR PID 0x%04X%n", si.pmt.programNumber, si.pmt.pcrPid));
            for (PmtTable.Stream st : si.pmt.streams) {
                b.append(String.format(Locale.ROOT, "  %-5s PID 0x%04X  stream_type 0x%02X (%s)%n",
                        st.kind(), st.pid, st.streamType, st.typeName()));
            }
        }
        b.append(String.format(Locale.ROOT, "Katalog: program_number %d%s%n", si.expectedProgramNumber,
                si.programMismatch ? "  ≠ PMT!" : ""));
        b.append(String.format(Locale.ROOT, "RTP: %d paketa, izgubljeno %d, %d kb/s%n", si.rtpPackets, si.rtpLost,
                si.bitrateBps / 1000));
        b.append(String.format(Locale.ROOT, "Bafer: %.1f / %d s, CRC greške: %d", si.bufferedMs / 1000.0,
                si.bufferCapacityMs / 1000, si.crcErrors));
        if (mw.player.isAudioDisabled()) {
            b.append("\nAudio: isključen – ").append(mw.player.audioDisabledReason());
        }
        tech.setText(b.toString());
    }

    private Service find(String id) {
        if (id == null) return null;
        for (Service s : mw.api.getServices()) if (s.id.equals(id)) return s;
        return null;
    }

    // ------------------------------------------------------------------ tastatura kao daljinski (Controller)

    @Override
    public boolean dispatchKeyEvent(KeyEvent e) {
        if (e.getAction() != KeyEvent.ACTION_DOWN) return super.dispatchKeyEvent(e);
        if (handleKey(e.getKeyCode(), e)) return true;
        return super.dispatchKeyEvent(e);
    }

    private boolean handleKey(int code, KeyEvent e) {
        if (code >= KeyEvent.KEYCODE_0 && code <= KeyEvent.KEYCODE_9) {
            digitBuffer.append((char) ('0' + code - KeyEvent.KEYCODE_0));
            digits.setText(digitBuffer + "_");
            digits.setVisibility(View.VISIBLE);
            main.removeCallbacks(commitDigits);
            main.postDelayed(commitDigits, DIGIT_TIMEOUT_MS); // FR-010.03
            return true;
        }
        switch (code) {
            case KeyEvent.KEYCODE_ENTER:
            case KeyEvent.KEYCODE_DPAD_CENTER:
            case KeyEvent.KEYCODE_NUMPAD_ENTER:
                if (digitBuffer.length() > 0) {
                    commitNumber(); // FR-010.02
                    return true;
                }
                openBrowser(false);
                return true;
            case KeyEvent.KEYCODE_DPAD_UP:
            case KeyEvent.KEYCODE_CHANNEL_UP:
                zap(+1);
                return true;
            case KeyEvent.KEYCODE_DPAD_DOWN:
            case KeyEvent.KEYCODE_CHANNEL_DOWN:
                zap(-1);
                return true;
            case KeyEvent.KEYCODE_P:
            case KeyEvent.KEYCODE_SPACE:
            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE:
                if (status != null && status.mode == PlaybackMode.PAUSED) mw.api.resume(); else mw.api.pause();
                return true;
            case KeyEvent.KEYCODE_V:
                mw.api.goLive();
                return true;
            case KeyEvent.KEYCODE_L:
                openBrowser(false);
                return true;
            case KeyEvent.KEYCODE_E:
            case KeyEvent.KEYCODE_GUIDE:
                openBrowser(true);
                return true;
            case KeyEvent.KEYCODE_Q:
                openQuality();
                return true;
            case KeyEvent.KEYCODE_N:
                switchInput();
                return true;
            case KeyEvent.KEYCODE_PLUS:
            case KeyEvent.KEYCODE_NUMPAD_ADD:
            case KeyEvent.KEYCODE_EQUALS:
                mw.api.volumeStep(+1);
                return true;
            case KeyEvent.KEYCODE_MINUS:
            case KeyEvent.KEYCODE_NUMPAD_SUBTRACT:
                mw.api.volumeStep(-1);
                return true;
            case KeyEvent.KEYCODE_M:
                mw.api.toggleMute();
                return true;
            case KeyEvent.KEYCODE_Z: // dijagnostika: test ton mimo playera
                showText("Test zvuka: ton 440 Hz, 1 s", false);
                AudioTest.play(this, mw.diag);
                return true;
            case KeyEvent.KEYCODE_I:
                if (status != null) renderInfo(status.serviceId);
                return true;
            case KeyEvent.KEYCODE_T:
                if (tech.getVisibility() == View.VISIBLE) {
                    tech.setVisibility(View.GONE);
                } else {
                    tech.setVisibility(View.VISIBLE);
                    renderTech(mw.api.getStreamInfo());
                }
                return true;
            case KeyEvent.KEYCODE_BACK:
            case KeyEvent.KEYCODE_ESCAPE:
                // t. 20: Back zatvara prikaz ili poništava unos broja; u gledanju ne izlazi iz aplikacije.
                if (digitBuffer.length() > 0) {
                    digitBuffer.setLength(0);
                    digits.setVisibility(View.GONE);
                    main.removeCallbacks(commitDigits);
                } else {
                    tech.setVisibility(View.GONE);
                    info.setVisibility(View.GONE);
                }
                return true;
            default:
                return false;
        }
    }

    private void commitNumber() {
        main.removeCallbacks(commitDigits);
        digits.setVisibility(View.GONE);
        if (digitBuffer.length() == 0) return;
        int n;
        try {
            n = Integer.parseInt(digitBuffer.toString());
        } catch (NumberFormatException ex) {
            n = -1;
        }
        digitBuffer.setLength(0);
        Service s = n > 0 ? mw.api.serviceByNumber(n) : null;
        if (s == null) {
            mw.api.reportInvalidNumber(); // FR-042
            return;
        }
        if (status != null && s.id.equals(status.serviceId) && !status.tuning) {
            renderInfo(s.id); // P2: već aktivan kanal – samo info
            return;
        }
        tuneService(s.id);
    }

    private void zap(int dir) {
        String from = lastRequested != null ? lastRequested : (status != null ? status.serviceId : null);
        Service next = mw.api.adjacentService(from, dir);
        if (next != null) tuneService(next.id);
    }

    /** Jedna domenska putanja za izbor servisa: TvView → TIF onTune → IptvApi.tune (bez duplog tune-a). */
    private void tuneService(String serviceId) {
        lastRequested = serviceId;
        infoServiceShown = null;
        tv.tune(mw.inputId, mw.provider.channelUri(serviceId));
    }

    private void cancelNumberEntry() {
        main.removeCallbacks(commitDigits);
        digitBuffer.setLength(0);
        digits.setVisibility(View.GONE);
    }

    private void openBrowser(boolean guide) {
        cancelNumberEntry();
        browser = new ProgramBrowser(this, mw.api, guide, id -> {
            if (status != null && id.equals(status.serviceId) && !status.tuning) renderInfo(id);
            else tuneService(id);
        }, this::openQuality, mw.inputName(), this::switchInput);
        browser.setOnDismissListener(dialog -> browser = null);
        browser.show();
    }

    private void openQuality() {
        cancelNumberEntry();
        PlaybackStatus current = mw.api.getStatus();
        if (current == null || current.tuning || current.pendingQuality != null) {
            showText("Sačekaj da se završi promena kanala ili kvaliteta.", false);
            return;
        }
        if (current.mode != PlaybackMode.LIVE || current.signalLost) {
            showText("Izbor kvaliteta je dostupan tokom gledanja uživo uz aktivan signal.", false);
            return;
        }
        Quality[] qualities = Quality.values();
        String[] names = new String[qualities.length];
        for (int i = 0; i < qualities.length; i++) names[i] = qualities[i].name();
        int selected = current.selectedQuality == null ? -1 : current.selectedQuality.ordinal();
        qualityDialog = new AlertDialog.Builder(this)
                .setTitle("Izbor kvaliteta slike")
                .setSingleChoiceItems(names, selected, (dialog, index) -> {
                    dialog.dismiss();
                    Ack ack = mw.api.setQuality(qualities[index]);
                    if (!ack.accepted) showText("Promena kvaliteta trenutno nije dostupna.", false);
                })
                .setNegativeButton("Otkaži", null)
                .setOnKeyListener((dialog, code, event) -> {
                    if (code != KeyEvent.KEYCODE_ESCAPE) return false;
                    if (event.getAction() == KeyEvent.ACTION_UP) dialog.dismiss();
                    return true;
                }).create();
        qualityDialog.setOnDismissListener(dialog -> qualityDialog = null);
        qualityDialog.show();
        qualityDialog.getListView().requestFocus();
        qualityDialog.getListView().setSelection(Math.max(0, selected));
    }
}
