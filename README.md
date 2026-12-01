# M11 – Timeshift preko lokalnog bafera i izbor kvaliteta RTP isporuke

Android TV IPTV klijent (TIF) u Broadband Managed okruženju: MPEG-TS preko RTP-a na zahtev klijenta,
sopstveno parsiranje PAT/PMT tabela, a servisne informacije i EPG sa OTT MW REST servera.

**Uputstvo za pokretanje:** [docs/UPUTSTVO_ZA_POKRETANJE.md](docs/UPUTSTVO_ZA_POKRETANJE.md)

## Struktura

| Folder | Sloj / uloga | Moduli (ID iz arhitekture v0.6) |
|---|---|---|
| `server/` | simulacioni serveri na Windows hostu | SRV-01 OTT MW REST, SRV-02 RTSP/RTP, generator i provera test medija |
| `core/` | AL – DTV jezgro u čistoj Javi, bez Android zavisnosti (TR-002, TR-003, NFR-010) | MW-01…MW-12, XC-01 *(Deo 3–4)* |
| `app/` | Application + TIF + Android adapteri (PAL granica); AGP 9.4.1 (Android Studio Rabbit 2) | APP-01…03, TIF-01/02, MW-10, MW-13 *(Deo 5–6)* |
| `native/` | nativni DTV middleware u C++17 (NDK) za drugi TV ulaz „C++“; jedina JNI klasa `NativeBridge` | MW-01…MW-09, MW-11, MW-12, XC-01 u C++ *(TR-N01–N06)* |
| `tests/results/` | dokazi provera po ID-ju (logovi, slike) | |
| `tools/` | skripte za generisanje medija, pokretanje servera i zapis verzija | |
| `media/` | generisani test mediji (nisu u Git-u) + `SHA256SUMS.txt` | |
| `docs/` | uputstva i dokumentacija | |

## Status po delovima

