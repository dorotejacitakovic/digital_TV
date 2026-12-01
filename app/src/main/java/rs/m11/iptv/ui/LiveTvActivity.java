package rs.m11.iptv.ui;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.media.tv.TvView;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.PowerManager;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.ImageView;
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
import m11.core.model.Service;
import m11.core.model.StreamInfo;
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
    private View startupVideoCover;
    private boolean inputVideoAvailable;
    private int startupFrameCount = -1;
    private final Runnable checkStartupFrames = this::revealStartupVideo;
    private View info, tech, notice, digits, volumePanel, statusCard, volumeTrack, volumeFill;
    private TextView statusMode, statusPosition, statusInput, statusQuality;
    private TextView infoNumber, infoName, infoQuality, infoInput, infoClock, infoNowLabel, infoNowTitle,
            infoNowStart, infoNowEnd, infoNext, infoStale;
    private View infoProgressRow;
    private android.widget.ImageView infoImage;
    private ProgressLine infoProgress;
    private ImageView volumeIcon;
    private TextView volumeValue, digitsNumber, digitsName, noticeIcon, noticeText;
    private TechPanel techPanel;
    /** Logo kanala gore desno, iznad oznake LIVE / ODLOŽENO. */
    private ChannelLogo channelLogo;
    /** Do kada se (uptime ms) prikazuje oznaka ulaza posle prelaska, odnosno kratka potvrda (kvalitet, Go LIVE). */
    private long inputUntil, flashUntil;
    private static final long INPUT_MS = 4_000;
    private static final long FLASH_MS = 3_000;
    private final Runnable refreshOsd = () -> {
        if (this.status != null) renderOsd(this.status); else renderStartup();
    };
    private ProgramBrowser browser;
    private QualityDialog qualityDialog;
    private String lastRequested;
    private static final String LAST_CHANNEL = "last_channel_id";
    private String rememberedChannel;
    private boolean started;
    private boolean resumed;
    private final BroadcastReceiver screenReceiver = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            if (Intent.ACTION_SCREEN_OFF.equals(intent.getAction())) suspendPlayback();
            else if (Intent.ACTION_SCREEN_ON.equals(intent.getAction())) startPlaybackIfAwake();
        }
    };
    private boolean firstTuneDone;
    private PlaybackStatus status;
    private String infoServiceShown;
    /** Emisija prikazana u info traci i njen kanal (za pomeranje kružića dok video teče). */
    private EpgEvent infoEvent;
    private String infoEventService;
    private final StringBuilder digitBuffer = new StringBuilder();
    private final Runnable commitDigits = this::commitNumber;
    private final Runnable hideInfo = () -> info.setVisibility(View.GONE);
    private final Runnable hideNotice = () -> notice.setVisibility(View.GONE);
    private final Runnable hideVolume = () -> volumePanel.setVisibility(View.GONE);
    private static final long VOLUME_MS = 2_000;
    private Notice persistentNotice;
    private long lastProgramSync;

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (android.os.Build.VERSION.SDK_INT >= 33) setRecentsScreenshotEnabled(false);
        setContentView(R.layout.activity_live_tv);
        tv = findViewById(R.id.tv_view);
        startupVideoCover = findViewById(R.id.startup_video_cover);
        bindViews();
        mw = Middleware.get(this, Middleware.kindOf(this, getIntent().getComponent()));
        tv.setCallback(new TvView.TvInputCallback() {
            @Override
            public void onConnectionFailed(String inputId) {
                mw.diag.e("APP", "TV ulaz nije dostupan: " + inputId + " (R01)");
                showText("TV ulaz nije dostupan", false);
            }

            @Override
            public void onVideoAvailable(String inputId) {
                inputVideoAvailable = true;
                revealStartupVideo();
                mw.diag.i("APP", "TvView: video dostupan");
            }

            @Override
            public void onVideoUnavailable(String inputId, int reason) {
                inputVideoAvailable = false;
                mw.diag.i("APP", "TvView: video nedostupan, razlog " + reason);
            }
        });
        mw.api.subscribe(this);
        // t. 21: jačina iz aplikacije ide kroz TvView → TIF sesija → player (sistemska jačina se ne menja).
        mw.api.setVolumeOutput(v -> main.post(() -> tv.setStreamVolume(v)));
        // Oznaka aktivnog ulaza se vidi nekoliko sekundi posle pokretanja / prelaska (N), a uvek u info traci i listi.
        inputUntil = android.os.SystemClock.uptimeMillis() + INPUT_MS;
        renderStartup();
        main.postDelayed(refreshOsd, INPUT_MS + 50);
        IntentFilter screenEvents = new IntentFilter(Intent.ACTION_SCREEN_OFF);
        screenEvents.addAction(Intent.ACTION_SCREEN_ON);
        registerReceiver(screenReceiver, screenEvents);
    }

    @Override
    protected void onResume() {
        super.onResume();
        resumed = true;
        startPlaybackIfAwake();
    }

    private void startPlaybackIfAwake() {
        if (started || !resumed || !getSystemService(PowerManager.class).isInteractive()) return;
        started = true;
        rememberedChannel = getSharedPreferences("live_tv", MODE_PRIVATE).getString(LAST_CHANNEL, null);
        if (mw.api.state() == IptvApi.State.NEW) {
            mw.api.initialize();
        } else if (!mw.api.getServices().isEmpty()) {
            servicesChanged(mw.api.getServices());
        }
    }

    @Override
    protected void onPause() {
        resumed = false;
        suspendPlayback();
        super.onPause();
    }

    private void suspendPlayback() {
        main.removeCallbacks(checkStartupFrames);
        startupFrameCount = -1;
        cancelNumberEntry();
        startupVideoCover.bringToFront();
        notice.bringToFront();
        startupVideoCover.setVisibility(View.VISIBLE);
        tv.setVisibility(View.INVISIBLE);
        if (!started) return;
        inputVideoAvailable = false;
        status = null;
        started = false;
        firstTuneDone = false;
        lastRequested = null;
        mw.player.setSurface(null);
        tv.reset();
    }

    private void bindViews() {
        info = findViewById(R.id.info);
        tech = findViewById(R.id.tech);
        notice = findViewById(R.id.notice);
        digits = findViewById(R.id.digits);
        volumePanel = findViewById(R.id.volume_panel);
        statusCard = findViewById(R.id.status_card);
        statusMode = findViewById(R.id.status_mode);
        statusPosition = findViewById(R.id.status_position);
        statusInput = findViewById(R.id.status_input);
        statusQuality = findViewById(R.id.status_quality);
        channelLogo = new ChannelLogo(this);
        android.widget.LinearLayout.LayoutParams logoLp = new android.widget.LinearLayout.LayoutParams(-2, -2);
        logoLp.gravity = Gravity.END;
        logoLp.bottomMargin = Ui.dp(this, 8);
        ((ViewGroup) statusCard).addView(channelLogo, 0, logoLp);
        channelLogo.setVisibility(View.GONE);
        infoNumber = findViewById(R.id.info_number);
        // broj kanala na roze ombre pločici (kao logo kanala pri promeni kanala)
        infoNumber.setBackground(Ui.gradient(Ui.ACCENT, Ui.ACCENT_DEEP, Ui.dp(this, 24), false));
        infoNumber.setTextSize(42);
        infoNumber.setGravity(Gravity.CENTER);
        infoNumber.setTypeface(android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL));
        infoNumber.setTextColor(Ui.TEXT);
        ViewGroup.LayoutParams tileLp = infoNumber.getLayoutParams();
        tileLp.width = tileLp.height = Ui.dp(this, 88);
        infoNumber.setLayoutParams(tileLp);
        infoName = findViewById(R.id.info_name);
        infoQuality = findViewById(R.id.info_quality);
        infoInput = findViewById(R.id.info_input);
        infoClock = findViewById(R.id.info_clock);
        infoNowLabel = findViewById(R.id.info_now_label);
        infoNowTitle = findViewById(R.id.info_now_title);
        infoNowStart = findViewById(R.id.info_now_start);
        infoNowEnd = findViewById(R.id.info_now_end);
        infoNext = findViewById(R.id.info_next);
        infoStale = findViewById(R.id.info_stale);
        infoProgressRow = findViewById(R.id.info_progress_row);
        infoImage = findViewById(R.id.info_image);
        ShowImages.rounded(infoImage, 12);
        infoProgress = Ui.progress(this);
        ((FrameLayout) findViewById(R.id.info_progress_slot)).addView(infoProgress,
                new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL));
        volumeValue = findViewById(R.id.volume_value);
        volumeTrack = findViewById(R.id.volume_track);
        volumeFill = findViewById(R.id.volume_fill);
        volumeFill.setBackground(Ui.gradient(Ui.ACCENT_DEEP, Ui.ACCENT, Ui.dp(this, 3), true)); // roze ombre
        volumeIcon = findViewById(R.id.volume_icon);
        techPanel = new TechPanel(this);
        ((FrameLayout) tech).addView(techPanel);
        digitsNumber = findViewById(R.id.digits_number);
        digitsName = findViewById(R.id.digits_name);
        noticeIcon = findViewById(R.id.notice_icon);
        noticeText = findViewById(R.id.notice_text);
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
        unregisterReceiver(screenReceiver);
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
                if (started && !firstTuneDone && !services.isEmpty()) {
                    firstTuneDone = true;
                    Service saved = find(rememberedChannel);
                    tuneService(saved != null ? saved.id : services.get(0).id);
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
            revealStartupVideo();
            if (started && s.videoAvailable && !s.tuning && !s.signalLost && s.serviceId != null
                    && s.serviceId.equals(lastRequested) && !s.serviceId.equals(rememberedChannel)) {
                rememberedChannel = s.serviceId;
                getSharedPreferences("live_tv", MODE_PRIVATE).edit().putString(LAST_CHANNEL, rememberedChannel).apply();
            }
            // kratka potvrda: završena promena kvaliteta ili povratak u LIVE (Go LIVE)
            if (prev != null && ((prev.pendingQuality != null && s.pendingQuality == null)
                    || (prev.mode != null && prev.mode != PlaybackMode.LIVE && s.mode == PlaybackMode.LIVE))) {
                flashUntil = android.os.SystemClock.uptimeMillis() + FLASH_MS;
                main.removeCallbacks(refreshOsd);
                main.postDelayed(refreshOsd, FLASH_MS + 50);
            }
            renderOsd(s);
            // FR-012.01: info dijalog posle uspešne aktivacije servisa
            // (stari status prethodnog kanala ne sme da prepiše info traku kanala na koji se prelazi)
            if (s.serviceId != null && s.videoAvailable && !s.serviceId.equals(infoServiceShown)
                    && (lastRequested == null || s.serviceId.equals(lastRequested))) {
                infoServiceShown = s.serviceId;
                renderInfo(s.serviceId);
            }
            if (prev == null || prev.tuning != s.tuning) renderOsd(s);
            if (prev != null && (prev.volume != s.volume || prev.muted != s.muted)) showVolume(s);
            if (info.getVisibility() == View.VISIBLE) updateInfoProgress(); // kružić teče sa videom (1 s)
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
                showText(n.text, n.persistent, noticeColor(n));
            } else if (n == persistentNotice) {
                persistentNotice = null;
                notice.setVisibility(View.GONE);
            }
        });
    }

    private void showText(String text, boolean persistent) {
        showText(text, persistent, Ui.ACCENT);
    }

    /** Trajno obaveštenje (npr. Nema signala) stoji na sredini; kratko se pojavi pri vrhu ekrana. */
    private void showText(String text, boolean persistent, int color) {
        noticeText.setText(text);
        noticeIcon.setText(color == Ui.LIVE ? "!" : color == Ui.DELAYED ? "!" : "i");
        noticeIcon.setBackground(Ui.rounded(color, Ui.dp(this, 16)));
        FrameLayout.LayoutParams lp = (FrameLayout.LayoutParams) notice.getLayoutParams();
        lp.gravity = persistent ? Gravity.CENTER : Gravity.TOP | Gravity.CENTER_HORIZONTAL;
        lp.topMargin = persistent ? 0 : Ui.dp(this, 32);
        notice.setLayoutParams(lp);
        notice.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideNotice);
        if (!persistent) main.postDelayed(hideNotice, NOTICE_MS);
    }

    /** Boja obaveštenja: crvena = nema slike/greška, narandžasta = upozorenje, plava = informacija. */
    private static int noticeColor(Notice n) {
        switch (n) {
            case NO_SIGNAL:
            case SIGNAL_UNAVAILABLE:
            case CHANNEL_UNAVAILABLE:
            case QUALITY_CHANGE_FAILED:
                return Ui.LIVE;
            case REST_UNAVAILABLE:
            case EPG_STALE:
            case PAUSE_POSITION_EXPIRED:
                return Ui.DELAYED;
            default:
                return Ui.ACCENT;
        }
    }

    /** Mala uspravna traka jačine uz desnu ivicu, samo kratko posle + / − / M. */
    private void showVolume(PlaybackStatus s) {
        int level = s.muted ? 0 : s.volume;
        volumeValue.setText(Integer.toString(level));
        volumeValue.setTextColor(s.muted ? Ui.TEXT3 : Ui.TEXT);
        volumeIcon.setImageResource(s.muted ? R.drawable.ic_volume_off : R.drawable.ic_volume);
        ViewGroup.LayoutParams lp = volumeFill.getLayoutParams();
        lp.height = Math.round(volumeTrack.getLayoutParams().height * level / 100f);
        volumeFill.setLayoutParams(lp);
        volumePanel.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideVolume);
        main.postDelayed(hideVolume, VOLUME_MS);
    }

    // ------------------------------------------------------------------ prikaz (View)

    /** Pre prvog statusa: samo oznaka ulaza i „Učitavam kanale…“. */
    private void renderStartup() {
        boolean showInput = android.os.SystemClock.uptimeMillis() < inputUntil;
        Ui.pill(statusMode, "Učitavam kanale…", Ui.PAUSED);
        channelLogo.setVisibility(View.GONE);
        statusMode.setVisibility(View.VISIBLE);
        statusPosition.setVisibility(View.GONE);
        statusQuality.setVisibility(View.GONE);
        Ui.pill(statusInput, "Ulaz: " + mw.inputName(), Ui.ACCENT);
        statusInput.setVisibility(showInput ? View.VISIBLE : View.GONE);
        frameStatus(showInput);
        statusCard.setVisibility(View.VISIBLE);
    }

    /** Okvir oko statusa samo kad uz oznaku režima stoji još nešto (ulaz posle prelaska, kvalitet). */
    private void frameStatus(boolean framed) {
        if (framed) {
            statusCard.setBackground(Ui.card(this));
            int p = Ui.dp(this, 12);
            statusCard.setPadding(p, Ui.dp(this, 10), p, Ui.dp(this, 10));
        } else {
            statusCard.setBackground(null);
            statusCard.setPadding(0, 0, 0, 0);
        }
    }

    /**
     * Status gore desno: uvek mala oznaka režima (● LIVE, ❚❚ PAUZA, ▶ ODLOŽENO sa zaostatkom, promena kanala,
     * čekanje slike); promena kvaliteta (i kratka potvrda posle nje) i oznaka ulaza nekoliko sekundi posle prelaska.
     * Kvalitet, emisija i ulaz su inače u info traci (taster I).
     */
    private void renderOsd(PlaybackStatus s) {
        long now = android.os.SystemClock.uptimeMillis();
        boolean showInput = now < inputUntil;
        boolean flash = now < flashUntil;
        String position = "";
        boolean important = true; // oznaka režima (LIVE / PAUZA / ODLOŽENO) se uvek vidi
        if (s.tuning) {
            Ui.pill(statusMode, "Menjam kanal…", Ui.PAUSED);
        } else if (s.mode == null) {
            Ui.pill(statusMode, s.signalLost ? "Nema signala" : "Čekam sliku…", s.signalLost ? Ui.LIVE : Ui.PAUSED);
        } else if (s.mode == PlaybackMode.PAUSED) {
            Ui.pill(statusMode, "❚❚ PAUZA", Ui.PAUSED);
            position = s.positionText();
        } else if (s.mode == PlaybackMode.DELAYED) {
            Ui.pill(statusMode, "▶ ODLOŽENO", Ui.DELAYED);
            position = s.positionText();
        } else {
            Ui.pill(statusMode, "● LIVE", Ui.LIVE);
            // u LIVE-u samo oznaka, bez zaostatka (zaostatak se prikazuje u pauzi i odloženom gledanju)
        }
        statusPosition.setText(position);
        statusPosition.setVisibility(position.isEmpty() ? View.GONE : View.VISIBLE);
        // pri promeni kanala logo odmah pokazuje kanal na koji se prelazi
        showLogo(lastRequested != null ? lastRequested : s.serviceId);

        boolean qualityLine = s.pendingQuality != null || flash;
        if (qualityLine) {
            StringBuilder q = new StringBuilder("Gledate: ").append(s.playingQuality != null ? s.playingQuality : "—")
                    .append("  ·  Izabran: ").append(s.selectedQuality);
            if (s.pendingQuality != null) q.append("  → ").append(s.pendingQuality).append(" (u toku)");
            statusQuality.setText(q.toString());
            statusQuality.setTextColor(s.pendingQuality != null ? Ui.DELAYED : Ui.TEXT2);
        }
        statusQuality.setVisibility(qualityLine ? View.VISIBLE : View.GONE);

        Ui.pill(statusInput, "Ulaz: " + mw.inputName(), Ui.ACCENT);
        statusInput.setVisibility(showInput ? View.VISIBLE : View.GONE);
        statusMode.setVisibility(important || flash || showInput ? View.VISIBLE : View.GONE);
        frameStatus(showInput || qualityLine);
        statusCard.setVisibility(important || qualityLine || flash || showInput ? View.VISIBLE : View.GONE);
    }

    /** Logo kanala gore desno; sakriven dok kanal nije poznat. */
    private void showLogo(String serviceId) {
        Service svc = find(serviceId);
        if (svc == null) {
            channelLogo.setVisibility(View.GONE);
            return;
        }
        channelLogo.setChannel(svc.id, Ui.channelName(svc.name));
        channelLogo.setVisibility(View.VISIBLE);
    }

    /**
     * Kružić na traci emisije = mesto do kog je slika stigla; pomera se svake sekunde dok je info traka otvorena
     * (u pauzi i odloženom gledanju zaostaje za sadašnjim trenutkom za zaostatak).
     */
    private void updateInfoProgress() {
        if (infoEvent == null) return;
        long now = System.currentTimeMillis();
        long watching = status != null && infoEventService.equals(status.serviceId) && status.mode != null
                && status.mode != PlaybackMode.LIVE ? now - status.lagMs : now;
        infoProgress.setProgress(Ui.progressOf(infoEvent, watching));
        infoClock.setText(new SimpleDateFormat("HH:mm", Locale.getDefault()).format(new Date(now)));
    }

    /** Info traka pri promeni kanala i na taster I (FR-012). */
    private void renderInfo(String serviceId) {
        Service svc = find(serviceId);
        if (svc == null) return;
        NowNext nn = mw.api.getNowNext(serviceId);
        SimpleDateFormat hm = new SimpleDateFormat("HH:mm", Locale.getDefault());
        long now = System.currentTimeMillis();
        infoNumber.setText(Integer.toString(svc.number));
        infoName.setText(Ui.channelName(svc.name));
        infoClock.setText(hm.format(new Date(now)));
        // kvalitet samo za kanal koji se već gleda (dok se kanal menja, kvalitet starog kanala se ne prikazuje)
        if (status != null && status.playingQuality != null && serviceId.equals(status.serviceId) && !status.tuning) {
            infoQuality.setVisibility(View.VISIBLE);
            Ui.pill(infoQuality, Ui.qualityTag(status.playingQuality) + " · " + status.playingQuality, Ui.NEUTRAL);
        } else {
            infoQuality.setVisibility(View.GONE);
        }
        Ui.pill(infoInput, "Ulaz: " + mw.inputName(), Ui.ACCENT);
        if (nn.now != null) {
            Ui.pill(infoNowLabel, "SADA", Ui.LIVE);
            infoNowLabel.setVisibility(View.VISIBLE);
            infoNowTitle.setText(nn.now.title);
            infoNowStart.setText(hm.format(new Date(nn.now.startUtcMs)));
            infoNowEnd.setText(hm.format(new Date(nn.now.endUtcMs)));
            infoEvent = nn.now;
            infoEventService = serviceId;
            ShowImages.load(infoImage, nn.now.imageUrl, true);
            updateInfoProgress();
            infoProgressRow.setVisibility(View.VISIBLE);
        } else {
            infoEvent = null;
            ShowImages.load(infoImage, null, true);
            infoNowLabel.setVisibility(View.GONE);
            infoNowTitle.setText("Nema podataka o programu");
            infoProgressRow.setVisibility(View.GONE);
        }
        if (nn.next != null) {
            infoNext.setText("Zatim  " + hm.format(new Date(nn.next.startUtcMs)) + "   " + nn.next.title);
            infoNext.setVisibility(View.VISIBLE);
        } else {
            infoNext.setVisibility(View.GONE);
        }
        infoStale.setVisibility(nn.stale ? View.VISIBLE : View.GONE);
        info.setVisibility(View.VISIBLE);
        main.removeCallbacks(hideInfo);
        main.postDelayed(hideInfo, INFO_MS); // FR-012.09
    }

    /** Tehnički panel (T, FR-041): isti podaci kao ranije, složeni u odeljke (TechPanel). */
    private void renderTech(StreamInfo si) {
        Service svc = si != null ? find(si.serviceId) : (status != null ? find(status.serviceId) : null);
        String channel = svc == null ? "" : Ui.channelName(svc.name);
        techPanel.update(si, channel, mw.inputName(),
                mw.player.isAudioDisabled() ? mw.player.audioDisabledReason() : null);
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
            digitsNumber.setText(digitBuffer + "_");
            Service preview = null;
            try {
                preview = mw.api.serviceByNumber(Integer.parseInt(digitBuffer.toString()));
            } catch (NumberFormatException ignored) {
                // predugačak unos – kanal ne postoji
            }
            digitsName.setText(preview != null ? Ui.channelName(preview.name) : "Nepoznat kanal");
            digitsName.setTextColor(preview != null ? Ui.TEXT2 : Ui.TEXT3);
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
        if (!serviceId.equals(lastRequested)) {
            inputVideoAvailable = false;
            startupFrameCount = -1;
        }
        if (!started) return;
        lastRequested = serviceId;
        tv.setVisibility(View.VISIBLE);
        infoServiceShown = null;
        // Dok se kanal menja odmah se vide logo, broj i naziv kanala i emisija koja se emituje; info traka se
        // ponovo prikaže (i produži) kad stigne slika novog kanala.
        showLogo(serviceId);
        statusCard.setVisibility(View.VISIBLE);
        renderInfo(serviceId);
        tv.tune(mw.inputId, mw.provider.channelUri(serviceId));
    }

    private void revealStartupVideo() {
        main.removeCallbacks(checkStartupFrames);
        if (startupVideoCover.getVisibility() != View.VISIBLE) return;
        if (!started || !inputVideoAvailable || lastRequested == null || status == null
                || !lastRequested.equals(status.serviceId) || !status.videoAvailable
                || status.tuning || status.signalLost) {
            startupFrameCount = -1;
            return;
        }
        int frames = mw.player.playingFrameCount();
        if (status.mode == PlaybackMode.PAUSED || (startupFrameCount >= 0 && frames > startupFrameCount)) {
            startupVideoCover.setVisibility(View.GONE);
            return;
        }
        startupFrameCount = frames;
        main.postDelayed(checkStartupFrames, 50);
    }

    private void cancelNumberEntry() {
        main.removeCallbacks(commitDigits);
        digitBuffer.setLength(0);
        digits.setVisibility(View.GONE);
    }

    private void openBrowser(boolean guide) {
        info.setVisibility(View.GONE); // info traka se ne providi ispod liste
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
        qualityDialog = new QualityDialog(this, current, quality -> {
            Ack ack = mw.api.setQuality(quality);
            if (!ack.accepted) showText("Promena kvaliteta trenutno nije dostupna.", false);
        });
        qualityDialog.setOnDismissListener(dialog -> qualityDialog = null);
        qualityDialog.show();
    }
}
