package m11.server.common;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Jedan televizijski servis sa tri medijska fajla (po jedan za svaki kvalitet). */
public final class Channel {
    public final String id;
    public final int number;
    public final String name;
    public final int programNumber;
    private final Map<Quality, String> files;

    public Channel(String id, int number, String name, int programNumber, Map<Quality, String> files) {
        this.id = id;
        this.number = number;
        this.name = name;
        this.programNumber = programNumber;
        this.files = Collections.unmodifiableMap(new EnumMap<>(files));
    }

    /** Naziv fajla (relativno prema media folderu) za dati kvalitet. */
    public String file(Quality q) {
        return files.get(q);
    }
}
