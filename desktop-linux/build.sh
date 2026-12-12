#!/bin/bash
# Compila la versione desktop usando il Gradle wrapper del progetto (cartella superiore). Richiede JDK 17 o superiore.
set -e
cd "$(dirname "$0")"
bash ../gradlew -p . --no-daemon installDist
echo
echo "Fatto. Avvio con:  ./desktop-linux/coscienza.sh"
