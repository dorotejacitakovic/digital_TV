# Deo 5 – provera na Android TV emulatoru

Cilj: praktično zatvoriti rizike koji se ne mogu proveriti bez emulatora. Statusi se upisuju kao
*uspešno / neuspešno / nije izvršeno / nije moguće proveriti*. Posle svake provere pokrenite
`powershell -ExecutionPolicy Bypass -File tools\collect-logs.ps1 -Id <ID>`, a folder iz `tests\results\<ID>\` pošaljite (ili gurnite u repo).

Preduslov: serveri rade (`tools\start-servers.ps1`), emulator `M11_ATV` radi, aplikacija je pokrenuta (uputstvo, korak 7).

| ID | Provera | Postupak | Očekivano | Zahtevi |
|---|---|---|---|---|
| R01-a | TV ulaz registrovan | `adb shell dumpsys tv_input` | na listi je `rs.m11.iptv/.tif.M11TvInputService` | FR-047.01, TR-006 |
| R01-b | Kanali u TV Provider-u | `adb shell content query --uri content://android.media.tv/channel` | 3 reda, `display_number` 1/2/3, `internal_provider_id` ch1/ch2/ch3; posle ponovnog pokretanja i dalje 3 (bez duplikata) | FR-048.01–03 |
| R01-c | Video tek posle prvog kadra | logcat: redosled `TIF-01: onTune` → … → `PLAYER: prvi prikazani kadar` | slika se pojavljuje; „Čekam sliku…“ dok nema prvog kadra | FR-047.05 |
| R03 | RTSP/RTP sa MPEG-TS u emulatoru | pokretanje aplikacije | `RTSP: DESCRIBE/SETUP/PLAY … 200 OK`, slika i zvuk | FR-007.02–07 |
| R04-a | Čitanje rastućeg bafera | gledati 1 min u LIVE-u | bez zastoja; `LIVE` u uglu | NFR-002, TR-022 |
| R04-b | Pauza i nastavak | P, sačekati 10 s, P | slika stoji; zaostatak raste (−00:10); posle nastavka `▶ ODLOŽENO −00:10`, slika nastavlja od mesta pauze | FR-024–026, FR-029 |
| R04-c | Go LIVE | u ODLOŽENO pritisnuti V | `▶ LIVE`, vreme u kadru skače na aktuelno | FR-027 |
| R04-d | Prepisana pauza | P, sačekati 70 s (kapacitet 60 s), P | poruka „Pozicija pauze više nije dostupna…“, nastavak sa ~−01:00 | FR-026 |
| R05 | Promena kvaliteta na playeru | u LIVE-u Q (MEDIUM → HIGH) | „→ HIGH (u toku)“, pa „Izabran: HIGH“; traka u kadru se menja u HIGH, vreme u kadru teče bez skoka i ponavljanja, zastoj ≤ 2 s | FR-031–035, t. 15–16 |
| R10 | Tasteri u emulatoru | svi tasteri iz uputstva 7.4 | svaki ima efekat (emulator: *Send keyboard shortcuts to → Virtual device*) | HLR-013 |
| ZAP | Brzi zapping | ↑ tri puta brzo sa kanala 1 | završava na kanalu 1, bez rušenja | FR-046.02/03 |
| SIG | Prekid toka | browser: `http://127.0.0.1:8555/admin/outage?channel=ch1&seconds=10` | posle ~3 s „Nema signala – pokušavam ponovo“, zatim automatski nastavak | FR-044/045 |
| PSI | Tehnički panel | T, uporediti sa `ffprobe -show_programs media\ch1_medium.ts` | program 101, PMT PID 0x1000, PCR PID 0x0100, video 0x0100 H.264, audio 0x0101 AAC | FR-041 |

## Ako nešto ne radi – šta da pošaljete
- izlaz `tools\collect-logs.ps1` (logcat M11 i greške, dumpsys, kanali, snimak ekrana);
- kratak opis: šta je pritisnuto i šta se desilo.

Najverovatnija mesta za podešavanje posle prve probe (navedena unapred, da se ne traže):
- **ExoPlayer ne startuje / crn ekran** → `logcat_greske.txt`: greška dekodera ili ekstraktora (R03/R04);
- **prelaz kvaliteta zastaje** → ponašanje MediaCodec-a pri promeni rezolucije (R05);
- **TV Provider odbija upis** → u logu `TIF-02: TV Provider nije dostupan`; aplikacija tada radi sa `m11://` URI-jima (R01).
