"""Serveur OCR de MangaTranslator (FastAPI)."""
import asyncio
import hashlib
import hmac
import logging
import time
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

import config
import deepl
import images
import moteur
import traitement
from cache import CacheOCR

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("manga")

if len(config.TOKEN) < 16:
    raise SystemExit("MT_TOKEN absent ou trop court dans server/.env (lance install.sh)")
if config.TOKEN_TEST and len(config.TOKEN_TEST) < 16:
    raise SystemExit("MT_TOKEN_TEST trop court dans server/.env (lance token-test.sh)")

@asynccontextmanager
async def cycle_de_vie(app):
    debut = time.perf_counter()
    await asyncio.get_running_loop().run_in_executor(None, moteur.prechauffer)
    log.info("%d moteurs OCR prêts en %.1f s", moteur.NB_THREADS, time.perf_counter() - debut)
    nettoyage = asyncio.create_task(purger_regulierement()) if config.CACHE_HEURES > 0 else None
    yield
    if nettoyage:
        nettoyage.cancel()


async def purger_regulierement():
    """Au démarrage puis toutes les heures : oublie le texte lu il y a plus de CACHE_HEURES."""
    while True:
        try:
            n = cache.purger(config.CACHE_HEURES * 3600)
            if n:
                log.info("cache : %d résultat(s) de plus de %g h supprimé(s)", n, config.CACHE_HEURES)
        except Exception:
            log.exception("cache : nettoyage impossible")
        await asyncio.sleep(3600)


cache = CacheOCR()
_en_cours: dict[str, asyncio.Future] = {}  # même image demandée deux fois en même temps → 1 seul OCR

app = FastAPI(title="MangaTranslator", version=config.VERSION, docs_url=None, redoc_url=None,
              openapi_url=None, lifespan=cycle_de_vie)

# CORS : seulement les extensions Chrome
app.add_middleware(
    CORSMiddleware,
    allow_origin_regex=r"^chrome-extension://[a-p]{32}$",
    allow_methods=["GET", "POST", "OPTIONS"],
    allow_headers=["Authorization", "Content-Type"],
    max_age=86400,
)


def verifier_token(request: Request) -> None:
    entete = request.headers.get("authorization", "").encode()
    acceptes = [t for t in (config.TOKEN, config.TOKEN_TEST) if t]
    if not any(hmac.compare_digest(entete, ("Bearer " + t).encode()) for t in acceptes):
        raise HTTPException(status_code=401, detail="Token manquant ou invalide")


@app.get("/health")
def health():
    return {"ok": True, "version": config.VERSION}


@app.exception_handler(images.ErreurImage)
async def erreur_image(request: Request, exc: images.ErreurImage):
    return JSONResponse(status_code=exc.code, content={"detail": str(exc)})


async def lire_image(request: Request) -> tuple[bytes, str]:
    """Octets de l'image : envoyée en multipart (champ « image ») ou à télécharger ({url, referer})."""
    if int(request.headers.get("content-length") or 0) > config.TAILLE_MAX + 64 * 1024:
        raise images.ErreurImage("Image trop lourde (max 20 Mo)", 413)
    type_contenu = request.headers.get("content-type", "")
    if type_contenu.startswith("multipart/form-data"):
        form = await request.form(max_files=1, max_fields=5)
        fichier = form.get("image")
        if fichier is None or not hasattr(fichier, "read"):
            raise images.ErreurImage("Champ « image » manquant")
        octets = await fichier.read(config.TAILLE_MAX + 1)
        return octets, "envoi"
    if type_contenu.startswith("application/json"):
        try:
            corps = await request.json()
        except ValueError:
            raise images.ErreurImage("JSON invalide")
        url = corps.get("url") if isinstance(corps, dict) else None
        if not isinstance(url, str) or len(url) > 4096:
            raise images.ErreurImage("Champ « url » manquant")
        referer = corps.get("referer")
        octets = await images.telecharger(url, referer if isinstance(referer, str) else None)
        return octets, "url"
    raise images.ErreurImage("Envoie l'image en multipart (champ « image ») ou un JSON {url, referer}", 415)


