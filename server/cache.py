"""Cache des résultats OCR : mémoire (LRU) + SQLite sur disque, clé = SHA-1 de l'image."""
import json
import sqlite3
import threading
import time
from collections import OrderedDict
from pathlib import Path

# À changer quand le traitement change : les anciens résultats sont alors ignorés.
VERSION_ALGO = "3"


class CacheOCR:
    def __init__(self, dossier: Path, taille_memoire: int = 500):
        dossier.mkdir(parents=True, exist_ok=True)
        self._memoire: OrderedDict[str, dict] = OrderedDict()
        self._taille = taille_memoire
        self._verrou = threading.Lock()
        self._db = sqlite3.connect(dossier / "ocr.sqlite", check_same_thread=False, isolation_level=None)
        self._db.execute("PRAGMA journal_mode=WAL")
        self._db.execute("CREATE TABLE IF NOT EXISTS ocr (cle TEXT PRIMARY KEY, resultat TEXT NOT NULL, cree INTEGER NOT NULL)")

    @staticmethod
    def cle(sha1: str) -> str:
        return f"{sha1}:{VERSION_ALGO}"

    def lire(self, sha1: str) -> dict | None:
        cle = self.cle(sha1)
        with self._verrou:
            if cle in self._memoire:
                self._memoire.move_to_end(cle)
                return self._memoire[cle]
            ligne = self._db.execute("SELECT resultat FROM ocr WHERE cle = ?", (cle,)).fetchone()
            if ligne is None:
                return None
            resultat = json.loads(ligne[0])
            self._garder(cle, resultat)
            return resultat

    def ecrire(self, sha1: str, resultat: dict) -> None:
        cle = self.cle(sha1)
        with self._verrou:
            self._garder(cle, resultat)
            self._db.execute("INSERT OR REPLACE INTO ocr VALUES (?, ?, ?)",
                             (cle, json.dumps(resultat, ensure_ascii=False), int(time.time())))

    def purger(self, age_max_s: float) -> int:
        """Supprime les résultats plus vieux que age_max_s secondes ; renvoie leur nombre."""
        limite = int(time.time() - age_max_s)
        with self._verrou:
            cles = [c for (c,) in self._db.execute("SELECT cle FROM ocr WHERE cree < ?", (limite,))]
            self._db.execute("DELETE FROM ocr WHERE cree < ?", (limite,))
            for c in cles:
                self._memoire.pop(c, None)
        return len(cles)

    def vider(self) -> None:
        with self._verrou:
            self._memoire.clear()
            self._db.execute("DELETE FROM ocr")

    def _garder(self, cle: str, resultat: dict) -> None:
        self._memoire[cle] = resultat
        self._memoire.move_to_end(cle)
        while len(self._memoire) > self._taille:
            self._memoire.popitem(last=False)
