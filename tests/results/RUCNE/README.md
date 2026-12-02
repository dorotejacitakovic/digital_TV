# Ručne provere iz specifikacije – rezultati (2. decembar 2026)

| Stavka | Vrednost |
|---|---|
| Okruženje | Android TV emulator API 36 (x86_64), simulacioni serveri na Windows hostu, 8 kanala iz videa (EPG katalog) |
| Grana / commit | `epg-dodatne-emisije` / `13daf4b` |
| Ulazi | Java (`java/`) i C++ (`cpp/`) – isti scenario na oba ulaza |
| Snimci ekrana | pravljeni konzolom emulatora (`adb emu screenrecord screenshot`, hvata i video) i pregledani tokom provere; posle provere obrisani zbog veličine (~100 MB) – nazivi u tabelama označavaju korak scenarija, trajni dokaz su logovi |
| Logovi | `logcat_M11.txt` (tag M11; C++ ulaz sa prefiksom `C++:`), `logcat_greske.txt` (FATAL/ANR/DECODING_FAILED – prazno) |

## Funkcionalni TC (bili „ZA RUČNU PROVERU“) – svi uspešni na oba ulaza

| TC | Dokaz (isti naziv u `java/` i `cpp/`) | Ishod |
|---|---|---|
| TC-007.06 video | `01_video_live` – slika kanala 1 (KvizTV) | slika aktivnog servisa |
| TC-007.07 audio | log: `audio dekoder c2.android.aac.decoder`, `48000 Hz, 2 kan.`, `greške audio izlaza: 0`, `svira=true` | USPEŠNO (log) – zvuk nije meren uhom |
| TC-010.01 | `09_unos_3`, `12_unos_12` | cifre se skupljaju u unos („12_“) |
| TC-010.02 | `11_enter_kanal5` | 5 + ENTER odmah bira kanal 5 (NatGeo) |
| TC-010.03 | `09_unos_3` → `10_posle_roka_kanal3` | posle roka bira kanal 3 (Sport TV) |
| TC-011.01–03 | `16_lista` | lista: broj i naziv svakog servisa |
| TC-011.04 | `17_lista_fokus` | fokus se pomera (okvir) |
| TC-011.05 | `18_aktiviran_iz_liste` | OK aktivira fokusirani servis (24Kitchen) |
| TC-012.01–08 | `02_info` | info: broj, naziv, tekuća emisija, početak/kraj, sledeća, kvalitet (HD · MEDIUM) |
| TC-012.09 | `03_info_zatvoren` | info se zatvara posle roka (5 s) |
| TC-013.01–02 | `17`, `18` | strelice i ENTER u dijalogu |
| TC-013.03 | `09`–`13` | cifre za direktan izbor |
| TC-013.04 | `02` (I), `16` (L), `19` (Q), `22` (T), `24` (E) | slovni tasteri otvaraju dijaloge |
| TC-013.05 | `14_zap_gore`, `15_zap_dole` | zapping gore/dole |
| TC-013.06 | `04_jacina`, `05_mute` | + / − / M |
| TC-013.07 | `06_pauza`, `07_odlozeno`, `08_go_live` | P (pauza/nastavak), V (Go LIVE) |
| TC-013.08 | `19_kvalitet_dijalog` | Q otvara izbor kvaliteta |
| TC-016.01 | `04_jacina` | prikaz jačine (55, traka) |
| TC-019.01 | `05_mute` | indikator mute (0, precrtan zvučnik) |
| TC-028.01 | `01_video_live` | ● LIVE |
| TC-028.02 | `06_pauza` | ❚❚ PAUZA −00:05 |
| TC-028.03 | `07_odlozeno` | ▶ ODLOŽENO −00:07 |
| TC-031.01 | `19_kvalitet_dijalog` | LOW / MEDIUM / HIGH sa rezolucijom |
| TC-041.01–08 | `22_tehnicki_panel` | PAT program 107 → PMT PID 0x1000; PMT program 107, PCR PID 0x0100; video 0x0100 0x1B H.264, audio 0x0101 0x0F AAC – isto kao `media/manifest.txt` (ffprobe) |
| TC-041.09 | `23_panel_novi_kanal` | posle promene kanala panel prikazuje program 108 |

