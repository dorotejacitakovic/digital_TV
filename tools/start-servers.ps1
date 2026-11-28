# M11 – pokretanje OTT MW REST (8080) i RTSP/RTP (8554) servera; log ide u logs\servers_<datum>.log
# Primeri:
#   powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1
#   powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1 -PublicHost 192.168.1.10   # fizički uređaj u mreži
param(
    [string]$PublicHost = "10.0.2.2",
    [string]$Role = "all"
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
if (-not (Test-Path "media\channels.properties")) {
    Write-Error "Nema medija. Prvo pokrenite: tools\generate-media.ps1"; exit 1
}
& .\gradlew.bat -q :server:installDist
if ($LASTEXITCODE -ne 0) { exit 1 }
New-Item -ItemType Directory -Force -Path "logs" | Out-Null
$log = "logs\servers_" + $Role + "_" + (Get-Date -Format "yyyyMMdd_HHmmss") + ".log"
Write-Host "Log: $log   (zaustavljanje: Ctrl+C)"
$ErrorActionPreference = "Continue"  # Java logovi ne smeju prekinuti skriptu
& "server\build\install\m11-server\bin\m11-server.bat" --media "$root\media" --public-host $PublicHost --role $Role 2>&1 | Tee-Object -FilePath $log
