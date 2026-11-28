package m11.core.model;

import java.util.Collections;
import java.util.EnumMap;
import java.util.Map;

/** Televizijski servis iz kataloga OTT MW REST servera (API 9.8 Service; FR-004.01–05). */
public final class Service {
    public final String id;
    public final int number;
    public final String name;
    /** program_number koji servis nosi u TS-u (ugovor identiteta REST ↔ PAT/PMT, FR-040.03, t. 11). */
    public final int programNumber;
    private final Map<Quality, String> locators;

    public Service(String id, int number, String name, int programNumber, Map<Quality, String> locators) {
        this.id = id;
        this.number = number;
        this.name = name;
        this.programNumber = programNumber;
        this.locators = Collections.unmodifiableMap(new EnumMap<>(locators));
    }

    public String locator(Quality q) {
        return locators.get(q);
    }

    @Override
    public String toString() {
        return number + " " + name + " (" + id + ")";
    }
}
