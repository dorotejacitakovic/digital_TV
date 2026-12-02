# M11 Uputstvo za instalaciju i pokretanje

Za demo su potrebni Windows računar, Android TV emulator i pripremljeni paket `media.zip`. Na istom računaru rade REST i RTSP/RTP serveri, a emulator im pristupa preko adrese `10.0.2.2`.

## 1. Priprema računara

- Instalirajte Git i Android Studio. U **SDK Manageru** instalirajte Android SDK Platform **36**, **Platform-Tools**, **Android Emulator**, NDK **30.0.16248370** i CMake **4.1.2**. Za izbor verzije NDK-a i CMake-a uključite **Show Package Details**.
- U **Device Manageru** napravite Android TV uređaj sa slikom **API 36, x86_64**. Pokrenite jedan emulator i sačekajte početni ekran.
- Projekat koristi Gradle Wrapper **9.8.2** i Gradle daemon **JDK 25**. Za pokretanje iz PowerShella podesite `JAVA_HOME` na direktorijum JDK-a 25, na primer na `jbr` iz Android Studija ako je taj JBR verzije 25. Ako je SDK instaliran na nestandardnoj lokaciji, podesite `ANDROID_HOME` na njegov direktorijum. Za prvo pokretanje Gradle-u je potreban internet.

## 2. Preuzimanje projekta i medija

U PowerShellu pokrenite:

```powershell
git clone https://github.com/dorotejacitakovic/digital_TV.git
cd digital_TV
```

Kloniranje koristi podrazumevanu granu repozitorijuma. Ako je repozitorijum privatan, prijavite se nalogom koji mu ima pristup. Skripta `install.ps1` je u korenu projekta, pored `gradlew.bat`.

Uz link do Git repozitorijuma tim dostavlja poseban link za preuzimanje paketa `media.zip` : https://drive.google.com/drive/u/1/folders/1_E1QmOy3O9EUeSGgfiPaluEz4Hg08I2z. Paket se preuzima odvojeno jer njegovi video-fajlovi premašuju GitHub ograničenje od 100 MiB po fajlu u običnom commitu. 
Raspakujte dostavljeni `media.zip` u koren projekta. Proverite da je katalog na putanji `digital_TV\media\channels.properties` i da su pored njega `.ts` fajlovi i slike. Puni demo paket sadrži osam kanala i 24 `.ts` fajla, ukupno oko 3,6 GB videa. Sa pripremljenim paketom možete odmah nastaviti na instalaciju, bez generisanja medija.

## 3. Instalacija i pokretanje

Iz korena projekta, dok je emulator uključen, pokrenite:

```powershell
powershell -ExecutionPolicy Bypass -File .\install.ps1
```

Skripta izgradi debug APK, instalira ga na emulator i pokrene oba servera. Ostavite PowerShell prozor otvoren. Kada serveri krenu, otvorite **M11** iz menija aplikacija na emulatoru.

Emulator pokrenut iz Android Studija zauzima port **8554** za svoj gRPC kanal. Tada skripta za RTSP server sama bira prvi slobodan port od **8564** naviše i ispisuje upozorenje sa izabranim portom. Aplikacija adrese tokova dobija od REST servera, pa radi bez dodatnog podešavanja. Ako su zauzeti portovi **8080** (REST) ili **8555** (administracija), skripta prijavljuje koji proces ih drži; zaustavite ga, na primer ranije pokrenut server, i pokrenite skriptu ponovo.

## 4. Provera i naredna pokretanja

- Na računaru otvorite [REST katalog](http://127.0.0.1:8080/api/services). Puni demo paket treba da vrati osam kanala sa adresama `rtsp://10.0.2.2:8554/…` (ili sa portom koji je skripta izabrala ako je 8554 bio zauzet).
- U emulatoru proverite sliku i zvuk, promenite kanal i otvorite programski vodič tasterom **E**. Taster **N** menja Java i C++ ulaz.
- Ako katalog ne odgovara, pogledajte izlaz u PowerShellu i log u folderu `logs`. Ako skripta prijavi da nema medija, proverite da ZIP nije napravio ugnježdeni folder `media\media`.
- Zaustavite servere sa **Ctrl+C**. Ako je APK već instaliran i želite samo da ponovo pokrenete servere, iz korena projekta pokrenite:

```powershell
powershell -ExecutionPolicy Bypass -File .\tools\start-servers.ps1
```

RTSP port se može zadati i ručno, na primer `-RtspPort 8564`.
