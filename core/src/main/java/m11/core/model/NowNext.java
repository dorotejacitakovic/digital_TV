package m11.core.model;

/** Tekuća i sledeća emisija servisa (info dijalog, FR-012.04–07). Polja mogu biti null (nema podataka). */
public final class NowNext {
    public final EpgEvent now;
    public final EpgEvent next;
    /** EPG nije osvežen jer REST nije dostupan – „podaci možda nisu ažurni“ (FR-043.02, t. 12). */
    public final boolean stale;

    public NowNext(EpgEvent now, EpgEvent next, boolean stale) {
        this.now = now;
        this.next = next;
        this.stale = stale;
    }
}
