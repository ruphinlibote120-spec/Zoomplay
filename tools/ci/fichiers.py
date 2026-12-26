# Fichiers d'essai : trois chansons de 25 s (la première avec des paroles), une vidéo et ses sous-titres.
import subprocess, struct, os

os.makedirs("essai", exist_ok=True)


def ffmpeg(*a):
    subprocess.run(["ffmpeg", "-loglevel", "error", "-y", *a], check=True)


def frame(name, body):
    return name.encode() + struct.pack(">I", len(body)) + b"\0\0" + body


def text(s):
    return b"\x01" + s.encode("utf-16")


lyrics = "[00:01.00]Ligne un d'essai\n[00:05.00]Ligne deux d'essai\n[00:09.00]Ligne trois d'essai\n[00:13.00]Ligne quatre d'essai"
for name, title, hz in (("a-soleil", "Soleil levant", 330), ("b-route", "Route du fleuve", 440), ("c-fleuve", "Grand fleuve", 550)):
    raw = f"essai/{name}.raw.mp3"
    ffmpeg("-f", "lavfi", "-i", f"sine=frequency={hz}:duration=25", "-write_id3v1", "0", "-id3v2_version", "0", "-f", "mp3", raw)
    frames = frame("TIT2", text(title)) + frame("TPE1", text("Artiste d'essai"))
    uslt = b"\x01fra" + "".encode("utf-16") + b"\0\0" + lyrics.encode("utf-16")
    frames += frame("USLT", uslt)
    size = len(frames)
    head = b"ID3\x03\0\0" + bytes([(size >> s) & 127 for s in (21, 14, 7, 0)])
    with open(f"essai/{name}.mp3", "wb") as f:
        f.write(head + frames + open(raw, "rb").read())
    os.remove(raw)
ffmpeg("-f", "lavfi", "-i", "testsrc2=size=1280x720:rate=25:duration=40", "-f", "lavfi", "-i", "sine=duration=40",
       "-c:v", "libx264", "-pix_fmt", "yuv420p", "-c:a", "aac", "-shortest", "essai/voyage.mp4")
with open("essai/sous-titres.srt", "w", encoding="cp1252") as f:
    for i in range(8):
        f.write(f"{i + 1}\n00:00:{i * 5:02d},000 --> 00:00:{i * 5 + 4:02d},500\nSous-titre ajouté à l'écran\n\n")
