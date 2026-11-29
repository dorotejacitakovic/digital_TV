package m11.server.rest;

import m11.server.common.Channel;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministički programski raspored (HLR-005, FR-005.01–05). Za svaki kanal ciklus emisija se ponavlja
 * od ponoći (Europe/Belgrade) pre dva dana. Sve emisije imaju opis,
 * a kanal 3 ima rupu u rasporedu („Nema podataka o programu“) – da bi se te grane mogle demonstrirati.
 */
public final class EpgGenerator {
    public static final ZoneId ZONE = ZoneId.of("Europe/Belgrade");

    /** Jedna emisija. title == null označava rupu u rasporedu (ne vraća se klijentu). */
    public static final class Event {
        public final String id;
        public final String serviceId;
        public final String title;
        public final Instant start;
        public final Instant end;
        public final String description;

        Event(String id, String serviceId, String title, Instant start, Instant end, String description) {
            this.id = id;
            this.serviceId = serviceId;
            this.title = title;
            this.start = start;
            this.end = end;
            this.description = description;
        }
    }

    private static final Object[][] CH1 = {
            {"Jutarnje vesti", 30, "Pregled najvažnijih događaja iz zemlje i sveta."},
            {"Dnevnik", 30, "Centralna informativna emisija sa izveštajima reportera."},
            {"Ekonomija danas", 20, "Privredne vesti i analiza kretanja na tržištu."},
            {"Vremenska prognoza", 10, "Prognoza za naredna tri dana po regionima."},
            {"Intervju", 30, "Razgovor sa gostom o aktuelnim temama."},
    };
    private static final Object[][] CH2 = {
            {"Sportski pregled", 30, "Rezultati i najzanimljiviji momenti dana."},
            {"Fudbal uživo", 90, "Prenos utakmice domaćeg prvenstva."},
            {"Košarka – magazin", 45, "Analiza kola i najava narednih utakmica."},
            {"Teniski turnir", 60, "Prenos meča sa teniskog turnira."},
            {"Sport vesti", 15, "Kratke sportske vesti."},
    };
    private static final Object[][] CH3 = {
            {"Dokumentarni film", 50, "Dokumentarac o prirodi Balkana."},
            {"Igrani film", 110, "Domaća drama iz osamdesetih godina."},
            {null, 20, null},
            {"Kratki film", 20, "Izbor studentskih kratkih filmova."},
            {"Filmski magazin", 40, "Novi filmovi, premijere i razgovori sa autorima."},
    };

    private EpgGenerator() {}

    static Object[][] scheduleFor(Channel c) {
        switch (c.number % 3) {
            case 1: return CH1;
            case 2: return CH2;
            default: return CH3;
        }
    }

    /** Emisije kanala koje se preklapaju sa intervalom [from, to), poređane po početku. */
    public static List<Event> events(Channel c, Instant from, Instant to) {
        Object[][] sched = scheduleFor(c);
        long cycleMin = 0;
        for (Object[] e : sched) cycleMin += (Integer) e[1];
        Instant anchor = LocalDate.now(ZONE).minusDays(2).atStartOfDay(ZONE).toInstant();
        long cycleSec = cycleMin * 60;
        long fromSec = from.getEpochSecond() - anchor.getEpochSecond();
        // Emulator može tražiti termin pre referentne ponoći servera.
        long cycle = Math.floorDiv(fromSec, cycleSec);
        List<Event> out = new ArrayList<>();
        Instant t = anchor.plusSeconds(cycle * cycleSec);
        while (t.isBefore(to)) {
            for (Object[] e : sched) {
                Instant end = t.plusSeconds((Integer) e[1] * 60L);
                if (e[0] != null && end.isAfter(from) && t.isBefore(to)) {
                    out.add(new Event(c.id + "-" + t.getEpochSecond(), c.id, (String) e[0], t, end, (String) e[2]));
                }
                t = end;
            }
        }
        return out;
    }
}
