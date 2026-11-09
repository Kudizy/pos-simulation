#!/usr/bin/env bash
# Prepares the Docker ESC/POS simulator for a phone plugged in over USB.
# Mac port 19100, not 9100: Flutter DevTools often holds 127.0.0.1:9100 and would swallow the tickets.
# Run it after each USB (re)connection: adb drops the port redirection when the link resets.
set -euo pipefail

NAME=imprimante-virtuelle

if ! docker info >/dev/null 2>&1; then
  echo "Docker n'est pas lancé : ouvre Docker Desktop puis relance ce script." >&2
  exit 1
fi

if [ -z "$(docker ps -q --filter "name=^${NAME}$")" ]; then
  if [ -n "$(docker ps -aq --filter "name=^${NAME}$")" ]; then
    docker start "$NAME" >/dev/null
  else
    docker run -d --name "$NAME" --platform linux/amd64 -p 19100:9100 -p 8080:80 \
      gilbertfl/escpos-netprinter:3.2 >/dev/null
  fi
fi
echo "Imprimante virtuelle : OK (tickets sur http://localhost:8080)"

adb reverse tcp:9100 tcp:19100 >/dev/null
echo "Téléphone (port 9100) → Mac (port 19100) : OK"
echo "Dans l'app : Réseau (IP), adresse 127.0.0.1:9100, puis Enregistrer."
