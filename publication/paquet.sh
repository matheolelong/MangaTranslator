#!/usr/bin/env bash
# Fabrique le ZIP à envoyer au Chrome Web Store (sans le dossier de test).
# Usage : bash publication/paquet.sh
set -euo pipefail
ICI="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
python3 - "$ICI/../extension" "$ICI" <<'PY'
import json, sys, zipfile
from pathlib import Path
ext, dest = Path(sys.argv[1]).resolve(), Path(sys.argv[2])
version = json.loads((ext / "manifest.json").read_text(encoding="utf-8"))["version"]
sortie = dest / f"MangaTranslator-{version}.zip"
fichiers = sorted(f for f in ext.rglob("*") if f.is_file() and "test" not in f.relative_to(ext).parts)
with zipfile.ZipFile(sortie, "w", zipfile.ZIP_DEFLATED) as z:
    for f in fichiers:
        z.write(f, f.relative_to(ext).as_posix())
print(sortie, f"({sortie.stat().st_size // 1024} Ko)", *(f.relative_to(ext).as_posix() for f in fichiers), sep="\n  ")
PY
