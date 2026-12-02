# M11 – Uputstvo za pokretanje (Windows + Android Studio + Android TV emulator)

Ovo uputstvo vodi od praznog Windows računara do sistema koji radi: serveri na Windows-u i Android TV aplikacija u emulatoru.
Svaki korak ima **proveru**, pa se uvek zna da li je korak uspeo pre prelaska na sledeći.

> Ako već imate medije i TV emulator, počnite od koraka 4 (serveri), zatim pokrenite aplikaciju po koraku 7. U odeljku 7.4 su komande za listu kanala, programski vodič i dijalog kvaliteta.

---

## 0. Kako delovi sistema komuniciraju

```mermaid
flowchart LR
  subgraph HOST["Windows računar (host)"]
    REST["SRV-01 OTT MW REST<br/>port 8080<br/>JSON: servisi + EPG"]
    RTSP["SRV-02 RTSP/RTP<br/>port 8554<br/>MPEG-TS u RTP-u"]
    ADMIN["Admin port 8555<br/>(simulacija prekida)"]
    MEDIA[("media/*.ts + slike<br/>8 kanala × 3 kvaliteta")]
    MEDIA --> RTSP
  end
  subgraph EMU["Android TV emulator"]
    APP["M11 Live TV aplikacija<br/>+ TvInputService"]
  end
  APP -- "HTTP GET 10.0.2.2:8080" --> REST
  APP -- "RTSP (TCP) + RTP interleaved<br/>10.0.2.2:8554" --> RTSP
```

**Važno:** emulator vidi Windows računar na adresi **`10.0.2.2`** (to je posebna adresa emulatora za `127.0.0.1` hosta).
Zato REST server u lokatorima vraća `rtsp://10.0.2.2:8554/...`. Na samom Windows-u (browser, VLC, ffplay) koristite `127.0.0.1`.

| Port | Server | Čemu služi |
|---|---|---|
| 8080 | OTT MW REST (SRV-01) | `GET /api/services`, `GET /api/services/{id}`, `GET /api/epg?from=&to=` |
| 8554 | RTSP/RTP (SRV-02) | `rtsp://…/ch1/low`, `/ch1/medium`, `/ch1/high` (isto za ch2, ch3) |
| 8555 | Admin medijskog servera | `/admin/outage?channel=ch1&seconds=10`, `/admin/sessions` |

---

## 1. Jednokratna instalacija

### 1.1 Git
Preuzmite sa <https://git-scm.com/download/win> i instalirajte sa podrazumevanim opcijama.
**Provera** (novi PowerShell prozor): `git --version`

### 1.2 Android Studio (u sebi ima i Javu)
1. Preuzmite Android Studio sa <https://developer.android.com/studio> i instalirajte (opcije: *Android Studio* + *Android Virtual Device*).
2. Pri prvom pokretanju izaberite **Standard** podešavanje; on preuzima Android SDK u `%LOCALAPPDATA%\Android\Sdk`.
3. Android Studio sadrži JDK (JetBrains Runtime). Da bi `gradlew` iz komandne linije koristio isti JDK, postavite promenljive (jednom, za vašeg korisnika):

```powershell
[Environment]::SetEnvironmentVariable("JAVA_HOME", "C:\Program Files\Android\Android Studio\jbr", "User")
[Environment]::SetEnvironmentVariable("Path", $env:Path + ";C:\Program Files\Android\Android Studio\jbr\bin;$env:LOCALAPPDATA\Android\Sdk\platform-tools;$env:LOCALAPPDATA\Android\Sdk\emulator", "User")
```

Zatvorite i ponovo otvorite PowerShell.
**Provera:** `java -version` i `adb version`.

> **Verzija Jave:** projekat koristi **Gradle 9.8.2** (preuzima se automatski kroz `gradlew`), koji radi sa **Javom 17–25**.
> Odgovara i JBR iz Android Studija (21) i samostalno instaliran JDK 25. Ako ste ranije dobili grešku
> `Unsupported class file major version 69`, uradite `git pull`: to je bio stari Gradle 8.14.3, koji ne podržava Javu 25.

### 1.3 SDK komponente i Android TV image
U Android Studio-u: **More Actions → SDK Manager** (ili *Settings → Languages & Frameworks → Android SDK*):

