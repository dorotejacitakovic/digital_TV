# M11 – C++ testovi nativnog jezgra (m11core) na Android emulatoru.
# Prevodi native\src\test\cpp NDK-om (iste verzije NDK-a i CMake-a kao native\build.gradle), šalje izvršni fajl
# na uređaj (adb) i pokreće ga. Izlazni kod 0 = svi testovi prošli.
# Primeri:
#   powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1
#   powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1 -Filter psi_
#   powershell -ExecutionPolicy Bypass -File tools\run-native-tests.ps1 -ServerHost 10.0.2.2
param(
    [string]$Abi = "x86_64",
    [string]$Filter = "",
    [string]$ServerHost = "10.0.2.2"
)
$ErrorActionPreference = "Stop"
$root = Split-Path $PSScriptRoot -Parent

# Android SDK: local.properties (sdk.dir), ANDROID_HOME ili podrazumevana lokacija
$sdk = $null
$lp = Join-Path $root "local.properties"
if (Test-Path $lp) {
    $line = Get-Content $lp | Where-Object { $_ -match '^sdk\.dir=' } | Select-Object -First 1
    if ($line) { $sdk = ($line -replace '^sdk\.dir=', '') -replace '\\:', ':' -replace '\\\\', '\' }
}
if (-not $sdk) { $sdk = $env:ANDROID_HOME }
if (-not $sdk) { $sdk = Join-Path $env:LOCALAPPDATA "Android\Sdk" }

$gradle = Get-Content (Join-Path $root "native\build.gradle") -Raw
$ndkVersion = [regex]::Match($gradle, "ndkVersion\s*=\s*'([^']+)'").Groups[1].Value
$cmakeVersion = [regex]::Match($gradle, "version\s*=\s*'([0-9.]+)'").Groups[1].Value
$ndk = Join-Path $sdk "ndk\$ndkVersion"
$cmakeBin = Join-Path $sdk "cmake\$cmakeVersion\bin"
foreach ($p in @($ndk, (Join-Path $cmakeBin "cmake.exe"), (Join-Path $cmakeBin "ninja.exe"))) {
    if (-not (Test-Path $p)) { Write-Error "Nije pronađeno: $p (NDK $ndkVersion i CMake $cmakeVersion iz SDK Manager-a)"; exit 2 }
}
$adb = Join-Path $sdk "platform-tools\adb.exe"
if (-not (Test-Path $adb)) { $adb = "adb" }

$build = Join-Path $root "native\build\native-tests\$Abi"
& (Join-Path $cmakeBin "cmake.exe") -S (Join-Path $root "native\src\test\cpp") -B $build -G Ninja `
    "-DCMAKE_MAKE_PROGRAM=$(Join-Path $cmakeBin 'ninja.exe')" `
    "-DCMAKE_TOOLCHAIN_FILE=$(Join-Path $ndk 'build\cmake\android.toolchain.cmake')" `
    "-DANDROID_ABI=$Abi" "-DANDROID_PLATFORM=android-26" "-DCMAKE_BUILD_TYPE=Debug" | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Error "CMake konfiguracija nije uspela"; exit 2 }
& (Join-Path $cmakeBin "cmake.exe") --build $build
if ($LASTEXITCODE -ne 0) { Write-Error "Prevođenje C++ testova nije uspelo"; exit 2 }

# adb piše napredak na stderr; PowerShell 5.1 to ne sme da tretira kao grešku skripte.
$ErrorActionPreference = "Continue"
$remote = "/data/local/tmp/m11native_tests"
& $adb push (Join-Path $build "m11native_tests") $remote | Out-Null
if ($LASTEXITCODE -ne 0) { Write-Error "adb push nije uspeo (da li emulator radi?)"; exit 2 }
& $adb shell chmod 755 $remote
$cmd = "$remote --server $ServerHost"
if ($Filter) { $cmd += " $Filter" }
& $adb shell $cmd
exit $LASTEXITCODE
