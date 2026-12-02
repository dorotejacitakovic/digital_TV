# M11 - pokretanje servera: OTT MW REST (SRV-01), port 8080
# Odvojeno pokretanje uloge (D07); oba servera zajedno pokrece tools\start-servers.ps1 (i install.ps1).
#   powershell -ExecutionPolicy Bypass -File server\rest\start.ps1
# Ako RTSP server radi na drugom portu (npr. 8564 jer emulator drzi 8554), zadajte isti port i ovde:
#   powershell -ExecutionPolicy Bypass -File server\rest\start.ps1 -RtspPort 8564
param([string]$PublicHost = "10.0.2.2", [int]$RtspPort = 8554)
& (Join-Path $PSScriptRoot "..\..\tools\start-servers.ps1") -PublicHost $PublicHost -Role rest -RtspPort $RtspPort
