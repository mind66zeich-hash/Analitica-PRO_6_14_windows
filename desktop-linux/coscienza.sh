#!/bin/bash
# Avvia Coscienza Analitica (desktop). I dati stanno in ~/.local/share/coscienza-analitica (modificabile con COSCIENZA_DIR).
exec "$(dirname "$(readlink -f "$0")")/build/install/coscienza-desktop/bin/coscienza-desktop" "$@"
