#!/usr/bin/env bash
# Sur l'émulateur : ouvre le navigateur de Zoomplay sur des pages d'essai et sur de vrais sites,
# télécharge, puis vérifie que les fichiers sont bien rangés dans le téléphone.
set -u
mkdir -p captures
P=com.zoomplay.app
BASE=http://10.0.2.2:8000
api=$(adb shell getprop ro.build.version.sdk | tr -d '\r')
R=captures/resultats.txt
: > $R
ko=0
etat() { echo "      (processus $(adb shell pidof $P | tr -d '\r'), à l'écran : $(adb shell dumpsys activity activities | grep -m1 -E 'topResumedActivity|mResumedActivity' | grep -oE '[A-Za-z0-9._]+/[A-Za-z0-9._]+'), $(date +%T))" >> $R; }
ok() { echo "OK    $1" | tee -a $R; etat; }
non() { echo "ECHEC $1" | tee -a $R; ko=1; etat; shot "echec-$(wc -l < $R)" 0; }
note() { echo "NOTE  $1" | tee -a $R; }
shot() { sleep "${2:-2}"; adb exec-out screencap -p > "captures/$1.png"; }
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
# coordonnées du premier élément dont le texte ou la description commence par $1, ou dont l'identifiant est $1
where() {
  python3 - "$1" <<'PY'
import re,sys,html
want=sys.argv[1]
x=open('ui.xml',encoding='utf-8',errors='ignore').read()
for n in re.findall(r'<node [^>]*>',x):
    a={k:html.unescape(v) for k,v in re.findall(r'([\w-]+)="([^"]*)"',n)}
    if a.get('text','').startswith(want) or a.get('content-desc','').startswith(want) or a.get('resource-id','').endswith(':id/'+want):
        l,t,r,b=map(int,re.findall(r'\d+',a['bounds']));print((l+r)//2,(t+b)//2);break
PY
}
tap() { dump; xy=$(where "$1"); [ -n "$xy" ] && adb shell input tap $xy; }
# attend que l'élément apparaisse ($2 essais de 4 secondes)
wait_for() {
  for i in $(seq 1 "${2:-15}"); do dump; [ -n "$(where "$1")" ] && return 0; sleep 4; done
  return 1
}
files() { adb shell content query --uri content://media/external/$1/media --projection _display_name:_size 2>/dev/null; }
wait_file() { # collection, motif
  for i in $(seq 1 "${3:-30}"); do files $1 | grep -qE "$2" && return 0; sleep 4; done
  return 1
}
go() {
  tap bAddress || return 1
  sleep 1
  adb shell input keyevent KEYCODE_MOVE_END
  adb shell "input keyevent $(printf '67 %.0s' $(seq 1 160))"
  adb shell input text "$(printf %q "$1")"
  adb shell input keyevent 66
  sleep 3
}

adb shell settings put secure immersive_mode_confirmations confirmed
adb install -r -g Zoomplay-essai.apk || { non "installation"; exit 1; }
adb logcat -c || true
adb logcat -G 16M || true

adb shell am start -W -n $P/.MainActivity --ei page 2
sleep 5
if wait_for "Nouveautés" 5; then ok "fenêtre des nouveautés affichée"; shot 01-nouveautes 1; tap "Compris"; else non "fenêtre des nouveautés"; fi
shot 02-telecharger
tap "Naviguer et télécharger"
wait_for "bAddress" 8 && ok "navigateur ouvert" || non "ouverture du navigateur"
shot 03-accueil-navigateur

# 1. page d'essai : une vidéo et un son
go "$BASE/page1.html"
if wait_for "Télécharger (2 trouvé)" 8; then ok "vidéo et son détectés"; else non "détection vidéo et son"; fi
shot 04-page-detection
tap "Télécharger ("; sleep 2; shot 05-choix
tap "Vidéo MP4"
wait_for sGo 5; shot 06-qualite-fichier
tap sGo; sleep 3
[ "$api" -le 28 ] && tap "ALLOW"
wait_file video 'essai.*\.mp4' && ok "vidéo téléchargée dans Vidéos" || non "téléchargement de la vidéo"
tap "Télécharger ("; sleep 2; tap "Son MP3"; sleep 2; tap sGo
wait_file audio 'essai.*\.mp3' && ok "son téléchargé dans Musique" || non "téléchargement du son"
tap "Télécharger ("; sleep 2; tap "Vidéo MP4"; sleep 2; tap "Audio seul"; tap sGo
wait_file audio 'essai.*\.m4a' 90 && ok "audio seul extrait d'une vidéo" || non "audio seul"

# 2. flux HLS : passe par le moteur
go "$BASE/page2.html"
wait_for "Télécharger (1 trouvé)" 8 && ok "flux détecté, sans les médias de la page d'avant" || non "détection du flux"
tap "Télécharger ("
if wait_for "Choisissez la qualité" 45; then
  shot 07-flux-qualites; tap sGo
  wait_file video 'flux.*\.mp4' 60 && ok "flux HLS téléchargé" || non "téléchargement du flux"
else
  shot 07-flux-qualites; non "analyse du flux"; adb shell input keyevent 4
fi

# 3. liste des téléchargements, puis retour au navigateur
tap "Mes téléchargements"; sleep 3; shot 08-liste
dump; [ -n "$(where "dLink")" ] && ok "liste des téléchargements ouverte" || non "liste des téléchargements"
adb shell input keyevent 4; sleep 3
dump; [ -n "$(where "bAddress")" ] && ok "retour au navigateur" || non "retour au navigateur"
shot 09-retour

# 4. vrais sites : le résultat dépend du réseau de la machine d'essai, on le note sans faire échouer
n=10
for u in \
  "https://m.youtube.com/watch?v=jNQXAC9IVRw" \
  "https://www.dailymotion.com/video/x8m8jyn" \
  "https://www.tiktok.com/@leenabhushan/video/6748451240264420610" \
  "https://www.facebook.com/radiokicksfm/videos/3676516585958356/" ; do
  n=$((n+1)); name=$(echo "$u" | sed -E 's#https://(www\.|m\.)?([a-z]+)\..*#\2#')
  go "$u"; sleep 10
  shot "$n-site-$name" 1
  if tap "Télécharger ("; then
    sleep 3; dump
    [ -n "$(where "Vidéo de cette page")" ] && tap "Vidéo de cette page"
    for i in $(seq 1 30); do
      dump
      grep -qE 'Choisissez|Mettre à jour et réessayer' ui.xml && break
      sleep 5
    done
    shot "$n-qualites-$name" 1
    if grep -q 'Choisissez' ui.xml; then note "$name : détecté, qualités proposées"; else note "$name : détecté, analyse refusée ou trop longue"; fi
    adb shell input keyevent 4; sleep 2
  else
    note "$name : rien détecté"
  fi
done

tap "Autres actions"; sleep 1; tap "Accueil du navigateur"; sleep 2; shot 20-accueil
tap "Fermer le navigateur"; sleep 2; shot 21-ferme
tap "Vidéos"; sleep 3; shot 22-videos-apres

adb logcat -d -b crash > captures/plantages.txt
grep -q "$P" captures/plantages.txt && non "aucun plantage" || ok "aucun plantage"
adb logcat -d -s Zoomplay:V > captures/zoomplay-log.txt
adb logcat -d -v time | grep -E "zoomplay|ActivityManager|ActivityTaskManager|lowmemory|lmkd|AndroidRuntime|DEBUG   |chromium" | tail -1500 > captures/systeme.txt
files video > captures/fichiers-video.txt
files audio > captures/fichiers-audio.txt
exit $ko
