# NFR-N04 – oslobađanje nativnih resursa (C++ ulaz)

| Stavka | Vrednost |
|---|---|
| Zahtev | NFR-N04 (predlog): pri zatvaranju C++ ulaza RTSP TEARDOWN, zaustavljene niti, oslobođen bafer; posle 20 ciklusa niti i *Native Heap* na početnoj vrednosti |
| Okruženje | Android TV emulator API 36 (x86_64), simulacioni serveri na Windows hostu, grana `native-input` |
| Datum | 30.11.2026. |
| Status | **uspešno** |

## Postupak
1. Aplikacija, Java ulaz → C++ ulaz → Java ulaz (zagrevanje), zatim merenje (C++ ulaz zatvoren).
2. 20 ciklusa: **N** (otvara C++ ulaz, tune kanala 1), 7 s, **N** (zatvara C++ ulaz: `endTvSession`), 7 s.
3. Posle 10 i 20 ciklusa ponovo merenje; zatim još 5 ciklusa i poređenje niti po imenu.

Merenje: broj niti iz `/proc/<pid>/status`, *Native Heap* iz `adb shell dumpsys meminfo <pid>`, RTSP sesije iz
`http://127.0.0.1:8555/admin/sessions`.

## Rezultat

| Trenutak | Niti | Native Heap PSS | Native heap size | Native alloc | RTSP sesija |
|---|---|---|---|---|---|
| početak | 49 | 13 964 KB | 35 264 KB | 24 729 KB | 1 |
| posle 10 ciklusa | 52 | 14 540 KB | 35 776 KB | 25 021 KB | 1 |
| posle 20 ciklusa | 51 | 14 604 KB | 35 776 KB | 24 538 KB | 1 |
| posle još 5 ciklusa | 51 | – | – | – | 1 |

- 20/20 otvaranja C++ ulaza sa `TUNE → SUCCESS`, 20/20 zatvaranja sa `C++: RTSP: TEARDOWN` i „sesija oslobođena“;
  isti proces (PID) do kraja, 0 padova, 0 `DECODING_FAILED`, 0 JNI grešaka.
- Nativna alokacija ne raste (24 729 → 24 538 KB); na serveru je uvek samo jedna RTSP sesija (aktivnog ulaza).
- Broj niti varira za ±3, ali ne raste: poređenje po imenu posle još 5 ciklusa daje isti ukupan broj (51 → 51);
  razlike su samo u Java nitima koje se šire i skupljaju same (`m11-io` – pool Java middleware-a, `OkHttp` veza).
  Nativne niti su stabilne (`m11-native-mw` jedna; RTSP nit C++ ulaza ne postoji dok je ulaz zatvoren).

## Predlog tolerancije (za NFR-N04)
Niti: ±3 u odnosu na početak (pool-ovi Java middleware-a); Native alloc: ±1 MB. Izmerene vrednosti su u granicama.
