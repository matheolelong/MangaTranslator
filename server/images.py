"""Chargement des images : octets reçus, ou téléchargement sûr (anti-SSRF)."""
import asyncio
import ipaddress
import socket
from io import BytesIO
from urllib.parse import urljoin, urlsplit

import httpx
from PIL import Image

import config

Image.MAX_IMAGE_PIXELS = 120_000_000  # protège contre les « bombes » de décompression

DELAI_MAX = 10.0
REDIRECTIONS_MAX = 5
USER_AGENT = (
    "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
    "(KHTML, like Gecko) Chrome/140.0.0.0 Safari/537.36"
)


class ErreurImage(Exception):
    def __init__(self, message: str, code: int = 400):
        super().__init__(message)
        self.code = code


def decoder(octets: bytes) -> Image.Image:
    if len(octets) > config.TAILLE_MAX:
        raise ErreurImage("Image trop lourde (max 20 Mo)", 413)
    try:
        img = Image.open(BytesIO(octets))
        img.load()
    except Image.DecompressionBombError:
        raise ErreurImage("Image trop grande", 413)
    except Exception:
        raise ErreurImage("Fichier illisible : ce n'est pas une image", 415)
    if getattr(img, "n_frames", 1) > 1:
        img.seek(0)  # GIF / WebP animé : 1re image seulement
    if img.mode in ("RGBA", "LA", "P", "PA"):
        img = img.convert("RGBA")
        fond = Image.new("RGB", img.size, "white")
        fond.paste(img, mask=img.getchannel("A"))
        return fond
    return img.convert("RGB")


def _ip_publique(ip: str) -> bool:
    adresse = ipaddress.ip_address(ip.split("%")[0])
    if isinstance(adresse, ipaddress.IPv6Address) and adresse.ipv4_mapped:
        adresse = adresse.ipv4_mapped
    return adresse.is_global and not adresse.is_multicast


async def _verifier_url(url: str) -> None:
    morceaux = urlsplit(url)
    if morceaux.scheme not in ("http", "https") or not morceaux.hostname:
        raise ErreurImage("Seules les URL http(s) sont acceptées")
    hote = morceaux.hostname
    try:
        infos = await asyncio.get_running_loop().getaddrinfo(hote, morceaux.port or 443, type=socket.SOCK_STREAM)
    except socket.gaierror:
        raise ErreurImage("Nom de domaine introuvable", 502)
    ips = {info[4][0] for info in infos}
    if not ips or not all(_ip_publique(ip) for ip in ips):
        raise ErreurImage("Adresse refusée (réseau local ou privé)", 403)


async def _telecharger(url: str, referer: str | None) -> bytes:
    entetes = {"User-Agent": USER_AGENT, "Accept": "image/avif,image/webp,image/*,*/*;q=0.8"}
    if referer and urlsplit(referer).scheme in ("http", "https"):
        entetes["Referer"] = referer
    async with httpx.AsyncClient(follow_redirects=False, timeout=DELAI_MAX, trust_env=False) as client:
        for _ in range(REDIRECTIONS_MAX + 1):
            await _verifier_url(url)
            async with client.stream("GET", url, headers=entetes) as rep:
                # Revérifie l'IP réellement connectée (contre le « DNS rebinding »)
                flux = rep.extensions.get("network_stream")
                pair = flux.get_extra_info("server_addr") if flux else None
                if pair and not _ip_publique(pair[0]):
                    raise ErreurImage("Adresse refusée (réseau local ou privé)", 403)
                if rep.status_code in (301, 302, 303, 307, 308) and "location" in rep.headers:
                    url = urljoin(url, rep.headers["location"])
                    continue
                if rep.status_code != 200:
                    raise ErreurImage(f"Le site a répondu {rep.status_code}", 502)
                taille = int(rep.headers.get("content-length") or 0)
                if taille > config.TAILLE_MAX:
                    raise ErreurImage("Image trop lourde (max 20 Mo)", 413)
                morceaux = []
                total = 0
                async for bloc in rep.aiter_bytes():
                    total += len(bloc)
                    if total > config.TAILLE_MAX:
                        raise ErreurImage("Image trop lourde (max 20 Mo)", 413)
                    morceaux.append(bloc)
                return b"".join(morceaux)
        raise ErreurImage("Trop de redirections", 502)


async def telecharger(url: str, referer: str | None) -> bytes:
    try:
        return await asyncio.wait_for(_telecharger(url, referer), DELAI_MAX)
    except asyncio.TimeoutError:
        raise ErreurImage("Délai dépassé (10 s) en téléchargeant l'image", 504)
    except httpx.HTTPError as e:
        raise ErreurImage(f"Téléchargement impossible ({type(e).__name__})", 502)
