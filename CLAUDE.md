# Reglas de repositorio — GoMezMart (`Nexur`)

## 1. Rama única en Git (`master`)
- Trabajar **siempre directamente en la rama `master`**.
- **Prohibido** crear ramas nuevas (`claude/*`, `feature/*`, `fix/*`) ni `git worktree` adicionales sin autorización explícita del usuario.
- Antes de editar archivos, verificar que el repositorio esté en `master` (`git branch --show-current`).
- Si una plataforma remota obliga a trabajar en una rama temporal, al fusionarla en `master` se debe eliminar la rama temporal local y remota para conservar únicamente `master`.
- **No ejecutar `git push` ni despliegues (`firebase deploy`, SQL destructivo)** sin autorización explícita del usuario.

## 2. Reglas clave del proyecto
- **Marca visible al usuario**: usar siempre **GoMezMart** (nunca "Nexur" ni "Naxor").
- **Retrocompatibilidad**: hay usuarios activos en producción; cualquier cambio en Room requiere migración no destructiva registrada en `AppDatabase.ALL_MIGRATIONS` con esquema exportado en `app/schemas/`, y los campos de Firestore deben ser aditivos.
- **UI Edge-to-Edge**: respetar siempre `statusBars()` / `displayCutout()` arriba y `navigationBars()` + `ime()` abajo en barras fijas, drawers y bottom sheets.
- **Entorno Windows local**: configurar `$env:JAVA_HOME = 'C:\Program Files\Android\Android Studio\jbr'` antes de ejecutar `gradlew.bat` o pruebas de emulador.
