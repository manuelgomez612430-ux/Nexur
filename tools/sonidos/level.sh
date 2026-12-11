#!/bin/bash
# Iguala volumen percibido: notificaciones a -16 LUFS, sonidos de la app más bajos.
# Uso: level.sh WAV_DIR OGG_DIR
set -e
W=$1; O=$2
declare -A T=( [gm_notif_mensaje]=-16 [gm_notif_pedido]=-16 [gm_notif_venta]=-16 [gm_notif_comunicado]=-16 [gm_notif_aviso]=-16 [gm_notif_recordatorio]=-16 \
  [gm_app_celebracion]=-18 [gm_app_dinero]=-20 [gm_app_exito]=-20 [gm_app_estado]=-22 [gm_app_error]=-23 )
for f in $W/*.wav; do
  n=$(basename $f .wav)
  if [ -n "${T[$n]}" ]; then
    read I P < <(ffmpeg -hide_banner -i $f -af ebur128=peak=true -f null - 2>&1 | awk '/^ +I:/{i=$2} /Peak:/{p=$2} END{print i, p}')
    g=$(python3 -c "t=${T[$n]};i=$I;p=$P;g=t-i;g=min(g,-1.0-p);print(round(g,2))")
  else
    g=0
  fi
  ffmpeg -y -loglevel error -i $f -af "volume=${g}dB" -c:a libvorbis -q:a 5 -ar 44100 -ac 1 $O/$n.ogg
  echo "$n gain=${g}dB"
done
