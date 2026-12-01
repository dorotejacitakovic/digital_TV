# epg/ – EPG katalog

Kanal i dalje emituje **samo svoj video** (iz `tools/emisije.properties` → `media/`). Ovaj katalog dodaje:

- **naziv kanala** koji se prikazuje (`chN.name`) – važi odmah, bez ponovnog generisanja medija;
- **dodatne emisije** u programskom vodiču, info traci i TV vodiču sistema (`chN.2.*`, `chN.3.*`, ...);
- **slike** dodatnih emisija u `slike/` (JPEG 640×360, kao slike u `media/`).

Raspored jednog kanala u vodiču:

| # | Emisija | Termin |
|---|---|---|
| 1 | video kanala (npr. „Baklava“) – prikazuje se **jednom**, kao tekuća | blok od ~30 min (ceo broj ponavljanja videa) koji sadrži trenutno vreme |
| 2… | dodatne emisije iz `emisije.properties`, redom, svaka jednom | odmah posle bloka, sa trajanjem iz `minutes` |

Kad blok istekne, video se i dalje emituje, pa server šalje novi raspored u kome je video opet tekuća emisija;
aplikacija sama ponovo učita EPG na kraju emisije.

REST server ga čita pri pokretanju iz foldera `epg/` pored `media/` (ili `--epg <folder>`). Slike se služe na
`/images/<naziv fajla>`. Ako fajl ne postoji, vodič ima samo video emisiju (bez dodatnih emisija i promene naziva).