- kartica **SDK Platforms**: instalirajte **Android SDK Platform 36** za prevođenje aplikacije (`compileSdk = 36`);
- kartica **SDK Tools**: označite **Android SDK Platform-Tools**, **Android Emulator**, **Android SDK Build-Tools**;
- za nativni (C++) ulaz još **NDK (Side by side)** i **CMake** – verzije su upisane u `native/build.gradle`
  (`ndkVersion = '30.0.16248370'`, CMake `4.1.2`); po potrebi u SDK Tools uključite *Show Package Details* i izaberite baš te verzije;
- kliknite **Apply** i prihvatite licence.

Sam TV image se preuzima u koraku 5 pri pravljenju emulatora.

### 1.4 Hardversko ubrzanje emulatora
Emulator bez ubrzanja radi neupotrebljivo sporo.
- **Windows 10/11:** *Control Panel → Programs → Turn Windows features on or off* → uključite **Windows Hypervisor Platform**, pa restartujte računar.
- Ako imate AMD procesor, u SDK Tools može se instalirati i **Android Emulator hypervisor driver**.
- Virtualizacija (Intel VT-x / AMD-V) mora biti uključena u BIOS-u.

### 1.5 FFmpeg
```powershell
winget install --id Gyan.FFmpeg -e
```
Zatvorite i ponovo otvorite PowerShell.
**Provera:** `ffmpeg -version` i `ffprobe -version`.
(Bez `winget`-a: preuzmite „full build“ sa <https://www.gyan.dev/ffmpeg/builds/>, raspakujte u `C:\ffmpeg` i dodajte `C:\ffmpeg\bin` u Path.)

---

## 2. Preuzimanje koda

Koristite putanju **bez razmaka i bez naših slova** (npr. `C:\m11`), jer neki Android alati imaju problem sa takvim putanjama.

```powershell
mkdir C:\m11
cd C:\m11
git clone https://github.com/dorotejacitakovic/digital_TV.git
cd digital_TV
```

**Provera prevođenja i testova servera** (prvi put Gradle preuzima biblioteke, pa traje 1–3 minuta):

```powershell
.\gradlew.bat :server:test
```

Na kraju mora da piše `BUILD SUCCESSFUL`. Testovi sami generišu kratke medije FFmpeg-om (8 s), pa FFmpeg mora biti instaliran.

> Ako PowerShell odbije da pokrene skriptu (`running scripts is disabled`), sve `.ps1` skripte pokrećite ovako:
> `powershell -ExecutionPolicy Bypass -File tools\ime-skripte.ps1`

---

## 3. Generisanje medija

```powershell
powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1
```

- Kanali se prave iz stvarnih videa u folderu **`Desktop\videi`** (drugi folder: `-VideoDir "D:\videi"`). Spisak kanala je u
  **`tools\emisije.properties`**: za svaki kanal naziv, video, slika emisije, naslov i opis emisije.
- Svaki video postaje jedan kanal (8 kanala) i jedna emisija u programskom vodiču. Kanal emituje svoj video u krug, a emisija
  u EPG-u traje tačno koliko i video i počinje kad i video, pa vodič uvek pokazuje ono što se zaista gleda.
- Pravi 24 TS fajla u `media\` (8 kanala × LOW/MEDIUM/HIGH, oko **3,5 GB**) i slike `ch1.jpg … ch8.jpg` (640×360).
  Traje **15–30 minuta**, zavisno od procesora.
- Slike emisija REST server služi na `http://…:8080/images/chN.jpg`, a adresa stiže u polju `image` svake emisije u `/api/epg`.
  Aplikacija ih prikazuje u programskom vodiču, listi kanala, detaljima emisije i info traci, a upisuje ih i u TV vodič sistema.
- Sintetički test mediji (3 kanala, test slika + ton, bez slika emisija):
  `powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Synthetic` (ili `-Synthetic -Duration 60` za brzu probu)
- Na kraju se automatski pokreće provera. Mora da piše **`PROVERA MEDIJA: USPEŠNO`**, a izveštaj je u `media\manifest.txt`
  (SHA-256, PID-ovi, broj ključnih kadrova, usklađenost LOW/MEDIUM/HIGH, ffprobe izlaz). Taj izveštaj je dokaz za TR-013 i O06.
  Kontrolne sume se upisuju i u `media\SHA256SUMS.txt` (format `sha256sum`), za proveru preuzetog paketa medija.
- Ako FFmpeg nije u Path-u: `... generate-media.ps1 -Ffmpeg "C:\ffmpeg\bin\ffmpeg.exe"`.

---

## 4. Pokretanje servera

U **posebnom** PowerShell prozoru (ostaje otvoren dok radite):

```powershell
cd C:\m11\digital_TV
powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1
```

Instalacija od nule (build, instalacija APK-a i pokretanje servera jednom komandom) opisana je u `docs\UPUTSTVO_ZA_INSTALACIJU.md` i radi se skriptom `install.ps1` iz korena projekta.

Serveri se mogu pokrenuti i odvojeno, svaki u svom prozoru (D07):
`server\rest\start.ps1` (SRV-01) i `server\media\start.ps1` (SRV-02). Ako RTSP server ne radi na portu 8554, isti port prosledite i REST serveru (`-RtspPort 8564`), jer REST u lokatorima vraća taj port.

Treba da vidite spisak kanala i linije `RTSP server sluša na portu 8554` i `OTT MW REST server sluša na portu 8080`.

**Port 8554 i emulator:** emulator pokrenut iz Android Studija zauzima 8554 za svoj gRPC kanal ako je slobodan. Tada `start-servers.ps1` ispisuje upozorenje i RTSP server pokreće na prvom slobodnom portu od 8564 naviše (ili na portu zadatom sa `-RtspPort`). Aplikacija adrese tokova dobija od REST servera, pa radi bez izmena; u primerima ispod tada umesto 8554 koristite port iz upozorenja.
Ako Windows Defender Firewall pita za dozvolu za Javu, izaberite **Private networks → Allow**.
Log se istovremeno upisuje u `logs\servers_<datum>.log`.

### 4.1 Provera sa Windows-a (bez emulatora)

1. **REST** – u browseru otvorite:
   - <http://127.0.0.1:8080/api/services> → JSON sa 8 kanala i lokatorima `rtsp://10.0.2.2:8554/...`
   - <http://127.0.0.1:8080/api/epg?serviceId=ch1> → emisije kanala 1 od pre sat vremena do 24 h unapred
2. **RTSP/RTP** – pustite tok nezavisnim playerom:
   ```powershell
   ffplay -rtsp_transport tcp rtsp://127.0.0.1:8554/ch1/high
   ```
   ili u VLC-u: *Media → Open Network Stream* → `rtsp://127.0.0.1:8554/ch2/low`
   (u VLC-u prethodno: *Tools → Preferences → Show settings: All → Input/Codecs → Demuxers → RTP/RTSP → „Use RTP over RTSP (TCP)“*).
   U kadru se vide naziv kanala, kvalitet i vreme programa, i čuje se ton.
3. **Zajednički LIVE sat** – otvorite istovremeno `ch1/low` i `ch1/high` u dva ffplay prozora: vreme u kadru je isto (±1 s).
4. **PAT/PMT nezavisnim alatom** (za poređenje sa tehničkim panelom aplikacije):
   ```powershell
   ffprobe -rtsp_transport tcp -show_programs rtsp://127.0.0.1:8554/ch3/medium
   ```

---

## 5. Android TV emulator

### 5.1 Izbor Android TV emulatora

Ako već imate Android TV virtuelni uređaj (npr. **TV**, API 36), pokrenite ga iz Device Manager-a. Za novi uređaj pratite sledeće korake
1. Android Studio → **More Actions → Virtual Device Manager → Create Virtual Device** (ikonica „+“).
2. Kategorija **TV** → profil **Television (1080p)** → *Next*.
3. System image: kartica **x86 Images** → **API 34**, *Target* **Android TV** (ne „Google TV“, jer Google TV traži prijavu Google nalogom) → kliknite strelicu za preuzimanje → *Next*.
4. Naziv: `M11_ATV` → *Finish*.
5. Pokrenite ga (▶). Prvo podizanje traje 1–3 minuta. Ako se pojavi čarobnjak za podešavanje, prođite ga, a mrežu i nalog preskočite.

> Ako API 34 TV image ne postoji ili TIF na njemu ne radi, isti postupak ponovite sa API 33 ili 31 i zabeležite to (R01).

### 5.2 Tastatura kao daljinski
U prozoru emulatora: **⋮ (Extended controls) → Settings → General → „Send keyboard shortcuts to“ → Virtual device**.
Bez toga emulator sam „pojede“ deo tastera. Strelice, ENTER, brojevi i slova tada stižu do aplikacije (R10).

### 5.3 Provera emulatora i TIF-a (rizik R01)
Dok emulator radi, u PowerShell-u u folderu projekta:

```powershell
powershell -ExecutionPolicy Bypass -File tools\check-env.ps1
adb shell dumpsys tv_input > logs\R01_dumpsys_tv_input_pre_aplikacije.txt
adb shell pm list packages | findstr /i "tv"
```

- `check-env.ps1` upisuje verzije alata, API nivo, fingerprint image-a, TV feature-e i rezoluciju u `logs\env_<datum>.txt`.
  Očekuje se `feature:android.software.live_tv` i `feature:android.software.leanback`.
- `dumpsys tv_input` mora da se izvrši bez greške. To znači da TV Input Manager postoji. Pre instalacije naše aplikacije lista ulaza može biti prazna.

---

## 6. Provera mreže emulator → Windows (rizik R02)

Ovo dokazuje da emulator dopire do naših servera, i pre pokretanja aplikacije. Serveri moraju biti pokrenuti (korak 4).

```powershell
# REST iz emulatora
adb shell "printf 'GET /api/services HTTP/1.0\r\nHost: 10.0.2.2\r\n\r\n' | nc -w 5 10.0.2.2 8080"

# RTSP iz emulatora (očekuje se "RTSP/1.0 200 OK" i SDP sa "MP2T/90000")
adb shell "printf 'DESCRIBE rtsp://10.0.2.2:8554/ch1/low RTSP/1.0\r\nCSeq: 1\r\n\r\n' | nc -q 2 -w 5 10.0.2.2 8554"
```

Ako `nc` ostane da visi posle odgovora, prekinite ga sa **Ctrl+C**, jer je odgovor već stigao.
Izlaz sačuvajte (dodajte `> logs\R02_rest.txt`, odnosno `> logs\R02_rtsp.txt` na kraj komande).
U log prozoru servera pojaviće se `→ DESCRIBE rtsp://10.0.2.2:8554/ch1/low`.

RTP ide **preko iste RTSP TCP veze** (interleaved), pa je za njega dovoljno da TCP prolazi. Preusmeravanje UDP portova
(`adb emu redir add udp:...`) potrebno je samo ako se kasnije pređe na UDP transport.

---

## 7. Pokretanje Android aplikacije

Aplikacija je u modulu `app/` (paket `rs.m11.iptv`, AGP 9.4.1, Media3 ExoPlayer 1.11.1, compileSdk 36, minSdk 26, targetSdk 34).
**Serveri moraju da rade** (korak 4) pre pokretanja aplikacije.

### 7.1 Iz Android Studio-a (preporučeno)
1. `git pull` u `C:\m11\digital_TV`.
2. **File → Open** → izaberite folder `C:\m11\digital_TV` (koren projekta, **ne** `app`).
3. Sačekajte **Gradle Sync** (traka na dnu; prvi put preuzima AGP i Media3, 2–5 min).
   `settings.gradle` sam pronalazi SDK u `%LOCALAPPDATA%\Android\Sdk` i upisuje `local.properties`; tek tada se modul `app` uključuje.
   - Ako se `app` ne pojavi u Project prozoru: **File → Sync Project with Gradle Files** još jednom.
   - Ako Sync prijavi grešku o JDK-u: *Settings → Build, Execution, Deployment → Build Tools → Gradle → Gradle JDK* → **Embedded JDK (jbr-25)**.
4. Gore u traci izaberite konfiguraciju **app** i pokrenuti TV emulator (npr. **TV** ili **M11_ATV**).
5. **Run ▶** (Shift+F10). Aplikacija se prevodi, instalira i pokreće u emulatoru.
6. Logovi: donji panel **Logcat** → u filter upišite `tag:M11`.

### 7.2 Iz komandne linije (isti rezultat)
```powershell
.\gradlew.bat :app:installDebug
adb shell am start -n rs.m11.iptv/.ui.LiveTvActivity
adb logcat -s M11:*
```

### 7.3 Šta treba da se desi
1. Gore desno: „Učitavam kanale…“, zatim **„1  M11 Kviz“** i „Menjam kanal…“.
2. Za 1–3 s pojavljuje se video kanala 1 (Slagalica) sa tonom.
   Dole se na 5 s prikazuje info: kanal, slika i naziv tekuće emisije, sledeća emisija, kvalitet.
   (Sa sintetičkim medijima: plava traka „M11 Vesti | MEDIUM 1280x720“ i ton 440 Hz.)
3. Gore desno stoji `▶ LIVE   LIVE`, `Gledate: MEDIUM   Izabran: MEDIUM`, `Zvuk: 50`.
4. U logu redom: `APP: middleware spreman` → `TIF-02: kanali u TV Provider-u` → `TIF-01: onTune` → `SESSION: TUNING` → `RTSP: DESCRIBE … 200` →
   `PLAYER: prepare` → `PLAYER: prvi prikazani kadar` → `SESSION: ACTIVE` → `API: #… TUNE → SUCCESS`.

### 7.4 Tasteri Live TV ekrana

| Taster | Akcija |
|---|---|
| ↑ / ↓ | sledeći / prethodni kanal (1 → 2 → 3 → 1) |
| 0–9, ENTER | direktan izbor kanala; ENTER potvrđuje odmah, inače posle 2 s; nepostojeći broj → poruka |
| P (ili razmak) | pauza / nastavak |
| V | Go LIVE |
| L / OK | lista kanala; ↑/↓ bira kanal, OK potvrđuje |
| E / Guide | programski vodič; ↑/↓ bira emisiju, ←/→ menja kanal u vodiču, OK prikazuje detalje |
| Q | dijalog LOW / MEDIUM / HIGH u LIVE režimu; OK potvrđuje |
| N | prelazak na drugi TV ulaz (Java ↔ C++); isto radi dugme „Ulaz: Java / C++“ u listi kanala. Aktivan ulaz piše u gornjem desnom uglu („Ulaz: Java“ / „Ulaz: C++“) |
| + / − / M | jačina zvuka / mute |
| I | info o kanalu i emisiji |
| T | tehnički panel (sopstveni PAT/PMT parser, RTP statistika, bafer) |
| Z | dijagnostika: test ton 440 Hz, 1 s, direktno kroz Android audio izlaz (mimo playera) |
| Back / Esc | zatvara prikaz ili poništava unos broja |

Za demonstraciju je zgodna i provera u **ugaonim oznakama**: posle izbora HIGH u dijalogu `Q` oznaka „Izabran“ odmah pokazuje
`→ HIGH (u toku)`, a „Gledate“ se menja u HIGH tek kad reprodukcija pređe granicu. U kadru se tada traka menja u „HIGH 1920x1080“, a vreme teče bez skoka.

U vodiču oznaka **Sada** označava tekuću emisiju. Kada raspored nema opis emisije, videćete „Opis nije dostupan“. Pritisnite **Back/Esc** za povratak na kanal koji ste gledali. [Ručne provere na emulatoru](PROVERA_DEO5.md#provera-novih-prikaza)

### 7.5 Nativni (C++) ulaz

Aplikacija ima dva TV ulaza sa istim ekranom: Java i C++. Ikonica aplikacije otvara **Java** ulaz (Android TV
launcher prikazuje jednu ikonicu po aplikaciji); **N** ili dugme „Ulaz: Java / C++“ u listi kanala prelazi na drugi.
Aktivan ulaz uvek piše u gornjem desnom uglu. C++ ulaz se može otvoriti i direktno:

```powershell
adb shell am start -n rs.m11.iptv/.ui.LiveTvNativeActivity
```

U Logcat-u (`tag:M11`) poruke nativnog middleware-a imaju prefiks **`C++:`**. Testovi nativnog dela (serveri i
emulator moraju da rade):

```powershell
powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1
```

```powershell
.\gradlew.bat :native:connectedDebugAndroidTest
```

Prvi pokreće C++ testove na emulatoru (na kraju: `C++ TESTOVI: … prošlo, 0 palo`), drugi iste scenarije nad Java i
C++ ulazom (paritet, rezultat u `native\build\outputs\androidTest-results\`).

---

## 8. Simulacija grešaka (za testove i demonstraciju)

| Šta | Kako | Očekivano u aplikaciji |
|---|---|---|
| Prekid medijskog toka kanala 1 na 10 s | browser: <http://127.0.0.1:8555/admin/outage?channel=ch1&seconds=10> | posle 3 s poruka „Nema signala – pokušavam ponovo“, zatim automatski nastavak (FR-044/045) |
| Prekid svih kanala | `.../admin/outage?channel=all&seconds=10` | isto |
| REST nedostupan 30 s | <http://127.0.0.1:8080/admin/fail?seconds=30> | poruka o nedostupnosti, a gledanje se nastavlja (FR-043) |
| Aktivne RTSP sesije | <http://127.0.0.1:8555/admin/sessions> | spisak sesija; posle promene kanala stara sesija nestaje (FR-007.08, NFR-004) |

---

## 9. Rešavanje problema

| Simptom | Uzrok / rešenje |
|---|---|
| `Unsupported class file major version 69` (ili 70+) | Gradle je stariji od Jave. Uradite `git pull` (wrapper je sada Gradle 9.8.2) i ponovite. Ako i dalje ne radi, postavite `JAVA_HOME` na JBR iz Android Studija (1.2) i otvorite novi prozor. |
| `'gradlew.bat' is not recognized` | Niste u folderu projekta: `cd C:\m11\digital_TV`. |
| `JAVA_HOME is not set` / `java not found` | Ponovite 1.2 (JAVA_HOME na `...\Android Studio\jbr`) i otvorite novi prozor. |
| `Nema kataloga ... channels.properties` | Niste generisali medije (korak 3). |
| `Address already in use` / `BindException` | Serveri već rade u drugom prozoru, ili je port zauzet. `start-servers.ps1` pre pokretanja proverava portove 8080, 8554 i 8555 i javlja koji proces ih drži; za 8554 (emulator) sam bira drugi RTSP port. Ručna provera: `netstat -ano \| findstr 8554`. |
| ffplay radi, a emulator ne dobija odgovor | Koristite `10.0.2.2`, ne `127.0.0.1`. Proverite da li Firewall blokira Javu (*Windows Security → Firewall → Allow an app*). |
| `FFmpeg nije uspeo` | Pogledajte `media\logs\ffmpeg_*.log`. Za problem sa fontom: `-Font "C:/Windows/Fonts/arial.ttf"`. |
| Emulator je veoma spor ili se ne pokreće | Uključite Windows Hypervisor Platform (1.4); u AVD podešavanjima *Graphics: Hardware*. |
| Vodič je prazan na sva tri kanala posle ažuriranja | Zaustavite stare servere sa Ctrl+C i ponovo pokrenite `tools\start-servers.ps1`. Ažurirani REST server generiše raspored i kada datum emulatora prethodi datumu na računaru. Ponovo pokrenite aplikaciju da učita raspored. |
| Tasteri ne stižu do aplikacije | Korak 5.2; klikom na ekran emulatora vratite fokus na njega. |
| Gradle Sync ne vidi modul `app` | Otvorili ste podfolder umesto korena, ili `local.properties` nema `sdk.dir`. |

---

## 10. Šta da mi pošaljete posle koraka 1–6

Ove datoteke zatvaraju rizike R01 i R02 i usmeravaju Deo 5:

1. `logs\env_<datum>.txt` (iz `check-env.ps1`);
2. `logs\R01_dumpsys_tv_input_pre_aplikacije.txt`;
3. izlaz obe komande iz koraka 6 (`R02_rest.txt`, `R02_rtsp.txt`);
4. tačan naziv TV image-a koji ste preuzeli (API nivo, Android TV ili Google TV);
5. da li `ffplay` pokazuje sliku i zvuk za sva tri kvaliteta (korak 4.1).

Statusi provera se upisuju kao *uspešno / neuspešno / nije izvršeno / nije moguće proveriti*. Logove čuvajte u `tests/results/<ID provere>/`.
