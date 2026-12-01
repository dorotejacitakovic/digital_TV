# Način rada i podela rada u timu

## Sistematičan rad na specifikaciji – handoff arhive

Specifikaciju sistema radile smo iterativno, korak po korak, uz pomoć LLM alata. Na kraju svake iteracije
pravile smo handoff arhivu: zaokružen paket sa svim što je do tog trenutka urađeno i usaglašeno. Ta arhiva je
bila jedini ulaz u sledeću iteraciju. Tako smo svaku novu fazu počinjale od proverenog i zapisanog stanja, a ne
od sećanja ili delova prethodnih razgovora. Ukupno je nastalo osam handoff arhiva, a sve su priložene uz projekat
(folder `docs/proces/handoff`, uz opis svake arhive).

Arhive pokazuju kako je specifikacija rasla, sloj po sloj:

- prva arhiva sadrži širi i uži kontekst projekta i iz nje su nastale korisničke priče (user stories);
- druga dodaje konačnu verziju korisničkih priča i na osnovu nje su izvedeni zahtevi;
- treća sadrži visoke zahteve (HLR) i funkcionalne zahteve (FR);
- četvrta dodaje nefunkcionalne zahteve (NFR), čime je skup zahteva kompletiran;
- peta dodaje arhitekturu sistema;
- šesta dodaje programski interfejs (PAI), UML dijagrame, matricu sledljivosti i dijagrame stanja;
- sedma dodaje slučajeve korišćenja (use case);
- osma sadrži celu, konačnu specifikaciju.

Svaka faza oslanjala se isključivo na prethodnu: zahtevi su izvedeni iz korisničkih priča, arhitektura iz
zahteva, a interfejs, dijagrami i slučajevi korišćenja iz arhitekture i zahteva. Pre zatvaranja svake arhive
zajedno smo pregledale rezultat, ispravile nedoslednosti i tek onda prešle na sledeći korak. Zato je svaka
odluka iz kasnijih faza sledljiva unazad do zahteva i korisničkih priča.

Kod je nastao na osnovu konačne specifikacije iz poslednje handoff arhive. Implementacija je rađena po celinama
(serveri, middleware, nativni ulaz, korisnički interfejs, mediji i EPG), a svaka celina je proveravana testovima
i upoređivana sa zahtevima iz specifikacije.

## Podela rada

Na projektu smo radile sve tri zajedno, od početka do kraja. Nismo delile posao tako da svaka radi svoj deo
nezavisno. O kontekstu, korisničkim pričama, zahtevima, arhitekturi i kodu razgovarale smo i odlučivale
zajedno, i zajedno pregledale svaki rezultat pre prelaska na sledeći korak.

Commit-ovi u Git repozitorijumu potiču sa tri različita računara. Autor commit-a zato ne pokazuje ko je radio koji deo, već samo sa čijeg je računara
izmena poslata.
