# Instala la app de pruebas en el emulador (o teléfono conectado) con TODOS los sistemas
# (Hotel, Préstamos, Productos) ya incluidos, sin borrar los datos ni la sesión iniciada.
#
# Uso (desde la carpeta Nexur):
#   .\tools\instalar-emulador.ps1            -> compila y instala
#   .\tools\instalar-emulador.ps1 -SinCompilar  -> solo instala lo último compilado
#
# Por qué: "gradlew installDebug" instala solo la app base y Android quita los sistemas
# (módulos) que estaban instalados. Aquí se instalan la base y los 3 módulos juntos con
# "adb install-multiple -r", que reemplaza la app conservando sus datos (cuenta iniciada).
# No cambia nada de la versión que se publica en Play Store: ahí los sistemas se siguen
# descargando desde Google Play como siempre.

param(
    [switch]$SinCompilar,
    [string]$Dispositivo
)

$ErrorActionPreference = 'Stop'
$root = Split-Path -Parent $PSScriptRoot
Set-Location $root

if (-not $env:JAVA_HOME) {
    $jbr = 'C:\Program Files\Android\Android Studio\jbr'
    if (Test-Path $jbr) { $env:JAVA_HOME = $jbr }
}

$adb = Join-Path $env:LOCALAPPDATA 'Android\Sdk\platform-tools\adb.exe'
if (-not (Test-Path $adb)) { $adb = 'adb' }

if (-not $SinCompilar) {
    Write-Host 'Compilando la app y los 3 sistemas...' -ForegroundColor Cyan
    & .\gradlew.bat assembleDebug -q
    if ($LASTEXITCODE -ne 0) { throw 'La compilación falló. Revisa los errores de arriba.' }
}

$base = Get-ChildItem 'app\build\outputs\apk\debug\*.apk' | Sort-Object LastWriteTime -Descending | Select-Object -First 1
$modules = @(
    'feature_hotel\build\outputs\apk\debug\feature_hotel-debug.apk',
    'feature_loans\build\outputs\apk\debug\feature_loans-debug.apk',
    'feature_products\build\outputs\apk\debug\feature_products-debug.apk'
)
if (-not $base) { throw 'No se encontró el APK base. Compila primero (sin -SinCompilar).' }
foreach ($m in $modules) { if (-not (Test-Path $m)) { throw "Falta $m. Compila primero (sin -SinCompilar)." } }

$targets = @()
if ($Dispositivo) {
    $targets = @($Dispositivo)
} else {
    $targets = (& $adb devices | Select-String -Pattern '^(\S+)\s+device$' | ForEach-Object { $_.Matches[0].Groups[1].Value })
}
if (-not $targets -or $targets.Count -eq 0) {
    throw 'No se encontró ningún emulador o dispositivo conectado. Abre el emulador y verifica con "adb devices".'
}

foreach ($dev in $targets) {
    Write-Host "Instalando $($base.Name) + Hotel + Préstamos + Productos en $dev..." -ForegroundColor Cyan
    & $adb -s $dev install-multiple -r $base.FullName @modules
    if ($LASTEXITCODE -ne 0) { throw "La instalación falló en $dev." }

    $ErrorActionPreference = 'Continue'
    try { & $adb -s $dev shell am start -n com.naxor.app/com.gomezmart.app.SplashActivity 2>&1 | Out-Null } catch { }
    $ErrorActionPreference = 'Stop'
}
Write-Host "Listo: app abierta en $($targets -join ', ') con todos los sistemas y tu sesión intacta." -ForegroundColor Green
