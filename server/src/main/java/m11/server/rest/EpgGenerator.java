package m11.server.rest;

import m11.server.common.Channel;
import m11.server.common.EpgCatalog;

import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;

/**
 * Deterministički programski raspored (HLR-005, FR-005.01–05).
 *
 * <p>Kanal napravljen iz stvarnog videa ({@link Channel#showTitle} != null) emituje jednu emisiju – svoj video – u
 * krug. U vodiču se ona prikazuje jednom, kao tekuća, a posle nje slede dodatne emisije iz EPG kataloga
 * ({@link #scheduleEvents}). Emisije nose i sliku.
 *
 * <p>Sintetički kanali: ciklus izmišljenih emisija se ponavlja od ponoći (Europe/Belgrade) pre dva dana. Sve emisije
 * imaju opis, a kanal 3 ima rupu u rasporedu („Nema podataka o programu“) – da bi se te grane mogle demonstrirati.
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
        /** Slika emisije (naziv fajla u media folderu) ili null. */
        public final String image;

        Event(String id, String serviceId, String title, Instant start, Instant end, String description) {
            this(id, serviceId, title, start, end, description, null);
        }

        Event(String id, String serviceId, String title, Instant start, Instant end, String description, String image) {
            this.id = id;
            this.serviceId = serviceId;
            this.title = title;
            this.start = start;
            this.end = end;
            this.description = description;
            this.image = image;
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

    /** Podrazumevani početak simuliranog programa: ponoć (Europe/Belgrade) pre dva dana. */
    public static long defaultEpochMs() {
        return LocalDate.now(ZONE).minusDays(2).atStartOfDay(ZONE).toInstant().toEpochMilli();
    }

    /**
     * Emisije kanala iz videa u intervalu [from, to): video traje loopMs i ponavlja se od epochMs,
     * isto kao petlja RTSP servera (LiveClock).
     */
    public static List<Event> showEvents(Channel c, long loopMs, long epochMs, Instant from, Instant to) {
        List<Event> out = new ArrayList<>();
        long k = Math.floorDiv(from.toEpochMilli() - epochMs, loopMs);
        for (long start = epochMs + k * loopMs; start < to.toEpochMilli(); start += loopMs) {
            long end = start + loopMs;
            if (end <= from.toEpochMilli()) continue;
            out.add(new Event(c.id + "-" + start, c.id, c.showTitle, Instant.ofEpochMilli(start), Instant.ofEpochMilli(end),
                    c.showDescription, c.image));
        }
        return out;
    }

    /** Ciljano trajanje bloka u kome se video kanala prikazuje kao jedna emisija. */
    static final long SHOW_BLOCK_TARGET_MS = 30 * 60_000L;

    /** Trajanje bloka: ceo broj petlji videa, što bliže {@link #SHOW_BLOCK_TARGET_MS} (najmanje jedna petlja). */
    public static long showBlockMs(long loopMs) {
        return loopMs * Math.max(1, Math.round((double) SHOW_BLOCK_TARGET_MS / loopMs));
    }

    /**
     * Vodič kanala iz videa sa dodatnim emisijama iz EPG kataloga (FR-005): emisija koju kanal zaista emituje
     * prikazuje se JEDNOM – kao tekuća, u bloku od ~30 min (ceo broj petlji videa, poravnat sa petljom RTSP servera)
     * koji sadrži trenutak {@code now} – a odmah posle nje dodatne emisije redom, svaka jednom.
     *
     * <p>Kad blok istekne, sledeći zahtev dobija novi blok (video se i dalje emituje), pa klijent osvežava EPG na
     * kraju tekuće emisije. Ako traženi interval ne sadrži {@code now}, raspored se računa za najbliži trenutak u
     * intervalu.
     */
    public static List<Event> scheduleEvents(Channel c, long loopMs, long epochMs, List<EpgCatalog.Show> extras,
                                             Instant from, Instant to, Instant now) {
        long ref = Math.max(from.toEpochMilli(), Math.min(now.toEpochMilli(), to.toEpochMilli() - 1));
        long block = showBlockMs(loopMs);
        long start = epochMs + Math.floorDiv(ref - epochMs, block) * block;
        List<Event> all = new ArrayList<>();
        all.add(new Event(c.id + "-" + start, c.id, c.showTitle, Instant.ofEpochMilli(start),
                Instant.ofEpochMilli(start + block), c.showDescription, c.image));
        long t = start + block;
        int n = 2;
        for (EpgCatalog.Show s : extras) {
            long end = t + s.minutes * 60_000L;
            all.add(new Event(c.id + "-" + start + "-" + n++, c.id, s.title, Instant.ofEpochMilli(t),
                    Instant.ofEpochMilli(end), s.description, s.image));
            t = end;
        }
        List<Event> out = new ArrayList<>();
        for (Event e : all) if (e.end.isAfter(from) && e.start.isBefore(to)) out.add(e);
        return out;
    }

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
