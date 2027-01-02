# Zoomplay

Lecteur de musique mobile : il lit les fichiers audio de ton téléphone.

## Application Android

Quatre onglets : Musique, Vidéos, Télécharger, Réglages.

- **Vidéos** : bibliothèque, reprise, lecteur à gestes (luminosité, volume, ±10 s), vitesse, sous-titres, image dans l'image, verrouillage, audio seul
- **Navigateur** : onglet Télécharger, « Naviguer et télécharger ». Le bouton s'allume quand une vidéo ou un son est repéré sur la page. Pas de contenus protégés (DRM)
- **Télécharger** : dans YouTube, TikTok, Snapchat, Facebook…, « Partager » puis Zoomplay, choix de la qualité. Contenus publics seulement, pour un usage personnel. Le moteur (yt-dlp) se met à jour tout seul
- **Mise à jour** : quand une nouvelle version est publiée, un bouton « Mettre à jour » apparaît en haut de l'appli et l'installe par-dessus (à partir de la version qui contient ce bouton)
- **Lecture** : file d'attente à réordonner, paroles (dans le MP3, fichier .lrc/.txt ou collées), fondu entre les chansons, minuteur jusqu'à 12 h ou à la fin du titre ; en vidéo, sous-titres ajoutés (.srt, .vtt, .ass), avance par glissement, zoom à deux doigts, saut réglable, répétition, son qui continue en quittant
- Deux APK à chaque version : `Zoomplay.apk` (tous les téléphones) et `Zoomplay-leger.apk` (téléphones récents, 64 bits)

## Fonctions

- Bibliothèque avec recherche et tri, import de fichiers MP3, M4A, WAV, OGG, FLAC (titre, artiste, album et pochette lus dans le fichier)
- Playlists, favoris, file d'attente, lecture aléatoire, répétition, vitesse de lecture, minuteur de sommeil
- Amplificateur de volume (100 à 300 %) et égaliseur à 5 bandes avec préréglages
- Barre de lecture toujours visible, reprise de la dernière écoute à l'ouverture
- Commandes vocales : « Zoom Play music », « Zoom Next », « Zoom Prev », « Zoom Pause », avec un bouton micro pour activer ou désactiver
- Installable sur l'écran d'accueil (icône Zoomplay) et utilisable hors ligne

## Limites de la version web

- La bibliothèque est enregistrée dans le navigateur de l'appareil, elle ne se synchronise pas.
- Une page web ne peut pas parcourir les fichiers du téléphone ni écouter le micro en arrière-plan, écran éteint. Pour cela, il faut une application Android native (étape suivante du projet).
- Les commandes vocales dépendent du micro et de la reconnaissance vocale du navigateur.

## Utiliser l'appli

Ouvre la page du site (GitHub Pages) dans Chrome sur Android, puis menu ⋮ → **Ajouter à l'écran d'accueil**.

En local : `python3 -m http.server` dans ce dossier, puis ouvre http://localhost:8000.

Les trois morceaux d'exemple sont synthétisés par l'appli, sans droit d'auteur.
