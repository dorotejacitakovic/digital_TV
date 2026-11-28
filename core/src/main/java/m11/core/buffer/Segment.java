package m11.core.buffer;

import m11.core.model.Quality;

/**
 * Neprekidan deo bafera primljen jednom rutom, tj. u jednom kvalitetu (FR-032.03/04). Granica G između
 * segmenata je startOffset novog segmenta. Čuva poslednje PAT/PMT pakete rute, koji se ubacuju na početak
 * čitanja da bi player mogao da krene sa bilo koje reproduktivne pozicije.
 */
public final class Segment {
    public final long startOffset;
    public final long routeId;
    public final Quality quality;
    byte[] pat;
    byte[] pmt;

    Segment(long startOffset, long routeId, Quality quality) {
        this.startOffset = startOffset;
        this.routeId = routeId;
        this.quality = quality;
    }

    @Override
    public String toString() {
        return "Segment[" + quality + " od " + startOffset + ", ruta " + routeId + "]";
    }
}
