# M11 – generisanje test medija (3 kanala × LOW/MEDIUM/HIGH) u folder media\
# Primeri:
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1                  # 600 s (za odbranu)
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Duration 60     # brza proba
#   powershell -ExecutionPolicy Bypass -File tools\generate-media.ps1 -Ffmpeg "C:\ffmpeg\bin\ffmpeg.exe"
param(
    [int]$Duration = 600,
    [string]$Ffmpeg = "ffmpeg",
    [string]$Font = ""
)
$ErrorActionPreference = "Stop"
Set-Location (Split-Path $PSScriptRoot -Parent)
$gradleArgs = @(":server:generateMedia", "-PmediaDuration=$Duration", "-Pffmpeg=$Ffmpeg")
if ($Font -ne "") { $gradleArgs += "-Pfont=$Font" }
& .\gradlew.bat @gradleArgs
if ($LASTEXITCODE -ne 0) { Write-Error "Generisanje medija nije uspelo (pogledajte media\logs\)"; exit 1 }
Write-Host "Gotovo. Izveštaj provere: media\manifest.txt"
