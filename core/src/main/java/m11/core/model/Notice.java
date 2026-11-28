package m11.core.model;

/** Obaveštenja korisniku (API 9.2 notice(code)); tekst je na srpskoj latinici (t. 20). */
public enum Notice {
    INVALID_NUMBER("Nepostojeći broj kanala", false),
    CHANNEL_UNAVAILABLE("Kanal nije dostupan", false),
    WAIT_FOR_CHANNEL_CHANGE("Sačekajte završetak promene kanala", false),
    QUALITY_ONLY_IN_LIVE("Kvalitet se menja samo u LIVE režimu", false),
    QUALITY_CHANGE_FAILED("Promena kvaliteta nije uspela – zadržan je prethodni kvalitet", false),
    PAUSE_POSITION_EXPIRED("Pozicija pauze više nije dostupna – nastavljeno od najstarijeg dela", false),
    REST_UNAVAILABLE("Servisni podaci nisu dostupni – pokušavam ponovo", true),
    EPG_STALE("Podaci programskog vodiča možda nisu ažurni", true),
    NO_SIGNAL("Nema signala – pokušavam ponovo", true),
    SIGNAL_UNAVAILABLE("Signal nije dostupan", false);

    public final String text;
    /** Trajno obaveštenje (prikazuje se dok se stanje ne promeni) ili kratka poruka. */
    public final boolean persistent;

    Notice(String text, boolean persistent) {
        this.text = text;
        this.persistent = persistent;
    }
}
