# Predlog zahteva za nativni TV ulaz (C/C++)

> **Status:** predlog za pregled, **nije deo specifikacije**. Numeracija je privremena (`N`); posle prilagođavanja
> specifikacije zahtevi dobijaju konačne ID-jeve i upisuju se u specifikaciju i RTM.
>
> Kontekst: postojeći Java TV ulaz ostaje nepromenjen; dodaje se drugi TV ulaz čiji je DTV middleware u C++17
> (modul `native`, biblioteka `libm11native.so`). Korisnički interfejs i katalog kanala su zajednički.

Vremenske vrednosti u NFR-N01 vezane su za odgovore na pitanja (tačke) i za `M11Config`, odakle ih Java ulaz uzima.
Kad specifikacija bude prilagođena, oznake tačaka treba zameniti ID-jevima odgovarajućih NFR-ova.

## Tehnički zahtevi (TR)

| ID | Zahtev | Kako se proverava |
|---|---|---|
| **TR-N01** | DTV middleware nativnog TV ulaza je implementiran u **C++17** i preveden NDK-om u deljenu biblioteku `libm11native.so` za x86_64 (emulator) i arm64-v8a. | build; `.so` za oba ABI-ja u APK-u |
| **TR-N02** | Nativni middleware obuhvata module MW-01…MW-09, MW-11, MW-12 i XC-01 (API, sesija, RTSP, RTP, bafer, reprodukcija, servisi, EPG, REST klijent, PSI parser, Stream Info, dijagnostika) i **ne koristi** Java implementaciju iz modula `core`. MW-10 (Playback Adapter) i MW-13 (PAL) ostaju u Javi. | pregled zavisnosti: `native` ne poziva klase iz `m11.core` osim modela i interfejsa |
| **TR-N03** | Sva komunikacija između Java i C++ dela ide kroz **jednu JNI klasu** (`NativeBridge`) u modulu `native`. Kontrolne komande, upiti, događaji i čitanje Timeshift bafera za plejer su metode te klase; nijedna druga Java klasa ne deklariše `native` metode niti prima pozive iz C++. | pretraga za `native ` u Java kodu daje samo `NativeBridge`; svi `JNIEXPORT` simboli pripadaju njoj |
| **TR-N04** | Dekodiranje i prikaz (ExoPlayer, MediaCodec, AudioTrack, Surface) su platformski sloj (PAL) u Javi; nativni middleware im predaje MPEG-TS iz sopstvenog Timeshift bafera. *(Privremeno, do potvrde profesora.)* | pregled koda; R03 na C++ ulazu |
| **TR-N05** | **Biblioteke:** (a) produkcioni C++ kod koristi samo standardnu biblioteku C++17 – JSON parser je sopstveni (port `m11.core.json.Json`), bez spoljne biblioteke – i sistemske API-je platforme iz NDK-a (POSIX soketi za RTSP/RTP/HTTP, Android log, JNI); (b) C++ testovi koriste **samo standardnu biblioteku** (sopstveni mali skup provera, bez test framework-a) i izvršavaju se na emulatoru; (c) Java integracioni testovi na emulatoru koriste JUnit 4 i AndroidX Test. | `CMakeLists.txt` povezuje samo `log` (Android); nema spoljnih biblioteka ni preuzetih izvornih fajlova; `build.gradle` modula `native` ima samo navedene test zavisnosti |
| **TR-N06** | **Neregresija Java ulaza:** dodavanje nativnog ulaza ne menja ponašanje Java ulaza. Svi postojeći automatski testovi (`gradlew test`, trenutno 47: 12 server + 35 core) prolaze posle svake izmene, a ručne provere iz `PROVERA_DEO5.md` na Java ulazu daju iste rezultate kao pre. | `gradlew test` posle svake izmene; ponovljene ručne provere na ikonici „M11 TV“ |

## Funkcionalni zahtevi (FR)

