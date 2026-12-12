#!/usr/bin/env python3
"""Genera la chiave di licenza per una copia dell'app (stesso algoritmo di License.kt e della versione Python).

Uso:  python3 genera_licenza.py REQ-XXXXXXXXXXXXXXXX 2026-12-31
Il codice richiesta (REQ-...) è mostrato dall'app quando la build è compilata con -PenforceLicense=true.
Nota: è un deterrente, non una protezione robusta (il sale è nel codice sorgente).
"""
import hashlib
import sys

SECRET_SALT = "SimoneAnaliticaPro2026_FirmaInviolabile"


def main() -> None:
    if len(sys.argv) != 3:
        sys.exit(__doc__)
    req = sys.argv[1].strip().upper()
    hw = req[4:] if req.startswith("REQ-") else req
    day = sys.argv[2].replace("-", "")
    if len(day) != 8 or not day.isdigit():
        sys.exit("Data non valida: usa AAAA-MM-GG")
    key = hashlib.sha256((hw + day + SECRET_SALT).encode("utf-8")).hexdigest()[:16].upper()
    print(f"Chiave di licenza (valida fino al {day[:4]}-{day[4:6]}-{day[6:]}): {key}")


if __name__ == "__main__":
    main()
