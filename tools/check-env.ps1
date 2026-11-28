# M11 – provera i zapis verzija alata (odgovori, tačka 25). Rezultat: logs\env_<datum>.txt
$ErrorActionPreference = "Continue"
$root = Split-Path $PSScriptRoot -Parent
New-Item -ItemType Directory -Force -Path (Join-Path $root "logs") | Out-Null
$out = Join-Path $root ("logs\env_" + (Get-Date -Format "yyyyMMdd_HHmmss") + ".txt")
function Section($title, [scriptblock]$cmd) {
    "===== $title =====" | Tee-Object -FilePath $out -Append
    try { & $cmd 2>&1 | Out-String | Tee-Object -FilePath $out -Append } catch { "NIJE DOSTUPNO: $_" | Tee-Object -FilePath $out -Append }
}
Section "Windows" { [System.Environment]::OSVersion.VersionString }
Section "JAVA_HOME" { $env:JAVA_HOME }
Section "java -version" { java -version }
Section "ffmpeg -version" { (ffmpeg -version)[0] }
Section "ffprobe -version" { (ffprobe -version)[0] }
Section "git --version" { git --version }
Section "adb version" { adb version }
Section "adb devices" { adb devices -l }
Section "Emulator: API nivo" { adb shell getprop ro.build.version.sdk }
Section "Emulator: build" { adb shell getprop ro.build.fingerprint }
Section "Emulator: TV feature (android.software.live_tv / leanback)" { adb shell pm list features | Select-String -Pattern "live_tv|leanback|television" }
Section "Emulator: rezolucija" { adb shell wm size }
"`nZapisano u: $out"
