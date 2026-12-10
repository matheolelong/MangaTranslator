"""Après l'OCR : mots collés, regroupement en bulles, couleurs, tranches de webtoon."""
import re

import cv2
import numpy as np
import wordninja
from PIL import Image

# ---------------------------------------------------------------- mots collés

_MOTS = wordninja.DEFAULT_LANGUAGE_MODEL._wordcost
_REPETITION = re.compile(r"(.{1,3})\1{2,}|(.)\2{2,}", re.IGNORECASE)  # hahaha, ahhhh, kyaaaa
_MOT = re.compile(r"^([^A-Za-z']*)([A-Za-z][A-Za-z']*[A-Za-z]|[A-Za-z])([^A-Za-z']*)$")


def _decouper_mot(mot: str) -> str:
    """« DOYOU » → « DO YOU », en gardant la casse ; rend le mot tel quel si c'est douteux."""
    lettres = mot.replace("'", "")
    if len(lettres) < 5 or mot.lower() in _MOTS or _REPETITION.search(mot):
        return mot
    parties = wordninja.split(mot)
    if len(parties) < 2 or "".join(parties).lower() != mot.lower():
        return mot
    # Une lettre seule n'est acceptée que pour « a » et « I » (évite « SUNG J IN WOO »)
    if any(len(p.replace("'", "")) == 1 and p.lower() not in ("a", "i") for p in parties):
        return mot
    morceaux, i = [], 0
    for p in parties:  # recopie la casse d'origine
        morceaux.append(mot[i:i + len(p)])
        i += len(p)
    return " ".join(morceaux)


def separer_mots_colles(texte: str) -> str:
    sortie = []
    for jeton in texte.split():
        m = _MOT.match(jeton)
        if not m:
            sortie.append(jeton)
            continue
        avant, coeur, apres = m.groups()
        sortie.append(avant + _decouper_mot(coeur) + apres)
    return " ".join(sortie)


# ---------------------------------------------------------- tranches webtoon

TRANCHE_RATIO = 1.6
CHEVAUCHEMENT = 120


def tranches(largeur: int, hauteur: int) -> list[tuple[int, int]]:
    """Liste des (haut, bas) à traiter : une seule si l'image n'est pas un webtoon."""
    if hauteur <= 2.5 * largeur:
        return [(0, hauteur)]
    taille = int(round(TRANCHE_RATIO * largeur))
    pas = taille - CHEVAUCHEMENT
    res, haut = [], 0
    while True:
        bas = min(haut + taille, hauteur)
        res.append((haut, bas))
        if bas >= hauteur:
            return res
        haut += pas


def fusionner_tranches(par_tranche: list[tuple[int, int, list[dict]]], hauteur: int) -> list[dict]:
    """Recale les lignes de chaque tranche et supprime les doublons des chevauchements.

    Une ligne coupée par le bord d'une tranche est jetée : grâce au chevauchement de 120 px,
    elle est entière dans la tranche voisine. Les lignes lues deux fois sont dédoublonnées.
    """
    toutes = []
    for haut, bas, lignes in par_tranche:
        for l in lignes:
            l = {**l, "y": l["y"] + haut}
            coupee_haut = haut > 0 and l["y"] <= haut + 2
            coupee_bas = bas < hauteur and l["y"] + l["h"] >= bas - 2
            if coupee_haut or coupee_bas:
                continue
            toutes.append(l)
    toutes.sort(key=lambda l: -l["score"])
    gardees = []
    for l in toutes:
        if not any(_recouvrement(l, g) > 0.5 for g in gardees):
            gardees.append(l)
    return gardees


def _recouvrement(a: dict, b: dict) -> float:
    """Surface commune / surface de la plus petite boîte."""
    ix = max(0, min(a["x"] + a["w"], b["x"] + b["w"]) - max(a["x"], b["x"]))
    iy = max(0, min(a["y"] + a["h"], b["y"] + b["h"]) - max(a["y"], b["y"]))
    petite = min(a["w"] * a["h"], b["w"] * b["h"]) or 1
    return ix * iy / petite


# ------------------------------------------------------- regroupement bulles

