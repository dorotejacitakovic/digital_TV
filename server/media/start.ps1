# M11 – pokretanje servera: RTSP/RTP (SRV-02), port 8554 + admin 8555
# Poziva ga install.ps1 (uputstvo za instalaciju v0.1) ili ručno:
#   powershell -ExecutionPolicy Bypass -File server\media\start.ps1
param([string]$PublicHost = "10.0.2.2")
& (Join-Path $PSScriptRoot "..\..\tools\start-servers.ps1") -PublicHost $PublicHost -Role rtsp
