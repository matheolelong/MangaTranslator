"""Traduction optionnelle via l'API DeepL (seulement si DEEPL_API_KEY est défini)."""
import httpx

import config

MAX_TEXTES = 50          # limite de DeepL par requête
MAX_CARACTERES = 30_000  # garde-fou : une page de manga en fait quelques centaines
DELAI = 15               # s


class ErreurDeepL(Exception):
    def __init__(self, message: str, statut: int = 502):
        super().__init__(message)
        self.statut = statut


def _client() -> httpx.AsyncClient:
    # Fonction à part pour que les tests puissent la remplacer par un faux DeepL
    return httpx.AsyncClient(timeout=DELAI, trust_env=False)


def verifier(textes, cible) -> tuple[list[str], str]:
    if not isinstance(textes, list) or not all(isinstance(t, str) for t in textes):
        raise ErreurDeepL("« texts » doit être une liste de textes", 400)
    if not isinstance(cible, str) or not cible.isalpha() or len(cible) > 5:
        raise ErreurDeepL("« target » invalide", 400)
    if len(textes) > MAX_TEXTES:
        raise ErreurDeepL(f"Au plus {MAX_TEXTES} textes par appel", 400)
    if sum(len(t) for t in textes) > MAX_CARACTERES:
        raise ErreurDeepL(f"Au plus {MAX_CARACTERES} caractères par appel", 413)
    return textes, cible.upper()


async def traduire(textes: list[str], cible: str) -> list[str]:
    if not config.DEEPL_API_KEY:
        raise ErreurDeepL("DeepL non configuré (DEEPL_API_KEY vide dans server/.env)", 503)
    if not textes:
        return []
    try:
        async with _client() as client:
            r = await client.post(
                config.DEEPL_URL + "/v2/translate",
                headers={"Authorization": "DeepL-Auth-Key " + config.DEEPL_API_KEY},
                json={"text": textes, "source_lang": "EN", "target_lang": cible},
            )
    except httpx.TimeoutException:
        raise ErreurDeepL("DeepL : délai dépassé", 504)
    except httpx.HTTPError:
        raise ErreurDeepL("DeepL injoignable")
    if r.status_code == 403:
        raise ErreurDeepL("Clé DeepL refusée (vérifie DEEPL_API_KEY et DEEPL_URL)")
    if r.status_code == 456:
        raise ErreurDeepL("Quota DeepL du mois épuisé")
    if r.status_code == 429:
        raise ErreurDeepL("DeepL : trop de requêtes, réessaie plus tard", 429)
    if r.status_code != 200:
        raise ErreurDeepL(f"DeepL : erreur {r.status_code}")
    traductions = [t.get("text", "") for t in r.json().get("translations", [])]
    if len(traductions) != len(textes):
        raise ErreurDeepL("DeepL : réponse incomplète")
    return traductions
