# EPG i završetak TIF sesije

Provera od 29.11.2026. na Windows računaru, Android TV API 36, klijent preveden Android SDK alatima. Sat emulatora pokazivao je 23.11.2026. Testni server koristio je iste medije i kod kao demonstracioni server, sa RTSP portom 18554.

| Slučaj | Postupak i rezultat | Dokaz |
|---|---|---|
| TC-005.05 | Za interval od 23.11. 00:00 do 25.11. 00:00 UTC provereni su identitet, redosled i neprazan opis svih 230 događaja na tri kanala. | [REST i tekst sa ekrana](epg-proof.txt) |
| TC-020.03, .04, .06 | E otvara vodič, ←/→ menja servis, a ↓ pomera izbor na sledeću emisiju. Raspored je uređen po početku. | [Vodič](guide.png) |
| TC-021.01–04 | Na emisiji „Jutarnje vesti“ pritisnuto je OK. Dijalog prikazuje naslov, lokalni termin 18:00–18:30 i opis. Back vraća fokus na istu emisiju. | [Detalji](details.png) · [Povratak](back.png) |
| TC-047.07 | Ponovno kreiranje aktivnosti zatvara staru TIF sesiju. U istom procesu potvrđeni su oslobađanje sesije, TEARDOWN stare rute i prvi kadar nove sesije. | [Android i RTSP log](tif-live.txt) |

TC-020.05 zahteva namerno neuređen ulaz za vodič. Ovom probom proveren je redosled redovnog rasporeda.

Kompletna JUnit zbirka izvršena je kroz JUnit Platform Launcher uz JBR 25. Svih 47 testova je prošlo (12 server, 35 core). Gradle provera direktorijuma nije uspela u ovom okruženju. [Rezultat JUnit izvršavanja](junit.txt)
