# Provera Live TV aplikacije na Android TV emulatoru

Cilj: praktično zatvoriti rizike koji se ne mogu proveriti bez emulatora. Statusi se upisuju kao
*uspešno / neuspešno / nije izvršeno / nije moguće proveriti*. Posle svake provere pokrenite
`powershell -ExecutionPolicy Bypass -File tools\collect-logs.ps1 -Id <ID>`, a folder iz `tests\results\<ID>\` pošaljite (ili gurnite u repo).

Preduslov: serveri rade (`tools\start-servers.ps1`), Android TV emulator radi, aplikacija je pokrenuta (uputstvo, korak 7).

| ID | Provera | Postupak | Očekivano | Zahtevi |
|---|---|---|---|---|
| R01-a | TV ulaz registrovan | `adb shell dumpsys tv_input` | na listi je `rs.m11.iptv/.tif.M11TvInputService` | FR-047.01, TR-012 |
| R01-b | Kanali u TV Provider-u | `adb shell content query --uri content://android.media.tv/channel` | 3 reda, `display_number` 1/2/3, `internal_provider_id` ch1/ch2/ch3; posle ponovnog pokretanja i dalje 3 (bez duplikata) | FR-048.01–03 |
| R01-c | Video tek posle prvog kadra | logcat: redosled `TIF-01: onTune` → … → `PLAYER: prvi prikazani kadar` | slika se pojavljuje; „Čekam sliku…“ dok nema prvog kadra | FR-047.05 |
| R03 | RTSP/RTP sa MPEG-TS u emulatoru | pokretanje aplikacije | `RTSP: DESCRIBE/SETUP/PLAY … 200 OK`, slika i zvuk | FR-007.02–07 |
| R04-a | Čitanje rastućeg bafera | gledati 1 min u LIVE-u | bez zastoja; `LIVE` u uglu | NFR-002, TR-010 |
| R04-b | Pauza i nastavak | P, sačekati 10 s, P | slika stoji; zaostatak raste (−00:10); posle nastavka `▶ ODLOŽENO −00:10`, slika nastavlja od mesta pauze | FR-024–026, FR-029 |
| R04-c | Go LIVE | u ODLOŽENO pritisnuti V | `▶ LIVE`, vreme u kadru skače na aktuelno | FR-027 |
| R04-d | Prepisana pauza | P, sačekati 70 s (kapacitet 60 s), P | poruka „Pozicija pauze više nije dostupna…“, nastavak sa ~−01:00 | FR-026 |
| R05 | Promena kvaliteta na playeru | u LIVE-u Q → izabrati HIGH → OK (početni MEDIUM) | „→ HIGH (u toku)“, pa „Izabran: HIGH“; traka u kadru se menja u HIGH, vreme u kadru teče bez skoka i ponavljanja, zastoj ≤ 2 s | FR-031–035, t. 15–16 |
| R10 | Tasteri u emulatoru | svi tasteri iz uputstva 7.4 | svaki ima efekat (emulator: *Send keyboard shortcuts to → Virtual device*) | HLR-013 |
| ZAP | Brzi zapping | ↑ tri puta brzo sa kanala 1 | završava na kanalu 1, bez rušenja | FR-046.02/03 |
| SIG | Prekid toka | browser: `http://127.0.0.1:8555/admin/outage?channel=ch1&seconds=10` | posle ~3 s „Nema signala – pokušavam ponovo“, zatim automatski nastavak | FR-044/045 |
| PSI | Tehnički panel | T, uporediti sa `ffprobe -show_programs media\ch1_medium.ts` | program 101, PMT PID 0x1000, PCR PID 0x0100, video 0x0100 H.264, audio 0x0101 AAC | FR-041 |

## Provera novih prikaza

| Provera | Postupak | Očekivano ponašanje |
|---|---|---|
| Izbor kanala | Otvorite listu tasterom L ili OK, označite M11 Sport i potvrdite sa OK. Ponovo otvorite listu. | Na TV-u se prikazuje kanal 2, a u listi pored njega stoji „Gledate“. |
| Pregled rasporeda | Dok gledate M11 Sport pritisnite E ili Guide. U rasporedu pritisnite → za M11 Film, a zatim ↑/↓ za pregled termina. Vratite se sa Back. | Vodič prikazuje emisije izabranog kanala sa lokalnim vremenom. Posle zatvaranja i dalje gledate M11 Sport. |
| Izbor kvaliteta | U režimu LIVE otvorite Q, označite HIGH i potvrdite sa OK. | Po završetku promene oznake „Izabran“ i „Gledate“ prikazuju HIGH. |
| Odustajanje | Ponovo otvorite Q, označite LOW i pritisnite Back. | Dijalog se zatvara i prethodno izabrani kvalitet ostaje aktivan. |