| Deo | Sadržaj | Status |
|---|---|---|
| 0 | Gradle projekat (`core`, `server`, uslovno `app`); Gradle 9.8.2, radi sa Javom 17–25 | ✅ gotovo |
| 1 | Mediji: 8 kanala iz stvarnih videa (`tools/emisije.properties`) ili 3 sintetička kanala × LOW/MEDIUM/HIGH, GOP 1 s, usklađeni ključni kadrovi, `manifest.txt` | ✅ gotovo, provereno ffprobe-om |
| 2 | SRV-01 REST (servisi, EPG, simulacija greške) i SRV-02 RTSP/RTP (TCP interleaved + UDP, zajednički LIVE sat, petlja bez skoka PTS-a, simulacija prekida) | ✅ gotovo, 12 serverskih testova |
| 3 | Jezgro, mediji: RTSP klijent (MW-06), RTP prijem (MW-07), Timeshift bafer (MW-08), PAT/PMT parser (MW-11) | ✅ gotovo, 22 testa (jedinični + integracioni sa serverom); R05 na nivou bafera uspešno |
| 4 | Jezgro, kontrola: IPTV API (SC-01), Session Manager (SC-02), Playback Controller (SC-03), Service/EPG Manager, REST klijent, Stream Info, arbitraža, reconnect | ✅ gotovo, 13 integracionih testova API-ja nad pravim serverima |
| 5 | Android aplikacija: TV ulaz (TIF-01), TV Provider Sync (TIF-02), ExoPlayer adapter nad baferom (MW-10), Live TV ekran sa OSD-om i tasterima | ✅ prevodi se (APK, lint bez grešaka); provera na emulatoru: `docs/PROVERA_DEO5.md` |
| 6 | Android UI (MVC): lista kanala, EPG, dijalog kvaliteta, info dijalog, tehnički panel, fokus | Lista kanala, programski vodič i izbor kvaliteta dostupni su u aplikaciji. [Rezultati i preostale provere](docs/PROVERA_DEO5.md#provera-novih-prikaza) |
| 7 | Demo skripta, rezultati testova, §12–14 i §16, dopuna RTM-a | ⏳ |
| N | Nativni TV ulaz (C++): isti UI, izbor ulaza tasterom N; sve funkcije Java ulaza u C++ middleware-u | ✅ grana `native-input`; 52 C++ testa na emulatoru, 10 instrumentovanih testova pariteta (FR-N02), NFR-N04 izmeren. [Provere C++ ulaza](docs/PROVERA_DEO5.md#provera-c-ulaza-n) |

## Nativni TV ulaz (`native/`)

Drugi TV ulaz čiji je DTV middleware u C++17. Korisnički interfejs, TV Provider i ExoPlayer (PAL) su zajednički;
ulaz se bira u aplikaciji tasterom **N** ili dugmetom „Ulaz: Java / C++“ u listi kanala, a aktivan ulaz uvek piše u
gornjem desnom uglu. Predlog zahteva: [docs/native-zahtevi-predlog.md](docs/native-zahtevi-predlog.md).

| Deo | Gde | Šta radi |
|---|---|---|
| C++ jezgro | `native/src/main/cpp/m11/` | TS/PSI parser, Timeshift bafer, RTSP/RTP, sesija (zapping, kvalitet, oporavak), reprodukcija (pauza, ODLOŽENO, Go LIVE), katalog i EPG (REST + sopstveni JSON), Stream Info, event loop |
| JNI | `native/src/main/cpp/jni/m11_jni.cpp` + `NativeBridge.java` | jedina JNI granica (TR-N03); globalne reference, prikačivanje niti petlje na JVM, okvir lokalnih referenci po pozivu, gašenje čeka niti i čitanja (NFR-N04) |
| Java facade | `NativeIptvApi.java` | implementira isti ugovor `Iptv` kao Java `IptvApi`, pa UI radi isto nad oba ulaza |
| Testovi | `native/src/test/cpp/`, `native/src/androidTest/` | C++ testovi (samo standardna biblioteka) i instrumentovani testovi pariteta Java/C++ (JUnit 4, AndroidX Test) |

```powershell
.\gradlew.bat test                                                       # Java testovi (server + jezgro)
powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1      # C++ testovi na emulatoru (serveri rade)
.\gradlew.bat :native:connectedDebugAndroidTest                          # paritet Java/C++ na emulatoru
```

## Brzi početak (Windows, PowerShell)

```powershell
.\gradlew.bat :server:test                                              # testovi servera
powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1       # kanali iz Desktop\videi (~3,5 GB, 15–30 min)
powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1        # REST :8080, RTSP :8554
ffplay -rtsp_transport tcp rtsp://127.0.0.1:8554/ch1/high               # provera nezavisnim playerom
```

Servere ostavite pokrenute u prvom PowerShell prozoru. Komandu `ffplay` pokrenite u drugom prozoru. Ako su mediji već generisani, posle izmene servera zaustavite stari proces sa Ctrl+C i ponovo pokrenite `start-servers.ps1`. U Android Studiju otvorite koren projekta, izaberite modul **app** i Android TV emulator, pa kliknite **Run ▶**.

## Android aplikacija (`app/`, delovi 5 i 6)

| Paket | Modul | Šta radi |
|---|---|---|
| `rs.m11.iptv.tif` | TIF-01 TV Input / Session | `onTune` → `IptvApi.tune`, `onSetSurface` → ExoPlayer, `onSetStreamVolume` → jačina, `notifyVideoAvailable` tek posle prvog prikazanog kadra |
| `rs.m11.iptv.tif` | TIF-02 TV Provider Sync | kanali (stabilan identitet `COLUMN_INTERNAL_PROVIDER_ID` = ServiceId, bez duplikata) i programi; bez TV Provider-a radi sa `m11://` URI-jima |
| `rs.m11.iptv.player` | MW-10 Playback Adapter | Media3 ExoPlayer čita Timeshift bafer kroz sopstveni `DataSource` (WAIT = čekanje, EXPIRED = greška); pozicija prikaza → PTS toka |
| `rs.m11.iptv.ui` | APP-01/02 | Lista kanala, programski vodič, dijalog za izbor kvaliteta, TvView + OSD (režim, pozicija, prikazani/izabrani kvalitet, zvuk), info, obaveštenja, tehnički panel, tasteri |
| `rs.m11.iptv` | `Middleware` | jedna instanca IPTV API-ja u procesu, deljena između aplikacije i TV ulaza |

### Upravljanje novim prikazima

- **OK / Enter** ili **L** otvara listu kanala. Strelicama izaberi kanal i potvrdi sa OK. Ako je unet broj, Enter prvo potvrđuje broj.
- **E** ili taster **Guide** otvara programski vodič. U rasporedu koristi ↑/↓ za emisije i ←/→ za kanale. OK otvara naziv, početak, kraj i opis fokusirane emisije. Back vraća fokus na tu emisiju. Pregled drugog kanala zadržava aktivnu reprodukciju.
- **Q** tokom gledanja uživo otvara izbor LOW, MEDIUM ili HIGH. Strelicama označi kvalitet i potvrdi sa OK.
- Sa daljinskog možeš iz liste kanala strelicom ↑ do gornjih dugmadi za vodič i kvalitet. Back ili Esc zatvara prikaz.

## DTV jezgro (`core/`, Deo 3)

| Paket | Modul | Šta radi |
|---|---|---|
| `m11.core.rtsp` | MW-06 RTSP Client | DESCRIBE (provera SDP-a za MP2T) → SETUP (TCP interleaved ili UDP) → PLAY → TEARDOWN; jedna nit čita odgovore i interleaved RTP |
| `m11.core.rtp` | MW-07 RTP Receiver | provera RTP zaglavlja i PT 33, praćenje sequence broja (gubici, duplikati), izdvajanje TS-a i grananje ka baferu i parseru; prekid prijema posle 3 s bez paketa |
| `m11.core.buffer` | MW-08 Timeshift bafer | producer–consumer; kapacitet u medijskom vremenu iz PCR-a (TR-011); reproduktivne pozicije = ključni kadrovi; čitanje DATA/WAIT/EXPIRED/CLOSED; promena kvaliteta bez preskoka i ponavljanja kadra (make-before-break, granica G na ključnom kadru) |
| `m11.core.ts` | MW-11 PSI parser | sopstveno parsiranje PAT/PMT: sekcije kroz više paketa, pointer_field, CRC-32/MPEG-2, verzije, CC prekidi; nazivi stream_type |
| `m11.core.session` | deo MW-05 | `MediaRoute` = RTSP sesija + RTP prijem za jedan lokator (RouteId) |
| `m11.core.platform` | MW-13 / XC-01 | ugovori za vreme, tajmere, HTTP i dijagnostiku; ista logika radi na JVM-u i na Androidu |

### Kontrolna logika (Deo 4)

| Paket | Modul | Šta radi |
|---|---|---|
| `m11.core.api` | MW-01 IPTV API, SC-01 | fasada za aplikaciju: Ack odmah (ACCEPTED/REJECTED uz razlog), tačno jedan `operationFinished` po zahtevu, potvrđeno stanje (`statusChanged`), obaveštenja; arbitraža: promena servisa ima prioritet, noviji tune zamenjuje stariji, Pause i kvalitet se isključuju, tokom zapping-a Pause/kvalitet se odbijaju (P3) |
| `m11.core.session` | MW-05 Session Manager, SC-02 | vlasnik rute: zapping (stari kanal radi dok nova RTSP sesija ne krene), globalni kvalitet, promena kvaliteta sa rokom od 5 s i očuvanjem prethodne isporuke pri neuspehu, prekid prijema (3 s) i automatski reconnect (2 s / 10 s) uz očuvan bafer |
| `m11.core.playback` | MW-09 Playback Controller, SC-03 | LIVE / PAUSED / DELAYED, Resume od pozicije pauze ili od najstarijeg dela uz obaveštenje, Go LIVE bez brisanja bafera, zaostatak i prikazani kvalitet iz PTS-a playera, zvuk 0–100 / mute; `PlayerPort` je ugovor prema ExoPlayer adapteru (MW-10) |
| `m11.core.service` | MW-02/03/04 | REST klijent (`/api/services`, `/api/epg`), servisna baza (kružni zapping 1→2→3→1, broj → servis), EPG (now/next, oznaka „možda nisu ažurni“, osvežavanje starije od 5 min) |
| `m11.core.stream` | MW-12 Stream Info | povezuje sopstveni PAT/PMT parser sa aktivnim servisom (provera program_number prema katalogu), „Čekam PAT/PMT…“ / „PAT/PMT nisu primljeni“ posle 5 s, RTP statistika i popunjenost bafera za tehnički panel |
| `m11.core.model` | API 9.8 | `Service`, `EpgEvent`, `PlaybackStatus`, `StreamInfo`, `Notice`, `ErrorCode`, `M11Config` (sve početne vrednosti iz odgovora na pitanja) |

Sve kontrolne odluke izvršavaju se u jednoj niti middleware-a (event loop), pa je redosled događaja deterministički;
blokirajući RTSP/HTTP pozivi idu u pozadinske niti, a zastareli rezultati se odbacuju po RequestId/RouteId (FR-046.04).

```powershell
.\gradlew.bat test        # svi Java testovi: server (12) + jezgro (38)
```

## Ugovori prema klijentu

**REST (SRV-01)** – `GET /api/services`:
```json
[{"id":"ch1","number":1,"name":"M11 Vesti","programNumber":101,
  "streams":{"LOW":"rtsp://10.0.2.2:8554/ch1/low","MEDIUM":"rtsp://10.0.2.2:8554/ch1/medium","HIGH":"rtsp://10.0.2.2:8554/ch1/high"}}]
```
`GET /api/epg?from=2026-12-03T08:00:00Z&to=2026-12-04T08:00:00Z[&serviceId=ch1]` →
`[{"id":"ch1-…","serviceId":"ch1","title":"Dnevnik","start":"…Z","end":"…Z","description":"…"}]` (svaka emisija demonstracionog rasporeda ima opis).
Vreme je u UTC-u (ISO-8601), a klijent ga prikazuje u lokalnoj zoni.

**RTSP/RTP (SRV-02)** – `OPTIONS / DESCRIBE / SETUP / PLAY / TEARDOWN / GET_PARAMETER`; SDP `m=video 0 RTP/AVP 33`, `a=rtpmap:33 MP2T/90000`.
Transport `RTP/AVP/TCP;unicast;interleaved=0-1` (preporučeno za emulator) ili `RTP/AVP;unicast;client_port=a-b`.
Isporuka počinje ključnim kadrom na aktuelnoj poziciji zajedničkog LIVE sata, uz ubačene PAT i PMT na početku.
Svi kvaliteti istog kanala dele isti sat i iste PID-ove (video 0x100, audio 0x101, PMT 0x1000), pa je prelaz između kvaliteta vremenski usklađen.
RTSP PAUSE se ne koristi, jer je pauza lokalna (D10).

## Poznata ograničenja simulacije
- Na prelazu petlje (na svakih 10 min) zvuk ima pauzu do ~0,4 s: AAC okviri se ne poklapaju tačno sa trajanjem fajla, pa server odbacuje okvir koji bi se preklopio. Video je neprekidan.
- Server ne šalje RTCP izveštaje (nisu potrebni za prijem MP2T toka).
