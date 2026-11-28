# media/

Ovde se generišu test mediji (nisu u Git-u jer imaju ~2 GB za petlju od 600 s):

```
powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1
```

Posle generisanja ovde postoje:

| Fajl | Sadržaj |
|---|---|
| `ch{1,2,3}_{low,medium,high}.ts` | SPTS, H.264 + AAC, GOP 1 s, program_number 101/102/103, video PID 0x100, audio PID 0x101, PMT PID 0x1000 |
| `channels.properties` | katalog kanala koji čitaju oba servera (id, broj, naziv, program_number, fajlovi) |
| `manifest.txt` | izveštaj provere: SHA-256, PID-ovi, broj ključnih kadrova, usklađenost kvaliteta, ffprobe izlaz |
| `logs/` | FFmpeg logovi generisanja |

| Kvalitet | Rezolucija | Video bitrate |
|---|---|---|
| LOW | 640×360 | 0,8 Mb/s |
| MEDIUM | 1280×720 | 2,5 Mb/s |
| HIGH | 1920×1080 | 5 Mb/s |

U kadru: naziv kanala, kvalitet i rezolucija (gornja traka u boji kanala) i vreme programa (žuto, dole).
Ton: kanal 1 = 440 Hz, kanal 2 = 660 Hz, kanal 3 = 880 Hz (sa kratkim „bip“ svake sekunde).
