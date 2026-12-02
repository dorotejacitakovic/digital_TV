# M11 – pokretanje OTT MW REST (8080) i RTSP/RTP (8554) servera; log ide u logs\servers_<datum>.log
# Primeri:
#   powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1
#   powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1 -PublicHost 192.168.1.10   # fizicki uredjaj u mrezi
#   powershell -ExecutionPolicy Bypass -File tools\start-servers.ps1 -RtspPort 8564               # drugi RTSP port
#
# Android emulator pokrenut iz Android Studija zauzima port 8554 za svoj gRPC kanal ako je slobodan. Ako je 8554
# zauzet, a port nije zadat eksplicitno, skripta bira prvi slobodan port od 8564 navise. Aplikacija adrese tokova
# dobija od REST servera, pa radi sa bilo kojim RTSP portom.
param(
    [string]$PublicHost = "10.0.2.2",
    [string]$Role = "all",
    [int]$RtspPort = 0
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent
Set-Location $root
if (-not (Test-Path "media\channels.properties")) {
    Write-Error "Nema medija. Prvo pokrenite: tools\generate-media.ps1"; exit 1
}

function Test-PortFree([int]$port) {
    return -not (Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue)
}

function Get-PortOwner([int]$port) {
    $c = Get-NetTCPConnection -State Listen -LocalPort $port -ErrorAction SilentlyContinue | Select-Object -First 1
    if (-not $c) { return "" }
    $p = Get-Process -Id $c.OwningProcess -ErrorAction SilentlyContinue
    if ($p) { return "$($p.ProcessName) (PID $($p.Id))" }
    return "PID $($c.OwningProcess)"
}

$usesRtsp = $Role -eq "all" -or $Role -eq "rtsp"
$usesRest = $Role -eq "all" -or $Role -eq "rest"
if ($usesRest -and -not (Test-PortFree 8080)) {
    Write-Error "Port 8080 (REST) je zauzet: $(Get-PortOwner 8080). Zaustavite taj proces (npr. ranije pokrenut server) i pokusajte ponovo."; exit 1
}
if ($usesRtsp -and -not (Test-PortFree 8555)) {
    Write-Error "Port 8555 (administracija RTSP servera) je zauzet: $(Get-PortOwner 8555). Zaustavite taj proces i pokusajte ponovo."; exit 1
}
if ($RtspPort -gt 0) {
    if ($usesRtsp -and -not (Test-PortFree $RtspPort)) {
        Write-Error "Zadati RTSP port $RtspPort je zauzet: $(Get-PortOwner $RtspPort)."; exit 1
    }
} else {
    $RtspPort = 8554
    if (-not (Test-PortFree 8554)) {
        $owner = Get-PortOwner 8554
        if ($usesRtsp) {
            $RtspPort = 8564
            while (-not (Test-PortFree $RtspPort) -or $RtspPort -eq 8555) { $RtspPort++ }
            Write-Warning "Port 8554 je zauzet ($owner; Android emulator ga koristi za gRPC). RTSP server koristi port $RtspPort; aplikacija adrese tokova dobija od REST servera."
        } else {
            Write-Warning "Port 8554 je zauzet ($owner). REST lokatori pokazuju na 8554; ako RTSP server radi na drugom portu, zadajte ga sa -RtspPort."
        }
    }
}

& .\gradlew.bat -q :server:installDist
if ($LASTEXITCODE -ne 0) { exit 1 }
New-Item -ItemType Directory -Force -Path "logs" | Out-Null
$log = "logs\servers_" + $Role + "_" + (Get-Date -Format "yyyyMMdd_HHmmss") + ".log"
Write-Host "Log: $log   (zaustavljanje: Ctrl+C)"
$ErrorActionPreference = "Continue"  # Java logovi ne smeju prekinuti skriptu
& "server\build\install\m11-server\bin\m11-server.bat" --media "$root\media" --public-host $PublicHost --role $Role --rtsp-port $RtspPort 2>&1 | Tee-Object -FilePath $log
