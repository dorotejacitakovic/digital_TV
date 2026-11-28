# R05 – Kontinuitet pri promeni kvaliteta (nivo bafera)

| Stavka | Vrednost |
|---|---|
| Provera | promena kvaliteta LOW → HIGH tokom LIVE prijema; sadržaj bafera preko granice G |
| Zahtevi | FR-031.03/04, FR-032.01–05, NFR-007; odgovori na pitanja, tačka 16 |
| Test | `core/src/test/java/m11/core/CoreServerIntegrationTest.java` → `qualitySwitchLowToHighIsSeamlessInBuffer` |
| Okruženje | Linux, JDK 21 i 25, Gradle 9.8.2, FFmpeg 6.x; simulacioni server SRV-02 (TCP interleaved) |
| Datum | 28.11.2026. |
| Status | **uspešno** na nivou bafera i FFmpeg dekodera · na Android playeru (ExoPlayer, emulator): **nije izvršeno** (Deo 5) |

## Šta test radi
1. Ruta LOW puni bafer 2 s.
2. Otvara se kandidat HIGH (nova RTSP sesija), dok LOW i dalje puni bafer (make-before-break).
3. Posle potvrde, bafer bira ključni kadar K iza poslednjeg upisanog LOW kadra. LOW upisuje do K,
   a HIGH se nastavlja od svog ključnog kadra K. Tek tada se LOW sesija zatvara.
4. Ceo sadržaj bafera se čita i proverava:
   - dva segmenta (LOW pa HIGH);
   - video PTS raste tačno za 3600 (40 ms) kroz ceo bafer, pa nijedan kadar nije preskočen ni ponovljen;
   - FFmpeg dekodira sadržaj bez ijedne greške (svih 113 kadrova, isti broj kao paketa).

## Dokaz
`granica_LOW_HIGH.png`: levo je poslednji LOW kadar (640×360, vreme programa **4,960 s**, PTS 574320),
desno prvi HIGH kadar (1920×1080, vreme programa **5,000 s**, PTS 577920). Razlika je tačno jedan kadar.

Slika se ponovo pravi iz `core/build/quality-switch-buffer.ts` (izlaz testa):

```bash
ffmpeg -copyts -i core/build/quality-switch-buffer.ts -vf "select='eq(pts\,574320)'" -frames:v 1 a.png
ffmpeg -copyts -i core/build/quality-switch-buffer.ts -vf "select='eq(pts\,577920)'" -frames:v 1 b.png
```
(PTS vrednosti zavise od trenutka pokretanja testa; očitavaju se sa `ffprobe -show_entries packet=pts,size,flags`.)

## Napomena
Pri prvoj vizuelnoj proveri izgledalo je da HIGH preskače 160 ms. Uzrok je bio filter za izdvajanje slike:
posle promene rezolucije izabrao je kasniji kadar. Provera po tačnom PTS-u (iznad) i brojanje dekodiranih kadrova to isključuju.
