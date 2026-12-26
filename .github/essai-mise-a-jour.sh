#!/usr/bin/env bash
# Sur l'émulateur : 1.21 (ancienne clé), puis la nouvelle par-dessus, puis un essai avec l'ancienne clé seule.
set -euo pipefail
P=com.zoomplay.app
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
ouvrir() {
  adb logcat -c || true   # échoue parfois sur Android 8
  adb shell am start -W -n $P/.MainActivity
  sleep 8
  if adb logcat -d | grep -A12 "FATAL EXCEPTION" | grep -q "$P"; then
    adb logcat -d | grep -A30 "FATAL EXCEPTION"; exit 1
  fi
  adb shell pidof $P
}
adb install -g ancienne.apk
ouvrir
adb shell am force-stop $P
adb install -r -g Zoomplay-essai.apk
ouvrir
echo "Mise à jour par-dessus réussie (Android API $api)."
adb shell am force-stop $P
if sortie=$(adb install -r ancienne-cle.apk 2>&1); then
  if [ "$api" -ge 28 ]; then echo "::error::L'ancienne clé peut encore mettre à jour (API $api)"; exit 1; fi
  echo "API $api : l'ancienne clé reste acceptée, comme prévu."
else
  echo "$sortie"
  if [ "$api" -lt 28 ] || ! echo "$sortie" | grep -q INSTALL_FAILED_UPDATE_INCOMPATIBLE; then
    echo "::error::Refus inattendu (API $api)"; exit 1
  fi
  echo "API $api : l'ancienne clé est refusée."
fi
