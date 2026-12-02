# M11 - pokretanje servera: RTSP/RTP (SRV-02), port 8554 + admin 8555
# Odvojeno pokretanje uloge (D07); oba servera zajedno pokrece tools\start-servers.ps1 (i install.ps1).
#   powershell -ExecutionPolicy Bypass -File server\media\start.ps1
# Ako je 8554 zauzet (Android emulator ga koristi za gRPC), zadajte drugi port i isti port prosledite REST serveru:
#   powershell -ExecutionPolicy Bypass -File server\media\start.ps1 -RtspPort 8564
param([string]$PublicHost = "10.0.2.2", [int]$RtspPort = 0)
& (Join-Path $PSScriptRoot "..\..\tools\start-servers.ps1") -PublicHost $PublicHost -Role rtsp -RtspPort $RtspPort
