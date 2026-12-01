package m11.server.common;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/**
 * Jedan televizijski servis sa tri medijska fajla (po jedan za svaki kvalitet).
 * Kanal napravljen iz stvarnog videa nosi i svoju emisiju (naslov, opis, sliku) i sopstveno trajanje petlje.
 */
public final class Channel {
    public final String id;
    public final int number;
    public final String name;
    public final int programNumber;
    private final Map<Quality, String> files;
    /** Trajanje petlje ovog kanala u sekundama; 0 = trajanje iz kataloga (sintetički mediji). */
    public final int durationSec;
    /** Emisija koju kanal emituje u krug; null = sintetički programski raspored (EpgGenerator). */
    public final String showTitle;
    public final String showDescription;
    /** Slika emisije (naziv fajla u media folderu) ili null. */
    public final String image;

    public Channel(String id, int number, String name, int programNumber, Map<Quality, String> files) {
        this(id, number, name, programNumber, files, 0, null, null, null);
    }

    public Channel(String id, int number, String name, int programNumber, Map<Quality, String> files,
                   int durationSec, String showTitle, String showDescription, String image) {
        this.id = id;
        this.number = number;
        this.name = name;
        this.programNumber = programNumber;
        this.files = Collections.unmodifiableMap(new EnumMap<>(files));
        this.durationSec = durationSec;
        this.showTitle = showTitle;
        this.showDescription = showDescription;
        this.image = image;
    }

    /** Isti kanal sa drugim nazivom (naziv iz EPG kataloga). */
    public Channel withName(String newName) {
        return new Channel(id, number, newName, programNumber, files, durationSec, showTitle, showDescription, image);
    }

    /** Naziv fajla (relativno prema media folderu) za dati kvalitet. */
    public String file(Quality q) {
        return files.get(q);
    }
}
