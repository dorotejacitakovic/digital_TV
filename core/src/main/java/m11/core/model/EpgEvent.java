package m11.core.model;

/** Emisija iz programskog vodiča (API 9.8 EpgEvent; FR-005.01–05). Vremena su UTC u ms. */
public final class EpgEvent {
    public final String id;
    public final String serviceId;
    public final String title;
    public final long startUtcMs;
    public final long endUtcMs;
    /** null ako opis ne postoji („Opis nije dostupan“, t. 12). */
    public final String description;
    /** Adresa slike emisije (http://…/images/ch1.jpg) ili null ako emisija nema sliku. */
    public final String imageUrl;

    public EpgEvent(String id, String serviceId, String title, long startUtcMs, long endUtcMs, String description) {
        this(id, serviceId, title, startUtcMs, endUtcMs, description, null);
    }

    public EpgEvent(String id, String serviceId, String title, long startUtcMs, long endUtcMs, String description,
                    String imageUrl) {
        this.imageUrl = imageUrl;
        this.id = id;
        this.serviceId = serviceId;
        this.title = title;
        this.startUtcMs = startUtcMs;
        this.endUtcMs = endUtcMs;
        this.description = description;
    }

    /** FR-022.01: početak ≤ t &lt; kraj. */
    public boolean isOnAir(long utcMs) {
        return startUtcMs <= utcMs && utcMs < endUtcMs;
    }

    @Override
    public String toString() {
        return title + " [" + startUtcMs + "–" + endUtcMs + "]";
    }
}
