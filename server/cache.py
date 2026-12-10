"""Cache des résultats OCR, en mémoire seulement : rien n'est écrit sur le disque.

Clé = SHA-1 de l'image. Une page déjà lue (par n'importe quel lecteur) est renvoyée tout de suite.
Tout disparaît au redémarrage du service, et chaque résultat est oublié au bout de CACHE_HEURES.
"""
import threading
import time
from collections import OrderedDict

# À changer quand le traitement change : les anciens résultats sont alors ignorés.
VERSION_ALGO = "6"


class CacheOCR:
    def __init__(self, taille: int = 500):
        self._memoire: OrderedDict[str, tuple[float, dict]] = OrderedDict()  # clé → (date, résultat)
        self._taille = taille
        self._verrou = threading.Lock()

    @staticmethod
    def cle(sha1: str) -> str:
        return f"{sha1}:{VERSION_ALGO}"

    def lire(self, sha1: str) -> dict | None:
        cle = self.cle(sha1)
        with self._verrou:
            if cle not in self._memoire:
                return None
            self._memoire.move_to_end(cle)
            return self._memoire[cle][1]

    def ecrire(self, sha1: str, resultat: dict, date: float | None = None) -> None:
        cle = self.cle(sha1)
        with self._verrou:
            self._memoire[cle] = (time.time() if date is None else date, resultat)
            self._memoire.move_to_end(cle)
            while len(self._memoire) > self._taille:
                self._memoire.popitem(last=False)

    def purger(self, age_max_s: float) -> int:
        """Oublie les résultats plus vieux que age_max_s secondes ; renvoie leur nombre."""
        limite = time.time() - age_max_s
        with self._verrou:
            vieux = [c for c, (date, _) in self._memoire.items() if date < limite]
            for c in vieux:
                del self._memoire[c]
        return len(vieux)

    def vider(self) -> None:
        with self._verrou:
            self._memoire.clear()
