package m11.core.stream;

import m11.core.buffer.BufferWindow;
import m11.core.buffer.TimeshiftBuffer;
import m11.core.model.M11Config;
import m11.core.model.Quality;
import m11.core.model.Service;
import m11.core.model.StreamInfo;
import m11.core.platform.Diag;
import m11.core.platform.Scheduler;
import m11.core.rtp.RtpReceiver;
import m11.core.rtp.RtpStats;
import m11.core.session.MediaRoute;
import m11.core.ts.PatTable;
import m11.core.ts.PmtTable;
import m11.core.ts.PsiParser;

/**
 * MW-12 Stream Info: povezuje rezultate sopstvenog PSI parsera (MW-11) sa identitetom aktivnog servisa i priprema
 * podatke za tehnički panel (HLR-040, HLR-041, US-023/024). Za svaku rutu se pravi novi parser koji dobija kopiju
 * TS-a iz niti prijema (metadata putanja, TR-020); rezultati se predaju niti middleware-a i primenjuju samo ako
 * pripadaju aktuelnoj ruti (FR-040.04/05). Ne upravlja dekoderom (D25).
 */
public final class StreamInfoTracker {
    private static final String TAG = "PSI";
    private final M11Config cfg;
    private final Scheduler mw;
    private final Diag diag;
    private final TimeshiftBuffer buffer;
    private Runnable changed = () -> { };

    private long routeId = -1;
    private Service service;
    private Quality quality;
    private PsiParser parser;
    private RtpReceiver receiver;
    private PatTable pat;
    private PmtTable pmt;
    private StreamInfo.PsiState state = StreamInfo.PsiState.WAITING;
    private Scheduler.Cancellable timeout;

    public StreamInfoTracker(M11Config cfg, Scheduler mw, Diag diag, TimeshiftBuffer buffer) {
        this.cfg = cfg;
        this.mw = mw;
        this.diag = diag;
        this.buffer = buffer;
    }

    public void setChangeListener(Runnable r) {
        this.changed = r;
    }

    /** Nova ruta (servis ili kvalitet): stari podaci se brišu odmah, novi se prikazuju po prvoj validnoj PAT+PMT. */
    public void newRoute(MediaRoute route, Service s, Quality q) {
        final long id = route.routeId;
        routeId = id;
        service = s;
        quality = q;
        receiver = route.receiver();
        pat = null;
        pmt = null;
        state = StreamInfo.PsiState.WAITING;
        PsiParser p = new PsiParser(new PsiParser.Listener() {
            @Override
            public void onPat(PatTable t) {
                mw.schedule(() -> applyPat(id, t), 0);
            }

            @Override
            public void onPmt(PmtTable t) {
                mw.schedule(() -> applyPmt(id, t), 0);
            }

            @Override
            public void onSectionError(String reason) {
                diag.w(TAG, "ruta " + id + ": " + reason);
            }
        });
        p.setExpectedProgram(s.programNumber);
        parser = p;
        route.addSink((rid, ts, off, len) -> p.feed(ts, off, len));
        if (timeout != null) timeout.cancel();
        timeout = mw.schedule(() -> {
            if (routeId == id && state == StreamInfo.PsiState.WAITING) {
                state = StreamInfo.PsiState.TIMEOUT; // t. 22: nastavlja se čekanje i logovanje
                diag.w(TAG, "PAT/PMT nisu primljeni za " + cfg.psiTimeoutMs + " ms (ruta " + id + ")");
                changed.run();
            }
        }, cfg.psiTimeoutMs);
        changed.run();
    }

    private void applyPat(long id, PatTable t) {
        if (id != routeId) return;
        pat = t;
        diag.i(TAG, t.toString());
        update();
    }

    private void applyPmt(long id, PmtTable t) {
        if (id != routeId) return;
        pmt = t;
        diag.i(TAG, t.toString());
        if (service != null && service.programNumber > 0 && t.programNumber != service.programNumber) {
            // t. 11: reprodukcija se ne prekida; greška konfiguracije se prikazuje u panelu i loguje.
            diag.e(TAG, "program_number " + t.programNumber + " ne odgovara katalogu (" + service.programNumber
                    + ") za " + service.id);
        }
        update();
    }

    private void update() {
        if (pat != null && pmt != null) {
            Integer viaPat = pat.programs.get(pmt.programNumber);
            if (viaPat == null) diag.w(TAG, "FR-040.02: program iz PMT-a nije u PAT-u");
            state = StreamInfo.PsiState.RECEIVED;
        }
        changed.run();
    }

    public void clear() {
        if (timeout != null) timeout.cancel();
        routeId = -1;
        service = null;
        parser = null;
        receiver = null;
        pat = null;
        pmt = null;
    }

    /** Snimak za getStreamInfo(); null ako nema aktivne rute (NOT_AVAILABLE). */
    public StreamInfo snapshot() {
        if (service == null) return null;
        RtpStats st = receiver != null ? receiver.stats() : null;
        BufferWindow w = buffer.window();
        return new StreamInfo(service.id, quality, state, pat, pmt, service.programNumber,
                parser != null ? parser.crcErrors() : 0,
                st != null ? st.rtpPackets : 0, st != null ? st.lostPackets : 0, st != null ? st.bitrateBps : 0,
                w.availableMs(), buffer.capacityMs());
    }
}
