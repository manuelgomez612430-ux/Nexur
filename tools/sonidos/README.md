# Sonidos de GoMezMart

Los 13 sonidos de `app/src/main/res/raw/gm_*.ogg` se generan con estos scripts. Son síntesis propia
(sin muestras ni bibliotecas de sonidos de terceros), así que no hay licencias que cumplir.

Todos usan el mismo timbre ("campana morada": FM suave + parcial tipo marimba + brillo de vidrio)
y notas de la misma armonía (Re mayor abierta), por eso suenan como una familia.
La firma sonora (Re, La, Fa# y un destello en La) está en `gm_notif_comunicado` y `gm_app_celebracion`.

## Regenerar

Requiere Python 3 con numpy y ffmpeg con libvorbis.

```
python3 tools/sonidos/gen.py /tmp/gm-wav
bash tools/sonidos/level.sh /tmp/gm-wav app/src/main/res/raw
```

`level.sh` iguala el volumen percibido: avisos a -16 LUFS, sonidos de la app más bajos (-18 a -23 LUFS).

## Importante al cambiar un sonido de notificación

Android no deja cambiar el sonido de un canal que ya existe. Si cambias un `gm_notif_*`, crea
ids de canal nuevos en `NotificationSounds.kt` (por ejemplo `_s2`), pon los ids anteriores en
`legacyIds` y actualiza los `channelId` de `functions/index.js`.