def _meme_bulle(a: dict, b: dict) -> bool:
    haut, bas = (a, b) if a["y"] <= b["y"] else (b, a)
    ecart = bas["y"] - (haut["y"] + haut["h"])
    h_moy = (a["h"] + b["h"]) / 2
    if ecart >= 0.8 * h_moy:
        return False
    if max(a["h"], b["h"]) > 1.8 * min(a["h"], b["h"]):  # tailles de texte trop différentes
        return False
    chevauche = min(a["x"] + a["w"], b["x"] + b["w"]) - max(a["x"], b["x"]) > 0
    centre_a, centre_b = a["x"] + a["w"] / 2, b["x"] + b["w"] / 2
    centre_proche = abs(centre_a - centre_b) < 0.25 * max(a["w"], b["w"])
    return chevauche or centre_proche


def joindre_lignes(textes: list[str]) -> str:
    """Rejoint les lignes d'une bulle ; « SOME- » + « THING » → « SOMETHING »."""
    res = ""
    for t in textes:
        if not res:
            res = t
        elif re.search(r"[A-Za-z]-$", res) and t[:1].isalpha():
            res = res[:-1] + t
        else:
            res += " " + t
    return res


def regrouper(lignes: list[dict]) -> list[dict]:
    """Fusionne les lignes proches en bulles (union-find). 1 bloc = 1 bulle."""
    n = len(lignes)
    parent = list(range(n))

    def racine(i):
        while parent[i] != i:
            parent[i] = parent[parent[i]]
            i = parent[i]
        return i

    for i in range(n):
        for j in range(i + 1, n):
            if _meme_bulle(lignes[i], lignes[j]):
                parent[racine(i)] = racine(j)
    groupes: dict[int, list[dict]] = {}
    for i, l in enumerate(lignes):
        groupes.setdefault(racine(i), []).append(l)

    blocs = []
    for membres in groupes.values():
        membres.sort(key=lambda l: (l["y"], l["x"]))
        x1 = min(l["x"] for l in membres)
        y1 = min(l["y"] for l in membres)
        x2 = max(l["x"] + l["w"] for l in membres)
        y2 = max(l["y"] + l["h"] for l in membres)
        blocs.append({
            "x": x1, "y": y1, "w": x2 - x1, "h": y2 - y1,
            "text": joindre_lignes([l["text"] for l in membres]),
            "lines": len(membres),
        })
    blocs.sort(key=lambda b: (b["y"], b["x"]))
    return blocs


# ------------------------------------------------------------------- casse

_LETTRES = re.compile(r"[A-Za-z]+")


def _casse_bizarre(mot: str) -> bool:
    """« StAY », « BEHINd », « aliVe » : ni MAJUSCULES, ni minuscules, ni Initiale."""
    return not (mot.isupper() or mot.islower() or (mot[0].isupper() and mot[1:].islower()))


def harmoniser_casse(texte: str) -> str:
    """Le modèle hésite entre majuscules et minuscules sur le lettrage tout en capitales
    (« SoMething »). Si la bulle a l'air écrite en capitales, on la met toute en MAJUSCULES."""
    mots = [m for m in _LETTRES.findall(texte) if len(m) >= 2]
    lettres = "".join(_LETTRES.findall(texte))
    if not lettres:
        return texte
    part_maj = sum(c.isupper() for c in lettres) / len(lettres)
    if part_maj >= 0.5 or any(_casse_bizarre(m) for m in mots):
        return texte.upper()
    return texte


# ------------------------------------------------------------------ couleurs

def couleurs(img: Image.Image, bloc: dict) -> tuple[str, str]:
    """bg = médiane d'un anneau de pixels autour du bloc ; fg = noir ou blanc selon bg."""
    largeur, hauteur = img.size
    marge, epaisseur = 3, 5
    x1 = max(0, bloc["x"] - marge - epaisseur)
    y1 = max(0, bloc["y"] - marge - epaisseur)
    x2 = min(largeur, bloc["x"] + bloc["w"] + marge + epaisseur)
    y2 = min(hauteur, bloc["y"] + bloc["h"] + marge + epaisseur)
    zone = np.asarray(img.crop((x1, y1, x2, y2)))
    masque = np.ones(zone.shape[:2], dtype=bool)
    ix1, iy1 = bloc["x"] - marge - x1, bloc["y"] - marge - y1
    ix2, iy2 = bloc["x"] + bloc["w"] + marge - x1, bloc["y"] + bloc["h"] + marge - y1
    masque[max(0, iy1):max(0, iy2), max(0, ix1):max(0, ix2)] = False
    pixels = zone[masque] if masque.any() else zone.reshape(-1, 3)
    r, g, b = (int(v) for v in np.median(pixels, axis=0))
    luminance = (0.2126 * r + 0.7152 * g + 0.0722 * b) / 255
    fg = "#000000" if luminance > 0.5 else "#ffffff"
    return f"#{r:02x}{g:02x}{b:02x}", fg


