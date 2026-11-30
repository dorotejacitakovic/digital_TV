# FR-N02 – paritet Java i C++ ulaza (instrumentovani testovi)

| Stavka | Vrednost |
|---|---|
| Test | `native/src/androidTest/java/m11/nativecore/InputParityTest.java` (JUnit 4 `Parameterized`: „Java“, „C++“) |
| Pokretanje | `gradlew :native:connectedDebugAndroidTest` (emulator + simulacioni serveri) |
| Okruženje | Android TV emulator API 36 (x86_64), grana `native-input` |
| Datum | 30.11.2026. |
| Status | **uspešno** – 10/10, dva uzastopna pokretanja |

Isti scenariji i iste provere nad Java middleware-om (`IptvApi`) i nativnim (`NativeIptvApi`), sa istim simuliranim
plejerom koji čita bafer brzinom reprodukcije:

| Scenario | Šta se proverava | Java | C++ |
|---|---|---|---|
| `catalogAndEpg` | katalog po broju, program_number, lokatori; tekuća/sledeća emisija; EPG 24 h | ✅ | ✅ |
| `tuneAndRapidZappingEndsOnLastRequest` | tune → LIVE, slika, MEDIUM; tri brza zappinga: dva CANCELLED, poslednji SUCCESS na ch1 | ✅ | ✅ |
| `pauseResumeDelayedAndGoLive` | pauza, nastavak u ODLOŽENO sa zaostatkom ≥ 2,5 s, Go LIVE | ✅ | ✅ |
| `qualitySwitchAndStreamInfo` | HIGH potvrđen; PAT/PMT iz sopstvenog parsera (101, 0x1000, 0x0100, H.264, AAC), 0 CRC grešaka | ✅ | ✅ |
| `rejectionsAndNotices` | nepostojeći broj (INVALID_SERVICE + obaveštenje), nastavak van pauze, kvalitet van LIVE, jačina | ✅ | ✅ |
