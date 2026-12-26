#!/usr/bin/env bash
set -e
python3 -m http.server 8000 --directory serveur > serveur.log 2>&1 &
python3 tools/ci/maj.py