# --------------------------------------------------------- bulle ou bruitage

MOTS_PHRASE = 4       # au moins 4 mots différents : une phrase, toujours gardée
TOLERANCE_FOND = 28   # écart de couleur accepté dans le fond d'une bulle (dont bruit du JPEG)
LARGEUR_ANALYSE = 700


def est_bulle(img: Image.Image, bloc: dict) -> bool:
    """Vrai si le texte est dans une bulle ou un cadre de narration, faux pour un bruitage ou
    un mot du décor. Sert au réglage « seulement les bulles » ; les clients sont libres de l'ignorer.

    Une bulle = une zone de couleur unie, fermée et à peu près convexe, tout autour du texte.
    Dans le doute, une phrase est gardée : perdre un dialogue est pire que traduire un bruitage.
    """
    if len(set(re.findall(r"[^\W\d_]+", bloc["text"].lower().replace("'", "")))) >= MOTS_PHRASE:
        return True
    largeur, hauteur = img.size
    marge = int(max(1.5 * bloc["w"], 4 * bloc["h"], 0.5 * largeur))
    haut, bas = max(0, bloc["y"] - marge), min(hauteur, bloc["y"] + bloc["h"] + marge)
    zone = np.asarray(img.crop((0, haut, largeur, bas)))
    e = min(1.0, LARGEUR_ANALYSE / largeur)
    if e < 1:
        zone = cv2.resize(zone, None, fx=e, fy=e, interpolation=cv2.INTER_AREA)
    h, l = zone.shape[:2]

    # Anneau de 4 px autour du texte : sa couleur médiane est celle du fond
    x1, x2 = max(0, int(bloc["x"] * e)), int((bloc["x"] + bloc["w"]) * e)
    y1, y2 = max(0, int((bloc["y"] - haut) * e)), int((bloc["y"] + bloc["h"] - haut) * e)
    anneau = np.zeros((h, l), dtype=bool)
    anneau[max(0, y1 - 4):y2 + 4, max(0, x1 - 4):x2 + 4] = True
    anneau[y1:y2, x1:x2] = False
    if not anneau.any():
        return True
    fond = np.median(zone[anneau], axis=0)
    masque = cv2.inRange(zone, np.clip(fond - TOLERANCE_FOND, 0, 255), np.clip(fond + TOLERANCE_FOND, 0, 255))

    # Zone unie qui entoure le texte
    nb, etiquettes, stats, _ = cv2.connectedComponentsWithStats(masque, connectivity=4)
    presents = np.bincount(etiquettes[anneau], minlength=nb)
    presents[0] = 0
    k = int(presents.argmax())
    if presents[k] < 0.9 * anneau.sum():
        return False  # dessin ou décor juste derrière le texte
    zx, zy, zl, zh = (int(v) for v in stats[k][:4])
    if (zy == 0 and haut > 0) or (zy + zh >= h and bas < hauteur):
        return False  # la zone continue bien au-delà du texte : fond de page
    contours, _ = cv2.findContours((etiquettes[zy:zy + zh, zx:zx + zl] == k).astype(np.uint8),
                                   cv2.RETR_EXTERNAL, cv2.CHAIN_APPROX_SIMPLE)
    contour = max(contours, key=cv2.contourArea)
    convexite = cv2.contourArea(contour) / max(1.0, cv2.contourArea(cv2.convexHull(contour)))
    gauche, droite = zx == 0, zx + zl >= l
    if zl > 0.92 * l:
        return False  # blanc entre les cases, ou aplat de couleur large comme la case
    if gauche or droite:  # bulle coupée par le bord de la page : seulement si elle est bien blanche
        return bool(convexite >= 0.85 and fond.min() >= 240)
    return bool(convexite >= 0.75)


# ------------------------------------------------------------------- tout

def finaliser(img: Image.Image, lignes: list[dict]) -> list[dict]:
    for l in lignes:
        l["text"] = separer_mots_colles(l["text"])
    blocs = regrouper(lignes)
    for b in blocs:
        b["text"] = harmoniser_casse(b["text"])
        b["bg"], b["fg"] = couleurs(img, b)
        b["bulle"] = est_bulle(img, b)
    return blocs
