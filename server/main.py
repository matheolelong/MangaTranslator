"""Serveur OCR de MangaTranslator (FastAPI)."""
import hmac
import logging

from fastapi import Depends, FastAPI, HTTPException, Request
from fastapi.middleware.cors import CORSMiddleware

import config

logging.basicConfig(level=logging.INFO, format="%(asctime)s %(levelname)s %(message)s")
log = logging.getLogger("manga")

if len(config.TOKEN) < 16:
    raise SystemExit("MT_TOKEN absent ou trop court dans server/.env (lance install.sh)")

app = FastAPI(title="MangaTranslator", version=config.VERSION, docs_url=None, redoc_url=None, openapi_url=None)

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


@app.post("/ocr", dependencies=[Depends(verifier_token)])
async def ocr(request: Request):
    raise HTTPException(status_code=501, detail="OCR pas encore disponible (étape 2)")


@app.post("/translate", dependencies=[Depends(verifier_token)])
async def translate(request: Request):
    raise HTTPException(status_code=501, detail="Traduction pas encore disponible")


if __name__ == "__main__":
    import uvicorn

    uvicorn.run(app, host=config.HOST, port=config.PORT, log_level="info")