async def analyser(octets: bytes) -> dict:
    """Décodage + OCR (par tranches si webtoon) + regroupement en bulles."""
    boucle = asyncio.get_running_loop()
    img = await boucle.run_in_executor(None, images.decoder, octets)
    largeur, hauteur = img.size
    if largeur < config.COTE_MIN or hauteur < config.COTE_MIN:
        return {"width": largeur, "height": hauteur, "blocks": [], "skipped": True}
    zones = traitement.tranches(largeur, hauteur)
    if len(zones) == 1:
        lignes = await moteur.executer(moteur.lignes_brutes, img)
    else:
        # Les tranches sont lues en parallèle par les différents moteurs
        resultats = await asyncio.gather(*(
            moteur.executer(moteur.lignes_brutes, img.crop((0, haut, largeur, bas))) for haut, bas in zones
        ))
        lignes = traitement.fusionner_tranches(
            [(haut, bas, r) for (haut, bas), r in zip(zones, resultats)], hauteur)
    blocs = await boucle.run_in_executor(None, traitement.finaliser, img, lignes)
    return {"width": largeur, "height": hauteur, "blocks": blocs, "slices": len(zones)}


@app.post("/ocr", dependencies=[Depends(verifier_token)])
async def ocr(request: Request):
    debut = time.perf_counter()
    octets, origine = await lire_image(request)
    recu = time.perf_counter()
    sha1 = hashlib.sha1(octets).hexdigest()
    resultat = cache.lire(sha1)
    if resultat is not None:
        log.info("ocr %dx%d : %d blocs (cache) en %.0f ms", resultat["width"], resultat["height"],
                 len(resultat["blocks"]), (time.perf_counter() - debut) * 1000)
        return resultat
    if sha1 in _en_cours:
        return await asyncio.shield(_en_cours[sha1])
    futur = asyncio.get_running_loop().create_future()
    _en_cours[sha1] = futur
    note = []
    moteur.debut_calcul.set(note)
    try:
        resultat = await analyser(octets)
        if not resultat.get("skipped"):
            cache.ecrire(sha1, resultat)
        futur.set_result(resultat)
    except BaseException as e:
        futur.set_exception(e)
        futur.exception()  # évite l'avertissement « exception never retrieved »
        raise
    finally:
        del _en_cours[sha1]
    if resultat.get("skipped"):
        log.info("ocr %dx%d ignorée (trop petite)", resultat["width"], resultat["height"])
    else:
        fin = time.perf_counter()
        calcul = note[0] if note else recu
        log.info("ocr %dx%d (%s, %d Ko, %d tranche(s)) : %d blocs en %.2f s"
                 " (réception %.2f s, attente %.2f s, calcul %.2f s)", resultat["width"], resultat["height"],
                 origine, len(octets) // 1024, resultat["slices"], len(resultat["blocks"]), fin - debut,
                 recu - debut, calcul - recu, fin - calcul)
    return resultat


@app.post("/translate", dependencies=[Depends(verifier_token)])
async def translate(request: Request):
    """{texts:[...], target:"fr"} → {translations:[...]} via DeepL."""
    try:
        corps = await request.json()
    except ValueError:
        raise HTTPException(status_code=400, detail="JSON attendu : {texts, target}")
    if not isinstance(corps, dict):
        raise HTTPException(status_code=400, detail="JSON attendu : {texts, target}")
    debut = time.perf_counter()
    try:
        textes, cible = deepl.verifier(corps.get("texts"), corps.get("target", "fr"))
        traductions = await deepl.traduire(textes, cible)
    except deepl.ErreurDeepL as e:
        raise HTTPException(status_code=e.statut, detail=str(e))
    log.info("deepl %d texte(s), %d caractères en %.2f s", len(textes), sum(map(len, textes)),
             time.perf_counter() - debut)
    return {"translations": traductions}


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, log_level="info")
