"""Télécharge les modèles OCR anglais (une seule fois) dans server/modeles/.

Lancer : .venv/bin/python telecharger_modeles.py
Les modèles chinois livrés avec rapidocr marchent aussi, mais sont plus lents
et collent les mots anglais ; les modèles anglais sont utilisés s'ils sont présents.
"""
import hashlib
import sys
import urllib.request
from pathlib import Path

DOSSIER = Path(__file__).resolve().parent / "modeles"
BASE = "https://huggingface.co/SWHL/RapidOCR/resolve/main/"
MODELES = {
    "en_det.onnx": ("PP-OCRv4/en_PP-OCRv3_det_infer.onnx",
                    "f139598bc2af4e4b6fe98dec11574e30edfdd91fc94ac1425c18ace3bd5a866b"),
    "en_rec.onnx": ("PP-OCRv3/en_PP-OCRv3_rec_infer.onnx",
                    "ef7abd8bd3629ae57ea2c28b425c1bd258a871b93fd2fe7c433946ade9b5d9ea"),
}


def empreinte(chemin: Path) -> str:
    return hashlib.sha256(chemin.read_bytes()).hexdigest()


def main() -> int:
    DOSSIER.mkdir(exist_ok=True)
    for nom, (chemin_distant, sha) in MODELES.items():
        cible = DOSSIER / nom
        if cible.exists() and empreinte(cible) == sha:
            print(f"{nom} : déjà présent")
            continue
        print(f"{nom} : téléchargement…")
        temp = cible.with_suffix(".part")
        urllib.request.urlretrieve(BASE + chemin_distant, temp)
        if empreinte(temp) != sha:
            temp.unlink()
            print(f"{nom} : empreinte SHA-256 incorrecte, fichier refusé", file=sys.stderr)
            return 1
        temp.replace(cible)
        print(f"{nom} : OK")
    return 0


if __name__ == "__main__":
    sys.exit(main())
