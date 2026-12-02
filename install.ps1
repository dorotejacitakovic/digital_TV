[CmdletBinding()]
param()

$ErrorActionPreference = 'Stop'
Push-Location -LiteralPath $PSScriptRoot
try {
    if (-not (Test-Path -LiteralPath '.\gradlew.bat' -PathType Leaf) -or
        -not (Test-Path -LiteralPath '.\tools\start-servers.ps1' -PathType Leaf)) {
        throw 'Postavite install.ps1 u koren digital_TV projekta, pored gradlew.bat.'
    }

    if (-not (Test-Path -LiteralPath '.\media\channels.properties' -PathType Leaf) -or
        -not (Get-ChildItem -LiteralPath '.\media' -Filter '*.ts' -File | Select-Object -First 1)) {
        throw 'Raspakujte media.zip u koren projekta. Proverite da su channels.properties i .ts fajlovi direktno u media folderu.'
    }

    $sdkPaths = @($env:ANDROID_HOME, $env:ANDROID_SDK_ROOT)
    if ($env:LOCALAPPDATA) {
        $sdkPaths += Join-Path $env:LOCALAPPDATA 'Android\Sdk'
    }
    $adb = $sdkPaths | Where-Object { $_ } | ForEach-Object {
        Join-Path $_ 'platform-tools\adb.exe'
    } | Where-Object { Test-Path -LiteralPath $_ -PathType Leaf } | Select-Object -First 1

    if (-not $adb) {
        $adb = (Get-Command adb.exe -CommandType Application -ErrorAction SilentlyContinue |
            Select-Object -First 1).Source
    }
    if (-not $adb) {
        throw 'ADB nije pronadjen. Instalirajte Android SDK Platform-Tools i podesite ANDROID_HOME ako SDK nije na podrazumevanoj lokaciji.'
    }

    $boot = & $adb -e shell getprop sys.boot_completed
    if ($LASTEXITCODE -ne 0 -or ($boot -join '').Trim() -ne '1') {
        throw 'Pokrenite jedan Android TV emulator u Android Studiju i sacekajte da se podigne.'
    }

    Write-Host 'Izgradnja debug APK-a...'
    & .\gradlew.bat :app:assembleDebug '-Pm11RestUrl=http://10.0.2.2:8080'
    if ($LASTEXITCODE -ne 0) {
        throw 'Build nije uspeo. Proverite Java i Android SDK podesavanja iz uputstva.'
    }

    $apk = '.\app\build\outputs\apk\debug\app-debug.apk'
    if (-not (Test-Path -LiteralPath $apk -PathType Leaf)) {
        throw "APK nije pronadjen: $apk"
    }
    Write-Host 'Instalacija APK-a na emulator...'
    & $adb -e install -r $apk
    if ($LASTEXITCODE -ne 0) {
        throw 'ADB nije instalirao APK. Pogledajte gresku iznad.'
    }

    Write-Host 'Kada serveri krenu, otvorite M11 aplikaciju iz menija emulatora.'
    Write-Host 'Ostavite ovaj prozor otvoren. Ctrl+C zaustavlja servere.'
    & .\tools\start-servers.ps1 -PublicHost '10.0.2.2' -Role 'all'
    if ($LASTEXITCODE -ne 0) {
        throw 'Pokretanje servera nije uspelo. Pogledajte izlaz komande i folder logs.'
    }
} finally {
    Pop-Location
}
