package m11.core.rtp;

/** Potrošač TS paketa izdvojenih iz RTP-a (Timeshift bafer na data putanji, PSI parser na metadata putanji). */
public interface TsSink {
    /** @param len umnožak 188 bajtova; niz se posle povratka ponovo koristi, pa ga potrošač kopira ako ga čuva. */
    void onTs(long routeId, byte[] ts, int off, int len);
}