Dodatno potvrđeno na ekranu (ranije samo na nivou API-ja): TC-042.02 (`13_nevazeci_broj`), TC-043.01 (`27_rest_nedostupan`,
`28_rest_vracen` – REST 503 pa katalog 8 servisa), TC-044.01/02 (`25_nema_signala`, `26_signal_vracen`), TC-029.04 (`01`, LIVE bez
numeričkog zaostatka), TC-017.02 (log: `jačina iz TIF sesije: 0.0` posle M).

## PV provere (bile „NIJE IZVRŠENO“) – `pv/`

| PV | Postupak | Rezultat |
|---|---|---|
| PV-NFR-001 | tune + odmah lista i ↓ (`pv_fokus_tokom_tune`) | fokus se pomerio dok promena kanala traje; odziv < 0,4 s (bez usvojenog praga) |
| PV-NFR-002 | LOW, HIGH, MEDIUM po 60 s (`merenja.txt`, `live_q*.txt`; kvalitet potvrđen u `admin/sessions`) | brzina reprodukcije 0,97–1,04×, 0 underrun, 0 prekida; 1 diskontinuitet audio vremena na MEDIUM (zvuk emulatora) |
| PV-NFR-003 | isto | 0 izgubljenih RTP paketa (panel), nema obaveštenja o gubitku |
| PV-NFR-004 | 12 promena kanala + 2 promene kvaliteta | 1 → 1 RTSP sesija; niti 44 → 48, posle 20 s 46 (+2, u predloženoj toleranciji ±3); uz raniji NFR-N04 (20 ciklusa) |
| PV-NFR-007 | `17_lista_fokus`, `19_kvalitet_dijalog`, vodič `24_vodic` | fokus jasno označen (roze okvir / dugme) |
| PV-NFR-008 | `20_kvalitet_u_toku` | „Gledate: MEDIUM · Izabran: HIGH“ – dve različite oznake |
| PV-NFR-009 | `02_info`, `22_tehnicki_panel`, `24_vodic` (1920×1080) | sav bitan tekst čitljiv |
| PV-NFR-011 | `logcat_M11.txt` | poreklo greške (REST 503), prelazi (SWITCHING_QUALITY → HIGH), ishodi (#n CMD → SUCCESS), granice bafera (PAUSED na PTS / ključni kadar) |
| PV-TR-001 | inspekcija | Application `rs.m11.iptv.ui`, AL `core` (m11.core.*), PAL ugovori `m11.core.platform` + implementacije `rs.m11.iptv.platform/player`, HAL = Android |
| PV-TR-002 | inspekcija | `core` je čist Java modul bez Android uvoza (0 `import android` u `core/src/main`) |
| PV-TR-003 | inspekcija | platforma iza interfejsa (`PlayerPort`, `Diag`, `Clock`, HTTP); Java ulaz radi bez JNI-ja (nativni ulaz je opcioni drugi TV ulaz) |
| PV-TR-004 | inspekcija | Model = potvrđeno stanje API-ja (`PlaybackStatus`), View = raspored + render metode, Controller = obrada tastera → API |
| PV-TR-005 | pauza + T (`pv_pauza_panel_1/2`) | tokom pauze RTP paketi 3 675 → 4 917 i bafer 13,4 → 18,4 s: parser i upis rade |
| PV-TR-006 | serverski log ceo dan | 306 SETUP, 157 DESCRIBE, 143 PLAY, 145 TEARDOWN, **0 PAUSE**; RTP samo u TS kanalu |
| PV-TR-007 | inspekcija + log | stanje API-ja (IptvApi.State), ruta (SessionManager) i reprodukcija (PlaybackController) odvojeni; potvrde iz `statusChanged` |
| PV-TR-008 | log promene kvaliteta | SWITCHING_QUALITY → HIGH (04:02:34.182), pa `#16 SET_QUALITY → SUCCESS` (04:02:34.786); UI „Izabran“ pre „Gledate“ |
| PV-TR-009 | log + snimci | korisnička komanda (#n), sistemska potvrda (prvi kadar → TUNE SUCCESS), istek tajmera (unos broja posle roka, `10_…`) |
| PV-TR-010 | `pv_pauza_panel_1/2` + inspekcija | prijem (nit RTP) i čitanje (plejer) napreduju nezavisno |

Padovi i ANR: 0 (oba ulaza i PV probe).