| ID | Zahtev | Kako se proverava |
|---|---|---|
| **FR-N01** | Aplikacija registruje **dva TV ulaza** u sistemu (Java i C++). Korisnik bira ulaz u aplikaciji – tasterom **N** ili dugmetom **„Ulaz: Java / C++“** u listi kanala – a oba ulaza koriste isti korisnički interfejs i isti katalog kanala sa OTT MW servera. **Aktivan ulaz je uvek vidljiv na ekranu** (oznaka „Ulaz: Java“ / „Ulaz: C++“ u uglu, u info dijalogu i u naslovu liste kanala). *(Android TV launcher prikazuje jednu ikonicu po aplikaciji, pa se ulaz bira u aplikaciji; C++ ulaz se može pokrenuti i direktno, komponentom `rs.m11.iptv/.ui.LiveTvNativeActivity`.)* | `dumpsys tv_input` pokazuje 2 ulaza; N i dugme menjaju ulaz, oznaka u uglu prati ulaz; oba ulaza prikazuju iste kanale |
| **FR-N02** | **Paritet ulaza:** za iste korisničke komande i iste uslove (servisi, EPG, prekid toka, nedostupan REST) oba ulaza daju isto potvrđeno stanje, ista obaveštenja i isti ishod operacije. | ista integraciona test klasa prolazi za obe implementacije; ručne provere sa sufiksom `-N` |

## Nefunkcionalni zahtevi (NFR)

| ID | Zahtev | Kako se proverava |
|---|---|---|
| **NFR-N01** | Nativni ulaz ispunjava iste vremenske zahteve kao Java ulaz, sa istim vrednostima iz `M11Config`. **Prva slika posle promene servisa:** zahtev je ispunjen ako prva slika stigne za **≤ 3 s** (t. 24); **8 s** je rok posle kog se promena servisa (tune) proglašava neuspelom (`tuneTimeoutMs`). Ostale vrednosti: promena kvaliteta – rok 5 s (`qualityTimeoutMs`); otkrivanje prekida prijema – 3 s bez paketa (t. 18; `receiveLossTimeoutMs`); ponovno povezivanje – 2 s, pa 10 s (`retryFastMs`, `retrySlowMs`); „PAT/PMT nisu primljeni“ – 5 s (`psiTimeoutMs`); LIVE prag – 2 s (`liveThresholdMs`). | vreme od `TIF-01: onTune` do `prvi kadar` u Logcat-u; isti integracioni testovi kao za Java ulaz |
| **NFR-N02** | Greška u nativnom middleware-u ne ostavlja aplikaciju u nedefinisanom stanju: neuspela operacija se završava ishodom FAILED uz obaveštenje, kao u Java ulazu. | test sa nedostupnim serverom i prekidom toka |
| **NFR-N03** | Nativni middleware beleži dijagnostiku u Logcat sa istim tagom (`M11`) i prefiksom `C++:`, tako da su logovi oba ulaza uporedivi. | filter `tag:M11` prikazuje oba ulaza |
| **NFR-N04** | **Oslobađanje nativnih resursa:** pri zatvaranju poslednje TIF sesije i pri `release` nativni middleware šalje RTSP TEARDOWN i zatvara sokete, zaustavlja i čeka (join) sve svoje niti, oslobađa memoriju bafera, briše JNI globalne reference i odvaja niti od JVM-a. Posle **20 ciklusa** otvaranja i zatvaranja C++ ulaza broj niti procesa i *Native Heap* vraćaju se na početnu vrednost (uz toleranciju utvrđenu prvim merenjem), a `admin/sessions` ne prikazuje nijednu sesiju. | `adb shell dumpsys meminfo rs.m11.iptv` (Native Heap); broj niti iz `/proc/<pid>/status`; `http://127.0.0.1:8555/admin/sessions` |

## Otvorena pitanja

1. **TR-N05 (c) uvodi nove test biblioteke.** Postojeći testovi (`core`, `server`) su JVM testovi na **JUnit 5**
   (`org.junit.jupiter:junit-jupiter:5.10.3`); JUnit 4 i AndroidX Test se u projektu trenutno ne koriste, a folder
   `androidTest` ne postoji. Testovi na emulatoru (AndroidJUnitRunner) zahtevaju JUnit 4, jer JUnit 5 na Androidu
   radi samo uz dodatni plugin treće strane. Treba potvrditi da su JUnit 4 i AndroidX Test dozvoljeni.
2. **NFR-N04:** tolerancija za memoriju i broj niti upisuje se kao broj posle prvog merenja na radnom C++ ulazu.
3. **TR-N04:** zadržavanje ExoPlayer-a u Javi čeka potvrdu profesora.
4. **TR-N06** je označen kao TR (ograničenje razvoja); po potrebi može biti NFR.
