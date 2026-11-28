# M11 – pokretanje servera: OTT MW REST (SRV-01), port 8080
# Poziva ga install.ps1 (uputstvo za instalaciju v0.1) ili ručno:
#   powershell -ExecutionPolicy Bypass -File server\rest\start.ps1
param([string]$PublicHost = "10.0.2.2")
& (Join-Path $PSScriptRoot "..\..\tools\start-servers.ps1") -PublicHost $PublicHost -Role rest
