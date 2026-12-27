# Sur l'émulateur : le bouton de mise à jour (1.1 -> 1.2), puis un tour des nouveautés.
import re, subprocess, sys, time, os

P = "com.zoomplay.app"
os.makedirs("captures", exist_ok=True)
report = open("captures/bilan.txt", "a", encoding="utf-8")
failed = []


def adb(*a, check=False):
    r = subprocess.run(["adb", *a], capture_output=True, text=True, errors="replace")
    if check and r.returncode:
        raise SystemExit(f"adb {a} : {r.stdout} {r.stderr}")
    return r.stdout


def sh(cmd):
    return adb("shell", cmd)


def note(ok, what):
    line = ("OK     " if ok else "ÉCHEC  ") + what
    print(line, flush=True)
    report.write(line + "\n")
    report.flush()
    if not ok:
        failed.append(what)


def shot(name, wait=1.5):
    time.sleep(wait)
    with open(f"captures/{name}.png", "wb") as f:
        f.write(subprocess.run(["adb", "exec-out", "screencap", "-p"], capture_output=True).stdout)


def nodes():
    for _ in range(5):
        sh("rm -f /sdcard/ui.xml")
        sh("uiautomator dump /sdcard/ui.xml")
        x = adb("exec-out", "cat", "/sdcard/ui.xml")
        if "<node" in x:
            return [dict(re.findall(r'([\w-]+)="([^"]*)"', n)) for n in re.findall(r"<node [^>]*>", x)]
        time.sleep(1.5)
    return []


