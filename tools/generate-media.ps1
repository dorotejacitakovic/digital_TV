# M11 – generisanje medija u folder media\
#
# Kanali iz stvarnih videa (podrazumevano, ako postoji folder Desktop\videi): svaki video iz
# tools\emisije.properties postaje jedan kanal (LOW/MEDIUM/HIGH) i jedna emisija sa slikom u EPG-u.
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -VideoDir "D:\videi"
#
# Sintetički test mediji (3 kanala, test slika + ton):
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Synthetic                 # 600 s
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Synthetic -Duration 60    # brza proba
#
#   ... -Ffmpeg "C:\ffmpeg\bin\ffmpeg.exe"   (ffprobe se traži pored ffmpeg-a)
param(
    [string]$VideoDir = (Join-Path ([Environment]::GetFolderPath("Desktop")) "videi"),
    [string]$Shows = "",
    [switch]$Synthetic,
    [int]$Duration = 600,
    [string]$Ffmpeg = "ffmpeg",
    [string]$Font = ""
)
$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)
$gradleArgs = @(":server:generateMedia", "-PmediaDuration=$Duration", "-Pffmpeg=$Ffmpeg")
if ($Font -ne "") { $gradleArgs += "-Pfont=$Font" }
if (-not $Synthetic) {
    if (-not (Test-Path $VideoDir)) {
        Write-Error "Nema foldera sa videima: $VideoDir (navedite -VideoDir ili -Synthetic za test medije)"
        exit 1
    }
    $gradleArgs += "-PvideoDir=$((Resolve-Path $VideoDir).Path)"
    if ($Shows -ne "") { $gradleArgs += "-Pshows=$((Resolve-Path $Shows).Path)" }
    Write-Host "Kanali iz videa u: $VideoDir"
}
& .\gradlew.bat @gradleArgs
if ($LASTEXITCODE -ne 0) { Write-Error "Generisanje medija nije uspelo (pogledajte media\logs\)"; exit 1 }
Write-Host "Gotovo. Izveštaj provere: media\manifest.txt"
