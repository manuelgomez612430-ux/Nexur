# Nexur / GoMezMart

App Android (Kotlin) de gestión comercial y marketplace: punto de venta, inventario, caja, gastos,
préstamos, hotel, chat entre usuarios y asistente de IA (Nexi). Paquete en Play Store: `com.naxor.app`
(no se puede cambiar).

## Estructura

| Carpeta | Contenido |
|---|---|
| `app/` | Módulo principal (Activities, `data/` con Room, `sync/`, `network/`, `util/`) |
| `feature_hotel`, `feature_loans`, `feature_products` | Módulos dinámicos (Play Feature Delivery) |
| `functions/` | Cloud Functions de Firebase (Node 22) |
| `firestore.moderation.rules`, `firestore-tests/` | Reglas de seguridad de Firestore y sus tests |
| `app/schemas/` | Esquemas exportados de Room (versionar siempre) |

## Compilar

Requisitos: JDK 17 y Android SDK (`local.properties` con `sdk.dir`, lo crea Android Studio).

```bash
./gradlew :app:assembleDebug          # APK de depuración
./gradlew :app:testDebugUnitTest      # tests unitarios (JVM)
./gradlew :app:connectedDebugAndroidTest  # tests instrumentados (migraciones de Room; requiere dispositivo)
```

### Firma de release

Las credenciales **no** van en el repositorio. Ponlas en `~/.gradle/gradle.properties`
(o en variables de entorno `ORG_GRADLE_PROJECT_<NOMBRE>`):

```properties
MYAPP_RELEASE_STORE_FILE=C:/ruta/absoluta/gomezmart.jks
MYAPP_RELEASE_STORE_PASSWORD=...
MYAPP_RELEASE_KEY_ALIAS=...
MYAPP_RELEASE_KEY_PASSWORD=...
```

Sin ellas, `bundleRelease` genera un bundle sin firmar. Con ellas, debug también se firma con la
llave de producción, para poder instalarlo encima de la app ya instalada sin perder sus datos.

## Base de datos local (Room)

- Al cambiar una entidad: sube la versión en `AppDatabase.java`, agrega la migración a
  `ALL_MIGRATIONS` y un test en `app/src/androidTest/.../DatabaseMigrationTest.kt`.
- Solo las versiones 1–47 se recrean (no tienen migración). Desde la 48 una migración faltante hace
  fallar `AppDatabaseMigrationChainTest`: nunca vuelvas a activar `fallbackToDestructiveMigration`.
- Antes de migrar, la app copia la base a `no_backup/db_backups/`.

## IA (Gemini)

La app no incluye ninguna API key. Usa Firebase AI Logic (protegido por App Check) y, como respaldo,
la Cloud Function `nexiAiProxy`, que tiene la clave en el servidor (`GEMINI_API_KEY` en las variables de
entorno de Functions).

## Cloud Functions y reglas

```bash
npm --prefix functions install
firebase deploy --only functions
firebase deploy --only firestore:rules

# Tests de reglas con el emulador
npm --prefix firestore-tests install
firebase emulators:exec --only firestore --project demo-nexur "npm --prefix firestore-tests test"
```

## CI

`.github/workflows/ci.yml` compila, ejecuta los tests JVM, los tests de reglas en el emulador y
verifica la sintaxis de las Cloud Functions en cada pull request y en cada push a `master`.
