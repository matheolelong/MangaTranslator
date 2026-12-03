"""Serveur OCR de MangaTranslator (FastAPI)."""
import asyncio
import hmac
import logging
import time
from contextlib import asynccontextmanager

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware
from fastapi.responses import JSONResponse

import config
import images
import moteur

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("manga")

if len(config.TOKEN) < 16:
    raise SystemExit("MT_TOKEN absent ou trop court dans server/.env (lance install.sh)")

@asynccontextmanager
async def cycle_de_vie(app):
    debut = time.perf_counter()
    await asyncio.get_running_loop().run_in_executor(None, moteur.prechauffer)
    log.info("%d moteurs OCR prêts en %.1f s", moteur.NB_THREADS, time.perf_counter() - debut)
    yield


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
    entete = request.headers.get("authorization", "")
    attendu = "Bearer " + config.TOKEN
    if not hmac.compare_digest(entete.encode(), attendu.encode()):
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


@app.post("/ocr", dependencies=[Depends(verifier_token)])
async def ocr(request: Request):
    octets, origine = await lire_image(request)
    img = images.decoder(octets)
    largeur, hauteur = img.size
    if largeur < config.COTE_MIN or hauteur < config.COTE_MIN:
        log.info("ocr %dx%d ignorée (trop petite)", largeur, hauteur)
        return {"width": largeur, "height": hauteur, "blocks": [], "skipped": True}
    debut = time.perf_counter()
    lignes = await moteur.executer(moteur.lignes_brutes, img)
    duree = time.perf_counter() - debut
    log.info("ocr %dx%d (%s, %d Ko) : %d blocs en %.2f s",
             largeur, hauteur, origine, len(octets) // 1024, len(lignes), duree)
    # Étape 2 : lignes brutes (le regroupement en bulles et les couleurs arrivent à l'étape 3)
    blocs = [{**l, "bg": "#ffffff", "fg": "#000000"} for l in lignes]
    return {"width": largeur, "height": hauteur, "blocks": blocs}


@app.post("/translate", dependencies=[Depends(verifier_token)])
async def translate(request: Request):
    raise HTTPException(status_code=501, detail="Traduction pas encore disponible")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, log_level="info")
