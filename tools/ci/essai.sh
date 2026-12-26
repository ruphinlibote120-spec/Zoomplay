#!/usr/bin/env bash
# Installe l'APK sur l'émulateur, parcourt les écrans et essaie le téléchargement.
set -x
mkdir -p captures
P=com.zoomplay.app
shot() { sleep "${2:-3}"; adb exec-out screencap -p > "captures/$1.png"; }
# lit l'écran ; recommence tant qu'une animation empêche la lecture
dump() {
  rm -f ui.xml
  for k in 1 2 3 4 5; do
    adb shell rm -f /sdcard/ui.xml
    adb shell uiautomator dump /sdcard/ui.xml >/dev/null 2>&1
    adb exec-out cat /sdcard/ui.xml > ui.xml 2>/dev/null
    grep -q '<node' ui.xml && return 0
    sleep 2
  done
  return 1
}
# touche l'élément dont le texte ou la description vaut $1
tap() {
  dump
  xy=$(python3 - "$1" <<'PY'
import re,sys
x=open('ui.xml',encoding='utf-8',errors='ignore').read()
for n in re.findall(r'<node [^>]*>',x):
    a=dict(re.findall(r'([\w-]+)="([^"]*)"',n))
    if sys.argv[1] in (a.get('text'),a.get('content-desc')):
        l,t,r,b=map(int,re.findall(r'\d+',a['bounds']));print((l+r)//2,(t+b)//2);break
PY
)
  if [ -n "$xy" ]; then adb shell input tap $xy; else echo "introuvable : $1" >> captures/introuvables.txt; fi
}
page() { adb shell am start -n $P/.MainActivity --ei page "$1" -f 0x24000000; }

adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r android/app/build/outputs/apk/release/app-x86_64-release.apk || exit 1
for p in READ_MEDIA_AUDIO READ_MEDIA_VIDEO POST_NOTIFICATIONS RECORD_AUDIO; do adb shell pm grant $P android.permission.$p; done
adb shell mkdir -p /sdcard/Music /sdcard/Movies /sdcard/DCIM/Camera
adb push essai/soleil.mp3 essai/route.mp3 /sdcard/Music/
adb push essai/voyage.mp4 /sdcard/Movies/
adb push essai/fete.mp4 /sdcard/DCIM/Camera/
adb shell content call --uri content://media --method scan_volume --arg external_primary
sleep 10
adb logcat -c

page 0; shot 01-musique 10
tap "Playlists"; shot 02-playlists
tap "Titres"; sleep 1; tap "Tout lire"; shot 03-lecture 4
tap "Soleil levant" || true; tap "Route du fleuve" || true; sleep 1
adb shell input tap 300 2050; shot 04-lecteur 5
adb shell settings put system accelerometer_rotation 0
adb shell settings put system user_rotation 1; shot 05-lecteur-paysage 4
adb shell settings put system user_rotation 0; sleep 2
adb shell input keyevent 4; sleep 2
adb shell input keyevent 127
page 1; shot 06-videos 6
tap "voyage"; shot 07-lecteur-video 5
adb shell input tap 540 1000; shot 08-video-controles 1
adb shell input keyevent 4; adb shell input keyevent 4; sleep 2
page 1; shot 09-videos-reprendre 4
page 2; shot 10-telecharger 3
page 3; shot 11-reglages 3
adb shell input swipe 500 1700 500 500 300; shot 12-reglages-bas 2

# Partager -> Télécharger : liens publics utilisés par les essais du moteur
share() { adb shell am start -n $P/.ShareActivity -a android.intent.action.SEND -t text/plain --es android.intent.extra.TEXT "$1"; }
wait_sheet() {
  for i in $(seq 1 30); do
    sleep 6
    dump
    grep -qE 'text="(Choisissez la qualité|Télécharger)"|Mettre à jour et réessayer' ui.xml && break
  done
}
n=20
for u in \
  "https://www.youtube.com/watch?v=jNQXAC9IVRw" \
  "https://www.tiktok.com/@leenabhushan/video/6748451240264420610" \
  "https://www.snapchat.com/spotlight/W7_EDlXWTBiXAEEniNoMPwAAYYWtidGhudGZpAX1TKn0JAX1TKnXJAAAAAA" \
  "https://www.facebook.com/radiokicksfm/videos/3676516585958356/" \
  "https://raw.githubusercontent.com/ruphinlibote120-spec/zoomplay/v2-interface/icons/icon-512.png" ; do
  n=$((n+1))
  name=$(echo "$u" | sed -E 's#https://(www\.)?([a-z]+)\..*#\2#')
  share "$u"; wait_sheet; shot "$n-partage-$name" 2
  grep -oE 'text="[^"]{3,}"' ui.xml | head -20 > "captures/$n-partage-$name.txt"
  if grep -q 'text="Télécharger"' ui.xml; then
    tap "Télécharger"; sleep 45; page 2; shot "$n-telechargement-$name" 3
  else
    adb shell input keyevent 4
  fi
done
page 2; shot 30-telechargements 30
dump; cat ui.xml | grep -oE 'text="[^"]{2,}"' > captures/30-telechargements.txt
page 1; shot 31-videos-apres 5
adb shell content query --uri content://media/external/video/media --projection _display_name:relative_path:_size > captures/fichiers-video.txt
adb logcat -d -b crash > captures/plantages.txt
adb logcat -d -s Zoomplay:V > captures/zoomplay-log.txt
adb shell content query --uri content://media/external/images/media --projection _display_name:relative_path:_size > captures/fichiers-photos.txt
adb logcat -d | grep -iE "zoomplay|yt-?dlp|YoutubeDL|AndroidRuntime" | grep -iE "error|exception|fatal" | head -150 > captures/erreurs.txt
exit 0
