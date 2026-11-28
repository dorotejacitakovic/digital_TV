package m11.core.service;

import m11.core.model.EpgEvent;
import m11.core.model.NowNext;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * MW-03 EPG Manager: programsko vreme, tekuća/sledeća emisija i vodič (API 9.3). Emisije se povezuju sa servisima
 * po identitetu (FR-020.02) i ređaju po početku (FR-020.05). Tekuća emisija: početak ≤ sada &lt; kraj (FR-022.01).
 * Koristi se samo iz niti middleware-a.
 */
public final class EpgManager {
    private Map<String, List<EpgEvent>> byService = new HashMap<>();
    private long lastSuccessUtcMs = -1;
    private boolean stale = false;

    public void replace(List<EpgEvent> events, long nowUtcMs) {
        Map<String, List<EpgEvent>> m = new HashMap<>();
        for (EpgEvent e : events) m.computeIfAbsent(e.serviceId, k -> new ArrayList<>()).add(e);
        for (List<EpgEvent> l : m.values()) l.sort(Comparator.comparingLong(e -> e.startUtcMs));
        byService = m;
        lastSuccessUtcMs = nowUtcMs;
        stale = false;
    }

    /** REST nije uspeo: postojeći podaci ostaju, uz oznaku da možda nisu ažurni (FR-043.02, t. 12). */
    public void markStale() {
        stale = true;
    }

    public boolean isStale() {
        return stale;
    }

    public boolean hasData() {
        return lastSuccessUtcMs >= 0;
    }

    /** Osvežavanje pri otvaranju vodiča ako su podaci stariji od maxAge (t. 12). */
    public boolean needsRefresh(long nowUtcMs, long maxAgeMs) {
        return lastSuccessUtcMs < 0 || stale || nowUtcMs - lastSuccessUtcMs > maxAgeMs;
    }

    public List<EpgEvent> events(String serviceId, long fromUtcMs, long toUtcMs) {
        List<EpgEvent> l = byService.get(serviceId);
        if (l == null) return Collections.emptyList();
        List<EpgEvent> out = new ArrayList<>();
        for (EpgEvent e : l) if (e.endUtcMs > fromUtcMs && e.startUtcMs < toUtcMs) out.add(e);
        return out;
    }

    /** FR-022.01/02: tekuća i sledeća emisija; rupa u rasporedu daje now = null („Nema podataka o programu“). */
    public NowNext nowNext(String serviceId, long nowUtcMs) {
        List<EpgEvent> l = byService.get(serviceId);
        EpgEvent now = null, next = null;
        if (l != null) {
            for (EpgEvent e : l) {
                if (e.isOnAir(nowUtcMs)) now = e;
                else if (e.startUtcMs > nowUtcMs && next == null) next = e;
            }
        }
        return new NowNext(now, next, stale);
    }

    /** FR-022.03: trenutak sledeće promene tekuće emisije za bilo koji servis (za vremenski događaj), ili -1. */
    public long nextChangeUtcMs(long nowUtcMs) {
        long best = -1;
        for (List<EpgEvent> l : byService.values()) {
            for (EpgEvent e : l) {
                long t = e.isOnAir(nowUtcMs) ? e.endUtcMs : (e.startUtcMs > nowUtcMs ? e.startUtcMs : -1);
                if (t > nowUtcMs && (best < 0 || t < best)) best = t;
            }
        }
        return best;
    }
}