**Dosadašnja proba.** Na TV emulatoru sa testnim APK-om potvrđeni su izbor kanala iz liste, otvaranje vodiča, pregled drugog kanala u vodiču i prelaz MEDIUM → HIGH. Na ažuriranom serveru potvrđeni su popunjen vodič za tri kanala, detalji emisije na OK i povratak na isti red. Pri završetku poslednje TIF sesije zabeležen je RTSP TEARDOWN, a nova sesija prikazala je prvi kadar u istom procesu. [Dokazi provere](../tests/results/EPG-TIF/README.md)

## Provera C++ ulaza (-N)

Iste provere kao iznad, ali na nativnom ulazu: **N** (ili dugme „Ulaz: Java / C++“ u listi kanala), gore desno mora
pisati „Ulaz: C++“. Zahtevi u predlogu: [native-zahtevi-predlog.md](native-zahtevi-predlog.md).

| ID | Provera | Postupak | Očekivano | Zahtevi | Status |
|---|---|---|---|---|---|
| R01-N | Dva TV ulaza | `adb shell dumpsys tv_input` | `M11TvInputService` i `NativeTvInputService` | FR-N01 | uspešno (30.11.2026.) |
| R03-N | Slika i zvuk | N | `C++: SESSION: ACTIVE`, `C++: API: #… TUNE → SUCCESS`, slika kanala 1 | FR-007, NFR-N01 | uspešno |
| ZAP-N | Promene kanala | ↑/↓ 15 puta, brojevi, lista; ↑ tri puta brzo | svaka promena sa prvim kadrom; brzo → završava na poslednjem; na serveru 1 RTSP sesija | FR-046 | uspešno (16/16) |
| R04-N | Pauza, ODLOŽENO, Go LIVE, prepisana pauza | P 10 s P, V; P 70 s P | `ODLOŽENO −00:1x`, LIVE; posle 70 s „Pozicija pauze više nije dostupna…“ i `ODLOŽENO −00:59` | FR-024–027 | uspešno |
| R05-N | Kvalitet | Q → HIGH | „→ HIGH (u toku)“, pa Gledate/Izabran HIGH | FR-031–035 | uspešno |
| SIG-N | Prekid toka | `admin/outage?channel=ch1&seconds=8` | „Nema signala – pokušavam ponovo“, zatim sam nastavlja | FR-044/045 | uspešno |
| EPG-N | Vodič i info | E, ←/→, OK; I | isti raspored kao Java ulaz, „• Sada“, detalji | FR-020–022 | uspešno |
| PSI-N | Tehnički panel | T na oba ulaza | isti podaci kao Java ulaz i `ffprobe` (101, 0x1000, 0x0100, H.264, AAC) | FR-041 | uspešno |
| PAR | Paritet (automatski) | `gradlew :native:connectedDebugAndroidTest` | 5 scenarija × (Java, C++) prolaze | FR-N02 | uspešno (10/10, dva puta) |
| N04 | Oslobađanje resursa | 20 ciklusa otvaranja/zatvaranja C++ ulaza | niti i Native Heap stabilni, 1 RTSP sesija | NFR-N04 | uspešno – [merenje](../tests/results/NFR-N04/README.md) |

**DECODING_FAILED pri prelazu Java → C++ (rešeno).** Ranije je pri skoro svakom prelazu stari plejer prijavljivao
`ERROR_CODE_DECODING_FAILED` („rendering to non-initialized (obsolete) surface“): `setSurface(null)` iz TIF sesije
čekao je u redu glavne niti, a Surface TvView-a je u međuvremenu bio uništen gašenjem aktivnosti. Greška je pogađala
samo plejer koji se gasi (novi ulaz je uvek kretao uspešno). Sada se pri prelazu Surface otpušta pre zatvaranja
TV sesije, a `setSurface` iz glavne niti deluje odmah (ExoPlayer sačeka da kodek otpusti Surface). Provera: 10 prelazaka
N i 40 prelazaka u merenju NFR-N04 – 0 `DECODING_FAILED`.

## Ako nešto ne radi – šta da pošaljete
- izlaz `tools\collect-logs.ps1` (logcat M11 i greške, dumpsys, kanali, snimak ekrana);
- kratak opis: šta je pritisnuto i šta se desilo.

Najverovatnija mesta za podešavanje posle prve probe (navedena unapred, da se ne traže):
- **ExoPlayer ne startuje / crn ekran** → `logcat_greske.txt`: greška dekodera ili ekstraktora (R03/R04);
- **prelaz kvaliteta zastaje** → ponašanje MediaCodec-a pri promeni rezolucije (R05);
- **TV Provider odbija upis** → u logu `TIF-02: TV Provider nije dostupan`; aplikacija tada radi sa `m11://` URI-jima (R01).
