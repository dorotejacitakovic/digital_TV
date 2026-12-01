# media/

Ovde se generišu mediji (nisu u Git-u jer su veliki):

```
powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1              # 8 kanala iz videa u Desktop\videi (~3,5 GB)
powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Synthetic   # 3 sintetička kanala (~2 GB za 600 s)
```

Kanali iz videa su opisani u `tools/emisije.properties` (naziv kanala, video, slika, naslov i opis emisije).
Svaki video je jedan kanal koji se emituje u krug; petlja kanala traje koliko i video (ceo broj sekundi).

Posle generisanja ovde postoje:

| Fajl | Sadržaj |
|---|---|
| `chN_{low,medium,high}.ts` | SPTS, H.264 + AAC, 25 fps, GOP 1 s, program_number 100+N, video PID 0x100, audio PID 0x101, PMT PID 0x1000 |
| `chN.jpg` | slika emisije kanala N (640×360) – REST je služi na `/images/chN.jpg` za EPG |
| `channels.properties` | katalog kanala koji čitaju oba servera (id, broj, naziv, program_number, fajlovi; za kanale iz videa i trajanje petlje, naslov, opis i slika emisije) |
| `manifest.txt` | izveštaj provere: SHA-256, PID-ovi, broj ključnih kadrova, usklađenost kvaliteta, ffprobe izlaz |
| `logs/` | FFmpeg logovi generisanja |

| Kvalitet | Rezolucija | Video bitrate |
|---|---|---|
| LOW | 640×360 | 0,8 Mb/s |
| MEDIUM | 1280×720 | 2,5 Mb/s |
| HIGH | 1920×1080 | 5 Mb/s |

Video iz drugačijeg formata se skalira uz očuvan odnos stranica (crne trake po potrebi), a ton se prebacuje na 48 kHz.

Sintetički mediji – u kadru: naziv kanala, kvalitet i rezolucija (gornja traka u boji kanala) i vreme programa (žuto, dole).
Ton: kanal 1 = 440 Hz, kanal 2 = 660 Hz, kanal 3 = 880 Hz (sa kratkim „bip“ svake sekunde).
