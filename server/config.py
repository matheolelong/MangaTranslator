"""Configuration lue dans server/.env (jamais dans le code)."""
import os
from pathlib import Path

VERSION = "0.3.1"
DOSSIER = Path(__file__).resolve().parent


def _lire_env(chemin: Path) -> dict:
    valeurs = {}
    if not chemin.exists():
        return valeurs
    for ligne in chemin.read_text(encoding="utf-8").splitlines():
        ligne = ligne.strip()
        if not ligne or ligne.startswith("#") or "=" not in ligne:
            continue
        cle, val = ligne.split("=", 1)
        valeurs[cle.strip()] = val.strip().strip('"').strip("'")
    return valeurs


_env = _lire_env(DOSSIER / ".env")


def lire(cle: str, defaut: str = "") -> str:
    # Les variables d'environnement passent avant le fichier .env
    return os.environ.get(cle) or _env.get(cle) or defaut


TOKEN = lire("MT_TOKEN")
# Second token, facultatif : donné à la vérification du Chrome Web Store (voir token-test.sh)
TOKEN_TEST = lire("MT_TOKEN_TEST")
DEEPL_API_KEY = lire("DEEPL_API_KEY")
DEEPL_URL = lire("DEEPL_URL", "https://api-free.deepl.com").rstrip("/")
HOST = lire("MT_HOST", "127.0.0.1")
PORT = int(lire("MT_PORT", "8790"))
# Durée de conservation des résultats OCR (texte lu dans les images) ; 0 = jamais effacés
CACHE_HEURES = float(lire("MT_CACHE_HEURES", "24"))

TAILLE_MAX = 20 * 1024 * 1024  # 20 Mo
COTE_MIN = 200  # px
