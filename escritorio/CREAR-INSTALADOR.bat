@echo off
chcp 65001 >nul
title GoMezMart Negocios - Crear instalador
cd /d "%~dp0"

echo.
echo  ==============================================
echo     GoMezMart Negocios - Creador de instalador
echo  ==============================================
echo.

REM 0) Pedir permisos de administrador (electron-builder los necesita en Windows)
net session >nul 2>&1
if errorlevel 1 (
  echo  Solicitando permisos de administrador...
  powershell -NoProfile -Command "Start-Process -FilePath '%~f0' -Verb RunAs"
  exit /b
)

REM 1) Verificar Node.js
where node >nul 2>nul
if errorlevel 1 (
  echo  [X] No se encontro Node.js.
  echo      Instala la version LTS desde https://nodejs.org y vuelve a ejecutar este archivo.
  start https://nodejs.org
  pause
  exit /b 1
)
for /f "delims=" %%v in ('node -v') do set NODEVER=%%v
echo  [OK] Node.js %NODEVER%

REM 2) La configuracion de Firebase ya viene incluida (src\lib\firebaseConfig.ts)
echo  [OK] Configuracion de Firebase incluida

REM 3) Instalar dependencias (solo la primera vez)
if not exist "node_modules" (
  echo.
  echo  Instalando componentes. La primera vez tarda unos minutos...
  call npm install
  if errorlevel 1 (
    echo  [X] Fallo la instalacion. Revisa tu conexion a internet.
    pause
    exit /b 1
  )
)

REM 4) Construir el instalador
echo.
echo  Creando el instalador .exe ...
call npm run dist
if errorlevel 1 (
  echo.
  echo  [X] No se pudo crear el instalador. Copia el error de arriba y envialo.
  pause
  exit /b 1
)

echo.
echo  ==============================================
echo   LISTO. El instalador esta en la carpeta "release".
echo  ==============================================
start "" "%~dp0release"
pause
