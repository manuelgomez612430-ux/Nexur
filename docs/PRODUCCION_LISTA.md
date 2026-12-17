# GoMezMart: lista para recibir muchos usuarios

Revisión del 16-12-2026. Lo que ya estaba bien, lo que cambié y lo que necesita tu OK.

## Lo que ya estaba bien (no hay que tocarlo)

- Pedidos: el servidor limita los pedidos pendientes por comprador (2 en cuentas nuevas, 5 en confiables).
- IA: se cobra con créditos en el servidor, con modelos baratos y `maxInstances` en las funciones de IA.
- Funciones: todas en Node 22, ninguna con `minInstances` (no pagan estando quietas).
- Mercado liviano e índice `marketplace_products` desplegados; directorio por cambios en la app.
- Reglas de Firestore en producción: las del repositorio (comprobado con una lectura anónima).

## Lo que cambié (commit en master, sin push)

1. **Comunicados globales** (`functions/announcementPush.js`): antes juntaban todos los tokens y se
   cortaban a los 60 s; con miles de usuarios no salía ninguno. Ahora envían página por página, con 9
   minutos de tiempo y sin repetir si Firestore entrega el evento dos veces. 4 tests nuevos (307 en total, todos pasan).
2. **Directorio de usuarios** (`UserDirectorySyncPolicy.kt`): la carga completa, que lee a todos los
   usuarios, pasa de cada 3 a cada 7 días, y deslizar para refrescar en Comunidad solo la repite una
   vez cada 15 minutos. Con 10 000 usuarios activos eso baja unas 33 millones de lecturas al día a
   unas 14 millones. Test nuevo en `UserDirectorySyncPolicyTest`.

## Estado al 16-12-2026, 11:50 (hora Lima)

Hecho con tu OK: función de comunicados desplegada, copias diarias de Firestore (7 días),
`delta_sync` encendida y políticas de Supabase Storage aplicadas (bucket privado creado).
Paso 1: ya existía un presupuesto mensual de S/ 25 con alertas al 50, 90 y 100 %. Paso 7: la limpieza ya borraba imágenes de más de 1 día (mejor que 7), se dejó así. Solo falta App Check (paso 6, todavía no).

## Pasos que necesitaban tu OK (en este orden)

### 1. Alertas de presupuesto (5 min, sin riesgo)
Google Cloud → Facturación → Presupuestos y alertas → Crear presupuesto para `naxor-9d571`, con
alertas al 50 %, 80 % y 100 % de lo que esperas gastar al mes. Es lo único que te avisa si algo se dispara.

### 2. Desplegar la función de comunicados (ya probada)
```powershell
firebase deploy --only functions:notifyUsersOnGlobalAnnouncement --project naxor-9d571
```

### 3. Copias de seguridad diarias de Firestore (hoy no hay ninguna)
Guarda 7 días de copias. Costo: solo el almacenamiento de las copias.
```powershell
gcloud firestore backups schedules create --database="(default)" --recurrence=daily --retention=7d --project=naxor-9d571
```
Opcional, para poder volver a cualquier minuto de los últimos 7 días:
```powershell
gcloud firestore databases update --database="(default)" --enable-pitr --project=naxor-9d571
```

### 4. Encender la sincronización por cambios (el mayor ahorro)
Hoy cada vez que alguien vuelve a la app después de 30 minutos se descarga de nuevo todo el historial
de su negocio. Con la bandera encendida solo baja lo que cambió (80 a 95 % menos lecturas). La versión
mínima ya es 90, así que todas las versiones en uso la tienen. En Firestore:
`app_config/global` → `feature_flags.delta_sync = true`. Para apagarla: `false`. Hazlo un día con
tiempo y mira Crashlytics y las lecturas diarias.

### 5. Políticas de Supabase Storage
Esperaban la versión mínima 86 y ya es 90. Falta confirmar que la conexión de Firebase como
"Third-party Auth" esté hecha en Supabase. Luego aplicar `supabase/migrations/20261212_storage_seguro.sql`
(la vuelta atrás está en `..._rollback.sql`).

### 6. App Check obligatorio: todavía NO
En los logs de las últimas 24 h, cerca de la mitad de las llamadas llegan sin token App Check
(`app: MISSING`). Si lo exiges hoy, esas personas no podrían usar la app. Antes de activarlo:
Firebase → App Check → Métricas debe mostrar casi todo "verificado". Puede ser que esas llamadas
vengan del emulador o de compilaciones de prueba; conviene registrar el token de depuración del
emulador para descartarlo. Después: `NEXUR_ENFORCE_APP_CHECK=true` en `functions/.env.naxor-9d571`,
desplegar funciones y activar "Aplicar" en la consola para Firestore.

### 7. Limpieza de imágenes de funciones (ahorro pequeño)
```powershell
firebase functions:artifacts:setpolicy --days 7 --project naxor-9d571
```

## Para más adelante (decisión de producto)
El directorio de usuarios sigue bajándose completo en cada instalación nueva y cada 7 días. Escala
bien hasta unas decenas de miles de usuarios. Para más, Comunidad debería buscar en el servidor
(por nombre, con límite) en vez de guardar a todos en el teléfono, y eso sí cambia cómo se ve.
