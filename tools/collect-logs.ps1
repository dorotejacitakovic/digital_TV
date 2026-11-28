# M11 – prikupljanje dokaza sa emulatora (logcat M11, dumpsys tv_input, kanali u TV Provider-u, verzije).
# Upotreba (dok aplikacija radi):
#   powershell -ExecutionPolicy Bypass -File tools\collect-logs.ps1 -Id R04
# Rezultat: tests\results\<Id>\<datum>\
param([string]$Id = "deo5")
$ErrorActionPreference = "Continue"
$root = Split-Path $PSScriptRoot -Parent
$dir = Join-Path $root ("tests\results\" + $Id + "\" + (Get-Date -Format "yyyyMMdd_HHmmss"))
New-Item -ItemType Directory -Force -Path $dir | Out-Null
adb logcat -d -v time -s M11:* > (Join-Path $dir "logcat_M11.txt")
adb logcat -d -v time *:E > (Join-Path $dir "logcat_greske.txt")
adb shell dumpsys tv_input > (Join-Path $dir "dumpsys_tv_input.txt")
adb shell content query --uri content://android.media.tv/channel > (Join-Path $dir "tv_provider_kanali.txt")
adb shell dumpsys package rs.m11.iptv | Select-String -Pattern "versionName|targetSdk|permission" > (Join-Path $dir "paket.txt")
adb shell getprop ro.build.fingerprint > (Join-Path $dir "image.txt")
adb exec-out screencap -p > (Join-Path $dir "ekran.png")
Write-Host "Sačuvano u $dir"
