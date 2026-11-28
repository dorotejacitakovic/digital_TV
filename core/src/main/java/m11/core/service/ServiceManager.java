package m11.core.service;

import m11.core.model.Quality;
import m11.core.model.Service;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;

/**
 * MW-02 Service Manager: servisna baza, identitet, numeracija i lokatori po kvalitetu (API 9.3).
 * Uspešan odgovor kataloga u potpunosti zamenjuje stare podatke (t. 12); neuspeh ih zadržava (FR-043.02).
 * Koristi se samo iz niti middleware-a.
 */
public final class ServiceManager {
    private List<Service> services = Collections.emptyList();
    private boolean loaded = false;

    public void replace(List<Service> list) {
        List<Service> sorted = new ArrayList<>(list);
        sorted.sort(Comparator.comparingInt(s -> s.number));
        services = Collections.unmodifiableList(sorted);
        loaded = true;
    }

    public boolean isLoaded() {
        return loaded;
    }

    public List<Service> services() {
        return services;
    }

    public Service byId(String id) {
        for (Service s : services) if (s.id.equals(id)) return s;
        return null;
    }

    /** FR-010.04 / FR-042.01: servis sa brojem, ili null (nevažeći broj). */
    public Service byNumber(int number) {
        for (Service s : services) if (s.number == number) return s;
        return null;
    }

    /** Podrazumevani servis: najmanji broj (FR-006.02, t. 19). */
    public Service first() {
        return services.isEmpty() ? null : services.get(0);
    }

    /**
     * Sledeći (+1) ili prethodni (−1) servis kružno po broju (FR-008.01/02, FR-009.01/02): 1 → 2 → 3 → 1.
     * Ako polazni servis više ne postoji u katalogu, polazi se od prvog većeg/manjeg broja.
     */
    public Service adjacent(Service from, int direction) {
        if (services.isEmpty()) return null;
        int n = services.size();
        int idx = from == null ? -1 : services.indexOf(byId(from.id));
        if (idx < 0) {
            int num = from == null ? 0 : from.number;
            if (direction > 0) {
                for (Service s : services) if (s.number > num) return s;
                return services.get(0);
            }
            for (int i = n - 1; i >= 0; i--) if (services.get(i).number < num) return services.get(i);
            return services.get(n - 1);
        }
        return services.get(Math.floorMod(idx + (direction > 0 ? 1 : -1), n));
    }

    /** FR-007.01: lokator toka za servis i kvalitet. */
    public String locator(Service s, Quality q) {
        return s == null ? null : s.locator(q);
    }
}