def find(pattern, key=None):
    rx = re.compile(pattern, re.I)
    for n in nodes():
        for k in ([key] if key else ["text", "content-desc"]):
            if rx.search(n.get(k, "")):
                l, t, r, b = map(int, re.findall(r"\d+", n["bounds"]))
                return ((l + r) // 2, (t + b) // 2), n
    return None


def wait_for(pattern, secs=40, key=None):
    end = time.time() + secs
    while time.time() < end:
        f = find(pattern, key)
        if f:
            return f
        time.sleep(1.5)
    return None


def tap(pattern, secs=20, key=None):
    f = wait_for(pattern, secs, key)
    if not f:
        note(False, f"introuvable à l'écran : {pattern}")
        shot("introuvable-" + re.sub(r"\W+", "-", pattern)[:30], 0)
        return False
    sh(f"input tap {f[0][0]} {f[0][1]}")
    time.sleep(1.5)
    return True


def rid(name):
    return re.escape(P + ":id/" + name) + "$"


def version():
    m = re.search(r"versionCode=(\d+)", sh(f"dumpsys package {P}"))
    return int(m.group(1)) if m else -1


def alive(what):
    log = adb("logcat", "-d", "-b", "crash")
    note(P not in log, f"pas de plantage ({what})")
    if P in log:
        open("captures/plantage.txt", "w").write(log)
        adb("logcat", "-b", "crash", "-c")


def open_app(page=0):
    sh(f"am start -W -n {P}/.MainActivity --ei page {page} -f 0x24000000")
    time.sleep(3)


api = int(sh("getprop ro.build.version.sdk").strip())
report.write(f"Android API {api}\n")
sh("settings put secure immersive_mode_confirmations confirmed")
sh("settings put global hide_error_dialogs 1")
time.sleep(20)
anr = find("^(wait|attendre)$", "text")
if anr:
    sh(f"input tap {anr[0][0]} {anr[0][1]}")
adb("install", "-g", "ancienne.apk", check=True)
sh("mkdir -p /sdcard/Music /sdcard/Movies /sdcard/Download")
for f in ["a-soleil.mp3", "b-route.mp3", "c-fleuve.mp3"]:
    adb("push", f"essai/{f}", f"/sdcard/Music/{f}")
adb("push", "essai/voyage.mp4", "/sdcard/Movies/voyage.mp4")
adb("push", "essai/sous-titres.srt", "/sdcard/Download/sous-titres.srt")
if api >= 29:
    sh("content call --uri content://media --method scan_volume --arg external_primary")
else:
    for f in ["Music/a-soleil.mp3", "Music/b-route.mp3", "Music/c-fleuve.mp3", "Movies/voyage.mp4", "Download/sous-titres.srt"]:
        sh(f"am broadcast -a android.intent.action.MEDIA_SCANNER_SCAN_FILE -d file:///sdcard/{f}")
time.sleep(10)
adb("logcat", "-b", "crash", "-c")

# ---- le bouton de mise à jour ----
note(version() == 1, "version de départ 1.1 installée")
open_app()
note(wait_for(r"Nouvelle version 1\.2", 40) is not None, "le bouton apparaît quand une version plus récente existe")
shot("01-bouton")
tap(rid("updateButton"), key="resource-id")
note(wait_for("Autoriser la mise à jour", 10) is not None, "explication de l'autorisation affichée")
shot("02-autorisation")
tap("^Continuer$")
shot("03-reglage-android", 3)
f = wait_for(r"allow from this source|autoriser", 10)
if f:
    sh(f"input tap {f[0][0]} {f[0][1]}")
    time.sleep(2)
else:
    sh(f"appops set {P} REQUEST_INSTALL_PACKAGES allow")
shot("04-autorise", 2)
sh("input keyevent 4")
time.sleep(5)
b = wait_for(r"^(update|install|mettre à jour|installer)$", 15)
if b and b[1].get("package") == P:
    b = None
if not b:
    open_app()
    if find(rid("updateButton"), "resource-id"):
        tap(rid("updateButton"), key="resource-id")
    end = time.time() + 40
    while time.time() < end:
        x = find(r"^(update|install|mettre à jour|installer)$")
        if x and x[1].get("package") != P:
            b = x
            break
        time.sleep(2)
note(b is not None, "l'écran d'installation d'Android s'ouvre après le téléchargement")
shot("05-installation")
if b:
    sh(f"input tap {b[0][0]} {b[0][1]}")
for _ in range(30):
    if version() == 2:
        break
    time.sleep(2)
note(version() == 2, "la version 1.2 s'est installée par-dessus, sans désinstaller")
shot("06-apres", 3)
alive("mise à jour")
open_app()
time.sleep(6)
note(find(rid("updateBar"), "resource-id") is None, "plus de bouton une fois à jour")
open_app(3)
shot("07-reglages")

# ---- audio ----
for p in ["READ_MEDIA_AUDIO", "READ_MEDIA_VIDEO", "POST_NOTIFICATIONS", "RECORD_AUDIO", "READ_EXTERNAL_STORAGE"]:
    sh(f"pm grant {P} android.permission.{p}")
sh(f"am force-stop {P}")
open_app()
tap("Tout lire")
time.sleep(3)


def pause():
    sh("input keyevent 127")
    time.sleep(1.5)


def play():
    sh("input keyevent 126")
    time.sleep(1)


def session():
    return sh("dumpsys media_session")


def playing():
    st = session()
    return "state=PLAYING" in st or "PlaybackState {state=3," in st


def paused():
    st = session()
    return "state=PAUSED" in st or "PlaybackState {state=2," in st


def song():
    found = [x for x in re.findall(r"metadata:.*?description=([^,\n]+)", session()) if x != "null"]
    return found[0] if found else None


pause()
tap(rid("mini"), key="resource-id")
time.sleep(2)
if find("Faire danser", "text"):
    tap("Plus tard")
shot("08-lecteur")
tap(rid("btnMore"), key="resource-id")
shot("09-menu-plus")
tap("^Paroles$")
note(wait_for("Ligne deux", 10) is not None, "paroles du fichier MP3 affichées")
shot("10-paroles", 3)
tap("^Fermer$")
tap(rid("btnQueue"), key="resource-id")
shot("11-file")


def titles():
    return [n["text"].split("&#10;")[0].replace("▶ ", "") for n in nodes()
            if "&#10;" in n.get("text", "") and n.get("package") == P]


def mid(n):
    l, t, r, bt = map(int, re.findall(r"\d+", n["bounds"]))
    return (l + r) // 2, (t + bt) // 2


before = titles()
handles = [n for n in nodes() if n.get("content-desc") == "Déplacer"]
if len(handles) >= 3:
    (x1, y1), (x2, y2) = mid(handles[2]), mid(handles[1])
    sh(f"input draganddrop {x1} {y1} {x2} {y2 - 20} 1500" if api >= 29 else f"input swipe {x1} {y1} {x2} {y2 - 20} 1500")
    time.sleep(2)
after = titles()
note(len(after) == 3 and after != before, f"file : un titre déplacé ({before} -> {after})")
shot("12-file-deplacee")
rm = [n for n in nodes() if n.get("content-desc") == "Retirer de la file"]
if rm:
    x, y = mid(rm[-1])
    sh(f"input tap {x} {y}")
    time.sleep(2)
left = titles()
note(len(left) == 2, f"file : un titre retiré ({left})")
shot("13-file-retiree")
tap("^Fermer$")
tap(rid("btnMore"), key="resource-id")
tap("Minuteur")
shot("14-minuteur")
tap("Autre durée")
sh("input text 150")
tap("^Lancer$")
tap(rid("btnMore"), key="resource-id")
note(wait_for(r"Minuteur de sommeil \(1[45]\d:\d\d\)", 8) is not None, "minuteur de 150 minutes accepté")
shot("15-minuteur-150")
sh("input keyevent 4")
time.sleep(1)

# fin du titre : la lecture s'arrête au bout de la chanson (25 s)
tap(rid("btnMore"), key="resource-id")
tap("Minuteur")
tap("À la fin du titre")
first = song()
play()
time.sleep(32)
note(paused(), f"à la fin du titre : lecture mise en pause ({first})")
open("captures/session-fin-du-titre.txt", "w").write(session()[-6000:])

# fondu enchaîné : deux lecteurs sonnent en même temps à la jonction
tap(rid("btnMore"), key="resource-id")
tap("Fondu entre")
tap("^6 secondes$")
uid = re.search(r"(?:userId|appId|uid)=(\d+)", sh(f"dumpsys package {P}")).group(1)
tap("^Répéter$", key="content-desc")  # toute la file : il y a toujours une chanson suivante
play()
sh("input keyevent 87")
time.sleep(2)
first = song()
overlap, seen = 0, ""
end = time.time() + 30
while time.time() < end:
    a = sh("dumpsys audio")
    now = [l for l in a.splitlines() if f"u/pid:{uid}/" in l and "state:started" in l]
    if len(now) > overlap:
        overlap, seen = len(now), "\n".join(now)
    time.sleep(0.7)
second = song()
open("captures/audio.txt", "w").write(seen)
open("captures/fondu-log.txt", "w").write(adb("logcat", "-d", "-s", "Zoomplay:V"))
note(first is not None and second != first, f"fondu : passage à la chanson suivante ({first} -> {second})")
note(overlap >= 2, f"fondu : les deux chansons se superposent ({overlap} lecteurs actifs)")
note(playing() or paused(), "la lecture continue après le fondu")
alive("audio")
pause()

# ---- vidéo ----
button = [(1170, 540)]  # position du bouton lecture/pause, relue quand l'écran est au repos


def press():
    sh(f"input tap {button[0][0]} {button[0][1]}")
    time.sleep(1.5)


def toggle():
    """Vidéo en lecture, commandes masquées : les afficher puis appuyer sur pause."""
    sh("input tap 500 300")
    time.sleep(0.7)
    press()


def resume():
    """Vidéo en pause : afficher les commandes si besoin puis appuyer sur lecture."""
    controls()
    press()


open_app(1)
tap("voyage")
time.sleep(1.5)
size = sh("wm size").split()[-1].split("x")
button[0] = (max(map(int, size)) // 2, min(map(int, size)) // 2)
# les commandes sont encore affichées : pause
sh(f"input tap {button[0][0]} {button[0][1]}")
time.sleep(2)
x = find("Lecture ou pause", "content-desc")
if x:
    button[0] = x[0]
note(x is not None, "vidéo mise en pause")


def controls():
    if not find(rid("vMore"), "resource-id"):
        sh("input tap 500 300")
        time.sleep(1.5)


controls()
shot("16-video-controles", 0.5)
tap(rid("vMore"), key="resource-id")
shot("17-video-menu")
tap("Saut avant")
tap("^30 secondes$")
controls()
note(find("Avancer de 30 secondes", "content-desc") is not None, "saut réglé sur 30 s")
shot("18-saut-30", 0.5)


def vtime():
    controls()
    f = find(rid("vTime"), "resource-id")
    if not f:
        return -1
    m, s = f[1]["text"].split(" / ")[0].split(":")
    return int(m) * 60 + int(s)


disp = find(rid("playerView"), "resource-id")
if disp:
    l, t, r, bt = map(int, re.findall(r"\d+", disp[1]["bounds"]))
else:
    l, t, r, bt = 0, 0, 2340, 1080
W, H = r - l, bt - t


def swipe(a, b):
    sh(f"input swipe {int(W * a)} {int(H * .3)} {int(W * b)} {int(H * .3)} 600")
    time.sleep(1.5)


t0 = vtime()
swipe(.25, .75)
t1 = vtime()
note(t1 >= t0 + 12, f"glissement horizontal : avance ({t0} s -> {t1} s)")
swipe(.75, .25)
t2 = vtime()
note(t2 <= t1 - 12, f"glissement horizontal : recul ({t1} s -> {t2} s)")
controls()


def fresh_video():
    """Rouvre la vidéo à neuf et la met aussitôt en pause."""
    sh(f"am force-stop {P}")
    open_app(1)
    tap("voyage")
    time.sleep(1.5)
    press()
    time.sleep(1.5)
    note(find("Lecture ou pause", "content-desc") is not None, "vidéo rouverte et en pause")


tap(rid("vSubs"), key="resource-id")
shot("19-sous-titres-menu")
tap("Ajouter un fichier")
shot("20-choix-fichier", 3)
f = wait_for("sous-titres.srt", 6)
if not f:
    r_ = find("show roots|afficher les racines", "content-desc")
    if r_:
        sh(f"input tap {r_[0][0]} {r_[0][1]}")
        time.sleep(1.5)
        tap("^(downloads|téléchargements)$", 6)
    f = wait_for("sous-titres.srt", 8)
if f:
    sh(f"input tap {f[0][0]} {f[0][1]}")
    time.sleep(3)
    shot("21-avec-sous-titres", 0)
else:
    note(False, "choix du fichier .srt impossible à automatiser")
    sh("input keyevent 4")
fresh_video()
tap(rid("vSubs"), key="resource-id")
note(find("Fichier ajouté") is not None, "fichier de sous-titres .srt ajouté et retrouvé à la réouverture")
shot("22-pistes")
sh("input keyevent 4")
time.sleep(2)

controls()
tap(rid("vMore"), key="resource-id")
tap("Répéter")
controls()
swipe(.75, .05)
swipe(.3, .8)
before = vtime()
resume()
time.sleep(30)
toggle()
after = vtime()
note(0 <= after < before, f"vidéo répétée : elle reprend au début ({before} s -> {after} s après 30 s)")
shot("23-repetition", 0.3)

fresh_video()
tap(rid("vMore"), key="resource-id")
tap("En quittant")
tap("Continuer le son")
resume()
time.sleep(2)
sh("input keyevent 3")
time.sleep(6)
note(playing() and song() == "voyage", f"en quittant la vidéo : le son continue ({song()})")
open("captures/session-son.txt", "w").write(session()[-6000:])
shot("24-accueil")
alive("vidéo")

open("captures/logcat.txt", "w").write("\n".join(
    l for l in adb("logcat", "-d").splitlines() if re.search(r"Zoomplay|AndroidRuntime|ForegroundService|FATAL", l, re.I))[-40000:])
sys.exit(0)
