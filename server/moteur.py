"""Moteurs RapidOCR : un par thread de travail, sur le CPU."""
import asyncio
import contextvars
import ctypes
import os
import logging
import threading
import time
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

from PIL import Image

NB_THREADS = max(1, os.cpu_count() or 1)
SCORE_MIN = 0.5
# Marge autour des boîtes détectées : 2,0 évite les lettres rognées (« THiS ») avec le modèle anglais
UNCLIP = 2.0
# La détection (80 % du temps) se fait sur l'image réduite à 1280 px de côté au plus ;
# la lecture du texte se fait toujours sur l'image d'origine. Grande page : ~1,8× plus rapide.
DETECTION_MAX = 1280
MODELES = Path(__file__).resolve().parent / "modeles"
log = logging.getLogger("manga")

_local = threading.local()
_pool = ThreadPoolExecutor(max_workers=NB_THREADS, thread_name_prefix="ocr")
_semaphore: asyncio.Semaphore | None = None
# Moment (perf_counter) où la requête en cours a obtenu sa 1re place de calcul : sert au journal
# pour séparer l'attente (file des autres images) du calcul lui-même.
debut_calcul: contextvars.ContextVar[list | None] = contextvars.ContextVar("debut_calcul", default=None)

try:
    _malloc_trim = ctypes.CDLL("libc.so.6").malloc_trim
except (OSError, AttributeError):
    _malloc_trim = None


def rendre_memoire() -> None:
    """Rend au système la mémoire libérée après une image (sinon le processus grossit sans fin)."""
    if _malloc_trim is not None:
        _malloc_trim(0)


def _couper_telemetrie() -> None:
    """onnxruntime peut envoyer des statistiques d'usage : on les coupe."""
    try:
        import onnxruntime
        onnxruntime.disable_telemetry_events()
    except Exception:
        pass


_couper_telemetrie()


def _moteur():
    """Moteur propre au thread courant, créé au premier usage."""
    m = getattr(_local, "moteur", None)
    if m is None:
        from rapidocr_onnxruntime import RapidOCR

        # 1 thread ONNX par moteur : les N moteurs se partagent les cœurs sans se gêner.
        # Pas de classifieur d'orientation : le texte des bulles est droit, on gagne du temps.
        options = dict(intra_op_num_threads=1, inter_op_num_threads=1, use_cls=False)
        det, rec = MODELES / "en_det.onnx", MODELES / "en_rec.onnx"
        if det.exists() and rec.exists():
            options.update(det_model_path=str(det), rec_model_path=str(rec))
        m = RapidOCR(**options)
        _limiter_detection(m.text_det)
        _local.moteur = m
    return m


def _limiter_detection(detecteur) -> None:
    """RapidOCR 1.4.4 détecte sur l'image entière (jusqu'à 2000 px) : on plafonne à DETECTION_MAX."""
    from rapidocr_onnxruntime.ch_ppocr_det.utils import DetPreProcess

    def pretraitement(max_wh):
        return DetPreProcess(DETECTION_MAX, "max", detecteur.mean, detecteur.std)

    detecteur.get_preprocess = pretraitement


def nb_lettres(texte: str) -> int:
    return sum(1 for c in texte if c.isalpha())


def lignes_brutes(img: Image.Image) -> list[dict]:
    """OCR d'une image RGB → lignes {x, y, w, h, text, score} en pixels de l'image."""
    resultat, _ = _moteur()(img, unclip_ratio=UNCLIP, box_thresh=0.5, text_score=SCORE_MIN)
    lignes = []
    for boite, texte, score in resultat or []:
        score = float(score)
        texte = texte.strip()
        if score < SCORE_MIN or nb_lettres(texte) < 2:
            continue
        xs = [p[0] for p in boite]
        ys = [p[1] for p in boite]
        x, y = min(xs), min(ys)
        lignes.append({
            "x": int(round(x)), "y": int(round(y)),
            "w": int(round(max(xs) - x)), "h": int(round(max(ys) - y)),
            "text": texte, "score": round(score, 3),
        })
    return lignes


def _semaphore_ocr() -> asyncio.Semaphore:
    global _semaphore
    if _semaphore is None:
        _semaphore = asyncio.Semaphore(NB_THREADS)
    return _semaphore


async def executer(fonction, *args):
    """Lance une fonction OCR dans le pool, au plus NB_THREADS à la fois."""
    async with _semaphore_ocr():
        note = debut_calcul.get()
        if note is not None and not note:
            note.append(time.perf_counter())
        try:
            return await asyncio.get_running_loop().run_in_executor(_pool, fonction, *args)
        finally:
            rendre_memoire()


def modeles_anglais() -> bool:
    return (MODELES / "en_det.onnx").exists() and (MODELES / "en_rec.onnx").exists()


def prechauffer() -> None:
    """Crée les moteurs à l'avance pour que la 1re image ne paie pas le chargement."""
    if not modeles_anglais():
        log.warning("Modèles anglais absents : lance telecharger_modeles.py (modèles chinois utilisés, plus lents)")
    vide = Image.new("RGB", (64, 64), "white")
    list(_pool.map(lambda _: _moteur()(vide), range(NB_THREADS)))
